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
package org.pentaho.platform.scheduler2.quartz.merge;

import org.quartz.Calendar;
import org.quartz.CalendarIntervalTrigger;
import org.quartz.CronTrigger;
import org.quartz.DailyTimeIntervalTrigger;
import org.quartz.JobDetail;
import org.quartz.JobKey;
import org.quartz.SimpleTrigger;
import org.quartz.Trigger;
import org.quartz.impl.jdbcjobstore.JobStoreTX;
import org.quartz.impl.matchers.GroupMatcher;
import org.quartz.spi.OperableTrigger;

import java.io.ByteArrayOutputStream;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.ObjectOutputStream;
import java.io.OutputStreamWriter;
import java.io.PrintWriter;
import java.io.Serializable;
import java.lang.reflect.Method;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Base64;
import java.util.Date;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.Set;
import java.util.TreeMap;

/**
 * CWBA-609: merges the schedule stores of several servers into the one shared store they will use from now on.
 *
 * <p>Two schedules are the same schedule when their owner, input file, trigger, output folder and parameters match;
 * the tool keeps the copy from the first source listed and reports every dropped copy with the server it came from.
 * It runs as a dry run unless {@code --apply} is given, and refuses a target store that already holds schedules
 * unless {@code --into-existing} is given (the target's schedules then count as kept first and are never changed).</p>
 *
 * <p>The tool never signs in to the platform and never runs or creates a schedule as any user: it copies the stored
 * schedule records as they are, so every schedule keeps its original owner, id, parameters, next run time and paused
 * state. Source stores are opened with read-only connections and are never changed or deleted from. Run history and
 * other per-server tables are not copied.</p>
 *
 * <pre>
 * java -cp "&lt;webapp&gt;/WEB-INF/lib/*:&lt;solutions&gt;/system/scheduler-plugin/lib/*:&lt;tomcat&gt;/lib/*" \
 *   org.pentaho.platform.scheduler2.quartz.merge.ScheduleStoreMerge --config merge.properties [--apply]
 *   [--into-existing] [--report report.txt]
 * </pre>
 *
 * The configuration file names the stores; it holds database passwords, so keep it readable by its owner only:
 * <pre>
 * sources = server1, server2          # order decides which copy is kept
 * source.server1.url = jdbc:postgresql://db1/quartz
 * source.server1.user = ...
 * source.server1.password = ...
 * target.url = jdbc:postgresql://shared/quartz
 * target.user = ...
 * target.password = ...
 * # optional, globally or per store (source.NAME.x / target.x):
 * tablePrefix = QRTZ6_
 * instanceName = PentahoQuartzScheduler
 * driverDelegateClass = org.quartz.impl.jdbcjobstore.PostgreSQLDelegate
 * </pre>
 */
public class ScheduleStoreMerge {

  public static final String TARGET = "target";
  public static final int EXIT_OK = 0;
  public static final int EXIT_ERROR = 1;
  public static final int EXIT_REFUSED = 2;

  static final String ACTION_USER = "ActionAdapterQuartzJob-ActionUser";
  static final String STREAM_PROVIDER = "ActionAdapterQuartzJob-StreamProvider";
  static final String STREAM_PROVIDER_INPUT_FILE = "ActionAdapterQuartzJob-StreamProvider-InputFile";
  static final String INLINE_INPUT = "input file =";
  static final String INLINE_OUTPUT = ":output file=";

  /** Job data that says nothing about what the schedule does: bookkeeping, or compared on its own. */
  static final Set<String> NOT_COMPARED = Set.of( ACTION_USER, STREAM_PROVIDER, STREAM_PROVIDER_INPUT_FILE,
    "lineage-id", "startTime", "uiPassParam", "QuartzScheduler-LastExecutionTime", "previousTriggerNow",
    "ActionAdapterQuartzJob-Restart" );

  /** One store the tool reads from or writes to. */
  public static final class StoreConfig {
    final String name;
    final String url;
    final String user;
    final String password;
    final String tablePrefix;
    final String instanceName;
    final String delegate;

