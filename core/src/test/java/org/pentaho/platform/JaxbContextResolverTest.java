/* Copyright (c) 2026 CrossWalk Data. All rights reserved. */

package org.pentaho.platform;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.Test;
import org.pentaho.platform.web.http.api.resources.JaxbList;
import org.pentaho.platform.web.http.api.resources.JobScheduleRequest;
import org.pentaho.platform.web.http.api.resources.Setting;

import java.io.File;
import java.util.ArrayList;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;

public class JaxbContextResolverTest {

  private static final String JSON_FILE = "src/it/resources/jaxb/JobScheduleRequest_update.json";

  @Test
  public void testUnmarshalsUpdateRequest() throws Exception {
    ObjectMapper mapper = new JaxbContextResolver().getContext( JobScheduleRequest.class );
    JobScheduleRequest request = mapper.readValue( new File( JSON_FILE ), JobScheduleRequest.class );

    assertEquals( "Top Customers (report)-manual-edit-", request.getJobName() );
    assertEquals( "YEARLY", request.getComplexJobTrigger().getUiPassParam() );
    assertEquals( "America/New_York", request.getTimeZone() );
    assertEquals( "Basic", request.getLogLevel() );
    assertEquals( 14, request.getJobParameters().size() );
    assertEquals( "sLine", request.getJobParameters().get( 0 ).getName() );
    assertTrue( request.getJobId().contains( "admin" ) );
  }

  @Test
  public void testSingleElementListAndSingleValue() throws Exception {
    ObjectMapper mapper = new JaxbContextResolver().getContext( JobScheduleRequest.class );

    JobScheduleRequest asArray = mapper.readValue(
      "{\"jobName\":\"a\",\"jobParameters\":[{\"name\":\"p\",\"stringValue\":[\"v\"],\"type\":\"string\"}]}",
      JobScheduleRequest.class );
    assertEquals( 1, asArray.getJobParameters().size() );
    assertEquals( "p", asArray.getJobParameters().get( 0 ).getName() );

    JobScheduleRequest asObject = mapper.readValue(
      "{\"jobName\":\"a\",\"jobParameters\":{\"name\":\"p\",\"stringValue\":\"v\",\"type\":\"string\"}}",
      JobScheduleRequest.class );
    assertEquals( 1, asObject.getJobParameters().size() );
    assertTrue( asObject.getJobParameters().get( 0 ).getStringValue().toString().contains( "v" ) );

    // lists are always written as arrays
    String json = mapper.writeValueAsString( asArray );
    assertTrue( json, json.contains( "\"jobParameters\":[" ) );
  }

  @Test
  public void testTypesGrowLazily() throws Exception {
    JaxbContextResolver resolver = new JaxbContextResolver();
    assertTrue( resolver.getTypes().contains( ArrayList.class ) );
    assertTrue( resolver.getTypes().contains( JaxbList.class ) );
    assertTrue( resolver.getTypes().contains( Setting.class ) );
    assertEquals( 3, resolver.getTypes().size() );

    ObjectMapper first = resolver.getContext( JobScheduleRequest.class );
    assertNotNull( first );
    assertTrue( resolver.getTypes().contains( JobScheduleRequest.class ) );
    assertSame( first, resolver.getContext( JobScheduleRequest.class ) );
    assertEquals( 4, resolver.getTypes().size() );
  }
}
