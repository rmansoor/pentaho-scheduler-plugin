/* Copyright (c) 2026 CrossWalk Data. All rights reserved. */
package org.pentaho.platform.scheduler2.quartz;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.util.Date;
import java.util.HashMap;
import java.util.Map;

import org.junit.Test;
import org.quartz.JobExecutionContext;

/** CWBA-607: the action gets the run's due time; moved here from the upstream test class, which 10.1 does not have. */
public class ActionAdapterQuartzJobDueTimeTest {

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
