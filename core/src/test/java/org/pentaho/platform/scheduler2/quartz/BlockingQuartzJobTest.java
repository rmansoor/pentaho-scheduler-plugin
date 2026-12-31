/*!
 *
 * This program is free software; you can redistribute it and/or modify it under the
 * terms of the GNU Lesser General Public License, version 2.1 as published by the Free Software
 * Foundation.
 *
 * You should have received a copy of the GNU Lesser General Public License along with this
 * program; if not, you can obtain a copy at http://www.gnu.org/licenses/old-licenses/lgpl-2.1.html
 * or from the Free Software Foundation, Inc.,
 * 51 Franklin Street, Fifth Floor, Boston, MA 02110-1301 USA.
 *
 * This program is distributed in the hope that it will be useful, but WITHOUT ANY WARRANTY;
 * without even the implied warranty of MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.
 * See the GNU Lesser General Public License for more details.
 *
 *
 * Copyright (c) 2002-2020 Hitachi Vantara. All rights reserved.
 *
 */

package org.pentaho.platform.scheduler2.quartz;

import org.quartz.JobBuilder;
import static org.junit.Assert.assertEquals;

import org.apache.commons.logging.Log;
import org.jmock.Expectations;
import org.jmock.Mockery;
import org.jmock.lib.legacy.ClassImposteriser;
import org.junit.After;
import org.junit.Assert;
import org.junit.Before;
import org.junit.Test;
import org.pentaho.platform.api.scheduler2.IBlockoutManager;
import org.pentaho.platform.engine.core.audit.MDCUtil;
import org.pentaho.platform.engine.core.system.PentahoSessionHolder;
import org.pentaho.platform.engine.core.system.StandaloneSession;
import org.quartz.Job;
import org.quartz.JobDetail;
import org.quartz.JobExecutionContext;
import org.quartz.JobExecutionException;
import org.quartz.SchedulerException;
import org.quartz.impl.JobDetailImpl;

/**
 * Unit tests for BlockingQuartzJob
 * 
 * @author kwalker
 */
public class BlockingQuartzJobTest {
  private Job underlyingJob;

  private JobExecutionContext context;

  private IBlockoutManager blockoutManager;

  private Mockery mockery;

  private Log logger;

  private SchedulerException schedulerException = new SchedulerException( "something bad happened" );

  @Before
  public void setUp() throws Exception {
    // another test class that ran a job earlier on this thread may have left its MDC context (the order of classes
    // differs between machines); testMDCContext expects to start with none
    org.slf4j.MDC.clear();
    mockery = new Mockery() {
      {
        setImposteriser( ClassImposteriser.INSTANCE );
      }
    };
    underlyingJob = mockery.mock( Job.class );
    context = mockery.mock( JobExecutionContext.class );
    blockoutManager = mockery.mock( IBlockoutManager.class );
    logger = mockery.mock( Log.class );
  }

  @After
  public void tearDown() throws Exception {
    mockery.assertIsSatisfied();
  }

  /**
   * Verify that MDC context contains the sessionName, sessionId and instanceId for scheduler jobs.
   * 
   * @throws JobExecutionException
   */
  @Test
  public void testMDCContext() throws JobExecutionException {
    PentahoSessionHolder.setSession( new StandaloneSession( "test user", "SESSION_ID_123" ) );

    JobDetail jobDetail = new JobDetailImpl( "myjob", BlockingQuartzJob.class );
    jobDetail.getJobDataMap().put( QuartzScheduler.RESERVEDMAPKEY_ACTIONUSER, "test user" );
    jobDetail.getJobDataMap().put( "lineage-id", "INSTANCE_ID_123" );

    // Verify we start with empty MDC context
    MDCUtil mdc = new MDCUtil();
    Assert.assertTrue( mdc.getContextMap().isEmpty() );

    BlockingQuartzJob blockingJob = createTestBlockingJob( false );
    mockery.checking( new Expectations() {
      {
        one( blockoutManager ).shouldFireNow();
        will( returnValue( false ) );
        one( logger ).warn( "Job 'myjob' attempted to run during a blockout period.  This job was not executed" );
        allowing( context ).getJobDetail();
        will( returnValue( jobDetail ) );
      }
    } );
    blockingJob.execute( context );

    // Verify MDC context is now populated
    mdc = new MDCUtil();
    assertEquals( "SESSION_ID_123", mdc.getContextMap().get( MDCUtil.SESSION_ID ) );
    assertEquals( "INSTANCE_ID_123", mdc.getContextMap().get( MDCUtil.INSTANCE_ID ) );
    assertEquals( "test user", mdc.getContextMap().get( MDCUtil.SESSION_NAME ) );
  }

