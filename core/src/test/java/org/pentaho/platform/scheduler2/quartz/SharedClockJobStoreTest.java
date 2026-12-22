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

import org.junit.After;
import org.junit.Test;
import org.quartz.impl.jdbcjobstore.JobStoreTX;
import org.quartz.impl.jdbcjobstore.SchedulerStateRecord;

import java.util.Properties;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

/** CWBA-690: check-ins written and judged on the database's clock. */
public class SharedClockJobStoreTest {

  @After
  public void tearDown() {
    SharedClockJobStore.setOffsetMs( 0 );
  }

  private static SchedulerStateRecord checkedIn( long at ) {
    SchedulerStateRecord rec = new SchedulerStateRecord();
    rec.setSchedulerInstanceId( "other" );
    rec.setCheckinTimestamp( at );
    rec.setCheckinInterval( 7_500 );
    return rec;
  }

  /** Spike CWBA-600: a server 20 s ahead saw healthy servers as dead and took over their runs. */
  @Test
  public void aServerWhoseClockIsAheadDoesNotSeeAHealthyServerAsDead() {
    SharedClockJobStore store = new SharedClockJobStore();
    long dbNow = System.currentTimeMillis();
    long ahead = 20_000;
    SharedClockJobStore.setOffsetMs( -ahead ); // database minus this server
    store.setLastCheckinMs( dbNow + ahead );          // this server checked in a moment ago, on its own clock
    long myNow = dbNow + ahead;
    // the other server checked in 2 s ago on the database's clock
    assertTrue( "healthy", store.calcFailedIfAfter( checkedIn( dbNow - 2_000 ) ) > myNow );
    // and one that stopped 30 s ago is still seen as dead
    assertTrue( "dead", store.calcFailedIfAfter( checkedIn( dbNow - 30_000 ) ) < myNow );
  }

  @Test
  public void withoutAMeasurementItIsQuartzsOwnRule() {
    SharedClockJobStore store = new SharedClockJobStore();
    SchedulerStateRecord rec = checkedIn( 1_000_000 );
    long a = store.calcFailedIfAfter( rec );
    long b = rec.getCheckinTimestamp() + Math.max( 7_500, System.currentTimeMillis() - store.lastCheckinMs() ) + 7_500;
    assertTrue( Math.abs( a - b ) < 50 );
  }

  @Test
  public void aSharedStoreUsesItInPlaceOfJobStoreTX() {
    Properties p = new Properties();
    p.put( EmbeddedQuartzSystemListener.JOB_STORE_CLASS, JobStoreTX.class.getName() );
    EmbeddedQuartzSystemListener.useSharedClockJobStore( p );
    assertEquals( "not shared: unchanged", JobStoreTX.class.getName(),
      p.getProperty( EmbeddedQuartzSystemListener.JOB_STORE_CLASS ) );

    p.put( SharedStoreChecks.CLUSTERED, "true" );
    EmbeddedQuartzSystemListener.useSharedClockJobStore( p );
    assertEquals( SharedClockJobStore.class.getName(), p.getProperty( EmbeddedQuartzSystemListener.JOB_STORE_CLASS ) );

    p.put( EmbeddedQuartzSystemListener.JOB_STORE_CLASS, "com.example.OtherStore" );
    EmbeddedQuartzSystemListener.useSharedClockJobStore( p );
    assertEquals( "someone else's class stays", "com.example.OtherStore",
      p.getProperty( EmbeddedQuartzSystemListener.JOB_STORE_CLASS ) );
  }
}
