/*!
 *
 * This program is free software; you can redistribute it and/or modify it under the
 * terms of the GNU Lesser General Public License, version 2.1 as published by the Free Software
 * Foundation.
 *
 * You should have received a copy of the GNU Lesser General Public License along with this
 * program; if not, you can obtain a copy at http://www.gnu.org/licenses/old-licenses/lgpl-2.1.html
 * or from the Free Software Foundation, Inc.,
 * 51 Franklin Street, Fifth Floor, Boston, MA 02110-1301 USA.
 *
 * This program is distributed in the hope that it will be useful, but WITHOUT ANY WARRANTY;
 * without even the implied warranty of MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.
 * See the GNU Lesser General Public License for more details.
 *
 *
 * Copyright (c) 2002-2024 Hitachi Vantara. All rights reserved.
 *
 */


package org.pentaho.platform.scheduler2.quartz;

import org.quartz.JobBuilder;
import org.quartz.JobDataMap;
import org.quartz.JobKey;
import org.quartz.SchedulerFactory;
import org.quartz.SimpleScheduleBuilder;
import java.util.Arrays;
import java.util.HashMap;
import static org.junit.Assert.assertNull;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import org.quartz.JobDetail;
import org.quartz.Scheduler;

import org.junit.AfterClass;
import org.junit.BeforeClass;
import org.junit.Ignore;
import org.junit.Test;
import org.mockito.Mockito;
import org.mockito.invocation.InvocationOnMock;
import org.mockito.stubbing.Answer;
import org.pentaho.platform.api.repository2.unified.IUnifiedRepository;
import org.pentaho.platform.api.repository2.unified.RepositoryFile;
import org.pentaho.platform.api.scheduler2.Job;
import org.pentaho.platform.api.scheduler2.SchedulerException;
import org.pentaho.platform.engine.core.system.PentahoSystem;
import org.quartz.CronExpression;
import org.quartz.CronScheduleBuilder;
import org.quartz.CronTrigger;
import org.quartz.Trigger;
import org.quartz.TriggerBuilder;

import java.util.Collections;
import java.util.Date;
import java.util.TimeZone;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.mockito.ArgumentMatchers.any;

public class QuartzSchedulerTest {


  private static IUnifiedRepository repo;
  private static IUnifiedRepository oldRepo;


  @BeforeClass
  public static void setUp() throws Exception {

    oldRepo = PentahoSystem.get( IUnifiedRepository.class );
    repo = Mockito.mock( IUnifiedRepository.class );
    Mockito.when( repo.getFile( Mockito.anyString() ) ).then( new Answer<Object>() {
      @Override public Object answer( InvocationOnMock invocationOnMock ) throws Throwable {
        final RepositoryFile repositoryFile = Mockito.mock( RepositoryFile.class );
        final String param = (String) invocationOnMock.getArguments()[ 0 ];
        if ( "/home/admin/notexist.ktr".equals( param ) ) {
          return null;
        }
        if ( "/home/admin".equals( param ) ) {
          Mockito.when( repositoryFile.isFolder() ).thenReturn( true );
        }
        if ( "/home/admin/notallowed.ktr".equals( param ) ) {
          Mockito.when( repositoryFile.isFolder() ).thenReturn( false );
          Mockito.when( repositoryFile.isSchedulable() ).thenReturn( false );
        }
        if ( "/home/admin/allowed.ktr".equals( param ) ) {
          Mockito.when( repositoryFile.isFolder() ).thenReturn( false );
          Mockito.when( repositoryFile.isSchedulable() ).thenReturn( true );
        }
        return repositoryFile;
      }
    } );
    PentahoSystem.registerObject( repo, IUnifiedRepository.class );
  }

  @AfterClass
  public static void tearDown() throws Exception {
    repo = null;
    if ( oldRepo != null ) {
      PentahoSystem.registerObject( oldRepo, IUnifiedRepository.class );
    }
  }

  @Test
  public void testValidateParamsNoStreamProviderParam() throws SchedulerException {
    new QuartzScheduler().validateJobParams( Collections.emptyMap() );
  }

  @Test
  public void testValidateParamsNoStringConf() throws SchedulerException {
    new QuartzScheduler()
      .validateJobParams( Collections.singletonMap( QuartzScheduler.RESERVEDMAPKEY_STREAMPROVIDER, 1L ) );
  }

  @Test
  public void testValidateParamsNoInputFile() throws SchedulerException {
    new QuartzScheduler()
      .validateJobParams( Collections.singletonMap( QuartzScheduler.RESERVEDMAPKEY_STREAMPROVIDER, "someinputfile" ) );
  }

