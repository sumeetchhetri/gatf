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

import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.function.Function;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.bson.BsonArray;
import org.bson.BsonDocument;
import org.bson.BsonValue;
import org.bson.Document;
import org.bson.codecs.DecoderContext;
import org.bson.codecs.DocumentCodec;
import org.bson.conversions.Bson;

import com.mongodb.client.FindIterable;
import com.mongodb.client.MongoClient;
import com.mongodb.client.MongoClients;
import com.mongodb.client.MongoCollection;
import com.mongodb.client.MongoCursor;
import com.mongodb.client.MongoDatabase;
import com.mongodb.client.result.DeleteResult;
import com.mongodb.client.result.InsertOneResult;
import com.mongodb.client.result.UpdateResult;

/**
 * Δ184: the MongoDB provider. One {@code MongoClient} per data source (the driver pools connections itself, sized by
 * {@code poolSize} through {@code maxPoolSize}); the old data source created a client per pool slot.
 *
 * <p>Queries: {@link DbQuery#text()} is a filter document ({@code {"status": "A"}}) run with {@code find}, or a
 * pipeline array ({@code [{"$match": ...}]}) run with {@code aggregate}; {@link DbQuery#target()} is the collection.
 * Named binds: a string value that is exactly {@code ":name"} becomes the bound value, after the JSON is parsed, so
 * a bound value can never change the query's shape. Read-only queries refuse {@code $out} / {@code $merge} stages.
 *
 * <p>Writes keep the legacy hook syntax: {@code db.<coll>.insert({...})}, {@code db.<coll>.remove({...})},
 * {@code db.<coll>.save({...})}.
 */
public class MongoDbProvider implements DbProvider {

    private static final Pattern DB_REMOVE = Pattern.compile("db\\.([^\\.]*)\\.remove\\((.*)\\)", Pattern.DOTALL);
    private static final Pattern DB_SAVE = Pattern.compile("db\\.([^\\.]*)\\.save\\((.*)\\)", Pattern.DOTALL);
    private static final Pattern DB_INSERT = Pattern.compile("db\\.([^\\.]*)\\.insert\\((.*)\\)", Pattern.DOTALL);
    private static final Pattern BIND = Pattern.compile(":([A-Za-z_][A-Za-z0-9_]*)");

    private final Function<String, MongoClient> clientFactory;
    private DbConfig config;
    private MongoClient client;
    private String database;

    public MongoDbProvider() {
        this(MongoClients::create);
    }

    /** For tests: a factory from connection string to client (a {@code java.lang.reflect.Proxy} works). */
    public MongoDbProvider(Function<String, MongoClient> clientFactory) {
        this.clientFactory = clientFactory;
    }

    @Override
    public String kind() {
        return "mongo";
    }

    /**
     * The legacy argument list ({@code host[,host]}, {@code port[,port]}, {@code database}[, user[, password]]) as a
     * connection string. Fixes the old missing {@code :} between host and port, and URL-encodes the credentials.
     */
    public static String connectionString(String hosts, String ports, String user, String password, int poolSize) {
        String[] h = hosts.split(",");
        String[] p = ports.split(",");
        if (h.length != p.length) {
            throw new DbException(h.length > p.length ? "Port missing for host " + h[p.length].trim()
                    : "Host missing for port " + p[h.length].trim());
        }
        StringBuilder b = new StringBuilder("mongodb://");
        if (user != null && !user.trim().isEmpty() && password != null && !password.trim().isEmpty()) {
            b.append(enc(user.trim())).append(':').append(enc(password.trim())).append('@');
        }
        for (int i = 0; i < h.length; i++) {
            String port = p[i].trim();
            try {
                Integer.parseInt(port);
            } catch (NumberFormatException e) {
                throw new DbException("Port value invalid - " + port);
            }
            if (i > 0) b.append(',');
            b.append(h[i].trim()).append(':').append(port);
        }
        b.append("/?maxPoolSize=").append(Math.max(1, poolSize));
        return b.toString();
    }

    private static String enc(String s) {
        return URLEncoder.encode(s, StandardCharsets.UTF_8).replace("+", "%20");
    }

    @Override
    public void open(DbConfig cfg) {
        this.config = cfg;
        this.database = cfg.option("database", null);
        if (database == null) throw new DbException("Mongo data source " + cfg.name() + ": database is required");
        try {
            client = clientFactory.apply(cfg.url());
            client.getDatabase(database);
        } catch (RuntimeException e) {
            throw new DbException("Connection to MongoDB " + cfg.name() + " (" + cfg.maskedUrl() + ") failed", e);
        }
    }

    private MongoCollection<Document> collection(DbQuery q) {
        if (client == null) throw new DbException("Data source is not open");
        String coll = q.target() == null ? null : q.target().trim();
        if (coll == null || coll.isEmpty()) throw new DbException("mongodb-collection cannot be empty");
        MongoDatabase db = client.getDatabase(database);
        return db.getCollection(coll);
    }

