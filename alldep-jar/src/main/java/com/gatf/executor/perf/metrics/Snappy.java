/*
    Copyright 2013-2026, Sumeet Chhetri

    Licensed under the Apache License, Version 2.0 (the "License");
    you may not use this file except in compliance with the License.
    You may obtain a copy of the License at

    http://www.apache.org/licenses/LICENSE-2.0

    Unless required by applicable law or agreed to in writing, software
    distributed under the License is distributed on an "AS IS" BASIS,
    WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
    See the License for the specific language governing permissions and
    limitations under the License.
*/
package com.gatf.executor.perf.metrics;

import java.io.ByteArrayOutputStream;

/**
 * Δ170: a small snappy compressor (raw block format, as Prometheus remote-write requires), so no native or extra
 * dependency is needed. Greedy matching with a 4-byte hash table over 64 KiB fragments, like the reference encoder;
 * output any snappy block decoder accepts. Pure.
 */
public final class Snappy {

    private static final int FRAGMENT = 1 << 16, HASH_BITS = 14;

    private Snappy() {}

    public static byte[] compress(byte[] in) {
        ByteArrayOutputStream out = new ByteArrayOutputStream(in.length / 2 + 16);
        long n = in.length;
        while ((n & ~0x7FL) != 0) {   // preamble: uncompressed length, varint
            out.write((int) ((n & 0x7F) | 0x80));
            n >>>= 7;
        }
        out.write((int) n);
        for (int start = 0; start < in.length; start += FRAGMENT) {
            fragment(in, start, Math.min(in.length, start + FRAGMENT), out);
        }
        return out.toByteArray();
    }

    private static void fragment(byte[] in, int start, int end, ByteArrayOutputStream out) {
        int[] table = new int[1 << HASH_BITS];
        java.util.Arrays.fill(table, -1);
        int lit = start, i = start;
        while (i + 4 <= end) {
            int h = hash(in, i);
            int cand = table[h];
            table[h] = i;
            if (cand >= start && i - cand <= 0xFFFF && eq4(in, cand, i)) {
                if (i > lit) literal(in, lit, i - lit, out);
                int len = 4;
                while (i + len < end && in[cand + len] == in[i + len]) len++;
                copy(i - cand, len, out);
                i += len;
                lit = i;
            } else {
                i++;
            }
        }
        if (end > lit) literal(in, lit, end - lit, out);
    }

    private static int hash(byte[] b, int i) {
        int v = (b[i] & 0xFF) | (b[i + 1] & 0xFF) << 8 | (b[i + 2] & 0xFF) << 16 | (b[i + 3] & 0xFF) << 24;
        return (v * 0x1e35a7bd) >>> (32 - HASH_BITS);
    }

    private static boolean eq4(byte[] b, int x, int y) {
        return b[x] == b[y] && b[x + 1] == b[y + 1] && b[x + 2] == b[y + 2] && b[x + 3] == b[y + 3];
    }

    private static void literal(byte[] in, int off, int len, ByteArrayOutputStream out) {
        int n = len - 1;
        if (n < 60) {
            out.write(n << 2);
        } else if (n < 1 << 8) {
            out.write(60 << 2);
            out.write(n);
        } else {
            out.write(61 << 2);   // len <= 65536 inside a fragment
            out.write(n & 0xFF);
            out.write(n >>> 8);
        }
        out.write(in, off, len);
    }

    /** Copy elements with a 2-byte offset (tag 2), at most 64 bytes each. */
    private static void copy(int offset, int len, ByteArrayOutputStream out) {
        while (len > 0) {
            int l = Math.min(len, 64);
            out.write(((l - 1) << 2) | 2);
            out.write(offset & 0xFF);
            out.write(offset >>> 8);
            len -= l;
        }
    }
}
