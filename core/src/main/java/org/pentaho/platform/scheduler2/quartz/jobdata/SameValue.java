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

import java.lang.reflect.Array;
import java.lang.reflect.Field;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** Whether two schedule values hold the same data: what a conversion must keep (CWBA-613). */
public final class SameValue {

  private SameValue() {
  }

  public static boolean same( Object a, Object b ) {
    if ( a == null || b == null ) {
      return a == b;
    }
    if ( a instanceof Map<?, ?> ma && b instanceof Map<?, ?> mb ) {
      if ( ma.size() != mb.size() ) {
        return false;
      }
      for ( Map.Entry<?, ?> e : ma.entrySet() ) {
        if ( !mb.containsKey( e.getKey() ) || !same( e.getValue(), mb.get( e.getKey() ) ) ) {
          return false;
        }
      }
      return true;
    }
    if ( a instanceof List<?> la && b instanceof List<?> lb ) {
      if ( la.size() != lb.size() ) {
        return false;
      }
      Iterator<?> ia = la.iterator();
      Iterator<?> ib = lb.iterator();
      while ( ia.hasNext() ) {
        if ( !same( ia.next(), ib.next() ) ) {
          return false;
        }
      }
      return true;
    }
    if ( a instanceof Set<?> && b instanceof Set<?> ) {
      return a.equals( b );
    }
    if ( a.getClass() != b.getClass() ) {
      return false;
    }
    if ( a.getClass().isArray() ) {
      int n = Array.getLength( a );
      if ( n != Array.getLength( b ) ) {
        return false;
      }
      for ( int i = 0; i < n; i++ ) {
        if ( !same( Array.get( a, i ), Array.get( b, i ) ) ) {
          return false;
        }
      }
      return true;
    }
    if ( AllowedTypes.BEANS.contains( a.getClass().getName() ) ) {
      for ( Field f : JobDataFormat.storedFields( a.getClass() ) ) {
        try {
          if ( !same( f.get( a ), f.get( b ) ) ) {
            return false;
          }
        } catch ( IllegalAccessException e ) {
          return false;
        }
      }
      return true;
    }
    return a.equals( b );
  }
}
