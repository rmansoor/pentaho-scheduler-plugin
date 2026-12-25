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

import java.sql.Connection;
import java.sql.DatabaseMetaData;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.Locale;
import java.util.function.LongSupplier;

/**
 * Pause and resume for every server sharing a schedule store (CWBA-604).
 *
 * <p>The flag is a row in {@code <prefix>HELIX_CLUSTER_STATE} (made when missing), so it outlives restarts. Each
 * server reads it at start-up and every few seconds, and stops or resumes picking up runs through its
 * {@link PickupGate}; the server where an administrator pressed Pause or Resume applies it at once. Quartz's
 * {@code pauseAll}/{@code resumeAll} are not used: resuming would also resume schedules paused one by one.</p>
 *
 * <p>Due times that come while paused are handled by Quartz's misfire rules (at most one catch-up run per schedule
 * after Resume) and recorded by {@link NoOverlapListener} as {@link SkippedRuns#PAUSED}: the pause's start and end are
 * kept for that.</p>
 */
public class ClusterPause {

  public static final String REASON = "paused for all servers";

  /** The shared flag as last read. */
  public static final class State {
    public final boolean paused;
    /** When the last pause began; 0 if never. */
    public final long pausedSince;
    /** When the last pause ended; 0 if never, or still paused. */
    public final long resumedAt;
    public final String changedBy;

    State( boolean paused, long pausedSince, long resumedAt, String changedBy ) {
      this.paused = paused;
      this.pausedSince = pausedSince;
      this.resumedAt = resumedAt;
      this.changedBy = changedBy;
    }

    /** Whether a due time came while the scheduler was paused for all servers. */
    public boolean wasPausedAt( long due ) {
      if ( pausedSince == 0 || due < pausedSince ) {
        return false;
      }
      return paused || due < resumedAt;
    }
  }

  static final State NEVER = new State( false, 0, 0, null );

  private static final Log logger = LogFactory.getLog( ClusterPause.class );

  private final SkippedRuns.Connections connections;
  private final String prefix;
  private final String schedName;
  private final LongSupplier clock;
  private volatile State last = NEVER;
  private volatile ClockCheck.Runs runs;
  private volatile boolean holding;

  public ClusterPause( SkippedRuns.Connections connections, String prefix, String schedName, LongSupplier clock ) {
    this.connections = connections;
    this.prefix = prefix;
    this.schedName = schedName;
    this.clock = clock;
  }

  /** The view of this server's {@link PickupGate} that the flag holds. */
  public void attach( ClockCheck.Runs runs ) {
    this.runs = runs;
  }

  public State state() {
    return last;
  }

  public boolean isPaused() {
    return last.paused;
  }

  /** Pauses or resumes every server; the caller has checked that the user may administer. Applied here at once. */
  public synchronized State setPaused( boolean paused, String by ) throws SQLException {
    long now = clock.getAsLong();
    try ( Connection c = connections.get() ) {
      boolean auto = c.getAutoCommit();
      c.setAutoCommit( true );
      try {
        ensureTable( c );
        State before = read( c );
        if ( before.paused != paused ) {
          long since = paused ? now : before.pausedSince;
          long resumed = paused ? 0 : now;
          write( c, paused, since, resumed, by );
          logger.warn( ( paused ? "Scheduled runs are paused for all servers sharing this schedule store, by "
            : "Scheduled runs are resumed for all servers sharing this schedule store, by " ) + by );
        }
      } finally {
        c.setAutoCommit( auto );
      }
    }
    return check();
  }

  /** Reads the flag and stops or resumes picking up runs to match. Safe to call from a timer. */
  public synchronized State check() {
    State now;
    try ( Connection c = connections.get() ) {
      now = tableExists( c ) ? read( c ) : NEVER;
    } catch ( SQLException e ) {
      logger.warn( "Couldn't read whether scheduled runs are paused for all servers: " + e.getMessage() );
      return last; // keep the last decision
    }
    last = now;
    ClockCheck.Runs r = runs;
    if ( r == null ) {
      return now;
    }
    try {
      if ( now.paused && !holding ) {
        holding = true;
        if ( r.isPickingUp() ) {
          r.stopPickingUp();
        }
        logger.info( "Not picking up scheduled runs: paused for all servers by " + now.changedBy );
      } else if ( !now.paused && holding ) {
        holding = false;
        r.resumePickingUp();
        logger.info( "Picking up scheduled runs again: resumed for all servers by " + now.changedBy );
      }
    } catch ( Exception e ) {
      logger.error( "Couldn't change whether this server picks up scheduled runs: " + e.getMessage(), e );
    }
    return now;
  }

  String table() {
    return prefix + "HELIX_CLUSTER_STATE";
  }

  private State read( Connection c ) throws SQLException {
    try ( PreparedStatement s = c.prepareStatement( "SELECT PAUSED, PAUSED_SINCE, RESUMED_AT, CHANGED_BY FROM " + table()
      + " WHERE SCHED_NAME = ?" ) ) {
      s.setString( 1, schedName );
      try ( ResultSet r = s.executeQuery() ) {
        return r.next() ? new State( r.getInt( 1 ) == 1, r.getLong( 2 ), r.getLong( 3 ), r.getString( 4 ) ) : NEVER;
      }
    }
  }

  private void write( Connection c, boolean paused, long since, long resumed, String by ) throws SQLException {
    try ( PreparedStatement s = c.prepareStatement( "UPDATE " + table()
      + " SET PAUSED = ?, PAUSED_SINCE = ?, RESUMED_AT = ?, CHANGED_BY = ? WHERE SCHED_NAME = ?" ) ) {
      s.setInt( 1, paused ? 1 : 0 );
      s.setLong( 2, since );
      s.setLong( 3, resumed );
      s.setString( 4, by );
      s.setString( 5, schedName );
      if ( s.executeUpdate() > 0 ) {
        return;
      }
    }
    try ( PreparedStatement s = c.prepareStatement( "INSERT INTO " + table()
      + " (SCHED_NAME, PAUSED, PAUSED_SINCE, RESUMED_AT, CHANGED_BY) VALUES (?, ?, ?, ?, ?)" ) ) {
      s.setString( 1, schedName );
      s.setInt( 2, paused ? 1 : 0 );
      s.setLong( 3, since );
      s.setLong( 4, resumed );
      s.setString( 5, by );
      s.executeUpdate();
    }
  }

  void ensureTable( Connection c ) throws SQLException {
    if ( tableExists( c ) ) {
      return;
    }
    try ( Statement s = c.createStatement() ) {
      s.execute( "CREATE TABLE " + table() + " (SCHED_NAME VARCHAR(120) NOT NULL, PAUSED NUMERIC(1, 0) NOT NULL,"
        + " PAUSED_SINCE NUMERIC(19, 0) NOT NULL, RESUMED_AT NUMERIC(19, 0) NOT NULL, CHANGED_BY VARCHAR(200),"
        + " PRIMARY KEY (SCHED_NAME))" );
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
