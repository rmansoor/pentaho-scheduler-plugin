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
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.Date;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;

import org.junit.Before;
import org.junit.Test;
import org.pentaho.platform.scheduler2.quartz.jobdata.JobDataFormat;
import org.quartz.JobBuilder;
import org.quartz.JobDataMap;
import org.quartz.JobDetail;
import org.quartz.JobExecutionContext;
import org.quartz.JobKey;
import org.quartz.impl.jdbcjobstore.JobStoreTX;

/** The run queue on one schedule store (H2, Quartz's own tables) shared by three servers. */
public class RunQueueTest {

  private static final String SCHED = "PentahoQuartzScheduler";
  private static final long T0 = 1_798_000_000_000L;
  private String url;
  private final AtomicLong now = new AtomicLong( T0 );
  private RunQueue a;
  private RunQueue b;
  private RunQueue c;

  @Before
  public void setUp() throws Exception {
    url = "jdbc:h2:mem:cwba612-" + UUID.randomUUID() + ";DB_CLOSE_DELAY=-1";
    String ddl;
    try ( InputStream in = JobStoreTX.class.getResourceAsStream( "/org/quartz/impl/jdbcjobstore/tables_h2.sql" ) ) {
      ddl = new String( in.readAllBytes(), StandardCharsets.UTF_8 );
    }
    try ( Connection con = DriverManager.getConnection( url ); Statement s = con.createStatement() ) {
      StringBuilder clean = new StringBuilder();
      for ( String line : ddl.split( "\n" ) ) {
        if ( !line.trim().startsWith( "--" ) ) {
          clean.append( line ).append( '\n' );
        }
      }
      for ( String stmt : clean.toString().split( ";" ) ) {
        if ( !stmt.isBlank() && !stmt.trim().toUpperCase().startsWith( "COMMIT" ) ) {
          s.execute( stmt.replace( "QRTZ_", "QRTZ6_" ).replace( " IMAGE", " BLOB" ) );
        }
      }
    }
    a = queue( "a", 2 );
    b = queue( "b", 2 );
    c = queue( "c", 2 );
    for ( RunQueue q : new RunQueue[] { a, b, c } ) {
      q.setRunner( run -> true );
      q.heartbeat( now.get() );
    }
  }

  private RunQueue queue( String server, int slots ) {
    return new RunQueue( () -> DriverManager.getConnection( url ), "QRTZ6_", SCHED, server, () -> slots, () -> 2,
      now::get );
  }

  private static JobKey job( String owner, String name ) {
    return new JobKey( owner + "\t" + name + "\t1", owner );
  }

  /** A run Quartz fired for {@code job}, due at {@code due}, owned by the job's group. */
  static JobExecutionContext fired( JobKey job, long due ) {
    JobDataMap data = new JobDataMap();
    data.put( QuartzScheduler.RESERVEDMAPKEY_ACTIONUSER, job.getGroup() );
    data.put( QuartzScheduler.RESERVEDMAPKEY_ACTIONID, "studio.report" );
    data.put( "output", "/home/" + job.getGroup() + "/out" );
    JobDetail detail = JobBuilder.newJob( BlockingQuartzJob.class ).withIdentity( job ).usingJobData( data ).build();
    JobExecutionContext context = mock( JobExecutionContext.class );
    when( context.getJobDetail() ).thenReturn( detail );
    when( context.getMergedJobDataMap() ).thenReturn( data );
    when( context.getScheduledFireTime() ).thenReturn( new Date( due ) );
    when( context.isRecovering() ).thenReturn( false );
    return context;
  }

  private static String id( RunQueue.Claimed r ) {
    return r.job + "@" + r.due;
  }

