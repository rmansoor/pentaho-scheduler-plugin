/*! ******************************************************************************
 *
 * Pentaho
 *
 * Copyright (C) 2026 by Pentaho Canada Inc. : http://www.pentaho.com
 *
 * Use of this software is governed by the Business Source License included
 * in the LICENSE.TXT file.
 *
 * Change Date: 2030-06-15
 ******************************************************************************/
package org.pentaho.platform.scheduler2.quartz;

import org.h2.jdbcx.JdbcDataSource;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.quartz.JobKey;

import java.sql.Connection;
import java.sql.Statement;
import java.util.Date;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

/** CWBA-608: the shapes agreed with the console. */
public class SharedStoreStatusTest {

  private static final long T0 = 1_766_400_000_000L;
  private JdbcDataSource ds;
  private Connection keepAlive;
  private SkippedRuns skipped;
  private ClusterPause pause;
  private VersionCheck version;
  private ClockCheck clock;
  private PickupGate gate;
  private SharedStoreStatus status;
  private final JobKey job = new JobKey( "suzy\tReport\t1", "suzy" );

  @Before
  public void setUp() throws Exception {
    ds = new JdbcDataSource();
    ds.setURL( "jdbc:h2:mem:cwba608-" + UUID.randomUUID() + ";DB_CLOSE_DELAY=-1" );
    keepAlive = ds.getConnection();
    try ( Statement s = keepAlive.createStatement() ) {
      s.execute( "CREATE TABLE QRTZ6_SCHEDULER_STATE (SCHED_NAME VARCHAR(120) NOT NULL, INSTANCE_NAME VARCHAR(200) NOT"
        + " NULL, LAST_CHECKIN_TIME BIGINT NOT NULL, CHECKIN_INTERVAL BIGINT NOT NULL,"
        + " PRIMARY KEY (SCHED_NAME, INSTANCE_NAME))" );
      s.execute( "INSERT INTO QRTZ6_SCHEDULER_STATE VALUES ('PentahoQuartzScheduler', 'b', " + T0 + ", 7500)" );
    }
    skipped = new SkippedRuns( ds::getConnection, "QRTZ6_", "PentahoQuartzScheduler" );
    pause = new ClusterPause( ds::getConnection, "QRTZ6_", "PentahoQuartzScheduler", () -> T0 );
    clock = new ClockCheck( ds, 5_000, 7_500, () -> System.currentTimeMillis() + 6_000 );
    gate = new PickupGate( new ClockCheck.Runs() {
      @Override public boolean isPickingUp() {
        return true;
      }

      @Override public void stopPickingUp() {
      }

      @Override public void resumePickingUp() {
      }
    } );
    pause.attach( gate.forReason( ClusterPause.REASON ) );
    version = new VersionCheck( ds, "QRTZ6_", "PentahoQuartzScheduler", 7_500, () -> "a",
      new VersionCheck.Version( "11.1.0.0", "1" ), () -> T0 );
    new VersionCheck( ds, "QRTZ6_", "PentahoQuartzScheduler", 7_500, () -> "b",
      new VersionCheck.Version( "11.1.0.1", "1" ), () -> T0 ).check( gate.forReason( "other" ) );
    status = new SharedStoreStatus( "a", clock, version, skipped, null, pause, gate, () -> false, () -> T0 );
  }

  @After
  public void tearDown() throws Exception {
    keepAlive.close();
    SharedClockJobStore.setOffsetMs( 0 );
  }

  @Test
  @SuppressWarnings( "unchecked" )
  public void eventsHaveTheAgreedKindsNewestFirst() throws Exception {
    skipped.record( job, List.of( new Date( T0 ) ), SkippedRuns.MISSED, "b", T0 );
    skipped.record( job, List.of( new Date( T0 + 5_000 ) ), SkippedRuns.STILL_RUNNING, "a", T0 );
    skipped.record( job, List.of( new Date( T0 + 10_000 ) ), SkippedRuns.PAUSED, "a", T0 );
    List<Map<String, Object>> events = (List<Map<String, Object>>) status.events( job, 50 ).get( "events" );
    assertEquals( 3, events.size() );
    assertEquals( "SKIPPED_PAUSED", events.get( 0 ).get( "kind" ) );
    assertEquals( "SKIPPED_OVERLAP", events.get( 1 ).get( "kind" ) );
    assertEquals( "MISSED", events.get( 2 ).get( "kind" ) );
    assertEquals( T0, events.get( 2 ).get( "at" ) );
    assertEquals( "b", events.get( 2 ).get( "server" ) );
    assertTrue( events.get( 0 ).containsKey( "detail" ) );

    Map<String, Object> last = status.lastSkipped().get( job );
    assertEquals( "SKIPPED_PAUSED", last.get( "kind" ) );
    assertEquals( T0 + 10_000, last.get( "at" ) );
  }

  @Test
  @SuppressWarnings( "unchecked" )
  public void healthHasTheAgreedFields() throws Exception {
    version.check( gate.forReason( VersionCheck.REASON ) ); // b runs a newer version: this server holds
    clock.check( gate.forReason( "clock" ) );                // 6 s ahead: a warning
    pause.setPaused( true, "admin" );
    Map<String, Object> h = status.health();
    assertEquals( true, h.get( "clustered" ) );
    assertEquals( true, h.get( "pausedForAll" ) );
    assertEquals( "admin", h.get( "pausedBy" ) );
    assertEquals( T0, h.get( "pausedSince" ) );
    Map<String, Object> me = (Map<String, Object>) h.get( "thisServer" );
    assertEquals( "a", me.get( "name" ) );
    assertEquals( "WARN", me.get( "clockState" ) );
    assertTrue( Math.abs( (Long) me.get( "clockOffsetMs" ) - 6_000 ) < 1_000 );
    assertEquals( 5_000L, me.get( "clockWarnMs" ) );
    assertEquals( 7_500L, me.get( "clockStopMs" ) );
    assertEquals( false, me.get( "pickingUpRuns" ) );
    assertEquals( List.of( "VERSION", "PAUSED_FOR_ALL" ), me.get( "holdReasons" ) );
    assertEquals( true, me.get( "runsSchedules" ) );
    List<Map<String, Object>> servers = (List<Map<String, Object>>) h.get( "servers" );
    assertEquals( 1, servers.size() );
    assertEquals( "b", servers.get( 0 ).get( "name" ) );
    assertEquals( false, servers.get( 0 ).get( "sameVersion" ) );
  }

  /** CWBA-603: a server set not to run schedules says so, and that isn't listed as a hold. */
  @Test
  @SuppressWarnings( "unchecked" )
  public void aServerThatRunsNoSchedulesSaysSo() throws Exception {
    gate.forReason( RunSchedulesSwitch.REASON ).stopPickingUp();
    Map<String, Object> me = (Map<String, Object>) status.health().get( "thisServer" );
    assertEquals( false, me.get( "runsSchedules" ) );
    assertEquals( List.of(), me.get( "holdReasons" ) );
  }

  @Test
  public void notPausedHasNullByAndSince() {
    Map<String, Object> h = status.health();
    assertEquals( false, h.get( "pausedForAll" ) );
    assertTrue( h.containsKey( "pausedBy" ) );
    assertNull( h.get( "pausedBy" ) );
  }
}
