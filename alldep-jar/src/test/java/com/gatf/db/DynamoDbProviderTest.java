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
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Test;

import com.fasterxml.jackson.databind.JsonNode;

/** Δ200 R2: DynamoDB through SigV4 + the JDK HttpClient against a fake endpoint (DynamoDB Local's wire format). */
public class DynamoDbProviderTest {

    static final Clock CLOCK = Clock.fixed(Instant.parse("2026-11-16T10:00:00Z"), ZoneOffset.UTC);
    static final String SECRET = "dyn/Secret+Key-0042";

    static DynamoDbProvider open(FakeHttpStore store, String... options) {
        DbConfig.Builder b = DbConfig.builder("ddb").url(store.url()).user("AKIATEST").password(SECRET).option("region", "eu-west-1");
        for (String o : options) {
            int eq = o.indexOf('=');
            b.option(o.substring(0, eq), o.substring(eq + 1));
        }
        DynamoDbProvider p = new DynamoDbProvider(null, CLOCK, Map.of());
        p.open(b.build());
        return p;
    }

    static JsonNode body(FakeHttpStore.Seen s) throws Exception {
        return HttpDbProvider.JSON.readTree(s.body);
    }

    static String op(FakeHttpStore.Seen s) {
        return s.headers.get("x-amz-target").substring("DynamoDB_20120810.".length());
    }

    @Test
    void getItemBindsAsTextSignsAndAPassingAndFailingAssertion() throws Exception {
        try (FakeHttpStore store = new FakeHttpStore(s -> new FakeHttpStore.Reply(200,
                "{\"Item\":{\"pk\":{\"S\":\"order#1\"},\"qty\":{\"N\":\"3\"},\"price\":{\"N\":\"9.50\"},\"paid\":{\"BOOL\":false},"
                + "\"tags\":{\"SS\":[\"a\",\"b\"]},\"addr\":{\"M\":{\"city\":{\"S\":\"Pune\"}}},\"note\":{\"NULL\":true},"
                + "\"lines\":{\"L\":[{\"N\":\"1\"},{\"S\":\"x\"}]}}}"));
             DynamoDbProvider p = open(store)) {
            DbResult r = p.query(DbQuery.of("GetItem {\"Key\":{\"pk\":{\"S\":\":id\"}},\"ConsistentRead\":true}").target("orders")
                    .named(Map.of("id", "order#1")).build());
            FakeHttpStore.Seen s = store.last();
            assertThat(op(s)).isEqualTo("GetItem");
            assertThat(s.headers.get("content-type")).isEqualTo("application/x-amz-json-1.0");
            assertThat(s.headers.get("x-amz-date")).isEqualTo("20261116T100000Z");
            assertThat(s.headers.get("authorization")).startsWith("AWS4-HMAC-SHA256 Credential=AKIATEST/20261116/eu-west-1/dynamodb/aws4_request, "
                    + "SignedHeaders=content-type;host;x-amz-date;x-amz-target, Signature=");
            assertThat(body(s).path("TableName").asText()).isEqualTo("orders");
            assertThat(body(s).at("/Key/pk/S").asText()).isEqualTo("order#1");
            Map<String, Object> row = r.rows().get(0);
            assertThat(row).containsEntry("pk", "order#1").containsEntry("qty", 3L).containsEntry("price", new BigDecimal("9.50"))
                    .containsEntry("paid", false).containsEntry("tags", List.of("a", "b")).containsEntry("note", null)
                    .containsEntry("lines", List.of(1L, "x"));
            assertThat(r.toVarsByName(List.of("addr.city"), List.of("city")).get(0)).containsEntry("city", "Pune");
            assertThat(r.size() == 1).isTrue();                       // passes
            assertThat(Boolean.TRUE.equals(row.get("paid"))).isFalse();   // fails
        }
    }

