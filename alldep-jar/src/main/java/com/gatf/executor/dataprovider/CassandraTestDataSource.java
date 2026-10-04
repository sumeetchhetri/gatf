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
package com.gatf.executor.dataprovider;

import java.util.Set;

import com.gatf.db.CassandraDbProvider;

/**
 * Δ199: a Cassandra / ScyllaDB data source over {@link CassandraDbProvider}. Args ({@code key=value}):
 * {@code contactPoints=host[:port][,host[:port]]} (required), {@code datacenter}, {@code keyspace}, {@code user},
 * {@code password}, {@code consistency} (reads, default LOCAL_ONE), {@code writeConsistency} (default LOCAL_QUORUM),
 * {@code pageSize}, {@code queryTimeoutSec}, {@code tls}, the trust/key store keys and {@code driverPath}. The driver
 * (java-driver-core 4.x) comes from the project class path, as a JDBC driver does, or from {@code driverPath}.
 */
public class CassandraTestDataSource extends ProviderTestDataSource {

	@Override
	protected String kind() {
		return "cassandra";
	}

	@Override
	protected String addressKey() {
		return "contactPoints";
	}

	@Override
	protected Set<String> optionKeys() {
		return Set.of("datacenter", "keyspace", "consistency", "writeConsistency", "pageSize");
	}
}