    public StoreConfig( String name, String url, String user, String password, String tablePrefix,
                        String instanceName, String delegate ) {
      this.name = name;
      this.url = url;
      this.user = user;
      this.password = password;
      this.tablePrefix = tablePrefix;
      this.instanceName = instanceName;
      this.delegate = delegate;
    }
  }

  /** A schedule as read from a store: one job and its triggers (Pentaho jobs have one trigger each). */
  static final class Entry {
    final String server;
    final JobDetail job;
    final List<OperableTrigger> triggers = new ArrayList<>();
    final List<Boolean> paused = new ArrayList<>();
    final Map<String, Calendar> calendars = new LinkedHashMap<>();
    String signature;

    Entry( String server, JobDetail job ) {
      this.server = server;
      this.job = job;
    }

    String owner() {
      return job.getKey().getGroup();
    }

    String name() {
      String n = job.getKey().getName();
      String[] parts = n.split( n.contains( "\t" ) ? "\t" : ":" );
      return parts.length >= 3 ? parts[ 1 ] : n;
    }

    String id() {
      return job.getKey().getName().replace( '\t', ' ' );
    }
  }

  /** What one run found and did; also what the report is made from. */
  public static final class Result {
    final List<Entry> kept = new ArrayList<>();
    final List<Entry> existing = new ArrayList<>();
    final List<String[]> dropped = new ArrayList<>(); // server, owner, name, id, kept server, kept id
    final List<String[]> conflicts = new ArrayList<>(); // server, owner, name, id, reason
    final List<String> warnings = new ArrayList<>();
    final Map<String, Integer> readPerSource = new LinkedHashMap<>();
    int targetJobs;
    boolean refused;
    boolean applied;
    int written;
    String failure;

    public boolean refused() {
      return refused;
    }

    public int keptCount() {
      return kept.size();
    }

    public int droppedCount() {
      return dropped.size();
    }

    public int conflictCount() {
      return conflicts.size();
    }

    public int written() {
      return written;
    }

    public String failure() {
      return failure;
    }
  }

  private final List<StoreConfig> sources;
  private final StoreConfig target;
  private final boolean apply;
  private final boolean intoExisting;

  public ScheduleStoreMerge( List<StoreConfig> sources, StoreConfig target, boolean apply, boolean intoExisting ) {
    this.sources = sources;
    this.target = target;
    this.apply = apply;
    this.intoExisting = intoExisting;
  }

  public static void main( String[] args ) {
    System.exit( run( args, new PrintWriter( new OutputStreamWriter( System.out, StandardCharsets.UTF_8 ), true ) ) );
  }

  static int run( String[] args, PrintWriter out ) {
    String config = null;
    String reportFile = null;
    boolean apply = false;
    boolean intoExisting = false;
    for ( int i = 0; i < args.length; i++ ) {
      switch ( args[ i ] ) {
        case "--config":
          config = i + 1 < args.length ? args[ ++i ] : null;
          break;
        case "--report":
          reportFile = i + 1 < args.length ? args[ ++i ] : null;
          break;
        case "--apply":
          apply = true;
          break;
        case "--into-existing":
          intoExisting = true;
          break;
        default:
          out.println( "Unknown option: " + args[ i ] );
          return usage( out );
      }
    }
    if ( config == null ) {
      return usage( out );
    }
    Properties p = new Properties();
    try ( InputStream in = new FileInputStream( config ) ) {
      p.load( in );
    } catch ( IOException e ) {
      out.println( "Cannot read " + config + ": " + e.getMessage() );
      return EXIT_ERROR;
    }
    try {
      ScheduleStoreMerge merge = fromProperties( p, apply, intoExisting );
      Result r = merge.merge();
      String report = merge.report( r );
      out.print( report );
      out.flush();
      if ( reportFile != null ) {
        try ( PrintWriter w = new PrintWriter( new OutputStreamWriter( new FileOutputStream( reportFile ),
          StandardCharsets.UTF_8 ) ) ) {
          w.print( report );
        }
      }
      return r.refused ? EXIT_REFUSED : r.failure != null ? EXIT_ERROR : EXIT_OK;
    } catch ( IllegalArgumentException e ) {
      out.println( e.getMessage() );
      return usage( out );
    } catch ( Exception e ) {
      out.println( "The merge stopped: " + e );
      return EXIT_ERROR;
    }
  }

