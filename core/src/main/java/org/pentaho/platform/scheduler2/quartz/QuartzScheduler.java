/*! ******************************************************************************
 *
 * Pentaho
 *
 * Copyright (C) 2024 - 2026 by Pentaho Canada Inc. : http://www.pentaho.com
 *
 * Use of this software is governed by the Business Source License included
 * in the LICENSE.TXT file.
 *
 * Change Date: 2030-06-15
 ******************************************************************************/



package org.pentaho.platform.scheduler2.quartz;

import org.apache.commons.lang3.ArrayUtils;
import org.apache.commons.lang3.StringUtils;
import org.apache.commons.logging.Log;
import org.apache.commons.logging.LogFactory;
import org.pentaho.platform.api.action.IAction;
import org.pentaho.platform.api.engine.IPentahoSession;
import org.pentaho.platform.api.repository2.unified.IUnifiedRepository;
import org.pentaho.platform.api.repository2.unified.RepositoryFile;
import org.pentaho.platform.api.scheduler2.ComplexJobTrigger;
import org.pentaho.platform.api.scheduler2.CronJobTrigger;
import org.pentaho.platform.api.scheduler2.IBackgroundExecutionStreamProvider;
import org.pentaho.platform.api.scheduler2.IComplexJobTrigger;
import org.pentaho.platform.api.scheduler2.ICronJobTrigger;
import org.pentaho.platform.api.scheduler2.IJob;
import org.pentaho.platform.api.scheduler2.IJobFilter;
import org.pentaho.platform.api.scheduler2.IJobRequest;
import org.pentaho.platform.api.scheduler2.IJobResult;
import org.pentaho.platform.api.scheduler2.IJobScheduleParam;
import org.pentaho.platform.api.scheduler2.IJobScheduleRequest;
import org.pentaho.platform.api.scheduler2.IJobTrigger;
import org.pentaho.platform.api.scheduler2.IScheduleSubject;
import org.pentaho.platform.api.scheduler2.IScheduler;
import org.pentaho.platform.api.scheduler2.ISchedulerListener;
import org.pentaho.platform.api.scheduler2.ISchedulerResource;
import org.pentaho.platform.api.scheduler2.ISimpleJobTrigger;
import org.pentaho.platform.api.scheduler2.Job;
import org.pentaho.platform.api.scheduler2.JobState;
import org.pentaho.platform.api.scheduler2.JobTrigger;
import org.pentaho.platform.api.scheduler2.SchedulerException;
import org.pentaho.platform.api.scheduler2.SimpleJobTrigger;
import org.pentaho.platform.engine.core.system.PentahoSessionHolder;
import org.pentaho.platform.engine.core.system.PentahoSystem;
import org.pentaho.platform.engine.security.SecurityHelper;
import org.pentaho.platform.scheduler2.messsages.Messages;
import org.pentaho.platform.scheduler2.recur.ITimeRecurrence;
import org.pentaho.platform.scheduler2.recur.IncrementalRecurrence;
import org.pentaho.platform.scheduler2.recur.QualifiedDayOfMonth;
import org.pentaho.platform.scheduler2.recur.QualifiedDayOfWeek;
import org.pentaho.platform.scheduler2.recur.QualifiedDayOfWeek.DayOfWeek;
import org.pentaho.platform.scheduler2.recur.QualifiedDayOfWeek.DayOfWeekQualifier;
import org.pentaho.platform.scheduler2.recur.RecurrenceList;
import org.pentaho.platform.scheduler2.recur.SequentialRecurrence;
import org.pentaho.platform.web.http.api.resources.JobRequest;
import org.pentaho.platform.web.http.api.resources.JobScheduleParam;
import org.pentaho.platform.web.http.api.resources.JobScheduleRequest;
import org.pentaho.platform.web.http.api.resources.SchedulerResource;
import org.quartz.Calendar;
import org.quartz.CalendarIntervalScheduleBuilder;
import org.quartz.CalendarIntervalTrigger;
import org.quartz.CronExpression;
import org.quartz.CronScheduleBuilder;
import org.quartz.CronTrigger;
import org.quartz.DateBuilder;
import org.quartz.JobBuilder;
import org.quartz.JobDataMap;
import org.quartz.ObjectAlreadyExistsException;
import org.quartz.JobDetail;
import org.quartz.JobKey;
import org.quartz.Scheduler;
import org.quartz.SchedulerFactory;
import org.quartz.SimpleTrigger;
import org.quartz.Trigger;
import org.quartz.TriggerBuilder;
import org.quartz.TriggerKey;
import org.quartz.impl.StdSchedulerFactory;
import org.quartz.impl.matchers.GroupMatcher;
import org.quartz.impl.triggers.CalendarIntervalTriggerImpl;
import org.quartz.impl.triggers.CronTriggerImpl;
import org.quartz.spi.MutableTrigger;

import java.io.Serializable;
import java.security.Principal;
import java.text.MessageFormat;
import java.text.ParseException;
import java.time.ZonedDateTime;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.Date;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.TimeZone;
import java.util.UUID;
import java.util.concurrent.locks.ReentrantReadWriteLock;
import java.util.regex.Pattern;

/**
 * A Quartz implementation of {@link IScheduler}
 *
 * @author aphillips
 */
public class QuartzScheduler implements IScheduler {

  public static final String UI_PASS_PARAM_DAILY = "DAILY";
  public static final String UI_PASS_PARAM_SECONDS = "SECONDS";
  public static final String UI_PASS_PARAM_MINUTES = "MINUTES";
  public static final String UI_PASS_PARAM_HOURS = "HOURS";
  public static final String UI_PASS_PARAM_RUN_ONCE = "RUN_ONCE";

  public static final String COMPLEX_JOB_TRIGGER_ERROR_0001_INVALID_CRON_EXPRESSION = "ComplexJobTrigger.ERROR_0001_InvalidCronExpression";

  public static final String QUARTZ_SCHEDULER_ERROR_0001_FAILED_TO_SCHEDULE_JOB = "QuartzScheduler.ERROR_0001_FAILED_TO_SCHEDULE_JOB";
  public static final String QUARTZ_SCHEDULER_ERROR_0002_TRIGGER_WRONG_TYPE = "QuartzScheduler.ERROR_0002_TRIGGER_WRONG_TYPE";
  public static final String QUARTZ_SCHEDULER_ERROR_0003_ACTION_IS_NULL = "QuartzScheduler.ERROR_0003_ACTION_IS_NULL";
  public static final String QUARTZ_SCHEDULER_ERROR_0004_FAILED_TO_LIST_JOBS = "QuartzScheduler.ERROR_0004_FAILED_TO_LIST_JOBS";
  public static final String QUARTZ_SCHEDULER_ERROR_0005_FAILED_TO_PAUSE_JOBS = "QuartzScheduler.ERROR_0005_FAILED_TO_PAUSE_JOBS";
  public static final String QUARTZ_SCHEDULER_ERROR_0005_FAILED_TO_RESUME_JOBS = "QuartzScheduler.ERROR_0005_FAILED_TO_RESUME_JOBS";
  public static final String QUARTZ_SCHEDULER_ERROR_0006_FAILED_TO_GET_SCHEDULER_STATUS = "QuartzScheduler.ERROR_0006_FAILED_TO_GET_SCHEDULER_STATUS";
  public static final String QUARTZ_SCHEDULER_ERROR_0007_FAILED_TO_GET_JOB = "QuartzScheduler.ERROR_0007_FAILED_TO_GET_JOB";
  public static final String QUARTZ_SCHEDULER_ERROR_0008_SCHEDULING_IS_NOT_ALLOWED = "QuartzScheduler.ERROR_0008_SCHEDULING_IS_NOT_ALLOWED";

  private static final Log logger = LogFactory.getLog( QuartzScheduler.class );

  private SchedulerFactory quartzSchedulerFactory;

  private Scheduler quartzSchedulerInstance;

  private final ArrayList<ISchedulerListener> listeners = new ArrayList<>();

  private static final Pattern listPattern = Pattern.compile( "\\d+" );

  private static final Pattern dayOfWeekRangePattern = Pattern.compile( ".*-.*" );

  private static final Pattern sequencePattern = Pattern.compile( "\\d+-\\d+" );

  private static final Pattern intervalPattern = Pattern.compile( "[\\d*]+/\\d+" );

  private static final Pattern qualifiedDayPattern = Pattern.compile( "\\d+#\\d+" );

  private static final Pattern lastDayPattern = Pattern.compile( "\\d+L" );

  private final ReentrantReadWriteLock jobDetailLock = new ReentrantReadWriteLock();
  /** CWBA-701: one schedule edit at a time, across all servers when the store is shared. */
  private volatile ScheduleEditLock editLock = new ScheduleEditLock();

  public QuartzScheduler( SchedulerFactory schedulerFactory ) {
    this.quartzSchedulerFactory = schedulerFactory;
  }

  public QuartzScheduler() {
    this.quartzSchedulerFactory = new StdSchedulerFactory();

    logger.info( "----------------------------------------" );
    logger.info( "email-source:  " + PentahoSystem.getSystemSetting( "email-source", "pentaho" ) );
    logger.info( "----------------------------------------" );
  }

  /**
   * Overrides the default Quartz {@link SchedulerFactory}. Note: depending on the type of scheduler you are setting
   * here, there may be initializing required prior to this setter being called. Only the
   * {@link SchedulerFactory#getScheduler()} will be called later, so the factory set here must already be in a state
   * where that invocation will be successful.
   *
   * @param quartzSchedulerFactory the quartz factory to use for generating scheduler instances
   */
  public void setQuartzSchedulerFactory( SchedulerFactory quartzSchedulerFactory ) throws SchedulerException {
    this.quartzSchedulerFactory = quartzSchedulerFactory;
    if ( quartzSchedulerInstance != null ) {
      this.shutdown();
      quartzSchedulerInstance = null;
    }
  }

  public Scheduler getQuartzScheduler() throws org.quartz.SchedulerException {
    if ( quartzSchedulerInstance == null ) {
      /*
       * Currently, quartz will always give you the same scheduler object when any factory instance is asked for a
       * scheduler. In other words there is no such thing as scheduler-level isolation. If we really need multiple
       * isolated scheduler instances, we should investigate named schedulers, but this API getScheduler() will not help
       * us in that regard.
       */
      quartzSchedulerInstance = quartzSchedulerFactory.getScheduler();
    }

    logger.debug( "Using quartz scheduler " + quartzSchedulerInstance );
    return quartzSchedulerInstance;
  }

  private void setQuartzScheduler( Scheduler quartzScheduler ) {
    this.quartzSchedulerInstance = quartzScheduler;
  }

