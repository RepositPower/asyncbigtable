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

import java.lang.reflect.Field;

import org.apache.hadoop.hbase.filter.ByteArrayComparable;
import org.apache.hadoop.hbase.filter.RegexStringComparator;

/**
 * A binary comparator used in comparison filters. Compares byte arrays
 * lexicographically up to the length of the provided byte array.
 * @since 1.6
 */
public final class BinaryPrefixComparator extends FilterComparator {

  private static final byte[] NAME =
      Bytes.UTF8("org.apache.hadoop.hbase.filter.BinaryPrefixComparator");
  private static final byte CODE = 47;

  private final byte[] value;

  public BinaryPrefixComparator(byte[] value) {
    this.value = value;
  }

  public byte[] value() {
    return value.clone();
  }

  @Override
  byte[] name() {
    return NAME;
  }
  
  @Override
  public String toString() {
    return String.format("%s(%s)",
        getClass().getSimpleName(),
        Bytes.pretty(value));
  }

// Helper method (can be shared or duplicated from KeyRegexpFilter)
  private boolean isMetaCharacter(int b) {
      // Metacharacters: \ * + ? | { [ ( ) ^ $ . #
      return b == 92 || b == 42 || b == 43 || b == 63 || b == 124 || 
             b == 123 || b == 91 || b == 40 || b == 41 || b == 94 || 
             b == 36 || b == 46 || b == 35;
  }

  @Override
  public ByteArrayComparable getBigtableFilter() {
      // Convert the binary prefix into an ASCII-safe RE2 regex prefix match.
      // Format: (?s)<sanitized_prefix>.*

      StringBuilder sanitizer = new StringBuilder(value.length * 3 + 10);
      
      // Use DOTALL flag (?s) as in the original implementation.
      sanitizer.append("(?s)");

      // Sanitize the prefix (literal match logic).
      for (byte b : value) {
          int unsigned = b & 0xFF;

          if (isMetaCharacter(unsigned)) {
              sanitizer.append('\\').append((char) unsigned);
          } else if (unsigned >= 32 && unsigned < 127) {
              // Pass printable non-meta ASCII through.
              sanitizer.append((char) unsigned);
          } else {
              // Hex escape others for binary safety.
              sanitizer.append(String.format("\\x%02x", unsigned));
          }
      }
      
      // Append wildcard to match the rest of the key
      sanitizer.append(".*");

      // Create the comparator. No reflection or setCharset needed.
      RegexStringComparator comparator = new RegexStringComparator(sanitizer.toString());
      return comparator;
  }
}
