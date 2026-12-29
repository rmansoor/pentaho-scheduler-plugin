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

import org.apache.commons.lang.ArrayUtils;
import org.apache.commons.lang.StringUtils;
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
import org.quartz.CronExpression;
import org.quartz.CronScheduleBuilder;
import org.quartz.CronTrigger;
import org.quartz.JobBuilder;
import org.quartz.JobDataMap;
import org.quartz.ObjectAlreadyExistsException;
import org.quartz.JobDetail;
import org.quartz.JobKey;
import org.quartz.Scheduler;
import org.quartz.SchedulerFactory;
import org.quartz.SimpleScheduleBuilder;
import org.quartz.SimpleTrigger;
import org.quartz.Trigger;
import org.quartz.TriggerBuilder;
import org.quartz.TriggerKey;
import org.quartz.impl.StdSchedulerFactory;
import org.quartz.impl.matchers.GroupMatcher;
import org.quartz.impl.triggers.CronTriggerImpl;
import org.quartz.impl.triggers.SimpleTriggerImpl;
import org.quartz.spi.MutableTrigger;

import java.io.Serializable;
import java.security.Principal;
import java.text.MessageFormat;
import java.text.ParseException;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Date;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.TimeZone;
import java.util.UUID;
import java.util.regex.Pattern;

import static org.quartz.SimpleScheduleBuilder.simpleSchedule;
import static org.quartz.TriggerBuilder.newTrigger;

/**
 * A Quartz implementation of {@link IScheduler}
 *
 * @author aphillips
 */
public class QuartzScheduler implements IScheduler {

  private Log logger;

  private SchedulerFactory quartzSchedulerFactory;

  private Scheduler quartzScheduler;

  private ArrayList<ISchedulerListener> listeners = new ArrayList<ISchedulerListener>();

  private static final Pattern listPattern = Pattern.compile( "\\d+" ); //$NON-NLS-1$

  private static final Pattern dayOfWeekRangePattern = Pattern.compile( ".*\\-.*" ); //$NON-NLS-1$

  private static final Pattern sequencePattern = Pattern.compile( "\\d+\\-\\d+" ); //$NON-NLS-1$

  /** CWBA-701: one schedule edit at a time, across all servers when the store is shared. */
  private volatile ScheduleEditLock editLock = new ScheduleEditLock();
  private static final Pattern intervalPattern = Pattern.compile( "[\\d*]+/[\\d]+" ); //$NON-NLS-1$

  private static final Pattern qualifiedDayPattern = Pattern.compile( "\\d+#\\d+" ); //$NON-NLS-1$

  private static final Pattern lastDayPattern = Pattern.compile( "\\d+L" ); //$NON-NLS-1$

  public QuartzScheduler( SchedulerFactory schedulerFactory ) {
    this.quartzSchedulerFactory = schedulerFactory;
  }

  public QuartzScheduler() {
    this.quartzSchedulerFactory = new StdSchedulerFactory();

    logger = LogFactory.getLog( QuartzScheduler.class );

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
    if ( quartzScheduler != null ) {
      this.shutdown();
      quartzScheduler = null;
    }
  }

  public Scheduler getQuartzScheduler() throws org.quartz.SchedulerException {
    if ( quartzScheduler == null ) {
      /*
       * Currently, quartz will always give you the same scheduler object when any factory instance is asked for a
       * scheduler. In other words there is no such thing as scheduler-level isolation. If we really need multiple
       * isolated scheduler instances, we should investigate named schedulers, but this API getScheduler() will not help
       * us in that regard.
       */
      quartzScheduler = quartzSchedulerFactory.getScheduler();
    }

    logger.debug( "Using quartz scheduler " + quartzScheduler ); //$NON-NLS-1$
    return quartzScheduler;
  }

