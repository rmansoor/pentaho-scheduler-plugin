// SPDX-FileCopyrightText: 2026 CrossWalk Data
// SPDX-License-Identifier: LicenseRef-CrossWalk-Proprietary
package com.crosswalkdata.scheduler.rest;

import jakarta.xml.bind.DatatypeConverter;
import jakarta.xml.bind.annotation.adapters.XmlAdapter;

import java.util.Calendar;
import java.util.Date;
import java.util.regex.Pattern;

/**
 * A date as the scheduler's clients send it: ISO 8601 date and time text ({@code xs:dateTime}, with an offset or
 * {@code Z}, with or without milliseconds), or a whole number of milliseconds since 1970. Written as JAXB writes a
 * {@link Date} by default: {@code xs:dateTime} text in the server's time zone.
 * <p>
 * Text that is neither is refused with an {@link UnreadableDateException}; {@link StrictJsonUnmarshallers} makes a JSON
 * request with such a date fail as a client error instead of carrying a silent null.
 */
public class IsoOrEpochDateAdapter extends XmlAdapter<String, Date> {

  private static final Pattern EPOCH_MILLISECONDS = Pattern.compile( "-?\\d{1,19}" );

  /** A date text that is neither ISO 8601 nor milliseconds since 1970. */
  public static class UnreadableDateException extends IllegalArgumentException {
    private static final long serialVersionUID = 1L;

    UnreadableDateException( String message, Throwable cause ) {
      super( message, cause );
    }
  }

  @Override
  public Date unmarshal( String text ) {
    if ( text == null ) {
      return null;
    }
    String value = text.trim();
    if ( value.isEmpty() ) {
      return null;
    }
    if ( EPOCH_MILLISECONDS.matcher( value ).matches() ) {
      return new Date( Long.parseLong( value ) );
    }
    try {
      return DatatypeConverter.parseDateTime( value ).getTime();
    } catch ( RuntimeException e ) {
      throw new UnreadableDateException( "Not a date (ISO 8601 or milliseconds since 1970): " + value, e );
    }
  }

  @Override
  public String marshal( Date date ) {
    if ( date == null ) {
      return null;
    }
    Calendar c = Calendar.getInstance();
    c.setTime( date );
    return DatatypeConverter.printDateTime( c );
  }
}
