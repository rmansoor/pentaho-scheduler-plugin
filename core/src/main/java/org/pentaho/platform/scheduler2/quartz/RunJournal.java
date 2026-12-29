/* Copyright (c) 2026 CrossWalk Data. All rights reserved. */
package org.pentaho.platform.scheduler2.quartz;

import org.apache.commons.logging.Log;
import org.apache.commons.logging.LogFactory;
import org.quartz.JobExecutionContext;
import org.quartz.JobExecutionException;
import org.quartz.JobKey;
import org.quartz.JobListener;

import java.sql.Connection;
import java.sql.DatabaseMetaData;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Locale;
import java.util.function.Consumer;
import java.util.function.LongSupplier;

/**
 * Which server ran each run of a schedule, and whether it finished (CWBA-606), in the shared schedule store:
 * {@code <prefix>HELIX_RUNS}, made when missing, kept {@link SkippedRuns#KEEP_DAYS} days.
 *
 * <ul>
 *   <li>A run is written as RUNNING when it starts and DONE or FAILED when it ends, each in its own transaction. A run
 *   put back because its owner already had their limit of background runs going (CWBA-482) ends as WAITING.</li>
 *   <li>When a server stops checking in, Quartz runs its cut-off runs again on another server (schedules request
 *   recovery, decided 2026-12-22). That run keeps the original due time; before it starts, {@link #finished} tells
 *   whether the original run had in fact finished (it can end just before its server dies, which Quartz can't tell),
 *   and then the run is skipped. Otherwise it is written as RECOVERED, naming the server it was cut off on.</li>
 *   <li>Runs left RUNNING on a server that stopped checking in, and not run again, are marked INTERRUPTED by
 *   {@link #markInterrupted}.</li>
 *   <li>CWBA-1023: a FAILED run keeps why: {@code REASON}, the action's own sentence for people (cleaned, one line, at
 *   most {@link FailureReasons#LONGEST} characters), and {@code REASON_CODE} ({@link RunFailureCodes}). Both columns
 *   are added to an older table in place ({@link TableColumns}); its rows keep them empty and read as OTHER.</li>
 *   <li>Deleting a schedule deletes its runs ({@link #forget}); the table is the shared store's, so that is every
 *   server's journal.</li>
 * </ul>
 */
public class RunJournal implements JobListener {

  public static final String NAME = "helix-run-journal";
  public static final String RUNNING = "RUNNING";
  public static final String DONE = "DONE";
  public static final String FAILED = "FAILED";
  public static final String INTERRUPTED = "INTERRUPTED";
  /** Put back for later by {@link PerPersonRuns}: it didn't run here, and its later run is a job of its own. */
  public static final String WAITING = "WAITING";

  /** One run. */
  public static final class Run {
    public final JobKey job;
    public final Date due;
    public final Date started;
    public final Date ended;
    public final String state;
    public final String server;
    /** The server the run was cut off on, when it ran again; else {@code null}. */
    public final String interruptedOn;
    /** CWBA-1023, for a FAILED run: the action's sentence, or {@code null}. */
    public final String reason;
    /** CWBA-1023, for a FAILED run: {@link RunFailureCodes}; {@code null} for a row from before it. */
    public final String reasonCode;

    Run( JobKey job, Date due, Date started, Date ended, String state, String server, String interruptedOn ) {
      this( job, due, started, ended, state, server, interruptedOn, null, null );
    }

    Run( JobKey job, Date due, Date started, Date ended, String state, String server, String interruptedOn,
         String reason, String reasonCode ) {
      this.job = job;
      this.due = due;
      this.started = started;
      this.ended = ended;
      this.state = state;
      this.server = server;
      this.interruptedOn = interruptedOn;
      this.reason = reason;
      this.reasonCode = reasonCode;
    }
  }

  private static final Log logger = LogFactory.getLog( RunJournal.class );

  private final SkippedRuns.Connections connections;
  private final String prefix;
  private final String schedName;
  private final String instanceId;
  private final LongSupplier clock;
  private volatile boolean tableChecked;
  private volatile Consumer<Run> onInterrupted;
  private volatile String queueTable;
  private volatile boolean columnsChecked;

