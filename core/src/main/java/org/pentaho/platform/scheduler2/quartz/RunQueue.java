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

import java.io.IOException;
import java.sql.Connection;
import java.sql.DatabaseMetaData;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.BooleanSupplier;
import java.util.function.IntSupplier;
import java.util.function.LongSupplier;

import org.apache.commons.logging.Log;
import org.apache.commons.logging.LogFactory;
import org.pentaho.platform.scheduler2.quartz.jobdata.JobDataFormat;
import org.quartz.JobDataMap;
import org.quartz.JobExecutionContext;
import org.quartz.JobKey;

/**
 * The run queue (CWBA-612): Studio analyses, reports and dashboards (the actions CWBA-482 limits) don't run on the
 * server whose Quartz fired them. The fire puts the run in {@code <prefix>HELIX_RUN_QUEUE}; each server's dispatcher
 * takes runs from it when it has a free slot and is the least busy server, and never more than
 * {@link PerPersonRuns#SETTING} runs of one person at a time across all servers.
 *
 * <ul>
 *   <li>Claims are made one at a time under the lock row {@value #LOCK} in Quartz's own LOCKS table, so the counts a
 *   server decides on can't change under it, on any database.</li>
 *   <li>A row holds the run's data as it was due, in the JSON format of CWBA-613 and read only through it: the job's
 *   own data and its trigger's, nothing else. Only servers write rows, from what Quartz fired.</li>
 *   <li>A server that stops ({@link #DEAD_MS} without a heartbeat) loses its running rows: they go back in the queue
 *   and run again elsewhere, unless the run journal says they had finished. After {@link #MAX_ATTEMPTS} the run
 *   counts as failed.</li>
 *   <li>Finished rows are kept {@link #KEEP_DAYS} days.</li>
 * </ul>
 */
public class RunQueue {

  private static final Log logger = LogFactory.getLog( RunQueue.class );

  /** In pentaho.xml: {@code <scheduler.queue.runs-per-server>4</scheduler.queue.runs-per-server>}. */
  public static final String SLOTS_SETTING = "scheduler.queue.runs-per-server";
  static final int DEFAULT_SLOTS = 4;
  static final String LOCK = "HELIX_RUN_QUEUE";
  static final String QUEUED = "QUEUED";
  static final String RUNNING = "RUNNING";
  static final String DONE = "DONE";
  static final String FAILED = "FAILED";
  /** The reason a waiting run gives: its owner has this many runs going. */
  static final String OWNER_CAP = "owner:";
  static final long TICK_MS = 2_000;
  static final long HEARTBEAT_MS = 5_000;
  static final long DEAD_MS = 30_000;
  static final int MAX_ATTEMPTS = 3;
  static final int KEEP_DAYS = 7;
  /** In a run's context: it came from the queue, so it runs here and now. */
  public static final String QUEUED_RUN = "helix.queuedRun";
  /** In a run's context: the server it was cut off on before it ran again. */
  public static final String INTERRUPTED_ON = "helix.interruptedOn";
  /** In a fired run's context: it went into the queue and runs later. */
  public static final String WENT_IN = "helix.queued";

  private static volatile RunQueue active;

  /** One queued run as a server took it. */
  public static final class Claimed {
    public final JobKey job;
    public final long due;
    public final String owner;
    public final String jobClass;
    public final byte[] data;
    public final String interruptedOn;

    Claimed( JobKey job, long due, String owner, String jobClass, byte[] data, String interruptedOn ) {
      this.job = job;
      this.due = due;
      this.owner = owner;
      this.jobClass = jobClass;
      this.data = data;
      this.interruptedOn = interruptedOn;
    }
  }

  /** A run waiting in the queue, for the Schedules page. */
  public static final class Waiting {
    public final long due;
    /** {@code owner:<n>} when its owner has n runs going; {@code null} when it waits for a free server. */
    public final String reason;
    public final String interruptedOn;

    Waiting( long due, String reason, String interruptedOn ) {
      this.due = due;
      this.reason = reason;
      this.interruptedOn = interruptedOn;
    }
  }

