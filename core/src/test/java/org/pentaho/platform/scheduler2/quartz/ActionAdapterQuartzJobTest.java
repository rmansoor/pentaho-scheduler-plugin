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

package org.pentaho.platform.scheduler2.quartz;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.fail;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.util.Date;
import java.util.HashMap;
import java.util.Map;

import org.junit.Test;
import org.mockito.ArgumentCaptor;
import org.mockito.MockedStatic;
import org.mockito.Mockito;
import org.pentaho.platform.api.action.IAction;
import org.pentaho.platform.api.action.IActionInvokeStatus;
import org.pentaho.platform.api.action.IActionInvoker;
import org.pentaho.platform.api.engine.IPentahoObjectFactory;
import org.pentaho.platform.api.engine.ISecurityHelper;
import org.pentaho.platform.api.scheduler2.IBlockoutManager;
import org.pentaho.platform.api.scheduler2.IScheduler;
import org.pentaho.platform.api.scheduler2.SimpleJobTrigger;
import org.pentaho.platform.engine.core.system.PentahoSystem;
import org.pentaho.platform.engine.security.SecurityHelper;
import org.pentaho.platform.scheduler2.blockout.BlockoutAction;
import org.pentaho.platform.util.ActionUtil;
import org.pentaho.platform.workitem.WorkItemLifecycleEventUtil;
import org.quartz.JobBuilder;
import org.quartz.JobDetail;
import org.quartz.JobExecutionContext;
import org.quartz.JobExecutionException;

public class ActionAdapterQuartzJobTest {

  private static final String ACTION_ID = "testAction";
  private static final String ACTION_USER = "testUser";

  @Test( expected = JobExecutionException.class )
  public void invokeActionFailsWhenActionCannotBeCreated() throws Exception {
    IActionInvoker actionInvoker = mock( IActionInvoker.class );

    try ( StaticMocks staticMocks = new StaticMocks() ) {
      staticMocks.actionUtil.when( () -> ActionUtil.createActionBean( null, ACTION_ID ) ).thenReturn( null );

      testJob( actionInvoker ).invokeAction( null, ACTION_ID, ACTION_USER, context(), new HashMap<>() );
    }
  }

  @Test
  public void invokeActionReturnsWhenRemoteInvocationHasNoStatus() throws Exception {
    IAction action = mock( IAction.class );
    IActionInvoker actionInvoker = mock( IActionInvoker.class );
    when( actionInvoker.invokeAction( eq( action ), eq( ACTION_USER ), any() ) ).thenReturn( null );

    try ( StaticMocks staticMocks = new StaticMocks() ) {
      staticMocks.actionUtil.when( () -> ActionUtil.createActionBean( null, ACTION_ID ) ).thenReturn( action );

      testJob( actionInvoker ).invokeAction( null, ACTION_ID, ACTION_USER, context(), new HashMap<>() );
    }

    verify( actionInvoker ).invokeAction( eq( action ), eq( ACTION_USER ), any() );
  }

  @Test( expected = JobExecutionException.class )
  public void invokeActionFailsWhenInvocationReportsUnsuccessfulExecution() throws Exception {
    IAction action = mock( IAction.class );
    IActionInvoker actionInvoker = mock( IActionInvoker.class );
    IActionInvokeStatus status = mock( IActionInvokeStatus.class );
    when( status.isExecutionSuccessful() ).thenReturn( false );
    when( actionInvoker.invokeAction( eq( action ), eq( ACTION_USER ), any() ) ).thenReturn( status );

    try ( StaticMocks staticMocks = new StaticMocks() ) {
      staticMocks.actionUtil.when( () -> ActionUtil.createActionBean( null, ACTION_ID ) ).thenReturn( action );

      testJob( actionInvoker ).invokeAction( null, ACTION_ID, ACTION_USER, context(), new HashMap<>() );
    }
  }

  /** A Studio action counted per person (CWBA-482). */
  public abstract static class Counted implements IAction {
    public boolean isLimitedPerPerson() {
      return true;
    }
  }

