// SPDX-FileCopyrightText: 2026 CrossWalk Data
// SPDX-License-Identifier: LicenseRef-CrossWalk-Proprietary


package org.pentaho.platform.web.http.api.resources.services;

import org.junit.Before;
import org.junit.Test;
import org.pentaho.platform.api.engine.IAuthorizationPolicy;
import org.pentaho.platform.api.engine.IPentahoSession;
import org.pentaho.platform.api.scheduler2.IJob;
import org.pentaho.platform.api.scheduler2.IJobFilter;
import org.pentaho.platform.api.scheduler2.IScheduler;
import org.pentaho.platform.api.scheduler2.Job;
import org.pentaho.platform.api.scheduler2.JobState;
import org.pentaho.platform.security.policy.rolebased.actions.AdministerSecurityAction;
import org.pentaho.platform.security.policy.rolebased.actions.SchedulerAction;
import org.pentaho.platform.security.policy.rolebased.actions.SchedulerExecuteAction;
import org.pentaho.platform.web.http.api.resources.JobRequest;
import org.pentaho.platform.web.http.api.resources.JobScheduleParam;
import org.pentaho.platform.web.http.api.resources.JobScheduleRequest;

import java.util.ArrayList;
import java.util.List;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.spy;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * Changing, running or reading a schedule is for its owner and for administrators (Administer Security). Schedule
 * Content and Execute Schedules cover one's own schedules only.
 */
public class SchedulerServiceOwnerTest {
  private static final String ID = "pat\tReport\t1";

  private SchedulerService service;
  private IScheduler scheduler;
  private IAuthorizationPolicy policy;
  private Job job;

  @Before
  public void setUp() throws Exception {
    service = spy( new SchedulerService() );
    scheduler = mock( IScheduler.class );
    policy = mock( IAuthorizationPolicy.class );
    service.scheduler = scheduler;
    service.policy = policy;
    // everyone here may schedule and execute schedules: neither is enough for somebody else's
    when( policy.isAllowed( SchedulerAction.NAME ) ).thenReturn( true );
    when( policy.isAllowed( SchedulerExecuteAction.NAME ) ).thenReturn( true );
    job = mock( Job.class );
    when( job.getUserName() ).thenReturn( "pat" );
    when( job.getJobId() ).thenReturn( ID );
    when( job.getState() ).thenReturn( JobState.NORMAL );
    when( scheduler.getJob( ID ) ).thenReturn( job );
  }

  private void signedInAs( String name, boolean admin ) {
    IPentahoSession session = mock( IPentahoSession.class );
    when( session.getName() ).thenReturn( name );
    doReturn( session ).when( service ).getSession();
    when( policy.isAllowed( AdministerSecurityAction.NAME ) ).thenReturn( admin );
  }

  private void owner() {
    signedInAs( "pat", false );
  }

  private void otherUser() {
    signedInAs( "suzy", false );
  }

  private void admin() {
    signedInAs( "admin", true );
  }

  private void missing() throws Exception {
    owner();
    when( scheduler.getJob( anyString() ) ).thenReturn( null );
  }

  // pause

  @Test
  public void pauseOwner() throws Exception {
    owner();
    assertEquals( JobState.NORMAL, service.pauseJob( ID ) );
    verify( scheduler ).pauseJob( ID );
  }

  @Test
  public void pauseOtherUserRefused() throws Exception {
    otherUser();
    assertNull( service.pauseJob( ID ) );
    verify( scheduler, never() ).pauseJob( anyString() );
  }

  @Test
  public void pauseAdmin() throws Exception {
    admin();
    assertEquals( JobState.NORMAL, service.pauseJob( ID ) );
    verify( scheduler ).pauseJob( ID );
  }

  @Test
  public void pauseMissing() throws Exception {
    missing();
    assertNull( service.pauseJob( "nope" ) );
    assertNull( service.pauseJob( null ) );
    verify( scheduler, never() ).pauseJob( anyString() );
  }

  // resume