  /** Runs a claimed run; {@code true} when it worked. */
  public interface Runner {
    boolean run( Claimed run ) throws Exception;
  }

  /** Whether a run had already finished, from the run journal. */
  public interface Finished {
    boolean finished( JobKey job, long due ) throws SQLException;
  }

  private final SkippedRuns.Connections connections;
  private final String prefix;
  private final String schedName;
  private final String server;
  private final IntSupplier slots;
  private final IntSupplier perPerson;
  private final LongSupplier clock;
  private final long startedAt;
  private final Set<String> runningHere = ConcurrentHashMap.newKeySet();
  private final AtomicBoolean nudged = new AtomicBoolean();
  private volatile boolean tablesChecked;
  private volatile long lastHeartbeat;
  private volatile long lastCleanup;
  private volatile Runner runner;
  private volatile Finished finished = ( job, due ) -> false;
  private volatile BooleanSupplier mayClaim = () -> true;
  private ScheduledExecutorService timer;
  private ExecutorService workers;

  public RunQueue( SkippedRuns.Connections connections, String prefix, String schedName, String server, IntSupplier slots,
                   IntSupplier perPerson, LongSupplier clock ) {
    this.connections = connections;
    this.prefix = prefix;
    this.schedName = schedName;
    this.server = server;
    this.slots = slots;
    this.perPerson = perPerson;
    this.clock = clock;
    this.startedAt = clock.getAsLong();
  }

  /** {@value #SLOTS_SETTING} from pentaho.xml; {@value #DEFAULT_SLOTS} when unset or not a positive whole number. */
  public static int slotsSetting() {
    String value = null;
    try {
      value = org.pentaho.platform.engine.core.system.PentahoSystem.getSystemSetting( SLOTS_SETTING, null );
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
      logger.warn( SLOTS_SETTING + " is not a positive whole number (" + value + "); using " + DEFAULT_SLOTS );
    }
    return DEFAULT_SLOTS;
  }

  /** The queue the scheduler on this server uses; {@code null} when there is none (no database store). */
  public static RunQueue active() {
    return active;
  }

  static void setActive( RunQueue queue ) {
    active = queue;
  }

  public void setRunner( Runner runner ) {
    this.runner = runner;
  }

  public void setFinished( Finished finished ) {
    this.finished = finished;
  }

  /** Whether this server takes runs now: false while the scheduler is paused, held or set not to run schedules. */
  public void setMayClaim( BooleanSupplier mayClaim ) {
    this.mayClaim = mayClaim;
  }

  String table() {
    return prefix + "HELIX_RUN_QUEUE";
  }

  String serversTable() {
    return prefix + "HELIX_RUN_SERVERS";
  }

  /** Makes the tables, then takes runs every {@link #TICK_MS} and whenever {@link #nudge} asks. */
  public synchronized void start() throws SQLException {
    try ( Connection c = open() ) {
      // nothing runs here yet: rows this server had running before it restarted go back in the queue
      requeueOwnStale( c );
    }
    ClassLoader loader = Thread.currentThread().getContextClassLoader();
    AtomicInteger n = new AtomicInteger();
    workers = Executors.newCachedThreadPool( r -> {
      Thread t = new Thread( r, "helix-run-queue-" + n.incrementAndGet() );
      t.setDaemon( true );
      t.setContextClassLoader( loader );
      return t;
    } );
    timer = Executors.newSingleThreadScheduledExecutor( r -> {
      Thread t = new Thread( r, "helix-run-queue-dispatcher" );
      t.setDaemon( true );
      t.setContextClassLoader( loader );
      return t;
    } );
    timer.scheduleWithFixedDelay( this::tickQuietly, 0, TICK_MS, TimeUnit.MILLISECONDS );
  }

  public synchronized void stop() {
    if ( timer != null ) {
      timer.shutdownNow();
      timer = null;
    }
    if ( workers != null ) {
      workers.shutdown();
      workers = null;
    }
    if ( active == this ) {
      active = null;
    }
  }