  private static int usage( PrintWriter out ) {
    out.println( "Usage: ScheduleStoreMerge --config merge.properties [--apply] [--into-existing] [--report FILE]" );
    out.println( "Without --apply it only reports what it would do." );
    return EXIT_ERROR;
  }

  static ScheduleStoreMerge fromProperties( Properties p, boolean apply, boolean intoExisting ) {
    String names = p.getProperty( "sources", "" ).trim();
    if ( names.isEmpty() ) {
      throw new IllegalArgumentException( "The configuration names no sources (sources = name1, name2)." );
    }
    List<StoreConfig> sources = new ArrayList<>();
    for ( String n : names.split( "\\s*,\\s*" ) ) {
      if ( TARGET.equals( n ) ) {
        throw new IllegalArgumentException( "\"target\" cannot be a source name." );
      }
      sources.add( store( p, "source." + n + ".", n ) );
    }
    return new ScheduleStoreMerge( sources, store( p, "target.", TARGET ), apply, intoExisting );
  }

  private static StoreConfig store( Properties p, String prefix, String name ) {
    String url = p.getProperty( prefix + "url" );
    if ( url == null || url.isBlank() ) {
      throw new IllegalArgumentException( "Missing " + prefix + "url" );
    }
    return new StoreConfig( name, url.trim(), p.getProperty( prefix + "user" ), p.getProperty( prefix + "password" ),
      setting( p, prefix, "tablePrefix", "QRTZ6_" ), setting( p, prefix, "instanceName", "PentahoQuartzScheduler" ),
      setting( p, prefix, "driverDelegateClass", "org.quartz.impl.jdbcjobstore.StdJDBCDelegate" ) );
  }

  private static String setting( Properties p, String prefix, String key, String dflt ) {
    return p.getProperty( prefix + key, p.getProperty( key, dflt ) ).trim();
  }

  /** Reads every store, decides what to keep and, with {@code --apply}, writes the kept schedules to the target. */
  public Result merge() throws Exception {
    Result r = new Result();
    JobStoreTX tgt = StoreAccess.open( target, false );
    try {
      r.targetJobs = tgt.getNumberOfJobs();
      if ( r.targetJobs > 0 && !intoExisting ) {
        r.refused = true;
        return r;
      }
      Map<String, Entry> bySignature = new HashMap<>();
      Map<String, Entry> byKey = new HashMap<>();
      Set<String> calendarNames = new java.util.HashSet<>();
      if ( r.targetJobs > 0 ) {
        for ( Entry e : read( tgt, TARGET, r ) ) {
          r.existing.add( e );
          bySignature.putIfAbsent( e.signature, e );
          byKey.put( e.job.getKey().toString(), e );
        }
        calendarNames.addAll( tgt.getCalendarNames() );
      }
      for ( StoreConfig s : sources ) {
        JobStoreTX src = StoreAccess.open( s, true );
        try {
          List<Entry> entries = read( src, s.name, r );
          r.readPerSource.put( s.name, entries.size() );
          for ( Entry e : entries ) {
            classify( e, bySignature, byKey, calendarNames, r );
          }
        } finally {
          src.shutdown();
        }
      }
      if ( apply ) {
        r.applied = true;
        for ( Entry e : r.kept ) {
          try {
            write( tgt, e );
          } catch ( Exception ex ) {
            // stop at the first failure; a second run with --into-existing skips what is already there
            r.failure = e.server + ": " + e.id() + ": " + ex;
            break;
          }
          r.written++;
        }
      }
      return r;
    } finally {
      tgt.shutdown();
    }
  }