  @Test
  public void aRunOverThePersonsLimitIsNotInvoked() throws Exception {
    IAction action = mock( Counted.class, Mockito.CALLS_REAL_METHODS );
    IActionInvoker actionInvoker = mock( IActionInvoker.class );
    JobExecutionContext context = context();
    PerPersonRuns.Requeue before = PerPersonRuns.requeue;
    java.util.List<String> putBack = new java.util.ArrayList<>();
    PerPersonRuns.requeue = ( user, name, id, type, params, start, sp ) -> putBack.add( user + "/" + name );
    PerPersonRuns.clear();
    PerPersonRuns.Slot one = PerPersonRuns.enter( action, ACTION_USER, new HashMap<>(), context );
    PerPersonRuns.Slot two = PerPersonRuns.enter( action, ACTION_USER, new HashMap<>(), context );
    try ( StaticMocks staticMocks = new StaticMocks() ) {
      staticMocks.actionUtil.when( () -> ActionUtil.createActionBean( null, ACTION_ID ) ).thenReturn( action );
      testJob( actionInvoker ).invokeAction( null, ACTION_ID, ACTION_USER, context, new HashMap<>() );
      verify( actionInvoker, Mockito.never() ).invokeAction( any(), any(), any() );
      org.junit.Assert.assertEquals( java.util.List.of( ACTION_USER + "/testJob" ), putBack );

      two.close();
      when( actionInvoker.invokeAction( eq( action ), eq( ACTION_USER ), any() ) ).thenReturn( null );
      testJob( actionInvoker ).invokeAction( null, ACTION_ID, ACTION_USER, context, new HashMap<>() );
      verify( actionInvoker ).invokeAction( eq( action ), eq( ACTION_USER ), any() );
      org.junit.Assert.assertEquals( "the run's slot is given back", 1, PerPersonRuns.running( ACTION_USER ) );
    } finally {
      one.close();
      PerPersonRuns.requeue = before;
      PerPersonRuns.clear();
    }
  }

  /** An action that says why it failed (CWBA-504). */
  public abstract static class Explains implements IAction {
    public String getFailureReason() {
      return "This data can't be opened.";
    }
  }

  @Test
  public void aFailedRunLeavesTheActionsReasonForTheListeners() throws Exception {
    IAction action = mock( Explains.class, Mockito.CALLS_REAL_METHODS );
    IActionInvoker actionInvoker = mock( IActionInvoker.class );
    IActionInvokeStatus status = mock( IActionInvokeStatus.class );
    when( status.isExecutionSuccessful() ).thenReturn( false );
    when( actionInvoker.invokeAction( eq( action ), eq( ACTION_USER ), any() ) ).thenReturn( status );
    JobExecutionContext context = context();

    try ( StaticMocks staticMocks = new StaticMocks() ) {
      staticMocks.actionUtil.when( () -> ActionUtil.createActionBean( null, ACTION_ID ) ).thenReturn( action );
      testJob( actionInvoker ).invokeAction( null, ACTION_ID, ACTION_USER, context, new HashMap<>() );
      org.junit.Assert.fail( "the run failed" );
    } catch ( JobExecutionException expected ) {
      verify( context ).put( LastRunFailures.REASON, "This data can't be opened." );
    }
  }

  @Test
  public void invokeActionPassesScheduledFireTimeToBlockoutActions() throws Exception {
    Date scheduledFireTime = new Date();
    BlockoutAction action = mock( BlockoutAction.class );
    IActionInvoker actionInvoker = mock( IActionInvoker.class );
    when( actionInvoker.invokeAction( eq( action ), eq( ACTION_USER ), any() ) ).thenReturn( null );
    Map<String, Object> params = new HashMap<>();

    try ( StaticMocks staticMocks = new StaticMocks() ) {
      staticMocks.actionUtil.when( () -> ActionUtil.createActionBean( null, ACTION_ID ) ).thenReturn( action );

      testJob( actionInvoker ).invokeAction( null, ACTION_ID, ACTION_USER, context( scheduledFireTime ), params );
    }

    ArgumentCaptor<Map<String, Object>> paramsCaptor = paramsCaptor();
    verify( actionInvoker ).invokeAction( eq( action ), eq( ACTION_USER ), paramsCaptor.capture() );
    assertSame( scheduledFireTime, params.get( IBlockoutManager.SCHEDULED_FIRE_TIME ) );
    assertSame( scheduledFireTime, paramsCaptor.getValue().get( IBlockoutManager.SCHEDULED_FIRE_TIME ) );
  }

