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
 * Copyright (c) 2002-2023 Hitachi Vantara. All rights reserved.
 *
 */

package org.pentaho.platform.web.http.api.resources;

import org.pentaho.platform.scheduler2.quartz.ScheduleGoneException;
import java.util.LinkedHashMap;
import static jakarta.ws.rs.core.MediaType.APPLICATION_JSON;
import static jakarta.ws.rs.core.MediaType.APPLICATION_XML;
import static jakarta.ws.rs.core.MediaType.TEXT_PLAIN;
import static jakarta.ws.rs.core.Response.Status.BAD_REQUEST;
import static jakarta.ws.rs.core.Response.Status.FORBIDDEN;
import static jakarta.ws.rs.core.Response.Status.INTERNAL_SERVER_ERROR;
import static jakarta.ws.rs.core.Response.Status.UNAUTHORIZED;

import java.io.FileNotFoundException;
import java.io.IOException;
import java.util.List;

import jakarta.ws.rs.Consumes;
import jakarta.ws.rs.DELETE;
import jakarta.ws.rs.DefaultValue;
import jakarta.ws.rs.GET;
import jakarta.ws.rs.POST;
import jakarta.ws.rs.PUT;
import jakarta.ws.rs.Path;
import jakarta.ws.rs.Produces;
import jakarta.ws.rs.QueryParam;
import jakarta.ws.rs.core.MediaType;
import jakarta.ws.rs.core.Response;
import jakarta.ws.rs.core.Response.Status;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;

import org.apache.commons.logging.Log;
import org.apache.commons.logging.LogFactory;
import org.codehaus.enunciate.Facet;
import org.codehaus.enunciate.jaxrs.ResponseCode;
import org.codehaus.enunciate.jaxrs.StatusCodes;
import org.pentaho.platform.api.engine.IAuthorizationPolicy;
import org.pentaho.platform.api.scheduler2.IScheduler;
import org.pentaho.platform.api.scheduler2.LastFailure;
import org.pentaho.platform.api.scheduler2.LastSkipped;
import org.pentaho.platform.engine.core.system.PentahoSessionHolder;
import org.pentaho.platform.scheduler2.quartz.LastRunFailures;
import org.pentaho.platform.scheduler2.quartz.QuartzScheduler;
import org.pentaho.platform.scheduler2.quartz.RunJournal;
import org.pentaho.platform.scheduler2.quartz.SharedStoreStatus;
import org.pentaho.platform.security.policy.rolebased.actions.AdministerSecurityAction;
import org.quartz.JobKey;
import jakarta.ws.rs.PathParam;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.ws.rs.HeaderParam;
import jakarta.ws.rs.core.Context;
import org.pentaho.platform.api.engine.IPentahoSession;
import org.pentaho.platform.web.http.api.resources.services.RunNow;
import org.springframework.security.authentication.AnonymousAuthenticationToken;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import java.util.Collection;
import java.util.ArrayList;
import java.util.Map;
import org.pentaho.commons.util.repository.exception.PermissionDeniedException;
import org.pentaho.platform.api.engine.IAuthorizationPolicy;
import org.pentaho.platform.api.repository2.unified.UnifiedRepositoryException;
import org.pentaho.platform.api.scheduler2.IJob;
import org.pentaho.platform.api.scheduler2.IJobRequest;
import org.pentaho.platform.api.scheduler2.IJobScheduleRequest;
import org.pentaho.platform.api.scheduler2.IJobTrigger;
import org.pentaho.platform.api.scheduler2.ISchedulerResource;
import org.pentaho.platform.api.scheduler2.Job;
import org.pentaho.platform.api.scheduler2.JobState;
import org.pentaho.platform.api.scheduler2.SchedulerException;
import org.pentaho.platform.api.repository2.unified.webservices.RepositoryFileDto;
import org.pentaho.platform.engine.core.system.PentahoSystem;
import org.pentaho.platform.web.http.api.proxies.BlockStatusProxy;
import org.pentaho.platform.web.http.api.resources.services.ISchedulerServicePlugin;
import org.pentaho.platform.web.http.messages.Messages;

/**
 * The SchedulerResource service provides the means to create, read, update, delete, and list schedules and blockout
 * periods.  Also provides the ability to control the status of schedules and the scheduler.
 */
@Path ( "/scheduler-plugin/api/scheduler" )
public class SchedulerResource implements ISchedulerResource {

  protected ISchedulerServicePlugin schedulerService;

  protected static final Log logger = LogFactory.getLog( SchedulerResource.class );

  public SchedulerResource() {
    this(  PentahoSystem.get( ISchedulerServicePlugin.class, "ISchedulerService2", null ) ); // TODO don't pass in key
  }

  public SchedulerResource( ISchedulerServicePlugin schedulerService ) {
    this.schedulerService = schedulerService;
    logger.info( "-----------------------------------------------------------------------" );
    logger.info(  this.getClass().getSimpleName() + " was initialized." );
    logger.info( "-----------------------------------------------------------------------" );
  }

  /**
   * Creates a new scheduled job.
   *
   * <p><b>Example Request:</b><br />
   * POST pentaho/api/scheduler/job
   * </p>
   * <br /><b>POST data:</b>
   * <pre function="syntax.xml">
   *      &lt;jobScheduleRequest&gt;
   *      &lt;jobName&gt;JobName&lt;/jobName&gt;
   *      &lt;simpleJobTrigger&gt;
   *      &lt;uiPassParam&gt;MINUTES&lt;/uiPassParam&gt;
   *      &lt;repeatInterval&gt;1800&lt;/repeatInterval&gt;
   *      &lt;repeatCount&gt;-1&lt;/repeatCount&gt;
   *      &lt;startTime&gt;2014-08-14T11:46:00.000-04:00&lt;/startTime&gt;
   *      &lt;endTime /&gt;
   *      &lt;/simpleJobTrigger&gt;
   *      &lt;inputFile&gt;/public/Steel Wheels/Top Customers (report).prpt&lt;/inputFile&gt;
   *      &lt;outputFile&gt;/public/output&lt;/outputFile&gt;
   *      &lt;jobParameters&gt;
   *      &lt;name&gt;ParameterName&lt;/name&gt;
   *      &lt;type&gt;string&lt;/type&gt;
   *      &lt;stringValue&gt;false&lt;/stringValue&gt;
   *      &lt;/jobParameters&gt;
   *      &lt;/jobScheduleRequest&gt;
   *  </pre>
   * </p>
   *
   * @param scheduleRequest A JobScheduleRequest object to define the parameters of the job being created.
   * @return A jax-rs Response object with the created jobId.
   *
   * <p><b>Example Response:</b></p>
   * <pre function="syntax.xml">
   *   admin  JobName  1410786491777
   * </pre>
   */
  @POST
  @Path( "/job" )
  @Consumes( { APPLICATION_JSON, APPLICATION_XML } )
  @Produces( "text/plain" )
  @StatusCodes( {
    @ResponseCode( code = 200, condition = "Schedule created successfully." ),
    @ResponseCode( code = 401, condition = "User is not allowed to create schedules." ),
    @ResponseCode( code = 403, condition = "Cannot create schedules for the specified file." ),
    @ResponseCode( code = 500, condition = "An error occurred while creating a schedule." )
  } )
  public Response createJob( JobScheduleRequest scheduleRequest ) {
    try {
      return buildPlainTextOkResponse( schedulerService.createJob( scheduleRequest ).getJobId() );
    } catch ( SchedulerException | IOException e ) {
      return buildServerErrorResponse( getErrorMessage( e ) );
    } catch ( SecurityException e ) {
      return buildStatusResponse( UNAUTHORIZED );
    } catch ( IllegalAccessException e ) {
      return buildStatusResponse( FORBIDDEN );    } catch ( IllegalArgumentException e ) {
      // CWBA-701: was an HTML error page
      return jsonError( BAD_REQUEST, "INVALID_SCHEDULE", e.getMessage() );
    }
  }

  public Response createJob( IJobScheduleRequest scheduleRequest ) {
    try {
      return buildPlainTextOkResponse( schedulerService.createJob( (JobScheduleRequest) scheduleRequest ).getJobId() );
    } catch ( SchedulerException | IOException e ) {
      return buildServerErrorResponse( getErrorMessage( e ) );
    } catch ( SecurityException e ) {
      return buildStatusResponse( UNAUTHORIZED );
    } catch ( IllegalAccessException e ) {
      return buildStatusResponse( FORBIDDEN );
    }
  }

  /**
   * Changes an existing job by creating an instance with new content (picked from {@code scheduleRequest}) and
   * removing the current instance.
   *
   * <p><b>Example Request:</b><br />
   * POST pentaho/api/scheduler/job/update
   * </p>
   * <br /><b>POST data:</b>
   * <pre function="syntax.xml">
   *      &lt;jobScheduleRequest&gt;
   *      &lt;jobName&gt;JobName&lt;/jobName&gt;
   *      &lt;jobId&gt;admin  JobName 1410786491777&lt;/jobId&gt;
   *      &lt;simpleJobTrigger&gt;
   *      &lt;uiPassParam&gt;MINUTES&lt;/uiPassParam&gt;
   *      &lt;repeatInterval&gt;1800&lt;/repeatInterval&gt;
   *      &lt;repeatCount&gt;-1&lt;/repeatCount&gt;
   *      &lt;startTime&gt;2014-08-14T11:46:00.000-04:00&lt;/startTime&gt;
   *      &lt;endTime /&gt;
   *      &lt;/simpleJobTrigger&gt;
   *      &lt;inputFile&gt;/public/Steel Wheels/Top Customers (report).prpt&lt;/inputFile&gt;
   *      &lt;outputFile&gt;/public/output&lt;/outputFile&gt;
   *      &lt;jobParameters&gt;
   *      &lt;name&gt;ParameterName&lt;/name&gt;
   *      &lt;type&gt;string&lt;/type&gt;
   *      &lt;stringValue&gt;false&lt;/stringValue&gt;
   *      &lt;/jobParameters&gt;
   *      &lt;/jobScheduleRequest&gt;
   *  </pre>
   * </p>
   *
   * @param scheduleRequest A JobScheduleRequest object to define the parameters of the job being updated.
   * @return A jax-rs Response object with the created jobId.
   *
   * <p><b>Example Response:</b></p>
   * <pre function="syntax.xml">
   *  admin JobName 1410786491777
   * </pre>
   */
  @POST
  @Path( "/job/update" )
  @Consumes( { APPLICATION_JSON, APPLICATION_XML } )
  @Produces( "text/plain" )
  @StatusCodes( {
    @ResponseCode( code = 200, condition = "Schedule updated successfully." ),
    @ResponseCode( code = 401, condition = "User is not allowed to update schedules." ),
    @ResponseCode( code = 403, condition = "Cannot update schedules for the specified file." ),
    @ResponseCode( code = 500, condition = "An error occurred while updating a schedule." )
  } )
  public Response updateJob( JobScheduleRequest scheduleRequest ) {
    try {
      return buildPlainTextOkResponse( schedulerService.updateJob( scheduleRequest ).getJobId() );
    } catch ( ScheduleGoneException e ) {
      // CWBA-701: removed, or changed meanwhile (here or on another server sharing the store)
      return jsonError( Response.Status.CONFLICT, "SCHEDULE_GONE", e.getMessage() );
    } catch ( SchedulerException | IOException e ) {
      return jsonError( INTERNAL_SERVER_ERROR, "SCHEDULE_NOT_UPDATED", getErrorMessage( e ) );
    } catch ( SecurityException e ) {
      return buildStatusResponse( UNAUTHORIZED );
    } catch ( IllegalAccessException e ) {
      return buildStatusResponse( FORBIDDEN );
    } catch ( IllegalArgumentException e ) {
      // a request the service can't use (was an HTML error page)
      return jsonError( BAD_REQUEST, "INVALID_SCHEDULE", e.getMessage() );
    }
  }