  /**
   * {@inheritDoc}
   */
  public Job createJob( String jobName, String actionId, Map<String, Object> jobParams, IJobTrigger trigger )
    throws SchedulerException {
    return createJob( jobName, actionId, jobParams, trigger, null );
  }

  /**
   * {@inheritDoc}
   */
  public Job createJob( String jobName, Class<? extends IAction> action, Map<String, Object> jobParams,
                        IJobTrigger trigger ) throws SchedulerException {
    return createJob( jobName, action, jobParams, trigger, null );
  }

  /**
   * {@inheritDoc}
   */
  public Job createJob( String jobName, Class<? extends IAction> action, Map<String, Object> jobParams,
                        IJobTrigger trigger, IBackgroundExecutionStreamProvider outputStreamProvider )
    throws SchedulerException {

    if ( action == null ) {
      throw new SchedulerException(
        Messages.getString( QUARTZ_SCHEDULER_ERROR_0003_ACTION_IS_NULL ) );
    }

    if ( jobParams == null ) {
      jobParams = new HashMap<>();
    }

    jobParams.put( IScheduler.RESERVEDMAPKEY_ACTIONCLASS, action.getName() );
    Job ret = createJob( jobName, jobParams, trigger, outputStreamProvider );
    ret.setSchedulableClass( action.getName() );
    return ret;
  }

  /**
   * {@inheritDoc}
   */
  public Job createJob( String jobName, String actionId, Map<String, Object> jobParams, IJobTrigger trigger,
                        IBackgroundExecutionStreamProvider outputStreamProvider ) throws SchedulerException {
    if ( StringUtils.isEmpty( actionId ) ) {
      throw new SchedulerException(
        Messages.getString( QUARTZ_SCHEDULER_ERROR_0003_ACTION_IS_NULL ) );
    }

    if ( jobParams == null ) {
      jobParams = new HashMap<>();
    }

    jobParams.put( RESERVEDMAPKEY_ACTIONID, actionId );
    Job ret = createJob( jobName, jobParams, trigger, outputStreamProvider );
    ret.setSchedulableClass( "" );
    return ret;
  }

  /** The job parameter that keeps a schedule's repeat count (CWBA-1246). */
  public static final String REPEAT_COUNT = "helix.repeatCount";

  static int repeatCountOf( Object kept ) {
    if ( kept instanceof Number ) {
      return ( (Number) kept ).intValue();
    }
    try {
      return kept == null ? -1 : Integer.parseInt( kept.toString().trim() );
    } catch ( NumberFormatException e ) {
      return -1;
    }
  }

  public static MutableTrigger createQuartzTrigger( IJobTrigger jobTrigger, QuartzJobKey jobId ) throws SchedulerException {
    validateJobTrigger( jobTrigger );

    Date triggerEndDate = getTriggerEndDate( jobTrigger );
    java.util.Calendar startDateCal = getStartDateCalendar( jobTrigger );
    TimeZone tz = getTimeZone( jobTrigger );

    if ( jobTrigger instanceof ComplexJobTrigger ) {
      return createComplexQuartzTrigger( (ComplexJobTrigger) jobTrigger, jobId, triggerEndDate, tz );
    } else if ( jobTrigger instanceof SimpleJobTrigger ) {
      return createSimpleQuartzTrigger( (SimpleJobTrigger) jobTrigger, jobId, triggerEndDate, startDateCal, tz );
    } else {
      throw new SchedulerException( Messages.getString(
        QUARTZ_SCHEDULER_ERROR_0002_TRIGGER_WRONG_TYPE ) );
    }
  }

  private static void validateJobTrigger( IJobTrigger jobTrigger ) throws SchedulerException {
    if ( jobTrigger == null ) {
      throw new SchedulerException( "jobTrigger cannot be null" );
    }
  }

  private static Date getTriggerEndDate( IJobTrigger jobTrigger ) {
    if ( jobTrigger.getEndTime() != null ) {
      java.util.Calendar endDateCal = getEndDateCalFromTrigger( jobTrigger );
      return endDateCal.getTime();
    }
    return null;
  }

  private static java.util.Calendar getStartDateCalendar( IJobTrigger jobTrigger ) {
    if ( jobTrigger.getStartHour() >= 0 ) {
      return getStartDateCalFromTrigger( jobTrigger );
    } else {
      java.util.Calendar startDateCal = java.util.Calendar.getInstance();
      startDateCal.setTime( jobTrigger.getStartTime() != null ? jobTrigger.getStartTime() : new Date() );
      return startDateCal;
    }
  }

  private static TimeZone getTimeZone( IJobTrigger jobTrigger ) {
    return jobTrigger.getTimeZone() != null ? TimeZone.getTimeZone( jobTrigger.getTimeZone() ) : null;
  }

  private static MutableTrigger createComplexQuartzTrigger( ComplexJobTrigger complexJobTrigger, QuartzJobKey jobId,
                                                           Date triggerEndDate, TimeZone tz ) throws SchedulerException {
    try {
      CronTriggerImpl cronTrigger = new CronTriggerImpl();
      cronTrigger.setName( jobId.toString() );
      cronTrigger.setGroup( jobId.getUserName() );
      cronTrigger.setCronExpression( complexJobTrigger.getCronString() != null
        ? complexJobTrigger.getCronString()
        : QuartzCronStringFactory.createCronString( complexJobTrigger ) );
      if ( tz != null ) {
        cronTrigger.setTimeZone( tz );
      }
      if ( triggerEndDate != null ) {
        cronTrigger.setEndTime( triggerEndDate );
      }
      return cronTrigger;
    } catch ( ParseException e ) {
      throw new SchedulerException( Messages.getInstance().getString(
        QUARTZ_SCHEDULER_ERROR_0001_FAILED_TO_SCHEDULE_JOB, jobId.getJobName() ), e );
    }
  }

  private static MutableTrigger createSimpleQuartzTrigger( SimpleJobTrigger simpleTrigger, QuartzJobKey jobId,
                                                          Date triggerEndDate, java.util.Calendar startDateCal,
                                                          TimeZone tz ) throws SchedulerException {
    try {
      CalendarIntervalTriggerImpl calendarIntervalTrigger = new CalendarIntervalTriggerImpl();
      configureSimpleTrigger( simpleTrigger, calendarIntervalTrigger, triggerEndDate, startDateCal, tz );
      calendarIntervalTrigger.setKey( new TriggerKey( jobId.toString(), jobId.getUserName() ) );
      return calendarIntervalTrigger;
    } catch ( IllegalArgumentException e ) {
      throw new SchedulerException( Messages.getInstance().getString(
        QUARTZ_SCHEDULER_ERROR_0001_FAILED_TO_SCHEDULE_JOB, jobId.getJobName() ), e );
    }
  }

  private static void configureSimpleTrigger( SimpleJobTrigger simpleTrigger, CalendarIntervalTriggerImpl calendarIntervalTrigger,
                                             Date triggerEndDate, java.util.Calendar startDateCal, TimeZone tz ) {
    // SECONDS is defined as the default, since in 9.x the RepeatInterval value is expressed in seconds,
    // So the RepeatInterval for schedules coming from 9.x (not including UiPassParam) should be interpreted in seconds
    if ( simpleTrigger.getUiPassParam() == null ) {
      simpleTrigger.setUiPassParam( UI_PASS_PARAM_SECONDS );
      logger.debug( "UiPassParam is null, defaulting to " + UI_PASS_PARAM_SECONDS );
    }

    long interval = simpleTrigger.getRepeatInterval();
    int triggerInterval = calculateTriggerInterval( simpleTrigger, interval );
    DateBuilder.IntervalUnit intervalUnit = determineIntervalUnit( simpleTrigger );

    calendarIntervalTrigger.setRepeatInterval( triggerInterval );
    calendarIntervalTrigger.setRepeatIntervalUnit( intervalUnit );
    calendarIntervalTrigger.setMisfireInstruction( CalendarIntervalTrigger.MISFIRE_INSTRUCTION_FIRE_ONCE_NOW );

    if ( UI_PASS_PARAM_RUN_ONCE.equalsIgnoreCase( simpleTrigger.getUiPassParam() ) ) {
      // special case for RUN_ONCE; set the end date to one hour after the start time to ensure that 
      // quartz deletes the trigger after it fires once
      java.util.Calendar endDateCal = (java.util.Calendar) startDateCal.clone();
      endDateCal.add( java.util.Calendar.HOUR, 1 );
      triggerEndDate = endDateCal.getTime();
    }
    if ( triggerEndDate != null ) {
      calendarIntervalTrigger.setEndTime( triggerEndDate );
    }

  
    calendarIntervalTrigger.setStartTime( startDateCal.getTime() );
    if ( tz != null ) {
      calendarIntervalTrigger.setTimeZone( tz );
    }
    // CWBA-1246: a calendar-interval trigger has no repeat count, so "repeat N more times" was dropped and the
    // schedule repeated without end. It is kept as the time of its last run, unless the end time comes first.
    int repeats = simpleTrigger.getRepeatCount();
    if ( repeats > 0 && !UI_PASS_PARAM_RUN_ONCE.equalsIgnoreCase( simpleTrigger.getUiPassParam() ) ) {
      Date last = lastFireTime( calendarIntervalTrigger, repeats );
      // Quartz ends before the end time, so the end is just after the last run (runs are at least a second apart)
      Date end = last == null ? null : new Date( last.getTime() + 1 );
      if ( end != null && ( triggerEndDate == null || end.before( triggerEndDate ) ) ) {
        calendarIntervalTrigger.setEndTime( end );
      }
    }
  }

  /** Repeat counts above this are taken as "without end" (an end that far off is the same, and isn't worth computing). */
  static final int MOST_REPEATS = 1_000_000;

  /**
   * The time of the trigger's run after its first and {@code repeats} more, by its own calendar (so a daily run keeps
   * its time of day over a daylight-saving change); null when there are more than {@link #MOST_REPEATS}.
   */
  static Date lastFireTime( CalendarIntervalTriggerImpl trigger, int repeats ) {
    if ( repeats > MOST_REPEATS ) {
      return null;
    }
    Date end = trigger.getEndTime();
    trigger.setEndTime( null );
    try {
      Date fire = trigger.getFireTimeAfter( new Date( trigger.getStartTime().getTime() - 1 ) );
      for ( int i = 0; i < repeats && fire != null; i++ ) {
        fire = trigger.getFireTimeAfter( fire );
      }
      return fire;
    } finally {
      trigger.setEndTime( end );
    }
  }

