/* Copyright (c) 2026 CrossWalk Data. All rights reserved. */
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