  /** CWBA-701: an error as JSON, {@code {"code": ..., "message": ...}}, instead of the container's HTML page. */
  protected Response jsonError( Response.Status status, String code, String message ) {
    Map<String, String> body = new LinkedHashMap<>();
    body.put( "code", code );
    body.put( "message", message == null ? "" : message );
    try {
      return Response.status( status ).type( MediaType.APPLICATION_JSON )
        .entity( new ObjectMapper().writeValueAsString( body ) ).build();
    } catch ( JsonProcessingException e ) {
      return Response.status( status ).type( MediaType.TEXT_PLAIN ).entity( code ).build();
    }
  }

  /**
   * Execute a previously scheduled job.
   *
   * <p><b>Example Request:</b><br />
   * POST pentaho/api/scheduler/triggerNow
   * </p>
   * <br /><b>POST data:</b>
   * <pre function="syntax.xml">
   *      &lt;jobRequest&gt;
   *      &lt;jobId&gt;admin  JobName 1410786491777&lt;/jobId&gt;
   *      &lt;/jobRequest&gt;
   *  </pre>
   * </p>
   *
   * @param jobRequest A JobRequest object containing the jobId.
   * @return A Response object indicating the status of the scheduler.
   *
   * <p><b>Example Response:</b></p>
   * <pre function="syntax.xml">
   *      NORMAL
   * </pre>
   */
  @POST
  @Path( "/triggerNow" )
  @Produces( "text/plain" )
  @Consumes( { APPLICATION_XML, APPLICATION_JSON } )
  @StatusCodes( {
    @ResponseCode( code = 200, condition = "Job triggered successfully." ),
    @ResponseCode( code = 400, condition = "Invalid input." ),
    @ResponseCode( code = 500, condition = "Invalid jobId." )
  } )
  public Response triggerNow( JobRequest jobRequest ) {
    try {
      Job job = schedulerService.triggerNow( jobRequest.getJobId() );
      // not there, or not the caller's (owner or administrator only)
      return job == null ? buildStatusResponse( Status.NOT_FOUND ) : buildPlainTextOkResponse( job.getState().name() );
    } catch ( SchedulerException e ) {
      throw new RuntimeException( e );
    }
  }

  /**
   * Runs a schedule now, for a caller outside the server such as an external scheduler signed in with an access
   * token (CWBA-614). The body is {@code {"jobId": "..."}}; an optional {@code Idempotency-Key} header (1 to 200
   * visible ASCII characters) makes a retry within a day answer as the first request did, without running the
   * schedule again.
   *
   * <p>Answers {@code {"jobId", "result": "STARTED" | "ALREADY_STARTED", "at"}}. 401 when nobody is signed in; 403 for
   * a token whose scopes don't include {@value RunNow#SCOPE}; 404 when the schedule isn't there or the caller is
   * neither its owner nor allowed to administer security; 409 when the key was used for another schedule; 429 (with
   * Retry-After) past {@value RunNow#RATE_SETTING} requests a minute. Every request is audited.</p>
   */
  @POST
  @Path( "/jobs/run-now" )
  @Produces( APPLICATION_JSON )
  @Consumes( APPLICATION_JSON )
  @Facet( name = "Unsupported" )
  public Response runNow( JobRequest jobRequest, @HeaderParam( "Idempotency-Key" ) String idempotencyKey,
                          @Context HttpServletRequest request ) {
    String jobId = jobRequest == null ? null : jobRequest.getJobId();
    RunNow.Outcome out = schedulerService.runNow( caller( request ), jobId, idempotencyKey );
    Response.ResponseBuilder answer = Response.status( out.result.status ).type( APPLICATION_JSON );
    if ( out.result == RunNow.Result.STARTED || out.result == RunNow.Result.ALREADY_STARTED ) {
      Map<String, Object> body = new LinkedHashMap<>();
      body.put( "jobId", jobId );
      body.put( "result", out.result.name() );
      body.put( "at", out.at );
      try {
        answer.entity( new ObjectMapper().writeValueAsString( body ) );
      } catch ( JsonProcessingException e ) {
        return buildStatusResponse( INTERNAL_SERVER_ERROR );
      }
    } else if ( out.result == RunNow.Result.TOO_MANY ) {
      answer.header( "Retry-After", out.retryAfter );
    }
    return answer.build();
  }

  /** The signed-in caller of this request, as {@link RunNow} needs it. */
  protected RunNow.Caller caller( HttpServletRequest request ) {
    Authentication auth = SecurityContextHolder.getContext().getAuthentication();
    boolean signedIn = auth != null && auth.isAuthenticated() && !( auth instanceof AnonymousAuthenticationToken );
    IPentahoSession session = PentahoSessionHolder.getSession();
    String name = signedIn && session != null && session.isAuthenticated() ? session.getName() : null;
    Object details = auth == null ? null : auth.getDetails();
    Map<?, ?> marks = details instanceof Map<?, ?> m ? m : Map.of();
    Object token = marks.get( TOKEN_DETAIL );
    Object scopes = marks.get( SCOPES_DETAIL );
    return new RunNow.Caller() {
      @Override
      public String name() {
        return name;
      }

      @Override
      public boolean administers() {
        return name != null && schedulerService.administersSecurity();
      }

      @Override
      public String tokenId() {
        return token == null ? null : token.toString();
      }

      @Override
      public Collection<String> scopes() {
        if ( !( scopes instanceof Collection<?> c ) ) {
          return null;
        }
        List<String> out = new ArrayList<>();
        c.forEach( x -> out.add( String.valueOf( x ) ) );
        return out;
      }

      @Override
      public String client() {
        return request == null ? null : request.getRemoteAddr();
      }
    };
  }

  /** Set in a sign-in's details by an access-token sign-in: the token's id. */
  static final String TOKEN_DETAIL = "helix.sso.token";
  /** Set in a sign-in's details by an access token that carries scopes: the scopes. */
  static final String SCOPES_DETAIL = "helix.sso.scopes";

  /**
   * Get the scheduled job created by the system for deleting generated files.
   *
   * <p><b>Example Request:</b><br />
   * GET pentaho/api/scheduler/getContentCleanerJob
   * </p>
   *
   * @return A Job object containing the definition of the content cleaner job.
   *
   * <p><b>Example Response:</b></p>
   * <pre function="syntax.xml">
   *  &lt;job&gt;
   *  &lt;groupName&gt;admin&lt;/groupName&gt;
   *  &lt;jobId&gt;admin  GeneratedContentCleaner 1408377444383&lt;/jobId&gt;
   *  &lt;jobName&gt;GeneratedContentCleaner&lt;/jobName&gt;
   *  &lt;jobParams&gt;
   *  &lt;jobParams&gt;
   *  &lt;name&gt;uiPassParam&lt;/name&gt;
   *  &lt;value&gt;DAILY&lt;/value&gt;
   *  &lt;/jobParams&gt;
   *  &lt;jobParams&gt;
   *  &lt;name&gt;age&lt;/name&gt;
   *  &lt;value&gt;15552000&lt;/value&gt;
   *  &lt;/jobParams&gt;
   *  &lt;jobParams&gt;
   *  &lt;name&gt;user_locale&lt;/name&gt;
   *  &lt;value&gt;en_US&lt;/value&gt;
   *  &lt;/jobParams&gt;
   *  &lt;jobParams&gt;
   *  &lt;name&gt;ActionAdapterQuartzJob-ActionUser&lt;/name&gt;
   *  &lt;value&gt;admin&lt;/value&gt;
   *  &lt;/jobParams&gt;
   *  &lt;jobParams&gt;
   *  &lt;name&gt;ActionAdapterQuartzJob-ActionClass&lt;/name&gt;
   *  &lt;value&gt;org.pentaho.platform.admin.GeneratedContentCleaner&lt;/value&gt;
   *  &lt;/jobParams&gt;
   *  &lt;jobParams&gt;
   *  &lt;name&gt;lineage-id&lt;/name&gt;
   *  &lt;value&gt;c3cfbad4-2e34-4dbd-8071-a2f3c7e8fab9&lt;/value&gt;
   *  &lt;/jobParams&gt;
   *  &lt;/jobParams&gt;
   *  &lt;jobTrigger xsi:type="simpleJobTrigger"&gt;
   *  &lt;duration&gt;-1&lt;/duration&gt;
   *  &lt;startTime&gt;2014-08-18T11:57:00-04:00&lt;/startTime&gt;
   *  &lt;uiPassParam&gt;DAILY&lt;/uiPassParam&gt;
   *  &lt;repeatCount&gt;-1&lt;/repeatCount&gt;
   *  &lt;repeatInterval&gt;86400&lt;/repeatInterval&gt;
   *  &lt;/jobTrigger&gt;
   *  &lt;lastRun&gt;2014-08-18T11:57:00-04:00&lt;/lastRun&gt;
   *  &lt;nextRun&gt;2014-08-19T11:57:00-04:00&lt;/nextRun&gt;
   *  &lt;state&gt;NORMAL&lt;/state&gt;
   *  &lt;userName&gt;admin&lt;/userName&gt;
   *  &lt;/job&gt;
   * </pre>
   */
  @GET
  @Path( "/getContentCleanerJob" )
  @Produces( { APPLICATION_JSON, APPLICATION_XML } )
  @StatusCodes( {
    @ResponseCode( code = 200, condition = "Content cleaner job successfully retrieved." ),
    @ResponseCode( code = 204, condition = "No content cleaner job exists." ),
  } )
  public IJob getContentCleanerJob() {
    try {
      return schedulerService.getContentCleanerJob();
    } catch ( SchedulerException e ) {
      throw new RuntimeException( e );
    }
  }

