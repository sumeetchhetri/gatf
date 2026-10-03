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

import java.util.List;

/**
 * Δ199: the slice of a Redis client that {@link RedisDbProvider} needs. {@link JedisRedisClient} implements it over
 * Jedis 5 (standalone, sentinel, cluster) found on the project class path; tests implement it with a fake.
 */
public interface RedisClient extends AutoCloseable {

    /**
     * Sends one command and returns the raw reply: {@code byte[]} or {@code String} for bulk/status replies,
     * {@code Long}, {@code Double}, {@code List} (nested), or null for a nil reply. An error reply throws.
     */
    Object call(String command, List<String> args);

    @Override
    void close();
}