  /** Takes runs now instead of at the next tick (a run was queued or ended here). */
  public void nudge() {
    ScheduledExecutorService t = timer;
    if ( t != null && nudged.compareAndSet( false, true ) ) {
      try {
        t.execute( () -> {
          nudged.set( false );
          tickQuietly();
        } );
      } catch ( RuntimeException e ) {
        nudged.set( false );
      }
    }
  }

  private void tickQuietly() {
    try {
      tick();
    } catch ( SQLException | RuntimeException e ) {
      logger.warn( "The run queue couldn't take runs just now: " + e.getMessage() );
    }
  }

  /** Heartbeat, give back the runs of stopped servers, then take what this server may take. */
  void tick() throws SQLException {
    long now = clock.getAsLong();
    if ( now - lastHeartbeat >= HEARTBEAT_MS ) {
      heartbeat( now );
    }
    requeueDead();
    if ( now - lastCleanup >= 3_600_000L ) {
      cleanup( now );
    }
    if ( !mayClaimNow() ) {
      return;
    }
    ExecutorService w = workers;
    Claimed run;
    while ( ( run = claim() ) != null ) {
      Claimed taken = run;
      if ( w == null ) {
        runClaimed( taken );
      } else {
        w.execute( () -> runClaimed( taken ) );
      }
    }
  }

  private boolean mayClaimNow() {
    try {
      return runner != null && mayClaim.getAsBoolean();
    } catch ( RuntimeException e ) {
      return false;
    }
  }

  /**
   * Puts a run Quartz fired in the queue.
   *
   * @return false when it couldn't: the run then runs where it fired, as before
   */
  public boolean enqueue( JobExecutionContext context, String owner ) {
    JobKey job = context.getJobDetail().getKey();
    long due = RunJournal.dueTime( context );
    try {
      byte[] data = JobDataFormat.write( new JobDataMap( context.getMergedJobDataMap().getWrappedMap() ) );
      try ( Connection c = open();
            PreparedStatement s = c.prepareStatement( "INSERT INTO " + table() + " (SCHED_NAME, JOB_NAME, JOB_GROUP,"
              + " DUE_TIME, OWNER, QUEUED_AT, STATE, ATTEMPTS, JOB_CLASS, DATA) VALUES (?, ?, ?, ?, ?, ?, ?, 0, ?, ?)" ) ) {
        if ( find( c, job, due ) != null ) {
          return true; // the same due time is queued already (Quartz fired it again after its server stopped)
        }
        s.setString( 1, schedName );
        s.setString( 2, job.getName() );
        s.setString( 3, job.getGroup() );
        s.setLong( 4, due );
        s.setString( 5, owner );
        s.setLong( 6, clock.getAsLong() );
        s.setString( 7, QUEUED );
        s.setString( 8, context.getJobDetail().getJobClass().getName() );
        s.setBytes( 9, data );
        s.executeUpdate();
      }
      nudge();
      return true;
    } catch ( IOException | SQLException | RuntimeException e ) {
      logger.warn( "Couldn't put " + job + " in the run queue; it runs on this server: " + e.getMessage() );
      return false;
    }
  }

  /** Takes the next run this server may run, or {@code null}. */
  Claimed claim() throws SQLException {
    if ( !mayClaimNow() ) {
      return null;
    }
    try ( Connection c = open() ) {
      c.setAutoCommit( false );
      try {
        Claimed taken = claim( c );
        c.commit();
        if ( taken != null ) {
          runningHere.add( key( taken.job, taken.due ) );
        }
        return taken;
      } catch ( SQLException | RuntimeException e ) {
        c.rollback();
        throw e;
      } finally {
        c.setAutoCommit( true );
      }
    }
  }

