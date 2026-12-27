/*! ******************************************************************************
 *
 * Pentaho
 *
 * Copyright (C) 2024 - 2026 by Pentaho Canada Inc. : http://www.pentaho.com
 *
 * Use of this software is governed by the Business Source License included
 * in the LICENSE.TXT file.
 *
 * Change Date: 2030-06-15
 ******************************************************************************/



package org.pentaho.platform.scheduler2.quartz;

import java.io.BufferedInputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.sql.Connection;
import java.sql.DatabaseMetaData;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.Properties;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;

import javax.sql.DataSource;

import org.apache.commons.lang3.StringUtils;
import org.apache.commons.logging.Log;
import org.apache.commons.logging.LogFactory;
import org.pentaho.platform.api.data.DBDatasourceServiceException;
import org.pentaho.platform.api.data.IDBDatasourceService;
import org.pentaho.platform.api.engine.IPentahoSession;
import org.pentaho.platform.api.engine.IPluginLifecycleListener;
import org.pentaho.platform.api.engine.ObjectFactoryException;
import org.pentaho.platform.api.engine.PluginLifecycleException;
import org.pentaho.platform.api.scheduler2.IScheduler;
import org.pentaho.platform.engine.core.system.PentahoSessionHolder;
import org.pentaho.platform.engine.core.system.PentahoSystem;
import org.pentaho.platform.engine.core.system.PentahoSystemPublisher;
import org.pentaho.platform.engine.services.connection.datasource.dbcp.JndiDatasourceService;
import org.pentaho.platform.scheduler2.messsages.Messages;
import org.quartz.SchedulerException;

public class EmbeddedQuartzSystemListener implements IPluginLifecycleListener {

  /*
   * This is re-use by Copy and Paste to avoid a dependency on the bi-platform-scheduler project (which will eventually
   * be phased out).
   *
   * The only difference between this and the other class is that this system listener will initialize the quartz
   * database if it hasn't been created yet.
   */

  private static final String DEFAULT_QUARTZ_PROPERTIES_FILE = "scheduler-plugin/quartz/quartz.properties"; //$NON-NLS-1$

  Properties quartzProperties;

  String quartzPropertiesFile = DEFAULT_QUARTZ_PROPERTIES_FILE;

  private Log logger;

  /** CWBA-690: with a shared schedule store, compares this server's clock with the database's. */
  private ClockCheck clockCheck;
  private ScheduledExecutorService clockTimer;
  /** CWBA-698: sends failure mail for interrupted runs, away from the checks. */
  private ScheduledExecutorService mailTimer;
  private RunQueue runQueue;
  /** CWBA-601: servers sharing a schedule store compare plugin versions; the older ones stop picking up runs. */
  private VersionCheck versionCheck;
  private PickupGate gate;
  /** CWBA-691: skips a due time while the schedule's previous run is going, and records skipped due times. */
  private NoOverlapListener noOverlap;
  private ClusterPause clusterPause;
  private RunJournal runJournal;
  private DataSource quartzDs;
  private Properties quartzPropsUsed;

  private static boolean useNewDatasourceService = false;

  public synchronized void setUseNewDatasourceService( boolean useNewService ) {
    //
    // The platform should not be calling this method. But, in case someone really
    // really wants to use the new datasource service features to talk to
    // a core service like Quartz, this is now toggle-able.
    //
    useNewDatasourceService = useNewService;
  }
  public EmbeddedQuartzSystemListener() {
    logger = LogFactory.getLog( EmbeddedQuartzSystemListener.class );
  }

