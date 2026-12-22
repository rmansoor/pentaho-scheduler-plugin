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


package org.pentaho.platform.web.http.api.resources.services;

import org.apache.commons.logging.Log;
import org.apache.commons.logging.LogFactory;
import org.pentaho.platform.api.engine.IPentahoSession;
import org.pentaho.platform.engine.core.audit.AuditHelper;
import org.pentaho.platform.engine.core.system.PentahoSessionHolder;

/**
 * Records each run-now request (CWBA-614) as one INFO line on {@value RunNow#AUDIT_LOGGER} and one row in the audit
 * table (message type {@value #MESSAGE_TYPE}): who asked, with which token if any, whether the token was scoped, the
 * schedule, the answer, the client's address and the key's hash. Never the key itself.
 */
public class RunNowAudit implements RunNow.Audit {

  public static final String MESSAGE_TYPE = "run_now";
  private static final Log audit = LogFactory.getLog( RunNow.AUDIT_LOGGER );
  private static final Log logger = LogFactory.getLog( RunNowAudit.class );

  @Override
  public void record( RunNow.Caller caller, String jobId, String keyHash, RunNow.Result result ) {
    String detail = line( caller, keyHash );
    audit.info( "run-now user=" + orDash( caller.name() ) + " job=" + orDash( clean( jobId ) ) + " result=" + result.name()
      + " " + detail );
    try {
      IPentahoSession session = PentahoSessionHolder.getSession();
      AuditHelper.audit( session != null ? session.getId() : "", orDash( caller.name() ), orDash( clean( jobId ) ),
        RunNow.class.getName(), "run-now", MESSAGE_TYPE, result.name(), detail, 0, null );
    } catch ( RuntimeException e ) {
      logger.warn( "Couldn't write a run-now request to the audit table: " + e.getClass().getName() );
    }
  }

  static String line( RunNow.Caller caller, String keyHash ) {
    return "token=" + orDash( caller.tokenId() ) + " scoped=" + ( caller.scopes() != null ) + " client="
      + orDash( caller.client() ) + " key=" + ( keyHash == null ? "-" : keyHash.substring( 0, 16 ) );
  }

  /** One line, and not too long: the id comes from the request. */
  static String clean( String s ) {
    if ( s == null ) {
      return null;
    }
    String one = s.replaceAll( "[\\p{Cntrl}]", "_" );
    return one.length() > 300 ? one.substring( 0, 300 ) + "…" : one;
  }

  private static String orDash( String s ) {
    return s == null || s.isEmpty() ? "-" : s;
  }
}
