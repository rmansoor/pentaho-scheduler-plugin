/*!
 *
 * This program is free software; you can redistribute it and/or modify it under the
 * terms of the GNU Lesser General Public License, version 2.1 as published by the Free Software
 * Foundation.
 *
 * You should have received a copy of the GNU Lesser General Public License along with this
 * program; if not, you can obtain a copy at http://www.gnu.org/licenses/old-licenses/lgpl-2.1.html
 * or from the Free Software Foundation, Inc.,
 * 51 Franklin Street, Fifth Floor, Boston, MA 02110-1301 USA.
 *
 * This program is distributed in the hope that it will be useful, but WITHOUT ANY WARRANTY;
 * without even the implied warranty of MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.
 * See the GNU Lesser General Public License for more details.
 *
 *
 * Copyright (c) 2024 Hitachi Vantara. All rights reserved.
 *
 */

package org.pentaho.platform.plugin.services.repository;

import org.apache.commons.logging.Log;
import org.apache.commons.logging.LogFactory;
import org.pentaho.platform.api.action.IAction;

/**
 * Runs Jackrabbit 2's repository garbage collection.
 * <p>
 * [helix] RepositoryCleaner moved to pentaho-platform-repository-jackrabbit2, which a Helix server (Oak) does not ship
 * (CWBA-182). It is looked up by name, so this plugin neither needs that module to build nor fails with a
 * NoClassDefFoundError where Jackrabbit 2 is absent: there the job says so and does nothing.
 *
 * @author Andrey Khayrutdinov
 */
public class RepositoryGcJob implements IAction {
  public static final String JOB_NAME = "RepositoryGcJob";

  static final String CLEANER_CLASS = "org.pentaho.platform.repository2.unified.jcr.RepositoryCleaner";

  private static final Log logger = LogFactory.getLog( RepositoryGcJob.class );

  private final String cleanerClass;

  public RepositoryGcJob() {
    this( CLEANER_CLASS );
  }

  RepositoryGcJob( String cleanerClass ) {
    this.cleanerClass = cleanerClass;
  }

  @Override
  public void execute() throws Exception {
    Class<?> cleaner;
    try {
      cleaner = Class.forName( cleanerClass, true, RepositoryGcJob.class.getClassLoader() );
    } catch ( ClassNotFoundException e ) {
      getLogger().warn( "Repository GC skipped: this server's repository is not Jackrabbit 2 (" + cleanerClass
        + " is not available)" );
      return;
    }
    getLogger().info( "Starting repository GC" );
    try {
      cleaner.getMethod( "gc" ).invoke( cleaner.getConstructor().newInstance() );
    } catch ( java.lang.reflect.InvocationTargetException e ) {
      throw e.getCause() instanceof Exception ? (Exception) e.getCause() : e;
    }
    getLogger().info( "Repository GC has been finished" );
  }

  Log getLogger() {
    return logger;
  }
}
