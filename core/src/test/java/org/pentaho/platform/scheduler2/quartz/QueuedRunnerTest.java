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

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.mockito.MockedStatic;
import org.mockito.Mockito;
import org.pentaho.platform.api.action.IActionInvokeStatus;
import org.pentaho.platform.api.action.IActionInvoker;
import org.pentaho.platform.engine.core.system.PentahoSystem;
import org.pentaho.platform.scheduler2.quartz.jobdata.JobDataFormat;
import org.pentaho.platform.util.ActionUtil;
import org.pentaho.platform.workitem.WorkItemLifecycleEventUtil;
import org.quartz.JobDataMap;
import org.quartz.JobExecutionContext;
import org.quartz.JobExecutionException;
import org.quartz.JobKey;
import org.quartz.JobListener;
import org.quartz.ListenerManager;
import org.quartz.Scheduler;

/** Running a run taken from the queue: as its owner, as Quartz would, with the job listeners around it. */
public class QueuedRunnerTest {

  private static final long DUE = 1_798_000_000_000L;
  private static final String OWNER = "ann";
  private static final JobKey JOB = new JobKey( OWNER + "\tdaily\t1", OWNER );

  private MockedStatic<ActionUtil> actionUtil;
  private MockedStatic<PentahoSystem> pentahoSystem;
  private MockedStatic<WorkItemLifecycleEventUtil> workItems;
  private final IActionInvoker invoker = mock( IActionInvoker.class );
  private final ActionAdapterQuartzJobTest.Counted action = mock( ActionAdapterQuartzJobTest.Counted.class,
    Mockito.CALLS_REAL_METHODS );
  private final List<String> heard = new ArrayList<>();
  private final List<JobExecutionContext> contexts = new ArrayList<>();
  private QueuedRunner runner;
  private RunQueue queue;

  @Before
  public void setUp() throws Exception {
    actionUtil = Mockito.mockStatic( ActionUtil.class );
    pentahoSystem = Mockito.mockStatic( PentahoSystem.class );
    workItems = Mockito.mockStatic( WorkItemLifecycleEventUtil.class );
    actionUtil.when( () -> ActionUtil.extractName( any() ) ).thenReturn( "daily" );
    actionUtil.when( () -> ActionUtil.createActionBean( null, "studio.report" ) ).thenReturn( action );
    pentahoSystem.when( () -> PentahoSystem.get( IActionInvoker.class ) ).thenReturn( invoker );
    org.pentaho.platform.api.engine.IPentahoObjectFactory factory =
      mock( org.pentaho.platform.api.engine.IPentahoObjectFactory.class );
    when( factory.get( eq( org.pentaho.platform.api.scheduler2.IScheduler.class ), eq( "IScheduler2" ), any() ) )
      .thenReturn( mock( org.pentaho.platform.api.scheduler2.IScheduler.class ) );
    pentahoSystem.when( PentahoSystem::getObjectFactory ).thenReturn( factory );
    JobListener listener = new JobListener() {
      @Override
      public String getName() {
        return "test";
      }

      @Override
      public void jobToBeExecuted( JobExecutionContext context ) {
        heard.add( "start" );
        contexts.add( context );
      }

      @Override
      public void jobExecutionVetoed( JobExecutionContext context ) {
      }

      @Override
      public void jobWasExecuted( JobExecutionContext context, JobExecutionException error ) {
        heard.add( error == null ? "worked" : "failed" );
      }
    };
    Scheduler scheduler = mock( Scheduler.class );
    ListenerManager listeners = mock( ListenerManager.class );
    when( scheduler.getListenerManager() ).thenReturn( listeners );
    when( listeners.getJobListeners() ).thenReturn( List.of( listener ) );
    runner = new QueuedRunner( () -> scheduler );
    // the queue is on: a run from it must run here, not go in again
    queue = mock( RunQueue.class );
    RunQueue.setActive( queue );
  }

  @After
  public void tearDown() {
    RunQueue.setActive( null );
    workItems.close();
    pentahoSystem.close();
    actionUtil.close();
  }

  private static byte[] data( String user ) throws Exception {
    JobDataMap data = new JobDataMap();
    data.put( QuartzScheduler.RESERVEDMAPKEY_ACTIONUSER, user );
    data.put( QuartzScheduler.RESERVEDMAPKEY_ACTIONID, "studio.report" );
    data.put( "output", "/home/ann/out" );
    return JobDataFormat.write( data );
  }

  private static RunQueue.Claimed claimed( String owner, String jobClass, byte[] data, String interruptedOn ) {
    return new RunQueue.Claimed( JOB, DUE, owner, jobClass, data, interruptedOn );
  }

