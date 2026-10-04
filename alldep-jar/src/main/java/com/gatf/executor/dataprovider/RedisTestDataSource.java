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

import com.gatf.db.RedisDbProvider;

/**
 * Δ199: a Redis data source over {@link RedisDbProvider}. Args ({@code key=value}):
 * {@code nodes=host[:port][,host[:port]]} (required; {@code rediss://} turns TLS on), {@code mode}
 * (standalone, sentinel, cluster), {@code master} (sentinel), {@code db}, {@code user} (ACL), {@code password},
 * {@code sentinelUser}, {@code sentinelPassword}, {@code sentinelTls}, {@code timeoutMs}, {@code allowWrites} (fixtures and hooks may
 * write only when true), {@code tls}, the trust/key store keys and {@code driverPath}. Jedis 5 comes from the
 * project class path or from {@code driverPath}.
 */
public class RedisTestDataSource extends ProviderTestDataSource {

	@Override
	protected String kind() {
		return "redis";
	}

	@Override
	protected String addressKey() {
		return "nodes";
	}

	@Override
	protected Set<String> optionKeys() {
		return Set.of("mode", "master", "db", "sentinelUser", "sentinelPassword", "sentinelTls", "timeoutMs", "allowWrites");
	}
}
