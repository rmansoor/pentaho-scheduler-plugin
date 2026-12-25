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
import java.sql.SQLException;
import java.util.concurrent.locks.ReentrantLock;

/**
 * CWBA-701: one schedule edit at a time across every server sharing a schedule store. Changing a schedule takes
 * several calls to Quartz (store the job, replace its trigger, or create one and remove another); without this lock
 * two servers editing the same schedule at once both copied it, and an edit could act on a schedule another server
 * had just replaced.
 * <p>
 * The lock is a row of Quartz's own lock table ({@code LOCK_NAME = HELIX_SCHEDULE_EDIT}), held by an
 * {@code UPDATE} in an open transaction, as Quartz's {@code UpdateLockRowSemaphore} holds its own rows; that works
 * the same on PostgreSQL, MySQL, Oracle and SQL Server. Quartz's rows are other rows, so Quartz's own work never
 * waits for an edit. Without a shared store the lock is this server's alone.
 */
public class ScheduleEditLock {

  public static final String LOCK_NAME = "HELIX_SCHEDULE_EDIT";

  /** Held until closed. */
  public interface Held extends AutoCloseable {
    @Override
    void close();
  }

  private final SkippedRuns.Connections connections;
  private final String prefix;
  private final String schedName;
  private final ReentrantLock local = new ReentrantLock();

  /** A lock for one server only. */
  public ScheduleEditLock() {
    this( null, null, null );
  }

  /** A lock across all servers sharing the store reached through {@code connections}. */
  public ScheduleEditLock( SkippedRuns.Connections connections, String prefix, String schedName ) {
    this.connections = connections;
    this.prefix = prefix;
    this.schedName = schedName;
  }

  /** Takes the lock; waits for an edit on any server to finish. Re-entrant within one thread. */
  public Held lock() throws SQLException {
    local.lock();
    if ( connections == null || local.getHoldCount() > 1 ) {
      return local::unlock;
    }
    Connection c = null;
    try {
      c = connections.get();
      c.setAutoCommit( false );
      if ( update( c ) == 0 ) {
        insert( c );
        if ( update( c ) == 0 ) {
          throw new SQLException( "Could not take the schedule edit lock row " + LOCK_NAME );
        }
      }
      Connection held = c;
      return () -> release( held );
    } catch ( SQLException | RuntimeException e ) {
      if ( c != null ) {
        release( c );
      } else {
        local.unlock();
      }
      throw e;
    }
  }

  private int update( Connection c ) throws SQLException {
    try ( PreparedStatement s = c.prepareStatement( "UPDATE " + prefix + "LOCKS SET LOCK_NAME = LOCK_NAME"
      + " WHERE SCHED_NAME = ? AND LOCK_NAME = ?" ) ) {
      s.setString( 1, schedName );
      s.setString( 2, LOCK_NAME );
      return s.executeUpdate();
    }
  }

  private void insert( Connection c ) throws SQLException {
    // another server may add the row at the same moment: the loser's insert fails and its update then waits
    try ( PreparedStatement s = c.prepareStatement( "INSERT INTO " + prefix + "LOCKS (SCHED_NAME, LOCK_NAME)"
      + " VALUES (?, ?)" ) ) {
      s.setString( 1, schedName );
      s.setString( 2, LOCK_NAME );
      s.executeUpdate();
      c.commit();
    } catch ( SQLException e ) {
      c.rollback();
    }
  }

  private void release( Connection c ) {
    try {
      c.rollback();
    } catch ( SQLException e ) {
      // the connection is closed below; the database ends the transaction with it
    }
    try {
      c.close();
    } catch ( SQLException e ) {
      // nothing more to do
    } finally {
      local.unlock();
    }
  }
}
