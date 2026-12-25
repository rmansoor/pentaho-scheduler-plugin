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

package org.pentaho.platform.plugin.services.repository;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.mockito.MockedStatic;
import org.mockito.Mockito;
import org.pentaho.platform.api.scheduler2.IJob;
import org.pentaho.platform.api.scheduler2.IJobFilter;
import org.pentaho.platform.api.scheduler2.IScheduler;
import org.pentaho.platform.engine.core.system.PentahoSystem;
import org.pentaho.platform.scheduler2.quartz.QuartzScheduler;
import org.quartz.Scheduler;
import org.quartz.SchedulerFactory;
import org.quartz.impl.StdSchedulerFactory;
import org.quartz.impl.matchers.GroupMatcher;

import java.util.List;
import java.util.Properties;
import java.util.UUID;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.spy;
import static org.mockito.Mockito.when;

/**
 * CWBA-605: servers that share one schedule store and start together each find no repository GC job, and each
 * created one: spike CWBA-600 made 3 GC jobs with 3 servers in 6 of 6 trials. The test lets a second server start
 * while the first one is between "found none" and "create", on one shared store.
 */
public class RepositoryGcJobOnceTest {

  private Scheduler store;
  private QuartzScheduler scheduler;
  private MockedStatic<PentahoSystem> system;

  @Before
  public void setUp() throws Exception {
    Properties p = new Properties();
    p.put( "org.quartz.scheduler.instanceName", "cwba605-" + UUID.randomUUID() );
    p.put( "org.quartz.threadPool.threadCount", "1" );
    p.put( "org.quartz.jobStore.class", "org.quartz.simpl.RAMJobStore" );
    store = new StdSchedulerFactory( p ).getScheduler(); // not started: nothing fires

    system = Mockito.mockStatic( PentahoSystem.class );
    QuartzScheduler real = new QuartzScheduler();
    SchedulerFactory factory = mock( SchedulerFactory.class );
    when( factory.getScheduler() ).thenReturn( store );
    real.setQuartzSchedulerFactory( factory );
    scheduler = spy( real );
    system.when( () -> PentahoSystem.get( eq( IScheduler.class ), eq( "IScheduler2" ), any() ) ).thenReturn( scheduler );
    system.when( () -> PentahoSystem.get( eq( IScheduler.class ), eq( "IScheduler2" ), isNull() ) ).thenReturn( scheduler );
    system.when( () -> PentahoSystem.get( eq( String.class ), anyString(), any() ) ).thenReturn( null );
    // helix-10.1: on 10.1 the listener creates the job as the start-up session's user (the platform's system session)
    org.pentaho.platform.engine.core.system.PentahoSessionHolder.setSession(
      new org.pentaho.platform.engine.core.system.StandaloneSession( "system" ) );
    org.springframework.security.core.context.SecurityContextHolder.getContext().setAuthentication(
      org.springframework.security.authentication.UsernamePasswordAuthenticationToken.authenticated( "system", null,
        java.util.List.of() ) );
  }

  @After
  public void tearDown() throws Exception {
    org.pentaho.platform.engine.core.system.PentahoSessionHolder.removeSession();
    org.springframework.security.core.context.SecurityContextHolder.clearContext();
    system.close();
    store.shutdown();
  }

  private RepositoryCleanerSystemListener server( String execute ) {
    RepositoryCleanerSystemListener listener = new RepositoryCleanerSystemListener();
    listener.setExecute( execute );
    return listener;
  }

  private int gcJobs() throws Exception {
    return (int) store.getJobKeys( GroupMatcher.anyJobGroup() ).stream()
      .filter( k -> k.getName().contains( "\t" + RepositoryGcJob.JOB_NAME + "\t" ) ).count();
  }

  private void secondServerStartsWhileFirstHasFoundNone( RepositoryCleanerSystemListener second ) throws Exception {
    boolean[] done = { false };
    doAnswer( inv -> {
      @SuppressWarnings( "unchecked" )
      List<IJob> found = (List<IJob>) inv.callRealMethod();
      if ( !done[0] ) {
        done[0] = true;
        // the first server has looked and found none; the second starts now and looks too
        assertTrue( second.startup( null ) );
      }
      return found;
    } ).when( scheduler ).getJobs( any( IJobFilter.class ) );
  }

  @Test
  public void twoServersStartingTogetherCreateOneWeeklyGcJob() throws Exception {
    secondServerStartsWhileFirstHasFoundNone( server( "weekly" ) );

    assertTrue( server( "weekly" ).startup( null ) );

    assertEquals( "one GC job for the whole schedule store", 1, gcJobs() );
  }

  @Test
  public void twoServersStartingTogetherCreateOneMonthlyGcJob() throws Exception {
    secondServerStartsWhileFirstHasFoundNone( server( "monthly" ) );

    assertTrue( server( "monthly" ).startup( null ) );

    assertEquals( 1, gcJobs() );
  }

  @Test
  public void aServerStartingLaterFindsTheJobAndAddsNone() throws Exception {
    assertTrue( server( "weekly" ).startup( null ) );
    assertTrue( server( "weekly" ).startup( null ) );
    assertTrue( server( "weekly" ).startup( null ) );

    assertEquals( 1, gcJobs() );
  }

  @Test
  public void createJobOnceRefusesASecondJobUnderTheSameNameAndOwner() throws Exception {
    java.util.Map<String, Object> params = new java.util.HashMap<>();
    params.put( "ActionAdapterQuartzJob-ActionUser", "admin" );
    assertTrue( scheduler.createJobOnce( "SomeSystemJob", RepositoryGcJob.class, params,
      scheduler.createComplexTrigger( null, null, 1, null, 0 ) ) != null );
    assertEquals( null, scheduler.createJobOnce( "SomeSystemJob", RepositoryGcJob.class, params,
      scheduler.createComplexTrigger( null, null, 1, null, 0 ) ) );
    assertEquals( 1, store.getJobKeys( GroupMatcher.anyJobGroup() ).size() );
  }
}
