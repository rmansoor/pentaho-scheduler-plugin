/* SPDX-FileCopyrightText: 2026 CrossWalk Data
 * SPDX-License-Identifier: LicenseRef-CrossWalk-Proprietary */
package com.crosswalkdata.scheduler;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.pentaho.platform.api.scheduler2.IScheduler;
import org.pentaho.platform.api.scheduler2.Job;
import org.pentaho.platform.api.scheduler2.SimpleJobTrigger;
import org.pentaho.platform.scheduler2.quartz.QuartzJobKey;
import org.pentaho.platform.scheduler2.quartz.QuartzScheduler;
import org.quartz.JobKey;
import org.quartz.Scheduler;
import org.quartz.SchedulerFactory;
import org.quartz.Trigger;
import org.quartz.TriggerUtils;
import org.quartz.impl.StdSchedulerFactory;
import org.quartz.impl.matchers.GroupMatcher;
import org.quartz.spi.OperableTrigger;

import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.util.ArrayList;
import java.util.Date;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.UUID;
import java.util.stream.Collectors;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * CWBA-1246: a repeating schedule with a repeat count runs once and then that many more times, no more. Simple
 * schedules are Quartz calendar-interval triggers, which have no repeat count, so it is kept as their end time.
 */
public class RepeatCountTest {

  /** 2027-01-04 09:00 UTC: a fixed start, so the runs are known. */
  private static final Date START = Date.from( ZonedDateTime.of( 2027, 1, 4, 9, 0, 0, 0, ZoneId.of( "UTC" ) ).toInstant() );

  private static QuartzJobKey key() throws Exception {
    return new QuartzJobKey( "report", "admin" );
  }

  private Scheduler real;
  private QuartzScheduler quartzScheduler;

  @Before
  public void setUp() throws Exception {
    Properties p = new Properties();
    p.put( "org.quartz.scheduler.instanceName", "cwba1246-" + UUID.randomUUID() );
    p.put( "org.quartz.threadPool.threadCount", "1" );
    p.put( "org.quartz.jobStore.class", "org.quartz.simpl.RAMJobStore" );
    real = new StdSchedulerFactory( p ).getScheduler(); // not started: nothing fires during the test
    SchedulerFactory factory = mock( SchedulerFactory.class );
    when( factory.getScheduler() ).thenReturn( real );
    quartzScheduler = new QuartzScheduler();
    quartzScheduler.setQuartzSchedulerFactory( factory );
  }

  @After
  public void tearDown() throws Exception {
    real.shutdown();
  }

  private static SimpleJobTrigger every( long seconds, String unit, int repeatCount, Date start, Date end ) {
    SimpleJobTrigger t = new SimpleJobTrigger( start, end, repeatCount, seconds );
    t.setUiPassParam( unit );
    // the plugin reads an end time's fields in the server's zone (getEndDateCalFromTrigger): the same zone here
    t.setTimeZone( java.util.TimeZone.getDefault().getID() );
    return t;
  }

  /** The trigger's runs, at most {@code most}. */
  private static List<Date> runs( Trigger trigger, int most ) {
    return TriggerUtils.computeFireTimes( (OperableTrigger) trigger, null, most );
  }

  private static Date minutesAfterStart( int minutes ) {
    return new Date( START.getTime() + minutes * 60_000L );
  }

  @Test
  public void everyMinuteRepeatedTwiceRunsThreeTimes() throws Exception {
    Trigger t = QuartzScheduler.createQuartzTrigger( every( 60, "MINUTES", 2, START, null ), key() );
    assertEquals( List.of( START, minutesAfterStart( 1 ), minutesAfterStart( 2 ) ), runs( t, 10 ) );
    assertEquals( minutesAfterStart( 2 ).getTime() + 1, t.getEndTime().getTime() );
  }