  protected Log getLogger() {
    return logger;
  }
  public boolean startup( final IPentahoSession session ) {
    boolean result = true;
    Properties quartzProps = null;
    if ( quartzPropertiesFile != null ) {
      quartzProps = PentahoSystem.getSystemSettings().getSystemSettingsProperties( quartzPropertiesFile );
    } else if ( quartzProperties != null ) {
      quartzProps = quartzProperties;
    }
    try {
      if ( quartzProps == null ) {
        quartzProps = findPropertiesInClasspath();
      }
      if ( quartzProps == null ) {
        result = false;
      } else {
        String dsName = quartzProps.getProperty( "org.quartz.dataSource.myDS.jndiURL" ); //$NON-NLS-1$
        if ( dsName != null ) {
          IDBDatasourceService datasourceService = getQuartzDatasourceService( session );
          String boundDsName = datasourceService.getDSBoundName( dsName );

          if ( boundDsName != null ) {
            quartzProps.setProperty( "org.quartz.dataSource.myDS.jndiURL", boundDsName ); //$NON-NLS-1$
          }

          DataSource ds = datasourceService.getDataSource( dsName );
          result = verifyQuartzIsConfigured( ds );
          String refused = checkSharedStore( ds, quartzProps );
          if ( refused != null ) {
            logger.error( "The scheduler is not started: " + refused );
            return false;
          }
          if ( !useJsonJobData( ds, quartzProps ) ) {
            return false;
          }
          clockCheck = ClockCheck.forStore( ds, quartzProps );
          quartzDs = ds;
          useSharedClockJobStore( quartzProps );
          useBatchPickup( quartzProps );
          useUniqueInstanceIds( quartzProps );
          quartzPropsUsed = quartzProps;
        }
        QuartzScheduler scheduler = (QuartzScheduler) PentahoSystem.get( IScheduler.class, "IScheduler2", null ); //$NON-NLS-1$
        if ( logger.isDebugEnabled() ) {
          logger.debug( "Quartz configured with properties" ); //$NON-NLS-1$
          quartzProps.store( System.out, "debugging" ); //$NON-NLS-1$
        }
        scheduler.setQuartzSchedulerFactory( new org.quartz.impl.StdSchedulerFactory( quartzProps ) );
        waitForSystemToStart( scheduler );
      }
    } catch ( IOException ex ) {
      result = false;
      logger.error( Messages.getInstance().getErrorString(
          "EmbeddedQuartzSystemListener.ERROR_0004_LOAD_PROPERTIES_FROM_CLASSPATH" ), ex ); //$NON-NLS-1$
    } catch ( ObjectFactoryException objface ) {
      logger
          .error(
              Messages
                  .getInstance()
                  .getErrorString(
                      "EmbeddedQuartzSystemListener.ERROR_0005_UNABLE_TO_INSTANTIATE_OBJECT", EmbeddedQuartzSystemListener.class.getName() ), objface ); //$NON-NLS-1$
      result = false;
    } catch ( DBDatasourceServiceException dse ) {
      logger
          .error(
              Messages
                  .getInstance()
                  .getErrorString(
                      "EmbeddedQuartzSystemListener.ERROR_0006_UNABLE_TO_GET_DATASOURCE", EmbeddedQuartzSystemListener.class.getName() ), dse ); //$NON-NLS-1$
      result = false;
    } catch ( SQLException sqle ) {
      logger.error( "EmbeddedQuartzSystemListener.ERROR_0007_SQLERROR", sqle ); //$NON-NLS-1$
      result = false;
    } catch ( SchedulerException e ) {
      logger
          .error(
              Messages
                  .getInstance()
                  .getErrorString(
                      "EmbeddedQuartzSystemListener.ERROR_0001_Scheduler_Not_Initialized", EmbeddedQuartzSystemListener.class.getName() ), e ); //$NON-NLS-1$
      result = false;
    } catch ( org.pentaho.platform.api.scheduler2.SchedulerException e ) {
      logger
          .error(
              Messages
                  .getInstance()
                  .getErrorString(
                      "EmbeddedQuartzSystemListener.ERROR_0001_Scheduler_Not_Initialized", EmbeddedQuartzSystemListener.class.getName() ), e ); //$NON-NLS-1$
      result = false;
    }
    return result;
  }

  protected void waitForSystemToStart( QuartzScheduler scheduler ) throws org.pentaho.platform.api.scheduler2.SchedulerException, SchedulerException {
    // This line MAY be redundant.  Quartz docs say the scheduler is always created in the paused mode.
    if ( logger.isDebugEnabled() ) {
      logger.debug( "About to pause the scheduler" );
    }
    scheduler.pause();
    if ( logger.isDebugEnabled() ) {
      logger.debug( "scheduler is now paused" );
    }
    // Tell the publisher that we want to listen for "START_UP_TOPIC" and when it fires that the system has started
    // then call the systemStartupCallback method.
    PentahoSystemPublisher.getInstance().subscribe( PentahoSystemPublisher.START_UP_TOPIC, this::systemStartupCallback );

    if ( logger.isDebugEnabled() ) {
      logger.debug( scheduler.getQuartzScheduler().getSchedulerName() );
    }
  }
  /**
   * Starts the QuartzScheduler. Introduced to be overriden in EE implementation.
   * @param quartzScheduler
   * @throws org.pentaho.platform.api.scheduler2.SchedulerException
   */
  protected void startScheduler( QuartzScheduler quartzScheduler ) throws org.pentaho.platform.api.scheduler2.SchedulerException {
    quartzScheduler.start();
  }

