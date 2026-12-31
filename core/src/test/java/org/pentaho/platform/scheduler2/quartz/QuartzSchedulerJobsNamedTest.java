/* Copyright (c) 2026 CrossWalk Data. All rights reserved. */
package org.pentaho.platform.scheduler2.quartz;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.util.Date;
import java.util.List;
import java.util.Properties;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.Collectors;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.pentaho.platform.api.scheduler2.IBlockoutManager;
import org.pentaho.platform.api.scheduler2.IJob;
import org.pentaho.platform.api.scheduler2.IScheduler;
import org.pentaho.platform.scheduler2.blockout.PentahoBlockoutManager;
import org.quartz.JobBuilder;
import org.quartz.JobDataMap;
import org.quartz.JobDetail;
import org.quartz.JobKey;
import org.quartz.Scheduler;
import org.quartz.SchedulerFactory;
import org.quartz.SimpleScheduleBuilder;
import org.quartz.Trigger;
import org.quartz.TriggerBuilder;
import org.quartz.impl.StdSchedulerFactory;

/**
 * CWBA-1399: the blockouts, which the scheduler looks up before every run, are found by the name in the job id, and
 * only their jobs are read; the other schedules' triggers and data are not.
 */
@SuppressWarnings( "nls" )
public class QuartzSchedulerJobsNamedTest {

  private Scheduler quartz;

  private final AtomicInteger read = new AtomicInteger();

  private QuartzScheduler scheduler;

  @Before
  public void setUp() throws Exception {
    Properties p = new Properties();
    p.put( "org.quartz.scheduler.instanceName", "cwba1399-" + UUID.randomUUID() );
    p.put( "org.quartz.threadPool.threadCount", "1" );
    p.put( "org.quartz.jobStore.class", "org.quartz.simpl.RAMJobStore" );
    quartz = new StdSchedulerFactory( p ).getScheduler(); // not started: nothing fires during the test
    SchedulerFactory factory = mock( SchedulerFactory.class );
    when( factory.getScheduler() ).thenReturn( quartz );
    scheduler = new QuartzScheduler( factory ) {
      @Override
      protected Trigger getSingleJobTrigger( JobKey jobKey ) throws org.quartz.SchedulerException {
        read.incrementAndGet();
        return super.getSingleJobTrigger( jobKey );
      }
    };
  }

  @After
  public void tearDown() throws Exception {
    quartz.shutdown();
  }

  @Test
  public void onlyTheNamedJobsAreRead() throws Exception {
    for ( int i = 0; i < 40; i++ ) {
      add( "user" + ( i % 7 ), "Report " + i, null );
    }
    add( "admin", IBlockoutManager.BLOCK_OUT_JOB_NAME, 60_000L );
    add( "suzy", IBlockoutManager.BLOCK_OUT_JOB_NAME, 120_000L );

    List<IJob> found = scheduler.getJobsNamed( IBlockoutManager.BLOCK_OUT_JOB_NAME );

    assertEquals( 2, found.size() );
    assertEquals( "only the two blockouts were read", 2, read.get() );
    Set<String> owners = found.stream().map( IJob::getUserName ).collect( Collectors.toSet() );
    assertEquals( Set.of( "admin", "suzy" ), owners );
    for ( IJob job : found ) {
      assertEquals( IBlockoutManager.BLOCK_OUT_JOB_NAME, job.getJobName() );
      assertTrue( job.getJobId().startsWith( job.getUserName() + "\t" + IBlockoutManager.BLOCK_OUT_JOB_NAME + "\t" ) );
    }
  }

  @Test
  public void theSameJobsAsTheFullListFindsThem() throws Exception {
    for ( int i = 0; i < 10; i++ ) {
      add( "user" + i, "Report " + i, null );
    }
    add( "admin", IBlockoutManager.BLOCK_OUT_JOB_NAME, 60_000L );

    IJob named = scheduler.getJobsNamed( IBlockoutManager.BLOCK_OUT_JOB_NAME ).get( 0 );
    IJob listed = scheduler.getJobs( j -> IBlockoutManager.BLOCK_OUT_JOB_NAME.equals( j.getJobName() ) ).get( 0 );

    assertEquals( listed.getJobId(), named.getJobId() );
    assertEquals( listed.getUserName(), named.getUserName() );
    assertEquals( ( (org.pentaho.platform.api.scheduler2.Job) listed ).getGroupName(),
      ( (org.pentaho.platform.api.scheduler2.Job) named ).getGroupName() );
    assertEquals( listed.getJobParams(), named.getJobParams() );
    assertEquals( listed.getNextRun(), named.getNextRun() );
    assertEquals( listed.getJobTrigger().getClass(), named.getJobTrigger().getClass() );
  }

