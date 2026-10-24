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
package com.gatf.executor.matrix;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.BitSet;
import java.util.HashSet;
import java.util.List;
import java.util.Random;
import java.util.Set;

import org.junit.jupiter.api.Test;

/**
 * Δ218: the pairwise generator, checked by brute force: for random axis sets (up to 6 axes × 5 values) and random
 * exclude / require rules, every pair that occurs in some allowed full row is covered, every row is allowed, and the
 * output depends only on the input and the seed.
 */
class PairwiseGeneratorTest {

    /** Every allowed full row (brute force over the cartesian product). */
    static List<int[]> allowed(int[] sizes, PairwiseGenerator.Constraints c) {
        List<int[]> out = new ArrayList<int[]>();
        int[] r = new int[sizes.length];
        while (true) {
            if (c.keeps(r)) out.add(r.clone());
            int a = sizes.length - 1;
            while (a >= 0 && ++r[a] == sizes[a]) r[a--] = 0;
            if (a < 0) return out;
        }
    }

    /** "a:va" for a single, "a:va|b:vb" for a pair (a < b). */
    static Set<String> targets(List<int[]> rows) {
        Set<String> s = new HashSet<String>();
        for (int[] r : rows) {
            for (int a = 0; a < r.length; a++) {
                s.add(a + ":" + r[a]);
                for (int b = a + 1; b < r.length; b++) s.add(a + ":" + r[a] + "|" + b + ":" + r[b]);
            }
        }
        return s;
    }

    static PairwiseGenerator.Rule rule(int[] sizes, Random rnd) {
        BitSet[] allowed = new BitSet[sizes.length];
        int keys = 1 + rnd.nextInt(Math.min(3, sizes.length));
        for (int i = 0; i < keys; i++) {
            int a = rnd.nextInt(sizes.length);
            BitSet b = new BitSet();
            b.set(rnd.nextInt(sizes[a]));
            if (rnd.nextInt(3) == 0) b.set(rnd.nextInt(sizes[a]));
            allowed[a] = b;
        }
        return new PairwiseGenerator.Rule(allowed);
    }

    static void assertPairwise(int[] sizes, PairwiseGenerator.Constraints c, List<int[]> rows) {
        List<int[]> all = allowed(sizes, c);
        for (int[] r : rows) {
            assertThat(r).hasSize(sizes.length);
            for (int a = 0; a < sizes.length; a++) assertThat(r[a]).isBetween(0, sizes[a] - 1);
            assertThat(c.keeps(r)).as("row %s is excluded", Arrays.toString(r)).isTrue();
        }
        Set<String> need = targets(all), have = targets(rows);
        need.removeAll(have);
        assertThat(need).as("uncovered pairs for sizes %s", Arrays.toString(sizes)).isEmpty();
        if (all.isEmpty()) assertThat(rows).isEmpty();
    }

    @Test
    void randomSetsOfUpToSixAxesOfFiveValuesAreFullyPairCoveredWithoutRules() {
        Random rnd = new Random(218);
        for (int iter = 0; iter < 300; iter++) {
            int k = 1 + rnd.nextInt(6);
            int[] sizes = new int[k];
            for (int a = 0; a < k; a++) sizes[a] = 1 + rnd.nextInt(5);
            List<int[]> rows = PairwiseGenerator.generate(sizes, PairwiseGenerator.Constraints.NONE, rnd.nextLong(), 4096);
            assertPairwise(sizes, PairwiseGenerator.Constraints.NONE, rows);
            long cart = 1;
            for (int s : sizes) cart *= s;
            assertThat((long) rows.size()).isLessThanOrEqualTo(cart);
        }
    }

    @Test
    void randomExcludeAndRequireRulesAreHonouredAndEveryAllowedPairIsCovered() {
        Random rnd = new Random(2180);
        for (int iter = 0; iter < 300; iter++) {
            int k = 1 + rnd.nextInt(6);
            int[] sizes = new int[k];
            for (int a = 0; a < k; a++) sizes[a] = 1 + rnd.nextInt(5);
            List<PairwiseGenerator.Rule> ex = new ArrayList<PairwiseGenerator.Rule>(), req = new ArrayList<PairwiseGenerator.Rule>();
            int ne = rnd.nextInt(5), nr = rnd.nextInt(4) == 0 ? 1 + rnd.nextInt(3) : 0;
            for (int i = 0; i < ne; i++) ex.add(rule(sizes, rnd));
            for (int i = 0; i < nr; i++) req.add(rule(sizes, rnd));
            PairwiseGenerator.Constraints c = new PairwiseGenerator.Constraints(ex, req);
            assertPairwise(sizes, c, PairwiseGenerator.generate(sizes, c, rnd.nextLong(), 4096));
        }
    }

