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

import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.quartz.CalendarIntervalScheduleBuilder;
import org.quartz.JobBuilder;
import org.quartz.JobDetail;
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
import java.util.Set;
import java.util.UUID;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * CWBA-602: recording a run's "Last Run" must change the schedule in place. It used to delete the schedule and create
 * it again. With several servers on one schedule store, another server can remove or edit the schedule between the
 * read and the re-create; the re-create then brought the removed schedule back, so it ran twice next to its edited
 * copy (spike CWBA-600, test 7: 2 schedules duplicated, 31 duplicate runs, 7 failed edits in 150 s).
 */
public class QuartzSchedulerLastRunInPlaceTest {

  private static final Set<String> WRITES = Set.of( "deleteJob", "deleteJobs", "scheduleJob", "addJob", "rescheduleJob" );

  private Scheduler real;
  private QuartzScheduler quartzScheduler;
  private final List<String> writes = Collections.synchronizedList( new ArrayList<>() );
  /** Runs once, just before the first write QuartzScheduler makes: what "another server" does in between. */
  private Runnable beforeFirstWrite;

  @Before
  public void setUp() throws Exception {
    Properties p = new Properties();
    p.put( "org.quartz.scheduler.instanceName", "cwba602-" + UUID.randomUUID() );
    p.put( "org.quartz.threadPool.threadCount", "1" );
    p.put( "org.quartz.jobStore.class", "org.quartz.simpl.RAMJobStore" );
    real = new StdSchedulerFactory( p ).getScheduler(); // not started: nothing fires during the test

    Scheduler recording = (Scheduler) Proxy.newProxyInstance( getClass().getClassLoader(),
      new Class<?>[] { Scheduler.class }, ( proxy, method, args ) -> {
        if ( WRITES.contains( method.getName() ) ) {
          writes.add( method.getName() );
          Runnable r = beforeFirstWrite;
          beforeFirstWrite = null;
          if ( r != null ) {
            r.run();
          }
        }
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

  private JobKey schedule( String name ) throws Exception {
    JobKey key = new JobKey( "admin\t" + name + "\t" + UUID.randomUUID(), "admin" );
    JobDetail job = JobBuilder.newJob( BlockingQuartzJob.class ).withIdentity( key ).usingJobData( "p", "v" ).build();
    Trigger trigger = TriggerBuilder.newTrigger().withIdentity( new TriggerKey( key.getName(), "admin" ) )
      .startAt( new Date( System.currentTimeMillis() + 3_600_000 ) )
      .withSchedule( CalendarIntervalScheduleBuilder.calendarIntervalSchedule().withIntervalInHours( 1 ) ).build();
    real.scheduleJob( job, trigger );
    return key;
  }

  @Test
  public void lastRunIsStoredWithoutDeletingOrRecreatingTheSchedule() throws Exception {
    JobKey key = schedule( "report" );
    Trigger before = real.getTriggersOfJob( key ).get( 0 );
    Date ran = new Date();

    quartzScheduler.saveExecutionDate( key, ran );

    assertEquals( ran, real.getJobDetail( key ).getJobDataMap().get( QuartzScheduler.RESERVEDMAPKEY_LAST_EXECUTION_TIME ) );
    assertEquals( "v", real.getJobDetail( key ).getJobDataMap().get( "p" ) );
    assertFalse( "the schedule must not be deleted to store Last Run: " + writes, writes.contains( "deleteJob" ) );
    assertFalse( "the schedule must not be created again to store Last Run: " + writes, writes.contains( "scheduleJob" ) );
    Trigger after = real.getTriggersOfJob( key ).get( 0 );
    assertEquals( before.getKey(), after.getKey() );
    assertEquals( before.getNextFireTime(), after.getNextFireTime() );
    assertEquals( before.getStartTime(), after.getStartTime() );
  }

  @Test
  public void aScheduleRemovedMeanwhileByAnotherServerStaysRemoved() throws Exception {
    JobKey key = schedule( "report" );
    // another server removes the schedule (an edit removes the old one) after this server read it
    beforeFirstWrite = () -> {
      try {
        real.deleteJob( key );
      } catch ( Exception e ) {
        throw new IllegalStateException( e );
      }
    };

    quartzScheduler.saveExecutionDate( key, new Date() );

    assertNull( "a removed schedule came back; it would run next to its edited copy", real.getJobDetail( key ) );
    assertTrue( real.getTriggersOfJob( key ).isEmpty() );
  }

  @Test
  public void aPausedScheduleStaysPausedAndKeepsItsTrigger() throws Exception {
    JobKey key = schedule( "report" );
    Trigger before = real.getTriggersOfJob( key ).get( 0 );
    real.pauseJob( key );

    quartzScheduler.saveExecutionDate( key, new Date() );

    assertEquals( Trigger.TriggerState.PAUSED, real.getTriggerState( before.getKey() ) );
    assertEquals( before.getNextFireTime(), real.getTriggersOfJob( key ).get( 0 ).getNextFireTime() );
  }

  @Test
  public void anOlderRunDoesNotReplaceANewerLastRun() throws Exception {
    JobKey key = schedule( "report" );
    Date newer = new Date();
    quartzScheduler.saveExecutionDate( key, newer );
    writes.clear();

    quartzScheduler.saveExecutionDate( key, new Date( newer.getTime() - 5_000 ) );

    assertEquals( newer, real.getJobDetail( key ).getJobDataMap().get( QuartzScheduler.RESERVEDMAPKEY_LAST_EXECUTION_TIME ) );
    assertTrue( "nothing to write: " + writes, writes.isEmpty() );
  }

  @Test
  public void resumeReplacesOnlyTheTriggerAndKeepsTheSchedule() throws Exception {
    JobKey key = schedule( "report" );
    real.pauseJob( key );

    quartzScheduler.resumeJob( key.getName() );

    assertFalse( "resume must not delete the schedule: " + writes, writes.contains( "deleteJob" ) );
    assertEquals( "v", real.getJobDetail( key ).getJobDataMap().get( "p" ) );
    assertEquals( Trigger.TriggerState.NORMAL, real.getTriggerState( real.getTriggersOfJob( key ).get( 0 ).getKey() ) );
  }

  @Test
  public void resumeOfAScheduleRemovedMeanwhileDoesNotBringItBack() throws Exception {
    JobKey key = schedule( "report" );
    real.pauseJob( key );
    beforeFirstWrite = () -> {
      try {
        real.deleteJob( key );
      } catch ( Exception e ) {
        throw new IllegalStateException( e );
      }
    };

    try {
      quartzScheduler.resumeJob( key.getName() );
    } catch ( org.pentaho.platform.api.scheduler2.SchedulerException ignored ) {
      // resuming a schedule that is gone may fail; it must not come back
    }

    assertNull( real.getJobDetail( key ) );
  }
}