  /**
   * Retrieve the all the job(s) visible to the current users.
   *
   * <p><b>Example Request:</b><br />
   * GET pentaho/api/scheduler/jobs
   * </p>
   *
   * @param asCronString Cron string (Unused).
   * @return A list of jobs that are visible to the current users.
   *
   * <p><b>Example Response:</b></p>
   * <pre function="syntax.xml">
   *  &lt;jobs&gt;
   *  &lt;job&gt;
   *  &lt;groupName&gt;admin&lt;/groupName&gt;
   *  &lt;jobId&gt;admin  PentahoSystemVersionCheck 1408369303507&lt;/jobId&gt;
   *  &lt;jobName&gt;PentahoSystemVersionCheck&lt;/jobName&gt;
   *  &lt;jobParams&gt;
   *  &lt;jobParams&gt;
   *  &lt;name&gt;ActionAdapterQuartzJob-ActionUser&lt;/name&gt;
   *  &lt;value&gt;admin&lt;/value&gt;
   *  &lt;/jobParams&gt;
   *  &lt;jobParams&gt;
   *  &lt;name&gt;ActionAdapterQuartzJob-ActionClass&lt;/name&gt;
   *  &lt;value&gt;org.pentaho.platform.scheduler2.versionchecker.VersionCheckerAction&lt;/value&gt;
   *  &lt;/jobParams&gt;
   *  &lt;jobParams&gt;
   *  &lt;name&gt;lineage-id&lt;/name&gt;
   *  &lt;value&gt;1986cc90-cf87-43f6-8924-9d6e443e7d5d&lt;/value&gt;
   *  &lt;/jobParams&gt;
   *  &lt;jobParams&gt;
   *  &lt;name&gt;versionRequestFlags&lt;/name&gt;
   *  &lt;value&gt;0&lt;/value&gt;
   *  &lt;/jobParams&gt;
   *  &lt;/jobParams&gt;
   *  &lt;jobTrigger xsi:type="simpleJobTrigger"&gt;
   *  &lt;duration&gt;-1&lt;/duration&gt;
   *  &lt;startTime&gt;2014-08-18T09:41:43.506-04:00&lt;/startTime&gt;
   *  &lt;repeatCount&gt;-1&lt;/repeatCount&gt;
   *  &lt;repeatInterval&gt;86400&lt;/repeatInterval&gt;
   *  &lt;/jobTrigger&gt;
   *  &lt;lastRun&gt;2014-08-18T11:37:31.412-04:00&lt;/lastRun&gt;
   *  &lt;nextRun&gt;2014-08-19T09:41:43.506-04:00&lt;/nextRun&gt;
   *  &lt;state&gt;NORMAL&lt;/state&gt;
   *  &lt;userName&gt;admin&lt;/userName&gt;
   *  &lt;/job&gt;
   *  &lt;job&gt;
   *  &lt;groupName&gt;admin&lt;/groupName&gt;
   *  &lt;jobId&gt;admin  UpdateAuditData 1408373019115&lt;/jobId&gt;
   *  &lt;jobName&gt;UpdateAuditData&lt;/jobName&gt;
   *  &lt;jobParams&gt;
   *  &lt;jobParams&gt;
   *  &lt;name&gt;autoCreateUniqueFilename&lt;/name&gt;
   *  &lt;value&gt;false&lt;/value&gt;
   *  &lt;/jobParams&gt;
   *  &lt;jobParams&gt;
   *  &lt;name&gt;uiPassParam&lt;/name&gt;
   *  &lt;value&gt;MINUTES&lt;/value&gt;
   *  &lt;/jobParams&gt;
   *  &lt;jobParams&gt;
   *  &lt;name&gt;ActionAdapterQuartzJob-StreamProvider&lt;/name&gt;
   *  &lt;value&gt;input file = /public/pentaho-operations-mart/update_audit_mart_data/UpdateAuditData.xaction:outputFile = /public/pentaho-operations-mart/generated_logs/UpdateAuditData.*&lt;/value&gt;
   *  &lt;/jobParams&gt;
   *  &lt;jobParams&gt;
   *  &lt;name&gt;user_locale&lt;/name&gt;
   *  &lt;value&gt;en_US&lt;/value&gt;
   *  &lt;/jobParams&gt;
   *  &lt;jobParams&gt;
   *  &lt;name&gt;ActionAdapterQuartzJob-ActionUser&lt;/name&gt;
   *  &lt;value&gt;admin&lt;/value&gt;
   *  &lt;/jobParams&gt;
   *  &lt;jobParams&gt;
   *  &lt;name&gt;ActionAdapterQuartzJob-ActionId&lt;/name&gt;
   *  &lt;value&gt;xaction.backgroundExecution&lt;/value&gt;
   *  &lt;/jobParams&gt;
   *  &lt;jobParams&gt;
   *  &lt;name&gt;lineage-id&lt;/name&gt;
   *  &lt;value&gt;1f2402c4-0a70-40e4-b428-0d328f504cb3&lt;/value&gt;
   *  &lt;/jobParams&gt;
   *  &lt;/jobParams&gt;
   *  &lt;jobTrigger xsi:type="simpleJobTrigger"&gt;
   *  &lt;duration&gt;-1&lt;/duration&gt;
   *  &lt;startTime&gt;2014-07-14T12:47:00-04:00&lt;/startTime&gt;
   *  &lt;uiPassParam&gt;MINUTES&lt;/uiPassParam&gt;
   *  &lt;repeatCount&gt;-1&lt;/repeatCount&gt;
   *  &lt;repeatInterval&gt;1800&lt;/repeatInterval&gt;
   *  &lt;/jobTrigger&gt;
   *  &lt;lastRun&gt;2014-08-18T12:47:00-04:00&lt;/lastRun&gt;
   *  &lt;nextRun&gt;2014-08-18T13:17:00-04:00&lt;/nextRun&gt;
   *  &lt;state&gt;NORMAL&lt;/state&gt;
   *  &lt;userName&gt;admin&lt;/userName&gt;
   *  &lt;/job&gt;
   *  &lt;/jobs&gt;
   * </pre>
   */
  @Deprecated
  @GET
  @Path( "/jobs" )
  @Produces( { APPLICATION_JSON, APPLICATION_XML } )
  @Facet( name = "Unsupported" )
  @StatusCodes( {
    @ResponseCode( code = 200, condition = "Jobs retrieved successfully." ),
    @ResponseCode( code = 500, condition = "Error while retrieving jobs." )
  } )
  public List<Job> getJobs( @DefaultValue( "false" ) @QueryParam( "asCronString" ) Boolean asCronString ) {
    try {
      return withLastFailure( withLastSkipped( (List<Job>)(List<?>) schedulerService.getJobs() ) );
    } catch ( SchedulerException e ) {
      throw new RuntimeException( e );
    }
  }

  /**
   * Retrieve the all the scheduled job(s) visible to the current users.
   *
   * <p><b>Example Request:</b><br />
   * GET pentaho/api/scheduler/getJobs
   * </p>
   *
   * @return A list of jobs that are visible to the current users.
   *
   * <p><b>Example Response:</b></p>
   * <pre function="syntax.xml">
   *  &lt;jobs&gt;
   *  &lt;job&gt;
   *  &lt;groupName&gt;admin&lt;/groupName&gt;
   *  &lt;jobId&gt;admin  PentahoSystemVersionCheck 1408369303507&lt;/jobId&gt;
   *  &lt;jobName&gt;PentahoSystemVersionCheck&lt;/jobName&gt;
   *  &lt;jobParams&gt;
   *  &lt;jobParams&gt;
   *  &lt;name&gt;ActionAdapterQuartzJob-ActionUser&lt;/name&gt;
   *  &lt;value&gt;admin&lt;/value&gt;
   *  &lt;/jobParams&gt;
   *  &lt;jobParams&gt;
   *  &lt;name&gt;ActionAdapterQuartzJob-ActionClass&lt;/name&gt;
   *  &lt;value&gt;org.pentaho.platform.scheduler2.versionchecker.VersionCheckerAction&lt;/value&gt;
   *  &lt;/jobParams&gt;
   *  &lt;jobParams&gt;
   *  &lt;name&gt;lineage-id&lt;/name&gt;
   *  &lt;value&gt;1986cc90-cf87-43f6-8924-9d6e443e7d5d&lt;/value&gt;
   *  &lt;/jobParams&gt;
   *  &lt;jobParams&gt;
   *  &lt;name&gt;versionRequestFlags&lt;/name&gt;
   *  &lt;value&gt;0&lt;/value&gt;
   *  &lt;/jobParams&gt;
   *  &lt;/jobParams&gt;
   *  &lt;jobTrigger xsi:type="simpleJobTrigger"&gt;
   *  &lt;duration&gt;-1&lt;/duration&gt;
   *  &lt;startTime&gt;2014-08-18T09:41:43.506-04:00&lt;/startTime&gt;
   *  &lt;repeatCount&gt;-1&lt;/repeatCount&gt;
   *  &lt;repeatInterval&gt;86400&lt;/repeatInterval&gt;
   *  &lt;/jobTrigger&gt;
   *  &lt;lastRun&gt;2014-08-18T11:37:31.412-04:00&lt;/lastRun&gt;
   *  &lt;nextRun&gt;2014-08-19T09:41:43.506-04:00&lt;/nextRun&gt;
   *  &lt;state&gt;NORMAL&lt;/state&gt;
   *  &lt;userName&gt;admin&lt;/userName&gt;
   *  &lt;/job&gt;
   *  &lt;job&gt;
   *  &lt;groupName&gt;admin&lt;/groupName&gt;
   *  &lt;jobId&gt;admin UpdateAuditData 1408373019115&lt;/jobId&gt;
   *  &lt;jobName&gt;UpdateAuditData&lt;/jobName&gt;
   *  &lt;jobParams&gt;
   *  &lt;jobParams&gt;
   *  &lt;name&gt;autoCreateUniqueFilename&lt;/name&gt;
   *  &lt;value&gt;false&lt;/value&gt;
   *  &lt;/jobParams&gt;
   *  &lt;jobParams&gt;
   *  &lt;name&gt;uiPassParam&lt;/name&gt;
   *  &lt;value&gt;MINUTES&lt;/value&gt;
   *  &lt;/jobParams&gt;
   *  &lt;jobParams&gt;
   *  &lt;name&gt;ActionAdapterQuartzJob-StreamProvider&lt;/name&gt;
   *  &lt;value&gt;input file = /public/pentaho-operations-mart/update_audit_mart_data/UpdateAuditData.xaction:outputFile = /public/pentaho-operations-mart/generated_logs/UpdateAuditData.*&lt;/value&gt;
   *  &lt;/jobParams&gt;
   *  &lt;jobParams&gt;
   *  &lt;name&gt;user_locale&lt;/name&gt;
   *  &lt;value&gt;en_US&lt;/value&gt;
   *  &lt;/jobParams&gt;
   *  &lt;jobParams&gt;
   *  &lt;name&gt;ActionAdapterQuartzJob-ActionUser&lt;/name&gt;
   *  &lt;value&gt;admin&lt;/value&gt;
   *  &lt;/jobParams&gt;
   *  &lt;jobParams&gt;
   *  &lt;name&gt;ActionAdapterQuartzJob-ActionId&lt;/name&gt;
   *  &lt;value&gt;xaction.backgroundExecution&lt;/value&gt;
   *  &lt;/jobParams&gt;
   *  &lt;jobParams&gt;
   *  &lt;name&gt;lineage-id&lt;/name&gt;
   *  &lt;value&gt;1f2402c4-0a70-40e4-b428-0d328f504cb3&lt;/value&gt;
   *  &lt;/jobParams&gt;
   *  &lt;/jobParams&gt;
   *  &lt;jobTrigger xsi:type="simpleJobTrigger"&gt;
   *  &lt;duration&gt;-1&lt;/duration&gt;
   *  &lt;startTime&gt;2014-07-14T12:47:00-04:00&lt;/startTime&gt;
   *  &lt;uiPassParam&gt;MINUTES&lt;/uiPassParam&gt;
   *  &lt;repeatCount&gt;-1&lt;/repeatCount&gt;
   *  &lt;repeatInterval&gt;1800&lt;/repeatInterval&gt;
   *  &lt;/jobTrigger&gt;
   *  &lt;lastRun&gt;2014-08-18T12:47:00-04:00&lt;/lastRun&gt;
   *  &lt;nextRun&gt;2014-08-18T13:17:00-04:00&lt;/nextRun&gt;
   *  &lt;state&gt;NORMAL&lt;/state&gt;
   *  &lt;userName&gt;admin&lt;/userName&gt;
   *  &lt;/job&gt;
   *  &lt;/jobs&gt;
   * </pre>
   */
  @GET
  @Path( "/getJobs" )
  @Produces( { APPLICATION_JSON, APPLICATION_XML } )
  @StatusCodes( {
    @ResponseCode( code = 200, condition = "Jobs retrieved successfully." ),
    @ResponseCode( code = 500, condition = "Error while retrieving jobs." ),
  } )
  public List<Job> getAllJobs() {
    try {
      if ( PentahoSystem.get( IAuthorizationPolicy.class ).isAllowed( "org.pentaho.scheduler.manage" ) ) {
        return withLastFailure( withLastSkipped( (List<Job>)(List<?>) schedulerService.getJobs() ) );
      } else {
        throw new PermissionDeniedException();
      }
    } catch ( SchedulerException e ) {
      throw new RuntimeException( e );
    } catch ( PermissionDeniedException e ) {
      throw new RuntimeException( e );
    }
  }

