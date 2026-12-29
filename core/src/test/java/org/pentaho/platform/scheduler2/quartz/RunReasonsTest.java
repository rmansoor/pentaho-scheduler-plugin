// SPDX-FileCopyrightText: 2026 CrossWalk Data
// SPDX-License-Identifier: LicenseRef-CrossWalk-Proprietary
package org.pentaho.platform.scheduler2.quartz;

import org.junit.After;
import org.junit.Assume;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.junit.runners.Parameterized;
import org.quartz.JobBuilder;
import org.quartz.JobDataMap;
import org.quartz.JobDetail;
import org.quartz.JobExecutionContext;
import org.quartz.JobExecutionException;
import org.quartz.JobKey;

import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Date;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * CWBA-1023: every failed run keeps why, in the run journal and the last-failure table, on each repository database.
 * H2 runs in the compatibility mode of each database we support; a real PostgreSQL runs when {@code HELIX_TEST_PG_URL}
 * (with {@code HELIX_TEST_PG_USER} and {@code HELIX_TEST_PG_PASSWORD}) is set, as CI does.
 */
@RunWith( Parameterized.class )
public class RunReasonsTest {

  private static final long T0 = 1_766_400_000_000L;

  @Parameterized.Parameters( name = "{0}" )
  public static Collection<Object[]> databases() {
    List<Object[]> out = new ArrayList<>();
    for ( String mode : new String[] { "", "PostgreSQL", "MySQL", "MSSQLServer", "Oracle" } ) {
      out.add( new Object[] { "h2" + ( mode.isEmpty() ? "" : "-" + mode ), mode } );
    }
    out.add( new Object[] { "postgresql", null } );
    return out;
  }

  private final String name;
  private final String h2Mode;
  private String url;
  private String user;
  private String password;
  private String prefix;
  private Connection keepAlive;
  private final JobKey job = new JobKey( "suzy\tReport\t1", "suzy" );
  private long now = T0;

  public RunReasonsTest( String name, String h2Mode ) {
    this.name = name;
    this.h2Mode = h2Mode;
  }

  @Before
  public void setUp() throws Exception {
    if ( h2Mode == null ) {
      url = System.getenv( "HELIX_TEST_PG_URL" );
      Assume.assumeTrue( "no PostgreSQL given (HELIX_TEST_PG_URL)", url != null && !url.isBlank() );
      user = System.getenv( "HELIX_TEST_PG_USER" );
      password = System.getenv( "HELIX_TEST_PG_PASSWORD" );
    } else {
      url = "jdbc:h2:mem:cwba1023-" + UUID.randomUUID() + ";DB_CLOSE_DELAY=-1" + ( h2Mode.isEmpty() ? "" : ";MODE=" + h2Mode );
    }
    // own tables per test, so a shared PostgreSQL needs no cleaning between runs
    prefix = "T" + UUID.randomUUID().toString().replace( "-", "" ).substring( 0, 10 ).toUpperCase( Locale.ROOT ) + "_";
    keepAlive = connect();
  }

  @After
  public void tearDown() throws Exception {
    if ( keepAlive == null ) {
      return;
    }
    if ( h2Mode == null ) {
      for ( String t : new String[] { "HELIX_RUNS", "HELIX_LAST_FAILURE" } ) {
        try ( Statement s = keepAlive.createStatement() ) {
          s.execute( "DROP TABLE " + prefix + t );
        } catch ( SQLException ignored ) {
          // not made by this test
        }
      }
    }
    keepAlive.close();
  }

  private Connection connect() throws SQLException {
    Connection c = user == null ? DriverManager.getConnection( url ) : DriverManager.getConnection( url, user, password );
    c.setAutoCommit( true );
    return c;
  }

  private RunJournal journal( String server ) {
    return new RunJournal( this::connect, prefix, "S", server, () -> now );
  }

  private LastRunFailures failures() {
    return new LastRunFailures( this::connect, prefix, "S", () -> now );
  }

