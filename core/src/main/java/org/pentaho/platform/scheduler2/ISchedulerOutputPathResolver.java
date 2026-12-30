// SPDX-FileCopyrightText: 2026 CrossWalk Data
// SPDX-License-Identifier: LicenseRef-CrossWalk-Proprietary

package org.pentaho.platform.scheduler2;

import org.pentaho.platform.api.scheduler2.SchedulerException;

/**
 * Works out where the output of a scheduled action is written.
 */
public interface ISchedulerOutputPathResolver {

  String getFilename();

  void setFileName( String fileName );

  String getDirectory();

  void setDirectory( String directory );

  String getActionUser();

  void setActionUser( String actionUser );

  /**
   * @return the final output path for the scheduled action
   */
  public String resolveOutputFilePath() throws SchedulerException;
}