  private void setQuartzScheduler( Scheduler quartzScheduler ) {
    this.quartzScheduler = quartzScheduler;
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
        Messages.getInstance().getString( "QuartzScheduler.ERROR_0003_ACTION_IS_NULL" ) ); //$NON-NLS-1$
    }

    if ( jobParams == null ) {
      jobParams = new HashMap<String, Object>();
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
        Messages.getInstance().getString( "QuartzScheduler.ERROR_0003_ACTION_IS_NULL" ) ); //$NON-NLS-1$
    }

    if ( jobParams == null ) {
      jobParams = new HashMap<String, Object>();
    }

    jobParams.put( RESERVEDMAPKEY_ACTIONID, actionId );
    Job ret = createJob( jobName, jobParams, trigger, outputStreamProvider );
    ret.setSchedulableClass( "" ); //$NON-NLS-1$
    return ret;
  }

  public static MutableTrigger createQuartzTrigger( IJobTrigger jobTrigger, QuartzJobKey jobId ) throws SchedulerException {
    MutableTrigger quartzTrigger = null;
    if ( jobTrigger instanceof ComplexJobTrigger ) {
      try {
        CronTriggerImpl cronTrigger = new CronTriggerImpl();
        cronTrigger.setName( jobId.toString() );
        cronTrigger.setGroup( jobId.getUserName() );
        cronTrigger.setCronExpression( jobTrigger.getCronString() != null ? jobTrigger.getCronString() :
          QuartzCronStringFactory.createCronString( (ComplexJobTrigger) jobTrigger ) );
        quartzTrigger = cronTrigger;
      } catch ( ParseException e ) {
        throw new SchedulerException( Messages.getInstance().getString(
          "QuartzScheduler.ERROR_0001_FAILED_TO_SCHEDULE_JOB", jobId.getJobName() ), e ); //$NON-NLS-1$
      }
    } else if ( jobTrigger instanceof SimpleJobTrigger ) {
      try {
        SimpleJobTrigger simpleTrigger = (SimpleJobTrigger) jobTrigger;
        long interval = simpleTrigger.getRepeatInterval();
        if ( interval > 0 ) {
          interval *= 1000;
        }
        int repeatCount =
          simpleTrigger.getRepeatCount() < 0 ? SimpleTrigger.REPEAT_INDEFINITELY : simpleTrigger.getRepeatCount();

        SimpleScheduleBuilder schedBuilder = simpleSchedule()
          .withIntervalInMilliseconds( interval )
          .withRepeatCount( repeatCount );
        if ( repeatCount != 0 ) {
          schedBuilder.withMisfireHandlingInstructionNextWithRemainingCount();
        } else {
          schedBuilder.withMisfireHandlingInstructionFireNow();
        }

        quartzTrigger = schedBuilder.build();
        quartzTrigger.setKey( new TriggerKey( jobId.toString(), jobId.getUserName() ) );
        quartzTrigger.setStartTime( simpleTrigger.getStartTime() );
        quartzTrigger.setEndTime( simpleTrigger.getEndTime() );

      } catch ( IllegalArgumentException e ) {
        throw new SchedulerException( Messages.getInstance().getString(
          "QuartzScheduler.ERROR_0001_FAILED_TO_SCHEDULE_JOB", jobId.getJobName() ), e ); //$NON-NLS-1$
      }
    } else {
      throw new SchedulerException(
        Messages.getInstance().getString( "QuartzScheduler.ERROR_0002_TRIGGER_WRONG_TYPE" ) ); //$NON-NLS-1$
    }
    return quartzTrigger;
  }

  private JobDetail createJobDetails( QuartzJobKey jobId, Map<String, Object> jobParams ) {
    jobParams.put( RESERVEDMAPKEY_ACTIONUSER, jobId.getUserName() );
    JobDataMap jobDataMap = new JobDataMap( jobParams );
    JobDetail jobDetail = JobBuilder.newJob( BlockingQuartzJob.class )
      .withIdentity( jobId.toString(), jobId.getUserName() )
     .requestRecovery( isSharedStore() )
      .setJobData( jobDataMap )
      .build();
    return jobDetail;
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
    if ( ( complexJobTrigger.getStartTime() != null ) || ( complexJobTrigger.getEndTime() != null ) ) {
      triggerCalendar =
        new QuartzSchedulerAvailability( complexJobTrigger.getStartTime(), complexJobTrigger.getEndTime() );
    }
    return triggerCalendar;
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
      throw new SchedulerException( Messages.getInstance().getString( "QuartzScheduler.ERROR_0003_ACTION_IS_NULL" ) ); //$NON-NLS-1$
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
    if ( jobOwner != null && jobOwner.toString().length() > 0 ) {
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

    if ( trigger.getEndTime() != null ) {
      quartzTrigger.setEndTime( trigger.getEndTime() );
    }

    Calendar triggerCalendar =
      quartzTrigger instanceof CronTrigger ? createQuartzCalendar( (ComplexJobTrigger) trigger ) : null;

    if ( outputStreamProvider != null ) {
      jobParams.put( RESERVEDMAPKEY_STREAMPROVIDER, outputStreamProvider );
    }

    if ( trigger.getUiPassParam() != null ) {
      jobParams.put( RESERVEDMAPKEY_UIPASSPARAM, trigger.getUiPassParam() );
    }

    if ( !jobParams.containsKey( RESERVEDMAPKEY_LINEAGE_ID ) ) {
      String uuid = UUID.randomUUID().toString();
      jobParams.put( RESERVEDMAPKEY_LINEAGE_ID, uuid );
    }

    JobDetail jobDetail = createJobDetails( jobId, jobParams );

    try {
      Scheduler scheduler = getQuartzScheduler();
      if ( triggerCalendar != null ) {
        // a fixed id may meet the calendar of an earlier attempt that stopped before its job was stored
        scheduler.addCalendar( jobId.toString(), triggerCalendar, fixedId != null || inPlace, inPlace );
        quartzTrigger.setCalendarName( jobId.toString() );
      }
      logger
        .debug( MessageFormat
          .format(
            "Scheduling job {0} with trigger {1} and job parameters [ {2} ]", jobId.toString(), trigger,
            prettyPrintMap( jobParams ) ) ); //$NON-NLS-1$

      if ( quartzTrigger instanceof CronTrigger ) {
        Serializable timezone = (Serializable) jobParams.get( "timezone" );
        if ( timezone != null ) {
          setTimezone( (CronTrigger) quartzTrigger, timezone.toString() );
        }
      }

      if ( inPlace ) {
        replaceInPlace( scheduler, jobDetail, quartzTrigger, triggerCalendar != null );
        REPLACED_IN_PLACE.set( Boolean.TRUE );
      } else {
        scheduler.scheduleJob( jobDetail, quartzTrigger );
      }

      logger.debug( MessageFormat.format( "Scheduled job {0} successfully", jobId.toString() ) ); //$NON-NLS-1$
    } catch ( org.quartz.SchedulerException e ) {
      throw new SchedulerException( Messages.getInstance().getString(
        "QuartzScheduler.ERROR_0001_FAILED_TO_SCHEDULE_JOB", jobName ), e ); //$NON-NLS-1$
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
  /** Job data key holding the {@link Date} the job last really executed. Kept as stored by earlier servers. */
  public static final String RESERVEDMAPKEY_LAST_EXECUTION_TIME = "QuartzScheduler-LastExecutionTime";

  /** helix-10.1: guards reading and rewriting a job's details (our own code takes it; CWBA-602/CWBA-606). */
  private final java.util.concurrent.locks.ReadWriteLock jobDetailLock =
    new java.util.concurrent.locks.ReentrantReadWriteLock();

  /** helix-10.1: a job's details from the Quartz scheduler, or null when the job does not exist. */
  private JobDetail getJobDetail( JobKey jobKey ) throws org.quartz.SchedulerException {
    return getQuartzScheduler().getJobDetail( jobKey );
  }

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
  public void updateJob( String jobId, Map<String, Object> jobParams, IJobTrigger trigger )
    throws SchedulerException {
    QuartzJobKey jobKey = QuartzJobKey.parse( jobId );

    MutableTrigger quartzTrigger = createQuartzTrigger( trigger, jobKey );
    quartzTrigger.setJobKey( JobKey.jobKey( jobId, jobKey.getUserName() ) );

    Calendar triggerCalendar =
      quartzTrigger instanceof CronTrigger ? createQuartzCalendar( (ComplexJobTrigger) trigger ) : null;

    try {
      Scheduler scheduler = getQuartzScheduler();
      JobDetail origJobDetail = scheduler.getJobDetail( JobKey.jobKey( jobId, jobKey.getUserName() ) );
      if ( origJobDetail.getJobDataMap().containsKey( IScheduler.RESERVEDMAPKEY_ACTIONCLASS ) ) {
        jobParams.put( IScheduler.RESERVEDMAPKEY_ACTIONCLASS,
          origJobDetail.getJobDataMap().get( IScheduler.RESERVEDMAPKEY_ACTIONCLASS )
            .toString() );
      } else if ( origJobDetail.getJobDataMap().containsKey( RESERVEDMAPKEY_ACTIONID ) ) {
        jobParams
          .put( RESERVEDMAPKEY_ACTIONID, origJobDetail.getJobDataMap().get( RESERVEDMAPKEY_ACTIONID ).toString() );
      }

      if ( origJobDetail.getJobDataMap().containsKey( RESERVEDMAPKEY_STREAMPROVIDER ) ) {
        jobParams.put( RESERVEDMAPKEY_STREAMPROVIDER, origJobDetail.getJobDataMap().get(
          RESERVEDMAPKEY_STREAMPROVIDER ) );
      }
      if ( origJobDetail.getJobDataMap().containsKey( RESERVEDMAPKEY_UIPASSPARAM ) ) {
        jobParams.put( RESERVEDMAPKEY_UIPASSPARAM, origJobDetail.getJobDataMap().get(
          RESERVEDMAPKEY_UIPASSPARAM ) );
      }

      JobDetail jobDetail = createJobDetails( jobKey, jobParams );
      scheduler.addJob( jobDetail, true );
      if ( triggerCalendar != null ) {
        scheduler.addCalendar( jobId.toString(), triggerCalendar, true, true );
        quartzTrigger.setCalendarName( jobId.toString() );
      }

      if ( quartzTrigger instanceof CronTrigger ) {
        Serializable timezone = (Serializable) jobParams.get( "timezone" );
        if ( timezone != null ) {
          setTimezone( (CronTrigger) quartzTrigger, timezone.toString() );
        }
      }

      new TriggerKey( jobId, jobKey.getUserName() );
      scheduler.rescheduleJob( new TriggerKey( jobId, jobKey.getUserName() ), quartzTrigger );
      logger
        .debug( MessageFormat
          .format(
            "Scheduling job {0} with trigger {1} and job parameters [ {2} ]", jobId.toString(), trigger,
            prettyPrintMap( jobParams ) ) ); //$NON-NLS-1$
    } catch ( org.quartz.SchedulerException e ) {
      throw new SchedulerException( Messages.getInstance().getString(
        "QuartzScheduler.ERROR_0001_FAILED_TO_SCHEDULE_JOB", jobKey.getJobName() ), e ); //$NON-NLS-1$
    }
  }

  /**
   * {@inheritDoc}
   */
  public Map<IScheduleSubject, IComplexJobTrigger> getAvailabilityWindows() {
    // TODO Auto-generated method stub
    return null;
  }

  /**
   * {@inheritDoc}
   */
  public List<IJobResult> getJobHistory( String jobId ) {
    // TODO Auto-generated method stub
    return null;
  }

  /**
   * {@inheritDoc}
   */
  public void triggerNow( String jobId ) throws SchedulerException {
    try {
      QuartzJobKey jobKey = QuartzJobKey.parse( jobId );
      Scheduler scheduler = getQuartzScheduler();
      String groupName = jobKey.getUserName();
      for ( Trigger trigger : scheduler.getTriggersOfJob( new JobKey( jobId, groupName ) ) ) {
        if ( "MANUAL_TRIGGER".equals( trigger.getKey().getGroup() ) ) {
          continue;
        }

        TriggerBuilder triggerBuilder = trigger.getTriggerBuilder();
        triggerBuilder.startNow();
        trigger = triggerBuilder.build();

        // Update trigger with the execution date
        if ( trigger instanceof SimpleTriggerImpl ) {
          ( (SimpleTriggerImpl) trigger ).setPreviousFireTime( new Date() );
        } else if ( trigger instanceof CronTriggerImpl ) {
          ( (CronTriggerImpl) trigger ).setPreviousFireTime( new Date() );
        }

        // Replace the original trigger
        scheduler.rescheduleJob( new TriggerKey( jobId, groupName ), triggerBuilder.build() );

        // Execute the job
        scheduler.triggerJob( new JobKey( jobId, groupName ) );
      }

    } catch ( org.quartz.SchedulerException e ) {
      throw new SchedulerException( Messages.getInstance().getString(
        "QuartzScheduler.ERROR_0007_FAILED_TO_GET_JOB", jobId ), e ); //$NON-NLS-1$
    }
  }

  @Override public void setSubjectAvailabilityWindow( IScheduleSubject subject, IComplexJobTrigger window ) {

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
      for ( Trigger trigger : scheduler.getTriggersOfJob( jobKey ) ) {
        Job job = new Job();
        JobDetail jobDetail = scheduler.getJobDetail( jobKey );
        if ( jobDetail != null ) {
          JobDataMap jobDataMap = jobDetail.getJobDataMap();
          if ( jobDataMap != null ) {
            Map<String, Object> wrappedMap = jobDataMap.getWrappedMap();
            job.setJobParams( wrappedMap );
          }
        }

        job.setJobId( jobId );
        setJobTrigger( scheduler, job, trigger );
        job.setUserName( jobDetail.getKey().getGroup() );
        return job;
      }
    } catch ( org.quartz.SchedulerException e ) {
      throw new SchedulerException( Messages.getInstance().getString(
        "QuartzScheduler.ERROR_0007_FAILED_TO_GET_JOB", jobId ), e ); //$NON-NLS-1$
    }
    return null;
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
        scheduler.getJobKeys( GroupMatcher.jobGroupEquals( groupName ) );
        for ( JobKey jobKey : scheduler.getJobKeys( GroupMatcher.jobGroupEquals( groupName ) ) ) {
          String jobId = jobKey.getName();
          for ( Trigger trigger : scheduler.getTriggersOfJob( jobKey ) ) {
            if ( "MANUAL_TRIGGER".equals( trigger.getKey().getGroup() ) ) {
              continue;
            }
            JobDetail jobDetail = scheduler.getJobDetail( jobKey );
            if ( jobDetail == null ) {
              // Deleted since the keys were listed: Quartz removes a one-time schedule as soon as it has run, and this
              // list is made before every run (blockout check), so this happens whenever schedules end together.
              logger.debug( "Job deleted while the jobs were listed, left out: " + jobKey );
              continue;
            }
            if ( isRestart( jobDetail ) ) {
              // CWBA-1013: the scheduler's one retry of a failed run belongs to its schedule; it isn't a schedule
              continue;
            }
            Job job = new Job();
            job.setGroupName( groupName );
            job.setUserName( jobDetail.getKey().getGroup() );
            JobDataMap jobDataMap = jobDetail.getJobDataMap();
            if ( jobDataMap != null ) {
              Map<String, Object> wrappedMap = jobDataMap.getWrappedMap();
              job.setJobParams( wrappedMap );
            }

            job.setJobId( jobId );
            setJobTrigger( scheduler, job, trigger );
            job.setJobName( QuartzJobKey.parse( jobId ).getJobName() );
            setJobNextRun( job, trigger );
            job.setLastRun( lastRunOf( jobDetail ) );
            if ( ( filter == null ) || filter.accept( job ) ) {
              jobs.add( job );
            }
          }
        }
      }
    } catch ( org.quartz.SchedulerException e ) {
      throw new SchedulerException(
        Messages.getInstance().getString( "QuartzScheduler.ERROR_0004_FAILED_TO_LIST_JOBS" ), e ); //$NON-NLS-1$
    }
    return jobs;
  }

  protected void setJobNextRun( Job job, Trigger trigger ) {
    // the next fire time if it is in the future; otherwise the first fire time after now (null when there is none)
    Date now = new Date();
    Date nextFire = trigger.getNextFireTime();
    if ( nextFire != null && nextFire.getTime() >= now.getTime() ) {
      job.setNextRun( nextFire );
    } else {
      job.setNextRun( trigger.getFireTimeAfter( now ) );
    }
  }

  /** The date stored in the job's data as its last real execution; null when missing or not a Date. */
  private static Date lastRunOf( JobDetail jobDetail ) {
    if ( jobDetail == null || jobDetail.getJobDataMap() == null ) {
      return null;
    }
    Object value = jobDetail.getJobDataMap().get( RESERVEDMAPKEY_LAST_EXECUTION_TIME );
    return value instanceof Date ? (Date) value : null;
  }

  /** The last time the trigger's job really executed, or null (never ran, or the job is gone). */
  protected Date getLastRun( Trigger trigger ) {
    try {
      if ( trigger == null || trigger.getJobKey() == null ) {
        return null;
      }
      return lastRunOf( getJobDetail( trigger.getJobKey() ) );
    } catch ( org.quartz.SchedulerException e ) {
      logger.warn( "Could not read the last run of " + trigger.getJobKey(), e );
      return null;
    }
  }

  /**
   * Records the time a job really executed, in place: the job's details are replaced (same class, identity, durability,
   * recovery flag and description) and the triggers are not touched. An older date never replaces a newer one.
   */
  protected void saveExecutionDate( JobKey jobKey, Date executionDate ) throws org.quartz.SchedulerException {
    jobDetailLock.writeLock().lock();
    try {
      Scheduler scheduler = getQuartzScheduler();
      JobDetail old = scheduler.getJobDetail( jobKey );
      if ( old == null ) {
        return;
      }
      Date stored = lastRunOf( old );
      if ( stored != null && stored.after( executionDate ) ) {
        return;
      }
      JobDataMap data = new JobDataMap( new HashMap<>( old.getJobDataMap().getWrappedMap() ) );
      data.put( RESERVEDMAPKEY_LAST_EXECUTION_TIME, executionDate );
      JobBuilder builder = JobBuilder.newJob( old.getJobClass() ).withIdentity( jobKey ).usingJobData( data )
        .storeDurably( old.isDurable() ).requestRecovery( old.requestsRecovery() );
      if ( old.getDescription() != null ) {
        builder.withDescription( old.getDescription() );
      }
      scheduler.addJob( builder.build(), true, true );
      if ( !old.isDurable() && scheduler.getTriggersOfJob( jobKey ).isEmpty() ) {
        // removed by another server between the read and the store (CWBA-602): a removed schedule stays removed
        scheduler.deleteJob( jobKey );
      }
    } finally {
      jobDetailLock.writeLock().unlock();
    }
  }

  private void setJobTrigger( Scheduler scheduler, Job job, Trigger trigger ) throws SchedulerException,
    org.quartz.SchedulerException {
    QuartzJobKey jobKey = QuartzJobKey.parse( job.getJobId() );
    String groupName = jobKey.getUserName();

    if ( trigger instanceof SimpleTrigger ) {
      SimpleTrigger simpleTrigger = (SimpleTrigger) trigger;
      SimpleJobTrigger simpleJobTrigger = new SimpleJobTrigger();
      simpleJobTrigger.setStartTime( simpleTrigger.getStartTime() );
      simpleJobTrigger.setEndTime( simpleTrigger.getEndTime() );
      simpleJobTrigger.setUiPassParam( (String) job.getJobParams().get( RESERVEDMAPKEY_UIPASSPARAM ) );
      long interval = simpleTrigger.getRepeatInterval();
      if ( interval > 0 ) {
        interval /= 1000;
      }
      simpleJobTrigger.setRepeatInterval( interval );
      simpleJobTrigger.setRepeatCount( simpleTrigger.getRepeatCount() );
      job.setJobTrigger( simpleJobTrigger );
    } else if ( trigger instanceof CronTrigger ) {
      CronTrigger cronTrigger = (CronTrigger) trigger;
      IComplexJobTrigger complexJobTrigger = createComplexTrigger( cronTrigger.getCronExpression() );
      ( (IJobTrigger) complexJobTrigger ).setUiPassParam(
        (String) job.getJobParams().get( RESERVEDMAPKEY_UIPASSPARAM ) );
      complexJobTrigger.setCronString( ( (CronTrigger) trigger ).getCronExpression() );
      List<ITimeRecurrence> timeRecurrences = parseRecurrence( ( (IJobTrigger) complexJobTrigger ).getCronString(), 3 );
      if ( timeRecurrences.size() > 0 ) {
        ITimeRecurrence recurrence = timeRecurrences.get( 0 );
        if ( recurrence instanceof IncrementalRecurrence ) {
          IncrementalRecurrence incrementalRecurrence = (IncrementalRecurrence) recurrence;
          complexJobTrigger.setRepeatInterval( incrementalRecurrence.getIncrement() * 86400 );
        }
      } else if ( "DAILY".equals(job.getJobParams().get( RESERVEDMAPKEY_UIPASSPARAM ) ) ) {
        // this is a special case; we know we have a daily schedule and the day of month field was *
        complexJobTrigger.setRepeatInterval( 86400 );
      }
      job.setJobTrigger( (IJobTrigger) complexJobTrigger );
      if ( trigger.getCalendarName() != null ) {
        Calendar calendar = scheduler.getCalendar( trigger.getCalendarName() );
        if ( calendar instanceof QuartzSchedulerAvailability ) {
          QuartzSchedulerAvailability quartzSchedulerAvailability = (QuartzSchedulerAvailability) calendar;
          ( (IJobTrigger) complexJobTrigger ).setStartTime( quartzSchedulerAvailability.getStartTime() );
          ( (IJobTrigger) complexJobTrigger ).setEndTime( quartzSchedulerAvailability.getEndTime() );
        }
      }
      complexJobTrigger.setCronString( ( (CronTrigger) trigger ).getCronExpression() );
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

  /**
   * {@inheritDoc}
   */
  public Integer getMinScheduleInterval( IScheduleSubject subject ) {
    // TODO Auto-generated method stub
    return 0;
  }

  /**
   * {@inheritDoc}
   */
  public ComplexJobTrigger getSubjectAvailabilityWindow( IScheduleSubject subject ) {
    // TODO Auto-generated method stub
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
      throw new SchedulerException( Messages.getInstance()
        .getString( "QuartzScheduler.ERROR_0005_FAILED_TO_PAUSE_JOBS" ), e ); //$NON-NLS-1$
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
      throw new SchedulerException( Messages.getInstance()
        .getString( "QuartzScheduler.ERROR_0005_FAILED_TO_PAUSE_JOBS" ), e ); //$NON-NLS-1$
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
    jobDetailLock.writeLock().lock();
    try {
      Scheduler scheduler = getQuartzScheduler();
      JobKey jobKey = new JobKey( jobId, QuartzJobKey.parse( jobId ).getUserName() );
      if ( scheduler.getJobDetail( jobKey ) == null ) {
        return; // removed meanwhile: do not bring it back
      }
      Date now = new Date();
      for ( Trigger trigger : scheduler.getTriggersOfJob( jobKey ) ) {
        // Quartz would fire a late calendar-interval trigger at once on resume: start it at its next future time
        Date future = trigger.getNextFireTime();
        if ( future != null && future.before( now ) ) {
          future = trigger.getFireTimeAfter( now );
        }
        if ( future == null ) {
          continue;
        }
        boolean paused = scheduler.getTriggerState( trigger.getKey() ) == Trigger.TriggerState.PAUSED;
        Trigger rebuilt = trigger.getTriggerBuilder().startAt( future ).build();
        if ( scheduler.rescheduleJob( trigger.getKey(), rebuilt ) != null && paused ) {
          scheduler.pauseTrigger( trigger.getKey() );
        }
      }
      scheduler.resumeJob( jobKey );
    } catch ( org.quartz.SchedulerException e ) {
      throw new SchedulerException( Messages.getInstance().getString(
        "QuartzScheduler.ERROR_0005_FAILED_TO_RESUME_JOBS" ), e ); //$NON-NLS-1$
    } finally {
      jobDetailLock.writeLock().unlock();
    }
  }

  /**
   * {@inheritDoc}
   */
  public void setAvailabilityWindows( Map<IScheduleSubject, IComplexJobTrigger> availability ) {
    // TODO Auto-generated method stub

  }

  /**
   * {@inheritDoc}
   */
  public void setMinScheduleInterval( IScheduleSubject subject, int intervalInSeconds ) {
    // TODO Auto-generated method stub

  }

  /**
   * {@inheritDoc}
   */
  public void setSubjectAvailabilityWindow( IScheduleSubject subject, ComplexJobTrigger availability ) {
    // TODO Auto-generated method stub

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
    if ( ( dayOfWeekRecurrences.size() > 0 ) && ( dayOfMonthRecurrences.size() == 0 ) ) {
      for ( ITimeRecurrence recurrence : dayOfWeekRecurrences ) {
        complexJobTrigger.addDayOfWeekRecurrence( recurrence );
      }
    } else if ( ( dayOfWeekRecurrences.size() == 0 ) && ( dayOfMonthRecurrences.size() > 0 ) ) {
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

  @Override public ArrayList<IJobScheduleParam> getJobParameters() {
    return null;
  }

  private static List<ITimeRecurrence> parseDayOfWeekRecurrences( String cronExpression ) {
    List<ITimeRecurrence> dayOfWeekRecurrence = new ArrayList<ITimeRecurrence>();
    String delims = "[ ]+"; //$NON-NLS-1$
    String[] tokens = cronExpression.split( delims );
    if ( tokens.length >= 6 ) {
      String dayOfWeekTokens = tokens[ 5 ];
      tokens = dayOfWeekTokens.split( "," ); //$NON-NLS-1$
      if ( ( tokens.length > 1 ) || !( tokens[ 0 ].equals( "*" ) || tokens[ 0 ].equals(
        "?" ) ) ) { //$NON-NLS-1$ //$NON-NLS-2$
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
              String[] days = token.split( "-" ); //$NON-NLS-1$
              dayOfWeekRecurrence.add( new SequentialRecurrence( Integer.parseInt( days[ 0 ] ), Integer
                .parseInt( days[ 1 ] ) ) );
            } else if ( intervalPattern.matcher( token ).matches() ) {
              String[] days = token.split( "/" ); //$NON-NLS-1$
              dayOfWeekRecurrence.add( new IncrementalRecurrence( days[ 0 ], Integer
                .parseInt( days[ 1 ] ) ) );
            } else if ( qualifiedDayPattern.matcher( token ).matches() ) {
              String[] days = token.split( "#" ); //$NON-NLS-1$
              dayOfWeekRecurrence
                .add( new QualifiedDayOfWeek( Integer.parseInt( days[ 1 ] ), Integer.parseInt( days[ 0 ] ) ) );
            } else if ( lastDayPattern.matcher( token ).matches() ) {
              DayOfWeek dayOfWeek =
                DayOfWeek.values()[ ( Integer.parseInt( token.substring( 0, token.length() - 1 ) ) - 1 ) % 7 ];
              dayOfWeekRecurrence.add( new QualifiedDayOfWeek( DayOfWeekQualifier.LAST, dayOfWeek ) );
            } else if ( dayOfWeekRangePattern.matcher( token ).matches() ) {
              String[] days = token.split( "-" ); //$NON-NLS-1$
              int start = DayOfWeek.valueOf( days[ 0 ] ).ordinal();
              int finish = DayOfWeek.valueOf( days[ 1 ] ).ordinal();
              dayOfWeekRecurrence.add( new SequentialRecurrence( start, finish ) );
            } else {
              dayOfWeekList = new RecurrenceList();
              dayOfWeekList.getValues().add( DayOfWeek.valueOf( token ).ordinal() );
              dayOfWeekRecurrence.add( dayOfWeekList );
              dayOfWeekList = null;
              // } else {
              // throw new IllegalArgumentException(Messages.getInstance().getErrorString(
              //                  "ComplexJobTrigger.ERROR_0001_InvalidCronExpression")); //$NON-NLS-1$
            }
          }

        }
        if ( dayOfWeekList != null ) {
          dayOfWeekRecurrence.add( dayOfWeekList );
        }
      }
    } else {
      throw new IllegalArgumentException( Messages.getInstance().getErrorString(
        "ComplexJobTrigger.ERROR_0001_InvalidCronExpression" ) ); //$NON-NLS-1$
    }
    return dayOfWeekRecurrence;
  }

  private static List<ITimeRecurrence> parseRecurrence( String cronExpression, int tokenIndex ) {
    List<ITimeRecurrence> timeRecurrence = new ArrayList<ITimeRecurrence>();
    String delims = "[ ]+"; //$NON-NLS-1$
    String[] tokens = cronExpression.split( delims );
    if ( tokens.length > tokenIndex ) {
      String timeTokens = tokens[ tokenIndex ];
      tokens = timeTokens.split( "," ); //$NON-NLS-1$
      if ( ( tokens.length > 1 ) || !( tokens[ 0 ].equals( "*" ) || tokens[ 0 ].equals(
        "?" ) ) ) { //$NON-NLS-1$ //$NON-NLS-2$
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
              String[] days = token.split( "-" ); //$NON-NLS-1$
              timeRecurrence.add( new SequentialRecurrence( Integer.parseInt( days[ 0 ] ),
                Integer.parseInt( days[ 1 ] ) ) );
            } else if ( intervalPattern.matcher( token ).matches() ) {
              String[] days = token.split( "/" ); //$NON-NLS-1$

              timeRecurrence
                .add( new IncrementalRecurrence( days[ 0 ], Integer.parseInt( days[ 1 ] ) ) );
            } else if ( "L".equalsIgnoreCase( token ) ) {
              timeRecurrence.add( new QualifiedDayOfMonth() );
            } else {
              throw new IllegalArgumentException( Messages.getInstance().getErrorString(
                "ComplexJobTrigger.ERROR_0001_InvalidCronExpression" ) ); //$NON-NLS-1$
            }
          }

        }
        if ( timeList != null ) {
          timeRecurrence.add( timeList );
        }
      }
    } else {
      throw new IllegalArgumentException( Messages.getInstance().getErrorString(
        "ComplexJobTrigger.ERROR_0001_InvalidCronExpression" ) ); //$NON-NLS-1$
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
      TriggerBuilder triggerBuilder = cronTrigger.getTriggerBuilder();
      CronExpression cronEx = new CronExpression( cronTrigger.getCronExpression() );
      cronEx.setTimeZone( TimeZone.getTimeZone( timezone ) );
      triggerBuilder.withSchedule( CronScheduleBuilder.cronSchedule( cronEx ) );
    } catch ( ParseException e ) {
      throw new SchedulerException( Messages.getInstance().getString(
        "ComplexJobTrigger.ERROR_0001_InvalidCronExpression" ), e ); //$NON-NLS-1$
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
      throw new SchedulerException( Messages.getInstance().getString(
        "QuartzScheduler.ERROR_0006_FAILED_TO_GET_SCHEDULER_STATUS" ), e ); //$NON-NLS-1$
    }
    return schedulerStatus;
  }

  /**
   * {@inheritDoc}
   */
  public void shutdown() throws SchedulerException {
    try {
      boolean waitForJobsToComplete = true;
      getQuartzScheduler().shutdown( waitForJobsToComplete );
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

  @Override public ISimpleJobTrigger createSimpleJobTrigger( Date startTime, Date endTime, int repeatCount,
                                                             long repeatIntervalSeconds ) {
    return new SimpleJobTrigger( startTime, endTime, repeatCount, repeatIntervalSeconds );
  }

  @Override public ICronJobTrigger createCronJobTrigger() {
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

  @Override public IJobRequest createJobRequest() {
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
  @Override public void validateJobParams( Map<String, Object> jobParams ) throws SchedulerException {
    final Object streamProviderObj = jobParams.get( RESERVEDMAPKEY_STREAMPROVIDER );
    if ( streamProviderObj instanceof String ) {
      String inputFilePath = null;
      final String inputOutputString = (String) streamProviderObj;
      final String[] tokens = inputOutputString.split( ":" );
      if ( !ArrayUtils.isEmpty( tokens ) && tokens.length == 2 ) {
        inputFilePath = tokens[ 0 ].split( "=" )[ 1 ].trim();
        if ( StringUtils.isNotBlank( inputFilePath ) ) {
          final IUnifiedRepository repository = PentahoSystem.get( IUnifiedRepository.class );
          final RepositoryFile repositoryFile = repository.getFile( inputFilePath );
          if ( ( repositoryFile == null ) || repositoryFile.isFolder() || !repositoryFile.isSchedulable() ) {
            throw new SchedulerException( Messages.getInstance().getString(
              "QuartzScheduler.ERROR_0008_SCHEDULING_IS_NOT_ALLOWED" ) );
          }
        }
      }
    }
  }
}
