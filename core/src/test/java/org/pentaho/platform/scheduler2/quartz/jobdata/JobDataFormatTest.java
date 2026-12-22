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
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;
import static org.junit.Assume.assumeNotNull;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.ObjectInputStream;
import java.io.ObjectOutputStream;
import java.io.Serializable;
import java.math.BigDecimal;
import java.math.BigInteger;
import java.nio.charset.StandardCharsets;
import java.sql.Timestamp;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Date;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Properties;
import java.util.Set;
import java.util.TimeZone;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.concurrent.atomic.AtomicInteger;

import org.junit.Before;
import org.junit.Test;
import org.pentaho.platform.scheduler2.quartz.QuartzSchedulerAvailability;
import org.pentaho.platform.web.http.api.resources.RepositoryFileStreamProvider;
import org.quartz.JobDataMap;

public class JobDataFormatTest {

  /** A class that is not on the list. Counts every object of it that comes into being. */
  public static class Trap implements Serializable {
    private static final long serialVersionUID = 1L;
    static final AtomicInteger MADE = new AtomicInteger();

    public Trap() {
      MADE.incrementAndGet();
    }

    private void readObject( ObjectInputStream in ) throws IOException, ClassNotFoundException {
      MADE.incrementAndGet();
      in.defaultReadObject();
    }
  }

  @Before
  public void setUp() {
    Trap.MADE.set( 0 );
  }

  /** Everything a schedule stores, as the scheduler and the platform build it. */
  static JobDataMap everyKind() {
    Map<String, Object> m = new HashMap<>();
    m.put( "text", "Quarterly report" );
    m.put( "empty", "" );
    m.put( "nothing", null );
    m.put( "yes", Boolean.TRUE );
    m.put( "int", 42 );
    m.put( "long", Long.MAX_VALUE );
    m.put( "short", (short) -3 );
    m.put( "byte", (byte) 7 );
    m.put( "double", 1.5e-300 );
    m.put( "nan", Double.NaN );
    m.put( "float", 2.25f );
    m.put( "decimal", new BigDecimal( "12345678901234567890.0001" ) );
    m.put( "big", new BigInteger( "-98765432109876543210" ) );
    m.put( "char", 'é' );
    m.put( "date", new Date( 1_798_000_000_123L ) );
    Timestamp ts = new Timestamp( 1_798_000_000_000L );
    ts.setNanos( 123_456_789 );
    m.put( "timestamp", ts );
    m.put( "sqldate", new java.sql.Date( 1_798_000_000_000L ) );
    m.put( "locale", Locale.CANADA_FRENCH );
    m.put( "locale2", new Locale( "ja", "JP", "JP" ) );
    m.put( "zone", TimeZone.getTimeZone( "America/Toronto" ) );
    m.put( "strings", new String[] { "a", null, "c" } );
    m.put( "objects", new Object[] { 1, "b", null } );
    m.put( "list", new ArrayList<>( List.of( "x", 1, new Date( 0 ) ) ) );
    m.put( "linked", new LinkedList<>( List.of( "y" ) ) );
    m.put( "fixed", Arrays.asList( "p", "q" ) );
    m.put( "set", new TreeSet<>( Set.of( "b", "a" ) ) );
    Map<Object, Object> nested = new LinkedHashMap<>();
    nested.put( "inner", List.of( "z" ) );
    nested.put( 5, "a number as a key" );
    m.put( "map", nested );
    m.put( "sorted", new TreeMap<>( Map.of( "k", "v" ) ) );
    m.put( "unmodifiable", Collections.unmodifiableMap( new HashMap<>( Map.of( "u", 1 ) ) ) );
    RepositoryFileStreamProvider out = new RepositoryFileStreamProvider( "/public/in.prpt", "/home/a/out.*", true, "yyyy-MM-dd" );
    m.put( "ActionAdapterQuartzJob-StreamProvider", out );
    return new JobDataMap( m );
  }

