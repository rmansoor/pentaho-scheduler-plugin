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

import org.quartz.JobPersistenceException;
import org.quartz.impl.jdbcjobstore.JobStoreTX;
import org.quartz.impl.jdbcjobstore.SchedulerStateRecord;

import java.sql.Connection;
import java.util.List;

/**
 * Quartz's {@link JobStoreTX} for a schedule store several servers share, with check-in times on the database's
 * clock (CWBA-690).
 *
 * <p>Quartz writes each server's check-in with that server's clock, and each server judges the others' check-ins
 * by its own. A server whose clock is ahead then sees the others as dead and takes over their runs (spike CWBA-600,
 * +20 s: 10 false take-overs in 2 minutes, 56 extra runs). Here a check-in is written as this server's time plus its
 * measured difference to the database's clock ({@link #offsetMs}), and others' check-ins are judged the same way, so
 * every server compares times on one clock. Without a measurement the difference is 0: Quartz's own behaviour.</p>
 *
 * <p>{@link EmbeddedQuartzSystemListener} uses this class in place of {@code JobStoreTX} when the store is shared.</p>
 */
public class SharedClockJobStore extends JobStoreTX {

  /** Database clock minus this server's clock, in ms; set by {@link ClockCheck}. One scheduler per server. */
  private static volatile long offsetMs;

  static void setOffsetMs( long offset ) {
    offsetMs = offset;
  }

  static long offsetMs() {
    return offsetMs;
  }

  /** When this server last checked in, on its own clock (for tests). */
  long lastCheckinMs() {
    return lastCheckin;
  }

  void setLastCheckinMs( long at ) {
    lastCheckin = at;
  }

  /** As Quartz's, with the check-in written on the database's clock. */
  @Override
  protected List<SchedulerStateRecord> clusterCheckIn( Connection conn ) throws JobPersistenceException {
    List<SchedulerStateRecord> failedInstances = findFailedInstances( conn );
    try {
      lastCheckin = System.currentTimeMillis(); // this server's own clock: Quartz measures its own delays with it
      long onDbClock = lastCheckin + offsetMs;
      if ( getDelegate().updateSchedulerState( conn, getInstanceId(), onDbClock ) == 0 ) {
        getDelegate().insertSchedulerState( conn, getInstanceId(), onDbClock, getClusterCheckinInterval() );
      }
    } catch ( Exception e ) {
      throw new JobPersistenceException( "Failure updating scheduler state when checking-in: " + e.getMessage(), e );
    }
    return failedInstances;
  }

  /** As Quartz's, with the other server's check-in (on the database's clock) moved to this server's clock. */
  @Override
  protected long calcFailedIfAfter( SchedulerStateRecord rec ) {
    return super.calcFailedIfAfter( rec ) - offsetMs;
  }
}
