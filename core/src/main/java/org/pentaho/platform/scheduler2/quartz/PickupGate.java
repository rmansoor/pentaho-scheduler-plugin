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

import java.util.LinkedHashSet;
import java.util.Set;

/**
 * Lets several checks stop this server picking up scheduled runs, each for its own reason (its clock, CWBA-690;
 * a newer plugin version elsewhere, CWBA-601). Runs are picked up again only when no reason is left, and only if the
 * gate stopped them: a server its administrator paused stays paused.
 */
public class PickupGate {

  private final ClockCheck.Runs scheduler;
  private final Set<String> reasons = new LinkedHashSet<>();
  /** Whether the gate, not an administrator, is why runs aren't picked up. */
  private boolean stoppedByGate;

  public PickupGate( ClockCheck.Runs scheduler ) {
    this.scheduler = scheduler;
  }

  /** Before the scheduler is started: the checks see it as picking up and may hold it; see {@link #startIfFree()}. */
  public synchronized void beforeStart() {
    stoppedByGate = true;
  }

  /** After the start-up checks: whether nothing holds the scheduler, in which case the caller starts it. */
  public synchronized boolean startIfFree() {
    if ( reasons.isEmpty() ) {
      stoppedByGate = false;
      return true;
    }
    return false;
  }

  public synchronized Set<String> reasons() {
    return new LinkedHashSet<>( reasons );
  }

  /** The view one check uses: "picking up" means "would be, but for this reason". */
  public ClockCheck.Runs forReason( String reason ) {
    return new ClockCheck.Runs() {
      @Override public boolean isPickingUp() throws Exception {
        synchronized ( PickupGate.this ) {
          return !reasons.contains( reason ) && ( stoppedByGate || scheduler.isPickingUp() );
        }
      }

      @Override public void stopPickingUp() throws Exception {
        synchronized ( PickupGate.this ) {
          reasons.add( reason );
          if ( !stoppedByGate && scheduler.isPickingUp() ) {
            scheduler.stopPickingUp();
            stoppedByGate = true;
          }
        }
      }

      @Override public void resumePickingUp() throws Exception {
        synchronized ( PickupGate.this ) {
          reasons.remove( reason );
          if ( reasons.isEmpty() && stoppedByGate ) {
            stoppedByGate = false;
            scheduler.resumePickingUp();
          }
        }
      }
    };
  }
}
