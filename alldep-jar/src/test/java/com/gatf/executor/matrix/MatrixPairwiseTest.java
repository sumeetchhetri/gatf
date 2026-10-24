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

import java.io.File;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Random;
import java.util.Set;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.gatf.executor.core.GatfExecutorConfig;

/** Δ218: matrix mode pairwise, named axes, exclude / require, and the unchanged cartesian / zip expansion. */
class MatrixPairwiseTest {

    @TempDir
    File tmp;

    private static List<String> ids(List<MatrixRow> rows) {
        List<String> out = new ArrayList<String>();
        for (MatrixRow r : rows) out.add(r.id);
        return out;
    }

    private MatrixSpec spec(String json) {
        return MatrixSpec.parse(json, tmp, tmp, null);
    }

    @Test
    void pairwiseCoversEveryPairOfProfileBrowserAxisAndDataWithFewerRows() {
        MatrixSpec m = spec("{\"mode\":\"pairwise\",\"profiles\":[\"dev\",\"staging\",\"prod\"],\"browsers\":[\"chrome\",\"firefox\",\"edge\"],"
                + "\"axes\":{\"os\":[\"linux\",\"windows\",\"mac\"]},\"data\":{\"rows\":[{\"u\":\"a\"},{\"u\":\"b\"},{\"u\":\"c\"}]}}");
        List<MatrixRow> rows = m.expand();
        assertThat(m.cartesianCount()).isEqualTo(81);
        assertThat(rows.size()).isBetween(9, 16);
        Set<String> pairs = new HashSet<String>();
        for (MatrixRow r : rows) {
            String[] v = { "p=" + r.profile, "b=" + r.browser, "os=" + r.axes.get("os"), "d=" + r.dataKey };
            for (int i = 0; i < v.length; i++) for (int j = i + 1; j < v.length; j++) pairs.add(v[i] + "|" + v[j]);
        }
        assertThat(pairs).hasSize(6 * 9);   // 6 axis pairs × 3 × 3 values
        assertThat(rows).extracting(r -> r.index).containsExactlyElementsOf(range(rows.size()));
        assertThat(rows.get(0).id).matches("[a-z]+\\.[a-z]+\\.os-[a-z]+\\.r[123]");
        assertThat(rows.get(0).label).contains("/os=");
        assertThat(rows.get(0).data).containsKey("u");
        assertThat(ids(spec("{\"mode\":\"pairwise\",\"profiles\":[\"dev\",\"staging\",\"prod\"],\"browsers\":[\"chrome\",\"firefox\",\"edge\"],"
                + "\"axes\":{\"os\":[\"linux\",\"windows\",\"mac\"]},\"data\":{\"rows\":[{\"u\":\"a\"},{\"u\":\"b\"},{\"u\":\"c\"}]}}").expand())).isEqualTo(ids(rows));
    }

    private static List<Integer> range(int n) {
        List<Integer> l = new ArrayList<Integer>();
        for (int i = 0; i < n; i++) l.add(i);
        return l;
    }

    @Test
    void theSeedPicksTheRowsAndTheDefaultSeedIsFixed() {
        String base = "\"profiles\":[\"a\",\"b\",\"c\",\"d\"],\"browsers\":[\"x\",\"y\",\"z\"],\"axes\":{\"os\":[\"l\",\"w\",\"m\"],\"lang\":[\"en\",\"de\",\"fr\"]}";
        List<String> dflt = ids(spec("{\"mode\":\"pairwise\"," + base + "}").expand());
        assertThat(ids(spec("{\"mode\":\"pairwise\",\"seed\":1," + base + "}").expand())).isEqualTo(dflt);
        boolean differs = false;
        for (int s = 2; s < 8 && !differs; s++) differs = !ids(spec("{\"mode\":\"pairwise\",\"seed\":" + s + "," + base + "}").expand()).equals(dflt);
        assertThat(differs).as("another seed picks other rows").isTrue();
        assertThat(ids(MatrixSpec.parse("profiles=a,b,c;browsers=x,y;mode=pairwise;seed=1", tmp, tmp, null).expand())).hasSize(6);
        assertThatThrownBy(() -> spec("{\"mode\":\"pairwise\",\"seed\":1.5,\"profiles\":[\"a\"]}")).hasMessageContaining("seed must be a whole number");
        assertThatThrownBy(() -> MatrixSpec.parse("profiles=a;seed=x", tmp, tmp, null)).hasMessageContaining("seed must be a whole number");
    }

