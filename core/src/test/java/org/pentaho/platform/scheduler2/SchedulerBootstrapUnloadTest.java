/* SPDX-FileCopyrightText: 2026 CrossWalk Data
 * SPDX-License-Identifier: LicenseRef-CrossWalk-Proprietary */

package org.pentaho.platform.scheduler2;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.fail;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.pentaho.platform.api.engine.PluginLifecycleException;
import org.pentaho.platform.engine.core.system.PentahoSessionHolder;
import org.pentaho.platform.engine.core.system.PentahoSystem;
import org.pentaho.platform.engine.core.system.StandaloneSession;
import org.pentaho.platform.engine.core.system.objfac.StandaloneSpringPentahoObjectFactory;

/** CWBA-1380: the bootstrap listener unloads the scheduler's listeners, so the embedded Quartz scheduler shuts down. */
public class SchedulerBootstrapUnloadTest {

  @Before
  public void setup() {
    PentahoSystem.clearObjectFactory();
    CountingSchedulerLifecycleListener.INITS.set( 0 );
    CountingSchedulerLifecycleListener.UNLOADS.set( 0 );
    PentahoSessionHolder.setSession( new StandaloneSession() );
    StandaloneSpringPentahoObjectFactory factory = new StandaloneSpringPentahoObjectFactory();
    factory.init( "src/test/resources/unloadplugin.spring.xml", null );
    PentahoSystem.registerObjectFactory( factory );
  }

  @After
  public void tearDown() {
    PentahoSystem.clearObjectFactory();
    // the session of this thread would show in the MDC context other tests expect to be empty
    PentahoSessionHolder.removeSession();
  }

  @Test
  public void everyListenerIsUnloadedEvenWhenOneFails() {
    try {
      new SchedulerSpringBootstrapLifecycleListener().unLoaded();
      fail( "a failing listener is reported" );
    } catch ( PluginLifecycleException expected ) {
      // reported after every listener was asked
    }
    assertEquals( 2, CountingSchedulerLifecycleListener.UNLOADS.get() );
  }

  @Test
  public void anEmptyOrMissingListIsNothingToUnload() throws Exception {
    PentahoSystem.clearObjectFactory();
    StandaloneSpringPentahoObjectFactory factory = new StandaloneSpringPentahoObjectFactory();
    factory.init( "src/test/resources/emptyplugin.spring.xml", null );
    PentahoSystem.registerObjectFactory( factory );
    new SchedulerSpringBootstrapLifecycleListener().unLoaded();
    assertEquals( 0, CountingSchedulerLifecycleListener.UNLOADS.get() );
  }
}
