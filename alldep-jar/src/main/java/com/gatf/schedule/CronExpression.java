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
package com.gatf.schedule;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZonedDateTime;
import java.time.temporal.ChronoUnit;
import java.util.BitSet;
import java.util.Locale;
import java.util.Optional;

/**
 * Δ197: a five-field cron expression ({@code minute hour day-of-month month day-of-week}), evaluated in a time zone.
 *
 * <ul>
 * <li>Each field takes {@code *}, a value, a range {@code a-b}, a step {@code * /n}, {@code a-b/n} or {@code a/n}, and comma lists of those.</li>
 * <li>Months take {@code JAN}-{@code DEC}, days of week {@code SUN}-{@code SAT}; {@code 0} and {@code 7} are both Sunday.
 * {@code ?} means {@code *} in the two day fields.</li>
 * <li>Macros: {@code @yearly} ({@code @annually}), {@code @monthly}, {@code @weekly}, {@code @daily} ({@code @midnight}), {@code @hourly}.</li>
 * <li>Day matching follows Vixie cron: when both day fields are restricted (neither starts with {@code *} or {@code ?}),
 * a day matches if either does; otherwise both must match.</li>
 * <li>Daylight saving: a local time inside a spring-forward gap fires at the shifted instant (02:30 becomes 03:30), and a
 * local time repeated by a fall-back fires once, at its first occurrence, unless the hour field is {@code *}: then, as in
 * Vixie cron, the repeated hour runs in both passes (so {@code *}{@code /5 * * * *} keeps firing every 5 minutes).</li>
 * </ul>
 * Pure: no clock, no threads. {@link #next(ZonedDateTime)} is the only evaluation entry point.
 */
public final class CronExpression {

    private static final String[] MONTHS = { "JAN", "FEB", "MAR", "APR", "MAY", "JUN", "JUL", "AUG", "SEP", "OCT", "NOV", "DEC" };
    private static final String[] DAYS = { "SUN", "MON", "TUE", "WED", "THU", "FRI", "SAT" };
    /** next() never looks further ahead than this; with the parse-time feasibility check a valid expression always fires sooner. */
    private static final int MAX_YEARS = 5;

    private final String source;
    private final BitSet minutes, hours, doms, months, dows;
    private final boolean domStar, dowStar;

    private CronExpression(String source, BitSet minutes, BitSet hours, BitSet doms, BitSet months, BitSet dows, boolean domStar,
            boolean dowStar) {
        this.source = source;
        this.minutes = minutes;
        this.hours = hours;
        this.doms = doms;
        this.months = months;
        this.dows = dows;
        this.domStar = domStar;
        this.dowStar = dowStar;
    }

    /** Parses an expression; throws {@link IllegalArgumentException} naming the bad field. */
    public static CronExpression parse(String expr) {
        if (expr == null || expr.trim().isEmpty()) throw new IllegalArgumentException("cron expression is empty");
        String src = expr.trim();
        String e = macro(src);
        String[] f = e.split("\\s+");
        if (f.length != 5) {
            throw new IllegalArgumentException("cron expression `" + src + "` has " + f.length
                    + " fields; expected 5 (minute hour day-of-month month day-of-week)");
        }
        BitSet mi = field(f[0], "minute", 0, 59, null);
        BitSet ho = field(f[1], "hour", 0, 23, null);
        boolean domStar = f[2].startsWith("*") || f[2].equals("?");
        BitSet dm = field(f[2].equals("?") ? "*" : f[2], "day-of-month", 1, 31, null);
        BitSet mo = field(f[3], "month", 1, 12, MONTHS);
        boolean dowStar = f[4].startsWith("*") || f[4].equals("?");
        BitSet dw = field(f[4].equals("?") ? "*" : f[4], "day-of-week", 0, 7, DAYS);
        if (dw.get(7)) {
            dw.set(0);
            dw.clear(7);
        }
        CronExpression c = new CronExpression(src, mi, ho, dm, mo, dw, domStar, dowStar);
        if (!c.feasible()) throw new IllegalArgumentException("cron expression `" + src + "` never fires (no month has that day)");
        return c;
    }

    private static String macro(String s) {
        if (!s.startsWith("@")) return s;
        switch (s.toLowerCase(Locale.ROOT)) {
            case "@yearly":
            case "@annually":
                return "0 0 1 1 *";
            case "@monthly":
                return "0 0 1 * *";
            case "@weekly":
                return "0 0 * * 0";
            case "@daily":
            case "@midnight":
                return "0 0 * * *";
            case "@hourly":
                return "0 * * * *";
            default:
                throw new IllegalArgumentException("unknown cron macro `" + s + "`; use @yearly, @monthly, @weekly, @daily or @hourly");
        }
    }

