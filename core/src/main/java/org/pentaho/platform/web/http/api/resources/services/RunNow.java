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


package org.pentaho.platform.web.http.api.resources.services;

import java.util.ArrayDeque;
import java.util.Collection;
import java.util.Deque;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.IntSupplier;
import java.util.function.LongSupplier;
import java.util.function.Supplier;

import org.apache.commons.logging.Log;
import org.apache.commons.logging.LogFactory;
import org.pentaho.platform.api.scheduler2.IJob;
import org.pentaho.platform.engine.core.system.PentahoSystem;
import org.pentaho.platform.scheduler2.quartz.RunNowKeys;

/**
 * Runs a schedule now for a caller outside the server, such as an external scheduler with an access token
 * (CWBA-614): {@code POST /api/scheduler/jobs/run-now}.
 *
 * <ul>
 *   <li>Signed-in callers only. The schedule's owner, or someone allowed to administer security, may run it; for
 *   anybody else it isn't there (as for a schedule that isn't). A paused schedule runs, as with Run now.</li>
 *   <li>A token that carries scopes must carry {@value #SCOPE}.</li>
 *   <li>At most {@value #RATE_SETTING} requests a minute per person on each server (default
 *   {@value #DEFAULT_PER_MINUTE}).</li>
 *   <li>An {@code Idempotency-Key} makes a retry safe: the same key within a day doesn't run the schedule again.</li>
 *   <li>Every request is audited, on the {@value #AUDIT_LOGGER} logger and in the audit table.</li>
 * </ul>
 */
public class RunNow {

  public static final String RATE_SETTING = "scheduler.run-now.per-minute";
  public static final int DEFAULT_PER_MINUTE = 60;
  /** The scope a token needs, when it carries scopes. */
  public static final String SCOPE = "scheduler:run-now";
  public static final String AUDIT_LOGGER = "org.pentaho.platform.scheduler2.RunNowAudit";
  static final int MAX_JOB_ID = 1000;

  private static final Log logger = LogFactory.getLog( RunNow.class );

  public enum Result {
    /** The schedule was started. */
    STARTED( 200 ),
    /** The key was used for this schedule before: it was started then. */
    ALREADY_STARTED( 200 ),
    BAD_REQUEST( 400 ),
    NOT_SIGNED_IN( 401 ),
    OUT_OF_SCOPE( 403 ),
    NOT_FOUND( 404 ),
    /** The key was used before for another schedule. */
    KEY_REUSED( 409 ),
    TOO_MANY( 429 ),
    FAILED( 500 );

    public final int status;

    Result( int status ) {
      this.status = status;
    }
  }

  public static final class Outcome {
    public final Result result;
    /** When it was started: now, or the key's first use. */
    public final long at;
    /** For {@link Result#TOO_MANY}: seconds until the next request is taken. */
    public final int retryAfter;

    public Outcome( Result result, long at, int retryAfter ) {
      this.result = result;
      this.at = at;
      this.retryAfter = retryAfter;
    }
  }

  /** Who is asking. */
  public interface Caller {
    /** {@code null} when nobody is signed in. */
    String name();

    boolean administers();

    /** The access token signed in with; {@code null} for other sign-ins. */
    String tokenId();

    /** The token's scopes; {@code null} when it carries none (it may do what its user may). */
    Collection<String> scopes();

    String client();
  }

  /** The schedules. */
  public interface Jobs {
    /** {@code null} or an exception when it isn't there. */
    IJob find( String jobId ) throws Exception;

    void start( String jobId ) throws Exception;
  }

  /** Where each request is recorded. */
  public interface Audit {
    void record( Caller caller, String jobId, String keyHash, Result result );
  }

  private final Jobs jobs;
  private final Supplier<RunNowKeys> keys;
  private final Audit audit;
  private final IntSupplier perMinute;
  private final LongSupplier clock;
  private final Map<String, Deque<Long>> recent = new ConcurrentHashMap<>();

  public RunNow( Jobs jobs, Supplier<RunNowKeys> keys, Audit audit, IntSupplier perMinute, LongSupplier clock ) {
    this.jobs = jobs;
    this.keys = keys;
    this.audit = audit;
    this.perMinute = perMinute;
    this.clock = clock;
  }

