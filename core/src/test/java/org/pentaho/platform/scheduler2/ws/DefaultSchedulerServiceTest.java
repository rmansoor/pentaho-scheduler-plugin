/*! ******************************************************************************
 *
 * Pentaho
 *
 * Copyright (C) 2024 - 2026 by Pentaho Canada Inc. : http://www.pentaho.com
 *
 * Use of this software is governed by the Business Source License included
 * in the LICENSE.TXT file.
 *
 * Change Date: 2030-06-15
 ******************************************************************************/



package org.pentaho.platform.scheduler2.ws;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.mockito.ArgumentCaptor;
import org.mockito.Mockito;
import org.pentaho.platform.api.engine.IAuthorizationPolicy;
import org.pentaho.platform.api.engine.IPentahoSession;
import org.pentaho.platform.api.scheduler2.IJobFilter;
import org.pentaho.platform.api.scheduler2.IScheduler;
import org.pentaho.platform.api.scheduler2.Job;
import org.pentaho.platform.api.scheduler2.SchedulerException;
import org.pentaho.platform.api.scheduler2.SimpleJobTrigger;
import org.pentaho.platform.security.policy.rolebased.actions.SchedulerExecuteAction;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.fail;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.mock;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

public class DefaultSchedulerServiceTest {
  private ArgumentCaptor<IJobFilter> getJobsFilterCaptor;
  private DefaultSchedulerService defaultSchedulerService;

  @Before
  public void setUp() {
    defaultSchedulerService = Mockito.spy( new DefaultSchedulerService() );
    getJobsFilterCaptor = ArgumentCaptor.forClass( IJobFilter.class );
  }

  @After
  public void cleanup() {
    defaultSchedulerService = null;
    getJobsFilterCaptor = null;
  }

  @Test
  public void testGetJobsNonAdminUser() throws Exception {
    IPentahoSession sessionMock = mock( IPentahoSession.class );
    doReturn( sessionMock ).when( defaultSchedulerService ).getPentahoSession();

    IAuthorizationPolicy policyMock = mock( IAuthorizationPolicy.class );
    doReturn( policyMock ).when( defaultSchedulerService ).getAuthorizationPolicy();

    IScheduler iSchedulerMock = mock( IScheduler.class );
    doReturn( iSchedulerMock ).when( defaultSchedulerService ).getScheduler2();

    doReturn( "testUser1" ).when( sessionMock ).getName();
    when( policyMock.isAllowed( anyString() ) ).thenReturn( false );

    defaultSchedulerService.getJobs();
    verify( iSchedulerMock ).getJobs( getJobsFilterCaptor.capture() );
    IJobFilter filter = getJobsFilterCaptor.getValue();
    assertNotNull( filter );

    List<Job> testJobs = getJobs();
    List<Job> filteredJobs = new ArrayList<>();
    for ( Job job : testJobs ) {
      if ( filter.accept( job ) ) {
        filteredJobs.add( job );
      }
    }
    assertEquals( 1, filteredJobs.size() );
    assertEquals( "testJobName1", filteredJobs.get( 0 ).getJobName() );
    assertEquals( "testUser1", filteredJobs.get( 0 ).getUserName() );
  }

  @Test
  public void testGetJobsAdminUser() throws Exception {
    IPentahoSession sessionMock = mock( IPentahoSession.class );
    doReturn( sessionMock ).when( defaultSchedulerService ).getPentahoSession();

    IAuthorizationPolicy policyMock = mock( IAuthorizationPolicy.class );
    doReturn( policyMock ).when( defaultSchedulerService ).getAuthorizationPolicy();

    IScheduler iSchedulerMock = mock( IScheduler.class );
    doReturn( iSchedulerMock ).when( defaultSchedulerService ).getScheduler2();

    doReturn( "admin" ).when( sessionMock ).getName();
    doReturn( true ).when( policyMock ).isAllowed( "org.pentaho.security.administerSecurity" );
    doReturn( false ).when( policyMock ).isAllowed( SchedulerExecuteAction.NAME );

    defaultSchedulerService.getJobs();
    verify( iSchedulerMock ).getJobs( getJobsFilterCaptor.capture() );
    IJobFilter filter = getJobsFilterCaptor.getValue();
    assertNotNull( filter );

    List<Job> testJobs = getJobs();
    List<Job> filteredJobs = new ArrayList<>();
    for ( Job job : testJobs ) {
      if ( filter.accept( job ) ) {
        filteredJobs.add( job );
        assertNotEquals( "BlockoutAction", job.getJobName() );
      }
    }
    assertEquals( 10, filteredJobs.size() );

  }

  @Test
  public void testGetJobsExecuteSchedulePermission() throws SchedulerException {
    IPentahoSession sessionMock = mock( IPentahoSession.class );
    doReturn( sessionMock ).when( defaultSchedulerService ).getPentahoSession();

    IAuthorizationPolicy policyMock = mock( IAuthorizationPolicy.class );
    doReturn( policyMock ).when( defaultSchedulerService ).getAuthorizationPolicy();

    IScheduler iSchedulerMock = mock( IScheduler.class );
    doReturn( iSchedulerMock ).when( defaultSchedulerService ).getScheduler2();

    doReturn( "bob" ).when( sessionMock ).getName();
    doReturn( false ).when( policyMock ).isAllowed( "org.pentaho.security.administerSecurity" );
    doReturn( true ).when( policyMock ).isAllowed( SchedulerExecuteAction.NAME );

    defaultSchedulerService.getJobs();
    verify( iSchedulerMock ).getJobs( getJobsFilterCaptor.capture() );
    IJobFilter filter = getJobsFilterCaptor.getValue();
    assertNotNull( filter );

    List<Job> testJobs = getJobs();
    List<Job> filteredJobs = new ArrayList<>();
    for ( Job job : testJobs ) {
      if ( filter.accept( job ) ) {
        filteredJobs.add( job );
        assertNotEquals( "BlockoutAction", job.getJobName() );
      }
    }
    assertEquals( 10, filteredJobs.size() );
  }

