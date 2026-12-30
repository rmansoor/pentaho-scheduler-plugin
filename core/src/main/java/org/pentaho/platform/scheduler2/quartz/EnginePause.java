// SPDX-FileCopyrightText: 2026 CrossWalk Data
// SPDX-License-Identifier: LicenseRef-CrossWalk-Proprietary

package org.pentaho.platform.scheduler2.quartz;

import org.apache.commons.logging.Log;
import org.apache.commons.logging.LogFactory;
import org.pentaho.platform.api.audit.AuditEvent;
import org.pentaho.platform.engine.core.audit.AuditTrail;
import org.pentaho.platform.engine.core.system.Engines;
import org.pentaho.platform.engine.core.system.Engines.Engine;
import org.pentaho.platform.util.ActionUtil;
import org.quartz.JobDataMap;
import org.quartz.JobDetail;
import org.quartz.JobExecutionContext;
import org.quartz.JobKey;
import org.quartz.Scheduler;
import org.quartz.SchedulerException;
import org.quartz.Trigger;
import org.quartz.TriggerUtils;
import org.quartz.impl.matchers.GroupMatcher;
import org.quartz.listeners.TriggerListenerSupport;
import org.quartz.spi.OperableTrigger;

import java.util.Date;
import java.util.List;
import java.util.function.LongSupplier;
import java.util.function.Predicate;

/**
 * Schedules of a missing engine are paused, never failing (engine-plugins design rule 8, CWBA-1032).
 *
 * <ul>
 *   <li>When the scheduler starts, after every plugin has loaded, and whenever the plugins are loaded again, every
 *   schedule whose file needs an engine that isn't installed (Reporting for {@code .prpt}, Pipelines for
 *   {@code .ktr}, …) and that isn't paused already is paused and marked {@value #PAUSED_FOR}. A schedule a person
 *   paused carries no mark and is left alone.</li>
 *   <li>A marked schedule whose engine is back is resumed and unmarked. The due times it missed are not made up: their
 *   number is kept as {@value #MISSED_RUNS} for the console, and the run Quartz would fire at once for them is
 *   vetoed ({@value #SKIP_BEFORE}). One audit event per resumed schedule.</li>
 *   <li>A safety net: a run that starts anyway for a missing engine (the plugin went between two checks) pauses and
 *   marks its schedule instead of running, so there is no failed run and no failure mail.</li>
 * </ul>
 *
 * <p>The marks are job parameters, so the console reads them with the rest of a schedule.</p>
 */
public class EnginePause extends TriggerListenerSupport {

  /** The engine (an id: reporting, pipelines, analysis) a schedule is paused for. */
  public static final String PAUSED_FOR = "helix.pausedFor";
  /** When it was paused, epoch milliseconds. */
  public static final String PAUSED_AT = "helix.pausedAt";
  /** How many due times it missed while paused, set when it resumed. */
  public static final String MISSED_RUNS = "helix.missedRuns";
  /** Runs due before this time (epoch milliseconds) are Quartz's catch-up for the pause, and don't run. */
  public static final String SKIP_BEFORE = "helix.skipBefore";

  public static final String NAME = "helix-engine-pause";
  /** The audit event of a resumed schedule. */
  public static final String AUDIT_RESUMED = "schedule-resumed";
  /** At most this many missed due times are counted for one schedule. */
  static final int MAX_COUNTED = 100_000;

  private static final Log logger = LogFactory.getLog( EnginePause.class );

  private final Predicate<Engine> installed;
  private final LongSupplier clock;

  public EnginePause( Predicate<Engine> installed, LongSupplier clock ) {
    this.installed = installed;
    this.clock = clock;
  }

  /** On this server: the plugin manager says which engines are installed. */
  public static EnginePause onThisServer() {
    return new EnginePause( Engines::installed, System::currentTimeMillis );
  }

  @Override
  public String getName() {
    return NAME;
  }

