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

import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.pentaho.platform.api.action.IAction;
import org.pentaho.platform.api.scheduler2.IScheduler;
import org.quartz.JobDetail;
import org.quartz.JobExecutionContext;
import org.quartz.JobKey;
import org.quartz.Trigger;

import java.util.ArrayList;
import java.util.Date;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

public class PerPersonRunsTest {

  /** A Studio action: asks to be counted. */
  public static class Limited implements IAction {
    public boolean isLimitedPerPerson() {
      return true;
    }

    @Override
    public void execute() {
    }
  }

  /** A classic action: not counted. */
  public static class Unlimited implements IAction {
    @Override
    public void execute() {
    }
  }

  private static final class PutBack {
    String user;
    String jobName;
    String actionId;
    Class<?> actionClass;
    Map<String, Object> params;
    Date start;
  }

  private final List<PutBack> putBack = new ArrayList<>();
  private final List<String> ranSinceAsked = new ArrayList<>();
  private boolean ranSince;

  @Before
  public void setUp() {
    PerPersonRuns.clear();
    PerPersonRuns.requeue = ( user, jobName, actionId, actionClass, params, start, sp ) -> {
      PutBack p = new PutBack();
      p.user = user;
      p.jobName = jobName;
      p.actionId = actionId;
      p.actionClass = actionClass;
      p.params = params;
      p.start = start;
      putBack.add( p );
    };
    PerPersonRuns.ranSince = ( jobId, since ) -> {
      ranSinceAsked.add( jobId );
      return ranSince;
    };
  }

  @After
  public void tearDown() {
    PerPersonRuns.clear();
  }

  private static JobExecutionContext context( String jobKey, boolean runsAgain ) {
    JobExecutionContext context = mock( JobExecutionContext.class );
    JobDetail detail = mock( JobDetail.class );
    when( detail.getKey() ).thenReturn( new JobKey( jobKey, "alice" ) );
    when( context.getJobDetail() ).thenReturn( detail );
    Trigger trigger = mock( Trigger.class );
    when( trigger.getNextFireTime() ).thenReturn( runsAgain ? new Date( System.currentTimeMillis() + 3_600_000 ) : null );
    when( context.getTrigger() ).thenReturn( trigger );
    return context;
  }

  private static Map<String, Object> params() {
    Map<String, Object> params = new HashMap<>();
    params.put( "outputFile", "/home/alice/out" );
    return params;
  }

  @Test
  public void twoRunsGoAheadAndTheThirdIsPutBack() {
    JobExecutionContext c = context( "alice\tSales\t1", true );
    PerPersonRuns.Slot one = PerPersonRuns.enter( new Limited(), "alice", params(), c );
    PerPersonRuns.Slot two = PerPersonRuns.enter( new Limited(), "alice", params(), c );
    assertTrue( one.runs() );
    assertTrue( two.runs() );
    assertEquals( 2, PerPersonRuns.running( "alice" ) );

    long before = System.currentTimeMillis();
    PerPersonRuns.Slot three = PerPersonRuns.enter( new Limited(), "alice", params(), c );
    assertFalse( three.runs() );
    assertEquals( "a run put back doesn't hold a slot", 2, PerPersonRuns.running( "alice" ) );
    verify( c ).put( PerPersonRuns.DEFERRED, Boolean.TRUE );

    assertEquals( 1, putBack.size() );
    PutBack p = putBack.get( 0 );
    assertEquals( "alice", p.user );
    assertEquals( "Sales", p.jobName );
    assertEquals( Limited.class, p.actionClass );
    assertEquals( "/home/alice/out", p.params.get( "outputFile" ) );
    assertEquals( "2", p.params.get( PerPersonRuns.WAITING ) );
    assertEquals( "1", p.params.get( PerPersonRuns.WAITS ) );
    assertEquals( "alice\tSales\t1", p.params.get( PerPersonRuns.RETRY_OF ) );
    assertTrue( p.start.getTime() >= before + 30_000 );
    assertTrue( p.start.getTime() <= System.currentTimeMillis() + 30_000 );

    one.close();
    one.close(); // twice frees one slot only
    assertEquals( 1, PerPersonRuns.running( "alice" ) );
    assertTrue( PerPersonRuns.enter( new Limited(), "alice", params(), c ).runs() );
  }

  @Test
  public void otherPeopleAreNotHeldUp() {
    JobExecutionContext c = context( "alice\tSales\t1", true );
    PerPersonRuns.enter( new Limited(), "alice", params(), c );
    PerPersonRuns.enter( new Limited(), "alice", params(), c );
    assertTrue( PerPersonRuns.enter( new Limited(), "bob", params(), c ).runs() );
    assertTrue( putBack.isEmpty() );
  }

