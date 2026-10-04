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
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.gatf.executor.core.AcceptanceTestContext;
import com.gatf.executor.core.GatfExecutorConfig;
import com.gatf.executor.core.GatfTestCaseExecutorUtil;
import com.gatf.executor.core.TestCase;
import com.gatf.executor.core.WorkflowContextHandler;
import com.gatf.executor.report.ReportHandler;
import com.gatf.executor.report.TestCaseReport;
import com.gatf.executor.report.TestExecutionPercentile;
import com.gatf.selenium.Command;
import com.gatf.selenium.SeleniumCodeGeneratorAndUtil;
import com.gatf.selenium.trace.BrowserControl;
import com.gatf.selenium.trace.TraceConfig;
import com.gatf.selenium.trace.TraceRecorder;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import java.io.File;
import java.io.IOException;
import java.io.PrintStream;
import java.lang.reflect.Proxy;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.atomic.AtomicLong;
import java.util.stream.Collectors;
import java.util.stream.Stream;

/**
 * Δ204: the repeatable GATF benchmark. A single-file program run against the shaded jar (see tools/bench/README.md):
 *
 * <pre>
 * java -cp alldep-jar/target/gatf-alldep-jar-&lt;v&gt;.jar tools/bench/Bench.java &lt;scenario&gt; [size] [--reps N] [--json out.json]
 * </pre>
 *
 * Scenarios: {@code api} (N API cases against an in-process fixture), {@code ecj} (transpile + ECJ-compile N seleasy
 * scripts from the codegen corpus), {@code report} (API report for N results), {@code trace} (trace zip of a run with
 * N timeline events), {@code soak} (N small API runs in one JVM: heap after GC and live threads per run) and
 * {@code soak-sel} (N browserless seleasy runs with two parallel scripts: pool threads left behind per run).
 * Every scenario does one untimed warm-up, then {@code --reps} timed repetitions, and prints the median.
 */
public class Bench {

    static final PrintStream OUT = System.out;
    static Path WORK;
    static String jsonOut;
    static int reps = 3;

    public static void main(String[] args) throws Exception {
        if (args.length == 0) {
            OUT.println("usage: Bench <api|ecj|report|trace|soak|soak-sel|all> [size] [--reps N] [--json file]");
            System.exit(2);
        }
        List<String> pos = new ArrayList<>();
        for (int i = 0; i < args.length; i++) {
            if (args[i].equals("--reps")) reps = Integer.parseInt(args[++i]);
            else if (args[i].equals("--json")) jsonOut = args[++i];
            else pos.add(args[i]);
        }
        String sc = pos.get(0);
        Integer size = pos.size() > 1 ? Integer.valueOf(pos.get(1)) : null;
        WORK = Files.createTempDirectory("gatf-bench-");
        // the run's console output is noise for a benchmark; the result lines go to the saved stream
        System.setOut(new PrintStream(java.io.OutputStream.nullOutputStream()));
        Map<String, Object> res = new LinkedHashMap<>();
        res.put("java", System.getProperty("java.version"));
        res.put("cpus", Runtime.getRuntime().availableProcessors());
        res.put("maxHeapMb", Runtime.getRuntime().maxMemory() >> 20);
        try {
            switch (sc) {
                case "api": res.put("api", api(size == null ? 5000 : size)); break;
                case "ecj": res.put("ecj", ecj(size == null ? 200 : size)); break;
                case "report": res.put("report", report(size == null ? 10000 : size)); break;
                case "trace": res.put("trace", trace(size == null ? 200000 : size)); break;
                case "soak": res.put("soak", soak(size == null ? 50 : size)); break;
                case "soak-sel": res.put("soakSel", soakSel(size == null ? 20 : size)); break;
                case "all":
                    res.put("api", api(5000));
                    res.put("ecj", ecj(200));
                    res.put("report", report(10000));
                    res.put("trace", trace(200000));
                    res.put("soak", soak(50));
                    res.put("soakSel", soakSel(20));
                    break;
                default: throw new IllegalArgumentException("unknown scenario " + sc);
            }
        } finally {
            deleteTree(WORK);
        }
        String js = WorkflowContextHandler.OM.writerWithDefaultPrettyPrinter().writeValueAsString(res);
        OUT.println(js);
        if (jsonOut != null) Files.writeString(Paths.get(jsonOut), js + "\n");
        System.exit(0);
    }

    // ---- timing helpers --------------------------------------------------------------------------------------------

    interface Run { void run() throws Exception; }

