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

import org.quartz.JobKey;

/** For tests in other packages: writes a failed run directly. */
public final class LastRunFailuresAccess {
  private LastRunFailuresAccess() {
  }

  public static void failed( LastRunFailures f, JobKey job, long at, String reason, boolean once, String name,
                             String inputFile ) throws java.sql.SQLException {
    f.failed( job, at, reason, once, name, inputFile );
  }
}