  private void classify( Entry e, Map<String, Entry> bySignature, Map<String, Entry> byKey, Set<String> calendarNames,
                         Result r ) {
    Entry same = bySignature.get( e.signature );
    if ( same != null ) {
      r.dropped.add( new String[] { e.server, e.owner(), e.name(), e.id(), same.server, same.id() } );
      return;
    }
    if ( e.triggers.isEmpty() ) {
      r.conflicts.add( new String[] { e.server, e.owner(), e.name(), e.id(), "has no trigger, so it never runs" } );
      return;
    }
    String key = e.job.getKey().toString();
    Entry clash = byKey.get( key );
    if ( clash != null ) {
      r.conflicts.add( new String[] { e.server, e.owner(), e.name(), e.id(),
        "same id as a different schedule from " + clash.server + "; that one is kept" } );
      return;
    }
    for ( String cal : e.calendars.keySet() ) {
      if ( calendarNames.contains( cal ) ) {
        r.conflicts.add( new String[] { e.server, e.owner(), e.name(), e.id(),
          "its calendar name " + cal + " is already used in the target" } );
        return;
      }
    }
    Object owner = e.job.getJobDataMap().get( ACTION_USER );
    if ( owner == null || owner.toString().isEmpty() ) {
      r.warnings.add( e.server + ": " + e.id() + " names no run-as user; copied as it is" );
    } else if ( !owner.toString().equals( e.owner() ) ) {
      r.warnings.add( e.server + ": " + e.id() + " is owned by " + e.owner() + " but runs as " + owner
        + "; copied as it is" );
    }
    bySignature.put( e.signature, e );
    byKey.put( key, e );
    calendarNames.addAll( e.calendars.keySet() );
    r.kept.add( e );
  }

  private static List<Entry> read( JobStoreTX store, String server, Result r ) throws Exception {
    List<Entry> out = new ArrayList<>();
    for ( String group : sorted( store.getJobGroupNames() ) ) {
      for ( JobKey key : sorted( store.getJobKeys( GroupMatcher.jobGroupEquals( group ) ) ) ) {
        JobDetail job = store.retrieveJob( key );
        if ( job == null ) {
          continue; // removed while the store was read (a one-time schedule that just ran)
        }
        Entry e = new Entry( server, job );
        for ( OperableTrigger t : store.getTriggersForJob( key ) ) {
          e.triggers.add( t );
          Trigger.TriggerState state = store.getTriggerState( t.getKey() );
          e.paused.add( state == Trigger.TriggerState.PAUSED );
          if ( t.getCalendarName() != null && !e.calendars.containsKey( t.getCalendarName() ) ) {
            Calendar c = store.retrieveCalendar( t.getCalendarName() );
            if ( c != null ) {
              e.calendars.put( t.getCalendarName(), c );
            } else {
              r.warnings.add( server + ": " + e.id() + " names calendar " + t.getCalendarName()
                + " which is missing" );
            }
          }
        }
        e.signature = signature( e );
        out.add( e );
      }
    }
    return out;
  }

  private static <T extends Comparable<? super T>> List<T> sorted( java.util.Collection<T> c ) {
    List<T> l = new ArrayList<>( c );
    l.sort( null );
    return l;
  }

  private static void write( JobStoreTX tgt, Entry e ) throws Exception {
    for ( Map.Entry<String, Calendar> c : e.calendars.entrySet() ) {
      tgt.storeCalendar( c.getKey(), c.getValue(), false, false );
    }
    tgt.storeJob( e.job, false );
    for ( int i = 0; i < e.triggers.size(); i++ ) {
      OperableTrigger t = e.triggers.get( i );
      tgt.storeTrigger( t, false );
      if ( e.paused.get( i ) ) {
        tgt.pauseTrigger( t.getKey() );
      }
    }
  }

  /** Owner + input file + trigger + output folder + parameters, as one comparable string. */
  static String signature( Entry e ) {
    Map<String, Object> data = e.job.getJobDataMap().getWrappedMap();
    String[] files = files( data );
    TreeMap<String, String> params = new TreeMap<>();
    for ( Map.Entry<String, Object> d : data.entrySet() ) {
      if ( !NOT_COMPARED.contains( d.getKey() ) ) {
        params.put( d.getKey(), text( d.getValue() ) );
      }
    }
    List<String> triggers = new ArrayList<>();
    for ( OperableTrigger t : e.triggers ) {
      triggers.add( trigger( t, t.getCalendarName() == null ? null : e.calendars.get( t.getCalendarName() ) ) );
    }
    triggers.sort( null );
    return "owner=" + e.owner() + "\ninput=" + files[ 0 ] + "\noutputFolder=" + files[ 1 ] + "\ntrigger="
      + triggers + "\nparams=" + params + "\nclass=" + e.job.getJobClass().getName();
  }

