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

import java.io.IOException;
import java.io.InputStream;
import java.sql.Blob;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.sql.Timestamp;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Properties;

import javax.sql.DataSource;

import org.apache.commons.logging.Log;
import org.apache.commons.logging.LogFactory;

/**
 * Rewrites schedule data an earlier release stored in Java's serialized format as JSON, once, when the scheduler
 * starts (CWBA-613). Each row's original bytes are first copied into {@value #BACKUP}, so an administrator can put them
 * back for an older server (see the administrator guide). The old bytes are read only through
 * {@link AllowedTypes#FILTER}; a row it refuses is left as it is, counted, and named in the log by its key only.
 *
 * <p>Everything happens in one transaction that holds Quartz's own {@code TRIGGER_ACCESS} lock row, so with several
 * servers on one store only one converts, and the others find nothing left. Running it again changes nothing.</p>
 */
public final class SerializedJobDataConversion {

  public static final String BACKUP = "HELIX_QRTZ_SERIALIZED_BACKUP";
  private static final Log logger = LogFactory.getLog( SerializedJobDataConversion.class );

  /** What one run did. */
  public static final class Result {
    public int converted;
    public int alreadyJson;
    public int unreadable;
    public int empty;

    @Override
    public String toString() {
      return converted + " converted, " + alreadyJson + " already JSON, " + unreadable + " unreadable, " + empty + " empty";
    }
  }

  /** A Quartz table with stored data: its name without the prefix, its key columns and its data column. */
  private record Table( String name, String nameColumn, String groupColumn, String dataColumn ) {
  }

  private static final Table[] TABLES = {
    new Table( "JOB_DETAILS", "JOB_NAME", "JOB_GROUP", "JOB_DATA" ),
    new Table( "TRIGGERS", "TRIGGER_NAME", "TRIGGER_GROUP", "JOB_DATA" ),
    new Table( "CALENDARS", "CALENDAR_NAME", null, "CALENDAR" ) };

  private SerializedJobDataConversion() {
  }

  /** Converts the store quartz.properties names; see the class comment. */
  public static Result convert( DataSource ds, Properties quartzProps ) throws SQLException {
    String prefix = quartzProps.getProperty( "org.quartz.jobStore.tablePrefix", "QRTZ_" ).trim();
    String scheduler = quartzProps.getProperty( "org.quartz.scheduler.instanceName", "QuartzScheduler" ).trim();
    try ( Connection c = ds.getConnection() ) {
      return convert( c, prefix, scheduler );
    }
  }

  static Result convert( Connection c, String prefix, String scheduler ) throws SQLException {
    boolean autoCommit = c.getAutoCommit();
    try {
      c.setAutoCommit( true );
      ensureBackupTable( c );
      c.setAutoCommit( false );
      lock( c, prefix, scheduler );
      Result result = new Result();
      for ( Table t : TABLES ) {
        convert( c, prefix + t.name(), t, scheduler, result );
      }
      c.commit();
      return result;
    } catch ( SQLException | RuntimeException e ) {
      rollback( c );
      throw e;
    } finally {
      c.setAutoCommit( autoCommit );
    }
  }

  private static void convert( Connection c, String table, Table t, String scheduler, Result result ) throws SQLException {
    record Row( String name, String group, byte[] bytes ) {
    }
    List<Row> legacy = new ArrayList<>();
    String keys = t.nameColumn() + ( t.groupColumn() == null ? "" : ", " + t.groupColumn() );
    try ( PreparedStatement ps = c.prepareStatement( "SELECT " + keys + ", " + t.dataColumn() + " FROM " + table
      + " WHERE SCHED_NAME = ?" ) ) {
      ps.setString( 1, scheduler );
      try ( ResultSet rs = ps.executeQuery() ) {
        while ( rs.next() ) {
          String name = rs.getString( 1 );
          String group = t.groupColumn() == null ? null : rs.getString( 2 );
          byte[] bytes = bytes( rs, t.groupColumn() == null ? 2 : 3 );
          if ( bytes == null || bytes.length == 0 ) {
            result.empty++;
          } else if ( JobDataFormat.isSerialized( bytes ) ) {
            legacy.add( new Row( name, group, bytes ) );
          } else {
            result.alreadyJson++;
          }
        }
      }
    }
    Timestamp now = new Timestamp( System.currentTimeMillis() );
    for ( Row row : legacy ) {
      byte[] json;
      try {
        Object value = JobDataFormat.readSerialized( row.bytes() );
        json = JobDataFormat.write( value );
        if ( !SameValue.same( value, JobDataFormat.read( json ) ) ) {
          throw new IOException( "the value didn't survive the conversion" );
        }
      } catch ( IOException | RuntimeException e ) {
        result.unreadable++;
        logger.warn( "Schedule data in " + table + " for " + describe( row.group(), row.name() )
          + " was not converted and stays as it was; the scheduler won't run it: "
          // own messages name a type only; others may quote a value, so just their kind
          + ( e instanceof IOException ? e.getMessage() : e.getClass().getSimpleName() ) );
        continue;
      }
      try ( PreparedStatement del = c.prepareStatement( "DELETE FROM " + BACKUP
        + " WHERE TABLE_NAME = ? AND SCHED_NAME = ? AND ROW_NAME = ? AND " + ( row.group() == null ? "ROW_GROUP IS NULL" : "ROW_GROUP = ?" ) ) ) {
        del.setString( 1, table );
        del.setString( 2, scheduler );
        del.setString( 3, row.name() );
        if ( row.group() != null ) {
          del.setString( 4, row.group() );
        }
        del.executeUpdate();
      }
      try ( PreparedStatement ins = c.prepareStatement( "INSERT INTO " + BACKUP
        + " (TABLE_NAME, SCHED_NAME, ROW_NAME, ROW_GROUP, BYTES, CONVERTED_AT) VALUES (?, ?, ?, ?, ?, ?)" ) ) {
        ins.setString( 1, table );
        ins.setString( 2, scheduler );
        ins.setString( 3, row.name() );
        ins.setString( 4, row.group() );
        ins.setBytes( 5, row.bytes() );
        ins.setTimestamp( 6, now );
        ins.executeUpdate();
      }
      try ( PreparedStatement up = c.prepareStatement( "UPDATE " + table + " SET " + t.dataColumn() + " = ? WHERE SCHED_NAME = ? AND "
        + t.nameColumn() + " = ?" + ( t.groupColumn() == null ? "" : " AND " + t.groupColumn() + " = ?" ) ) ) {
        up.setBytes( 1, json );
        up.setString( 2, scheduler );
        up.setString( 3, row.name() );
        if ( t.groupColumn() != null ) {
          up.setString( 4, row.group() );
        }
        if ( up.executeUpdate() != 1 ) {
          throw new SQLException( "A row of " + table + " changed during the conversion" );
        }
      }
      result.converted++;
    }
  }

