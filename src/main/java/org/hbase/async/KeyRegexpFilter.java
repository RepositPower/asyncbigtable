/*
 * Copyright (C) 2015-2017  The Async BigTable Authors.  All rights reserved.
 * This file is part of Async BigTable.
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

import org.apache.hadoop.hbase.filter.ByteArrayComparable;
import org.apache.hadoop.hbase.filter.CompareFilter;
import org.apache.hadoop.hbase.CompareOperator;
import org.apache.hadoop.hbase.filter.Filter;
import org.apache.hadoop.hbase.filter.RegexStringComparator;
import org.apache.hadoop.hbase.filter.RowFilter;
import org.apache.hbase.thirdparty.io.netty.util.CharsetUtil;

import java.lang.reflect.Field;
import java.nio.charset.Charset;
import java.util.Arrays;

/**
 * Filters rows based on an expression applied to the row key.
 * <p>
 * The regular expression will be applied on the server-side, on the row
 * key.  Rows for which the key doesn't match will not be returned to the
 * scanner, which can be useful to carefully select which rows are matched
 * when you can't just do a prefix match, and cut down the amount of data
 * transfered on the network.
 * <p>
 * Don't use an expensive regular expression, because Java's implementation
 * uses backtracking and matching will happen on the server side, potentially
 * on many many row keys.
 * See <a href="http://swtch.com/~rsc/regexp/regexp1.html">Regular Expression
 * Matching Can Be Simple And Fast</a> for more details on regular expression
 * performance (or lack thereof) and what "backtracking" means.
 * <p>
 * This means you need to <strong>be careful</strong> about using regular
 * expressions supplied by users as that would allow them to easily DDoS
 * HBase by sending prohibitively expensive regexps that would consume all
 * CPU cycles and cause the entire HBase node to time out.
 * @since 1.5
 */
public final class KeyRegexpFilter extends ScanFilter {

  private static final byte[] ROWFILTER = Bytes.ISO88591("org.apache.hadoop"
    + ".hbase.filter.RowFilter");
  private static final byte[] REGEXSTRINGCOMPARATOR = Bytes.ISO88591("org.apache.hadoop"
    + ".hbase.filter.RegexStringComparator");
  private static final byte[] EQUAL = new byte[] { 'E', 'Q', 'U', 'A', 'L' };

  private final byte[] regexp;
  private final byte[] charset;
  private final String regexp_string;
  private final Charset charset_object;

  /**
   * Sets a regular expression to filter results based on the row key.
   * <p>
   * This is equivalent to calling {@link #KeyRegexpFilter(String, Charset)}
   * with the ISO-8859-1 charset in argument.
   * @param regexp The regular expression with which to filter the row keys.
   */
  public KeyRegexpFilter(final String regexp) {
    this(regexp, CharsetUtil.ISO_8859_1);
  }

  /**
   * Sets a regular expression to filter results based on the row key.
   * @param regexp The regular expression with which to filter the row keys.
   * @param charset The charset used to decode the bytes of the row key into a
   * string.  The RegionServer must support this charset, otherwise it will
   * unexpectedly close the connection the first time you attempt to use this
   * scanner.
   * @see #KeyRegexpFilter(byte[], Charset)
   */
  public KeyRegexpFilter(final String regexp, final Charset charset) {
    this(regexp.getBytes(charset), charset);
  }

  /**
   * Sets a regular expression to filter results based on the row key.
   * <p>
   * This is equivalent to calling {@link #KeyRegexpFilter(byte[], Charset)}
   * with the ISO-8859-1 charset in argument.
   * @param regexp The binary regular expression with which to filter
   * the row keys.
   */
  public KeyRegexpFilter(final byte[] regexp) {
    this(regexp, CharsetUtil.ISO_8859_1);
  }

  /**
   * Sets a regular expression to filter results based on the row key.
   * @param regexp The regular expression with which to filter the row keys.
   * @param charset The charset used to decode the bytes of the row key into a
   * string.  The RegionServer must support this charset, otherwise it will
   * unexpectedly close the connection the first time you attempt to use this
   * scanner.
   */
  public KeyRegexpFilter(final byte[] regexp, final Charset charset) {
    this.regexp = regexp;
    this.charset = Bytes.UTF8(charset.name());
    regexp_string = new String(regexp, charset);
    charset_object = charset;
  }
  
  @Override
  byte[] name() {
    return ROWFILTER;
  }

  public String toString() {
    return "KeyRegexpFilter(\"" + new String(regexp, CharsetUtil.UTF_8)
      + "\", " + new String(charset, CharsetUtil.UTF_8) + ')';
  }

  /** @return the regular expression, a copy of the byte array
   *  @since 1.8 */
  public byte[] getRegexp() {
    return Arrays.copyOf(regexp, regexp.length);
  }
  
  /** @return the character set for this regular expression
   *  @since 1.8 */
  public Charset getCharset() {
    return Charset.forName(new String(charset));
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

  @Override
  Filter getBigtableFilter() {
    // SANITIZER V4: "Strip, Escape Meta, and ASCII-Safe"
    // 1. Strip \Q and \E.
    // 2. Inside quotes: Escape metacharacters (e.g. '.') with backslash.
    // 3. Inside quotes: Hex-escape non-printables.
    // 4. Outside quotes: Pass structure through.
    
    StringBuilder sanitizer = new StringBuilder(this.regexp.length * 2);
    boolean inQuote = false;

    for (int i = 0; i < this.regexp.length; i++) {
        byte b = this.regexp[i];
        int unsigned = b & 0xFF;

        // CHECK FOR \Q (Start Quote) -> byte 92 followed by 81
        if (unsigned == 92 && i + 1 < this.regexp.length && (this.regexp[i+1] & 0xFF) == 81) {
            inQuote = true;
            i++; // Skip the 'Q'
            continue; // Skip the '\'
        }

        // CHECK FOR \E (End Quote) -> byte 92 followed by 69
        if (unsigned == 92 && i + 1 < this.regexp.length && (this.regexp[i+1] & 0xFF) == 69) {
            inQuote = false;
            i++; // Skip the 'E'
            continue; // Skip the '\'
        }

        if (inQuote) {
            // Inside "Literal" block.
            // CRITICAL FIX: If we Hex-Escape a metacharacter (like '.' -> \x2e),
            // RE2 treats it as the wildcard '.'. We must escape it with '\'.
            if (isMetaCharacter(unsigned)) {
                sanitizer.append('\\').append((char) unsigned);
            } else {
                // For non-meta chars, use Hex Escape to be safe against UTF-8 clients
                sanitizer.append(String.format("\\x%02x", unsigned));
            }
        } else {
            // Structural Regex (e.g. ^, ., *, {8})
            // Pass standard printable ASCII through as-is to preserve regex logic.
            if (unsigned >= 32 && unsigned < 127) {
                sanitizer.append((char) unsigned);
            } else {
                sanitizer.append(String.format("\\x%02x", unsigned));
            }
        }
    }

    RegexStringComparator comparator = new RegexStringComparator(sanitizer.toString());
    
    // CRITICAL FIX 2: Use ISO-8859-1.
    // This tells Bigtable/HBase to treat the Row Key bytes as raw 1:1 characters
    // rather than trying to decode them as UTF-8 (which fails on binary IDs).
    comparator.setCharset(CharsetUtil.ISO_8859_1);
    
    return new RowFilter(CompareOperator.EQUAL, comparator);
  }

}
