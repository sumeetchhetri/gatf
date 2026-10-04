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
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import com.gatf.executor.core.ShardSplitter;

/** Δ175: matrix spec parsing, cartesian / zip expansion, stable row ids and the deterministic shard split. */
class MatrixSpecTest {

    @TempDir
    File tmp;

    private static List<String> ids(List<MatrixRow> rows) {
        List<String> out = new ArrayList<String>();
        for (MatrixRow r : rows) out.add(r.id);
        return out;
    }

    @Test
    void threeByTwoCartesianIsSixRowsInAxisOrder() {
        MatrixSpec m = MatrixSpec.parse("profiles=dev,staging,prod;browsers=chrome,firefox", tmp, tmp, null);
        List<MatrixRow> rows = m.expand();
        assertThat(rows).hasSize(6);
        assertThat(ids(rows)).containsExactly("dev.chrome", "dev.firefox", "staging.chrome", "staging.firefox", "prod.chrome", "prod.firefox");
        assertThat(rows.get(3).label).isEqualTo("staging/firefox");
        assertThat(rows.get(3).dirName()).isEqualTo("row-staging.firefox");
        assertThat(rows).extracting(r -> r.index).containsExactly(0, 1, 2, 3, 4, 5);
    }

    @Test
    void zipPairsByPositionAndBroadcastsAOneValueAxis() throws Exception {
        MatrixSpec m = MatrixSpec.parse("{\"mode\":\"zip\",\"profiles\":[\"dev\",\"staging\"],\"browsers\":[\"chrome\"],"
                + "\"data\":{\"rows\":[{\"user\":\"a\"},{\"user\":\"b\"}]}}", tmp, tmp, null);
        List<MatrixRow> rows = m.expand();
        assertThat(ids(rows)).containsExactly("dev.chrome.r1", "staging.chrome.r2");
        assertThat(rows.get(1).data).containsEntry("user", "b");
        assertThat(rows.get(1).label).isEqualTo("staging/chrome/row 2");
        assertThatThrownBy(() -> MatrixSpec.parse("profiles=dev,staging,prod;browsers=chrome,firefox;mode=zip", tmp, tmp, null).expand())
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("same length");
    }

    @Test
    void dataFromCsvWithIdColumnKeysRowsByValue() throws Exception {
        File csv = new File(tmp, "users.csv");
        Files.writeString(csv.toPath(), "﻿user,role,password\nalice,admin,\"p,1\"\n\nbob smith,viewer,p2\n");
        MatrixSpec m = MatrixSpec.parse("{\"browsers\":[\"chrome\"],\"data\":{\"file\":\"users.csv\",\"idColumn\":\"user\"}}", tmp, tmp, null);
        List<MatrixRow> rows = m.expand();
        assertThat(rows).hasSize(2);
        assertThat(rows.get(0).id).isEqualTo("chrome.alice");
        assertThat(rows.get(0).data).containsEntry("password", "p,1");
        assertThat(rows.get(1).id).startsWith("chrome.bob_smith-");   // changed by SafeNames: hash suffix
        assertThat(rows.get(1).label).isEqualTo("chrome/row bob smith");
        assertThat(m.dataSource).isEqualTo("data file users.csv");
    }

    @Test
    void dataFromAConfigProvider() {
        MatrixSpec.Providers p = name -> "users".equals(name) ? List.of(Map.of("u", "x"), Map.of("u", "y"), Map.of("u", "z")) : null;
        List<MatrixRow> rows = MatrixSpec.parse("{\"profiles\":[\"dev\"],\"data\":{\"provider\":\"users\"}}", tmp, tmp, p).expand();
        assertThat(ids(rows)).containsExactly("dev.r1", "dev.r2", "dev.r3");
        assertThatThrownBy(() -> MatrixSpec.parse("{\"data\":{\"provider\":\"dbrows\"}}", tmp, tmp, p))
                .hasMessageContaining("only known at run time");
    }

