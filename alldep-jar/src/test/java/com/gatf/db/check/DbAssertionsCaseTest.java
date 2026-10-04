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

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.nio.file.StandardCopyOption;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.gatf.executor.core.AcceptanceTestContext;
import com.gatf.executor.core.GatfExecutorConfig;
import com.gatf.executor.core.TestCase;
import com.gatf.executor.core.WorkflowContextHandler;
import com.gatf.executor.dataprovider.GatfTestDataConfig;
import com.gatf.executor.dataprovider.GatfTestDataSource;
import com.gatf.executor.dataprovider.SQLDatabaseTestDataSource;
import com.gatf.executor.executor.TestCaseExecutorUtil;
import com.gatf.executor.report.TestCaseReport;
import com.gatf.selenium.Command;
import com.sun.net.httpserver.HttpServer;

/**
 * Δ185 R2: API cases with {@code dbAssertions} and {@code caseType="db"} cases through the real executor, against H2
 * (a configured SQL data source) and an in-process HTTP service that writes orders to it.
 */
class DbAssertionsCaseTest {

    static final String URL = "jdbc:h2:mem:dbcase185;DB_CLOSE_DELAY=-1";
    static final String PASSWORD = "Db185-Case-Leak-pw";
    static final String SECRET_URL = "jdbc:h2:mem:dbcase185s;DB_CLOSE_DELAY=-1";
    static final String SECRET_PW = "Db185-From-Secret-Ref-x9";

    @TempDir
    static Path tmp;
    static HttpServer http;
    static AcceptanceTestContext context;
    static TestCaseExecutorUtil util;
    static Connection keep;
    static final java.util.concurrent.atomic.AtomicInteger NEXT_ID = new java.util.concurrent.atomic.AtomicInteger(1000);

    @BeforeAll
    static void start() throws Exception {
        keep = DriverManager.getConnection(URL, "sa", PASSWORD);
        try (Statement st = keep.createStatement()) {
            st.execute("create table orders(id int auto_increment primary key, email varchar(80), status varchar(20), total decimal(10,2))");
            st.execute("create table creds(id int, secret varchar(60))");
            st.execute("insert into creds values (1, '" + PASSWORD + "')");
        }
        http = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        http.createContext("/orders", ex -> {
            String path = ex.getRequestURI().getPath();
            JsonNode in = new ObjectMapper().readTree(read(ex.getRequestBody()));
            String status = path.endsWith("/wrong") ? "BROKEN" : "NEW";
            long delay = path.endsWith("/async") ? 400 : 0;
            int id;
            try {
                id = insert(in.get("email").asText(), status, in.get("total").decimalValue(), delay);
            } catch (Exception e) {
                throw new java.io.IOException(e);
            }
            byte[] out = ("{\"id\": " + id + ", \"status\": \"" + (delay > 0 ? "PENDING" : status) + "\"}").getBytes(StandardCharsets.UTF_8);
            ex.getResponseHeaders().add("Content-Type", "application/json");
            ex.sendResponseHeaders(201, out.length);
            try (OutputStream os = ex.getResponseBody()) {
                os.write(out);
            }
        });
        http.start();

        Files.createDirectories(tmp.resolve("tests"));
        Files.copy(Paths.get("src/test/resources/codegen-corpus/gatf-config.xml"), tmp.resolve("gatf-config.xml"), StandardCopyOption.REPLACE_EXISTING);
        GatfExecutorConfig config = Command.getConfig(tmp.resolve("gatf-config.xml").toString(), tmp.toString());
        config.setTestCasesBasePath(tmp.toString());
        config.setOutFilesBasePath(tmp.toString());
        context = new AcceptanceTestContext();
        context.setGatfExecutorConfig(config);
        context.validateAndInit(true, false);
        GatfTestDataConfig data = new GatfTestDataConfig();
        GatfTestDataSource ds = new GatfTestDataSource();
        ds.setDataSourceName("shopdb");
        ds.setDataSourceClass(SQLDatabaseTestDataSource.class.getName());
        ds.setArgs(new String[] {URL, "org.h2.Driver", "sa", PASSWORD});
        List<GatfTestDataSource> list = new ArrayList<>();
        list.add(ds);
        // the password as a Δ174 secret ref (file:), resolved when the data source opens
        Files.write(tmp.resolve("pw.txt"), SECRET_PW.getBytes(StandardCharsets.UTF_8));
        try (Connection c = DriverManager.getConnection(SECRET_URL, "sa", SECRET_PW); Statement st = c.createStatement()) {
            st.execute("create table tokens(id int, token varchar(60))");
            st.execute("insert into tokens values (1, '" + SECRET_PW + "')");
        }
        GatfTestDataSource sec = new GatfTestDataSource();
        sec.setDataSourceName("securedb");
        sec.setDataSourceClass(SQLDatabaseTestDataSource.class.getName());
        sec.setArgs(new String[] {SECRET_URL, "org.h2.Driver", "sa", "${secret:file:pw.txt}"});
        list.add(sec);
        data.setDataSourceList(list);
        Map<String, String> globals = new HashMap<>();
        globals.put("buyer", "g@x.io");
        data.setGlobalVariables(globals);
        context.handleTestDataSourcesAndHooks(data);
        context.getWorkflowContextHandler().initializeSuiteContext(1);
        util = new TestCaseExecutorUtil(context);
    }