  public List<IJob> getJobsList() {
    try {
      return schedulerService.getJobs();
    } catch ( SchedulerException e ) {
      throw new RuntimeException( e );
    }
  }

  /**
   * Checks whether the current user may schedule a repository file in the platform.
   *
   * <p><b>Example Request:</b><br />
   * GET pentaho/api/scheduler/isScheduleAllowed?id=b5f806b9-9f72-4814-b1e0-aa9e0ece7e1a
   * </p>
   *
   * @param id The repository file ID of the content to checked.
   * @return true or false. true indicates scheduling is allowed and false indicates scheduling is not allowed for
   * the file.
   *
   * <p><b>Example Response:</b></p>
   * <pre function="syntax.xml">
   *  true
   * </pre>
   */
  @GET
  @Path( "/isScheduleAllowed" )
  @Produces( TEXT_PLAIN )
  @StatusCodes( {
    @ResponseCode( code = 200, condition = "Successfully retrieved scheduling ability of repository file." ),
    @ResponseCode( code = 500, condition = "Invalid repository file id." ),
  } )
  public String isScheduleAllowed( @QueryParam( "id" ) String id ) {
    return "" + schedulerService.isScheduleAllowed( id );
  }

  /**
   * Checks whether the current user has authority to schedule any content in the platform.
   *
   * <p><b>Example Request:</b><br />
   * GET pentaho/api/scheduler/canSchedule
   * </p>
   *
   * @return true or false. true indicates scheduling is allowed and false indicates scheduling is not allowed for
   * the user.
   *
   * <p><b>Example Response:</b></p>
   * <pre function="syntax.xml">
   *  true
   * </pre>
   */
  @GET
  @Path( "/canSchedule" )
  @Produces( APPLICATION_JSON )
  @StatusCodes( {
    @ResponseCode( code = 200, condition = "Successful retrieved the scheduling permission." ),
    @ResponseCode( code = 500, condition = "Unable to retrieve the scheduling permission." )
  } )
  public String doGetCanSchedule() {
    return schedulerService.doGetCanSchedule();
  }

  /**
   * Returns the state of the scheduler with the value of RUNNING or PAUSED.
   *
   * <p><b>Example Request:</b><br />
   * GET pentaho/api/scheduler/state
   * </p>
   *
   * @return status of the scheduler as RUNNING or PAUSED.
   *
   * <p><b>Example Response:</b></p>
   * <pre function="syntax.xml">
   *  RUNNING
   * </pre>
   */
  @GET
  @Path( "/state" )
  @Produces( "text/plain" )
  @StatusCodes( {
    @ResponseCode( code = 200, condition = "Successfully retrieved the state of the scheduler." ),
    @ResponseCode( code = 500, condition = "An error occurred when getting the state of the scheduler." )
  } )
  public Response getState() {
    try {
      String state = schedulerService.getState();
      return buildPlainTextOkResponse( state );
    } catch ( SchedulerException e ) {
      throw new RuntimeException( e );
    }
  }

  /**
   * Resume the scheduler from a paused state.
   *
   * <p><b>Example Request:</b><br />
   * POST pentaho/api/scheduler/start
   * </p>
   * <br /><b>POST data:</b>
   * <pre function="syntax.xml">
   *    This POST body does not contain data.
   *  </pre>
   * </p>
   *
   * @return A jax-rs Response object containing the status of the scheduler.
   *
   * <p><b>Example Response:</b></p>
   * <pre function="syntax.xml">
   *  RUNNING
   * </pre>
   */
  @POST
  @Path( "/start" )
  @Produces( "text/plain" )
  @StatusCodes( {
    @ResponseCode( code = 200, condition = "Successfully started the server." ),
    @ResponseCode( code = 403, condition = "The caller is not an administrator." ),
    @ResponseCode( code = 500, condition = "An error occurred when resuming the scheduler." )
  } )
  public Response start() {
    try {
      String status = schedulerService.start();
      return buildPlainTextOkResponse( status );
    } catch ( SchedulerException e ) {
      throw new RuntimeException( e );
    } catch ( SecurityException e ) {
      // CWBA-397
      return buildStatusResponse( FORBIDDEN );
    }
  }

  /**
   * Pause the scheduler from a running state.
   *
   * <p><b>Example Request:</b><br />
   * POST pentaho/api/scheduler/pause
   * </p>
   * <br /><b>POST data:</b>
   * <pre function="syntax.xml">
   *    This POST body does not contain data.
   *  </pre>
   * </p>
   *
   * @return A jax-rs Response object containing the status of the scheduler.
   *
   * <p><b>Example Response:</b></p>
   * <pre function="syntax.xml">
   *  PAUSED
   * </pre>
   */
  @POST
  @Path( "/pause" )
  @Produces( "text/plain" )
  @StatusCodes( {
    @ResponseCode( code = 200, condition = "Successfully paused the server." ),
    @ResponseCode( code = 403, condition = "The caller is not an administrator." ),
    @ResponseCode( code = 500, condition = "An error occurred when pausing the scheduler." )
  } )
  public Response pause() {
    try {
      return buildPlainTextOkResponse( schedulerService.pause() );
    } catch ( SchedulerException e ) {
      throw new RuntimeException( e );
    } catch ( SecurityException e ) {
      // CWBA-397
      return buildStatusResponse( FORBIDDEN );
    }
  }

  /**
   * Shuts down the scheduler.
   *
   * <p><b>Example Request:</b><br />
   * POST pentaho/api/scheduler/shutdown
   * </p>
   * <br /><b>POST data:</b>
   * <pre function="syntax.xml">
   *    This POST body does not contain data.
   *  </pre>
   * </p>
   *
   * @return A jax-rs Response object containing the status of the scheduler.
   *
   * <p><b>Example Response:</b></p>
   * <pre function="syntax.xml">
   *  PAUSED
   * </pre>
   */
  @POST
  @Path( "/shutdown" )
  @Produces( "text/plain" )
  @StatusCodes( {
    @ResponseCode( code = 200, condition = "Successfully shut down the server." ),
    @ResponseCode( code = 403, condition = "The caller is not an administrator." ),
    @ResponseCode( code = 500, condition = "An error occurred when shutting down the scheduler." )
  } )
  public Response shutdown() {
    try {
      return buildPlainTextOkResponse( schedulerService.shutdown() );
    } catch ( SchedulerException e ) {
      throw new RuntimeException( e );
    } catch ( SecurityException e ) {
      // CWBA-397
      return buildStatusResponse( FORBIDDEN );
    }
  }

  /**
   * Checks the state of the selected scheduled job.
   *
   * <p><b>Example Request:</b><br />
   * POST pentaho/api/scheduler/jobState
   * </p>
   * <br /><b>POST data:</b>
   * <pre function="syntax.xml">
   *      &lt;jobRequest&gt;
   *      &lt;jobId&gt;admin  JobName 1410786491777&lt;/jobId&gt;
   *      &lt;/jobRequest&gt;
   *  </pre>
   * </p>
   *
   * @param jobRequest A JobRequest object containing the jobId.
   * @return A jax-rs Response object containing the status of the scheduled job.
   *
   * <p><b>Example Response:</b></p>
   * <pre function="syntax.xml">
   *  NORMAL
   * </pre>
   */
  @POST
  @Path( "/jobState" )
  @Produces( "text/plain" )
  @Consumes( { APPLICATION_XML, APPLICATION_JSON } )
  @StatusCodes( {
    @ResponseCode( code = 200, condition = "Successfully retrieved the state of the requested job." ),
    @ResponseCode( code = 500, condition = "Invalid jobId." )
  } )
  public Response getJobState( JobRequest jobRequest ) {
    try {
      return buildPlainTextOkResponse( schedulerService.getJobState( jobRequest ).name() );
    } catch ( UnsupportedOperationException e ) {
      return buildPlainTextStatusResponse( UNAUTHORIZED );
    } catch ( SchedulerException e ) {
      throw new RuntimeException( e );
    }
  }

  /**
   * Pause the specified scheduled job.
   *
   * <p><b>Example Request:</b><br />
   * POST pentaho/api/scheduler/pauseJob
   * </p>
   * <br /><b>POST data:</b>
   * <pre function="syntax.xml">
   *    &lt;jobRequest&gt;
   *    &lt;jobId&gt;admin  JobName 1410786491777&lt;/jobId&gt;
   *    &lt;/jobRequest&gt;
   *  </pre>
   * </p>
   *
   * @param jobRequest A JobRequest object containing the jobId.
   * @return A jax-rs Response object containing the status of the scheduled job.
   *
   * <p><b>Example Response:</b></p>
   * <pre function="syntax.xml">
   *  PAUSED
   * </pre>
   */
  @POST
  @Path( "/pauseJob" )
  @Produces( "text/plain" )
  @Consumes( { APPLICATION_XML, APPLICATION_JSON } )
  @StatusCodes( {
    @ResponseCode( code = 200, condition = "Successfully paused the job." ),
    @ResponseCode( code = 500, condition = "Invalid jobId." )
  } )
  public Response pauseJob( JobRequest jobRequest ) {
    try {
      JobState state = schedulerService.pauseJob( jobRequest.getJobId() );
      // not there, or not the caller's (owner or administrator only)
      return state == null ? buildStatusResponse( Status.NOT_FOUND ) : buildPlainTextOkResponse( state.name() );
    } catch ( SchedulerException e ) {
      throw new RuntimeException( e );
    }
  }

  public void pauseJob( IJobRequest jobRequest ) {
    try {
      schedulerService.pauseJob( jobRequest.getJobId() );
    } catch ( SchedulerException e ) {
      throw new RuntimeException( e );
    }
  }