  // This method should be called by the publisher when the system has started
  private void systemStartupCallback( boolean systemHasStarted ) {
    QuartzScheduler scheduler = (QuartzScheduler) PentahoSystem.get( IScheduler.class, "IScheduler2", null ); //$NON-NLS-1$
    try {
      if ( systemHasStarted ) {
        if ( logger.isDebugEnabled() ) {
          logger.debug( "System has properly initialized. Starting the scheduler now" );
        }
        watchFailedRuns( scheduler );
        watchEngines( scheduler );
        startRunQueue( scheduler );
        if ( clockCheck == null ) {
          if ( !RunSchedulesSwitch.runsSchedules( quartzPropsUsed, System.getProperties() ) ) {
            // CWBA-603: without a shared store no other server would run this server's schedules
            getLogger().warn( RunSchedulesSwitch.PROPERTY + "=false is ignored: this server's schedule store isn't "
              + "shared, so it runs its own schedules" );
          }
          journalRuns( scheduler );
          startScheduler( scheduler );
        } else {
          // shared store: the clock (CWBA-690) and plugin version (CWBA-601) checks may hold the scheduler; the
          // timer starts it once nothing holds it
          // CWBA-691: a schedule never runs twice at once; due times that don't run are recorded
          noOverlap = new NoOverlapListener( quartzDs::getConnection,
            quartzPropsUsed.getProperty( SharedStoreChecks.TABLE_PREFIX, "QRTZ_" ).trim(),
            quartzPropsUsed.getProperty( SharedStoreChecks.INSTANCE_NAME, "QuartzScheduler" ).trim(),
            instanceIdOf( scheduler ), () -> System.currentTimeMillis() + SharedClockJobStore.offsetMs() );
          try {
            scheduler.getQuartzScheduler().getListenerManager().addTriggerListener( noOverlap );
            // CWBA-606: which server ran each run; cut-off runs run again elsewhere unless they had finished
            runJournal = new RunJournal( quartzDs::getConnection,
              quartzPropsUsed.getProperty( SharedStoreChecks.TABLE_PREFIX, "QRTZ_" ).trim(),
              quartzPropsUsed.getProperty( SharedStoreChecks.INSTANCE_NAME, "QuartzScheduler" ).trim(),
              instanceIdOf( scheduler ), () -> System.currentTimeMillis() + SharedClockJobStore.offsetMs() );
            scheduler.getQuartzScheduler().getListenerManager().addJobListener( runJournal );
            scheduler.setRunJournal( runJournal );
            noOverlap.setRunJournal( runJournal );
            if ( runQueue != null ) {
              RunJournal journal = runJournal;
              runQueue.setFinished( ( job, due ) -> {
                RunJournal.Run run = journal.find( job, due );
                return run != null && ( RunJournal.DONE.equals( run.state ) || RunJournal.FAILED.equals( run.state ) );
              } );
              runJournal.setQueueTable( runQueue.table() );
            }
            // CWBA-698: a cut-off run that doesn't run again sends the schedule's failure mail, from one server
            runJournal.setOnInterrupted( interruptedRunMail( scheduler, runJournal ) );
            scheduler.requestRecoveryForAll();
          } catch ( org.quartz.SchedulerException e ) {
            throw new org.pentaho.platform.api.scheduler2.SchedulerException( e );
          }
          gate = new PickupGate( runsOf( scheduler ) );
          gate.beforeStart();
          // CWBA-604: pause and resume for all servers, kept in the store over restarts
          clusterPause = new ClusterPause( quartzDs::getConnection,
            quartzPropsUsed.getProperty( SharedStoreChecks.TABLE_PREFIX, "QRTZ_" ).trim(),
            quartzPropsUsed.getProperty( SharedStoreChecks.INSTANCE_NAME, "QuartzScheduler" ).trim(),
            () -> System.currentTimeMillis() + SharedClockJobStore.offsetMs() );
          clusterPause.attach( gate.forReason( ClusterPause.REASON ) );
          clusterPause.check();
          noOverlap.setClusterPause( clusterPause );
          scheduler.setClusterPause( clusterPause );
          // CWBA-701: one schedule edit at a time across all servers sharing the store
          scheduler.setEditLock( new ScheduleEditLock( quartzDs::getConnection,
            quartzPropsUsed.getProperty( SharedStoreChecks.TABLE_PREFIX, "QRTZ_" ).trim(),
            quartzPropsUsed.getProperty( SharedStoreChecks.INSTANCE_NAME, "QuartzScheduler" ).trim() ) );
          versionCheck = VersionCheck.forStore( quartzDs, quartzPropsUsed, () -> instanceIdOf( scheduler ) );
          scheduler.setSharedStoreStatus( new SharedStoreStatus( instanceIdOf( scheduler ), clockCheck, versionCheck,
            noOverlap.skippedRuns(), runJournal, clusterPause, gate, () -> {
              try {
                return runsOf( scheduler ).isPickingUp();
              } catch ( Exception e ) {
                return false;
              }
            }, System::currentTimeMillis ) );
          // CWBA-603: a server set not to run schedules stays held for good; nothing in the timer releases it
          boolean runsSchedules = RunSchedulesSwitch.runsSchedules( quartzPropsUsed, System.getProperties() );
          scheduler.setRunsSchedules( runsSchedules );
          if ( !runsSchedules ) {
            try {
              gate.forReason( RunSchedulesSwitch.REASON ).stopPickingUp();
            } catch ( Exception e ) {
              throw new org.pentaho.platform.api.scheduler2.SchedulerException( e );
            }
            getLogger().info( "This server doesn't run schedules (" + RunSchedulesSwitch.PROPERTY + "=false): it stores "
              + "schedules in the shared store, and the servers that run schedules run them" );
          }
          clockCheck.check( gate.forReason( "clock" ) );
          versionCheck.check( gate.forReason( VersionCheck.REASON ) );
          if ( gate.startIfFree() ) {
            startScheduler( scheduler );
          } else if ( runsSchedules ) {
            getLogger().error( "The scheduler is not picking up runs yet: " + String.join( ", ", gate.reasons() ) );
          }
        }
        startClockTimer();
        if ( logger.isDebugEnabled() ) {
          logger.debug( "System has properly initialized. Finished starting the scheduler" );
        }
      } else {
        if ( logger.isDebugEnabled() ) {
          logger.debug( "System was not properly initialized. Scheduler will not start" );
        }
      }
    } catch ( org.pentaho.platform.api.scheduler2.SchedulerException e ) {
      if ( StringUtils.containsIgnoreCase( e.getMessage(), "Failure occured during job recovery" )
              && StringUtils.containsIgnoreCase( e.getMessage(), "TRIGGERS" ) ) {
        getLogger().error(
                "\n\n******\nMissing Quartz library database error.\n" +
                        "To fix this problem, you must create a scheduling database for the Quartz tables,\n" +
                        "optionally migrate any existing schedules, and then restart the server.\n" +
                        "For details and/or troubleshooting, see \n" +
                        "https://docs.pentaho.com/install/pdia-11.0-installation/pentaho-installation-overview-cp/" +
                        "installation-and-upgrade-issues/missing-quartz-library-database-error\n" +
                        "******\n\n" );
        System.exit( 1 );
      } else {
        throw new RuntimeException(e);
      }
    }
  }