    @Test
    void signatureMatchesWhatTheServerSaw() throws Exception {
        try (FakeHttpStore store = new FakeHttpStore(s -> new FakeHttpStore.Reply(200, "{}"));
             DynamoDbProvider p = open(store)) {
            p.query(DbQuery.of("{\"Key\":{\"pk\":{\"S\":\"x\"}}}").target("orders").build());
            FakeHttpStore.Seen s = store.last();
            assertThat(op(s)).isEqualTo("GetItem");
            Map<String, String> h = new java.util.LinkedHashMap<>();
            h.put("Content-Type", s.headers.get("content-type"));
            h.put("X-Amz-Target", s.headers.get("x-amz-target"));
            // recompute from what arrived (host header included): a server-side check would accept it
            java.net.URI u = java.net.URI.create("http://" + s.headers.get("host") + "/");
            Map<String, String> again = SigV4.sign("POST", u, h, s.body.getBytes(java.nio.charset.StandardCharsets.UTF_8),
                    "AKIATEST", SECRET, null, "eu-west-1", "dynamodb", CLOCK.instant());
            assertThat(s.headers.get("authorization")).isEqualTo(again.get("Authorization"));
        }
    }

    @Test
    void queryFillsExpressionValuesAndFollowsPages() throws Exception {
        int[] n = {0};
        try (FakeHttpStore store = new FakeHttpStore(s -> {
                n[0]++;
                return n[0] == 1
                        ? new FakeHttpStore.Reply(200, "{\"Items\":[{\"pk\":{\"S\":\"c#1\"},\"sk\":{\"N\":\"1\"}}],\"LastEvaluatedKey\":{\"pk\":{\"S\":\"c#1\"},\"sk\":{\"N\":\"1\"}}}")
                        : new FakeHttpStore.Reply(200, "{\"Items\":[{\"pk\":{\"S\":\"c#1\"},\"sk\":{\"N\":\"2\"}}]}");
             });
             DynamoDbProvider p = open(store)) {
            String evil = "c#1\" OR \"1\"=\"1";
            DbResult r = p.query(DbQuery.of("Query {\"KeyConditionExpression\":\"pk = :pk AND sk > :min\","
                    + "\"ExpressionAttributeValues\":{\":min\":{\"N\":\"0\"}}}").target("orders").named(Map.of("pk", evil)).build());
            assertThat(r.size()).isEqualTo(2);
            JsonNode first = body(store.seen.get(0));
            assertThat(first.at("/ExpressionAttributeValues/:pk/S").asText()).isEqualTo(evil);
            assertThat(first.at("/ExpressionAttributeValues/:min/N").asText()).isEqualTo("0");
            assertThat(first.has("ExclusiveStartKey")).isFalse();
            assertThat(body(store.seen.get(1)).at("/ExclusiveStartKey/sk/N").asText()).isEqualTo("1");
            assertThatThrownBy(() -> p.query(DbQuery.of("Query {\"KeyConditionExpression\":\"pk = :nope\"}").target("orders").build()))
                    .isInstanceOf(DbException.class).hasMessageContaining(":nope");
        }
    }

    @Test
    void maxRowsLimitsTheScan() throws Exception {
        try (FakeHttpStore store = new FakeHttpStore(s -> new FakeHttpStore.Reply(200,
                "{\"Items\":[{\"a\":{\"S\":\"1\"}},{\"a\":{\"S\":\"2\"}}],\"LastEvaluatedKey\":{\"a\":{\"S\":\"2\"}}}"));
             DynamoDbProvider p = open(store)) {
            assertThat(p.query(DbQuery.of("Scan {}").target("orders").maxRows(3).build()).size()).isEqualTo(3);
            assertThat(body(store.seen.get(0)).path("Limit").asInt()).isEqualTo(3);
            assertThat(body(store.seen.get(1)).path("Limit").asInt()).isEqualTo(1);
        }
    }