  public static int calculateTriggerInterval( SimpleJobTrigger simpleTrigger, long interval ) {
    if ( simpleTrigger.getUiPassParam() == null ) {
      throw new IllegalArgumentException( "Invalid UiPassParam: " + simpleTrigger.getUiPassParam() );
    }

    switch ( simpleTrigger.getUiPassParam().toUpperCase() ) {
      case UI_PASS_PARAM_SECONDS:
        return (int) interval;
      case UI_PASS_PARAM_MINUTES:
        return (int) interval / 60;
      case UI_PASS_PARAM_HOURS:
        return (int) interval / 3600;
      case UI_PASS_PARAM_DAILY:
        return (int) interval / 86400;
      case UI_PASS_PARAM_RUN_ONCE:
        return 2; // Special case for RUN_ONCE
      default:
        throw new IllegalArgumentException( "Invalid UiPassParam: " + simpleTrigger.getUiPassParam() );
    }
  }

  private static DateBuilder.IntervalUnit determineIntervalUnit( SimpleJobTrigger simpleTrigger ) {
    if ( simpleTrigger.getUiPassParam() == null ) {
      throw new IllegalArgumentException( "Invalid UiPassParam: " + simpleTrigger.getUiPassParam() );
    }

    switch ( simpleTrigger.getUiPassParam().toUpperCase() ) {
      case UI_PASS_PARAM_SECONDS:
        return DateBuilder.IntervalUnit.SECOND;
      case UI_PASS_PARAM_MINUTES:
        return DateBuilder.IntervalUnit.MINUTE;
      case UI_PASS_PARAM_HOURS:
        return DateBuilder.IntervalUnit.HOUR;
      case UI_PASS_PARAM_DAILY:
        return DateBuilder.IntervalUnit.DAY;
      case UI_PASS_PARAM_RUN_ONCE:
        return DateBuilder.IntervalUnit.YEAR; // Special case for RUN_ONCE
      default:
        throw new IllegalArgumentException( "Invalid UiPassParam: " + simpleTrigger.getUiPassParam() );
    }
  }

  private JobDetail createJobDetails( QuartzJobKey jobId, Map<String, Object> jobParams ) {
    jobParams.put( RESERVEDMAPKEY_ACTIONUSER, jobId.getUserName() );
    return JobBuilder.newJob( BlockingQuartzJob.class )
     .withIdentity( jobId.toString(), jobId.getUserName() )
     .setJobData( new JobDataMap( jobParams ) )
     .requestRecovery( isSharedStore() )
     .build();
  }

  /** A job the scheduler made to retry a failed run once (see ActionAdapterQuartzJob). */
  static boolean isRestart( JobDetail jobDetail ) {
    Object flag = jobDetail.getJobDataMap() == null ? null : jobDetail.getJobDataMap().get( RESERVEDMAPKEY_RESTART_FLAG );
    return flag != null && Boolean.parseBoolean( String.valueOf( flag ) );
  }

  /** Whether several servers share this scheduler's store (Quartz clustering). */
  boolean isSharedStore() {
    try {
      return getQuartzScheduler().getMetaData().isJobStoreClustered();
    } catch ( Exception e ) {
      return false;
    }
  }

  /**
   * CWBA-606 (decided 2026-12-22): with a shared store, a run cut off by a dying server runs again on another one.
   * Schedules made before that don't ask Quartz for it yet; this sets it on each of them, in place.
   *
   * @return how many schedules were changed
   */
  public int requestRecoveryForAll() throws SchedulerException {
    int changed = 0;
    try {
      Scheduler scheduler = getQuartzScheduler();
      for ( String group : scheduler.getJobGroupNames() ) {
        for ( JobKey key : scheduler.getJobKeys( GroupMatcher.jobGroupEquals( group ) ) ) {
          jobDetailLock.writeLock().lock();
          try {
            JobDetail old = scheduler.getJobDetail( key );
            if ( old == null || old.requestsRecovery() ) {
              continue;
            }
            JobBuilder b = JobBuilder.newJob( old.getJobClass() ).withIdentity( key ).usingJobData( old.getJobDataMap() )
              .storeDurably( old.isDurable() ).requestRecovery( true );
            if ( old.getDescription() != null ) {
              b.withDescription( old.getDescription() );
            }
            scheduler.addJob( b.build(), true, true );
            changed++;
          } finally {
            jobDetailLock.writeLock().unlock();
          }
        }
      }
    } catch ( org.quartz.SchedulerException e ) {
      throw new SchedulerException( e );
    }
    if ( changed > 0 ) {
      logger.info( changed + " schedule(s) now run again on another server when theirs stops mid-run" );
    }
    return changed;
  }

  private Calendar createQuartzCalendar( ComplexJobTrigger complexJobTrigger ) {
    Calendar triggerCalendar = null;
    if ( complexJobTrigger.getStartHour() > -1 ) {
      java.util.Calendar startDateCal = getStartDateCalFromTrigger( complexJobTrigger );
      if ( complexJobTrigger.getEndTime() != null ) {
        java.util.Calendar endDateCal = getEndDateCalFromTrigger( complexJobTrigger );
        triggerCalendar = new QuartzSchedulerAvailability( Date.from( startDateCal.toInstant() ), Date.from( endDateCal.toInstant() ) );
      } else {
        triggerCalendar = new QuartzSchedulerAvailability( Date.from( startDateCal.toInstant() ), null );
      }
    } else if ( ( complexJobTrigger.getStartTime() != null ) || ( complexJobTrigger.getEndTime() != null ) ) {
      triggerCalendar =
        new QuartzSchedulerAvailability( complexJobTrigger.getStartTime(), complexJobTrigger.getEndTime() );
    }
    return triggerCalendar;
  }

  private static java.util.Calendar getStartDateCalFromTrigger( IJobTrigger jobTrigger ) {
    java.util.Calendar startDateCal = java.util.Calendar.getInstance();
    startDateCal.clear();
    if ( null != jobTrigger.getTimeZone() ) {
      TimeZone tz = TimeZone.getTimeZone( jobTrigger.getTimeZone() );
      startDateCal.setTimeZone( tz );
    }
    startDateCal.set( jobTrigger.getStartYear() + 1900, jobTrigger.getStartMonth(), jobTrigger.getStartDay() );
    startDateCal.set( java.util.Calendar.HOUR_OF_DAY, jobTrigger.getStartHour() );
    startDateCal.set( java.util.Calendar.MINUTE, jobTrigger.getStartMin() );
    startDateCal.set( java.util.Calendar.SECOND, 0 );
    return startDateCal;
  }

  private static java.util.Calendar getEndDateCalFromTrigger( IJobTrigger jobTrigger ) {
    java.util.Calendar cal = java.util.Calendar.getInstance();
    cal.clear();
    if ( null != jobTrigger.getTimeZone() ) {
      TimeZone tz = TimeZone.getTimeZone( jobTrigger.getTimeZone() );
      cal.setTimeZone( tz );
    }
    cal.set( jobTrigger.getEndTime().getYear() + 1900, jobTrigger.getEndTime().getMonth(),
      jobTrigger.getEndTime().getDate(), jobTrigger.getEndTime().getHours(), jobTrigger.getEndTime().getMinutes() );
    return cal;
  }

  /**
   * {@inheritDoc}
   */
  protected Job createJob( String jobName, Map<String, Object> jobParams, IJobTrigger trigger,
                           IBackgroundExecutionStreamProvider outputStreamProvider ) throws SchedulerException {
    return createJob( jobName, jobParams, trigger, outputStreamProvider, null );
  }

  /**
   * Creates a job that may exist only once in the schedule store, such as a system job that every server creates at
   * start-up when it finds none (CWBA-605). The job gets a fixed id instead of a random one, so when several servers
   * sharing one store start together, the store keeps the first and refuses the others.
   *
   * @return the job, or {@code null} when a job with this name and owner already exists under its fixed id
   */
  public Job createJobOnce( String jobName, Class<? extends IAction> action, Map<String, Object> jobParams,
                            IJobTrigger trigger ) throws SchedulerException {
    if ( action == null ) {
      throw new SchedulerException( Messages.getString( QUARTZ_SCHEDULER_ERROR_0003_ACTION_IS_NULL ) );
    }
    Map<String, Object> params = jobParams == null ? new HashMap<>() : new HashMap<>( jobParams );
    params.put( IScheduler.RESERVEDMAPKEY_ACTIONCLASS, action.getName() );
    try {
      Job ret = createJob( jobName, params, trigger, null, ONCE_ID );
      ret.setSchedulableClass( action.getName() );
      return ret;
    } catch ( SchedulerException e ) {
      if ( e.getCause() instanceof ObjectAlreadyExistsException ) {
        logger.info( "Job " + jobName + " already exists in the schedule store; not created again" );
        return null;
      }
      throw e;
    }
  }

  /** The id part of a job created by {@link #createJobOnce}. */
  static final String ONCE_ID = "once";

