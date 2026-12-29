// SPDX-FileCopyrightText: 2026 CrossWalk Data
// SPDX-License-Identifier: LicenseRef-CrossWalk-Proprietary
package com.crosswalkdata.scheduler.rest;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.ws.rs.Consumes;
import jakarta.ws.rs.POST;
import jakarta.ws.rs.Path;
import jakarta.ws.rs.Produces;
import jakarta.ws.rs.client.Entity;
import jakarta.ws.rs.core.Application;
import jakarta.ws.rs.core.MediaType;
import org.glassfish.jersey.jettison.JettisonFeature;
import org.glassfish.jersey.server.ResourceConfig;
import org.glassfish.jersey.test.JerseyTest;
import org.glassfish.jersey.test.TestProperties;
import org.junit.Test;
import org.pentaho.platform.api.scheduler2.ComplexJobTrigger;
import org.pentaho.platform.api.scheduler2.CronJobTrigger;
import org.pentaho.platform.api.scheduler2.Job;
import org.pentaho.platform.api.scheduler2.JobTrigger;
import org.pentaho.platform.api.scheduler2.LastFailure;
import org.pentaho.platform.api.scheduler2.SimpleJobTrigger;
import org.pentaho.platform.web.http.api.resources.JobScheduleRequest;
import org.pentaho.platform.web.http.api.resources.SchedulerResource;
import org.pentaho.platform.web.http.api.resources.services.ISchedulerServicePlugin;
import org.springframework.context.support.GenericApplicationContext;
import org.w3c.dom.Document;
import org.w3c.dom.Element;

import javax.xml.parsers.DocumentBuilderFactory;
import java.io.File;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Date;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;
import static org.mockito.Mockito.mock;

/**
 * The JSON contract of the scheduler's job lists, as the 10.1 scheduler answered them and as the GWT schedules page and
 * the console read them: an object with a {@code job} array, dates as ISO 8601 text with a UTC offset, and a
 * {@code @type} on each job's trigger.
 * <p>
 * The answers go through Jersey with the configuration of the platform's plugin servlet (the Jettison JSON feature) and
 * the providers that the plugin's Spring file declares, read from {@code assembly/src/main/plugin.spring.xml}, so the
 * test sees what a server sends.
 */
public class JobListJsonContractTest extends JerseyTest {

  /** ISO 8601 date and time, optional fraction, numeric UTC offset. */
  /** ISO 8601 with its offset: Z when the server runs in UTC, +hh:mm or -hh:mm otherwise. */
  private static final Pattern ISO_WITH_OFFSET =
    Pattern.compile( "\\d{4}-\\d{2}-\\d{2}T\\d{2}:\\d{2}:\\d{2}(\\.\\d{1,9})?(Z|[+-]\\d{2}:\\d{2})" );

  private static final Date START = new Date( 1408031160000L ); // 2014-08-14T15:46:00Z
  private static final Date END = new Date( 1408117560000L );
  private static final Date LAST = new Date( 1408034760123L ); // with milliseconds
  private static final Date NEXT = new Date( 1408038360000L );

  private static volatile List<Job> answer = new ArrayList<>();

  /** The real resource class and its JAX-RS annotations; only the job lists are fixed. */
  @Path( "/scheduler-plugin/api/scheduler" )
  public static class FixedJobs extends SchedulerResource {
    public FixedJobs() {
      super( mock( ISchedulerServicePlugin.class ) );
    }

    @Override
    public List<Job> getJobs( Boolean asCronString ) {
      return answer;
    }

    @Override
    public List<Job> getAllJobs() {
      return answer;
    }

    @Override
    public List<Job> getBlockoutJobs() {
      return answer;
    }
  }

  /** Reads a schedule request as the scheduler's POST endpoints do, and answers its trigger's start time. */
  @Path( "/echo" )
  public static class EchoStart {
    @POST
    @Consumes( MediaType.APPLICATION_JSON )
    @Produces( MediaType.TEXT_PLAIN )
    public String start( JobScheduleRequest request ) {
      Date start = request.getSimpleJobTrigger().getStartTime();
      return start == null ? "null" : Long.toString( start.getTime() );
    }
  }

