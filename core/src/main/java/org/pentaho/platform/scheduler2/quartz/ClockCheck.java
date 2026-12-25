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

import javax.sql.DataSource;
import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.Locale;
import java.util.Properties;
import java.util.function.LongSupplier;

/**
 * Compares this server's clock with the shared schedule store's database clock (CWBA-690).
 *
 * <p>Servers sharing one schedule store judge each other by the times they write. In spike CWBA-600 a server whose
 * clock was 20 s ahead declared both healthy servers dead 10 times in 2 minutes; with re-runs on, that gave 56 extra
 * runs. +3 s did no harm. So: over {@link #WARN_MS} the difference is logged; over the check-in interval this server
 * stops picking up runs (it still serves the API and the pages) until its clock is back within {@link #WARN_MS}.</p>
 *
 * <p>Only with {@code org.quartz.jobStore.isClustered = true}. A database whose kind isn't known here is not compared,
 * and neither is a difference so large that it can only be a time-zone mistake in reading the database's time.</p>
 */
public class ClockCheck {

  public enum State {
    /** Within {@link #WARN_MS}. */
    OK,
    /** Over {@link #WARN_MS}; runs are still picked up. */
    WARN,
    /** Over the check-in interval; this server doesn't pick up runs. */
    STOPPED,
    /** Not compared: unknown database, or the time couldn't be read. */
    UNKNOWN
  }

  /** Setting in quartz.properties: the difference (ms) that is logged. */
  static final String WARN_SETTING = "helix.scheduler.clockWarnMs";
  static final long WARN_MS = 5_000;
  /** A difference this large is read as a time-zone mistake, not a clock that is off. */
  static final long IMPLAUSIBLE_MS = 10 * 60_000;

  /** What this server does when its clock is too far off and when it's back. */
  public interface Runs {
    boolean isPickingUp() throws Exception;

    void stopPickingUp() throws Exception;

    void resumePickingUp() throws Exception;
  }

  private static final Log logger = LogFactory.getLog( ClockCheck.class );

  private final DataSource ds;
  private final long warnMs;
  private final long stopMs;
  private final LongSupplier clock;
  private volatile State state = State.UNKNOWN;
  private volatile Long lastDifferenceMs;
  private volatile boolean stoppedByClock;

  public ClockCheck( DataSource ds, long warnMs, long stopMs, LongSupplier clock ) {
    this.ds = ds;
    this.warnMs = warnMs;
    this.stopMs = Math.max( stopMs, warnMs );
    this.clock = clock;
  }

  /** For a shared store, from quartz.properties; {@code null} when the store isn't shared. */
  public static ClockCheck forStore( DataSource ds, Properties p ) {
    if ( !SharedStoreChecks.isClustered( p ) ) {
      return null;
    }
    long warn = Long.parseLong( p.getProperty( WARN_SETTING, String.valueOf( WARN_MS ) ).trim() );
    long stop = Long.parseLong( p.getProperty( SharedStoreChecks.CHECKIN_INTERVAL, "7500" ).trim() );
    return new ClockCheck( ds, warn, stop, System::currentTimeMillis );
  }

  public State state() {
    return state;
  }

  /** The last measured difference (database minus this server, ms), or {@code null}. */
  public long warnMs() {
    return warnMs;
  }

  public long stopMs() {
    return stopMs;
  }

  public Long lastDifferenceMs() {
    return lastDifferenceMs;
  }

  /** The SQL that gives the database's time in milliseconds since 1970 (UTC), or {@code null} for an unknown kind. */
  static String epochQuery( String product ) {
    String p = product == null ? "" : product.toLowerCase( Locale.ROOT );
    if ( p.contains( "postgres" ) ) {
      return "SELECT CAST(EXTRACT(EPOCH FROM CLOCK_TIMESTAMP()) * 1000 AS BIGINT)";
    }
    if ( p.contains( "mysql" ) || p.contains( "mariadb" ) ) {
      return "SELECT CAST(UNIX_TIMESTAMP(NOW(3)) * 1000 AS SIGNED)";
    }
    if ( p.contains( "oracle" ) ) {
      return "SELECT ROUND((CAST(SYS_EXTRACT_UTC(SYSTIMESTAMP) AS DATE) - DATE '1970-01-01') * 86400000) FROM DUAL";
    }
    if ( p.contains( "microsoft" ) || p.contains( "sql server" ) ) {
      return "SELECT DATEDIFF_BIG(MILLISECOND, '1970-01-01', SYSUTCDATETIME())";
    }
    if ( p.equals( "h2" ) ) {
      return "SELECT CAST(EXTRACT(EPOCH FROM CURRENT_TIMESTAMP) * 1000 AS BIGINT)";
    }
    return null;
  }

