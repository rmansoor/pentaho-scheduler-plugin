/* Copyright (c) 2026 CrossWalk Data. All rights reserved. */

package org.pentaho.platform.scheduler2.blockout;

import static org.junit.Assert.assertEquals;
import static org.junit.Assume.assumeTrue;

import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.Date;
import java.util.List;
import java.util.Properties;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;

import javax.sql.DataSource;

import org.junit.After;
import org.junit.Before;
import org.junit.BeforeClass;
import org.junit.Test;
import org.pentaho.platform.api.scheduler2.IBlockoutManager;
import org.pentaho.platform.api.scheduler2.IJob;
import org.pentaho.platform.api.scheduler2.IScheduler;
import org.pentaho.platform.scheduler2.quartz.BlockingQuartzJob;
import org.pentaho.platform.scheduler2.quartz.QuartzScheduler;
import org.postgresql.ds.PGSimpleDataSource;
import org.quartz.JobBuilder;
import org.quartz.JobDataMap;
import org.quartz.JobDetail;
import org.quartz.JobKey;
import org.quartz.Scheduler;
import org.quartz.SimpleScheduleBuilder;
import org.quartz.Trigger;
import org.quartz.TriggerBuilder;
import org.quartz.impl.StdSchedulerFactory;
import org.quartz.utils.ConnectionProvider;

/**
 * CWBA-1399: finding the blockouts, which the scheduler does before every run, on Quartz's JDBC store on PostgreSQL as
 * a server keeps its schedules (JobStoreTX, the JSON job data delegate). Prints how long it takes and how many jobs it
 * loaded for a given number of schedules. Needs a PostgreSQL server where the test may create and drop a database;
 * skipped otherwise:
 * <pre>
 * mvn -pl core test -Dtest=BlockoutLookupOnPostgresTest -Dquartz.it.postgresUrl=jdbc:postgresql://127.0.0.1:5432/postgres \
 *   -Dquartz.it.postgresUser=postgres -Dquartz.it.postgresPassword=... [-Dquartz.it.schedules=5000]
 * </pre>
 */
@SuppressWarnings( "nls" )
public class BlockoutLookupOnPostgresTest {

  private static String url;

  private static DataSource current;

  private String database;

  private Scheduler quartz;

  private final AtomicInteger loaded = new AtomicInteger();

  private QuartzScheduler scheduler;

  /**
   * Quartz's connections: one connection, kept open as a server's pool keeps them (the test uses one thread), so the
   * time measured is the queries', not the connection set-up's.
   */
  public static class TestConnections implements ConnectionProvider {
    private static Connection shared;

    @Override
    public synchronized Connection getConnection() throws SQLException {
      if ( shared == null || shared.isClosed() ) {
        shared = current.getConnection();
      }
      Connection target = shared;
      return (Connection) java.lang.reflect.Proxy.newProxyInstance( getClass().getClassLoader(),
        new Class<?>[] { Connection.class }, ( proxy, method, args ) -> {
          if ( "close".equals( method.getName() ) ) {
            if ( !target.getAutoCommit() ) {
              target.rollback();
            }
            return null;
          }
          try {
            return method.invoke( target, args );
          } catch ( java.lang.reflect.InvocationTargetException e ) {
            throw e.getCause();
          }
        } );
    }

    @Override
    public synchronized void shutdown() throws SQLException {
      if ( shared != null ) {
        shared.close();
        shared = null;
      }
    }

    @Override
    public void initialize() {
      // nothing to set up
    }
  }

  @BeforeClass
  public static void needsPostgres() {
    url = System.getProperty( "quartz.it.postgresUrl" );
    assumeTrue( "set -Dquartz.it.postgresUrl to run (a PostgreSQL server where a database may be created)",
      url != null && !url.isEmpty() );
  }

