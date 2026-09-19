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

import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;

import org.bson.BsonObjectId;
import org.bson.Document;
import org.bson.conversions.Bson;
import org.junit.jupiter.api.Test;

import com.mongodb.client.AggregateIterable;
import com.mongodb.client.FindIterable;
import com.mongodb.client.MongoClient;
import com.mongodb.client.MongoCollection;
import com.mongodb.client.MongoCursor;
import com.mongodb.client.MongoDatabase;
import com.mongodb.client.result.DeleteResult;
import com.mongodb.client.result.InsertOneResult;
import com.mongodb.client.result.UpdateResult;

/** Δ184 R2: the Mongo provider against an in-memory fake built from {@code java.lang.reflect.Proxy}. */
public class MongoDbProviderTest {

    /** An in-memory Mongo: top-level equality filters, find/aggregate($match only)/insert/delete/update. */
    public static final class FakeMongo {
        public final List<Document> docs = new ArrayList<>();
        public final List<Bson> filters = new ArrayList<>();
        public final List<String> urls = new ArrayList<>();
        public final AtomicInteger clients = new AtomicInteger();
        public final AtomicInteger closes = new AtomicInteger();
        public String lastCollection;

        public MongoClient client(String url) {
            urls.add(url);
            clients.incrementAndGet();
            return proxy(MongoClient.class, (m, a) -> {
                switch (m) {
                    case "getDatabase": return database();
                    case "close": closes.incrementAndGet(); return null;
                    default: throw new UnsupportedOperationException(m);
                }
            });
        }

        private MongoDatabase database() {
            return proxy(MongoDatabase.class, (m, a) -> {
                if (m.equals("getCollection")) {
                    lastCollection = (String) a[0];
                    return collection();
                }
                throw new UnsupportedOperationException(m);
            });
        }

        @SuppressWarnings("unchecked")
        private MongoCollection<Document> collection() {
            return proxy(MongoCollection.class, (m, a) -> {
                switch (m) {
                    case "find": {
                        Document f = toDoc((Bson) a[0]);
                        filters.add(f);
                        return findIterable(match(f));
                    }
                    case "aggregate": {
                        List<Document> out = new ArrayList<>(docs);
                        for (Object stage : (List<?>) a[0]) {
                            Document st = toDoc((Bson) stage);
                            filters.add(st);
                            if (st.containsKey("$match")) out = match((Document) st.get("$match"), out);
                        }
                        List<Document> res = out;
                        return proxy(AggregateIterable.class, (mm, aa) -> {
                            if (mm.equals("iterator")) return cursor(res.iterator());
                            throw new UnsupportedOperationException(mm);
                        });
                    }
                    case "insertOne": docs.add((Document) a[0]); return InsertOneResult.acknowledged(new BsonObjectId());
                    case "deleteMany": {
                        List<Document> hit = match(toDoc((Bson) a[0]));
                        docs.removeAll(hit);
                        return DeleteResult.acknowledged(hit.size());
                    }
                    case "updateOne": return UpdateResult.acknowledged(1, 1L, null);
                    default: throw new UnsupportedOperationException(m);
                }
            });
        }

        private FindIterable<Document> findIterable(List<Document> res) {
            List<Document> hold = new ArrayList<>(res);
            return proxy(FindIterable.class, (m, a) -> {
                if (m.equals("limit")) {
                    int n = (Integer) a[0];
                    while (hold.size() > n) hold.remove(hold.size() - 1);
                    return findIterable(hold);
                }
                if (m.equals("iterator")) return cursor(hold.iterator());
                throw new UnsupportedOperationException(m);
            });
        }

        private MongoCursor<Document> cursor(Iterator<Document> it) {
            return proxy(MongoCursor.class, (m, a) -> {
                switch (m) {
                    case "hasNext": return it.hasNext();
                    case "next": return it.next();
                    case "close": return null;
                    default: throw new UnsupportedOperationException(m);
                }
            });
        }

        private List<Document> match(Document f) {
            return match(f, docs);
        }

        private static List<Document> match(Document f, List<Document> from) {
            List<Document> out = new ArrayList<>();
            for (Document d : from) {
                boolean ok = true;
                for (Map.Entry<String, Object> e : f.entrySet()) {
                    if (!java.util.Objects.equals(d.get(e.getKey()), e.getValue())) { ok = false; break; }
                }
                if (ok) out.add(d);
            }
            return out;
        }

        private static Document toDoc(Bson b) {
            return b instanceof Document ? (Document) b : Document.parse(b.toBsonDocument().toJson());
        }
    }

    interface Handler {
        Object call(String method, Object[] args) throws Throwable;
    }

    @SuppressWarnings("unchecked")
    static <T> T proxy(Class<?> type, Handler h) {
        return (T) Proxy.newProxyInstance(MongoDbProviderTest.class.getClassLoader(), new Class<?>[] {type}, (p, m, a) -> {
            if (m.getDeclaringClass() == Object.class) {
                switch (m.getName()) {
                    case "hashCode": return System.identityHashCode(p);
                    case "equals": return p == a[0];
                    default: return type.getSimpleName() + "Proxy";
                }
            }
            return h.call(m.getName(), a == null ? new Object[0] : a);
        });
    }

