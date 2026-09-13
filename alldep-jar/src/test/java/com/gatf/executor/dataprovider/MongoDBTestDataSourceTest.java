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

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.List;
import java.util.Map;
import java.util.Optional;

import org.bson.Document;
import org.junit.jupiter.api.Test;

import com.gatf.db.MongoDbProvider;
import com.gatf.db.MongoDbProviderTest.FakeMongo;

/** Δ184 R2: the legacy Mongo data source, unchanged config, on the SPI, with a Proxy client. */
class MongoDBTestDataSourceTest {

    private static MongoDBTestDataSource ds(FakeMongo fake, String... args) {
        MongoDBTestDataSource ds = new MongoDBTestDataSource();
        ds.setDataSourceName("mdb");
        ds.setPoolSize(3);
        ds.setArgs(args);
        ds.setClientFactory(fake::client);
        ds.init();
        return ds;
    }

    @Test
    void existingArgsBuildOneClientWithHostColonPort() {
        FakeMongo fake = new FakeMongo();
        MongoDBTestDataSource ds = ds(fake, "localhost", "27017", "shop", "admin", "Mongo-Secret-55");
        assertThat(fake.urls).containsExactly("mongodb://admin:Mongo-Secret-55@localhost:27017/?maxPoolSize=3");
        assertThat(fake.clients.get()).isEqualTo(1);
        assertThat(ds.getDbProvider()).isInstanceOf(MongoDbProvider.class);
        ds.destroy();
        assertThat(fake.closes.get()).isEqualTo(1);
    }

    @Test
    void providerMappingKeepsAbsentFieldsUnsetAndNestedValuesAsJson() {
        FakeMongo fake = new FakeMongo();
        fake.docs.add(new Document("name", "a").append("addr", new Document("city", "Pune")).append("tags", List.of("x", "y")));
        fake.docs.add(new Document("name", "b"));
        MongoDBTestDataSource ds = ds(fake, "h", "1", "shop");
        List<Map<String, String>> rows = ds.provide("{}", "people", "name,addr.city,tags,addr", "n,c,t,ad", null);
        assertThat(rows.get(0)).containsEntry("n", "a").containsEntry("c", "Pune").containsEntry("t", "[\"x\",\"y\"]")
                .containsEntry("ad", "{\"city\": \"Pune\"}");
        assertThat(rows.get(1)).containsOnlyKeys("n");
    }

    @Test
    void bindsComeFromVariablesAndHooksReportSuccess() {
        FakeMongo fake = new FakeMongo();
        fake.docs.add(new Document("name", "a"));
        MongoDBTestDataSource ds = ds(fake, "h", "1", "shop");
        assertThat(ds.provide("{\"name\": \":who\"}", "people", "name", "n", null, n -> Optional.of("a"))).hasSize(1);
        assertThat(ds.execute("db.people.remove({\"name\": \"zzz\"})")).isTrue();
        assertThat(ds.execute("db.people.insert({\"name\": \":who\"})", n -> Optional.of("c"))).isTrue();
        assertThat(fake.docs).contains(new Document("name", "c"));
    }

    @Test
    void emptyCollectionAndBadQueryNowFail() {
        MongoDBTestDataSource ds = ds(new FakeMongo(), "h", "1", "shop");
        assertThatThrownBy(() -> ds.provide("{}", " ", "a", "a", null)).isInstanceOf(AssertionError.class).hasMessageContaining("collection");
        assertThatThrownBy(() -> ds.provide("{bad", "c", "a", "a", null)).isInstanceOf(AssertionError.class).hasMessageContaining("invalid JSON");
        assertThatThrownBy(() -> ds.execute("db.c.update({})")).isInstanceOf(AssertionError.class);
    }
}