  /**
   * Resume the specified scheduled job.
   *
   * <p><b>Example Request:</b><br />
   * POST pentaho/api/scheduler/resumeJob
   * </p>
   * <br /><b>POST data:</b>
   * <pre function="syntax.xml">
   *    &lt;jobRequest&gt;
   *    &lt;jobId&gt;admin  JobName 1410786491777&lt;/jobId&gt;
   *    &lt;/jobRequest&gt;
   *  </pre>
   * </p>
   *
   * @param jobRequest A JobRequest object containing the jobId.
   * @return A jax-rs Response object containing the status of the scheduled job.
   *
   * <p><b>Example Response:</b></p>
   * <pre function="syntax.xml">
   * NORMAL
   * </pre>
   */
  @POST
  @Path( "/resumeJob" )
  @Produces( "text/plain" )
  @Consumes( { APPLICATION_XML, APPLICATION_JSON } )
  @StatusCodes( {
    @ResponseCode( code = 200, condition = "Successfully resumed the job." ),
    @ResponseCode( code = 500, condition = "Invalid jobId." )
  } )
  public Response resumeJob( JobRequest jobRequest ) {
    try {
      JobState state = schedulerService.resumeJob( jobRequest.getJobId() );
      // not there, or not the caller's (owner or administrator only)
      return state == null ? buildStatusResponse( Status.NOT_FOUND ) : buildPlainTextOkResponse( state.name() );
    } catch ( SchedulerException e ) {
      throw new RuntimeException( e );
    }
  }

  /**
   * Delete the specified scheduled job from the platform.
   *
   * <p><b>Example Request:</b><br />
   * DELETE pentaho/api/scheduler/removeJob
   * </p>
   * <br /><b>DELETE data:</b>
   * <pre function="syntax.xml">
   *    &lt;jobRequest&gt;
   *    &lt;jobId&gt;admin  BlockoutAction 1410786491503&lt;/jobId&gt;
   *    &lt;/jobRequest&gt;
   *  </pre>
   * </p>
   *
   * @param jobRequest A JobRequest object containing the jobId.
   * @return A jax-rs Response object containing the status of the scheduled job.
   *
   * <p><b>Example Response:</b></p>
   * <pre function="syntax.xml">
   *  REMOVED
   * </pre>
   */
  @Deprecated
  @DELETE
  @Path( "/removeJob" )
  @Produces( "text/plain" )
  @Consumes( { APPLICATION_XML, APPLICATION_JSON } )
  @StatusCodes( {
    @ResponseCode( code = 200, condition = "Successfully removed the job." ),
    @ResponseCode( code = 500, condition = "Invalid jobId." )
  } )
  public Response removeJob( JobRequest jobRequest ) {
    return deleteJob( jobRequest );
  }

  public void removeJob( IJobRequest jobRequest ) {
    deleteJob( (JobRequest) jobRequest );
  }

  /**
   * Delete the specified scheduled job from the platform.
   *
   * <p><b>Example Request:</b><br />
   * PUT pentaho/api/scheduler/removeJob
   * </p>
   * <br /><b>PUT data:</b>
   * <pre function="syntax.xml">
   *    &lt;jobRequest&gt;
   *    &lt;jobId&gt;admin  BlockoutAction 1410786491503&lt;/jobId&gt;
   *    &lt;/jobRequest&gt;
   *  </pre>
   * </p>
   *
   * @param jobRequest A JobRequest object containing the jobId.
   * @return A jax-rs Response object containing the status of the scheduled job.
   *
   * <p><b>Example Response:</b></p>
   * <pre function="syntax.xml">
   *  REMOVED
   * </pre>
   */
  @PUT
  @Path( "/removeJob" )
  @Produces( "text/plain" )
  @Consumes( { APPLICATION_XML, APPLICATION_JSON } )
  @StatusCodes( {
    @ResponseCode( code = 200, condition = "Successfully removed the job." ),
    @ResponseCode( code = 500, condition = "Invalid jobId." )
  } )
  public Response deleteJob( JobRequest jobRequest ) {
    try {
      if ( schedulerService.removeJob( jobRequest.getJobId() ) ) {
        return buildPlainTextOkResponse( "REMOVED" );
      }
      // not there, or not the caller's (owner or administrator only)
      return buildStatusResponse( Status.NOT_FOUND );
    } catch ( SchedulerException e ) {
      throw new RuntimeException( e );
    }
  }

  /**
   * Return the information for a specified job.
   *
   * <p><b>Example Request:</b><br />
   * GET pentaho/api/scheduler/jobinfo?jobId=admin%09JobName%091410786491777
   * </p>
   *
   * @param jobId        The jobId of the job for which we are requesting information.
   * @param asCronString Cron string (Unused)
   * @return A Job object containing the info for the specified job.
   *
   * <p><b>Example Response:</b></p>
   * <pre function="syntax.xml">
   *  &lt;?xml version=&quot;1.0&quot; encoding=&quot;UTF-8&quot; standalone=&quot;yes&quot;?&gt;&lt;job&gt;&lt;jobId&gt;admin JobName 1410786491777&lt;/jobId&gt;&lt;jobName&gt;JobName&lt;/jobName&gt;&lt;jobParams&gt;&lt;jobParams&gt;&lt;name&gt;uiPassParam&lt;/name&gt;&lt;value&gt;MINUTES&lt;/value&gt;&lt;/jobParams&gt;&lt;jobParams&gt;&lt;name&gt;ActionAdapterQuartzJob-StreamProvider&lt;/name&gt;&lt;value&gt;input file = /public/Steel Wheels/Top Customers (report).prpt:outputFile = /home/admin/JobName.*&lt;/value&gt;&lt;/jobParams&gt;&lt;jobParams&gt;&lt;name&gt;user_locale&lt;/name&gt;&lt;value&gt;en_US&lt;/value&gt;&lt;/jobParams&gt;&lt;jobParams&gt;&lt;name&gt;ActionAdapterQuartzJob-ActionUser&lt;/name&gt;&lt;value&gt;admin&lt;/value&gt;&lt;/jobParams&gt;&lt;jobParams&gt;&lt;name&gt;ActionAdapterQuartzJob-ActionId&lt;/name&gt;&lt;value&gt;prpt.backgroundExecution&lt;/value&gt;&lt;/jobParams&gt;&lt;jobParams&gt;&lt;name&gt;ParameterName&lt;/name&gt;&lt;value&gt;false&lt;/value&gt;&lt;/jobParams&gt;&lt;jobParams&gt;&lt;name&gt;lineage-id&lt;/name&gt;&lt;value&gt;5212a120-3294-49e8-9c5d-c755b9766c43&lt;/value&gt;&lt;/jobParams&gt;&lt;/jobParams&gt;&lt;jobTrigger xmlns:xsi=&quot;http://www.w3.org/2001/XMLSchema-instance&quot; xsi:type=&quot;simpleJobTrigger&quot;&gt;&lt;duration&gt;-1&lt;/duration&gt;&lt;startTime&gt;2014-08-14T11:46:00-04:00&lt;/startTime&gt;&lt;uiPassParam&gt;MINUTES&lt;/uiPassParam&gt;&lt;repeatCount&gt;-1&lt;/repeatCount&gt;&lt;repeatInterval&gt;1800&lt;/repeatInterval&gt;&lt;/jobTrigger&gt;&lt;nextRun&gt;2014-08-14T11:46:00-04:00&lt;/nextRun&gt;&lt;state&gt;NORMAL&lt;/state&gt;&lt;userName&gt;admin&lt;/userName&gt;&lt;/job&gt;
   * </pre>
   */
  @GET
  @Path( "/jobinfo" )
  @Produces( { APPLICATION_JSON, APPLICATION_XML } )
  @StatusCodes( {
    @ResponseCode( code = 200, condition = "Successfully retrieved the information for the requested job." ),
    @ResponseCode( code = 204, condition = "jobId is valid, but the job is either finished or does not exists." ),
    @ResponseCode( code = 500, condition = "Internal error or invalid jobId." )
  } )
  public Response getJob( @QueryParam( "jobId" ) String jobId,
                          @DefaultValue( "false" ) @QueryParam( "asCronString" ) String asCronString ) {
    try {
      if ( schedulerService.getJobInfo( jobId ) == null ) {
        return buildStatusResponse( Status.NO_CONTENT );
      }
      return buildOkResponse( schedulerService.getJobInfo( jobId ) );
    } catch ( SchedulerException e ) {
      throw new RuntimeException( e );
    }
  }

  @Deprecated
  @GET
  @Path( "/jobinfotest" )
  @Produces( { APPLICATION_JSON } )
  @Facet( name = "Unsupported" )
  public JobScheduleRequest getJobInfo() {
    return schedulerService.getJobInfo();
  }

  /**
   * @return list of Job
   * @deprecated Method is deprecated as the name getBlockoutJobs is preferred over getJobs
   * <p>
   * Retrieves all blockout jobs in the system
   */
  @Deprecated
  @Facet( name = "Unsupported" )
  public List<Job> getJobs() {
    return getBlockoutJobs();
  }