    private static MongoDbProvider open(FakeMongo fake, int pool) {
        MongoDbProvider p = new MongoDbProvider(fake::client);
        p.open(DbConfig.builder("m").url(MongoDbProvider.connectionString("h1,h2", "27017,27018", "app user", "p@ss:w/rd", pool))
                .password("p@ss:w/rd").poolSize(pool).option("database", "shop").build());
        return p;
    }

    @Test
    void connectionStringIsWellFormedAndOneClientServesThePool() {
        FakeMongo fake = new FakeMongo();
        MongoDbProvider p = open(fake, 4);
        assertThat(fake.urls).containsExactly("mongodb://app%20user:p%40ss%3Aw%2Frd@h1:27017,h2:27018/?maxPoolSize=4");
        for (int i = 0; i < 5; i++) p.query(DbQuery.of("{}").target("orders").build());
        assertThat(fake.clients.get()).isEqualTo(1);
        p.close();
        p.close();
        assertThat(fake.closes.get()).isEqualTo(1);
        assertThatThrownBy(() -> MongoDbProvider.connectionString("a,b", "1", null, null, 1)).isInstanceOf(DbException.class).hasMessageContaining("Port missing for host b");
        assertThatThrownBy(() -> MongoDbProvider.connectionString("a", "x", null, null, 1)).isInstanceOf(DbException.class).hasMessageContaining("Port value invalid");
    }

    @Test
    void namedBindsReplaceWholeValuesAfterParsing() {
        FakeMongo fake = new FakeMongo();
        fake.docs.add(new Document("name", "alice").append("age", 30));
        fake.docs.add(new Document("name", "{\"$ne\": null}").append("age", 1));
        MongoDbProvider p = open(fake, 1);

        DbResult r = p.query(DbQuery.of("{\"name\": \":who\", \"age\": \":age\"}").target("users").named(Map.of("who", "alice", "age", 30)).build());
        assertThat(r.size()).isEqualTo(1);
        assertThat(fake.filters.get(0)).isEqualTo(new Document("name", "alice").append("age", 30));

        // an operator smuggled in through a bound value stays a plain string
        DbResult evil = p.query(DbQuery.of("{\"name\": \":who\"}").target("users").named(Map.of("who", "{\"$ne\": null}")).build());
        assertThat(evil.size()).isEqualTo(1);
        assertThat(evil.rows().get(0).get("age")).isEqualTo(1);

        // ":x" inside a longer string is text, and unknown names are strict by default
        p.query(DbQuery.of("{\"note\": \"time 10:30 :who\"}").target("users").named(Map.of("who", "x")).build());
        assertThat(fake.filters.get(2)).isEqualTo(new Document("note", "time 10:30 :who"));
        assertThatThrownBy(() -> p.query(DbQuery.of("{\"a\": \":nope\"}").target("users").build())).isInstanceOf(DbException.class);
        assertThat(p.query(DbQuery.of("{\"a\": \":nope\"}").target("users").strict(false).build()).size()).isZero();
    }

    @Test
    void aggregateAndReadOnlyRules() {
        FakeMongo fake = new FakeMongo();
        fake.docs.add(new Document("s", "A"));
        fake.docs.add(new Document("s", "B"));
        MongoDbProvider p = open(fake, 1);
        assertThat(p.query(DbQuery.of("[{\"$match\": {\"s\": \":s\"}}]").target("c").named(Map.of("s", "B")).readOnly(true).build()).size()).isEqualTo(1);
        assertThatThrownBy(() -> p.query(DbQuery.of("[{\"$out\": \"x\"}]").target("c").readOnly(true).build()))
                .isInstanceOf(DbException.class).hasMessageContaining("$out");
        assertThatThrownBy(() -> p.execute(DbQuery.of("db.c.insert({})").readOnly(true).build())).isInstanceOf(DbException.class);
        assertThat(p.query(DbQuery.of("{}").target("c").maxRows(1).build()).size()).isEqualTo(1);
    }

    @Test
    void writesKeepTheLegacySyntaxAndReportCounts() {
        FakeMongo fake = new FakeMongo();
        MongoDbProvider p = open(fake, 1);
        assertThat(p.execute(DbQuery.of("db.orders.insert({\"id\": \":id\"})").named(Map.of("id", 7)).build())).isEqualTo(1);
        assertThat(fake.lastCollection).isEqualTo("orders");
        assertThat(fake.docs.get(0)).isEqualTo(new Document("id", 7));
        assertThat(p.execute(DbQuery.of("db.orders.remove({\"id\": 8})").build())).isZero();
        assertThat(p.execute(DbQuery.of("db.orders.remove({\"id\": 7})").build())).isEqualTo(1);
        assertThatThrownBy(() -> p.execute(DbQuery.of("db.orders.drop()").build())).isInstanceOf(DbException.class).hasMessageContaining("Only remove/insert/save");
    }

    @Test
    void invalidJsonAndMissingCollectionFail() {
        MongoDbProvider p = open(new FakeMongo(), 1);
        assertThatThrownBy(() -> p.query(DbQuery.of("{name: ").target("c").build())).isInstanceOf(DbException.class).hasMessageContaining("invalid JSON");
        assertThatThrownBy(() -> p.query(DbQuery.of("{}").target(" ").build())).isInstanceOf(DbException.class).hasMessageContaining("collection");
        assertThatThrownBy(() -> p.query(DbQuery.of("{}").target("c").bind(1).build())).isInstanceOf(DbException.class).hasMessageContaining("named");
    }
}
