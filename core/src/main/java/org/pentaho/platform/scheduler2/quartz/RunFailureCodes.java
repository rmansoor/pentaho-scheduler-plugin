// SPDX-FileCopyrightText: 2026 CrossWalk Data
// SPDX-License-Identifier: LicenseRef-CrossWalk-Proprietary
package org.pentaho.platform.scheduler2.quartz;

import org.apache.commons.logging.Log;
import org.apache.commons.logging.LogFactory;
import org.pentaho.platform.api.repository2.unified.IUnifiedRepository;
import org.pentaho.platform.api.repository2.unified.RepositoryFilePermission;
import org.pentaho.platform.engine.core.system.PentahoSystem;
import org.pentaho.platform.engine.security.SecurityHelper;

import java.util.EnumSet;

/**
 * Why a scheduled run failed, as a code the console puts in words (CWBA-1023), so every failed run has a reason even
 * when the action gave no sentence ({@link FailureReasons}). The code comes from what the server can check and from
 * the exception's <em>type</em>; an exception's message is never read: it is for developers and can hold addresses,
 * SQL or passwords.
 */
final class RunFailureCodes {
  /** Where {@link ActionAdapterQuartzJob} leaves the code for the listeners, in the run's context. */
  static final String KEY = "helix.failureCode";
  /** The action's own sentence is the reason. */
  static final String ACTION = "ACTION";
  /** The schedule's file isn't there any more. */
  static final String NOT_FOUND = "NOT_FOUND";
  /** The schedule's owner may no longer read or run it. */
  static final String NOT_ALLOWED = "NOT_ALLOWED";
  /**
   * CWDI-532: the run, handed to a worker, waits for an administrator's approval of its file (the platform's
   * PipelineRunRefused of kind APPROVAL_NEEDED).
   */
  static final String APPROVAL_NEEDED = "APPROVAL_NEEDED";
  /** The server running it stopped (the run journal's INTERRUPTED). */
  static final String INTERRUPTED = "INTERRUPTED";
  /** Anything else: the details are in the server log. */
  static final String OTHER = "OTHER";
  static final int LONGEST = 32;

  private static final Log logger = LogFactory.getLog( RunFailureCodes.class );

  /** What the server can check about the schedule's file. */
  interface Files {
    /** Whether the file is there, looked up as the system; {@code null} when it can't be told. */
    Boolean exists( String path );

    /** Whether the owner may read it; {@code null} when it can't be told. */
    Boolean mayRead( String owner, String path );
  }

  private RunFailureCodes() {
  }

  /** The code for a failed run: its action's cleaned sentence wins, then access and missing files, then OTHER. */
  static String of( String reason, Throwable error, String inputFile, String owner, Files files ) {
    if ( FailureReasons.clean( reason ) != null ) {
      return ACTION;
    }
    if ( deniedIn( error ) ) {
      return NOT_ALLOWED;
    }
    if ( APPROVAL_NEEDED.equals( refusedAs( error ) ) ) {
      return APPROVAL_NEEDED;
    }
    if ( inputFile != null && !inputFile.isBlank() && files != null ) {
      try {
        if ( Boolean.FALSE.equals( files.exists( inputFile ) ) ) {
          return NOT_FOUND;
        }
        if ( owner != null && Boolean.FALSE.equals( files.mayRead( owner, inputFile ) ) ) {
          return NOT_ALLOWED;
        }
      } catch ( RuntimeException | LinkageError e ) {
        logger.debug( "Couldn't check the file of a failed run", e );
      }
    }
    return OTHER;
  }

  /** An access-denied exception anywhere in the chain, by its type's name (the plugins have their own copies). */
  static boolean deniedIn( Throwable error ) {
    int depth = 0;
    for ( Throwable t = error; t != null && depth < 20; t = t.getCause(), depth++ ) {
      for ( Class<?> type = t.getClass(); type != null && type != Object.class; type = type.getSuperclass() ) {
        String name = type.getSimpleName();
        if ( name.equals( "AccessDeniedException" ) || name.equals( "UnifiedRepositoryAccessDeniedException" ) ) {
          return true;
        }
      }
    }
    return false;
  }

  /**
   * The kind of a pipeline run's refusal anywhere in the chain, by its type's name and its {@code getKind()}, as
   * {@link #deniedIn} finds a denial; null when there is none.
   */
  static String refusedAs( Throwable error ) {
    int depth = 0;
    for ( Throwable t = error; t != null && depth < 20; t = t.getCause(), depth++ ) {
      if ( t.getClass().getSimpleName().equals( "PipelineRunRefused" ) ) {
        try {
          Object kind = t.getClass().getMethod( "getKind" ).invoke( t );
          return kind instanceof Enum<?> e ? e.name() : null;
        } catch ( ReflectiveOperationException | RuntimeException e ) {
          return null;
        }
      }
    }
    return null;
  }

  /** A code read back from the store: one we know, else OTHER. */
  static String known( String code ) {
    if ( ACTION.equals( code ) || NOT_FOUND.equals( code ) || NOT_ALLOWED.equals( code ) || INTERRUPTED.equals( code )
      || APPROVAL_NEEDED.equals( code ) ) {
      return code;
    }
    return OTHER;
  }

  /** The repository, as the system and as the owner. */
  static final Files REPOSITORY = new Files() {
    @Override
    public Boolean exists( String path ) {
      try {
        return SecurityHelper.getInstance().runAsSystem( () -> {
          IUnifiedRepository repo = PentahoSystem.get( IUnifiedRepository.class );
          return repo == null ? null : repo.getFile( path ) != null;
        } );
      } catch ( Exception e ) {
        return null;
      }
    }

    @Override
    public Boolean mayRead( String owner, String path ) {
      try {
        return SecurityHelper.getInstance().runAsUser( owner, () -> {
          IUnifiedRepository repo = PentahoSystem.get( IUnifiedRepository.class );
          return repo == null ? null : repo.hasAccess( path, EnumSet.of( RepositoryFilePermission.READ ) );
        } );
      } catch ( Exception e ) {
        return null;
      }
    }
  };
}
