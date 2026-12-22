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
import org.junit.Before;
import org.junit.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Properties;
import java.util.UUID;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

/** CWBA-690: this server's clock compared with the shared schedule store's database clock. */
public class ClockCheckTest {

  private JdbcDataSource ds;
  /** How far this server's clock is moved from the real one, in ms (positive: ahead). */
  private long offset;
  private final List<String> calls = new ArrayList<>();
  private boolean pickingUp = true;

  private final ClockCheck.Runs runs = new ClockCheck.Runs() {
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
  };

  @org.junit.After
  public void tearDown() {
    SharedClockJobStore.setOffsetMs( 0 );
  }

  @Test
  public void theMeasuredDifferenceIsUsedForCheckIns() {
    offset = 20_000;
    check().check( runs );
    assertTrue( String.valueOf( SharedClockJobStore.offsetMs() ), Math.abs( SharedClockJobStore.offsetMs() + 20_000 ) < 1_000 );
    offset = 3_600_000; // a time-zone mistake changes nothing
    check().check( runs );
    assertTrue( Math.abs( SharedClockJobStore.offsetMs() + 20_000 ) < 1_000 );
  }

  @Before
  public void setUp() {
    ds = new JdbcDataSource();
    ds.setURL( "jdbc:h2:mem:cwba690-" + UUID.randomUUID() );
  }

  private ClockCheck check() {
    return new ClockCheck( ds, 5_000, 7_500, () -> System.currentTimeMillis() + offset );
  }

  @Test
  public void theDatabaseClockIsRead() {
    Long difference = check().measure();
    assertNotNull( difference );
    assertTrue( "same machine, same clock: " + difference, Math.abs( difference ) < 1_000 );
  }

  @Test
  public void aFewSecondsDoNoHarm() {
    ClockCheck c = check();
    offset = 3_000; // the spike's +3 s: no duplicates, no false take-overs
    assertEquals( ClockCheck.State.OK, c.check( runs ) );
    assertTrue( calls.isEmpty() );
  }

  @Test
  public void overTheWarningLimitIsLoggedButRunsContinue() {
    ClockCheck c = check();
    offset = 6_000;
    assertEquals( ClockCheck.State.WARN, c.check( runs ) );
    assertTrue( calls.isEmpty() );
  }

  @Test
  public void overTheCheckInIntervalStopsPickingUpUntilTheClockIsRight() {
    ClockCheck c = check();
    offset = 20_000; // the spike's +20 s: healthy servers declared dead, 56 extra runs
    assertEquals( ClockCheck.State.STOPPED, c.check( runs ) );
    assertEquals( List.of( "stop" ), calls );
    assertTrue( c.isStoppedByClock() );

    offset = -20_000; // behind counts too
    assertEquals( ClockCheck.State.STOPPED, c.check( runs ) );
    assertEquals( "stopped once", List.of( "stop" ), calls );

    offset = 6_000; // better, but not yet within the warning limit
    assertEquals( ClockCheck.State.STOPPED, c.check( runs ) );
    assertEquals( List.of( "stop" ), calls );

    offset = 1_000;
    assertEquals( ClockCheck.State.OK, c.check( runs ) );
    assertEquals( List.of( "stop", "resume" ), calls );
    assertTrue( !c.isStoppedByClock() );
  }

  @Test
  public void aServerPausedByItsAdministratorIsNotResumedByTheClockCheck() {
    ClockCheck c = check();
    pickingUp = false; // paused on purpose
    offset = 20_000;
    c.check( runs );
    offset = 0;
    c.check( runs );
    assertTrue( "nothing stopped or resumed: " + calls, calls.isEmpty() );
  }

  @Test
  public void aServerHeldAtStartUpStartsWhenTheClockIsRight() {
    ClockCheck c = check();
    pickingUp = false; // not started yet
    offset = 20_000;
    assertEquals( ClockCheck.State.STOPPED, c.check( runs ) );
    c.holdUntilInTime();
    offset = 0;
    c.check( runs );
    assertEquals( List.of( "resume" ), calls );
  }

  @Test
  public void hoursOffIsATimeZoneMistakeAndIsNotActedOn() {
    ClockCheck c = check();
    offset = 3_600_000;
    assertEquals( ClockCheck.State.UNKNOWN, c.check( runs ) );
    assertTrue( calls.isEmpty() );
  }

  @Test
  public void theSupportedDatabasesHaveAQueryAndOthersAreNotCompared() {
    for ( String product : new String[] { "PostgreSQL", "MySQL", "MariaDB", "Oracle", "Microsoft SQL Server", "H2" } ) {
      assertNotNull( product, ClockCheck.epochQuery( product ) );
    }
    assertNull( ClockCheck.epochQuery( "HSQL Database Engine" ) );
    assertNull( ClockCheck.epochQuery( null ) );
  }

  @Test
  public void onlyASharedStoreIsChecked() {
    Properties p = new Properties();
    assertNull( ClockCheck.forStore( ds, p ) );
    p.put( SharedStoreChecks.CLUSTERED, "true" );
    assertNotNull( ClockCheck.forStore( ds, p ) );
  }
}
