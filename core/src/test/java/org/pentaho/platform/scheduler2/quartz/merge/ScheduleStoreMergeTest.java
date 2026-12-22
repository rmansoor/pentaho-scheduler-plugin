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

import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.pentaho.platform.scheduler2.quartz.BlockingQuartzJob;
import org.pentaho.platform.web.http.api.resources.RepositoryFileStreamProvider;
import org.quartz.CronScheduleBuilder;
import org.quartz.JobBuilder;
import org.quartz.JobDataMap;
import org.quartz.JobDetail;
import org.quartz.JobKey;
import org.quartz.SimpleScheduleBuilder;
import org.quartz.Trigger;
import org.quartz.TriggerBuilder;
import org.quartz.TriggerKey;
import org.pentaho.platform.scheduler2.quartz.QuartzSchedulerAvailability;
import org.quartz.impl.jdbcjobstore.JobStoreTX;
import org.quartz.spi.OperableTrigger;

import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.PrintWriter;
import java.io.StringWriter;
import java.nio.charset.StandardCharsets;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Date;
import java.util.List;
import java.util.Properties;
import java.util.TimeZone;
import java.util.UUID;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

public class ScheduleStoreMergeTest {

  private static final String REPORT = "/public/Steel Wheels/Inventory.prpt";
  private static final String CRON = "0 0 3 * * ?";

  private ScheduleStoreMerge.StoreConfig s1;
  private ScheduleStoreMerge.StoreConfig s2;
  private ScheduleStoreMerge.StoreConfig target;
  private final List<JobStoreTX> open = new ArrayList<>();

  @Before
  public void setUp() throws Exception {
    s1 = store( "server1" );
    s2 = store( "server2" );
    target = store( ScheduleStoreMerge.TARGET );
  }

  @After
  public void tearDown() {
    open.forEach( JobStoreTX::shutdown );
  }

  @Test
  public void dryRunWritesNothingAndListsEveryDroppedDuplicateWithItsServer() throws Exception {
    add( s1, "admin", "Inventory nightly", cron( CRON, 1_000 ), "/public", "pageable/pdf", false );
    add( s1, "suzy", "Suzy nightly", cron( CRON, 1_000 ), "/home/suzy", "pageable/pdf", false );
    add( s2, "admin", "Inventory nightly", cron( CRON, 9_000 ), "/public", "pageable/pdf", false );
    add( s2, "admin", "Inventory copy", cron( CRON, 5_000 ), "/public", "pageable/pdf", false );
    add( s2, "admin", "Inventory csv", cron( CRON, 1_000 ), "/public", "table/csv", false );

    ScheduleStoreMerge m = merge( false, false );
    ScheduleStoreMerge.Result r = m.merge();

    assertEquals( 3, r.keptCount() );
    assertEquals( 2, r.droppedCount() );
    assertEquals( 0, r.written() );
    assertEquals( 0, jobs( target ) );
    String report = m.report( r );
    assertTrue( report, report.contains( "dry run: nothing written" ) );
    assertTrue( report, report.contains( "server2  owner admin  \"Inventory nightly\"" ) );
    assertTrue( report, report.contains( "server2  owner admin  \"Inventory copy\"" ) );
    assertTrue( report, report.contains( "from server1" ) );
    assertTrue( report, report.contains( "Run again with --apply" ) );
  }

  @Test
  public void applyKeepsOwnerIdParametersNextRunAndPausedState() throws Exception {
    JobKey nightly = add( s1, "admin", "Inventory nightly", cron( CRON, 1_000 ), "/public", "pageable/pdf", false );
    JobKey once = add( s2, "suzy", "Load once", once( 1_900_000_000_000L ), "/home/suzy", "x", true );
    OperableTrigger before = open( s1, true ).getTriggersForJob( nightly ).get( 0 );

    ScheduleStoreMerge.Result r = merge( true, false ).merge();

    assertEquals( 2, r.written() );
    JobStoreTX t = open( target, true );
    JobDetail copied = t.retrieveJob( nightly );
    assertNotNull( copied );
    assertEquals( "admin", copied.getKey().getGroup() );
    assertEquals( "admin", copied.getJobDataMap().get( ScheduleStoreMerge.ACTION_USER ) );
    assertEquals( "pageable/pdf", copied.getJobDataMap().get( "output-target" ) );
    OperableTrigger after = t.getTriggersForJob( nightly ).get( 0 );
    assertEquals( before.getNextFireTime(), after.getNextFireTime() );
    assertEquals( before.getCalendarName(), after.getCalendarName() );
    assertNotNull( t.retrieveCalendar( after.getCalendarName() ) );

    JobDetail suzy = t.retrieveJob( once );
    assertEquals( "suzy", suzy.getKey().getGroup() );
    assertEquals( "suzy", suzy.getJobDataMap().get( ScheduleStoreMerge.ACTION_USER ) );
    TriggerKey onceTrigger = t.getTriggersForJob( once ).get( 0 ).getKey();
    assertEquals( Trigger.TriggerState.PAUSED, t.getTriggerState( onceTrigger ) );
  }

