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
import java.nio.charset.StandardCharsets;
import org.apache.hadoop.hbase.filter.ByteArrayComparable;
import org.apache.hadoop.hbase.filter.CompareFilter;
import org.apache.hadoop.hbase.filter.RegexStringComparator;
import org.apache.hadoop.hbase.filter.RowFilter;
import org.apache.hadoop.hbase.shaded.protobuf.generated.FilterProtos;
import org.junit.Assert;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.junit.runners.JUnit4;

@RunWith(JUnit4.class)
public class FiltersTest {

  @Test
  public void ensureKeyOnlyFilterIsCorrectlyCreated() {
      KeyOnlyFilter keyOnlyFilter = new KeyOnlyFilter();
      org.apache.hadoop.hbase.filter.KeyOnlyFilter filter = (org.apache.hadoop.hbase.filter.KeyOnlyFilter) keyOnlyFilter.getBigtableFilter();
      Assert.assertNotNull(filter);
      Assert.assertArrayEquals(filter.toByteArray(), keyOnlyToByteArray(false));
  }

  @Test
  public void ensureKeyOnlyFilterIsCorrectlyCreatedWithArgs() {
      KeyOnlyFilter keyOnlyFilter = new KeyOnlyFilter(true);
      org.apache.hadoop.hbase.filter.KeyOnlyFilter filter = (org.apache.hadoop.hbase.filter.KeyOnlyFilter) keyOnlyFilter.getBigtableFilter();
      Assert.assertNotNull(filter);
      Assert.assertArrayEquals(filter.toByteArray(), keyOnlyToByteArray(true));
  }

  @Test
  public void ensureColumnPrefixFilterIsCorrectlyCreated() {
      final byte[] prefix = Bytes.UTF8("aoeu");
      ColumnPrefixFilter columnPrefixFilter = new ColumnPrefixFilter(prefix);
      org.apache.hadoop.hbase.filter.ColumnPrefixFilter filter = (org.apache.hadoop.hbase.filter.ColumnPrefixFilter) columnPrefixFilter.getBigtableFilter();
      Assert.assertNotNull(filter);
      Assert.assertArrayEquals(filter.getPrefix(), prefix);
  }

  // ----------------------------------------------------------------------
  // RE2/Bigtable Sanitization Tests (Verifying CURRENT Passthrough Behavior)
  // ----------------------------------------------------------------------

  @Test
  public void ensureKeyRegexpFilterSanitization() throws Exception {
      // 1. Basic Structural Regex (No Quotes)
      // Should pass ASCII through as-is.
      byte[] regex = Bytes.UTF8("^sys\\.cpu");
      KeyRegexpFilter keyRegex = new KeyRegexpFilter(regex);
      
      RowFilter rowFilter = (RowFilter) keyRegex.getBigtableFilter();
      String pattern = extractRegexPattern(rowFilter);
      
      // Expect: ^sys\.cpu
      Assert.assertEquals("^sys\\.cpu", pattern);
  }

  @Test
  public void ensureKeyRegexpFilterStripAndEscape() throws Exception {
      // 2. The OpenTSDB "Quoting" Conflict Scenario
      // Input: \Q<NullByte><StartOfHeader>\E
      // Bytes: [92, 81, 0, 1, 92, 69]
      // CURRENT BEHAVIOR: No stripping, raw bytes passed through.
      
      byte[] quotedBinary = new byte[] { 
          92, 81,         // \Q
          0, 1,           // Binary 0x00, 0x01
          92, 69          // \E
      };
      
      KeyRegexpFilter keyRegex = new KeyRegexpFilter(quotedBinary);
      RowFilter rowFilter = (RowFilter) keyRegex.getBigtableFilter();
      String pattern = extractRegexPattern(rowFilter);

      // Expect: \Q\x00\x01\E (The raw string representation of the bytes)
      String expected = new String(quotedBinary, StandardCharsets.ISO_8859_1);
      Assert.assertEquals(expected, pattern);
  }

