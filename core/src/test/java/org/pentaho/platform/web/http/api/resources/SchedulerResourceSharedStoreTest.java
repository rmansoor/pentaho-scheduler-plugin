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

import org.junit.Before;
import org.junit.Test;
import org.mockito.Mockito;
import org.pentaho.platform.api.scheduler2.Job;
import org.pentaho.platform.scheduler2.quartz.QuartzScheduler;
import org.pentaho.platform.scheduler2.quartz.SharedStoreStatus;
import org.pentaho.platform.web.http.api.resources.services.ISchedulerServicePlugin;
import org.quartz.JobKey;

import jakarta.ws.rs.core.Response;
import java.util.List;
import java.util.Map;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;

/** CWBA-608: the console's endpoints for a shared schedule store. */
public class SchedulerResourceSharedStoreTest {

  private SchedulerResource resource;
  private QuartzScheduler scheduler;
  private SharedStoreStatus status;
  private Job job;

  @Before
  public void setUp() throws Exception {
    resource = Mockito.spy( new SchedulerResource() );
    resource.schedulerService = mock( ISchedulerServicePlugin.class );
    scheduler = mock( QuartzScheduler.class );
    doReturn( scheduler ).when( resource.schedulerService ).getScheduler();
    status = mock( SharedStoreStatus.class );
    job = new Job();
    job.setJobId( "suzy\tReport\t1" );
    job.setUserName( "suzy" );
  }

  @Test
  public void healthIsForAdministratorsOnly() {
    doReturn( false ).when( resource ).canAdministerSecurity();
    assertEquals( 403, resource.getClusterHealth().getStatus() );
  }

  @Test
  public void healthSaysWhenTheStoreIsNotShared() {
    doReturn( true ).when( resource ).canAdministerSecurity();
    Response r = resource.getClusterHealth();
    assertEquals( 200, r.getStatus() );
    assertEquals( "{\"clustered\":false}", r.getEntity() );
  }

  @Test
  public void healthOfASharedStore() {
    doReturn( true ).when( resource ).canAdministerSecurity();
    doReturn( status ).when( scheduler ).getSharedStoreStatus();
    doReturn( Map.of( "clustered", true ) ).when( status ).health();
    assertEquals( "{\"clustered\":true}", resource.getClusterHealth().getEntity() );
  }

  @Test
  public void eventsOfAScheduleTheCallerMayNotSeeAre404() throws Exception {
    doThrow( new RuntimeException( "Job not found or improper credentials for access" ) )
      .when( resource.schedulerService ).getJobInfo( any() );
    assertEquals( 404, resource.getJobEvents( "admin\tX\t1", 50 ).getStatus() );
    doReturn( null ).when( resource.schedulerService ).getJobInfo( any() );
    assertEquals( 404, resource.getJobEventsByQuery( "admin\tX\t1", 50 ).getStatus() );
  }

  @Test
  public void eventsAreEmptyWhenTheStoreIsNotShared() throws Exception {
    doReturn( job ).when( resource.schedulerService ).getJobInfo( job.getJobId() );
    Response r = resource.getJobEvents( job.getJobId(), 50 );
    assertEquals( 200, r.getStatus() );
    assertEquals( "{\"events\":[]}", r.getEntity() );
  }

  @Test
  public void eventsOfASharedStore() throws Exception {
    doReturn( job ).when( resource.schedulerService ).getJobInfo( job.getJobId() );
    doReturn( status ).when( scheduler ).getSharedStoreStatus();
    doReturn( Map.of( "events", List.of( Map.of( "kind", "MISSED" ) ) ) ).when( status )
      .events( eq( new JobKey( job.getJobId(), "suzy" ) ), eq( 20 ) );
    assertEquals( "{\"events\":[{\"kind\":\"MISSED\"}]}", resource.getJobEvents( job.getJobId(), 20 ).getEntity() );
  }

  @Test
  public void jobListsCarryTheLatestSkippedDueTime() throws Exception {
    Job other = new Job();
    other.setJobId( "suzy\tOther\t2" );
    other.setUserName( "suzy" );
    doReturn( status ).when( scheduler ).getSharedStoreStatus();
    doReturn( Map.of( new JobKey( job.getJobId(), "suzy" ), Map.of( "kind", "SKIPPED_OVERLAP", "at", 42L ) ) )
      .when( status ).lastSkipped();
    resource.withLastSkipped( List.of( job, other ) );
    assertEquals( "SKIPPED_OVERLAP", job.getLastSkipped().getKind() );
    assertEquals( 42L, job.getLastSkipped().getAt() );
    assertNull( other.getLastSkipped() );
  }

  @Test
  public void jobListsAreUnchangedWhenTheStoreIsNotShared() {
    List<Job> jobs = List.of( job );
    assertTrue( resource.withLastSkipped( jobs ) == jobs );
    assertNull( job.getLastSkipped() );
  }
}
