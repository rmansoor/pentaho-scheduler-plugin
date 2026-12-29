/* Copyright (c) 2026 CrossWalk Data. All rights reserved. */
package org.pentaho.platform.scheduler2.quartz;

import org.apache.commons.logging.Log;
import org.apache.commons.logging.LogFactory;
import org.pentaho.platform.util.ActionUtil;
import org.quartz.JobExecutionContext;
import org.quartz.JobExecutionException;
import org.quartz.JobKey;
import org.quartz.JobListener;
import org.quartz.Trigger;

import java.sql.Connection;
import java.sql.DatabaseMetaData;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.function.LongSupplier;

/**
 * The last run of each schedule that failed, and why (CWBA-504), in the schedule store: {@code <prefix>HELIX_LAST_FAILURE},
 * made when missing. One row per schedule; the next run that works takes it away, and so does deleting the schedule.
 * It is in the store, so it survives a restart and every server sharing the store sees it.
 *
 * <p>A one-time schedule is gone from Quartz once it has run. Its row stays, marked {@code ONCE}, so its owner can still
 * see that it failed, until they dismiss it or {@link #KEEP_DAYS} have passed.</p>
 *
 * <p>The reason is only ever a sentence for people that the action itself gave ({@link FailureReasons}); never an
 * exception's message or a stack trace. Who may read it is decided by the REST resource.</p>
 */
public class LastRunFailures implements JobListener {

  public static final String NAME = "helix-last-run-failures";
  /** Where {@link ActionAdapterQuartzJob} leaves the action's reason for this listener, in the run's context. */
  public static final String REASON = "helix.failureReason";
  /** One-time schedules' rows are kept this long. */
  static final int KEEP_DAYS = 30;
  static final int LONGEST_REASON = 1000;
  static final int LONGEST_NAME = 200;
  static final int LONGEST_PATH = 1000;

  private static final Log logger = LogFactory.getLog( LastRunFailures.class );

  /** A schedule's failed last run. */
  public static final class Failure {
    public final JobKey job;
    public final long at;
    /** In plain words, or {@code null} when the action gave none. */
    public final String reason;
    /** CWBA-1023: {@link RunFailureCodes}; OTHER for a row from before it. */
    public final String code;
    /** The schedule won't run again (a one-time schedule, now gone). */
    public final boolean once;
    public final String jobName;
    public final String inputFile;

    Failure( JobKey job, long at, String reason, boolean once, String jobName, String inputFile ) {
      this( job, at, reason, null, once, jobName, inputFile );
    }

    Failure( JobKey job, long at, String reason, String code, boolean once, String jobName, String inputFile ) {
      this.job = job;
      this.at = at;
      this.reason = reason;
      this.code = reason != null ? RunFailureCodes.ACTION : RunFailureCodes.known( code );
      this.once = once;
      this.jobName = jobName;
      this.inputFile = inputFile;
    }
  }

  private final SkippedRuns.Connections connections;
  private final String prefix;
  private final String schedName;
  private final LongSupplier clock;
  private volatile boolean tableChecked;
  private volatile boolean columnsChecked;

  /**
   * CWBA-1013: on a retry of a failed run ({@link PerPersonRuns#RETRY_OF} set), whether the schedule it retries won't run
   * again ("true"), so a failed retry is listed with the failed one-time schedules. Absent: it will run again.
   */
  static final String RETRY_ONCE = "helix.retryOnce";

  public LastRunFailures( SkippedRuns.Connections connections, String prefix, String schedName, LongSupplier clock ) {
    this.connections = connections;
    this.prefix = prefix;
    this.schedName = schedName;
    this.clock = clock;
  }

  @Override
  public String getName() {
    return NAME;
  }

  @Override
  public void jobToBeExecuted( JobExecutionContext context ) {
    // only the end of a run matters
  }

  @Override
  public void jobExecutionVetoed( JobExecutionContext context ) {
    // a run that didn't start neither failed nor worked
  }

