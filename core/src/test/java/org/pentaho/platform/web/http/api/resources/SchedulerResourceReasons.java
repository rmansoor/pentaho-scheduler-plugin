// SPDX-FileCopyrightText: 2026 CrossWalk Data
// SPDX-License-Identifier: LicenseRef-CrossWalk-Proprietary
package org.pentaho.platform.web.http.api.resources;

import java.util.Map;

/** Test access to {@link SchedulerResource#withoutReasons}. */
public final class SchedulerResourceReasons {
  private SchedulerResourceReasons() {
  }

  public static Map<String, Object> strip( Map<String, Object> body ) {
    return SchedulerResource.withoutReasons( body );
  }
}
