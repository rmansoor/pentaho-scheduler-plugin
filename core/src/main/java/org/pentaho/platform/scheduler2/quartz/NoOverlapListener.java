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
import org.quartz.JobExecutionContext;
import org.quartz.Trigger;
import org.quartz.listeners.TriggerListenerSupport;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Date;
import java.util.List;
import java.util.function.LongSupplier;

/**
 * With a shared schedule store, a schedule never runs twice at once, and the due times that don't run are recorded
 * (CWBA-691, decided 2026-12-22).
 *
 * <ul>
 *   <li>When a schedule is due while its previous run is still going on any server, the due time is skipped, not
 *   queued: the run is vetoed and recorded as {@link SkippedRuns#STILL_RUNNING}. (Quartz's
 *   {@code @DisallowConcurrentExecution} would queue the due times and run them back to back, later and later: up to
 *   59.8 s late in spike CWBA-600.)</li>
 *   <li>Due times Quartz reports as misfired (no server ran them in time) are recorded as {@link SkippedRuns#MISSED},
 *   each one.</li>
 * </ul>
 *
 * <p>"Still going" is read from the store's fired-trigger rows, which every server writes: a run of the same
 * schedule in state EXECUTING that was due earlier (or at the same time with a lower entry id) than this one. The
 * older run always wins, so two servers never skip each other's run.</p>
 */
public class NoOverlapListener extends TriggerListenerSupport {

  public static final String NAME = "helix-no-overlap";
  /** At most this many missed due times are recorded per misfire; the log says how many there were. */
  static final int MAX_MISSED = 500;

  private static final Log logger = LogFactory.getLog( NoOverlapListener.class );

  private final SkippedRuns.Connections connections;
  private final String prefix;
  private final String schedName;
  private final String instanceId;
  private final SkippedRuns skipped;
  private final LongSupplier clock;
  private volatile ClusterPause clusterPause;
  private volatile RunJournal journal;

  public NoOverlapListener( SkippedRuns.Connections connections, String prefix, String schedName, String instanceId,
                            LongSupplier clock ) {
    this.connections = connections;
    this.prefix = prefix;
    this.schedName = schedName;
    this.instanceId = instanceId;
    this.skipped = new SkippedRuns( connections, prefix, schedName );
    this.clock = clock;
  }

  /** CWBA-604: due times missed while paused for all servers are recorded as {@link SkippedRuns#PAUSED}. */
  public void setClusterPause( ClusterPause clusterPause ) {
    this.clusterPause = clusterPause;
  }

  /** CWBA-606: a run Quartz runs again after its server died is skipped when the original had finished. */
  public void setRunJournal( RunJournal journal ) {
    this.journal = journal;
  }

  public SkippedRuns skippedRuns() {
    return skipped;
  }

  @Override
  public String getName() {
    return NAME;
  }

  @Override
  public boolean vetoJobExecution( Trigger trigger, JobExecutionContext context ) {
    RunJournal j = journal;
    if ( j != null && context.isRecovering() ) {
      try {
        if ( j.finished( context ) ) {
          logger.info( "Not running " + trigger.getJobKey() + " again: its run due " + new Date( RunJournal.dueTime(
            context ) ) + " had finished before its server stopped" );
          return true;
        }
      } catch ( SQLException e ) {
        logger.warn( "Couldn't check whether the cut-off run of " + trigger.getJobKey() + " had finished; running it"
          + " again: " + e.getMessage() );
      }
    }
    Date due = context.getScheduledFireTime();
    if ( due == null ) {
      return false;
    }
    boolean running;
    try {
      running = earlierRunGoing( trigger, context.getFireInstanceId(), due.getTime() );
    } catch ( SQLException e ) {
      logger.warn( "Couldn't check whether the previous run of " + trigger.getJobKey() + " is still going; running it: "
        + e.getMessage() );
      return false;
    }
    if ( !running ) {
      return false;
    }
    logger.info( "Skipped the run of " + trigger.getJobKey() + " due " + due + ": its previous run is still going" );
    try {
      skipped.record( trigger.getJobKey(), Collections.singletonList( due ), SkippedRuns.STILL_RUNNING, instanceId,
        clock.getAsLong() );
    } catch ( SQLException e ) {
      logger.warn( "Couldn't record the skipped run of " + trigger.getJobKey() + ": " + e.getMessage() );
    }
    return true;
  }

  boolean earlierRunGoing( Trigger trigger, String fireInstanceId, long due ) throws SQLException {
    try ( Connection c = connections.get();
          PreparedStatement s = c.prepareStatement( "SELECT ENTRY_ID, SCHED_TIME FROM " + prefix + "FIRED_TRIGGERS"
            + " WHERE SCHED_NAME = ? AND JOB_NAME = ? AND JOB_GROUP = ? AND STATE = 'EXECUTING' AND ENTRY_ID <> ?" ) ) {
      s.setString( 1, schedName );
      s.setString( 2, trigger.getJobKey().getName() );
      s.setString( 3, trigger.getJobKey().getGroup() );
      s.setString( 4, fireInstanceId );
      try ( ResultSet r = s.executeQuery() ) {
        while ( r.next() ) {
          long other = r.getLong( 2 );
          if ( other < due || ( other == due && r.getString( 1 ).compareTo( fireInstanceId ) < 0 ) ) {
            return true;
          }
        }
      }
    }
    return false;
  }

  /** Quartz calls this with the trigger as it was: its next fire time is the first due time that was missed. */
  @Override
  public void triggerMisfired( Trigger trigger ) {
    long now = clock.getAsLong();
    List<Date> missed = missedDueTimes( trigger, now );
    if ( missed.isEmpty() ) {
      return;
    }
    ClusterPause pause = clusterPause;
    // the state is re-read so a pause set on another server a moment ago counts
    ClusterPause.State paused = pause == null ? null : pause.check();
    List<Date> whilePaused = new ArrayList<>();
    List<Date> otherwise = new ArrayList<>();
    for ( Date d : missed.size() > MAX_MISSED ? missed.subList( missed.size() - MAX_MISSED, missed.size() ) : missed ) {
      ( paused != null && paused.wasPausedAt( d.getTime() ) ? whilePaused : otherwise ).add( d );
    }
    logger.info( "No server ran " + trigger.getJobKey() + " in time: " + missed.size() + " due time(s) missed, from "
      + missed.get( 0 ) + ( whilePaused.isEmpty() ? "" : " (" + whilePaused.size() + " while paused for all servers)" ) );
    try {
      if ( !whilePaused.isEmpty() ) {
        skipped.record( trigger.getJobKey(), whilePaused, SkippedRuns.PAUSED, instanceId, now );
      }
      if ( !otherwise.isEmpty() ) {
        skipped.record( trigger.getJobKey(), otherwise, SkippedRuns.MISSED, instanceId, now );
      }
    } catch ( SQLException e ) {
      logger.warn( "Couldn't record the missed runs of " + trigger.getJobKey() + ": " + e.getMessage() );
    }
  }

  static List<Date> missedDueTimes( Trigger trigger, long now ) {
    List<Date> missed = new ArrayList<>();
    Date due = trigger.getNextFireTime();
    while ( due != null && due.getTime() < now && missed.size() < 10 * MAX_MISSED ) {
      missed.add( due );
      due = trigger.getFireTimeAfter( due );
    }
    return missed;
  }
}
