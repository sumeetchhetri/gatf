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

import java.io.StringWriter;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Function;

import org.apache.commons.lang3.exception.ExceptionUtils;
import org.apache.logging.log4j.Level;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.core.LoggerContext;
import org.apache.logging.log4j.core.appender.WriterAppender;
import org.apache.logging.log4j.core.config.Configuration;
import org.apache.logging.log4j.core.config.LoggerConfig;
import org.apache.logging.log4j.core.layout.PatternLayout;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import com.gatf.db.DbException;
import com.gatf.db.JdbcDbProvider;

/**
 * Δ184: the legacy SQL data source, unchanged config, now on the DbProvider SPI. Covers the accept lines:
 * a broken query fails, a bound {@code ' OR 1=1 --} is bound, and no password reaches a log or a report.
 */
class SQLDatabaseTestDataSourceTest {

    static final String PASSWORD = "Leak-Canary-7731";
    private static final AtomicInteger SEQ = new AtomicInteger();

    /** Captures every log line (log4j's console appender is direct, so System.setOut would miss it). */
    static final class LogCapture implements AutoCloseable {
        final StringWriter out = new StringWriter();
        private final LoggerContext ctx = (LoggerContext) LogManager.getContext(false);
        private final WriterAppender app;
        private final Level oldLevel;

        LogCapture() {
            Configuration cfg = ctx.getConfiguration();
            app = WriterAppender.createAppender(PatternLayout.newBuilder().withPattern("%c %m%n").build(), null, out, "d184-leak", false, true);
            app.start();
            cfg.addAppender(app);
            LoggerConfig root = cfg.getRootLogger();
            oldLevel = root.getLevel();
            root.setLevel(Level.ALL);
            root.addAppender(app, Level.ALL, null);
            ctx.updateLoggers();
        }

        @Override
        public void close() {
            LoggerConfig root = ctx.getConfiguration().getRootLogger();
            root.removeAppender("d184-leak");
            root.setLevel(oldLevel);
            ctx.updateLoggers();
            app.stop();
        }
    }

    static SQLDatabaseTestDataSource h2(String password, int pool) {
        SQLDatabaseTestDataSource ds = new SQLDatabaseTestDataSource() {
            @Override
            public ClassLoader getProjectClassLoader() {
                return SQLDatabaseTestDataSourceTest.class.getClassLoader();
            }
        };
        ds.setDataSourceName("h2db");
        ds.setPoolSize(pool);
        ds.setArgs(new String[] {"jdbc:h2:mem:legacy" + SEQ.incrementAndGet() + ";DB_CLOSE_DELAY=-1", "org.h2.Driver", "sa", password});
        return ds;
    }

    private SQLDatabaseTestDataSource ds;

    @BeforeEach
    void setUp() {
        ds = h2("", 1);
        ds.init();
        assertThat(ds.execute("create table orders(id int, status varchar(20), ref uuid, meta json)")).isTrue();
        assertThat(ds.execute("insert into orders values (1, 'NEW', random_uuid(), '{\"a\":1}' format json), (2, 'PAID', null, null)")).isTrue();
    }

    @AfterEach
    void tearDown() {
        ds.destroy();
    }

    @Test
    void existingProviderSyntaxStillWorks() {
        List<Map<String, String>> rows = ds.provide("select id, status from orders order by id", "oid,st", null);
        assertThat(rows).containsExactly(Map.of("oid", "1", "st", "NEW"), Map.of("oid", "2", "st", "PAID"));
        assertThat(ds.provide("select id, status from orders where id = 2", "_,st", null)).containsExactly(Map.of("st", "PAID"));
        assertThatThrownBy(() -> ds.provide("select id from orders", "a,b", null)).isInstanceOf(AssertionError.class).hasMessageContaining("does not match");
        assertThat(ds.getDbProvider()).isInstanceOf(JdbcDbProvider.class);
    }