  private JobExecutionContext run( long due, String reason, String code ) {
    JobExecutionContext c = mock( JobExecutionContext.class );
    JobDetail detail = JobBuilder.newJob( BlockingQuartzJob.class ).withIdentity( job ).build();
    when( c.getJobDetail() ).thenReturn( detail );
    when( c.getScheduledFireTime() ).thenReturn( new Date( due ) );
    when( c.getFireTime() ).thenReturn( new Date( due ) );
    when( c.getMergedJobDataMap() ).thenReturn( new JobDataMap() );
    when( c.get( LastRunFailures.REASON ) ).thenReturn( reason );
    when( c.get( RunFailureCodes.KEY ) ).thenReturn( code );
    return c;
  }

  private RunJournal.Run failedRun( RunJournal j, long due, String reason, String code ) throws Exception {
    JobExecutionContext c = run( due, reason, code );
    j.jobToBeExecuted( c );
    j.jobWasExecuted( c, new JobExecutionException( "jdbc:postgresql://db.internal/app password=hunter2" ) );
    return j.find( job, due );
  }

  /** The tables as the version before CWBA-1023 made them, with a run and a failure in each. */
  private void oldTables() throws SQLException {
    try ( Statement s = keepAlive.createStatement() ) {
      s.execute( "CREATE TABLE " + prefix + "HELIX_RUNS (SCHED_NAME VARCHAR(120) NOT NULL, JOB_NAME VARCHAR(200) NOT NULL,"
        + " JOB_GROUP VARCHAR(200) NOT NULL, DUE_TIME NUMERIC(19, 0) NOT NULL, STARTED NUMERIC(19, 0) NOT NULL,"
        + " ENDED NUMERIC(19, 0), STATE VARCHAR(16) NOT NULL, INSTANCE_NAME VARCHAR(200) NOT NULL,"
        + " INTERRUPTED_ON VARCHAR(200), PRIMARY KEY (SCHED_NAME, JOB_NAME, JOB_GROUP, DUE_TIME))" );
      s.execute( "CREATE TABLE " + prefix + "HELIX_LAST_FAILURE (SCHED_NAME VARCHAR(120) NOT NULL, JOB_NAME VARCHAR(200)"
        + " NOT NULL, JOB_GROUP VARCHAR(200) NOT NULL, FAILED_AT NUMERIC(19, 0) NOT NULL, REASON VARCHAR(1000),"
        + " ONCE SMALLINT NOT NULL, JOB_TITLE VARCHAR(200), INPUT_FILE VARCHAR(1000),"
        + " PRIMARY KEY (SCHED_NAME, JOB_NAME, JOB_GROUP))" );
      s.execute( "INSERT INTO " + prefix + "HELIX_LAST_FAILURE (SCHED_NAME, JOB_NAME, JOB_GROUP, FAILED_AT, ONCE)"
        + " VALUES ('S', 'old', 'suzy', " + T0 + ", 0)" );
    }
    try ( java.sql.PreparedStatement p = keepAlive.prepareStatement( "INSERT INTO " + prefix + "HELIX_RUNS (SCHED_NAME,"
      + " JOB_NAME, JOB_GROUP, DUE_TIME, STARTED, ENDED, STATE, INSTANCE_NAME) VALUES ('S', ?, ?, ?, ?, ?, 'FAILED', 'a')" ) ) {
      p.setString( 1, job.getName() );
      p.setString( 2, job.getGroup() );
      p.setLong( 3, T0 - 60_000 );
      p.setLong( 4, T0 - 60_000 );
      p.setLong( 5, T0 - 59_000 );
      p.executeUpdate();
    }
  }

  @Test
  public void aFailedRunKeepsTheActionsSentenceAndItsCode() throws Exception {
    RunJournal.Run r = failedRun( journal( "a" ), T0, "The report's data source can't be reached. Ask an administrator.", null );
    assertEquals( RunJournal.FAILED, r.state );
    assertEquals( "The report's data source can't be reached. Ask an administrator.", r.reason );
    assertEquals( RunFailureCodes.ACTION, r.reasonCode );
  }

