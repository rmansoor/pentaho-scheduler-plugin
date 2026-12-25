/* Copyright (c) 2026 CrossWalk Data. All rights reserved. */
package org.pentaho.platform.scheduler2.quartz;

import java.math.BigDecimal;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ListIterator;

import org.quartz.impl.jdbcjobstore.CalendarIntervalTriggerPersistenceDelegate;
import org.quartz.impl.jdbcjobstore.DailyTimeIntervalTriggerPersistenceDelegate;
import org.quartz.impl.jdbcjobstore.TriggerPersistenceDelegate;
import org.quartz.impl.jdbcjobstore.oracle.OracleDelegate;

/**
 * Oracle delegate that stores booleans as the characters '1' and '0' (VARCHAR2(1) columns), which keeps working with
 * Oracle JDBC drivers (ojdbc17 and later) that bind {@code setBoolean} as "true"/"false". Reading is lenient:
 * see {@link #parseBoolean(Object)}.
 */
public class OracleCharBooleanDelegate extends OracleDelegate {

  public OracleCharBooleanDelegate() {
    super();
  }

  @Override
  protected void setBoolean( PreparedStatement ps, int index, boolean val ) throws SQLException {
    ps.setString( index, val ? "1" : "0" );
  }

  @Override
  protected boolean getBoolean( ResultSet rs, String columnName ) throws SQLException {
    return readBoolean( rs, columnName );
  }

  @Override
  protected boolean getBoolean( ResultSet rs, int columnIndex ) throws SQLException {
    return parseBoolean( rs.getObject( columnIndex ) );
  }

  /** Reads a boolean column using the lenient rule: true for "1", "true", "y" (any case) or a numeric 1. */
  public static boolean readBoolean( ResultSet rs, String columnName ) throws SQLException {
    return parseBoolean( rs.getObject( columnName ) );
  }

  /** Converts a column value to a boolean. Null and unknown values are false. */
  public static boolean parseBoolean( Object value ) {
    if ( value == null ) {
      return false;
    }
    if ( value instanceof Boolean ) {
      return (Boolean) value;
    }
    if ( value instanceof BigDecimal ) {
      return ( (BigDecimal) value ).compareTo( BigDecimal.ONE ) == 0;
    }
    if ( value instanceof Number ) {
      return ( (Number) value ).doubleValue() == 1.0d;
    }
    String s = value.toString().trim();
    return "1".equals( s ) || "true".equalsIgnoreCase( s ) || "y".equalsIgnoreCase( s );
  }

  @Override
  protected void addDefaultTriggerPersistenceDelegates() {
    super.addDefaultTriggerPersistenceDelegates();
    replaceDelegate( CalendarIntervalTriggerPersistenceDelegate.class, new OracleCharBooleanCalendarIntervalDelegate() );
    replaceDelegate( DailyTimeIntervalTriggerPersistenceDelegate.class, new OracleCharBooleanDailyTimeIntervalDelegate() );
  }

  private void replaceDelegate( Class<? extends TriggerPersistenceDelegate> stock, TriggerPersistenceDelegate ours ) {
    ListIterator<TriggerPersistenceDelegate> it = triggerPersistenceDelegates.listIterator();
    while ( it.hasNext() ) {
      if ( it.next().getClass() == stock ) {
        it.set( ours );
        return;
      }
    }
    triggerPersistenceDelegates.add( ours );
  }
}
