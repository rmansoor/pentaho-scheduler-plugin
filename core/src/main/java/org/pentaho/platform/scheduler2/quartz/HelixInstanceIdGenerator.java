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

import java.net.InetAddress;
import java.net.UnknownHostException;

import org.quartz.SchedulerException;
import org.quartz.spi.InstanceIdGenerator;

/**
 * CWBA-603: the {@code instanceId = AUTO} generator for a shared schedule store. Quartz's own generator is the host
 * name plus the start time in milliseconds, so two servers on one host that start in the same millisecond get the
 * same id, and clustering then treats them as one server. This one adds the process id, which differs between
 * servers on one host: {@code <host>-<pid>-<start millis>}.
 */
public class HelixInstanceIdGenerator implements InstanceIdGenerator {

  @Override
  public String generateInstanceId() throws SchedulerException {
    try {
      return id( InetAddress.getLocalHost().getHostName(), ProcessHandle.current().pid(), System.currentTimeMillis() );
    } catch ( UnknownHostException e ) {
      throw new SchedulerException( "Couldn't get the host name for the scheduler's instance id", e );
    }
  }

  static String id( String host, long pid, long millis ) {
    return host + "-" + pid + "-" + millis;
  }
}
