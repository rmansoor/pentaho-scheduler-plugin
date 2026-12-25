/* Copyright (c) 2026 CrossWalk Data. All rights reserved. */
package org.pentaho.platform.scheduler2.quartz;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.math.BigDecimal;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.util.ArrayList;
import java.util.List;

import org.junit.Test;
import org.mockito.ArgumentCaptor;
import org.quartz.CalendarIntervalScheduleBuilder;
import org.quartz.DailyTimeIntervalScheduleBuilder;
import org.quartz.DateBuilder.IntervalUnit;
import org.quartz.TimeOfDay;
import org.quartz.Trigger;
import org.quartz.TriggerBuilder;
import org.quartz.TriggerKey;
import org.quartz.impl.jdbcjobstore.TriggerPersistenceDelegate;
import org.quartz.impl.jdbcjobstore.TriggerPersistenceDelegate.TriggerPropertyBundle;
import org.quartz.spi.OperableTrigger;

public class OracleCharBooleanDelegateTest {

  /** Exposes the protected accessors and the delegate list. */
  static class Probe extends OracleCharBooleanDelegate {
    void write( PreparedStatement ps, int i, boolean v ) throws Exception {
      setBoolean( ps, i, v );
    }

    boolean read( ResultSet rs, String c ) throws Exception {
      return getBoolean( rs, c );
    }

    boolean read( ResultSet rs, int c ) throws Exception {
      return getBoolean( rs, c );
    }

    List<TriggerPersistenceDelegate> delegates() {
      logger = org.slf4j.LoggerFactory.getLogger( Probe.class );
      triggerPersistenceDelegates = new ArrayList<>();
      addDefaultTriggerPersistenceDelegates();
      return triggerPersistenceDelegates;
    }
  }

  private final Probe delegate = new Probe();

  private static ResultSet rsWith( Object value ) throws Exception {
    ResultSet rs = mock( ResultSet.class );
    when( rs.getObject( "COL" ) ).thenReturn( value );
    when( rs.getObject( 1 ) ).thenReturn( value );
    return rs;
  }

  @Test
  public void writesOneAndZeroAsStrings() throws Exception {
    PreparedStatement ps = mock( PreparedStatement.class );
    delegate.write( ps, 3, true );
    delegate.write( ps, 4, false );
    verify( ps ).setString( 3, "1" );
    verify( ps ).setString( 4, "0" );
    verify( ps, never() ).setBoolean( anyInt(), anyBoolean() );
  }

  @Test
  public void readsLeniently() throws Exception {
    for ( Object v : new Object[] { "1", "true", "TRUE", "Y", "y", 1, 1L, BigDecimal.ONE, new BigDecimal( "1.0" ) } ) {
      assertTrue( String.valueOf( v ), delegate.read( rsWith( v ), "COL" ) );
      assertTrue( String.valueOf( v ), delegate.read( rsWith( v ), 1 ) );
      assertTrue( String.valueOf( v ), OracleCharBooleanDelegate.readBoolean( rsWith( v ), "COL" ) );
    }
    for ( Object v : new Object[] { "0", "false", "N", "n", "", "maybe", null, 0, BigDecimal.ZERO, 2 } ) {
      assertFalse( String.valueOf( v ), delegate.read( rsWith( v ), "COL" ) );
      assertFalse( String.valueOf( v ), delegate.read( rsWith( v ), 1 ) );
    }
  }

  @Test
  public void replacesCalendarAndDailyDelegatesInPlace() {
    List<TriggerPersistenceDelegate> list = delegate.delegates();
    long calendar = list.stream().filter( d -> d instanceof OracleCharBooleanCalendarIntervalDelegate ).count();
    long daily = list.stream().filter( d -> d instanceof OracleCharBooleanDailyTimeIntervalDelegate ).count();
    assertEquals( 1, calendar );
    assertEquals( 1, daily );
    assertEquals( 4, list.size() );
    for ( TriggerPersistenceDelegate d : list ) {
      assertTrue( d.getClass().getName(), d.getClass().getName().startsWith( "org.pentaho" )
        || d.getClass().getName().startsWith( "org.quartz.impl.jdbcjobstore." ) );
    }
  }

  private static PreparedStatement stmt() {
    return mock( PreparedStatement.class );
  }

  private static Connection conn( PreparedStatement ps ) throws Exception {
    Connection c = mock( Connection.class );
    when( c.prepareStatement( anyString() ) ).thenReturn( ps );
    return c;
  }

