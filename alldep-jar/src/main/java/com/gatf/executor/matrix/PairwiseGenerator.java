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

import java.util.ArrayList;
import java.util.BitSet;
import java.util.Collections;
import java.util.List;
import java.util.Random;

/**
 * Δ218: an all-pairs (pairwise) row generator, with exclusion and require rules. Pure: no I/O, no Selenium, no config.
 *
 * <p>Axes are numbered {@code 0..k-1}; axis {@code a} has {@code sizes[a]} values, numbered {@code 0..sizes[a]-1}. A row is
 * one value index per axis. {@link #generate} returns rows such that
 * <ul>
 * <li>every row is <b>allowed</b> by the {@link Constraints} (no exclude rule matches it, and when require rules are
 *     given, at least one matches it);</li>
 * <li>every pair of values on two different axes that occurs in at least one allowed row is in at least one returned
 *     row (and so is every single value that occurs in an allowed row: this matters only with one axis);</li>
 * <li>the same input and {@code seed} give the same rows in the same order, on every JVM ({@link Random} is specified
 *     bit for bit).</li>
 * </ul>
 *
 * <p>The method is IPOG (in-parameter-order) with constraints: the axes are taken largest first (equal sizes in a
 * seeded order); the rows start as the allowed pairs of the first two axes; each further axis is added by horizontal
 * growth (each row gets the value that covers the most open pairs) and vertical growth (each pair still open goes into
 * a row with a free slot, or a new row). A value is only ever set when an allowed row can still be completed from it
 * (a depth-first search over the open axes), and the free slots left at the end are filled the same way. Values are
 * never changed once set, so every pair placed stays covered; the result is not minimal, but close to it in practice
 * (3 axes × 3 values: 9 or 10 rows for 27 combinations, 9 with the default seed; 6 axes × 5 values: 35 for 15625).
 */
public final class PairwiseGenerator {

    /** The seed used when a spec names none. */
    public static final long DEFAULT_SEED = 1L;

    private PairwiseGenerator() {}

    /** A rule over the axes: {@code allowed[a]} = the value indices it matches on axis {@code a}; null = any value. */
    public static final class Rule {
        final BitSet[] allowed;

        public Rule(BitSet[] allowed) {
            this.allowed = allowed.clone();
        }

        /** True when every constrained axis of a full row holds one of the rule's values. */
        boolean matches(int[] row) {
            for (int a = 0; a < allowed.length; a++) if (allowed[a] != null && !allowed[a].get(row[a])) return false;
            return true;
        }

        /** -1: contradicted by an assigned axis; 1: decided and matching (every constrained axis assigned); 0: open. */
        int partial(int[] p) {
            boolean open = false;
            for (int a = 0; a < allowed.length; a++) {
                if (allowed[a] == null) continue;
                if (p[a] < 0) open = true;
                else if (!allowed[a].get(p[a])) return -1;
            }
            return open ? 0 : 1;
        }
    }

    /** Exclude rules (a matching row is dropped) and require rules (when any are given, a row must match one). */
    public static final class Constraints {
        public static final Constraints NONE = new Constraints(Collections.<Rule>emptyList(), Collections.<Rule>emptyList());

        public final List<Rule> exclude, require;

        public Constraints(List<Rule> exclude, List<Rule> require) {
            this.exclude = exclude == null ? Collections.<Rule>emptyList() : new ArrayList<Rule>(exclude);
            this.require = require == null ? Collections.<Rule>emptyList() : new ArrayList<Rule>(require);
        }

        public boolean isEmpty() { return exclude.isEmpty() && require.isEmpty(); }

        /** The same rules with every axis whose value set is the whole axis dropped (it matches any value anyway). */
        Constraints normalized(int[] sizes) {
            if (isEmpty()) return this;
            return new Constraints(normalize(exclude, sizes), normalize(require, sizes));
        }

        private static List<Rule> normalize(List<Rule> rules, int[] sizes) {
            List<Rule> out = new ArrayList<Rule>();
            for (Rule r : rules) {
                if (r.allowed.length != sizes.length) throw new IllegalArgumentException("pairwise: a rule has " + r.allowed.length + " axes, not " + sizes.length);
                BitSet[] a = r.allowed.clone();
                for (int i = 0; i < a.length; i++) if (a[i] != null && a[i].nextClearBit(0) >= sizes[i]) a[i] = null;
                out.add(new Rule(a));
            }
            return out;
        }

        /** True when a full row is allowed. */
        public boolean keeps(int[] row) {
            for (Rule r : exclude) if (r.matches(row)) return false;
            if (require.isEmpty()) return true;
            for (Rule r : require) if (r.matches(row)) return true;
            return false;
        }

