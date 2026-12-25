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
 * Copyright (c) 2002-2024 Hitachi Vantara. All rights reserved.
 *
 */

package org.pentaho.platform.scheduler2.quartz;

import org.apache.commons.logging.Log;
import org.apache.commons.logging.LogFactory;
import org.pentaho.platform.api.scheduler2.IBlockoutManager;
import org.pentaho.platform.api.scheduler2.IScheduler;
import org.pentaho.platform.engine.core.system.PentahoSystem;
import java.util.Date;
import org.pentaho.platform.engine.core.audit.AuditHelper;
import org.pentaho.platform.engine.core.audit.MDCUtil;
import org.pentaho.platform.engine.core.audit.MessageTypes;
import org.pentaho.platform.engine.core.system.PentahoSessionHolder;
import org.pentaho.platform.scheduler2.blockout.BlockoutAction;
import org.pentaho.platform.scheduler2.blockout.PentahoBlockoutManager;
import org.quartz.Job;
import org.quartz.JobDataMap;
import org.quartz.JobExecutionContext;
import org.quartz.JobExecutionException;
import org.quartz.SchedulerException;

/**
 * A Quartz job that checks if execution is currently suspended before passing on to the underlying job
 * 
 * @author kwalker
 */
public class BlockingQuartzJob implements Job {
  public void execute( final JobExecutionContext jobExecutionContext ) throws JobExecutionException {
    JobDataMap jobDataMap = null;
    if ( jobExecutionContext.getJobDetail() != null && jobExecutionContext.getJobDetail().getJobDataMap() != null ) {
      jobDataMap = jobExecutionContext.getJobDetail().getJobDataMap();
    }
    boolean jobRestarted = false;
    if ( jobDataMap != null ) {
      MDCUtil.setupSchedulerMDC( jobDataMap.get( QuartzScheduler.RESERVEDMAPKEY_ACTIONUSER ), jobDataMap.get(
          "lineage-id" ) );
      jobRestarted = jobDataMap.getBooleanValue( QuartzScheduler.RESERVEDMAPKEY_RESTART_FLAG );
    }
    String messageType = jobRestarted ? MessageTypes.RECREATED_INSTANCE_START : MessageTypes.INSTANCE_START;
    long start = System.currentTimeMillis();
    long end = start;
    try {
      if ( shouldFireNow( getBlockoutManager(), jobExecutionContext ) || isBlockoutAction( jobExecutionContext ) ) { // We should always let the blockouts fire //$NON-NLS-1$
        recordExecution( jobExecutionContext );
        makeAuditRecord( 0, messageType, jobExecutionContext );
        createUnderlyingJob().execute( jobExecutionContext );
        end = System.currentTimeMillis();
        messageType = jobRestarted ? MessageTypes.RECREATED_INSTANCE_END : MessageTypes.INSTANCE_END;
      } else {
        getLogger().warn(
            "Job '" + jobExecutionContext.getJobDetail().getKey().getName()
                + "' attempted to run during a blockout period.  This job was not executed" );
      }
    } catch ( ActionAdapterQuartzJob.LoggingJobExecutionException le ) {
      // thrown by the execution code (and logged there). The job isn't run again: the exception doesn't ask Quartz to
      // refire it. CWBA-731: it still goes to Quartz, so the job listeners (run journal, last-run failure) see the run
      // failed rather than worked. The audit row is written first, in the finally block.
      end = System.currentTimeMillis();
      messageType = jobRestarted ? MessageTypes.RECREATED_INSTANCE_FAILED : MessageTypes.INSTANCE_FAILED;
      le.setRefireImmediately( false );
      throw le;
    } catch ( SchedulerException e ) {
      end = System.currentTimeMillis();
      messageType = jobRestarted ? MessageTypes.RECREATED_INSTANCE_FAILED : MessageTypes.INSTANCE_FAILED;
      getLogger().warn(
          "Got Exception retrieving the Blockout Manager for job '" + jobExecutionContext.getJobDetail().getKey().getName()
              + "'. Executing the underlying job anyway", e );
      recordExecution( jobExecutionContext );
      createUnderlyingJob().execute( jobExecutionContext );
      end = System.currentTimeMillis();
      messageType = jobRestarted ? MessageTypes.RECREATED_INSTANCE_END : MessageTypes.INSTANCE_END;
    } finally {
      makeAuditRecord( ( (float) ( end - start ) / 1000 ), messageType, jobExecutionContext );
    }
  }