  @Test
  public void everyKindOfValueComesBackTheSame() throws Exception {
    JobDataMap before = everyKind();
    byte[] json = JobDataFormat.write( before );
    assertTrue( JobDataFormat.isJson( json ) );
    assertFalse( JobDataFormat.isSerialized( json ) );
    Object after = JobDataFormat.read( json );
    assertTrue( after instanceof JobDataMap );
    assertTrue( SameValue.same( before, after ) );
    JobDataMap a = (JobDataMap) after;
    assertFalse( "read from the store, not changed", a.isDirty() );
    assertEquals( Long.class, a.get( "long" ).getClass() );
    assertEquals( Short.class, a.get( "short" ).getClass() );
    assertEquals( Timestamp.class, a.get( "timestamp" ).getClass() );
    assertEquals( 123_456_789, ( (Timestamp) a.get( "timestamp" ) ).getNanos() );
    assertEquals( new Locale( "ja", "JP", "JP" ), a.get( "locale2" ) );
    assertEquals( String[].class, a.get( "strings" ).getClass() );
    assertArrayEquals( new String[] { "a", null, "c" }, (String[]) a.get( "strings" ) );
    assertEquals( LinkedList.class, a.get( "linked" ).getClass() );
    assertEquals( TreeSet.class, a.get( "set" ).getClass() );
    assertEquals( LinkedHashMap.class, a.get( "map" ).getClass() );
    assertEquals( "a number as a key", ( (Map<?, ?>) a.get( "map" ) ).get( 5 ) );
    RepositoryFileStreamProvider out = (RepositoryFileStreamProvider) a.get( "ActionAdapterQuartzJob-StreamProvider" );
    assertEquals( "/public/in.prpt", out.getInputFilePath() );
    assertEquals( "/home/a/out.*", out.getOutputFilePath() );
    assertEquals( "yyyy-MM-dd", out.getAppendDateFormat() );
    assertTrue( out.autoCreateUniqueFilename() );
    // the same bytes again: stable, so an unchanged schedule is stored the same way
    assertArrayEquals( json, JobDataFormat.write( after ) );
  }

  static final String CLOUD = "org.pentaho.platform.web.http.api.resources.CloudOutputStreamProvider";

  /** A cloud output target, when the platform has it (CWBA-377); else {@code null}. */
  static Object cloudTarget() throws Exception {
    Class<?> type;
    try {
      type = Class.forName( CLOUD );
    } catch ( ClassNotFoundException e ) {
      return null;
    }
    return type.getConstructor( String.class, String.class, boolean.class, String.class, String.class, String.class,
      String.class ).newInstance( "/public/in.prpt", "/home/a/out.*", false, null, "c-1", "reports", "Daily" );
  }

  @Test
  public void aCloudOutputTargetComesBackTheSame() throws Exception {
    Object cloud = cloudTarget();
    assumeNotNull( cloud );
    JobDataMap before = everyKind();
    before.put( "cloud", cloud );
    Object after = JobDataFormat.read( JobDataFormat.write( before ) );
    assertTrue( SameValue.same( before, after ) );
    Object back = ( (JobDataMap) after ).get( "cloud" );
    assertEquals( CLOUD, back.getClass().getName() );
    assertEquals( "cloud:c-1/reports", back.getClass().getMethod( "getTarget" ).invoke( back ) );
    assertTrue( SameValue.same( before, JobDataFormat.read( serialize( before ) ) ) );
  }

  @Test
  public void theAvailabilityWindowComesBackTheSame() throws Exception {
    QuartzSchedulerAvailability window = new QuartzSchedulerAvailability( new Date( 1_798_000_000_000L ), null );
    window.setDescription( "window" );
    window.setTimeZone( TimeZone.getTimeZone( "Europe/Berlin" ) );
    Object back = JobDataFormat.read( JobDataFormat.write( window ) );
    assertEquals( QuartzSchedulerAvailability.class, back.getClass() );
    assertTrue( SameValue.same( window, back ) );
    QuartzSchedulerAvailability w = (QuartzSchedulerAvailability) back;
    assertNull( "no end, as stored; the plain constructor's default end is not used", w.getEndTime() );
    assertEquals( window.isTimeIncluded( 1_798_000_000_001L ), w.isTimeIncluded( 1_798_000_000_001L ) );
    assertEquals( "window", w.getDescription() );
  }

