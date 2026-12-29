/* Copyright (c) 2026 CrossWalk Data. All rights reserved. */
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
  /** CWBA-1023: why as a code (ACTION, NOT_FOUND, NOT_ALLOWED, INTERRUPTED, APPROVAL_NEEDED, OTHER); null like {@code reason}. */
  private String reasonCode;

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

  public String getReasonCode() {
    return reasonCode;
  }

  public void setReasonCode( String reasonCode ) {
    this.reasonCode = reasonCode;
  }
}