  @Test
  public void testJobIsBlockedDuringABlockout() throws JobExecutionException {
    BlockingQuartzJob blockingJob = createTestBlockingJob( false );
    mockery.checking( new Expectations() {
      {
        one( blockoutManager ).shouldFireNow();
        will( returnValue( false ) );
        one( logger ).warn( "Job 'myjob' attempted to run during a blockout period.  This job was not executed" );
        allowing( context ).getJobDetail();
        will( returnValue( new JobDetailImpl( "myjob", BlockingQuartzJob.class ) ) );
      }
    } );
    blockingJob.execute( context );
  }

  @Test
  public void testJobIsRunWhenNoBlockout() throws JobExecutionException {
    BlockingQuartzJob blockingJob = createTestBlockingJob( false );
    try {
      mockery.checking( new Expectations() {
        {
          oneOf( context ).getJobDetail();
          will( returnValue( new JobDetailImpl( "somejob", BlockingQuartzJob.class ) ) );
          oneOf( context ).getJobDetail();
          will( returnValue( new JobDetailImpl( "somejob", BlockingQuartzJob.class ) ) );
          oneOf( context ).getJobDetail();
          will( returnValue( new JobDetailImpl( "somejob", BlockingQuartzJob.class ) ) );
          one( blockoutManager ).shouldFireNow();
          will( returnValue( true ) );
          one( underlyingJob ).execute( with( same( context ) ) );
        }
      } );
    } catch ( SchedulerException e ) {
      throw new RuntimeException( e );
    }
    blockingJob.execute( context );
  }

  @Test
  public void testJobIsRunWhenThereIsAnExceptionRetrievingTheBlockoutManager() throws JobExecutionException {
    BlockingQuartzJob blockingJob = createTestBlockingJob( true );
    mockery.checking( new Expectations() {
      {
        oneOf( context ).getJobDetail();
        will( returnValue( new JobDetailImpl( "somejob", BlockingQuartzJob.class ) ) );
        oneOf( context ).getJobDetail();
        will( returnValue( new JobDetailImpl( "somejob", BlockingQuartzJob.class ) ) );
        oneOf( context ).getJobDetail();
        will( returnValue( new JobDetailImpl( "somejob", BlockingQuartzJob.class ) ) );
        one( underlyingJob ).execute( with( same( context ) ) );
        one( context ).getJobDetail();
        will( returnValue( new JobDetailImpl( "somejob", BlockingQuartzJob.class ) ) );
        one( logger ).warn( "Got Exception retrieving the Blockout Manager for job 'somejob'."
            + " Executing the underlying job anyway", schedulerException );
      }
    } );
    blockingJob.execute( context );
  }

  /**
   * CWBA-503: the blockout check lists every schedule. When that list fails (for example because a one-time schedule
   * was deleted by Quartz while the list was made), the run that was only checking must not be lost: it is logged and
   * the job runs, as when the blockout manager cannot be found.
   */
  @Test
  public void testJobIsRunAndLoggedWhenTheBlockoutCheckFails() throws JobExecutionException {
    BlockingQuartzJob blockingJob = createTestBlockingJob( false );
    final RuntimeException listFailed = new NullPointerException( "jobDetail is null" );
    mockery.checking( new Expectations() {
      {
        allowing( context ).getJobDetail();
        will( returnValue( JobBuilder.newJob( BlockingQuartzJob.class ).withIdentity( "somejob" ).build() ) );
        one( blockoutManager ).shouldFireNow();
        will( throwException( listFailed ) );
        one( logger ).warn( "Could not check the blockout times for job 'somejob'. Executing the job anyway",
          listFailed );
        one( underlyingJob ).execute( with( same( context ) ) );
      }
    } );
    blockingJob.execute( context );
  }

  private BlockingQuartzJob createTestBlockingJob( final boolean throwSchedulerException ) {
    return new BlockingQuartzJob() {
      @Override
      Job createUnderlyingJob() {
        return underlyingJob;
      }

      @Override
      IBlockoutManager getBlockoutManager() throws SchedulerException {

        if ( throwSchedulerException ) {
          throw schedulerException;
        } else {
          return blockoutManager;
        }
      }

      @Override
      Log getLogger() {
        return logger;
      }

      @Override
      protected void makeAuditRecord( float time, String messageType, JobExecutionContext jobExecutionContext ) {

      }
    };
  }

}
