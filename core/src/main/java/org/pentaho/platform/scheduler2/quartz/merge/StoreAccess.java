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
package org.pentaho.platform.scheduler2.quartz.merge;

import org.quartz.JobKey;
import org.quartz.SchedulerException;
import org.quartz.Trigger;
import org.quartz.impl.jdbcjobstore.InvalidConfigurationException;
import org.quartz.impl.jdbcjobstore.JobStoreTX;
import org.quartz.simpl.CascadingClassLoadHelper;
import org.quartz.spi.SchedulerSignaler;
import org.quartz.utils.ConnectionProvider;
import org.quartz.utils.DBConnectionManager;

import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.util.Properties;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * CWBA-609: opens a schedule store as a bare Quartz job store, without a scheduler: nothing runs, no misfire
 * handling, no cluster check-in. A source is opened with read-only connections, so the database itself refuses any
 * change to it.
 */
final class StoreAccess {

  static final String INSTANCE_ID = "helix-schedule-store-merge";
  private static final AtomicInteger SEQ = new AtomicInteger();

  private StoreAccess() {
  }

  static JobStoreTX open( ScheduleStoreMerge.StoreConfig store, boolean readOnly )
    throws SchedulerException, InvalidConfigurationException {
    String ds = "helix-merge-" + store.name + "-" + SEQ.incrementAndGet();
    DBConnectionManager.getInstance().addConnectionProvider( ds, new Connections( store, readOnly ) );
    JobStoreTX js = new JobStoreTX();
    js.setDataSource( ds );
    js.setTablePrefix( store.tablePrefix );
    js.setInstanceName( store.instanceName );
    js.setInstanceId( INSTANCE_ID );
    js.setUseProperties( "false" );
    js.setIsClustered( false );
    // the target may be in use by running servers: write under their row locks. Reads take no locks.
    js.setUseDBLocks( !readOnly );
    // schedule data is written as JSON; data in the earlier format is read only through the allow-list (CWBA-613)
    js.setDriverDelegateClass( org.pentaho.platform.scheduler2.quartz.jobdata.JsonJobData.counterpart( store.delegate ) );
    CascadingClassLoadHelper loader = new CascadingClassLoadHelper();
    loader.initialize();
    js.initialize( loader, new QuietSignaler() );
    return js;
  }

  /** Plain JDBC connections; the tool makes few, so no pool. */
  static final class Connections implements ConnectionProvider {
    private final ScheduleStoreMerge.StoreConfig store;
    private final boolean readOnly;

    Connections( ScheduleStoreMerge.StoreConfig store, boolean readOnly ) {
      this.store = store;
      this.readOnly = readOnly;
    }

    @Override
    public Connection getConnection() throws SQLException {
      Properties p = new Properties();
      if ( store.user != null ) {
        p.setProperty( "user", store.user );
      }
      if ( store.password != null ) {
        p.setProperty( "password", store.password );
      }
      Connection c = DriverManager.getConnection( store.url, p );
      if ( readOnly ) {
        c.setReadOnly( true );
      }
      return c;
    }

    @Override
    public void shutdown() {
      // nothing pooled
    }

    @Override
    public void initialize() {
      // nothing to set up
    }
  }

  /** No scheduler listens to this store. */
  static final class QuietSignaler implements SchedulerSignaler {
    @Override
    public void notifyTriggerListenersMisfired( Trigger trigger ) {
    }

    @Override
    public void notifySchedulerListenersFinalized( Trigger trigger ) {
    }

    @Override
    public void notifySchedulerListenersJobDeleted( JobKey jobKey ) {
    }

    @Override
    public void signalSchedulingChange( long candidateNewNextFireTime ) {
    }

    @Override
    public void notifySchedulerListenersError( String msg, SchedulerException cause ) {
    }
  }
}
