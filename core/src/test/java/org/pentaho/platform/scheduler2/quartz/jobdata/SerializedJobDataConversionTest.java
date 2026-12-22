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

package org.pentaho.platform.scheduler2.quartz.jobdata;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Paths;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.Date;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.pentaho.platform.scheduler2.quartz.BlockingQuartzJob;
import org.pentaho.platform.scheduler2.quartz.QuartzSchedulerAvailability;
import org.quartz.JobBuilder;
import org.quartz.JobDataMap;
import org.quartz.JobDetail;
import org.quartz.JobKey;
import org.quartz.SimpleScheduleBuilder;
import org.quartz.TriggerBuilder;
import org.quartz.TriggerKey;
import org.quartz.impl.jdbcjobstore.JobStoreTX;
import org.quartz.impl.jdbcjobstore.StdJDBCDelegate;
import org.quartz.simpl.CascadingClassLoadHelper;
import org.quartz.spi.OperableTrigger;
import org.quartz.utils.ConnectionProvider;
import org.quartz.utils.DBConnectionManager;

/** The one-time conversion on a real Quartz store (H2), written by Quartz in the earlier format. */
public class SerializedJobDataConversionTest {

  private static final String SCHED = "PentahoQuartzScheduler";
  private static final AtomicInteger SEQ = new AtomicInteger();
  private String url;
  private final List<JobStoreTX> stores = new ArrayList<>();

  @Before
  public void setUp() throws Exception {
    url = "jdbc:h2:mem:cwba613-" + UUID.randomUUID() + ";DB_CLOSE_DELAY=-1";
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
    JobDataFormatTest.Trap.MADE.set( 0 );
  }

  @After
  public void tearDown() {
    for ( JobStoreTX s : stores ) {
      s.shutdown();
    }
  }

  private JobStoreTX store( String delegate ) throws Exception {
    String ds = "cwba613-" + SEQ.incrementAndGet();
    String u = url;
    DBConnectionManager.getInstance().addConnectionProvider( ds, new ConnectionProvider() {
      @Override
      public Connection getConnection() throws SQLException {
        return DriverManager.getConnection( u );
      }

      @Override
      public void shutdown() {
      }

      @Override
      public void initialize() {
      }
    } );
    JobStoreTX js = new JobStoreTX();
    js.setDataSource( ds );
    js.setTablePrefix( "QRTZ6_" );
    js.setInstanceName( SCHED );
    js.setInstanceId( "test" );
    js.setUseProperties( "false" );
    js.setDriverDelegateClass( delegate );
    CascadingClassLoadHelper loader = new CascadingClassLoadHelper();
    loader.initialize();
    js.initialize( loader, null );
    stores.add( js );
    return js;
  }

  /** Schedules as an earlier release stored them: a report with its output, a trigger with data, its calendar. */
  private Map<JobKey, JobDataMap> oldSchedules() throws Exception {
    JobStoreTX old = store( StdJDBCDelegate.class.getName() );
    Map<JobKey, JobDataMap> made = new LinkedHashMap<>();
    for ( int i = 0; i < 3; i++ ) {
      JobDataMap data = JobDataFormatTest.everyKind();
      data.put( "n", i );
      JobKey key = new JobKey( "owner" + i + "\tReport " + i + "\t" + UUID.randomUUID(), "owner" + i );
      JobDetail job = JobBuilder.newJob( BlockingQuartzJob.class ).withIdentity( key ).usingJobData( data ).build();
      OperableTrigger t = (OperableTrigger) TriggerBuilder.newTrigger().withIdentity( key.getName(), key.getGroup() )
        .forJob( key ).usingJobData( "trigger-data", "t" + i ).startAt( new Date( 1_798_000_000_000L ) )
        .withSchedule( SimpleScheduleBuilder.simpleSchedule().withRepeatCount( 0 ) ).modifiedByCalendar( key.getName() ).build();
      old.storeCalendar( key.getName(), new QuartzSchedulerAvailability( new Date( 1_798_000_000_000L ), null ), false, false );
      old.storeJobAndTrigger( job, t );
      made.put( key, data );
    }
    return made;
  }

  private byte[] column( String sql, String... args ) throws SQLException {
    try ( Connection c = DriverManager.getConnection( url ); PreparedStatement ps = c.prepareStatement( sql ) ) {
      for ( int i = 0; i < args.length; i++ ) {
        ps.setString( i + 1, args[ i ] );
      }
      try ( ResultSet rs = ps.executeQuery() ) {
        return rs.next() ? rs.getBytes( 1 ) : null;
      }
    }
  }