    private static BitSet field(String spec, String name, int min, int max, String[] names) {
        BitSet b = new BitSet(max + 1);
        if (spec.isEmpty()) throw new IllegalArgumentException(name + " field is empty");
        for (String part : spec.split(",", -1)) {
            if (part.isEmpty()) throw new IllegalArgumentException(name + " field `" + spec + "` has an empty list item");
            int step = 1;
            String range = part;
            int slash = part.indexOf('/');
            if (slash >= 0) {
                range = part.substring(0, slash);
                step = number(part.substring(slash + 1), name, part, null);
                if (step < 1) throw new IllegalArgumentException(name + " step in `" + part + "` must be at least 1");
            }
            int lo, hi;
            if (range.equals("*")) {
                lo = min;
                hi = max == 7 ? 6 : max;
            } else {
                int dash = range.indexOf('-');
                if (dash > 0) {
                    lo = number(range.substring(0, dash), name, part, names);
                    hi = number(range.substring(dash + 1), name, part, names);
                } else {
                    lo = number(range, name, part, names);
                    hi = slash >= 0 ? (max == 7 ? 6 : max) : lo;
                }
            }
            if (lo < min || hi > max || lo > max || hi < min) {
                throw new IllegalArgumentException(name + " value in `" + part + "` is out of range " + min + "-" + max);
            }
            if (lo > hi) throw new IllegalArgumentException(name + " range `" + part + "` runs backwards");
            for (int v = lo; v <= hi; v += step) b.set(v);
        }
        return b;
    }

    private static int number(String s, String name, String part, String[] names) {
        if (names != null) {
            for (int i = 0; i < names.length; i++) {
                if (names[i].equalsIgnoreCase(s)) return names == MONTHS ? i + 1 : i;
            }
        }
        if (s.isEmpty() || s.length() > 4 || !s.chars().allMatch(Character::isDigit)) {
            throw new IllegalArgumentException(name + " field: `" + part + "` is not a number"
                    + (names != null ? " or a name (" + String.join(",", names) + ")" : ""));
        }
        return Integer.parseInt(s);
    }

    /** False only when the day-of-month list names no day that exists in any allowed month (e.g. {@code 0 0 30 2 *}). */
    private boolean feasible() {
        if (domStar || !dowStar) return true;   // a star or an OR with day-of-week always has some day
        int[] len = { 31, 29, 31, 30, 31, 30, 31, 31, 30, 31, 30, 31 };
        for (int m = months.nextSetBit(1); m >= 0; m = months.nextSetBit(m + 1)) {
            if (doms.nextSetBit(1) >= 1 && doms.nextSetBit(1) <= len[m - 1]) return true;
        }
        return false;
    }

    private boolean dayMatches(LocalDate d) {
        boolean dom = doms.get(d.getDayOfMonth());
        boolean dow = dows.get(d.getDayOfWeek().getValue() % 7);
        if (domStar || dowStar) return dom && dow;
        return dom || dow;
    }

    /**
     * The first fire time strictly after {@code after}, in {@code after}'s zone; empty if none within five years
     * (impossible for an expression that {@link #parse} accepted).
     */
    public Optional<ZonedDateTime> next(ZonedDateTime after) {
        LocalDateTime t = after.toLocalDateTime().truncatedTo(ChronoUnit.MINUTES).plusMinutes(1);
        int lastYear = t.getYear() + MAX_YEARS;
        while (t.getYear() <= lastYear) {
            if (!months.get(t.getMonthValue())) {
                t = t.toLocalDate().withDayOfMonth(1).plusMonths(1).atStartOfDay();
                continue;
            }
            if (!dayMatches(t.toLocalDate())) {
                t = t.toLocalDate().plusDays(1).atStartOfDay();
                continue;
            }
            if (!hours.get(t.getHour())) {
                t = t.truncatedTo(ChronoUnit.HOURS).plusHours(1);
                continue;
            }
            if (!minutes.get(t.getMinute())) {
                t = t.plusMinutes(1);
                continue;
            }
            ZonedDateTime z = ZonedDateTime.ofLocal(t, after.getZone(), null);
            if (z.isAfter(after)) return Optional.of(secondPass(after, z));
            if (everyHour()) {
                ZonedDateTime late = z.withLaterOffsetAtOverlap();   // inside the repeated hour: its second pass
                if (late.isAfter(after)) return Optional.of(late);
            }
            t = t.plusMinutes(1);   // fall-back repeat or a gap time that maps back onto an instant already passed
        }
        return Optional.empty();
    }

    private boolean everyHour() {
        return hours.cardinality() == 24;
    }

    private boolean matches(LocalDateTime t) {
        return months.get(t.getMonthValue()) && dayMatches(t.toLocalDate()) && hours.get(t.getHour()) && minutes.get(t.getMinute());
    }

    /**
     * Vixie cron runs an every-hour expression through both passes of a fall-back hour (a fixed-time one runs once). The
     * local-time scan only sees the first pass, so when a fall-back lies between {@code after} and {@code found}, the second
     * pass is searched for an earlier fire.
     */
    private ZonedDateTime secondPass(ZonedDateTime after, ZonedDateTime found) {
        if (!everyHour()) return found;
        java.time.zone.ZoneOffsetTransition tr = after.getZone().getRules().nextTransition(after.toInstant());
        if (tr == null || !tr.isOverlap() || !tr.getInstant().isBefore(found.toInstant())) return found;
        for (LocalDateTime t = tr.getDateTimeAfter(); t.isBefore(tr.getDateTimeBefore()); t = t.plusMinutes(1)) {
            if (!matches(t)) continue;
            ZonedDateTime z = ZonedDateTime.ofStrict(t, tr.getOffsetAfter(), after.getZone());
            if (z.isAfter(after) && z.isBefore(found)) return z;
        }
        return found;
    }

    @Override
    public String toString() {
        return source;
    }
}