    @Test
    void partiqlSelectBindsTypedParametersAndWritesAreRefused() throws Exception {
        try (FakeHttpStore store = new FakeHttpStore(s -> new FakeHttpStore.Reply(200, "{\"Items\":[{\"pk\":{\"S\":\"c#1\"}}]}"));
             DynamoDbProvider p = open(store)) {
            p.query(DbQuery.of("SELECT * FROM \"orders\" WHERE pk = :pk AND qty > ?").bind(2).named(Map.of("pk", "c#1")).build());
            JsonNode b = body(store.last());
            assertThat(op(store.last())).isEqualTo("ExecuteStatement");
            assertThat(b.path("Statement").asText()).isEqualTo("SELECT * FROM \"orders\" WHERE pk = ? AND qty > ?");
            assertThat(b.at("/Parameters/0/S").asText()).isEqualTo("c#1");
            assertThat(b.at("/Parameters/1/N").asText()).isEqualTo("2");
            int before = store.seen.size();
            assertThatThrownBy(() -> p.query(DbQuery.of("DELETE FROM \"orders\" WHERE pk = 'x'").build())).hasMessageContaining("PartiQL SELECT");
            assertThatThrownBy(() -> p.query(DbQuery.of("PutItem {\"Item\":{}}").target("orders").build())).hasMessageContaining("read operations");
            assertThatThrownBy(() -> p.execute(DbQuery.of("PutItem {\"Item\":{}}").target("orders").build())).hasMessageContaining("allowWrites=true");
            assertThatThrownBy(() -> p.query(DbQuery.of("{\"Item\":{}}").target("orders").build())).hasMessageContaining("KeyConditionExpression");
            assertThatThrownBy(() -> p.query(DbQuery.of("GetItem {\"TableName\":\"other\",\"Key\":{}}").target("orders").build()))
                    .hasMessageContaining("query target is orders");
            assertThat(store.seen).hasSize(before);
        }
    }

    @Test
    void writesCountItemsAndUnprocessedItemsFail() throws Exception {
        try (FakeHttpStore store = new FakeHttpStore(s -> {
                String o = op(s);
                if (o.equals("BatchWriteItem") && s.body.contains("\"b2\"")) {
                    return new FakeHttpStore.Reply(200, "{\"UnprocessedItems\":{\"orders\":[{\"PutRequest\":{}}]}}");
                }
                return new FakeHttpStore.Reply(200, "{}");
             });
             DynamoDbProvider p = open(store, "allowWrites=true")) {
            assertThat(p.execute(DbQuery.of("PutItem {\"Item\":{\"pk\":{\"S\":\":id\"},\"qty\":{\"N\":\":q\"}}}").target("orders")
                    .named(Map.of("id", "c#9", "q", 4)).build())).isEqualTo(1);
            assertThat(body(store.last()).at("/Item/qty/N").asText()).isEqualTo("4");
            assertThat(p.execute(DbQuery.of("BatchWriteItem {\"RequestItems\":{\"orders\":[{\"PutRequest\":{\"Item\":{\"pk\":{\"S\":\"b1\"}}}},"
                    + "{\"PutRequest\":{\"Item\":{\"pk\":{\"S\":\"b3\"}}}}]}}").build())).isEqualTo(2);
            assertThatThrownBy(() -> p.execute(DbQuery.of("BatchWriteItem {\"RequestItems\":{\"orders\":[{\"PutRequest\":{\"Item\":{\"pk\":{\"S\":\"b2\"}}}}]}}").build()))
                    .hasMessageContaining("1 of 1 items were not processed");
            assertThat(p.execute(DbQuery.of("INSERT INTO \"orders\" VALUE {'pk': ?}").bind("c#10").build())).isEqualTo(-1);
            assertThat(op(store.last())).isEqualTo("ExecuteStatement");
            assertThatThrownBy(() -> p.execute(DbQuery.of("SELECT * FROM \"orders\"").build())).hasMessageContaining("INSERT, UPDATE or DELETE");
            assertThatThrownBy(() -> p.execute(DbQuery.of("Scan {}").target("orders").build())).hasMessageContaining("write operations");
        }
    }