  private int count( String sql ) throws SQLException {
    try ( Connection c = DriverManager.getConnection( url ); Statement s = c.createStatement(); ResultSet rs = s.executeQuery( sql ) ) {
      rs.next();
      return rs.getInt( 1 );
    }
  }

  private SerializedJobDataConversion.Result convert() throws SQLException {
    try ( Connection c = DriverManager.getConnection( url ) ) {
      return SerializedJobDataConversion.convert( c, "QRTZ6_", SCHED );
    }
  }

  @Test
  public void oldSchedulesAreConvertedOnceWithTheirOriginalBytesKept() throws Exception {
    Map<JobKey, JobDataMap> made = oldSchedules();
    Map<String, byte[]> original = new HashMap<>();
    for ( JobKey key : made.keySet() ) {
      byte[] b = column( "SELECT JOB_DATA FROM QRTZ6_JOB_DETAILS WHERE JOB_NAME = ?", key.getName() );
      assertTrue( JobDataFormat.isSerialized( b ) );
      original.put( key.getName(), b );
    }

    SerializedJobDataConversion.Result r = convert();
    assertEquals( "3 jobs, 3 triggers, 3 calendars", 9, r.converted );
    assertEquals( 0, r.unreadable );
    assertEquals( 9, count( "SELECT COUNT(*) FROM HELIX_QRTZ_SERIALIZED_BACKUP" ) );

    for ( JobKey key : made.keySet() ) {
      byte[] now = column( "SELECT JOB_DATA FROM QRTZ6_JOB_DETAILS WHERE JOB_NAME = ?", key.getName() );
      assertTrue( JobDataFormat.isJson( now ) );
      assertArrayEquals( original.get( key.getName() ), column( "SELECT BYTES FROM HELIX_QRTZ_SERIALIZED_BACKUP WHERE TABLE_NAME = "
        + "'QRTZ6_JOB_DETAILS' AND SCHED_NAME = ? AND ROW_NAME = ? AND ROW_GROUP = ?", SCHED, key.getName(), key.getGroup() ) );
      assertTrue( JobDataFormat.isJson( column( "SELECT CALENDAR FROM QRTZ6_CALENDARS WHERE CALENDAR_NAME = ?", key.getName() ) ) );
    }

    // read back through Quartz with the JSON delegate: the same schedules
    JobStoreTX json = store( JsonJobData.counterpart( StdJDBCDelegate.class.getName() ) );
    for ( Map.Entry<JobKey, JobDataMap> e : made.entrySet() ) {
      JobDetail job = json.retrieveJob( e.getKey() );
      assertTrue( SameValue.same( e.getValue(), job.getJobDataMap() ) );
      OperableTrigger t = json.retrieveTrigger( new TriggerKey( e.getKey().getName(), e.getKey().getGroup() ) );
      assertEquals( "t" + e.getValue().get( "n" ), t.getJobDataMap().get( "trigger-data" ) );
      QuartzSchedulerAvailability cal = (QuartzSchedulerAvailability) json.retrieveCalendar( e.getKey().getName() );
      assertEquals( new Date( 1_798_000_000_000L ), cal.getStartTime() );
      assertNull( cal.getEndTime() );
    }

    // once: a second run finds nothing to do and keeps the backups as they are
    SerializedJobDataConversion.Result again = convert();
    assertEquals( 0, again.converted );
    assertEquals( 9, again.alreadyJson );
    assertEquals( 9, count( "SELECT COUNT(*) FROM HELIX_QRTZ_SERIALIZED_BACKUP" ) );
  }

  @Test
  public void newSchedulesAreWrittenAsJsonAndOldOnesStillRead() throws Exception {
    Map<JobKey, JobDataMap> made = oldSchedules();
    JobStoreTX json = store( JsonStdJDBCDelegate.class.getName() );
    // not converted yet: still read, through the allow-list
    for ( Map.Entry<JobKey, JobDataMap> e : made.entrySet() ) {
      assertTrue( SameValue.same( e.getValue(), json.retrieveJob( e.getKey() ).getJobDataMap() ) );
    }
    JobKey key = new JobKey( "new\tone\t1", "new" );
    json.storeJob( JobBuilder.newJob( BlockingQuartzJob.class ).withIdentity( key ).usingJobData( JobDataFormatTest.everyKind() ).build(), false );
    assertTrue( JobDataFormat.isJson( column( "SELECT JOB_DATA FROM QRTZ6_JOB_DETAILS WHERE JOB_NAME = ?", key.getName() ) ) );
    assertTrue( SameValue.same( JobDataFormatTest.everyKind(), json.retrieveJob( key ).getJobDataMap() ) );
  }

