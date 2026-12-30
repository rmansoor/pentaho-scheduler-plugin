// SPDX-FileCopyrightText: 2026 CrossWalk Data
// SPDX-License-Identifier: LicenseRef-CrossWalk-Proprietary

package org.pentaho.platform.web.http.api.resources.services;

import org.pentaho.platform.api.repository2.unified.webservices.RepositoryFileDto;
import org.pentaho.platform.api.scheduler2.IJob;
import org.pentaho.platform.api.scheduler2.IJobTrigger;
import org.pentaho.platform.api.scheduler2.IScheduler;
import org.pentaho.platform.api.scheduler2.Job;
import org.pentaho.platform.api.scheduler2.JobState;
import org.pentaho.platform.api.scheduler2.SchedulerException;
import org.pentaho.platform.web.http.api.proxies.BlockStatusProxy;
import org.pentaho.platform.web.http.api.resources.JobRequest;
import org.pentaho.platform.web.http.api.resources.JobScheduleRequest;

import java.io.FileNotFoundException;
import java.io.IOException;
import java.util.List;

/**
 * Operations the scheduler REST resources delegate to.
 */
public interface ISchedulerServicePlugin {

  Job createJob( JobScheduleRequest jobScheduleRequest )
    throws IOException, SchedulerException, IllegalAccessException;

  Job updateJob( JobScheduleRequest jobScheduleRequest )
    throws IllegalAccessException, IOException, SchedulerException;

  Job triggerNow( String jobId ) throws SchedulerException;

  Job getContentCleanerJob() throws SchedulerException;

  List<IJob> getJobs() throws SchedulerException;

  boolean isScheduleAllowed( String id );

  String doGetCanSchedule();

  String getState() throws SchedulerException;

  String start() throws SchedulerException;

  String pause() throws SchedulerException;

  String shutdown() throws SchedulerException;

  JobState getJobState( JobRequest jobRequest ) throws SchedulerException;

  JobState pauseJob( String jobId ) throws SchedulerException;

  JobState resumeJob( String jobId ) throws SchedulerException;

  boolean removeJob( String jobId ) throws SchedulerException;

  IJob getJob( String jobId ) throws SchedulerException;

  IJob getJobInfo( String jobId ) throws SchedulerException;

  List<IJob> getBlockOutJobs();

  JobScheduleRequest getJobInfo();

  boolean hasBlockouts();

  IJob addBlockout( JobScheduleRequest jobScheduleRequest )
    throws IOException, IllegalAccessException, SchedulerException;

  IJob updateBlockout( String jobId, JobScheduleRequest jobScheduleRequest )
    throws IllegalAccessException, SchedulerException, IOException;

  boolean willFire( IJobTrigger jobTrigger );

  boolean shouldFireNow();

  BlockStatusProxy getBlockStatus( JobScheduleRequest jobScheduleRequest ) throws SchedulerException;

  List<RepositoryFileDto> doGetGeneratedContentForSchedule( String lineageId ) throws FileNotFoundException;

  IScheduler getScheduler();

  default RunNow.Outcome runNow( RunNow.Caller caller, String jobId, String idempotencyKey ) {
    throw new UnsupportedOperationException( "runNow is not supported by this service" );
  }

  default boolean administersSecurity() {
    return false;
  }
}
