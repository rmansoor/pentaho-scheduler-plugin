/* Copyright (c) 2026 CrossWalk Data. All rights reserved. */
package org.pentaho.platform.scheduler2.quartz;

import org.h2.jdbcx.JdbcDataSource;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.quartz.JobBuilder;
import org.quartz.JobDataMap;
import org.quartz.JobDetail;
import org.quartz.JobExecutionContext;
import org.quartz.JobExecutionException;
import org.quartz.JobKey;
import org.quartz.Scheduler;
import org.quartz.SchedulerFactory;
import org.quartz.SimpleScheduleBuilder;
import org.quartz.Trigger;
import org.quartz.TriggerBuilder;
import org.quartz.impl.StdSchedulerFactory;

import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Proxy;
import java.sql.Connection;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.UUID;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/** CWBA-606: the run journal, cut-off runs that run again, and runs that had finished just before. */
public class RunJournalTest {

  private static final long T0 = 1_766_400_000_000L;
  private final JobKey job = new JobKey( "suzy\tReport\t1", "suzy" );
  private JdbcDataSource ds;
  private Connection keepAlive;
  private long now = T0;
  private Trigger trigger;

  @Before
  public void setUp() throws Exception {
    ds = new JdbcDataSource();
    ds.setURL( "jdbc:h2:mem:cwba606-" + UUID.randomUUID() + ";DB_CLOSE_DELAY=-1" );
    keepAlive = ds.getConnection();
    try ( Statement s = keepAlive.createStatement() ) {
      s.execute( "CREATE TABLE QRTZ6_SCHEDULER_STATE (SCHED_NAME VARCHAR(120) NOT NULL, INSTANCE_NAME VARCHAR(200) NOT"
        + " NULL, LAST_CHECKIN_TIME BIGINT NOT NULL, CHECKIN_INTERVAL BIGINT NOT NULL,"
        + " PRIMARY KEY (SCHED_NAME, INSTANCE_NAME))" );
      s.execute( "CREATE TABLE QRTZ6_FIRED_TRIGGERS (SCHED_NAME VARCHAR(120) NOT NULL, ENTRY_ID VARCHAR(95) NOT NULL,"
        + " TRIGGER_NAME VARCHAR(200) NOT NULL, TRIGGER_GROUP VARCHAR(200) NOT NULL, INSTANCE_NAME VARCHAR(200) NOT NULL,"
        + " FIRED_TIME BIGINT NOT NULL, SCHED_TIME BIGINT NOT NULL, PRIORITY INTEGER NOT NULL, STATE VARCHAR(16) NOT"
        + " NULL, JOB_NAME VARCHAR(200), JOB_GROUP VARCHAR(200), IS_NONCONCURRENT BOOLEAN, REQUESTS_RECOVERY BOOLEAN,"
        + " PRIMARY KEY (SCHED_NAME, ENTRY_ID))" );
    }
    trigger = TriggerBuilder.newTrigger().withIdentity( job.getName(), job.getGroup() ).forJob( job )
      .startAt( new Date( T0 ) ).withSchedule( SimpleScheduleBuilder.repeatSecondlyForever( 5 ) ).build();
  }

  @After
  public void tearDown() throws Exception {
    keepAlive.close();
  }

  private RunJournal server( String id ) {
    return new RunJournal( ds::getConnection, "QRTZ6_", "PentahoQuartzScheduler", id, () -> now );
  }

  private JobExecutionContext run( long due, boolean recovering, long originalDue ) {
    JobExecutionContext c = mock( JobExecutionContext.class );
    JobDetail detail = JobBuilder.newJob( BlockingQuartzJob.class ).withIdentity( job ).build();
    when( c.getJobDetail() ).thenReturn( detail );
    when( c.getScheduledFireTime() ).thenReturn( new Date( due ) );
    when( c.isRecovering() ).thenReturn( recovering );
    when( c.getFireInstanceId() ).thenReturn( "f" + due );
    JobDataMap map = new JobDataMap();
    if ( recovering ) {
      // as Quartz sets them: when the original run fired (a little after it was due), and when it was due
      map.put( Scheduler.FAILED_JOB_ORIGINAL_TRIGGER_FIRETIME_IN_MILLISECONDS, String.valueOf( originalDue + 17 ) );
      map.put( Scheduler.FAILED_JOB_ORIGINAL_TRIGGER_SCHEDULED_FIRETIME_IN_MILLISECONDS, String.valueOf( originalDue ) );
    }
    when( c.getMergedJobDataMap() ).thenReturn( map );
    return c;
  }

