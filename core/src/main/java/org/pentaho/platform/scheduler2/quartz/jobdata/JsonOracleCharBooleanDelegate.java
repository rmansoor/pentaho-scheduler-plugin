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
import java.sql.ResultSet;
import java.sql.SQLException;

import org.quartz.JobDataMap;

/** {@code org.pentaho.platform.scheduler2.quartz.OracleCharBooleanDelegate}, storing schedule data as JSON (CWBA-613). See {@link JsonJobData}. */
public class JsonOracleCharBooleanDelegate extends org.pentaho.platform.scheduler2.quartz.OracleCharBooleanDelegate {

  @Override
  protected ByteArrayOutputStream serializeJobData( JobDataMap data ) throws IOException {
    return canUseProperties() ? super.serializeJobData( data ) : JsonJobData.write( data );
  }

  @Override
  protected ByteArrayOutputStream serializeObject( Object object ) throws IOException {
    return JsonJobData.write( object );
  }

  @Override
  protected Object getObjectFromBlob( ResultSet rs, String column ) throws ClassNotFoundException, IOException, SQLException {
    return JsonJobData.read( JsonJobData.blobBytes( rs, column ) );
  }
}
