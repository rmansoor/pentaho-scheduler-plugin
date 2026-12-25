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

import org.pentaho.platform.api.scheduler2.SchedulerException;

/** CWBA-701: the schedule to change is gone: removed, or replaced by an edit on this or another server. */
public class ScheduleGoneException extends SchedulerException {
  private static final long serialVersionUID = 1L;

  public ScheduleGoneException( String jobId ) {
    super( "The schedule " + jobId + " no longer exists: it was removed or changed meanwhile. Reload and try again." );
  }
}
