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

import org.junit.jupiter.api.Test;

/** Δ200 R1: the StoreTestDataSource argument list and the five new built-in kinds. */
public class StoreArgsTest {

    @Test
    void parsesKindUrlCredentialsAndOptions() {
        DbConfig c = StoreArgs.config("ch", new String[] {" ClickHouse ", " http://localhost:8123 ", "", "", "database=shop",
                "setting.max_threads=2", "", "driverClass=x.Y"}, 3, 100, null);
        assertThat(StoreArgs.kind(new String[] {" ClickHouse ", "u"})).isEqualTo("clickhouse");
        assertThat(c.url()).isEqualTo("http://localhost:8123");
        assertThat(c.user()).isNull();
        assertThat(c.password()).isNull();
        assertThat(c.options()).containsEntry("database", "shop").containsEntry("setting.max_threads", "2");
        assertThat(c.driverClass()).isEqualTo("x.Y");
        assertThat(c.poolSize()).isEqualTo(3);
    }

    @Test
    void badArgumentsFail() {
        assertThatThrownBy(() -> StoreArgs.kind(new String[] {"neo4j"})).hasMessageContaining("kind and url");
        assertThatThrownBy(() -> StoreArgs.config("x", new String[] {"neo4j", " "}, 1, 0, null)).hasMessageContaining("url cannot be empty");
        assertThatThrownBy(() -> StoreArgs.config("x", new String[] {"neo4j", "http://h", "", "", "noequals"}, 1, 0, null))
                .hasMessageContaining("argument 5 must be key=value");
        assertThatThrownBy(() -> StoreArgs.config("x", new String[] {"neo4j", "http://h", "", "", "a=1", "a=2"}, 1, 0, null))
                .hasMessageContaining("set twice");
        assertThatThrownBy(() -> StoreArgs.config("x", new String[] {"neo4j", "http://h", "", "", "queryTimeoutSec=soon"}, 1, 0, null))
                .hasMessageContaining("must be a number");
    }

    @Test
    void newKindsAreBuiltIn() {
        assertThat(DbProviders.create("elasticsearch")).isInstanceOf(ElasticDbProvider.class);
        assertThat(DbProviders.create("OpenSearch").kind()).isEqualTo("opensearch");
        assertThat(DbProviders.create("clickhouse")).isInstanceOf(ClickHouseDbProvider.class);
        assertThat(DbProviders.create("dynamodb")).isInstanceOf(DynamoDbProvider.class);
        assertThat(DbProviders.create("neo4j")).isInstanceOf(Neo4jDbProvider.class);
        assertThat(DbProviders.kinds(null)).contains("clickhouse", "dynamodb", "elasticsearch", "jdbc", "mongo", "neo4j", "opensearch");
        for (String k : DbProviders.kinds(null)) assertThat(DbProviders.create(k).kind()).isEqualTo(k);
    }
}