  /**
   * Helper function that creates 11 jobs being:
   * - 10 owned by `testUser[1-10]` and with name `testJobName[1-10]`;
   * - 1 owned by `system` and with name `BlockoutAction`.
   */
  private List<Job> getJobs() {
    List<Job> jobs = new ArrayList<>();
    for ( int i = 0; i < 10; i++ ) {
      jobs.add( mockJob( "testUser" + i, "testJobName" + i ) );
    }
    jobs.add( mockJob( "system", "BlockoutAction" ) );
    return jobs;
  }

  private Job mockJob( String userName, String jobName ) {
    Job job = mock( Job.class );
    when( job.getUserName() ).thenReturn( userName );
    when( job.getJobName() ).thenReturn( jobName );
    return job;
  }

  // Pausing, resuming, changing or removing a schedule over SOAP: its owner or an administrator only.

  private interface Call {
    void run() throws Exception;
  }

  private static SchedulerException thrown( Call call ) throws Exception {
    try {
      call.run();
    } catch ( SchedulerException e ) {
      return e;
    }
    fail( "expected a SchedulerException" );
    return null;
  }

  private IScheduler ownerCheckSetUp( String caller, boolean admin, String jobId, String owner ) throws Exception {
    IPentahoSession session = mock( IPentahoSession.class );
    doReturn( session ).when( defaultSchedulerService ).getPentahoSession();
    when( session.getName() ).thenReturn( caller );
    IAuthorizationPolicy policy = mock( IAuthorizationPolicy.class );
    doReturn( policy ).when( defaultSchedulerService ).getAuthorizationPolicy();
    when( policy.isAllowed( "org.pentaho.security.administerSecurity" ) ).thenReturn( admin );
    when( policy.isAllowed( SchedulerExecuteAction.NAME ) ).thenReturn( true );
    IScheduler scheduler = mock( IScheduler.class );
    doReturn( scheduler ).when( defaultSchedulerService ).getScheduler2();
    if ( owner != null ) {
      Job job = new Job();
      job.setJobId( jobId );
      job.setUserName( owner );
      doReturn( job ).when( scheduler ).getJob( jobId );
    }
    return scheduler;
  }

  @Test
  public void ownerPausesResumesAndRemovesOwnSchedule() throws Exception {
    IScheduler scheduler = ownerCheckSetUp( "suzy", false, "j1", "suzy" );
    defaultSchedulerService.pauseJob( "j1" );
    defaultSchedulerService.resumeJob( "j1" );
    defaultSchedulerService.removeJob( "j1" );
    verify( scheduler ).pauseJob( "j1" );
    verify( scheduler ).resumeJob( "j1" );
    verify( scheduler ).removeJob( "j1" );
  }

  @Test
  public void administratorPausesResumesAndRemovesAnySchedule() throws Exception {
    IScheduler scheduler = ownerCheckSetUp( "admin", true, "j1", "suzy" );
    defaultSchedulerService.pauseJob( "j1" );
    defaultSchedulerService.resumeJob( "j1" );
    defaultSchedulerService.removeJob( "j1" );
    verify( scheduler ).pauseJob( "j1" );
    verify( scheduler ).resumeJob( "j1" );
    verify( scheduler ).removeJob( "j1" );
  }

  @Test
  public void otherUserCannotTouchSomeoneElsesSchedule() throws Exception {
    // Execute schedules alone isn't enough, as for run now
    IScheduler scheduler = ownerCheckSetUp( "pat", false, "j1", "suzy" );
    SchedulerException paused = thrown( () -> defaultSchedulerService.pauseJob( "j1" ) );
    thrown( () -> defaultSchedulerService.resumeJob( "j1" ) );
    thrown( () -> defaultSchedulerService.removeJob( "j1" ) );
    thrown(
      () -> defaultSchedulerService.updateJobToUseSimpleTrigger( "j1", new HashMap<>(), new SimpleJobTrigger() ) );
    thrown(
      () -> defaultSchedulerService.updateJobSimpleTriggerWithJobName( "n", "j1", new HashMap<>(),
        new SimpleJobTrigger() ) );
    verify( scheduler, never() ).pauseJob( anyString() );
    verify( scheduler, never() ).resumeJob( anyString() );
    verify( scheduler, never() ).removeJob( anyString() );
    verify( scheduler, never() ).updateJob( anyString(), any(), any() );
    verify( scheduler, never() ).createJob( anyString(), anyString(), any(), any() );

    // the same answer as for a schedule that doesn't exist
    ownerCheckSetUp( "pat", false, "missing", null );
    SchedulerException missing =
      thrown( () -> defaultSchedulerService.pauseJob( "missing" ) );
    assertEquals( paused.getMessage().replace( "j1", "" ), missing.getMessage().replace( "missing", "" ) );
  }

  @Test
  public void ownerChangesOwnSchedule() throws Exception {
    IScheduler scheduler = ownerCheckSetUp( "suzy", false, "j1", "suzy" );
    SimpleJobTrigger trigger = new SimpleJobTrigger();
    defaultSchedulerService.updateJobToUseSimpleTrigger( "j1", new HashMap<>(), trigger );
    verify( scheduler ).updateJob( eq( "j1" ), any(), eq( trigger ) );
  }
}