  private Claimed claim( Connection c ) throws SQLException {
    lock( c );
    long now = clock.getAsLong();
    Map<String, int[]> load = load( c, now ); // server -> {running, slots}
    int mySlots = Math.max( 1, slots.getAsInt() );
    int[] mine = load.computeIfAbsent( server, s -> new int[] { 0, mySlots } );
    mine[ 1 ] = mySlots;
    if ( mine[ 0 ] >= mySlots ) {
      return null;
    }
    for ( Map.Entry<String, int[]> e : load.entrySet() ) {
      int[] other = e.getValue();
      // a less busy server with a free slot takes it; on a tie whoever comes first
      if ( !e.getKey().equals( server ) && other[ 0 ] < other[ 1 ]
        && (long) other[ 0 ] * mySlots < (long) mine[ 0 ] * other[ 1 ] ) {
        return null;
      }
    }
    int cap = Math.max( 1, perPerson.getAsInt() );
    Map<String, Integer> byOwner = new HashMap<>();
    Set<String> busyJobs = new java.util.HashSet<>();
    try ( PreparedStatement s = c.prepareStatement( "SELECT OWNER, JOB_NAME, JOB_GROUP FROM " + table()
      + " WHERE SCHED_NAME = ? AND STATE = '" + RUNNING + "'" ) ) {
      s.setString( 1, schedName );
      try ( ResultSet r = s.executeQuery() ) {
        while ( r.next() ) {
          byOwner.merge( r.getString( 1 ), 1, Integer::sum );
          busyJobs.add( r.getString( 2 ) + "\n" + r.getString( 3 ) );
        }
      }
    }
    List<Object[]> queued = new ArrayList<>();
    try ( PreparedStatement s = c.prepareStatement( "SELECT JOB_NAME, JOB_GROUP, DUE_TIME, OWNER, REASON FROM " + table()
      + " WHERE SCHED_NAME = ? AND STATE = '" + QUEUED + "' ORDER BY DUE_TIME, QUEUED_AT" ) ) {
      s.setString( 1, schedName );
      try ( ResultSet r = s.executeQuery() ) {
        while ( r.next() ) {
          queued.add( new Object[] { r.getString( 1 ), r.getString( 2 ), r.getLong( 3 ), r.getString( 4 ),
            r.getString( 5 ) } );
        }
      }
    }
    for ( Object[] q : queued ) {
      JobKey job = new JobKey( (String) q[ 0 ], (String) q[ 1 ] );
      long due = (Long) q[ 2 ];
      String owner = (String) q[ 3 ];
      String reason = (String) q[ 4 ];
      if ( byOwner.getOrDefault( owner, 0 ) >= cap ) {
        String why = OWNER_CAP + cap;
        if ( !why.equals( reason ) ) {
          setReason( c, job, due, why );
        }
        continue;
      }
      if ( reason != null ) {
        setReason( c, job, due, null );
      }
      if ( busyJobs.contains( job.getName() + "\n" + job.getGroup() ) ) {
        continue; // a schedule never runs twice at once (CWBA-691): its earlier run is still going
      }
      try ( PreparedStatement u = c.prepareStatement( "UPDATE " + table() + " SET STATE = '" + RUNNING + "', SERVER = ?,"
        + " CLAIMED_AT = ?, REASON = NULL WHERE SCHED_NAME = ? AND JOB_NAME = ? AND JOB_GROUP = ? AND DUE_TIME = ?"
        + " AND STATE = '" + QUEUED + "'" ) ) {
        u.setString( 1, server );
        u.setLong( 2, now );
        u.setString( 3, schedName );
        u.setString( 4, job.getName() );
        u.setString( 5, job.getGroup() );
        u.setLong( 6, due );
        if ( u.executeUpdate() != 1 ) {
          continue;
        }
      }
      try ( PreparedStatement s = c.prepareStatement( "SELECT OWNER, JOB_CLASS, DATA, INTERRUPTED_ON FROM " + table()
        + " WHERE SCHED_NAME = ? AND JOB_NAME = ? AND JOB_GROUP = ? AND DUE_TIME = ?" ) ) {
        s.setString( 1, schedName );
        s.setString( 2, job.getName() );
        s.setString( 3, job.getGroup() );
        s.setLong( 4, due );
        try ( ResultSet r = s.executeQuery() ) {
          r.next();
          return new Claimed( job, due, r.getString( 1 ), r.getString( 2 ), r.getBytes( 3 ), r.getString( 4 ) );
        }
      }
    }
    return null;
  }