  public RunJournal( SkippedRuns.Connections connections, String prefix, String schedName, String instanceId,
                     LongSupplier clock ) {
    this.connections = connections;
    this.prefix = prefix;
    this.schedName = schedName;
    this.instanceId = instanceId;
    this.clock = clock;
  }

  @Override
  public String getName() {
    return NAME;
  }

  /** The due time a run belongs to: for a run Quartz runs again after a server died, the original one. */
  static long dueTime( JobExecutionContext context ) {
    if ( context.isRecovering() ) {
      // the original run's due time; Quartz's FAILED_JOB_ORIGINAL_TRIGGER_FIRETIME is when it actually fired
      Object original = context.getMergedJobDataMap()
        .get( org.quartz.Scheduler.FAILED_JOB_ORIGINAL_TRIGGER_SCHEDULED_FIRETIME_IN_MILLISECONDS );
      if ( original != null ) {
        try {
          return Long.parseLong( String.valueOf( original ) );
        } catch ( NumberFormatException e ) {
          // fall through
        }
      }
    }
    return context.getScheduledFireTime() == null ? 0 : context.getScheduledFireTime().getTime();
  }

  /** For a run Quartz runs again: whether its original run had finished, so it mustn't run again. */
  public boolean finished( JobExecutionContext context ) throws SQLException {
    if ( !context.isRecovering() ) {
      return false;
    }
    Run run = find( context.getJobDetail().getKey(), dueTime( context ) );
    // a run put back has handed its work to a later run: running it again would run it twice
    return run != null && ( DONE.equals( run.state ) || FAILED.equals( run.state ) || WAITING.equals( run.state ) );
  }

  @Override
  public void jobToBeExecuted( JobExecutionContext context ) {
    JobKey job = context.getJobDetail().getKey();
    long due = dueTime( context );
    try ( Connection c = open() ) {
      Run before = context.isRecovering() ? find( c, job, due ) : null;
      String cutOffOn = before != null && !instanceId.equals( before.server ) ? before.server : null;
      Object queuedCutOff = context.get( RunQueue.INTERRUPTED_ON );
      if ( queuedCutOff != null ) {
        cutOffOn = String.valueOf( queuedCutOff ); // CWBA-612: the queue ran it again after its server stopped
      }
      if ( context.isRecovering() ) {
        logger.warn( "Running " + job + " (due " + new Date( due ) + ") again: it was cut off"
          + ( cutOffOn == null ? "" : " on " + cutOffOn ) );
      }
      upsert( c, job, due, clock.getAsLong(), null, RUNNING, cutOffOn );
    } catch ( SQLException e ) {
      logger.warn( "Couldn't write the start of " + job + " in the run journal: " + e.getMessage() );
    }
  }

  @Override
  public void jobWasExecuted( JobExecutionContext context, JobExecutionException error ) {
    JobKey job = context.getJobDetail().getKey();
    try ( Connection c = open() ) {
      String state = context.get( PerPersonRuns.DEFERRED ) != null ? WAITING : error == null ? DONE : FAILED;
      String reason = null;
      String code = null;
      if ( FAILED.equals( state ) ) {
        // CWBA-1023: why, as ActionAdapterQuartzJob left it; never the exception's message
        Object said = context.get( LastRunFailures.REASON );
        reason = cut( FailureReasons.clean( said instanceof String ? (String) said : null ), FailureReasons.LONGEST );
        Object coded = context.get( RunFailureCodes.KEY );
        code = reason != null ? RunFailureCodes.ACTION
          : coded instanceof String && !RunFailureCodes.ACTION.equals( coded ) ? RunFailureCodes.known( (String) coded )
          : RunFailureCodes.OTHER;
      }
      try ( PreparedStatement s = c.prepareStatement( "UPDATE " + table() + " SET ENDED = ?, STATE = ?, REASON = ?,"
        + " REASON_CODE = ? WHERE SCHED_NAME = ? AND JOB_NAME = ? AND JOB_GROUP = ? AND DUE_TIME = ?" ) ) {
        s.setLong( 1, clock.getAsLong() );
        s.setString( 2, state );
        s.setString( 3, reason );
        s.setString( 4, code );
        s.setString( 5, schedName );
        s.setString( 6, job.getName() );
        s.setString( 7, job.getGroup() );
        s.setLong( 8, dueTime( context ) );
        s.executeUpdate();
      }
    } catch ( SQLException e ) {
      logger.warn( "Couldn't write the end of " + job + " in the run journal: " + e.getMessage() );
    }
  }

