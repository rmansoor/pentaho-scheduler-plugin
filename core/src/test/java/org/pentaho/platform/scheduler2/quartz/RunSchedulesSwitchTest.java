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
import static org.junit.Assert.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.util.ArrayList;
import java.util.List;
import java.util.Properties;

import org.junit.Test;
import org.pentaho.platform.api.scheduler2.IScheduler;

/** CWBA-603: the "runs schedules here" switch. */
public class RunSchedulesSwitchTest {

  private static Properties props( String... kv ) {
    Properties p = new Properties();
    for ( int i = 0; i < kv.length; i += 2 ) {
      p.setProperty( kv[ i ], kv[ i + 1 ] );
    }
    return p;
  }

  @Test
  public void runsSchedulesUnlessSetToFalse() {
    assertTrue( RunSchedulesSwitch.runsSchedules( props(), props() ) );
    assertTrue( RunSchedulesSwitch.runsSchedules( null, props() ) );
    assertTrue( RunSchedulesSwitch.runsSchedules( props( "scheduler.runSchedules", "true" ), props() ) );
    assertFalse( RunSchedulesSwitch.runsSchedules( props( "scheduler.runSchedules", " FALSE " ), props() ) );
    // a typo never silently stops a server
    assertTrue( RunSchedulesSwitch.runsSchedules( props( "scheduler.runSchedules", "flase" ), props() ) );
  }

  @Test
  public void theJvmOptionWinsOverTheFile() {
    assertFalse( RunSchedulesSwitch.runsSchedules( props( "scheduler.runSchedules", "true" ),
      props( "helix.scheduler.runSchedules", "false" ) ) );
    assertTrue( RunSchedulesSwitch.runsSchedules( props( "scheduler.runSchedules", "false" ),
      props( "helix.scheduler.runSchedules", "true" ) ) );
  }

  /** A server held by the switch is never started, even when a pause for all servers ends or the clock is fine. */
  @Test
  public void theSwitchHoldsTheServerForGood() throws Exception {
    List<String> calls = new ArrayList<>();
    boolean[] pickingUp = { false };
    ClockCheck.Runs scheduler = new ClockCheck.Runs() {
      @Override public boolean isPickingUp() {
        return pickingUp[ 0 ];
      }

      @Override public void stopPickingUp() {
        calls.add( "stop" );
        pickingUp[ 0 ] = false;
      }

      @Override public void resumePickingUp() {
        calls.add( "resume" );
        pickingUp[ 0 ] = true;
      }
    };
    PickupGate gate = new PickupGate( scheduler );
    gate.beforeStart();
    gate.forReason( RunSchedulesSwitch.REASON ).stopPickingUp();
    ClockCheck.Runs pause = gate.forReason( ClusterPause.REASON );
    ClockCheck.Runs clock = gate.forReason( "clock" );

    assertFalse( gate.startIfFree() );
    pause.stopPickingUp();
    pause.resumePickingUp();
    clock.stopPickingUp();
    clock.resumePickingUp();

    assertTrue( calls.isEmpty() );
    assertFalse( pickingUp[ 0 ] );
    assertEquals( 1, gate.reasons().size() );
  }

  /** Users on a server that runs no schedules see the shared scheduler's state, not this server's standby. */
  @Test
  public void statusFollowsTheSharedScheduler() throws Exception {
    org.quartz.Scheduler quartz = mock( org.quartz.Scheduler.class );
    when( quartz.isInStandbyMode() ).thenReturn( true );
    ClusterPause pause = mock( ClusterPause.class );
    QuartzScheduler scheduler = new QuartzScheduler() {
      @Override
      public org.quartz.Scheduler getQuartzScheduler() {
        return quartz;
      }
    };
    scheduler.setClusterPause( pause );

    assertEquals( IScheduler.SchedulerStatus.PAUSED, scheduler.getStatus() ); // a held server that runs schedules
    scheduler.setRunsSchedules( false );
    assertEquals( IScheduler.SchedulerStatus.RUNNING, scheduler.getStatus() );
    when( pause.isPaused() ).thenReturn( true );
    assertEquals( IScheduler.SchedulerStatus.PAUSED, scheduler.getStatus() );
  }
}