  @Test
  public void eachRunIsWrittenWithItsServerAndOutcome() throws Exception {
    RunJournal a = server( "a" );
    JobExecutionContext ok = run( T0, false, 0 );
    a.jobToBeExecuted( ok );
    assertEquals( RunJournal.RUNNING, a.find( job, T0 ).state );
    now += 2_000;
    a.jobWasExecuted( ok, null );
    RunJournal.Run r = a.find( job, T0 );
    assertEquals( RunJournal.DONE, r.state );
    assertEquals( "a", r.server );
    assertEquals( T0 + 2_000, r.ended.getTime() );

    JobExecutionContext bad = run( T0 + 5_000, false, 0 );
    a.jobToBeExecuted( bad );
    a.jobWasExecuted( bad, new JobExecutionException( "boom" ) );
    assertEquals( RunJournal.FAILED, a.find( job, T0 + 5_000 ).state );
  }

  @Test
  @SuppressWarnings( "unchecked" )
  public void aSingleServerKeepsItsRunsForTheHistory() throws Exception {
    // CWBA-1012: a single server's store has none of the cluster's tables; the journal makes its own and the History
    // lists its runs, saying skipped runs aren't recorded
    JdbcDataSource single = new JdbcDataSource();
    single.setURL( "jdbc:h2:mem:cwba1012-" + java.util.UUID.randomUUID() + ";DB_CLOSE_DELAY=-1" );
    try ( Connection open = single.getConnection() ) {
      RunJournal journal = new RunJournal( single::getConnection, "QRTZ5_", "PentahoQuartzScheduler", "NON_CLUSTERED",
        () -> now );
      Map<String, Object> none = SharedStoreStatus.runEvents( journal, job, 50 );
      assertEquals( Boolean.FALSE, none.get( "skippedRecorded" ) );
      assertTrue( ( (List<Map<String, Object>>) none.get( "events" ) ).isEmpty() );

      JobExecutionContext ok = run( T0, false, 0 );
      journal.jobToBeExecuted( ok );
      journal.jobWasExecuted( ok, null );
      JobExecutionContext bad = run( T0 + 5_000, false, 0 );
      journal.jobToBeExecuted( bad );
      journal.jobWasExecuted( bad, new JobExecutionException( "boom" ) );

      Map<String, Object> body = SharedStoreStatus.runEvents( journal, job, 50 );
      List<Map<String, Object>> events = (List<Map<String, Object>>) body.get( "events" );
      assertEquals( 2, events.size() );
      assertEquals( T0 + 5_000, events.get( 0 ).get( "at" ) );
      assertEquals( SharedStoreStatus.RAN, events.get( 0 ).get( "kind" ) );
      assertEquals( RunJournal.FAILED, events.get( 0 ).get( "detail" ) );
      assertEquals( RunJournal.DONE, events.get( 1 ).get( "detail" ) );
      assertEquals( "NON_CLUSTERED", events.get( 1 ).get( "server" ) );
      assertEquals( Boolean.FALSE, body.get( "skippedRecorded" ) );
      assertEquals( 1, ( (List<?>) SharedStoreStatus.runEvents( journal, job, 1 ).get( "events" ) ).size() );
    }
  }

  @Test
  public void aRunPutBackForLaterIsWrittenAsWaitingAndNotRunAgain() throws Exception {
    // CWBA-713: its owner already had their limit of background runs going (CWBA-482)
    RunJournal a = server( "a" );
    JobExecutionContext waiting = run( T0, false, 0 );
    when( waiting.get( PerPersonRuns.DEFERRED ) ).thenReturn( Boolean.TRUE );
    a.jobToBeExecuted( waiting );
    a.jobWasExecuted( waiting, null );
    assertEquals( RunJournal.WAITING, a.find( job, T0 ).state );

    RunJournal b = server( "b" );
    assertTrue( "its later run is a job of its own", b.finished( run( T0 + 18_000, true, T0 ) ) );
  }

