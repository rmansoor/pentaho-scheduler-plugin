/* Copyright (c) 2026 CrossWalk Data. All rights reserved. */

package org.pentaho.platform.scheduler2.quartz;

import com.crosswalkdata.platform.api.permissions.IPluginAccess;
import org.apache.commons.logging.Log;
import org.apache.commons.logging.LogFactory;
import com.crosswalkdata.platform.api.audit.AuditEvent;
import org.pentaho.platform.api.engine.IEngines;
import org.pentaho.platform.engine.core.system.PentahoSystem;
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
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.function.BiFunction;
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
 * <p>CWBA-1130: the same for a schedule whose owner lacks a plugin permission needed to run its file (a plugin guards
 * the file type, design 9043970 section 5c): paused and marked {@value #PAUSED_FOR_PERMISSION}, never deleted, resumed
 * when the owner holds it again. Each such pause and resume is audited. Permissions change on the Roles screen, not
 * only with the plugins, so {@link #reconcile} also runs every few minutes.</p>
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

  /** CWBA-1130: the permission (an id) a schedule is paused for, because its owner lacks it. */
  public static final String PAUSED_FOR_PERMISSION = "helix.pausedForPermission";
  /** CWBA-1130: that permission's English name, for the console. */
  public static final String PAUSED_FOR_PERMISSION_NAME = "helix.pausedForPermissionName";

  public static final String NAME = "helix-engine-pause";
  /** The audit event of a resumed schedule. */
  public static final String AUDIT_RESUMED = "schedule-resumed";
  /** CWBA-1130: the audit event of a schedule paused because its owner lacks a permission. */
  public static final String AUDIT_PAUSED = "schedule-paused";
  /** CWBA-1130: the audit event of a run that didn't happen because the owner's permission couldn't be checked. */
  public static final String AUDIT_SKIPPED = "schedule-skipped";
  /** The reason a run is skipped for. */
  static final String CANNOT_CHECK = "permission could not be checked";
  /** At most this many missed due times are counted for one schedule. */
  static final int MAX_COUNTED = 100_000;

  private static final Log logger = LogFactory.getLog( EnginePause.class );

  private final Predicate<String> installed;
  private final LongSupplier clock;
  private final BiFunction<String, String, Optional<IPluginAccess.Missing>> permissions;

  public EnginePause( Predicate<String> installed, LongSupplier clock ) {
    this( installed, clock, ( owner, file ) -> Optional.empty() );
  }

  /**
   * @param permissions the permission an owner (first) lacks to run a file (second), or empty; throws when it can't be
   *                    checked now (CWBA-1130)
   */
  public EnginePause( Predicate<String> installed, LongSupplier clock,
                      BiFunction<String, String, Optional<IPluginAccess.Missing>> permissions ) {
    this.installed = installed;
    this.clock = clock;
    this.permissions = permissions;
  }

  /** On this server: the plugin manager says which engines are installed, and the server's plugin access the rest. */
  public static EnginePause onThisServer() {
    return new EnginePause( EnginePause::installedOnThisServer, System::currentTimeMillis, ( owner, file ) -> {
      if ( owner == null || file == null ) {
        return Optional.empty();
      }
      IPluginAccess access = PentahoSystem.get( IPluginAccess.class );
      if ( access == null ) {
        throw new IPluginAccess.CannotCheck( "the server's plugin access isn't available" );
      }
      return access.missingToRunOrFail( owner, file );
    } );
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

  private static final java.util.concurrent.atomic.AtomicBoolean NO_ENGINES_WARNED =
    new java.util.concurrent.atomic.AtomicBoolean();

  /**
   * The server's engine information (CWBA-1285). With none, one WARN is logged: nothing new is paused, and a schedule
   * already paused for its engine stays paused and doesn't run.
   */
  private static IEngines engineInfo() {
    IEngines found = PentahoSystem.get( IEngines.class );
    if ( found == null && NO_ENGINES_WARNED.compareAndSet( false, true ) ) {
      logger.warn( "Nothing on this server provides " + IEngines.class.getName()
        + ", so no schedule is paused for a missing engine, and the ones paused for one stay paused. Check that "
        + "platform-services is installed." );
    }
    return found;
  }

  /** Whether the engine's runtime is installed on this server; true when the server has no engine information. */
  private static boolean installedOnThisServer( String engine ) {
    IEngines info = engineInfo();
    return info == null || info.installed( engine );
  }

  /** The id of the engine the schedule needs (named, or by its file), or null. */
  static String engineOf( JobDataMap data ) {
    IEngines info = engineInfo();
    if ( info == null ) {
      return null;
    }
    Object named = data.get( NEEDS_ENGINE );
    if ( named != null && info.known( String.valueOf( named ) ) ) {
      return String.valueOf( named );
    }
    String input = inputOf( data );
    return input == null ? null : info.forFile( input );
  }

  /** The file a schedule runs, or null for one that runs an action class. */
  static String inputOf( JobDataMap data ) {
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
    return String.valueOf( input );
  }

  /** The permission the schedule's owner lacks to run its file, or null; asked once per owner and file per pass. */
  private IPluginAccess.Missing permissionMissing( JobDataMap data, Map<String, Optional<IPluginAccess.Missing>> asked ) {
    String input = inputOf( data );
    Object owner = data.get( ActionUtil.QUARTZ_ACTIONUSER );
    if ( input == null || owner == null ) {
      return null;
    }
    String key = owner + "\n" + input;
    Optional<IPluginAccess.Missing> missing = asked == null ? null : asked.get( key );
    if ( missing == null ) {
      try {
        missing = permissions.apply( String.valueOf( owner ), input );
      } catch ( RuntimeException e ) {
        logger.warn( "Couldn't check the permissions of " + owner + " for " + input + ": " + e.getMessage() );
        missing = Optional.empty(); // can't tell: nothing is paused on a guess
      }
      if ( asked != null ) {
        asked.put( key, missing );
      }
    }
    return missing.orElse( null );
  }

  /**
   * Before a run: the permission the owner lacks to run the schedule's file, or null. Throws when it can't be checked:
   * a scheduled run passes through no web filter, so this is its only gate and a guess must not let it through.
   */
  private IPluginAccess.Missing permissionMissingNow( JobDataMap data ) {
    String input = inputOf( data );
    Object owner = data.get( ActionUtil.QUARTZ_ACTIONUSER );
    if ( input == null || owner == null ) {
      return null;
    }
    return permissions.apply( String.valueOf( owner ), input ).orElse( null );
  }

  /** A run that doesn't happen because the owner's permission couldn't be checked; the schedule stays as it is. */
  private void skipped( JobDetail job, RuntimeException why ) {
    JobDataMap data = job.getJobDataMap();
    logger.warn( "Not running " + job.getKey() + " this time: the permission of its owner couldn't be checked ("
      + why.getMessage() + "); the next run checks again" );
    PentahoSystem.auditTrail().record( AuditEvent.of( AUDIT_SKIPPED )
      .actor( "scheduler" )
      .target( job.getKey().getName() )
      .detail( "skipped this run: " + CANNOT_CHECK + " (owner " + data.get( ActionUtil.QUARTZ_ACTIONUSER ) + ", file "
        + inputOf( data ) + "); the schedule isn't paused and its next run checks again" ) );
  }

  /** What reconcile did. */
  public static final class Outcome {
    public int paused;
    public int resumed;
  }

  /** Pauses the schedules of missing engines and resumes those whose engine is back. Never throws. */
  public Outcome reconcile( Scheduler quartz ) {
    Outcome out = new Outcome();
    Map<String, Optional<IPluginAccess.Missing>> asked = new HashMap<>();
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
          reconcile( quartz, key, out, asked );
        } catch ( SchedulerException | RuntimeException e ) {
          logger.warn( "Couldn't check " + key + " for a missing engine plugin: " + e.getMessage() );
        }
      }
    }
    if ( out.paused > 0 || out.resumed > 0 ) {
      logger.info( "Engine plugins and permissions: " + out.paused + " schedule(s) paused, " + out.resumed + " resumed" );
    }
    return out;
  }

  private void reconcile( Scheduler quartz, JobKey key, Outcome out,
                          Map<String, Optional<IPluginAccess.Missing>> asked ) throws SchedulerException {
    JobDetail job = quartz.getJobDetail( key );
    if ( job == null ) {
      return;
    }
    JobDataMap data = job.getJobDataMap();
    String engine = engineOf( data );
    boolean engineThere = engine == null || installed.test( engine );
    Object mark = data.get( PAUSED_FOR );
    if ( mark != null ) {
      if ( engineInfo() == null ) {
        return; // CWBA-1285: without engine information, a schedule paused for its engine stays paused
      }
      if ( engineThere ) {
        IPluginAccess.Missing missing = permissionMissing( data, asked );
        if ( missing != null ) {
          // the engine is back, but the owner lacks a permission: the pause stays, for that reason now
          markPermission( quartz, job, missing );
          return;
        }
        resume( quartz, job, engine );
        out.resumed++;
      }
      return;
    }
    Object permissionMark = data.get( PAUSED_FOR_PERMISSION );
    if ( permissionMark != null ) {
      if ( !engineThere ) {
        return; // resumes with the engine, checked again then
      }
      IPluginAccess.Missing missing = permissionMissing( data, asked );
      if ( missing == null ) {
        resume( quartz, job, engine );
        out.resumed++;
      } else if ( !missing.permission().equals( String.valueOf( permissionMark ) ) ) {
        markPermission( quartz, job, missing );
      }
      return;
    }
    IPluginAccess.Missing missing = engineThere ? permissionMissing( data, asked ) : null;
    if ( engineThere && missing == null ) {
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
    if ( engineThere ) {
      pause( quartz, job, missing );
    } else {
      pause( quartz, job, engine );
    }
    out.paused++;
  }

  /** CWBA-1130: pauses a schedule whose owner lacks a permission to run its file; audited. */
  void pause( Scheduler quartz, JobDetail job, IPluginAccess.Missing missing ) throws SchedulerException {
    JobDataMap data = job.getJobDataMap();
    data.put( PAUSED_FOR_PERMISSION, missing.permission() );
    data.put( PAUSED_FOR_PERMISSION_NAME, missing.name() );
    data.put( PAUSED_AT, String.valueOf( clock.getAsLong() ) );
    data.remove( MISSED_RUNS );
    data.remove( SKIP_BEFORE );
    quartz.addJob( job, true, true );
    quartz.pauseJob( job.getKey() );
    Object owner = data.get( ActionUtil.QUARTZ_ACTIONUSER );
    logger.info( "Paused " + job.getKey() + ": its owner lacks the permission " + missing.permission() );
    PentahoSystem.auditTrail().record( AuditEvent.of( AUDIT_PAUSED )
      .actor( "scheduler" )
      .target( job.getKey().getName() )
      .detail( "paused: the owner " + owner + " lacks the permission " + missing.permission() + " (" + missing.name()
        + ", plugin " + missing.plugin() + ") needed to run " + inputOf( data ) + "; it resumes when they hold it" ) );
  }

  /** Changes the reason a schedule paused by the scheduler is kept paused for to a permission. */
  private void markPermission( Scheduler quartz, JobDetail job, IPluginAccess.Missing missing )
    throws SchedulerException {
    JobDataMap data = job.getJobDataMap();
    data.remove( PAUSED_FOR );
    data.put( PAUSED_FOR_PERMISSION, missing.permission() );
    data.put( PAUSED_FOR_PERMISSION_NAME, missing.name() );
    quartz.addJob( job, true, true );
    quartz.pauseJob( job.getKey() );
    PentahoSystem.auditTrail().record( AuditEvent.of( AUDIT_PAUSED )
      .actor( "scheduler" )
      .target( job.getKey().getName() )
      .detail( "kept paused: the owner " + data.get( ActionUtil.QUARTZ_ACTIONUSER ) + " lacks the permission "
        + missing.permission() + " (" + missing.name() + ", plugin " + missing.plugin() + ")" ) );
  }

  void pause( Scheduler quartz, JobDetail job, String engine ) throws SchedulerException {
    JobDataMap data = job.getJobDataMap();
    data.put( PAUSED_FOR, engine );
    data.put( PAUSED_AT, String.valueOf( clock.getAsLong() ) );
    data.remove( MISSED_RUNS );
    data.remove( SKIP_BEFORE );
    quartz.addJob( job, true, true );
    quartz.pauseJob( job.getKey() );
    logger.info( "Paused " + job.getKey() + ": it needs the " + engine + " plugin, which isn't installed" );
  }

  private void resume( Scheduler quartz, JobDetail job, String engine ) throws SchedulerException {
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
    Object permission = data.get( PAUSED_FOR_PERMISSION );
    data.remove( PAUSED_FOR );
    data.remove( PAUSED_FOR_PERMISSION );
    data.remove( PAUSED_FOR_PERMISSION_NAME );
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
    String name = engine == null ? "its" : "the " + engine;
    String why = permission != null ? "the owner holds the permission " + permission + " again"
      : name + " plugin is installed";
    logger.info( "Resumed " + job.getKey() + ": " + why + "; " + missed + " run(s) missed while paused" );
    PentahoSystem.auditTrail().record( AuditEvent.of( AUDIT_RESUMED )
      .actor( "scheduler" )
      .target( job.getKey().getName() )
      .detail( "resumed: " + why + "; " + missed + " run(s) missed while paused, not made up" ) );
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
    if ( data.get( PAUSED_FOR ) != null && engineInfo() == null ) {
      // CWBA-1285: still marked paused for its engine, and whether that engine is back can't be told: no run
      logger.info( "Not running " + job.getKey() + ": it is paused for the " + data.get( PAUSED_FOR )
        + " plugin, and this server has no engine information" );
      return true;
    }
    String engine = engineOf( data );
    if ( engine != null && !installed.test( engine ) ) {
      try {
        pause( context.getScheduler(), job, engine );
      } catch ( SchedulerException | RuntimeException e ) {
        logger.warn( "Couldn't pause " + job.getKey() + ", whose engine plugin is missing: " + e.getMessage() );
      }
      return true;
    }
    // CWBA-1130: the owner lost a permission between two checks: the schedule pauses instead of running. When it can't
    // be checked, this one run doesn't happen (the schedule isn't paused; the sweep pauses only on a clear answer).
    IPluginAccess.Missing missing;
    try {
      missing = permissionMissingNow( data );
    } catch ( RuntimeException e ) {
      skipped( job, e );
      return true;
    }
    if ( missing != null ) {
      try {
        pause( context.getScheduler(), job, missing );
      } catch ( SchedulerException | RuntimeException e ) {
        logger.warn( "Couldn't pause " + job.getKey() + ", whose owner lacks a permission: " + e.getMessage() );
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
