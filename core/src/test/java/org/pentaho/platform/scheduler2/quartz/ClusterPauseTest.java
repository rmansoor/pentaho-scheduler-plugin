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
import org.quartz.SimpleScheduleBuilder;
import org.quartz.Trigger;
import org.quartz.TriggerBuilder;

import java.sql.Connection;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.UUID;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

/** CWBA-604: pause and resume for every server sharing a schedule store. */
public class ClusterPauseTest {

  private static final long T0 = 1_766_400_000_000L;
  private JdbcDataSource ds;
  private Connection keepAlive;
  private long now = T0;

  /** One server: its scheduler behind its gate, as the listener wires it. */
  private final class Server {
    final List<String> calls = new ArrayList<>();
    boolean pickingUp = true;
    final PickupGate gate = new PickupGate( new ClockCheck.Runs() {
      @Override public boolean isPickingUp() {
        return pickingUp;
      }

      @Override public void stopPickingUp() {
        calls.add( "stop" );
        pickingUp = false;
      }

      @Override public void resumePickingUp() {
        calls.add( "resume" );
        pickingUp = true;
      }
    } );
    final ClusterPause pause = new ClusterPause( ds::getConnection, "QRTZ6_", "PentahoQuartzScheduler", () -> now );

    Server() {
      pause.attach( gate.forReason( ClusterPause.REASON ) );
    }
  }

  @Before
  public void setUp() throws Exception {
    ds = new JdbcDataSource();
    ds.setURL( "jdbc:h2:mem:cwba604-" + UUID.randomUUID() + ";DB_CLOSE_DELAY=-1" );
    keepAlive = ds.getConnection();
  }

  @After
  public void tearDown() throws Exception {
    keepAlive.close();
  }

  @Test
  public void aPauseOnOneServerReachesTheOthersAtTheirNextCheck() throws Exception {
    Server a = new Server();
    Server b = new Server();
    assertFalse( b.pause.check().paused ); // no table yet: not paused
    a.pause.setPaused( true, "admin" );
    assertEquals( "applied at once where it was set", List.of( "stop" ), a.calls );
    assertTrue( b.calls.isEmpty() );
    b.pause.check();
    assertEquals( List.of( "stop" ), b.calls );
    assertTrue( b.pause.isPaused() );
    assertEquals( "admin", b.pause.state().changedBy );

    b.pause.setPaused( false, "admin2" );
    a.pause.check();
    assertEquals( List.of( "stop", "resume" ), a.calls );
    assertEquals( List.of( "stop", "resume" ), b.calls );
  }

  @Test
  public void thePauseOutlivesARestart() throws Exception {
    new Server().pause.setPaused( true, "admin" );
    Server restarted = new Server();
    restarted.pickingUp = false; // as at start-up
    restarted.gate.beforeStart();
    restarted.pause.check();
    assertFalse( "held at start-up", restarted.gate.startIfFree() );
    new Server().pause.setPaused( false, "admin" );
    restarted.pause.check();
    assertEquals( "started when resumed", List.of( "resume" ), restarted.calls );
  }

  @Test
  public void resumingForAllServersDoesNotOverrideAClockHold() throws Exception {
    Server a = new Server();
    ClockCheck.Runs clock = a.gate.forReason( "clock" );
    a.pause.setPaused( true, "admin" );
    clock.stopPickingUp();
    a.pause.setPaused( false, "admin" );
    assertEquals( "still held by its clock", List.of( "stop" ), a.calls );
    clock.resumePickingUp();
    assertEquals( List.of( "stop", "resume" ), a.calls );
  }

  @Test
  public void dueTimesWhilePausedAreKnown() throws Exception {
    Server a = new Server();
    a.pause.setPaused( true, "admin" );
    assertTrue( a.pause.state().wasPausedAt( T0 + 1 ) );
    assertFalse( a.pause.state().wasPausedAt( T0 - 1 ) );
    now = T0 + 60_000;
    a.pause.setPaused( false, "admin" );
    assertTrue( a.pause.state().wasPausedAt( T0 + 30_000 ) );
    assertFalse( a.pause.state().wasPausedAt( T0 + 60_000 ) );
  }

  /** Acceptance: due times missed while paused are recorded as "paused for all servers", others as missed. */
  @Test
  public void missedDueTimesWhilePausedAreRecordedAsPaused() throws Exception {
    Server a = new Server();
    now = T0 + 20_000;
    a.pause.setPaused( true, "admin" ); // paused from T0 + 20 s
    now = T0 + 60_000;
    a.pause.setPaused( false, "admin" );
    JobKey job = new JobKey( "admin\tReport\t" + UUID.randomUUID(), "admin" );
    Trigger trigger = TriggerBuilder.newTrigger().withIdentity( job.getName(), job.getGroup() ).forJob( job )
      .startAt( new Date( T0 ) ).withSchedule( SimpleScheduleBuilder.repeatSecondlyForever( 10 ) ).build();
    ( (org.quartz.spi.OperableTrigger) trigger ).computeFirstFireTime( null );
    NoOverlapListener listener = new NoOverlapListener( ds::getConnection, "QRTZ6_", "PentahoQuartzScheduler", "a",
      () -> now );
    listener.setClusterPause( a.pause );
    listener.triggerMisfired( trigger ); // due T0, +10, ..., +50 missed
    List<SkippedRuns.Skipped> skipped = listener.skippedRuns().list( job, 20 );
    assertEquals( 6, skipped.size() );
    long paused = skipped.stream().filter( k -> SkippedRuns.PAUSED.equals( k.reason ) ).count();
    assertEquals( "T0 + 20, 30, 40, 50 s", 4, paused );
  }
}