  @Override
  protected Application configure() {
    forceSet( TestProperties.CONTAINER_PORT, "0" );
    ResourceConfig config = new ResourceConfig();
    // jersey-spring6 is on the class path, as on the server; give it an empty context instead of applicationContext.xml
    GenericApplicationContext spring = new GenericApplicationContext();
    spring.refresh();
    config.property( "contextConfig", spring );
    config.register( JettisonFeature.class );
    for ( Object provider : pluginProviders() ) {
      config.register( provider );
    }
    config.register( new FixedJobs() );
    config.register( new EchoStart() );
    return config;
  }

  /** One instance of each bean in the plugin's Spring file whose class is a JAX-RS provider. */
  static List<Object> pluginProviders() {
    try {
      File spring = new File( "../assembly/src/main/plugin.spring.xml" );
      DocumentBuilderFactory f = DocumentBuilderFactory.newInstance();
      f.setNamespaceAware( true );
      Document doc = f.newDocumentBuilder().parse( spring );
      List<Object> providers = new ArrayList<>();
      org.w3c.dom.NodeList beans = doc.getElementsByTagNameNS( "*", "bean" );
      for ( int i = 0; i < beans.getLength(); i++ ) {
        String name = ( (Element) beans.item( i ) ).getAttribute( "class" );
        if ( name.isEmpty() ) {
          continue;
        }
        Class<?> c;
        try {
          c = Class.forName( name );
        } catch ( ClassNotFoundException | LinkageError e ) {
          continue;
        }
        if ( c.isAnnotationPresent( jakarta.ws.rs.ext.Provider.class ) ) {
          providers.add( c.getDeclaredConstructor().newInstance() );
        }
      }
      assertFalse( "the plugin declares JAX-RS providers", providers.isEmpty() );
      return providers;
    } catch ( Exception e ) {
      throw new IllegalStateException( e );
    }
  }

  private static Job job( String id, JobTrigger trigger ) {
    Job j = new Job();
    j.setJobId( id );
    j.setJobName( id );
    j.setUserName( "admin" );
    j.setLastRun( LAST );
    j.setNextRun( NEXT );
    j.setJobTrigger( trigger );
    Map<String, Object> params = new HashMap<>();
    params.put( "ActionAdapterQuartzJob-StreamProvider-InputFile", "/public/report.prpt" );
    j.setJobParams( params );
    return j;
  }

  private static SimpleJobTrigger simple() {
    SimpleJobTrigger t = new SimpleJobTrigger( START, END, -1, 3600L );
    t.setUiPassParam( "HOURS" );
    return t;
  }

  private static CronJobTrigger cron() {
    CronJobTrigger t = new CronJobTrigger();
    t.setCronString( "0 0 12 ? * 2" );
    t.setStartTime( START );
    t.setUiPassParam( "CRON" );
    return t;
  }

  private static ComplexJobTrigger complex() {
    ComplexJobTrigger t = new ComplexJobTrigger();
    t.setStartTime( START );
    t.setUiPassParam( "WEEKLY" );
    return t;
  }

  private JsonNode get( String path, List<Job> jobs ) throws Exception {
    answer = jobs;
    String body = target( "/scheduler-plugin/api/scheduler" + path ).request( MediaType.APPLICATION_JSON )
      .get( String.class );
    return new ObjectMapper().readTree( body );
  }

  private static JsonNode jobArray( JsonNode body ) {
    assertTrue( "an object, not a bare array: " + body, body.isObject() );
    JsonNode jobs = body.get( "job" );
    assertNotNull( "a job member: " + body, jobs );
    assertTrue( "job is an array: " + body, jobs.isArray() );
    return jobs;
  }

  @Test
  public void twoJobsAreAnObjectWithAJobArray() throws Exception {
    for ( String path : new String[] { "/jobs", "/getJobs", "/blockout/blockoutjobs" } ) {
      JsonNode jobs = jobArray( get( path, List.of( job( "a", simple() ), job( "b", cron() ) ) ) );
      assertEquals( path, 2, jobs.size() );
    }
  }

  @Test
  public void oneJobIsStillAnArray() throws Exception {
    for ( String path : new String[] { "/jobs", "/getJobs", "/blockout/blockoutjobs" } ) {
      assertEquals( path, 1, jobArray( get( path, List.of( job( "a", simple() ) ) ) ).size() );
    }
  }

  @Test
  public void noJobsIsAnEmptyJobArray() throws Exception {
    for ( String path : new String[] { "/jobs", "/getJobs", "/blockout/blockoutjobs" } ) {
      assertEquals( path, 0, jobArray( get( path, Collections.emptyList() ) ).size() );
    }
  }

