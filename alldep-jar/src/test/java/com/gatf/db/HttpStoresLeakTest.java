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
package com.gatf.db;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Clock;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Test;

import com.gatf.secret.Redactor;

/**
 * Δ200 leak test: a store that echoes every request header and body back in an error. No password, API key, secret
 * key, session token or basic-auth token may reach an exception message, {@code describe()}, the config's
 * {@code toString()} or the start-up line, for any of the five kinds.
 */
public class HttpStoresLeakTest {

    static final String PW = "Leak-Pw-90817";
    static final String API_KEY = "Leak-ApiKey-55120";
    static final String TOKEN = "Leak-Token-33190";

    /** Replies 500 with everything it received. */
    static FakeHttpStore echo() {
        return new FakeHttpStore(s -> new FakeHttpStore.Reply(500, "echo " + s.method + " " + s.pathAndQuery + " " + s.headers + " " + s.body));
    }

    static List<String> exercise(DbProvider p, DbConfig cfg, String read, String target) {
        List<String> out = new ArrayList<>();
        out.add(p.describe());
        out.add(cfg.toString());
        out.add(StoreArgs.describe(p.kind(), cfg));
        try {
            p.query(DbQuery.of(read).target(target).named(Map.of("v", PW)).build());
        } catch (DbException e) {
            out.add(e.getMessage());
        }
        try {
            p.execute(DbQuery.of("x").build());
        } catch (DbException e) {
            out.add(e.getMessage());
        }
        p.close();
        return out;
    }

    @Test
    void noSecretInAnyMessage() {
        List<String> seen = new ArrayList<>();
        try (FakeHttpStore store = echo()) {
            DbConfig es = DbConfig.builder("es").url(store.url()).user("u").password(PW).option("apiKey", API_KEY).option("allowWrites", "true").build();
            ElasticDbProvider e = new ElasticDbProvider();
            e.open(es);
            seen.addAll(exercise(e, es, "{\"query\":{\"term\":{\"x\":\":v\"}}}", "orders"));

            DbConfig osb = DbConfig.builder("os").url(store.url().replace("http://", "http://u:" + PW + "@")).build();
            ElasticDbProvider os = new ElasticDbProvider(true);
            os.open(osb);
            seen.addAll(exercise(os, osb, "SELECT 1", null));

            DbConfig ch = DbConfig.builder("ch").url(store.url()).user("default").password(PW).build();
            ClickHouseDbProvider c = new ClickHouseDbProvider();
            c.open(ch);
            seen.addAll(exercise(c, ch, "select :v", null));

            DbConfig ddb = DbConfig.builder("ddb").url(store.url()).user("AKIALEAK").password(PW).option("region", "us-east-1")
                    .option("sessionToken", TOKEN).build();
            DynamoDbProvider d = new DynamoDbProvider(null, Clock.systemUTC(), Map.of());
            d.open(ddb);
            seen.addAll(exercise(d, ddb, "Scan {\"FilterExpression\":\"a = :v\"}", "orders"));

            DbConfig neo = DbConfig.builder("neo").url(store.url()).user("neo4j").password(PW).build();
            Neo4jDbProvider n = new Neo4jDbProvider();
            n.open(neo);
            seen.addAll(exercise(n, neo, "MATCH (n {v: $v}) RETURN n", null));
        }
        String basic = java.util.Base64.getEncoder().encodeToString(("u:" + PW).getBytes());
        assertThat(seen).hasSizeGreaterThan(20);
        // the echo did reach the messages (so the test is meaningful) ...
        assertThat(String.join("\n", seen)).contains("echo POST").contains("x-amz-security-token");
        for (String s : seen) {
            assertThat(s).as(s).doesNotContain(PW).doesNotContain(API_KEY).doesNotContain(TOKEN).doesNotContain(basic);
        }
        // ... and the global redactor knows the option secrets, so logs and reports outside com.gatf.db are masked too
        assertThat(Redactor.mask("k=" + API_KEY + " t=" + TOKEN)).doesNotContain(API_KEY).doesNotContain(TOKEN);
    }

    @Test
    void storeArgsRegisterSecretsBeforeAnythingIsLogged() {
        String[] args = {"elasticsearch", "http://localhost:9200", "elastic", "Args-Pw-4411", "apiKey=Args-Key-7781", "allowWrites=true", "queryTimeoutSec=5"};
        DbConfig cfg = StoreArgs.config("es", args, 2, 500, null);
        String line = StoreArgs.describe(StoreArgs.kind(args), cfg);
        assertThat(line).contains("elasticsearch es http://localhost:9200 user=elastic password=****").contains("apiKey=****")
                .contains("allowWrites=true").doesNotContain("Args-Pw-4411").doesNotContain("Args-Key-7781");
        assertThat(cfg.queryTimeoutSec()).isEqualTo(5);
        assertThat(DbMask.mask("Args-Key-7781")).isEqualTo(DbMask.MASK);
    }

    @Test
    void malformedUrlsNeverEchoThePassword() {
        for (String url : new String[] {"http://u:pa/ssWORD9@host:9200", "http://u:pa@ssWORD9@host:9200", "http://u:pa ssWORD9@host"}) {
            String[] args = {"elasticsearch", url};
            DbConfig cfg = StoreArgs.config("es", args, 1, 0, null);
            assertThat(StoreArgs.describe("elasticsearch", cfg)).as(url).doesNotContain("ssWORD9");
            try {
                new ElasticDbProvider().open(cfg);
                // a URL that parses is fine as long as nothing leaked
            } catch (DbException e) {
                assertThat(e.getMessage()).as(url).doesNotContain("ssWORD9");
            }
        }
        assertThat(HttpDbProvider.safeUrl("http://h:9200/x")).isEqualTo("http://h:9200/x");
    }
}