  @Test
  public void withoutASentenceTheServersCodeIsKeptAndNeverTheExceptionsMessage() throws Exception {
    RunJournal j = journal( "a" );
    RunJournal.Run r = failedRun( j, T0, null, RunFailureCodes.NOT_FOUND );
    assertNull( r.reason );
    assertEquals( RunFailureCodes.NOT_FOUND, r.reasonCode );
    RunJournal.Run other = failedRun( j, T0 + 5_000, null, null );
    assertNull( other.reason );
    assertEquals( RunFailureCodes.OTHER, other.reasonCode );
    RunJournal.Run unknown = failedRun( j, T0 + 10_000, null, "SOMETHING_NEW" );
    assertEquals( RunFailureCodes.OTHER, unknown.reasonCode );
  }

  @Test
  public void aSentenceWithAJdbcUrlOrAPasswordIsDropped() throws Exception {
    RunJournal j = journal( "a" );
    RunJournal.Run jdbc = failedRun( j, T0, "Couldn't connect to jdbc:postgresql://db.internal:5432/sales", RunFailureCodes.ACTION );
    assertNull( jdbc.reason );
    assertEquals( "a dropped sentence falls back to what the server could tell", RunFailureCodes.OTHER, jdbc.reasonCode );
    RunJournal.Run secret = failedRun( j, T0 + 5_000, "Login failed: password=hunter2", null );
    assertNull( secret.reason );
    assertEquals( RunFailureCodes.OTHER, secret.reasonCode );

    LastRunFailures f = failures();
    f.failed( job, T0, "Couldn't connect to jdbc:mysql://10.0.0.5/app", RunFailureCodes.ACTION, false, "Report", "/a.prpt" );
    LastRunFailures.Failure last = f.all().get( job );
    assertNull( last.reason );
    assertEquals( RunFailureCodes.OTHER, last.code );
  }

  @Test
  public void aLongSentenceIsCutTo1000CharactersAfterCleaning() throws Exception {
    String longer = "The output folder is full. " + "x".repeat( 1500 );
    RunJournal.Run r = failedRun( journal( "a" ), T0, longer, null );
    assertTrue( r.reason.length() <= FailureReasons.LONGEST );
    assertTrue( r.reason.startsWith( "The output folder is full." ) );
    failures().failed( job, T0, longer, null, false, "Report", "/a.prpt" );
    assertTrue( failures().all().get( job ).reason.length() <= FailureReasons.LONGEST );
  }

  @Test
  public void aRunThatWorksOrStartsAgainHasNoReason() throws Exception {
    RunJournal j = journal( "a" );
    failedRun( j, T0, "The output folder is full.", null );
    JobExecutionContext again = run( T0, null, null );
    j.jobToBeExecuted( again );
    assertNull( j.find( job, T0 ).reason );
    j.jobWasExecuted( again, null );
    RunJournal.Run done = j.find( job, T0 );
    assertEquals( RunJournal.DONE, done.state );
    assertNull( done.reason );
    assertNull( done.reasonCode );
  }

  @Test
  public void olderTablesGetTheColumnsInPlaceAndTheirRowsReadAsOther() throws Exception {
    oldTables();
    RunJournal j = journal( "a" );
    List<RunJournal.Run> before = j.list( job, 10 ); // reading alone adds the columns
    assertEquals( 1, before.size() );
    assertNull( before.get( 0 ).reasonCode );
    Map<String, Object> events = SharedStoreStatus.runEvents( j, job, 10 );
    @SuppressWarnings( "unchecked" )
    Map<String, Object> old = ( (List<Map<String, Object>>) events.get( "events" ) ).get( 0 );
    assertEquals( RunFailureCodes.OTHER, old.get( "reasonCode" ) );
    assertNull( old.get( "reason" ) );

    RunJournal.Run now1023 = failedRun( j, T0, null, RunFailureCodes.NOT_ALLOWED );
    assertEquals( RunFailureCodes.NOT_ALLOWED, now1023.reasonCode );

    LastRunFailures f = failures();
    assertEquals( RunFailureCodes.OTHER, f.all().get( new JobKey( "old", "suzy" ) ).code );
    f.failed( job, T0, null, RunFailureCodes.NOT_FOUND, false, "Report", "/a.prpt" );
    assertEquals( RunFailureCodes.NOT_FOUND, f.all().get( job ).code );
  }

