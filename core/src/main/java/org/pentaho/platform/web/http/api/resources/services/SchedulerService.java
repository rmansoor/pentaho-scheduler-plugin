/*! ******************************************************************************
 *
 * Pentaho
 *
 * Copyright (C) 2024 - 2026 by Pentaho Canada Inc. : http://www.pentaho.com
 *
 * Use of this software is governed by the Business Source License included
 * in the LICENSE.TXT file.
 *
 * Change Date: 2030-06-15
 ******************************************************************************/



package org.pentaho.platform.web.http.api.resources.services;

import org.apache.commons.io.FilenameUtils;
import org.apache.commons.lang3.BooleanUtils;
import org.apache.commons.lang3.StringUtils;
import org.apache.commons.logging.Log;
import org.apache.commons.logging.LogFactory;
import org.pentaho.platform.api.action.IAction;
import org.pentaho.platform.api.engine.IAuthorizationPolicy;
import org.pentaho.platform.api.engine.IPentahoSession;
import org.pentaho.platform.api.engine.ISecurityHelper;
import org.pentaho.platform.api.engine.ServiceException;
import org.pentaho.platform.api.engine.IPluginResourceLoader;
import org.pentaho.platform.api.repository2.unified.IUnifiedRepository;
import org.pentaho.platform.api.repository2.unified.RepositoryFile;
import org.pentaho.platform.api.repository2.unified.UnifiedRepositoryException;
import org.pentaho.platform.api.repository2.unified.webservices.RepositoryFileDto;
import org.pentaho.platform.api.scheduler2.IBackgroundExecutionStreamProvider;
import org.pentaho.platform.api.scheduler2.IBlockoutManager;
import org.pentaho.platform.api.scheduler2.IJob;
import org.pentaho.platform.api.scheduler2.IJobFilter;
import org.pentaho.platform.api.scheduler2.IJobScheduleParam;
import org.pentaho.platform.api.scheduler2.IJobTrigger;
import org.pentaho.platform.api.scheduler2.IScheduler;
import org.pentaho.platform.api.scheduler2.Job;
import org.pentaho.platform.api.scheduler2.JobState;
import org.pentaho.platform.api.scheduler2.SchedulerException;
import org.pentaho.platform.engine.core.system.PentahoSessionHolder;
import org.pentaho.platform.engine.core.system.PentahoSystem;
import org.pentaho.platform.scheduler2.quartz.RunNowKeys;
import org.pentaho.platform.engine.security.SecurityHelper;
import org.pentaho.platform.scheduler2.blockout.BlockoutAction;
import org.pentaho.platform.scheduler2.quartz.ClusterPause;
import org.pentaho.platform.scheduler2.quartz.QuartzScheduler;
import org.pentaho.platform.scheduler2.quartz.ScheduleGoneException;
import org.pentaho.platform.security.policy.rolebased.actions.AdministerSecurityAction;
import org.pentaho.platform.security.policy.rolebased.actions.SchedulerAction;
import org.pentaho.platform.security.policy.rolebased.actions.SchedulerExecuteAction;
import org.pentaho.platform.util.ActionUtil;
import org.pentaho.platform.util.messages.LocaleHelper;
import org.pentaho.platform.web.http.api.proxies.BlockStatusProxy;
import org.pentaho.platform.web.http.api.resources.ComplexJobTriggerProxy;
import org.pentaho.platform.web.http.api.resources.JobRequest;
import org.pentaho.platform.web.http.api.resources.JobScheduleParam;
import org.pentaho.platform.web.http.api.resources.JobScheduleRequest;
import org.pentaho.platform.web.http.api.resources.RepositoryFileStreamProvider;
import org.pentaho.platform.web.http.api.resources.SchedulerOutputPathResolver;
import org.pentaho.platform.web.http.api.resources.SchedulerResourceUtil;
import org.pentaho.platform.web.http.api.resources.SessionResource;

import java.io.FileNotFoundException;
import java.io.IOException;
import java.io.Serializable;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Date;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import com.google.common.annotations.VisibleForTesting;

public class SchedulerService implements ISchedulerServicePlugin {
  private static final String FALLBACK_SETTING_KEY = "settings/scheduler-fallback";
  private static final Log logger = LogFactory.getLog( SchedulerService.class );
  protected IScheduler scheduler;
  protected IAuthorizationPolicy policy;
  protected IUnifiedRepository repository;
  protected SessionResource sessionResource;
  protected FileService fileService;
  protected IBlockoutManager blockoutManager;

  public interface InputFileInfo {
    public String getName();

    public String getPath();

    public void checkIsSchedulable() throws IllegalAccessException;

    public Object getFile();
  }