    static Map<String, Object> timed(String what, Run warm, Run r) throws Exception {
        if (warm != null) warm.run();
        long[] ms = new long[reps];
        for (int i = 0; i < reps; i++) {
            long t = System.nanoTime();
            r.run();
            ms[i] = (System.nanoTime() - t) / 1_000_000;
        }
        long[] s = ms.clone();
        Arrays.sort(s);
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("medianMs", s[s.length / 2]);
        m.put("runsMs", ms);
        OUT.println("[bench] " + what + ": median " + s[s.length / 2] + " ms " + Arrays.toString(ms));
        return m;
    }

    static long usedAfterGc() {
        for (int i = 0; i < 4; i++) {
            System.gc();
            try { Thread.sleep(60); } catch (InterruptedException e) { Thread.currentThread().interrupt(); }
        }
        Runtime r = Runtime.getRuntime();
        return r.totalMemory() - r.freeMemory();
    }

    // ---- fixture service -------------------------------------------------------------------------------------------

    static HttpServer fixture() throws IOException {
        // without TCP_NODELAY the JDK server's split header/body writes meet the client's delayed ACK: ~44 ms per
        // request on loopback, which would measure the fixture rather than GATF (read once, before the first server)
        System.setProperty("sun.net.httpserver.nodelay", "true");
        HttpServer s = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 512);
        s.setExecutor(java.util.concurrent.Executors.newFixedThreadPool(8, r -> {
            Thread t = new Thread(r, "bench-fixture");
            t.setDaemon(true);
            return t;
        }));
        s.createContext("/", Bench::serve);
        s.start();
        return s;
    }

    static void serve(HttpExchange ex) throws IOException {
        ex.getRequestBody().readAllBytes();
        String p = ex.getRequestURI().getPath();
        byte[] b = ("{\"id\":\"" + p.substring(p.lastIndexOf('/') + 1) + "\",\"ok\":true,\"items\":[1,2,3]}")
                .getBytes(StandardCharsets.UTF_8);
        ex.getResponseHeaders().add("Content-Type", "application/json");
        ex.sendResponseHeaders(200, b.length);
        ex.getResponseBody().write(b);
        ex.close();
    }

    /** A project dir with N GET cases split over files of 500, and its config. */
    static GatfExecutorConfig apiProject(Path root, String base, int n) throws IOException {
        Path tests = Files.createDirectories(root.resolve("tests"));
        Files.createDirectories(root.resolve("out"));
        int perFile = 500;
        for (int f = 0; f * perFile < n; f++) {
            ArrayNode a = WorkflowContextHandler.OM.createArrayNode();
            for (int i = f * perFile; i < Math.min(n, (f + 1) * perFile); i++) {
                ObjectNode t = a.addObject();
                t.put("name", "c" + i);
                t.put("method", "GET");
                t.put("url", "/items/" + i);
                t.put("expectedResCode", 200);
                t.put("sequence", i);
                t.putArray("expectedNodes").add("id").add("ok");
            }
            Files.writeString(tests.resolve(String.format(Locale.ROOT, "f%03d.json", f)), WorkflowContextHandler.OM.writeValueAsString(a));
        }
        ObjectNode cfg = WorkflowContextHandler.OM.createObjectNode();
        cfg.put("baseUrl", base);
        cfg.put("testCaseDir", "tests");
        cfg.put("outFilesDir", "out");
        cfg.put("enabled", true);
        cfg.put("authEnabled", false);
        cfg.put("soapAuthEnabled", false);
        cfg.put("numConcurrentExecutions", 1);
        cfg.put("httpConnectionTimeout", 5000);
        cfg.put("httpRequestTimeout", 5000);
        cfg.put("concurrentUserSimulationNum", 0);
        cfg.put("isOrderByFileName", true);
        cfg.put("loadTestingEnabled", false);
        cfg.put("loadTestingTime", 0);
        cfg.put("concurrentUserRampUpTime", 0);
        cfg.put("loadTestingReportSamples", 3);
        cfg.put("repeatSuiteExecutionNum", 0);
        cfg.putObject("gatfTestDataConfig").putObject("globalVariables");
        GatfExecutorConfig c = WorkflowContextHandler.OM.treeToValue(cfg, GatfExecutorConfig.class);
        c.setTestCasesBasePath(root.toString());
        c.setOutFilesBasePath(root.toString());
        return c;
    }

    static void runApi(Path root, String base, int n) throws Exception {
        GatfExecutorConfig c = apiProject(root, base, n);
        try {
            new GatfTestCaseExecutorUtil().doExecute(c, null);
        } catch (RuntimeException e) {
            // a failed-case summary is thrown as a RuntimeException; the timing still counts
        }
    }

    // ---- scenarios -------------------------------------------------------------------------------------------------

    static Map<String, Object> api(int n) throws Exception {
        HttpServer s = fixture();
        String base = "http://127.0.0.1:" + s.getAddress().getPort();
        AtomicLong k = new AtomicLong();
        java.lang.management.ThreadMXBean tm = java.lang.management.ManagementFactory.getThreadMXBean();
        long[] started = new long[1];
        try {
            Map<String, Object> m = timed("api " + n + " cases",
                    () -> runApi(WORK.resolve("api-warm"), base, n),
                    () -> {
                        long t0 = tm.getTotalStartedThreadCount();   // platform threads only
                        runApi(WORK.resolve("api-" + k.incrementAndGet()), base, n);
                        started[0] = tm.getTotalStartedThreadCount() - t0;
                    });
            m.put("cases", n);
            m.put("platformThreadsStartedLastRun", started[0]);
            OUT.println("[bench] api platform threads started in the last run: " + started[0]);
            m.put("casesPerSec", Math.round(n * 1000.0 / Math.max(1, (Long) m.get("medianMs"))));
            return m;
        } finally {
            s.stop(0);
        }
    }

    static Map<String, Object> ecj(int n) throws Exception {
        Path corpus = locate("alldep-jar/src/test/resources/codegen-corpus");
        Path work = WORK.resolve("ecj");
        copyTree(corpus, work);
        GatfExecutorConfig config = Command.getConfig(work.resolve("gatf-config.xml").toString(), work.toString());
        config.setTestCasesBasePath(work.toString());
        config.setOutFilesBasePath(work.toString());
        Files.createDirectories(work.resolve(config.getOutFilesDir() == null ? "out" : config.getOutFilesDir()));
        AcceptanceTestContext ctx = new AcceptanceTestContext();
        ctx.setGatfExecutorConfig(config);
        ctx.validateAndInit(true, false);
        ctx.getWorkflowContextHandler().initializeSuiteContext(1);
        Path tests = work.resolve(config.getTestCaseDir());
        List<String> sels;
        try (Stream<Path> w = Files.walk(tests)) {
            sels = w.filter(p -> p.toString().endsWith(".sel")).sorted().map(p -> tests.relativize(p).toString().replace('\\', '/'))
                    .collect(Collectors.toList());
        }
        // keep the scripts that compile on their own (some are subtest libraries)
        List<String> ok = new ArrayList<>();
        for (String rel : sels) {
            try {
                if (SeleniumCodeGeneratorAndUtil.getSeleniumTest(rel, null, ctx, new Object[4], config, false, null, null) != null) ok.add(rel);
            } catch (Throwable e) {
                // skipped
            }
        }
        long heap0 = usedAfterGc();
        Map<String, Object> m = timed("ecj " + n + " scripts", null, () -> {
            for (int i = 0; i < n; i++) {
                SeleniumCodeGeneratorAndUtil.getSeleniumTest(ok.get(i % ok.size()), null, ctx, new Object[4], config, false, null, null);
            }
        });
        long heap1 = usedAfterGc();
        m.put("scripts", n);
        m.put("distinctScripts", ok.size());
        m.put("msPerScript", Math.round((Long) m.get("medianMs") * 10.0 / n) / 10.0);
        m.put("retainedHeapMbAfter", Math.round((heap1 - heap0) / 1048576.0 * 10) / 10.0);
        return m;
    }

    static Map<String, Object> report(int n) throws Exception {
        Path root = WORK.resolve("report");
        GatfExecutorConfig c = apiProject(root, "http://127.0.0.1:9", 1);
        AcceptanceTestContext ctx = new AcceptanceTestContext();
        ctx.setGatfExecutorConfig(c);
        ctx.validateAndInit(true, false);
        Files.createDirectories(ctx.getOutDir().toPath().resolve("r"));
        Run one = () -> {
            ReportHandler rh = new ReportHandler();
            int files = Math.max(1, n / 500);
            for (int f = 0; f < files; f++) rh.initializeResultsHolders(1, "f" + f + ".json");
            for (int i = 0; i < n; i++) {
                TestCase tc = new TestCase();
                tc.setName("c" + i);
                tc.setMethod("GET");
                tc.setUrl("/items/" + i);
                tc.setSequence(i);
                tc.setSourcefileName("f" + (i % files) + ".json");
                tc.setIdentifierPrefix("f" + (i % files) + ".json");
                TestCaseReport r = new TestCaseReport();
                r.setTestCase(tc);
                r.setStatus(i % 50 == 0 ? TestCaseReport.TestStatus.Failed.status : TestCaseReport.TestStatus.Success.status);
                r.setNumberOfRuns(1);
                r.setExecutionTime((long) (i % 97));
                r.setActualUrl("http://127.0.0.1/items/" + i);
                r.setMethod("GET");
                r.setResponseStatusCode(200);
                r.setResponseContent("{\"id\":\"" + i + "\",\"ok\":true,\"items\":[1,2,3]}");
                r.setResponseContentType("application/json");
                if (i % 50 == 0) r.setError("expected node missing");
                rh.addTestCaseReport(r);
            }
            rh.doReporting("r", ctx, System.currentTimeMillis(), "index.html", null, false,
                    new TestExecutionPercentile(), new TestExecutionPercentile());
        };
        Map<String, Object> m = timed("report " + n + " results", one, one);
        File sidecar = ctx.getOutDir().toPath().resolve("r").resolve("index.data.json").toFile();
        m.put("results", n);
        m.put("sidecarKb", sidecar.length() / 1024);
        return m;
    }

    static BrowserControl fakeBrowser() {
        return (BrowserControl) Proxy.newProxyInstance(Bench.class.getClassLoader(), new Class<?>[] { BrowserControl.class },
                (p, mth, a) -> {
                    Class<?> rt = mth.getReturnType();
                    if (rt == boolean.class) return false;
                    if (rt == int.class || rt == long.class) return 0;
                    if (mth.getName().equals("toString")) return "fake";
                    if (mth.getName().equals("hashCode")) return 0;
                    if (mth.getName().equals("equals")) return p == a[0];
                    return null;
                });
    }

    static Map<String, Object> trace(int events) throws Exception {
        AtomicLong k = new AtomicLong();
        long[] size = new long[1];
        Run one = () -> {
            long id = k.incrementAndGet();
            Path wd = WORK.resolve("trace-wd-" + id);
            TraceRecorder r = TraceRecorder.attach(fakeBrowser(), new TraceConfig().setEnableTrace(true), wd, "long.sel", "fake");
            String detail = "x".repeat(120);
            for (int i = 0; i < events; i++) r.event("action", "step-" + i, detail);
            Path zip = r.writeZip(WORK.resolve("trace-" + id + ".zip"), "passed");
            size[0] = zip == null ? -1 : Files.size(zip);
        };
        Map<String, Object> m = timed("trace zip " + events + " events", one, one);
        m.put("events", events);
        m.put("zipKb", size[0] / 1024);
        return m;
    }

    static Map<String, Object> soak(int runs) throws Exception {
        HttpServer s = fixture();
        String base = "http://127.0.0.1:" + s.getAddress().getPort();
        List<Long> heap = new ArrayList<>();
        List<Integer> threads = new ArrayList<>();
        try {
            for (int i = 0; i < runs; i++) {
                runApi(WORK.resolve("soak-" + i), base, 200);
                deleteTree(WORK.resolve("soak-" + i));
                heap.add(usedAfterGc());
                threads.add(liveNonDaemonPoolThreads());
            }
        } finally {
            s.stop(0);
        }
        return soakSummary("soak api x" + runs, heap, threads);
    }

    /** Browserless seleasy runs: two scripts with numConcurrentExecutions=2 build the parallel-script pool each run. */
    static Map<String, Object> soakSel(int runs) throws Exception {
        List<Long> heap = new ArrayList<>();
        List<Integer> threads = new ArrayList<>();
        for (int i = 0; i < runs; i++) {
            Path root = WORK.resolve("soaksel-" + i);
            Path tests = Files.createDirectories(root.resolve("tests"));
            Files.createDirectories(root.resolve("out"));
            for (int j = 0; j < 2; j++) {
                Files.writeString(tests.resolve("s" + j + ".sel"), "open chrome\ngoto http://127.0.0.1:9/\n");
            }
            GatfExecutorConfig c = selConfig(root);
            try {
                new GatfTestCaseExecutorUtil().doExecute(c, null);
            } catch (Throwable e) {
                // no browser here: each script fails; the pool lifecycle is what is measured
            }
            deleteTree(root);
            heap.add(usedAfterGc());
            threads.add(liveNonDaemonPoolThreads());
        }
        return soakSummary("soak sel x" + runs, heap, threads);
    }

    static GatfExecutorConfig selConfig(Path root) throws Exception {
        String xml = "<gatf-execute-config><testCaseDir>tests</testCaseDir><outFilesDir>out</outFilesDir>"
                + "<numConcurrentExecutions>2</numConcurrentExecutions><concurrentUserSimulationNum>0</concurrentUserSimulationNum>"
                + "<enabled>true</enabled><isSeleniumExecutor>true</isSeleniumExecutor><loadTestingEnabled>false</loadTestingEnabled>"
                + "<loadTestingTime>0</loadTestingTime><loadTestingReportSamples>3</loadTestingReportSamples><concurrentUserRampUpTime>0</concurrentUserRampUpTime>"
                + "<seleniumScripts><seleniumScript>s0.sel</seleniumScript><seleniumScript>s1.sel</seleniumScript></seleniumScripts>"
                + "<seleniumDriverConfigs><seleniumDriverConfigs><name>chrome</name><driverName>webdriver.chrome.driver</driverName>"
                + "<path>/nonexistent/chromedriver</path></seleniumDriverConfigs></seleniumDriverConfigs>"
                + "<gatfTestDataConfig><globalVariables/></gatfTestDataConfig></gatf-execute-config>";
        GatfExecutorConfig c = GatfTestCaseExecutorUtil.getConfig(new java.io.ByteArrayInputStream(xml.getBytes(StandardCharsets.UTF_8)), true);
        c.setTestCasesBasePath(root.toString());
        c.setOutFilesBasePath(root.toString());
        return c;
    }

    /** Idle non-daemon threads parked in a ThreadPoolExecutor: pools nobody shut down. */
    static int liveNonDaemonPoolThreads() {
        int n = 0;
        for (Map.Entry<Thread, StackTraceElement[]> e : Thread.getAllStackTraces().entrySet()) {
            Thread t = e.getKey();
            if (!t.isAlive() || t.isDaemon()) continue;
            for (StackTraceElement st : e.getValue()) {
                if (st.getClassName().equals("java.util.concurrent.ThreadPoolExecutor") && st.getMethodName().equals("getTask")) {
                    n++;
                    break;
                }
            }
        }
        return n;
    }

    static Map<String, Object> soakSummary(String what, List<Long> heap, List<Integer> threads) {
        int n = heap.size();
        // least-squares slope of heap-after-GC over the second half (the first runs warm caches and class loading)
        int from = n / 2;
        double sx = 0, sy = 0, sxy = 0, sxx = 0;
        int k = 0;
        for (int i = from; i < n; i++, k++) {
            sx += i; sy += heap.get(i); sxy += (double) i * heap.get(i); sxx += (double) i * i;
        }
        double slope = k < 2 ? 0 : (k * sxy - sx * sy) / (k * sxx - sx * sx);
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("runs", n);
        m.put("heapMbAfterGc", heap.stream().map(h -> Math.round(h / 1048576.0 * 10) / 10.0).collect(Collectors.toList()));
        m.put("slopeKbPerRunSecondHalf", Math.round(slope / 1024.0 * 10) / 10.0);
        m.put("leftoverPoolThreads", threads);
        OUT.println("[bench] " + what + ": heap after GC first/mid/last MB " + m.get("heapMbAfterGc").toString().replaceAll("^\\[(\\S+),.*?,\\s*(\\S+)\\]$", "$1 .. $2")
                + ", slope(2nd half) " + m.get("slopeKbPerRunSecondHalf") + " KB/run, leftover pool threads " + threads.get(n - 1));
        return m;
    }

    // ---- files -----------------------------------------------------------------------------------------------------

    static Path locate(String rel) {
        Path p = Paths.get(rel).toAbsolutePath();
        if (Files.exists(p)) return p;
        String root = System.getProperty("gatf.repo", System.getenv().getOrDefault("GATF_REPO", "."));
        return Paths.get(root, rel).toAbsolutePath();
    }

    static void copyTree(Path src, Path dst) throws IOException {
        try (Stream<Path> w = Files.walk(src)) {
            for (Path p : (Iterable<Path>) w::iterator) {
                Path t = dst.resolve(src.relativize(p).toString());
                if (Files.isDirectory(p)) Files.createDirectories(t);
                else Files.copy(p, t);
            }
        }
    }

    static void deleteTree(Path root) {
        if (root == null || !Files.exists(root)) return;
        try (Stream<Path> w = Files.walk(root)) {
            w.sorted(Comparator.reverseOrder()).forEach(p -> p.toFile().delete());
        } catch (IOException e) {
            // best effort
        }
    }
}
