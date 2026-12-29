// SPDX-FileCopyrightText: 2026 CrossWalk Data
// SPDX-License-Identifier: LicenseRef-CrossWalk-Proprietary
package com.crosswalkdata.scheduler.rest;

import jakarta.ws.rs.Produces;
import jakarta.ws.rs.core.MediaType;
import jakarta.ws.rs.ext.ContextResolver;
import jakarta.ws.rs.ext.Provider;
import jakarta.xml.bind.JAXBContext;
import jakarta.xml.bind.JAXBException;
import jakarta.xml.bind.Unmarshaller;
import jakarta.xml.bind.ValidationEvent;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Unmarshallers for the scheduler's JSON requests. They come from {@link SchedulerJsonProvider}'s JAXB context, so
 * they read the mapped notation, and they stop at a date that {@link IsoOrEpochDateAdapter} cannot read: Jersey then
 * answers 400 instead of passing on a request whose date is silently null. Any other problem is handled as JAXB does
 * by default.
 */
@Provider
@Produces( MediaType.APPLICATION_JSON )
public class StrictJsonUnmarshallers implements ContextResolver<Unmarshaller> {

  private final Logger logger = LoggerFactory.getLogger( getClass() );
  private final SchedulerJsonProvider contexts;

  public StrictJsonUnmarshallers() throws Exception {
    this( new SchedulerJsonProvider() );
  }

  StrictJsonUnmarshallers( SchedulerJsonProvider contexts ) {
    this.contexts = contexts;
  }

  @Override
  public Unmarshaller getContext( Class<?> type ) {
    JAXBContext context = contexts.getContext( type );
    if ( context == null ) {
      return null;
    }
    try {
      Unmarshaller unmarshaller = context.createUnmarshaller();
      unmarshaller.setEventHandler( StrictJsonUnmarshallers::continueUnlessUnreadableDate );
      return unmarshaller;
    } catch ( JAXBException e ) {
      logger.error( "Could not create the JSON unmarshaller for " + type, e );
      return null;
    }
  }

  static boolean continueUnlessUnreadableDate( ValidationEvent event ) {
    for ( Throwable t = event.getLinkedException(); t != null; t = t.getCause() ) {
      if ( t instanceof IsoOrEpochDateAdapter.UnreadableDateException ) {
        return false;
      }
      if ( t.getCause() == t ) {
        break;
      }
    }
    return true;
  }
}