  protected boolean verifyQuartzIsConfigured( DataSource ds ) throws SQLException {
    boolean quartzIsConfigured = false;
    Connection conn = ds.getConnection();

    try {
      DatabaseMetaData databaseMetaData = conn.getMetaData();
      String tableNamePattern;
      if ( databaseMetaData.storesLowerCaseIdentifiers() ) {
        tableNamePattern = "%qrtz%";
      } else {
        tableNamePattern = "%QRTZ%";
      }
      ResultSet rs = conn.getMetaData().getTables( null, null, tableNamePattern, null );
      try {
        quartzIsConfigured = rs.next();
      } finally {
        rs.close();
      }
      if ( !quartzIsConfigured ) {
        // If we're here, then tables need creating
        String quartzInitializationScriptPath =
            PentahoSystem.getApplicationContext()
                .getSolutionPath( "system/quartz/h2-quartz-schema-updated.sql" ).replace( '\\', '/' );
        File f = new File( quartzInitializationScriptPath );
        if ( f.exists() ) {
          try ( Statement stmt = conn.createStatement() ) {
            // We know now that there's an initialization script
            stmt.executeUpdate( "RUNSCRIPT FROM '" + quartzInitializationScriptPath + "'" );
            // Tables should now exist.
            quartzIsConfigured = true;
          }
        }
      }
    } finally {
      conn.close();
    }
    return quartzIsConfigured;
  }