  @Test
  public void datesAreIsoTextWithAnOffset() throws Exception {
    JsonNode j = jobArray( get( "/getJobs", List.of( job( "a", simple() ) ) ) ).get( 0 );
    assertIso( j, "lastRun" );
    assertIso( j, "nextRun" );
    assertIso( j.get( "jobTrigger" ), "startTime" );
    assertIso( j.get( "jobTrigger" ), "endTime" );
  }

  private static void assertIso( JsonNode node, String field ) {
    JsonNode v = node.get( field );
    assertNotNull( field + " in " + node, v );
    assertTrue( field + " is text: " + v, v.isTextual() );
    assertTrue( field + " is ISO 8601 with an offset: " + v, ISO_WITH_OFFSET.matcher( v.asText() ).matches() );
  }

  @Test
  public void eachTriggerSaysItsType() throws Exception {
    JsonNode jobs = jobArray( get( "/getJobs", List.of( job( "a", simple() ), job( "b", cron() ),
      job( "c", complex() ) ) ) );
    assertEquals( "simpleJobTrigger", jobs.get( 0 ).get( "jobTrigger" ).path( "@type" ).asText() );
    assertEquals( "cronJobTrigger", jobs.get( 1 ).get( "jobTrigger" ).path( "@type" ).asText() );
    assertEquals( "complexJobTrigger", jobs.get( 2 ).get( "jobTrigger" ).path( "@type" ).asText() );
  }

  private String start( String startTime ) {
    String body = "{\"jobName\":\"a\",\"simpleJobTrigger\":{\"startTime\":" + startTime
      + ",\"repeatCount\":\"-1\",\"repeatInterval\":\"3600\"}}";
    return target( "/echo" ).request( MediaType.TEXT_PLAIN ).post( Entity.json( body ), String.class );
  }

  @Test
  public void aStartTimeIsReadFromIsoTextOrEpochMilliseconds() {
    String expected = Long.toString( START.getTime() );
    assertEquals( "Z", expected, start( "\"2014-08-14T15:46:00Z\"" ) );
    assertEquals( "offset and milliseconds", expected, start( "\"2014-08-14T11:46:00.000-04:00\"" ) );
    assertEquals( "epoch milliseconds", expected, start( Long.toString( START.getTime() ) ) );
  }

  @Test
  public void anUnreadableStartTimeIsAClientError() {
    String body = "{\"jobName\":\"a\",\"simpleJobTrigger\":{\"startTime\":\"tomorrow\"}}";
    int status = target( "/echo" ).request( MediaType.TEXT_PLAIN ).post( Entity.json( body ) ).getStatus();
    assertEquals( "a client error, not a silent null", 400, status );
  }

  @Test
  public void xmlKeepsJaxbDateText() throws Exception {
    answer = List.of( job( "a", simple() ) );
    String xml = target( "/scheduler-plugin/api/scheduler/getJobs" ).request( MediaType.APPLICATION_XML )
      .get( String.class );
    java.util.Calendar c = java.util.Calendar.getInstance();
    c.setTime( START );
    String jaxb = jakarta.xml.bind.DatatypeConverter.printDateTime( c );
    assertTrue( xml, xml.contains( "<startTime>" + jaxb + "</startTime>" ) );
    assertTrue( xml, xml.contains( "xsi:type=\"simpleJobTrigger\"" ) );
  }

  @Test
  public void jobParamsKeepTheirNameValueList() throws Exception {
    JsonNode j = jobArray( get( "/getJobs", List.of( job( "a", simple() ) ) ) ).get( 0 );
    JsonNode params = j.path( "jobParams" ).path( "jobParams" );
    JsonNode first = params.isArray() ? params.get( 0 ) : params;
    assertEquals( "ActionAdapterQuartzJob-StreamProvider-InputFile", first.path( "name" ).asText() );
    assertEquals( "/public/report.prpt", first.path( "value" ).asText() );
  }

  @Test
  public void lastFailureTimeStaysANumber() throws Exception {
    Job j = job( "a", simple() );
    j.setLastFailure( new LastFailure( 42L, "Why." ) );
    JsonNode at = jobArray( get( "/getJobs", List.of( j ) ) ).get( 0 ).path( "lastFailure" ).path( "at" );
    assertTrue( "at is a number: " + at, at.isNumber() );
    assertEquals( 42L, at.asLong() );
  }
}
