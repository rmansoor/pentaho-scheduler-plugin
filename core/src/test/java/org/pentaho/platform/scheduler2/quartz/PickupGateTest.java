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

import org.junit.Test;

import java.util.ArrayList;
import java.util.List;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

/** CWBA-601/690: several checks holding one scheduler. */
public class PickupGateTest {

  private final List<String> calls = new ArrayList<>();
  private boolean pickingUp = true;

  private final ClockCheck.Runs scheduler = new ClockCheck.Runs() {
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

  @Test
  public void runsResumeOnlyWhenEveryReasonIsGone() throws Exception {
    PickupGate gate = new PickupGate( scheduler );
    ClockCheck.Runs clock = gate.forReason( "clock" );
    ClockCheck.Runs version = gate.forReason( "version" );
    clock.stopPickingUp();
    assertTrue( "the version check still sees it as running but for the clock", version.isPickingUp() );
    version.stopPickingUp();
    assertFalse( clock.isPickingUp() );
    clock.resumePickingUp();
    assertEquals( List.of( "stop" ), calls );
    version.resumePickingUp();
    assertEquals( List.of( "stop", "resume" ), calls );
  }

  @Test
  public void anAdministratorsPauseIsKept() throws Exception {
    pickingUp = false;
    PickupGate gate = new PickupGate( scheduler );
    ClockCheck.Runs clock = gate.forReason( "clock" );
    assertFalse( clock.isPickingUp() );
    clock.resumePickingUp();
    assertTrue( calls.isEmpty() );
  }

  @Test
  public void atStartUpAHeldSchedulerIsStartedWhenTheLastReasonGoes() throws Exception {
    pickingUp = false; // not started yet
    PickupGate gate = new PickupGate( scheduler );
    gate.beforeStart();
    ClockCheck.Runs version = gate.forReason( "version" );
    assertTrue( version.isPickingUp() );
    version.stopPickingUp();
    assertFalse( gate.startIfFree() );
    assertTrue( calls.isEmpty() );
    version.resumePickingUp();
    assertEquals( List.of( "resume" ), calls );
  }

  @Test
  public void atStartUpWithNothingHoldingItTheCallerStartsIt() {
    pickingUp = false;
    PickupGate gate = new PickupGate( scheduler );
    gate.beforeStart();
    assertTrue( gate.startIfFree() );
  }
}