  @Test
  public void withoutACountTheScheduleRepeatsAsBefore() throws Exception {
    // -1 is "without end"; 0 is what a request leaves out, so it can't start meaning "once" (RUN_ONCE says that)
    for ( int count : new int[] { -1, 0 } ) {
      Trigger t = QuartzScheduler.createQuartzTrigger( every( 60, "MINUTES", count, START, null ), key() );
      assertNull( "count " + count, t.getEndTime() );
      assertEquals( "count " + count, 10, runs( t, 10 ).size() );
    }
  }

  @Test
  public void theEarlierOfTheEndTimeAndTheCountWins() throws Exception {
    // an end time (to the minute) excludes a run at that time, as before
    Trigger byEnd = QuartzScheduler.createQuartzTrigger( every( 60, "MINUTES", 5, START, minutesAfterStart( 3 ) ), key() );
    assertEquals( 3, runs( byEnd, 10 ).size() );
    Trigger byCount = QuartzScheduler.createQuartzTrigger( every( 60, "MINUTES", 1, START, minutesAfterStart( 30 ) ), key() );
    assertEquals( List.of( START, minutesAfterStart( 1 ) ), runs( byCount, 10 ) );
  }

  @Test
  public void aDailyCountKeepsTheTimeOfDayOverADaylightSavingChange() throws Exception {
    ZoneId newYork = ZoneId.of( "America/New_York" );
    // clocks go forward on 2027-03-14
    Date start = Date.from( LocalDateTime.of( 2027, 3, 13, 9, 0 ).atZone( newYork ).toInstant() );
    SimpleJobTrigger daily = new SimpleJobTrigger( start, null, 2, 86_400 );
    daily.setUiPassParam( "DAILY" );
    daily.setTimeZone( "America/New_York" );
    Trigger t = QuartzScheduler.createQuartzTrigger( daily, key() );
    List<LocalDateTime> local = runs( t, 10 ).stream()
      .map( d -> LocalDateTime.ofInstant( d.toInstant(), newYork ) ).collect( Collectors.toList() );
    assertEquals( List.of( LocalDateTime.of( 2027, 3, 13, 9, 0 ), LocalDateTime.of( 2027, 3, 14, 9, 0 ),
      LocalDateTime.of( 2027, 3, 15, 9, 0 ) ), local );
  }

  @Test
  public void runOnceIsUnchanged() throws Exception {
    SimpleJobTrigger once = every( 0, "RUN_ONCE", 0, START, null );
    Trigger t = QuartzScheduler.createQuartzTrigger( once, key() );
    assertEquals( List.of( START ), runs( t, 10 ) );
  }

  /** The schedule is read back with its count (as the console and the API list it), and its trigger stops. */
  @Test
  public void theCountIsKeptAndReadBack() throws Exception {
    Date start = new Date( System.currentTimeMillis() + 3_600_000L );
    Map<String, Object> params = new HashMap<>();
    params.put( IScheduler.RESERVEDMAPKEY_ACTIONUSER, "admin" );
    Job job = quartzScheduler.createJob( "pipeline", "action-id", params, every( 60, "MINUTES", 2, start, null ) );

    Job read = quartzScheduler.getJob( job.getJobId() );
    SimpleJobTrigger trigger = (SimpleJobTrigger) read.getJobTrigger();
    assertEquals( 2, trigger.getRepeatCount() );
    assertEquals( 60, trigger.getRepeatInterval() );

    List<JobKey> keys = new ArrayList<>( real.getJobKeys( GroupMatcher.anyJobGroup() ) );
    List<? extends Trigger> triggers = real.getTriggersOfJob( keys.get( 0 ) );
    assertEquals( 3, runs( triggers.get( 0 ), 10 ).size() );

    // a schedule without a count reads back as before
    Job forever = quartzScheduler.createJob( "forever", "action-id", new HashMap<>( params ), every( 60, "MINUTES", -1, start, null ) );
    assertEquals( -1, ( (SimpleJobTrigger) quartzScheduler.getJob( forever.getJobId() ).getJobTrigger() ).getRepeatCount() );
  }
}
