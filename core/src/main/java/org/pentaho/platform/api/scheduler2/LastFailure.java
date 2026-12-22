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
package org.pentaho.platform.api.scheduler2;

import java.io.Serializable;

/**
 * A schedule's last run, when it failed (CWBA-504): {@code at} is when it started, in ms since 1970. {@code reason} is
 * the action's own sentence for people; {@code null} when it gave none, or when the caller is neither the schedule's
 * owner nor an administrator.
 */
public class LastFailure implements Serializable {
  private static final long serialVersionUID = 1L;

  private long at;
  private String reason;

  public LastFailure() {
  }

  public LastFailure( long at, String reason ) {
    this.at = at;
    this.reason = reason;
  }

  public long getAt() {
    return at;
  }

  public void setAt( long at ) {
    this.at = at;
  }

  public String getReason() {
    return reason;
  }

  public void setReason( String reason ) {
    this.reason = reason;
  }
}