  protected Optional<InputFileInfo> getInputFileInfo( JobScheduleRequest scheduleRequest ) throws SchedulerException {
    try {
      // null if doesn't exist or no access
      RepositoryFile file = getRepository().getFile( scheduleRequest.getInputFile() );
      if ( file == null ) {
        logger.error( "Cannot find input source file " + scheduleRequest.getInputFile() + " Aborting schedule..." );
        throw new SchedulerException(
          new ServiceException( "Cannot find input source file " + scheduleRequest.getInputFile() ) );
      }

      return Optional.of( new InputFileInfo() {

        @Override
        public String getName() {
          return file.getName();
        }

        @Override
        public String getPath() {
          return file.getPath();
        }

        @Override
        public void checkIsSchedulable() throws IllegalAccessException {
          checkFileIsSchedulable( file );
        }

        @Override
        public Object getFile() {
          return file;
        }

      } );
    } catch ( UnifiedRepositoryException ure ) {
      logger.warn( ure.getMessage(), ure );
      return Optional.empty();
    }
  }

  @Override
  public Job createJob( JobScheduleRequest scheduleRequest )
    throws IOException, SchedulerException, IllegalAccessException {
    // Used to determine if created by a RunInBackgroundCommand
    boolean runInBackground = isRunInBackground( scheduleRequest );

    if ( !runInBackground && !isScheduleAllowed() ) {
      throw new SecurityException();
    }

    // CWBA-404: a request that names no owner (an imported schedule, a script) is owned by the caller, as the
    // scheduler already does for the job itself; before, the output path check failed on the missing owner.
    if ( !hasActionUser( scheduleRequest ) ) {
      addJobScheduleParam( scheduleRequest,
        getJobScheduleParam( IScheduler.RESERVEDMAPKEY_ACTIONUSER, getSession().getName() ) );
    } else if ( !namesCallerAsOwner( scheduleRequest ) && !canAdminister() ) {
      // a schedule runs as its owner: only administrators may make one for somebody else
      throw new IllegalAccessException();
    }

    logger.debug( "checking input file" );
    Optional<InputFileInfo> file;
    if ( !StringUtils.isEmpty( scheduleRequest.getInputFile() ) ) {
      file = getInputFileInfo( scheduleRequest );
    } else {
      logger.debug( "no input file" );
      file = Optional.empty();
    }

    setJobName( scheduleRequest, file );

    if ( scheduleRequest.getTimeZone() != null ) {
      updateStartDateForTimeZone( scheduleRequest );
    }

    IJobTrigger jobTrigger = SchedulerResourceUtil.convertScheduleRequestToJobTrigger( scheduleRequest,
      getScheduler() );

    HashMap<String, Object> parameterMap = getParameters( scheduleRequest, file );

    if ( file.isPresent() ) {
      // throws if not
      file.get().checkIsSchedulable();
    }
    Job job;
    if ( file.isPresent() ) {
      final String inputFile = scheduleRequest.getInputFile();
      final String outputFile = resolveOutputFilePath( scheduleRequest );
      final String actionId = SchedulerResourceUtil.resolveActionId( scheduleRequest.getInputFile() );
      parameterMap.put( ActionUtil.QUARTZ_STREAMPROVIDER_INPUT_FILE, inputFile );
      job =
        (Job) schedulerCreateJob( scheduleRequest.getJobName(), actionId, parameterMap, jobTrigger, inputFile,
          outputFile, scheduleRequest );
    } else {
      // TODO need to locate actions from plugins if done this way too (but for now, we're just on main)
      // We will first attempt to get action class and if it fails we get the registered bean id.
      String actionClass = scheduleRequest.getActionClass();

      try {
        Class<IAction> iaction = getAction( actionClass );
        job = (Job) getScheduler().createJob( scheduleRequest.getJobName(), iaction, parameterMap, jobTrigger );
      } catch ( ClassNotFoundException e ) {
        String actionId = SchedulerResourceUtil.resolveActionIdFromClass( actionClass );
        job = (Job) getScheduler().createJob( scheduleRequest.getJobName(), actionId, parameterMap, jobTrigger );
      }
    }

    return job;
  }

  private void setJobName( JobScheduleRequest scheduleRequest, Optional<InputFileInfo> inputFile ) {
    if ( StringUtils.isEmpty( scheduleRequest.getJobName() ) ) {
      String jobName;
      if ( inputFile.isPresent() ) {
        jobName = FilenameUtils.removeExtension( inputFile.get().getName() );
      } else if ( !StringUtils.isEmpty( scheduleRequest.getActionClass() ) ) {
        jobName = FilenameUtils.removeExtension( scheduleRequest.getActionClass() );
      } else {
        jobName = "" + System.currentTimeMillis();
      }
      scheduleRequest.setJobName( jobName );
    }
  }

