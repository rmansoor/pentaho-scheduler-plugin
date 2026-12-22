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
import org.pentaho.platform.api.action.IAction;
import org.pentaho.platform.api.scheduler2.IBackgroundExecutionStreamProvider;
import org.pentaho.platform.api.scheduler2.IScheduler;
import org.pentaho.platform.api.scheduler2.SimpleJobTrigger;
import org.pentaho.platform.engine.core.system.PentahoSystem;
import org.pentaho.platform.engine.security.SecurityHelper;
import org.quartz.JobExecutionContext;
import org.quartz.JobKey;
import org.quartz.Trigger;

import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.Date;
import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Only when there is no {@link RunQueue} (CWBA-612), which counts the same setting across all servers and is used
 * whenever the schedules are in a database: how many background runs one person may have going at once on this server
 * (CWBA-482), so that one person's many
 * slow analyses or reports don't take every scheduler thread from everyone else's schedules.
 *
 * <ul>
 *   <li>Only actions that ask for it are counted: a public {@code boolean isLimitedPerPerson()} returning true,
 *   found by its name (the Studio analyses, reports and dashboards). Classic reports and transformations are not.</li>
 *   <li>The person is the user the run runs as: the schedule's owner. Administrators count like everyone else.</li>
 *   <li>The cap is the system setting {@value #SETTING} in pentaho.xml, {@value #DEFAULT_LIMIT} when unset. It counts
 *   the runs on <b>this server</b>: with a schedule store several servers share, each server has its own count.</li>
 *   <li>A run over the cap doesn't wait on a scheduler thread. It is put back as a one-time job a little later
 *   ({@link #delayMs}: 30 s, doubling to at most 5 minutes), with its parameters, output and e-mail, and the parameter
 *   {@value #WAITING} so the console can say why. When the schedule it came from has run again since, the put-back run
 *   is dropped: the newer run replaces it.</li>
 * </ul>
 */
public final class PerPersonRuns {

  private static final Log logger = LogFactory.getLog( PerPersonRuns.class );

  /** In pentaho.xml: {@code <scheduler.per-person-background-runs>2</scheduler.per-person-background-runs>}. Per server. */
  public static final String SETTING = "scheduler.per-person-background-runs";
  static final int DEFAULT_LIMIT = 2;
  static final String METHOD = "isLimitedPerPerson";
  /** On a put-back run: the cap it waited for, for the console's "Waiting: you already have N runs going". */
  public static final String WAITING = "helix.waitingForSlot";
  /** On a put-back run: how many times it was put back. */
  static final String WAITS = "helix.slotWaits";
  /** On a put-back run of a schedule that runs again: that schedule's id, and when the run was put back. */
  static final String RETRY_OF = "helix.retryOf";
  static final String RETRY_SINCE = "helix.retrySince";
  /** In the run's context when it was put back or dropped: it neither failed nor worked. */
  public static final String DEFERRED = "helix.deferred";

  private static final Map<String, AtomicInteger> RUNNING = new ConcurrentHashMap<>();

  /** What {@link #enter} decided. */
  public interface Slot extends AutoCloseable {
    /** Whether the run goes ahead now; when not, it was put back or dropped and must not run. */
    boolean runs();

    @Override
    void close();
  }

  private static final Slot FREE = new Slot() {
    @Override
    public boolean runs() {
      return true;
    }

    @Override
    public void close() {
      // nothing counted
    }
  };

  private static final Slot NOT_NOW = new Slot() {
    @Override
    public boolean runs() {
      return false;
    }

    @Override
    public void close() {
      // nothing counted
    }
  };

  /** Puts a run back as a one-time job; replaced in tests. */
  interface Requeue {
    void requeue( String user, String jobName, String actionId, Class<?> actionClass, Map<String, Object> params,
                  Date start, IBackgroundExecutionStreamProvider streamProvider ) throws Exception;
  }

  /** Whether the schedule has run since a time; replaced in tests. */
  interface RanSince {
    boolean ranSince( String jobId, long since ) throws Exception;
  }

  static volatile Requeue requeue = PerPersonRuns::requeueWithScheduler;
  static volatile RanSince ranSince = PerPersonRuns::ranSinceInScheduler;

  private PerPersonRuns() {
  }

  /**
   * Takes one of the person's slots for this run, or puts the run back when they have none free. Never fails: when it
   * can't decide, the run goes ahead.
   */
  public static Slot enter( Object action, String user, Map<String, Object> params, JobExecutionContext context ) {
    try {
      if ( user == null || user.isEmpty() || !limited( action ) ) {
        return FREE;
      }
      if ( supersededRetry( params ) ) {
        context.put( DEFERRED, Boolean.TRUE );
        logger.info( "Not running the put-back run of " + params.get( RETRY_OF ) + " for " + user
          + ": the schedule has run since" );
        return NOT_NOW;
      }
      int limit = limit();
      AtomicInteger count = RUNNING.computeIfAbsent( user, u -> new AtomicInteger() );
      if ( count.incrementAndGet() <= limit ) {
        return new Taken( user, count );
      }
      count.decrementAndGet();
      putBack( action, user, params, context, limit );
      context.put( DEFERRED, Boolean.TRUE );
      return NOT_NOW;
    } catch ( RuntimeException | LinkageError e ) {
      logger.warn( "Couldn't count the background runs of " + user + "; running it: " + e.getMessage() );
      return FREE;
    }
  }

  /** How many runs the person has going on this server. */
  static int running( String user ) {
    AtomicInteger count = RUNNING.get( user );
    return count == null ? 0 : count.get();
  }

  static void clear() {
    RUNNING.clear();
  }

  private static final class Taken implements Slot {
    private final String user;
    private final AtomicInteger count;
    private boolean closed;

    Taken( String user, AtomicInteger count ) {
      this.user = user;
      this.count = count;
    }

    @Override
    public boolean runs() {
      return true;
    }

    @Override
    public synchronized void close() {
      if ( !closed ) {
        closed = true;
        if ( count.decrementAndGet() <= 0 ) {
          RUNNING.remove( user, count );
        }
      }
    }
  }

  static boolean limited( Object action ) {
    if ( action == null ) {
      return false;
    }
    Class<?> type = action.getClass();
    while ( type != null && !Modifier.isPublic( type.getModifiers() ) ) {
      type = type.getSuperclass();
    }
    if ( type == null ) {
      return false;
    }
    try {
      Method m = type.getMethod( METHOD );
      return m.getReturnType() == boolean.class && Boolean.TRUE.equals( m.invoke( action ) );
    } catch ( NoSuchMethodException e ) {
      return false;
    } catch ( Exception | LinkageError e ) {
      return false;
    }
  }

  static int limit() {
    String value = null;
    try {
      value = PentahoSystem.getSystemSetting( SETTING, null );
    } catch ( RuntimeException | LinkageError e ) {
      // no system settings (tests): the default
    }
    if ( value != null ) {
      try {
        int n = Integer.parseInt( value.trim() );
        if ( n > 0 ) {
          return n;
        }
      } catch ( NumberFormatException e ) {
        // fall through
      }
      logger.warn( SETTING + " is not a positive whole number (" + value + "); using " + DEFAULT_LIMIT );
    }
    return DEFAULT_LIMIT;
  }

  /** 30 s, then doubling, at most 5 minutes. */
  static long delayMs( int waits ) {
    long delay = 30_000L << Math.min( Math.max( waits, 0 ), 4 );
    return Math.min( delay, 300_000L );
  }

  static boolean supersededRetry( Map<String, Object> params ) {
    Object of = params.get( RETRY_OF );
    Object since = params.get( RETRY_SINCE );
    if ( of == null || since == null ) {
      return false;
    }
    try {
      return ranSince.ranSince( String.valueOf( of ), Long.parseLong( String.valueOf( since ) ) );
    } catch ( Exception e ) {
      return false;
    }
  }

  private static void putBack( Object action, String user, Map<String, Object> params, JobExecutionContext context,
                               int limit ) {
    String jobName;
    try {
      jobName = QuartzJobKey.parse( context.getJobDetail().getKey().getName() ).getJobName();
    } catch ( Exception e ) {
      jobName = context.getJobDetail().getKey().getName();
    }
    Map<String, Object> again = new HashMap<>( params );
    int waits = parseInt( again.get( WAITS ) );
    again.put( WAITS, String.valueOf( waits + 1 ) );
    again.put( WAITING, String.valueOf( limit ) );
    Trigger trigger = context.getTrigger();
    if ( !again.containsKey( RETRY_OF ) && trigger != null && trigger.getNextFireTime() != null ) {
      // a schedule that runs again: its next run replaces this one if that comes first
      again.put( RETRY_OF, context.getJobDetail().getKey().getName() );
      again.put( RETRY_SINCE, String.valueOf( System.currentTimeMillis() ) );
    }
    Object actionId = again.get( IScheduler.RESERVEDMAPKEY_ACTIONID );
    Object sp = again.get( IScheduler.RESERVEDMAPKEY_STREAMPROVIDER );
    Date start = new Date( System.currentTimeMillis() + delayMs( waits ) );
    logger.info( "Waiting: " + user + " already has " + limit + " background runs going on this server; '" + jobName
      + "' runs at " + start );
    try {
      requeue.requeue( user, jobName, actionId == null ? null : String.valueOf( actionId ), action.getClass(), again,
        start, sp instanceof IBackgroundExecutionStreamProvider ? (IBackgroundExecutionStreamProvider) sp : null );
    } catch ( Exception e ) {
      logger.error( "Couldn't put back the run of '" + jobName + "' for " + user + "; it didn't run: " + e.getMessage() );
    }
  }

  private static int parseInt( Object value ) {
    try {
      return value == null ? 0 : Integer.parseInt( String.valueOf( value ) );
    } catch ( NumberFormatException e ) {
      return 0;
    }
  }

  @SuppressWarnings( "unchecked" )
  private static void requeueWithScheduler( String user, String jobName, String actionId, Class<?> actionClass,
                                            Map<String, Object> params, Date start,
                                            IBackgroundExecutionStreamProvider streamProvider ) throws Exception {
    IScheduler scheduler = PentahoSystem.getObjectFactory().get( IScheduler.class, "IScheduler2", null );
    SimpleJobTrigger trigger = new SimpleJobTrigger( start, null, 0, 1 );
    trigger.setUiPassParam( "RUN_ONCE" );
    SecurityHelper.getInstance().runAsUser( user, () -> {
      if ( actionId != null && !actionId.isEmpty() ) {
        scheduler.createJob( jobName, actionId, params, trigger, streamProvider );
      } else {
        scheduler.createJob( jobName, (Class<? extends IAction>) actionClass, params, trigger, streamProvider );
      }
      return null;
    } );
  }

  private static boolean ranSinceInScheduler( String jobId, long since ) throws Exception {
    IScheduler scheduler = PentahoSystem.getObjectFactory().get( IScheduler.class, "IScheduler2", null );
    if ( !( scheduler instanceof QuartzScheduler ) ) {
      return false;
    }
    org.quartz.Scheduler quartz = ( (QuartzScheduler) scheduler ).getQuartzScheduler();
    JobKey key = new JobKey( jobId, QuartzJobKey.parse( jobId ).getUserName() );
    for ( Trigger t : quartz.getTriggersOfJob( key ) ) {
      Date previous = t.getPreviousFireTime();
      if ( previous != null && previous.getTime() > since ) {
        return true;
      }
    }
    return false;
  }
}
