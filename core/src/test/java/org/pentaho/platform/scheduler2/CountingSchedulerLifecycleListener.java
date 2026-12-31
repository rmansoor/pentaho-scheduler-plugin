/* SPDX-FileCopyrightText: 2026 CrossWalk Data
 * SPDX-License-Identifier: LicenseRef-CrossWalk-Proprietary */

package org.pentaho.platform.scheduler2;

import org.pentaho.platform.api.engine.IPluginLifecycleListener;
import org.pentaho.platform.api.engine.PluginLifecycleException;

import java.util.concurrent.atomic.AtomicInteger;

/** Counts the calls it gets; the second one of a pair can be made to fail on unLoaded. */
public class CountingSchedulerLifecycleListener implements IPluginLifecycleListener {
  static final AtomicInteger INITS = new AtomicInteger();
  static final AtomicInteger UNLOADS = new AtomicInteger();
  private boolean failOnUnload;

  public CountingSchedulerLifecycleListener() {
  }

  public void setFailOnUnload( boolean failOnUnload ) {
    this.failOnUnload = failOnUnload;
  }

  @Override
  public void init() {
    INITS.incrementAndGet();
  }

  @Override
  public void loaded() {
  }

  @Override
  public void unLoaded() throws PluginLifecycleException {
    UNLOADS.incrementAndGet();
    if ( failOnUnload ) {
      throw new PluginLifecycleException( "unload failed on purpose" );
    }
  }
}