  private void checkFileIsSchedulable( RepositoryFile file ) throws IllegalAccessException {
    Map<String, Serializable> metadata = getRepository().getFileMetadata( file.getId() );

    if ( metadata.containsKey( RepositoryFile.SCHEDULABLE_KEY ) ) {
      boolean schedulable = BooleanUtils.toBoolean( (String) metadata.get( RepositoryFile.SCHEDULABLE_KEY ) );

      if ( !schedulable ) {
        throw new IllegalAccessException();
      }
    }
  }

  private HashMap<String, Object> getParameters( JobScheduleRequest scheduleRequest,
                                                 Optional<InputFileInfo> inputFile ) {
    HashMap<String, Object> parameterMap = new HashMap<>();

    List<IJobScheduleParam> parameters = scheduleRequest.getJobParameters();

    for ( IJobScheduleParam param : parameters ) {
      parameterMap.put( param.getName(), param.getValue() );
    }

    if ( scheduleRequest.getRunSafeMode() != null ) {
      parameterMap.put( "runSafeMode", scheduleRequest.getRunSafeMode() );
    }

    if ( scheduleRequest.getGatheringMetrics() != null ) {
      parameterMap.put( "gatheringMetrics", scheduleRequest.getGatheringMetrics() );
    }

    if ( scheduleRequest.getLogLevel() != null ) {
      parameterMap.put( "logLevel", scheduleRequest.getLogLevel() );
    }

    if ( inputFile.isPresent() ) {
      String fileName = inputFile.get().getName();
      if ( isPdiFile( fileName ) ) {
        parameterMap = handlePDIScheduling( inputFile.get(), parameterMap,
          scheduleRequest.getPdiParameters(), scheduleRequest.getInputFile().startsWith( "pvfs://" ) );
      }
    }

    parameterMap.put( LocaleHelper.USER_LOCALE_PARAM, LocaleHelper.getLocale() );
    return parameterMap;
  }

  /**
   * Determines if the job is created to run in the background.
   * A job is considered to run in the background if it does not have
   * any of the following triggers: SimpleJobTrigger, ComplexJobTrigger, or CronJobTrigger.
   *
   * @param scheduleRequest the job schedule request
   * @return true if the job is a background job, false otherwise
   */
  protected boolean isRunInBackground( JobScheduleRequest scheduleRequest ) {
    return scheduleRequest.getSimpleJobTrigger() == null && scheduleRequest.getComplexJobTrigger() == null
      && scheduleRequest.getCronJobTrigger() == null;
  }

  /**
   * Wrapper function around {@link SchedulerOutputPathResolver#resolveOutputFilePath()} calls
   * {@link #getSchedulerOutputPathResolver(JobScheduleRequest)} to get instance.
   */
  protected String resolveOutputFilePath( JobScheduleRequest scheduleRequest ) throws SchedulerException {
    SchedulerOutputPathResolver outputPathResolver = getSchedulerOutputPathResolver( scheduleRequest );
    return outputPathResolver.resolveOutputFilePath();
  }

  /**
   * Wrapper function around
   * {@link IScheduler#createJob(String, Class, Map, IJobTrigger, IBackgroundExecutionStreamProvider)} .
   * Mainly allowing for different implementation for the underlying input and output streams
   * through {@link #createIBackgroundExecutionStreamProvider(String, String, JobScheduleRequest)}
   */
  protected IJob schedulerCreateJob( String jobName, String action, Map<String, Object> jobParams,
                                     IJobTrigger trigger, final String inputFilePath, final String outputFilePath,
                                     JobScheduleRequest jobScheduleRequest ) throws SchedulerException {
    return getScheduler().createJob( jobName, action, jobParams, trigger,
      createIBackgroundExecutionStreamProvider( inputFilePath, outputFilePath, jobScheduleRequest ) );
  }

  /**
   * Instantiate of {@link IBackgroundExecutionStreamProvider}.
   */
  public IBackgroundExecutionStreamProvider createIBackgroundExecutionStreamProvider( final String inputFilePath,
                                                                                      final String outputFilePath,
                                                                                      JobScheduleRequest jobScheduleRequest ) {
    //NOTE: this code base only supports one type of provider
    return createRepositoryFileStreamProvider( inputFilePath, outputFilePath, jobScheduleRequest );
  }

  /**
   * Instantiate of {@link RepositoryFileStreamProvider}.
   */
  protected IBackgroundExecutionStreamProvider createRepositoryFileStreamProvider( final String inputFilePath,
                                                                                   final String outputFilePath,
                                                                                   JobScheduleRequest jobScheduleRequest ) {
    return new RepositoryFileStreamProvider( inputFilePath, outputFilePath,
      getAutoCreateUniqueFilename( jobScheduleRequest ), getAppendDateFormat( jobScheduleRequest ) );
  }