  private Job createJob( String jobName, Map<String, Object> jobParams, IJobTrigger trigger,
                         IBackgroundExecutionStreamProvider outputStreamProvider, String fixedId )
    throws SchedulerException {

    String curUser = getCurrentUser();

    // determine if the job params tell us who owns the job
    Serializable jobOwner = (Serializable) jobParams.get( RESERVEDMAPKEY_ACTIONUSER );
    if ( jobOwner != null && !jobOwner.toString().isEmpty() ) {
      curUser = jobOwner.toString();
    }

    QuartzJobKey jobId = fixedId == null ? new QuartzJobKey( jobName, curUser )
      : QuartzJobKey.withId( jobName, curUser, fixedId );
    // CWBA-701: an edit that keeps the schedule's name and owner changes it in place, under its own id
    JobKey replacing = REPLACING.get();
    boolean inPlace = false;
    if ( replacing != null && fixedId == null ) {
      QuartzJobKey old = QuartzJobKey.parse( replacing.getName() );
      if ( jobName.equals( old.getJobName() ) && curUser.equals( old.getUserName() ) ) {
        jobId = old;
        inPlace = true;
      }
    }
    logger.debug( " QuartzScheduler has received a request to createJob with jobId " + jobId );

    MutableTrigger quartzTrigger = createQuartzTrigger( trigger, jobId );

    Calendar triggerCalendar =
      quartzTrigger instanceof CronTrigger ? createQuartzCalendar( (ComplexJobTrigger) trigger ) : null;

    if ( outputStreamProvider != null ) {
      jobParams.put( RESERVEDMAPKEY_STREAMPROVIDER, outputStreamProvider );
    }

    if ( trigger.getUiPassParam() != null ) {
      jobParams.put( RESERVEDMAPKEY_UIPASSPARAM, trigger.getUiPassParam() );
    }
    // CWBA-1246: the repeat count asked for, which the trigger keeps only as its end time, for reading the schedule back
    if ( trigger instanceof SimpleJobTrigger && ( (SimpleJobTrigger) trigger ).getRepeatCount() > 0
      && !UI_PASS_PARAM_RUN_ONCE.equalsIgnoreCase( trigger.getUiPassParam() ) ) {
      jobParams.put( REPEAT_COUNT, ( (SimpleJobTrigger) trigger ).getRepeatCount() );
    } else {
      jobParams.remove( REPEAT_COUNT );
    }

    if ( !jobParams.containsKey( RESERVEDMAPKEY_LINEAGE_ID ) ) {
      String uuid = UUID.randomUUID().toString();
      jobParams.put( RESERVEDMAPKEY_LINEAGE_ID, uuid );
    }

    if ( trigger.getStartTime() != null ) {
      jobParams.put( RESERVEDMAPKEY_START_TIME, trigger.getStartTime() );
    }

    JobDetail jobDetail = createJobDetails( jobId, jobParams );

    try {
      Scheduler scheduler = getQuartzScheduler();
      if ( triggerCalendar != null ) {
        // a fixed id may meet the calendar of an earlier attempt that stopped before its job was stored
        scheduler.addCalendar( jobId.toString(), triggerCalendar, fixedId != null || inPlace, inPlace );
        quartzTrigger.setCalendarName( jobId.toString() );
      }
      logger.debug(
        MessageFormat.format( "Scheduling job {0} with trigger {1} and job parameters [ {2} ]", jobId,
          trigger, prettyPrintMap( jobParams ) ) );

      if ( quartzTrigger instanceof CronTrigger ) {
        Serializable timezone = (Serializable) jobParams.get( "timezone" );
        if ( timezone != null ) {
          setTimezone( (CronTrigger) quartzTrigger, timezone.toString() );
        }
      }

      jobDetailLock.writeLock().lock();
      try {
        if ( inPlace ) {
          replaceInPlace( scheduler, jobDetail, quartzTrigger, triggerCalendar != null );
          REPLACED_IN_PLACE.set( Boolean.TRUE );
        } else {
          scheduler.scheduleJob( jobDetail, quartzTrigger );
        }
      } finally {
        jobDetailLock.writeLock().unlock();
      }

      logger.debug( MessageFormat.format( "Scheduled job {0} successfully", jobId ) );
    } catch ( org.quartz.SchedulerException e ) {
      throw new SchedulerException( Messages.getInstance().getString(
        QUARTZ_SCHEDULER_ERROR_0001_FAILED_TO_SCHEDULE_JOB, jobName ), e );
    }

    Job job = new Job();
    job.setJobParams( jobParams );
    job.setJobTrigger( (JobTrigger) trigger );
    job.setNextRun( quartzTrigger.getNextFireTime() );
    job.setLastRun( getLastRun( quartzTrigger ) );
    job.setJobId( jobId.toString() );
    job.setJobName( jobName );
    job.setUserName( curUser );
    job.setState( JobState.NORMAL );

    return job;
  }

  /** CWBA-701: the job being replaced by the edit running on this thread, if any. */
  private static final ThreadLocal<JobKey> REPLACING = new ThreadLocal<>();
  private static final ThreadLocal<Boolean> REPLACED_IN_PLACE = new ThreadLocal<>();

  /** Creates a schedule's new version; for {@link #replacing}. */
  public interface Replacement<T> {
    T create() throws Exception;
  }

  public void setEditLock( ScheduleEditLock editLock ) {
    this.editLock = editLock;
  }

  ScheduleEditLock getEditLock() {
    return editLock;
  }

  /**
   * CWBA-701: changes the schedule {@code oldJobId}. {@code create} makes the new version through the usual
   * {@code createJob} path; when it keeps the name and owner, that stores it in place under the old id (job data and
   * trigger replaced, no copy at any moment), otherwise the old schedule is removed after the new one is stored. All
   * of it happens under the {@link ScheduleEditLock}, so edits on different servers take turns.
   *
   * @throws ScheduleGoneException when the schedule no longer exists (removed, or replaced by another edit)
   */
  public <T> T replacing( String oldJobId, Replacement<T> create ) throws Exception {
    JobKey oldKey = new JobKey( oldJobId, QuartzJobKey.parse( oldJobId ).getUserName() );
    try ( ScheduleEditLock.Held held = editLock.lock() ) {
      if ( getJobDetail( oldKey ) == null ) {
        throw new ScheduleGoneException( oldJobId );
      }
      REPLACING.set( oldKey );
      REPLACED_IN_PLACE.remove();
      T created = create.create();
      if ( !Boolean.TRUE.equals( REPLACED_IN_PLACE.get() ) ) {
        removeJob( oldJobId );
      }
      return created;
    } finally {
      REPLACING.remove();
      REPLACED_IN_PLACE.remove();
    }
  }

  /** Replaces a job's data and its trigger, keeping its key: what an edit that keeps the name and owner does. */
  private void replaceInPlace( Scheduler scheduler, JobDetail jobDetail, MutableTrigger trigger, boolean hasCalendar )
    throws org.quartz.SchedulerException {
    trigger.setJobKey( jobDetail.getKey() );
    scheduler.addJob( jobDetail, true, true );
    if ( scheduler.rescheduleJob( trigger.getKey(), trigger ) == null ) {
      scheduler.scheduleJob( trigger );
    }
    if ( !hasCalendar ) {
      // a cron schedule edited into a simple one leaves its calendar behind otherwise
      scheduler.deleteCalendar( jobDetail.getKey().getName() );
    }
  }

  @Override
  public void updateJob( String jobId, Map<String, Object> jobParams, IJobTrigger trigger ) throws SchedulerException {
    throw new UnsupportedOperationException();
  }

  /**
   * {@inheritDoc}
   */
  public Map<IScheduleSubject, IComplexJobTrigger> getAvailabilityWindows() {
    // Not implemented
    return Collections.emptyMap();
  }

  /**
   * {@inheritDoc}
   */
  public List<IJobResult> getJobHistory( String jobId ) {
    // Not implemented
    return Collections.emptyList();
  }

  /**
   * {@inheritDoc}
   */
  public void triggerNow( String jobId ) throws SchedulerException {
    try {
      QuartzJobKey quartzJobKey = QuartzJobKey.parse( jobId );
      JobKey jobKey = new JobKey( jobId, quartzJobKey.getUserName() );
      getQuartzScheduler().triggerJob( jobKey );
    } catch ( org.quartz.SchedulerException e ) {
      throw new SchedulerException( Messages.getInstance().getString(
        QUARTZ_SCHEDULER_ERROR_0007_FAILED_TO_GET_JOB, jobId ), e );
    }
  }

  /**
   * Saves the actual execution timestamp when a job successfully executes.
   * This timestamp is used for the Last Run field and only updates when the job actually runs,
   * not when it's blocked by blockout periods.
   *
   * This method is thread-safe and prevents race conditions where multiple concurrent executions
   * might try to update the timestamp. If a newer execution timestamp already exists, older
   * timestamps are ignored to ensure Last Run always reflects the most recent actual execution.
   *
   * @param jobKey the key of the executed job
   * @param executionTime the time the job was executed
   * @throws org.quartz.SchedulerException if there is an error accessing the scheduler
   */
  protected void saveExecutionDate( JobKey jobKey, Date executionTime ) throws org.quartz.SchedulerException {
    jobDetailLock.writeLock().lock();
    try {
      JobDetail oldJobDetail = getJobDetail( jobKey );
      if ( oldJobDetail == null ) {
        return;
      }

      JobDataMap jobDataMap = new JobDataMap( oldJobDetail.getJobDataMap() );
      Object oldValue = jobDataMap.get( RESERVEDMAPKEY_LAST_EXECUTION_TIME );
      // If the new execution time is before the currently stored execution time,
      // do not update to ensure Last Run reflects the most recent execution
      if ( oldValue instanceof Date && executionTime.before( (Date) oldValue ) ) {
        return;
      }
      jobDataMap.put( RESERVEDMAPKEY_LAST_EXECUTION_TIME, executionTime );

      // CWBA-602: replace the job's data in place; its trigger isn't touched, so nothing can fire early and no
      // normalization is needed. Deleting and re-creating the job (as before) could bring back a schedule that
      // another server removed or edited in between, and the schedule then ran twice.
      Scheduler scheduler = getQuartzScheduler();
      scheduler.addJob( recreateJobDetail( oldJobDetail, jobKey, jobDataMap ), true, true );

      // The store adds the job if it was removed after it was read above; a schedule without a trigger never
      // runs, so such a copy is removed again rather than left behind.
      if ( !oldJobDetail.isDurable() && scheduler.getTriggersOfJob( jobKey ).isEmpty() ) {
        scheduler.deleteJob( jobKey );
      }
    } finally {
      jobDetailLock.writeLock().unlock();
    }
  }

  /**
   * Rebuilds a job's trigger with a normalized start time. This is necessary because Quartz's
   * {@code CalendarIntervalTrigger} uses {@code MISFIRE_INSTRUCTION_FIRE_ONCE_NOW} by default, which causes the
   * trigger to fire immediately whenever Quartz detects that {@code nextFireTime} is in the past, as it is after a
   * paused schedule is resumed. Without rebuilding the trigger with a future start time, resuming would produce an
   * unintended immediate execution.
   *
   * <p>Only the trigger is replaced ({@link Scheduler#rescheduleJob}); the job and its data stay as they are, and a
   * schedule removed meanwhile (for example by another server) is not brought back (CWBA-602). The original trigger
   * state (e.g. PAUSED) is restored after rescheduling.</p>
   *
   * @param jobKey the key identifying the job to normalize
   * @throws org.quartz.SchedulerException if there is an error accessing the scheduler
   */
  private void normalizeTriggerStartTime( JobKey jobKey ) throws org.quartz.SchedulerException {
    jobDetailLock.writeLock().lock();
    try {
      Trigger oldTrigger = getSingleJobTrigger( jobKey );
      if ( oldTrigger == null ) {
        return;
      }

      Trigger newTrigger = recreateTriggerWithNewStartTime( oldTrigger );
      if ( newTrigger == null ) {
        // The trigger has no future fire time (e.g. run-once or end-dated schedule whose lifecycle
        // is complete). Rescheduling with a past startTime would cause an immediate misfire execution
        // and an infinite loop, so normalization is skipped.
        return;
      }

      Scheduler scheduler = getQuartzScheduler();
      Trigger.TriggerState oldTriggerState = scheduler.getTriggerState( oldTrigger.getKey() );
      if ( scheduler.rescheduleJob( oldTrigger.getKey(), newTrigger ) != null ) {
        restoreTriggerState( scheduler, oldTriggerState, newTrigger );
      }
    } finally {
      jobDetailLock.writeLock().unlock();
    }
  }

