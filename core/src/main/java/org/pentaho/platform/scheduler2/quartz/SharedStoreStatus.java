/* Copyright (c) 2026 CrossWalk Data. All rights reserved. */
package org.pentaho.platform.scheduler2.quartz;

import org.quartz.JobKey;

import java.sql.SQLException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.BooleanSupplier;
import java.util.function.LongSupplier;

/**
 * What the schedules page and the Admin page show about a shared schedule store (CWBA-608): skipped and missed due
 * times per schedule, and this server's clock, version and holds. Built from the checks the start-up listener made.
 * The shapes are the ones agreed with the console (maps, serialised as JSON).
 */
public class SharedStoreStatus {

  /** Event kinds for the console. */
  public static final String SKIPPED_OVERLAP = "SKIPPED_OVERLAP";
  public static final String MISSED = "MISSED";
  public static final String SKIPPED_PAUSED = "SKIPPED_PAUSED";
  /** CWBA-606: a run, with the server that ran it; detail is RUNNING, DONE or FAILED. */
  public static final String RAN = "RAN";
  /** CWBA-606: a run cut off on one server ({@code detail}) that ran again on another ({@code server}). */
  public static final String RECOVERED = "RECOVERED";
  /** CWBA-606: a run cut off when its server stopped, and not run again. */
  public static final String INTERRUPTED = "INTERRUPTED";

  private final String instanceId;
  private final ClockCheck clock;
  private final VersionCheck version;
  private final SkippedRuns skipped;
  private final RunJournal journal;
  private final ClusterPause pause;
  private final PickupGate gate;
  private final BooleanSupplier pickingUp;
  private final LongSupplier now;

  public SharedStoreStatus( String instanceId, ClockCheck clock, VersionCheck version, SkippedRuns skipped,
                            RunJournal journal, ClusterPause pause, PickupGate gate, BooleanSupplier pickingUp, LongSupplier now ) {
    this.instanceId = instanceId;
    this.clock = clock;
    this.version = version;
    this.skipped = skipped;
    this.journal = journal;
    this.pause = pause;
    this.gate = gate;
    this.pickingUp = pickingUp;
    this.now = now;
  }

  static String kind( String reason ) {
    if ( SkippedRuns.STILL_RUNNING.equals( reason ) ) {
      return SKIPPED_OVERLAP;
    }
    if ( SkippedRuns.PAUSED.equals( reason ) ) {
      return SKIPPED_PAUSED;
    }
    return MISSED;
  }

  static String holdCode( String reason ) {
    if ( VersionCheck.REASON.equals( reason ) ) {
      return "VERSION";
    }
    if ( ClusterPause.REASON.equals( reason ) ) {
      return "PAUSED_FOR_ALL";
    }
    return "CLOCK";
  }

  private static Map<String, Object> event( SkippedRuns.Skipped k ) {
    Map<String, Object> e = new LinkedHashMap<>();
    e.put( "at", k.due.getTime() );
    e.put( "kind", kind( k.reason ) );
    e.put( "server", k.server );
    e.put( "detail", k.reason );
    return e;
  }

  /** {@code {events:[{at, kind, server, detail}]}}, newest first. */
  public Map<String, Object> events( JobKey job, int limit ) throws SQLException {
    int max = Math.max( 1, Math.min( limit, 500 ) );
    List<Map<String, Object>> events = new ArrayList<>();
    for ( SkippedRuns.Skipped k : skipped.list( job, max ) ) {
      events.add( event( k ) );
    }
    if ( journal != null ) {
      for ( RunJournal.Run r : journal.list( job, max ) ) {
        events.add( event( r ) );
      }
      events.sort( ( a, b ) -> Long.compare( (Long) b.get( "at" ), (Long) a.get( "at" ) ) );
      if ( events.size() > max ) {
        events = new ArrayList<>( events.subList( 0, max ) );
      }
    }
    Map<String, Object> out = new LinkedHashMap<>();
    out.put( "events", events );
    out.put( "skippedRecorded", true );
    return out;
  }