  /** Runs a claimed run here and records how it ended. */
  void runClaimed( Claimed run ) {
    boolean worked = false;
    try {
      if ( finished.finished( run.job, run.due ) ) {
        logger.info( "Not running " + run.job + " (due " + new java.util.Date( run.due ) + ") again: it had finished" );
        worked = true;
      } else {
        worked = runner.run( run );
      }
    } catch ( Exception | LinkageError e ) {
      logger.error( "The queued run of " + run.job + " failed: " + e.getMessage(), e );
    } finally {
      end( run, worked );
      runningHere.remove( key( run.job, run.due ) );
      nudge();
    }
  }

  private void end( Claimed run, boolean worked ) {
    try ( Connection c = open();
          PreparedStatement s = c.prepareStatement( "UPDATE " + table() + " SET STATE = ?, ENDED = ?, DATA = NULL"
            + " WHERE SCHED_NAME = ? AND JOB_NAME = ? AND JOB_GROUP = ? AND DUE_TIME = ? AND SERVER = ?" ) ) {
      s.setString( 1, worked ? DONE : FAILED );
      s.setLong( 2, clock.getAsLong() );
      s.setString( 3, schedName );
      s.setString( 4, run.job.getName() );
      s.setString( 5, run.job.getGroup() );
      s.setLong( 6, run.due );
      s.setString( 7, server );
      s.executeUpdate();
    } catch ( SQLException e ) {
      logger.warn( "Couldn't record the end of the queued run of " + run.job + ": " + e.getMessage() );
    }
  }

  /** Drops the runs of a deleted schedule that haven't started. */
  public void dropQueued( JobKey job ) {
    try ( Connection c = open();
          PreparedStatement s = c.prepareStatement( "DELETE FROM " + table() + " WHERE SCHED_NAME = ? AND JOB_NAME = ?"
            + " AND JOB_GROUP = ? AND STATE = '" + QUEUED + "'" ) ) {
      s.setString( 1, schedName );
      s.setString( 2, job.getName() );
      s.setString( 3, job.getGroup() );
      s.executeUpdate();
    } catch ( SQLException e ) {
      logger.warn( "Couldn't drop the queued runs of " + job + ": " + e.getMessage() );
    }
  }

  /** A schedule's runs waiting in the queue, oldest first. */
  public List<Waiting> waiting( JobKey job ) throws SQLException {
    List<Waiting> out = new ArrayList<>();
    try ( Connection c = open();
          PreparedStatement s = c.prepareStatement( "SELECT DUE_TIME, REASON, INTERRUPTED_ON FROM " + table()
            + " WHERE SCHED_NAME = ? AND JOB_NAME = ? AND JOB_GROUP = ? AND STATE = '" + QUEUED + "' ORDER BY DUE_TIME" ) ) {
      s.setString( 1, schedName );
      s.setString( 2, job.getName() );
      s.setString( 3, job.getGroup() );
      try ( ResultSet r = s.executeQuery() ) {
        while ( r.next() ) {
          out.add( new Waiting( r.getLong( 1 ), r.getString( 2 ), r.getString( 3 ) ) );
        }
      }
    }
    return out;
  }

  /** The row's state, for tests and the journal. */
  String state( JobKey job, long due ) throws SQLException {
    try ( Connection c = open() ) {
      return find( c, job, due );
    }
  }

  private String find( Connection c, JobKey job, long due ) throws SQLException {
    try ( PreparedStatement s = c.prepareStatement( "SELECT STATE FROM " + table() + " WHERE SCHED_NAME = ? AND"
      + " JOB_NAME = ? AND JOB_GROUP = ? AND DUE_TIME = ?" ) ) {
      s.setString( 1, schedName );
      s.setString( 2, job.getName() );
      s.setString( 3, job.getGroup() );
      s.setLong( 4, due );
      try ( ResultSet r = s.executeQuery() ) {
        return r.next() ? r.getString( 1 ) : null;
      }
    }
  }

