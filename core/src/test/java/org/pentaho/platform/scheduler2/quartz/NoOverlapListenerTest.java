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
import org.quartz.JobExecutionContext;
import org.quartz.JobKey;
import org.quartz.SimpleScheduleBuilder;
import org.quartz.Trigger;
import org.quartz.TriggerBuilder;

import java.sql.Connection;
import java.sql.Statement;
import java.util.Date;
import java.util.List;
import java.util.UUID;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/** CWBA-691: no overlapping runs of a schedule on a shared store, and every skipped due time recorded. */
public class NoOverlapListenerTest {

  private static final long T0 = 1_766_400_000_000L;
  private final JobKey job = new JobKey( "admin\tReport\t" + UUID.randomUUID(), "admin" );
  private JdbcDataSource ds;
  private Connection keepAlive;
  private long now = T0;
  private Trigger trigger;

  @Before
  public void setUp() throws Exception {
    ds = new JdbcDataSource();
    ds.setURL( "jdbc:h2:mem:cwba691-" + UUID.randomUUID() + ";DB_CLOSE_DELAY=-1" );
    keepAlive = ds.getConnection();
    try ( Statement s = keepAlive.createStatement() ) {
      s.execute( "CREATE TABLE QRTZ6_FIRED_TRIGGERS (SCHED_NAME VARCHAR(120) NOT NULL, ENTRY_ID VARCHAR(95) NOT NULL,"
        + " TRIGGER_NAME VARCHAR(200) NOT NULL, TRIGGER_GROUP VARCHAR(200) NOT NULL, INSTANCE_NAME VARCHAR(200) NOT NULL,"
        + " FIRED_TIME BIGINT NOT NULL, SCHED_TIME BIGINT NOT NULL, PRIORITY INTEGER NOT NULL, STATE VARCHAR(16) NOT"
        + " NULL, JOB_NAME VARCHAR(200), JOB_GROUP VARCHAR(200), IS_NONCONCURRENT BOOLEAN, REQUESTS_RECOVERY BOOLEAN,"
        + " PRIMARY KEY (SCHED_NAME, ENTRY_ID))" );
    }
    trigger = TriggerBuilder.newTrigger().withIdentity( job.getName(), job.getGroup() ).forJob( job )
      .startAt( new Date( T0 ) ).withSchedule( SimpleScheduleBuilder.repeatSecondlyForever( 5 ) ).build();
    ( (org.quartz.spi.OperableTrigger) trigger ).computeFirstFireTime( null ); // as the store has it
  }

  @After
  public void tearDown() throws Exception {
    keepAlive.close();
  }

  private NoOverlapListener server( String id ) {
    return new NoOverlapListener( ds::getConnection, "QRTZ6_", "PentahoQuartzScheduler", id, () -> now );
  }

  private void fired( String entry, String server, long due, String state ) throws Exception {
    try ( Statement s = keepAlive.createStatement() ) {
      s.execute( "INSERT INTO QRTZ6_FIRED_TRIGGERS VALUES ('PentahoQuartzScheduler', '" + entry + "', '"
        + job.getName() + "', 'admin', '" + server + "', " + due + ", " + due + ", 5, '" + state + "', '"
        + job.getName() + "', 'admin', FALSE, FALSE)" );
    }
  }

  private JobExecutionContext firing( String entry, long due ) {
    JobExecutionContext c = mock( JobExecutionContext.class );
    when( c.getFireInstanceId() ).thenReturn( entry );
    when( c.getScheduledFireTime() ).thenReturn( new Date( due ) );
    return c;
  }

  @Test
  public void aScheduleRunsWhenNothingElseOfItIsGoing() throws Exception {
    fired( "b1", "b", T0, "EXECUTING" );
    assertFalse( server( "b" ).vetoJobExecution( trigger, firing( "b1", T0 ) ) );
    assertTrue( server( "b" ).skippedRuns().list( job, 10 ).isEmpty() );
  }