  @Test
  public void aKeyThatIsNotAJobIdIsLeftOut() throws Exception {
    JobDetail odd = JobBuilder.newJob( BlockingQuartzJob.class ).withIdentity( "not-a-job-id", "elsewhere" ).build();
    quartz.scheduleJob( odd, trigger( odd ) );
    add( "admin", IBlockoutManager.BLOCK_OUT_JOB_NAME, 60_000L );

    assertNull( QuartzScheduler.jobNameOf( odd.getKey() ) );
    assertEquals( 1, scheduler.getJobsNamed( IBlockoutManager.BLOCK_OUT_JOB_NAME ).size() );
    assertEquals( 1, read.get() );
  }

  @Test
  public void aRetryOfARunIsNotABlockout() throws Exception {
    add( "admin", IBlockoutManager.BLOCK_OUT_JOB_NAME, 60_000L );
    JobDetail blockout = quartz.getJobDetail( quartz.getJobKeys(
      org.quartz.impl.matchers.GroupMatcher.jobGroupEquals( "admin" ) ).iterator().next() );
    JobDataMap data = new JobDataMap( blockout.getJobDataMap() );
    data.put( IBlockoutManager.DURATION_PARAM, 60_000L );
    // what the scheduler's one retry of a failed run looks like (CWBA-1013): same name, marked as a restart
    data.put( QuartzScheduler.RESERVEDMAPKEY_RESTART_FLAG, "true" );
    JobDetail retry = JobBuilder.newJob( BlockingQuartzJob.class )
      .withIdentity( "admin\t" + IBlockoutManager.BLOCK_OUT_JOB_NAME + "\t" + UUID.randomUUID(), "admin" )
      .usingJobData( data ).build();
    quartz.scheduleJob( retry, trigger( retry ) );

    assertEquals( 1, scheduler.getJobsNamed( IBlockoutManager.BLOCK_OUT_JOB_NAME ).size() );
  }

  @Test
  public void theBlockoutManagerFindsThemThisWayWithTheirDuration() throws Exception {
    for ( int i = 0; i < 20; i++ ) {
      add( "user" + i, "Report " + i, null );
    }
    add( "admin", IBlockoutManager.BLOCK_OUT_JOB_NAME, 90_000L );
    PentahoBlockoutManager blockouts = new PentahoBlockoutManager() {
      @Override
      protected IScheduler getScheduler() {
        return scheduler;
      }
    };

    List<IJob> found = blockouts.getBlockOutJobs();

    assertEquals( 1, found.size() );
    assertEquals( 90_000L, found.get( 0 ).getJobTrigger().getDuration() );
    assertEquals( 1, read.get() );
  }

  private void add( String user, String name, Long duration ) throws Exception {
    JobDataMap data = new JobDataMap();
    data.put( "actionUser", user );
    if ( duration != null ) {
      data.put( IBlockoutManager.DURATION_PARAM, duration );
    }
    JobDetail job = JobBuilder.newJob( BlockingQuartzJob.class )
      .withIdentity( user + "\t" + name + "\t" + UUID.randomUUID(), user ).usingJobData( data ).build();
    quartz.scheduleJob( job, trigger( job ) );
  }

  private static Trigger trigger( JobDetail job ) {
    return TriggerBuilder.newTrigger().withIdentity( job.getKey().getName(), job.getKey().getGroup() ).forJob( job )
      .startAt( new Date( System.currentTimeMillis() + 3_600_000L ) )
      .withSchedule( SimpleScheduleBuilder.repeatSecondlyForever( 450 ) ).build();
  }
}
