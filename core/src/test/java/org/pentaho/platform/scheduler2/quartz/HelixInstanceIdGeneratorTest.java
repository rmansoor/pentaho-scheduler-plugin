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
package org.pentaho.platform.scheduler2.quartz;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotEquals;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import java.util.Properties;

import org.junit.Test;

/** CWBA-603: AUTO instance ids differ between servers on one host. */
public class HelixInstanceIdGeneratorTest {

  /** Quartz's id is host + start millis: two servers on one host starting in the same ms collide. Ours doesn't. */
  @Test
  public void twoServersOnOneHostStartingInTheSameMillisecondGetDifferentIds() {
    long now = 1_797_936_548_708L;
    assertNotEquals( HelixInstanceIdGenerator.id( "host", 4101, now ), HelixInstanceIdGenerator.id( "host", 4102, now ) );
    assertEquals( "host-4101-" + now, HelixInstanceIdGenerator.id( "host", 4101, now ) );
  }

  @Test
  public void generatesAnIdWithThisProcess() throws Exception {
    String id = new HelixInstanceIdGenerator().generateInstanceId();
    assertTrue( id, id.contains( "-" + ProcessHandle.current().pid() + "-" ) );
  }

  @Test
  public void usedOnlyForASharedStoreWithAutoIds() {
    Properties own = new Properties();
    own.put( SharedStoreChecks.INSTANCE_ID, "AUTO" );
    EmbeddedQuartzSystemListener.useUniqueInstanceIds( own );
    assertNull( own.getProperty( EmbeddedQuartzSystemListener.INSTANCE_ID_GENERATOR ) );

    Properties shared = new Properties();
    shared.put( SharedStoreChecks.CLUSTERED, "true" );
    shared.put( SharedStoreChecks.INSTANCE_ID, " AUTO " );
    EmbeddedQuartzSystemListener.useUniqueInstanceIds( shared );
    assertEquals( HelixInstanceIdGenerator.class.getName(),
      shared.getProperty( EmbeddedQuartzSystemListener.INSTANCE_ID_GENERATOR ) );

    Properties named = new Properties();
    named.put( SharedStoreChecks.CLUSTERED, "true" );
    named.put( SharedStoreChecks.INSTANCE_ID, "node-a" );
    EmbeddedQuartzSystemListener.useUniqueInstanceIds( named );
    assertNull( named.getProperty( EmbeddedQuartzSystemListener.INSTANCE_ID_GENERATOR ) );

    Properties own2 = new Properties();
    own2.put( SharedStoreChecks.CLUSTERED, "true" );
    own2.put( SharedStoreChecks.INSTANCE_ID, "AUTO" );
    own2.put( EmbeddedQuartzSystemListener.INSTANCE_ID_GENERATOR, "com.example.Mine" );
    EmbeddedQuartzSystemListener.useUniqueInstanceIds( own2 );
    assertEquals( "an administrator's generator stays", "com.example.Mine",
      own2.getProperty( EmbeddedQuartzSystemListener.INSTANCE_ID_GENERATOR ) );
  }
}