  @Test( expected = SchedulerException.class )
  public void testValidateParamsFileNotFound() throws SchedulerException {
    new QuartzScheduler()
      .validateJobParams( Collections.singletonMap( QuartzScheduler.RESERVEDMAPKEY_STREAMPROVIDER,
        "input = /home/admin/notexist.ktr : output = /home/admin/notexist" ) );
  }

  @Test( expected = SchedulerException.class )
  public void testValidateParamsFileIsFolder() throws SchedulerException {
    new QuartzScheduler()
      .validateJobParams( Collections.singletonMap( QuartzScheduler.RESERVEDMAPKEY_STREAMPROVIDER,
        "input = /home/admin : output = /home/admin/notexist" ) );
  }

  @Test( expected = SchedulerException.class )
  public void testValidateParamsSchedulingNotAllowed() throws SchedulerException {
    new QuartzScheduler()
      .validateJobParams( Collections.singletonMap( QuartzScheduler.RESERVEDMAPKEY_STREAMPROVIDER,
        "input = /home/admin/notallowed.ktr : output = /home/admin/notallowed" ) );
  }

  @Test
  public void testValidateParamsSchedulingAllowed() throws SchedulerException {
    new QuartzScheduler()
      .validateJobParams( Collections.singletonMap( QuartzScheduler.RESERVEDMAPKEY_STREAMPROVIDER,
        "input = /home/admin/allowed.ktr : output = /home/admin/allowed." ) );
  }

  @Test
  public void testSetTimezone() throws Exception {
    CronTrigger cronTrigger = TriggerBuilder.newTrigger()
      .withSchedule( CronScheduleBuilder.cronSchedule( new CronExpression( "0 15 10 ? * 6L 2002-2018" ) ) ).build();
    String currentTimezoneId = TimeZone.getDefault().getID();

    new QuartzScheduler().setTimezone( cronTrigger, currentTimezoneId );

    assertNotNull( cronTrigger.getTimeZone() );
    assertEquals( currentTimezoneId, cronTrigger.getTimeZone().getID() );
  }

  @Test
  @Ignore
  public void testSetJobNextRunToTheFuture() {

    Trigger trigger = Mockito.mock( Trigger.class );
    Job job = new Job();
    QuartzScheduler quartzScheduler = new QuartzScheduler();
    long nowDate = new Date().getTime();
    long futureDate = nowDate+1000000000;

    Mockito.when( trigger.getNextFireTime() ).thenReturn( new Date( futureDate ) );
    Mockito.when( trigger.getFireTimeAfter( any() ) ).thenReturn( new Date( nowDate ) );

    quartzScheduler.setJobNextRun( job, trigger );

    assertEquals( new Date( futureDate ), job.getNextRun() );
  }

  @Test
  @Ignore
  public void testSetJobNextRunToThePast() {

    Trigger trigger = Mockito.mock( Trigger.class );
    Job job = new Job();
    QuartzScheduler quartzScheduler = new QuartzScheduler();
    long nowDate = new Date().getTime();
    long pastDate = nowDate-1000000000;

    Mockito.when( trigger.getNextFireTime() ).thenReturn( new Date( pastDate ) );
    Mockito.when( trigger.getFireTimeAfter( any() ) ).thenReturn( new Date( nowDate ) );

    quartzScheduler.setJobNextRun( job, trigger );

    assertEquals( new Date( nowDate ), job.getNextRun() );
  }

  // CWBA-503: a one-time schedule that has just run is deleted by Quartz. When that happens while getJobs() lists the
  // schedules (the blockout check before every run does this), the listing must leave it out, not fail.

  private static final String FINISHED_JOB_ID = "admin\tfinished\tuuid-1";
  private static final String LIVE_JOB_ID = "admin\tlive\tuuid-2";

  private static Trigger oneTimeTrigger( String jobId ) {
    return TriggerBuilder.newTrigger().withIdentity( jobId, "admin" ).forJob( jobId, "admin" )
      .startAt( new Date( System.currentTimeMillis() + 60_000L ) )
      .withSchedule( SimpleScheduleBuilder.simpleSchedule().withRepeatCount( 0 ) ).build();
  }

  private static JobDetail jobDetail( String jobId ) {
    return org.quartz.JobBuilder.newJob( BlockingQuartzJob.class ).withIdentity( jobId, "admin" )
      .usingJobData( new JobDataMap( new HashMap<>( Collections.singletonMap( "k", "v" ) ) ) ).build();
  }

