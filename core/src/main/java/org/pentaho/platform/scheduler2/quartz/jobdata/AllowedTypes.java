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

import java.io.ObjectInputFilter;
import java.util.Set;

/**
 * The only kinds of value a schedule's stored data may hold (CWBA-613). The same list governs both formats: the JSON
 * format names nothing else, and data in the old Java-serialized format is read only through {@link #FILTER}, which
 * refuses every other class before anything of it is created.
 */
public final class AllowedTypes {

  /** Classes whose fields are stored as they are: a schedule's output target and its availability window. */
  public static final Set<String> BEANS = Set.of(
    "org.pentaho.platform.web.http.api.resources.RepositoryFileStreamProvider",
    "org.pentaho.platform.web.http.api.resources.CloudOutputStreamProvider",
    "org.pentaho.platform.scheduler2.quartz.QuartzSchedulerAvailability",
    "org.quartz.impl.calendar.BaseCalendar" );

  /** Everything the old format may name, besides {@link #BEANS}. */
  static final Set<String> SERIALIZED = Set.of(
    "java.lang.Number", "java.lang.Integer", "java.lang.Long", "java.lang.Short", "java.lang.Byte",
    "java.lang.Double", "java.lang.Float", "java.lang.Boolean", "java.lang.Character",
    "java.math.BigDecimal", "java.math.BigInteger",
    "java.util.Date", "java.sql.Date", "java.sql.Timestamp", "java.util.Locale",
    "java.util.TimeZone", "java.util.SimpleTimeZone", "sun.util.calendar.ZoneInfo",
    "java.util.HashMap", "java.util.LinkedHashMap", "java.util.TreeMap", "java.util.Hashtable",
    "java.util.ArrayList", "java.util.LinkedList", "java.util.Arrays$ArrayList",
    "java.util.HashSet", "java.util.LinkedHashSet", "java.util.TreeSet",
    "java.util.Collections$UnmodifiableMap", "java.util.Collections$UnmodifiableCollection",
    "java.util.Collections$UnmodifiableList", "java.util.Collections$UnmodifiableRandomAccessList",
    "java.util.Collections$UnmodifiableSet", "java.util.Collections$EmptyList", "java.util.Collections$EmptyMap",
    "java.util.Collections$EmptySet", "java.util.Collections$SingletonList", "java.util.Collections$SingletonMap",
    "java.util.Collections$SingletonSet", "java.util.CollSer", "java.util.ImmutableCollections$List12", "java.util.ImmutableCollections$ListN",
    "java.util.ImmutableCollections$Set12", "java.util.ImmutableCollections$SetN", "java.util.ImmutableCollections$Map1",
    "java.util.ImmutableCollections$MapN",
    "[Ljava.lang.String;", "[Ljava.lang.Object;",
    // checked when HashMap, HashSet and Hashtable size their tables, and inside numbers and time zones; no objects
    "[Ljava.util.Map$Entry;", "[B", "[I", "[J",
    "org.quartz.JobDataMap", "org.quartz.utils.StringKeyDirtyFlagMap", "org.quartz.utils.DirtyFlagMap" );

  /** Limits on one stored value in the old format. */
  static final long MAX_BYTES = 4L * 1024 * 1024;
  static final long MAX_DEPTH = 20;
  static final long MAX_REFERENCES = 100_000;
  static final long MAX_ARRAY = 100_000;

  /** The class the filter refused last on this thread, to name it in the error (a class name, never data). */
  static final ThreadLocal<String> REFUSED = new ThreadLocal<>();

  /**
   * Allows the listed classes only, within the limits. A class that isn't listed is refused when its name is read,
   * before any object of it exists; so is anything that needs a proxy or a class not found here.
   */
  public static final ObjectInputFilter FILTER = info -> {
    if ( info.depth() > MAX_DEPTH || info.references() > MAX_REFERENCES || info.streamBytes() > MAX_BYTES
      || info.arrayLength() > MAX_ARRAY ) {
      REFUSED.set( "(over the size limits)" );
      return ObjectInputFilter.Status.REJECTED;
    }
    Class<?> type = info.serialClass();
    if ( type == null ) {
      return ObjectInputFilter.Status.UNDECIDED;
    }
    String name = type.getName();
    if ( SERIALIZED.contains( name ) || BEANS.contains( name ) ) {
      return ObjectInputFilter.Status.ALLOWED;
    }
    REFUSED.set( name );
    return ObjectInputFilter.Status.REJECTED;
  };

  private AllowedTypes() {
  }
}
