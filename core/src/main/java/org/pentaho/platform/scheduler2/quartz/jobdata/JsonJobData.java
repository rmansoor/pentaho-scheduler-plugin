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

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.sql.Blob;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.Map;
import java.util.Properties;

/**
 * What the JSON delegates share (CWBA-613): Quartz's database delegates, each kept as it is except that schedule data
 * is written as JSON and read with {@link JobDataFormat}. Which delegate the store uses stays an administrator's
 * choice in quartz.properties; {@link #useJsonDelegate(Properties)} swaps it for its JSON counterpart.
 */
public final class JsonJobData {

  public static final String DELEGATE_KEY = "org.quartz.jobStore.driverDelegateClass";
  private static final String QUARTZ = "org.quartz.impl.jdbcjobstore.";

  /** The delegates this release knows, and their JSON counterparts. */
  static final Map<String, String> COUNTERPARTS = Map.of(
    QUARTZ + "StdJDBCDelegate", JsonStdJDBCDelegate.class.getName(),
    QUARTZ + "PostgreSQLDelegate", JsonPostgreSQLDelegate.class.getName(),
    QUARTZ + "HSQLDBDelegate", JsonHSQLDBDelegate.class.getName(),
    QUARTZ + "MSSQLDelegate", JsonMSSQLDelegate.class.getName(),
    QUARTZ + "oracle.OracleDelegate", JsonOracleDelegate.class.getName(),
    "org.pentaho.platform.scheduler2.quartz.OracleCharBooleanDelegate", JsonOracleCharBooleanDelegate.class.getName() );

  private JsonJobData() {
  }

  /**
   * The JSON counterpart of a configured delegate: itself if it is one already, StdJDBCDelegate's if none is set.
   *
   * @throws IllegalArgumentException for a delegate this release doesn't know; the scheduler must not start with it
   */
  public static String counterpart( String configured ) {
    String name = configured == null || configured.isBlank() ? QUARTZ + "StdJDBCDelegate" : configured.trim();
    if ( COUNTERPARTS.containsValue( name ) ) {
      return name;
    }
    String json = COUNTERPARTS.get( name );
    if ( json == null ) {
      throw new IllegalArgumentException( "The scheduler's database delegate " + name + " can't store schedule data "
        + "as JSON. Use one of " + new java.util.TreeSet<>( COUNTERPARTS.keySet() ) + "." );
    }
    return json;
  }

  /** Sets quartz.properties' delegate to its JSON counterpart; see {@link #counterpart(String)}. */
  public static void useJsonDelegate( Properties quartzProps ) {
    quartzProps.setProperty( DELEGATE_KEY, counterpart( quartzProps.getProperty( DELEGATE_KEY ) ) );
  }

  static ByteArrayOutputStream write( Object value ) throws IOException {
    ByteArrayOutputStream out = new ByteArrayOutputStream();
    if ( value != null ) {
      out.write( JobDataFormat.write( value ) );
    }
    return out;
  }

  static Object read( byte[] bytes ) throws IOException {
    return JobDataFormat.read( bytes );
  }

  /** As StdJDBCDelegate and OracleDelegate read a column. */
  static byte[] blobBytes( ResultSet rs, String column ) throws SQLException, IOException {
    Blob blob = rs.getBlob( column );
    if ( blob == null || blob.length() == 0 ) {
      return null;
    }
    try ( InputStream in = blob.getBinaryStream() ) {
      return in.readAllBytes();
    }
  }

  /** As PostgreSQLDelegate reads a column. */
  static byte[] plainBytes( ResultSet rs, String column ) throws SQLException {
    byte[] bytes = rs.getBytes( column );
    return bytes == null || bytes.length == 0 ? null : bytes;
  }

  /** As HSQLDBDelegate and MSSQLDelegate read a column. */
  static byte[] streamBytes( ResultSet rs, String column ) throws SQLException, IOException {
    try ( InputStream in = rs.getBinaryStream( column ) ) {
      if ( in == null ) {
        return null;
      }
      byte[] bytes = in.readAllBytes();
      return bytes.length == 0 ? null : bytes;
    }
  }
}
