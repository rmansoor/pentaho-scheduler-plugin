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

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.List;
import java.util.Locale;
import java.util.Properties;

/**
 * Start-up checks for a schedule store that several servers share (Quartz clustering, CWBA-601). With
 * {@code org.quartz.jobStore.isClustered = false}, the default, none of them applies and nothing changes.
 *
 * <ul>
 *   <li>The store must be a database other servers can reach: an embedded H2 or HSQLDB file can't be shared.</li>
 *   <li>Each server needs its own instance id: the shipped {@code 1} is refused, and so is an id another server has
 *   checked in with in the last moments (a copied settings file).</li>
 *   <li>Quartz's lock rows are added when they are missing. Quartz adds them itself on first use, but servers that
 *   start together on a store without them collide on the table's key, and all but one fail (spike CWBA-600: 2 of
 *   3 servers in 5 of 5 trials). The shipped table scripts already have them.</li>
 * </ul>
 */
public final class SharedStoreChecks {

  static final String CLUSTERED = "org.quartz.jobStore.isClustered";
  static final String INSTANCE_ID = "org.quartz.scheduler.instanceId";
  static final String INSTANCE_NAME = "org.quartz.scheduler.instanceName";
  static final String TABLE_PREFIX = "org.quartz.jobStore.tablePrefix";
  static final String CHECKIN_INTERVAL = "org.quartz.jobStore.clusterCheckinInterval";
  /** The instance id in the shipped quartz.properties: right for one server, wrong for each of several. */
  static final String SHIPPED_INSTANCE_ID = "1";
  static final List<String> LOCKS =
    List.of( "TRIGGER_ACCESS", "JOB_ACCESS", "CALENDAR_ACCESS", "STATE_ACCESS", "MISFIRE_ACCESS" );

  private SharedStoreChecks() {
  }

  static boolean isClustered( Properties p ) {
    return Boolean.parseBoolean( p.getProperty( CLUSTERED, "false" ).trim() );
  }

  /**
   * Checks the settings and the store, and adds missing lock rows.
   *
   * @return why the scheduler must not start on this store, or {@code null} when it may (always {@code null} when
   * the store isn't shared)
   */
  public static String check( Properties p, Connection c, long now ) throws SQLException {
    if ( !isClustered( p ) ) {
      return null;
    }
    String problem = settingsProblem( p, c.getMetaData().getURL() );
    return problem != null ? problem : storeProblem( p, c, now );
  }

  /** The checks on the store itself, once the settings are right; adds missing lock rows. */
  static String storeProblem( Properties p, Connection c, long now ) throws SQLException {
    String prefix = p.getProperty( TABLE_PREFIX, "QRTZ_" ).trim();
    String name = p.getProperty( INSTANCE_NAME, "QuartzScheduler" ).trim();
    String id = p.getProperty( INSTANCE_ID, "" ).trim();
    if ( !"AUTO".equalsIgnoreCase( id ) ) {
      long interval = Long.parseLong( p.getProperty( CHECKIN_INTERVAL, "7500" ).trim() );
      Long seen = lastCheckin( c, prefix, name, id );
      if ( seen != null && now - seen < 2 * interval ) {
        return "Another server is using the scheduler instance id \"" + id + "\" on this schedule store (it checked in "
          + ( now - seen ) / 1000 + " s ago). Give each server its own " + INSTANCE_ID + " (or AUTO).";
      }
    }
    addMissingLocks( c, prefix, name );
    return null;
  }

  /** Problems that the settings alone show; {@code null} when there are none. */
  static String settingsProblem( Properties p, String jdbcUrl ) {
    String id = p.getProperty( INSTANCE_ID, "" ).trim();
    if ( id.isEmpty() || SHIPPED_INSTANCE_ID.equals( id ) ) {
      return "The schedule store is shared (" + CLUSTERED + " = true), but " + INSTANCE_ID + " is \"" + id
        + "\". Give each server its own id, or set it to AUTO.";
    }
    String url = jdbcUrl == null ? "" : jdbcUrl.trim().toLowerCase( Locale.ROOT );
    boolean embeddedH2 = url.startsWith( "jdbc:h2:" ) && !url.startsWith( "jdbc:h2:tcp:" )
      && !url.startsWith( "jdbc:h2:ssl:" );
    if ( embeddedH2 || url.startsWith( "jdbc:hsqldb:" ) ) {
      return "The schedule store is shared (" + CLUSTERED + " = true), but its database (" + jdbcUrl + ") is an embedded"
        + " H2 or HSQLDB database that other servers can't use. Put the scheduler's tables in PostgreSQL, MySQL, Oracle"
        + " or SQL Server (jdbc/Quartz).";
    }
    return null;
  }

  static Long lastCheckin( Connection c, String prefix, String name, String id ) throws SQLException {
    try ( PreparedStatement s = c.prepareStatement( "SELECT LAST_CHECKIN_TIME FROM " + prefix
      + "SCHEDULER_STATE WHERE SCHED_NAME = ? AND INSTANCE_NAME = ?" ) ) {
      s.setString( 1, name );
      s.setString( 2, id );
      try ( ResultSet r = s.executeQuery() ) {
        return r.next() ? r.getLong( 1 ) : null;
      }
    }
  }

  /** Adds the lock rows that are missing; another server adding the same row at the same time is fine. */
  static int addMissingLocks( Connection c, String prefix, String name ) throws SQLException {
    int added = 0;
    boolean auto = c.getAutoCommit();
    c.setAutoCommit( true );
    try {
      for ( String lock : LOCKS ) {
        if ( hasLock( c, prefix, name, lock ) ) {
          continue;
        }
        try ( PreparedStatement s = c.prepareStatement( "INSERT INTO " + prefix
          + "LOCKS (SCHED_NAME, LOCK_NAME) VALUES (?, ?)" ) ) {
          s.setString( 1, name );
          s.setString( 2, lock );
          s.executeUpdate();
          added++;
        } catch ( SQLException e ) {
          if ( !hasLock( c, prefix, name, lock ) ) {
            throw e;
          }
          // another server added it in between
        }
      }
    } finally {
      c.setAutoCommit( auto );
    }
    return added;
  }

  private static boolean hasLock( Connection c, String prefix, String name, String lock ) throws SQLException {
    try ( PreparedStatement s = c.prepareStatement( "SELECT 1 FROM " + prefix
      + "LOCKS WHERE SCHED_NAME = ? AND LOCK_NAME = ?" ) ) {
      s.setString( 1, name );
      s.setString( 2, lock );
      try ( ResultSet r = s.executeQuery() ) {
        return r.next();
      }
    }
  }
}
