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

package org.pentaho.platform.scheduler2.quartz.jobdata;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InvalidClassException;
import java.io.ObjectInputStream;
import java.io.Serializable;
import java.lang.reflect.Array;
import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.Modifier;
import java.math.BigDecimal;
import java.math.BigInteger;
import java.sql.Timestamp;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Date;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Hashtable;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.LinkedList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TimeZone;
import java.util.TreeMap;
import java.util.TreeSet;

import com.fasterxml.jackson.core.JsonFactory;
import com.fasterxml.jackson.core.JsonGenerator;
import com.fasterxml.jackson.core.JsonParser;
import com.fasterxml.jackson.core.JsonToken;
import com.fasterxml.jackson.core.StreamReadConstraints;
import org.quartz.JobDataMap;

/**
 * How a schedule's data (Quartz job data, trigger data and calendars) is stored: as JSON, each value with its type
 * (CWBA-613). Only the kinds of value in {@link AllowedTypes} can be stored or read back; the JSON names no class
 * outside that list, and nothing in it is run when it is read.
 *
 * <p>Data written by an earlier release is in Java's serialized format. {@link #read(byte[])} reads it only through
 * {@link AllowedTypes#FILTER}; at start-up {@link SerializedJobDataConversion} rewrites it as JSON once.</p>
 */
public final class JobDataFormat {

  /** The first field of every stored value; also how the format is told apart from the old one. */
  static final String MARK = "helixScheduleData";
  static final int VERSION = 1;

  private static final JsonFactory JSON = JsonFactory.builder()
    .streamReadConstraints( StreamReadConstraints.builder().maxNestingDepth( 64 ).maxStringLength( 4 * 1024 * 1024 ).build() )
    .build();

  private JobDataFormat() {
  }

  /** Whether these stored bytes are in the old, Java-serialized format. */
  public static boolean isSerialized( byte[] bytes ) {
    return bytes != null && bytes.length >= 2 && ( bytes[ 0 ] & 0xFF ) == 0xAC && ( bytes[ 1 ] & 0xFF ) == 0xED;
  }

  /** Whether these stored bytes are in this format. */
  public static boolean isJson( byte[] bytes ) {
    if ( bytes == null ) {
      return false;
    }
    for ( byte b : bytes ) {
      if ( b == '{' ) {
        return true;
      }
      if ( !Character.isWhitespace( b ) ) {
        return false;
      }
    }
    return false;
  }

  /**
   * The stored form of a value. Fails, naming the kind of value only, for anything {@link AllowedTypes} doesn't list,
   * so a schedule that can't be stored safely is refused when it is saved.
   */
  public static byte[] write( Object value ) throws IOException {
    ByteArrayOutputStream out = new ByteArrayOutputStream();
    try ( JsonGenerator g = JSON.createGenerator( out ) ) {
      g.writeStartObject();
      g.writeNumberField( MARK, VERSION );
      g.writeFieldName( "value" );
      writeValue( g, value, 0 );
      g.writeEndObject();
    }
    return out.toByteArray();
  }

  /** A stored value, in either format; {@code null} for no bytes. */
  public static Object read( byte[] bytes ) throws IOException {
    if ( bytes == null || bytes.length == 0 ) {
      return null;
    }
    if ( isSerialized( bytes ) ) {
      return readSerialized( bytes );
    }
    if ( !isJson( bytes ) ) {
      throw new IOException( "Stored schedule data in an unknown format" );
    }
    try ( JsonParser p = JSON.createParser( bytes ) ) {
      expect( p.nextToken(), JsonToken.START_OBJECT );
      expect( p.nextToken(), JsonToken.FIELD_NAME );
      if ( !MARK.equals( p.currentName() ) ) {
        throw new IOException( "Stored schedule data in an unknown format" );
      }
      expect( p.nextToken(), JsonToken.VALUE_NUMBER_INT );
      if ( p.getIntValue() != VERSION ) {
        throw new IOException( "Stored schedule data of a later version (" + p.getIntValue() + ")" );
      }
      expect( p.nextToken(), JsonToken.FIELD_NAME );
      if ( !"value".equals( p.currentName() ) ) {
        throw new IOException( "Stored schedule data without a value" );
      }
      p.nextToken();
      Object value = readValue( p, 0 );
      expect( p.nextToken(), JsonToken.END_OBJECT );
      return value;
    }
  }