  /**
   * With a schedule store that several servers share ({@code isClustered = true}), checks the settings and the store
   * and adds Quartz's missing lock rows (CWBA-601); does nothing otherwise.
   *
   * @return why the scheduler must not start, or {@code null}
   */
  protected String checkSharedStore( DataSource ds, Properties quartzProps ) throws SQLException {
    if ( !SharedStoreChecks.isClustered( quartzProps ) ) {
      return null;
    }
    try ( Connection conn = ds.getConnection() ) {
      return SharedStoreChecks.check( quartzProps, conn, System.currentTimeMillis() );
    }
  }

  static final String JOB_STORE_CLASS = "org.quartz.jobStore.class";
  static final long PAUSE_POLL_MS = 5_000;

  /**
   * Schedule data is stored as JSON (CWBA-613): the configured database delegate is swapped for its JSON counterpart,
   * and data an earlier release stored in Java's serialized format is converted once, its original bytes kept in
   * {@value org.pentaho.platform.scheduler2.quartz.jobdata.SerializedJobDataConversion#BACKUP}. A failed conversion
   * doesn't stop the scheduler: the old data stays readable through the allow-list, and the next start tries again.
   *
   * @return false if the scheduler must not start: the delegate can't store JSON
   */
  boolean useJsonJobData( DataSource ds, Properties quartzProps ) {
    try {
      org.pentaho.platform.scheduler2.quartz.jobdata.JsonJobData.useJsonDelegate( quartzProps );
    } catch ( IllegalArgumentException e ) {
      logger.error( "The scheduler is not started: " + e.getMessage() );
      return false;
    }
    try {
      org.pentaho.platform.scheduler2.quartz.jobdata.SerializedJobDataConversion.Result r =
        org.pentaho.platform.scheduler2.quartz.jobdata.SerializedJobDataConversion.convert( ds, quartzProps );
      if ( r.converted > 0 || r.unreadable > 0 ) {
        logger.info( "Schedule data in the earlier format: " + r );
      }
      if ( r.unreadable > 0 ) {
        logger.warn( r.unreadable + " stored schedule value(s) hold data that isn't allowed; those schedules won't run. "
          + "See the warnings above for which ones." );
      }
    } catch ( SQLException | RuntimeException e ) {
      logger.error( "Couldn't convert schedule data in the earlier format; it stays readable and is tried again at the next start", e );
    }
    return true;
  }

  /** With a shared store, Quartz's JobStoreTX becomes {@link SharedClockJobStore} (CWBA-690); other classes stay. */
  static void useSharedClockJobStore( Properties quartzProps ) {
    if ( SharedStoreChecks.isClustered( quartzProps ) && org.quartz.impl.jdbcjobstore.JobStoreTX.class.getName().equals(
      quartzProps.getProperty( JOB_STORE_CLASS, "" ).trim() ) ) {
      quartzProps.setProperty( JOB_STORE_CLASS, SharedClockJobStore.class.getName() );
    }
  }

  static final String BATCH_MAX = "org.quartz.scheduler.batchTriggerAcquisitionMaxCount";
  static final String BATCH_AHEAD = "org.quartz.scheduler.batchTriggerAcquisitionFireAheadTimeWindow";

  /**
   * CWBA-611: with a shared store, each server picks up to 10 due runs per trip to the database, up to 1 s ahead. On
   * PostgreSQL with 3 servers and 60 schedules due together, that halved the median and the p95 lateness. Values an
   * administrator set stay; a server's own store keeps Quartz's defaults (one at a time).
   */
  static void useBatchPickup( Properties quartzProps ) {
    if ( SharedStoreChecks.isClustered( quartzProps ) ) {
      quartzProps.putIfAbsent( BATCH_MAX, "10" );
      quartzProps.putIfAbsent( BATCH_AHEAD, "1000" );
    }
  }

  static final String INSTANCE_ID_GENERATOR = "org.quartz.scheduler.instanceIdGenerator.class";

  /**
   * CWBA-603: with a shared store and {@code instanceId = AUTO}, ids that differ between servers on one host too
   * (see {@link HelixInstanceIdGenerator}). A generator set in quartz.properties is kept.
   */
  static void useUniqueInstanceIds( Properties quartzProps ) {
    if ( SharedStoreChecks.isClustered( quartzProps )
      && "AUTO".equals( quartzProps.getProperty( SharedStoreChecks.INSTANCE_ID, "" ).trim() ) ) {
      quartzProps.putIfAbsent( INSTANCE_ID_GENERATOR, HelixInstanceIdGenerator.class.getName() );
    }
  }