  /**
   * Whether no blockout time stops the job now. The check lists every schedule, and a failure there (CWBA-503: a
   * one-time schedule deleted by Quartz while the list was made) must not lose this run without a message: the
   * failure is logged and the job runs, as when the blockout manager cannot be found.
   */
  private boolean shouldFireNow( IBlockoutManager blockoutManager, JobExecutionContext jobExecutionContext ) {
    try {
      return blockoutManager.shouldFireNow();
    } catch ( RuntimeException e ) {
      getLogger().warn( "Could not check the blockout times for job '"
          + jobExecutionContext.getJobDetail().getKey().getName() + "'. Executing the job anyway", e );
      return true;
    }
  }

  /** Records now as the job's last real execution time. A failure is logged and never stops the run. */
  private void recordExecution( JobExecutionContext jobExecutionContext ) {
    try {
      Object scheduler = PentahoSystem.get( IScheduler.class, "IScheduler2", null );
      if ( scheduler instanceof QuartzScheduler ) {
        ( (QuartzScheduler) scheduler ).saveExecutionDate( jobExecutionContext.getJobDetail().getKey(), new Date() );
      }
    } catch ( Exception e ) {
      getLogger().warn( "Could not record the last run time of job '" + jobExecutionContext.getJobDetail().getKey()
          + "'", e );
    }
  }

  IBlockoutManager getBlockoutManager() throws SchedulerException {
    return new PentahoBlockoutManager();
  }

  Job createUnderlyingJob() {
    return new ActionAdapterQuartzJob();
  }

  Log getLogger() {
    return LogFactory.getLog( BlockingQuartzJob.class );
  }

  protected boolean isBlockoutAction( JobExecutionContext ctx ) {
    try {
      String actionClass = ctx.getJobDetail().getJobDataMap().getString( QuartzScheduler.RESERVEDMAPKEY_ACTIONCLASS );
      return BlockoutAction.class.getName().equals( actionClass );
    } catch ( Throwable t ) {
      getLogger().warn( t.getMessage(), t );
      return false;
    }
  }

  protected void makeAuditRecord( final float time, final String messageType,
                                  final JobExecutionContext jobExecutionContext ) {
    if ( jobExecutionContext != null && jobExecutionContext.getJobDetail() != null ) {
      final JobDataMap jobDataMap = jobExecutionContext.getJobDetail().getJobDataMap();

      if ( null == jobDataMap || null == jobDataMap.get( QuartzScheduler.RESERVEDMAPKEY_STREAMPROVIDER ) || null == jobDataMap.get( QuartzScheduler.RESERVEDMAPKEY_ACTIONID ) ) {
        //it's an action, no need to log
        return;
      }

      AuditHelper.audit( PentahoSessionHolder.getSession() != null ? PentahoSessionHolder.getSession().getId() : "",
        jobDataMap.get( QuartzScheduler.RESERVEDMAPKEY_ACTIONUSER ) != null ? jobDataMap.get( QuartzScheduler.RESERVEDMAPKEY_ACTIONUSER ).toString() : "",
        jobDataMap.get( QuartzScheduler.RESERVEDMAPKEY_STREAMPROVIDER ) != null ? jobDataMap.get( QuartzScheduler.RESERVEDMAPKEY_STREAMPROVIDER ).toString() : "",
        jobExecutionContext.getJobDetail().getJobClass() != null ? jobExecutionContext.getJobDetail().getJobClass().getName() : "",
        jobDataMap.get( QuartzScheduler.RESERVEDMAPKEY_ACTIONID ) != null ? jobDataMap.get( QuartzScheduler.RESERVEDMAPKEY_ACTIONID ).toString() : "",
        messageType,
        jobDataMap.get( "lineage-id" ) != null ? jobDataMap.get( "lineage-id" ).toString() : "",
        serverForAudit( jobExecutionContext ),
        time,
        null ); //$NON-NLS-1$
    }
  }

  /**
   * CWBA-698: with a schedule store shared by several servers, the audit value names the server that ran the job
   * ({@code server=<Quartz instance id>}); otherwise {@code null}, as before.
   */
  static String serverForAudit( JobExecutionContext context ) {
    try {
      org.quartz.Scheduler scheduler = context.getScheduler();
      if ( scheduler != null && scheduler.getMetaData().isJobStoreClustered() ) {
        return "server=" + scheduler.getSchedulerInstanceId();
      }
    } catch ( Exception e ) {
      // no server in the audit line
    }
    return null;
  }
}
