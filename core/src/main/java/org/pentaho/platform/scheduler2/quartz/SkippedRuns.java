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

import org.quartz.JobKey;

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

/**
 * Due times of a schedule that didn't run, kept in the shared schedule store (CWBA-691) so that any server can show
 * them: {@code <prefix>HELIX_SKIPPED_RUNS}, made when missing, kept for {@link #KEEP_DAYS} days.
 */
public class SkippedRuns {

  /** The previous run of the schedule was still going (on any server). */
  public static final String STILL_RUNNING = "previous run still running";
  /** No server ran it in time: all were down or paused, or too busy (a Quartz misfire). */
  public static final String MISSED = "missed: no server ran it in time";
  /** The scheduler was paused for all servers (CWBA-604). */
  public static final String PAUSED = "paused for all servers";
  static final int KEEP_DAYS = 30;

  /** One due time that didn't run. */
  public static final class Skipped {
    public final JobKey job;
    public final Date due;
    public final Date recorded;
    public final String reason;
    public final String server;

    Skipped( JobKey job, Date due, Date recorded, String reason, String server ) {
      this.job = job;
      this.due = due;
      this.recorded = recorded;
      this.reason = reason;
      this.server = server;
    }

    @Override
    public String toString() {
      return job + " due " + due + ": " + reason + " (" + server + ")";
    }
  }

  /** Gives a connection to the schedule store. */
  public interface Connections {
    Connection get() throws SQLException;
  }

  private final Connections connections;
  private final String prefix;
  private final String schedName;
  private volatile boolean tableChecked;

  public SkippedRuns( Connections connections, String prefix, String schedName ) {
    this.connections = connections;
    this.prefix = prefix;
    this.schedName = schedName;
  }

  String table() {
    return prefix + "HELIX_SKIPPED_RUNS";
  }

  /** Records due times that didn't run; one already recorded (by another server) is kept as it is. */
  public void record( JobKey job, List<Date> due, String reason, String server, long now ) throws SQLException {
    try ( Connection c = connections.get() ) {
      boolean auto = c.getAutoCommit();
      c.setAutoCommit( true );
      try {
        ensureTable( c );
        for ( Date d : due ) {
          if ( exists( c, job, d ) ) {
            continue;
          }
          try ( PreparedStatement s = c.prepareStatement( "INSERT INTO " + table() + " (SCHED_NAME, JOB_NAME, JOB_GROUP,"
            + " DUE_TIME, RECORDED_TIME, REASON, INSTANCE_NAME) VALUES (?, ?, ?, ?, ?, ?, ?)" ) ) {
            s.setString( 1, schedName );
            s.setString( 2, job.getName() );
            s.setString( 3, job.getGroup() );
            s.setLong( 4, d.getTime() );
            s.setLong( 5, now );
            s.setString( 6, reason );
            s.setString( 7, server );
            s.executeUpdate();
          } catch ( SQLException e ) {
            if ( !exists( c, job, d ) ) {
              throw e;
            }
          }
        }
        try ( PreparedStatement s = c.prepareStatement( "DELETE FROM " + table()
          + " WHERE SCHED_NAME = ? AND JOB_NAME = ? AND JOB_GROUP = ? AND RECORDED_TIME < ?" ) ) {
          s.setString( 1, schedName );
          s.setString( 2, job.getName() );
          s.setString( 3, job.getGroup() );
          s.setLong( 4, now - KEEP_DAYS * 86_400_000L );
          s.executeUpdate();
        }
      } finally {
        c.setAutoCommit( auto );
      }
    }
  }