  /** How the clock check stops and resumes this server picking up runs: Quartz's standby, as "Pause" does. */
  ClockCheck.Runs runsOf( QuartzScheduler scheduler ) {
    return new ClockCheck.Runs() {
      @Override public boolean isPickingUp() throws org.quartz.SchedulerException {
        return scheduler.getQuartzScheduler().isStarted() && !scheduler.getQuartzScheduler().isInStandbyMode();
      }

      @Override public void stopPickingUp() throws Exception {
        scheduler.pause();
      }

      @Override public void resumePickingUp() throws Exception {
        startScheduler( scheduler );
      }
    };
  }

  private static String instanceIdOf( QuartzScheduler scheduler ) {
    try {
      return scheduler.getQuartzScheduler().getSchedulerInstanceId();
    } catch ( org.quartz.SchedulerException e ) {
      throw new IllegalStateException( e );
    }
  }

  /**
   * CWBA-1012: on a single server with a database store, each schedule's runs are kept too, for its History. The
   * scheduler cluster (shared store) sets up its own journal, which also handles runs cut off on other servers.
   */
  private void journalRuns( QuartzScheduler scheduler ) {
    if ( quartzDs == null || quartzPropsUsed == null ) {
      return;
    }
    try {
      runJournal = new RunJournal( quartzDs::getConnection,
        quartzPropsUsed.getProperty( SharedStoreChecks.TABLE_PREFIX, "QRTZ_" ).trim(),
        quartzPropsUsed.getProperty( SharedStoreChecks.INSTANCE_NAME, "QuartzScheduler" ).trim(),
        instanceIdOf( scheduler ), System::currentTimeMillis );
      scheduler.getQuartzScheduler().getListenerManager().addJobListener( runJournal );
      scheduler.setRunJournal( runJournal );
    } catch ( org.quartz.SchedulerException | RuntimeException e ) {
      logger.warn( "Schedule runs won't be shown in their History: " + e.getMessage() );
    }
  }

  /**
   * CWBA-1032: schedules of a missing engine plugin are paused, not failing, and resume when it is back. Checked now,
   * when every plugin has loaded and before the scheduler starts, again whenever the plugins are loaded again, and
   * before each run. CWBA-1130: the same for an owner who lacks a plugin permission, also checked every few minutes.
   */
  /** CWBA-1130: how often schedules are checked for owners who lost a plugin permission. */
  static final long PERMISSION_CHECK_MINUTES = 5;

  private void watchEngines( QuartzScheduler scheduler ) {
    try {
      EnginePause engines = EnginePause.onThisServer();
      org.quartz.Scheduler quartz = scheduler.getQuartzScheduler();
      quartz.getListenerManager().addTriggerListener( engines );
      engines.reconcile( quartz );
      org.pentaho.platform.api.engine.IPluginManager plugins =
        PentahoSystem.get( org.pentaho.platform.api.engine.IPluginManager.class );
      if ( plugins != null ) {
        plugins.addPluginManagerListener( () -> engines.reconcile( quartz ) );
      }
      // CWBA-1130: an owner's permissions change on the Roles screen too: checked again every few minutes, as system
      java.util.concurrent.ScheduledExecutorService every = java.util.concurrent.Executors.newSingleThreadScheduledExecutor( r -> {
        Thread t = new Thread( r, "helix-schedule-permissions" );
        t.setDaemon( true );
        return t;
      } );
      every.scheduleWithFixedDelay( () -> {
        try {
          org.pentaho.platform.engine.security.SecurityHelper.getInstance().runAsSystem( () -> engines.reconcile( quartz ) );
        } catch ( Exception e ) {
          logger.warn( "Couldn't check schedules for missing permissions: " + e.getMessage() );
        }
      }, PERMISSION_CHECK_MINUTES, PERMISSION_CHECK_MINUTES, java.util.concurrent.TimeUnit.MINUTES );
    } catch ( org.quartz.SchedulerException | RuntimeException e ) {
      logger.warn( "Schedules of missing engine plugins won't be paused: " + e.getMessage() );
    }
  }

  /**
   * CWBA-504: keeps each schedule's failed last run, and why, in the schedule store, on one server or several. Without a
   * database store there is nowhere to keep it, and nothing is shown.
   */
  private void watchFailedRuns( QuartzScheduler scheduler ) {
    if ( quartzDs == null || quartzPropsUsed == null ) {
      return;
    }
    try {
      LastRunFailures failures = new LastRunFailures( quartzDs::getConnection,
        quartzPropsUsed.getProperty( SharedStoreChecks.TABLE_PREFIX, "QRTZ_" ).trim(),
        quartzPropsUsed.getProperty( SharedStoreChecks.INSTANCE_NAME, "QuartzScheduler" ).trim(),
        () -> System.currentTimeMillis() + SharedClockJobStore.offsetMs() );
      scheduler.getQuartzScheduler().getListenerManager().addJobListener( failures );
      scheduler.setLastRunFailures( failures );
    } catch ( org.quartz.SchedulerException | RuntimeException e ) {
      logger.warn( "Failed scheduled runs won't be shown in the console: " + e.getMessage() );
    }
  }

