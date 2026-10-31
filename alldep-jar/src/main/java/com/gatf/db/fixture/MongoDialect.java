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
package com.gatf.db.fixture;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.gatf.db.DbException;
import com.gatf.db.DbProvider;
import com.gatf.db.DbQuery;
import com.gatf.db.DbResult;

/**
 * Δ201: fixtures over MongoDB, through {@code MongoDbProvider}'s query (find) and write ({@code db.<coll>.insert/remove})
 * forms. Every field value is a {@code ":vN"} named bind, so a fixture value can never change a document's shape.
 * Documents are identified by {@code _id}; an update is a delete plus an insert of the whole document. Δ219:
 * collection names are tracked case-sensitively.
 */
final class MongoDialect implements StoreDialect {

    private static final Pattern COLL = Pattern.compile("[A-Za-z_][A-Za-z0-9_\\-]*");
    private static final ObjectMapper JSON = new ObjectMapper();
    static final String ID = "_id";

    /**
     * Δ219: MongoDB collection names are case-sensitive ({@code Users} and {@code users} are two collections), so
     * they are tracked as written. Δ201 folded them like SQL names.
     */
    @Override
    public boolean namesIgnoreCase() {
        return false;
    }

    static String coll(String name) {
        if (name == null || !COLL.matcher(name).matches()) {
            throw new DbException("Fixture collection name '" + name + "' is not a plain name");
        }
        return name;
    }

    @Override
    public TableSnapshot snapshot(DbProvider p, String table, List<String> key) {
        DbResult r = p.query(DbQuery.of("{}").target(coll(table)).readOnly(true).maxRows(MAX_SNAPSHOT_ROWS + 1).build());
        if (r.size() > MAX_SNAPSHOT_ROWS) {
            throw new DbException("Collection " + table + " has more than " + MAX_SNAPSHOT_ROWS + " documents; snapshot test collections only");
        }
        List<String> k = key == null || key.isEmpty() ? List.of(ID) : key;
        return new TableSnapshot(table, r.columns(), k, r.rows()).checkUniqueKey();
    }

    @Override
    public void insert(DbProvider p, String table, Map<String, Object> row) {
        ObjectNode doc = JSON.createObjectNode();
        Map<String, Object> binds = new LinkedHashMap<>();
        int i = 0;
        for (Map.Entry<String, Object> e : row.entrySet()) {
            String b = "v" + (i++);
            doc.put(e.getKey(), ":" + b);
            binds.put(b, e.getValue());
        }
        p.execute(DbQuery.of("db." + coll(table) + ".insert(" + doc + ")").named(binds).build());
    }

    @Override
    public void delete(DbProvider p, String table, List<String> key, Map<String, Object> row) {
        ObjectNode filter = JSON.createObjectNode();
        Map<String, Object> binds = new LinkedHashMap<>();
        List<String> k = key.isEmpty() ? List.of(ID) : key;
        int i = 0;
        for (String c : k) {
            String b = "k" + (i++);
            filter.put(c, ":" + b);
            binds.put(b, row.get(c));
        }
        p.execute(DbQuery.of("db." + coll(table) + ".remove(" + filter + ")").named(binds).build());
    }

    @Override
    public void update(DbProvider p, String table, List<String> key, List<String> columns, Map<String, Object> row) {
        delete(p, table, key, row);
        Map<String, Object> doc = new LinkedHashMap<>(row);
        insert(p, table, doc);
    }

    @Override
    public void deleteAll(DbProvider p, String table) {
        p.execute(DbQuery.of("db." + coll(table) + ".remove({})").build());
    }

    @Override
    public void statement(DbProvider p, String sql) {
        throw new DbException("SQL fixture files need a jdbc data source; use a .json or .csv fixture for MongoDB");
    }
}