  /** The schedule's skipped due times, newest first. */
  public List<Skipped> list( JobKey job, int max ) throws SQLException {
    List<Skipped> out = new ArrayList<>();
    try ( Connection c = connections.get() ) {
      if ( !tableExists( c ) ) {
        return out;
      }
      try ( PreparedStatement s = c.prepareStatement( "SELECT DUE_TIME, RECORDED_TIME, REASON, INSTANCE_NAME FROM "
        + table() + " WHERE SCHED_NAME = ? AND JOB_NAME = ? AND JOB_GROUP = ? ORDER BY DUE_TIME DESC" ) ) {
        s.setString( 1, schedName );
        s.setString( 2, job.getName() );
        s.setString( 3, job.getGroup() );
        s.setMaxRows( max );
        try ( ResultSet r = s.executeQuery() ) {
          while ( r.next() && out.size() < max ) {
            out.add( new Skipped( job, new Date( r.getLong( 1 ) ), new Date( r.getLong( 2 ) ), r.getString( 3 ),
              r.getString( 4 ) ) );
          }
        }
      }
    }
    return out;
  }

  /** Each schedule's latest skipped due time, in one query; empty when nothing was recorded yet. */
  public java.util.Map<JobKey, Skipped> latestPerJob() throws SQLException {
    java.util.Map<JobKey, Skipped> out = new java.util.HashMap<>();
    try ( Connection c = connections.get() ) {
      if ( !tableExists( c ) ) {
        return out;
      }
      try ( PreparedStatement s = c.prepareStatement( "SELECT s.JOB_NAME, s.JOB_GROUP, s.DUE_TIME, s.RECORDED_TIME,"
        + " s.REASON, s.INSTANCE_NAME FROM " + table() + " s JOIN (SELECT JOB_NAME, JOB_GROUP, MAX(DUE_TIME) M FROM "
        + table() + " WHERE SCHED_NAME = ? GROUP BY JOB_NAME, JOB_GROUP) m ON s.JOB_NAME = m.JOB_NAME AND s.JOB_GROUP ="
        + " m.JOB_GROUP AND s.DUE_TIME = m.M WHERE s.SCHED_NAME = ?" ) ) {
        s.setString( 1, schedName );
        s.setString( 2, schedName );
        try ( ResultSet r = s.executeQuery() ) {
          while ( r.next() ) {
            JobKey job = new JobKey( r.getString( 1 ), r.getString( 2 ) );
            out.put( job, new Skipped( job, new Date( r.getLong( 3 ) ), new Date( r.getLong( 4 ) ), r.getString( 5 ),
              r.getString( 6 ) ) );
          }
        }
      }
    }
    return out;
  }

  private boolean exists( Connection c, JobKey job, Date due ) throws SQLException {
    try ( PreparedStatement s = c.prepareStatement( "SELECT 1 FROM " + table()
      + " WHERE SCHED_NAME = ? AND JOB_NAME = ? AND JOB_GROUP = ? AND DUE_TIME = ?" ) ) {
      s.setString( 1, schedName );
      s.setString( 2, job.getName() );
      s.setString( 3, job.getGroup() );
      s.setLong( 4, due.getTime() );
      try ( ResultSet r = s.executeQuery() ) {
        return r.next();
      }
    }
  }

  void ensureTable( Connection c ) throws SQLException {
    if ( tableChecked || tableExists( c ) ) {
      tableChecked = true;
      return;
    }
    try ( Statement s = c.createStatement() ) {
      s.execute( "CREATE TABLE " + table() + " (SCHED_NAME VARCHAR(120) NOT NULL, JOB_NAME VARCHAR(200) NOT NULL,"
        + " JOB_GROUP VARCHAR(200) NOT NULL, DUE_TIME NUMERIC(19, 0) NOT NULL, RECORDED_TIME NUMERIC(19, 0) NOT NULL,"
        + " REASON VARCHAR(100) NOT NULL, INSTANCE_NAME VARCHAR(200) NOT NULL,"
        + " PRIMARY KEY (SCHED_NAME, JOB_NAME, JOB_GROUP, DUE_TIME))" );
    } catch ( SQLException e ) {
      if ( !tableExists( c ) ) { // another server made it in between
        throw e;
      }
    }
    tableChecked = true;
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