    @Test
    void excludeDropsMatchingRowsInEveryModeAndPairwiseStillCoversTheRest() {
        String axes = "\"browsers\":[\"chrome\",\"safari\"],\"axes\":{\"os\":[\"linux\",\"mac\",\"windows\"]},"
                + "\"exclude\":[{\"browser\":\"Safari\",\"os\":[\"linux\",\"windows\"]}]";
        MatrixSpec c = spec("{\"mode\":\"cartesian\"," + axes + "}");
        assertThat(ids(c.expand())).containsExactly("chrome.os-linux", "chrome.os-mac", "chrome.os-windows", "safari.os-mac");
        assertThat(c.excludedRows).isEqualTo(2);
        MatrixSpec p = spec("{\"mode\":\"pairwise\"," + axes + "}");
        assertThat(new HashSet<String>(ids(p.expand()))).isEqualTo(new HashSet<String>(ids(c.expand())));   // every allowed pair needs all 4
        assertThatThrownBy(() -> spec("{\"mode\":\"zip\",\"browsers\":[\"chrome\",\"safari\",\"chrome\"],\"axes\":{\"os\":[\"linux\",\"linux\",\"mac\"]},"
                + "\"exclude\":[{\"browser\":\"safari\",\"os\":\"linux\"}]}")).hasMessageContaining("browsers lists 'chrome' twice").isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void zipWithExcludeDropsThePairedRow() {
        MatrixSpec z = spec("{\"mode\":\"zip\",\"profiles\":[\"dev\",\"staging\",\"prod\"],\"axes\":{\"os\":[\"linux\",\"mac\",\"windows\"]},"
                + "\"exclude\":[{\"profile\":\"staging\"}]}");
        assertThat(ids(z.expand())).containsExactly("dev.os-linux", "prod.os-windows");
        assertThat(z.excludedRows).isEqualTo(1);
        assertThat(z.expand()).extracting(r -> r.index).containsExactly(0, 1);
    }

    @Test
    void requireKeepsOnlyMatchingRowsAndDataColumnsCanBeKeys() {
        MatrixSpec m = spec("{\"profiles\":[\"dev\",\"staging\"],\"data\":{\"rows\":[{\"user\":\"alice\",\"tier\":\"gold\"},"
                + "{\"user\":\"bob\",\"tier\":\"free\"},{\"user\":\"carol\",\"tier\":\"gold\"}],\"idColumn\":\"user\"},"
                + "\"require\":[{\"profile\":\"dev\"},{\"tier\":\"GOLD\"}],\"exclude\":[{\"profile\":\"staging\",\"user\":\"carol\"}]}");
        assertThat(ids(m.expand())).containsExactly("dev.alice", "dev.bob", "dev.carol", "staging.alice");
        MatrixSpec pw = spec("{\"mode\":\"pairwise\",\"profiles\":[\"dev\",\"staging\"],\"browsers\":[\"a\",\"b\"],"
                + "\"data\":{\"rows\":[{\"tier\":\"gold\"},{\"tier\":\"free\"}]},\"require\":[{\"tier\":\"gold\"}]}");
        for (MatrixRow r : pw.expand()) assertThat(r.data.get("tier")).isEqualTo("gold");
        // a data column called browser works as a key when the matrix has no browsers axis
        MatrixSpec col = spec("{\"profiles\":[\"dev\",\"staging\"],\"data\":{\"rows\":[{\"browser\":\"chrome\"},{\"browser\":\"safari\"}]},"
                + "\"exclude\":[{\"browser\":\"safari\",\"profile\":\"dev\"}]}");
        assertThat(ids(col.expand())).containsExactly("dev.r1", "staging.r1", "staging.r2");
    }

    @Test
    void badRulesAndAxesFailBeforeAnyRowWithoutLeakingDataValues() {
        assertThatThrownBy(() -> spec("{\"browsers\":[\"a\"],\"exclude\":[{\"os\":\"linux\"}]}")).hasMessageContaining("'os', which is not an axis");
        assertThatThrownBy(() -> spec("{\"browsers\":[\"chrome\"],\"exclude\":[{\"browser\":\"safarii\"}]}")).hasMessageContaining("'safarii' is not one of");
        assertThatThrownBy(() -> spec("{\"browsers\":[\"a\"],\"exclude\":[{}]}")).hasMessageContaining("non-empty objects");
        assertThatThrownBy(() -> spec("{\"browsers\":[\"a\"],\"exclude\":{\"browser\":\"a\"}}")).hasMessageContaining("array of objects");
        assertThatThrownBy(() -> spec("{\"browsers\":[\"a\"],\"require\":[{\"browser\":[]}]}")).hasMessageContaining("empty list");
        assertThatThrownBy(() -> spec("{\"browsers\":[\"a\"],\"exclude\":[{\"browser\":{\"x\":1}}]}")).hasMessageContaining("names or arrays of names");
        assertThatThrownBy(() -> spec("{\"browsers\":[\"a\",\"b\"],\"exclude\":[{\"browser\":\"a\"},{\"browser\":\"b\"}]}").expand()).hasMessageContaining("leave no row");
        assertThatThrownBy(() -> spec("{\"mode\":\"pairwise\",\"browsers\":[\"a\"],\"exclude\":[{\"browser\":\"a\"}]}").expand()).hasMessageContaining("leave no row");
        assertThatThrownBy(() -> spec("{\"data\":{\"rows\":[{\"pin\":\"S3cr3tPin\"}]},\"exclude\":[{\"pin\":\"S3cr3tPinX\"}]}"))
                .hasMessageContaining("no data row has that value in column 'pin'").satisfies(e -> assertThat(e.getMessage()).doesNotContain("S3cr3t"));
        assertThatThrownBy(() -> spec("{\"axes\":{\"bad name\":[\"a\"]}}")).hasMessageContaining("letters, digits and _");
        assertThatThrownBy(() -> spec("{\"axes\":{\"browser\":[\"a\"]}}")).hasMessageContaining("reserved name");
        assertThatThrownBy(() -> spec("{\"axes\":{\"os\":[]}}")).hasMessageContaining("no values");
        assertThatThrownBy(() -> spec("{\"axes\":{\"os\":[\"a\",\"A\"]}}")).hasMessageContaining("twice");
        assertThatThrownBy(() -> spec("{\"axes\":{\"u\":[\"a\"]},\"data\":{\"rows\":[{\"u\":\"x\"}]}}")).hasMessageContaining("name of a data column");
        assertThatThrownBy(() -> spec("{\"axes\":[\"os\"]}")).hasMessageContaining("axes must be an object");
        assertThatThrownBy(() -> spec("{\"mode\":\"allpairs\",\"profiles\":[\"a\"]}")).hasMessageContaining("cartesian, zip or pairwise");
        StringBuilder big = new StringBuilder("{\"mode\":\"pairwise\",\"axes\":{\"a\":[");
        for (int i = 0; i < 60; i++) big.append(i == 0 ? "" : ",").append("\"a").append(i).append('"');
        big.append("],\"b\":[");
        for (int i = 0; i < 60; i++) big.append(i == 0 ? "" : ",").append("\"b").append(i).append('"');
        big.append("]}}");
        assertThatThrownBy(() -> spec(big.toString()).expand()).hasMessageContaining("than maxRows 256");
    }

    @Test
    void aOneAxisPairwiseRunsEachValueOnce() {
        assertThat(ids(MatrixSpec.parse("browsers=chrome,firefox,edge;mode=pairwise", tmp, tmp, null).expand()))
                .containsExactlyInAnyOrder("chrome", "firefox", "edge");
        assertThat(ids(spec("{\"axes\":{\"os\":[\"linux\",\"mac\"]}}").expand())).containsExactly("os-linux", "os-mac");
    }

    @Test
    void namedAxisValuesBecomeRowVariablesAndAreInTheSummary() throws Exception {
        MatrixSpec m = spec("{\"mode\":\"pairwise\",\"profiles\":[\"dev\",\"staging\"],\"axes\":{\"client\":[\"web\",\"mobile\"],\"cdn\":[\"on\",\"off\"]},"
                + "\"exclude\":[{\"profile\":\"staging\",\"client\":\"mobile\",\"cdn\":\"off\"}]}");
        List<MatrixRow> rows = m.expand();
        MatrixRow r = rows.get(0);
        MatrixRowOverlay.Row child = MatrixRowOverlay.Row.fromJson(MatrixRowOverlay.Row.toJson(r, tmp));
        assertThat(child.data).containsEntry("client", r.axes.get("client")).containsEntry("cdn", r.axes.get("cdn"));
        GatfExecutorConfig cfg = new GatfExecutorConfig();
        MatrixRowOverlay.withRowData(cfg, null, child);
        assertThat(cfg.getGatfTestDataConfig().getGlobalVariables()).containsEntry("client", r.axes.get("client")).containsEntry("matrixRow", r.id);
        // two toggles with the same values never clash: the id piece carries the axis name
        Set<String> lower = new LinkedHashSet<String>();
        for (MatrixRow x : rows) assertThat(lower.add(x.id.toLowerCase(Locale.ROOT))).isTrue();

        Map<String, Integer> exits = new LinkedHashMap<String, Integer>();
        for (MatrixRow x : rows) exits.put(x.id, 0);
        Map<String, Object> d = MatrixRunner.describe(m, rows.size(), rows, exits);
        assertThat(d).containsEntry("mode", "pairwise").containsEntry("cartesian", 8L).containsEntry("seed", 1L);
        assertThat(d.get("axes")).isEqualTo(List.of("profile", "client", "cdn"));
        String json = new ObjectMapper().writeValueAsString(d);
        assertThat(json).contains("\"axes\":{\"client\":");
        assertThat(MatrixRunner.sizeNote(m)).isEqualTo(" (cartesian 8, seed 1)");
        assertThat(MatrixRunner.axesNote(m)).isEqualTo(", client web,mobile, cdn on,off");

        Map<String, Object> rec = new LinkedHashMap<String, Object>();
        MatrixResults.fields(rec, r);
        assertThat(rec).containsKey("axes");

        MatrixSpec c = spec("{\"profiles\":[\"dev\",\"staging\"],\"axes\":{\"client\":[\"web\",\"mobile\"]},\"exclude\":[{\"profile\":\"staging\",\"client\":\"mobile\"}]}");
        List<MatrixRow> cr = c.expand();
        assertThat(MatrixRunner.sizeNote(c)).isEqualTo(" (cartesian 4, 1 excluded)");
        assertThat(MatrixRunner.describe(c, cr.size(), cr, new LinkedHashMap<String, Integer>())).containsEntry("excluded", 1L).doesNotContainKey("seed");
    }

    @Test
    void plainCartesianAndZipSummariesAndConsoleNotesAreUnchanged() {
        MatrixSpec c = MatrixSpec.parse("profiles=dev,staging;browsers=chrome", tmp, tmp, null);
        List<MatrixRow> rows = c.expand();
        assertThat(MatrixRunner.sizeNote(c)).isEmpty();
        assertThat(MatrixRunner.axesNote(c)).isEmpty();
        assertThat(MatrixRunner.describe(c, rows.size(), rows, new LinkedHashMap<String, Integer>()).keySet())
                .containsExactly("mode", "total", "axes", "rows");
        MatrixSpec z = MatrixSpec.parse("profiles=dev,staging;browsers=chrome;mode=zip", tmp, tmp, null);
        List<MatrixRow> zr = z.expand();
        assertThat(MatrixRunner.sizeNote(z)).isEmpty();
        assertThat(MatrixRunner.describe(z, zr.size(), zr, new LinkedHashMap<String, Integer>()).keySet())
                .containsExactly("mode", "total", "axes", "rows");
    }

    /** The Δ175 expansion, verbatim, as the reference: cartesian and zip must stay byte-identical (ids, labels, order). */
    static List<MatrixRow> legacy(MatrixSpec m) {
        List<String> ps = m.profiles.isEmpty() ? nulls() : m.profiles, bs = m.browsers.isEmpty() ? nulls() : m.browsers;
        int dn = m.data.isEmpty() ? 1 : m.data.size();
        List<MatrixRow> out = new ArrayList<MatrixRow>();
        if (MatrixSpec.ZIP.equals(m.mode)) {
            int n = 1;
            for (int len : new int[] { m.profiles.size(), m.browsers.size(), m.data.size() }) {
                if (len <= 1) continue;
                if (n > 1 && len != n) throw new IllegalArgumentException("--matrix: mode zip needs axes of the same length (or one value); got profiles "
                        + m.profiles.size() + ", browsers " + m.browsers.size() + ", data " + m.data.size());
                n = len;
            }
            if (n > Math.min(m.maxRows, MatrixSpec.MAX_ROWS)) throw new IllegalArgumentException("--matrix: " + n + " rows exceed maxRows " + Math.min(m.maxRows, MatrixSpec.MAX_ROWS));
            for (int i = 0; i < n; i++) {
                out.add(legacyRow(m, out.size(), ps.get(ps.size() == 1 ? 0 : i), bs.get(bs.size() == 1 ? 0 : i), m.data.isEmpty() ? -1 : (m.data.size() == 1 ? 0 : i)));
            }
        } else {
            long n = (long) ps.size() * bs.size() * dn;
            if (n > Math.min(m.maxRows, MatrixSpec.MAX_ROWS)) throw new IllegalArgumentException("--matrix: " + n + " rows exceed maxRows " + Math.min(m.maxRows, MatrixSpec.MAX_ROWS));
            for (String p : ps) for (String b : bs) for (int d = 0; d < dn; d++) out.add(legacyRow(m, out.size(), p, b, m.data.isEmpty() ? -1 : d));
        }
        return out;
    }

    private static MatrixRow legacyRow(MatrixSpec m, int index, String p, String b, int d) {
        Map<String, String> values = d < 0 ? null : m.data.get(d);
        String key = d < 0 ? null : m.idColumn != null ? values.get(m.idColumn).trim() : String.valueOf(d + 1);
        return new MatrixRow(index, p, b, key, values, m.idColumn == null);
    }

    private static List<String> nulls() {
        List<String> l = new ArrayList<String>();
        l.add(null);
        return l;
    }

    private static String dump(List<MatrixRow> rows) {
        StringBuilder b = new StringBuilder();
        for (MatrixRow r : rows) b.append(r.index).append('|').append(r.id).append('|').append(r.label).append('|').append(r.profile).append('|')
                .append(r.browser).append('|').append(r.dataKey).append('|').append(r.data).append('\n');
        return b.toString();
    }

    @Test
    void cartesianAndZipWithoutTheNewKeysExpandExactlyAsBefore() {
        Random rnd = new Random(175218);
        for (int iter = 0; iter < 400; iter++) {
            boolean zip = rnd.nextBoolean();
            int np = rnd.nextInt(4), nb = rnd.nextInt(4), nd = rnd.nextInt(5);
            if (zip) {
                int n = 1 + rnd.nextInt(4);
                np = rnd.nextBoolean() ? n : rnd.nextInt(2);
                nb = rnd.nextBoolean() ? n : rnd.nextInt(2);
                nd = rnd.nextBoolean() ? n : rnd.nextInt(2);
                if (rnd.nextInt(10) == 0) nd = n + 1;   // sometimes unequal: the same error
            }
            if (np + nb + nd == 0) np = 1;
            StringBuilder j = new StringBuilder("{\"mode\":\"" + (zip ? "zip" : "cartesian") + "\"");
            if (np > 0) j.append(",\"profiles\":").append(names("p", np));
            if (nb > 0) j.append(",\"browsers\":").append(names("b", nb));
            boolean idCol = rnd.nextBoolean();
            if (nd > 0) {
                j.append(",\"data\":{\"rows\":[");
                for (int d = 0; d < nd; d++) j.append(d == 0 ? "" : ",").append("{\"u\":\"user ").append(d).append("\",\"v\":\"").append(rnd.nextInt(9)).append("\"}");
                j.append("]").append(idCol ? ",\"idColumn\":\"u\"" : "").append("}");
            }
            if (rnd.nextInt(8) == 0) j.append(",\"maxRows\":").append(1 + rnd.nextInt(10));
            j.append("}");
            MatrixSpec m = spec(j.toString());
            String want, got;
            try {
                want = dump(legacy(m));
            } catch (IllegalArgumentException e) {
                want = "ERR " + e.getMessage();
            }
            try {
                got = dump(m.expand());
            } catch (IllegalArgumentException e) {
                got = "ERR " + e.getMessage();
            }
            assertThat(got).as(j.toString()).isEqualTo(want);
        }
    }

    private static String names(String prefix, int n) {
        StringBuilder b = new StringBuilder("[");
        for (int i = 0; i < n; i++) b.append(i == 0 ? "" : ",").append('"').append(prefix).append(i).append('"');
        return b.append(']').toString();
    }

    @Test
    void verifierRound1Findings() {
        // M1: a rule that can only fail at the last axis, over eight axes of 16 values, is decided at once
        StringBuilder j = new StringBuilder("{\"mode\":\"pairwise\",\"maxRows\":4096,\"browsers\":[\"chrome\",\"safari\"],\"axes\":{");
        StringBuilder all = new StringBuilder();
        for (int a = 0; a < 8; a++) {
            j.append(a == 0 ? "" : ",").append("\"a").append(a).append("\":[");
            for (int v = 0; v < 16; v++) {
                j.append(v == 0 ? "" : ",").append("\"v").append(v).append('"');
                if (a == 7) all.append(v == 0 ? "" : ",").append("\"v").append(v).append('"');
            }
            j.append(']');
        }
        String spec = j.append("},\"exclude\":[{\"browser\":\"safari\",\"a7\":[").append(all).append("]}]}").toString();
        long t0 = System.nanoTime();
        List<MatrixRow> rows = spec(spec).expand();
        assertThat((System.nanoTime() - t0) / 1_000_000L).as("ms").isLessThan(20_000L);
        for (MatrixRow r : rows) assertThat(r.browser).isEqualTo("chrome");
        // the same with the domain split over two entries
        String split = spec.replace("\"exclude\":[{\"browser\":\"safari\",\"a7\":[" + all + "]}]",
                "\"exclude\":[{\"browser\":\"safari\",\"a7\":[\"v0\",\"v1\",\"v2\",\"v3\",\"v4\",\"v5\",\"v6\",\"v7\"]},"
                + "{\"browser\":\"safari\",\"a7\":[\"v8\",\"v9\",\"v10\",\"v11\",\"v12\",\"v13\",\"v14\",\"v15\"]}]");
        assertThat(split).isNotEqualTo(spec);
        for (MatrixRow r : spec(split).expand()) assertThat(r.browser).isEqualTo("chrome");

        // minor 1: one-value axes (no profiles, browsers or data) don't change the rows of the real axes
        assertThat(spec("{\"mode\":\"pairwise\",\"axes\":{\"a\":[\"1\",\"2\",\"3\"],\"b\":[\"1\",\"2\",\"3\"],\"c\":[\"1\",\"2\",\"3\"]}}").expand()).hasSize(9);
        // minor 2: a typo in a data-column value is an error that names the column only
        assertThatThrownBy(() -> spec("{\"data\":{\"rows\":[{\"t\":\"gold\"},{\"t\":\"free\"}]},\"exclude\":[{\"t\":[\"gold\",\"platinum-typo\"]}]}"))
                .hasMessageContaining("one of those values in column 't'").satisfies(e -> assertThat(e.getMessage()).doesNotContain("platinum"));
        // minor 3: profile / browser keys ignore case, like their values
        assertThat(ids(spec("{\"browsers\":[\"chrome\",\"safari\"],\"exclude\":[{\"Browser\":\"safari\"}]}").expand())).containsExactly("chrome");
        // minor 5: cartesian with rules stops as soon as the kept rows pass maxRows
        assertThatThrownBy(() -> spec("{\"maxRows\":3,\"browsers\":[\"a\",\"b\",\"c\"],\"axes\":{\"x\":[\"1\",\"2\"]},\"exclude\":[{\"browser\":\"a\",\"x\":\"1\"}]}").expand())
                .hasMessageContaining("more than 3 rows are left");
        // round 2: four entries that together exclude safari, each naming two halves of two axes, are decided quickly
        StringBuilder q = new StringBuilder("{\"mode\":\"pairwise\",\"maxRows\":4096,\"browsers\":[\"chrome\",\"safari\"],\"axes\":{");
        for (int a = 0; a < 8; a++) {
            q.append(a == 0 ? "" : ",").append("\"a").append(a).append("\":[");
            for (int v = 0; v < 8; v++) q.append(v == 0 ? "" : ",").append("\"v").append(v).append('"');
            q.append(']');
        }
        String lo = "[\"v0\",\"v1\",\"v2\",\"v3\"]", hi = "[\"v4\",\"v5\",\"v6\",\"v7\"]";
        q.append("},\"exclude\":[");
        String[][] halves = { { lo, lo }, { lo, hi }, { hi, lo }, { hi, hi } };
        for (int i = 0; i < 4; i++) q.append(i == 0 ? "" : ",").append("{\"browser\":\"safari\",\"a6\":").append(halves[i][0]).append(",\"a7\":").append(halves[i][1]).append('}');
        q.append("]}");
        long t1 = System.nanoTime();
        for (MatrixRow r : spec(q.toString()).expand()) assertThat(r.browser).isEqualTo("chrome");
        assertThat((System.nanoTime() - t1) / 1_000_000L).as("ms").isLessThan(20_000L);
    }
}