  /**
   * Rebuilds a {@link JobDetail} preserving the original job class, identity, durability, recovery settings,
   * and description, but with a new {@link JobDataMap}. This is needed because Quartz does not allow
   * in-place mutation of a scheduled job's data map; the job must be deleted and rescheduled with a new
   * {@link JobDetail} instance to persist changes such as the last execution timestamp.
   *
   * @param oldJobDetail the original job detail to copy settings from
   * @param jobKey the job identity key
   * @param jobDataMap the (potentially updated) job data map to attach to the new detail
   * @return a new {@link JobDetail} with the same configuration but the provided data map
   */
  private JobDetail recreateJobDetail( JobDetail oldJobDetail, JobKey jobKey, JobDataMap jobDataMap ) {
    JobBuilder jobBuilder = JobBuilder.newJob( oldJobDetail.getJobClass() )
      .withIdentity( jobKey )
      .usingJobData( jobDataMap )
      .storeDurably( oldJobDetail.isDurable() )
      .requestRecovery( oldJobDetail.requestsRecovery() );

    if ( oldJobDetail.getDescription() != null ) {
      jobBuilder.withDescription( oldJobDetail.getDescription() );
    }

    return jobBuilder.build();
  }

  /**
   * Recreates a trigger with the same properties as the old one, but with a normalized start time
   * to avoid duplicated executions due to misfire instructions.
   *
   * <p>Returns {@code null} when the trigger has no future fire time — for example, a run-once
   * schedule or a job whose {@code endTime} has already lapsed. In that case the caller must
   * <em>not</em> reschedule the trigger; doing so with a past {@code startTime} combined with
   * {@code MISFIRE_INSTRUCTION_FIRE_ONCE_NOW} would produce an immediate execution and an
   * infinite rescheduling loop.</p>
   *
   * @param oldTrigger the trigger to recreate
   * @return a new trigger with an updated start time preserving original properties,
   *         or {@code null} if the trigger has no future fire times
   */
  private Trigger recreateTriggerWithNewStartTime( Trigger oldTrigger ) {
    Date normalizedStartTime = getNextFireTimeInFuture( oldTrigger );
    if ( normalizedStartTime == null ) {
      return null;
    }

    if ( oldTrigger instanceof CalendarIntervalTrigger calIntOldTrig ) {
      CalendarIntervalScheduleBuilder scheduleBuilder = CalendarIntervalScheduleBuilder.calendarIntervalSchedule()
        .withInterval( calIntOldTrig.getRepeatInterval(), calIntOldTrig.getRepeatIntervalUnit() )
        .inTimeZone( calIntOldTrig.getTimeZone() )
        .preserveHourOfDayAcrossDaylightSavings( calIntOldTrig.isPreserveHourOfDayAcrossDaylightSavings() )
        .skipDayIfHourDoesNotExist( calIntOldTrig.isSkipDayIfHourDoesNotExist() );

      scheduleBuilder = applyMisfireInstruction( scheduleBuilder, calIntOldTrig.getMisfireInstruction() );

      return calIntOldTrig.getTriggerBuilder()
        .withSchedule( scheduleBuilder )
        .startAt( normalizedStartTime )
        .build();
    } else {
      return oldTrigger.getTriggerBuilder()
        .startAt( normalizedStartTime )
        .build();
    }
  }

  /**
   * Returns the next fire time in the future for a trigger, or null if no future fire time exists.
   * If the current {@code nextFireTime} is already in the future, returns it directly; otherwise,
   * computes the next fire time after <em>now</em> using the trigger's interval/schedule.
   *
   * @param trigger the trigger to compute the next fire time for
   * @return a future fire time, or null if the trigger cannot compute a future time
   */
  private Date getNextFireTimeInFuture( Trigger trigger ) {
    Date nextFireTime = trigger.getNextFireTime();
    if ( nextFireTime == null ) {
      return null;
    }

    Date now = new Date();
    return nextFireTime.after( now )
      ? nextFireTime
      : trigger.getFireTimeAfter( now );
  }

  /**
   * Applies the appropriate misfire handling instruction to the schedule builder.
   *
   * @param scheduleBuilder the schedule builder to configure
   * @param misfireInstruction the misfire instruction from the old trigger
   * @return the configured schedule builder
   */
  private CalendarIntervalScheduleBuilder applyMisfireInstruction(
    CalendarIntervalScheduleBuilder scheduleBuilder, int misfireInstruction ) {
    switch ( misfireInstruction ) {
      case Trigger.MISFIRE_INSTRUCTION_IGNORE_MISFIRE_POLICY:
        return scheduleBuilder.withMisfireHandlingInstructionIgnoreMisfires();
      case CalendarIntervalTrigger.MISFIRE_INSTRUCTION_DO_NOTHING:
        return scheduleBuilder.withMisfireHandlingInstructionDoNothing();
      case CalendarIntervalTrigger.MISFIRE_INSTRUCTION_FIRE_ONCE_NOW:
        return scheduleBuilder.withMisfireHandlingInstructionFireAndProceed();
      default:
        return scheduleBuilder;
    }
  }

  /**
   * Restores the trigger's previous state after it has been recreated and scheduled.
   * If the old trigger was in PAUSED state, the new trigger will be paused as well.
   *
   * @param scheduler the Quartz scheduler instance
   * @param oldTriggerState the original state of the trigger before deletion
   * @param newTrigger the newly created trigger that may need to be paused
   * @throws org.quartz.SchedulerException if there is an error pausing the trigger
   */
  private void restoreTriggerState( Scheduler scheduler, Trigger.TriggerState oldTriggerState,
    Trigger newTrigger ) throws org.quartz.SchedulerException {
    if ( oldTriggerState == Trigger.TriggerState.PAUSED ) {
      scheduler.pauseTrigger( newTrigger.getKey() );
    }
  }

  /**
   * Indicates if this trigger was created by quartz internally as a result of a triggerJob call
   *
   * @param trigger the trigger to check
   * @return true if the trigger is a manual trigger, false otherwise
   */
  protected boolean isManualTrigger( Trigger trigger ) {
    return null != trigger.getKey() && null != trigger.getKey().getName() && trigger.getKey().getName().startsWith( "MT_" );
  }

  @Override
  public void setSubjectAvailabilityWindow( IScheduleSubject subject, IComplexJobTrigger window ) {
    // Not implemented
  }

  /**
   * {@inheritDoc}
   */
  @SuppressWarnings( "unchecked" )
  public Job getJob( String jobId ) throws SchedulerException {
    try {
      Scheduler scheduler = getQuartzScheduler();
      QuartzJobKey quartzJobKey = QuartzJobKey.parse( jobId );
      String groupName = quartzJobKey.getUserName();
      JobKey jobKey = new JobKey( jobId, groupName );

      Trigger trigger = getSingleJobTrigger( jobKey );
      if ( trigger == null ) {
        return null;
      }

      Job job = new Job();

      JobDetail jobDetail = getJobDetail( jobKey );
      if ( jobDetail != null ) {
        job.setUserName( jobDetail.getKey().getGroup() );
        JobDataMap jobDataMap = jobDetail.getJobDataMap();
        if ( jobDataMap != null ) {
          job.setJobParams( jobDataMap.getWrappedMap() );
        }
      }

      job.setJobId( jobId );
      setJobTrigger( scheduler, job, trigger );
      return job;
    } catch ( org.quartz.SchedulerException e ) {
      throw new SchedulerException( Messages.getInstance().getString(
        QUARTZ_SCHEDULER_ERROR_0007_FAILED_TO_GET_JOB, jobId ), e );
    }
  }

  /**
   * Retrieves the single trigger associated with a job.
   * The current implementation of the scheduler allows only one trigger per job.
   * If multiple triggers exist, this method returns the first one that is not a manual trigger,
   * as manual triggers are ignored.
   *
   * @param jobKey the unique identifier of the job
   * @return the first non-manual trigger associated with the job, or null if no such trigger exists
   * @throws org.quartz.SchedulerException if there is an error accessing the scheduler
   */
  protected Trigger getSingleJobTrigger( JobKey jobKey ) throws org.quartz.SchedulerException {
    return getQuartzScheduler().getTriggersOfJob( jobKey ).stream()
      .filter( t -> !isManualTrigger( t ) )
      .findFirst()
      .orElse( null );
  }

  /**
   * {@inheritDoc}
   */
  @SuppressWarnings( "unchecked" )
  public List<IJob> getJobs( IJobFilter filter ) throws SchedulerException {
    ArrayList<IJob> jobs = new ArrayList<>();
    try {
      Scheduler scheduler = getQuartzScheduler();
      for ( String groupName : scheduler.getJobGroupNames() ) {
        for ( JobKey jobKey : scheduler.getJobKeys( GroupMatcher.jobGroupEquals( groupName ) ) ) {
          Job job = toJob( scheduler, jobKey );
          if ( job != null && ( ( filter == null ) || filter.accept( job ) ) ) {
            jobs.add( job );
          }
        }
      }
    } catch ( org.quartz.SchedulerException e ) {
      throw new SchedulerException(
        Messages.getString( QUARTZ_SCHEDULER_ERROR_0004_FAILED_TO_LIST_JOBS ), e );
    }
    return jobs;
  }

  /**
   * CWBA-1399: the jobs with the given name (the middle part of the job id, {@link QuartzJobKey}), loading only those.
   * {@link #getJobs(IJobFilter)} loads every job's trigger and data before its filter sees it; the scheduler finds the
   * blockouts before every run, so with thousands of schedules each run read them all. Here the keys are listed in one
   * query, without the job data, and only the matching jobs are read.
   */
  public List<IJob> getJobsNamed( String jobName ) throws SchedulerException {
    ArrayList<IJob> jobs = new ArrayList<>();
    try {
      Scheduler scheduler = getQuartzScheduler();
      for ( JobKey jobKey : scheduler.getJobKeys( GroupMatcher.anyJobGroup() ) ) {
        if ( jobName.equals( jobNameOf( jobKey ) ) ) {
          Job job = toJob( scheduler, jobKey );
          if ( job != null ) {
            jobs.add( job );
          }
        }
      }
    } catch ( org.quartz.SchedulerException e ) {
      throw new SchedulerException(
        Messages.getString( QUARTZ_SCHEDULER_ERROR_0004_FAILED_TO_LIST_JOBS ), e );
    }
    return jobs;
  }

  /** The job name in a key, or null for a key that isn't a job id ({@link QuartzJobKey}). */
  static String jobNameOf( JobKey jobKey ) {
    try {
      return QuartzJobKey.parse( jobKey.getName() ).getJobName();
    } catch ( SchedulerException | RuntimeException e ) {
      return null;
    }
  }

