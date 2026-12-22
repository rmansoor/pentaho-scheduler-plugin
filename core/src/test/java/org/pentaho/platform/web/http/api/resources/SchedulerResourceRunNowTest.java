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


package org.pentaho.platform.web.http.api.resources;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.util.List;
import java.util.Map;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.ws.rs.core.Response;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.pentaho.platform.engine.core.system.PentahoSessionHolder;
import org.pentaho.platform.engine.core.system.StandaloneSession;
import org.pentaho.platform.web.http.api.resources.services.ISchedulerServicePlugin;
import org.pentaho.platform.web.http.api.resources.services.RunNow;
import org.springframework.security.authentication.AnonymousAuthenticationToken;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;

/** {@code POST /jobs/run-now} (CWBA-614): what the endpoint answers and who it says is asking. */
public class SchedulerResourceRunNowTest {

  private ISchedulerServicePlugin service;
  private SchedulerResource resource;
  private HttpServletRequest request;

  @Before
  public void setUp() {
    service = mock( ISchedulerServicePlugin.class );
    resource = new SchedulerResource( service );
    request = mock( HttpServletRequest.class );
    when( request.getRemoteAddr() ).thenReturn( "10.0.0.7" );
  }

  @After
  public void tearDown() {
    SecurityContextHolder.clearContext();
    PentahoSessionHolder.removeSession();
  }

  private static JobRequest job( String id ) {
    JobRequest r = new JobRequest();
    r.setJobId( id );
    return r;
  }

  private void answers( RunNow.Result result, long at, int retryAfter ) {
    when( service.runNow( any(), eq( "j1" ), any() ) ).thenReturn( new RunNow.Outcome( result, at, retryAfter ) );
  }

  @Test
  public void aStartedRunAnswersWithTheScheduleAndTime() {
    answers( RunNow.Result.STARTED, 42L, 0 );
    Response r = resource.runNow( job( "j1" ), "k", request );
    assertEquals( 200, r.getStatus() );
    assertEquals( "{\"jobId\":\"j1\",\"result\":\"STARTED\",\"at\":42}", r.getEntity() );
  }

  @Test
  public void aRepeatAnswersAsTheFirstDid() {
    answers( RunNow.Result.ALREADY_STARTED, 42L, 0 );
    Response r = resource.runNow( job( "j1" ), "k", request );
    assertEquals( 200, r.getStatus() );
    assertTrue( r.getEntity().toString().contains( "\"ALREADY_STARTED\"" ) );
  }

  @Test
  public void refusalsHaveNoBody() {
    for ( RunNow.Result result : new RunNow.Result[] { RunNow.Result.NOT_FOUND, RunNow.Result.NOT_SIGNED_IN,
      RunNow.Result.OUT_OF_SCOPE, RunNow.Result.KEY_REUSED, RunNow.Result.BAD_REQUEST, RunNow.Result.FAILED } ) {
      answers( result, 0, 0 );
      Response r = resource.runNow( job( "j1" ), null, request );
      assertEquals( result.status, r.getStatus() );
      assertNull( r.getEntity() );
    }
  }

  @Test
  public void tooManySaysWhenToComeBack() {
    answers( RunNow.Result.TOO_MANY, 0, 17 );
    Response r = resource.runNow( job( "j1" ), null, request );
    assertEquals( 429, r.getStatus() );
    assertEquals( "17", String.valueOf( r.getHeaders().getFirst( "Retry-After" ) ) );
  }

  @Test
  public void anAnonymousCallerIsNobody() {
    SecurityContextHolder.getContext().setAuthentication( new AnonymousAuthenticationToken( "key", "anonymousUser",
      List.of( new SimpleGrantedAuthority( "Anonymous" ) ) ) );
    PentahoSessionHolder.setSession( new StandaloneSession( "anonymousUser" ) );
    assertNull( resource.caller( request ).name() );
  }

  @Test
  public void aTokenSignInIsNamedWithItsScopes() {
    UsernamePasswordAuthenticationToken auth = new UsernamePasswordAuthenticationToken( "suzy", null,
      List.of( new SimpleGrantedAuthority( "Authenticated" ) ) );
    auth.setDetails( Map.of( SchedulerResource.TOKEN_DETAIL, "tok-1", SchedulerResource.SCOPES_DETAIL,
      List.of( RunNow.SCOPE ) ) );
    SecurityContextHolder.getContext().setAuthentication( auth );
    StandaloneSession session = new StandaloneSession( "suzy" );
    session.setAuthenticated( "suzy" );
    PentahoSessionHolder.setSession( session );
    RunNow.Caller caller = resource.caller( request );
    assertEquals( "suzy", caller.name() );
    assertEquals( "tok-1", caller.tokenId() );
    assertEquals( List.of( RunNow.SCOPE ), caller.scopes() );
    assertEquals( "10.0.0.7", caller.client() );
  }

  @Test
  public void anOrdinarySignInHasNoTokenAndNoScopes() {
    SecurityContextHolder.getContext().setAuthentication( new UsernamePasswordAuthenticationToken( "suzy", null,
      List.of( new SimpleGrantedAuthority( "Authenticated" ) ) ) );
    StandaloneSession session = new StandaloneSession( "suzy" );
    session.setAuthenticated( "suzy" );
    PentahoSessionHolder.setSession( session );
    RunNow.Caller caller = resource.caller( request );
    assertEquals( "suzy", caller.name() );
    assertNull( caller.tokenId() );
    assertNull( caller.scopes() );
  }
}
