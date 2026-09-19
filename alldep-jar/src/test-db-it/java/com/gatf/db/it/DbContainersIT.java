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
package com.gatf.db.it;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Test;
import org.testcontainers.containers.MongoDBContainer;
import org.testcontainers.containers.MySQLContainer;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import com.gatf.db.DbConfig;
import com.gatf.db.DbException;
import com.gatf.db.DbQuery;
import com.gatf.db.JdbcDbProvider;
import com.gatf.db.MongoDbProvider;

/**
 * Δ184 (decision E1): the DbProvider SPI against real Postgres, MySQL and MongoDB. Opt-in, CI only:
 * {@code mvn -B -Pdb-it -pl alldep-jar -am verify}. Skipped when Docker isn't available.
 */
@Testcontainers(disabledWithoutDocker = true)
class DbContainersIT {

    @Container
    static final PostgreSQLContainer<?> PG = new PostgreSQLContainer<>("postgres:16-alpine");

    @Container
    static final MySQLContainer<?> MY = new MySQLContainer<>("mysql:8.4");

    @Container
    static final MongoDBContainer MONGO = new MongoDBContainer("mongo:7");

    private static JdbcDbProvider jdbc(String name, String url, String driver, String user, String pw) {
        JdbcDbProvider p = new JdbcDbProvider();
        p.open(DbConfig.builder(name).url(url).driverClass(driver).user(user).password(pw).poolSize(2).build());
        return p;
    }

    private static void exerciseSql(JdbcDbProvider p, String jsonType) {
        p.execute(DbQuery.of("create table orders(id int primary key, customer varchar(40), meta " + jsonType + ")").build());
        p.execute(DbQuery.of("insert into orders values (?, ?, null), (?, ?, null)").bind(1, "acme", 2, "zeta").build());
        // a bound injection string is data
        assertThat(p.query(DbQuery.of("select id from orders where customer = :c").named(Map.of("c", "' OR 1=1 --")).build()).size()).isZero();
        assertThat(p.query(DbQuery.of("with x as (select id from orders where customer = :c) select id from x").named(Map.of("c", "acme")).asText(true).build())
                .toVarsByPosition(List.of("id"))).containsExactly(Map.of("id", "1"));
        assertThat(p.query(DbQuery.of("select id from orders").readOnly(true).build()).size()).isEqualTo(2);
        assertThatThrownBy(() -> p.execute(DbQuery.of("delete from orders").readOnly(true).build())).isInstanceOf(DbException.class);
        assertThatThrownBy(() -> p.query(DbQuery.of("select nope from orders").build())).isInstanceOf(DbException.class);
        assertThat(p.execute(DbQuery.of("delete from orders where id = :id").named(Map.of("id", 99)).build())).isZero();
        p.close();
    }

    @Test
    void postgres() {
        exerciseSql(jdbc("pg", PG.getJdbcUrl(), "org.postgresql.Driver", PG.getUsername(), PG.getPassword()), "jsonb");
    }

    @Test
    void mysql() {
        exerciseSql(jdbc("my", MY.getJdbcUrl(), "com.mysql.cj.jdbc.Driver", MY.getUsername(), MY.getPassword()), "json");
    }

    @Test
    void mongo() {
        String[] hp = MONGO.getHost().split(",");
        MongoDbProvider p = new MongoDbProvider();
        p.open(DbConfig.builder("m").url(MongoDbProvider.connectionString(hp[0], String.valueOf(MONGO.getFirstMappedPort()), null, null, 2))
                .option("database", "shop").build());
        p.execute(DbQuery.of("db.orders.insert({\"id\": 1, \"customer\": \"acme\", \"addr\": {\"city\": \"Pune\"}})").build());
        assertThat(p.query(DbQuery.of("{\"customer\": \":c\"}").target("orders").named(Map.of("c", "acme")).build())
                .toVarsByName(List.of("addr.city"), List.of("city"))).containsExactly(Map.of("city", "Pune"));
        assertThat(p.query(DbQuery.of("{\"customer\": \":c\"}").target("orders").named(Map.of("c", "{\"$ne\": null}")).build()).size()).isZero();
        assertThat(p.execute(DbQuery.of("db.orders.remove({\"id\": 1})").build())).isEqualTo(1);
        p.close();
    }
}