  /**
   * An engine a schedule needs whatever its file (CWBA-1034): data-access sets it to {@code pipelines} on the refresh
   * schedule of a dataset read from a transformation.
   */
  public static final String NEEDS_ENGINE = "helix.needsEngine";

  /** The engine the schedule needs (named, or by its file), or null. */
  static Engine engineOf( JobDataMap data ) {
    Object named = data.get( NEEDS_ENGINE );
    if ( named != null && Engines.byId( String.valueOf( named ) ) != null ) {
      return Engines.byId( String.valueOf( named ) );
    }
    Object input = data.get( ActionUtil.QUARTZ_STREAMPROVIDER_INPUT_FILE );
    if ( input == null ) {
      // older schedules: "input file = /a/b.prpt:outputFile = /home/x/b.*"
      Object provider = data.get( ActionUtil.QUARTZ_STREAMPROVIDER );
      String text = provider == null ? "" : String.valueOf( provider );
      int at = text.indexOf( "input file =" );
      int end = text.indexOf( ":outputFile" );
      if ( at < 0 ) {
        return null;
      }
      input = text.substring( at + "input file =".length(), end > at ? end : text.length() ).trim();
    }
    return Engines.forFile( String.valueOf( input ) );
  }

  /** What reconcile did. */
  public static final class Outcome {
    public int paused;
    public int resumed;
  }

  /** Pauses the schedules of missing engines and resumes those whose engine is back. Never throws. */
  public Outcome reconcile( Scheduler quartz ) {
    Outcome out = new Outcome();
    List<String> groups;
    try {
      groups = quartz.getJobGroupNames();
    } catch ( SchedulerException e ) {
      logger.warn( "Couldn't check schedules for missing engine plugins: " + e.getMessage() );
      return out;
    }
    for ( String group : groups ) {
      java.util.Set<JobKey> keys;
      try {
        keys = quartz.getJobKeys( GroupMatcher.jobGroupEquals( group ) );
      } catch ( SchedulerException e ) {
        logger.warn( "Couldn't list the schedules of " + group + ": " + e.getMessage() );
        continue;
      }
      for ( JobKey key : keys ) {
        try {
          reconcile( quartz, key, out );
        } catch ( SchedulerException | RuntimeException e ) {
          logger.warn( "Couldn't check " + key + " for a missing engine plugin: " + e.getMessage() );
        }
      }
    }
    if ( out.paused > 0 || out.resumed > 0 ) {
      logger.info( "Engine plugins: " + out.paused + " schedule(s) paused, " + out.resumed + " resumed" );
    }
    return out;
  }

  private void reconcile( Scheduler quartz, JobKey key, Outcome out ) throws SchedulerException {
    JobDetail job = quartz.getJobDetail( key );
    if ( job == null ) {
      return;
    }
    JobDataMap data = job.getJobDataMap();
    Engine engine = engineOf( data );
    Object mark = data.get( PAUSED_FOR );
    if ( mark != null ) {
      if ( engine == null || installed.test( engine ) ) {
        resume( quartz, job, engine );
        out.resumed++;
      }
      return;
    }
    if ( engine == null || installed.test( engine ) ) {
      return;
    }
    List<? extends Trigger> triggers = quartz.getTriggersOfJob( key );
    boolean active = false;
    for ( Trigger t : triggers ) {
      Trigger.TriggerState state = quartz.getTriggerState( t.getKey() );
      active |= state == Trigger.TriggerState.NORMAL || state == Trigger.TriggerState.BLOCKED;
    }
    if ( !active ) {
      return; // paused by a person, or finished: left alone
    }
    pause( quartz, job, engine );
    out.paused++;
  }

  void pause( Scheduler quartz, JobDetail job, Engine engine ) throws SchedulerException {
    JobDataMap data = job.getJobDataMap();
    data.put( PAUSED_FOR, engine.id() );
    data.put( PAUSED_AT, String.valueOf( clock.getAsLong() ) );
    data.remove( MISSED_RUNS );
    data.remove( SKIP_BEFORE );
    quartz.addJob( job, true, true );
    quartz.pauseJob( job.getKey() );
    logger.info( "Paused " + job.getKey() + ": it needs the " + engine.id() + " plugin, which isn't installed" );
  }