  /** The input file and output folder of a schedule: from the stream provider, else from the job data. */
  static String[] files( Map<String, Object> data ) {
    String input = null;
    String output = null;
    Object sp = data.get( STREAM_PROVIDER );
    if ( sp != null ) {
      input = call( sp, "getInputFilePath" );
      output = call( sp, "getOutputFilePath" );
      if ( input == null && sp instanceof String ) {
        String s = (String) sp; // "input file = X:output file=Y", as older exports store it
        int o = s.indexOf( INLINE_OUTPUT );
        if ( s.startsWith( INLINE_INPUT ) && o > 0 ) {
          input = s.substring( INLINE_INPUT.length(), o ).trim();
          output = s.substring( o + INLINE_OUTPUT.length() ).trim();
        }
      }
    }
    if ( input == null && data.get( STREAM_PROVIDER_INPUT_FILE ) != null ) {
      input = data.get( STREAM_PROVIDER_INPUT_FILE ).toString();
    }
    return new String[] { input, folder( output ) };
  }

  private static String folder( String outputFile ) {
    if ( outputFile == null ) {
      return null;
    }
    int slash = outputFile.lastIndexOf( '/' );
    return slash < 0 ? outputFile : slash == 0 ? "/" : outputFile.substring( 0, slash );
  }

  private static String call( Object o, String method ) {
    try {
      Method m = o.getClass().getMethod( method );
      Object v = m.invoke( o );
      return v == null ? null : v.toString();
    } catch ( ReflectiveOperationException | RuntimeException ex ) {
      return null;
    }
  }

  static String trigger( Trigger t, Calendar cal ) {
    StringBuilder b = new StringBuilder();
    if ( t instanceof CronTrigger ) {
      // a cron schedule's start time is when it was saved, not part of what it does
      CronTrigger c = (CronTrigger) t;
      b.append( "cron " ).append( c.getCronExpression() ).append( " tz " )
        .append( c.getTimeZone() == null ? null : c.getTimeZone().getID() );
    } else {
      b.append( t.getClass().getSimpleName() ).append( " start " ).append( time( t.getStartTime() ) );
      if ( t instanceof SimpleTrigger ) {
        SimpleTrigger s = (SimpleTrigger) t;
        b.append( " every " ).append( s.getRepeatInterval() ).append( "ms x" ).append( s.getRepeatCount() );
      } else if ( t instanceof CalendarIntervalTrigger ) {
        CalendarIntervalTrigger c = (CalendarIntervalTrigger) t;
        b.append( " every " ).append( c.getRepeatInterval() ).append( ' ' ).append( c.getRepeatIntervalUnit() )
          .append( " tz " ).append( c.getTimeZone() == null ? null : c.getTimeZone().getID() );
      } else if ( t instanceof DailyTimeIntervalTrigger ) {
        DailyTimeIntervalTrigger d = (DailyTimeIntervalTrigger) t;
        b.append( " every " ).append( d.getRepeatInterval() ).append( ' ' ).append( d.getRepeatIntervalUnit() )
          .append( " days " ).append( d.getDaysOfWeek() ).append( ' ' ).append( d.getStartTimeOfDay() ).append( '-' )
          .append( d.getEndTimeOfDay() ).append( " x" ).append( d.getRepeatCount() );
      }
    }
    b.append( " end " ).append( time( t.getEndTime() ) ).append( " misfire " ).append( t.getMisfireInstruction() );
    if ( cal != null ) {
      b.append( " calendar " ).append( digest( cal ) );
    }
    return b.toString();
  }

  private static String time( Date d ) {
    return d == null ? "none" : String.valueOf( d.getTime() );
  }

  private static String text( Object v ) {
    if ( v instanceof Object[] ) {
      return Arrays.deepToString( (Object[]) v );
    }
    if ( v instanceof Date ) {
      return "date " + ( (Date) v ).getTime();
    }
    if ( v != null && v.getClass().isArray() ) {
      return v.getClass().getComponentType() + " array " + digest( v );
    }
    return String.valueOf( v );
  }

