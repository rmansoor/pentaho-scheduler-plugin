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

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.Statement;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicLong;

import org.junit.Before;
import org.junit.Test;

/** Run-now idempotency keys (CWBA-614): in a shared store (H2) as two servers see it, and in memory. */
public class RunNowKeysTest {

  private static final long T0 = 1_798_000_000_000L;
  private final AtomicLong now = new AtomicLong( T0 );
  private String url;
  private RunNowKeys a;
  private RunNowKeys b;

  @Before
  public void setUp() {
    url = "jdbc:h2:mem:cwba614-" + UUID.randomUUID() + ";DB_CLOSE_DELAY=-1";
    a = new RunNowKeys( () -> DriverManager.getConnection( url ), "QRTZ6_", "PentahoQuartzScheduler", now::get );
    b = new RunNowKeys( () -> DriverManager.getConnection( url ), "QRTZ6_", "PentahoQuartzScheduler", now::get );
  }

  @Test
  public void aKeyRunsOnceAcrossServers() throws Exception {
    assertNull( a.claim( "suzy", "k-1", "job-1" ) );
    now.addAndGet( 5_000 );
    RunNowKeys.First again = b.claim( "suzy", "k-1", "job-1" );
    assertNotNull( again );
    assertTrue( again.sameSchedule );
    assertEquals( T0, again.at );
  }

  @Test
  public void theSameKeyForAnotherScheduleIsNotTheSameRequest() throws Exception {
    assertNull( a.claim( "suzy", "k-1", "job-1" ) );
    assertFalse( b.claim( "suzy", "k-1", "job-2" ).sameSchedule );
  }

  @Test
  public void peoplesKeysNeverMeet() throws Exception {
    assertNull( a.claim( "suzy", "k-1", "job-1" ) );
    assertNull( b.claim( "tiffany", "k-1", "job-1" ) );
  }

  @Test
  public void aKeyIsRememberedForADay() throws Exception {
    assertNull( a.claim( "suzy", "k-1", "job-1" ) );
    now.addAndGet( RunNowKeys.KEEP_MS - 1 );
    assertNotNull( b.claim( "suzy", "k-1", "job-1" ) );
    now.addAndGet( 2 );
    assertNull( b.claim( "suzy", "k-1", "job-1" ) );
    assertNotNull( a.claim( "suzy", "k-1", "job-1" ) );
  }

  @Test
  public void aReleasedKeyCanBeUsedAgain() throws Exception {
    assertNull( a.claim( "suzy", "k-1", "job-1" ) );
    b.release( "suzy", "k-1" );
    assertNull( a.claim( "suzy", "k-1", "job-1" ) );
  }

  @Test
  public void onlyHashesAreKept() throws Exception {
    a.claim( "suzy", "secret-looking-key", "suzy\tMy schedule\t1" );
    try ( Connection c = DriverManager.getConnection( url ); Statement s = c.createStatement();
          ResultSet r = s.executeQuery( "SELECT KEY_HASH, USER_NAME, JOB_HASH FROM QRTZ6_HELIX_RUN_NOW" ) ) {
      assertTrue( r.next() );
      assertEquals( RunNowKeys.hash( "suzy", "secret-looking-key" ), r.getString( 1 ) );
      assertEquals( "suzy", r.getString( 2 ) );
      assertEquals( 64, r.getString( 3 ).length() );
      assertFalse( r.getString( 3 ).contains( "schedule" ) );
      assertFalse( r.next() );
    }
  }

  @Test
  public void oldKeysAreDropped() throws Exception {
    a.claim( "suzy", "k-1", "job-1" );
    now.addAndGet( RunNowKeys.KEEP_MS + RunNowKeys.PURGE_EVERY_MS + 1 );
    b.claim( "suzy", "k-2", "job-1" );
    try ( Connection c = DriverManager.getConnection( url ); Statement s = c.createStatement();
          ResultSet r = s.executeQuery( "SELECT COUNT(*) FROM QRTZ6_HELIX_RUN_NOW" ) ) {
      r.next();
      assertEquals( 1, r.getInt( 1 ) );
    }
  }

  @Test
  public void withoutAStoreKeysAreKeptInMemory() throws Exception {
    RunNowKeys m = new RunNowKeys( null, null, null, now::get );
    assertNull( m.claim( "suzy", "k-1", "job-1" ) );
    assertTrue( m.claim( "suzy", "k-1", "job-1" ).sameSchedule );
    assertFalse( m.claim( "suzy", "k-1", "job-2" ).sameSchedule );
    m.release( "suzy", "k-1" );
    assertNull( m.claim( "suzy", "k-1", "job-1" ) );
    now.addAndGet( RunNowKeys.KEEP_MS + 1 );
    assertNull( m.claim( "suzy", "k-1", "job-1" ) );
  }

  @Test
  public void keysAreShortVisibleText() {
    assertTrue( RunNowKeys.wellFormed( "2026-12-22T10:00:00Z/nightly-load" ) );
    assertFalse( RunNowKeys.wellFormed( "" ) );
    assertFalse( RunNowKeys.wellFormed( null ) );
    assertFalse( RunNowKeys.wellFormed( "has space" ) );
    assertFalse( RunNowKeys.wellFormed( "line\nbreak" ) );
    assertFalse( RunNowKeys.wellFormed( "é" ) );
    assertTrue( RunNowKeys.wellFormed( "x".repeat( RunNowKeys.MAX_KEY ) ) );
    assertFalse( RunNowKeys.wellFormed( "x".repeat( RunNowKeys.MAX_KEY + 1 ) ) );
  }
}