        /** False when no completion of the partial row ({@code -1} = unassigned) can be allowed; true = maybe. */
        boolean possible(int[] p) {
            for (Rule r : exclude) if (r.partial(p) == 1) return false;
            if (require.isEmpty()) return true;
            for (Rule r : require) if (r.partial(p) >= 0) return true;
            return false;
        }
    }

    /**
     * The pairwise rows for axes of {@code sizes} (each at least 1). Returns an empty list when the constraints allow no
     * row at all. Throws IllegalArgumentException (message without values) when more than {@code maxRows} rows are needed.
     */
    public static List<int[]> generate(int[] sizes, Constraints c, long seed, int maxRows) {
        final int k = sizes.length;
        if (k == 0) throw new IllegalArgumentException("pairwise needs at least one axis");
        for (int s : sizes) if (s < 1) throw new IllegalArgumentException("pairwise: every axis needs at least one value");
        final Constraints cons = c == null ? Constraints.NONE : c.normalized(sizes);
        if (cons.isEmpty() && k >= 2) {
            // a lower bound: the two largest axes need every pair of their values
            int[] s = sizes.clone();
            java.util.Arrays.sort(s);
            long need = (long) s[k - 1] * s[k - 2];
            if (need > maxRows) throw tooMany(need, maxRows);
        }
        final Targets t = new Targets(sizes);
        Random rnd = new Random(seed);

        // the targets an allowed row can reach (all of them without constraints)
        boolean[] feasible = new boolean[t.total];
        int[] p = blank(k);
        for (int id = 0; id < t.total; id++) {
            t.assign(id, p);
            feasible[id] = cons.isEmpty() || completable(p, sizes, cons);
            t.clear(id, p);
        }
        boolean[] covered = new boolean[t.total];

        // IPOG: axes largest first (ties in seeded order); start from the feasible pairs (or values) of the first two.
        // One-value axes (a matrix without profiles, say) go last and take no part in the shuffle, so they never
        // change the rows of the real axes.
        List<Integer> axes = new ArrayList<Integer>(), ones = new ArrayList<Integer>();
        for (int i = 0; i < k; i++) (sizes[i] > 1 ? axes : ones).add(i);
        Collections.shuffle(axes, rnd);
        axes.sort((x, y) -> Integer.compare(sizes[y], sizes[x]));   // stable: equal sizes keep the seeded order
        axes.addAll(ones);
        int[] ord = new int[k];
        for (int i = 0; i < k; i++) ord[i] = axes.get(i);

        List<int[]> rows = new ArrayList<int[]>();
        if (k == 1) {
            for (int v = 0; v < sizes[ord[0]]; v++) {
                if (!feasible[t.single(ord[0], v)]) continue;
                int[] r = blank(k);
                r[ord[0]] = v;
                rows.add(r);
            }
            if (rows.size() > maxRows) throw tooMany(rows.size(), maxRows);
        } else {
            int a0 = ord[0], a1 = ord[1];
            for (int v0 = 0; v0 < sizes[a0]; v0++) {
                for (int v1 = 0; v1 < sizes[a1]; v1++) {
                    if (!feasible[t.pair(a0, v0, a1, v1)]) continue;
                    int[] r = blank(k);
                    r[a0] = v0;
                    r[a1] = v1;
                    rows.add(r);
                    covered[t.pair(a0, v0, a1, v1)] = true;
                }
            }
            if (rows.size() > maxRows) throw tooMany(rows.size(), maxRows);
            for (int n = 2; n < k; n++) {
                int ai = ord[n];
                // horizontal growth: give each row the value of the new axis that covers the most new pairs
                for (int[] r : rows) {
                    int off = rnd.nextInt(sizes[ai]), bestV = -1, bestGain = 0;
                    for (int step = 0; step < sizes[ai]; step++) {
                        int v = (off + step) % sizes[ai];
                        int g = 0;
                        for (int m = 0; m < n; m++) {
                            int b = ord[m];
                            if (r[b] >= 0 && !covered[t.pair(ai, v, b, r[b])]) g++;
                        }
                        if (g <= bestGain) continue;
                        r[ai] = v;
                        boolean ok = cons.isEmpty() || completable(r, sizes, cons);
                        r[ai] = -1;
                        if (ok) {
                            bestGain = g;
                            bestV = v;
                        }
                    }
                    if (bestV >= 0) {
                        r[ai] = bestV;
                        markRow(r, ord, n, t, covered);
                    }   // else: a don't-care for now, free for the vertical growth below
                }
                // vertical growth: every pair with the new axis still open goes into a row that has room, or a new row
                for (int m = 0; m < n; m++) {
                    int b = ord[m];
                    for (int vi = 0; vi < sizes[ai]; vi++) {
                        for (int vb = 0; vb < sizes[b]; vb++) {
                            int id = t.pair(ai, vi, b, vb);
                            if (covered[id] || !feasible[id]) continue;
                            int[] home = null;
                            for (int[] r : rows) {
                                if ((r[ai] != vi && r[ai] >= 0) || (r[b] != vb && r[b] >= 0)) continue;
                                int oi = r[ai], ob = r[b];
                                r[ai] = vi;
                                r[b] = vb;
                                if (cons.isEmpty() || completable(r, sizes, cons)) { home = r; break; }
                                r[ai] = oi;
                                r[b] = ob;
                            }
                            if (home == null) {
                                if (rows.size() >= maxRows) throw tooMany(-1, maxRows);
                                home = blank(k);
                                home[ai] = vi;
                                home[b] = vb;
                                rows.add(home);
                            }
                            markRow(home, ord, n, t, covered);
                        }
                    }
                }
            }
        }
        // fill the don't-cares: any values that keep the row allowed
        for (int[] r : rows) fill(r, sizes, cons, rnd);
        return rows;
    }

