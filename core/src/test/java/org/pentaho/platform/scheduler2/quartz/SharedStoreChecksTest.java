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
import org.junit.Before;
import org.junit.Test;

import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.List;
import java.util.Properties;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

/** CWBA-601: start-up checks for a schedule store several servers share. */
public class SharedStoreChecksTest {

  private static final String SERVER_URL = "jdbc:postgresql://db.example:5432/quartz";
  private String url;
  private Connection keepAlive;

  @Before
  public void setUp() throws Exception {
    url = "jdbc:h2:mem:cwba601-" + UUID.randomUUID() + ";DB_CLOSE_DELAY=-1";
    keepAlive = DriverManager.getConnection( url );
    try ( Statement s = keepAlive.createStatement() ) {
      s.execute( "CREATE TABLE QRTZ6_LOCKS (SCHED_NAME VARCHAR(120) NOT NULL, LOCK_NAME VARCHAR(40) NOT NULL,"
        + " PRIMARY KEY (SCHED_NAME, LOCK_NAME))" );
      s.execute( "CREATE TABLE QRTZ6_SCHEDULER_STATE (SCHED_NAME VARCHAR(120) NOT NULL, INSTANCE_NAME VARCHAR(200) NOT"
        + " NULL, LAST_CHECKIN_TIME BIGINT NOT NULL, CHECKIN_INTERVAL BIGINT NOT NULL,"
        + " PRIMARY KEY (SCHED_NAME, INSTANCE_NAME))" );
    }
  }

  @After
  public void tearDown() throws Exception {
    keepAlive.close();
  }

  private static Properties clustered( String id ) {
    Properties p = new Properties();
    p.put( SharedStoreChecks.CLUSTERED, "true" );
    p.put( SharedStoreChecks.INSTANCE_NAME, "PentahoQuartzScheduler" );
    p.put( SharedStoreChecks.TABLE_PREFIX, "QRTZ6_" );
    p.put( SharedStoreChecks.INSTANCE_ID, id );
    return p;
  }

  private int locks() throws Exception {
    try ( Statement s = keepAlive.createStatement();
          ResultSet r = s.executeQuery( "SELECT COUNT(*) FROM QRTZ6_LOCKS WHERE SCHED_NAME = 'PentahoQuartzScheduler'" ) ) {
      r.next();
      return r.getInt( 1 );
    }
  }

  @Test
  public void aServerOnItsOwnStoreIsNotChecked() throws Exception {
    Properties p = new Properties();
    p.put( SharedStoreChecks.INSTANCE_ID, "1" ); // the shipped settings
    assertNull( SharedStoreChecks.check( p, keepAlive, System.currentTimeMillis() ) );
    assertEquals( "nothing is written to a store that isn't shared", 0, locks() );
  }

  @Test
  public void theShippedInstanceIdIsRefusedOnASharedStore() {
    assertNotNull( SharedStoreChecks.settingsProblem( clustered( "1" ), SERVER_URL ) );
    assertNotNull( SharedStoreChecks.settingsProblem( clustered( "" ), SERVER_URL ) );
    assertNull( SharedStoreChecks.settingsProblem( clustered( "AUTO" ), SERVER_URL ) );
    assertNull( SharedStoreChecks.settingsProblem( clustered( "helix-a" ), SERVER_URL ) );
  }

  @Test
  public void embeddedDatabasesAreRefusedOnASharedStore() {
    assertNotNull( SharedStoreChecks.settingsProblem( clustered( "a" ), "jdbc:h2:../../pentaho-solutions/quartz/quartz" ) );
    assertNotNull( SharedStoreChecks.settingsProblem( clustered( "a" ), "jdbc:h2:mem:x" ) );
    assertNotNull( SharedStoreChecks.settingsProblem( clustered( "a" ), "jdbc:hsqldb:hsql://localhost/quartz" ) );
    assertNull( SharedStoreChecks.settingsProblem( clustered( "a" ), "jdbc:h2:tcp://db.example/quartz" ) );
    assertNull( SharedStoreChecks.settingsProblem( clustered( "a" ), "jdbc:mysql://db.example/quartz" ) );
  }

  @Test
  public void anIdAnotherServerJustCheckedInWithIsRefused() throws Exception {
    long now = System.currentTimeMillis();
    try ( Statement s = keepAlive.createStatement() ) {
      s.execute( "INSERT INTO QRTZ6_SCHEDULER_STATE VALUES ('PentahoQuartzScheduler', 'helix-a', " + ( now - 3_000 )
        + ", 7500)" );
      s.execute( "INSERT INTO QRTZ6_SCHEDULER_STATE VALUES ('PentahoQuartzScheduler', 'helix-b', " + ( now - 60_000 )
        + ", 7500)" );
    }
    String refused = SharedStoreChecks.storeProblem( clustered( "helix-a" ), keepAlive, now );
    assertNotNull( refused );
    assertTrue( refused, refused.contains( "helix-a" ) );
    assertEquals( "nothing is written when refused", 0, locks() );
    // a server restarting after a stop: its own old check-in is long past
    assertNull( SharedStoreChecks.storeProblem( clustered( "helix-b" ), keepAlive, now ) );
    assertNull( SharedStoreChecks.storeProblem( clustered( "AUTO" ), keepAlive, now ) );
    assertEquals( 5, locks() );
  }

  @Test
  public void theWholeCheckRefusesTheTestsEmbeddedStore() throws Exception {
    String refused = SharedStoreChecks.check( clustered( "a" ), keepAlive, System.currentTimeMillis() );
    assertNotNull( refused );
    assertTrue( refused, refused.contains( "embedded" ) );
  }

  @Test
  public void missingLockRowsAreAddedOnce() throws Exception {
    assertEquals( 5, SharedStoreChecks.addMissingLocks( keepAlive, "QRTZ6_", "PentahoQuartzScheduler" ) );
    assertEquals( 0, SharedStoreChecks.addMissingLocks( keepAlive, "QRTZ6_", "PentahoQuartzScheduler" ) );
    assertEquals( 5, locks() );
  }

  /** Spike CWBA-600: three servers starting together on a store without lock rows; 2 of 3 failed in 5 of 5 trials. */
  @Test
  public void threeServersAddingTheLockRowsTogetherAllSucceed() throws Exception {
    int servers = 3;
    CyclicBarrier together = new CyclicBarrier( servers );
    ExecutorService pool = Executors.newFixedThreadPool( servers );
    try {
      List<Future<Integer>> added = new ArrayList<>();
      for ( int i = 0; i < servers; i++ ) {
        Callable<Integer> server = () -> {
          try ( Connection c = DriverManager.getConnection( url ) ) {
            together.await();
            return SharedStoreChecks.addMissingLocks( c, "QRTZ6_", "PentahoQuartzScheduler" );
          }
        };
        added.add( pool.submit( server ) );
      }
      int total = 0;
      for ( Future<Integer> f : added ) {
        total += f.get(); // throws if a server failed
      }
      assertEquals( 5, total );
      assertEquals( 5, locks() );
    } finally {
      pool.shutdownNow();
    }
  }
}
