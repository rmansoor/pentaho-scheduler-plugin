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

import org.junit.Test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

/** CWBA-504: only an action's own sentence for people is shown, never anything technical. */
public class FailureReasonsTest {

  public static class Says {
    private final Object reason;

    Says( Object reason ) {
      this.reason = reason;
    }

    public String getFailureReason() {
      return (String) reason;
    }
  }

  public static class Throws {
    public String getFailureReason() {
      throw new IllegalStateException( "boom" );
    }
  }

  public static class Other {
    public Object getFailureReason() {
      return "not a string method";
    }
  }

  @Test
  public void theActionsSentence() {
    String de = "Diese Daten können nicht geöffnet werden. Das Datenmodell „SALES“ gibt es nicht.";
    assertEquals( de, FailureReasons.of( new Says( de ) ) );
    assertEquals( "One line.", FailureReasons.of( new Says( "  One\n\tline.  " ) ) );
  }

  @Test
  public void noneWhenTheActionHasNone() {
    assertNull( FailureReasons.of( null ) );
    assertNull( FailureReasons.of( new Object() ) );
    assertNull( FailureReasons.of( new Says( null ) ) );
    assertNull( FailureReasons.of( new Says( "  " ) ) );
    assertNull( FailureReasons.of( new Throws() ) );
    assertNull( FailureReasons.of( new Other() ) );
  }

  @Test
  public void nothingTechnical() {
    for ( String technical : new String[] {
      "Couldn't connect to jdbc:postgresql://db.internal:5432/sales",
      "See https://example.org/x",
      "java.lang.NullPointerException",
      "Failed: SQLException in query",
      "at org.pentaho.Foo.bar(Foo.java:12)",
      "Query select name from customers failed",
      "insert into t values (1)",
      "update sales set x = 1",
      "delete from sales",
      "password=hunter2",
      "Host 10.0.0.12:8080 refused",
    } ) {
      assertNull( technical, FailureReasons.clean( technical ) );
    }
  }

  @Test
  public void plainSentencesWithTheseWordsStay() {
    assertEquals( "The report couldn't run: you don't have access to it at the moment.",
      FailureReasons.clean( "The report couldn't run: you don't have access to it at the moment." ) );
    assertEquals( "Select a data model again, then save the report.",
      FailureReasons.clean( "Select a data model again, then save the report." ) );
  }

  @Test
  public void longReasonsAreCut() {
    String r = FailureReasons.clean( "a".repeat( 5000 ) );
    assertEquals( FailureReasons.LONGEST, r.length() );
    assertTrue( r.endsWith( "…" ) );
  }
}