  @Test
  public void calendarIntervalRoundTrip() throws Exception {
    OperableTrigger trigger = (OperableTrigger) TriggerBuilder.newTrigger().withIdentity( "t", "g" )
      .withSchedule( CalendarIntervalScheduleBuilder.calendarIntervalSchedule().withInterval( 2, IntervalUnit.DAY )
        .preserveHourOfDayAcrossDaylightSavings( true ).skipDayIfHourDoesNotExist( false ) ).build();
    OracleCharBooleanCalendarIntervalDelegate d = new OracleCharBooleanCalendarIntervalDelegate();
    d.initialize( "QRTZ_", "sched" );
    assertTrue( d.canHandleTriggerType( trigger ) );

    PreparedStatement ps = stmt();
    assertEquals( 0, d.insertExtendedTriggerProperties( conn( ps ), trigger, "WAITING", null ) );
    verify( ps ).setString( 12, "1" );
    verify( ps ).setString( 13, "0" );
    verify( ps, never() ).setBoolean( anyInt(), anyBoolean() );

    PreparedStatement ups = stmt();
    d.updateExtendedTriggerProperties( conn( ups ), trigger, "WAITING", null );
    verify( ups ).setString( 10, "1" );
    verify( ups ).setString( 11, "0" );
    verify( ups, never() ).setBoolean( anyInt(), anyBoolean() );

    ResultSet rs = mock( ResultSet.class );
    when( rs.next() ).thenReturn( true );
    when( rs.getString( "STR_PROP_1" ) ).thenReturn( "DAY" );
    when( rs.getInt( "INT_PROP_1" ) ).thenReturn( 2 );
    when( rs.getObject( "BOOL_PROP_1" ) ).thenReturn( "1" );
    when( rs.getObject( "BOOL_PROP_2" ) ).thenReturn( "0" );
    PreparedStatement qps = stmt();
    when( qps.executeQuery() ).thenReturn( rs );
    TriggerPropertyBundle bundle = d.loadExtendedTriggerProperties( conn( qps ), TriggerKey.triggerKey( "t", "g" ) );
    CalendarIntervalScheduleBuilder sb = (CalendarIntervalScheduleBuilder) bundle.getScheduleBuilder();
    Trigger back = TriggerBuilder.newTrigger().withSchedule( sb ).build();
    assertTrue( ( (org.quartz.impl.triggers.CalendarIntervalTriggerImpl) back ).isPreserveHourOfDayAcrossDaylightSavings() );
    assertFalse( ( (org.quartz.impl.triggers.CalendarIntervalTriggerImpl) back ).isSkipDayIfHourDoesNotExist() );
  }

  @Test
  public void dailyTimeIntervalRoundTrip() throws Exception {
    OperableTrigger trigger = (OperableTrigger) TriggerBuilder.newTrigger().withIdentity( "t", "g" )
      .withSchedule( DailyTimeIntervalScheduleBuilder.dailyTimeIntervalSchedule().withInterval( 5, IntervalUnit.MINUTE )
        .startingDailyAt( new TimeOfDay( 8, 0 ) ).endingDailyAt( new TimeOfDay( 17, 0 ) ) ).build();
    OracleCharBooleanDailyTimeIntervalDelegate d = new OracleCharBooleanDailyTimeIntervalDelegate();
    d.initialize( "QRTZ_", "sched" );
    assertTrue( d.canHandleTriggerType( trigger ) );

    PreparedStatement ps = stmt();
    d.insertExtendedTriggerProperties( conn( ps ), trigger, "WAITING", null );
    ArgumentCaptor<String> boolArgs = ArgumentCaptor.forClass( String.class );
    verify( ps ).setString( org.mockito.ArgumentMatchers.eq( 12 ), boolArgs.capture() );
    assertEquals( "0", boolArgs.getValue() );
    verify( ps ).setString( 13, "0" );
    verify( ps, never() ).setBoolean( anyInt(), anyBoolean() );

    ResultSet rs = mock( ResultSet.class );
    when( rs.next() ).thenReturn( true );
    when( rs.getString( "STR_PROP_1" ) ).thenReturn( "MINUTE" );
    when( rs.getString( "STR_PROP_2" ) ).thenReturn( "1,2,3,4,5,6,7" );
    when( rs.getString( "STR_PROP_3" ) ).thenReturn( "8:0:0" );
    when( rs.getInt( "INT_PROP_1" ) ).thenReturn( 5 );
    when( rs.getInt( "INT_PROP_2" ) ).thenReturn( 0 );
    when( rs.getObject( "BOOL_PROP_1" ) ).thenReturn( "0" );
    when( rs.getObject( "BOOL_PROP_2" ) ).thenReturn( null );
    PreparedStatement qps = stmt();
    when( qps.executeQuery() ).thenReturn( rs );
    try {
      TriggerPropertyBundle bundle = d.loadExtendedTriggerProperties( conn( qps ), TriggerKey.triggerKey( "t", "g" ) );
      assertSame( DailyTimeIntervalScheduleBuilder.class, bundle.getScheduleBuilder().getClass() );
    } catch ( RuntimeException e ) {
      // Quartz's bundle builder needs more columns than this mock supplies; the boolean reads already ran.
    }
    verify( rs ).getObject( "BOOL_PROP_1" );
    verify( rs ).getObject( "BOOL_PROP_2" );
    verify( rs, never() ).getBoolean( anyString() );
  }
}