  @Test
  public void aRowWithAnUnlistedClassStaysAsItIsAndIsNeverRead() throws Exception {
    Map<JobKey, JobDataMap> made = oldSchedules();
    JobKey bad = made.keySet().iterator().next();
    JobDataMap planted = new JobDataMap();
    planted.put( "x", new JobDataFormatTest.Trap() );
    byte[] plantedBytes = JobDataFormatTest.serialize( planted );
    try ( Connection c = DriverManager.getConnection( url );
          PreparedStatement ps = c.prepareStatement( "UPDATE QRTZ6_JOB_DETAILS SET JOB_DATA = ? WHERE JOB_NAME = ?" ) ) {
      ps.setBytes( 1, plantedBytes );
      ps.setString( 2, bad.getName() );
      assertEquals( 1, ps.executeUpdate() );
    }
    JobDataFormatTest.Trap.MADE.set( 0 );

    SerializedJobDataConversion.Result r = convert();
    assertEquals( 1, r.unreadable );
    assertEquals( 8, r.converted );
    assertEquals( 0, JobDataFormatTest.Trap.MADE.get() );
    assertArrayEquals( "left as it was", plantedBytes, column( "SELECT JOB_DATA FROM QRTZ6_JOB_DETAILS WHERE JOB_NAME = ?", bad.getName() ) );
    assertEquals( 0, count( "SELECT COUNT(*) FROM HELIX_QRTZ_SERIALIZED_BACKUP WHERE TABLE_NAME = 'QRTZ6_JOB_DETAILS' AND ROW_NAME = '"
      + bad.getName().replace( "'", "''" ) + "'" ) );

    // Quartz can't load it: the schedule doesn't run
    JobStoreTX json = store( JsonStdJDBCDelegate.class.getName() );
    try {
      json.retrieveJob( bad );
      fail( "loaded a job with an unlisted class" );
    } catch ( Exception expected ) {
      assertEquals( 0, JobDataFormatTest.Trap.MADE.get() );
    }
    // the others load
    for ( JobKey k : made.keySet() ) {
      if ( !k.equals( bad ) ) {
        assertNotNull( json.retrieveJob( k ) );
      }
    }
  }

  /** The rollback statements in the administrator guide put every converted row back as it was. */
  @Test
  public void theDocumentedRollbackRestoresTheOriginalBytes() throws Exception {
    Map<JobKey, JobDataMap> made = oldSchedules();
    Map<String, byte[]> original = new HashMap<>();
    for ( JobKey key : made.keySet() ) {
      original.put( key.getName(), column( "SELECT JOB_DATA FROM QRTZ6_JOB_DETAILS WHERE JOB_NAME = ?", key.getName() ) );
    }
    convert();
    String guide = Files.readString( Paths.get( "../docs/schedule-data-json.md" ) );
    String sql = guide.substring( guide.indexOf( "```sql" ) + 6, guide.indexOf( "```", guide.indexOf( "```sql" ) + 6 ) );
    try ( Connection c = DriverManager.getConnection( url ); Statement s = c.createStatement() ) {
      int run = 0;
      for ( String stmt : sql.split( ";" ) ) {
        String plain = stmt.replaceAll( "(?m)^\\s*--.*$", "" );
        if ( !plain.isBlank() ) {
          s.execute( plain );
          run++;
        }
      }
      assertEquals( "the guide's three statements", 3, run );
    }
    for ( JobKey key : made.keySet() ) {
      assertArrayEquals( original.get( key.getName() ), column( "SELECT JOB_DATA FROM QRTZ6_JOB_DETAILS WHERE JOB_NAME = ?", key.getName() ) );
      assertTrue( JobDataFormat.isSerialized( column( "SELECT CALENDAR FROM QRTZ6_CALENDARS WHERE CALENDAR_NAME = ?", key.getName() ) ) );
      assertTrue( JobDataFormat.isSerialized( column( "SELECT JOB_DATA FROM QRTZ6_TRIGGERS WHERE TRIGGER_NAME = ?", key.getName() ) ) );
    }
  }
}
