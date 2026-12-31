/* Copyright (c) 2026 CrossWalk Data. All rights reserved. */

package org.pentaho.platform.scheduler2.quartz;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import com.crosswalkdata.platform.api.audit.AuditEvent;
import com.crosswalkdata.platform.api.audit.IAuditTrail;
import org.pentaho.platform.api.engine.IEngines;
import org.pentaho.platform.api.engine.IPentahoObjectRegistration;
import org.pentaho.platform.api.engine.IPentahoRegistrableObjectFactory;
import org.pentaho.platform.engine.core.system.PentahoSystem;
import org.pentaho.platform.util.ActionUtil;
import org.quartz.CronScheduleBuilder;
import org.quartz.Job;
import org.quartz.JobBuilder;
import org.quartz.JobDataMap;
import org.quartz.JobDetail;
import org.quartz.JobExecutionContext;
import org.quartz.JobKey;
import org.quartz.Scheduler;
import org.quartz.SimpleScheduleBuilder;
import org.quartz.Trigger;
import org.quartz.TriggerBuilder;
import org.quartz.TriggerKey;
import org.quartz.impl.StdSchedulerFactory;

import java.util.Date;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Properties;
import java.util.Set;
import java.util.concurrent.atomic.AtomicLong;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/** CWBA-1032: schedules of a missing engine plugin are paused, never failing, and resume when it is back. */
public class EnginePauseTest {

  public static class NoOp implements Job {
    @Override
    public void execute( JobExecutionContext context ) {
      // never run: the scheduler isn't started
    }
  }

  private static final long HOUR = 3_600_000L;
  private static final long T0 = 1_800_000_000_000L; // a fixed "now"

  private Scheduler quartz;
  private static final String REPORTING = "reporting";
  private static final String PIPELINES = "pipelines";
  private static final List<String> ALL = List.of( REPORTING, PIPELINES, "analysis" );

  private final Set<String> installed = new HashSet<>( ALL );
  private IPentahoObjectRegistration engineInfo;
  private final AtomicLong now = new AtomicLong( T0 );
  private EnginePause engines;

  @Before
  public void setUp() throws Exception {
    Properties p = new Properties();
    p.put( "org.quartz.scheduler.instanceName", "engine-pause-test" );
    p.put( "org.quartz.threadPool.threadCount", "1" );
    p.put( "org.quartz.jobStore.class", "org.quartz.simpl.RAMJobStore" );
    quartz = new StdSchedulerFactory( p ).getScheduler(); // not started: nothing fires during the test
    engines = new EnginePause( installed::contains, now::get );
    engineInfo = PentahoSystem.registerObject( new TestEngines(), IPentahoRegistrableObjectFactory.Types.INTERFACES );
  }

  /** The platform's engine information, for the file types the tests use. */
  private static final class TestEngines implements IEngines {
    @Override
    public String forFile( String nameOrType ) {
      String type = nameOrType.substring( nameOrType.lastIndexOf( '.' ) + 1 ).toLowerCase( Locale.ROOT );
      switch ( type ) {
        case "prpt":
        case "prpti":
        case "xtable":
          return REPORTING;
        case "ktr":
        case "kjb":
          return PIPELINES;
        case "xview":
        case "xanalyzer":
          return "analysis";
        default:
          return null;
      }
    }

    @Override
    public boolean known( String id ) {
      return ALL.contains( id );
    }

    @Override
    public boolean installed( String id ) {
      return true;
    }
  }

  @After
  public void tearDown() throws Exception {
    engineInfo.remove();
    quartz.shutdown();
  }

  /** An hourly schedule of `file`, started a day before T0. */
  private JobKey schedule( String name, String file ) throws Exception {
    JobDetail job = JobBuilder.newJob( NoOp.class ).withIdentity( name, "suzy" )
      .usingJobData( ActionUtil.QUARTZ_STREAMPROVIDER_INPUT_FILE, file ).storeDurably().build();
    Trigger trigger = TriggerBuilder.newTrigger().withIdentity( name, "suzy" ).forJob( job )
      .startAt( new Date( T0 - 24 * HOUR ) )
      .withSchedule( SimpleScheduleBuilder.repeatHourlyForever() ).build();
    quartz.scheduleJob( job, trigger );
    return job.getKey();
  }

  private Trigger.TriggerState state( JobKey key ) throws Exception {
    return quartz.getTriggerState( TriggerKey.triggerKey( key.getName(), key.getGroup() ) );
  }

  private JobDataMap data( JobKey key ) throws Exception {
    return quartz.getJobDetail( key ).getJobDataMap();
  }

