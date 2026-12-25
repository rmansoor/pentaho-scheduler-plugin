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

  /** CWBA-611: batched pick-up for a shared store only; an administrator's own values stay. */
  @Test
  public void aSharedStorePicksUpRunsInBatches() {
    Properties own = new Properties();
    EmbeddedQuartzSystemListener.useBatchPickup( own );
    assertEquals( "a server's own store keeps Quartz's defaults", null,
      own.getProperty( EmbeddedQuartzSystemListener.BATCH_MAX ) );
    assertEquals( null, own.getProperty( EmbeddedQuartzSystemListener.BATCH_AHEAD ) );

    Properties shared = new Properties();
    shared.put( SharedStoreChecks.CLUSTERED, "true" );
    EmbeddedQuartzSystemListener.useBatchPickup( shared );
    assertEquals( "10", shared.getProperty( EmbeddedQuartzSystemListener.BATCH_MAX ) );
    assertEquals( "1000", shared.getProperty( EmbeddedQuartzSystemListener.BATCH_AHEAD ) );

    Properties set = new Properties();
    set.put( SharedStoreChecks.CLUSTERED, "true" );
    set.put( EmbeddedQuartzSystemListener.BATCH_MAX, "25" );
    EmbeddedQuartzSystemListener.useBatchPickup( set );
    assertEquals( "25", set.getProperty( EmbeddedQuartzSystemListener.BATCH_MAX ) );
    assertEquals( "1000", set.getProperty( EmbeddedQuartzSystemListener.BATCH_AHEAD ) );
  }

  /** CWBA-611: the shipped shared-store lines of quartz.properties, switched on, carry the batch settings. */
  @Test
  public void theShippedSharedStoreLinesCarryTheBatchSettings() throws Exception {
    java.nio.file.Path file = java.nio.file.Paths.get( "..", "assembly", "src", "main", "quartz", "quartz.properties" );
    // the lines an administrator switches on: the commented settings of the [Helix] shared-store block
    StringBuilder on = new StringBuilder();
    boolean inBlock = false;
    for ( String line : java.nio.file.Files.readAllLines( file ) ) {
      inBlock = line.startsWith( "# [Helix] Several servers" ) || inBlock && !line.trim().isEmpty();
      if ( inBlock && line.startsWith( "#org.quartz." ) ) {
        on.append( line.substring( 1 ) ).append( '\n' );
      }
    }
    Properties p = new Properties();
    p.load( new java.io.StringReader( on.toString() ) );
    assertEquals( "true", p.getProperty( SharedStoreChecks.CLUSTERED ).trim() );
    assertEquals( "10", p.getProperty( EmbeddedQuartzSystemListener.BATCH_MAX ).trim() );
    assertEquals( "1000", p.getProperty( EmbeddedQuartzSystemListener.BATCH_AHEAD ).trim() );
  }
}