    @AfterAll
    static void stop() throws Exception {
        if (http != null) http.stop(0);
        if (context != null) context.shutdown();
        if (keep != null) keep.close();
    }

    static String read(InputStream in) throws java.io.IOException {
        return new String(in.readAllBytes(), StandardCharsets.UTF_8);
    }

    /** Assigns the id now; the row itself is written now or, for the async path, later by another thread. */
    static int insert(String email, String status, java.math.BigDecimal total, long delayMs) throws Exception {
        int id = NEXT_ID.incrementAndGet();
        Runnable write = () -> {
            try (Connection c = DriverManager.getConnection(URL, "sa", PASSWORD);
                 PreparedStatement ps = c.prepareStatement("insert into orders(id, email, status, total) values (?, ?, ?, ?)")) {
                ps.setInt(1, id);
                ps.setString(2, email);
                ps.setString(3, status);
                ps.setBigDecimal(4, total);
                ps.executeUpdate();
            } catch (Exception e) {
                throw new RuntimeException(e);
            }
        };
        if (delayMs <= 0) {
            write.run();
        } else {
            new Thread(() -> {
                try {
                    Thread.sleep(delayMs);
                } catch (InterruptedException e) {
                    return;
                }
                write.run();
            }).start();
        }
        return id;
    }

    static DbAssertion check(String rows, String... columns) {
        DbAssertion a = new DbAssertion();
        a.setName("order row");
        a.setDataSource("shopdb");
        a.setQuery("select email, status, total from orders where id = :id");
        Map<String, String> b = new LinkedHashMap<>();
        b.put("id", "$.id");
        a.setBinds(b);
        a.setRows(rows);
        a.setColumns(List.of(columns));
        return a;
    }

    static TestCase apiCase(String name, String path, DbAssertion... checks) {
        TestCase tc = new TestCase();
        tc.setName(name);
        tc.setSourcefileName("orders.xml");
        tc.setSimulationNumber(0);
        tc.setBaseUrl("http://127.0.0.1:" + http.getAddress().getPort());
        tc.setUrl(path);
        tc.setMethod("POST");
        Map<String, String> h = new HashMap<>();
        h.put("Content-Type", "application/json");
        tc.setHeaders(h);
        tc.setContent("{\"email\": \"${buyer}\", \"total\": 12.5}");
        tc.setExpectedResCode(201);
        tc.setExpectedNodes(new ArrayList<>());
        tc.setDbAssertions(new ArrayList<>(List.of(checks)));
        return tc;
    }

    static TestCaseReport run(TestCase tc) throws Exception {
        tc.validate(context.getHttpHeaders(), null);
        context.getWorkflowContextHandler().handleContextVariables(tc, new HashMap<String, String>(), context);
        TestCaseReport r = new TestCaseReport();
        return util.executeTestCase(tc, r).get(30, TimeUnit.SECONDS);
    }

    @Test
    void apiCaseThatCreatesAnOrderPassesTheRowCheck() throws Exception {
        TestCaseReport r = run(apiCase("create", "orders", check("== 1", "status == NEW", "email == ${buyer}", "total == 12.5")));
        assertThat(r.getStatus()).as(r.getError() + "\n" + r.getErrorText()).isEqualTo("Success");
        assertThat(r.getResponseStatusCode()).isEqualTo(201);
        assertThat(r.getDbChecks()).hasSize(1);
        Map<String, Object> m = r.getDbChecks().get(0);
        assertThat(m).containsEntry("passed", true).containsEntry("rowCount", 1).containsEntry("name", "order row");
        assertThat(m.get("query")).isEqualTo("select email, status, total from orders where id = :id");
        assertThat(((Map<?, ?>) m.get("binds")).get("id")).asString().matches("Integer\\(\\d+\\)");   // masked: type and length
    }