  @Test
  public void sourcesAreNeverChanged() throws Exception {
    add( s1, "admin", "Inventory nightly", cron( CRON, 1_000 ), "/public", "pageable/pdf", false );
    add( s2, "admin", "Inventory nightly", cron( CRON, 2_000 ), "/public", "pageable/pdf", true );
    String one = snapshot( s1 );
    String two = snapshot( s2 );

    merge( true, false ).merge();

    assertEquals( one, snapshot( s1 ) );
    assertEquals( two, snapshot( s2 ) );
  }

  @Test
  public void refusesATargetWithSchedulesUnlessIntoExisting() throws Exception {
    add( target, "admin", "Inventory nightly", cron( CRON, 7_000 ), "/public", "pageable/pdf", false );
    add( s1, "admin", "Inventory nightly", cron( CRON, 1_000 ), "/public", "pageable/pdf", false );
    add( s1, "admin", "Inventory weekly", cron( "0 0 3 ? * MON", 1_000 ), "/public", "pageable/pdf", false );
    String targetBefore = snapshot( target );

    ScheduleStoreMerge refusing = merge( true, false );
    ScheduleStoreMerge.Result refused = refusing.merge();
    assertTrue( refused.refused() );
    assertEquals( targetBefore, snapshot( target ) );
    assertTrue( refusing.report( refused ).contains( "--into-existing" ) );

    ScheduleStoreMerge into = merge( true, true );
    ScheduleStoreMerge.Result r = into.merge();
    assertFalse( r.refused() );
    assertEquals( 1, r.written() );
    assertEquals( 1, r.droppedCount() );
    assertTrue( into.report( r ), into.report( r ).contains( "from target" ) );
    assertEquals( 2, jobs( target ) );
  }

  @Test
  public void aSecondRunIntoExistingFindsEverythingAlreadyThere() throws Exception {
    add( s1, "admin", "Inventory nightly", cron( CRON, 1_000 ), "/public", "pageable/pdf", false );
    add( s2, "suzy", "Load once", once( 1_900_000_000_000L ), "/home/suzy", "x", false );
    merge( true, false ).merge();

    ScheduleStoreMerge.Result again = merge( true, true ).merge();

    assertEquals( 0, again.written() );
    assertEquals( 2, again.droppedCount() );
    assertEquals( 2, jobs( target ) );
  }

  @Test
  public void onlyTheFiveFieldsDecideWhatIsTheSameSchedule() throws Exception {
    add( s1, "admin", "a", cron( CRON, 1_000 ), "/public", "pageable/pdf", false );
    add( s2, "suzy", "b", cron( CRON, 1_000 ), "/public", "pageable/pdf", false ); // other owner
    add( s2, "admin", "c", cron( "0 0 4 * * ?", 1_000 ), "/public", "pageable/pdf", false ); // other trigger
    add( s2, "admin", "d", cron( CRON, 1_000 ), "/home/admin", "pageable/pdf", false ); // other output folder
    add( s2, "admin", "e", cron( CRON, 1_000 ), "/public", "table/excel", false ); // other parameter
    addWithInput( s2, "admin", "f", cron( CRON, 1_000 ), "/public/other.prpt" ); // other input file
    add( s2, "admin", "g", cron( CRON, 86_400_000 ), "/public", "pageable/pdf", false ); // only the start time
    ScheduleStoreMerge.Result r = merge( false, false ).merge();

    assertEquals( 6, r.keptCount() );
    assertEquals( 1, r.droppedCount() );
  }