  /** Spike CWBA-600 test 4: 12 s runs every 5 s. The run due at 5 s finds the one due at 0 s still going. */
  @Test
  public void aDueTimeWhileThePreviousRunIsGoingOnAnotherServerIsSkippedAndRecorded() throws Exception {
    fired( "a1", "a", T0, "EXECUTING" );
    fired( "b1", "b", T0 + 5_000, "EXECUTING" );
    now = T0 + 5_010;
    assertTrue( server( "b" ).vetoJobExecution( trigger, firing( "b1", T0 + 5_000 ) ) );
    List<SkippedRuns.Skipped> skipped = server( "c" ).skippedRuns().list( job, 10 );
    assertEquals( 1, skipped.size() );
    assertEquals( T0 + 5_000, skipped.get( 0 ).due.getTime() );
    assertEquals( SkippedRuns.STILL_RUNNING, skipped.get( 0 ).reason );
    assertEquals( "b", skipped.get( 0 ).server );
    // the older run is never the one skipped
    assertFalse( server( "a" ).vetoJobExecution( trigger, firing( "a1", T0 ) ) );
  }

  @Test
  public void twoRunsDueAtTheSameTimeSkipExactlyOne() throws Exception {
    fired( "a1", "a", T0, "EXECUTING" );
    fired( "b1", "b", T0, "EXECUTING" );
    assertFalse( server( "a" ).vetoJobExecution( trigger, firing( "a1", T0 ) ) );
    assertTrue( server( "b" ).vetoJobExecution( trigger, firing( "b1", T0 ) ) );
  }

  @Test
  public void aRunOnlyAcquiredOrOfAnotherScheduleDoesNotCount() throws Exception {
    fired( "a1", "a", T0, "ACQUIRED" );
    try ( Statement s = keepAlive.createStatement() ) {
      s.execute( "INSERT INTO QRTZ6_FIRED_TRIGGERS VALUES ('PentahoQuartzScheduler', 'a2', 'other', 'admin', 'a', "
        + T0 + ", " + T0 + ", 5, 'EXECUTING', 'other', 'admin', FALSE, FALSE)" );
    }
    fired( "b1", "b", T0 + 5_000, "EXECUTING" );
    assertFalse( server( "b" ).vetoJobExecution( trigger, firing( "b1", T0 + 5_000 ) ) );
  }

  /** Spike CWBA-600 test 3: all servers down 90 s; Quartz reports one misfire, each due time is recorded. */
  @Test
  public void everyDueTimeMissedWhileNoServerRanIsRecorded() throws Exception {
    now = T0 + 90_000;
    NoOverlapListener a = server( "a" );
    a.triggerMisfired( trigger ); // its next fire time is still the first missed one: T0
    List<SkippedRuns.Skipped> missed = a.skippedRuns().list( job, 100 );
    assertEquals( 18, missed.size() ); // T0, T0 + 5 s, ..., T0 + 85 s
    assertEquals( T0 + 85_000, missed.get( 0 ).due.getTime() );
    assertEquals( SkippedRuns.MISSED, missed.get( 17 ).reason );
    server( "b" ).triggerMisfired( trigger ); // reported twice: recorded once
    assertEquals( 18, a.skippedRuns().list( job, 100 ).size() );
  }

  @Test
  public void recordsOlderThanThirtyDaysAreDropped() throws Exception {
    NoOverlapListener a = server( "a" );
    a.skippedRuns().record( job, List.of( new Date( T0 ) ), SkippedRuns.STILL_RUNNING, "a", T0 );
    now = T0 + 31L * 86_400_000L;
    a.skippedRuns().record( job, List.of( new Date( now ) ), SkippedRuns.STILL_RUNNING, "a", now );
    List<SkippedRuns.Skipped> left = a.skippedRuns().list( job, 10 );
    assertEquals( 1, left.size() );
    assertEquals( now, left.get( 0 ).due.getTime() );
  }

  @Test
  public void withoutAStoreTheRunGoesAhead() {
    NoOverlapListener broken = new NoOverlapListener( () -> {
      throw new java.sql.SQLException( "down" );
    }, "QRTZ6_", "PentahoQuartzScheduler", "a", () -> now );
    assertFalse( broken.vetoJobExecution( trigger, firing( "a1", T0 ) ) );
  }
}