  private void resume( Scheduler quartz, JobDetail job, Engine engine ) throws SchedulerException {
    JobDataMap data = job.getJobDataMap();
    long now = clock.getAsLong();
    long since = parse( data.get( PAUSED_AT ), now );
    int missed = 0;
    long nextDue = Long.MAX_VALUE;
    for ( Trigger t : quartz.getTriggersOfJob( job.getKey() ) ) {
      missed += missedBetween( t, since, now );
      Date next = t.getFireTimeAfter( new Date( now ) );
      if ( next != null ) {
        nextDue = Math.min( nextDue, next.getTime() );
      }
    }
    data.remove( PAUSED_FOR );
    data.remove( PAUSED_AT );
    if ( missed > 0 ) {
      data.put( MISSED_RUNS, String.valueOf( missed ) );
    } else {
      data.remove( MISSED_RUNS );
    }
    // Quartz's misfire rule would fire once at once for the missed due times: that run is skipped
    data.put( SKIP_BEFORE, String.valueOf( nextDue == Long.MAX_VALUE ? now : nextDue ) );
    quartz.addJob( job, true, true );
    quartz.resumeJob( job.getKey() );
    String name = engine == null ? "its" : "the " + engine.id();
    logger.info( "Resumed " + job.getKey() + ": " + name + " plugin is installed; " + missed + " run(s) missed while paused" );
    AuditTrail.record( AuditEvent.of( AUDIT_RESUMED )
      .actor( "scheduler" )
      .target( job.getKey().getName() )
      .detail( "resumed: " + name + " plugin is installed; " + missed + " run(s) missed while paused, not made up" ) );
  }

  /** Due times of the trigger after `from` and up to `to`, at most {@link #MAX_COUNTED}. */
  static int missedBetween( Trigger trigger, long from, long to ) {
    if ( to <= from || !( trigger instanceof OperableTrigger ) ) {
      return 0;
    }
    OperableTrigger copy = (OperableTrigger) ( (OperableTrigger) trigger ).clone();
    try {
      List<Date> times = TriggerUtils.computeFireTimesBetween( copy, null, new Date( from + 1 ), new Date( to ) );
      return Math.min( times.size(), MAX_COUNTED );
    } catch ( RuntimeException e ) {
      return 0;
    }
  }

  private static long parse( Object value, long fallback ) {
    try {
      return value == null ? fallback : Long.parseLong( String.valueOf( value ) );
    } catch ( NumberFormatException e ) {
      return fallback;
    }
  }

  /**
   * Before each run: a run of a schedule whose engine is missing pauses the schedule instead (the safety net), and the
   * catch-up run Quartz fires right after a resume doesn't run.
   */
  @Override
  public boolean vetoJobExecution( Trigger trigger, JobExecutionContext context ) {
    JobDetail job = context.getJobDetail();
    if ( job == null ) {
      return false;
    }
    JobDataMap data = job.getJobDataMap();
    Engine engine = engineOf( data );
    if ( engine != null && !installed.test( engine ) ) {
      try {
        pause( context.getScheduler(), job, engine );
      } catch ( SchedulerException | RuntimeException e ) {
        logger.warn( "Couldn't pause " + job.getKey() + ", whose engine plugin is missing: " + e.getMessage() );
      }
      return true;
    }
    Date due = context.getScheduledFireTime();
    long skipBefore = parse( data.get( SKIP_BEFORE ), Long.MIN_VALUE );
    if ( due != null && due.getTime() < skipBefore ) {
      logger.info( "Not running " + job.getKey() + " for the due times it missed while paused (" + due + ")" );
      return true;
    }
    return false;
  }
}
