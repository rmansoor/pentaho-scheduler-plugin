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



package org.pentaho.platform.plugin.services.repository;

import org.apache.commons.logging.Log;
import org.junit.Before;
import org.junit.Test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.fail;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.contains;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;

public class RepositoryGcJobTest {

  /** Stands in for Jackrabbit 2's RepositoryCleaner: same public no-argument constructor and gc() method. */
  public static class FakeCleaner {
    static int runs;
    static RuntimeException failure;

    public void gc() {
      runs++;
      if ( failure != null ) {
        throw failure;
      }
    }
  }

  private Log log;

  @Before
  public void setUp() {
    FakeCleaner.runs = 0;
    FakeCleaner.failure = null;
    log = mock( Log.class );
  }

  private RepositoryGcJob job( String cleanerClass ) {
    return new RepositoryGcJob( cleanerClass ) {
      @Override
      Log getLogger() {
        return log;
      }
    };
  }

  @Test
  public void looksUpJackrabbit2sCleanerByDefault() {
    assertEquals( "org.pentaho.platform.repository2.unified.jcr.RepositoryCleaner", RepositoryGcJob.CLEANER_CLASS );
  }

  @Test
  public void runsTheCleanersGc() throws Exception {
    job( FakeCleaner.class.getName() ).execute();

    assertEquals( 1, FakeCleaner.runs );
    verify( log ).info( "Repository GC has been finished" );
  }

  @Test
  public void passesOnTheCleanersOwnFailure() throws Exception {
    FakeCleaner.failure = new IllegalStateException( "gc failed" );
    try {
      job( FakeCleaner.class.getName() ).execute();
      fail( "the cleaner's failure was swallowed" );
    } catch ( IllegalStateException e ) {
      assertSame( FakeCleaner.failure, e );
    }
    verify( log, never() ).info( "Repository GC has been finished" );
  }

  @Test
  public void withoutJackrabbit2TheJobSaysSoAndDoesNothing() throws Exception {
    // as on a Helix server, where Jackrabbit 2's RepositoryCleaner is not on the class path
    job( "org.pentaho.platform.repository2.unified.jcr.NoSuchCleaner" ).execute();

    verify( log ).warn( contains( "not Jackrabbit 2" ) );
    verify( log, never() ).info( anyString() );
  }
}