  /** Spike CWBA-600 test 2: a run that finished 1 ms before its server was killed was run again. */
  @Test
  public void aRunThatHadFinishedIsNotRunAgain() throws Exception {
    RunJournal a = server( "a" );
    JobExecutionContext original = run( T0, false, 0 );
    a.jobToBeExecuted( original );
    a.jobWasExecuted( original, null ); // ... and server a dies before Quartz deletes its fired-trigger row

    RunJournal b = server( "b" );
    NoOverlapListener listener = new NoOverlapListener( ds::getConnection, "QRTZ6_", "PentahoQuartzScheduler", "b",
      () -> now );
    listener.setRunJournal( b );
    now = T0 + 18_000;
    assertTrue( "vetoed", listener.vetoJobExecution( trigger, run( now, true, T0 ) ) );
    assertTrue( "not recorded as skipped", listener.skippedRuns().list( job, 10 ).isEmpty() );
  }

  @Test
  public void aCutOffRunRunsAgainAndSaysWhereItWasCutOff() throws Exception {
    RunJournal a = server( "a" );
    a.jobToBeExecuted( run( T0, false, 0 ) ); // server a dies mid-run

    RunJournal b = server( "b" );
    NoOverlapListener listener = new NoOverlapListener( ds::getConnection, "QRTZ6_", "PentahoQuartzScheduler", "b",
      () -> now );
    listener.setRunJournal( b );
    now = T0 + 18_000;
    JobExecutionContext again = run( now, true, T0 );
    assertFalse( listener.vetoJobExecution( trigger, again ) );
    b.jobToBeExecuted( again );
    b.jobWasExecuted( again, null );
    RunJournal.Run r = b.find( job, T0 );
    assertEquals( RunJournal.DONE, r.state );
    assertEquals( "b", r.server );
    assertEquals( "a", r.interruptedOn );
  }

  @Test
  public void runsLeftRunningOnAStoppedServerAreMarkedInterrupted() throws Exception {
    server( "a" ).jobToBeExecuted( run( T0, false, 0 ) );
    server( "c" ).jobToBeExecuted( run( T0 + 5_000, false, 0 ) );
    try ( Statement s = keepAlive.createStatement() ) {
      s.execute( "INSERT INTO QRTZ6_SCHEDULER_STATE VALUES ('PentahoQuartzScheduler', 'a', " + T0 + ", 7500)" );
    }
    now = T0 + 60_000;
    try ( Statement s = keepAlive.createStatement() ) { // c is alive, a stopped at T0
      s.execute( "INSERT INTO QRTZ6_SCHEDULER_STATE VALUES ('PentahoQuartzScheduler', 'c', " + now + ", 7500)" );
    }
    assertEquals( 1, server( "b" ).markInterrupted( 7_500 ) );
    assertEquals( RunJournal.INTERRUPTED, server( "b" ).find( job, T0 ).state );
    assertEquals( RunJournal.RUNNING, server( "b" ).find( job, T0 + 5_000 ).state );
  }