  @Before
  public void setUp() throws Exception {
    database = "quartz1399_" + UUID.randomUUID().toString().replace( "-", "" ).substring( 0, 12 );
    try ( Connection admin = admin(); Statement s = admin.createStatement() ) {
      s.execute( "create database " + database );
    }
    PGSimpleDataSource ds = new PGSimpleDataSource();
    ds.setURL( url.substring( 0, url.lastIndexOf( '/' ) + 1 ) + database );
    ds.setUser( System.getProperty( "quartz.it.postgresUser", "" ) );
    ds.setPassword( System.getProperty( "quartz.it.postgresPassword", "" ) );
    current = ds;
    try ( Connection c = ds.getConnection(); Statement s = c.createStatement();
          InputStream sql = getClass().getResourceAsStream( "/cwba1399/quartz-postgresql-tables.sql" ) ) {
      s.execute( new String( sql.readAllBytes(), StandardCharsets.UTF_8 ) );
    }

    Properties p = new Properties();
    p.setProperty( "org.quartz.scheduler.instanceName", database );
    p.setProperty( "org.quartz.threadPool.threadCount", "1" );
    p.setProperty( "org.quartz.jobStore.class", "org.quartz.impl.jdbcjobstore.JobStoreTX" );
    p.setProperty( "org.quartz.jobStore.driverDelegateClass",
      "org.pentaho.platform.scheduler2.quartz.jobdata.JsonPostgreSQLDelegate" );
    p.setProperty( "org.quartz.jobStore.tablePrefix", "QRTZ6_" );
    p.setProperty( "org.quartz.jobStore.dataSource", "qds" );
    p.setProperty( "org.quartz.dataSource.qds.connectionProvider.class", TestConnections.class.getName() );
    StdSchedulerFactory factory = new StdSchedulerFactory( p );
    quartz = factory.getScheduler();
    scheduler = new QuartzScheduler( factory ) {
      @Override
      protected Trigger getSingleJobTrigger( JobKey jobKey ) throws org.quartz.SchedulerException {
        loaded.incrementAndGet();
        return super.getSingleJobTrigger( jobKey );
      }
    };
  }

  @After
  public void tearDown() throws Exception {
    if ( quartz != null ) {
      quartz.shutdown();
    }
    try ( Connection admin = admin(); Statement s = admin.createStatement() ) {
      s.execute( "drop database if exists " + database + " with ( force )" );
    }
  }

  @Test
  public void findsTheBlockoutsAmongManySchedules() throws Exception {
    int schedules = Integer.getInteger( "quartz.it.schedules", 2000 );
    long t0 = System.currentTimeMillis();
    for ( int i = 0; i < schedules; i++ ) {
      String user = "user" + ( i % 500 );
      add( user, "Report " + i, false );
    }
    add( "admin", IBlockoutManager.BLOCK_OUT_JOB_NAME, true );
    add( "admin", IBlockoutManager.BLOCK_OUT_JOB_NAME, true );
    System.out.println( "CWBA-1399 created " + schedules + " schedules in " + ( System.currentTimeMillis() - t0 )
      + " ms" );

    PentahoBlockoutManager blockouts = new PentahoBlockoutManager() {
      @Override
      protected IScheduler getScheduler() {
        return scheduler;
      }
    };
    blockouts.getBlockOutJobs(); // warm up
    int rounds = 5;
    loaded.set( 0 );
    long start = System.nanoTime();
    List<IJob> found = null;
    for ( int i = 0; i < rounds; i++ ) {
      found = blockouts.getBlockOutJobs();
    }
    long perLookupMs = ( System.nanoTime() - start ) / rounds / 1_000_000;
    System.out.println( "CWBA-1399 schedules=" + schedules + " blockout lookup " + perLookupMs + " ms, jobs loaded "
      + loaded.get() / rounds );
    assertEquals( 2, found.size() );
    assertEquals( "only the blockouts are read, not every schedule", 2, loaded.get() / rounds );
    assertEquals( 1000L, ( (Number) found.get( 0 ).getJobTrigger().getDuration() ).longValue() );
  }

  /** A schedule as the server stores one: key user TAB name TAB id in the user's group, every 450 s. */
  private void add( String user, String name, boolean blockout ) throws Exception {
    JobDataMap data = new JobDataMap();
    data.put( "actionUser", user );
    data.put( "lineage-id", UUID.randomUUID().toString() );
    data.put( "inputFile", "/home/" + user + "/" + name + ".prpt" );
    data.put( "outputFile", "/home/" + user + "/" + name + ".*" );
    data.put( "uiPassParam", "PDF" );
    data.put( "ActionAdapterQuartzJob-ActionClass", "org.pentaho.reporting.platform.plugin.SimpleReportingAction" );
    if ( blockout ) {
      data.put( IBlockoutManager.DURATION_PARAM, 1000L );
    }
    JobDetail job = JobBuilder.newJob( BlockingQuartzJob.class )
      .withIdentity( user + "\t" + name + "\t" + UUID.randomUUID(), user ).usingJobData( data ).build();
    Trigger trigger = TriggerBuilder.newTrigger().withIdentity( job.getKey().getName(), user ).forJob( job )
      .startAt( new Date( System.currentTimeMillis() + 3_600_000L ) )
      .withSchedule( SimpleScheduleBuilder.repeatSecondlyForever( 450 ) ).build();
    quartz.scheduleJob( job, trigger );
  }

  private static Connection admin() throws SQLException {
    return DriverManager.getConnection( url, System.getProperty( "quartz.it.postgresUser", "" ),
      System.getProperty( "quartz.it.postgresPassword", "" ) );
  }
}
