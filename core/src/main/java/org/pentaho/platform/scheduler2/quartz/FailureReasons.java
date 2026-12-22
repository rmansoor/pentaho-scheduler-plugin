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
package org.pentaho.platform.scheduler2.quartz;

import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.regex.Pattern;

/**
 * Why a scheduled run failed, in plain words, as the action itself says it (CWBA-504).
 *
 * <p>An action that knows says so with a public {@code String getFailureReason()}: a sentence for people, in the
 * owner's language, with no passwords, connection addresses, SQL or stack traces. It is found by its name, so the
 * plugins (each in its own class loader) need no new platform API. Exceptions are never used: their messages are
 * for developers and can hold any of those things.</p>
 *
 * <p>What an action gives is checked once more here, and dropped when it looks technical.</p>
 */
public final class FailureReasons {
  static final String METHOD = "getFailureReason";
  static final int LONGEST = 1000;

  /** Things that don't belong in a sentence for people: addresses, SQL, stack frames, exception names. */
  private static final Pattern TECHNICAL = Pattern.compile(
    "(?i)(://|\\bjdbc:|\\bat [\\w$.]+\\(|\\b[\\w$]+(Exception|Error)\\b|\\bselect\\s.+\\sfrom\\s|\\binsert\\s+into\\b"
      + "|\\bupdate\\s+\\S+\\s+set\\b|\\bdelete\\s+from\\b|password\\s*[=:]|\\b\\d{1,3}(\\.\\d{1,3}){3}(:\\d+)?\\b)" );

  private FailureReasons() {
  }

  /** The action's reason, or {@code null} when it gives none, or none that can be shown. */
  public static String of( Object action ) {
    if ( action == null ) {
      return null;
    }
    try {
      // from the first public class up, so a generated or private subclass still answers
      Class<?> type = action.getClass();
      while ( type != null && !Modifier.isPublic( type.getModifiers() ) ) {
        type = type.getSuperclass();
      }
      if ( type == null ) {
        return null;
      }
      Method m = type.getMethod( METHOD );
      if ( !Modifier.isPublic( m.getModifiers() ) || m.getReturnType() != String.class || m.getParameterCount() != 0 ) {
        return null;
      }
      Object reason = m.invoke( action );
      return clean( reason instanceof String ? (String) reason : null );
    } catch ( NoSuchMethodException e ) {
      return null;
    } catch ( Exception | LinkageError e ) {
      return null;
    }
  }

  /** One line, at most {@link #LONGEST} characters; {@code null} when empty or technical. */
  static String clean( String reason ) {
    if ( reason == null ) {
      return null;
    }
    String line = reason.replaceAll( "[\\p{Cntrl}\\s]+", " " ).trim();
    if ( line.isEmpty() || TECHNICAL.matcher( line ).find() ) {
      return null;
    }
    return line.length() <= LONGEST ? line : line.substring( 0, LONGEST - 1 ) + "…";
  }
}
