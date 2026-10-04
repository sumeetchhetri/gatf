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
package com.gatf.db.check;

import java.io.Serializable;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import com.fasterxml.jackson.annotation.JsonAutoDetect;
import com.fasterxml.jackson.annotation.JsonAutoDetect.Visibility;
import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonInclude.Include;
import com.fasterxml.jackson.dataformat.xml.annotation.JacksonXmlRootElement;

/**
 * One entry of a test case's {@code dbAssertions}: a read-only query on a configured data source (SQL, or a Mongo
 * filter/pipeline with {@code collection}) and what its rows must look like. On an API case it runs after the response
 * is validated; on a {@code caseType="db"} case it is the whole case. The query is never templated: values reach it
 * only as {@code :name} binds.
 */
@JacksonXmlRootElement(localName = "DbAssertion")
@JsonAutoDetect(getterVisibility = Visibility.NONE, fieldVisibility = Visibility.ANY, isGetterVisibility = Visibility.NONE)
@JsonInclude(value = Include.NON_NULL)
public class DbAssertion implements Serializable {

    private static final long serialVersionUID = 1L;

    /** Optional label shown in the report. */
    private String name;

    /** The `dataSourceName` of a configured data source (SQL or Mongo); its database provider runs the query read-only. */
    private String dataSource;

    /** A single SQL query (`SELECT`, `WITH ... SELECT`, `VALUES`), or for Mongo a filter document (`find`) or a pipeline array (`aggregate`). Use `:name` markers for values (`where id = :orderId`; in Mongo JSON, the string `":orderId"`); the text itself is never templated. */
    private String query;

    /** Mongo only: the collection to query. */
    private String collection;

    /** Values for the query's `:name` markers: `$.path` reads the response JSON (keeps its type), anything else is templated (`${orderId}`). An optional `::int`, `::long`, `::decimal`, `::double`, `::bool` or `::string` suffix converts the value. A marker with no entry is looked up in the case's workflow variables. */
    private Map<String, String> binds;

    /** Row-count expectation: `== 1`, `>= 1`, `== 0`, `!= 0`, `> 2`, `<= 5`, or a bare number (`==`). */
    private String rows;

    /** Column checks, each `<column> <op> <value>` and applied to every returned row: `status == PAID`, `email ~ .*@example\.com`, `shipped_at == null`, `total >= 10`. Ops: `==`, `!=`, `~` and `!~` (regular expression, whole value), `>`, `>=`, `<`, `<=`; a quoted value compares as text (`zip == '01234'`). A column is a SQL column label (case-insensitive), a dotted document path (`address.city`) or a JSONPath (`$.items[0].sku`). Values accept `${var}`. */
    private List<String> columns;

    /** Eventual consistency: re-run the query until the expectations hold, for at most this long (`500ms`, `5s`, `2m`). Unset: one attempt. */
    private String within;

    /** Interval between attempts inside `within` (unset or 0: `250ms`; at least `10ms`). */
    private String poll;

    /** Rows shown in the report (default 5). */
    private Integer showRows;

    public DbAssertion() {
    }

    public DbAssertion(DbAssertion o) {
        this.name = o.name;
        this.dataSource = o.dataSource;
        this.query = o.query;
        this.collection = o.collection;
        this.binds = o.binds == null ? null : new LinkedHashMap<>(o.binds);
        this.rows = o.rows;
        this.columns = o.columns == null ? null : new ArrayList<>(o.columns);
        this.within = o.within;
        this.poll = o.poll;
        this.showRows = o.showRows;
    }

    public static List<DbAssertion> copy(List<DbAssertion> l) {
        if (l == null) return null;
        List<DbAssertion> out = new ArrayList<>(l.size());
        for (DbAssertion a : l) out.add(a == null ? null : new DbAssertion(a));
        return out;
    }

    public String getName() { return name; }
    public void setName(String name) { this.name = name; }
    public String getDataSource() { return dataSource; }
    public void setDataSource(String dataSource) { this.dataSource = dataSource; }
    public String getQuery() { return query; }
    public void setQuery(String query) { this.query = query; }
    public String getCollection() { return collection; }
    public void setCollection(String collection) { this.collection = collection; }
    public Map<String, String> getBinds() { return binds; }
    public void setBinds(Map<String, String> binds) { this.binds = binds; }
    public String getRows() { return rows; }
    public void setRows(String rows) { this.rows = rows; }
    public List<String> getColumns() { return columns; }
    public void setColumns(List<String> columns) { this.columns = columns; }
    public String getWithin() { return within; }
    public void setWithin(String within) { this.within = within; }
    public String getPoll() { return poll; }
    public void setPoll(String poll) { this.poll = poll; }
    public Integer getShowRows() { return showRows; }
    public void setShowRows(Integer showRows) { this.showRows = showRows; }

    /** Parses everything that can be checked without a run (expectations, durations); throws {@code DbException}. */
    public DbExpect validate() {
        if (dataSource == null || dataSource.trim().isEmpty()) throw new com.gatf.db.DbException("dbAssertions: dataSource is required");
        if (query == null || query.trim().isEmpty()) throw new com.gatf.db.DbException("dbAssertions: query is required");
        DbDuration.parse("within", within);
        DbDuration.parse("poll", poll);
        return DbExpect.parse(rows, columns);
    }

    @Override
    public String toString() {
        return "DbAssertion[" + dataSource + (collection != null ? "/" + collection : "") + " rows=" + rows + " columns=" + columns + "]";
    }
}
