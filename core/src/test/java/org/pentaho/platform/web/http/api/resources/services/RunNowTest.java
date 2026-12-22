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

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;

import org.junit.Before;
import org.junit.Test;
import org.pentaho.platform.api.scheduler2.IJob;
import org.pentaho.platform.api.scheduler2.Job;
import org.pentaho.platform.scheduler2.quartz.RunNowKeys;
import org.pentaho.platform.web.http.api.resources.services.RunNow.Result;

/** Running a schedule now from outside the server (CWBA-614): who may, how often, retries, and the audit. */
public class RunNowTest {

  private static final long T0 = 1_798_000_000_000L;
  private static final String SUZYS = "suzy\tNightly\t1";

  private final AtomicLong now = new AtomicLong( T0 );
  private final Map<String, IJob> schedules = new HashMap<>();
  private final List<String> started = new ArrayList<>();
  private final List<String> audited = new ArrayList<>();
  private final AtomicBoolean startFails = new AtomicBoolean();
  private final AtomicInteger perMinute = new AtomicInteger( 60 );
  private RunNow runNow;

  @Before
  public void setUp() {
    Job job = new Job();
    job.setJobId( SUZYS );
    job.setUserName( "suzy" );
    schedules.put( SUZYS, job );
    RunNowKeys keys = new RunNowKeys( null, null, null, now::get );
    runNow = new RunNow( new RunNow.Jobs() {
      @Override
      public IJob find( String jobId ) {
        return schedules.get( jobId );
      }

      @Override
      public void start( String jobId ) {
        if ( startFails.get() ) {
          throw new IllegalStateException( "no" );
        }
        started.add( jobId );
      }
    }, () -> keys, ( caller, jobId, keyHash, result ) -> audited.add( caller.name() + " " + jobId + " " + result + " "
      + RunNowAudit.line( caller, keyHash ) ), perMinute::get, now::get );
  }

  private static RunNow.Caller caller( String name, boolean admin, String token, Collection<String> scopes ) {
    return new RunNow.Caller() {
      @Override
      public String name() {
        return name;
      }

      @Override
      public boolean administers() {
        return admin;
      }

      @Override
      public String tokenId() {
        return token;
      }

      @Override
      public Collection<String> scopes() {
        return scopes;
      }

      @Override
      public String client() {
        return "10.0.0.7";
      }
    };
  }

  private static RunNow.Caller user( String name ) {
    return caller( name, false, null, null );
  }

  @Test
  public void theOwnerRunsTheirSchedule() {
    RunNow.Outcome out = runNow.run( user( "suzy" ), SUZYS, null );
    assertEquals( Result.STARTED, out.result );
    assertEquals( 200, out.result.status );
    assertEquals( T0, out.at );
    assertEquals( List.of( SUZYS ), started );
  }

  @Test
  public void somebodyElsesScheduleIsNotThere() {
    assertEquals( Result.NOT_FOUND, runNow.run( user( "tiffany" ), SUZYS, null ).result );
    assertEquals( Result.NOT_FOUND, runNow.run( user( "tiffany" ), "tiffany\tNothing\t1", null ).result );
    assertTrue( started.isEmpty() );
  }

  @Test
  public void anAdministratorRunsAnybodysSchedule() {
    assertEquals( Result.STARTED, runNow.run( caller( "admin", true, null, null ), SUZYS, null ).result );
    assertEquals( List.of( SUZYS ), started );
  }

  @Test
  public void nobodySignedInIsRefused() {
    RunNow.Outcome out = runNow.run( user( null ), SUZYS, null );
    assertEquals( Result.NOT_SIGNED_IN, out.result );
    assertEquals( 401, out.result.status );
    assertEquals( Result.NOT_SIGNED_IN, runNow.run( user( "" ), SUZYS, null ).result );
    assertTrue( started.isEmpty() );
    assertEquals( 2, audited.size() );
  }

  @Test
  public void aScopedTokenNeedsTheRunNowScope() {
    assertEquals( Result.OUT_OF_SCOPE, runNow.run( caller( "suzy", false, "t-1", List.of( "repository:read" ) ), SUZYS,
      null ).result );
    assertTrue( started.isEmpty() );
    assertEquals( Result.STARTED, runNow.run( caller( "suzy", false, "t-2", List.of( RunNow.SCOPE ) ), SUZYS,
      null ).result );
    // a token without scopes may do what its user may
    assertEquals( Result.STARTED, runNow.run( caller( "suzy", false, "t-3", null ), SUZYS, null ).result );
    // the scope doesn't widen what the user may
    assertEquals( Result.NOT_FOUND, runNow.run( caller( "tiffany", false, "t-4", List.of( RunNow.SCOPE ) ), SUZYS,
      null ).result );
  }

  @Test
  public void aRetryWithTheSameKeyDoesntRunItTwice() {
    assertEquals( Result.STARTED, runNow.run( user( "suzy" ), SUZYS, "nightly-2026-12-22" ).result );
    now.addAndGet( 30_000 );
    RunNow.Outcome again = runNow.run( user( "suzy" ), SUZYS, "nightly-2026-12-22" );
    assertEquals( Result.ALREADY_STARTED, again.result );
    assertEquals( 200, again.result.status );
    assertEquals( T0, again.at );
    assertEquals( 1, started.size() );
    assertEquals( Result.STARTED, runNow.run( user( "suzy" ), SUZYS, "nightly-2026-12-23" ).result );
    assertEquals( 2, started.size() );
  }

