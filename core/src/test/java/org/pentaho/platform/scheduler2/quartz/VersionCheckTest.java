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
import java.sql.Statement;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

/** CWBA-601: servers sharing a schedule store compare scheduler plugin versions. */
public class VersionCheckTest {

  private JdbcDataSource ds;
  private Connection keepAlive;
  private long now = 1_000_000_000L;

  /** One server's scheduler, as the check sees it. */
  private static final class Server implements ClockCheck.Runs {
    final List<String> calls = new ArrayList<>();
    boolean pickingUp = true;

    @Override public boolean isPickingUp() {
      return pickingUp;
    }

    @Override public void stopPickingUp() {
      calls.add( "stop" );
      pickingUp = false;
    }

    @Override public void resumePickingUp() {
      calls.add( "resume" );
      pickingUp = true;
    }
  }

  @Before
  public void setUp() throws Exception {
    ds = new JdbcDataSource();
    ds.setURL( "jdbc:h2:mem:cwba601v-" + UUID.randomUUID() + ";DB_CLOSE_DELAY=-1" );
    keepAlive = ds.getConnection();
    try ( Statement s = keepAlive.createStatement() ) {
      s.execute( "CREATE TABLE QRTZ6_SCHEDULER_STATE (SCHED_NAME VARCHAR(120) NOT NULL, INSTANCE_NAME VARCHAR(200) NOT"
        + " NULL, LAST_CHECKIN_TIME BIGINT NOT NULL, CHECKIN_INTERVAL BIGINT NOT NULL,"
        + " PRIMARY KEY (SCHED_NAME, INSTANCE_NAME))" );
    }
  }

  @After
  public void tearDown() throws Exception {
    keepAlive.close();
  }

  private void checkIn( String id, long at ) throws Exception {
    try ( Statement s = keepAlive.createStatement() ) {
      s.execute( "MERGE INTO QRTZ6_SCHEDULER_STATE KEY (SCHED_NAME, INSTANCE_NAME) VALUES ('PentahoQuartzScheduler', '"
        + id + "', " + at + ", 7500)" );
    }
  }

  private VersionCheck server( String id, String version, String build ) {
    return new VersionCheck( ds, "QRTZ6_", "PentahoQuartzScheduler", 7_500, () -> id,
      new VersionCheck.Version( version, build ), () -> now );
  }

  private static VersionCheck.Version v( String version, String build ) {
    return new VersionCheck.Version( version, build );
  }

  @Test
  public void versionsAreOrderedNewestLast() {
    assertTrue( v( "11.1.0.0-SNAPSHOT", "" ).compareTo( v( "11.1.0.0", "" ) ) < 0 );
    assertTrue( v( "11.1.0.0", "" ).compareTo( v( "11.1.0.1", "" ) ) < 0 );
    assertTrue( v( "11.1.0.9", "" ).compareTo( v( "11.1.0.10", "" ) ) < 0 );
    assertTrue( v( "11.1.0.0-SNAPSHOT", "20261222040000" ).compareTo( v( "11.1.0.0-SNAPSHOT", "20261222050000" ) ) < 0 );
    assertTrue( "unknown is oldest", v( "", "" ).compareTo( v( "0.1.0", "" ) ) < 0 );
    assertEquals( v( "11.1.0.0", "1" ), v( "11.1.0.0", "1" ) );
  }

  @Test
  public void theBuildWritesThisPluginsVersion() {
    VersionCheck.Version mine = VersionCheck.thisPlugin();
    assertFalse( "filtered by the build: " + mine, mine.version.isEmpty() || mine.version.startsWith( "${" ) );
    assertFalse( mine.build.isEmpty() || mine.build.startsWith( "${" ) );
  }

  @Test
  public void sameVersionsAllPickUp() throws Exception {
    VersionCheck a = server( "a", "11.1.0.0", "1" );
    VersionCheck b = server( "b", "11.1.0.0", "1" );
    Server sa = new Server();
    Server sb = new Server();
    checkIn( "a", now );
    checkIn( "b", now );
    assertFalse( a.check( sa ) );
    assertFalse( b.check( sb ) );
    assertFalse( a.check( sa ) );
    assertTrue( sa.calls.isEmpty() && sb.calls.isEmpty() );
    assertEquals( 1, a.others().size() );
  }

  @Test
  public void duringAnUpgradeOnlyTheNewestPickUpUntilTheOthersAreUpgraded() throws Exception {
    VersionCheck old1 = server( "old1", "11.1.0.0", "1" );
    VersionCheck old2 = server( "old2", "11.1.0.0", "1" );
    Server s1 = new Server();
    Server s2 = new Server();
    checkIn( "old1", now );
    checkIn( "old2", now );
    old1.check( s1 );
    old2.check( s2 );

    VersionCheck upgraded = server( "new", "11.1.0.1", "2" );
    Server sn = new Server();
    checkIn( "new", now );
    assertFalse( "the newest keeps running", upgraded.check( sn ) );
    assertTrue( old1.check( s1 ) );
    assertTrue( old2.check( s2 ) );
    assertEquals( List.of( "stop" ), s1.calls );
    assertTrue( sn.calls.isEmpty() );
    assertTrue( old1.check( s1 ) );
    assertEquals( "stopped once", List.of( "stop" ), s1.calls );

    // old1 is upgraded to the same build and restarts with the same id
    VersionCheck old1Upgraded = server( "old1", "11.1.0.1", "2" );
    Server s1b = new Server();
    assertFalse( old1Upgraded.check( s1b ) );
    assertTrue( s1b.calls.isEmpty() );
    assertTrue( "old2 still waits", old2.check( s2 ) );
  }

  @Test
  public void whenTheNewerServersStopTheOlderOnesPickUpAgain() throws Exception {
    VersionCheck old = server( "old", "11.1.0.0", "1" );
    VersionCheck newer = server( "new", "11.1.0.1", "1" );
    Server so = new Server();
    checkIn( "old", now );
    checkIn( "new", now );
    newer.check( new Server() );
    assertTrue( old.check( so ) );

    now += 60_000; // "new" stopped checking in
    checkIn( "old", now );
    assertFalse( old.check( so ) );
    assertEquals( List.of( "stop", "resume" ), so.calls );
  }

  @Test
  public void aNewerServerThatStoppedLongAgoHoldsNobody() throws Exception {
    VersionCheck newer = server( "new", "11.1.0.1", "1" );
    checkIn( "new", now );
    newer.check( new Server() );
    now += 3_600_000;
    VersionCheck old = server( "old", "11.1.0.0", "1" );
    checkIn( "old", now );
    Server so = new Server();
    assertFalse( old.check( so ) );
    assertTrue( so.calls.isEmpty() );
  }

  @Test
  public void anAdministratorsPauseIsKept() throws Exception {
    VersionCheck old = server( "old", "11.1.0.0", "1" );
    VersionCheck newer = server( "new", "11.1.0.1", "1" );
    checkIn( "old", now );
    checkIn( "new", now );
    newer.check( new Server() );
    Server underlying = new Server();
    underlying.pickingUp = false; // paused on purpose
    PickupGate gate = new PickupGate( underlying );
    old.check( gate.forReason( VersionCheck.REASON ) );
    now += 60_000;
    checkIn( "old", now );
    old.check( gate.forReason( VersionCheck.REASON ) );
    assertTrue( "nothing stopped or resumed: " + underlying.calls, underlying.calls.isEmpty() );
  }
}