  private void setReason( Connection c, JobKey job, long due, String reason ) throws SQLException {
    try ( PreparedStatement s = c.prepareStatement( "UPDATE " + table() + " SET REASON = ? WHERE SCHED_NAME = ? AND"
      + " JOB_NAME = ? AND JOB_GROUP = ? AND DUE_TIME = ?" ) ) {
      s.setString( 1, reason );
      s.setString( 2, schedName );
      s.setString( 3, job.getName() );
      s.setString( 4, job.getGroup() );
      s.setLong( 5, due );
      s.executeUpdate();
    }
  }

  /** Live servers that take runs, with how many each runs and may run. */
  private Map<String, int[]> load( Connection c, long now ) throws SQLException {
    Map<String, int[]> load = new HashMap<>();
    try ( PreparedStatement s = c.prepareStatement( "SELECT SERVER, SLOTS FROM " + serversTable()
      + " WHERE SCHED_NAME = ? AND SEEN_AT >= ? AND SLOTS > 0" ) ) {
      s.setString( 1, schedName );
      s.setLong( 2, now - DEAD_MS );
      try ( ResultSet r = s.executeQuery() ) {
        while ( r.next() ) {
          load.put( r.getString( 1 ), new int[] { 0, r.getInt( 2 ) } );
        }
      }
    }
    try ( PreparedStatement s = c.prepareStatement( "SELECT SERVER, COUNT(*) FROM " + table()
      + " WHERE SCHED_NAME = ? AND STATE = '" + RUNNING + "' GROUP BY SERVER" ) ) {
      s.setString( 1, schedName );
      try ( ResultSet r = s.executeQuery() ) {
        while ( r.next() ) {
          int[] l = load.get( r.getString( 1 ) );
          if ( l != null ) {
            l[ 0 ] = r.getInt( 2 );
          }
        }
      }
    }
    return load;
  }

  void heartbeat( long now ) throws SQLException {
    int free = mayClaimNow() ? Math.max( 1, slots.getAsInt() ) : 0; // a server that doesn't take runs isn't counted
    try ( Connection c = open() ) {
      try ( PreparedStatement s = c.prepareStatement( "UPDATE " + serversTable() + " SET SLOTS = ?, SEEN_AT = ?"
        + " WHERE SCHED_NAME = ? AND SERVER = ?" ) ) {
        s.setInt( 1, free );
        s.setLong( 2, now );
        s.setString( 3, schedName );
        s.setString( 4, server );
        if ( s.executeUpdate() > 0 ) {
          lastHeartbeat = now;
          return;
        }
      }
      try ( PreparedStatement s = c.prepareStatement( "INSERT INTO " + serversTable() + " (SCHED_NAME, SERVER, SLOTS,"
        + " SEEN_AT) VALUES (?, ?, ?, ?)" ) ) {
        s.setString( 1, schedName );
        s.setString( 2, server );
        s.setInt( 3, free );
        s.setLong( 4, now );
        s.executeUpdate();
      }
      lastHeartbeat = now;
    }
  }

  /** Gives back the runs of servers that stopped: they run again elsewhere. */
  int requeueDead() throws SQLException {
    long deadBefore = clock.getAsLong() - DEAD_MS;
    try ( Connection c = open() ) {
      List<Object[]> lost = new ArrayList<>();
      try ( PreparedStatement s = c.prepareStatement( "SELECT JOB_NAME, JOB_GROUP, DUE_TIME, SERVER, ATTEMPTS FROM "
        + table() + " q WHERE SCHED_NAME = ? AND STATE = '" + RUNNING + "' AND SERVER <> ? AND NOT EXISTS (SELECT 1 FROM "
        + serversTable() + " v WHERE v.SCHED_NAME = q.SCHED_NAME AND v.SERVER = q.SERVER AND v.SEEN_AT >= ?)" ) ) {
        s.setString( 1, schedName );
        s.setString( 2, server );
        s.setLong( 3, deadBefore );
        try ( ResultSet r = s.executeQuery() ) {
          while ( r.next() ) {
            lost.add( new Object[] { new JobKey( r.getString( 1 ), r.getString( 2 ) ), r.getLong( 3 ), r.getString( 4 ),
              r.getInt( 5 ) } );
          }
        }
      }
      int n = 0;
      for ( Object[] l : lost ) {
        n += giveBack( c, (JobKey) l[ 0 ], (Long) l[ 1 ], (String) l[ 2 ], (Integer) l[ 3 ] );
      }
      return n;
    }
  }