  /**
   * Get all the blockout jobs in the system.
   *
   * <p><b>Example Request:</b><br />
   * GET pentaho/api/scheduler/blockout/blockoutjobs
   * </p>
   *
   * @return A Response object that contains a list of blockout jobs.
   *
   * <p><b>Example Response:</b></p>
   * <pre function="syntax.xml">
   *  &lt;jobs&gt;
   *  &lt;job&gt;
   *  &lt;groupName&gt;admin&lt;/groupName&gt;
   *  &lt;jobId&gt;admin  BlockoutAction  1408457558636&lt;/jobId&gt;
   *  &lt;jobName&gt;BlockoutAction&lt;/jobName&gt;
   *  &lt;jobParams&gt;
   *  &lt;jobParams&gt;
   *  &lt;name&gt;TIME_ZONE_PARAM&lt;/name&gt;
   *  &lt;value&gt;America/New_York&lt;/value&gt;
   *  &lt;/jobParams&gt;
   *  &lt;jobParams&gt;
   *  &lt;name&gt;DURATION_PARAM&lt;/name&gt;
   *  &lt;value&gt;10080000&lt;/value&gt;
   *  &lt;/jobParams&gt;
   *  &lt;jobParams&gt;
   *  &lt;name&gt;uiPassParam&lt;/name&gt;
   *  &lt;value&gt;DAILY&lt;/value&gt;
   *  &lt;/jobParams&gt;
   *  &lt;jobParams&gt;
   *  &lt;name&gt;user_locale&lt;/name&gt;
   *  &lt;value&gt;en_US&lt;/value&gt;
   *  &lt;/jobParams&gt;
   *  &lt;jobParams&gt;
   *  &lt;name&gt;ActionAdapterQuartzJob-ActionUser&lt;/name&gt;
   *  &lt;value&gt;admin&lt;/value&gt;
   *  &lt;/jobParams&gt;
   *  &lt;jobParams&gt;
   *  &lt;name&gt;ActionAdapterQuartzJob-ActionClass&lt;/name&gt;
   *  &lt;value&gt;org.pentaho.platform.scheduler2.blockout.BlockoutAction&lt;/value&gt;
   *  &lt;/jobParams&gt;
   *  &lt;jobParams&gt;
   *  &lt;name&gt;lineage-id&lt;/name&gt;
   *  &lt;value&gt;0989726c-3247-4864-bc79-8e2a1dc60c58&lt;/value&gt;
   *  &lt;/jobParams&gt;
   *  &lt;/jobParams&gt;
   *  &lt;jobTrigger xsi:type="complexJobTrigger"&gt;
   *  &lt;cronString&gt;0 12 10 ? * 2,3,4,5,6 *&lt;/cronString&gt;
   *  &lt;duration&gt;10080000&lt;/duration&gt;
   *  &lt;startTime&gt;2014-08-19T10:12:00-04:00&lt;/startTime&gt;
   *  &lt;uiPassParam&gt;DAILY&lt;/uiPassParam&gt;
   *  &lt;dayOfMonthRecurrences /&gt;
   *  &lt;dayOfWeekRecurrences&gt;
   *  &lt;recurrenceList&gt;
   *  &lt;values&gt;2&lt;/values&gt;
   *  &lt;values&gt;3&lt;/values&gt;
   *  &lt;values&gt;4&lt;/values&gt;
   *  &lt;values&gt;5&lt;/values&gt;
   *  &lt;values&gt;6&lt;/values&gt;
   *  &lt;/recurrenceList&gt;
   *  &lt;/dayOfWeekRecurrences&gt;
   *  &lt;hourlyRecurrences&gt;
   *  &lt;recurrenceList&gt;
   *  &lt;values&gt;10&lt;/values&gt;
   *  &lt;/recurrenceList&gt;
   *  &lt;/hourlyRecurrences&gt;
   *  &lt;minuteRecurrences&gt;
   *  &lt;recurrenceList&gt;
   *  &lt;values&gt;12&lt;/values&gt;
   *  &lt;/recurrenceList&gt;
   *  &lt;/minuteRecurrences&gt;
   *  &lt;monthlyRecurrences /&gt;
   *  &lt;secondRecurrences&gt;
   *  &lt;recurrenceList&gt;
   *  &lt;values&gt;0&lt;/values&gt;
   *  &lt;/recurrenceList&gt;
   *  &lt;/secondRecurrences&gt;
   *  &lt;yearlyRecurrences /&gt;
   *  &lt;/jobTrigger&gt;
   *  &lt;nextRun&gt;2014-08-20T10:12:00-04:00&lt;/nextRun&gt;
   *  &lt;state&gt;NORMAL&lt;/state&gt;
   *  &lt;userName&gt;admin&lt;/userName&gt;
   *  &lt;/job&gt;
   *  &lt;/jobs&gt;
   * </pre>
   */
  @GET
  @Path( "/blockout/blockoutjobs" )
  @Produces( { APPLICATION_JSON, APPLICATION_XML } )
  @StatusCodes( {
    @ResponseCode( code = 200, condition = "Successfully retrieved blockout jobs." ),
  } )
  public List<Job> getBlockoutJobs() {
    try {
      if ( PentahoSystem.get( IAuthorizationPolicy.class ).isAllowed( "org.pentaho.scheduler.manage" ) ) {
        return (List<Job>) (List<?>) schedulerService.getBlockOutJobs();
      } else {
        throw new PermissionDeniedException();
      }
    } catch ( PermissionDeniedException e ) {
      throw new RuntimeException( e );
    }
  }


  /**
   * Checks if there are blockouts in the system.
   *
   * <p><b>Example Request:</b><br />
   * GET pentaho/api/scheduler/blockout/hasblockouts
   * </p>
   *
   * @return true or false whether there are blackouts or not.
   *
   * <p><b>Example Response:</b></p>
   * <pre function="syntax.xml">
   *  true
   * </pre>
   */
  @GET
  @Path( "/blockout/hasblockouts" )
  @Produces( { TEXT_PLAIN } )
  @StatusCodes( {
    @ResponseCode( code = 200, condition = "Successfully determined whether or not the system contains blockouts." ),
  } )
  public Response hasBlockouts() {
    Boolean hasBlockouts = schedulerService.hasBlockouts();
    return buildOkResponse( hasBlockouts.toString() );
  }

  /**
   * Creates a new blockout for scheduled jobs.
   *
   * <p><b>Example Request:</b><br />
   * POST pentaho/api/scheduler/blockout/add
   * </p>
   * <br /><b>POST data:</b>
   * <pre function="syntax.xml">
   *    &lt;jobScheduleRequest&gt;
   *    &lt;jobName&gt;DAILY-1820438815:admin:7740000&lt;/jobName&gt;
   *    &lt;complexJobTrigger&gt;
   *    &lt;uiPassParam&gt;DAILY&lt;/uiPassParam&gt;
   *    &lt;daysOfWeek&gt;1&lt;/daysOfWeek&gt;
   *    &lt;daysOfWeek&gt;2&lt;/daysOfWeek&gt;
   *    &lt;daysOfWeek&gt;3&lt;/daysOfWeek&gt;
   *    &lt;daysOfWeek&gt;4&lt;/daysOfWeek&gt;
   *    &lt;daysOfWeek&gt;5&lt;/daysOfWeek&gt;
   *    &lt;startTime&gt;2014-08-19T10:51:00.000-04:00&lt;/startTime&gt;
   *    &lt;endTime /&gt;
   *    &lt;/complexJobTrigger&gt;
   *    &lt;inputFile&gt;&lt;/inputFile&gt;
   *    &lt;outputFile&gt;&lt;/outputFile&gt;
   *    &lt;duration&gt;7740000&lt;/duration&gt;
   *    &lt;timeZone&gt;America/New_York&lt;/timeZone&gt;
   *    &lt;/jobScheduleRequest&gt;
   *  </pre>
   * </p>
   *
   * @param jobScheduleRequest A JobScheduleRequest object defining the blockout job.
   * @return A Response object which contains the ID of the blockout which was created.
   *
   * <p><b>Example Response:</b></p>
   * <pre function="syntax.xml">
   * admin BlockoutAction 1410786491209
   * </pre>
   */
  @POST
  @Path( "/blockout/add" )
  @Consumes( { APPLICATION_JSON, APPLICATION_XML } )
  @StatusCodes( {
    @ResponseCode( code = 200, condition = "Successful operation." ),
    @ResponseCode( code = 401, condition = "User is not authorized to create blockout." )
  } )
  public Response addBlockout( JobScheduleRequest jobScheduleRequest ) {
    try {
      return buildPlainTextOkResponse( schedulerService.addBlockout( jobScheduleRequest ).getJobId() );
    } catch ( IOException | SchedulerException | IllegalAccessException e ) {
      return buildStatusResponse( UNAUTHORIZED );
    }
  }

  /**
   * Update an existing blockout.
   *
   * <p><b>Example Request:</b><br />
   * POST pentaho/api/scheduler/blockout/update?jobid=admin%09BlockoutAction%091410786491209
   * </p>
   * <br /><b>POST data:</b>
   * <pre function="syntax.xml">
   *    &lt;jobScheduleRequest&gt;
   *    &lt;jobName&gt;DAILY-1820438815:admin:7740000&lt;/jobName&gt;
   *    &lt;complexJobTrigger&gt;
   *    &lt;uiPassParam&gt;DAILY&lt;/uiPassParam&gt;
   *    &lt;daysOfWeek&gt;1&lt;/daysOfWeek&gt;
   *    &lt;daysOfWeek&gt;2&lt;/daysOfWeek&gt;
   *    &lt;daysOfWeek&gt;3&lt;/daysOfWeek&gt;
   *    &lt;daysOfWeek&gt;4&lt;/daysOfWeek&gt;
   *    &lt;daysOfWeek&gt;5&lt;/daysOfWeek&gt;
   *    &lt;startTime&gt;2012-01-12T10:51:00.000-04:00&lt;/startTime&gt;
   *    &lt;endTime /&gt;
   *    &lt;/complexJobTrigger&gt;
   *    &lt;inputFile&gt;&lt;/inputFile&gt;
   *    &lt;outputFile&gt;&lt;/outputFile&gt;
   *    &lt;duration&gt;7740000&lt;/duration&gt;
   *    &lt;timeZone&gt;America/New_York&lt;/timeZone&gt;
   *    &lt;/jobScheduleRequest&gt;
   *  </pre>
   * </p>
   *
   * @param jobId              The jobId of the blockout we are editing.
   * @param jobScheduleRequest The payload containing the definition of the blockout.
   * @return A Response object which contains the ID of the blockout which was created.
   *
   * <p><b>Example Response:</b></p>
   * <pre function="syntax.xml">
   * admin BlockoutAction 1410786491503
   * </pre>
   */
  @POST
  @Path( "/blockout/update" )
  @Consumes( { APPLICATION_JSON, APPLICATION_XML } )
  @StatusCodes( {
    @ResponseCode( code = 200, condition = "Successful operation." ),
    @ResponseCode( code = 401, condition = "User is not authorized to update blockout." )
  } )
  public Response updateBlockout( @QueryParam( "jobid" ) String jobId, JobScheduleRequest jobScheduleRequest ) {
    try {
      return buildPlainTextOkResponse( schedulerService.updateBlockout( jobId, jobScheduleRequest ).getJobId() );
    } catch ( IOException | SchedulerException | IllegalAccessException e ) {
      return buildStatusResponse( Status.UNAUTHORIZED );
    }
  }

  /**
   * Checks if the selected blockout schedule will be fired.
   *
   * <p><b>Example Request:</b><br />
   * POST pentaho/api/scheduler/blockout/willFire
   * </p>
   * <br /><b>POST data:</b>
   * <pre function="syntax.xml">
   *    &lt;jobScheduleRequest&gt;
   *    &lt;jobName&gt;DAILY-1820438815:admin:7740000&lt;/jobName&gt;
   *    &lt;complexJobTrigger&gt;
   *    &lt;uiPassParam&gt;DAILY&lt;/uiPassParam&gt;
   *    &lt;daysOfWeek&gt;1&lt;/daysOfWeek&gt;
   *    &lt;daysOfWeek&gt;2&lt;/daysOfWeek&gt;
   *    &lt;daysOfWeek&gt;3&lt;/daysOfWeek&gt;
   *    &lt;daysOfWeek&gt;4&lt;/daysOfWeek&gt;
   *    &lt;daysOfWeek&gt;5&lt;/daysOfWeek&gt;
   *    &lt;startTime&gt;2014-08-19T10:51:00.000-04:00&lt;/startTime&gt;
   *    &lt;endTime /&gt;
   *    &lt;/complexJobTrigger&gt;
   *    &lt;inputFile&gt;&lt;/inputFile&gt;
   *    &lt;outputFile&gt;&lt;/outputFile&gt;
   *    &lt;duration&gt;7740000&lt;/duration&gt;
   *    &lt;timeZone&gt;America/New_York&lt;/timeZone&gt;
   *    &lt;/jobScheduleRequest&gt;
   *  </pre>
   * </p>
   *
   * @param jobScheduleRequest The payload containing the definition of the blockout.
   * @return true or false indicating whether or not the blockout will fire.
   *
   * <p><b>Example Response:</b></p>
   * <pre function="syntax.xml">
   *  false
   * </pre>
   */
  @POST
  @Path( "/blockout/willFire" )
  @Consumes( { APPLICATION_JSON, APPLICATION_XML } )
  @Produces( { TEXT_PLAIN } )
  @StatusCodes( {
    @ResponseCode( code = 200, condition = "Successful operation." ),
    @ResponseCode( code = 500, condition = "An error occurred while determining blockouts being fired." )
  } )
  public Response blockoutWillFire( JobScheduleRequest jobScheduleRequest ) {
    Boolean willFire;
    try {
      willFire = schedulerService.willFire( convertScheduleRequestToJobTrigger( jobScheduleRequest ) );
    } catch ( UnifiedRepositoryException | SchedulerException e ) {
      return buildServerErrorResponse( e );
    }
    return buildOkResponse( willFire.toString() );
  }