    /** Marks every pair among the first {@code n + 1} axes of {@code ord} that the row has assigned. */
    private static void markRow(int[] r, int[] ord, int n, Targets t, boolean[] covered) {
        for (int x = 0; x <= n; x++) {
            int a = ord[x];
            if (r[a] < 0) continue;
            for (int y = x + 1; y <= n; y++) {
                int b = ord[y];
                if (r[b] >= 0) covered[t.pair(a, r[a], b, r[b])] = true;
            }
        }
    }

    /** Completes a partial row to an allowed full row (it is completable: every step kept it so). */
    private static void fill(int[] r, int[] sizes, Constraints c, Random rnd) {
        for (int a = 0; a < r.length; a++) {
            if (r[a] >= 0) continue;
            int off = rnd.nextInt(sizes[a]);
            boolean done = false;
            for (int step = 0; step < sizes[a] && !done; step++) {
                r[a] = (off + step) % sizes[a];
                done = c.isEmpty() || completable(r, sizes, c);
            }
            if (!done) throw new IllegalStateException("pairwise: no value fits axis " + a);
        }
        if (!c.keeps(r)) throw new IllegalStateException("pairwise: a row is not allowed");
    }

    /** Search nodes one {@link #completable} call may visit before it gives up with an error. */
    static final int NODE_BUDGET = 2_000_000;

    /**
     * True when the partial row ({@code -1} = unassigned; restored on return) can be completed to an allowed row. A
     * depth-first search with forward checking: an exclude rule with one open axis left removes its values from that
     * axis, the require rules still alive limit each open axis to the union of their values, and the open axis is picked
     * from those a live rule names first, then by the fewest values left. Throws IllegalArgumentException when the rules need more than
     * {@link #NODE_BUDGET} search steps.
     */
    public static boolean completable(int[] p, int[] sizes, Constraints c) {
        return search(p, sizes, c, new int[] { 0 });
    }

    private static boolean search(int[] p, int[] sizes, Constraints c, int[] nodes) {
        if (++nodes[0] > NODE_BUDGET) throw new IllegalArgumentException("--matrix: the exclude / require rules are too complex to check; simplify them");
        if (!c.possible(p)) return false;
        int k = p.length;
        BitSet[] dom = new BitSet[k];
        boolean open = false;
        for (int a = 0; a < k; a++) {
            if (p[a] >= 0) continue;
            open = true;
            dom[a] = new BitSet(sizes[a]);
            dom[a].set(0, sizes[a]);
        }
        if (!open) return c.keeps(p);
        for (Rule r : c.exclude) {
            int last = -1, opens = 0;
            boolean contradicted = false;
            for (int a = 0; a < k && !contradicted; a++) {
                if (r.allowed[a] == null) continue;
                if (p[a] < 0) { opens++; last = a; }
                else if (!r.allowed[a].get(p[a])) contradicted = true;
            }
            if (!contradicted && opens == 1) dom[last].andNot(r.allowed[last]);
        }
        if (!c.require.isEmpty()) {
            for (int a = 0; a < k; a++) {
                if (p[a] >= 0) continue;
                BitSet union = new BitSet();
                for (Rule r : c.require) {
                    if (r.partial(p) < 0) continue;
                    if (r.allowed[a] == null) { union.set(0, sizes[a]); break; }
                    union.or(r.allowed[a]);
                }
                dom[a].and(union);
            }
        }
        // branch on an axis a live rule names first (so a dead end shows up within a few steps), then the smallest domain
        boolean[] live = new boolean[k];
        for (Rule r : c.exclude) if (r.partial(p) == 0) for (int a = 0; a < k; a++) if (r.allowed[a] != null && p[a] < 0) live[a] = true;
        for (Rule r : c.require) if (r.partial(p) == 0) for (int a = 0; a < k; a++) if (r.allowed[a] != null && p[a] < 0) live[a] = true;
        int best = -1;
        for (int a = 0; a < k; a++) {
            if (dom[a] == null) continue;
            int n = dom[a].cardinality();
            if (n == 0) return false;
            if (best < 0 || (live[a] && !live[best]) || (live[a] == live[best] && n < dom[best].cardinality())) best = a;
        }
        for (int v = dom[best].nextSetBit(0); v >= 0; v = dom[best].nextSetBit(v + 1)) {
            p[best] = v;
            boolean ok = search(p, sizes, c, nodes);
            p[best] = -1;
            if (ok) return true;
        }
        return false;
    }