  @Override
  public synchronized Job updateJob( JobScheduleRequest scheduleRequest )
    throws IllegalAccessException, IOException, SchedulerException {
    Job job = (Job) getJob( scheduleRequest.getJobId() );

    if ( job != null && !mayChange( job ) ) {
      // the owner's, or an administrator's, to change; Schedule Content covers one's own schedules only
      throw new IllegalAccessException();
    }

    if ( job != null ) {
      addJobScheduleParam( scheduleRequest, getJobScheduleParam( IScheduler.RESERVEDMAPKEY_ACTIONUSER, job
        .getUserName() ) );
    } else if ( getScheduler() instanceof QuartzScheduler ) {
      // CWBA-701: removed, or replaced by an edit on this or another server
      throw new ScheduleGoneException( scheduleRequest.getJobId() );
    }

    if ( getScheduler() instanceof QuartzScheduler ) {
      // CWBA-701: in place when the name and owner stay, and one edit at a time across all servers
      try {
        return ( (QuartzScheduler) getScheduler() ).replacing( scheduleRequest.getJobId(),
          () -> createJob( scheduleRequest ) );
      } catch ( IllegalAccessException | IOException | SchedulerException | RuntimeException e ) {
        throw e;
      } catch ( Exception e ) {
        throw new SchedulerException( e );
      }
    }

    Job newJob = createJob( scheduleRequest );
    removeJob( scheduleRequest.getJobId() );

    return newJob;
  }

  @Override
  public Job triggerNow( String jobId ) throws SchedulerException {
    // the owner, or someone allowed to administer security: being allowed to schedule isn't enough to run another
    // person's schedule. {@code null} when the schedule isn't there or isn't the caller's.
    Job job = jobTheCallerMayChange( jobId );

    if ( job != null ) {
      getScheduler().triggerNow( jobId );
      // update job state
      job = (Job) getJob( jobId );
    }

    return job;
  }

  @Override
  public Job getContentCleanerJob() throws SchedulerException {
    IPentahoSession session = getSession();
    final String principalName = session.getName(); // this authentication wasn't matching with the job username,
    // changed to get name via the current session
    final boolean canAdminister = canAdminister();

    List<IJob> jobs = getScheduler().getJobs( getJobFilter( canAdminister, principalName ) );

    if ( !jobs.isEmpty() ) {
      return (Job) jobs.get( 0 );
    }

    return null;
  }

  @Override
  public List<RepositoryFileDto> doGetGeneratedContentForSchedule( String lineageId ) throws FileNotFoundException {
    return getFileService().searchGeneratedContent( getSessionResource().doGetCurrentUserDir(), lineageId,
      IScheduler.RESERVEDMAPKEY_LINEAGE_ID );
  }

  @Override
  public synchronized IJob getJob( String jobId ) throws SchedulerException {
    return getScheduler().getJob( jobId );
  }

  public boolean isScheduleAllowed() {
    return getPolicy().isAllowed( SchedulerAction.NAME );
  }

  public boolean isExecuteScheduleAllowed() {
    return getPolicy().isAllowed( SchedulerExecuteAction.NAME );
  }

  @Override
  public boolean isScheduleAllowed( String id ) {
    boolean canSchedule = isScheduleAllowed();

    if ( canSchedule ) {
      Map<String, Serializable> metadata = getRepository().getFileMetadata( id );

      if ( metadata.containsKey( RepositoryFile.SCHEDULABLE_KEY ) ) {
        canSchedule = BooleanUtils.toBoolean( (String) metadata.get( RepositoryFile.SCHEDULABLE_KEY ) );
      }
    }

    return canSchedule;
  }

  public IJobFilter getJobFilter( boolean canAdminister, String principalName ) {
    return new JobFilter( canAdminister, principalName );
  }

  private static class JobFilter implements IJobFilter {
    private final boolean canAdminister;
    private final String principalName;

    public JobFilter( boolean canAdminister, String principalName ) {
      this.canAdminister = canAdminister;
      this.principalName = principalName;
    }

    @Override
    public boolean accept( IJob job ) {
      String actionClass = (String) job.getJobParams().get( "ActionAdapterQuartzJob-ActionClass" );

      if ( canAdminister && "org.pentaho.platform.admin.GeneratedContentCleaner".equals( actionClass ) ) {
        return true;
      }

      return principalName.equals( job.getUserName() ) && "org.pentaho.platform.admin.GeneratedContentCleaner".equals(
        actionClass );
    }
  }

  @Override
  public String doGetCanSchedule() {
    return String.valueOf( isScheduleAllowed() );
  }

  @Override
  public String doGetCanExecuteSchedule() {
    return String.valueOf( isExecuteScheduleAllowed() );
  }