  @Override
  public void jobExecutionVetoed( JobExecutionContext context ) {
    // a skipped run is recorded by NoOverlapListener
  }

  /**
   * Marks runs still RUNNING on servers that stopped checking in (and weren't run again) as INTERRUPTED.
   *
   * @return how many were marked
   */
  public int markInterrupted( long checkinIntervalMs ) throws SQLException {
    long deadBefore = clock.getAsLong() - checkinIntervalMs - 7_500;
    String deadServer = " AND NOT EXISTS (SELECT 1 FROM " + prefix + "SCHEDULER_STATE s WHERE s.SCHED_NAME = "
      + table() + ".SCHED_NAME AND s.INSTANCE_NAME = " + table() + ".INSTANCE_NAME AND s.LAST_CHECKIN_TIME >= ?)";
    String queue = queueTable;
    if ( queue != null ) {
      // CWBA-612: the run queue gives a queued run back itself, and it runs again
      deadServer += " AND NOT EXISTS (SELECT 1 FROM " + queue + " q WHERE q.SCHED_NAME = " + table() + ".SCHED_NAME"
        + " AND q.JOB_NAME = " + table() + ".JOB_NAME AND q.JOB_GROUP = " + table() + ".JOB_GROUP AND q.DUE_TIME = "
        + table() + ".DUE_TIME)";
    }
    List<Run> candidates = new ArrayList<>();
    try ( Connection c = open() ) {
      try ( PreparedStatement s = c.prepareStatement( "SELECT " + COLUMNS + ", JOB_NAME, JOB_GROUP FROM " + table()
        + " WHERE SCHED_NAME = ? AND STATE = '" + RUNNING
        + "' AND STARTED < ?" + deadServer ) ) {
        s.setString( 1, schedName );
        s.setLong( 2, deadBefore );
        s.setLong( 3, deadBefore );
        try ( ResultSet r = s.executeQuery() ) {
          while ( r.next() ) {
            candidates.add( run( new JobKey( r.getString( 9 ), r.getString( 10 ) ), r ) );
          }
        }
      }
      // one row at a time, still RUNNING: when several servers look at once, exactly one moves each run
      List<Run> marked = new ArrayList<>();
      for ( Run run : candidates ) {
        try ( PreparedStatement s = c.prepareStatement( "UPDATE " + table() + " SET STATE = '" + INTERRUPTED + "' WHERE"
          + " SCHED_NAME = ? AND JOB_NAME = ? AND JOB_GROUP = ? AND DUE_TIME = ? AND STATE = '" + RUNNING + "'"
          + deadServer ) ) {
          s.setString( 1, schedName );
          s.setString( 2, run.job.getName() );
          s.setString( 3, run.job.getGroup() );
          s.setLong( 4, run.due.getTime() );
          s.setLong( 5, deadBefore );
          if ( s.executeUpdate() > 0 ) {
            marked.add( new Run( run.job, run.due, run.started, run.ended, INTERRUPTED, run.server, run.interruptedOn ) );
          }
        }
      }
      if ( !marked.isEmpty() ) {
        logger.warn( marked.size() + " scheduled run(s) were interrupted: their server stopped" );
      }
      Consumer<Run> listener = onInterrupted;
      if ( listener != null ) {
        for ( Run run : marked ) {
          try {
            listener.accept( run );
          } catch ( RuntimeException e ) {
            logger.warn( "Couldn't report the interrupted run of " + run.job + ": " + e.getMessage(), e );
          }
        }
      }
      return marked.size();
    }
  }

  /** The run queue's table (CWBA-612): runs it holds are its own to give back, not this journal's to mark. */
  public void setQueueTable( String queueTable ) {
    this.queueTable = queueTable;
  }

