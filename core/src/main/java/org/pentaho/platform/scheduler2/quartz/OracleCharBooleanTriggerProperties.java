/* Copyright (c) 2026 CrossWalk Data. All rights reserved. */
package org.pentaho.platform.scheduler2.quartz;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.function.Function;

import org.quartz.TriggerKey;
import org.quartz.impl.jdbcjobstore.SimplePropertiesTriggerProperties;
import org.quartz.impl.jdbcjobstore.TriggerPersistenceDelegate.TriggerPropertyBundle;
import org.quartz.impl.jdbcjobstore.Util;
import org.quartz.spi.OperableTrigger;

/**
 * Shared SIMPROP_TRIGGERS access for the Oracle '1'/'0' boolean trigger persistence delegates. SQL and column order
 * are the same as Quartz's SimplePropertiesTriggerPersistenceDelegateSupport; only the two boolean columns differ.
 */
final class OracleCharBooleanTriggerProperties {

  private static final String INSERT = "INSERT INTO {0}SIMPROP_TRIGGERS (SCHED_NAME, TRIGGER_NAME, TRIGGER_GROUP, "
    + "STR_PROP_1, STR_PROP_2, STR_PROP_3, INT_PROP_1, INT_PROP_2, LONG_PROP_1, LONG_PROP_2, DEC_PROP_1, DEC_PROP_2, "
    + "BOOL_PROP_1, BOOL_PROP_2) VALUES({1}, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)";
  private static final String UPDATE = "UPDATE {0}SIMPROP_TRIGGERS SET STR_PROP_1 = ?, STR_PROP_2 = ?, STR_PROP_3 = ?, "
    + "INT_PROP_1 = ?, INT_PROP_2 = ?, LONG_PROP_1 = ?, LONG_PROP_2 = ?, DEC_PROP_1 = ?, DEC_PROP_2 = ?, "
    + "BOOL_PROP_1 = ?, BOOL_PROP_2 = ? WHERE SCHED_NAME = {1} AND TRIGGER_NAME = ? AND TRIGGER_GROUP = ?";
  private static final String SELECT = "SELECT * FROM {0}SIMPROP_TRIGGERS WHERE SCHED_NAME = {1} "
    + "AND TRIGGER_NAME = ? AND TRIGGER_GROUP = ?";

  private OracleCharBooleanTriggerProperties() {
  }

  static int insert( Connection conn, OperableTrigger trigger, SimplePropertiesTriggerProperties props,
                     String tablePrefix, String schedNameLiteral ) throws SQLException {
    try ( PreparedStatement ps = conn.prepareStatement( Util.rtp( INSERT, tablePrefix, schedNameLiteral ) ) ) {
      ps.setString( 1, trigger.getKey().getName() );
      ps.setString( 2, trigger.getKey().getGroup() );
      bindValues( ps, 3, props );
      return ps.executeUpdate();
    }
  }

  static int update( Connection conn, OperableTrigger trigger, SimplePropertiesTriggerProperties props,
                     String tablePrefix, String schedNameLiteral ) throws SQLException {
    try ( PreparedStatement ps = conn.prepareStatement( Util.rtp( UPDATE, tablePrefix, schedNameLiteral ) ) ) {
      bindValues( ps, 1, props );
      ps.setString( 12, trigger.getKey().getName() );
      ps.setString( 13, trigger.getKey().getGroup() );
      return ps.executeUpdate();
    }
  }

  static TriggerPropertyBundle load( Connection conn, TriggerKey key, String tablePrefix, String schedNameLiteral,
                                     Function<SimplePropertiesTriggerProperties, TriggerPropertyBundle> bundler )
    throws SQLException {
    String sql = Util.rtp( SELECT, tablePrefix, schedNameLiteral );
    try ( PreparedStatement ps = conn.prepareStatement( sql ) ) {
      ps.setString( 1, key.getName() );
      ps.setString( 2, key.getGroup() );
      try ( ResultSet rs = ps.executeQuery() ) {
        if ( !rs.next() ) {
          throw new IllegalStateException( "No record found for selection of Trigger with key: '" + key
            + "' and statement: " + sql );
        }
        SimplePropertiesTriggerProperties props = new SimplePropertiesTriggerProperties();
        props.setString1( rs.getString( "STR_PROP_1" ) );
        props.setString2( rs.getString( "STR_PROP_2" ) );
        props.setString3( rs.getString( "STR_PROP_3" ) );
        props.setInt1( rs.getInt( "INT_PROP_1" ) );
        props.setInt2( rs.getInt( "INT_PROP_2" ) );
        props.setLong1( rs.getInt( "LONG_PROP_1" ) );
        props.setLong2( rs.getInt( "LONG_PROP_2" ) );
        props.setDecimal1( rs.getBigDecimal( "DEC_PROP_1" ) );
        props.setDecimal2( rs.getBigDecimal( "DEC_PROP_2" ) );
        props.setBoolean1( OracleCharBooleanDelegate.readBoolean( rs, "BOOL_PROP_1" ) );
        props.setBoolean2( OracleCharBooleanDelegate.readBoolean( rs, "BOOL_PROP_2" ) );
        return bundler.apply( props );
      }
    }
  }

  private static void bindValues( PreparedStatement ps, int first, SimplePropertiesTriggerProperties p )
    throws SQLException {
    int i = first;
    ps.setString( i++, p.getString1() );
    ps.setString( i++, p.getString2() );
    ps.setString( i++, p.getString3() );
    ps.setInt( i++, p.getInt1() );
    ps.setInt( i++, p.getInt2() );
    ps.setLong( i++, p.getLong1() );
    ps.setLong( i++, p.getLong2() );
    ps.setBigDecimal( i++, p.getDecimal1() );
    ps.setBigDecimal( i++, p.getDecimal2() );
    ps.setString( i++, p.isBoolean1() ? "1" : "0" );
    ps.setString( i, p.isBoolean2() ? "1" : "0" );
  }
}
