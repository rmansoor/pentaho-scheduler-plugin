/* Copyright (c) 2026 CrossWalk Data. All rights reserved. */
package org.pentaho.platform.scheduler2.quartz;

import org.h2.jdbcx.JdbcDataSource;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.pentaho.platform.util.ActionUtil;
import org.quartz.JobBuilder;
import org.quartz.JobDataMap;
import org.quartz.JobDetail;
import org.quartz.JobExecutionContext;
import org.quartz.JobExecutionException;
import org.quartz.JobKey;
import org.quartz.Trigger;

import java.sql.Connection;
import java.util.Date;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/** CWBA-504: a schedule's failed last run, and why, kept in the schedule store. */
public class LastRunFailuresTest {

  private static final long T0 = 1_766_400_000_000L;
  private final JobKey job = new JobKey( "suzy\tSales\t1", "suzy" );
  private JdbcDataSource ds;
  private Connection keepAlive;
  private long now = T0;
  private LastRunFailures failures;

  @Before
  public void setUp() throws Exception {
    ds = new JdbcDataSource();
    ds.setURL( "jdbc:h2:mem:cwba504-" + UUID.randomUUID() + ";DB_CLOSE_DELAY=-1" );
    keepAlive = ds.getConnection();
    failures = new LastRunFailures( ds::getConnection, "QRTZ6_", "S", () -> now );
  }

  @After
  public void tearDown() throws Exception {
    keepAlive.close();
  }

  private JobExecutionContext run( JobKey key, long fired, String reason, boolean again ) {
    JobExecutionContext c = mock( JobExecutionContext.class );
    JobDetail detail = JobBuilder.newJob( BlockingQuartzJob.class ).withIdentity( key ).build();
    when( c.getJobDetail() ).thenReturn( detail );
    when( c.getFireTime() ).thenReturn( new Date( fired ) );
    when( c.get( LastRunFailures.REASON ) ).thenReturn( reason );
    Trigger trigger = mock( Trigger.class );
    when( trigger.getNextFireTime() ).thenReturn( again ? new Date( fired + 60_000 ) : null );
    when( c.getTrigger() ).thenReturn( trigger );
    JobDataMap map = new JobDataMap();
    map.put( ActionUtil.QUARTZ_STREAMPROVIDER_INPUT_FILE, "/home/suzy/Sales.sreport" );
    when( c.getMergedJobDataMap() ).thenReturn( map );
    return c;
  }

  @Test
  public void aFailedRunIsKeptWithItsTimeAndReason() throws Exception {
    failures.jobWasExecuted( run( job, T0, "This data can't be opened.", true ), new JobExecutionException( "x" ) );
    Map<JobKey, LastRunFailures.Failure> all = failures.all();
    LastRunFailures.Failure f = all.get( job );
    assertEquals( T0, f.at );
    assertEquals( "This data can't be opened.", f.reason );
    assertFalse( f.once );
    assertEquals( "Sales", f.jobName );
    assertEquals( "/home/suzy/Sales.sreport", f.inputFile );
  }

  @Test
  public void theNextFailureReplacesIt() throws Exception {
    failures.jobWasExecuted( run( job, T0, "First.", true ), new JobExecutionException( "x" ) );
    failures.jobWasExecuted( run( job, T0 + 60_000, null, true ), new JobExecutionException( "x" ) );
    assertEquals( 1, failures.all().size() );
    LastRunFailures.Failure f = failures.all().get( job );
    assertEquals( T0 + 60_000, f.at );
    assertNull( f.reason );
  }

  @Test
  public void theNextRunThatWorksTakesItAway() throws Exception {
    failures.jobWasExecuted( run( job, T0, "Why.", true ), new JobExecutionException( "x" ) );
    failures.jobWasExecuted( run( job, T0 + 60_000, null, true ), null );
    assertTrue( failures.all().isEmpty() );
  }

  @Test
  public void aRunPutBackForLaterKeepsTheLastFailure() throws Exception {
    failures.jobWasExecuted( run( job, T0, "Why.", true ), new JobExecutionException( "x" ) );
    JobExecutionContext later = run( job, T0 + 60_000, null, true );
    when( later.get( PerPersonRuns.DEFERRED ) ).thenReturn( Boolean.TRUE );
    failures.jobWasExecuted( later, null );
    assertEquals( T0, failures.all().get( job ).at );
  }

  @Test
  public void aPutBackRunsFailureIsNotedOnTheScheduleItCameFrom() throws Exception {
    // CWBA-713: the one-time job a run was put back as (CWBA-482) stands for the schedule
    JobKey putBack = new JobKey( "suzy\tSales\t7", "suzy" );
    JobExecutionContext run = run( putBack, T0, "Why.", false );
    run.getMergedJobDataMap().put( PerPersonRuns.RETRY_OF, job.getName() );
    failures.jobWasExecuted( run, new JobExecutionException( "x" ) );
    Map<JobKey, LastRunFailures.Failure> all = failures.all();
    assertEquals( 1, all.size() );
    LastRunFailures.Failure f = all.get( job );
    assertEquals( "Why.", f.reason );
    assertFalse( "the schedule runs again", f.once );

    JobExecutionContext worked = run( putBack, T0 + 60_000, null, false );
    worked.getMergedJobDataMap().put( PerPersonRuns.RETRY_OF, job.getName() );
    failures.jobWasExecuted( worked, null );
    assertTrue( failures.all().isEmpty() );
  }