  @Test
  public void aKeyUsedForAnotherScheduleIsAConflict() {
    Job other = new Job();
    other.setJobId( "suzy\tWeekly\t2" );
    other.setUserName( "suzy" );
    schedules.put( other.getJobId(), other );
    runNow.run( user( "suzy" ), SUZYS, "k" );
    RunNow.Outcome out = runNow.run( user( "suzy" ), other.getJobId(), "k" );
    assertEquals( Result.KEY_REUSED, out.result );
    assertEquals( 409, out.result.status );
    assertEquals( 1, started.size() );
  }

  @Test
  public void aKeyDoesntTellWhetherSomebodyElsesScheduleExists() {
    runNow.run( user( "suzy" ), SUZYS, "k" );
    assertEquals( Result.NOT_FOUND, runNow.run( user( "tiffany" ), SUZYS, "k" ).result );
  }

  @Test
  public void aRunThatDidntStartCanBeRetriedWithItsKey() {
    startFails.set( true );
    assertEquals( Result.FAILED, runNow.run( user( "suzy" ), SUZYS, "k" ).result );
    startFails.set( false );
    assertEquals( Result.STARTED, runNow.run( user( "suzy" ), SUZYS, "k" ).result );
  }

  @Test
  public void badRequests() {
    assertEquals( Result.BAD_REQUEST, runNow.run( user( "suzy" ), null, null ).result );
    assertEquals( Result.BAD_REQUEST, runNow.run( user( "suzy" ), " ", null ).result );
    assertEquals( Result.BAD_REQUEST, runNow.run( user( "suzy" ), "x".repeat( 1001 ), null ).result );
    assertEquals( Result.BAD_REQUEST, runNow.run( user( "suzy" ), SUZYS, "has space" ).result );
    assertEquals( Result.BAD_REQUEST, runNow.run( user( "suzy" ), SUZYS, "" ).result );
    assertTrue( started.isEmpty() );
  }

  @Test
  public void eachPersonHasARateOfTheirOwn() {
    perMinute.set( 3 );
    for ( int i = 0; i < 3; i++ ) {
      assertEquals( Result.STARTED, runNow.run( user( "suzy" ), SUZYS, null ).result );
      now.addAndGet( 1_000 );
    }
    RunNow.Outcome out = runNow.run( user( "suzy" ), SUZYS, null );
    assertEquals( Result.TOO_MANY, out.result );
    assertEquals( 429, out.result.status );
    assertEquals( 57, out.retryAfter );
    // requests that are refused count too, so probing for schedules is slowed as well
    assertEquals( Result.TOO_MANY, runNow.run( user( "suzy" ), "suzy\tother\t1", null ).result );
    assertEquals( Result.STARTED, runNow.run( caller( "admin", true, null, null ), SUZYS, null ).result );
    now.set( T0 + 60_000 );
    assertEquals( Result.STARTED, runNow.run( user( "suzy" ), SUZYS, null ).result );
    assertEquals( 5, started.size() );
  }

  @Test
  public void everyRequestIsAuditedWithoutItsKey() {
    runNow.run( caller( "suzy", false, "tok-9", List.of( RunNow.SCOPE ) ), SUZYS, "my-key-123" );
    runNow.run( user( "tiffany" ), SUZYS, null );
    assertEquals( 2, audited.size() );
    String first = audited.get( 0 );
    assertTrue( first, first.startsWith( "suzy " + SUZYS + " STARTED token=tok-9 scoped=true client=10.0.0.7 key=" ) );
    assertTrue( first, first.endsWith( RunNowKeys.hash( "suzy", "my-key-123" ).substring( 0, 16 ) ) );
    assertFalse( first, first.contains( "my-key-123" ) );
    assertEquals( "tiffany " + SUZYS + " NOT_FOUND token=- scoped=false client=10.0.0.7 key=-", audited.get( 1 ) );
  }

  @Test
  public void anAuditFailureDoesntChangeTheAnswer() {
    RunNow quiet = new RunNow( new RunNow.Jobs() {
      @Override
      public IJob find( String jobId ) {
        return schedules.get( jobId );
      }

      @Override
      public void start( String jobId ) {
        started.add( jobId );
      }
    }, () -> new RunNowKeys( null, null, null, now::get ), ( c, j, k, r ) -> {
      throw new IllegalStateException( "audit down" );
    }, perMinute::get, now::get );
    assertEquals( Result.STARTED, quiet.run( user( "suzy" ), SUZYS, null ).result );
  }

  @Test
  public void anAuditLineIsOneLine() {
    assertEquals( "a_b_c", RunNowAudit.clean( "a\nb\tc" ) );
    assertEquals( 301, RunNowAudit.clean( "x".repeat( 400 ) ).length() );
  }
}
