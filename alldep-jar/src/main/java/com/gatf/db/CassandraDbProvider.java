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

import java.util.ArrayList;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.function.Function;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Δ199: the Cassandra / ScyllaDB provider (kind {@code cassandra}). One CQL session per data source, opened once and
 * shared (session start-up is slow; the session is thread-safe and pools itself).
 *
 * <p>Configuration ({@link DbConfig}): {@code url} is the contact points ({@code host[:port][,host[:port]]}, port 9042
 * by default, an optional {@code cassandra://} prefix); {@code user} / {@code password}; options {@code datacenter}
 * (the local DC, required by driver 4), {@code keyspace}, {@code consistency} (reads, default {@code LOCAL_ONE}),
 * {@code writeConsistency} (default {@code LOCAL_QUORUM}), {@code pageSize} (default 500) and the TLS options of
 * {@link StoreTls}.
 *
 * <p>Statements: CQL with {@code ?} and {@code :name} markers, rewritten by {@link SqlBinder} (literals, quoted names
 * and comments are skipped) and sent as a prepared statement with bound values, never spliced. Text values are
 * coerced to the column types the statement declares ({@link CqlValues#coerce}). A leading hint comment sets the
 * per-query options: {@code /*+ consistency=QUORUM pageSize=100 timeout=5 *}{@code /}.
 *
 * <p>{@link #query} runs one {@code SELECT} only (assertions and providers are reads); further pages are fetched while
 * iterating, up to {@link DbQuery#maxRows()}. {@link #execute} runs a write or DDL (refused when read-only) and
 * returns -1, or 0 for a conditional write that was not applied.
 */
public class CassandraDbProvider implements DbProvider {

    static final String DEFAULT_READ_CONSISTENCY = "LOCAL_ONE";
    static final String DEFAULT_WRITE_CONSISTENCY = "LOCAL_QUORUM";
    static final int DEFAULT_PAGE_SIZE = 500;

    private static final Pattern HINT = Pattern.compile("^\\s*/\\*\\+(.*?)\\*/", Pattern.DOTALL);

    private final Function<DbConfig, CqlClient> clientFactory;
    private DbConfig config;
    private volatile CqlClient client;
    private String readConsistency;
    private String writeConsistency;
    private int pageSize;

    public CassandraDbProvider() {
        this(DataStaxCqlClient::open);
    }

    /** For tests: a factory from config to client (a fake session). */
    public CassandraDbProvider(Function<DbConfig, CqlClient> clientFactory) {
        this.clientFactory = clientFactory;
    }

    @Override
    public String kind() {
        return "cassandra";
    }

    @Override
    public void open(DbConfig cfg) {
        this.config = cfg;
        this.readConsistency = CqlValues.consistency(cfg.option("consistency", DEFAULT_READ_CONSISTENCY), "data source " + cfg.name());
        this.writeConsistency = CqlValues.consistency(cfg.option("writeConsistency", DEFAULT_WRITE_CONSISTENCY), "data source " + cfg.name());
        this.pageSize = positiveInt(cfg.option("pageSize", String.valueOf(DEFAULT_PAGE_SIZE)), "pageSize");
        contactPoints(cfg.url());   // validates before the slow connect
        try {
            client = clientFactory.apply(cfg);
        } catch (DbException e) {
            throw e;
        } catch (RuntimeException | LinkageError e) {
            // a LinkageError: the driver is there but one of its dependencies isn't
            throw new DbException("Connection to Cassandra " + cfg.name() + " (" + cfg.maskedUrl() + ") failed", e);
        }
    }

    /** {@code host[:port]} pairs from the contact-point list; IPv6 hosts go in brackets ({@code [::1]:9042}). */
    public static List<String[]> contactPoints(String url) {
        String s = url == null ? "" : url.trim();
        if (s.regionMatches(true, 0, "cassandra://", 0, 12)) s = s.substring(12);
        if (s.contains("@")) throw new DbException("Cassandra data source: put the user and password in user=/password=, not in the contact points");
        int slash = s.indexOf('/');
        if (slash >= 0) {
            if (!s.substring(slash + 1).trim().isEmpty()) throw new DbException("Cassandra data source: put the keyspace in keyspace=, not in the contact points");
            s = s.substring(0, slash);
        }
        List<String[]> out = new ArrayList<>();
        for (String part : s.split(",")) {
            String p = part.trim();
            if (p.isEmpty()) continue;
            String host;
            String port = "9042";
            if (p.startsWith("[")) {
                int end = p.indexOf(']');
                if (end < 0) throw new DbException("Bad contact point " + p);
                host = p.substring(1, end);
                if (p.length() > end + 1) {
                    if (p.charAt(end + 1) != ':') throw new DbException("Bad contact point " + p);
                    port = p.substring(end + 2);
                }
            } else {
                int c = p.lastIndexOf(':');
                if (c >= 0 && p.indexOf(':') == c) {
                    host = p.substring(0, c);
                    port = p.substring(c + 1);
                } else {
                    host = p;
                }
            }
            positiveInt(port, "contact point port");
            if (host.isEmpty()) throw new DbException("Bad contact point " + p);
            out.add(new String[] {host, port});
        }
        if (out.isEmpty()) throw new DbException("Cassandra data source: no contact points in the url");
        return out;
    }

    private CqlClient client() {
        CqlClient c = client;
        if (c == null) throw new DbException("Data source is not open");
        return c;
    }

    /** The statement after its hint comment, and the hint's options. */
    static final class Parsed {
        final String cql;
        final Map<String, String> hints;

        Parsed(String cql, Map<String, String> hints) {
            this.cql = cql;
            this.hints = hints;
        }
    }

    static Parsed parse(String text) {
        Map<String, String> hints = new LinkedHashMap<>();
        Matcher m = HINT.matcher(text);
        String cql = text;
        if (m.find()) {
            for (String kv : m.group(1).trim().split("[\\s,]+")) {
                if (kv.isEmpty()) continue;
                int eq = kv.indexOf('=');
                if (eq <= 0) throw new DbException("Bad CQL hint '" + kv + "'; use /*+ consistency=QUORUM pageSize=100 timeout=5 */");
                String k = kv.substring(0, eq).trim();
                if (!k.equals("consistency") && !k.equals("pageSize") && !k.equals("timeout")) {
                    throw new DbException("Unknown CQL hint '" + k + "'; known: consistency, pageSize, timeout");
                }
                hints.put(k, kv.substring(eq + 1).trim());
            }
            cql = text.substring(m.end());
        }
        cql = cql.trim();
        while (cql.endsWith(";")) cql = cql.substring(0, cql.length() - 1).trim();
        if (cql.isEmpty()) throw new DbException("query cannot be empty");
        return new Parsed(cql, hints);
    }

    @Override
    public DbResult query(DbQuery q) {
        Parsed p = parse(q.text());
        if (!SqlKind.isReadOnlySafe(p.cql) || !firstWord(p.cql).equals("select")) {
            throw new DbException("Cassandra queries run a single SELECT only (writes go through hooks/fixtures): " + q);
        }
        String consistency = p.hints.containsKey("consistency") ? CqlValues.consistency(p.hints.get("consistency"), "the query hint") : readConsistency;
        int ps = p.hints.containsKey("pageSize") ? positiveInt(p.hints.get("pageSize"), "pageSize hint") : pageSize;
        if (q.maxRows() > 0 && q.maxRows() < ps) ps = q.maxRows();
        CqlClient.Request req = request(p, q, consistency, ps);
        long t0 = System.nanoTime();
        List<Map<String, Object>> rows = new ArrayList<>();
        List<String> cols;
        try {
            CqlClient.Rows rs = client().execute(req);
            cols = rs.columns();
            Iterator<List<Object>> it = rs.iterator();
            while (it.hasNext()) {
                List<Object> r = it.next();
                Map<String, Object> row = new LinkedHashMap<>();
                for (int i = 0; i < cols.size(); i++) {
                    Object v = CqlValues.normalize(r.get(i));
                    row.put(cols.get(i), q.asText() ? DbValues.asString(v) : v);
                }
                rows.add(row);
                if (q.maxRows() > 0 && rows.size() >= q.maxRows()) break;
            }
        } catch (DbException e) {
            throw e;
        } catch (RuntimeException e) {
            throw new DbException("Query failed on " + config.name() + " [" + DbMask.mask(p.cql) + "]", e);
        }
        return new DbResult(cols, rows, (System.nanoTime() - t0) / 1_000_000);
    }

    @Override
    public long execute(DbQuery q) {
        if (q.readOnly()) throw new DbException("Read-only data source access: refused write " + q);
        Parsed p = parse(q.text());
        if (SqlKind.isMultiStatement(p.cql)) throw new DbException("One CQL statement at a time: " + q);
        String consistency = p.hints.containsKey("consistency") ? CqlValues.consistency(p.hints.get("consistency"), "the query hint") : writeConsistency;
        CqlClient.Request req = request(p, q, consistency, pageSize);
        try {
            CqlClient.Rows rs = client().execute(req);
            return rs.wasApplied() ? -1 : 0;
        } catch (DbException e) {
            throw e;
        } catch (RuntimeException e) {
            throw new DbException("Error occurred while executing query " + DbMask.mask(p.cql) + " on " + config.name(), e);
        }
    }

    private CqlClient.Request request(Parsed p, DbQuery q, String consistency, int ps) {
        SqlBinder.Bound b = SqlBinder.bind(p.cql, q.positional(), q.named(), q.strict());
        List<Object> values = new ArrayList<>(b.values);
        if (!values.isEmpty()) {
            List<String> types;
            try {
                types = client().bindTypes(b.sql);
            } catch (DbException e) {
                throw e;
            } catch (RuntimeException e) {
                throw new DbException("Preparing the statement failed on " + config.name() + " [" + DbMask.mask(b.sql) + "]", e);
            }
            if (types.size() != values.size()) {
                throw new DbException("Statement has " + types.size() + " bind markers but " + values.size() + " values were bound");
            }
            for (int i = 0; i < values.size(); i++) values.set(i, CqlValues.coerce(values.get(i), types.get(i), "#" + (i + 1)));
        }
        int timeout = p.hints.containsKey("timeout") ? positiveInt(p.hints.get("timeout"), "timeout hint")
                : q.timeoutSec() >= 0 ? q.timeoutSec() : config.queryTimeoutSec();
        return new CqlClient.Request(b.sql, values, consistency, ps, timeout);
    }

    private static String firstWord(String cql) {
        int i = 0;
        int n = cql.length();
        while (i < n) {
            int j = SqlLexer.skipNonCode(cql, i);
            if (j != i) { i = j; continue; }
            if (Character.isWhitespace(cql.charAt(i)) || cql.charAt(i) == '(') { i++; continue; }
            break;
        }
        int k = i;
        while (k < n && SqlLexer.isIdentPart(cql.charAt(k))) k++;
        return cql.substring(i, k).toLowerCase(Locale.ROOT);
    }

    static int positiveInt(String v, String what) {
        try {
            int n = Integer.parseInt(v.trim());
            if (n < 0) throw new NumberFormatException();
            return n;
        } catch (RuntimeException e) {
            throw new DbException("Bad " + what + " '" + v + "': a whole number >= 0 is expected");
        }
    }

    /** Δ213: the data source's {@code keyspace} option, or null (fixtures then need {@code keyspace.table}). */
    public String keyspace() {
        return config == null ? null : config.option("keyspace", null);
    }

    @Override
    public String describe() {
        return config == null ? "cassandra (not open)" : "cassandra " + config;
    }

    @Override
    public void close() {
        CqlClient c = client;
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
