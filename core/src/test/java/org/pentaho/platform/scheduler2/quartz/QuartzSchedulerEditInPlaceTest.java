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
import org.pentaho.platform.api.scheduler2.Job;
import org.pentaho.platform.api.scheduler2.SimpleJobTrigger;
import org.quartz.JobKey;
import org.quartz.Scheduler;
import org.quartz.SchedulerFactory;
import org.quartz.Trigger;
import org.quartz.impl.StdSchedulerFactory;
import org.quartz.impl.matchers.GroupMatcher;

import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Date;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.Set;
import java.util.UUID;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotEquals;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/** CWBA-701: editing a schedule changes it in place, under the edit lock; never a copy, never a loss. */
public class QuartzSchedulerEditInPlaceTest {

  private static final Set<String> WRITES = Set.of( "deleteJob", "scheduleJob", "addJob", "rescheduleJob" );

  private Scheduler real;
  private QuartzScheduler quartzScheduler;
  private final List<String> writes = Collections.synchronizedList( new ArrayList<>() );

  @Before
  public void setUp() throws Exception {
    Properties p = new Properties();
    p.put( "org.quartz.scheduler.instanceName", "cwba701-" + UUID.randomUUID() );
    p.put( "org.quartz.threadPool.threadCount", "1" );
    p.put( "org.quartz.jobStore.class", "org.quartz.simpl.RAMJobStore" );
    real = new StdSchedulerFactory( p ).getScheduler(); // not started: nothing fires during the test
    Scheduler recording = (Scheduler) Proxy.newProxyInstance( getClass().getClassLoader(),
      new Class<?>[] { Scheduler.class }, ( proxy, method, args ) -> {
        if ( WRITES.contains( method.getName() ) ) {
          writes.add( method.getName() );
        }
        try {
          return method.invoke( real, args );
        } catch ( InvocationTargetException e ) {
          throw e.getCause();
        }
      } );
    SchedulerFactory factory = mock( SchedulerFactory.class );
    when( factory.getScheduler() ).thenReturn( recording );
    quartzScheduler = new QuartzScheduler();
    quartzScheduler.setQuartzSchedulerFactory( factory );
  }

  @After
  public void tearDown() throws Exception {
    real.shutdown();
  }

  private Job create( String name, long hoursFromNow, String param ) throws Exception {
    Map<String, Object> params = new HashMap<>();
    params.put( QuartzScheduler.RESERVEDMAPKEY_ACTIONUSER, "admin" );
    params.put( "p", param );
    SimpleJobTrigger trigger = new SimpleJobTrigger( new Date( System.currentTimeMillis() + hoursFromNow * 3_600_000 ),
      null, -1, 3_600 );
    trigger.setUiPassParam( "HOURS" );
    return quartzScheduler.createJob( name, "action-id", params, trigger );
  }

  private List<JobKey> jobs() throws Exception {
    return new ArrayList<>( real.getJobKeys( GroupMatcher.anyJobGroup() ) );
  }

  @Test
  public void anEditKeepingTheNameChangesTheScheduleInPlace() throws Exception {
    Job before = create( "report", 1, "old" );
    writes.clear();

    Job after = quartzScheduler.replacing( before.getJobId(), () -> create( "report", 5, "new" ) );

    assertEquals( "same schedule, same id", before.getJobId(), after.getJobId() );
    assertEquals( 1, jobs().size() );
    JobKey key = jobs().get( 0 );
    assertEquals( "new", real.getJobDetail( key ).getJobDataMap().get( "p" ) );
    List<? extends Trigger> triggers = real.getTriggersOfJob( key );
    assertEquals( 1, triggers.size() );
    assertTrue( "the new trigger", triggers.get( 0 ).getStartTime().getTime() > System.currentTimeMillis() + 4 * 3_600_000 );
    assertFalse( "nothing removed or created alongside: " + writes, writes.contains( "deleteJob" ) );
    assertFalse( "no second copy at any moment: " + writes, writes.contains( "scheduleJob" ) );
  }

  @Test
  public void aRenameReplacesTheScheduleUnderANewId() throws Exception {
    Job before = create( "report", 1, "old" );

    Job after = quartzScheduler.replacing( before.getJobId(), () -> create( "renamed", 1, "old" ) );

    assertNotEquals( before.getJobId(), after.getJobId() );
    assertEquals( 1, jobs().size() );
    assertEquals( after.getJobId(), jobs().get( 0 ).getName() );
  }

  @Test
  public void editingAScheduleThatIsGoneFailsAndCreatesNothing() throws Exception {
    Job before = create( "report", 1, "old" );
    quartzScheduler.removeJob( before.getJobId() );
    boolean[] created = { false };
    try {
      quartzScheduler.replacing( before.getJobId(), () -> {
        created[ 0 ] = true;
        return create( "report", 1, "new" );
      } );
      fail( "expected ScheduleGoneException" );
    } catch ( ScheduleGoneException expected ) {
      // 409 for the client
    }
    assertFalse( created[ 0 ] );
    assertTrue( jobs().isEmpty() );
  }

  /** The race of CWBA-611 test 7: two edits of one schedule at once (here two threads; across servers the lock row). */
  @Test
  public void twoEditsAtOnceLeaveOneSchedule() throws Exception {
    Job before = create( "report", 1, "old" );
    List<Throwable> errors = Collections.synchronizedList( new ArrayList<>() );
    List<Thread> editors = new ArrayList<>();
    for ( int i = 0; i < 4; i++ ) {
      String value = "edit" + i;
      Thread t = new Thread( () -> {
        for ( int n = 0; n < 25; n++ ) {
          try {
            quartzScheduler.replacing( before.getJobId(), () -> create( "report", 2, value ) );
          } catch ( Throwable e ) {
            errors.add( e );
          }
        }
      } );
      editors.add( t );
      t.start();
    }
    for ( Thread t : editors ) {
      t.join();
    }
    assertTrue( "edits failed: " + errors, errors.isEmpty() );
    assertEquals( 1, jobs().size() );
    assertEquals( before.getJobId(), jobs().get( 0 ).getName() );
    assertEquals( 1, real.getTriggersOfJob( jobs().get( 0 ) ).size() );
  }

  @Test
  public void aCronScheduleEditedIntoASimpleOneLeavesNoCalendar() throws Exception {
    Job before = create( "report", 1, "old" );
    real.addCalendar( before.getJobId(), new org.quartz.impl.calendar.BaseCalendar(), true, false );

    quartzScheduler.replacing( before.getJobId(), () -> create( "report", 1, "new" ) );

    assertNull( real.getCalendar( before.getJobId() ) );
  }
}