  /**
   * CWBA-1012: a single server's history: the runs its journal recorded, as {@link #events}. It records no skipped
   * or missed due times ({@code skippedRecorded: false}); that needs the scheduler cluster.
   */
  public static Map<String, Object> runEvents( RunJournal journal, JobKey job, int limit ) throws SQLException {
    int max = Math.max( 1, Math.min( limit, 500 ) );
    List<Map<String, Object>> events = new ArrayList<>();
    if ( journal != null ) {
      for ( RunJournal.Run r : journal.list( job, max ) ) {
        events.add( event( r ) );
      }
      events.sort( ( a, b ) -> Long.compare( (Long) b.get( "at" ), (Long) a.get( "at" ) ) );
    }
    Map<String, Object> out = new LinkedHashMap<>();
    out.put( "events", events );
    out.put( "skippedRecorded", false );
    return out;
  }

  private static Map<String, Object> event( RunJournal.Run r ) {
    Map<String, Object> e = new LinkedHashMap<>();
    e.put( "at", r.due.getTime() );
    if ( RunJournal.INTERRUPTED.equals( r.state ) ) {
      e.put( "kind", INTERRUPTED );
      e.put( "server", r.server );
      e.put( "detail", null );
    } else if ( r.interruptedOn != null ) {
      e.put( "kind", RECOVERED );
      e.put( "server", r.server );
      e.put( "detail", r.interruptedOn );
    } else {
      e.put( "kind", RAN );
      e.put( "server", r.server );
      e.put( "detail", r.state );
      if ( RunJournal.FAILED.equals( r.state ) ) {
        // CWBA-1023: why; the REST resource takes both away for anyone but the owner and administrators
        e.put( "reason", r.reason );
        e.put( "reasonCode", r.reason != null ? RunFailureCodes.ACTION : RunFailureCodes.known( r.reasonCode ) );
      }
    }
    return e;
  }

  /** Each schedule's latest skipped due time as {@code {kind, at}}, by job. */
  public Map<JobKey, Map<String, Object>> lastSkipped() throws SQLException {
    Map<JobKey, Map<String, Object>> out = new HashMap<>();
    for ( Map.Entry<JobKey, SkippedRuns.Skipped> e : skipped.latestPerJob().entrySet() ) {
      Map<String, Object> v = new LinkedHashMap<>();
      v.put( "kind", kind( e.getValue().reason ) );
      v.put( "at", e.getValue().due.getTime() );
      out.put( e.getKey(), v );
    }
    return out;
  }

  /** The Admin page's view; see the console contract in CWBA-608. */
  public Map<String, Object> health() {
    Map<String, Object> out = new LinkedHashMap<>();
    out.put( "clustered", true );
    out.put( "checkedAt", now.getAsLong() );
    ClusterPause.State p = pause.state();
    out.put( "pausedForAll", p.paused );
    out.put( "pausedBy", p.paused ? p.changedBy : null );
    out.put( "pausedSince", p.paused ? p.pausedSince : null );

    Map<String, Object> me = new LinkedHashMap<>();
    me.put( "name", instanceId );
    Long difference = clock.lastDifferenceMs(); // database minus this server
    me.put( "clockOffsetMs", difference == null ? null : -difference ); // positive: this server is ahead
    me.put( "clockWarnMs", clock.warnMs() );
    me.put( "clockStopMs", clock.stopMs() );
    me.put( "clockState", clock.state().name() );
    me.put( "pickingUpRuns", pickingUp.getAsBoolean() );
    List<String> holds = new ArrayList<>();
    boolean runsSchedules = true;
    for ( String r : gate.reasons() ) {
      if ( RunSchedulesSwitch.REASON.equals( r ) ) {
        // CWBA-603: configuration, not a hold
        runsSchedules = false;
      } else {
        holds.add( holdCode( r ) );
      }
    }
    me.put( "holdReasons", holds );
    me.put( "runsSchedules", runsSchedules );
    me.put( "version", version.mine().toString() );
    out.put( "thisServer", me );

    List<Map<String, Object>> servers = new ArrayList<>();
    for ( Map.Entry<String, VersionCheck.Version> e : version.others().entrySet() ) {
      Map<String, Object> s = new LinkedHashMap<>();
      s.put( "name", e.getKey() );
      s.put( "version", e.getValue().toString() );
      s.put( "sameVersion", e.getValue().equals( version.mine() ) );
      servers.add( s );
    }
    out.put( "servers", servers );
    return out;
  }

  /** What a server not sharing its store answers. */
  public static Map<String, Object> notClustered() {
    Map<String, Object> out = new LinkedHashMap<>();
    out.put( "clustered", false );
    return out;
  }
}
