// SPDX-FileCopyrightText: 2026 CrossWalk Data
// SPDX-License-Identifier: LicenseRef-CrossWalk-Proprietary
package org.pentaho.platform.scheduler2.quartz;

import org.junit.Test;
import org.pentaho.platform.web.http.api.resources.SchedulerResourceReasons;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

/** CWBA-1023: the code of a failed run, from checks and exception types only. */
public class RunFailureCodesTest {

  /** Spring's and the repository's denials have their own copies in the plugins: matched by name. */
  static class AccessDeniedException extends RuntimeException {
    AccessDeniedException( String m ) {
      super( m );
    }
  }

  private static RunFailureCodes.Files files( Boolean exists, Boolean mayRead ) {
    return new RunFailureCodes.Files() {
      @Override
      public Boolean exists( String path ) {
        return exists;
      }

      @Override
      public Boolean mayRead( String owner, String path ) {
        return mayRead;
      }
    };
  }

  @Test
  public void theActionsSentenceComesFirst() {
    assertEquals( RunFailureCodes.ACTION, RunFailureCodes.of( "The output folder is full.", new RuntimeException(), "/a", "suzy", files( false, false ) ) );
  }

  @Test
  public void aTechnicalSentenceDoesntCount() {
    assertEquals( RunFailureCodes.NOT_FOUND, RunFailureCodes.of( "jdbc:h2:mem:x failed", null, "/a", "suzy", files( false, true ) ) );
  }

  /** The platform's refusal of a pipeline run, matched by name as in the plugins (CWDI-532). */
  static class PipelineRunRefused extends Exception {
    enum Kind { NOT_ALLOWED, APPROVAL_NEEDED }

    private final Kind kind;

    PipelineRunRefused( Kind kind ) {
      super( "refused" );
      this.kind = kind;
    }

    public Kind getKind() {
      return kind;
    }
  }

  @Test
  public void aRunWaitingForAnApprovalSaysSo() {
    Exception wrapped = new IllegalStateException( "outer", new PipelineRunRefused( PipelineRunRefused.Kind.APPROVAL_NEEDED ) );
    assertEquals( RunFailureCodes.APPROVAL_NEEDED, RunFailureCodes.of( null, wrapped, "/a.ktr", "suzy", files( true, true ) ) );
    assertEquals( RunFailureCodes.OTHER, RunFailureCodes.of( null, new PipelineRunRefused( PipelineRunRefused.Kind.NOT_ALLOWED ), "/a.ktr",
      "suzy", files( true, true ) ) );
    assertEquals( RunFailureCodes.APPROVAL_NEEDED, RunFailureCodes.known( "APPROVAL_NEEDED" ) );
  }

  @Test
  public void anAccessDenialAnywhereInTheChain() {
    Exception wrapped = new IllegalStateException( "outer", new AccessDeniedException( "no" ) );
    assertEquals( RunFailureCodes.NOT_ALLOWED, RunFailureCodes.of( null, wrapped, "/a", "suzy", files( true, true ) ) );
  }

  @Test
  public void aMissingFileThenAFileTheOwnerMayNotRead() {
    assertEquals( RunFailureCodes.NOT_FOUND, RunFailureCodes.of( null, new RuntimeException(), "/gone.prpt", "suzy", files( false, null ) ) );
    assertEquals( RunFailureCodes.NOT_ALLOWED, RunFailureCodes.of( null, new RuntimeException(), "/a.prpt", "suzy", files( true, false ) ) );
  }

  @Test
  public void otherwiseOtherAndNeverTheMessage() {
    String message = "Connection refused: jdbc:postgresql://db.internal password=hunter2";
    assertEquals( RunFailureCodes.OTHER, RunFailureCodes.of( null, new RuntimeException( message ), "/a.prpt", "suzy", files( true, true ) ) );
    assertEquals( RunFailureCodes.OTHER, RunFailureCodes.of( null, null, null, null, null ) );
    assertEquals( "a check that can't tell", RunFailureCodes.OTHER, RunFailureCodes.of( null, null, "/a", "suzy", files( null, null ) ) );
    RunFailureCodes.Files broken = new RunFailureCodes.Files() {
      @Override
      public Boolean exists( String path ) {
        throw new IllegalStateException( "no repository" );
      }

      @Override
      public Boolean mayRead( String owner, String path ) {
        return null;
      }
    };
    assertEquals( RunFailureCodes.OTHER, RunFailureCodes.of( null, null, "/a", "suzy", broken ) );
  }

  @Test
  public void othersGetNoReasonsInTheHistory() {
    Map<String, Object> failed = new HashMap<>();
    failed.put( "kind", "RAN" );
    failed.put( "detail", "FAILED" );
    failed.put( "reason", "The output folder is full." );
    failed.put( "reasonCode", RunFailureCodes.NOT_ALLOWED );
    List<Object> events = new ArrayList<>();
    events.add( failed );
    Map<String, Object> body = new HashMap<>();
    body.put( "events", events );
    @SuppressWarnings( "unchecked" )
    Map<String, Object> shown = (Map<String, Object>) ( (List<Object>) SchedulerResourceReasons.strip( body ).get( "events" ) ).get( 0 );
    assertFalse( shown.containsKey( "reason" ) );
    assertFalse( shown.containsKey( "reasonCode" ) );
    assertTrue( "that it failed stays", "FAILED".equals( shown.get( "detail" ) ) );
    assertTrue( "the owner's copy is untouched", failed.containsKey( "reason" ) );
    // and an immutable history, as some sources give, is fine too
    SchedulerResourceReasons.strip( Map.of( "events", List.of( Map.of( "kind", "RAN", "reasonCode", "OTHER" ) ) ) );
  }
}