    @Test
    void sixAxesOfFiveValuesNeedFarFewerRowsThanTheCartesianProduct() {
        int[] sizes = { 5, 5, 5, 5, 5, 5 };
        List<int[]> rows = PairwiseGenerator.generate(sizes, PairwiseGenerator.Constraints.NONE, PairwiseGenerator.DEFAULT_SEED, 4096);
        assertPairwise(sizes, PairwiseGenerator.Constraints.NONE, rows);
        // 15625 combinations; at least 25 rows are needed (5 × 5), IPOG gives 35 with the default seed
        assertThat(rows.size()).isBetween(25, 40);
        int[] small = { 3, 3, 3 };
        assertThat(PairwiseGenerator.generate(small, PairwiseGenerator.Constraints.NONE, PairwiseGenerator.DEFAULT_SEED, 4096).size()).isEqualTo(9);
    }

    @Test
    void theSameInputAndSeedGiveTheSameRowsInTheSameOrder() {
        int[] sizes = { 3, 4, 2, 5, 3 };
        BitSet b0 = new BitSet();
        b0.set(1);
        BitSet b3 = new BitSet();
        b3.set(2);
        BitSet[] allowed = new BitSet[5];
        allowed[0] = b0;
        allowed[3] = b3;
        PairwiseGenerator.Constraints c = new PairwiseGenerator.Constraints(List.of(new PairwiseGenerator.Rule(allowed)), null);
        for (long seed : new long[] { 1, 7, -42, Long.MAX_VALUE }) {
            List<int[]> a = PairwiseGenerator.generate(sizes, c, seed, 4096), b = PairwiseGenerator.generate(sizes.clone(), c, seed, 4096);
            assertThat(a).hasSameSizeAs(b);
            for (int i = 0; i < a.size(); i++) assertThat(a.get(i)).containsExactly(b.get(i));
        }
        // a pinned result: the default seed's rows never change between releases (row ids and shards depend on them)
        List<int[]> pinned = PairwiseGenerator.generate(new int[] { 2, 2, 2 }, PairwiseGenerator.Constraints.NONE, PairwiseGenerator.DEFAULT_SEED, 4096);
        List<String> s = new ArrayList<String>();
        for (int[] r : pinned) s.add(Arrays.toString(r));
        assertThat(s).isEqualTo(PINNED_2X2X2);
    }

    /** The default-seed rows for three axes of two values (filled from the generator once, then frozen). */
    static final List<String> PINNED_2X2X2 = List.of("[0, 0, 0]", "[1, 0, 1]", "[1, 1, 0]", "[0, 1, 1]");

    @Test
    void rulesThatAllowNothingGiveNoRowsAndTooManyRowsFailWithoutValues() {
        BitSet[] any = new BitSet[2];
        PairwiseGenerator.Constraints none = new PairwiseGenerator.Constraints(List.of(new PairwiseGenerator.Rule(any)), null);
        assertThat(PairwiseGenerator.generate(new int[] { 2, 3 }, none, 1, 100)).isEmpty();
        assertThatThrownBy(() -> PairwiseGenerator.generate(new int[] { 10, 10, 2 }, PairwiseGenerator.Constraints.NONE, 1, 50))
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("than maxRows 50");
        BitSet one = new BitSet();
        one.set(0);
        BitSet[] ex = new BitSet[3];
        ex[2] = one;
        PairwiseGenerator.Constraints c = new PairwiseGenerator.Constraints(List.of(new PairwiseGenerator.Rule(ex)), null);
        assertThatThrownBy(() -> PairwiseGenerator.generate(new int[] { 10, 10, 2 }, c, 1, 50)).hasMessageContaining("than maxRows 50");
        assertThatThrownBy(() -> PairwiseGenerator.generate(new int[0], null, 1, 10)).isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void oneAxisCoversEveryAllowedValueOnce() {
        BitSet two = new BitSet();
        two.set(2);
        PairwiseGenerator.Constraints c = new PairwiseGenerator.Constraints(List.of(new PairwiseGenerator.Rule(new BitSet[] { two })), null);
        List<int[]> rows = PairwiseGenerator.generate(new int[] { 4 }, c, 1, 10);
        List<Integer> vals = new ArrayList<Integer>();
        for (int[] r : rows) vals.add(r[0]);
        assertThat(vals).containsExactlyInAnyOrder(0, 1, 3);
    }
}
