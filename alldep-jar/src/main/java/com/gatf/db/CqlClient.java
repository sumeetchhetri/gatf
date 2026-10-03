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

import java.util.Iterator;
import java.util.List;

/**
 * Δ199: the slice of a CQL session that {@link CassandraDbProvider} needs. {@link DataStaxCqlClient} implements it
 * over the DataStax / Apache Cassandra java-driver 4 (or the ScyllaDB fork) found on the project class path; tests
 * implement it with a fake.
 */
public interface CqlClient extends AutoCloseable {

    /** One statement: CQL with {@code ?} slots and their (already typed) values. */
    final class Request {
        public final String cql;
        public final List<Object> values;
        public final String consistency;
        public final int pageSize;
        public final int timeoutSec;

        public Request(String cql, List<Object> values, String consistency, int pageSize, int timeoutSec) {
            this.cql = cql;
            this.values = values;
            this.consistency = consistency;
            this.pageSize = pageSize;
            this.timeoutSec = timeoutSec;
        }
    }

    /** A result: column names and rows (each a list in column order). Further pages are fetched while iterating. */
    interface Rows {
        List<String> columns();

        Iterator<List<Object>> iterator();

        /** False only for a conditional ({@code IF ...}) write that was not applied. */
        boolean wasApplied();
    }

    /** The CQL types of the statement's {@code ?} slots, in order ({@code int}, {@code list<text>}); prepares it. */
    List<String> bindTypes(String cql);

    /** Runs the statement with its values bound (prepared when there are values). */
    Rows execute(Request request);

    @Override
    void close();
}