  @Test
  public void ensureKeyRegexpFilterMixedContent() throws Exception {
      // 3. Mixed Structural and Binary
      // Input: ^metric\Q<0x00><0xFF>\E$
      // This simulates a real UID query: Start Anchor + Metric Name + Binary ID + End Anchor
      // CURRENT BEHAVIOR: No stripping, raw bytes passed through.
      
      byte[] mixed = new byte[14];
      int p = 0;
      mixed[p++] = '^';
      mixed[p++] = 'm';
      mixed[p++] = 'e';
      mixed[p++] = 't';
      mixed[p++] = 'r';
      mixed[p++] = 'i';
      mixed[p++] = 'c';
      mixed[p++] = 92; mixed[p++] = 81; // \Q
      mixed[p++] = 0;                 // 0x00
      mixed[p++] = (byte) 0xFF;       // 0xFF (High bit char)
      mixed[p++] = 92; mixed[p++] = 69; // \E
      mixed[p++] = '$';

      KeyRegexpFilter keyRegex = new KeyRegexpFilter(mixed);
      RowFilter rowFilter = (RowFilter) keyRegex.getBigtableFilter();
      String pattern = extractRegexPattern(rowFilter);

      // Expect: Raw input string
      String expected = new String(mixed, StandardCharsets.ISO_8859_1);
      Assert.assertEquals(expected, pattern);
  }

  @Test
  public void ensureDoubleEscapingLogic() throws Exception {
      // 4. Edge Case: Escaped Quote literal inside a quote? 
      // Note: The current logic is simple state-stripping. 
      // If OpenTSDB sends \Q.\E, we want \. (literal dot), NOT \x2e.
      // RE2 interprets \x2e as a regex wildcard "." (match any), but \. as a literal dot. 
      // CURRENT BEHAVIOR: No stripping, raw bytes passed through.
      
      byte[] input = new byte[] {
          92, 81, // \Q
          46,     // '.' (dot) - normally a regex wildcard
          92, 69  // \E
      };

      KeyRegexpFilter keyRegex = new KeyRegexpFilter(input);
      RowFilter rowFilter = (RowFilter) keyRegex.getBigtableFilter();
      String pattern = extractRegexPattern(rowFilter);

      // Expect: Raw input string
      String expected = new String(input, StandardCharsets.ISO_8859_1);
      Assert.assertEquals(expected, pattern);
  }

  // ----------------------------------------------------------------------
  // Helpers
  // ----------------------------------------------------------------------

  private byte[] keyOnlyToByteArray(boolean value) {
      FilterProtos.KeyOnlyFilter.Builder builder = org.apache.hadoop.hbase.shaded.protobuf.generated.FilterProtos.KeyOnlyFilter.newBuilder();
      builder.setLenAsVal(value);
      return builder.build().toByteArray();
  }

  /**
   * Uses reflection to extract the internal Regex pattern string from the RowFilter.
   * Corrected to use ByteArrayComparable.getValue() which works across HBase versions.
   */
  private String extractRegexPattern(RowFilter rowFilter) throws Exception {
      // 1. RowFilter contains a comparator. In some HBase versions this field is protected,
      //    so we use reflection to ensure access.
      Field comparatorField = CompareFilter.class.getDeclaredField("comparator");
      comparatorField.setAccessible(true);
      
      // 2. The comparator is an instance of RegexStringComparator.
      //    RegexStringComparator extends ByteArrayComparable.
      //    ByteArrayComparable stores the raw bytes of the comparator value (the regex string) 
      //    in a field accessible via the public getValue() method.
      ByteArrayComparable comparator = (ByteArrayComparable) comparatorField.get(rowFilter);
      
      if (comparator == null) {
          throw new RuntimeException("Filter comparator was null");
      }

      // 3. Convert the raw bytes back to a String for verification.
      //    Use ISO-8859-1 to match KeyRegexpFilter's internal behavior and preserve all bytes 1-to-1.
      return new String(comparator.getValue(), StandardCharsets.ISO_8859_1);
  }
}
