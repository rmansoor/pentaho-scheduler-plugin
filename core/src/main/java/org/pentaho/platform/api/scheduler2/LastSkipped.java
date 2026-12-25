/* Copyright (c) 2026 CrossWalk Data. All rights reserved. */
package org.pentaho.platform.api.scheduler2;

import java.io.Serializable;

/**
 * A schedule's latest due time that didn't run, on a shared schedule store (CWBA-608): {@code kind} is
 * SKIPPED_OVERLAP, MISSED or SKIPPED_PAUSED, {@code at} the due time in ms since 1970.
 */
public class LastSkipped implements Serializable {
  private static final long serialVersionUID = 1L;

  private String kind;
  private long at;

  public LastSkipped() {
  }

  public LastSkipped( String kind, long at ) {
    this.kind = kind;
    this.at = at;
  }

  public String getKind() {
    return kind;
  }

  public void setKind( String kind ) {
    this.kind = kind;
  }

  public long getAt() {
    return at;
  }

  public void setAt( long at ) {
    this.at = at;
  }
}