  /** Called once, on the one server that marked it, for each run {@link #markInterrupted} marks. */
  public void setOnInterrupted( Consumer<Run> onInterrupted ) {
    this.onInterrupted = onInterrupted;
  }

  /** A schedule's runs, newest due time first. */
  public List<Run> list( JobKey job, int max ) throws SQLException {
    List<Run> out = new ArrayList<>();
    try ( Connection c = connections.get() ) {
      if ( !tableExists( c ) ) {
        return out;
      }
      if ( !columnsChecked ) {
        c.setAutoCommit( true );
        ensureColumns( c ); // a server that hasn't run anything since the upgrade still reads the new columns
      }
      try ( PreparedStatement s = c.prepareStatement( "SELECT " + COLUMNS + " FROM " + table()
        + " WHERE SCHED_NAME = ? AND JOB_NAME = ? AND JOB_GROUP = ? ORDER BY DUE_TIME DESC" ) ) {
        s.setString( 1, schedName );
        s.setString( 2, job.getName() );
        s.setString( 3, job.getGroup() );
        s.setMaxRows( max );
        try ( ResultSet r = s.executeQuery() ) {
          while ( r.next() && out.size() < max ) {
            out.add( run( job, r ) );
          }
        }
      }
    }
    return out;
  }

  Run find( JobKey job, long due ) throws SQLException {
    try ( Connection c = open() ) {
      return find( c, job, due );
    }
  }

  private Run find( Connection c, JobKey job, long due ) throws SQLException {
    try ( PreparedStatement s = c.prepareStatement( "SELECT " + COLUMNS + " FROM " + table()
      + " WHERE SCHED_NAME = ? AND JOB_NAME = ? AND JOB_GROUP = ? AND DUE_TIME = ?" ) ) {
      s.setString( 1, schedName );
      s.setString( 2, job.getName() );
      s.setString( 3, job.getGroup() );
      s.setLong( 4, due );
      try ( ResultSet r = s.executeQuery() ) {
        return r.next() ? run( job, r ) : null;
      }
    }
  }

  private static Run run( JobKey job, ResultSet r ) throws SQLException {
    long ended = r.getLong( 3 );
    boolean noEnd = r.wasNull();
    return new Run( job, new Date( r.getLong( 1 ) ), new Date( r.getLong( 2 ) ), noEnd ? null : new Date( ended ),
      r.getString( 4 ), r.getString( 5 ), r.getString( 6 ), r.getString( 7 ), r.getString( 8 ) );
  }

  /** The columns {@link #run} reads, in its order. */
  private static final String COLUMNS = "DUE_TIME, STARTED, ENDED, STATE, INSTANCE_NAME, INTERRUPTED_ON, REASON, REASON_CODE";

  /** CWBA-1023: deletes a deleted schedule's runs, in the shared store, so from every server's journal. */
  public void forget( JobKey job ) throws SQLException {
    try ( Connection c = open() ) {
      try ( PreparedStatement s = c.prepareStatement( "DELETE FROM " + table()
        + " WHERE SCHED_NAME = ? AND JOB_NAME = ? AND JOB_GROUP = ?" ) ) {
        s.setString( 1, schedName );
        s.setString( 2, job.getName() );
        s.setString( 3, job.getGroup() );
        s.executeUpdate();
      }
    }
  }

  private static String cut( String text, int max ) {
    return text == null || text.length() <= max ? text : text.substring( 0, max - 1 ) + "…";
  }