  /**
   * CWBA-612: Studio background runs go through the run queue in the schedule store, on one server or several. Without
   * a database store there's no queue, and CWBA-482's per-server limit applies.
   */
  private void startRunQueue( QuartzScheduler scheduler ) {
    if ( quartzDs == null || quartzPropsUsed == null ) {
      return;
    }
    // CWBA-614: run-now idempotency keys, shared by the servers of a cluster
    RunNowKeys.setActive( new RunNowKeys( quartzDs::getConnection,
      quartzPropsUsed.getProperty( SharedStoreChecks.TABLE_PREFIX, "QRTZ_" ).trim(),
      quartzPropsUsed.getProperty( SharedStoreChecks.INSTANCE_NAME, "QuartzScheduler" ).trim(),
      () -> System.currentTimeMillis() + SharedClockJobStore.offsetMs() ) );
    try {
      RunQueue queue = new RunQueue( quartzDs::getConnection,
        quartzPropsUsed.getProperty( SharedStoreChecks.TABLE_PREFIX, "QRTZ_" ).trim(),
        quartzPropsUsed.getProperty( SharedStoreChecks.INSTANCE_NAME, "QuartzScheduler" ).trim(),
        instanceIdOf( scheduler ), RunQueue::slotsSetting, PerPersonRuns::limit,
        () -> System.currentTimeMillis() + SharedClockJobStore.offsetMs() );
      queue.setRunner( new QueuedRunner( () -> {
        try {
          return scheduler.getQuartzScheduler();
        } catch ( org.quartz.SchedulerException e ) {
          throw new IllegalStateException( e );
        }
      } ) );
      ClockCheck.Runs runs = runsOf( scheduler );
      queue.setMayClaim( () -> {
        try {
          return runs.isPickingUp();
        } catch ( Exception e ) {
          return false;
        }
      } );
      queue.start();
      runQueue = queue;
      RunQueue.setActive( queue );
    } catch ( java.sql.SQLException | RuntimeException e ) {
      logger.warn( "The run queue isn't used; Studio background runs are limited per server: " + e.getMessage() );
    }
  }

  private InterruptedRunMail interruptedRunMail( QuartzScheduler scheduler, RunJournal journal ) {
    mailTimer = Executors.newSingleThreadScheduledExecutor( r -> {
      Thread t = new Thread( r, "helix-scheduler-interrupted-mail" );
      t.setDaemon( true );
      return t;
    } );
    return new InterruptedRunMail( key -> scheduler.getQuartzScheduler().getJobDetail( key ), run -> {
      RunJournal.Run now = journal.find( run.job, run.due.getTime() );
      return now != null && RunJournal.INTERRUPTED.equals( now.state );
    }, mailTimer );
  }

  private void startClockTimer() {
    if ( clockCheck == null || gate == null || clockTimer != null ) {
      return;
    }
    // at most 5 s, so a pause or resume for all servers reaches each within that (CWBA-604)
    long every = Math.min( PAUSE_POLL_MS, Long.parseLong( String.valueOf( quartzPropsUsed.getProperty(
      SharedStoreChecks.CHECKIN_INTERVAL, "7500" ) ).trim() ) );
    clockTimer = Executors.newSingleThreadScheduledExecutor( r -> {
      Thread t = new Thread( r, "helix-scheduler-clock-check" );
      t.setDaemon( true );
      return t;
    } );
    ClockCheck.Runs clockRuns = gate.forReason( "clock" );
    ClockCheck.Runs versionRuns = gate.forReason( VersionCheck.REASON );
    clockTimer.scheduleWithFixedDelay( () -> {
      try {
        clusterPause.check();
        clockCheck.check( clockRuns );
        versionCheck.check( versionRuns );
        markInterrupted();
      } catch ( RuntimeException e ) {
        // a failure must not end the timer: the next round tries again
        getLogger().error( "Scheduler check failed: " + e.getMessage(), e );
      }
    }, every, every, TimeUnit.MILLISECONDS );
  }