    @Test
    void queriesAndTypesTheOldGuardRejected() {
        assertThat(ds.provide("  WITH x AS (SELECT id FROM orders) SELECT id FROM x ORDER BY id", "i", null)).hasSize(2);
        assertThat(ds.provide("-- leading comment\nselect ref, meta from orders where id = 1", "r,m", null).get(0).get("r")).hasSize(36);
        assertThatThrownBy(() -> ds.provide("delete from orders", "a", null)).isInstanceOf(AssertionError.class).hasMessageContaining("Only queries");
    }

    @Test
    void brokenQueryFailsInsteadOfYieldingZeroRows() {
        assertThatThrownBy(() -> ds.provide("select nope from orders", "a", null))
                .isInstanceOf(DbException.class).hasMessageContaining("NOPE");
        assertThatThrownBy(() -> ds.execute("update nowhere set a = 1")).isInstanceOf(DbException.class).hasMessageContaining("NOWHERE");
    }

    @Test
    void injectionStringIsBoundFromWorkflowVariables() {
        Function<String, Optional<Object>> vars = n -> n.equals("st") ? Optional.of("' OR 1=1 --") : Optional.empty();
        assertThat(ds.provide("select id from orders where status = :st", "i", null, vars)).isEmpty();
        Function<String, Optional<Object>> paid = n -> n.equals("st") ? Optional.of("PAID") : Optional.empty();
        assertThat(ds.provide("select id from orders where status = :st", "i", null, paid)).containsExactly(Map.of("i", "2"));
        // splicing is still possible (and still unsafe): the doc says so; the value here is spliced by the caller
        assertThat(ds.provide("select id from orders where status = '' OR 1=1 --'", "i", null)).hasSize(2);
        assertThat(ds.execute("update orders set status = :st where id = 1", paid)).isTrue();
        assertThat(ds.provide("select status from orders where id = 1", "s", null)).containsExactly(Map.of("s", "PAID"));
    }

    @Test
    void executeReportsSuccessForDdlZeroRowDmlAndQueries() {
        assertThat(ds.execute("create table t2(a int)")).isTrue();
        assertThat(ds.execute("delete from t2")).isTrue();
        assertThat(ds.execute("select * from orders")).isTrue();
    }

    @Test
    void noPasswordInLogsOrReports() {
        SQLDatabaseTestDataSource secret = h2(PASSWORD, 2);
        // H2 sets the password on first connect, so the same password authenticates later connections
        String report;
        try (LogCapture cap = new LogCapture()) {
            secret.init();
            secret.provide("select 1 as one", "o", null);
            secret.execute("create table x(a int)");
            AssertionError broken = null;
            try {
                secret.provide("select broken syntax from", "a", null);
            } catch (AssertionError e) {
                broken = e;
            }
            assertThat(broken).isNotNull();
            report = ExceptionUtils.getStackTrace(broken);
            // a URL carrying the password, and a failed connect, must be masked too
            SQLDatabaseTestDataSource badUrl = h2(PASSWORD, 1);
            badUrl.setArgs(new String[] {"jdbc:nosuch://sa:" + PASSWORD + "@h/db?password=" + PASSWORD, "org.h2.Driver", "sa", PASSWORD});
            try {
                badUrl.init();
            } catch (AssertionError e) {
                report += ExceptionUtils.getStackTrace(e);
            }
            secret.destroy();
            String logs = cap.out.toString();
            assertThat(logs).contains("DatabaseTestDataSource configuration").contains("dbPassword is ****");
            assertThat(logs).doesNotContain(PASSWORD);
        }
        assertThat(report).contains("No suitable driver").doesNotContain(PASSWORD);
    }

    @Test
    void initFailureThrowsAndUseBeforeInitSaysSo() {
        SQLDatabaseTestDataSource bad = h2("x", 1);
        bad.setArgs(new String[] {"jdbc:h2:mem:y", "no.such.Driver", "sa", ""});
        assertThatThrownBy(bad::init).isInstanceOf(AssertionError.class).hasMessageContaining("no.such.Driver");
        assertThatThrownBy(() -> bad.provide("select 1", "a", null)).isInstanceOf(AssertionError.class).hasMessageContaining("not initialised");
    }
}