  /**
   * Reads data in the old format through {@link AllowedTypes#FILTER} only. Every class in the bytes is checked
   * against the list when its name is read; one that isn't listed ends the read before anything of it is made.
   */
  static Object readSerialized( byte[] bytes ) throws IOException {
    try ( ObjectInputStream in = new ObjectInputStream( new ByteArrayInputStream( bytes ) ) {
      @Override
      protected Class<?> resolveProxyClass( String[] interfaces ) throws IOException {
        throw new InvalidClassException( "proxy classes are not allowed in schedule data" );
      }
    } ) {
      AllowedTypes.REFUSED.remove();
      in.setObjectInputFilter( AllowedTypes.FILTER );
      return in.readObject();
    } catch ( InvalidClassException e ) {
      String refused = AllowedTypes.REFUSED.get();
      throw new InvalidClassException( refused == null ? e.getMessage() : "Stored schedule data holds a value of type "
        + refused + ", which isn't allowed" );
    } catch ( ClassNotFoundException e ) {
      throw new InvalidClassException( "Stored schedule data names a class this server doesn't have" );
    }
  }

  // ---- writing

  private static void writeValue( JsonGenerator g, Object v, int depth ) throws IOException {
    if ( depth > 32 ) {
      throw new IOException( "Schedule data nested too deeply" );
    }
    if ( v == null ) {
      g.writeNull();
    } else if ( v instanceof String s ) {
      g.writeString( s );
    } else if ( v instanceof Boolean b ) {
      g.writeBoolean( b );
    } else if ( v.getClass() == Integer.class ) {
      typed( g, "int" ).writeNumberField( "v", (Integer) v );
      g.writeEndObject();
    } else if ( v.getClass() == Long.class || v.getClass() == Short.class || v.getClass() == Byte.class
      || v.getClass() == Double.class || v.getClass() == Float.class || v.getClass() == BigDecimal.class
      || v.getClass() == BigInteger.class ) {
      typed( g, v.getClass().getSimpleName().toLowerCase( Locale.ROOT ) ).writeStringField( "v", v.toString() );
      g.writeEndObject();
    } else if ( v instanceof Character c ) {
      typed( g, "char" ).writeStringField( "v", String.valueOf( c ) );
      g.writeEndObject();
    } else if ( v.getClass() == Timestamp.class ) {
      Timestamp t = (Timestamp) v;
      typed( g, "timestamp" ).writeNumberField( "v", t.getTime() );
      g.writeNumberField( "nanos", t.getNanos() );
      g.writeEndObject();
    } else if ( v.getClass() == java.sql.Date.class ) {
      typed( g, "sqldate" ).writeNumberField( "v", ( (Date) v ).getTime() );
      g.writeEndObject();
    } else if ( v.getClass() == Date.class ) {
      typed( g, "date" ).writeNumberField( "v", ( (Date) v ).getTime() );
      g.writeEndObject();
    } else if ( v instanceof Locale l ) {
      typed( g, "locale" ).writeStringField( "language", l.getLanguage() );
      g.writeStringField( "country", l.getCountry() );
      g.writeStringField( "variant", l.getVariant() );
      g.writeStringField( "tag", l.toLanguageTag() );
      g.writeEndObject();
    } else if ( v instanceof TimeZone z ) {
      typed( g, "timezone" ).writeStringField( "v", z.getID() );
      g.writeEndObject();
    } else if ( v instanceof Map<?, ?> m ) {
      typed( g, "map" ).writeStringField( "kind", mapKind( m ) );
      g.writeArrayFieldStart( "entries" );
      for ( Map.Entry<?, ?> e : m.entrySet() ) {
        g.writeStartArray();
        writeValue( g, e.getKey(), depth + 1 );
        writeValue( g, e.getValue(), depth + 1 );
        g.writeEndArray();
      }
      g.writeEndArray();
      g.writeEndObject();
    } else if ( v instanceof List<?> || v instanceof Set<?> ) {
      typed( g, v instanceof List ? "list" : "set" ).writeStringField( "kind", collectionKind( (Collection<?>) v ) );
      items( g, (Collection<?>) v, depth );
      g.writeEndObject();
    } else if ( v.getClass() == String[].class || v.getClass() == Object[].class ) {
      typed( g, "array" ).writeStringField( "of", v.getClass() == String[].class ? "String" : "Object" );
      items( g, java.util.Arrays.asList( (Object[]) v ), depth );
      g.writeEndObject();
    } else if ( AllowedTypes.BEANS.contains( v.getClass().getName() ) ) {
      typed( g, "bean" ).writeStringField( "class", v.getClass().getName() );
      g.writeArrayFieldStart( "fields" );
      for ( Field f : storedFields( v.getClass() ) ) {
        g.writeStartArray();
        g.writeString( f.getDeclaringClass().getName() );
        g.writeString( f.getName() );
        try {
          writeValue( g, f.get( v ), depth + 1 );
        } catch ( IllegalAccessException e ) {
          throw new IOException( "Can't read " + f, e );
        }
        g.writeEndArray();
      }
      g.writeEndArray();
      g.writeEndObject();
    } else {
      throw new IOException( "A schedule can't store a value of type " + v.getClass().getName() );
    }
  }