    @Test
    void aWrongRowFailsTheCaseWithARowDiff() throws Exception {
        TestCaseReport r = run(apiCase("wrong", "orders/wrong", check("== 1", "status == NEW")));
        assertThat(r.getStatus()).isEqualTo("Failed");
        assertThat(r.getFailureReason()).isEqualTo("DbAssertionFailed");
        assertThat(r.getError()).contains("db shopdb [order row]: FAILED row 1: status expected == 'NEW', got 'BROKEN'");
        assertThat(r.getErrorText()).contains("expected: rows == 1; status == NEW", "actual: 1 row(s)", "STATUS=BROKEN");
        assertThat(r.getDbChecks().get(0)).containsEntry("passed", false);
    }

    @Test
    void polledAssertionWaitsForTheAsyncWriterAndTimesOutOtherwise() throws Exception {
        DbAssertion slow = check("== 1", "status == NEW");
        slow.setWithin("5s");
        slow.setPoll("50ms");
        TestCaseReport ok = run(apiCase("async-ok", "orders/async", slow));
        assertThat(ok.getStatus()).as(ok.getError() + "\n" + ok.getErrorText()).isEqualTo("Success");
        assertThat((Integer) ok.getDbChecks().get(0).get("attempts")).isGreaterThan(1);

        DbAssertion tooShort = check("== 1");
        tooShort.setWithin("100ms");
        tooShort.setPoll("20ms");
        TestCaseReport late = run(apiCase("async-late", "orders/async", tooShort));
        assertThat(late.getStatus()).isEqualTo("Failed");
        assertThat(late.getError()).contains("not satisfied within 100ms").contains("expected rows == 1, got 0");
    }

    @Test
    void anEarlierFailureSkipsTheDbChecks() throws Exception {
        TestCase tc = apiCase("status", "orders", check("== 1"));
        tc.setExpectedResCode(200);   // the service answers 201
        TestCaseReport r = run(tc);
        assertThat(r.getStatus()).isEqualTo("Failed");
        assertThat(r.getFailureReason()).isEqualTo("InvalidStatusCode");
        assertThat(r.getDbChecks().get(0)).containsEntry("skipped", true);
    }

    @Test
    void dbCaseTypeRunsWithoutAnHttpCall() throws Exception {
        try (Statement st = keep.createStatement()) {
            st.execute("insert into orders(id, email, status, total) values (1, 'seed@x.io', 'PAID', 1)");
        }
        TestCase tc = new TestCase();
        tc.setName("migration check");
        tc.setSourcefileName("data.xml");
        tc.setSimulationNumber(0);
        tc.setCaseType("db");
        DbAssertion a = new DbAssertion();
        a.setDataSource("shopdb");
        a.setQuery("select count(*) as n from orders where status not in ('NEW', 'PAID', 'BROKEN')");
        a.setColumns(List.of("n == 0"));
        DbAssertion b = new DbAssertion();
        b.setDataSource("shopdb");
        b.setQuery("select email from orders where id = :id");
        b.setBinds(Map.of("id", "1::int"));
        b.setRows("1");
        b.setColumns(List.of("email ~ .*@x\\.io"));
        tc.setDbAssertions(new ArrayList<>(List.of(a, b)));
        TestCaseReport r = run(tc);
        assertThat(r.getStatus()).as(r.getError() + "\n" + r.getErrorText()).isEqualTo("Success");
        assertThat(r.getMethod()).isEqualTo("DB");
        assertThat(r.getActualUrl()).isEqualTo("db:shopdb");
        assertThat(r.getDbChecks()).hasSize(2).allSatisfy(m -> assertThat(m).containsEntry("passed", true));

        TestCase unknown = new TestCase(tc);
        unknown.setName("unknown dsn");
        unknown.getDbAssertions().get(0).setDataSource("nosuch");
        TestCaseReport u = run(unknown);
        assertThat(u.getStatus()).isEqualTo("Failed");
        assertThat(u.getFailureReason()).isEqualTo("DbAssertionFailed");
        assertThat(u.getError()).contains("no data source named 'nosuch'");
        assertThat(u.getDbChecks()).hasSize(2);
        assertThat(u.getDbChecks().get(1)).containsEntry("passed", true);
    }