  private void requeueOwnStale( Connection c ) throws SQLException {
    List<Object[]> lost = new ArrayList<>();
    try ( PreparedStatement s = c.prepareStatement( "SELECT JOB_NAME, JOB_GROUP, DUE_TIME, ATTEMPTS FROM " + table()
      + " WHERE SCHED_NAME = ? AND STATE = '" + RUNNING + "' AND SERVER = ? AND CLAIMED_AT < ?" ) ) {
      s.setString( 1, schedName );
      s.setString( 2, server );
      s.setLong( 3, startedAt );
      try ( ResultSet r = s.executeQuery() ) {
        while ( r.next() ) {
          lost.add( new Object[] { new JobKey( r.getString( 1 ), r.getString( 2 ) ), r.getLong( 3 ), r.getInt( 4 ) } );
        }
      }
    }
    for ( Object[] l : lost ) {
      giveBack( c, (JobKey) l[ 0 ], (Long) l[ 1 ], server, (Integer) l[ 2 ] );
    }
  }

  /** One lost run: back in the queue, or failed after {@link #MAX_ATTEMPTS}. Only the server that moves it counts. */
  private int giveBack( Connection c, JobKey job, long due, String lostOn, int attempts ) throws SQLException {
    boolean again = attempts + 1 < MAX_ATTEMPTS;
    try ( PreparedStatement s = c.prepareStatement( "UPDATE " + table() + " SET STATE = ?, SERVER = NULL, CLAIMED_AT ="
      + " NULL, ATTEMPTS = ?, INTERRUPTED_ON = ?, ENDED = ? WHERE SCHED_NAME = ? AND JOB_NAME = ? AND JOB_GROUP = ? AND"
      + " DUE_TIME = ? AND STATE = '" + RUNNING + "' AND SERVER = ?" ) ) {
      s.setString( 1, again ? QUEUED : FAILED );
      s.setInt( 2, attempts + 1 );
      s.setString( 3, lostOn );
      if ( again ) {
        s.setNull( 4, java.sql.Types.NUMERIC );
      } else {
        s.setLong( 4, clock.getAsLong() );
      }
      s.setString( 5, schedName );
      s.setString( 6, job.getName() );
      s.setString( 7, job.getGroup() );
      s.setLong( 8, due );
      s.setString( 9, lostOn );
      if ( s.executeUpdate() == 0 ) {
        return 0;
      }
    }
    if ( again ) {
      logger.warn( "The run of " + job + " (due " + new java.util.Date( due ) + ") was cut off on " + lostOn
        + "; it runs again on another server" );
    } else {
      logger.error( "The run of " + job + " (due " + new java.util.Date( due ) + ") was cut off " + MAX_ATTEMPTS
        + " times, last on " + lostOn + "; it doesn't run again" );
    }
    return 1;
  }

  private void cleanup( long now ) throws SQLException {
    try ( Connection c = open();
          PreparedStatement s = c.prepareStatement( "DELETE FROM " + table() + " WHERE SCHED_NAME = ? AND STATE IN ('"
            + DONE + "', '" + FAILED + "') AND ENDED < ?" ) ) {
      s.setString( 1, schedName );
      s.setLong( 2, now - KEEP_DAYS * 86_400_000L );
      s.executeUpdate();
      lastCleanup = now;
    }
  }

