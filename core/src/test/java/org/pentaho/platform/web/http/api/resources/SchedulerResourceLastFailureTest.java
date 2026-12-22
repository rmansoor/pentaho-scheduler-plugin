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

import org.h2.jdbcx.JdbcDataSource;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.mockito.Mockito;
import org.pentaho.platform.api.scheduler2.Job;
import org.pentaho.platform.scheduler2.quartz.LastRunFailures;
import org.pentaho.platform.scheduler2.quartz.LastRunFailuresAccess;
import org.pentaho.platform.scheduler2.quartz.QuartzScheduler;
import org.pentaho.platform.web.http.api.resources.services.ISchedulerServicePlugin;
import org.quartz.JobKey;

import java.sql.Connection;
import java.util.List;
import java.util.UUID;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.mock;

/** CWBA-504: who sees that a schedule's last run failed, and who sees why. */
public class SchedulerResourceLastFailureTest {

  private SchedulerResource resource;
  private QuartzScheduler scheduler;
  private LastRunFailures failures;
  private Connection keepAlive;
  private Job suzys;
  private Job bobs;

  @Before
  public void setUp() throws Exception {
    JdbcDataSource ds = new JdbcDataSource();
    ds.setURL( "jdbc:h2:mem:cwba504r-" + UUID.randomUUID() + ";DB_CLOSE_DELAY=-1" );
    keepAlive = ds.getConnection();
    // the clock is near the runs: one-time failures older than KEEP_DAYS are dropped
    failures = new LastRunFailures( ds::getConnection, "QRTZ6_", "S", () -> 50L );
    resource = Mockito.spy( new SchedulerResource() );
    resource.schedulerService = mock( ISchedulerServicePlugin.class );
    scheduler = mock( QuartzScheduler.class );
    doReturn( scheduler ).when( resource.schedulerService ).getScheduler();
    doReturn( failures ).when( scheduler ).getLastRunFailures();
    doReturn( false ).when( resource ).stillScheduled( any() );
    suzys = job( "suzy\tSales\t1", "suzy" );
    bobs = job( "bob\tStock\t2", "bob" );
    LastRunFailuresAccess.failed( failures, new JobKey( suzys.getJobId(), "suzy" ), 42L, "Suzy's reason.", false, "Sales", "/a" );
    LastRunFailuresAccess.failed( failures, new JobKey( bobs.getJobId(), "bob" ), 43L, "Bob's reason.", false, "Stock", "/b" );
    LastRunFailuresAccess.failed( failures, new JobKey( "suzy\tOnce\t3", "suzy" ), 44L, "Once.", true, "Once", "/c" );
    LastRunFailuresAccess.failed( failures, new JobKey( "bob\tOnce\t4", "bob" ), 45L, "Bob once.", true, "Once", "/d" );
  }

  @After
  public void tearDown() throws Exception {
    keepAlive.close();
  }

  private static Job job( String id, String owner ) {
    Job j = new Job();
    j.setJobId( id );
    j.setUserName( owner );
    return j;
  }

  private void caller( String name, boolean admin ) {
    doReturn( name ).when( resource ).callerName();
    doReturn( admin ).when( resource ).canAdministerSecurity();
  }

  @Test
  public void theOwnerSeesWhyAndOthersOnlyThatItFailed() {
    caller( "suzy", false );
    resource.withLastFailure( List.of( suzys, bobs ) );
    assertEquals( 42L, suzys.getLastFailure().getAt() );
    assertEquals( "Suzy's reason.", suzys.getLastFailure().getReason() );
    // someone allowed to see every schedule, but not an administrator
    assertEquals( 43L, bobs.getLastFailure().getAt() );
    assertNull( bobs.getLastFailure().getReason() );
  }

  @Test
  public void administratorsSeeWhy() {
    caller( "admin", true );
    resource.withLastFailure( List.of( suzys, bobs ) );
    assertEquals( "Suzy's reason.", suzys.getLastFailure().getReason() );
    assertEquals( "Bob's reason.", bobs.getLastFailure().getReason() );
  }

  @Test
  public void noStoreNoChange() {
    doReturn( null ).when( scheduler ).getLastRunFailures();
    List<Job> jobs = List.of( suzys );
    assertTrue( resource.withLastFailure( jobs ) == jobs );
    assertNull( suzys.getLastFailure() );
  }

  @Test
  public void failedOneTimeSchedulesAreTheCallersOwn() {
    caller( "suzy", false );
    String body = (String) resource.getFailedOnce().getEntity();
    assertTrue( body, body.contains( "\"jobId\":\"suzy\\tOnce\\t3\"" ) );
    assertTrue( body, body.contains( "\"reason\":\"Once.\"" ) );
    assertFalse( body, body.contains( "bob" ) );
    caller( "admin", true );
    body = (String) resource.getFailedOnce().getEntity();
    assertTrue( body, body.contains( "Bob once." ) && body.contains( "\"jobId\":\"suzy\\tOnce\\t3\"" ) );
  }

  @Test
  public void aOneTimeScheduleStillThereIsNotListed() {
    caller( "suzy", false );
    doReturn( true ).when( resource ).stillScheduled( new JobKey( "suzy\tOnce\t3", "suzy" ) );
    assertEquals( "{\"failures\":[]}", resource.getFailedOnce().getEntity() );
  }

  @Test
  public void onlyTheOwnerOrAnAdministratorDismisses() throws Exception {
    caller( "suzy", false );
    assertEquals( 404, resource.dismissFailedOnce( "bob\tOnce\t4" ).getStatus() );
    assertEquals( 404, resource.dismissFailedOnce( null ).getStatus() );
    assertEquals( 204, resource.dismissFailedOnce( "suzy\tOnce\t3" ).getStatus() );
    assertEquals( 404, resource.dismissFailedOnce( "suzy\tOnce\t3" ).getStatus() );
    caller( "admin", true );
    assertEquals( 204, resource.dismissFailedOnce( "bob\tOnce\t4" ).getStatus() );
    assertTrue( failures.once().isEmpty() );
  }

  @Test
  public void withoutAStoreThereIsNothing() {
    doReturn( null ).when( scheduler ).getLastRunFailures();
    caller( "suzy", false );
    assertEquals( "{\"failures\":[]}", resource.getFailedOnce().getEntity() );
    assertEquals( 404, resource.dismissFailedOnce( "suzy\tOnce\t3" ).getStatus() );
  }
}
