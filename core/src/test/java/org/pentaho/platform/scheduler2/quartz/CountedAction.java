/* Copyright (c) 2026 CrossWalk Data. All rights reserved. */
package org.pentaho.platform.scheduler2.quartz;

import org.pentaho.platform.api.action.IAction;

/** A Studio action counted per person (CWBA-482). Test helper; it was a nested class of a test 10.1 does not have. */
public abstract class CountedAction implements IAction {
  public boolean isLimitedPerPerson() {
    return true;
  }
}