  /** Who a row belongs to, without its data: the owner is a job's group; a calendar has none. */
  private static String describe( String group, String name ) {
    return group == null ? "calendar " + name : "job " + name + " of " + group;
  }

  private static byte[] bytes( ResultSet rs, int column ) throws SQLException {
    try {
      return rs.getBytes( column );
    } catch ( SQLException e ) {
      Blob blob = rs.getBlob( column );
      if ( blob == null ) {
        return null;
      }
      try ( InputStream in = blob.getBinaryStream() ) {
        return in.readAllBytes();
      } catch ( IOException io ) {
        throw new SQLException( "Can't read stored schedule data", io );
      }
    }
  }

  /** Quartz's own lock row: held until the transaction ends. */
  private static void lock( Connection c, String prefix, String scheduler ) throws SQLException {
    String update = "UPDATE " + prefix + "LOCKS SET LOCK_NAME = LOCK_NAME WHERE SCHED_NAME = ? AND LOCK_NAME = 'TRIGGER_ACCESS'";
    try ( PreparedStatement ps = c.prepareStatement( update ) ) {
      ps.setString( 1, scheduler );
      if ( ps.executeUpdate() > 0 ) {
        return;
      }
    }
    try ( PreparedStatement ins = c.prepareStatement( "INSERT INTO " + prefix + "LOCKS (SCHED_NAME, LOCK_NAME) VALUES (?, 'TRIGGER_ACCESS')" ) ) {
      ins.setString( 1, scheduler );
      ins.executeUpdate();
    }
  }

  static void ensureBackupTable( Connection c ) throws SQLException {
    if ( backupTableExists( c ) ) {
      return;
    }
    String product = c.getMetaData().getDatabaseProductName().toLowerCase( Locale.ROOT );
    String text = "VARCHAR";
    String bytes = "BLOB";
    String time = "TIMESTAMP";
    if ( product.contains( "postgres" ) ) {
      bytes = "BYTEA";
    } else if ( product.contains( "mysql" ) || product.contains( "mariadb" ) ) {
      bytes = "LONGBLOB";
    } else if ( product.contains( "oracle" ) ) {
      text = "VARCHAR2";
    } else if ( product.contains( "microsoft" ) ) {
      text = "NVARCHAR";
      bytes = "VARBINARY(MAX)";
      time = "DATETIME2";
    }
    String ddl = "CREATE TABLE " + BACKUP + " (TABLE_NAME " + text + "(200) NOT NULL, SCHED_NAME " + text + "(200) NOT NULL, "
      + "ROW_NAME " + text + "(400) NOT NULL, ROW_GROUP " + text + "(400), BYTES " + bytes + " NOT NULL, CONVERTED_AT " + time + " NOT NULL)";
    try ( Statement s = c.createStatement() ) {
      s.execute( ddl );
      logger.info( "Created " + BACKUP + " for the schedule data in its earlier format" );
    } catch ( SQLException e ) {
      if ( !backupTableExists( c ) ) { // another server may have made it just now
        throw e;
      }
    }
  }

  private static boolean backupTableExists( Connection c ) {
    try ( Statement s = c.createStatement(); ResultSet rs = s.executeQuery( "SELECT COUNT(*) FROM " + BACKUP + " WHERE 1 = 0" ) ) {
      return rs.next();
    } catch ( SQLException e ) {
      return false;
    }
  }

  private static void rollback( Connection c ) {
    try {
      if ( !c.getAutoCommit() ) {
        c.rollback();
      }
    } catch ( SQLException e ) {
      logger.warn( "Couldn't roll back the schedule data conversion", e );
    }
  }
}
