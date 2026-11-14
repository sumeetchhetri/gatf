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
package com.gatf.order;

import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import java.util.function.Predicate;

/**
 * Δ236: the order behind {@code gatf test --shuffle [seed]}. Pure and deterministic: every item gets a rank from
 * {@code mix(seed, key)} and the items are sorted by rank, so the same seed gives the same order on every machine,
 * whatever order the files were listed in. Ranking by key (not by position) also keeps the order stable under
 * selection: a {@code --grep} or {@code --shard} re-run with the same seed keeps the relative order of what is left.
 */
public final class Shuffler {

    private Shuffler() {}

    /** A fresh seed for a bare {@code --shuffle}: short enough to type back (1..999999999). */
    public static long newSeed() {
        return 1 + (new SecureRandom().nextLong() & Long.MAX_VALUE) % 999_999_999L;
    }

    /** Parses a seed given to {@code --shuffle}: an optionally signed decimal long. */
    public static long parseSeed(String s, String opt) {
        String t = s == null ? "" : s.trim();
        if (!t.matches("[+-]?[0-9]{1,19}")) {
            throw new IllegalArgumentException(opt + " takes an optional numeric seed, got '" + s + "'");
        }
        try {
            return Long.parseLong(t.startsWith("+") ? t.substring(1) : t);
        } catch (NumberFormatException e) {
            throw new IllegalArgumentException(opt + " seed is out of range: '" + s + "'");
        }
    }

    /** The rank of {@code key} under {@code seed}: SplitMix64 over (seed ^ FNV-1a 64 of the key). */
    public static long mix(long seed, String key) {
        long h = 0xcbf29ce484222325L;
        String k = key == null ? "" : key;
        for (int i = 0; i < k.length(); i++) {
            h ^= k.charAt(i);
            h *= 0x100000001b3L;
        }
        long z = seed ^ h;
        z += 0x9e3779b97f4a7c15L;
        z = (z ^ (z >>> 30)) * 0xbf58476d1ce4e5b9L;
        z = (z ^ (z >>> 27)) * 0x94d049bb133111ebL;
        return z ^ (z >>> 31);
    }

    /**
     * {@code items} in seeded order. Items with the same key keep their relative order (a repeated key is ranked as
     * key#1, key#2, ...), so duplicates are handled deterministically too. Returns a new list.
     */
    public static <T> List<T> order(List<T> items, long seed, Function<T, String> key) {
        List<Ranked<T>> r = rank(items, seed, key, "");
        Collections.sort(r);
        List<T> out = new ArrayList<T>(r.size());
        for (Ranked<T> x : r) out.add(x.item);
        return out;
    }

    /**
     * Two-level shuffle: the groups (e.g. test files) in seeded order, then the items of each group in seeded order,
     * each group kept together. Returns a new list.
     */
    public static <T> List<T> grouped(List<T> items, long seed, Function<T, String> group, Function<T, String> key) {
        Map<String, List<T>> groups = new LinkedHashMap<String, List<T>>();
        for (T it : items) {
            String g = String.valueOf(group.apply(it));
            List<T> l = groups.get(g);
            if (l == null) groups.put(g, l = new ArrayList<T>());
            l.add(it);
        }
        List<String> names = order(new ArrayList<String>(groups.keySet()), seed, Function.identity());
        List<T> out = new ArrayList<T>(items.size());
        for (String g : names) {
            List<Ranked<T>> r = rank(groups.get(g), seed, key, g + "\u0000");
            Collections.sort(r);
            for (Ranked<T> x : r) out.add(x.item);
        }
        return out;
    }

    /**
     * The API-case order for {@code --shuffle}: {@code front} items (the auth case) first in their order; then the
     * free items shuffled by {@link #grouped}; then the {@code pinned} items (an explicit {@code sequence}) in their
     * order, which is where the sequence sort already put them.
     */
    public static <T> List<T> apiOrder(List<T> cases, long seed, Predicate<T> front, Predicate<T> pinned,
            Function<T, String> file, Function<T, String> name) {
        List<T> head = new ArrayList<T>(), free = new ArrayList<T>(), tail = new ArrayList<T>();
        for (T c : cases) {
            if (front.test(c)) head.add(c);
            else if (pinned.test(c)) tail.add(c);
            else free.add(c);
        }
        List<T> out = new ArrayList<T>(cases.size());
        out.addAll(head);
        out.addAll(grouped(free, seed, file, name));
        out.addAll(tail);
        return out;
    }

    /**
     * Permutes each maximal run of adjacent {@code unit} items (top-level {@code @call}s), leaving every other item
     * where it is: a non-unit, non-{@code transparent} item is a barrier, and {@code transparent} items (comments,
     * blank lines) keep their slots inside a run. {@code seed == null} returns {@code items} itself (no shuffle).
     */
    public static <T> List<T> permuteRuns(List<T> items, Predicate<T> unit, Predicate<T> transparent,
            Function<T, String> key, Long seed) {
        if (seed == null || items == null || items.size() < 2) return items;
        List<T> out = new ArrayList<T>(items);
        int i = 0, run = 0;
        while (i < out.size()) {
            if (!unit.test(out.get(i))) { i++; continue; }
            List<Integer> slots = new ArrayList<Integer>();
            int j = i;
            while (j < out.size() && (unit.test(out.get(j)) || transparent.test(out.get(j)))) {
                if (unit.test(out.get(j))) slots.add(j);
                j++;
            }
            if (slots.size() > 1) {
                List<T> units = new ArrayList<T>(slots.size());
                for (int s : slots) units.add(out.get(s));
                List<Ranked<T>> r = rank(units, seed, key, "run" + run + "\u0000");
                Collections.sort(r);
                for (int s = 0; s < slots.size(); s++) out.set(slots.get(s), r.get(s).item);
            }
            run++;
            i = j;
        }
        return out;
    }

    private static <T> List<Ranked<T>> rank(List<T> items, long seed, Function<T, String> key, String prefix) {
        Map<String, Integer> seen = new HashMap<String, Integer>();
        List<Ranked<T>> r = new ArrayList<Ranked<T>>(items.size());
        for (int i = 0; i < items.size(); i++) {
            T it = items.get(i);
            String k = String.valueOf(key.apply(it));
            int n = seen.merge(k, 1, Integer::sum);
            String full = prefix + k + "#" + n;
            r.add(new Ranked<T>(it, mix(seed, full), full, i));
        }
        return r;
    }

    private static final class Ranked<T> implements Comparable<Ranked<T>> {
        final T item;
        final long rank;
        final String key;
        final int index;

        Ranked(T item, long rank, String key, int index) {
            this.item = item;
            this.rank = rank;
            this.key = key;
            this.index = index;
        }

        public int compareTo(Ranked<T> o) {
            int c = Long.compare(rank, o.rank);
            if (c == 0) c = key.compareTo(o.key);
            return c != 0 ? c : Integer.compare(index, o.index);
        }
    }
}