  private static JsonGenerator typed( JsonGenerator g, String type ) throws IOException {
    g.writeStartObject();
    g.writeStringField( "t", type );
    return g;
  }

  private static void items( JsonGenerator g, Collection<?> c, int depth ) throws IOException {
    g.writeArrayFieldStart( "items" );
    for ( Object o : c ) {
      writeValue( g, o, depth + 1 );
    }
    g.writeEndArray();
  }

  private static String mapKind( Map<?, ?> m ) throws IOException {
    if ( m instanceof JobDataMap ) {
      return "JobDataMap";
    }
    if ( m instanceof TreeMap<?, ?> t ) {
      if ( t.comparator() != null ) {
        throw new IOException( "A schedule can't store a sorted map with its own order" );
      }
      return "TreeMap";
    }
    return m instanceof LinkedHashMap ? "LinkedHashMap" : m instanceof Hashtable ? "Hashtable" : "HashMap";
  }

  private static String collectionKind( Collection<?> c ) throws IOException {
    if ( c instanceof TreeSet<?> t ) {
      if ( t.comparator() != null ) {
        throw new IOException( "A schedule can't store a sorted set with its own order" );
      }
      return "TreeSet";
    }
    return c instanceof LinkedList ? "LinkedList" : c instanceof LinkedHashSet ? "LinkedHashSet"
      : c instanceof Set ? "HashSet" : "ArrayList";
  }

  /** The fields Java serialization would store: those of each serializable class, not static, not transient. */
  static List<Field> storedFields( Class<?> type ) {
    List<Field> fields = new ArrayList<>();
    for ( Class<?> c = type; c != null && Serializable.class.isAssignableFrom( c ); c = c.getSuperclass() ) {
      for ( Field f : c.getDeclaredFields() ) {
        int m = f.getModifiers();
        if ( !Modifier.isStatic( m ) && !Modifier.isTransient( m ) ) {
          f.setAccessible( true );
          fields.add( f );
        }
      }
    }
    return fields;
  }

  // ---- reading