  @Test
  public void theRetryOfAFailedRunIsNotedOnItsScheduleNotAsAOneTimeSchedule() throws Exception {
    // CWBA-1013: Run now on a daily schedule fails; the scheduler's retry (a one-time job under the same name) fails too
    failures.jobWasExecuted( run( job, T0, "First.", true ), new JobExecutionException( "x" ) );
    JobKey retry = new JobKey( "suzy\tSales\t8", "suzy" );
    JobExecutionContext run = run( retry, T0 + 100, "Again.", false );
    run.getMergedJobDataMap().put( QuartzScheduler.RESERVEDMAPKEY_RESTART_FLAG, Boolean.TRUE );
    run.getMergedJobDataMap().put( PerPersonRuns.RETRY_OF, job.getName() );
    run.getMergedJobDataMap().put( LastRunFailures.RETRY_ONCE, "false" );
    failures.jobWasExecuted( run, new JobExecutionException( "x" ) );

    Map<JobKey, LastRunFailures.Failure> all = failures.all();
    assertEquals( 1, all.size() );
    assertEquals( "Again.", all.get( job ).reason );
    assertFalse( all.get( job ).once );
    assertTrue( failures.once().isEmpty() );
  }

  @Test
  public void theFailedRetryOfAOneTimeScheduleIsListedOnceUnderIt() throws Exception {
    failures.jobWasExecuted( run( job, T0, "First.", false ), new JobExecutionException( "x" ) );
    JobExecutionContext run = run( new JobKey( "suzy\tSales\t8", "suzy" ), T0 + 100, "Again.", false );
    run.getMergedJobDataMap().put( PerPersonRuns.RETRY_OF, job.getName() );
    run.getMergedJobDataMap().put( LastRunFailures.RETRY_ONCE, "true" );
    failures.jobWasExecuted( run, new JobExecutionException( "x" ) );

    assertEquals( 1, failures.once().size() );
    assertEquals( job, failures.once().get( 0 ).job );
  }

  @Test
  public void runNowOnAScheduleThatRunsAgainIsNotAOneTimeFailure() throws Exception {
    // the manual trigger of Run now never fires again, but the schedule's own trigger does
    JobExecutionContext run = run( job, T0, "Why.", false );
    org.quartz.Scheduler quartz = mock( org.quartz.Scheduler.class );
    Trigger daily = mock( Trigger.class );
    when( daily.getKey() ).thenReturn( new org.quartz.TriggerKey( "daily", "suzy" ) );
    when( daily.getNextFireTime() ).thenReturn( new Date( T0 + 86_400_000L ) );
    Trigger manual = run.getTrigger();
    when( manual.getKey() ).thenReturn( new org.quartz.TriggerKey( "MT_1", "suzy" ) );
    doReturn( java.util.Arrays.asList( manual, daily ) ).when( quartz ).getTriggersOfJob( job );
    when( run.getScheduler() ).thenReturn( quartz );

    assertFalse( LastRunFailures.wontRunAgain( run ) );
    failures.jobWasExecuted( run, new JobExecutionException( "x" ) );
    assertTrue( failures.once().isEmpty() );
  }

  @Test
  public void aRunThatWorksBeforeAnyFailureNeedsNoTable() throws Exception {
    failures.jobWasExecuted( run( job, T0, null, true ), null );
    assertTrue( failures.all().isEmpty() );
  }

  @Test
  public void deletingTheScheduleTakesItAway() throws Exception {
    failures.jobWasExecuted( run( job, T0, "Why.", true ), new JobExecutionException( "x" ) );
    failures.forget( job );
    assertTrue( failures.all().isEmpty() );
  }

  @Test
  public void aOneTimeScheduleThatFailedStaysUntilItIsOld() throws Exception {
    JobKey once = new JobKey( "suzy\tOnce\t2", "suzy" );
    failures.jobWasExecuted( run( once, T0, "Why.", false ), new JobExecutionException( "x" ) );
    failures.jobWasExecuted( run( job, T0, "Why.", true ), new JobExecutionException( "x" ) );
    List<LastRunFailures.Failure> list = failures.once();
    assertEquals( 1, list.size() );
    assertEquals( once, list.get( 0 ).job );
    assertTrue( list.get( 0 ).once );

    now = T0 + ( LastRunFailures.KEEP_DAYS + 1 ) * 86_400_000L;
    failures.jobWasExecuted( run( new JobKey( "bob\tB\t3", "bob" ), now, null, true ), new JobExecutionException( "x" ) );
    assertTrue( failures.once().isEmpty() );
    // a schedule that still runs keeps its row however old
    assertTrue( failures.all().containsKey( job ) );
  }

  @Test
  public void aTechnicalReasonIsNotKept() throws Exception {
    failures.jobWasExecuted( run( job, T0, "java.sql.SQLException: SELECT a FROM t", true ), new JobExecutionException( "x" ) );
    assertNull( failures.all().get( job ).reason );
  }

  @Test
  public void aStoreThatCantBeReachedNeverFailsTheRun() {
    LastRunFailures broken = new LastRunFailures( () -> {
      throw new java.sql.SQLException( "down" );
    }, "QRTZ6_", "S", () -> now );
    broken.jobWasExecuted( run( job, T0, "Why.", true ), new JobExecutionException( "x" ) );
    broken.jobWasExecuted( run( job, T0, null, true ), null );
  }
}