  @Test
  public void aValueOfAnotherKindCantBeStored() {
    for ( Object v : new Object[] { new Trap(), new Object(), new StringBuilder( "x" ), new int[] { 1 }, Map.of( "k", new Trap() ),
      new TreeMap<String, String>( Collections.reverseOrder() ) } ) {
      try {
        JobDataFormat.write( v );
        fail( "stored a " + v.getClass() );
      } catch ( IOException expected ) {
        // refused when the schedule is saved
      }
    }
  }

  @Test
  public void theEarlierFormatIsReadForTheListedKinds() throws Exception {
    JobDataMap before = everyKind();
    byte[] old = serialize( before );
    assertTrue( JobDataFormat.isSerialized( old ) );
    assertTrue( SameValue.same( before, JobDataFormat.read( old ) ) );
    QuartzSchedulerAvailability window = new QuartzSchedulerAvailability( new Date( 5 ), new Date( 9 ) );
    assertTrue( SameValue.same( window, JobDataFormat.read( serialize( window ) ) ) );
  }

  @Test
  public void theEarlierFormatRefusesAnUnlistedClassBeforeAnythingOfItIsMade() throws Exception {
    Map<String, Object> m = new HashMap<>();
    m.put( "a", "fine" );
    m.put( "b", new Trap() );
    byte[] old = serialize( new JobDataMap( m ) );
    Trap.MADE.set( 0 );
    try {
      JobDataFormat.read( old );
      fail( "read an unlisted class" );
    } catch ( IOException expected ) {
      assertEquals( "nothing of it was made", 0, Trap.MADE.get() );
    }
    // the same deep inside an allowed value, and at the top
    for ( Object v : new Object[] { List.of( List.of( new Trap() ) ), new Trap(), new Properties() } ) {
      byte[] b = serialize( v instanceof List ? new ArrayList<>( (List<?>) v ) : v );
      Trap.MADE.set( 0 );
      try {
        JobDataFormat.read( b );
        fail( "read " + v.getClass() );
      } catch ( IOException expected ) {
        assertEquals( 0, Trap.MADE.get() );
      }
    }
  }

  private static void refusedForSize( Object value ) throws Exception {
    byte[] old = serialize( value );
    try {
      JobDataFormat.read( old );
      fail( "read data over the limits" );
    } catch ( IOException expected ) {
      assertTrue( expected.getMessage(), expected.getMessage().contains( "size limits" ) );
    }
  }

  @Test
  public void theEarlierFormatIsReadOnlyWithinTheLimits() throws Exception {
    // depth
    List<Object> deep = new ArrayList<>();
    List<Object> at = deep;
    for ( int i = 0; i < AllowedTypes.MAX_DEPTH + 5; i++ ) {
      List<Object> next = new ArrayList<>();
      at.add( next );
      at = next;
    }
    refusedForSize( deep );
    List<Object> shallow = new ArrayList<>();
    at = shallow;
    for ( int i = 0; i < AllowedTypes.MAX_DEPTH - 5; i++ ) {
      List<Object> next = new ArrayList<>();
      at.add( next );
      at = next;
    }
    assertTrue( SameValue.same( shallow, JobDataFormat.read( serialize( shallow ) ) ) );
    // references
    ArrayList<Object> many = new ArrayList<>();
    for ( int i = 0; i <= AllowedTypes.MAX_REFERENCES; i++ ) {
      many.add( new Date( i ) );
    }
    refusedForSize( many );
    // array length
    refusedForSize( new String[ (int) AllowedTypes.MAX_ARRAY + 1 ] );
    // bytes
    String big = "x".repeat( 1_500_000 );
    refusedForSize( new ArrayList<>( List.of( big, big + "y", big + "z", new Date( 0 ) ) ) );
  }