  @Test
  public void aDifferentScheduleUnderTheSameIdIsReportedNotCopied() throws Exception {
    String id = "admin\tshared\t" + UUID.randomUUID();
    add( s1, "admin", id, cron( CRON, 1_000 ), "/public", "pageable/pdf", false, REPORT );
    add( s2, "admin", id, cron( "0 0 9 * * ?", 1_000 ), "/public", "pageable/pdf", false, REPORT );

    ScheduleStoreMerge m = merge( true, false );
    ScheduleStoreMerge.Result r = m.merge();

    assertEquals( 1, r.written() );
    assertEquals( 1, r.conflictCount() );
    assertTrue( m.report( r ).contains( "same id as a different schedule from server1" ) );
  }

  @Test
  public void commandLineRefusesWithExitCodeTwoAndNeedsSources() throws Exception {
    add( target, "admin", "Inventory nightly", cron( CRON, 7_000 ), "/public", "pageable/pdf", false );
    File cfg = File.createTempFile( "merge", ".properties" );
    cfg.deleteOnExit();
    Properties p = new Properties();
    p.setProperty( "sources", "server1" );
    p.setProperty( "source.server1.url", s1.url );
    p.setProperty( "target.url", target.url );
    try ( FileOutputStream o = new FileOutputStream( cfg ) ) {
      p.store( o, null );
    }
    StringWriter out = new StringWriter();
    assertEquals( ScheduleStoreMerge.EXIT_REFUSED,
      ScheduleStoreMerge.run( new String[] { "--config", cfg.getPath(), "--apply" }, new PrintWriter( out ) ) );
    assertTrue( out.toString(), out.toString().contains( "REFUSED" ) );

    p.remove( "sources" );
    try ( FileOutputStream o = new FileOutputStream( cfg ) ) {
      p.store( o, null );
    }
    assertEquals( ScheduleStoreMerge.EXIT_ERROR,
      ScheduleStoreMerge.run( new String[] { "--config", cfg.getPath() }, new PrintWriter( new StringWriter() ) ) );
    assertEquals( ScheduleStoreMerge.EXIT_ERROR,
      ScheduleStoreMerge.run( new String[] { "--wipe" }, new PrintWriter( new StringWriter() ) ) );
  }

  // ---- helpers

  private ScheduleStoreMerge merge( boolean apply, boolean intoExisting ) {
    return new ScheduleStoreMerge( Arrays.asList( s1, s2 ), target, apply, intoExisting );
  }

  private ScheduleStoreMerge.StoreConfig store( String name ) throws Exception {
    String url = "jdbc:h2:mem:cwba609-" + name + "-" + UUID.randomUUID() + ";DB_CLOSE_DELAY=-1";
    String ddl;
    try ( InputStream in = JobStoreTX.class.getResourceAsStream( "/org/quartz/impl/jdbcjobstore/tables_h2.sql" ) ) {
      ddl = new String( in.readAllBytes(), StandardCharsets.UTF_8 );
    }
    try ( Connection c = DriverManager.getConnection( url ); Statement s = c.createStatement() ) {
      StringBuilder clean = new StringBuilder();
      for ( String line : ddl.split( "\n" ) ) {
        if ( !line.trim().startsWith( "--" ) ) {
          clean.append( line ).append( '\n' );
        }
      }
      for ( String stmt : clean.toString().split( ";" ) ) {
        if ( !stmt.isBlank() && !stmt.trim().toUpperCase().startsWith( "COMMIT" ) ) {
          s.execute( stmt.replace( "QRTZ_", "QRTZ6_" ).replace( " IMAGE", " BLOB" ) );
        }
      }
    }
    return new ScheduleStoreMerge.StoreConfig( name, url, null, null, "QRTZ6_", "PentahoQuartzScheduler",
      "org.quartz.impl.jdbcjobstore.StdJDBCDelegate" );
  }

  private JobStoreTX open( ScheduleStoreMerge.StoreConfig s, boolean readOnly ) throws Exception {
    JobStoreTX js = StoreAccess.open( s, readOnly );
    open.add( js );
    return js;
  }

  private static TriggerBuilder<? extends Trigger> cron( String expr, long start ) {
    return TriggerBuilder.newTrigger().startAt( new Date( 1_798_000_000_000L + start ) )
      .withSchedule( CronScheduleBuilder.cronSchedule( expr ).inTimeZone( TimeZone.getTimeZone( "UTC" ) ) );
  }