  /** The job under the key, or null when it has no trigger, was deleted meanwhile, or is a retry of a run. */
  private Job toJob( Scheduler scheduler, JobKey jobKey ) throws org.quartz.SchedulerException, SchedulerException {
    String jobId = jobKey.getName();
    Trigger trigger = getSingleJobTrigger( jobKey );
    if ( trigger == null ) {
      return null;
    }
    JobDetail jobDetail = getJobDetail( jobKey );
    if ( jobDetail == null ) {
      // Deleted since the keys were listed: Quartz removes a one-time schedule as soon as it has run, and this
      // list is made before every run (blockout check), so this happens whenever schedules end together.
      logger.debug( "Job deleted while the jobs were listed, left out: " + jobKey );
      return null;
    }
    if ( isRestart( jobDetail ) ) {
      // CWBA-1013: the scheduler's one retry of a failed run belongs to its schedule; it isn't a schedule
      return null;
    }
    Job job = new Job();
    job.setGroupName( jobKey.getGroup() );
    job.setUserName( jobDetail.getKey().getGroup() );
    job.setJobParams( jobDetail.getJobDataMap().getWrappedMap() );

    job.setJobId( jobId );
    setJobTrigger( scheduler, job, trigger );
    job.setJobName( QuartzJobKey.parse( jobId ).getJobName() );
    setJobNextRun( job, trigger );
    job.setLastRun( getLastRun( jobDetail ) );
    return job;
  }

  /** 
   * Gets the last run time for a job based on the actual execution timestamp. This method checks
   * the custom execution time stored in the job data map, which is only updated when the job
   * actually executes, ensuring accurate Last Run values even during blockout periods.
   * 
   * @param trigger the job trigger
   * @return the last run time of the job, or null if the job has never executed
   */
  protected Date getLastRun( Trigger trigger ) {
    JobDetail jobDetail;

    try {
      jobDetail = getJobDetail( trigger.getJobKey() );
    } catch ( org.quartz.SchedulerException e ) {
      logger.warn( "Job not found: " + trigger.getJobKey().toString(), e  );
      return null;
    }

    return getLastRun( jobDetail );
  }

  /**
   * The last run recorded in a job's details.
   *
   * @param jobDetail the job's details; null when the job no longer exists (a one-time schedule is deleted as soon as
   *                  it has run, also while another thread is reading it)
   * @return the last run time of the job, or null if it never executed or no longer exists
   */
  private Date getLastRun( JobDetail jobDetail ) {
    if ( jobDetail == null || jobDetail.getJobDataMap() == null ) {
      return null;
    }
    JobDataMap jobDataMap = jobDetail.getJobDataMap();
    if ( !jobDataMap.containsKey( RESERVEDMAPKEY_LAST_EXECUTION_TIME ) ) {
      return null;
    }

    Object lastExecutionTimeObj = jobDataMap.get( RESERVEDMAPKEY_LAST_EXECUTION_TIME );
    if ( !( lastExecutionTimeObj instanceof Date ) ) {
      return null;
    }

    return (Date) lastExecutionTimeObj;
  }

  protected void setJobNextRun( Job job, Trigger trigger ) {
    job.setNextRun( getNextFireTimeInFuture( trigger ) );
  }

  private void setJobTrigger( Scheduler scheduler, Job job, Trigger trigger ) throws SchedulerException,
    org.quartz.SchedulerException {
    QuartzJobKey jobKey = QuartzJobKey.parse( job.getJobId() );
    String groupName = jobKey.getUserName();

    if ( trigger instanceof SimpleTrigger ) {
      // handle the legacy case where there were still simple triggers in the DB
      SimpleTrigger simpleTrigger = (SimpleTrigger) trigger;
      SimpleJobTrigger simpleJobTrigger = new SimpleJobTrigger();

      simpleJobTrigger.setStartTime( simpleTrigger.getStartTime() );
      simpleJobTrigger.setEndTime( simpleTrigger.getEndTime() );
      int startHour = simpleTrigger.getStartTime().getHours();
      if ( startHour > 12 ) {
        startHour -= 12;
      }
      simpleJobTrigger.setStartHour( startHour );
      simpleJobTrigger.setStartMin( simpleTrigger.getStartTime().getMinutes() );
      simpleJobTrigger.setStartYear( simpleTrigger.getStartTime().getYear() + 1900 );
      simpleJobTrigger.setStartMonth( simpleTrigger.getStartTime().getMonth() - 1 ); // keep java.util.Date compatibility to keep things consistent
      simpleJobTrigger.setStartDay( simpleTrigger.getStartTime().getDate() );
      simpleJobTrigger.setUiPassParam( (String) job.getJobParams().get( RESERVEDMAPKEY_UIPASSPARAM ) );
      long interval = simpleTrigger.getRepeatInterval();
      if ( interval > 0 ) {
        interval /= 1000;
      }
      simpleJobTrigger.setRepeatInterval( interval );
      simpleJobTrigger.setRepeatCount( simpleTrigger.getRepeatCount() );
      job.setJobTrigger( simpleJobTrigger );
    } else if ( trigger instanceof CalendarIntervalTrigger ) {
      CalendarIntervalTrigger calendarIntervalTrigger = (CalendarIntervalTrigger) trigger;
      SimpleJobTrigger simpleJobTrigger = new SimpleJobTrigger();

      setPentahoTriggerDates( simpleJobTrigger,
        calendarIntervalTrigger.getStartTime(),
        calendarIntervalTrigger.getEndTime(),
        calendarIntervalTrigger.getTimeZone() );

      simpleJobTrigger.setUiPassParam( (String) job.getJobParams().get( RESERVEDMAPKEY_UIPASSPARAM ) );
      long interval;

      switch ( calendarIntervalTrigger.getRepeatIntervalUnit() ) {
        case SECOND:
          interval = calendarIntervalTrigger.getRepeatInterval();
          break;
        case MINUTE:
          interval = calendarIntervalTrigger.getRepeatInterval() * 60L;
          break;
        case HOUR:
          interval = calendarIntervalTrigger.getRepeatInterval() * 3600L;
          break;
        case DAY:
          interval = calendarIntervalTrigger.getRepeatInterval() * 86400L;
          break;
        default: //year == run once
          interval = -1;
          break;
      }

      simpleJobTrigger.setRepeatInterval( interval );
      // CWBA-1246: the count asked for (kept as the trigger's end time), else -1, the previous convention
      simpleJobTrigger.setRepeatCount( repeatCountOf( job.getJobParams().get( REPEAT_COUNT ) ) );
      simpleJobTrigger.setTimeZone( calendarIntervalTrigger.getTimeZone().getID() );
      job.setJobTrigger( simpleJobTrigger );

    } else if ( trigger instanceof CronTrigger ) {
      CronTrigger cronTrigger = (CronTrigger) trigger;
      IComplexJobTrigger complexJobTrigger = createComplexTrigger( cronTrigger.getCronExpression() );
      complexJobTrigger.setUiPassParam( (String) job.getJobParams().get( RESERVEDMAPKEY_UIPASSPARAM ) );
      complexJobTrigger.setCronString( cronTrigger.getCronExpression() );
      List<ITimeRecurrence> timeRecurrences = parseRecurrence( complexJobTrigger.getCronString(), 3 );
      if ( !timeRecurrences.isEmpty() ) {
        ITimeRecurrence recurrence = timeRecurrences.get( 0 );
        if ( recurrence instanceof IncrementalRecurrence ) {
          IncrementalRecurrence incrementalRecurrence = (IncrementalRecurrence) recurrence;
          complexJobTrigger.setRepeatInterval( incrementalRecurrence.getIncrement() * 86400L );
        }
      } else if ( UI_PASS_PARAM_DAILY.equals( job.getJobParams().get( RESERVEDMAPKEY_UIPASSPARAM ) ) ) {
        // this is a special case; we know we have a daily schedule and the day of month field was *
        complexJobTrigger.setRepeatInterval( 86400 );
        Object startTime = job.getJobParams().get( RESERVEDMAPKEY_START_TIME );
        if ( startTime instanceof Date ) {
          complexJobTrigger.setStartTime( (Date) startTime );
        }
      }
      job.setJobTrigger( complexJobTrigger );
      if ( trigger.getCalendarName() != null ) {
        Calendar calendar = scheduler.getCalendar( trigger.getCalendarName() );
        if ( calendar instanceof QuartzSchedulerAvailability ) {
          QuartzSchedulerAvailability quartzSchedulerAvailability = (QuartzSchedulerAvailability) calendar;

          setPentahoTriggerDates( complexJobTrigger,
            quartzSchedulerAvailability.getStartTime(),
            quartzSchedulerAvailability.getEndTime(),
            cronTrigger.getTimeZone() );
        }
      }
      complexJobTrigger.setCronString( ( (CronTrigger) trigger ).getCronExpression() );
      complexJobTrigger.setTimeZone( cronTrigger.getTimeZone().toZoneId().getId() );
    }

    Trigger.TriggerState triggerState = scheduler.getTriggerState( new TriggerKey( job.getJobId(), groupName ) );
    switch ( triggerState ) {
      case NORMAL:
        job.setState( JobState.NORMAL );
        break;
      case BLOCKED:
        job.setState( JobState.BLOCKED );
        break;
      case COMPLETE:
        job.setState( JobState.COMPLETE );
        break;
      case ERROR:
        job.setState( JobState.ERROR );
        break;
      case PAUSED:
        job.setState( JobState.PAUSED );
        break;
      default:
        job.setState( JobState.UNKNOWN );
        break;
    }

    job.setJobName( QuartzJobKey.parse( job.getJobId() ).getJobName() );
    job.setNextRun( trigger.getNextFireTime() );
    job.setLastRun( getLastRun( trigger ) );

  }