  @Override
  public String getState() throws SchedulerException {
    return getScheduler().getStatus().name();
  }

  @Override
  public String start() throws SchedulerException {
    // CWBA-397: starting, pausing or shutting down the scheduler is an administrator's action
    requireAdministrator();
    ClusterPause pause = clusterPause();
    if ( pause != null ) {
      // CWBA-604: resumes every server sharing the schedule store
      setClusterPaused( pause, false );
    } else {
      getScheduler().start();
    }

    return getScheduler().getStatus().name();
  }

  @Override
  public String pause() throws SchedulerException {
    requireAdministrator();
    ClusterPause pause = clusterPause();
    if ( pause != null ) {
      // CWBA-604: pauses every server sharing the schedule store
      setClusterPaused( pause, true );
    } else {
      getScheduler().pause();
    }

    return getScheduler().getStatus().name();
  }

  @Override
  public String shutdown() throws SchedulerException {
    requireAdministrator();
    getScheduler().shutdown();

    return getScheduler().getStatus().name();
  }

  /**
   * CWBA-397: refuses callers without Administer Security. Before, a user with Schedule Content could pause, start or
   * shut down a single server's scheduler, and others got a quiet 200 with the unchanged state.
   */
  protected void requireAdministrator() {
    if ( !canAdminister() ) {
      throw new SecurityException( "Only administrators can start, pause or shut down the scheduler" );
    }
  }

  @Override
  public JobState pauseJob( String jobId ) throws SchedulerException {
    // null when the schedule isn't there or isn't the caller's (owner or administrator only)
    if ( jobTheCallerMayChange( jobId ) == null ) {
      return null;
    }

    getScheduler().pauseJob( jobId );
    Job job = (Job) getJob( jobId );
    return job == null ? null : job.getState();
  }

  @Override
  public JobState resumeJob( String jobId ) throws SchedulerException {
    // null when the schedule isn't there or isn't the caller's (owner or administrator only)
    if ( jobTheCallerMayChange( jobId ) == null ) {
      return null;
    }

    getScheduler().resumeJob( jobId );
    Job job = (Job) getJob( jobId );
    return job == null ? null : job.getState();
  }

  @Override
  public synchronized boolean removeJob( String jobId ) throws SchedulerException {
    // false when the schedule isn't there or isn't the caller's (owner or administrator only)
    if ( jobTheCallerMayChange( jobId ) == null ) {
      return false;
    }

    getScheduler().removeJob( jobId );
    return true;
  }

  /**
   * The schedule when it is there and the caller may change it, {@code null} otherwise: a caller refused learns no
   * more than for a missing schedule. See {@link #mayChange(IJob)}.
   */
  protected Job jobTheCallerMayChange( String jobId ) throws SchedulerException {
    if ( jobId == null ) {
      return null;
    }
    Job job = (Job) getJob( jobId );
    return job != null && mayChange( job ) ? job : null;
  }

  /**
   * Whether the caller may change, run, or read this schedule: its owner, or someone allowed to administer security.
   * Schedule Content (and Execute Schedules) cover one's own schedules only.
   */
  protected boolean mayChange( IJob job ) {
    IPentahoSession session = getSession();
    String caller = session == null ? null : session.getName();
    return ( caller != null && caller.equals( job.getUserName() ) ) || canAdminister();
  }

  /** Whether the owner the request names is the caller. */
  protected boolean namesCallerAsOwner( JobScheduleRequest scheduleRequest ) {
    IPentahoSession session = getSession();
    String caller = session == null ? null : session.getName();
    return caller != null && scheduleRequest.getJobParameters().stream()
      .anyMatch( p -> IScheduler.RESERVEDMAPKEY_ACTIONUSER.equals( p.getName() )
        && p.getValue() instanceof String && caller.equals( ( (String) p.getValue() ).trim() ) );
  }

  @SuppressWarnings( "java:S112" )
  @Override
  public IJob getJobInfo( String jobId ) throws SchedulerException {
    Job job = (Job) getJob( jobId );

    if ( job == null ) {
      return null;
    }

    if ( canAdminister() || getSession().getName().equals( job.getUserName() ) ) {
      for ( String key : job.getJobParams().keySet() ) {
        Serializable value = (Serializable) job.getJobParams().get( key );

        if ( value != null && value.getClass().isArray() ) {
          ArrayList<String> list = new ArrayList<>();
          Collections.addAll( list, (String[]) value );
          job.getJobParams().put( key, list );
        }
      }

      return job;
    } else {
      throw new RuntimeException( "Job not found or improper credentials for access" );
    }
  }

  @Override
  public synchronized List<IJob> getBlockOutJobs() throws IllegalAccessException {
    if ( !isScheduleAllowed() && !isExecuteScheduleAllowed() ) {
      throw new IllegalAccessException();
    }

    return getBlockoutManager().getBlockOutJobs();
  }