  private static TriggerBuilder<? extends Trigger> once( long at ) {
    return TriggerBuilder.newTrigger().startAt( new Date( at ) )
      .withSchedule( SimpleScheduleBuilder.simpleSchedule().withRepeatCount( 0 ) );
  }

  private JobKey add( ScheduleStoreMerge.StoreConfig s, String owner, String name, TriggerBuilder<? extends Trigger> tb,
                      String outputFolder, String outputTarget, boolean paused ) throws Exception {
    return add( s, owner, owner + "\t" + name + "\t" + UUID.randomUUID(), tb, outputFolder, outputTarget, paused,
      REPORT );
  }

  private JobKey addWithInput( ScheduleStoreMerge.StoreConfig s, String owner, String name,
                               TriggerBuilder<? extends Trigger> tb, String input ) throws Exception {
    return add( s, owner, owner + "\t" + name + "\t" + UUID.randomUUID(), tb, "/public", "pageable/pdf", false,
      input );
  }

  private JobKey add( ScheduleStoreMerge.StoreConfig s, String owner, String id, TriggerBuilder<? extends Trigger> tb,
                      String outputFolder, String outputTarget, boolean paused, String input ) throws Exception {
    String name = id.split( "\t" )[ 1 ];
    JobDataMap data = new JobDataMap();
    data.put( ScheduleStoreMerge.ACTION_USER, owner );
    data.put( ScheduleStoreMerge.STREAM_PROVIDER,
      new RepositoryFileStreamProvider( input, outputFolder + "/" + name + ".*", true ) );
    data.put( "output-target", outputTarget );
    data.put( "lineage-id", UUID.randomUUID().toString() );
    data.put( "timezone", "UTC" );
    JobKey key = new JobKey( id, owner );
    JobDetail job = JobBuilder.newJob( BlockingQuartzJob.class ).withIdentity( key ).usingJobData( data ).build();
    JobStoreTX js = open( s, false );
    Trigger built = tb.withIdentity( id, owner ).forJob( key ).build();
    OperableTrigger t = (OperableTrigger) built;
    if ( built instanceof org.quartz.CronTrigger ) {
      QuartzSchedulerAvailability cal = new QuartzSchedulerAvailability( new Date( 1_798_000_000_000L ), null );
      js.storeCalendar( id, cal, false, false );
      t.setCalendarName( id );
    }
    t.computeFirstFireTime( null );
    js.storeJobAndTrigger( job, t );
    if ( paused ) {
      js.pauseTrigger( t.getKey() );
    }
    return key;
  }

  private static int jobs( ScheduleStoreMerge.StoreConfig s ) throws Exception {
    try ( Connection c = DriverManager.getConnection( s.url ); Statement st = c.createStatement();
          ResultSet r = st.executeQuery( "SELECT COUNT(*) FROM QRTZ6_JOB_DETAILS" ) ) {
      r.next();
      return r.getInt( 1 );
    }
  }

  private static String snapshot( ScheduleStoreMerge.StoreConfig s ) throws Exception {
    StringBuilder b = new StringBuilder();
    try ( Connection c = DriverManager.getConnection( s.url ); Statement st = c.createStatement() ) {
      for ( String table : new String[] { "JOB_DETAILS", "TRIGGERS", "CRON_TRIGGERS", "SIMPLE_TRIGGERS", "CALENDARS",
        "LOCKS", "PAUSED_TRIGGER_GRPS" } ) {
        try ( ResultSet r = st.executeQuery( "SELECT * FROM QRTZ6_" + table + " ORDER BY 1, 2" ) ) {
          int n = r.getMetaData().getColumnCount();
          while ( r.next() ) {
            b.append( table );
            for ( int i = 1; i <= n; i++ ) {
              Object v = r.getObject( i );
              b.append( '|' ).append( v instanceof byte[] ? Arrays.hashCode( (byte[]) v )
                : v instanceof java.sql.Blob ? Arrays.hashCode( ( (java.sql.Blob) v ).getBytes( 1,
                (int) ( (java.sql.Blob) v ).length() ) ) : v );
            }
            b.append( '\n' );
          }
        }
      }
    }
    return b.toString();
  }
}