    @Test
    void storeErrorsCarryTypeAndMessage() {
        try (FakeHttpStore store = new FakeHttpStore(s -> new FakeHttpStore.Reply(400,
                "{\"__type\":\"com.amazonaws.dynamodb.v20120810#ResourceNotFoundException\",\"message\":\"Cannot do operations on a non-existent table\"}"));
             DynamoDbProvider p = open(store)) {
            assertThatThrownBy(() -> p.query(DbQuery.of("Scan {}").target("nope").build()))
                    .isInstanceOf(DbException.class).hasMessageContaining("ResourceNotFoundException: Cannot do operations");
        }
    }

    @Test
    void credentialsFromEnvironmentAndRegionFromTheHost() {
        DynamoDbProvider p = new DynamoDbProvider((req) -> new HttpDbProvider.Response(200, Map.of(), "{}".getBytes()), CLOCK,
                Map.of("AWS_ACCESS_KEY_ID", "AKIAENV", "AWS_SECRET_ACCESS_KEY", "env-Secret-77", "AWS_SESSION_TOKEN", "env-Token-88"));
        p.open(DbConfig.builder("ddb").url("https://dynamodb.ap-south-1.amazonaws.com").build());
        assertThat(p.describe()).contains("region=ap-south-1").doesNotContain("env-Secret-77");
        assertThat(DbMask.mask("x env-Secret-77 env-Token-88")).isEqualTo("x **** ****");
        p.close();
        assertThatThrownBy(() -> new DynamoDbProvider(null, CLOCK, Map.of()).open(DbConfig.builder("d").url("http://localhost:8000").option("region", "x").build()))
                .hasMessageContaining("no credentials");
        assertThatThrownBy(() -> new DynamoDbProvider(null, CLOCK, Map.of()).open(DbConfig.builder("d").url("http://localhost:8000").user("a").password("bbbb").build()))
                .hasMessageContaining("region");
    }

    @Test
    void numbersAndAttributes() {
        assertThat(DynamoDbProvider.number("12345678901234567890123")).isEqualTo(new java.math.BigInteger("12345678901234567890123"));
        assertThat(DynamoDbProvider.number("-5")).isEqualTo(-5L);
        assertThat(DynamoDbProvider.attribute(null).toString()).isEqualTo("{\"NULL\":true}");
        assertThat(DynamoDbProvider.attribute(new BigDecimal("1E+2")).toString()).isEqualTo("{\"N\":\"100\"}");
        assertThat(DynamoDbProvider.attribute(true).toString()).isEqualTo("{\"BOOL\":true}");
    }

    @Test
    void ownLimitReadsOnePageAndBoolBindsAsBoolean() throws Exception {
        try (FakeHttpStore store = new FakeHttpStore(s -> new FakeHttpStore.Reply(200,
                "{\"Items\":[{\"a\":{\"S\":\"1\"}}],\"LastEvaluatedKey\":{\"a\":{\"S\":\"1\"}}}"));
             DynamoDbProvider p = open(store, "allowWrites=true")) {
            assertThat(p.query(DbQuery.of("Query {\"KeyConditionExpression\":\"pk = :pk\",\"Limit\":1}").target("orders")
                    .named(Map.of("pk", "x")).build()).size()).isEqualTo(1);
            assertThat(store.seen).hasSize(1);
            p.execute(DbQuery.of("PutItem {\"Item\":{\"paid\":{\"BOOL\":\":paid\"},\"n\":{\"NULL\":\":t\"}}}").target("orders")
                    .named(Map.of("paid", "true", "t", true)).build());
            JsonNode item = body(store.last()).path("Item");
            assertThat(item.at("/paid/BOOL").isBoolean()).isTrue();
            assertThat(item.at("/paid/BOOL").asBoolean()).isTrue();
            assertThat(item.at("/n/NULL").isBoolean()).isTrue();
        }
    }
}
