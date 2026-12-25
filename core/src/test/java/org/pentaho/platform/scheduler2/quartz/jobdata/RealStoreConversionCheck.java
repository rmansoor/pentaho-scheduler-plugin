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

import static org.junit.Assert.assertEquals;
import static org.junit.Assume.assumeTrue;

import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.Map;

import org.junit.Test;

/**
 * The conversion on a copy of a real server's schedule store (HSQLDB, as a server keeps it by default). Not part of
 * the build: run by hand with {@code -Dtest=RealStoreConversionCheck -Dreal.store=<folder with quartzdb.*>}. It
 * works on its own copy of that folder and prints counts only, never data.
 */
public class RealStoreConversionCheck {

  private static final String[][] TABLES = {
    { "QRTZ6_JOB_DETAILS", "JOB_NAME", "JOB_GROUP", "JOB_DATA" },
    { "QRTZ6_TRIGGERS", "TRIGGER_NAME", "TRIGGER_GROUP", "JOB_DATA" },
    { "QRTZ6_CALENDARS", "CALENDAR_NAME", null, "CALENDAR" } };

  @Test
  public void convertsARealStore() throws Exception {
    String from = System.getProperty( "real.store" );
    assumeTrue( "set -Dreal.store", from != null );
    Path work = Files.createTempDirectory( Paths.get( from ).getParent(), "check-" );
    for ( String f : new String[] { "quartzdb.script", "quartzdb.properties", "quartzdb.lobs", "quartzdb.log" } ) {
      Path src = Paths.get( from, f );
      if ( Files.exists( src ) ) {
        Files.copy( src, work.resolve( f ) );
      }
    }
    String url = "jdbc:hsqldb:file:" + work.resolve( "quartzdb" ) + ";ifexists=true;shutdown=true";
    try ( Connection c = DriverManager.getConnection( url, "SA", "" ) ) {
      Map<String, byte[]> before = rows( c );
      Map<String, Object> values = new LinkedHashMap<>();
      int legacy = 0;
      int legacyUnreadable = 0;
      for ( Map.Entry<String, byte[]> e : before.entrySet() ) {
        if ( JobDataFormat.isSerialized( e.getValue() ) ) {
          legacy++;
          try {
            values.put( e.getKey(), JobDataFormat.readSerialized( e.getValue() ) );
          } catch ( Exception refused ) {
            legacyUnreadable++;
          }
        }
      }
      String scheduler;
      try ( Statement s = c.createStatement(); ResultSet rs = s.executeQuery( "SELECT DISTINCT SCHED_NAME FROM QRTZ6_JOB_DETAILS" ) ) {
        scheduler = rs.next() ? rs.getString( 1 ) : "PentahoQuartzScheduler";
      }
      SerializedJobDataConversion.Result r = SerializedJobDataConversion.convert( c, "QRTZ6_", scheduler );

      Map<String, byte[]> after = rows( c );
      int equal = 0;
      int different = 0;
      for ( Map.Entry<String, Object> e : values.entrySet() ) {
        byte[] now = after.get( e.getKey() );
        if ( JobDataFormat.isJson( now ) && SameValue.same( e.getValue(), JobDataFormat.read( now ) ) ) {
          equal++;
        } else {
          different++;
        }
      }

      try ( Statement s = c.createStatement() ) {
        String guide = Files.readString( Paths.get( "../docs/schedule-data-json.md" ) );
        String sql = guide.substring( guide.indexOf( "```sql" ) + 6, guide.indexOf( "```", guide.indexOf( "```sql" ) + 6 ) );
        for ( String stmt : sql.split( ";" ) ) {
          String plain = stmt.replaceAll( "(?m)^\\s*--.*$", "" );
          if ( !plain.isBlank() ) {
            s.execute( plain );
          }
        }
      }
      Map<String, byte[]> restored = rows( c );
      int restoredSame = 0;
      for ( String key : values.keySet() ) {
        if ( Arrays.equals( before.get( key ), restored.get( key ) ) ) {
          restoredSame++;
        }
      }

      System.out.println( "REAL STORE CHECK: rows with data " + before.size() + ", in the earlier format " + legacy
        + " (refused by the allow-list " + legacyUnreadable + "); conversion: " + r + "; after conversion equal "
        + equal + ", not equal " + different + "; after the documented rollback byte-identical " + restoredSame
        + " of " + values.size() );
      assertEquals( 0, different );
      assertEquals( values.size(), equal );
      assertEquals( values.size(), restoredSame );
    } finally {
      try ( var files = Files.list( work ) ) {
        files.forEach( p -> p.toFile().delete() );
      }
      work.toFile().delete();
    }
  }

  private static Map<String, byte[]> rows( Connection c ) throws SQLException {
    Map<String, byte[]> rows = new LinkedHashMap<>();
    for ( String[] t : TABLES ) {
      String sql = "SELECT " + t[ 1 ] + ( t[ 2 ] == null ? ", NULL" : ", " + t[ 2 ] ) + ", " + t[ 3 ] + " FROM " + t[ 0 ];
      try ( Statement s = c.createStatement(); ResultSet rs = s.executeQuery( sql ) ) {
        while ( rs.next() ) {
          byte[] b = rs.getBytes( 3 );
          if ( b != null && b.length > 0 ) {
            rows.put( t[ 0 ] + "|" + rs.getString( 1 ) + "|" + rs.getString( 2 ), b );
          }
        }
      }
    }
    return rows;
  }
}
