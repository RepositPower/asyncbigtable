/*
 * Copyright (C) 2014-2017  The Async HBase Authors.  All rights reserved.
 * This file is part of Async HBase.
 *
 * Redistribution and use in source and binary forms, with or without
 * modification, are permitted provided that the following conditions are met:
 *   - Redistributions of source code must retain the above copyright notice,
 *     this list of conditions and the following disclaimer.
 *   - Redistributions in binary form must reproduce the above copyright notice,
 *     this list of conditions and the following disclaimer in the documentation
 *     and/or other materials provided with the distribution.
 *   - Neither the name of the StumbleUpon nor the names of its contributors
 *     may be used to endorse or promote products derived from this software
 *     without specific prior written permission.
 * THIS SOFTWARE IS PROVIDED BY THE COPYRIGHT HOLDERS AND CONTRIBUTORS "AS IS"
 * AND ANY EXPRESS OR IMPLIED WARRANTIES, INCLUDING, BUT NOT LIMITED TO, THE
 * IMPLIED WARRANTIES OF MERCHANTABILITY AND FITNESS FOR A PARTICULAR PURPOSE
 * ARE DISCLAIMED.  IN NO EVENT SHALL THE COPYRIGHT HOLDER OR CONTRIBUTORS BE
 * LIABLE FOR ANY DIRECT, INDIRECT, INCIDENTAL, SPECIAL, EXEMPLARY, OR
 * CONSEQUENTIAL DAMAGES (INCLUDING, BUT NOT LIMITED TO, PROCUREMENT OF
 * SUBSTITUTE GOODS OR SERVICES; LOSS OF USE, DATA, OR PROFITS; OR BUSINESS
 * INTERRUPTION) HOWEVER CAUSED AND ON ANY THEORY OF LIABILITY, WHETHER IN
 * CONTRACT, STRICT LIABILITY, OR TORT (INCLUDING NEGLIGENCE OR OTHERWISE)
 * ARISING IN ANY WAY OUT OF THE USE OF THIS SOFTWARE, EVEN IF ADVISED OF THE
 * POSSIBILITY OF SUCH DAMAGE.
 */
package org.hbase.async;

import java.nio.charset.Charset;
// Use StandardCharsets for modern compatibility
import java.nio.charset.StandardCharsets; 

import org.apache.hadoop.hbase.filter.ByteArrayComparable;


/**
 * A regular expression comparator used in comparison filters such as RowFilter,
 * QualifierFilter, and ValueFilter.
 * <p>
 * Don't use an expensive regular expression, because Java's implementation
 * uses backtracking and matching will happen on the server side, potentially
 * on many many row keys, columns, or values.
 * See <a href="http://swtch.com/~rsc/regexp/regexp1.html">Regular Expression
 * Matching Can Be Simple And Fast</a> for more details on regular expression
 * performance (or lack thereof) and what "backtracking" means.
 * <p>
 * This means you need to <strong>be careful</strong> about using regular
 * expressions supplied by users as that would allow them to easily DDoS
 * HBase by sending prohibitively expensive regexps that would consume all
 * CPU cycles and cause the entire HBase node to time out.
 * <p>
 * Only EQUAL and NOT_EQUAL comparisons are valid with this comparator.
 * @since 1.6
 */
public final class RegexStringComparator extends FilterComparator {

  private static final byte[] NAME =
      Bytes.UTF8("org.apache.hadoop.hbase.filter.RegexStringComparator");

  private final String expr;
  private final Charset charset;

  /**
   * Create a regular expression filter with the specified regular expression.
   * <p>
   * This is equivalent to calling {@link #RegexStringComparator(String, Charset)}
   * with the UTF-8 charset in argument.
   *
   * @param expr The regular expression with which to filter.
   */
  public RegexStringComparator(String expr) {
    this(expr, StandardCharsets.UTF_8);
  }

  /**
   * Create a regular expression filter with the specified regular expression
   * and charset.
   *
   * @param expr The regular expression with which to filter.
   * @param charset The character set.
   */
  public RegexStringComparator(final String expr, final Charset charset) {
    this.expr = expr;
    this.charset = charset;
  }

  public String expression() {
    return expr;
  }

  public Charset charset() {
    return charset;
  }

  @Override
  byte[] name() {
    return NAME;
  }
  
  @Override
  public String toString() {
    return String.format("%s(%s, %s)",
        getClass().getSimpleName(),
        Bytes.pretty(expr.getBytes(charset)),
        charset.name());
  }

  @Override
  ByteArrayComparable getBigtableFilter() {
    // Modified for Bigtable: Implement Strategy A (Sanitization)
    // Convert the regex string to bytes using the specified charset, then sanitize
    // it into an ASCII-safe RE2 regex string. This avoids UTF-8 corruption when
    // passing binary data through the standard HBase API.
    
    byte[] raw = expr.getBytes(charset);
    StringBuilder sanitizer = new StringBuilder(raw.length * 2);
    boolean inQuote = false;

    for (int i = 0; i < raw.length; i++) {
        int unsigned = raw[i] & 0xFF;

        // CHECK FOR \Q (Start Quote) -> byte 92 followed by 81
        if (unsigned == 92 && i + 1 < raw.length && (raw[i+1] & 0xFF) == 81) {
            inQuote = true;
            i++; // Skip the 'Q'
            continue; // Skip the '\'
        }

        // CHECK FOR \E (End Quote) -> byte 92 followed by 69
        if (unsigned == 92 && i + 1 < raw.length && (raw[i+1] & 0xFF) == 69) {
            inQuote = false;
            i++; // Skip the 'E'
            continue; // Skip the '\'
        }

        if (inQuote) {
            // Inside "Literal" block.
            if (isMetaCharacter(unsigned)) {
                // Escape metacharacters (e.g. '.' -> '\.')
                sanitizer.append('\\').append((char) unsigned);
            } else if (unsigned >= 32 && unsigned < 127) {
                // Optimization: Pass printable non-meta ASCII through as-is.
                sanitizer.append((char) unsigned);
            } else {
                // Hex-escape everything else (control chars and high-bit bytes)
                sanitizer.append(String.format("\\x%02x", unsigned));
            }
        } else {
            // Structural Regex (e.g. ^, ., *)
            if (unsigned >= 32 && unsigned < 127) {
                sanitizer.append((char) unsigned);
            } else {
                sanitizer.append(String.format("\\x%02x", unsigned));
            }
        }
    }

    // Use the standard constructor with the sanitized string.
    return new org.apache.hadoop.hbase.filter.RegexStringComparator(sanitizer.toString());
  }

  /**
   * Checks if a byte corresponds to a Regex Metacharacter that requires escaping
   * when found inside a Literal (\Q...\E) block.
   */
  private boolean isMetaCharacter(int b) {
      // Metacharacters: \ * + ? | { [ ( ) ^ $ . #
      return b == 92 || b == 42 || b == 43 || b == 63 || b == 124 || 
             b == 123 || b == 91 || b == 40 || b == 41 || b == 94 || 
             b == 36 || b == 46 || b == 35;
  }
}