  @Test
  public void aQueuedRunLeftRunningIsTheQueuesToGiveBackNotMarkedInterrupted() throws Exception {
    server( "a" ).jobToBeExecuted( run( T0, false, 0 ) );
    try ( Statement s = keepAlive.createStatement() ) {
      s.execute( "INSERT INTO QRTZ6_SCHEDULER_STATE VALUES ('PentahoQuartzScheduler', 'a', " + T0 + ", 7500)" );
      s.execute( "CREATE TABLE QRTZ6_HELIX_RUN_QUEUE (SCHED_NAME VARCHAR(120), JOB_NAME VARCHAR(200),"
        + " JOB_GROUP VARCHAR(200), DUE_TIME BIGINT)" );
      s.execute( "INSERT INTO QRTZ6_HELIX_RUN_QUEUE VALUES ('PentahoQuartzScheduler', '" + job.getName() + "', '"
        + job.getGroup() + "', " + T0 + ")" );
    }
    now = T0 + 60_000;
    RunJournal b = server( "b" );
    b.setQueueTable( "QRTZ6_HELIX_RUN_QUEUE" );
    assertEquals( 0, b.markInterrupted( 7_500 ) );
    assertEquals( RunJournal.RUNNING, b.find( job, T0 ).state );

    // the queue runs it again on c: the journal shows where it was cut off
    JobExecutionContext again = run( T0, false, 0 );
    org.mockito.Mockito.when( again.get( RunQueue.INTERRUPTED_ON ) ).thenReturn( "a" );
    server( "c" ).jobToBeExecuted( again );
    RunJournal.Run r = b.find( job, T0 );
    assertEquals( "c", r.server );
    assertEquals( "a", r.interruptedOn );
  }

  @Test
  @SuppressWarnings( "unchecked" )
  public void runsShowInTheScheduleEvents() throws Exception {
    RunJournal a = server( "a" );
    JobExecutionContext first = run( T0, false, 0 );
    a.jobToBeExecuted( first );
    a.jobWasExecuted( first, null );
    a.jobToBeExecuted( run( T0 + 5_000, false, 0 ) );
    RunJournal b = server( "b" );
    now = T0 + 30_000;
    JobExecutionContext again = run( now, true, T0 + 5_000 );
    b.jobToBeExecuted( again );
    b.jobWasExecuted( again, null );
    SkippedRuns skipped = new SkippedRuns( ds::getConnection, "QRTZ6_", "PentahoQuartzScheduler" );
    skipped.record( job, List.of( new Date( T0 + 10_000 ) ), SkippedRuns.STILL_RUNNING, "a", now );
    SharedStoreStatus status = new SharedStoreStatus( "b", null, null, skipped, b, null, null, () -> true,
      () -> now );
    List<Map<String, Object>> events = (List<Map<String, Object>>) status.events( job, 50 ).get( "events" );
    assertEquals( 3, events.size() );
    assertEquals( "SKIPPED_OVERLAP", events.get( 0 ).get( "kind" ) );
    assertEquals( "RECOVERED", events.get( 1 ).get( "kind" ) );
    assertEquals( "b", events.get( 1 ).get( "server" ) );
    assertEquals( "a", events.get( 1 ).get( "detail" ) );
    assertEquals( "RAN", events.get( 2 ).get( "kind" ) );
    assertEquals( "DONE", events.get( 2 ).get( "detail" ) );
  }

  @Test
  public void schedulesMadeBeforeAskQuartzToRunCutOffRunsAgain() throws Exception {
    Properties p = new Properties();
    p.put( "org.quartz.scheduler.instanceName", "cwba606-" + UUID.randomUUID() );
    p.put( "org.quartz.threadPool.threadCount", "1" );
    p.put( "org.quartz.jobStore.class", "org.quartz.simpl.RAMJobStore" );
    Scheduler real = new StdSchedulerFactory( p ).getScheduler();
    try {
      JobDetail old = JobBuilder.newJob( BlockingQuartzJob.class ).withIdentity( job ).usingJobData( "k", "v" ).build();
      real.scheduleJob( old, trigger );
      SchedulerFactory factory = mock( SchedulerFactory.class );
      when( factory.getScheduler() ).thenReturn( real );
      QuartzScheduler quartzScheduler = new QuartzScheduler();
      quartzScheduler.setQuartzSchedulerFactory( factory );
      assertEquals( 1, quartzScheduler.requestRecoveryForAll() );
      JobDetail now = real.getJobDetail( job );
      assertTrue( now.requestsRecovery() );
      assertEquals( "v", now.getJobDataMap().get( "k" ) );
      assertEquals( "the schedule is kept", 1, real.getTriggersOfJob( job ).size() );
      assertEquals( "once", 0, quartzScheduler.requestRecoveryForAll() );
    } finally {
      real.shutdown();
    }
  }

