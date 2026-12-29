// SPDX-FileCopyrightText: 2026 CrossWalk Data
// SPDX-License-Identifier: LicenseRef-CrossWalk-Proprietary
package com.crosswalkdata.scheduler.rest;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.LongNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import jakarta.ws.rs.core.MediaType;
import jakarta.ws.rs.core.MultivaluedMap;
import jakarta.ws.rs.ext.Provider;
import jakarta.xml.bind.annotation.XmlRootElement;
import org.pentaho.platform.web.http.api.resources.JAXBContextResolver;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.lang.annotation.Annotation;
import java.lang.reflect.ParameterizedType;
import java.lang.reflect.Type;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.util.Collection;
import java.util.regex.Pattern;

/**
 * The scheduler's JSON on the platform's Jersey 3 plugin servlet, which writes JSON through Jettison.
 * <p>
 * It is the platform's {@link JAXBContextResolver}, so the scheduler's beans are written in the "mapped" notation of
 * 10.1: the bean itself with no root name, dates as ISO 8601 text, {@code @type} on a job's trigger, and a list of jobs
 * as an object with a {@code job} array. On top of that, for lists:
 * <ul>
 *   <li>an empty list is an object with an empty array ({@code {"job":[]}}) instead of a JSON null;</li>
 *   <li>the {@code at} of a job's {@code lastFailure} and {@code lastSkipped}, milliseconds since 1970, stays a JSON
 *   number (the mapped notation writes every simple value as text).</li>
 * </ul>
 */
@Provider
public class SchedulerJsonProvider extends JAXBContextResolver {

  private static final ObjectMapper JSON = new ObjectMapper();
  private static final Pattern WHOLE_NUMBER = Pattern.compile( "-?\\d{1,19}" );
  private static final String[] MILLISECOND_HOLDERS = { "lastFailure", "lastSkipped" };

  public SchedulerJsonProvider() throws Exception {
    super();
  }

  @Override
  public void writeTo( Collection<?> items, Class<?> type, Type genericType, Annotation[] annotations,
                       MediaType mediaType, MultivaluedMap<String, Object> httpHeaders, OutputStream entityStream )
    throws IOException {
    ByteArrayOutputStream mapped = new ByteArrayOutputStream();
    super.writeTo( items, type, genericType, annotations, mediaType, httpHeaders, mapped );
    Charset charset = charsetOf( mediaType );
    JsonNode tree = JSON.readTree( new String( mapped.toByteArray(), charset ) );
    JsonNode answer = adjust( tree, elementName( genericType ) );
    entityStream.write( JSON.writeValueAsString( answer ).getBytes( charset ) );
    entityStream.flush();
  }

  /** The collection as the clients read it: an object with the element's array, and millisecond times as numbers. */
  static JsonNode adjust( JsonNode tree, String elementName ) {
    if ( tree == null || tree.isNull() || tree.isMissingNode() || tree.isTextual() && tree.asText().isEmpty() ) {
      ObjectNode empty = JSON.createObjectNode();
      if ( elementName != null ) {
        empty.putArray( elementName );
      }
      return empty;
    }
    if ( tree.isObject() ) {
      tree.forEach( SchedulerJsonProvider::millisecondsAsNumbers );
    }
    return tree;
  }

  private static void millisecondsAsNumbers( JsonNode elements ) {
    if ( elements.isArray() ) {
      for ( JsonNode element : elements ) {
        millisecondsAsNumbers( element );
      }
      return;
    }
    if ( !elements.isObject() ) {
      return;
    }
    for ( String holder : MILLISECOND_HOLDERS ) {
      JsonNode h = elements.get( holder );
      if ( h instanceof ObjectNode ) {
        JsonNode at = h.get( "at" );
        if ( at != null && at.isTextual() && WHOLE_NUMBER.matcher( at.asText() ).matches() ) {
          ( (ObjectNode) h ).set( "at", LongNode.valueOf( Long.parseLong( at.asText() ) ) );
        }
      }
    }
  }

  /** The JSON member name of the list's element type: its XML root name, as the mapped notation names it. */
  static String elementName( Type genericType ) {
    if ( !( genericType instanceof ParameterizedType ) ) {
      return null;
    }
    Type[] arguments = ( (ParameterizedType) genericType ).getActualTypeArguments();
    if ( arguments.length != 1 || !( arguments[ 0 ] instanceof Class ) ) {
      return null;
    }
    Class<?> element = (Class<?>) arguments[ 0 ];
    XmlRootElement root = element.getAnnotation( XmlRootElement.class );
    if ( root != null && !"##default".equals( root.name() ) ) {
      return root.name();
    }
    String simple = element.getSimpleName();
    return simple.isEmpty() ? simple : Character.toLowerCase( simple.charAt( 0 ) ) + simple.substring( 1 );
  }

  private static Charset charsetOf( MediaType mediaType ) {
    String name = mediaType == null ? null : mediaType.getParameters().get( MediaType.CHARSET_PARAMETER );
    if ( name != null ) {
      try {
        return Charset.forName( name );
      } catch ( IllegalArgumentException e ) {
        // UTF-8, the JSON default
      }
    }
    return StandardCharsets.UTF_8;
  }
}