  @Test
  public void aMissingEnginesSchedulesArePausedAndMarked() throws Exception {
    JobKey report = schedule( "Sales", "/public/Sales.prpt" );
    JobKey pipeline = schedule( "Load", "/public/load.ktr" );
    JobKey other = schedule( "Notes", "/public/notes.xaction" );
    installed.remove( REPORTING );

    EnginePause.Outcome out = engines.reconcile( quartz );

    assertEquals( 1, out.paused );
    assertEquals( Trigger.TriggerState.PAUSED, state( report ) );
    assertEquals( "reporting", data( report ).getString( EnginePause.PAUSED_FOR ) );
    assertEquals( String.valueOf( T0 ), data( report ).getString( EnginePause.PAUSED_AT ) );
    assertEquals( Trigger.TriggerState.NORMAL, state( pipeline ) );
    assertEquals( Trigger.TriggerState.NORMAL, state( other ) );
    assertFalse( data( other ).containsKey( EnginePause.PAUSED_FOR ) );
    // checking again changes nothing
    assertEquals( 0, engines.reconcile( quartz ).paused );
  }

  @Test
  public void theyResumeWhenTheEngineIsBackWithTheMissedRunsCountedNotMadeUp() throws Exception {
    JobKey report = schedule( "Sales", "/public/Sales.prpt" );
    installed.remove( REPORTING );
    engines.reconcile( quartz );

    now.set( T0 + 5 * HOUR + 60_000 ); // five hourly due times later
    installed.add( REPORTING );
    EnginePause.Outcome out = engines.reconcile( quartz );

    assertEquals( 1, out.resumed );
    assertEquals( Trigger.TriggerState.NORMAL, state( report ) );
    JobDataMap data = data( report );
    assertNull( data.get( EnginePause.PAUSED_FOR ) );
    assertNull( data.get( EnginePause.PAUSED_AT ) );
    assertEquals( "5", data.getString( EnginePause.MISSED_RUNS ) );
    // the next real due time: the catch-up for the missed ones is skipped
    assertEquals( String.valueOf( T0 + 6 * HOUR ), data.getString( EnginePause.SKIP_BEFORE ) );
  }

  /** The reviewer's case: a schedule a person paused stays paused when the engine returns. */
  @Test
  public void aSchedulePausedByAPersonStaysPaused() throws Exception {
    JobKey report = schedule( "Sales", "/public/Sales.prpt" );
    quartz.pauseJob( report );
    installed.remove( REPORTING );
    assertEquals( 0, engines.reconcile( quartz ).paused );
    assertFalse( "no mark: the scheduler didn't pause it", data( report ).containsKey( EnginePause.PAUSED_FOR ) );

    installed.add( REPORTING );
    assertEquals( 0, engines.reconcile( quartz ).resumed );
    assertEquals( Trigger.TriggerState.PAUSED, state( report ) );
  }

  @Test
  public void aRunForAMissingEnginePausesItsScheduleInsteadOfFailing() throws Exception {
    JobKey report = schedule( "Sales", "/public/Sales.prpt" );
    installed.remove( REPORTING );
    JobExecutionContext context = context( report, T0 );

    assertTrue( "the run is vetoed, so it can't fail", engines.vetoJobExecution( null, context ) );
    assertEquals( Trigger.TriggerState.PAUSED, state( report ) );
    assertEquals( "reporting", data( report ).getString( EnginePause.PAUSED_FOR ) );
  }

  @Test
  public void theCatchUpRunAfterAResumeDoesntRunButLaterOnesDo() throws Exception {
    JobKey report = schedule( "Sales", "/public/Sales.prpt" );
    installed.remove( REPORTING );
    engines.reconcile( quartz );
    now.set( T0 + 3 * HOUR + 10 );
    installed.add( REPORTING );
    engines.reconcile( quartz );

    assertTrue( engines.vetoJobExecution( null, context( report, T0 + 3 * HOUR + 20 ) ) );
    assertFalse( engines.vetoJobExecution( null, context( report, T0 + 4 * HOUR ) ) );
  }

  @Test
  public void otherSchedulesRunAsBefore() throws Exception {
    JobKey other = schedule( "Notes", "/public/notes.xaction" );
    installed.clear();
    assertFalse( engines.vetoJobExecution( null, context( other, T0 ) ) );
  }

  @Test
  public void theFileIsFoundInAnOldStreamProviderToo() {
    JobDataMap data = new JobDataMap();
    data.put( ActionUtil.QUARTZ_STREAMPROVIDER, "input file = /public/a/Load orders.kjb:outputFile = /home/suzy/x.*" );
    assertEquals( PIPELINES, EnginePause.engineOf( data ) );
    assertNull( EnginePause.engineOf( new JobDataMap() ) );
  }

