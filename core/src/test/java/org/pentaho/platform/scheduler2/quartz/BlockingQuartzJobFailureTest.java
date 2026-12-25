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
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.util.Properties;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.pentaho.platform.api.scheduler2.IBlockoutManager;
import org.quartz.Job;
import org.quartz.JobBuilder;
import org.quartz.JobExecutionContext;
import org.quartz.JobExecutionException;
import org.quartz.JobListener;
import org.quartz.Scheduler;
import org.quartz.TriggerBuilder;
import org.quartz.impl.StdSchedulerFactory;

/**
 * CWBA-731: a run whose action failed reaches Quartz's job listeners (run journal, last-run failure) as failed, on a
 * real (in-memory) Quartz scheduler. It isn't run again.
 */
public class BlockingQuartzJobFailureTest {

  /** What the action does: nothing, or fail as ActionAdapterQuartzJob does. */
  static final AtomicReference<String> FAILS_WITH = new AtomicReference<>();
  static final AtomicInteger RUNS = new AtomicInteger();

  /** The schedule's job, with its action and blockout times replaced. */
  public static class Blocking extends BlockingQuartzJob {
    @Override
    Job createUnderlyingJob() {
      return context -> {
        RUNS.incrementAndGet();
        String reason = FAILS_WITH.get();
        if ( reason != null ) {
          context.put( LastRunFailures.REASON, reason );
          throw new ActionAdapterQuartzJob().new LoggingJobExecutionException( "the action failed" );
        }
      };
    }

    @Override
    IBlockoutManager getBlockoutManager() {
      IBlockoutManager none = mock( IBlockoutManager.class );
      when( none.shouldFireNow() ).thenReturn( true );
      return none;
    }
  }

  private Scheduler scheduler;
  private final AtomicReference<JobExecutionException> seen = new AtomicReference<>();
  private final AtomicReference<Object> seenReason = new AtomicReference<>();
  private CountDownLatch done;

  @Before
  public void setUp() throws Exception {
    RUNS.set( 0 );
    FAILS_WITH.set( null );
    Properties p = new Properties();
    p.setProperty( "org.quartz.scheduler.instanceName", "cwba731-" + System.nanoTime() );
    p.setProperty( "org.quartz.threadPool.threadCount", "1" );
    p.setProperty( "org.quartz.jobStore.class", "org.quartz.simpl.RAMJobStore" );
    scheduler = new StdSchedulerFactory( p ).getScheduler();
    done = new CountDownLatch( 1 );
    scheduler.getListenerManager().addJobListener( new JobListener() {
      @Override
      public String getName() {
        return "cwba731";
      }

      @Override
      public void jobToBeExecuted( JobExecutionContext context ) {
      }

      @Override
      public void jobExecutionVetoed( JobExecutionContext context ) {
      }

      @Override
      public void jobWasExecuted( JobExecutionContext context, JobExecutionException error ) {
        seen.set( error );
        seenReason.set( context.get( LastRunFailures.REASON ) );
        done.countDown();
      }
    } );
    scheduler.start();
  }

  @After
  public void tearDown() throws Exception {
    scheduler.shutdown( true );
  }

  private void runOnce() throws Exception {
    scheduler.scheduleJob( JobBuilder.newJob( Blocking.class ).withIdentity( "suzy\tNightly\t1", "suzy" ).build(),
      TriggerBuilder.newTrigger().startNow().build() );
    assertTrue( "the run ended", done.await( 10, TimeUnit.SECONDS ) );
  }

  @Test
  public void aFailedActionReachesTheListenersAsFailed() throws Exception {
    FAILS_WITH.set( "This data can't be opened." );
    runOnce();
    assertNotNull( "the listeners see the failure", seen.get() );
    assertFalse( "and Quartz isn't asked to run it again", seen.get().refireImmediately() );
    assertEquals( "This data can't be opened.", seenReason.get() );
    Thread.sleep( 300 );
    assertEquals( "it ran once", 1, RUNS.get() );
  }

  @Test
  public void aRunThatWorkedReachesThemAsWorked() throws Exception {
    runOnce();
    assertNull( seen.get() );
    assertNull( seenReason.get() );
    assertEquals( 1, RUNS.get() );
  }
}
