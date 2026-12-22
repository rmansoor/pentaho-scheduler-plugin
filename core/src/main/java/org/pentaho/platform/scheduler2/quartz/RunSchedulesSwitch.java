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

import java.util.Properties;

/**
 * CWBA-603: the per-server "runs schedules here" switch. With a shared schedule store, a server with
 * {@code scheduler.runSchedules=false} still creates, edits and lists schedules in the shared store, but never picks
 * up runs; the servers with {@code true} (the default) run them, with failover among themselves. It replaces pausing
 * the other servers' schedulers by hand.
 *
 * <p>Set it in this server's {@code quartz.properties}, or with the JVM option
 * {@code -Dhelix.scheduler.runSchedules=false}, which wins (handy when every server shares one copy of the file).
 * Without a shared store the switch is ignored: no other server would run this server's schedules.</p>
 */
public final class RunSchedulesSwitch {

  /** The key in {@code quartz.properties}. */
  public static final String PROPERTY = "scheduler.runSchedules";
  /** The JVM option; wins over the file. */
  public static final String SYSTEM_PROPERTY = "helix.scheduler.runSchedules";
  /** The {@link PickupGate} reason that holds a server set not to run schedules. */
  public static final String REASON = "runs no schedules";

  private RunSchedulesSwitch() {
  }

  /**
   * Whether this server runs schedules. Anything but {@code false} (any case, spaces ignored) means yes, so a typo
   * never silently stops a server.
   */
  public static boolean runsSchedules( Properties quartzProperties, Properties systemProperties ) {
    String value = systemProperties.getProperty( SYSTEM_PROPERTY );
    if ( value == null && quartzProperties != null ) {
      value = quartzProperties.getProperty( PROPERTY );
    }
    return value == null || !"false".equalsIgnoreCase( value.trim() );
  }
}
