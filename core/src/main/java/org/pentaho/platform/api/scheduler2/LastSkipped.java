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