  private static QuartzScheduler schedulerOver( Scheduler quartz ) throws Exception {
    when( quartz.getJobGroupNames() ).thenReturn( Collections.singletonList( "admin" ) );
    when( quartz.getJobKeys( any() ) ).thenReturn( new java.util.LinkedHashSet<>(
      Arrays.asList( new JobKey( FINISHED_JOB_ID, "admin" ), new JobKey( LIVE_JOB_ID, "admin" ) ) ) );
    when( quartz.getTriggersOfJob( new JobKey( FINISHED_JOB_ID, "admin" ) ) )
      .thenAnswer( unused -> Collections.singletonList( oneTimeTrigger( FINISHED_JOB_ID ) ) );
    when( quartz.getTriggersOfJob( new JobKey( LIVE_JOB_ID, "admin" ) ) )
      .thenAnswer( unused -> Collections.singletonList( oneTimeTrigger( LIVE_JOB_ID ) ) );
    when( quartz.getJobDetail( new JobKey( LIVE_JOB_ID, "admin" ) ) ).thenReturn( jobDetail( LIVE_JOB_ID ) );
    when( quartz.getTriggerState( any() ) ).thenReturn( Trigger.TriggerState.NORMAL );
    SchedulerFactory factory = mock( SchedulerFactory.class );
    when( factory.getScheduler() ).thenReturn( quartz );
    QuartzScheduler scheduler = new QuartzScheduler();
    scheduler.setQuartzSchedulerFactory( factory );
    return scheduler;
  }

  @Test
  public void testGetJobsLeavesOutAJobDeletedBeforeItsDetailsAreRead() throws Exception {
    Scheduler quartz = mock( Scheduler.class );
    QuartzScheduler scheduler = schedulerOver( quartz );
    // listed, still has its trigger, but the job itself is already gone
    when( quartz.getJobDetail( new JobKey( FINISHED_JOB_ID, "admin" ) ) ).thenReturn( null );

    java.util.List<org.pentaho.platform.api.scheduler2.IJob> jobs = scheduler.getJobs( null );

    assertEquals( 1, jobs.size() );
    assertEquals( LIVE_JOB_ID, jobs.get( 0 ).getJobId() );
  }

  @Test
  public void testGetJobsSurvivesAJobDeletedBetweenTwoReadsOfItsDetails() throws Exception {
    Scheduler quartz = mock( Scheduler.class );
    QuartzScheduler scheduler = schedulerOver( quartz );
    // the first read still finds the job, every later read does not
    when( quartz.getJobDetail( new JobKey( FINISHED_JOB_ID, "admin" ) ) )
      .thenReturn( jobDetail( FINISHED_JOB_ID ) ).thenReturn( null );

    java.util.List<org.pentaho.platform.api.scheduler2.IJob> jobs = scheduler.getJobs( null );

    assertEquals( 2, jobs.size() );
    assertEquals( LIVE_JOB_ID, jobs.get( 1 ).getJobId() );
  }

  @Test
  public void testGetJobsLeavesOutTheRetryOfAFailedRun() throws Exception {
    // CWBA-1013: the one retry the scheduler makes of a failed run has the schedule's name; it isn't a schedule
    Scheduler quartz = mock( Scheduler.class );
    QuartzScheduler scheduler = schedulerOver( quartz );
    JobDetail retry = jobDetail( FINISHED_JOB_ID );
    retry.getJobDataMap().put( QuartzScheduler.RESERVEDMAPKEY_RESTART_FLAG, Boolean.TRUE );
    when( quartz.getJobDetail( new JobKey( FINISHED_JOB_ID, "admin" ) ) ).thenReturn( retry );

    java.util.List<org.pentaho.platform.api.scheduler2.IJob> jobs = scheduler.getJobs( null );

    assertEquals( 1, jobs.size() );
    assertEquals( LIVE_JOB_ID, jobs.get( 0 ).getJobId() );
  }

  @Test
  public void testGetLastRunOfADeletedJobIsNull() throws Exception {
    Scheduler quartz = mock( Scheduler.class );
    QuartzScheduler scheduler = schedulerOver( quartz );
    when( quartz.getJobDetail( new JobKey( FINISHED_JOB_ID, "admin" ) ) ).thenReturn( null );

    assertNull( scheduler.getLastRun( oneTimeTrigger( FINISHED_JOB_ID ) ) );
  }

  @Test
  @Ignore
  public void testSetJobNextRunToNullDate() {

    Trigger trigger = Mockito.mock( Trigger.class );
    Job job = new Job();
    QuartzScheduler quartzScheduler = new QuartzScheduler();
    long nowDate = new Date().getTime();

    Mockito.when( trigger.getNextFireTime() ).thenReturn( null );
    Mockito.when( trigger.getFireTimeAfter( any() ) ).thenReturn( new Date( nowDate ) );

    quartzScheduler.setJobNextRun( job, trigger );

    assertEquals( null,  job.getNextRun() );
  }

}
