package org.pentaho.platform;

import com.fasterxml.jackson.annotation.JsonIgnore;
import com.fasterxml.jackson.annotation.JsonProperty;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import com.fasterxml.jackson.module.jakarta.xmlbind.JakartaXmlBindAnnotationModule;
import jakarta.ws.rs.ext.ContextResolver;
import jakarta.ws.rs.ext.Provider;
import org.pentaho.platform.api.scheduler2.CronJobTrigger;
import org.pentaho.platform.api.scheduler2.ICronJobTrigger;
import org.pentaho.platform.api.scheduler2.ISimpleJobTrigger;
import org.pentaho.platform.api.scheduler2.SimpleJobTrigger;
import org.pentaho.platform.web.http.api.resources.JaxbList;
import org.pentaho.platform.web.http.api.resources.JobScheduleRequest;
import org.pentaho.platform.web.http.api.resources.Setting;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;

/**
 * Provides the JSON binding used by the scheduler REST endpoints on Jersey 3. A Jackson {@link ObjectMapper} that
 * honours the Jakarta XML Bind annotations replaces the Jersey 1 "mapped" JAXB context: the JSON object is the bean
 * itself (no root wrapper), lists are always written as arrays, and a single value is accepted where a list is
 * expected.
 * <p>
 * The set of known types starts with {@link ArrayList}, {@link JaxbList} and {@link Setting} and grows the first
 * time each class is requested.
 *
 * @author Michael Irwin
 */
@Provider
public class JaxbContextResolver implements ContextResolver<ObjectMapper> {

  private final ObjectMapper mapper;
  @SuppressWarnings( "rawtypes" )
  private final List<Class> types = new CopyOnWriteArrayList<Class>();
  private final Logger logger = LoggerFactory.getLogger( getClass() );

  public JaxbContextResolver() throws Exception {
    types.add( ArrayList.class );
    types.add( JaxbList.class );
    types.add( Setting.class );
    mapper = createMapper();
  }

  /**
   * JobScheduleRequest has an interface-typed and a class-typed setter for the cron and simple triggers. JAXB binds
   * the class-typed one (it pairs with the getter); Jackson needs the same choice spelled out.
   */
  abstract static class JobScheduleRequestMixin {
    @JsonIgnore
    abstract void setCronJobTrigger( ICronJobTrigger trigger );

    @JsonProperty( "cronJobTrigger" )
    abstract void setCronJobTrigger( CronJobTrigger trigger );

    @JsonIgnore
    abstract void setSimpleJobTrigger( ISimpleJobTrigger trigger );

    @JsonProperty( "simpleJobTrigger" )
    abstract void setSimpleJobTrigger( SimpleJobTrigger trigger );
  }

  private static ObjectMapper createMapper() {
    ObjectMapper om = new ObjectMapper();
    om.registerModule( new JakartaXmlBindAnnotationModule() );
    om.addMixIn( JobScheduleRequest.class, JobScheduleRequestMixin.class );
    om.configure( DeserializationFeature.ACCEPT_SINGLE_VALUE_AS_ARRAY, true );
    om.configure( DeserializationFeature.UNWRAP_ROOT_VALUE, false );
    om.configure( DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES, false );
    om.configure( SerializationFeature.WRAP_ROOT_VALUE, false );
    om.configure( SerializationFeature.FAIL_ON_EMPTY_BEANS, false );
    return om;
  }

  /**
   * @return the mapper for the given type, or null if it could not be prepared (the REST layer then uses its default)
   */
  @Override
  public ObjectMapper getContext( Class<?> objectType ) {
    if ( objectType == null ) {
      return null;
    }
    try {
      synchronized ( types ) {
        if ( !types.contains( objectType ) ) {
          // fail early, as the old context did, if the class cannot be bound
          mapper.getSerializerProviderInstance();
          mapper.constructType( objectType );
          types.add( objectType );
        }
      }
      return mapper;
    } catch ( RuntimeException e ) {
      logger.error( "Error creating JSON context for class " + objectType, e );
    }
    return null;
  }

  /** @return a snapshot of the types known so far */
  @SuppressWarnings( "rawtypes" )
  public List<Class> getTypes() {
    return Collections.unmodifiableList( new ArrayList<Class>( types ) );
  }

}