  @Test
  public void invokeActionRecreatesRunOnceJobWhenInvocationReportsThrowable() throws Exception {
    IAction action = mock( IAction.class );
    IActionInvoker actionInvoker = mock( IActionInvoker.class );
    statusWithThrowable( action, actionInvoker );
    IScheduler scheduler = mock( IScheduler.class );
    IPentahoObjectFactory objectFactory = mock( IPentahoObjectFactory.class );
    ISecurityHelper securityHelper = mock( ISecurityHelper.class );
    when( objectFactory.get( IScheduler.class, "IScheduler2", null ) ).thenReturn( scheduler );
    when( securityHelper.runAsUser( eq( ACTION_USER ), any() ) ).thenAnswer( invocation ->
      ( (java.util.concurrent.Callable<?>) invocation.getArgument( 1 ) ).call() );
    SecurityHelper.setMockInstance( securityHelper );

    JobExecutionContext failed = context();
    try ( StaticMocks staticMocks = new StaticMocks() ) {
      staticMocks.actionUtil.when( () -> ActionUtil.createActionBean( null, ACTION_ID ) ).thenReturn( action );
      staticMocks.pentahoSystem.when( PentahoSystem::getObjectFactory ).thenReturn( objectFactory );

      try {
        testJob( actionInvoker ).invokeAction( null, ACTION_ID, ACTION_USER, failed, new HashMap<>() );
        fail( "Expected invocation failure to be reported to Quartz" );
      } catch ( JobExecutionException expected ) {
        // The initial invocation still fails after the one-time retry is scheduled.
      }
    } finally {
      SecurityHelper.setMockInstance( null );
    }

    ArgumentCaptor<Map<String, Object>> paramsCaptor = paramsCaptor();
    ArgumentCaptor<SimpleJobTrigger> triggerCaptor = ArgumentCaptor.forClass( SimpleJobTrigger.class );
    verify( scheduler ).createJob( eq( "testJob" ), eq( action.getClass() ), paramsCaptor.capture(),
      triggerCaptor.capture(), any() );
    assertEquals( Boolean.TRUE, paramsCaptor.getValue().get( QuartzScheduler.RESERVEDMAPKEY_RESTART_FLAG ) );
    // CWBA-1013: the retry belongs to the schedule that failed
    assertEquals( failed.getJobDetail().getKey().getName(), paramsCaptor.getValue().get( PerPersonRuns.RETRY_OF ) );
    assertEquals( "false", paramsCaptor.getValue().get( LastRunFailures.RETRY_ONCE ) );
    assertEquals( "RUN_ONCE", triggerCaptor.getValue().getUiPassParam() );
    assertEquals( 0, triggerCaptor.getValue().getRepeatCount() );
    assertEquals( 1, triggerCaptor.getValue().getRepeatInterval() );
    assertNull( triggerCaptor.getValue().getEndTime() );
  }

  @Test
  public void invokeActionDoesNotRecreateJobWhenRestartFlagIsAlreadyPresent() throws Exception {
    IAction action = mock( IAction.class );
    IActionInvoker actionInvoker = mock( IActionInvoker.class );
    statusWithThrowable( action, actionInvoker );
    IScheduler scheduler = mock( IScheduler.class );
    IPentahoObjectFactory objectFactory = mock( IPentahoObjectFactory.class );
    when( objectFactory.get( IScheduler.class, "IScheduler2", null ) ).thenReturn( scheduler );
    Map<String, Object> params = new HashMap<>();
    params.put( QuartzScheduler.RESERVEDMAPKEY_RESTART_FLAG, Boolean.TRUE );

    try ( StaticMocks staticMocks = new StaticMocks() ) {
      staticMocks.actionUtil.when( () -> ActionUtil.createActionBean( null, ACTION_ID ) ).thenReturn( action );
      staticMocks.pentahoSystem.when( PentahoSystem::getObjectFactory ).thenReturn( objectFactory );

      try {
        testJob( actionInvoker ).invokeAction( null, ACTION_ID, ACTION_USER, context(), params );
        fail( "Expected invocation failure to be reported to Quartz" );
      } catch ( JobExecutionException expected ) {
        // Retry jobs must not schedule another retry.
      }
    }

    verify( scheduler, never() ).createJob( any(), Mockito.<Class<? extends IAction>>any(), any(), any(), any() );
  }