  @Test
  public void administratorsCountLikeEveryoneElse() {
    JobExecutionContext c = context( "admin\tAll\t1", false );
    PerPersonRuns.enter( new Limited(), "admin", params(), c );
    PerPersonRuns.enter( new Limited(), "admin", params(), c );
    assertFalse( PerPersonRuns.enter( new Limited(), "admin", params(), c ).runs() );
  }

  @Test
  public void actionsThatDontAskAreNotCounted() {
    JobExecutionContext c = context( "alice\tKtr\t1", true );
    for ( int i = 0; i < 5; i++ ) {
      assertTrue( PerPersonRuns.enter( new Unlimited(), "alice", params(), c ).runs() );
    }
    assertEquals( 0, PerPersonRuns.running( "alice" ) );
    assertTrue( putBack.isEmpty() );
    verify( c, never() ).put( PerPersonRuns.DEFERRED, Boolean.TRUE );
  }

  @Test
  public void aOneTimeRunIsNotTiedToANextRun() {
    JobExecutionContext c = context( "alice\tOnce\t1", false );
    PerPersonRuns.enter( new Limited(), "alice", params(), c );
    PerPersonRuns.enter( new Limited(), "alice", params(), c );
    PerPersonRuns.enter( new Limited(), "alice", params(), c );
    assertNull( putBack.get( 0 ).params.get( PerPersonRuns.RETRY_OF ) );
  }

  @Test
  public void aPutBackRunWaitsLongerEachTime() {
    JobExecutionContext c = context( "alice\tSales\t2", false );
    PerPersonRuns.enter( new Limited(), "alice", params(), c );
    PerPersonRuns.enter( new Limited(), "alice", params(), c );
    Map<String, Object> again = params();
    again.put( PerPersonRuns.WAITS, "3" );
    long before = System.currentTimeMillis();
    PerPersonRuns.enter( new Limited(), "alice", again, c );
    assertEquals( "4", putBack.get( 0 ).params.get( PerPersonRuns.WAITS ) );
    assertTrue( putBack.get( 0 ).start.getTime() >= before + 240_000 );
  }

  @Test
  public void aPutBackRunIsDroppedWhenItsScheduleHasRunSince() {
    Map<String, Object> retry = params();
    retry.put( PerPersonRuns.RETRY_OF, "alice\tSales\t1" );
    retry.put( PerPersonRuns.RETRY_SINCE, "1000" );
    JobExecutionContext c = context( "alice\tSales\t9", false );

    ranSince = true;
    PerPersonRuns.Slot dropped = PerPersonRuns.enter( new Limited(), "alice", retry, c );
    assertFalse( dropped.runs() );
    assertEquals( List.of( "alice\tSales\t1" ), ranSinceAsked );
    assertTrue( putBack.isEmpty() );
    verify( c ).put( PerPersonRuns.DEFERRED, Boolean.TRUE );

    ranSince = false;
    assertTrue( PerPersonRuns.enter( new Limited(), "alice", retry, c ).runs() );
  }

  @Test
  public void theActionIdIsKeptForActionsMadeByTheirId() {
    JobExecutionContext c = context( "alice\tSales\t1", false );
    Map<String, Object> p = params();
    p.put( IScheduler.RESERVEDMAPKEY_ACTIONID, "studio.reportAction" );
    PerPersonRuns.enter( new Limited(), "alice", p, c );
    PerPersonRuns.enter( new Limited(), "alice", p, c );
    PerPersonRuns.enter( new Limited(), "alice", p, c );
    assertEquals( "studio.reportAction", putBack.get( 0 ).actionId );
  }

  @Test
  public void delaysDoubleUpToFiveMinutes() {
    assertEquals( 30_000L, PerPersonRuns.delayMs( 0 ) );
    assertEquals( 60_000L, PerPersonRuns.delayMs( 1 ) );
    assertEquals( 240_000L, PerPersonRuns.delayMs( 3 ) );
    assertEquals( 300_000L, PerPersonRuns.delayMs( 4 ) );
    assertEquals( 300_000L, PerPersonRuns.delayMs( 40 ) );
  }

  @Test
  public void theLimitIsTwoWithoutASetting() {
    assertEquals( 2, PerPersonRuns.limit() );
  }

  @Test
  public void noUserMeansNotCounted() {
    assertTrue( PerPersonRuns.enter( new Limited(), null, params(), context( "x", false ) ).runs() );
    assertTrue( PerPersonRuns.enter( new Limited(), "", params(), context( "x", false ) ).runs() );
  }
}