    @Test
    void validationRejectsBadBlocks() {
        TestCase db = new TestCase();
        db.setName("v");
        db.setCaseType("db");
        assertThatThrownBy(() -> db.validate(context.getHttpHeaders(), null)).hasMessageContaining("needs at least one entry in dbAssertions");
        db.setCaseType("sql");
        assertThatThrownBy(() -> db.validate(context.getHttpHeaders(), null)).hasMessageContaining("Unknown caseType 'sql'");
        db.setCaseType("db");
        DbAssertion bad = new DbAssertion();
        bad.setDataSource("shopdb");
        bad.setQuery("select 1");
        bad.setRows("== one");
        db.setDbAssertions(new ArrayList<>(List.of(bad)));
        assertThatThrownBy(() -> db.validate(context.getHttpHeaders(), null)).hasMessageContaining("Invalid dbAssertions[0]").hasMessageContaining("row count");
        bad.setRows("1");
        bad.setWithin("5 sec");
        assertThatThrownBy(() -> db.validate(context.getHttpHeaders(), null)).hasMessageContaining("within must be a duration");
        bad.setWithin(null);
        db.validate(context.getHttpHeaders(), null);
        db.setGrpc(new com.gatf.protocol.grpc.GrpcConfig());
        assertThatThrownBy(() -> db.validate(context.getHttpHeaders(), null)).hasMessageContaining("makes no request");
        // gRPC / stream cases return before the response hook, so their dbAssertions are refused, not skipped
        TestCase g = new TestCase();
        g.setName("g");
        g.setGrpc(new com.gatf.protocol.grpc.GrpcConfig());
        g.setDbAssertions(new ArrayList<>(List.of(bad)));
        assertThatThrownBy(() -> DbAssertions.validate(g)).hasMessageContaining("not supported on gRPC or WebSocket/SSE cases");
    }

    @Test
    void xmlAndJsonCaseFilesBindTheBlock() throws Exception {
        String xml = "<TestCases><TestCase caseType=\"db\"><name>x</name><dbAssertions><DbAssertion><dataSource>shopdb</dataSource>"
                + "<query>select status from orders where id = :id</query><binds><id>${orderId}::int</id></binds><rows>== 1</rows>"
                + "<columns><column>status == PAID</column><column>total &gt;= 1</column></columns><within>5s</within><poll>200ms</poll>"
                + "</DbAssertion></dbAssertions></TestCase></TestCases>";
        List<TestCase> fromXml = WorkflowContextHandler.XOM.readValue(xml, new TypeReference<List<TestCase>>() {});
        TestCase t = fromXml.get(0);
        assertThat(t.getCaseType()).isEqualTo("db");
        DbAssertion a = t.getDbAssertions().get(0);
        assertThat(a.getBinds()).containsEntry("id", "${orderId}::int");
        assertThat(a.getColumns()).containsExactly("status == PAID", "total >= 1");
        assertThat(a.getWithin()).isEqualTo("5s");
        String json = "[{\"name\":\"y\",\"caseType\":\"db\",\"dbAssertions\":[{\"dataSource\":\"m\",\"collection\":\"audit\","
                + "\"query\":\"{\\\"orderId\\\": \\\":id\\\"}\",\"rows\":\">= 1\",\"columns\":[\"$.actor.name ~ adm.*\"]}]}]";
        List<TestCase> fromJson = WorkflowContextHandler.OM.readValue(json, new TypeReference<List<TestCase>>() {});
        assertThat(fromJson.get(0).getDbAssertions().get(0).getCollection()).isEqualTo("audit");
        TestCase copy = new TestCase(fromJson.get(0));
        copy.getDbAssertions().get(0).setRows("0");
        assertThat(fromJson.get(0).getDbAssertions().get(0).getRows()).as("the copy is deep").isEqualTo(">= 1");
        String out = WorkflowContextHandler.XOM.writeValueAsString(t);
        assertThat(out).contains("caseType=\"db\"").contains("<dbAssertions>").contains("status == PAID");
        TestCase again = WorkflowContextHandler.XOM.readValue(out, TestCase.class);
        assertThat(again.getDbAssertions().get(0).getColumns()).containsExactly("status == PAID", "total >= 1");
        assertThat(WorkflowContextHandler.OM.writeValueAsString(fromJson.get(0))).contains("\"dbAssertions\"");
    }

    static String b64(String s) {
        return java.util.Base64.getEncoder().encodeToString(s.getBytes(StandardCharsets.UTF_8));
    }