  @Override
  public void jobWasExecuted( JobExecutionContext context, JobExecutionException error ) {
    if ( context.get( PerPersonRuns.DEFERRED ) != null ) {
      return; // CWBA-482: put back for later, neither failed nor worked
    }
    // CWBA-713: a run put back from a schedule that runs again is that schedule's run
    JobKey original = originalOf( context );
    JobKey job = original != null ? original : context.getJobDetail().getKey();
    try {
      if ( error == null ) {
        forget( job );
      } else {
        Object reason = context.get( REASON );
        failed( job, context.getFireTime() == null ? clock.getAsLong() : context.getFireTime().getTime(),
          reason instanceof String ? (String) reason : null,
          context.get( RunFailureCodes.KEY ) instanceof String ? (String) context.get( RunFailureCodes.KEY ) : null,
          original == null ? wontRunAgain( context ) : retriesOnce( context ),
          nameOf( job ), inputFileOf( context ) );
      }
    } catch ( SQLException | RuntimeException e ) {
      // never the run's failure: only that the note couldn't be kept
      logger.warn( "Couldn't keep the result of the last run of " + job + ": " + e.getMessage() );
    }
  }

  /** The schedule a put-back run came from, when that schedule runs again (CWBA-482's {@link PerPersonRuns}). */
  static JobKey originalOf( JobExecutionContext context ) {
    try {
      Object of = context.getMergedJobDataMap() == null ? null
        : context.getMergedJobDataMap().get( PerPersonRuns.RETRY_OF );
      if ( of == null || String.valueOf( of ).isEmpty() ) {
        return null;
      }
      String id = String.valueOf( of );
      return new JobKey( id, QuartzJobKey.parse( id ).getUserName() );
    } catch ( Exception e ) {
      return null;
    }
  }

  private static boolean retriesOnce( JobExecutionContext context ) {
    Object once = context.getMergedJobDataMap() == null ? null : context.getMergedJobDataMap().get( RETRY_ONCE );
    return once != null && Boolean.parseBoolean( String.valueOf( once ) );
  }

  /**
   * Whether the run's schedule won't run again. A run started with Run now fires a manual trigger that never runs again,
   * while the schedule's own trigger still does (CWBA-1013), so every trigger of the job counts.
   */
  static boolean wontRunAgain( JobExecutionContext context ) {
    Trigger fired = context.getTrigger();
    if ( fired != null && fired.getNextFireTime() != null ) {
      return false;
    }
    try {
      if ( context.getScheduler() != null && context.getJobDetail() != null ) {
        for ( Trigger t : context.getScheduler().getTriggersOfJob( context.getJobDetail().getKey() ) ) {
          if ( t.getNextFireTime() != null && ( fired == null || !t.getKey().equals( fired.getKey() ) ) ) {
            return false;
          }
        }
      }
    } catch ( Exception e ) {
      // the store can't be read: judge by the trigger that fired
    }
    return fired != null;
  }

  private static String nameOf( JobKey job ) {
    try {
      return QuartzJobKey.parse( job.getName() ).getJobName();
    } catch ( Exception e ) {
      return job.getName();
    }
  }

  private static String inputFileOf( JobExecutionContext context ) {
    Object path = context.getMergedJobDataMap().get( ActionUtil.QUARTZ_STREAMPROVIDER_INPUT_FILE );
    return path == null ? null : String.valueOf( path );
  }

  void failed( JobKey job, long at, String reason, boolean once, String jobName, String inputFile ) throws SQLException {
    failed( job, at, reason, null, once, jobName, inputFile );
  }

  void failed( JobKey job, long at, String reason, String code, boolean once, String jobName, String inputFile )
    throws SQLException {
    try ( Connection c = open() ) {
      String cleaned = cut( FailureReasons.clean( reason ), LONGEST_REASON );
      // CWBA-1023: the action's sentence, else what the server could tell
      String coded = cleaned != null ? RunFailureCodes.ACTION
        : code == null || RunFailureCodes.ACTION.equals( code ) ? RunFailureCodes.OTHER : RunFailureCodes.known( code );
      try ( PreparedStatement s = c.prepareStatement( "UPDATE " + table() + " SET FAILED_AT = ?, REASON = ?, ONCE = ?,"
        + " JOB_TITLE = ?, INPUT_FILE = ?, REASON_CODE = ? WHERE SCHED_NAME = ? AND JOB_NAME = ? AND JOB_GROUP = ?" ) ) {
        s.setLong( 1, at );
        s.setString( 2, cleaned );
        s.setInt( 3, once ? 1 : 0 );
        s.setString( 4, cut( jobName, LONGEST_NAME ) );
        s.setString( 5, cut( inputFile, LONGEST_PATH ) );
        s.setString( 6, coded );
        s.setString( 7, schedName );
        s.setString( 8, job.getName() );
        s.setString( 9, job.getGroup() );
        if ( s.executeUpdate() == 0 ) {
          try ( PreparedStatement i = c.prepareStatement( "INSERT INTO " + table() + " (SCHED_NAME, JOB_NAME, JOB_GROUP,"
            + " FAILED_AT, REASON, ONCE, JOB_TITLE, INPUT_FILE, REASON_CODE) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?)" ) ) {
            i.setString( 1, schedName );
            i.setString( 2, job.getName() );
            i.setString( 3, job.getGroup() );
            i.setLong( 4, at );
            i.setString( 5, cleaned );
            i.setInt( 6, once ? 1 : 0 );
            i.setString( 7, cut( jobName, LONGEST_NAME ) );
            i.setString( 8, cut( inputFile, LONGEST_PATH ) );
            i.setString( 9, coded );
            i.executeUpdate();
          }
        }
      }
      try ( PreparedStatement s = c.prepareStatement( "DELETE FROM " + table()
        + " WHERE SCHED_NAME = ? AND ONCE = 1 AND FAILED_AT < ?" ) ) {
        s.setString( 1, schedName );
        s.setLong( 2, clock.getAsLong() - KEEP_DAYS * 86_400_000L );
        s.executeUpdate();
      }
    }
  }

