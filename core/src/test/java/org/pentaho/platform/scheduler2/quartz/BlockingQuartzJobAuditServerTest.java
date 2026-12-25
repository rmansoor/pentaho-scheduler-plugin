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

import org.junit.Test;
import org.mockito.ArgumentMatchers;
import org.mockito.MockedStatic;
import org.mockito.Mockito;
import org.pentaho.platform.engine.core.audit.AuditHelper;
import org.pentaho.platform.engine.core.audit.MessageTypes;
import org.quartz.JobBuilder;
import org.quartz.JobDetail;
import org.quartz.JobExecutionContext;
import org.quartz.Scheduler;
import org.quartz.SchedulerMetaData;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyFloat;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/** CWBA-698: with a shared schedule store, a run's audit lines name the server that ran it. */
public class BlockingQuartzJobAuditServerTest {

  private JobExecutionContext context( boolean clustered ) throws Exception {
    Scheduler scheduler = mock( Scheduler.class );
    SchedulerMetaData meta = mock( SchedulerMetaData.class );
    when( meta.isJobStoreClustered() ).thenReturn( clustered );
    when( scheduler.getMetaData() ).thenReturn( meta );
    when( scheduler.getSchedulerInstanceId() ).thenReturn( "helix-node-2" );
    JobDetail detail = JobBuilder.newJob( BlockingQuartzJob.class ).withIdentity( "job" ).build();
    detail.getJobDataMap().put( QuartzScheduler.RESERVEDMAPKEY_ACTIONUSER, "suzy" );
    detail.getJobDataMap().put( QuartzScheduler.RESERVEDMAPKEY_STREAMPROVIDER, "stream" );
    detail.getJobDataMap().put( QuartzScheduler.RESERVEDMAPKEY_ACTIONID, "action" );
    JobExecutionContext context = mock( JobExecutionContext.class );
    when( context.getScheduler() ).thenReturn( scheduler );
    when( context.getJobDetail() ).thenReturn( detail );
    return context;
  }

  @Test
  public void sharedStoreNamesTheServer() throws Exception {
    assertEquals( "server=helix-node-2", BlockingQuartzJob.serverForAudit( context( true ) ) );
  }

  @Test
  public void ownStoreLeavesTheValueEmpty() throws Exception {
    assertNull( BlockingQuartzJob.serverForAudit( context( false ) ) );
    JobExecutionContext broken = mock( JobExecutionContext.class );
    when( broken.getScheduler() ).thenThrow( new IllegalStateException( "no scheduler" ) );
    assertNull( BlockingQuartzJob.serverForAudit( broken ) );
  }

  @Test
  public void theAuditLineCarriesIt() throws Exception {
    try ( MockedStatic<AuditHelper> audit = Mockito.mockStatic( AuditHelper.class ) ) {
      new BlockingQuartzJob().makeAuditRecord( 1.5f, MessageTypes.INSTANCE_END, context( true ) );
      audit.verify( () -> AuditHelper.audit( any(), ArgumentMatchers.eq( "suzy" ), anyString(), anyString(),
        anyString(), ArgumentMatchers.eq( MessageTypes.INSTANCE_END ), anyString(),
        ArgumentMatchers.eq( "server=helix-node-2" ), anyFloat(), any() ) );
    }
  }
}