  @Test
  public void twoServersAddingTheColumnsAtOnceBothSucceed() throws Exception {
    // A cluster shares a server database; H2 in memory can't be one, and its own concurrent ALTER loses the table for
    // the other connections. On H2, aColumnAnotherServerAddedFirstCountsAsAdded covers the same case one after another.
    Assume.assumeTrue( "needs a real database: CI's PostgreSQL", h2Mode == null );
    oldTables();
    int servers = 4;
    ExecutorService pool = Executors.newFixedThreadPool( servers );
    CountDownLatch go = new CountDownLatch( 1 );
    try {
      List<Future<Void>> done = new ArrayList<>();
      for ( int i = 0; i < servers; i++ ) {
        Callable<Void> add = () -> {
          try ( Connection c = connect() ) {
            go.await();
            TableColumns.ensure( c, prefix + "HELIX_RUNS", "REASON", "VARCHAR(1000)" );
            TableColumns.ensure( c, prefix + "HELIX_RUNS", "REASON_CODE", "VARCHAR(32)" );
          }
          return null;
        };
        done.add( pool.submit( add ) );
      }
      go.countDown();
      for ( Future<Void> f : done ) {
        f.get(); // none failed
      }
    } finally {
      pool.shutdownNow();
    }
    assertTrue( TableColumns.has( keepAlive, prefix + "HELIX_RUNS", "REASON" ) );
    assertTrue( TableColumns.has( keepAlive, prefix + "HELIX_RUNS", "REASON_CODE" ) );
    // and once there, adding again is nothing
    TableColumns.ensure( keepAlive, prefix + "HELIX_RUNS", "REASON", "VARCHAR(1000)" );
  }

  @Test
  public void aColumnAnotherServerAddedFirstCountsAsAdded() throws Exception {
    oldTables();
    try ( Statement s = keepAlive.createStatement() ) {
      s.execute( "ALTER TABLE " + prefix + "HELIX_RUNS ADD REASON VARCHAR(1000)" );
    }
    TableColumns.ensure( keepAlive, prefix + "HELIX_RUNS", "REASON", "VARCHAR(1000)" );
    assertTrue( TableColumns.has( keepAlive, prefix + "HELIX_RUNS", "REASON" ) );
  }

  @Test
  public void deletingAScheduleDeletesItsRunsForEveryServer() throws Exception {
    RunJournal a = journal( "a" );
    RunJournal b = journal( "b" ); // another server on the same shared store
    failedRun( a, T0, "The output folder is full.", null );
    JobExecutionContext onB = run( T0 + 5_000, null, null );
    b.jobToBeExecuted( onB );
    b.jobWasExecuted( onB, null );
    JobKey other = new JobKey( "suzy\tOther\t2", "suzy" );
    assertEquals( 2, a.list( job, 10 ).size() );
    a.forget( job );
    assertTrue( a.list( job, 10 ).isEmpty() );
    assertTrue( b.list( job, 10 ).isEmpty() );
    assertTrue( a.list( other, 10 ).isEmpty() );
  }

  @Test
  public void theHistoryGivesTheReasonOfFailedRunsOnly() throws Exception {
    RunJournal j = journal( "a" );
    failedRun( j, T0, "The output folder is full.", null );
    JobExecutionContext ok = run( T0 + 5_000, null, null );
    j.jobToBeExecuted( ok );
    j.jobWasExecuted( ok, null );
    @SuppressWarnings( "unchecked" )
    List<Map<String, Object>> events = (List<Map<String, Object>>) SharedStoreStatus.runEvents( j, job, 10 ).get( "events" );
    assertFalse( events.get( 0 ).containsKey( "reason" ) );
    assertEquals( "The output folder is full.", events.get( 1 ).get( "reason" ) );
    assertEquals( RunFailureCodes.ACTION, events.get( 1 ).get( "reasonCode" ) );
  }
}
