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
 * Copyright (c) 2023 Hitachi Vantara. All rights reserved.
 *
 */

package org.pentaho.platform.web.http.api.resources;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.BeforeClass;
import org.junit.Test;
import org.pentaho.platform.JaxbContextResolver; // TODO update to pentaho-platform-extension class org.pentaho.platform.web.http.api.resources.JaxbContextResolver
import org.pentaho.platform.api.scheduler2.IJobScheduleParam;

import java.io.InputStream;
import java.net.URL;
import java.util.List;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

/**
 * Integration Test to verify JAXB annotations for unmarshalling
 * {@link org.pentaho.platform.web.http.api.resources.JobScheduleRequest}
 */
public class JobScheduleRequestJaxbIT {

  protected static JaxbContextResolver jaxbContextResolver;

  @BeforeClass
  public static void setup() throws Exception {
    jaxbContextResolver = new JaxbContextResolver();
  }

  @Test
  public void testJaxbJson() throws Exception {

    //Overloaded methods to unmarshal from different xml sources
    String jsonFileName = "jaxb/JobScheduleRequest_update.json";
    URL url = getClass().getClassLoader().getResource( jsonFileName );
    JobScheduleRequest jobScheduleRequest = readFrom( JobScheduleRequest.class, url.openStream() );

    //asserts
    assertEquals( "Top Customers (report)-manual-edit-", jobScheduleRequest.getJobName() );
    assertEquals("YEARLY", jobScheduleRequest.getComplexJobTrigger().getUiPassParam());
    assertEquals( "/public/Steel Wheels/Top Customers (report).prpt", jobScheduleRequest.getInputFile() );
    assertEquals( "/home/admin", jobScheduleRequest.getOutputFile() );
    assertEquals( "America/New_York", jobScheduleRequest.getTimeZone() );
    assertEquals( "false", jobScheduleRequest.getRunSafeMode() );
    assertEquals( "true", jobScheduleRequest.getGatheringMetrics() );
    assertEquals( "Basic", jobScheduleRequest.getLogLevel() );
    assertEquals( 14, jobScheduleRequest.getJobParameters().size() );

    assertContains( new String[]{ "sLine", "[Product].[All Products].[Classic Cars]", "string"},
      jobScheduleRequest.getJobParameters() );

    assertContains( new String[]{ "sMarket", "[Markets].[All Markets].[NA]", "string"},
      jobScheduleRequest.getJobParameters() );

    assertContains( new String[]{ "sYear", "[Time].[All Years].[2003]", "string"},
      jobScheduleRequest.getJobParameters() );

    assertContains( new String[]{ "TopCount", "3", "number"},
      jobScheduleRequest.getJobParameters() );

    assertContains( new String[]{ "output-target", "table/html;page-mode=page", "string"},
      jobScheduleRequest.getJobParameters() );

    assertContains( new String[]{ "accepted-page", "0", "number"},
      jobScheduleRequest.getJobParameters() );

    assertContains( new String[]{ "::session", "09b24716-84a6-11ee-8f4b-66860150dd1e", "string"},
      jobScheduleRequest.getJobParameters() );

    assertContains( new String[]{ "showParameters", "true", "string"},
      jobScheduleRequest.getJobParameters() );

    assertContains( new String[]{ "renderMode", "PARAMETER", "string"},
      jobScheduleRequest.getJobParameters() );

    assertContains( new String[]{ "htmlProportionalWidth", "false", "string"},
      jobScheduleRequest.getJobParameters() );

    assertContains( new String[]{ "query-limit-ui-enabled", "true", "string"},
      jobScheduleRequest.getJobParameters() );

    assertContains( new String[]{ "query-limit", "0", "number"},
      jobScheduleRequest.getJobParameters() );

    assertContains( new String[]{ "maximum-query-limit", "0", "number"},
      jobScheduleRequest.getJobParameters() );

    assertTrue( jobScheduleRequest.getJobId().contains( "admin" )
      && jobScheduleRequest.getJobId().contains( "Top Customers (report)-manual-edit-" )
      && jobScheduleRequest.getJobId().contains( "007cf280-84a6-11ee-8f4b-66860150dd1e" )
    );

  }

  /**
   * Verify parameter exists within a list.
   * @param parameter
   * @param jobScheduleParams
   */
  public void assertContains( String[] parameter, List<IJobScheduleParam> jobScheduleParams ) {
    int NAME_INDEX=0;
    int STRING_VALUE_INDEX=1;
    int TYPE_INDEX=2;
    IJobScheduleParam param = jobScheduleParams.stream()
      .filter( jsp -> parameter[NAME_INDEX].equals( jsp.getName() ) ).findFirst().get();
    assertEquals( parameter[TYPE_INDEX], param.getType() );
    /*
     NOTE: doing assertTrue here, there is internal logic for adding "[" and "]" to strings, testing could result in
     brittle test. Unit test for the corresponding class should handle that precise verification.
     */
    assertTrue( param.getStringValue().toString().contains( parameter[STRING_VALUE_INDEX] ) );
  }

  /**
   * Unmarshal a JSON stream to an object using the mapper supplied by {@link JaxbContextResolver}, as the Jersey 3
   * Jackson provider does for the scheduler endpoints.
   */
  protected final <T extends Object> T readFrom( Class<T> type, InputStream entityStream ) throws Exception {
    ObjectMapper mapper = jaxbContextResolver.getContext( type );
    return mapper.readValue( entityStream, type );
  }
}
