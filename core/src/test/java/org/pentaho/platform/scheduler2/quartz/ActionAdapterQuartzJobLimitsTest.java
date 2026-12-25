/* Copyright (c) 2026 CrossWalk Data. All rights reserved. */

package org.pentaho.platform.scheduler2.quartz;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.mockito.MockedStatic;
import org.mockito.Mockito;
import org.pentaho.platform.api.action.IAction;
import org.pentaho.platform.api.action.IActionInvokeStatus;
import org.pentaho.platform.api.action.IActionInvoker;
import org.pentaho.platform.api.scheduler2.IScheduler;
import org.pentaho.platform.util.ActionUtil;
import org.quartz.JobDataMap;
import org.quartz.JobDetail;
import org.quartz.JobExecutionContext;
import org.quartz.JobExecutionException;
import org.quartz.JobKey;
import org.quartz.Trigger;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.fail;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyMap;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** CWBA-482 (per-person limit) and CWBA-504 (failure reason) in {@link ActionAdapterQuartzJob}. */
public class ActionAdapterQuartzJobLimitsTest {

  private static final String USER = "suzy";
  private static final String ACTION_ID = "testAction";

  /** A failing action that gives its reason in plain words. */
  public static class ReasoningAction implements IAction {
    @Override
    public void execute() {
    }

    public String getFailureReason() {
      return "The data source is not available";
    }
  }

  private MockedStatic<ActionUtil> actionUtil;
  private PerPersonRuns.Requeue originalRequeue;
  private IActionInvoker invoker;
  private ActionAdapterQuartzJob job;
  private JobExecutionContext context;

  @Before
  public void setUp() {
    originalRequeue = PerPersonRuns.requeue;
    PerPersonRuns.clear();
    actionUtil = Mockito.mockStatic( ActionUtil.class );
    invoker = mock( IActionInvoker.class );
    job = new ActionAdapterQuartzJob() {
      @Override
      public IActionInvoker getActionInvoker() {
        return invoker;
      }
    };

    JobDataMap data = new JobDataMap();
    data.put( QuartzScheduler.RESERVEDMAPKEY_ACTIONUSER, USER );
    data.put( QuartzScheduler.RESERVEDMAPKEY_ACTIONID, ACTION_ID );
    JobDetail detail = mock( JobDetail.class );
    when( detail.getKey() ).thenReturn( new JobKey( "testJob", USER ) );
    Trigger trigger = mock( Trigger.class );
    context = mock( JobExecutionContext.class );
    when( context.getMergedJobDataMap() ).thenReturn( data );
    when( context.getJobDetail() ).thenReturn( detail );
    when( context.getTrigger() ).thenReturn( trigger );
  }

  @After
  public void tearDown() {
    PerPersonRuns.requeue = originalRequeue;
    PerPersonRuns.clear();
    actionUtil.close();
  }

  private void actionIs( IAction action ) {
    actionUtil.when( () -> ActionUtil.createActionBean( null, ACTION_ID ) ).thenReturn( action );
  }

  @Test
  public void aPersonAtTheLimitHasTheRunPutBackAndAfterASlotClosesItRuns() throws Exception {
    IAction action = new CountedAction() {
      @Override
      public void execute() {
      }
    };
    actionIs( action );
    List<String> putBack = new ArrayList<>();
    PerPersonRuns.requeue = ( user, jobName, actionId, actionClass, params, start, sp ) ->
      putBack.add( user + "/" + jobName );
    Map<String, Object> none = new HashMap<>();
    PerPersonRuns.Slot first = PerPersonRuns.enter( action, USER, none, context );
    PerPersonRuns.Slot second = PerPersonRuns.enter( action, USER, none, context );
    assertEquals( 2, PerPersonRuns.running( USER ) );

    job.execute( context );

    verify( invoker, never() ).invokeAction( any( IAction.class ), anyString(), anyMap() );
    assertEquals( List.of( USER + "/testJob" ), putBack );

    first.close();
    job.execute( context );

    verify( invoker, times( 1 ) ).invokeAction( eq( action ), eq( USER ), anyMap() );
    assertEquals( List.of( USER + "/testJob" ), putBack );
    assertEquals( 1, PerPersonRuns.running( USER ) );
    second.close();
  }

  @Test
  public void aFailedRunPutsTheActionsReasonInTheContextAndThrows() throws Exception {
    actionIs( new ReasoningAction() );
    IActionInvokeStatus status = mock( IActionInvokeStatus.class );
    when( status.isExecutionSuccessful() ).thenReturn( false );
    when( invoker.invokeAction( any( IAction.class ), anyString(), anyMap() ) ).thenReturn( status );

    try {
      job.execute( context );
      fail( "the failed run must throw" );
    } catch ( JobExecutionException expected ) {
      // expected
    }

    verify( context ).put( LastRunFailures.REASON, "The data source is not available" );
  }
}
