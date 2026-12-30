// SPDX-FileCopyrightText: 2026 CrossWalk Data
// SPDX-License-Identifier: LicenseRef-CrossWalk-Proprietary

package org.pentaho.platform.scheduler2.quartz;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.pentaho.platform.engine.core.system.Engines.Engine;
import org.pentaho.platform.util.ActionUtil;
import org.quartz.CronScheduleBuilder;
import org.quartz.Job;
import org.quartz.JobBuilder;
import org.quartz.JobDataMap;
import org.quartz.JobDetail;
import org.quartz.JobExecutionContext;
import org.quartz.JobKey;
import org.quartz.Scheduler;
import org.quartz.SimpleScheduleBuilder;
import org.quartz.Trigger;
import org.quartz.TriggerBuilder;
import org.quartz.TriggerKey;
import org.quartz.impl.StdSchedulerFactory;

import java.util.Date;
import java.util.EnumSet;
import java.util.Properties;
import java.util.Set;
import java.util.concurrent.atomic.AtomicLong;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/** CWBA-1032: schedules of a missing engine plugin are paused, never failing, and resume when it is back. */
public class EnginePauseTest {

  public static class NoOp implements Job {
    @Override
    public void execute( JobExecutionContext context ) {
      // never run: the scheduler isn't started
    }
  }

  private static final long HOUR = 3_600_000L;
  private static final long T0 = 1_800_000_000_000L; // a fixed "now"

  private Scheduler quartz;
  private final Set<Engine> installed = EnumSet.allOf( Engine.class );
  private final AtomicLong now = new AtomicLong( T0 );
  private EnginePause engines;

  @Before
  public void setUp() throws Exception {
    Properties p = new Properties();
    p.put( "org.quartz.scheduler.instanceName", "engine-pause-test" );
    p.put( "org.quartz.threadPool.threadCount", "1" );
    p.put( "org.quartz.jobStore.class", "org.quartz.simpl.RAMJobStore" );
    quartz = new StdSchedulerFactory( p ).getScheduler(); // not started: nothing fires during the test
    engines = new EnginePause( installed::contains, now::get );
  }

  @After
  public void tearDown() throws Exception {
    quartz.shutdown();
  }

  /** An hourly schedule of `file`, started a day before T0. */
  private JobKey schedule( String name, String file ) throws Exception {
    JobDetail job = JobBuilder.newJob( NoOp.class ).withIdentity( name, "suzy" )
      .usingJobData( ActionUtil.QUARTZ_STREAMPROVIDER_INPUT_FILE, file ).storeDurably().build();
    Trigger trigger = TriggerBuilder.newTrigger().withIdentity( name, "suzy" ).forJob( job )
      .startAt( new Date( T0 - 24 * HOUR ) )
      .withSchedule( SimpleScheduleBuilder.repeatHourlyForever() ).build();
    quartz.scheduleJob( job, trigger );
    return job.getKey();
  }

  private Trigger.TriggerState state( JobKey key ) throws Exception {
    return quartz.getTriggerState( TriggerKey.triggerKey( key.getName(), key.getGroup() ) );
  }

  private JobDataMap data( JobKey key ) throws Exception {
    return quartz.getJobDetail( key ).getJobDataMap();
  }

  @Test
  public void aMissingEnginesSchedulesArePausedAndMarked() throws Exception {
    JobKey report = schedule( "Sales", "/public/Sales.prpt" );
    JobKey pipeline = schedule( "Load", "/public/load.ktr" );
    JobKey other = schedule( "Notes", "/public/notes.xaction" );
    installed.remove( Engine.REPORTING );

    EnginePause.Outcome out = engines.reconcile( quartz );

    assertEquals( 1, out.paused );
    assertEquals( Trigger.TriggerState.PAUSED, state( report ) );
    assertEquals( "reporting", data( report ).getString( EnginePause.PAUSED_FOR ) );
    assertEquals( String.valueOf( T0 ), data( report ).getString( EnginePause.PAUSED_AT ) );
    assertEquals( Trigger.TriggerState.NORMAL, state( pipeline ) );
    assertEquals( Trigger.TriggerState.NORMAL, state( other ) );
    assertFalse( data( other ).containsKey( EnginePause.PAUSED_FOR ) );
    // checking again changes nothing
    assertEquals( 0, engines.reconcile( quartz ).paused );
  }

  @Test
  public void theyResumeWhenTheEngineIsBackWithTheMissedRunsCountedNotMadeUp() throws Exception {
    JobKey report = schedule( "Sales", "/public/Sales.prpt" );
    installed.remove( Engine.REPORTING );
    engines.reconcile( quartz );

    now.set( T0 + 5 * HOUR + 60_000 ); // five hourly due times later
    installed.add( Engine.REPORTING );
    EnginePause.Outcome out = engines.reconcile( quartz );

    assertEquals( 1, out.resumed );
    assertEquals( Trigger.TriggerState.NORMAL, state( report ) );
    JobDataMap data = data( report );
    assertNull( data.get( EnginePause.PAUSED_FOR ) );
    assertNull( data.get( EnginePause.PAUSED_AT ) );
    assertEquals( "5", data.getString( EnginePause.MISSED_RUNS ) );
    // the next real due time: the catch-up for the missed ones is skipped
    assertEquals( String.valueOf( T0 + 6 * HOUR ), data.getString( EnginePause.SKIP_BEFORE ) );
  }