  @Override
  public boolean hasBlockouts() {
    List<IJob> jobs = getBlockoutManager().getBlockOutJobs();
    return jobs != null && !jobs.isEmpty();
  }

  @Override
  public boolean willFire( IJobTrigger trigger ) {
    return getBlockoutManager().willFire( trigger );
  }

  @Override
  public boolean shouldFireNow() {
    return getBlockoutManager().shouldFireNow();
  }

  @Override
  public synchronized IJob addBlockout( JobScheduleRequest jobScheduleRequest )
    throws IOException, IllegalAccessException, SchedulerException {
    if ( canAdminister() ) {
      String jobName = BlockoutAction.class.getCanonicalName().substring( BlockoutAction.class.getCanonicalName()
        .lastIndexOf( '.' ) + 1 );
      jobScheduleRequest.setActionClass( BlockoutAction.class.getCanonicalName() );
      jobScheduleRequest.setJobName( jobName );
      addJobScheduleParam( jobScheduleRequest, getJobScheduleParam( IBlockoutManager.DURATION_PARAM, jobScheduleRequest
        .getDuration() ) );
      addJobScheduleParam( jobScheduleRequest, getJobScheduleParam( IBlockoutManager.TIME_ZONE_PARAM, jobScheduleRequest
        .getTimeZone() ) );
      addJobScheduleParam( jobScheduleRequest, getJobScheduleParam( IScheduler.RESERVEDMAPKEY_ACTIONUSER, getSession()
        .getName() ) );
      return createJob( jobScheduleRequest );
    }
    throw new IllegalAccessException();
  }

  /** CWBA-404: whether the request names a non-blank owner. */
  static boolean hasActionUser( JobScheduleRequest scheduleRequest ) {
    return scheduleRequest.getJobParameters() != null && scheduleRequest.getJobParameters().stream()
      .anyMatch( p -> IScheduler.RESERVEDMAPKEY_ACTIONUSER.equals( p.getName() )
        && p.getValue() instanceof String && !( (String) p.getValue() ).trim().isEmpty() );
  }

  /*
   * Adds a new JobScheduleParam to the list, removing any existing one with the same name.
   */
  protected void addJobScheduleParam( JobScheduleRequest jobScheduleRequest, JobScheduleParam param ) {
    List<IJobScheduleParam> jobParameters = jobScheduleRequest.getJobParameters();
    if ( jobParameters == null ) {
      jobParameters = new ArrayList<>();
      jobScheduleRequest.setJobParameters( jobParameters );
    }
    for ( int i = 0; i < jobParameters.size(); i++ ) {
      if ( param.getName().equals( jobParameters.get( i ).getName() ) ) {
        jobParameters.remove( i );
        break;
      }
    }
    jobParameters.add( param );
  }

  protected JobScheduleParam getJobScheduleParam( String name, String value ) {
    return new JobScheduleParam( name, value );
  }

  protected JobScheduleParam getJobScheduleParam( String name, long value ) {
    return new JobScheduleParam( name, value );
  }

  @Deprecated
  protected void updateStartDateForTimeZone( JobScheduleRequest jobScheduleRequest ) {
    //SchedulerResourceUtil.updateStartDateForTimeZone( jobScheduleRequest );
  }

  @Override
  public synchronized IJob updateBlockout( String jobId, JobScheduleRequest jobScheduleRequest )
    throws IllegalAccessException, SchedulerException, IOException {

    if ( canAdminister() ) {
      boolean isJobRemoved = removeJob( jobId );

      if ( isJobRemoved ) {
        return addBlockout( jobScheduleRequest );
      }
    }

    throw new IllegalAccessException();
  }

  @Override
  public BlockStatusProxy getBlockStatus( JobScheduleRequest jobScheduleRequest ) throws SchedulerException {
    updateStartDateForTimeZone( jobScheduleRequest );
    IJobTrigger trigger = convertScheduleRequestToJobTrigger( jobScheduleRequest );
    boolean totallyBlocked = false;
    boolean partiallyBlocked = getBlockoutManager().isPartiallyBlocked( trigger );

    if ( partiallyBlocked ) {
      totallyBlocked = !getBlockoutManager().willFire( trigger );
    }

    return getBlockStatusProxy( totallyBlocked, partiallyBlocked );
  }

  protected BlockStatusProxy getBlockStatusProxy( Boolean totallyBlocked, Boolean partiallyBlocked ) {
    return new BlockStatusProxy( totallyBlocked, partiallyBlocked );
  }