  @Test
  public void runsSpreadOverTheLeastBusyServersAndOnePersonHasAtMostTwoGoingAcrossAllOfThem() throws Exception {
    for ( int i = 0; i < 4; i++ ) {
      assertTrue( a.enqueue( fired( job( "ann", "r" + i ), T0 + i ), "ann" ) );
    }
    assertTrue( b.enqueue( fired( job( "bob", "r0" ), T0 + 10 ), "bob" ) );
    assertTrue( c.enqueue( fired( job( "bob", "r1" ), T0 + 11 ), "bob" ) );

    Set<String> taken = new HashSet<>();
    RunQueue.Claimed annOnA = a.claim();
    assertEquals( "ann", annOnA.owner );
    taken.add( id( annOnA ) );
    assertNull( "b and c are less busy", a.claim() );
    RunQueue.Claimed annOnB = b.claim();
    assertEquals( "ann", annOnB.owner );
    taken.add( id( annOnB ) );
    RunQueue.Claimed r = c.claim();
    assertEquals( "ann has two going: bob's turn", "bob", r.owner );
    taken.add( id( r ) );
    r = a.claim();
    assertEquals( "bob", r.owner );
    taken.add( id( r ) );
    assertNull( "only ann's runs are left, and she has two going", b.claim() );
    assertNull( c.claim() );
    assertEquals( "each run taken once", 4, taken.size() );

    List<RunQueue.Waiting> waiting = a.waiting( job( "ann", "r2" ) );
    assertEquals( 1, waiting.size() );
    assertEquals( "owner:2", waiting.get( 0 ).reason );

    // one of ann's runs ends on b: b is now the least busy, and ann has a free place
    b.runClaimed( annOnB );
    assertNull( "a is busier than b", a.claim() );
    r = b.claim();
    assertEquals( "ann", r.owner );
    assertEquals( T0 + 2, r.due );
    assertNull( "waits no more", a.waiting( job( "ann", "r2" ) ).isEmpty() ? null : "still waiting" );
  }

  @Test
  public void aServerRunsNoMoreThanItsSlots() throws Exception {
    RunQueue one = queue( "solo", 1 );
    one.setRunner( run -> true );
    try ( Connection con = DriverManager.getConnection( url ); Statement s = con.createStatement() ) {
      s.execute( "DELETE FROM QRTZ6_HELIX_RUN_SERVERS" );
    }
    one.heartbeat( now.get() );
    one.enqueue( fired( job( "ann", "x" ), T0 ), "ann" );
    one.enqueue( fired( job( "bob", "y" ), T0 + 1 ), "bob" );
    assertNotNull( one.claim() );
    assertNull( "one slot", one.claim() );
  }

  @Test
  public void eachDueTimeIsQueuedOnceAndASchedulesRunsNeverOverlap() throws Exception {
    JobKey j = job( "ann", "daily" );
    assertTrue( a.enqueue( fired( j, T0 ), "ann" ) );
    assertTrue( "the same due time again (fired again after a server stopped)", b.enqueue( fired( j, T0 ), "ann" ) );
    assertTrue( a.enqueue( fired( j, T0 + 60_000 ), "ann" ) );
    RunQueue.Claimed first = a.claim();
    assertEquals( T0, first.due );
    assertNull( "its earlier run is still going", b.claim() );
    assertNull( c.claim() );
    a.runClaimed( first );
    assertEquals( RunQueue.DONE, a.state( j, T0 ) );
    RunQueue.Claimed second = b.claim();
    assertEquals( T0 + 60_000, second.due );
  }

  @Test
  public void theRowHoldsTheRunsOwnDataReadOnlyThroughTheJsonReader() throws Exception {
    JobKey j = job( "ann", "daily" );
    a.enqueue( fired( j, T0 ), "ann" );
    RunQueue.Claimed r = a.claim();
    assertTrue( JobDataFormat.isJson( r.data ) );
    JobDataMap data = (JobDataMap) JobDataFormat.read( r.data );
    assertEquals( fired( j, T0 ).getMergedJobDataMap().getWrappedMap(), data.getWrappedMap() );
    assertEquals( BlockingQuartzJob.class.getName(), r.jobClass );
    a.runClaimed( r );
    try ( Connection con = DriverManager.getConnection( url ); Statement s = con.createStatement();
          java.sql.ResultSet rs = s.executeQuery( "SELECT DATA FROM QRTZ6_HELIX_RUN_QUEUE" ) ) {
      rs.next();
      assertNull( "a finished run keeps no data", rs.getBytes( 1 ) );
    }
  }