  /** Calendars have no equals; two with the same contents serialize to the same bytes. */
  private static String digest( Object o ) {
    try ( ByteArrayOutputStream bytes = new ByteArrayOutputStream();
          ObjectOutputStream out = new ObjectOutputStream( bytes ) ) {
      out.writeObject( o instanceof Serializable ? o : String.valueOf( o ) );
      out.flush();
      return Base64.getEncoder().encodeToString( MessageDigest.getInstance( "SHA-256" ).digest( bytes.toByteArray() ) );
    } catch ( IOException | NoSuchAlgorithmException e ) {
      return "unreadable " + o.getClass().getName() + "@" + System.identityHashCode( o );
    }
  }

  /** The text the tool prints and, with {@code --report}, saves. */
  public String report( Result r ) {
    StringBuilder b = new StringBuilder();
    b.append( r.applied ? "Schedule store merge (applied)\n" : "Schedule store merge (dry run: nothing written)\n" );
    b.append( "Target: " ).append( target.url ).append( " (" ).append( r.targetJobs ).append( " schedules before)\n" );
    if ( r.refused ) {
      b.append( "\nREFUSED: the target store already holds " ).append( r.targetJobs )
        .append( " schedules. Merge into an empty store, or add --into-existing to keep those schedules and add the "
          + "others to them.\n" );
      return b.toString();
    }
    for ( StoreConfig s : sources ) {
      b.append( "Source " ).append( s.name ).append( ": " ).append( s.url ).append( ", " )
        .append( r.readPerSource.getOrDefault( s.name, 0 ) ).append( " schedules read\n" );
    }
    if ( !r.existing.isEmpty() ) {
      b.append( "\nAlready in the target, kept unchanged: " ).append( r.existing.size() ).append( '\n' );
    }
    b.append( '\n' ).append( r.applied ? "Copied" : "Would copy" ).append( " (" ).append( r.kept.size() )
      .append( "):\n" );
    for ( Entry e : r.kept ) {
      b.append( "  " ).append( e.server ).append( "  owner " ).append( e.owner() ).append( "  \"" ).append( e.name() )
        .append( "\"  " ).append( e.id() ).append( e.paused.contains( true ) ? "  (paused)" : "" ).append( '\n' );
    }
    b.append( "\nDropped as duplicates (" ).append( r.dropped.size() ).append( "):\n" );
    for ( String[] d : r.dropped ) {
      b.append( "  " ).append( d[ 0 ] ).append( "  owner " ).append( d[ 1 ] ).append( "  \"" ).append( d[ 2 ] )
        .append( "\"  " ).append( d[ 3 ] ).append( "  same as " ).append( d[ 5 ] ).append( " from " ).append( d[ 4 ] )
        .append( '\n' );
    }
    if ( !r.conflicts.isEmpty() ) {
      b.append( "\nNot copied (" ).append( r.conflicts.size() ).append( "):\n" );
      for ( String[] c : r.conflicts ) {
        b.append( "  " ).append( c[ 0 ] ).append( "  owner " ).append( c[ 1 ] ).append( "  \"" ).append( c[ 2 ] )
          .append( "\"  " ).append( c[ 3 ] ).append( ": " ).append( c[ 4 ] ).append( '\n' );
      }
    }
    if ( !r.warnings.isEmpty() ) {
      b.append( "\nWarnings:\n" );
      for ( String w : r.warnings ) {
        b.append( "  " ).append( w ).append( '\n' );
      }
    }
    b.append( "\nThe source stores were only read. Run history stays in each source.\n" );
    if ( r.failure != null ) {
      b.append( "\nSTOPPED: writing failed at " ).append( r.failure ).append( ". " ).append( r.written )
        .append( " schedules were written before it. Fix the cause and run again with --into-existing: the schedules "
          + "already written then count as duplicates.\n" );
    }
    if ( r.applied ) {
      b.append( "Written: " ).append( r.written ).append( " schedules. Point every server at the target store "
        + "before starting them again, or the source servers keep running their own copies.\n" );
    } else {
      b.append( "Run again with --apply to write.\n" );
    }
    return b.toString();
  }
}