  @Test
  public void aQueuedRunRunsHereAsItsOwnerWithItsDueTimeAndTheListenersAroundIt() throws Exception {
    IActionInvokeStatus status = mock( IActionInvokeStatus.class );
    when( status.isExecutionSuccessful() ).thenReturn( true );
    when( invoker.invokeAction( eq( action ), eq( OWNER ), any() ) ).thenReturn( status );

    assertTrue( runner.run( claimed( OWNER, ActionAdapterQuartzJob.class.getName(), data( OWNER ), "server-1" ) ) );

    verify( invoker ).invokeAction( eq( action ), eq( OWNER ), argThat( (Map<String, Object> p) ->
      String.valueOf( DUE ).equals( p.get( ActionAdapterQuartzJob.DUE_TIME ) ) && "/home/ann/out".equals( p.get( "output" ) ) ) );
    verify( queue, never() ).enqueue( any(), any() );
    assertEquals( List.of( "start", "worked" ), heard );
    JobExecutionContext context = contexts.get( 0 );
    assertEquals( JOB, context.getJobDetail().getKey() );
    assertEquals( DUE, context.getScheduledFireTime().getTime() );
    assertFalse( context.isRecovering() );
    assertEquals( "server-1", context.get( RunQueue.INTERRUPTED_ON ) );
    assertNotNull( context.get( RunQueue.QUEUED_RUN ) );
  }

  @Test
  public void aQueuedRunWhoseOwnerIsGoneFailsAsItWouldHaveAndRunsAsNobodyElse() throws Exception {
    // what the platform does today for a schedule whose owner was deleted or lost the right: running as them fails
    when( invoker.invokeAction( any(), eq( OWNER ), any() ) ).thenThrow( new IllegalStateException( "no such user" ) );

    assertFalse( runner.run( claimed( OWNER, ActionAdapterQuartzJob.class.getName(), data( OWNER ), null ) ) );

    verify( invoker ).invokeAction( eq( action ), eq( OWNER ), any() );
    verify( invoker, never() ).invokeAction( any(), argThat( u -> !OWNER.equals( u ) ), any() );
    verify( queue, never() ).enqueue( any(), any() );
    assertEquals( "the listeners hear it failed, as for a run Quartz started", List.of( "start", "failed" ), heard );
  }

  @Test
  public void aQueuedRunWhoseActionReportsAFailureCountsAsFailed() throws Exception {
    IActionInvokeStatus status = mock( IActionInvokeStatus.class );
    when( status.isExecutionSuccessful() ).thenReturn( false );
    when( invoker.invokeAction( any(), eq( OWNER ), any() ) ).thenReturn( status );
    assertFalse( runner.run( claimed( OWNER, ActionAdapterQuartzJob.class.getName(), data( OWNER ), null ) ) );
    assertEquals( List.of( "start", "failed" ), heard );
  }

  @Test
  public void aRowWhoseOwnerDoesntMatchItsDataDoesntRunAtAll() throws Exception {
    assertFalse( runner.run( claimed( "bob", ActionAdapterQuartzJob.class.getName(), data( OWNER ), null ) ) );
    assertFalse( runner.run( claimed( OWNER, ActionAdapterQuartzJob.class.getName(), data( "admin" ), null ) ) );
    verify( invoker, never() ).invokeAction( any(), any(), any() );
    assertTrue( heard.isEmpty() );
  }

  @Test
  public void aRowNamingAnotherJobClassOrHoldingNoDataDoesntRun() throws Exception {
    assertFalse( runner.run( claimed( OWNER, "org.quartz.jobs.NativeJob", data( OWNER ), null ) ) );
    assertFalse( runner.run( claimed( OWNER, ActionAdapterQuartzJob.class.getName(), null, null ) ) );
    assertFalse( runner.run( claimed( OWNER, ActionAdapterQuartzJob.class.getName(), JobDataFormat.write( "text" ), null ) ) );
    verify( invoker, never() ).invokeAction( any(), any(), any() );
    assertTrue( heard.isEmpty() );
  }

  @Test
  public void aLimitedRunQuartzFiresGoesInTheQueueAndDoesntRunWhereItFired() throws Exception {
    JobExecutionContext fired = RunQueueTest.fired( JOB, DUE );
    when( queue.enqueue( fired, OWNER ) ).thenReturn( true );
    new ActionAdapterQuartzJob().invokeAction( null, "studio.report", OWNER, fired, new java.util.HashMap<>() );
    verify( queue ).enqueue( fired, OWNER );
    verify( invoker, never() ).invokeAction( any(), any(), any() );
    verify( fired ).put( PerPersonRuns.DEFERRED, Boolean.TRUE );
  }

  @Test
  public void whenTheQueueCantTakeARunItRunsWhereItFiredAsBefore() throws Exception {
    JobExecutionContext fired = RunQueueTest.fired( JOB, DUE );
    when( queue.enqueue( fired, OWNER ) ).thenReturn( false );
    when( invoker.invokeAction( eq( action ), eq( OWNER ), any() ) ).thenReturn( null );
    PerPersonRuns.clear();
    new ActionAdapterQuartzJob().invokeAction( null, "studio.report", OWNER, fired, new java.util.HashMap<>() );
    verify( invoker ).invokeAction( eq( action ), eq( OWNER ), any() );
    assertNull( fired.get( RunQueue.WENT_IN ) );
  }
}