  /** CWBA-1034: a dataset refresh names the engine it needs; it has no file of that engine. */
  @Test
  public void aScheduleCanNameTheEngineItNeeds() throws Exception {
    JobDataMap data = new JobDataMap();
    data.put( EnginePause.NEEDS_ENGINE, "pipelines" );
    assertEquals( PIPELINES, EnginePause.engineOf( data ) );
    data.put( EnginePause.NEEDS_ENGINE, "olap" );
    assertNull( "an unknown name is ignored", EnginePause.engineOf( data ) );

    JobDetail job = JobBuilder.newJob( NoOp.class ).withIdentity( "Refresh Orders", "suzy" )
      .usingJobData( EnginePause.NEEDS_ENGINE, "pipelines" ).usingJobData( "datasetId", "orders" ).storeDurably().build();
    quartz.scheduleJob( job, TriggerBuilder.newTrigger().withIdentity( "Refresh Orders", "suzy" ).forJob( job )
      .startAt( new Date( T0 ) ).withSchedule( SimpleScheduleBuilder.repeatHourlyForever() ).build() );
    installed.remove( PIPELINES );
    assertEquals( 1, engines.reconcile( quartz ).paused );
    assertEquals( "pipelines", data( job.getKey() ).getString( EnginePause.PAUSED_FOR ) );
  }

  @Test
  public void missedRunsOfACronSchedule() throws Exception {
    Trigger daily = TriggerBuilder.newTrigger().withIdentity( "d" ).startAt( new Date( T0 - 10 * 24 * HOUR ) )
      .withSchedule( CronScheduleBuilder.cronSchedule( "0 0 6 * * ?" ) ).build();
    assertEquals( 3, EnginePause.missedBetween( daily, T0, T0 + 3 * 24 * HOUR ) );
    assertEquals( 0, EnginePause.missedBetween( daily, T0, T0 ) );
  }

  private JobExecutionContext context( JobKey key, long due ) throws Exception {
    JobExecutionContext context = mock( JobExecutionContext.class );
    when( context.getJobDetail() ).thenReturn( quartz.getJobDetail( key ) );
    when( context.getScheduler() ).thenReturn( quartz );
    when( context.getScheduledFireTime() ).thenReturn( new Date( due ) );
    return context;
  }

  // CWBA-1130: an owner who lacks a plugin permission needed to run the file

  private final java.util.Map<String, String> lacking = new java.util.HashMap<>(); // owner -> permission

  private EnginePause withPermissions() {
    return new EnginePause( installed::contains, now::get, ( owner, file ) ->
      file.endsWith( ".ktr" ) && lacking.containsKey( owner )
        ? java.util.Optional.of( new com.crosswalkdata.platform.api.permissions.IPluginAccess.Missing(
          lacking.get( owner ), "Run pipelines", "studio-pipelines" ) )
        : java.util.Optional.empty() );
  }

  private JobKey owned( String name, String owner, String file ) throws Exception {
    JobDetail job = JobBuilder.newJob( NoOp.class ).withIdentity( name, owner )
      .usingJobData( ActionUtil.QUARTZ_STREAMPROVIDER_INPUT_FILE, file )
      .usingJobData( ActionUtil.QUARTZ_ACTIONUSER, owner ).storeDurably().build();
    quartz.scheduleJob( job, TriggerBuilder.newTrigger().withIdentity( name, owner ).forJob( job )
      .startAt( new Date( T0 - 24 * HOUR ) ).withSchedule( SimpleScheduleBuilder.repeatHourlyForever() ).build() );
    return job.getKey();
  }