  private ActionAdapterQuartzJob testJob( final IActionInvoker actionInvoker ) {
    return new ActionAdapterQuartzJob() {
      @Override
      public IActionInvoker getActionInvoker() {
        return actionInvoker;
      }
    };
  }

  private JobExecutionContext context() throws Exception {
    return context( new Date() );
  }

  private JobExecutionContext context( Date scheduledFireTime ) throws Exception {
    JobExecutionContext context = mock( JobExecutionContext.class );
    JobDetail jobDetail = JobBuilder.newJob( ActionAdapterQuartzJob.class ).withIdentity(
      new QuartzJobKey( "testJob", ACTION_USER ).toString() ).build();
    when( context.getJobDetail() ).thenReturn( jobDetail );
    when( context.getScheduledFireTime() ).thenReturn( scheduledFireTime );
    return context;
  }

  private IActionInvokeStatus statusWithThrowable( IAction action, IActionInvoker actionInvoker ) throws Exception {
    IActionInvokeStatus status = mock( IActionInvokeStatus.class );
    when( status.isExecutionSuccessful() ).thenReturn( true );
    when( status.getThrowable() ).thenReturn( new IllegalStateException( "action failed" ) );
    when( actionInvoker.invokeAction( eq( action ), eq( ACTION_USER ), any() ) ).thenReturn( status );
    return status;
  }

  @SuppressWarnings( "unchecked" )
  private ArgumentCaptor<Map<String, Object>> paramsCaptor() {
    return ArgumentCaptor.forClass( Map.class );
  }

  private static class StaticMocks implements AutoCloseable {
    private final MockedStatic<ActionUtil> actionUtil = Mockito.mockStatic( ActionUtil.class );
    private final MockedStatic<PentahoSystem> pentahoSystem = Mockito.mockStatic( PentahoSystem.class );
    private final MockedStatic<WorkItemLifecycleEventUtil> workItemEvents =
      Mockito.mockStatic( WorkItemLifecycleEventUtil.class );

    private StaticMocks() {
      actionUtil.when( () -> ActionUtil.extractName( any() ) ).thenReturn( "testWorkItem" );
      pentahoSystem.when( () -> PentahoSystem.get( IActionInvoker.class ) ).thenReturn( null );
    }

    @Override
    public void close() {
      workItemEvents.close();
      pentahoSystem.close();
      actionUtil.close();
    }
  }

  @Test
  public void theActionGetsTheDueTimeAndARunAgainGetsTheOriginalOne() {
    // CWBA-607: a pipeline run is named by schedule and due time
    Map<String, Object> params = new HashMap<>();
    params.put( "lineage-id", "L1" );
    params.put( ActionAdapterQuartzJob.DUE_TIME, "stale" );
    JobExecutionContext context = mock( JobExecutionContext.class );
    when( context.getScheduledFireTime() ).thenReturn( new Date( 1_797_937_200_000L ) );
    Map<String, Object> handed = ActionAdapterQuartzJob.invokeParams( params, context );
    assertEquals( "1797937200000", handed.get( ActionAdapterQuartzJob.DUE_TIME ) );
    assertEquals( "L1", handed.get( "lineage-id" ) );
    assertEquals( "the schedule's own parameters are not changed", "stale", params.get( ActionAdapterQuartzJob.DUE_TIME ) );

    JobExecutionContext again = mock( JobExecutionContext.class );
    when( again.isRecovering() ).thenReturn( true );
    when( again.getScheduledFireTime() ).thenReturn( new Date( 1_797_937_260_000L ) );
    org.quartz.JobDataMap merged = new org.quartz.JobDataMap();
    merged.put( org.quartz.Scheduler.FAILED_JOB_ORIGINAL_TRIGGER_SCHEDULED_FIRETIME_IN_MILLISECONDS, "1797937200000" );
    when( again.getMergedJobDataMap() ).thenReturn( merged );
    assertEquals( "1797937200000", ActionAdapterQuartzJob.invokeParams( params, again ).get( ActionAdapterQuartzJob.DUE_TIME ) );

    assertNull( ActionAdapterQuartzJob.invokeParams( params, mock( JobExecutionContext.class ) ).get( ActionAdapterQuartzJob.DUE_TIME ) );
  }
}
