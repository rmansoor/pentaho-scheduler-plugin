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

import java.util.Date;
import java.util.List;
import java.util.Set;
import java.util.function.Supplier;

import org.apache.commons.logging.Log;
import org.apache.commons.logging.LogFactory;
import org.pentaho.platform.scheduler2.quartz.jobdata.JobDataFormat;
import org.quartz.Job;
import org.quartz.JobBuilder;
import org.quartz.JobDataMap;
import org.quartz.JobDetail;
import org.quartz.JobExecutionException;
import org.quartz.JobListener;
import org.quartz.Scheduler;
import org.quartz.TriggerBuilder;
import org.quartz.impl.JobExecutionContextImpl;
import org.quartz.spi.OperableTrigger;
import org.quartz.spi.TriggerFiredBundle;

/**
 * Runs a run taken from the {@link RunQueue} on this server as Quartz would have where it fired (CWBA-612): the same
 * job class, the run's data as it was due, the due time, and the scheduler's job listeners around it (run journal,
 * last-run failures). The run runs as the user in its own stored data, the schedule's owner, as every run does.
 */
public class QueuedRunner implements RunQueue.Runner {

  private static final Log logger = LogFactory.getLog( QueuedRunner.class );

  /** The job classes a schedule's run may have; a row naming another class doesn't run. */
  static final Set<String> JOB_CLASSES = Set.of( BlockingQuartzJob.class.getName(),
    ActionAdapterQuartzJob.class.getName() );

  private final Supplier<Scheduler> scheduler;

  public QueuedRunner( Supplier<Scheduler> scheduler ) {
    this.scheduler = scheduler;
  }

  @Override
  public boolean run( RunQueue.Claimed run ) throws Exception {
    if ( !JOB_CLASSES.contains( run.jobClass ) ) {
      logger.error( "The queued run of " + run.job + " names a job class that schedules don't use; it doesn't run" );
      return false;
    }
    Object read = JobDataFormat.read( run.data );
    if ( !( read instanceof JobDataMap ) ) {
      logger.error( "The queued run of " + run.job + " has no run data; it doesn't run" );
      return false;
    }
    JobDataMap data = (JobDataMap) read;
    Object user = data.get( QuartzScheduler.RESERVEDMAPKEY_ACTIONUSER );
    if ( user == null || !run.owner.equals( String.valueOf( user ) ) ) {
      // the run runs as the user in its data; a row whose owner doesn't match it isn't run at all
      logger.error( "The queued run of " + run.job + " doesn't match its owner; it doesn't run" );
      return false;
    }
    @SuppressWarnings( "unchecked" )
    Class<? extends Job> type = (Class<? extends Job>) Class.forName( run.jobClass, true,
      QueuedRunner.class.getClassLoader() );
    Job job = type.getDeclaredConstructor().newInstance();
    JobDetail detail = JobBuilder.newJob( type ).withIdentity( run.job ).usingJobData( data ).build();
    OperableTrigger trigger = (OperableTrigger) TriggerBuilder.newTrigger()
      .withIdentity( run.job.getName(), run.job.getGroup() ).forJob( run.job ).startAt( new Date( run.due ) ).build();
    TriggerFiredBundle fired = new TriggerFiredBundle( detail, trigger, null, false, new Date(), new Date( run.due ),
      null, null );
    Scheduler quartz = scheduler.get();
    JobExecutionContextImpl context = new JobExecutionContextImpl( quartz, fired, job );
    context.put( RunQueue.QUEUED_RUN, Boolean.TRUE );
    if ( run.interruptedOn != null ) {
      context.put( RunQueue.INTERRUPTED_ON, run.interruptedOn );
    }
    List<JobListener> listeners = quartz.getListenerManager().getJobListeners();
    for ( JobListener l : listeners ) {
      try {
        l.jobToBeExecuted( context );
      } catch ( RuntimeException e ) {
        logger.warn( "Job listener " + l.getName() + " failed: " + e.getMessage() );
      }
    }
    JobExecutionException error = null;
    try {
      job.execute( context );
    } catch ( JobExecutionException e ) {
      error = e;
    } catch ( RuntimeException e ) {
      error = new JobExecutionException( e );
    }
    for ( JobListener l : listeners ) {
      try {
        l.jobWasExecuted( context, error );
      } catch ( RuntimeException e ) {
        logger.warn( "Job listener " + l.getName() + " failed: " + e.getMessage() );
      }
    }
    // BlockingQuartzJob keeps a failed action from Quartz; the action's own failure reason still marks it
    return error == null && context.get( LastRunFailures.REASON ) == null;
  }
}