  @Test
  public void anOwnerWhoLacksThePermissionHasTheSchedulePausedWithTheReasonUntilTheyHoldIt() throws Exception {
    EnginePause pause = withPermissions();
    JobKey pats = owned( "Load", "pat", "/public/load.ktr" );
    JobKey suzys = owned( "Load2", "suzy", "/public/load.ktr" );
    JobKey report = owned( "Sales", "pat", "/public/Sales.prpt" );
    lacking.put( "pat", "pipelines.run" );

    assertEquals( 1, pause.reconcile( quartz ).paused );
    assertEquals( Trigger.TriggerState.PAUSED, state( pats ) );
    assertEquals( "pipelines.run", data( pats ).getString( EnginePause.PAUSED_FOR_PERMISSION ) );
    assertEquals( "Run pipelines", data( pats ).getString( EnginePause.PAUSED_FOR_PERMISSION_NAME ) );
    assertFalse( data( pats ).containsKey( EnginePause.PAUSED_FOR ) );
    assertEquals( "another owner's schedule runs on", Trigger.TriggerState.NORMAL, state( suzys ) );
    assertEquals( "a file nothing guards runs on", Trigger.TriggerState.NORMAL, state( report ) );
    assertEquals( "checking again changes nothing", 0, pause.reconcile( quartz ).paused );
    assertTrue( "never deleted", quartz.checkExists( pats ) );

    now.set( T0 + 2 * HOUR + 60_000 );
    lacking.remove( "pat" );
    assertEquals( 1, pause.reconcile( quartz ).resumed );
    assertEquals( Trigger.TriggerState.NORMAL, state( pats ) );
    assertFalse( data( pats ).containsKey( EnginePause.PAUSED_FOR_PERMISSION ) );
    assertFalse( data( pats ).containsKey( EnginePause.PAUSED_FOR_PERMISSION_NAME ) );
    assertEquals( "2", data( pats ).getString( EnginePause.MISSED_RUNS ) );
  }

  @Test
  public void aScheduleAPersonPausedIsLeftAlone() throws Exception {
    EnginePause pause = withPermissions();
    JobKey pats = owned( "Load", "pat", "/public/load.ktr" );
    quartz.pauseJob( pats );
    lacking.put( "pat", "pipelines.run" );
    assertEquals( 0, pause.reconcile( quartz ).paused );
    assertFalse( data( pats ).containsKey( EnginePause.PAUSED_FOR_PERMISSION ) );
  }

  @Test
  public void aRunOfAnOwnerWhoJustLostThePermissionPausesInstead() throws Exception {
    EnginePause pause = withPermissions();
    JobKey pats = owned( "Load", "pat", "/public/load.ktr" );
    assertFalse( pause.vetoJobExecution( null, context( pats, T0 ) ) );
    lacking.put( "pat", "pipelines.run" );
    assertTrue( pause.vetoJobExecution( null, context( pats, T0 ) ) );
    assertEquals( Trigger.TriggerState.PAUSED, state( pats ) );
    assertEquals( "pipelines.run", data( pats ).getString( EnginePause.PAUSED_FOR_PERMISSION ) );
  }

  @Test
  public void anEngineThatComesBackWhileThePermissionIsStillMissingKeepsThePauseForThePermission() throws Exception {
    EnginePause pause = withPermissions();
    JobKey pats = owned( "Load", "pat", "/public/load.ktr" );
    installed.remove( PIPELINES );
    pause.reconcile( quartz );
    assertEquals( "pipelines", data( pats ).getString( EnginePause.PAUSED_FOR ) );

    lacking.put( "pat", "pipelines.run" );
    installed.add( PIPELINES );
    assertEquals( 0, pause.reconcile( quartz ).resumed );
    assertEquals( Trigger.TriggerState.PAUSED, state( pats ) );
    assertFalse( data( pats ).containsKey( EnginePause.PAUSED_FOR ) );
    assertEquals( "pipelines.run", data( pats ).getString( EnginePause.PAUSED_FOR_PERMISSION ) );
  }

  @Test
  public void aCheckThatFailsPausesNothingButTheRunIsSkipped() throws Exception {
    EnginePause pause = new EnginePause( installed::contains, now::get, ( owner, file ) -> {
      throw new com.crosswalkdata.platform.api.permissions.IPluginAccess.CannotCheck( "no role service" );
    } );
    JobKey pats = owned( "Load", "pat", "/public/load.ktr" );
    java.util.List<AuditEvent> audited = new java.util.ArrayList<>();
    IAuditTrail trail = new IAuditTrail() {
      @Override
      public void record( AuditEvent.Builder event ) {
        audited.add( event.build() );
      }

      @Override
      public boolean isQuiet() {
        return false;
      }
    };
    IPentahoObjectRegistration registered =
      PentahoSystem.registerObject( trail, IPentahoRegistrableObjectFactory.Types.INTERFACES );
    try {
      // the sweep decides nothing on a guess
      assertEquals( 0, pause.reconcile( quartz ).paused );
      assertEquals( Trigger.TriggerState.NORMAL, state( pats ) );

      // the run is the only gate: it doesn't happen, and the schedule isn't paused
      assertTrue( pause.vetoJobExecution( null, context( pats, T0 ) ) );
      assertEquals( Trigger.TriggerState.NORMAL, state( pats ) );
      assertFalse( data( pats ).containsKey( EnginePause.PAUSED_FOR_PERMISSION ) );
      assertEquals( 1, audited.size() );
      assertEquals( EnginePause.AUDIT_SKIPPED, audited.get( 0 ).getType() );
      assertEquals( "Load", audited.get( 0 ).getTarget() );
      assertTrue( audited.get( 0 ).getDetail(), audited.get( 0 ).getDetail().contains( "permission could not be checked" ) );
    } finally {
      registered.remove();
    }
  }

