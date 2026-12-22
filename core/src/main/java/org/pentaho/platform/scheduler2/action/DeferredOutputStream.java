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
package org.pentaho.platform.scheduler2.action;

import java.io.ByteArrayOutputStream;
import java.io.FilterOutputStream;
import java.io.IOException;
import java.io.OutputStream;

/**
 * CWBA-433: the output stream a scheduled action writes its repository output to. Writes go through, but the action's
 * own {@code flush()} and {@code close()} are held back: a repository output stream stores the file when it is flushed
 * or closed, and an action (the report engine, for one) may do either before it knows whether the run worked. The
 * runner then either {@link #commit() commits} (closes the real stream, which stores the file) after a good run, or
 * {@link #discard() discards} after a failed one, so a failed run neither leaves a cut-off file nor replaces an
 * earlier one.
 */
class DeferredOutputStream extends FilterOutputStream {

  private boolean finished;

  DeferredOutputStream( OutputStream target ) {
    super( target );
  }

  @Override
  public void write( byte[] b, int off, int len ) throws IOException {
    out.write( b, off, len );
  }

  /** Held back until {@link #commit()}. */
  @Override
  public void flush() {
    // CWBA-433: a flush would store a possibly unfinished file
  }

  /** Held back until {@link #commit()}. Writing after the action closed the stream is still refused by the target. */
  @Override
  public void close() {
    // CWBA-433: a close would store a possibly unfinished file
  }

  /** Stores the output: closes the real stream. Once only. */
  void commit() throws IOException {
    if ( !finished ) {
      finished = true;
      out.close();
    }
  }

  /** Drops the output: the real stream is never flushed or closed, so nothing is stored. Once only. */
  void discard() {
    if ( !finished ) {
      finished = true;
      if ( out instanceof ByteArrayOutputStream ) {
        // a repository output stream holds the whole output in memory until it is closed
        ( (ByteArrayOutputStream) out ).reset();
      }
    }
  }
}