  /** Quartz's lock row for the queue, held until the transaction ends. */
  private void lock( Connection c ) throws SQLException {
    String locks = prefix + "LOCKS";
    try ( PreparedStatement s = c.prepareStatement( "UPDATE " + locks + " SET LOCK_NAME = LOCK_NAME WHERE SCHED_NAME = ?"
      + " AND LOCK_NAME = ?" ) ) {
      s.setString( 1, schedName );
      s.setString( 2, LOCK );
      if ( s.executeUpdate() > 0 ) {
        return;
      }
    }
    try ( PreparedStatement s = c.prepareStatement( "INSERT INTO " + locks + " (SCHED_NAME, LOCK_NAME) VALUES (?, ?)" ) ) {
      s.setString( 1, schedName );
      s.setString( 2, LOCK );
      s.executeUpdate();
    } catch ( SQLException e ) {
      // another server made it just now: wait for its lock
      try ( PreparedStatement s = c.prepareStatement( "UPDATE " + locks + " SET LOCK_NAME = LOCK_NAME WHERE"
        + " SCHED_NAME = ? AND LOCK_NAME = ?" ) ) {
        s.setString( 1, schedName );
        s.setString( 2, LOCK );
        s.executeUpdate();
      }
    }
  }

  private static String key( JobKey job, long due ) {
    return job.getGroup() + "\n" + job.getName() + "\n" + due;
  }

  /** The runs claimed on this server that are going now. */
  Set<String> runningHere() {
    return Collections.unmodifiableSet( runningHere );
  }

  /** A connection with auto-commit; the tables are made when missing. */
  private Connection open() throws SQLException {
    Connection c = connections.get();
    try {
      c.setAutoCommit( true );
      if ( !tablesChecked ) {
        ensureTables( c );
        tablesChecked = true;
      }
      return c;
    } catch ( SQLException e ) {
      c.close();
      throw e;
    }
  }

  private void ensureTables( Connection c ) throws SQLException {
    String product = c.getMetaData().getDatabaseProductName().toLowerCase( Locale.ROOT );
    String text = "VARCHAR";
    String bytes = "BLOB";
    if ( product.contains( "postgres" ) ) {
      bytes = "BYTEA";
    } else if ( product.contains( "mysql" ) || product.contains( "mariadb" ) ) {
      bytes = "LONGBLOB";
    } else if ( product.contains( "oracle" ) ) {
      text = "VARCHAR2";
    } else if ( product.contains( "microsoft" ) ) {
      text = "NVARCHAR";
      bytes = "VARBINARY(MAX)";
    }
    create( c, table(), "CREATE TABLE " + table() + " (SCHED_NAME " + text + "(120) NOT NULL, JOB_NAME " + text
      + "(200) NOT NULL, JOB_GROUP " + text + "(200) NOT NULL, DUE_TIME NUMERIC(19, 0) NOT NULL, OWNER " + text
      + "(200) NOT NULL, QUEUED_AT NUMERIC(19, 0) NOT NULL, STATE " + text + "(16) NOT NULL, SERVER " + text + "(200),"
      + " CLAIMED_AT NUMERIC(19, 0), ENDED NUMERIC(19, 0), ATTEMPTS INTEGER NOT NULL, REASON " + text + "(200),"
      + " INTERRUPTED_ON " + text + "(200), JOB_CLASS " + text + "(250) NOT NULL, DATA " + bytes + ","
      + " PRIMARY KEY (SCHED_NAME, JOB_NAME, JOB_GROUP, DUE_TIME))" );
    create( c, serversTable(), "CREATE TABLE " + serversTable() + " (SCHED_NAME " + text + "(120) NOT NULL, SERVER "
      + text + "(200) NOT NULL, SLOTS INTEGER NOT NULL, SEEN_AT NUMERIC(19, 0) NOT NULL,"
      + " PRIMARY KEY (SCHED_NAME, SERVER))" );
  }

  private static void create( Connection c, String table, String ddl ) throws SQLException {
    if ( exists( c, table ) ) {
      return;
    }
    try ( Statement s = c.createStatement() ) {
      s.execute( ddl );
    } catch ( SQLException e ) {
      if ( !exists( c, table ) ) { // another server may have made it just now
        throw e;
      }
    }
  }

  static boolean exists( Connection c, String table ) throws SQLException {
    DatabaseMetaData md = c.getMetaData();
    for ( String name : new String[] { table, table.toUpperCase( Locale.ROOT ), table.toLowerCase( Locale.ROOT ) } ) {
      try ( ResultSet r = md.getTables( null, null, name, null ) ) {
        if ( r.next() ) {
          return true;
        }
      }
    }
    return false;
  }
}