  /** Takes a schedule's row away: its last run worked, it was deleted, or its owner dismissed it. */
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

  /** Every schedule's failed last run, from one query. */
  public Map<JobKey, Failure> all() throws SQLException {
    Map<JobKey, Failure> out = new HashMap<>();
    for ( Failure f : read( "" ) ) {
      out.put( f.job, f );
    }
    return out;
  }

  /** The failed runs of schedules that won't run again, newest first. */
  public List<Failure> once() throws SQLException {
    return read( " AND ONCE = 1 ORDER BY FAILED_AT DESC" );
  }

  private List<Failure> read( String where ) throws SQLException {
    List<Failure> out = new ArrayList<>();
    try ( Connection c = connections.get() ) {
      if ( !tableExists( c ) ) {
        return out;
      }
      if ( !columnsChecked ) {
        c.setAutoCommit( true );
        ensureColumns( c );
      }
      try ( PreparedStatement s = c.prepareStatement( "SELECT JOB_NAME, JOB_GROUP, FAILED_AT, REASON, ONCE, JOB_TITLE,"
        + " INPUT_FILE, REASON_CODE FROM " + table() + " WHERE SCHED_NAME = ?" + where ) ) {
        s.setString( 1, schedName );
        try ( ResultSet r = s.executeQuery() ) {
          while ( r.next() ) {
            out.add( new Failure( new JobKey( r.getString( 1 ), r.getString( 2 ) ), r.getLong( 3 ), r.getString( 4 ),
              r.getString( 8 ), r.getInt( 5 ) == 1, r.getString( 6 ), r.getString( 7 ) ) );
          }
        }
      }
    }
    return out;
  }

  private static String cut( String text, int max ) {
    return text == null || text.length() <= max ? text : text.substring( 0, max - 1 ) + "…";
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
    return prefix + "HELIX_LAST_FAILURE";
  }

  /** CWBA-1023: the code column, on a table an older version made. */
  private void ensureColumns( Connection c ) throws SQLException {
    TableColumns.ensure( c, table(), "REASON_CODE", "VARCHAR(" + RunFailureCodes.LONGEST + ")" );
    columnsChecked = true;
  }

  private void ensureTable( Connection c ) throws SQLException {
    if ( tableExists( c ) ) {
      return;
    }
    try ( Statement s = c.createStatement() ) {
      s.execute( "CREATE TABLE " + table() + " (SCHED_NAME VARCHAR(120) NOT NULL, JOB_NAME VARCHAR(200) NOT NULL,"
        + " JOB_GROUP VARCHAR(200) NOT NULL, FAILED_AT NUMERIC(19, 0) NOT NULL, REASON VARCHAR(" + LONGEST_REASON + "),"
        + " ONCE SMALLINT NOT NULL, JOB_TITLE VARCHAR(" + LONGEST_NAME + "), INPUT_FILE VARCHAR(" + LONGEST_PATH + "),"
        + " REASON_CODE VARCHAR(" + RunFailureCodes.LONGEST + "), PRIMARY KEY (SCHED_NAME, JOB_NAME, JOB_GROUP))" );
    } catch ( SQLException e ) {
      // another server may have made it at the same moment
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