    @Test
    void seleasyRuntimeQueriesIntoRowsAndAssertsReadOnly() throws Exception {
        try (Statement st = keep.createStatement()) {
            st.execute("insert into orders(id, email, status, total) values (77, 'ui@x.io', 'PAID', 20)");
        }
        java.util.function.Function<String, java.util.Optional<Object>> vars = n -> n.equals("email") ? java.util.Optional.of("ui@x.io")
                : n.equals("orderId") ? java.util.Optional.of("77") : java.util.Optional.empty();
        DbStep.Rows rows = DbStep.query(context, "shopdb", "", b64("select id, status from orders where email = :email"), vars);
        assertThat(rows.rows).hasSize(1);
        assertThat(rows.rows.get(0)).containsEntry("ID", 77).containsEntry("STATUS", "PAID");
        assertThat(rows.summary).startsWith("db shopdb: 1 row(s) in ");
        // what a script reads back as $v{order[0].STATUS} / $v{order.size()} (evaluate() turns $v{ into ${)
        Map<String, Object> scope = new HashMap<>();
        scope.put("order", rows.rows);
        assertThat(context.getWorkflowContextHandler().templatize(scope, "${order[0].STATUS}/${order.size()}")).isEqualTo("PAID/1");

        DbCheckResult ok = DbStep.check(context, "shopdb", "", b64("select status, total from orders where id = :orderId"), vars,
                s -> s.replace("${want}", "PAID"), "== 1", new String[] {"status == ${want}", "total >= 10"}, 0, 0);
        assertThat(ok.summary()).startsWith("db shopdb: ok, 1 row(s)");
        assertThatThrownBy(() -> DbStep.check(context, "shopdb", "", b64("select status from orders where id = :orderId"), vars,
                null, "", new String[] {"status == NEW"}, 200, 20))
                .isInstanceOf(AssertionError.class)
                .hasMessageContaining("db shopdb: FAILED not satisfied within 200ms")
                .hasMessageContaining("row 1: status expected == 'NEW', got 'PAID'");
        assertThatThrownBy(() -> DbStep.query(context, "shopdb", "", b64("delete from orders"), vars))
                .isInstanceOf(AssertionError.class).hasMessageContaining("Only queries that return rows");
        assertThatThrownBy(() -> DbStep.query(context, "nosuch", "", b64("select 1"), vars)).hasMessageContaining("no data source named 'nosuch'");
        try (Statement st = keep.createStatement(); ResultSetHolder h = new ResultSetHolder(st.executeQuery("select count(*) from orders where id = 77"))) {
            h.rs.next();
            assertThat(h.rs.getInt(1)).isEqualTo(1);
        }
    }

    static final class ResultSetHolder implements AutoCloseable {
        final java.sql.ResultSet rs;
        ResultSetHolder(java.sql.ResultSet rs) { this.rs = rs; }
        public void close() throws Exception { rs.close(); }
    }

    @Test
    void credentialsComeFromSecretRefsAndStayMasked() throws Exception {
        TestCase tc = new TestCase();
        tc.setName("secret ref");
        tc.setSourcefileName("data.xml");
        tc.setSimulationNumber(0);
        tc.setCaseType("db");
        DbAssertion a = new DbAssertion();
        a.setDataSource("securedb");
        a.setQuery("select token from tokens where id = 1");
        a.setColumns(List.of("token == nope"));
        tc.setDbAssertions(new ArrayList<>(List.of(a)));
        TestCaseReport r = run(tc);
        assertThat(r.getStatus()).isEqualTo("Failed");
        assertThat(r.getDbChecks().get(0)).containsEntry("rowCount", 1);   // connected: the ref resolved to the real password
        String everything = new ObjectMapper().writeValueAsString(r.getDbChecks()) + r.getError() + r.getErrorText();
        assertThat(everything).doesNotContain(SECRET_PW).contains("token expected == 'nope'");
    }

    @Test
    void noPasswordInTheReportOrErrors() throws Exception {
        TestCase tc = new TestCase();
        tc.setName("leak");
        tc.setSourcefileName("data.xml");
        tc.setSimulationNumber(0);
        tc.setCaseType("db");
        DbAssertion a = new DbAssertion();
        a.setDataSource("shopdb");
        a.setQuery("select secret from creds where secret = :pw");
        a.setBinds(Map.of("pw", PASSWORD));
        a.setColumns(List.of("secret == nope"));
        DbAssertion broken = new DbAssertion();
        broken.setDataSource("shopdb");
        broken.setQuery("select nope from creds where secret = '" + PASSWORD + "'");
        broken.setRows("1");
        tc.setDbAssertions(new ArrayList<>(List.of(a, broken)));
        TestCaseReport r = run(tc);
        assertThat(r.getStatus()).isEqualTo("Failed");
        String everything = new ObjectMapper().writeValueAsString(r.getDbChecks()) + r.getError() + r.getErrorText();
        assertThat(everything).doesNotContain(PASSWORD).contains("****");
        assertThat(everything).contains("Query failed on shopdb");
    }
}
