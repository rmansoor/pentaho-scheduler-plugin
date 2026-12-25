/* Copyright (c) 2026 CrossWalk Data. All rights reserved. */

package org.pentaho.platform.scheduler2.quartz;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.mockito.MockedStatic;
import org.mockito.Mockito;
import org.pentaho.platform.api.scheduler2.IJob;
import org.pentaho.platform.api.scheduler2.IScheduler;
import org.pentaho.platform.engine.core.system.PentahoSystem;
import org.quartz.CalendarIntervalScheduleBuilder;
import org.quartz.Job;
import org.quartz.JobBuilder;
import org.quartz.JobDetail;
import org.quartz.JobExecutionContext;
import org.quartz.JobKey;
import org.quartz.Scheduler;
import org.quartz.SchedulerFactory;
import org.quartz.Trigger;
import org.quartz.TriggerBuilder;
import org.quartz.TriggerKey;
import org.quartz.impl.StdSchedulerFactory;

import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Date;
import java.util.List;
import java.util.Properties;
import java.util.UUID;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.spy;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** SCHED-04: Last Run is recorded when a run executes, read from the job data, and resume does not fire at once. */
public class QuartzSchedulerLastRunTest {

  private Scheduler real;
  private QuartzScheduler quartzScheduler;
  private final List<String> calls = Collections.synchronizedList( new ArrayList<>() );

  @Before
  public void setUp() throws Exception {
    Properties p = new Properties();
    p.put( "org.quartz.scheduler.instanceName", "sched04-" + UUID.randomUUID() );
    p.put( "org.quartz.threadPool.threadCount", "1" );
    p.put( "org.quartz.jobStore.class", "org.quartz.simpl.RAMJobStore" );
    real = new StdSchedulerFactory( p ).getScheduler(); // not started
    Scheduler recording = (Scheduler) Proxy.newProxyInstance( getClass().getClassLoader(),
      new Class<?>[] { Scheduler.class }, ( proxy, method, args ) -> {
        calls.add( method.getName() );
        try {
          return method.invoke( real, args );
        } catch ( InvocationTargetException e ) {
          throw e.getCause();
        }
      } );
    SchedulerFactory factory = mock( SchedulerFactory.class );
    when( factory.getScheduler() ).thenReturn( recording );
    quartzScheduler = new QuartzScheduler();
    quartzScheduler.setQuartzSchedulerFactory( factory );
  }

  @After
  public void tearDown() throws Exception {
    real.shutdown();
  }

  private JobKey schedule( Date start ) throws Exception {
    JobKey key = new JobKey( "admin\treport\t" + UUID.randomUUID(), "admin" );
    JobDetail job = JobBuilder.newJob( BlockingQuartzJob.class ).withIdentity( key ).usingJobData( "p", "v" ).build();
    Trigger trigger = TriggerBuilder.newTrigger().withIdentity( new TriggerKey( key.getName(), "admin" ) )
      .startAt( start )
      .withSchedule( CalendarIntervalScheduleBuilder.calendarIntervalSchedule().withIntervalInHours( 1 ) ).build();
    real.scheduleJob( job, trigger );
    return key;
  }

  // point 4

  @Test
  public void lastRunIsNullWhenTheKeyIsMissing() throws Exception {
    JobKey key = schedule( new Date( System.currentTimeMillis() + 3_600_000 ) );
    // the trigger's own previous fire time must not be used
    List<IJob> jobs = quartzScheduler.getJobs( null );
    assertEquals( 1, jobs.size() );
    assertNull( jobs.get( 0 ).getLastRun() );
    assertNull( quartzScheduler.getLastRun( real.getTriggersOfJob( key ).get( 0 ) ) );
  }

  @Test
  public void lastRunIsNullWhenTheValueIsNotADate() throws Exception {
    JobKey key = schedule( new Date( System.currentTimeMillis() + 3_600_000 ) );
    JobDetail d = real.getJobDetail( key );
    d.getJobDataMap().put( QuartzScheduler.RESERVEDMAPKEY_LAST_EXECUTION_TIME, "yesterday" );
    real.addJob( d, true, true );
    assertNull( quartzScheduler.getJobs( null ).get( 0 ).getLastRun() );
  }

  @Test
  public void lastRunIsTheStoredDate() throws Exception {
    JobKey key = schedule( new Date( System.currentTimeMillis() + 3_600_000 ) );
    Date ran = new Date( System.currentTimeMillis() - 60_000 );
    quartzScheduler.saveExecutionDate( key, ran );
    assertEquals( ran, quartzScheduler.getJobs( null ).get( 0 ).getLastRun() );
    assertEquals( ran, quartzScheduler.getJob( key.getName() ).getLastRun() );
  }

  // point 6