  /** With a shared store, the skipped due times of each schedule; {@code null} otherwise. */
  public SkippedRuns getSkippedRuns() {
    return noOverlap == null ? null : noOverlap.skippedRuns();
  }

  private long lastInterruptedSweep;

  /** Once a minute: runs left RUNNING on servers that stopped are marked INTERRUPTED (CWBA-606). */
  private void markInterrupted() {
    long now = System.currentTimeMillis();
    if ( now - lastInterruptedSweep < 60_000 ) {
      return;
    }
    lastInterruptedSweep = now;
    try {
      runJournal.markInterrupted( Long.parseLong( quartzPropsUsed.getProperty( SharedStoreChecks.CHECKIN_INTERVAL,
        "7500" ).trim() ) );
    } catch ( java.sql.SQLException e ) {
      getLogger().warn( "Couldn't mark interrupted runs: " + e.getMessage() );
    }
  }

  public VersionCheck getVersionCheck() {
    return versionCheck;
  }

  public ClockCheck getClockCheck() {
    return clockCheck;
  }

  private IDBDatasourceService getQuartzDatasourceService( IPentahoSession session ) throws ObjectFactoryException {
    //
    // Our new datasource stuff is provided for running queries and acquiring data. It is
    // NOT there for the inner workings of the platform. So, the Quartz datasource should ALWAYS
    // be provided by JNDI. However, the class could be twiddled so that it will use the factory.
    //
    // And, since the default shipping condition should be to NOT use the factory (and force JNDI),
    // I've reversed the logic in the class to have the negative condition first (the default execution
    // path).
    //
    // Marc - BISERVER-2004
    //
    if ( !useNewDatasourceService ) {
      return new JndiDatasourceService();
    } else {
      IDBDatasourceService datasourceService =
          PentahoSystem.getObjectFactory().get( IDBDatasourceService.class, session );
      return datasourceService;
    }
  }

  private Properties findPropertiesInClasspath() throws IOException {
    // Do my best to find the properties file...
    File propFile = new File( "quartz.properties" ); //$NON-NLS-1$
    if ( !propFile.canRead() ) {
      InputStream in = Thread.currentThread().getContextClassLoader().getResourceAsStream( "quartz.properties" ); //$NON-NLS-1$
      if ( in != null ) {
        try {
          Properties props = new Properties();
          props.load( in );
          return props;
        } finally {
          in.close();
        }
      }
      return null; // Couldn't find properties file.
    } else {
      InputStream iStream = new BufferedInputStream( new FileInputStream( propFile ) );
      try {
        Properties props = new Properties();
        props.load( iStream );
        return props;
      } finally {
        try {
          iStream.close();
        } catch ( IOException ignored ) {
          boolean ignore = true; // close quietly
        }
      }
    }
  }

  /*
   * (non-Javadoc)
   *
   * @see org.pentaho.core.system.IPentahoSystemListener#shutdown()
   */
  public void shutdown() {
    if ( runQueue != null ) {
      runQueue.stop();
      runQueue = null;
    }
    if ( clockTimer != null ) {
      clockTimer.shutdownNow();
      clockTimer = null;
    }
    if ( mailTimer != null ) {
      mailTimer.shutdownNow();
      mailTimer = null;
    }
    try {
      QuartzScheduler scheduler = (QuartzScheduler) PentahoSystem.get( IScheduler.class, "IScheduler2", null ); //$NON-NLS-1$
      scheduler.getQuartzScheduler().shutdown();
    } catch ( SchedulerException e ) {
      e.printStackTrace();
    }
  }

  public Properties getQuartzProperties() {
    return quartzProperties;
  }

  public void setQuartzProperties( Properties quartzProperties ) {
    this.quartzProperties = quartzProperties;
    if ( quartzProperties != null ) {
      quartzPropertiesFile = null;
    }
  }

  public String getQuartzPropertiesFile() {
    return quartzPropertiesFile;
  }

  public void setQuartzPropertiesFile( String quartzPropertiesFile ) {
    this.quartzPropertiesFile = quartzPropertiesFile;
    if ( quartzPropertiesFile != null ) {
      quartzProperties = null;
    }
  }

  @Override public void init() throws PluginLifecycleException {
    logger.info("***************************************************************");
    logger.info("EmbeddedQuartzSystemListener initialized.");
    logger.info("***************************************************************");

    startup( PentahoSessionHolder.getSession() );
  }

  @Override public void loaded() throws PluginLifecycleException {

  }

  @Override public void unLoaded() throws PluginLifecycleException {
    shutdown();
  }
}
