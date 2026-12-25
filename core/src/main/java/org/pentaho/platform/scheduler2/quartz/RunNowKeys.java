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

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.HexFormat;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.LongSupplier;

/**
 * Idempotency keys for running a schedule now (CWBA-614): a caller that sends the same {@code Idempotency-Key} again
 * within {@link #KEEP_MS} gets the first answer and the schedule doesn't run twice. With a database schedule store the
 * keys are kept in {@code <prefix>HELIX_RUN_NOW}, so every server of a cluster knows them; without one, in memory.
 *
 * <p>Only hashes are kept: of the caller and key together (two people's keys never meet) and of the schedule id.</p>
 */
public class RunNowKeys {

  /** How long a key is remembered. */
  public static final long KEEP_MS = 24L * 60 * 60 * 1000;
  /** The longest key accepted. */
  public static final int MAX_KEY = 200;
  static final long PURGE_EVERY_MS = 10L * 60 * 1000;

  private static volatile RunNowKeys active;
  private static final RunNowKeys IN_MEMORY = new RunNowKeys( null, null, null, System::currentTimeMillis );

  /** The key's first use. */
  public static final class First {
    public final boolean sameSchedule;
    public final long at;

    First( boolean sameSchedule, long at ) {
      this.sameSchedule = sameSchedule;
      this.at = at;
    }
  }

  private final SkippedRuns.Connections connections;
  private final String prefix;
  private final String schedName;
  private final LongSupplier clock;
  private final Map<String, String[]> memory = new ConcurrentHashMap<>();
  private volatile boolean tablesChecked;
  private volatile long lastPurge;

  /** @param connections {@code null}: keys are kept in memory */
  public RunNowKeys( SkippedRuns.Connections connections, String prefix, String schedName, LongSupplier clock ) {
    this.connections = connections;
    this.prefix = prefix;
    this.schedName = schedName;
    this.clock = clock;
  }

  /** The keys this server uses: the shared store's when there is one. */
  public static RunNowKeys active() {
    RunNowKeys a = active;
    return a != null ? a : IN_MEMORY;
  }

  static void setActive( RunNowKeys keys ) {
    active = keys;
  }

  /** Whether a key may be used: 1 to {@link #MAX_KEY} visible ASCII characters. */
  public static boolean wellFormed( String key ) {
    if ( key == null || key.isEmpty() || key.length() > MAX_KEY ) {
      return false;
    }
    for ( int i = 0; i < key.length(); i++ ) {
      char ch = key.charAt( i );
      if ( ch < 0x21 || ch > 0x7e ) {
        return false;
      }
    }
    return true;
  }

  /** The hash a caller's key is kept under; also what the audit names it by. */
  public static String hash( String user, String key ) {
    return sha256( user + '\n' + key );
  }

  /**
   * Records the key's first use for this schedule.
   *
   * @return {@code null} when this is its first use (the caller runs the schedule); otherwise its first use
   */
  public First claim( String user, String key, String jobId ) throws SQLException {
    String keyHash = hash( user, key );
    String jobHash = sha256( jobId );
    long now = clock.getAsLong();
    if ( connections == null ) {
      memory.values().removeIf( v -> Long.parseLong( v[ 1 ] ) < now - KEEP_MS );
      String[] mine = { jobHash, Long.toString( now ) };
      String[] was = memory.putIfAbsent( keyHash, mine );
      return was == null ? null : new First( was[ 0 ].equals( jobHash ), Long.parseLong( was[ 1 ] ) );
    }
    try ( Connection c = open() ) {
      purge( c, now );
      for ( int attempt = 0; attempt < 2; attempt++ ) {
        try ( PreparedStatement p = c.prepareStatement( "INSERT INTO " + table()
          + " (SCHED_NAME, KEY_HASH, USER_NAME, JOB_HASH, CREATED) VALUES (?, ?, ?, ?, ?)" ) ) {
          p.setString( 1, schedName );
          p.setString( 2, keyHash );
          p.setString( 3, user );
          p.setString( 4, jobHash );
          p.setLong( 5, now );
          p.executeUpdate();
          return null;
        } catch ( SQLException e ) {
          First was = find( c, keyHash, jobHash );
          if ( was == null ) {
            throw e; // not a key that's there already
          }
          if ( was.at >= now - KEEP_MS ) {
            return was;
          }
          forget( c, keyHash ); // expired: this is a first use again
        }
      }
      throw new SQLException( "the run-now key couldn't be recorded" );
    }
  }