  @Test
  public void resumeAfterALongPauseDoesNotFireNowAndKeepsThePausedStateUntilResumed() throws Exception {
    Date longAgo = new Date( System.currentTimeMillis() - 10 * 3_600_000L );
    JobKey key = schedule( longAgo );
    real.pauseJob( key );
    Trigger before = real.getTriggersOfJob( key ).get( 0 );
    assertTrue( before.getNextFireTime().before( new Date() ) );
    calls.clear();

    quartzScheduler.resumeJob( key.getName() );

    Trigger after = real.getTriggersOfJob( key ).get( 0 );
    assertNotNull( after.getNextFireTime() );
    assertTrue( "must not fire now: " + after.getNextFireTime(), after.getNextFireTime().after( new Date() ) );
    assertEquals( before.getKey(), after.getKey() );
    assertEquals( Trigger.TriggerState.NORMAL, real.getTriggerState( after.getKey() ) );
    assertEquals( "v", real.getJobDetail( key ).getJobDataMap().get( "p" ) );
    // the trigger is rescheduled, put back to paused, and only then resumed; the job is not rewritten
    int re = calls.indexOf( "rescheduleJob" );
    int pa = calls.indexOf( "pauseTrigger" );
    int rs = calls.indexOf( "resumeJob" );
    assertTrue( calls.toString(), re >= 0 && re < pa && pa < rs );
    assertTrue( calls.toString(), !calls.contains( "addJob" ) && !calls.contains( "deleteJob" ) );
  }

  // point 2

  private static JobExecutionContext contextFor( JobKey key ) {
    JobDetail detail = JobBuilder.newJob( BlockingQuartzJob.class ).withIdentity( key ).build();
    JobExecutionContext ctx = mock( JobExecutionContext.class );
    when( ctx.getJobDetail() ).thenReturn( detail );
    return ctx;
  }

  private BlockingQuartzJob blockingJob( boolean fireNow, Job underlying ) {
    return new BlockingQuartzJob() {
      @Override org.pentaho.platform.api.scheduler2.IBlockoutManager getBlockoutManager() {
        org.pentaho.platform.api.scheduler2.IBlockoutManager m =
          mock( org.pentaho.platform.api.scheduler2.IBlockoutManager.class );
        when( m.shouldFireNow() ).thenReturn( fireNow );
        return m;
      }

      @Override Job createUnderlyingJob() {
        return underlying;
      }

      @Override protected void makeAuditRecord( float time, String type, JobExecutionContext c ) {
      }
    };
  }

  @Test
  public void anAllowedRunRecordsItsExecutionTimeBeforeTheJobRuns() throws Exception {
    QuartzScheduler qs = spy( new QuartzScheduler() );
    Mockito.doNothing().when( qs ).saveExecutionDate( any(), any() );
    JobKey key = new JobKey( "j", "admin" );
    List<String> order = new ArrayList<>();
    Mockito.doAnswer( i -> order.add( "record" ) ).when( qs ).saveExecutionDate( any(), any() );
    try ( MockedStatic<PentahoSystem> ps = Mockito.mockStatic( PentahoSystem.class ) ) {
      ps.when( () -> PentahoSystem.get( IScheduler.class, "IScheduler2", null ) ).thenReturn( qs );
      blockingJob( true, c -> order.add( "run" ) ).execute( contextFor( key ) );
    }
    verify( qs ).saveExecutionDate( org.mockito.ArgumentMatchers.eq( key ), any( Date.class ) );
    assertEquals( List.of( "record", "run" ), order );
  }

  @Test
  public void aHeldBackRunRecordsNothing() throws Exception {
    QuartzScheduler qs = spy( new QuartzScheduler() );
    Job underlying = mock( Job.class );
    try ( MockedStatic<PentahoSystem> ps = Mockito.mockStatic( PentahoSystem.class ) ) {
      ps.when( () -> PentahoSystem.get( IScheduler.class, "IScheduler2", null ) ).thenReturn( qs );
      blockingJob( false, underlying ).execute( contextFor( new JobKey( "j", "admin" ) ) );
    }
    verify( qs, never() ).saveExecutionDate( any(), any() );
    verify( underlying, never() ).execute( any() );
  }

  @Test
  public void aFailureToRecordDoesNotStopTheRun() throws Exception {
    QuartzScheduler qs = spy( new QuartzScheduler() );
    Mockito.doThrow( new org.quartz.SchedulerException( "boom" ) ).when( qs ).saveExecutionDate( any(), any() );
    Job underlying = mock( Job.class );
    try ( MockedStatic<PentahoSystem> ps = Mockito.mockStatic( PentahoSystem.class ) ) {
      ps.when( () -> PentahoSystem.get( IScheduler.class, "IScheduler2", null ) ).thenReturn( qs );
      blockingJob( true, underlying ).execute( contextFor( new JobKey( "j", "admin" ) ) );
    }
    verify( underlying ).execute( any() );
  }
}
