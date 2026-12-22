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
import java.io.InputStream;
import java.sql.Connection;
import java.sql.DatabaseMetaData;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Properties;
import java.util.TreeMap;
import java.util.function.LongSupplier;
import java.util.function.Supplier;

/**
 * Servers sharing one schedule store must run the same scheduler plugin (CWBA-601): a run's data written by one
 * version is read by whichever server runs it next.
 *
 * <p>Each server writes its plugin version and build in {@code <prefix>HELIX_SERVERS} (made here when missing) and,
 * at start-up and every check-in interval, compares it with the servers that checked in lately. When versions differ,
 * only the servers on the newest one pick up runs; the others stop until the versions match again (or the newer
 * servers are gone), and say why in the log. During a rolling upgrade the upgraded servers keep running the schedules
 * and the rest wait, instead of all of them stopping.</p>
 */
public class VersionCheck {

  public static final String REASON = "plugin version";
  static final String BUILD_INFO = "scheduler-build.properties";

  /** A plugin version and build; newer compares greater. */
  static final class Version implements Comparable<Version> {
    final String version;
    final String build;

    Version( String version, String build ) {
      this.version = version == null ? "" : version.trim();
      this.build = build == null ? "" : build.trim();
    }

    @Override
    public int compareTo( Version o ) {
      String[] a = version.split( "-", 2 );
      String[] b = o.version.split( "-", 2 );
      String[] an = a[ 0 ].split( "\\." );
      String[] bn = b[ 0 ].split( "\\." );
      for ( int i = 0; i < Math.max( an.length, bn.length ); i++ ) {
        int c = Long.compare( number( an, i ), number( bn, i ) );
        if ( c != 0 ) {
          return c;
        }
      }
      // 1.0 is newer than 1.0-SNAPSHOT; between two qualifiers, by name
      String aq = a.length > 1 ? a[ 1 ] : null;
      String bq = b.length > 1 ? b[ 1 ] : null;
      if ( aq == null && bq != null ) {
        return 1;
      }
      if ( aq != null && bq == null ) {
        return -1;
      }
      if ( aq != null && !aq.equals( bq ) ) {
        return aq.compareTo( bq );
      }
      return build.compareTo( o.build ); // yyyyMMddHHmmss: later builds are newer
    }

    private static long number( String[] parts, int i ) {
      if ( i >= parts.length ) {
        return 0;
      }
      try {
        return Long.parseLong( parts[ i ].replaceAll( "[^0-9]", "" ) );
      } catch ( NumberFormatException e ) {
        return 0;
      }
    }

    @Override
    public boolean equals( Object o ) {
      return o instanceof Version && compareTo( (Version) o ) == 0;
    }

    @Override
    public int hashCode() {
      return version.hashCode() * 31 + build.hashCode();
    }

    @Override
    public String toString() {
      return build.isEmpty() ? version : version + " (build " + build + ")";
    }
  }

  private static final Log logger = LogFactory.getLog( VersionCheck.class );

  private final DataSource ds;
  private final String prefix;
  private final String schedName;
  private final long checkinIntervalMs;
  private final Supplier<String> instanceId;
  private final Version mine;
  private final LongSupplier dbNow;
  private volatile boolean holding;
  private volatile String lastLogged;
  private volatile TreeMap<String, Version> lastSeen = new TreeMap<>();

  public VersionCheck( DataSource ds, String prefix, String schedName, long checkinIntervalMs,
                       Supplier<String> instanceId, Version mine, LongSupplier dbNow ) {
    this.ds = ds;
    this.prefix = prefix;
    this.schedName = schedName;
    this.checkinIntervalMs = checkinIntervalMs;
    this.instanceId = instanceId;
    this.mine = mine;
    this.dbNow = dbNow;
  }

  /** For a shared store, from quartz.properties; {@code null} when the store isn't shared. */
  public static VersionCheck forStore( DataSource ds, Properties p, Supplier<String> instanceId ) {
    if ( !SharedStoreChecks.isClustered( p ) ) {
      return null;
    }
    return new VersionCheck( ds, p.getProperty( SharedStoreChecks.TABLE_PREFIX, "QRTZ_" ).trim(),
      p.getProperty( SharedStoreChecks.INSTANCE_NAME, "QuartzScheduler" ).trim(),
      Long.parseLong( p.getProperty( SharedStoreChecks.CHECKIN_INTERVAL, "7500" ).trim() ), instanceId, thisPlugin(),
      () -> System.currentTimeMillis() + SharedClockJobStore.offsetMs() );
  }

  /** This plugin's version and build, from the properties file the build writes. */
  static Version thisPlugin() {
    Properties p = new Properties();
    try ( InputStream in = VersionCheck.class.getResourceAsStream( BUILD_INFO ) ) {
      if ( in != null ) {
        p.load( in );
      }
    } catch ( Exception e ) {
      logger.warn( "Couldn't read the scheduler plugin's version: " + e.getMessage() );
    }
    String version = p.getProperty( "version", "" );
    String build = p.getProperty( "build", "" );
    // an unfiltered file (an IDE build) has no real values
    return new Version( version.startsWith( "${" ) ? "" : version, build.startsWith( "${" ) ? "" : build );
  }

  public Version mine() {
    return mine;
  }

  /** The other servers seen at the last check, by instance id. */
  public TreeMap<String, Version> others() {
    return new TreeMap<>( lastSeen );
  }

