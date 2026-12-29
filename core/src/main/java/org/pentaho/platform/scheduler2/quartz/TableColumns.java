// SPDX-FileCopyrightText: 2026 CrossWalk Data
// SPDX-License-Identifier: LicenseRef-CrossWalk-Proprietary
package org.pentaho.platform.scheduler2.quartz;

import java.sql.Connection;
import java.sql.DatabaseMetaData;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.Locale;

/**
 * Adds a nullable column to one of our own tables when it is missing (CWBA-1023), so a store made by an older version
 * upgrades in place. {@code ALTER TABLE t ADD c VARCHAR(n)} is accepted by every repository database we support (H2,
 * PostgreSQL, MySQL, SQL Server, Oracle). When several servers start at once, one adds the column and the others' ALTER
 * fails or waits for its lock: a column that is there afterwards counts as success, whatever the error said, and a
 * failed ALTER is tried again a few times first.
 */
final class TableColumns {

  private TableColumns() {
  }

  /** Makes sure {@code column} exists on {@code table}; the connection must be in auto-commit. */
  static void ensure( Connection c, String table, String column, String type ) throws SQLException {
    SQLException last = null;
    for ( int attempt = 0; attempt < ATTEMPTS; attempt++ ) {
      if ( has( c, table, column ) ) {
        return; // there already, or another server added it first
      }
      try ( Statement s = c.createStatement() ) {
        s.execute( "ALTER TABLE " + table + " ADD " + column + " " + type );
        return;
      } catch ( SQLException e ) {
        // "already exists", or another server's ALTER holding the table (a lock timeout): look again shortly
        last = e;
        pause( 100L * ( attempt + 1 ) );
      }
    }
    if ( has( c, table, column ) ) {
      return;
    }
    throw last;
  }

  /** Tries before giving up: another server's ALTER is short, but may hold the table for a moment. */
  static final int ATTEMPTS = 5;

  private static void pause( long ms ) {
    try {
      Thread.sleep( ms );
    } catch ( InterruptedException e ) {
      Thread.currentThread().interrupt();
    }
  }

  /** Whether the column is there, however the database cases the names. */
  static boolean has( Connection c, String table, String column ) throws SQLException {
    DatabaseMetaData md = c.getMetaData();
    for ( String t : new String[] { table, table.toUpperCase( Locale.ROOT ), table.toLowerCase( Locale.ROOT ) } ) {
      for ( String col : new String[] { column, column.toUpperCase( Locale.ROOT ), column.toLowerCase( Locale.ROOT ) } ) {
        try ( ResultSet r = md.getColumns( null, null, t, col ) ) {
          if ( r.next() ) {
            return true;
          }
        }
      }
    }
    return false;
  }
}