  protected IJobTrigger convertScheduleRequestToJobTrigger( JobScheduleRequest jobScheduleRequest )
    throws SchedulerException {
    return SchedulerResourceUtil.convertScheduleRequestToJobTrigger( jobScheduleRequest, scheduler );
  }

  @Override
  public JobScheduleRequest getJobInfo() {
    JobScheduleRequest jobRequest = new JobScheduleRequest();
    ComplexJobTriggerProxy proxyTrigger = new ComplexJobTriggerProxy();
    proxyTrigger.setDaysOfMonth( new int[] { 1, 2, 3 } );
    proxyTrigger.setDaysOfWeek( new int[] { 1, 2, 3 } );
    proxyTrigger.setMonthsOfYear( new int[] { 1, 2, 3 } );
    proxyTrigger.setYears( new int[] { 2012, 2013 } );
    proxyTrigger.setStartTime( new Date() );
    jobRequest.setComplexJobTrigger( proxyTrigger );
    jobRequest.setInputFile( "aaaaa" );
    jobRequest.setOutputFile( "bbbbb" );
    List<IJobScheduleParam> jobParams = new ArrayList<>();
    jobParams.add( new JobScheduleParam( "param1", "aString" ) );
    jobParams.add( new JobScheduleParam( "param2", 1 ) );
    jobParams.add( new JobScheduleParam( "param3", true ) );
    jobParams.add( new JobScheduleParam( "param4", new Date() ) );
    jobRequest.setJobParameters( jobParams );
    return jobRequest;
  }

  @Override
  public JobState getJobState( JobRequest jobRequest ) throws SchedulerException {
    // the owner's or an administrator's to read; a missing schedule answers as a refused one
    Job job = jobTheCallerMayChange( jobRequest == null ? null : jobRequest.getJobId() );

    if ( job != null ) {
      return job.getState();
    }

    throw new UnsupportedOperationException();
  }

  protected IPentahoSession getSession() {
    return PentahoSessionHolder.getSession();
  }

  @SuppressWarnings( "unchecked" )
  public Class<IAction> getAction( String actionClass ) throws ClassNotFoundException {
    return ( (Class<IAction>) Class.forName( actionClass ) );
  }

  public IUnifiedRepository getRepository() {
    if ( repository == null ) {
      repository = PentahoSystem.get( IUnifiedRepository.class );
    }

    return repository;
  }

  @Override
  public IScheduler getScheduler() {
    if ( scheduler == null ) {
      scheduler = PentahoSystem.get( IScheduler.class, "IScheduler2", null );
    }

    return scheduler;
  }

  public IAuthorizationPolicy getPolicy() {
    if ( policy == null ) {
      policy = PentahoSystem.get( IAuthorizationPolicy.class );
    }

    return policy;
  }

  /**
   * Instantiates {@link SchedulerOutputPathResolver}.
   */
  protected SchedulerOutputPathResolver getSchedulerOutputPathResolver( JobScheduleRequest scheduleRequest ) {
    return new SchedulerOutputPathResolver( scheduleRequest );
  }

  protected boolean isPdiFile( String fileName ) {
    return SchedulerResourceUtil.isPdiFile( fileName );
  }

  protected HashMap<String, Object> handlePDIScheduling( InputFileInfo inputFileInfo,
      HashMap<String, Object> parameterMap, Map<String, String> pdiParameters, boolean isPvfs ) {
    return SchedulerResourceUtil.handlePDIScheduling( inputFileInfo, parameterMap, pdiParameters, isPvfs );
  }

  public String getHideInternalVariable() {
    return SchedulerResourceUtil.getHideInternalVariable();
  }

  public boolean getAutoCreateUniqueFilename( final JobScheduleRequest scheduleRequest ) {
    List<IJobScheduleParam> jobParameters = scheduleRequest.getJobParameters();

    for ( IJobScheduleParam jobParameter : jobParameters ) {
      if ( IScheduler.RESERVEDMAPKEY_AUTO_CREATE_UNIQUE_FILENAME.equals( jobParameter.getName() ) && "boolean".equals(
        jobParameter.getType() ) ) {
        return (Boolean) jobParameter.getValue();
      }
    }

    return true;
  }

  public String getAppendDateFormat( final JobScheduleRequest scheduleRequest ) {
    List<IJobScheduleParam> jobParameters = scheduleRequest.getJobParameters();

    for ( IJobScheduleParam jobParameter : jobParameters ) {
      if ( IScheduler.RESERVEDMAPKEY_APPEND_DATE_FORMAT.equals( jobParameter.getName() ) && "string".equals(
        jobParameter.getType() ) ) {
        return (String) jobParameter.getValue();
      }
    }

    return null;
  }

