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

/**
 * Δ213: a Valkey data source. Valkey speaks the Redis protocol, so this is {@link RedisTestDataSource} under the
 * provider kind {@code valkey} ({@code com.gatf.db.RedisDbProvider}, Jedis 5 as the client): the same args
 * ({@code nodes=...}, {@code mode}, {@code db}, {@code user}, {@code password}, {@code allowWrites}, TLS keys, ...)
 * and the same READ/WRITE command allowlists. {@code valkey://} and {@code valkeys://} prefixes work in {@code nodes}.
 */
public class ValkeyTestDataSource extends RedisTestDataSource {

	@Override
	protected String kind() {
		return "valkey";
	}
}