  @Test
  public void theJsonNamesNoOtherClass() throws Exception {
    String[] forged = {
      "{\"helixScheduleData\":1,\"value\":{\"t\":\"bean\",\"class\":\"" + Trap.class.getName() + "\",\"fields\":[]}}",
      "{\"helixScheduleData\":1,\"value\":{\"t\":\"bean\",\"class\":\"java.lang.ProcessBuilder\",\"fields\":[]}}",
      "{\"helixScheduleData\":1,\"value\":{\"t\":\"map\",\"kind\":\"java.util.Properties\",\"entries\":[]}}",
      "{\"helixScheduleData\":1,\"value\":{\"t\":\"list\",\"kind\":\"" + Trap.class.getName() + "\",\"items\":[]}}",
      "{\"helixScheduleData\":1,\"value\":{\"t\":\"class\",\"v\":\"java.lang.Runtime\"}}",
      "{\"helixScheduleData\":2,\"value\":null}",
      "{\"other\":1,\"value\":null}",
      "not json" };
    for ( String f : forged ) {
      try {
        JobDataFormat.read( f.getBytes( StandardCharsets.UTF_8 ) );
        fail( f );
      } catch ( IOException expected ) {
        assertEquals( 0, Trap.MADE.get() );
      }
    }
    // a bean field of a type that doesn't fit is refused, not forced in
    String wrong = "{\"helixScheduleData\":1,\"value\":{\"t\":\"bean\",\"class\":\"" + RepositoryFileStreamProvider.class.getName()
      + "\",\"fields\":[[\"" + RepositoryFileStreamProvider.class.getName() + "\",\"streamingAction\",\"text\"]]}}";
    try {
      JobDataFormat.read( wrong.getBytes( StandardCharsets.UTF_8 ) );
      fail();
    } catch ( IOException expected ) {
      // refused
    }
  }

  @Test
  public void noBytesIsNoValue() throws Exception {
    assertNull( JobDataFormat.read( null ) );
    assertNull( JobDataFormat.read( new byte[ 0 ] ) );
    assertEquals( 0, JsonJobData.write( null ).size() );
  }

  @Test
  public void everyKnownDelegateHasAJsonCounterpart() {
    for ( Map.Entry<String, String> e : JsonJobData.COUNTERPARTS.entrySet() ) {
      assertEquals( e.getValue(), JsonJobData.counterpart( e.getKey() ) );
      assertEquals( "already one", e.getValue(), JsonJobData.counterpart( e.getValue() ) );
    }
    assertEquals( JsonStdJDBCDelegate.class.getName(), JsonJobData.counterpart( null ) );
    assertEquals( JsonPostgreSQLDelegate.class.getName(), JsonJobData.counterpart( " org.quartz.impl.jdbcjobstore.PostgreSQLDelegate " ) );
    try {
      JsonJobData.counterpart( "com.example.OwnDelegate" );
      fail();
    } catch ( IllegalArgumentException expected ) {
      assertTrue( expected.getMessage().contains( "com.example.OwnDelegate" ) );
    }
    Properties p = new Properties();
    p.setProperty( JsonJobData.DELEGATE_KEY, "org.quartz.impl.jdbcjobstore.HSQLDBDelegate" );
    JsonJobData.useJsonDelegate( p );
    assertEquals( JsonHSQLDBDelegate.class.getName(), p.getProperty( JsonJobData.DELEGATE_KEY ) );
  }

  @Test
  public void sameValueSeesADifference() {
    JobDataMap a = everyKind();
    JobDataMap b = everyKind();
    assertTrue( SameValue.same( a, b ) );
    ( (RepositoryFileStreamProvider) b.get( "ActionAdapterQuartzJob-StreamProvider" ) ).setOutputFilePath( "/other" );
    assertFalse( SameValue.same( a, b ) );
    assertFalse( SameValue.same( new Date( 1 ), new Timestamp( 1 ) ) );
    assertFalse( SameValue.same( new String[] { "a" }, new String[] { "b" } ) );
    assertSame( Boolean.TRUE, SameValue.same( null, null ) );
  }

  static byte[] serialize( Object o ) throws IOException {
    ByteArrayOutputStream out = new ByteArrayOutputStream();
    try ( ObjectOutputStream oos = new ObjectOutputStream( out ) ) {
      oos.writeObject( o );
    }
    return out.toByteArray();
  }
}