  @Test
  public void aRunNotRunAgainHasNoOriginalDueTime() {
    assertEquals( T0, RunJournal.dueTime( run( T0, false, 0 ) ) );
    assertEquals( T0 - 5_000, RunJournal.dueTime( run( T0, true, T0 - 5_000 ) ) );
  }

  /** CWBA-698: two servers marking at once: each interrupted run is reported once, by the server that moved it. */
  @Test
  public void anInterruptedRunIsReportedByExactlyOneServer() throws Exception {
    server( "a" ).jobToBeExecuted( run( T0, false, 0 ) );
    now = T0 + 60_000;
    try ( Statement s = keepAlive.createStatement() ) { // a stopped at T0
      s.execute( "INSERT INTO QRTZ6_SCHEDULER_STATE VALUES ('PentahoQuartzScheduler', 'a', " + T0 + ", 7500)" );
    }
    List<RunJournal.Run> byB = new ArrayList<>();
    List<RunJournal.Run> byC = new ArrayList<>();
    RunJournal c = server( "c" );
    c.setOnInterrupted( byC::add );
    // b has read the run as RUNNING; c marks it before b's own update
    boolean[] raced = { false };
    RunJournal b = new RunJournal( () -> beforeUpdate( ds.getConnection(), () -> {
      if ( !raced[ 0 ] ) {
        raced[ 0 ] = true;
        c.markInterrupted( 7_500 );
      }
    } ), "QRTZ6_", "PentahoQuartzScheduler", "b", () -> now );
    b.setOnInterrupted( byB::add );

    assertEquals( 0, b.markInterrupted( 7_500 ) );
    assertTrue( raced[ 0 ] );
    assertEquals( 0, byB.size() );
    assertEquals( 1, byC.size() );
    RunJournal.Run reported = byC.get( 0 );
    assertEquals( job, reported.job );
    assertEquals( T0, reported.due.getTime() );
    assertEquals( "a", reported.server );
    assertEquals( RunJournal.INTERRUPTED, reported.state );
    // later rounds report nothing more
    assertEquals( 0, c.markInterrupted( 7_500 ) );
    assertEquals( 1, byC.size() );
  }

  /** CWBA-698: a listener that throws doesn't stop the others being reported. */
  @Test
  public void aFailingReportDoesNotStopTheOthers() throws Exception {
    server( "a" ).jobToBeExecuted( run( T0, false, 0 ) );
    server( "a" ).jobToBeExecuted( run( T0 + 5_000, false, 0 ) );
    now = T0 + 60_000;
    try ( Statement s = keepAlive.createStatement() ) {
      s.execute( "INSERT INTO QRTZ6_SCHEDULER_STATE VALUES ('PentahoQuartzScheduler', 'a', " + T0 + ", 7500)" );
    }
    List<RunJournal.Run> seen = new ArrayList<>();
    RunJournal b = server( "b" );
    b.setOnInterrupted( r -> {
      seen.add( r );
      throw new IllegalStateException( "mail down" );
    } );
    assertEquals( 2, b.markInterrupted( 7_500 ) );
    assertEquals( 2, seen.size() );
  }

  /** A connection that runs {@code hook} before preparing the UPDATE that marks a run interrupted. */
  private static Connection beforeUpdate( Connection real, SqlHook hook ) {
    return (Connection) Proxy.newProxyInstance( RunJournalTest.class.getClassLoader(),
      new Class<?>[] { Connection.class }, ( proxy, method, args ) -> {
        if ( "prepareStatement".equals( method.getName() ) && args != null && args[ 0 ] instanceof String
          && ( (String) args[ 0 ] ).startsWith( "UPDATE" ) && ( (String) args[ 0 ] ).contains( RunJournal.INTERRUPTED ) ) {
          hook.run();
        }
        try {
          return method.invoke( real, args );
        } catch ( InvocationTargetException e ) {
          throw e.getCause();
        }
      } );
  }

  private interface SqlHook {
    void run() throws Exception;
  }
}