  private static Object readValue( JsonParser p, int depth ) throws IOException {
    if ( depth > 32 ) {
      throw new IOException( "Schedule data nested too deeply" );
    }
    JsonToken t = p.currentToken();
    switch ( t ) {
      case VALUE_NULL:
        return null;
      case VALUE_STRING:
        return p.getText();
      case VALUE_TRUE:
        return Boolean.TRUE;
      case VALUE_FALSE:
        return Boolean.FALSE;
      case START_OBJECT:
        break;
      default:
        throw new IOException( "Unexpected " + t + " in stored schedule data" );
    }
    expectField( p, "t" );
    String type = p.nextTextValue();
    switch ( type ) {
      case "int":
        expectField( p, "v" );
        expect( p.nextToken(), JsonToken.VALUE_NUMBER_INT );
        return end( p, p.getIntValue() );
      case "long":
        return end( p, Long.valueOf( text( p, "v" ) ) );
      case "short":
        return end( p, Short.valueOf( text( p, "v" ) ) );
      case "byte":
        return end( p, Byte.valueOf( text( p, "v" ) ) );
      case "double":
        return end( p, Double.valueOf( text( p, "v" ) ) );
      case "float":
        return end( p, Float.valueOf( text( p, "v" ) ) );
      case "bigdecimal":
        return end( p, new BigDecimal( text( p, "v" ) ) );
      case "biginteger":
        return end( p, new BigInteger( text( p, "v" ) ) );
      case "char": {
        String c = text( p, "v" );
        if ( c.length() != 1 ) {
          throw new IOException( "Bad character in stored schedule data" );
        }
        return end( p, c.charAt( 0 ) );
      }
      case "date":
        return end( p, new Date( number( p, "v" ) ) );
      case "sqldate":
        return end( p, new java.sql.Date( number( p, "v" ) ) );
      case "timestamp": {
        Timestamp ts = new Timestamp( number( p, "v" ) );
        ts.setNanos( (int) number( p, "nanos" ) );
        return end( p, ts );
      }
      case "locale": {
        Locale l = new Locale( text( p, "language" ), text( p, "country" ), text( p, "variant" ) );
        String tag = text( p, "tag" );
        return end( p, l.toLanguageTag().equals( tag ) ? l : Locale.forLanguageTag( tag ) );
      }
      case "timezone":
        return end( p, TimeZone.getTimeZone( text( p, "v" ) ) );
      case "map":
        return readMap( p, text( p, "kind" ), depth );
      case "list":
      case "set":
        return readCollection( p, type, text( p, "kind" ), depth );
      case "array": {
        String of = text( p, "of" );
        List<Object> items = new ArrayList<>();
        readItems( p, items, depth );
        Object array = Array.newInstance( "String".equals( of ) ? String.class : Object.class, items.size() );
        for ( int i = 0; i < items.size(); i++ ) {
          Array.set( array, i, items.get( i ) );
        }
        return end( p, array );
      }
      case "bean":
        return readBean( p, text( p, "class" ), depth );
      default:
        throw new IOException( "Unknown kind of value in stored schedule data: " + type );
    }
  }

  private static Object readMap( JsonParser p, String kind, int depth ) throws IOException {
    Map<Object, Object> m;
    switch ( kind ) {
      case "JobDataMap":
      case "HashMap":
        m = new HashMap<>();
        break;
      case "LinkedHashMap":
        m = new LinkedHashMap<>();
        break;
      case "TreeMap":
        m = new TreeMap<>();
        break;
      case "Hashtable":
        m = new Hashtable<>();
        break;
      default:
        throw new IOException( "Unknown kind of map in stored schedule data: " + kind );
    }
    expectField( p, "entries" );
    expect( p.nextToken(), JsonToken.START_ARRAY );
    while ( p.nextToken() != JsonToken.END_ARRAY ) {
      expect( p.currentToken(), JsonToken.START_ARRAY );
      p.nextToken();
      Object key = readValue( p, depth + 1 );
      p.nextToken();
      Object value = readValue( p, depth + 1 );
      expect( p.nextToken(), JsonToken.END_ARRAY );
      m.put( key, value );
    }
    if ( "JobDataMap".equals( kind ) ) {
      for ( Object key : m.keySet() ) {
        if ( !( key instanceof String ) ) {
          throw new IOException( "Stored job data with a key that isn't text" );
        }
      }
      return end( p, new JobDataMap( m ) );
    }
    return end( p, m );
  }

  private static Object readCollection( JsonParser p, String type, String kind, int depth ) throws IOException {
    Collection<Object> c;
    switch ( type + ":" + kind ) {
      case "list:ArrayList":
        c = new ArrayList<>();
        break;
      case "list:LinkedList":
        c = new LinkedList<>();
        break;
      case "set:HashSet":
        c = new HashSet<>();
        break;
      case "set:LinkedHashSet":
        c = new LinkedHashSet<>();
        break;
      case "set:TreeSet":
        c = new TreeSet<>();
        break;
      default:
        throw new IOException( "Unknown kind of collection in stored schedule data: " + kind );
    }
    readItems( p, c, depth );
    return end( p, c );
  }