    @Override
    public DbResult query(DbQuery q) {
        if (q.positional() != null && !q.positional().isEmpty()) {
            throw new DbException("Mongo queries take named binds (\":name\" values), not positional ones");
        }
        String text = q.text().trim();
        long t0 = System.nanoTime();
        MongoCollection<Document> coll = collection(q);
        List<Map<String, Object>> rows = new ArrayList<>();
        Set<String> cols = new LinkedHashSet<>();
        try {
            MongoCursor<Document> cursor;
            if (text.startsWith("[")) {
                List<Bson> pipeline = new ArrayList<>();
                for (BsonValue stage : parseArray(text)) {
                    BsonDocument st = stage.asDocument();
                    if (q.readOnly() && (st.containsKey("$out") || st.containsKey("$merge"))) {
                        throw new DbException("Read-only data source access: $out / $merge stages are refused");
                    }
                    pipeline.add(toDocument(bindAll(st, q)));
                }
                cursor = coll.aggregate(pipeline).iterator();
            } else {
                Document filter = toDocument(bindAll(parseDocument(text), q));
                FindIterable<Document> it = coll.find(filter);
                if (q.maxRows() > 0) it = it.limit(q.maxRows());
                cursor = it.iterator();
            }
            try {
                while (cursor.hasNext()) {
                    Document d = cursor.next();
                    Map<String, Object> row = new LinkedHashMap<>(d);
                    cols.addAll(row.keySet());
                    rows.add(row);
                    if (q.maxRows() > 0 && rows.size() >= q.maxRows()) break;
                }
            } finally {
                cursor.close();
            }
        } catch (DbException e) {
            throw e;
        } catch (RuntimeException e) {
            throw new DbException("Query failed on " + config.name() + " [" + DbMask.mask(text) + "]", e);
        }
        return new DbResult(new ArrayList<>(cols), rows, (System.nanoTime() - t0) / 1_000_000);
    }

    @Override
    public long execute(DbQuery q) {
        if (q.readOnly()) throw new DbException("Read-only data source access: refused write " + q);
        String text = q.text().trim();
        Pattern[] all = {DB_REMOVE, DB_SAVE, DB_INSERT};
        Matcher m = null;
        Pattern which = null;
        for (Pattern p : all) {
            Matcher mm = p.matcher(text);
            if (mm.matches()) { m = mm; which = p; break; }
        }
        if (m == null) throw new DbException("Only remove/insert/save queries allowed: " + q);
        String collName = m.group(1);
        if (collName == null || collName.trim().isEmpty()) throw new DbException("collectionName not found in query");
        String param = m.group(2);
        try {
            MongoCollection<Document> coll = collection(DbQuery.of(text).target(collName).build());
            Document doc = param == null || param.trim().isEmpty() ? new Document() : toDocument(bindAll(parseDocument(param), q));
            if (which == DB_REMOVE) {
                DeleteResult r = coll.deleteMany(doc);
                return r == null || !r.wasAcknowledged() ? -1 : r.getDeletedCount();
            } else if (which == DB_SAVE) {
                // legacy semantics kept: updateOne(empty filter, the given update document)
                UpdateResult r = coll.updateOne(new Document(), doc);
                return r == null || !r.wasAcknowledged() ? -1 : r.getModifiedCount();
            } else {
                InsertOneResult r = coll.insertOne(doc);
                return r == null || r.getInsertedId() == null ? -1 : 1;
            }
        } catch (DbException e) {
            throw e;
        } catch (RuntimeException e) {
            throw new DbException("Error occurred while executing query " + DbMask.mask(text) + " on " + config.name(), e);
        }
    }

    static BsonDocument parseDocument(String json) {
        try {
            return BsonDocument.parse(json);
        } catch (RuntimeException e) {
            throw new DbException("queryString passed is invalid JSON: " + DbMask.mask(json), e);
        }
    }

    private static BsonArray parseArray(String json) {
        try {
            return BsonDocument.parse("{\"p\":" + json + "}").getArray("p");
        } catch (RuntimeException e) {
            throw new DbException("aggregation pipeline passed is invalid JSON: " + DbMask.mask(json), e);
        }
    }

    /** Replaces every string value that is exactly {@code ":name"} with the bound value (recursively). */
    static BsonDocument bindAll(BsonDocument doc, DbQuery q) {
        BsonDocument out = new BsonDocument();
        for (Map.Entry<String, BsonValue> e : doc.entrySet()) out.put(e.getKey(), bindValue(e.getValue(), q));
        return out;
    }

    private static BsonValue bindValue(BsonValue v, DbQuery q) {
        if (v.isDocument()) return bindAll(v.asDocument(), q);
        if (v.isArray()) {
            BsonArray a = new BsonArray();
            for (BsonValue x : v.asArray()) a.add(bindValue(x, q));
            return a;
        }
        if (v.isString()) {
            Matcher m = BIND.matcher(v.asString().getValue());
            if (m.matches()) {
                Optional<Object> val = q.named().apply(m.group(1));
                if (val != null && val.isPresent()) {
                    Object o = val.get() == DbValues.NULL ? null : val.get();
                    return new Document("v", o).toBsonDocument().get("v");
                }
                if (q.strict()) throw new DbException("No value bound for :" + m.group(1));
            }
        }
        return v;
    }

    private static Document toDocument(BsonDocument b) {
        return new DocumentCodec().decode(b.asBsonReader(), DecoderContext.builder().build());
    }

    @Override
    public String describe() {
        return config == null ? "mongo (not open)" : "mongo " + config;
    }

    @Override
    public void close() {
        MongoClient c = client;
        client = null;
        if (c != null) {
            try {
                c.close();
            } catch (RuntimeException ignore) {
                // already closed
            }
        }
    }
}
