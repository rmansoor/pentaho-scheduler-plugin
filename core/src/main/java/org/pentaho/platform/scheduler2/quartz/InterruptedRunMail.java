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

import org.apache.commons.logging.Log;
import org.apache.commons.logging.LogFactory;
import org.pentaho.platform.scheduler2.blockout.BlockoutAction;
import org.pentaho.platform.util.ActionUtil;
import org.quartz.JobDetail;
import org.quartz.JobKey;
import org.quartz.SchedulerException;

import java.util.Date;
import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.function.BiConsumer;
import java.util.function.Consumer;

/**
 * CWBA-698: sends a schedule's failure mail for a run that a stopped server cut off and that was not run again (state
 * {@link RunJournal#INTERRUPTED}). {@link RunJournal#markInterrupted} calls it once, on the one server that marked
 * the run. The mail is the one a failed run sends: the schedule's own recipients plus the admin ones, when failure
 * mail is on.
 * <p>
 * Quartz runs a cut-off run again on another server, and the journal can mark it a little before that run starts
 * (both wait for the same missed check-ins). So the mail waits {@link #GRACE_MS} and goes out only when the run is
 * still {@code INTERRUPTED} then.
 */
public class InterruptedRunMail implements Consumer<RunJournal.Run> {

  /** Looks up a schedule's job; {@code null} when it is gone. */
  public interface Jobs {
    JobDetail get( JobKey key ) throws SchedulerException;
  }

  /** Whether the run is still marked interrupted. */
  public interface Journal {
    boolean stillInterrupted( RunJournal.Run run ) throws Exception;
  }

  /** How long a marked run is given to start again before its failure mail goes out. */
  public static final long GRACE_MS = 5 * 60_000L;

  private static final Log logger = LogFactory.getLog( InterruptedRunMail.class );

  private final Jobs jobs;
  private final Journal journal;
  private final BiConsumer<Map<String, Object>, Throwable> sender;
  private final ScheduledExecutorService executor;
  private final long graceMs;

  /** Mail goes out on {@code executor}, so a slow mail server never holds the scheduler's checks. */
  public InterruptedRunMail( Jobs jobs, Journal journal, ScheduledExecutorService executor ) {
    this( jobs, journal, ActionUtil::sendFailureEmail, executor, GRACE_MS );
  }

  InterruptedRunMail( Jobs jobs, Journal journal, BiConsumer<Map<String, Object>, Throwable> sender,
                      ScheduledExecutorService executor, long graceMs ) {
    this.jobs = jobs;
    this.journal = journal;
    this.sender = sender;
    this.executor = executor;
    this.graceMs = graceMs;
  }

  @Override
  public void accept( RunJournal.Run run ) {
    executor.schedule( () -> sendIfStillInterrupted( run ), graceMs, TimeUnit.MILLISECONDS );
  }

  void sendIfStillInterrupted( RunJournal.Run run ) {
    try {
      if ( !journal.stillInterrupted( run ) ) {
        return;
      }
    } catch ( Exception e ) {
      logger.warn( "No failure mail for the interrupted run of " + run.job + ": " + e.getMessage() );
      return;
    }
    JobDetail job;
    try {
      job = jobs.get( run.job );
    } catch ( SchedulerException e ) {
      logger.warn( "No failure mail for the interrupted run of " + run.job + ": " + e.getMessage() );
      return;
    }
    if ( job == null || BlockoutAction.class.getName().equals(
      job.getJobDataMap().getString( QuartzScheduler.RESERVEDMAPKEY_ACTIONCLASS ) ) ) {
      return;
    }
    Map<String, Object> params = new HashMap<>( job.getJobDataMap().getWrappedMap() );
    try {
      params.putIfAbsent( "jobName", QuartzJobKey.parse( run.job.getName() ).getJobName() );
    } catch ( Exception ignored ) {
      // the name is only for the subject
    }
    try {
      sender.accept( params, new Exception( message( run ) ) );
    } catch ( RuntimeException e ) {
      logger.warn( "Could not send the failure mail for the interrupted run of " + run.job, e );
    }
  }

  static String message( RunJournal.Run run ) {
    return "The run due " + new Date( run.due.getTime() ) + " was cut off: server " + run.server
      + " stopped while it ran, and it was not run again.";
  }
}