  private void upsert( Connection c, JobKey job, long due, long started, Long ended, String state, String cutOffOn )
    throws SQLException {
    try ( PreparedStatement s = c.prepareStatement( "UPDATE " + table() + " SET STARTED = ?, ENDED = NULL, STATE = ?,"
      + " INSTANCE_NAME = ?, INTERRUPTED_ON = ?, REASON = NULL, REASON_CODE = NULL WHERE SCHED_NAME = ? AND JOB_NAME = ? AND JOB_GROUP = ? AND DUE_TIME = ?" ) ) {
      s.setLong( 1, started );
      s.setString( 2, state );
      s.setString( 3, instanceId );
      s.setString( 4, cutOffOn );
      s.setString( 5, schedName );
      s.setString( 6, job.getName() );
      s.setString( 7, job.getGroup() );
      s.setLong( 8, due );
      if ( s.executeUpdate() > 0 ) {
        return;
      }
    }
    try ( PreparedStatement s = c.prepareStatement( "INSERT INTO " + table() + " (SCHED_NAME, JOB_NAME, JOB_GROUP,"
      + " DUE_TIME, STARTED, STATE, INSTANCE_NAME, INTERRUPTED_ON) VALUES (?, ?, ?, ?, ?, ?, ?, ?)" ) ) {
      s.setString( 1, schedName );
      s.setString( 2, job.getName() );
      s.setString( 3, job.getGroup() );
      s.setLong( 4, due );
      s.setLong( 5, started );
      s.setString( 6, state );
      s.setString( 7, instanceId );
      s.setString( 8, cutOffOn );
      s.executeUpdate();
    }
    try ( PreparedStatement s = c.prepareStatement( "DELETE FROM " + table()
      + " WHERE SCHED_NAME = ? AND JOB_NAME = ? AND JOB_GROUP = ? AND STARTED < ?" ) ) {
      s.setString( 1, schedName );
      s.setString( 2, job.getName() );
      s.setString( 3, job.getGroup() );
      s.setLong( 4, started - SkippedRuns.KEEP_DAYS * 86_400_000L );
      s.executeUpdate();
    }
  }

  /** A connection with auto-commit, so each write is its own transaction; the table is made when missing. */
  private Connection open() throws SQLException {
    Connection c = connections.get();
    try {
      c.setAutoCommit( true );
      if ( !tableChecked ) {
        ensureTable( c );
        tableChecked = true;
      }
      if ( !columnsChecked ) {
        ensureColumns( c );
      }
      return c;
    } catch ( SQLException e ) {
      c.close();
      throw e;
    }
  }

  String table() {
    return prefix + "HELIX_RUNS";
  }

  /** CWBA-1023: the reason columns, on a table an older version made. */
  private void ensureColumns( Connection c ) throws SQLException {
    TableColumns.ensure( c, table(), "REASON", "VARCHAR(" + FailureReasons.LONGEST + ")" );
    TableColumns.ensure( c, table(), "REASON_CODE", "VARCHAR(" + RunFailureCodes.LONGEST + ")" );
    columnsChecked = true;
  }

  private void ensureTable( Connection c ) throws SQLException {
    if ( tableExists( c ) ) {
      return;
    }
    try ( Statement s = c.createStatement() ) {
      s.execute( "CREATE TABLE " + table() + " (SCHED_NAME VARCHAR(120) NOT NULL, JOB_NAME VARCHAR(200) NOT NULL,"
        + " JOB_GROUP VARCHAR(200) NOT NULL, DUE_TIME NUMERIC(19, 0) NOT NULL, STARTED NUMERIC(19, 0) NOT NULL,"
        + " ENDED NUMERIC(19, 0), STATE VARCHAR(16) NOT NULL, INSTANCE_NAME VARCHAR(200) NOT NULL,"
        + " INTERRUPTED_ON VARCHAR(200), REASON VARCHAR(" + FailureReasons.LONGEST + "), REASON_CODE VARCHAR("
        + RunFailureCodes.LONGEST + "), PRIMARY KEY (SCHED_NAME, JOB_NAME, JOB_GROUP, DUE_TIME))" );
    } catch ( SQLException e ) {
      if ( !tableExists( c ) ) {
        throw e;
      }
    }
  }

  private boolean tableExists( Connection c ) throws SQLException {
    DatabaseMetaData md = c.getMetaData();
    for ( String name : new String[] { table(), table().toUpperCase( Locale.ROOT ), table().toLowerCase( Locale.ROOT ) } ) {
      try ( ResultSet r = md.getTables( null, null, name, null ) ) {
        if ( r.next() ) {
          return true;
        }
      }
    }
    return false;
  }
}
