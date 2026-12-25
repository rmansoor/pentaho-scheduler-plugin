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
import org.junit.Test;
import org.pentaho.platform.scheduler2.blockout.BlockoutAction;
import org.quartz.JobBuilder;
import org.quartz.JobDetail;
import org.quartz.JobKey;

import java.util.ArrayList;
import java.util.Date;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

/** CWBA-698: the failure mail for a run cut off by a stopped server that didn't run again. */
public class InterruptedRunMailTest {

  private final JobKey key = new JobKey( "suzy\tSales report\t1", "suzy" );
  private final RunJournal.Run run = new RunJournal.Run( key, new Date( 1_766_400_000_000L ),
    new Date( 1_766_400_000_100L ), null, RunJournal.INTERRUPTED, "server-a", null );
  private final List<Map<String, Object>> sentParams = new ArrayList<>();
  private final List<Throwable> sentCauses = new ArrayList<>();
  private final ScheduledExecutorService executor = Executors.newSingleThreadScheduledExecutor();

  @After
  public void tearDown() {
    executor.shutdownNow();
  }

  private JobDetail job( String actionClass ) {
    JobDetail detail = JobBuilder.newJob( BlockingQuartzJob.class ).withIdentity( key ).build();
    detail.getJobDataMap().put( QuartzScheduler.RESERVEDMAPKEY_ACTIONCLASS, actionClass );
    detail.getJobDataMap().put( "_SCH_EMAIL_TO", "ops@example.com" );
    return detail;
  }

  private InterruptedRunMail mail( JobDetail detail, boolean stillInterrupted ) {
    return new InterruptedRunMail( k -> key.equals( k ) ? detail : null, r -> stillInterrupted, ( params, cause ) -> {
      sentParams.add( new HashMap<>( params ) );
      sentCauses.add( cause );
    }, executor, 0 );
  }

  @Test
  public void sendsTheSchedulesFailureMailNamingTheStoppedServer() {
    mail( job( "org.example.ReportAction" ), true ).sendIfStillInterrupted( run );
    assertEquals( 1, sentParams.size() );
    assertEquals( "ops@example.com", sentParams.get( 0 ).get( "_SCH_EMAIL_TO" ) );
    assertEquals( "Sales report", sentParams.get( 0 ).get( "jobName" ) );
    assertTrue( sentCauses.get( 0 ).getMessage(), sentCauses.get( 0 ).getMessage().contains( "server server-a stopped" ) );
  }

  @Test
  public void noMailWhenTheRunStartedAgainMeanwhile() {
    mail( job( "org.example.ReportAction" ), false ).sendIfStillInterrupted( run );
    assertEquals( 0, sentParams.size() );
  }

  @Test
  public void noMailForADeletedScheduleOrABlockout() {
    mail( null, true ).sendIfStillInterrupted( run );
    mail( job( BlockoutAction.class.getName() ), true ).sendIfStillInterrupted( run );
    assertEquals( 0, sentParams.size() );
  }

  @Test
  public void waitsTheGraceTimeOnItsOwnThread() throws Exception {
    InterruptedRunMail mail = new InterruptedRunMail( k -> job( "org.example.ReportAction" ), r -> true,
      ( params, cause ) -> sentParams.add( params ), executor, 200 );
    long start = System.nanoTime();
    mail.accept( run );
    assertEquals( 0, sentParams.size() );
    executor.schedule( () -> { }, 250, TimeUnit.MILLISECONDS ).get();
    assertEquals( 1, sentParams.size() );
    assertTrue( System.nanoTime() - start >= TimeUnit.MILLISECONDS.toNanos( 200 ) );
  }
}