  public boolean isHolding() {
    return holding;
  }

  /** Writes this server's version, compares, and stops or resumes picking up runs. Safe to call from a timer. */
  public boolean check( ClockCheck.Runs runs ) {
    TreeMap<String, Version> others;
    String id = instanceId.get();
    try ( Connection c = ds.getConnection() ) {
      boolean auto = c.getAutoCommit();
      c.setAutoCommit( true );
      try {
        ensureTable( c );
        writeMine( c, id );
        others = liveOthers( c, id );
      } finally {
        c.setAutoCommit( auto );
      }
    } catch ( SQLException e ) {
      logger.warn( "Couldn't compare the scheduler plugin's version with the other servers': " + e.getMessage() );
      return holding; // keep the last decision
    }
    lastSeen = others;
    List<String> newer = new ArrayList<>();
    for ( var e : others.entrySet() ) {
      if ( e.getValue().compareTo( mine ) > 0 ) {
        newer.add( e.getKey() + " runs " + e.getValue() );
      }
    }
    try {
      if ( !newer.isEmpty() ) {
        String msg = "Servers sharing this schedule store run different scheduler plugin versions: this server ("
          + id + ") runs " + mine + ", " + String.join( ", ", newer ) + ". Only servers on the newest version pick up"
          + " scheduled runs; this one doesn't until it is upgraded or the newer servers stop.";
        if ( !msg.equals( lastLogged ) ) {
          logger.error( msg );
          lastLogged = msg;
        }
        if ( runs.isPickingUp() ) {
          runs.stopPickingUp();
        }
        holding = true;
      } else {
        boolean differ = others.values().stream().anyMatch( v -> !v.equals( mine ) );
        if ( holding ) {
          holding = false;
          lastLogged = null;
          runs.resumePickingUp();
          logger.warn( "No server sharing this schedule store runs a newer scheduler plugin than this one (" + mine
            + ") any more: it picks up scheduled runs again" );
        } else if ( differ ) {
          String msg = "Servers sharing this schedule store run older scheduler plugin versions than this one (" + mine
            + "): " + others + ". They don't pick up scheduled runs until they are upgraded.";
          if ( !msg.equals( lastLogged ) ) {
            logger.warn( msg );
            lastLogged = msg;
          }
        }
      }
    } catch ( Exception e ) {
      logger.error( "Couldn't change whether this server picks up scheduled runs: " + e.getMessage(), e );
    }
    return holding;
  }

  String table() {
    return prefix + "HELIX_SERVERS";
  }

  void ensureTable( Connection c ) throws SQLException {
    if ( tableExists( c ) ) {
      return;
    }
    try ( Statement s = c.createStatement() ) {
      s.execute( "CREATE TABLE " + table() + " (SCHED_NAME VARCHAR(120) NOT NULL, INSTANCE_NAME VARCHAR(200) NOT NULL,"
        + " PLUGIN_VERSION VARCHAR(100) NOT NULL, PLUGIN_BUILD VARCHAR(40) NOT NULL,"
        + " PRIMARY KEY (SCHED_NAME, INSTANCE_NAME))" );
    } catch ( SQLException e ) {
      if ( !tableExists( c ) ) { // another server made it in between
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

  void writeMine( Connection c, String id ) throws SQLException {
    try ( PreparedStatement s = c.prepareStatement( "UPDATE " + table()
      + " SET PLUGIN_VERSION = ?, PLUGIN_BUILD = ? WHERE SCHED_NAME = ? AND INSTANCE_NAME = ?" ) ) {
      s.setString( 1, mine.version );
      s.setString( 2, mine.build );
      s.setString( 3, schedName );
      s.setString( 4, id );
      if ( s.executeUpdate() > 0 ) {
        return;
      }
    }
    try ( PreparedStatement s = c.prepareStatement( "INSERT INTO " + table()
      + " (SCHED_NAME, INSTANCE_NAME, PLUGIN_VERSION, PLUGIN_BUILD) VALUES (?, ?, ?, ?)" ) ) {
      s.setString( 1, schedName );
      s.setString( 2, id );
      s.setString( 3, mine.version );
      s.setString( 4, mine.build );
      s.executeUpdate();
    }
  }

  /** Other servers that checked in within Quartz's failure margin, with their versions. */
  TreeMap<String, Version> liveOthers( Connection c, String id ) throws SQLException {
    TreeMap<String, Version> live = new TreeMap<>();
    try ( PreparedStatement s = c.prepareStatement( "SELECT h.INSTANCE_NAME, h.PLUGIN_VERSION, h.PLUGIN_BUILD FROM "
      + table() + " h JOIN " + prefix + "SCHEDULER_STATE s ON s.SCHED_NAME = h.SCHED_NAME AND s.INSTANCE_NAME ="
      + " h.INSTANCE_NAME WHERE h.SCHED_NAME = ? AND h.INSTANCE_NAME <> ? AND s.LAST_CHECKIN_TIME > ?" ) ) {
      s.setString( 1, schedName );
      s.setString( 2, id );
      s.setLong( 3, dbNow.getAsLong() - checkinIntervalMs - 7_500 );
      try ( ResultSet r = s.executeQuery() ) {
        while ( r.next() ) {
          live.put( r.getString( 1 ), new Version( r.getString( 2 ), r.getString( 3 ) ) );
        }
      }
    }
    return live;
  }
}