  @Test
  public void resumeOwner() throws Exception {
    owner();
    assertEquals( JobState.NORMAL, service.resumeJob( ID ) );
    verify( scheduler ).resumeJob( ID );
  }

  @Test
  public void resumeOtherUserRefused() throws Exception {
    otherUser();
    assertNull( service.resumeJob( ID ) );
    verify( scheduler, never() ).resumeJob( anyString() );
  }

  @Test
  public void resumeAdmin() throws Exception {
    admin();
    assertEquals( JobState.NORMAL, service.resumeJob( ID ) );
    verify( scheduler ).resumeJob( ID );
  }

  @Test
  public void resumeMissing() throws Exception {
    missing();
    assertNull( service.resumeJob( "nope" ) );
    verify( scheduler, never() ).resumeJob( anyString() );
  }

  // remove

  @Test
  public void removeOwner() throws Exception {
    owner();
    assertTrue( service.removeJob( ID ) );
    verify( scheduler ).removeJob( ID );
  }

  @Test
  public void removeOtherUserRefused() throws Exception {
    otherUser();
    assertFalse( service.removeJob( ID ) );
    verify( scheduler, never() ).removeJob( anyString() );
  }

  @Test
  public void removeAdmin() throws Exception {
    admin();
    assertTrue( service.removeJob( ID ) );
    verify( scheduler ).removeJob( ID );
  }

  @Test
  public void removeMissing() throws Exception {
    missing();
    assertFalse( service.removeJob( "nope" ) );
    verify( scheduler, never() ).removeJob( anyString() );
  }

  // run now

  @Test
  public void triggerOwner() throws Exception {
    owner();
    assertEquals( job, service.triggerNow( ID ) );
    verify( scheduler ).triggerNow( ID );
  }

  @Test
  public void triggerOtherUserRefused() throws Exception {
    otherUser();
    assertNull( service.triggerNow( ID ) );
    verify( scheduler, never() ).triggerNow( anyString() );
  }

  @Test
  public void triggerAdmin() throws Exception {
    admin();
    assertEquals( job, service.triggerNow( ID ) );
    verify( scheduler ).triggerNow( ID );
  }

  @Test
  public void triggerMissing() throws Exception {
    missing();
    assertNull( service.triggerNow( "nope" ) );
    verify( scheduler, never() ).triggerNow( anyString() );
  }

  // edit

  private JobScheduleRequest edit( String jobId ) {
    JobScheduleRequest request = new JobScheduleRequest();
    request.setJobId( jobId );
    request.setJobParameters( new ArrayList<>() );
    return request;
  }

  @Test
  public void editOwner() throws Exception {
    owner();
    Job replacement = mock( Job.class );
    doReturn( replacement ).when( service ).createJob( any( JobScheduleRequest.class ) );
    assertEquals( replacement, service.updateJob( edit( ID ) ) );
    verify( scheduler ).removeJob( ID );
  }

  @Test
  public void editOtherUserRefused() throws Exception {
    otherUser();
    try {
      service.updateJob( edit( ID ) );
      fail( "somebody else's schedule was changed" );
    } catch ( IllegalAccessException expected ) {
      // refused
    }
    verify( service, never() ).createJob( any( JobScheduleRequest.class ) );
    verify( scheduler, never() ).removeJob( anyString() );
  }

  @Test
  public void editAdminKeepsTheOwner() throws Exception {
    admin();
    Job replacement = mock( Job.class );
    doReturn( replacement ).when( service ).createJob( any( JobScheduleRequest.class ) );
    JobScheduleRequest request = edit( ID );
    assertEquals( replacement, service.updateJob( request ) );
    assertTrue( request.getJobParameters().stream().anyMatch(
      p -> IScheduler.RESERVEDMAPKEY_ACTIONUSER.equals( p.getName() ) && "pat".equals( p.getValue() ) ) );
    verify( scheduler ).removeJob( ID );
  }