  @Test
  public void anyFailureOfTheCheckSkipsTheRun() throws Exception {
    EnginePause pause = new EnginePause( installed::contains, now::get, ( owner, file ) -> {
      throw new IllegalStateException( "repository down" );
    } );
    JobKey pats = owned( "Load", "pat", "/public/load.ktr" );
    assertTrue( pause.vetoJobExecution( null, context( pats, T0 ) ) );
    assertEquals( Trigger.TriggerState.NORMAL, state( pats ) );
    JobKey unowned = schedule( "Other", "/public/load.ktr" );
    assertFalse( "a schedule with no owner has nothing to check", pause.vetoJobExecution( null, context( unowned, T0 ) ) );
  }

  @Test
  public void laterRunsCheckAgain() throws Exception {
    java.util.concurrent.atomic.AtomicBoolean down = new java.util.concurrent.atomic.AtomicBoolean( true );
    EnginePause pause = new EnginePause( installed::contains, now::get, ( owner, file ) -> {
      if ( down.get() ) {
        throw new com.crosswalkdata.platform.api.permissions.IPluginAccess.CannotCheck( "no role service" );
      }
      return java.util.Optional.empty();
    } );
    JobKey pats = owned( "Load", "pat", "/public/load.ktr" );
    assertTrue( pause.vetoJobExecution( null, context( pats, T0 ) ) );
    down.set( false );
    assertFalse( pause.vetoJobExecution( null, context( pats, T0 + HOUR ) ) );
  }

  /** CWBA-1285: with nothing providing IEngines, no engine is known: nothing is paused or refused. */
  @Test
  public void withoutEngineInformationNothingIsPausedOrRefused() throws Exception {
    engineInfo.remove();
    JobKey report = schedule( "Sales", "/public/sales.prpt" );
    JobKey load = schedule( "Load", "/public/load.ktr" );
    JobDataMap named = new JobDataMap();
    named.put( EnginePause.NEEDS_ENGINE, "pipelines" );
    installed.clear();

    assertNull( EnginePause.engineOf( data( report ) ) );
    assertNull( EnginePause.engineOf( named ) );
    EnginePause.Outcome out = engines.reconcile( quartz );
    assertEquals( 0, out.paused );
    assertEquals( Trigger.TriggerState.NORMAL, state( report ) );
    assertEquals( Trigger.TriggerState.NORMAL, state( load ) );
    assertFalse( data( report ).containsKey( EnginePause.PAUSED_FOR ) );
    assertFalse( "the run is not refused", engines.vetoJobExecution( null, context( report, T0 ) ) );
    assertEquals( Trigger.TriggerState.NORMAL, state( report ) );
  }

  /**
   * CWBA-1285 (review): a schedule paused for its engine stays paused while the server has no engine information: no
   * resume, no "plugin is installed" audit, and its runs don't go through.
   */
  @Test
  public void withoutEngineInformationAPausedScheduleStaysPausedAndDoesNotRun() throws Exception {
    JobKey report = schedule( "Sales", "/public/sales.prpt" );
    installed.remove( "reporting" );
    assertEquals( 1, engines.reconcile( quartz ).paused );
    assertEquals( Trigger.TriggerState.PAUSED, state( report ) );
    assertEquals( "reporting", data( report ).get( EnginePause.PAUSED_FOR ) );

    engineInfo.remove();
    installed.add( "reporting" );
    java.util.List<AuditEvent> audited = new java.util.ArrayList<>();
    IPentahoObjectRegistration registered = PentahoSystem.registerObject( new IAuditTrail() {
      @Override
      public void record( AuditEvent.Builder event ) {
        audited.add( event.build() );
      }

      @Override
      public boolean isQuiet() {
        return false;
      }
    }, IPentahoRegistrableObjectFactory.Types.INTERFACES );
    try {
      EnginePause.Outcome out = engines.reconcile( quartz );
      assertEquals( 0, out.resumed );
      assertEquals( Trigger.TriggerState.PAUSED, state( report ) );
      assertEquals( "reporting", data( report ).get( EnginePause.PAUSED_FOR ) );
      assertTrue( "no resume audit", audited.isEmpty() );
      assertTrue( "the run doesn't go through", engines.vetoJobExecution( null, context( report, T0 ) ) );
    } finally {
      registered.remove();
    }
  }
}