  /** Forgets a key whose run didn't start, so the caller can try again with it. */
  public void release( String user, String key ) throws SQLException {
    String keyHash = hash( user, key );
    if ( connections == null ) {
      memory.remove( keyHash );
      return;
    }
    try ( Connection c = open() ) {
      forget( c, keyHash );
    }
  }

  private First find( Connection c, String keyHash, String jobHash ) throws SQLException {
    try ( PreparedStatement p = c.prepareStatement( "SELECT JOB_HASH, CREATED FROM " + table()
      + " WHERE SCHED_NAME = ? AND KEY_HASH = ?" ) ) {
      p.setString( 1, schedName );
      p.setString( 2, keyHash );
      try ( ResultSet r = p.executeQuery() ) {
        if ( !r.next() ) {
          return null;
        }
        return new First( jobHash.equals( r.getString( 1 ) ), r.getLong( 2 ) );
      }
    }
  }

  private void forget( Connection c, String keyHash ) throws SQLException {
    try ( PreparedStatement p = c.prepareStatement( "DELETE FROM " + table() + " WHERE SCHED_NAME = ? AND KEY_HASH = ?" ) ) {
      p.setString( 1, schedName );
      p.setString( 2, keyHash );
      p.executeUpdate();
    }
  }

  private void purge( Connection c, long now ) throws SQLException {
    if ( now - lastPurge < PURGE_EVERY_MS ) {
      return;
    }
    lastPurge = now;
    try ( PreparedStatement p = c.prepareStatement( "DELETE FROM " + table() + " WHERE SCHED_NAME = ? AND CREATED < ?" ) ) {
      p.setString( 1, schedName );
      p.setLong( 2, now - KEEP_MS );
      p.executeUpdate();
    }
  }

  String table() {
    return prefix + "HELIX_RUN_NOW";
  }

  private Connection open() throws SQLException {
    Connection c = connections.get();
    try {
      c.setAutoCommit( true );
      if ( !tablesChecked ) {
        String text = c.getMetaData().getDatabaseProductName().toLowerCase( Locale.ROOT ).contains( "oracle" )
          ? "VARCHAR2" : "VARCHAR";
        if ( !RunQueue.exists( c, table() ) ) {
          try ( Statement s = c.createStatement() ) {
            s.execute( "CREATE TABLE " + table() + " (SCHED_NAME " + text + "(120) NOT NULL, KEY_HASH " + text
              + "(64) NOT NULL, USER_NAME " + text + "(200) NOT NULL, JOB_HASH " + text + "(64) NOT NULL,"
              + " CREATED NUMERIC(19, 0) NOT NULL, PRIMARY KEY (SCHED_NAME, KEY_HASH))" );
          } catch ( SQLException e ) {
            if ( !RunQueue.exists( c, table() ) ) { // another server may have made it just now
              throw e;
            }
          }
        }
        tablesChecked = true;
      }
      return c;
    } catch ( SQLException e ) {
      c.close();
      throw e;
    }
  }

  static String sha256( String s ) {
    try {
      return HexFormat.of().formatHex( MessageDigest.getInstance( "SHA-256" ).digest( s.getBytes( StandardCharsets.UTF_8 ) ) );
    } catch ( NoSuchAlgorithmException e ) {
      throw new IllegalStateException( e );
    }
  }
}
