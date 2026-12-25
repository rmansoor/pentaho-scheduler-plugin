/* Copyright (c) 2026 CrossWalk Data. All rights reserved. */
package org.pentaho.platform.scheduler2.quartz;

import org.pentaho.platform.api.scheduler2.SchedulerException;

/** CWBA-701: the schedule to change is gone: removed, or replaced by an edit on this or another server. */
public class ScheduleGoneException extends SchedulerException {
  private static final long serialVersionUID = 1L;

  public ScheduleGoneException( String jobId ) {
    super( "The schedule " + jobId + " no longer exists: it was removed or changed meanwhile. Reload and try again." );
  }
}