  @Override
  public synchronized List<IJob> getJobs() throws SchedulerException, IllegalAccessException {
    if ( !isScheduleAllowed() && !isExecuteScheduleAllowed() ) {
      throw new IllegalAccessException();
    }

    IPentahoSession session = getSession();
    // this authentication wasn't matching with the job username, changed to get name via the current session
    final String principalName = session.getName();
    final boolean canAdminister = canAdminister();
    // a token made for an external scheduler (CWBA-614) lists its user's own schedules only; so does everyone who
    // doesn't administer security (Schedule Content and Execute Schedules cover one's own schedules)
    final boolean scoped = signedInWithScopedToken();

    return getScheduler().getJobs( job -> {
      if ( !scoped && canAdminister ) {
        return !IBlockoutManager.BLOCK_OUT_JOB_NAME.equals( job.getJobName() );
      }

      return principalName.equals( job.getUserName() );
    } );
  }

  /** True when this request signed in with an access token that carries scopes (helix-sso, CWBA-614). */
  protected boolean signedInWithScopedToken() {
    org.springframework.security.core.Authentication auth =
      org.springframework.security.core.context.SecurityContextHolder.getContext().getAuthentication();
    return auth != null && auth.getDetails() instanceof Map<?, ?> details
      && details.get( "helix.sso.scopes" ) instanceof java.util.Collection<?> scopes && !scopes.isEmpty();
  }

  /** With a shared schedule store, its pause for all servers; {@code null} otherwise. */
  protected ClusterPause clusterPause() {
    IScheduler scheduler = getScheduler();
    return scheduler instanceof QuartzScheduler ? ( (QuartzScheduler) scheduler ).getClusterPause() : null;
  }

  private void setClusterPaused( ClusterPause pause, boolean paused ) throws SchedulerException {
    try {
      pause.setPaused( paused, getSession().getName() );
    } catch ( java.sql.SQLException e ) {
      throw new SchedulerException( e );
    }
  }

  protected boolean canAdminister() {
    return getPolicy().isAllowed( AdministerSecurityAction.NAME );
  }

  /** Whether the caller may administer security, and so run anybody's schedule now (CWBA-614). */
  @Override
  public boolean administersSecurity() {
    return canAdminister();
  }

  private static volatile RunNow runNow;

  /**
   * CWBA-614: runs a schedule now for {@code POST /jobs/run-now}. {@link RunNow} decides who may; one per server, so
   * the per-person rate counts every request.
   */
  @Override
  public RunNow.Outcome runNow( RunNow.Caller caller, String jobId, String idempotencyKey ) {
    RunNow r = runNow;
    if ( r == null ) {
      synchronized ( SchedulerService.class ) {
        if ( runNow == null ) {
          runNow = new RunNow( new RunNow.Jobs() {
            @Override
            public IJob find( String id ) throws Exception {
              return PentahoSystem.get( IScheduler.class, "IScheduler2", null ).getJob( id );
            }

            @Override
            public void start( String id ) throws Exception {
              PentahoSystem.get( IScheduler.class, "IScheduler2", null ).triggerNow( id );
            }
          }, RunNowKeys::active, new RunNowAudit(), RunNow::perMinuteSetting, System::currentTimeMillis );
        }
        r = runNow;
      }
    }
    return r.run( caller, jobId, idempotencyKey );
  }

  protected String resolveActionId( final String inputFile ) {
    return SchedulerResourceUtil.resolveActionId( inputFile );
  }

  protected String getExtension( String filename ) {
    return SchedulerResourceUtil.getExtension( filename );
  }

  /**
   * Gets an instance of SessionResource
   *
   * @return <code>SessionResource</code>
   */
  protected SessionResource getSessionResource() {
    if ( sessionResource == null ) {
      sessionResource = new SessionResource();
    }

    return sessionResource;
  }

  protected FileService getFileService() {
    if ( fileService == null ) {
      fileService = new FileService();
    }

    return fileService;
  }

  protected IBlockoutManager getBlockoutManager() {
    if ( blockoutManager == null ) {
      blockoutManager = PentahoSystem.get( IBlockoutManager.class, "IBlockoutManager", null ); //$NON-NLS-1$
    }

    return blockoutManager;
  }

  /**
   * Checks if the fallback setting is enabled for the scheduler.
   * The fallback setting is determined by the plugin setting `settings/scheduler-fallback`.
   *
   * @return true if fallback is enabled, false otherwise
   */
  public static boolean isFallbackEnabled() {
    IPluginResourceLoader resourceLoader = PentahoSystem.get( IPluginResourceLoader.class, null );
    String fallbackSetting = resourceLoader.getPluginSetting( SchedulerService.class, FALLBACK_SETTING_KEY, "false" );
    return Boolean.parseBoolean( fallbackSetting );
  }

  protected ISecurityHelper getSecurityHelper() {
    return SecurityHelper.getInstance();
  }
}