  private static void readItems( JsonParser p, Collection<Object> into, int depth ) throws IOException {
    expectField( p, "items" );
    expect( p.nextToken(), JsonToken.START_ARRAY );
    while ( p.nextToken() != JsonToken.END_ARRAY ) {
      into.add( readValue( p, depth + 1 ) );
    }
  }

  private static Object readBean( JsonParser p, String className, int depth ) throws IOException {
    if ( !AllowedTypes.BEANS.contains( className ) ) {
      throw new IOException( "Stored schedule data names a class that isn't allowed" );
    }
    Class<?> type;
    try {
      type = Class.forName( className, false, JobDataFormat.class.getClassLoader() );
    } catch ( ClassNotFoundException e ) {
      throw new IOException( "Stored schedule data names a class this server doesn't have: " + className );
    }
    Object bean = newInstance( type );
    Map<String, Field> fields = new HashMap<>();
    for ( Field f : storedFields( type ) ) {
      fields.put( f.getDeclaringClass().getName() + "#" + f.getName(), f );
    }
    expectField( p, "fields" );
    expect( p.nextToken(), JsonToken.START_ARRAY );
    while ( p.nextToken() != JsonToken.END_ARRAY ) {
      expect( p.currentToken(), JsonToken.START_ARRAY );
      String declaring = p.nextTextValue();
      String name = p.nextTextValue();
      p.nextToken();
      Object value = readValue( p, depth + 1 );
      expect( p.nextToken(), JsonToken.END_ARRAY );
      Field f = fields.get( declaring + "#" + name );
      if ( f == null ) {
        continue; // a field this version doesn't have, as Java serialization would skip it
      }
      try {
        f.set( bean, value );
      } catch ( IllegalArgumentException | IllegalAccessException e ) {
        throw new IOException( "Stored value doesn't fit " + type.getSimpleName() + "." + name );
      }
    }
    return end( p, bean );
  }

  /** As Java serialization makes one: only the constructor of the first class that isn't serializable runs. */
  @SuppressWarnings( "sunapi" )
  private static Object newInstance( Class<?> type ) throws IOException {
    try {
      Class<?> base = type;
      while ( base != null && Serializable.class.isAssignableFrom( base ) ) {
        base = base.getSuperclass();
      }
      Constructor<?> plain = ( base == null ? Object.class : base ).getDeclaredConstructor();
      Constructor<?> make = sun.reflect.ReflectionFactory.getReflectionFactory().newConstructorForSerialization( type, plain );
      return make.newInstance();
    } catch ( ReflectiveOperationException | RuntimeException e ) {
      throw new IOException( "Can't make a " + type.getSimpleName() + " from stored schedule data", e );
    }
  }

  // ---- parser helpers

  private static <T> T end( JsonParser p, T value ) throws IOException {
    expect( p.nextToken(), JsonToken.END_OBJECT );
    return value;
  }

  private static void expectField( JsonParser p, String name ) throws IOException {
    if ( p.nextToken() != JsonToken.FIELD_NAME || !name.equals( p.currentName() ) ) {
      throw new IOException( "Stored schedule data: expected \"" + name + "\"" );
    }
  }

  private static String text( JsonParser p, String name ) throws IOException {
    expectField( p, name );
    if ( p.nextToken() != JsonToken.VALUE_STRING ) {
      throw new IOException( "Stored schedule data: \"" + name + "\" isn't text" );
    }
    return p.getText();
  }

  private static long number( JsonParser p, String name ) throws IOException {
    expectField( p, name );
    expect( p.nextToken(), JsonToken.VALUE_NUMBER_INT );
    return p.getLongValue();
  }

  private static void expect( JsonToken actual, JsonToken wanted ) throws IOException {
    if ( actual != wanted ) {
      throw new IOException( "Stored schedule data: expected " + wanted + ", found " + actual );
    }
  }
}