  /**
   * Checks if the selected blockout schedule should be fired now.
   *
   * <p><b>Example Request:</b><br />
   * GET pentaho/api/scheduler/blockout/shouldFireNow
   * </p>
   *
   * @return true or false whether or not the blockout should fire now.
   *
   * <p><b>Example Response:</b></p>
   * <pre function="syntax.xml">
   *  true
   * </pre>
   */
  @GET
  @Path( "/blockout/shouldFireNow" )
  @Produces( { TEXT_PLAIN } )
  @StatusCodes( {
    @ResponseCode( code = 200, condition = "Successful operation." )
  } )
  public Response shouldFireNow() {
    Boolean result = schedulerService.shouldFireNow();
    return buildOkResponse( result.toString() );
  }


  /**
   * Check the status of the selected blockout schedule.
   *
   * <p><b>Example Request:</b><br />
   * POST pentaho/api/scheduler/blockout/blockstatus
   * </p>
   * <br /><b>POST data:</b>
   * <pre function="syntax.xml">
   *    &lt;jobScheduleRequest&gt;
   *    &lt;jobName&gt;DAILY-1820438815:admin:7740000&lt;/jobName&gt;
   *    &lt;complexJobTrigger&gt;
   *    &lt;uiPassParam&gt;DAILY&lt;/uiPassParam&gt;
   *    &lt;daysOfWeek&gt;1&lt;/daysOfWeek&gt;
   *    &lt;daysOfWeek&gt;2&lt;/daysOfWeek&gt;
   *    &lt;daysOfWeek&gt;3&lt;/daysOfWeek&gt;
   *    &lt;daysOfWeek&gt;4&lt;/daysOfWeek&gt;
   *    &lt;daysOfWeek&gt;5&lt;/daysOfWeek&gt;
   *    &lt;startTime&gt;2014-08-19T10:51:00.000-04:00&lt;/startTime&gt;
   *    &lt;endTime /&gt;
   *    &lt;/complexJobTrigger&gt;
   *    &lt;inputFile&gt;&lt;/inputFile&gt;
   *    &lt;outputFile&gt;&lt;/outputFile&gt;
   *    &lt;duration&gt;7740000&lt;/duration&gt;
   *    &lt;timeZone&gt;America/New_York&lt;/timeZone&gt;
   *    &lt;/jobScheduleRequest&gt;
   *  </pre>
   * </p>
   *
   * @param jobScheduleRequest The payload containing the definition of the blockout.
   * @return A Response object which contains a BlockStatusProxy which contains totallyBlocked and partiallyBlocked
   * flags.
   *
   * <p><b>Example Response:</b></p>
   * <pre function="syntax.xml">
   *  &lt;blockStatusProxy&gt;
   *  &lt;partiallyBlocked&gt;true&lt;/partiallyBlocked&gt;
   *  &lt;totallyBlocked&gt;true&lt;/totallyBlocked&gt;
   *  &lt;/blockStatusProxy&gt;
   * </pre>
   */
  @POST
  @Path( "/blockout/blockstatus" )
  @Consumes( { APPLICATION_JSON, APPLICATION_XML } )
  @Produces( { APPLICATION_JSON, APPLICATION_XML } )
  @StatusCodes( {
    @ResponseCode( code = 200, condition = "Successfully got the blockout status." ),
    @ResponseCode( code = 401, condition = "User is not authorized to get the blockout status." )
  } )
  public Response getBlockStatus( JobScheduleRequest jobScheduleRequest ) {
    try {
      BlockStatusProxy blockStatusProxy = schedulerService.getBlockStatus( jobScheduleRequest );
      return buildOkResponse( blockStatusProxy );
    } catch ( SchedulerException e ) {
      return buildStatusResponse( Status.UNAUTHORIZED );
    }
  }

  /**
   * Retrieve the list of execute content by lineage id.
   *
   * <p><b>Example Request:</b><br />
   * GET pentaho/api/scheduler/generatedContentForSchedule?lineageId=:public:Steel%20Wheels:Inventory%20List%20
   * (report).prpt
   * </p>
   *
   * @param lineageId the path for the file.
   * @return A list of RepositoryFileDto objects.
   *
   * <p><b>Example Response:</b></p>
   * <pre function="syntax.xml">
   *  &lt;List&gt;
   *  &lt;repositoryFileDto&gt;
   *  &lt;createdDate&gt;1402911997019&lt;/createdDate&gt;
   *  &lt;fileSize&gt;3461&lt;/fileSize&gt;
   *  &lt;folder&gt;false&lt;/folder&gt;
   *  &lt;hidden&gt;false&lt;/hidden&gt;
   *  &lt;id&gt;ff11ac89-7eda-4c03-aab1-e27f9048fd38&lt;/id&gt;
   *  &lt;lastModifiedDate&gt;1406647160536&lt;/lastModifiedDate&gt;
   *  &lt;locale&gt;en&lt;/locale&gt;
   *  &lt;localePropertiesMapEntries&gt;
   *  &lt;localeMapDto&gt;
   *  &lt;locale&gt;default&lt;/locale&gt;
   *  &lt;properties&gt;
   *  &lt;stringKeyStringValueDto&gt;
   *  &lt;key&gt;file.title&lt;/key&gt;
   *  &lt;value&gt;myFile&lt;/value&gt;
   *  &lt;/stringKeyStringValueDto&gt;
   *  &lt;stringKeyStringValueDto&gt;
   *  &lt;key&gt;jcr:primaryType&lt;/key&gt;
   *  &lt;value&gt;nt:unstructured&lt;/value&gt;
   *  &lt;/stringKeyStringValueDto&gt;
   *  &lt;stringKeyStringValueDto&gt;
   *  &lt;key&gt;title&lt;/key&gt;
   *  &lt;value&gt;myFile&lt;/value&gt;
   *  &lt;/stringKeyStringValueDto&gt;
   *  &lt;stringKeyStringValueDto&gt;
   *  &lt;key&gt;file.description&lt;/key&gt;
   *  &lt;value&gt;myFile Description&lt;/value&gt;
   *  &lt;/stringKeyStringValueDto&gt;
   *  &lt;/properties&gt;
   *  &lt;/localeMapDto&gt;
   *  &lt;/localePropertiesMapEntries&gt;
   *  &lt;locked&gt;false&lt;/locked&gt;
   *  &lt;name&gt;myFile.prpt&lt;/name&gt;&lt;/name&gt;
   *  &lt;originalParentFolderPath&gt;/public/admin&lt;/originalParentFolderPath&gt;
   *  &lt;ownerType&gt;-1&lt;/ownerType&gt;
   *  &lt;path&gt;/public/admin/ff11ac89-7eda-4c03-aab1-e27f9048fd38&lt;/path&gt;
   *  &lt;title&gt;myFile&lt;/title&gt;
   *  &lt;versionId&gt;1.9&lt;/versionId&gt;
   *  &lt;versioned&gt;true&lt;/versioned&gt;
   *  &lt;/repositoryFileAclDto&gt;
   *  &lt;/List&gt;
   * </pre>
   */
  @GET
  @Path( "/generatedContentForSchedule" )
  @Produces( { APPLICATION_XML, APPLICATION_JSON } )
  @StatusCodes( {
    @ResponseCode( code = 200, condition = "Successfully got the generated content for schedule" )
  } )
  public List<RepositoryFileDto> doGetGeneratedContentForSchedule( @QueryParam( "lineageId" ) String lineageId ) {
    List<RepositoryFileDto> repositoryFileDtoList = new ArrayList<RepositoryFileDto>();
    try {
      repositoryFileDtoList = schedulerService.doGetGeneratedContentForSchedule( lineageId );
    } catch ( FileNotFoundException e ) {
      //return the empty list
    } catch ( Throwable t ) {
      logger
        .error( Messages.getInstance().getString( "FileResource.GENERATED_CONTENT_FOR_USER_FAILED", lineageId ), t );
    }
    return repositoryFileDtoList;
  }

  // ---------------------------------------------------------------------------------------------------------------
  // CWBA-608: a schedule store several servers share. Older servers answer 404 for these paths.

  /** The shared store's status, or {@code null} when this server's store isn't shared. */
  protected SharedStoreStatus sharedStoreStatus() {
    IScheduler scheduler = schedulerService.getScheduler();
    return scheduler instanceof QuartzScheduler ? ( (QuartzScheduler) scheduler ).getSharedStoreStatus() : null;
  }

  protected RunJournal runJournal() {
    IScheduler scheduler = schedulerService.getScheduler();
    return scheduler instanceof QuartzScheduler ? ( (QuartzScheduler) scheduler ).getRunJournal() : null;
  }

  protected boolean canAdministerSecurity() {
    IAuthorizationPolicy policy = PentahoSystem.get( IAuthorizationPolicy.class );
    return policy != null && policy.isAllowed( AdministerSecurityAction.NAME );
  }

  /** Sets each job's latest skipped due time, from one query; jobs are returned unchanged when that fails. */
  protected List<Job> withLastSkipped( List<Job> jobs ) {
    SharedStoreStatus status = sharedStoreStatus();
    if ( status == null || jobs == null || jobs.isEmpty() ) {
      return jobs;
    }
    try {
      Map<JobKey, Map<String, Object>> last = status.lastSkipped();
      for ( Job job : jobs ) {
        Map<String, Object> l = last.get( new JobKey( job.getJobId(), job.getUserName() ) );
        if ( l != null ) {
          job.setLastSkipped( new LastSkipped( (String) l.get( "kind" ), (Long) l.get( "at" ) ) );
        }
      }
    } catch ( Exception e ) {
      logger.warn( "Couldn't read the schedules' skipped runs: " + e.getMessage() );
    }
    return jobs;
  }

  // ---------------------------------------------------------------------------------------------------------------
  // CWBA-504: a schedule's failed last run, and why. Older servers answer 404 for these paths.

  /** Where failed runs are kept, or {@code null} when this server's schedule store isn't a database. */
  protected LastRunFailures lastRunFailures() {
    IScheduler scheduler = schedulerService.getScheduler();
    return scheduler instanceof QuartzScheduler ? ( (QuartzScheduler) scheduler ).getLastRunFailures() : null;
  }

  protected String callerName() {
    return PentahoSessionHolder.getSession() == null ? null : PentahoSessionHolder.getSession().getName();
  }

  /** CWBA-1023: a copy of a history with every run's reason and code taken out. */
  @SuppressWarnings( "unchecked" )
  static Map<String, Object> withoutReasons( Map<String, Object> body ) {
    Object events = body == null ? null : body.get( "events" );
    if ( !( events instanceof List ) ) {
      return body;
    }
    List<Object> kept = new ArrayList<>();
    for ( Object e : (List<Object>) events ) {
      if ( e instanceof Map ) {
        Map<String, Object> copy = new LinkedHashMap<>( (Map<String, Object>) e );
        copy.remove( "reason" );
        copy.remove( "reasonCode" );
        kept.add( copy );
      } else {
        kept.add( e );
      }
    }
    Map<String, Object> out = new LinkedHashMap<>( body );
    out.put( "events", kept );
    return out;
  }