  private void setPentahoTriggerDates( IJobTrigger trigger, Date start, Date end, TimeZone timeZone ) {
    ZonedDateTime startTime = ZonedDateTime.ofInstant( start.toInstant(), TimeZone.getDefault().toZoneId() );
    ZonedDateTime clientStartDate = startTime.withZoneSameInstant( timeZone.toZoneId() );

    Date triggerEndDate = end;
    if ( null != triggerEndDate ) {
      ZonedDateTime endTime = ZonedDateTime.ofInstant( triggerEndDate.toInstant(), TimeZone.getDefault().toZoneId() );
      ZonedDateTime cliendEndTime = endTime.withZoneSameInstant( timeZone.toZoneId() );
      triggerEndDate = new Date( cliendEndTime.getYear() - 1900, cliendEndTime.getMonthValue() - 1, cliendEndTime.getDayOfMonth(), cliendEndTime.getHour(), cliendEndTime.getMinute() );
    }

    Date triggerDate = new Date( clientStartDate.getYear() - 1900, clientStartDate.getMonthValue() - 1, clientStartDate.getDayOfMonth(), clientStartDate.getHour(), clientStartDate.getMinute() );
    trigger.setStartTime( triggerDate );
    trigger.setEndTime( triggerEndDate );

    trigger.setStartHour( clientStartDate.getHour() );
    trigger.setStartMin( clientStartDate.getMinute() );
    trigger.setStartYear( clientStartDate.getYear() - 1900 ); // keep java.util.Date compatibility to keep things consistent
    trigger.setStartMonth( clientStartDate.getMonth().getValue() - 1 ); // keep java.util.Date compatibility to keep things consistent
    trigger.setStartDay( clientStartDate.getDayOfMonth() );
  }

  /**
   * {@inheritDoc}
   */
  public Integer getMinScheduleInterval( IScheduleSubject subject ) {
    // Not implemented
    return 0;
  }

  /**
   * {@inheritDoc}
   */
  public ComplexJobTrigger getSubjectAvailabilityWindow( IScheduleSubject subject ) {
    // Not implemented
    return null;
  }

  /**
   * {@inheritDoc}
   */
  public void pause() throws SchedulerException {
    try {
      getQuartzScheduler().standby();
    } catch ( org.quartz.SchedulerException e ) {
      throw new SchedulerException( e );
    }
  }

  /**
   * {@inheritDoc}
   */
  public void pauseJob( String jobId ) throws SchedulerException {
    try {
      Scheduler scheduler = getQuartzScheduler();
      scheduler.pauseJob( new JobKey( jobId, QuartzJobKey.parse( jobId ).getUserName() ) );
    } catch ( org.quartz.SchedulerException e ) {
      throw new SchedulerException( Messages
        .getString( QUARTZ_SCHEDULER_ERROR_0005_FAILED_TO_PAUSE_JOBS ), e );
    }
  }

  /**
   * {@inheritDoc}
   */
  public void removeJob( String jobId ) throws SchedulerException {
    try ( ScheduleEditLock.Held held = editLock.lock() ) {
      removeJobLocked( jobId );
    } catch ( java.sql.SQLException e ) {
      throw new SchedulerException( e );
    }
  }

  private void removeJobLocked( String jobId ) throws SchedulerException {
    jobDetailLock.writeLock().lock();
    try {
      Scheduler scheduler = getQuartzScheduler();
      JobKey key = new JobKey( jobId, QuartzJobKey.parse( jobId ).getUserName() );
      scheduler.deleteJob( key );
      forgetLastFailure( key );
      forgetRuns( key );
      RunQueue queue = RunQueue.active();
      if ( queue != null ) {
        queue.dropQueued( key ); // CWBA-612: its runs waiting in the queue go with it
      }
    } catch ( org.quartz.SchedulerException e ) {
      throw new SchedulerException( Messages
        .getString( QUARTZ_SCHEDULER_ERROR_0005_FAILED_TO_PAUSE_JOBS ), e );
    } finally {
      jobDetailLock.writeLock().unlock();
    }
  }

  /**
   * {@inheritDoc}
   */
  public void start() throws SchedulerException {
    try {
      getQuartzScheduler().start();
    } catch ( org.quartz.SchedulerException e ) {
      throw new SchedulerException( e );
    }
  }

  /**
   * {@inheritDoc}
   */
  public void resumeJob( String jobId ) throws SchedulerException {
    try {
      Scheduler scheduler = getQuartzScheduler();
      JobKey jobKey = new JobKey( jobId, QuartzJobKey.parse( jobId ).getUserName() );
      normalizeTriggerStartTime( jobKey );
      scheduler.resumeJob( jobKey );
    } catch ( org.quartz.SchedulerException e ) {
      throw new SchedulerException( Messages.getString(
        QUARTZ_SCHEDULER_ERROR_0005_FAILED_TO_RESUME_JOBS ), e );
    }
  }

  /**
   * {@inheritDoc}
   */
  public void setAvailabilityWindows( Map<IScheduleSubject, IComplexJobTrigger> availability ) {
    // Not implemented
  }

  /**
   * {@inheritDoc}
   */
  public void setMinScheduleInterval( IScheduleSubject subject, int intervalInSeconds ) {
    // Not implemented
  }

  /**
   * {@inheritDoc}
   */
  public void setSubjectAvailabilityWindow( IScheduleSubject subject, ComplexJobTrigger availability ) {
    // Not implemented
  }

  /**
   * @return
   */
  protected String getCurrentUser() {
    IPentahoSession session = PentahoSessionHolder.getSession();
    if ( session == null ) {
      return null;
    }
    Principal p = SecurityHelper.getInstance().getAuthentication();
    return ( p == null ) ? null : p.getName();
  }

  public IComplexJobTrigger createComplexTrigger( String cronExpression ) {
    ComplexJobTrigger complexJobTrigger = new ComplexJobTrigger();
    complexJobTrigger.setHourlyRecurrence( (ITimeRecurrence) null );
    complexJobTrigger.setMinuteRecurrence( (ITimeRecurrence) null );
    complexJobTrigger.setSecondRecurrence( (ITimeRecurrence) null );

    for ( ITimeRecurrence recurrence : parseRecurrence( cronExpression, 6 ) ) {
      complexJobTrigger.addYearlyRecurrence( recurrence );
    }
    for ( ITimeRecurrence recurrence : parseRecurrence( cronExpression, 4 ) ) {
      complexJobTrigger.addMonthlyRecurrence( recurrence );
    }
    List<ITimeRecurrence> dayOfWeekRecurrences = parseDayOfWeekRecurrences( cronExpression );
    List<ITimeRecurrence> dayOfMonthRecurrences = parseRecurrence( cronExpression, 3 );
    if ( !dayOfWeekRecurrences.isEmpty() && dayOfMonthRecurrences.isEmpty() ) {
      for ( ITimeRecurrence recurrence : dayOfWeekRecurrences ) {
        complexJobTrigger.addDayOfWeekRecurrence( recurrence );
      }
    } else if ( dayOfWeekRecurrences.isEmpty() && !dayOfMonthRecurrences.isEmpty() ) {
      for ( ITimeRecurrence recurrence : dayOfMonthRecurrences ) {
        complexJobTrigger.addDayOfMonthRecurrence( recurrence );
      }
    }
    for ( ITimeRecurrence recurrence : parseRecurrence( cronExpression, 2 ) ) {
      complexJobTrigger.addHourlyRecurrence( recurrence );
    }
    for ( ITimeRecurrence recurrence : parseRecurrence( cronExpression, 1 ) ) {
      complexJobTrigger.addMinuteRecurrence( recurrence );
    }
    for ( ITimeRecurrence recurrence : parseRecurrence( cronExpression, 0 ) ) {
      complexJobTrigger.addSecondRecurrence( recurrence );
    }
    return complexJobTrigger;
  }

  @Override public IComplexJobTrigger createComplexJobTrigger() {
    return new ComplexJobTrigger();
  }


  @Override
  public IComplexJobTrigger createComplexTrigger( Integer year, Integer month, Integer dayOfMonth, Integer dayOfWeek,
                                                  Integer hourOfDay ) {
    return new ComplexJobTrigger();
  }

  @Override
  public ArrayList<IJobScheduleParam> getJobParameters() {
    return new ArrayList<>();
  }

  private static List<ITimeRecurrence> parseDayOfWeekRecurrences( String cronExpression ) {
    List<ITimeRecurrence> dayOfWeekRecurrence = new ArrayList<>();
    String delims = " +";
    String[] tokens = cronExpression.split( delims );
    if ( tokens.length >= 6 ) {
      String dayOfWeekTokens = tokens[ 5 ];
      tokens = dayOfWeekTokens.split( "," );
      if ( ( tokens.length > 1 ) || !( tokens[ 0 ].equals( "*" ) || tokens[ 0 ].equals( "?" ) ) ) {
        RecurrenceList dayOfWeekList = null;
        for ( String token : tokens ) {
          if ( listPattern.matcher( token ).matches() ) {
            if ( dayOfWeekList == null ) {
              dayOfWeekList = new RecurrenceList();
            }
            dayOfWeekList.getValues().add( Integer.parseInt( token ) );
          } else {
            if ( dayOfWeekList != null ) {
              dayOfWeekRecurrence.add( dayOfWeekList );
              dayOfWeekList = null;
            }
            if ( sequencePattern.matcher( token ).matches() ) {
              String[] days = token.split( "-" );
              dayOfWeekRecurrence.add( new SequentialRecurrence( Integer.parseInt( days[ 0 ] ), Integer
                .parseInt( days[ 1 ] ) ) );
            } else if ( intervalPattern.matcher( token ).matches() ) {
              String[] days = token.split( "/" );
              dayOfWeekRecurrence.add( new IncrementalRecurrence( days[ 0 ], Integer
                .parseInt( days[ 1 ] ) ) );
            } else if ( qualifiedDayPattern.matcher( token ).matches() ) {
              String[] days = token.split( "#" );
              dayOfWeekRecurrence
                .add( new QualifiedDayOfWeek( Integer.parseInt( days[ 1 ] ), Integer.parseInt( days[ 0 ] ) ) );
            } else if ( lastDayPattern.matcher( token ).matches() ) {
              DayOfWeek dayOfWeek =
                DayOfWeek.values()[ ( Integer.parseInt( token.substring( 0, token.length() - 1 ) ) - 1 ) % 7 ];
              dayOfWeekRecurrence.add( new QualifiedDayOfWeek( DayOfWeekQualifier.LAST, dayOfWeek ) );
            } else if ( dayOfWeekRangePattern.matcher( token ).matches() ) {
              String[] days = token.split( "-" );
              int start = DayOfWeek.valueOf( days[ 0 ] ).ordinal();
              int finish = DayOfWeek.valueOf( days[ 1 ] ).ordinal();
              dayOfWeekRecurrence.add( new SequentialRecurrence( start, finish ) );
            } else {
              dayOfWeekList = new RecurrenceList();
              dayOfWeekList.getValues().add( DayOfWeek.valueOf( token ).ordinal() );
              dayOfWeekRecurrence.add( dayOfWeekList );
              dayOfWeekList = null;
            }
          }

        }
        if ( dayOfWeekList != null ) {
          dayOfWeekRecurrence.add( dayOfWeekList );
        }
      }
    } else {
      throw new IllegalArgumentException( Messages.getInstance().getErrorString(
        COMPLEX_JOB_TRIGGER_ERROR_0001_INVALID_CRON_EXPRESSION ) );
    }
    return dayOfWeekRecurrence;
  }