  @Test
  public void editMissingDoesNotRemoveAnything() throws Exception {
    missing();
    doReturn( mock( Job.class ) ).when( service ).createJob( any( JobScheduleRequest.class ) );
    service.updateJob( edit( "nope" ) );
    verify( scheduler, never() ).removeJob( anyString() );
  }

  // make a schedule for somebody else

  private JobScheduleRequest naming( String owner ) {
    JobScheduleRequest request = new JobScheduleRequest();
    List<org.pentaho.platform.api.scheduler2.IJobScheduleParam> params = new ArrayList<>();
    params.add( new JobScheduleParam( IScheduler.RESERVEDMAPKEY_ACTIONUSER, owner ) );
    request.setJobParameters( params );
    return request;
  }

  @Test
  public void createForSomebodyElseRefused() throws Exception {
    otherUser();
    try {
      service.createJob( naming( "pat" ) );
      fail( "a schedule was made to run as somebody else" );
    } catch ( IllegalAccessException expected ) {
      // refused
    }
  }

  @Test
  public void namingOneselfOrBeingAdminPassesTheOwnerCheck() {
    otherUser();
    assertTrue( service.namesCallerAsOwner( naming( "suzy" ) ) );
    assertFalse( service.namesCallerAsOwner( naming( "pat" ) ) );
    admin();
    assertTrue( service.canAdminister() );
  }

  // state

  private JobRequest request( String jobId ) {
    JobRequest r = new JobRequest();
    r.setJobId( jobId );
    return r;
  }

  @Test
  public void stateOwner() throws Exception {
    owner();
    assertEquals( JobState.NORMAL, service.getJobState( request( ID ) ) );
  }

  @Test( expected = UnsupportedOperationException.class )
  public void stateOtherUserRefused() throws Exception {
    otherUser();
    service.getJobState( request( ID ) );
  }

  @Test
  public void stateAdmin() throws Exception {
    admin();
    assertEquals( JobState.NORMAL, service.getJobState( request( ID ) ) );
  }

  @Test( expected = UnsupportedOperationException.class )
  public void stateMissing() throws Exception {
    missing();
    service.getJobState( request( "nope" ) );
  }

  // details

  @Test
  public void infoOwnerAndAdmin() throws Exception {
    when( job.getJobParams() ).thenReturn( new java.util.HashMap<>() );
    owner();
    assertEquals( job, service.getJobInfo( ID ) );
    admin();
    assertEquals( job, service.getJobInfo( ID ) );
  }

  @Test( expected = RuntimeException.class )
  public void infoOtherUserRefused() throws Exception {
    otherUser();
    service.getJobInfo( ID );
  }

  @Test
  public void infoMissing() throws Exception {
    missing();
    assertNull( service.getJobInfo( "nope" ) );
  }

  // list

  private List<IJob> listed() throws Exception {
    IJob mine = mock( IJob.class );
    when( mine.getUserName() ).thenReturn( "suzy" );
    when( mine.getJobName() ).thenReturn( "mine" );
    IJob theirs = mock( IJob.class );
    when( theirs.getUserName() ).thenReturn( "pat" );
    when( theirs.getJobName() ).thenReturn( "theirs" );
    doAnswer( call -> {
      IJobFilter filter = call.getArgument( 0 );
      List<IJob> out = new ArrayList<>();
      for ( IJob j : List.of( mine, theirs ) ) {
        if ( filter.accept( j ) ) {
          out.add( j );
        }
      }
      return out;
    } ).when( scheduler ).getJobs( any( IJobFilter.class ) );
    doReturn( false ).when( service ).signedInWithScopedToken();
    return service.getJobs();
  }

  @Test
  public void listOtherUserSeesOnlyTheirOwn() throws Exception {
    otherUser();
    List<IJob> jobs = listed();
    assertEquals( 1, jobs.size() );
    assertEquals( "suzy", jobs.get( 0 ).getUserName() );
  }

  @Test
  public void listAdminSeesAll() throws Exception {
    admin();
    assertEquals( 2, listed().size() );
  }
}