    private static int[] blank(int k) {
        int[] p = new int[k];
        java.util.Arrays.fill(p, -1);
        return p;
    }

    private static IllegalArgumentException tooMany(long need, int maxRows) {
        // need < 0: the generator ran out of room (a better one might fit); else a true lower bound
        return new IllegalArgumentException("--matrix: pairwise needs more rows than maxRows " + maxRows
                + (need < 0 ? "" : " (at least " + need + ")") + "; raise maxRows or use fewer values");
    }

    /**
     * The coverage targets, numbered: pairs first (axis pair {@code a<b}, then {@code value(a) * sizes[b] + value(b)}),
     * then single values (axis, value). Pairs come first so a row starts from a pair whenever one is open.
     */
    static final class Targets {
        final int[] sizes;
        final int[][] pairOff;
        final int[] singleOff;
        final int total;
        final int[] ofA, ofB;   // per pair block: its two axes

        Targets(int[] sizes) {
            this.sizes = sizes;
            int k = sizes.length;
            pairOff = new int[k][k];
            List<int[]> blocks = new ArrayList<int[]>();
            long n = 0;
            for (int a = 0; a < k; a++) {
                for (int b = a + 1; b < k; b++) {
                    pairOff[a][b] = (int) n;
                    blocks.add(new int[] { a, b });
                    n += (long) sizes[a] * sizes[b];
                }
            }
            singleOff = new int[k];
            for (int a = 0; a < k; a++) {
                singleOff[a] = (int) n;
                n += sizes[a];
            }
            if (n > 50_000_000L) throw new IllegalArgumentException("--matrix: pairwise has too many value pairs (" + n + ")");
            total = (int) n;
            ofA = new int[blocks.size()];
            ofB = new int[blocks.size()];
            for (int i = 0; i < blocks.size(); i++) { ofA[i] = blocks.get(i)[0]; ofB[i] = blocks.get(i)[1]; }
        }

        int pair(int a, int va, int b, int vb) {
            return a < b ? pairOff[a][b] + va * sizes[b] + vb : pairOff[b][a] + vb * sizes[a] + va;
        }

        int single(int a, int v) { return singleOff[a] + v; }

        /** Writes the target's values into {@code p}. */
        void assign(int id, int[] p) {
            int[] av = decode(id);
            p[av[0]] = av[1];
            if (av.length > 2) p[av[2]] = av[3];
        }

        void clear(int id, int[] p) {
            int[] av = decode(id);
            p[av[0]] = -1;
            if (av.length > 2) p[av[2]] = -1;
        }

        /** {a, va} for a single, {a, va, b, vb} for a pair. */
        int[] decode(int id) {
            int k = sizes.length;
            if (id >= singleOff[0] || k == 1) {
                for (int a = k - 1; a >= 0; a--) if (id >= singleOff[a]) return new int[] { a, id - singleOff[a] };
            }
            // pair blocks are in increasing offset order
            int lo = 0, hi = ofA.length - 1;
            while (lo < hi) {
                int mid = (lo + hi + 1) >>> 1;
                if (pairOff[ofA[mid]][ofB[mid]] <= id) lo = mid;
                else hi = mid - 1;
            }
            int a = ofA[lo], b = ofB[lo], r = id - pairOff[a][b];
            return new int[] { a, r / sizes[b], b, r % sizes[b] };
        }
    }
}