  /** The reviewer's case: a schedule a person paused stays paused when the engine returns. */
  @Test
  public void aSchedulePausedByAPersonStaysPaused() throws Exception {
    JobKey report = schedule( "Sales", "/public/Sales.prpt" );
    quartz.pauseJob( report );
    installed.remove( Engine.REPORTING );
    assertEquals( 0, engines.reconcile( quartz ).paused );
    assertFalse( "no mark: the scheduler didn't pause it", data( report ).containsKey( EnginePause.PAUSED_FOR ) );

    installed.add( Engine.REPORTING );
    assertEquals( 0, engines.reconcile( quartz ).resumed );
    assertEquals( Trigger.TriggerState.PAUSED, state( report ) );
  }

  @Test
  public void aRunForAMissingEnginePausesItsScheduleInsteadOfFailing() throws Exception {
    JobKey report = schedule( "Sales", "/public/Sales.prpt" );
    installed.remove( Engine.REPORTING );
    JobExecutionContext context = context( report, T0 );

    assertTrue( "the run is vetoed, so it can't fail", engines.vetoJobExecution( null, context ) );
    assertEquals( Trigger.TriggerState.PAUSED, state( report ) );
    assertEquals( "reporting", data( report ).getString( EnginePause.PAUSED_FOR ) );
  }

  @Test
  public void theCatchUpRunAfterAResumeDoesntRunButLaterOnesDo() throws Exception {
    JobKey report = schedule( "Sales", "/public/Sales.prpt" );
    installed.remove( Engine.REPORTING );
    engines.reconcile( quartz );
    now.set( T0 + 3 * HOUR + 10 );
    installed.add( Engine.REPORTING );
    engines.reconcile( quartz );

    assertTrue( engines.vetoJobExecution( null, context( report, T0 + 3 * HOUR + 20 ) ) );
    assertFalse( engines.vetoJobExecution( null, context( report, T0 + 4 * HOUR ) ) );
  }

  @Test
  public void otherSchedulesRunAsBefore() throws Exception {
    JobKey other = schedule( "Notes", "/public/notes.xaction" );
    installed.clear();
    assertFalse( engines.vetoJobExecution( null, context( other, T0 ) ) );
  }

  @Test
  public void theFileIsFoundInAnOldStreamProviderToo() {
    JobDataMap data = new JobDataMap();
    data.put( ActionUtil.QUARTZ_STREAMPROVIDER, "input file = /public/a/Load orders.kjb:outputFile = /home/suzy/x.*" );
    assertEquals( Engine.PIPELINES, EnginePause.engineOf( data ) );
    assertNull( EnginePause.engineOf( new JobDataMap() ) );
  }

  /** CWBA-1034: a dataset refresh names the engine it needs; it has no file of that engine. */
  @Test
  public void aScheduleCanNameTheEngineItNeeds() throws Exception {
    JobDataMap data = new JobDataMap();
    data.put( EnginePause.NEEDS_ENGINE, "pipelines" );
    assertEquals( Engine.PIPELINES, EnginePause.engineOf( data ) );
    data.put( EnginePause.NEEDS_ENGINE, "olap" );
    assertNull( "an unknown name is ignored", EnginePause.engineOf( data ) );

    JobDetail job = JobBuilder.newJob( NoOp.class ).withIdentity( "Refresh Orders", "suzy" )
      .usingJobData( EnginePause.NEEDS_ENGINE, "pipelines" ).usingJobData( "datasetId", "orders" ).storeDurably().build();
    quartz.scheduleJob( job, TriggerBuilder.newTrigger().withIdentity( "Refresh Orders", "suzy" ).forJob( job )
      .startAt( new Date( T0 ) ).withSchedule( SimpleScheduleBuilder.repeatHourlyForever() ).build() );
    installed.remove( Engine.PIPELINES );
    assertEquals( 1, engines.reconcile( quartz ).paused );
    assertEquals( "pipelines", data( job.getKey() ).getString( EnginePause.PAUSED_FOR ) );
  }

  @Test
  public void missedRunsOfACronSchedule() throws Exception {
    Trigger daily = TriggerBuilder.newTrigger().withIdentity( "d" ).startAt( new Date( T0 - 10 * 24 * HOUR ) )
      .withSchedule( CronScheduleBuilder.cronSchedule( "0 0 6 * * ?" ) ).build();
    assertEquals( 3, EnginePause.missedBetween( daily, T0, T0 + 3 * 24 * HOUR ) );
    assertEquals( 0, EnginePause.missedBetween( daily, T0, T0 ) );
  }

  private JobExecutionContext context( JobKey key, long due ) throws Exception {
    JobExecutionContext context = mock( JobExecutionContext.class );
    when( context.getJobDetail() ).thenReturn( quartz.getJobDetail( key ) );
    when( context.getScheduler() ).thenReturn( quartz );
    when( context.getScheduledFireTime() ).thenReturn( new Date( due ) );
    return context;
  }
}