  @Test
  public void theRunsOfAStoppedServerRunAgainOnceElsewhere() throws Exception {
    JobKey j = job( "ann", "daily" );
    a.enqueue( fired( j, T0 ), "ann" );
    RunQueue.Claimed r = a.claim();
    assertEquals( RunQueue.RUNNING, a.state( j, T0 ) );

    now.addAndGet( RunQueue.DEAD_MS + 1_000 ); // a stops; b and c go on
    b.heartbeat( now.get() );
    c.heartbeat( now.get() );
    assertEquals( 1, b.requeueDead() );
    assertEquals( "moved once", 0, c.requeueDead() );
    assertEquals( RunQueue.QUEUED, b.state( j, T0 ) );

    List<String> ran = new ArrayList<>();
    b.setRunner( run -> ran.add( run.interruptedOn ) );
    RunQueue.Claimed again = b.claim();
    assertEquals( "a", again.interruptedOn );
    b.runClaimed( again );
    assertEquals( List.of( "a" ), ran );
    assertEquals( RunQueue.DONE, b.state( j, T0 ) );
    assertNull( c.claim() );
    assertNotNull( r );
  }

  @Test
  public void aRunThatHadFinishedIsNotRunAgain() throws Exception {
    JobKey j = job( "ann", "daily" );
    a.enqueue( fired( j, T0 ), "ann" );
    AtomicInteger ran = new AtomicInteger();
    a.setRunner( run -> ran.incrementAndGet() > 0 );
    a.setFinished( ( job, due ) -> true );
    a.runClaimed( a.claim() );
    assertEquals( 0, ran.get() );
    assertEquals( RunQueue.DONE, a.state( j, T0 ) );
  }

  @Test
  public void aRunCutOffThreeTimesFails() throws Exception {
    JobKey j = job( "ann", "heavy" );
    a.enqueue( fired( j, T0 ), "ann" );
    RunQueue[] servers = { a, b, c };
    for ( int i = 0; i < RunQueue.MAX_ATTEMPTS; i++ ) {
      RunQueue on = servers[ i ];
      for ( RunQueue q : servers ) {
        q.heartbeat( now.get() );
      }
      assertNotNull( "attempt " + i, on.claim() );
      now.addAndGet( RunQueue.DEAD_MS + 1_000 );
      RunQueue other = servers[ ( i + 1 ) % 3 ];
      other.heartbeat( now.get() );
      assertEquals( 1, other.requeueDead() );
    }
    assertEquals( RunQueue.FAILED, a.state( j, T0 ) );
  }

  @Test
  public void aFailedRunIsRecordedAsFailedAndNotRunAgain() throws Exception {
    JobKey j = job( "ann", "daily" );
    a.enqueue( fired( j, T0 ), "ann" );
    a.setRunner( run -> false );
    a.runClaimed( a.claim() );
    assertEquals( RunQueue.FAILED, a.state( j, T0 ) );
    assertNull( b.claim() );
    a.setRunner( run -> {
      throw new IllegalStateException( "no such user" );
    } );
    a.enqueue( fired( j, T0 + 1 ), "ann" );
    a.runClaimed( a.claim() );
    assertEquals( RunQueue.FAILED, a.state( j, T0 + 1 ) );
    assertNull( b.claim() );
  }

  @Test
  public void deletingASchedulDropsItsWaitingRunsButNotItsRunningOne() throws Exception {
    JobKey j = job( "ann", "daily" );
    a.enqueue( fired( j, T0 ), "ann" );
    a.enqueue( fired( j, T0 + 1 ), "ann" );
    a.claim();
    a.dropQueued( j );
    assertEquals( RunQueue.RUNNING, a.state( j, T0 ) );
    assertNull( a.state( j, T0 + 1 ) );
  }

  @Test
  public void aServerThatDoesntTakeRunsTakesNoneAndIsNotCounted() throws Exception {
    a.setMayClaim( () -> false );
    a.heartbeat( now.get() );
    a.enqueue( fired( job( "ann", "x" ), T0 ), "ann" );
    assertNull( a.claim() );
    assertNotNull( "b isn't held back by a", b.claim() );
  }

  @Test
  public void aServersOwnRunsFromBeforeItRestartedGoBackInTheQueue() throws Exception {
    JobKey j = job( "ann", "daily" );
    a.enqueue( fired( j, T0 ), "ann" );
    assertNotNull( a.claim() );
    now.addAndGet( 1_000 );
    RunQueue restarted = queue( "a", 2 );
    restarted.start();
    try {
      assertEquals( RunQueue.QUEUED, restarted.state( j, T0 ) );
    } finally {
      restarted.stop();
    }
    assertFalse( restarted.runningHere().contains( j.toString() ) );
  }
}