    @Test
    void badSpecsFailBeforeAnyRowWithoutLeakingValues() throws Exception {
        assertThatThrownBy(() -> MatrixSpec.parse("profiles=dev,DEV", tmp, tmp, null)).hasMessageContaining("twice");
        assertThatThrownBy(() -> MatrixSpec.parse("profiles=bad name!", tmp, tmp, null)).hasMessageContaining("invalid profile name");
        assertThatThrownBy(() -> MatrixSpec.parse("mode=zip", tmp, tmp, null)).hasMessageContaining("no axis");
        assertThatThrownBy(() -> MatrixSpec.parse("{\"profilez\":[\"a\"]}", tmp, tmp, null)).hasMessageContaining("unknown key 'profilez'");
        assertThatThrownBy(() -> MatrixSpec.parse("{\"browsers\":\"a,b,c\",\"maxRows\":2}", tmp, tmp, null).expand()).hasMessageContaining("exceed maxRows");
        assertThatThrownBy(() -> MatrixSpec.parse("nope.json", tmp, tmp, null)).hasMessageContaining("no such spec file");
        assertThatThrownBy(() -> MatrixSpec.parse("{\"data\":{\"rows\":[{\"k\":\"S3cr3tValue\"},{\"k\":\"S3cr3tValue\"}]},\"idColumn\":\"k\"}", tmp, tmp, null))
                .hasMessageContaining("repeats a value").satisfies(e -> assertThat(e.getMessage()).doesNotContain("S3cr3tValue"));
        File broken = new File(tmp, "m.json");
        Files.writeString(broken.toPath(), "{\"profiles\": [\"sekrit-in-broken-json\"");
        assertThatThrownBy(() -> MatrixSpec.parse("m.json", tmp, tmp, null)).hasMessageContaining("not valid JSON")
                .satisfies(e -> assertThat(e.getMessage()).doesNotContain("sekrit"));
    }

    @Test
    void rowIdsDependOnValuesNotPosition() {
        List<MatrixRow> a = MatrixSpec.parse("profiles=dev,staging;browsers=chrome,firefox", tmp, tmp, null).expand();
        List<MatrixRow> b = MatrixSpec.parse("profiles=staging,dev;browsers=firefox,chrome", tmp, tmp, null).expand();
        assertThat(new HashSet<String>(ids(a))).isEqualTo(new HashSet<String>(ids(b)));
    }

    @Test
    void shardingSplitsRowsDeterministicallyAndCompletely() {
        List<MatrixRow> rows = MatrixSpec.parse("profiles=p1,p2,p3,p4,p5;browsers=chrome,firefox,edge", tmp, tmp, null).expand();
        Set<String> seen = new HashSet<String>();
        int min = Integer.MAX_VALUE, max = 0;
        for (int i = 1; i <= 4; i++) {
            List<MatrixRow> s = MatrixSpec.shard(rows, new ShardSplitter(i, 4));
            for (MatrixRow r : s) assertThat(seen.add(r.id)).as("row in two shards: " + r.id).isTrue();
            min = Math.min(min, s.size());
            max = Math.max(max, s.size());
            // the same shard on another machine, with the rows in another order, gets the same rows
            List<MatrixRow> shuffled = new ArrayList<MatrixRow>(rows);
            Collections.reverse(shuffled);
            assertThat(new HashSet<String>(ids(MatrixSpec.shard(shuffled, new ShardSplitter(i, 4))))).isEqualTo(new HashSet<String>(ids(s)));
            assertThat(ids(MatrixSpec.shard(rows, new ShardSplitter(i, 4)))).isEqualTo(ids(s));
        }
        assertThat(seen).hasSize(15);
        assertThat(max - min).isLessThanOrEqualTo(1);
        assertThat(MatrixSpec.shard(rows, null)).isSameAs(rows);
        // more shards than rows: some shards are empty, none is in two
        List<MatrixRow> two = MatrixSpec.parse("browsers=chrome,firefox", tmp, tmp, null).expand();
        int total = 0;
        for (int i = 1; i <= 3; i++) total += MatrixSpec.shard(two, new ShardSplitter(i, 3)).size();
        assertThat(total).isEqualTo(2);
    }

    @Test
    void inlineJsonAndSpecFileAreTheSame() throws Exception {
        String json = "{\"profiles\":[\"dev\"],\"browsers\":[\"chrome\",\"firefox\"]}";
        File f = new File(tmp, "matrix.json");
        Files.writeString(f.toPath(), json);
        assertThat(ids(MatrixSpec.parse("matrix.json", tmp, tmp, null).expand())).isEqualTo(ids(MatrixSpec.parse(json, tmp, tmp, null).expand()));
        assertThat(ids(MatrixSpec.parse(f.getAbsolutePath(), null, null, null).expand())).containsExactly("dev.chrome", "dev.firefox");
    }

    @Test
    void dataRowsOnlyMatrixKeepsColumnsInOrder() {
        Map<String, String> r = new LinkedHashMap<String, String>();
        r.put("b", "2");
        r.put("a", "1");
        MatrixRow row = new MatrixRow(0, null, null, "1", r);
        assertThat(row.data.keySet()).containsExactly("b", "a");
        assertThat(row.id).isEqualTo("r1");
        assertThatThrownBy(() -> new MatrixRow(0, " ", null, null, null)).isInstanceOf(IllegalArgumentException.class);
    }
}