  public Outcome run( Caller caller, String jobId, String key ) {
    String user = caller.name();
    String keyHash = user != null && key != null && RunNowKeys.wellFormed( key ) ? RunNowKeys.hash( user, key ) : null;
    Outcome out = decide( caller, user, jobId, key, keyHash );
    try {
      audit.record( caller, jobId, keyHash, out.result );
    } catch ( RuntimeException e ) {
      logger.error( "Couldn't audit a run-now request: " + e.getClass().getName() );
    }
    return out;
  }

  private Outcome decide( Caller caller, String user, String jobId, String key, String keyHash ) {
    long now = clock.getAsLong();
    if ( user == null || user.isEmpty() ) {
      return new Outcome( Result.NOT_SIGNED_IN, 0, 0 );
    }
    int wait = admit( user, now );
    if ( wait > 0 ) {
      return new Outcome( Result.TOO_MANY, 0, wait );
    }
    if ( jobId == null || jobId.isBlank() || jobId.length() > MAX_JOB_ID || ( key != null && keyHash == null ) ) {
      return new Outcome( Result.BAD_REQUEST, 0, 0 );
    }
    Collection<String> scopes = caller.scopes();
    if ( scopes != null && !scopes.contains( SCOPE ) ) {
      return new Outcome( Result.OUT_OF_SCOPE, 0, 0 );
    }
    IJob job;
    try {
      job = jobs.find( jobId );
    } catch ( Exception e ) {
      job = null;
    }
    if ( job == null || !( user.equals( job.getUserName() ) || caller.administers() ) ) {
      return new Outcome( Result.NOT_FOUND, 0, 0 );
    }
    if ( key != null ) {
      try {
        RunNowKeys.First first = keys.get().claim( user, key, jobId );
        if ( first != null ) {
          return new Outcome( first.sameSchedule ? Result.ALREADY_STARTED : Result.KEY_REUSED, first.at, 0 );
        }
      } catch ( Exception e ) {
        logger.error( "Couldn't record a run-now key: " + e.getClass().getName() );
        return new Outcome( Result.FAILED, 0, 0 );
      }
    }
    try {
      jobs.start( jobId );
      return new Outcome( Result.STARTED, now, 0 );
    } catch ( Exception e ) {
      logger.error( "Couldn't run schedule " + jobId + " now: " + e.getClass().getName() );
      if ( key != null ) {
        try {
          keys.get().release( user, key );
        } catch ( Exception e2 ) {
          logger.error( "Couldn't forget a run-now key: " + e2.getClass().getName() );
        }
      }
      return new Outcome( Result.FAILED, 0, 0 );
    }
  }

  /** @return 0 when the request is taken, else the seconds until one is */
  int admit( String user, long now ) {
    int limit = Math.max( 1, perMinute.getAsInt() );
    Deque<Long> times = recent.computeIfAbsent( user, u -> new ArrayDeque<>() );
    synchronized ( times ) {
      while ( !times.isEmpty() && times.peekFirst() <= now - 60_000 ) {
        times.pollFirst();
      }
      if ( times.size() >= limit ) {
        return (int) Math.max( 1, ( times.peekFirst() + 60_000 - now + 999 ) / 1000 );
      }
      times.addLast( now );
    }
    if ( recent.size() > 10_000 ) { // forget people who've stopped asking
      recent.entrySet().removeIf( e -> {
        synchronized ( e.getValue() ) {
          return e.getValue().isEmpty() || e.getValue().peekLast() <= now - 60_000;
        }
      } );
    }
    return 0;
  }

  /** {@value #RATE_SETTING} in pentaho.xml, {@value #DEFAULT_PER_MINUTE} when unset. */
  public static int perMinuteSetting() {
    String value = null;
    try {
      value = PentahoSystem.getSystemSetting( RATE_SETTING, null );
    } catch ( RuntimeException e ) {
      // no system yet
    }
    if ( value != null && !value.isBlank() ) {
      try {
        int n = Integer.parseInt( value.trim() );
        if ( n > 0 ) {
          return n;
        }
      } catch ( NumberFormatException e ) {
        // fall through
      }
      logger.warn( RATE_SETTING + " is not a positive whole number (" + value + "); using " + DEFAULT_PER_MINUTE );
    }
    return DEFAULT_PER_MINUTE;
  }
}
