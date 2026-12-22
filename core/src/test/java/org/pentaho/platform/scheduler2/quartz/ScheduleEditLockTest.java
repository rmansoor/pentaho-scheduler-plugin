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

import org.h2.jdbcx.JdbcDataSource;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;

import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.Statement;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

/** CWBA-701: the edit lock is one row of the shared lock table, so edits on different servers take turns. */
public class ScheduleEditLockTest {

  private JdbcDataSource ds;
  private Connection keepAlive;

  @Before
  public void setUp() throws Exception {
    ds = new JdbcDataSource();
    ds.setURL( "jdbc:h2:mem:cwba701-" + UUID.randomUUID() + ";DB_CLOSE_DELAY=-1;LOCK_TIMEOUT=10000" );
    keepAlive = ds.getConnection();
    try ( Statement s = keepAlive.createStatement() ) {
      s.execute( "CREATE TABLE QRTZ6_LOCKS (SCHED_NAME VARCHAR(120) NOT NULL, LOCK_NAME VARCHAR(40) NOT NULL,"
        + " PRIMARY KEY (SCHED_NAME, LOCK_NAME))" );
    }
  }

  @After
  public void tearDown() throws Exception {
    keepAlive.close();
  }

  private ScheduleEditLock server() {
    return new ScheduleEditLock( ds::getConnection, "QRTZ6_", "PentahoQuartzScheduler" );
  }

  @Test
  public void aSecondServerWaitsUntilTheFirstIsDone() throws Exception {
    ScheduleEditLock a = server();
    ScheduleEditLock b = server();
    CountDownLatch aHolds = new CountDownLatch( 1 );
    AtomicLong bGotItAt = new AtomicLong();
    long aReleasesAt;
    Thread other;
    try ( ScheduleEditLock.Held held = a.lock() ) {
      other = new Thread( () -> {
        aHolds.countDown();
        try ( ScheduleEditLock.Held mine = b.lock() ) {
          bGotItAt.set( System.nanoTime() );
        } catch ( Exception e ) {
          throw new IllegalStateException( e );
        }
      } );
      other.start();
      aHolds.await();
      Thread.sleep( 300 );
      aReleasesAt = System.nanoTime();
    }
    other.join( 10_000 );
    assertTrue( "b got the lock while a held it", bGotItAt.get() >= aReleasesAt );
    assertTrue( bGotItAt.get() - aReleasesAt < TimeUnit.SECONDS.toNanos( 5 ) );
  }

  @Test
  public void theRowIsAddedOnceAndTheLockIsReentrant() throws Exception {
    ScheduleEditLock a = server();
    try ( ScheduleEditLock.Held outer = a.lock(); ScheduleEditLock.Held inner = a.lock() ) {
      // an edit that removes the old schedule takes the lock again (removeJob)
    }
    try ( ScheduleEditLock.Held again = server().lock() ) {
      // free again
    }
    try ( Statement s = keepAlive.createStatement();
          ResultSet r = s.executeQuery( "SELECT COUNT(*) FROM QRTZ6_LOCKS WHERE LOCK_NAME = '"
            + ScheduleEditLock.LOCK_NAME + "'" ) ) {
      r.next();
      assertEquals( 1, r.getInt( 1 ) );
    }
  }

  @Test
  public void withoutASharedStoreItIsThisServersOwn() throws Exception {
    ScheduleEditLock local = new ScheduleEditLock();
    try ( ScheduleEditLock.Held held = local.lock() ) {
      // no database involved
    }
  }
}