  private static List<ITimeRecurrence> parseRecurrence( String cronExpression, int tokenIndex ) {
    List<ITimeRecurrence> timeRecurrence = new ArrayList<>();
    String delims = " +";
    String[] tokens = cronExpression.split( delims );
    if ( tokens.length > tokenIndex ) {
      String timeTokens = tokens[ tokenIndex ];
      tokens = timeTokens.split( "," );
      if ( ( tokens.length > 1 ) || !( tokens[ 0 ].equals( "*" ) || tokens[ 0 ].equals( "?" ) ) ) {
        RecurrenceList timeList = null;
        for ( String token : tokens ) {
          if ( listPattern.matcher( token ).matches() ) {
            if ( timeList == null ) {
              timeList = new RecurrenceList();
            }
            timeList.getValues().add( Integer.parseInt( token ) );
          } else {
            if ( timeList != null ) {
              timeRecurrence.add( timeList );
              timeList = null;
            }
            if ( sequencePattern.matcher( token ).matches() ) {
              String[] days = token.split( "-" );
              timeRecurrence.add( new SequentialRecurrence( Integer.parseInt( days[ 0 ] ),
                Integer.parseInt( days[ 1 ] ) ) );
            } else if ( intervalPattern.matcher( token ).matches() ) {
              String[] days = token.split( "/" );

              timeRecurrence
                .add( new IncrementalRecurrence( days[ 0 ], Integer.parseInt( days[ 1 ] ) ) );
            } else if ( "L".equalsIgnoreCase( token ) ) {
              timeRecurrence.add( new QualifiedDayOfMonth() );
            } else {
              throw new IllegalArgumentException( Messages.getInstance().getErrorString(
                COMPLEX_JOB_TRIGGER_ERROR_0001_INVALID_CRON_EXPRESSION ) );
            }
          }

        }
        if ( timeList != null ) {
          timeRecurrence.add( timeList );
        }
      }
    } else {
      throw new IllegalArgumentException( Messages.getInstance().getErrorString(
        COMPLEX_JOB_TRIGGER_ERROR_0001_INVALID_CRON_EXPRESSION ) );
    }
    return timeRecurrence;
  }

  /**
   * Update cronTrigger's timezone based on the info from caller
   *
   * @param cronTrigger the cron trigger to update
   * @param timezone    the timezone to set
   */
  void setTimezone( CronTrigger cronTrigger, String timezone ) throws SchedulerException {
    try {
      TriggerBuilder<CronTrigger> triggerBuilder = cronTrigger.getTriggerBuilder();
      CronExpression cronEx = new CronExpression( cronTrigger.getCronExpression() );
      cronEx.setTimeZone( TimeZone.getTimeZone( timezone ) );
      triggerBuilder.withSchedule( CronScheduleBuilder.cronSchedule( cronEx ) );
    } catch ( ParseException e ) {
      throw new SchedulerException( Messages.getString(
        COMPLEX_JOB_TRIGGER_ERROR_0001_INVALID_CRON_EXPRESSION ), e );
    }
  }

  /**
   * {@inheritDoc}
   */
  /** CWBA-604: with a shared schedule store, pause and resume apply to every server; {@code null} otherwise. */
  private volatile ClusterPause clusterPause;
  /** CWBA-603: false on a server set not to run schedules (shared store only). */
  private volatile boolean runsSchedules = true;

  /** CWBA-504: each schedule's failed last run, in the schedule store; {@code null} without a database store. */
  private volatile LastRunFailures lastRunFailures;

  public LastRunFailures getLastRunFailures() {
    return lastRunFailures;
  }

  public void setLastRunFailures( LastRunFailures lastRunFailures ) {
    this.lastRunFailures = lastRunFailures;
  }

  /** A deleted schedule's failed run goes with it. Never fails the delete. */
  private void forgetLastFailure( JobKey key ) {
    LastRunFailures failures = lastRunFailures;
    if ( failures == null ) {
      return;
    }
    try {
      failures.forget( key );
    } catch ( java.sql.SQLException | RuntimeException e ) {
      logger.warn( "Couldn't remove the last failed run of " + key + ": " + e.getMessage() );
    }
  }

  /** CWBA-1023: a deleted schedule's runs and their reasons go with it, from the shared store's journal. */
  private void forgetRuns( JobKey key ) {
    RunJournal journal = runJournal;
    if ( journal == null ) {
      return;
    }
    try {
      journal.forget( key );
    } catch ( java.sql.SQLException | RuntimeException e ) {
      logger.warn( "Couldn't remove the runs of " + key + ": " + e.getMessage() );
    }
  }

  /** CWBA-608: with a shared schedule store, what the console shows about it; {@code null} otherwise. */
  private volatile SharedStoreStatus sharedStoreStatus;

  private volatile RunJournal runJournal;

  public SharedStoreStatus getSharedStoreStatus() {
    return sharedStoreStatus;
  }

  public void setSharedStoreStatus( SharedStoreStatus sharedStoreStatus ) {
    this.sharedStoreStatus = sharedStoreStatus;
  }

  /** CWBA-1012: the runs of each schedule, on one server or several; null without a database store. */
  public RunJournal getRunJournal() {
    return runJournal;
  }

  public void setRunJournal( RunJournal runJournal ) {
    this.runJournal = runJournal;
  }

  public ClusterPause getClusterPause() {
    return clusterPause;
  }

  /** CWBA-603: whether this server runs schedules; see {@link RunSchedulesSwitch}. */
  public void setRunsSchedules( boolean runsSchedules ) {
    this.runsSchedules = runsSchedules;
  }

  public boolean isRunsSchedules() {
    return runsSchedules;
  }

  public void setClusterPause( ClusterPause clusterPause ) {
    this.clusterPause = clusterPause;
  }

  public SchedulerStatus getStatus() throws SchedulerException {
    SchedulerStatus schedulerStatus = SchedulerStatus.STOPPED;
    try {
      ClusterPause pause = clusterPause;
      if ( pause != null && pause.isPaused() ) {
        schedulerStatus = SchedulerStatus.PAUSED;
      } else if ( pause != null && !runsSchedules ) {
        // CWBA-603: this server never runs schedules; the shared store's other servers do, so users here see the
        // shared scheduler's state, not this server's standby
        schedulerStatus = SchedulerStatus.RUNNING;
      } else if ( getQuartzScheduler().isInStandbyMode() ) {
        schedulerStatus = SchedulerStatus.PAUSED;
      } else if ( getQuartzScheduler().isStarted() ) {
        schedulerStatus = SchedulerStatus.RUNNING;
      }
    } catch ( org.quartz.SchedulerException e ) {
      throw new SchedulerException( Messages.getString(
        QUARTZ_SCHEDULER_ERROR_0006_FAILED_TO_GET_SCHEDULER_STATUS ), e );
    }
    return schedulerStatus;
  }

  /**
   * {@inheritDoc}
   */
  public void shutdown() throws SchedulerException {
    try {
      getQuartzScheduler().shutdown( true );
      setQuartzScheduler( null );
    } catch ( org.quartz.SchedulerException e ) {
      throw new SchedulerException( e );
    }
  }

  public static String prettyPrintMap( Map<String, Object> map ) {
    StringBuilder b = new StringBuilder();
    for ( Map.Entry<String, Object> entry : map.entrySet() ) {
      b.append( entry.getKey() ).append( '=' ).append( entry.getValue() ).append( "; " );
    }
    return b.toString();
  }

  public void addListener( ISchedulerListener listener ) {
    listeners.add( listener );
  }

  public void setListeners( Collection<ISchedulerListener> listeners ) {
    this.listeners.addAll( listeners );
  }

  public void fireJobCompleted( IAction actionBean, String actionUser, Map<String, Object> params,
                                IBackgroundExecutionStreamProvider streamProvider ) {
    for ( ISchedulerListener listener : listeners ) {
      listener.jobCompleted( actionBean, actionUser, params, streamProvider );
    }
  }

  @Override
  public ISimpleJobTrigger createSimpleJobTrigger( Date startTime, Date endTime, int repeatCount,
                                                             long repeatIntervalSeconds ) {
    return new SimpleJobTrigger( startTime, endTime, repeatCount, repeatIntervalSeconds );
  }

  @Override
  public ICronJobTrigger createCronJobTrigger() {
    return new CronJobTrigger();
  }

  public IJobScheduleRequest createJobScheduleRequest() {
    return new JobScheduleRequest();
  }

  public IJobScheduleParam createJobScheduleParam() {
    return new JobScheduleParam();
  }

  public ISchedulerResource createSchedulerResource() {
    return new SchedulerResource();
  }

  @Override
  public IJobRequest createJobRequest() {
    return new JobRequest();
  }

  /**
   * Checks if the text configuration for the input/output files is present.
   * If not - silently returns. If present checks if the input file is allowed to be scheduled.
   *
   * @param jobParams scheduling job parameters
   * @throws SchedulerException the configuration is recognized but the file can't be scheduled, is a folder or
   *                            doesn't exist.
   */
  @Override
  public void validateJobParams( Map<String, Object> jobParams ) throws SchedulerException {
    final Object streamProviderObj = jobParams.get( RESERVEDMAPKEY_STREAMPROVIDER );
    if ( streamProviderObj instanceof String ) {
      final String inputOutputString = (String) streamProviderObj;
      final String[] tokens = inputOutputString.split( ":" );
      if ( !ArrayUtils.isEmpty( tokens ) && tokens.length == 2 ) {
        String inputFilePath = tokens[ 0 ].split( "=" )[ 1 ].trim();
        if ( StringUtils.isNotBlank( inputFilePath ) ) {
          final IUnifiedRepository repository = PentahoSystem.get( IUnifiedRepository.class );
          final RepositoryFile repositoryFile = repository.getFile( inputFilePath );
          if ( ( repositoryFile == null ) || repositoryFile.isFolder()
             // Conversion to boolean as to avoid NPE, isSchedulable() should
             // be changed to return a boolean primitive to avoid this.
             || Boolean.TRUE.equals( !repositoryFile.isSchedulable() ) ) {
            throw new SchedulerException( Messages.getString(
              QUARTZ_SCHEDULER_ERROR_0008_SCHEDULING_IS_NOT_ALLOWED ) );
          }
        }
      }
    }
  }

  private JobDetail getJobDetail( JobKey jobKey ) throws org.quartz.SchedulerException {
      jobDetailLock.readLock().lock();
      try {
        return getQuartzScheduler().getJobDetail( jobKey );
      } finally {
        jobDetailLock.readLock().unlock();
      }
  }
}