  /** Whether the caller may read why a run of this owner's schedule failed: the owner, and administrators. */
  protected boolean mayReadReason( String owner, String caller, boolean admin ) {
    return admin || ( caller != null && caller.equals( owner ) );
  }

  /**
   * Sets each job's failed last run, from one query. Everyone who sees the schedule sees that it failed and when; only
   * its owner and administrators see why. Jobs are returned unchanged when that fails.
   */
  protected List<Job> withLastFailure( List<Job> jobs ) {
    LastRunFailures failures = lastRunFailures();
    if ( failures == null || jobs == null || jobs.isEmpty() ) {
      return jobs;
    }
    try {
      Map<JobKey, LastRunFailures.Failure> all = failures.all();
      if ( all.isEmpty() ) {
        return jobs;
      }
      String caller = callerName();
      boolean admin = canAdministerSecurity();
      for ( Job job : jobs ) {
        LastRunFailures.Failure f = all.get( new JobKey( job.getJobId(), job.getUserName() ) );
        if ( f != null ) {
          boolean mayRead = mayReadReason( job.getUserName(), caller, admin );
          LastFailure last = new LastFailure( f.at, mayRead ? f.reason : null );
          last.setReasonCode( mayRead ? f.code : null ); // CWBA-1023: even a code says something about someone's access
          job.setLastFailure( last );
        }
      }
    } catch ( Exception e ) {
      logger.warn( "Couldn't read the schedules' failed runs: " + e.getMessage() );
    }
    return jobs;
  }

  /**
   * One-time schedules whose run failed, newest first: {@code {failures:[{jobId, jobName, owner, inputFile, at,
   * reason}]}}. They are gone from the schedule list once they have run. The caller's own; administrators see all.
   */
  @GET
  @Path( "/failedOnce" )
  @Produces( APPLICATION_JSON )
  @Facet( name = "Unsupported" )
  public Response getFailedOnce() {
    LastRunFailures failures = lastRunFailures();
    List<Map<String, Object>> out = new ArrayList<>();
    if ( failures == null ) {
      return buildStatusResponse( Status.OK, Map.of( "failures", out ) );
    }
    try {
      String caller = callerName();
      boolean admin = canAdministerSecurity();
      for ( LastRunFailures.Failure f : failures.once() ) {
        if ( !mayReadReason( f.job.getGroup(), caller, admin ) || stillScheduled( f.job ) ) {
          continue;
        }
        Map<String, Object> row = new LinkedHashMap<>();
        row.put( "jobId", f.job.getName() );
        row.put( "jobName", f.jobName );
        row.put( "owner", f.job.getGroup() );
        row.put( "inputFile", f.inputFile );
        row.put( "at", f.at );
        row.put( "reason", f.reason );
        row.put( "reasonCode", f.code ); // CWBA-1023; only the owner and administrators reach this row
        out.add( row );
      }
      return buildStatusResponse( Status.OK, Map.of( "failures", out ) );
    } catch ( Exception e ) {
      logger.error( "Couldn't read the failed one-time schedules: " + e.getMessage() );
      return buildStatusResponse( Status.INTERNAL_SERVER_ERROR );
    }
  }

  /** Dismisses a failed one-time schedule: its owner or an administrator. 404 when it isn't there or isn't theirs. */
  @DELETE
  @Path( "/failedOnce" )
  @Facet( name = "Unsupported" )
  public Response dismissFailedOnce( @QueryParam( "jobId" ) String jobId ) {
    LastRunFailures failures = lastRunFailures();
    if ( failures == null || jobId == null || jobId.isBlank() ) {
      return buildStatusResponse( Status.NOT_FOUND );
    }
    try {
      for ( LastRunFailures.Failure f : failures.once() ) {
        if ( f.job.getName().equals( jobId ) && mayReadReason( f.job.getGroup(), callerName(), canAdministerSecurity() )
          && !stillScheduled( f.job ) ) {
          failures.forget( f.job );
          return buildStatusResponse( Status.NO_CONTENT );
        }
      }
      return buildStatusResponse( Status.NOT_FOUND );
    } catch ( Exception e ) {
      logger.error( "Couldn't dismiss the failed one-time schedule: " + e.getMessage() );
      return buildStatusResponse( Status.INTERNAL_SERVER_ERROR );
    }
  }

  /** A schedule that is still there (run once by hand, say) shows its failure in the list instead. */
  protected boolean stillScheduled( JobKey job ) {
    IScheduler scheduler = schedulerService.getScheduler();
    try {
      return scheduler instanceof QuartzScheduler && ( (QuartzScheduler) scheduler ).getQuartzScheduler().checkExists( job );
    } catch ( Exception e ) {
      return false;
    }
  }

  /**
   * A schedule's due times that didn't run, newest first: {@code {events:[{at, kind, server, detail}]}} with kind
   * SKIPPED_OVERLAP, MISSED or SKIPPED_PAUSED. Empty when the store isn't shared; 404 when the schedule isn't there or
   * isn't the caller's (administrators see all).
   */
  @GET
  @Path( "/jobs/{jobId}/events" )
  @Produces( APPLICATION_JSON )
  @Facet( name = "Unsupported" )
  public Response getJobEvents( @PathParam( "jobId" ) String jobId,
                                @DefaultValue( "50" ) @QueryParam( "limit" ) int limit ) {
    return jobEvents( jobId, limit );
  }

  /** As {@link #getJobEvents}, with the id as a query parameter (ids with "/" in them can't go in the path). */
  @GET
  @Path( "/jobEvents" )
  @Produces( APPLICATION_JSON )
  @Facet( name = "Unsupported" )
  public Response getJobEventsByQuery( @QueryParam( "jobId" ) String jobId,
                                       @DefaultValue( "50" ) @QueryParam( "limit" ) int limit ) {
    return jobEvents( jobId, limit );
  }

  protected Response jobEvents( String jobId, int limit ) {
    IJob job;
    try {
      job = jobId == null ? null : schedulerService.getJobInfo( jobId );
    } catch ( Exception e ) { // not found, or not the caller's
      job = null;
    }
    if ( job == null ) {
      return buildStatusResponse( Status.NOT_FOUND );
    }
    SharedStoreStatus status = sharedStoreStatus();
    try {
      JobKey key = new JobKey( job.getJobId(), job.getUserName() );
      // CWBA-1012: a single server shows the runs it recorded, and says it records no skipped runs
      Map<String, Object> body = status != null ? status.events( key, limit )
        : SharedStoreStatus.runEvents( runJournal(), key, limit );
      if ( !mayReadReason( job.getUserName(), callerName(), canAdministerSecurity() ) ) {
        body = withoutReasons( body ); // CWBA-1023: others see that a run failed, never why
      }
      return buildStatusResponse( Status.OK, withQueuedRuns( body, key ) );
    } catch ( Exception e ) {
      logger.error( "Couldn't read the skipped runs of " + jobId + ": " + e.getMessage(), e );
      return buildStatusResponse( Status.INTERNAL_SERVER_ERROR );
    }
  }

  /**
   * CWBA-612: a schedule's runs waiting in the run queue, as {@code {at, kind:"QUEUED", server, detail}}: detail is
   * {@code owner:<n>} when the owner already has n runs going, {@code server} when it waits for a free server. They
   * replace the journal's line for the same due time.
   */
  @SuppressWarnings( "unchecked" )
  static Map<String, Object> withQueuedRuns( Map<String, Object> body, JobKey key ) throws java.sql.SQLException {
    org.pentaho.platform.scheduler2.quartz.RunQueue queue = org.pentaho.platform.scheduler2.quartz.RunQueue.active();
    if ( queue == null ) {
      return body;
    }
    List<org.pentaho.platform.scheduler2.quartz.RunQueue.Waiting> waiting = queue.waiting( key );
    if ( waiting.isEmpty() ) {
      return body;
    }
    java.util.Set<Long> dues = new java.util.HashSet<>();
    List<Map<String, Object>> events = new java.util.ArrayList<>();
    for ( org.pentaho.platform.scheduler2.quartz.RunQueue.Waiting w : waiting ) {
      dues.add( w.due );
      Map<String, Object> e = new java.util.LinkedHashMap<>();
      e.put( "at", w.due );
      e.put( "kind", "QUEUED" );
      e.put( "server", w.interruptedOn );
      e.put( "detail", w.reason == null ? "server" : w.reason );
      events.add( e );
    }
    Object old = body.get( "events" );
    if ( old instanceof List ) {
      for ( Object o : (List<Object>) old ) {
        if ( !( o instanceof Map ) || !dues.contains( ( (Map<String, Object>) o ).get( "at" ) ) ) {
          events.add( (Map<String, Object>) o );
        }
      }
    }
    events.sort( ( a, b ) -> Long.compare( ( (Number) b.get( "at" ) ).longValue(), ( (Number) a.get( "at" ) ).longValue() ) );
    Map<String, Object> out = new java.util.LinkedHashMap<>( body );
    out.put( "events", events );
    return out;
  }

  /**
   * The shared schedule store as the Admin page shows it: this server's clock, version and holds, the other servers'
   * versions, and the pause for all servers. {@code {clustered:false}} when the store isn't shared. Administer
   * Security only (403 otherwise).
   */
  @GET
  @Path( "/cluster/health" )
  @Produces( APPLICATION_JSON )
  @Facet( name = "Unsupported" )
  public Response getClusterHealth() {
    if ( !canAdministerSecurity() ) {
      return buildStatusResponse( FORBIDDEN );
    }
    SharedStoreStatus status = sharedStoreStatus();
    return buildStatusResponse( Status.OK, status == null ? SharedStoreStatus.notClustered() : status.health() );
  }

  protected Response buildOkResponse( Object entity ) {
    return Response.ok( entity ).build();
  }

  protected Response buildPlainTextOkResponse( String msg ) {
    return Response.ok( msg ).type( MediaType.TEXT_PLAIN ).build();
  }

  protected Response buildServerErrorResponse( Object entity ) {
    return Response.serverError().entity( entity ).build();
  }

  protected Response buildStatusResponse( Status status ) {
    return Response.status( status ).build();
  }

  /** helix-10.1: a status with a JSON body; our tests and the console expect the body as JSON text. */
  protected Response buildStatusResponse( Status status, Object entity ) {
    Object body = entity;
    if ( entity != null && !( entity instanceof String ) ) {
      try {
        body = new ObjectMapper().writeValueAsString( entity );
      } catch ( JsonProcessingException e ) {
        return Response.serverError().build();
      }
    }
    return Response.status( status ).type( MediaType.APPLICATION_JSON ).entity( body ).build();
  }

  protected Response buildPlainTextStatusResponse( Status status ) {
    return Response.status( status ).type( MediaType.TEXT_PLAIN ).build();
  }

  protected JobRequest getJobRequest() {
    return new JobRequest();
  }

  protected IJobTrigger convertScheduleRequestToJobTrigger( JobScheduleRequest request ) throws SchedulerException {
    return SchedulerResourceUtil.convertScheduleRequestToJobTrigger( request, schedulerService.getScheduler() );
  }

  private String getErrorMessage( Exception exception ) {
    Throwable cause = exception.getCause();

    return cause != null ? cause.getMessage() : exception.getMessage();
  }
}