  /**
   * Measures the difference between the database's clock and this server's (database minus server, ms), corrected
   * for half the round trip; {@code null} when it can't be measured.
   */
  Long measure() {
    try ( Connection c = ds.getConnection() ) {
      String sql = epochQuery( c.getMetaData().getDatabaseProductName() );
      if ( sql == null ) {
        return null;
      }
      try ( Statement s = c.createStatement() ) {
        long before = clock.getAsLong();
        try ( ResultSet r = s.executeQuery( sql ) ) {
          long after = clock.getAsLong();
          if ( !r.next() ) {
            return null;
          }
          long db = r.getLong( 1 );
          return db - ( before + after ) / 2;
        }
      }
    } catch ( SQLException e ) {
      logger.warn( "Couldn't read the schedule store's clock: " + e.getMessage() );
      return null;
    }
  }

  State judge( Long difference ) {
    if ( difference == null || Math.abs( difference ) >= IMPLAUSIBLE_MS ) {
      return State.UNKNOWN;
    }
    long off = Math.abs( difference );
    if ( off > stopMs ) {
      return State.STOPPED;
    }
    // once stopped, picking up resumes only when the clock is back within the warning limit
    if ( state == State.STOPPED && off > warnMs ) {
      return State.STOPPED;
    }
    return off > warnMs ? State.WARN : State.OK;
  }

  /** Measures, logs a change, and stops or resumes picking up runs. Safe to call from a timer. */
  public State check( Runs runs ) {
    Long difference = measure();
    lastDifferenceMs = difference;
    State before = state;
    State now = judge( difference );
    state = now;
    // check-ins are written and judged on the database's clock; an implausible or missing reading changes nothing
    if ( now != State.UNKNOWN ) {
      SharedClockJobStore.setOffsetMs( difference );
    }
    if ( now != before ) {
      log( now, difference );
    }
    try {
      if ( now == State.STOPPED && runs.isPickingUp() ) {
        runs.stopPickingUp();
        stoppedByClock = true;
      } else if ( now != State.STOPPED && stoppedByClock ) {
        stoppedByClock = false;
        runs.resumePickingUp();
        logger.warn( "This server's clock is back within " + warnMs + " ms of the schedule store's: it picks up"
          + " scheduled runs again" );
      }
    } catch ( Exception e ) {
      logger.error( "Couldn't change whether this server picks up scheduled runs: " + e.getMessage(), e );
    }
    return now;
  }

  /** Called when this server didn't start picking up runs because of its clock: the next good check starts it. */
  public void holdUntilInTime() {
    stoppedByClock = true;
  }

  /** Whether this server stopped picking up runs because of its clock (and will resume by itself). */
  public boolean isStoppedByClock() {
    return stoppedByClock;
  }

  private void log( State now, Long difference ) {
    String diff = difference == null ? "?" : ( difference > 0 ? "behind by " : "ahead by " ) + Math.abs( difference )
      + " ms";
    switch ( now ) {
      case WARN:
        logger.warn( "This server's clock is " + diff + " compared with the schedule store's database. Servers sharing"
          + " one schedule store need synchronised clocks (NTP); over " + stopMs + " ms it stops picking up runs." );
        break;
      case STOPPED:
        logger.error( "This server's clock is " + diff + " compared with the schedule store's database, more than "
          + stopMs + " ms: it stops picking up scheduled runs until its clock is synchronised (NTP). Other servers"
          + " sharing the store keep running them." );
        break;
      case UNKNOWN:
        logger.info( difference == null ? "The schedule store's clock can't be compared with this server's"
          : "The schedule store's time differs from this server's by " + Math.abs( difference ) + " ms, which looks"
          + " like a time-zone setting, not a clock: not compared" );
        break;
      default:
        logger.info( "This server's clock is within " + warnMs + " ms of the schedule store's (" + diff + ")" );
    }
  }
}
