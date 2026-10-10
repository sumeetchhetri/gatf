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

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.jar.JarEntry;
import java.util.jar.JarOutputStream;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import javax.tools.JavaCompiler;
import javax.tools.ToolProvider;

/**
 * Δ206: the training labs' fixture and their CI runner. JDK only (single-file source program), like
 * tools/feature-matrix/FeatureMatrix.java.
 *
 * <pre>
 *   java tools/training/TrainingLabs.java serve [port]        the "training shop" every lab tests (default port 8090)
 *   java tools/training/TrainingLabs.java check [options]     run every lab's solution (must be green) and its start
 *                                                             state (must not be), exit 1 on any problem
 *   java tools/training/TrainingLabs.java verify &lt;module&gt;    check your own work: run the lab's start/ folder (the
 *                                                             one you edited) against the lab's expectations
 *   java tools/training/TrainingLabs.java list                the labs and their status
 *
 *   check options:
 *     --jar &lt;gatf.jar&gt;     the GATF jar (default: $GATF_JAR, else the newest alldep-jar/target/gatf-alldep-jar-*.jar)
 *     --cp &lt;classpath&gt;     run GATF from a class path instead of a jar (what TrainingLabsIT does)
 *     --labs &lt;dir&gt;         lab root (default sample-project/training)
 *     --only a,b           only these modules
 *     --ui                 also run labs that need a local Chrome (otherwise they are listed as skipped)
 *     --real-engines       load labs use the real wperfk instead of the recorded fixture engine output
 *     --keep               keep the work folders (printed) for inspection
 * </pre>
 *
 * Each lab is a folder with lab.json, start/ and solution/ (see sample-project/training/README.md). The runner copies
 * a state into a temp folder, points it at the fixture (every "http://127.0.0.1:8090" becomes the fixture's URL),
 * resets the fixture, runs "gatf test" once per entry of "runs", and compares the exit code and the pass/fail counts
 * of gatf-results.json with the entry. The solution must match every run; the start state must differ in at least
 * one, so a lab is always a real exercise. A lab with "status": "todo-wave2" is listed and skipped.
 */
public class TrainingLabs {

    static final String LEARNER_BASE = "http://127.0.0.1:8090";
    static final String PARTNER_KEY_ENV = "TRAINING_PARTNER_KEY";
    static final String DEFAULT_PARTNER_KEY = "partner-key-7f3a9c";
    static final List<String> TEXT_EXT = List.of(".json", ".xml", ".sel", ".props", ".properties", ".csv", ".txt", ".yml", ".yaml");

    public static void main(String[] args) throws Exception {
        String cmd = args.length > 0 ? args[0] : "help";
        switch (cmd) {
            case "serve" -> serve(args.length > 1 ? Integer.parseInt(args[1]) : 8090);
            case "check" -> System.exit(check(Arrays.copyOfRange(args, 1, args.length)));
            case "verify" -> System.exit(verify(Arrays.copyOfRange(args, 1, args.length)));
            case "list" -> System.exit(list(Arrays.copyOfRange(args, 1, args.length)));
            default -> {
                System.out.println("usage: java tools/training/TrainingLabs.java serve [port] | check [--jar j|--cp cp] [--labs dir] [--only a,b] [--ui] [--real-engines] [--keep]"
                        + " | verify <module> [--jar j] [--ui] | list");
                System.exit("help".equals(cmd) ? 0 : 2);
            }
        }
    }

    // =====================================================================================================
    // The fixture: "training shop", a small REST API plus two pages (a shop and an invoices back office)
    // =====================================================================================================

    static final class Shop {
        final HttpServer server;
        final String partnerKey;
        final Map<String, Map<String, Object>> orders = new ConcurrentHashMap<>();
        final List<Map<String, Object>> invoices = java.util.Collections.synchronizedList(new ArrayList<>());
        final AtomicInteger orderSeq = new AtomicInteger();
        final AtomicInteger invoiceSeq = new AtomicInteger();

        static final List<Map<String, Object>> PRODUCTS = List.of(
                product("p1", "Notebook", 4.5, 12),
                product("p2", "Pen", 1.25, 100),
                product("p3", "Backpack", 39.0, 0));

        Shop(int port, String partnerKey) throws IOException {
            this.partnerKey = partnerKey;
            server = HttpServer.create(new InetSocketAddress("127.0.0.1", port), 64);
            server.createContext("/", this::handle);
            server.setExecutor(Executors.newCachedThreadPool(r -> {
                Thread t = new Thread(r, "training-shop");
                t.setDaemon(true);
                return t;
            }));
            server.start();
        }

        String base() {
            return "http://127.0.0.1:" + server.getAddress().getPort();
        }

        void reset() {
            orders.clear();
            invoices.clear();
            orderSeq.set(0);
            invoiceSeq.set(0);
        }

        static Map<String, Object> product(String id, String name, double price, int stock) {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("id", id);
            m.put("name", name);
            m.put("price", price);
            m.put("stock", stock);
            return m;
        }

        void handle(HttpExchange ex) throws IOException {
            try {
                route(ex);
            } catch (RuntimeException e) {
                send(ex, 500, "application/json", "{\"error\":" + q(e.toString()) + "}");
            }
        }

        void route(HttpExchange ex) throws IOException {
            String m = ex.getRequestMethod();
            String p = ex.getRequestURI().getPath();
            String body = new String(ex.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
            String auth = ex.getRequestHeaders().getFirst("Authorization");
            boolean authed = "Bearer tok-trainee".equals(auth);

            if (p.equals("/") || p.equals("/shop")) {
                redirect(ex, "/shop/");
                return;
            }
            if (p.equals("/backoffice")) {
                redirect(ex, "/backoffice/");
                return;
            }
            if (p.equals("/shop/")) {
                send(ex, 200, "text/html; charset=utf-8", SHOP_HTML);
                return;
            }
            if (p.equals("/backoffice/")) {
                send(ex, 200, "text/html; charset=utf-8", BACKOFFICE_HTML);
                return;
            }
            // profiles lab: the same API is also served under /dev and /staging; whereami says which one answered
            String env = "local";
            Matcher envm = Pattern.compile("^/(dev|staging)(/api/.*)$").matcher(p);
            if (envm.matches()) {
                env = envm.group(1);
                p = envm.group(2);
            }
            if (p.equals("/api/whereami")) {
                String region = switch (env) { case "dev" -> "eu"; case "staging" -> "us"; default -> "local"; };
                send(ex, 200, "application/json", "{\"env\":" + q(env) + ",\"region\":" + q(region) + "}");
                return;
            }
            if (p.equals("/api/reset") && m.equals("POST")) {
                reset();
                send(ex, 204, null, null);
                return;
            }
            if (p.equals("/api/health")) {
                send(ex, 200, "application/json", "{\"ok\":true,\"service\":\"training-shop\",\"version\":\"1\"}");
                return;
            }
            if (p.equals("/api/login") && m.equals("POST")) {
                String user = field(body, "user"), pw = field(body, "password");
                if ("trainee".equals(user) && "gatf-training".equals(pw)) {
                    ex.getResponseHeaders().add("Set-Cookie", "sid=s-trainee; Path=/; HttpOnly");
                    send(ex, 200, "application/json", "{\"token\":\"tok-trainee\",\"user\":{\"name\":\"trainee\",\"role\":\"buyer\"}}");
                } else {
                    send(ex, 401, "application/json", "{\"error\":\"bad credentials\"}");
                }
                return;
            }
            if (p.equals("/api/products") && m.equals("GET")) {
                send(ex, 200, "application/json", "{\"count\":" + PRODUCTS.size() + ",\"items\":[" + PRODUCTS.stream().map(Shop::json).collect(Collectors.joining(",")) + "]}");
                return;
            }
            if (p.startsWith("/api/products/") && m.equals("GET")) {
                String id = p.substring("/api/products/".length());
                Map<String, Object> prod = PRODUCTS.stream().filter(x -> x.get("id").equals(id)).findFirst().orElse(null);
                if (prod == null) send(ex, 404, "application/json", "{\"error\":\"no such product\"}");
                else send(ex, 200, "application/json", json(prod));
                return;
            }
            if (p.equals("/api/orders") && m.equals("POST")) {
                if (!authed) {
                    send(ex, 401, "application/json", "{\"error\":\"login first\"}");
                    return;
                }
                String pid = field(body, "productId");
                String qtys = field(body, "qty");
                if (qtys != null && !qtys.matches("[1-9][0-9]{0,5}")) {
                    send(ex, 400, "application/json", "{\"error\":\"qty must be a whole number from 1\"}");
                    return;
                }
                int qty = qtys == null ? 1 : Integer.parseInt(qtys);
                Map<String, Object> prod = PRODUCTS.stream().filter(x -> x.get("id").equals(pid)).findFirst().orElse(null);
                if (prod == null) {
                    send(ex, 404, "application/json", "{\"error\":\"no such product\"}");
                    return;
                }
                if ((Integer) prod.get("stock") < qty) {
                    send(ex, 409, "application/json", "{\"error\":\"out of stock\"}");
                    return;
                }
                String id = "o-" + orderSeq.incrementAndGet();
                Map<String, Object> o = new LinkedHashMap<>();
                o.put("id", id);
                o.put("productId", pid);
                o.put("qty", qty);
                o.put("total", Math.round((Double) prod.get("price") * qty * 100) / 100.0);
                o.put("status", "placed");
                orders.put(id, o);
                ex.getResponseHeaders().add("Location", "/api/orders/" + id);
                send(ex, 201, "application/json", json(o));
                return;
            }
            if (p.startsWith("/api/orders/")) {
                if (!authed) {
                    send(ex, 401, "application/json", "{\"error\":\"login first\"}");
                    return;
                }
                String id = p.substring("/api/orders/".length());
                Map<String, Object> o = orders.get(id);
                if (o == null) {
                    send(ex, 404, "application/json", "{\"error\":\"no such order\"}");
                } else if (m.equals("DELETE")) {
                    orders.remove(id);
                    send(ex, 204, null, null);
                } else {
                    send(ex, 200, "application/json", json(o));
                }
                return;
            }
            if (p.equals("/api/partner/stock")) {
                String key = ex.getRequestHeaders().getFirst("X-Api-Key");
                if (!partnerKey.equals(key)) send(ex, 403, "application/json", "{\"error\":\"bad partner key\"}");
                else send(ex, 200, "application/json", "{\"partner\":\"acme\",\"items\":3}");
                return;
            }
            if (p.equals("/api/invoices")) {
                if (m.equals("POST")) {
                    String customer = field(body, "customer"), amount = field(body, "amount");
                    if (customer == null || customer.isBlank() || amount == null || !amount.matches("\\d+(\\.\\d{1,2})?")) {
                        send(ex, 400, "application/json", "{\"error\":\"customer and a numeric amount are required\"}");
                        return;
                    }
                    Map<String, Object> inv = new LinkedHashMap<>();
                    inv.put("id", "inv-" + invoiceSeq.incrementAndGet());
                    inv.put("customer", customer);
                    inv.put("amount", Double.parseDouble(amount));
                    invoices.add(inv);
                    send(ex, 201, "application/json", json(inv));
                } else {
                    List<Map<String, Object>> copy;
                    synchronized (invoices) {
                        copy = new ArrayList<>(invoices);
                    }
                    send(ex, 200, "application/json", "{\"count\":" + copy.size() + ",\"items\":[" + copy.stream().map(Shop::json).collect(Collectors.joining(",")) + "]}");
                }
                return;
            }
            send(ex, 404, "application/json", "{\"error\":\"not found\"}");
        }

        /** The value of a top-level string or number field in a small JSON object, or of a form field. */
        static String field(String body, String name) {
            Matcher mm = Pattern.compile("\"" + Pattern.quote(name) + "\"\\s*:\\s*(\"((?:[^\"\\\\]|\\\\.)*)\"|(-?[0-9.]+))").matcher(body);
            if (mm.find()) return mm.group(2) != null ? mm.group(2).replace("\\\"", "\"").replace("\\\\", "\\") : mm.group(3);
            for (String kv : body.split("&")) {
                int i = kv.indexOf('=');
                if (i > 0 && kv.substring(0, i).equals(name)) return java.net.URLDecoder.decode(kv.substring(i + 1), StandardCharsets.UTF_8);
            }
            return null;
        }

        static String json(Map<String, Object> m) {
            return m.entrySet().stream().map(e -> q(e.getKey()) + ":" + (e.getValue() instanceof String s ? q(s) : String.valueOf(e.getValue())))
                    .collect(Collectors.joining(",", "{", "}"));
        }

        static String q(String s) {
            StringBuilder b = new StringBuilder("\"");
            for (char c : s.toCharArray()) {
                if (c == '"' || c == '\\') b.append('\\').append(c);
                else if (c < 0x20) b.append(String.format("\\u%04x", (int) c));
                else b.append(c);
            }
            return b.append('"').toString();
        }

        static void redirect(HttpExchange ex, String to) throws IOException {
            ex.getResponseHeaders().add("Location", to);
            ex.sendResponseHeaders(302, -1);
            ex.close();
        }

        static void send(HttpExchange ex, int code, String type, String body) throws IOException {
            if (body == null) {
                ex.sendResponseHeaders(code, -1);
                ex.close();
                return;
            }
            byte[] b = body.getBytes(StandardCharsets.UTF_8);
            ex.getResponseHeaders().add("Content-Type", type);
            ex.getResponseHeaders().add("Cache-Control", "no-store");
            ex.sendResponseHeaders(code, b.length);
            try (OutputStream os = ex.getResponseBody()) {
                os.write(b);
            }
        }
    }

    static final String SHOP_HTML = """
            <!doctype html>
            <html lang="en">
            <head><meta charset="utf-8"><title>Training shop</title>
            <style>body{font-family:sans-serif;max-width:40em;margin:2em auto}li{margin:.4em 0}[hidden]{display:none}</style></head>
            <body>
            <h1>Training shop</h1>
            <form id="login">
              <label for="user">Username</label> <input id="user" name="user" autocomplete="username">
              <label for="password">Password</label> <input id="password" name="password" type="password" autocomplete="current-password">
              <button type="submit">Sign in</button>
            </form>
            <p id="login-error" role="alert" hidden>Invalid username or password</p>
            <section id="catalog" hidden>
              <p>Welcome, <span data-testid="username"></span></p>
              <h2>Products</h2>
              <ul id="products"></ul>
              <p data-testid="cart-count">Cart: 0</p>
              <button id="checkout" type="button" disabled>Checkout</button>
              <p id="order-status" role="status"></p>
            </section>
            <script>
            var token = null, cart = [];
            function el(t, attrs, text) { var e = document.createElement(t); for (var k in attrs) e.setAttribute(k, attrs[k]); if (text != null) e.textContent = text; return e; }
            function renderCart() {
              document.querySelector('[data-testid=cart-count]').textContent = 'Cart: ' + cart.length;
              document.getElementById('checkout').disabled = cart.length === 0;
            }
            document.getElementById('login').addEventListener('submit', function (ev) {
              ev.preventDefault();
              var user = document.getElementById('user').value, password = document.getElementById('password').value;
              fetch('/api/login', { method: 'POST', headers: { 'Content-Type': 'application/json' }, body: JSON.stringify({ user: user, password: password }) })
                .then(function (r) { return r.ok ? r.json() : Promise.reject(r.status); })
                .then(function (j) {
                  token = j.token;
                  document.getElementById('login-error').hidden = true;
                  document.getElementById('login').hidden = true;
                  document.querySelector('[data-testid=username]').textContent = j.user.name;
                  return fetch('/api/products').then(function (r) { return r.json(); });
                })
                .then(function (j) {
                  var ul = document.getElementById('products');
                  ul.innerHTML = '';
                  j.items.forEach(function (p) {
                    var li = el('li', { 'data-testid': 'product-' + p.id });
                    li.appendChild(el('span', { 'class': 'name' }, p.name));
                    li.appendChild(document.createTextNode(' '));
                    li.appendChild(el('span', { 'class': 'price' }, p.price.toFixed(2)));
                    li.appendChild(document.createTextNode(' '));
                    var b = el('button', { type: 'button', 'aria-label': p.stock > 0 ? 'Add ' + p.name + ' to cart' : p.name + ' is sold out' }, p.stock > 0 ? 'Add to cart' : 'Sold out');
                    if (p.stock === 0) b.disabled = true;
                    b.addEventListener('click', function () { cart.push(p.id); renderCart(); });
                    li.appendChild(b);
                    ul.appendChild(li);
                  });
                  document.getElementById('catalog').hidden = false;
                })
                .catch(function () { document.getElementById('login-error').hidden = false; });
            });
            document.getElementById('checkout').addEventListener('click', function () {
              var lines = cart.slice(), placed = 0;
              cart = []; renderCart();
              lines.reduce(function (p, id) {
                return p.then(function () {
                  return fetch('/api/orders', { method: 'POST', headers: { 'Content-Type': 'application/json', 'Authorization': 'Bearer ' + token }, body: JSON.stringify({ productId: id, qty: 1 }) })
                    .then(function (r) { if (r.status === 201) placed++; });
                });
              }, Promise.resolve()).then(function () {
                document.getElementById('order-status').textContent = 'Order placed: ' + placed + ' item(s)';
              });
            });
            </script>
            </body>
            </html>
            """;

    static final String BACKOFFICE_HTML = """
            <!doctype html>
            <html lang="en">
            <head><meta charset="utf-8"><title>Invoices back office</title>
            <style>body{font-family:sans-serif;max-width:40em;margin:2em auto}td,th{padding:.2em .6em}[hidden]{display:none}</style></head>
            <body>
            <h1>Invoices back office</h1>
            <form id="invoice">
              <label for="customer">Customer</label> <input id="customer" name="customer">
              <label for="amount">Amount</label> <input id="amount" name="amount" inputmode="decimal">
              <button type="submit">Save invoice</button>
            </form>
            <p id="invoice-error" role="alert" hidden></p>
            <table>
              <thead><tr><th>Id</th><th>Customer</th><th>Amount</th></tr></thead>
              <tbody id="rows"></tbody>
            </table>
            <p data-testid="invoice-count">0 invoices</p>
            <script>
            function load() {
              return fetch('/api/invoices').then(function (r) { return r.json(); }).then(function (j) {
                var tb = document.getElementById('rows');
                tb.innerHTML = '';
                j.items.forEach(function (i) {
                  var tr = document.createElement('tr');
                  [i.id, i.customer, i.amount.toFixed(2)].forEach(function (v) { var td = document.createElement('td'); td.textContent = v; tr.appendChild(td); });
                  tb.appendChild(tr);
                });
                document.querySelector('[data-testid=invoice-count]').textContent = j.count + (j.count === 1 ? ' invoice' : ' invoices');
              });
            }
            document.getElementById('invoice').addEventListener('submit', function (ev) {
              ev.preventDefault();
              var c = document.getElementById('customer'), a = document.getElementById('amount');
              fetch('/api/invoices', { method: 'POST', headers: { 'Content-Type': 'application/json' }, body: JSON.stringify({ customer: c.value, amount: a.value }) })
                .then(function (r) {
                  var err = document.getElementById('invoice-error');
                  if (r.status === 201) { err.hidden = true; c.value = ''; a.value = ''; return load(); }
                  return r.json().then(function (j) { err.textContent = j.error; err.hidden = false; });
                });
            });
            load();
            </script>
            </body>
            </html>
            """;

    static void serve(int port) throws Exception {
        String key = System.getenv().getOrDefault(PARTNER_KEY_ENV, DEFAULT_PARTNER_KEY);
        Shop shop = new Shop(port, key);
        System.out.println("training shop on " + shop.base() + "  (API " + shop.base() + "/api/health, shop " + shop.base()
                + "/shop/, back office " + shop.base() + "/backoffice/)");
        System.out.println("partner API key: from $" + PARTNER_KEY_ENV + (System.getenv(PARTNER_KEY_ENV) == null ? " (not set: using the training default)" : ""));
        System.out.println("Ctrl-C to stop");
        Thread.currentThread().join();
    }

    // =====================================================================================================
    // The runner
    // =====================================================================================================

    record Run(String config, List<String> args, int exit, int passed, int failed, List<String> absent, Map<String, List<String>> contains,
               boolean browser) {}

    record Lab(String module, Path dir, String title, String page, String status, boolean browser, String engine,
               Map<String, String> env, List<Run> runs) {}

    static final class Opts {
        String jar, cp;
        Path labs = Paths.get("sample-project", "training");
        List<String> only = new ArrayList<>();
        boolean ui, realEngines, keep;
    }

    static Opts opts(String[] a) {
        Opts o = new Opts();
        for (int i = 0; i < a.length; i++) {
            switch (a[i]) {
                case "--jar" -> o.jar = a[++i];
                case "--cp" -> o.cp = a[++i];
                case "--labs" -> o.labs = Paths.get(a[++i]);
                case "--only" -> o.only = Arrays.asList(a[++i].split(","));
                case "--ui" -> o.ui = true;
                case "--real-engines" -> o.realEngines = true;
                case "--keep" -> o.keep = true;
                default -> throw new IllegalArgumentException("unknown option " + a[i]);
            }
        }
        return o;
    }

    static int list(String[] a) throws Exception {
        Opts o = opts(a);
        for (Lab l : labs(o.labs)) {
            System.out.printf(Locale.ROOT, "%-20s %-11s %-8s %s%n", l.module, l.status, l.browser ? "browser" : "", l.title);
        }
        return 0;
    }

    static int check(String[] a) throws Exception {
        Opts o = opts(a);
        List<String> launcher = launcher(o);
        List<Lab> labs = labs(o.labs);
        if (labs.isEmpty()) {
            System.out.println("training-labs: no labs under " + o.labs);
            return 1;
        }
        String key = System.getenv().getOrDefault(PARTNER_KEY_ENV, DEFAULT_PARTNER_KEY);
        List<String> problems = new ArrayList<>();
        for (String m : o.only) {
            if (labs.stream().noneMatch(l -> l.module.equals(m))) problems.add("--only " + m + ": no such lab (java tools/training/TrainingLabs.java list)");
        }
        if (!problems.isEmpty()) {
            for (String p : problems) System.out.println("  - " + p);
            return 1;
        }
        Shop shop = new Shop(0, key);
        int ran = 0, skipped = 0, todo = 0;
        Path work = Files.createTempDirectory("gatf-training-");
        try {
            for (Lab lab : labs) {
                if (!o.only.isEmpty() && !o.only.contains(lab.module)) continue;
                if (lab.status.equals("todo-wave2")) {
                    System.out.println("TODO(wave2) " + lab.module + ": stub, not run");
                    todo++;
                    continue;
                }
                if (lab.browser && !o.ui) {
                    System.out.println("skip  " + lab.module + ": needs a browser (run with --ui)");
                    skipped++;
                    continue;
                }
                ran++;
                Outcome sol = runState(lab, "solution", shop, launcher, work, o, key);
                if (!sol.mismatches.isEmpty()) {
                    for (String m : sol.mismatches) problems.add(lab.module + "/solution: " + m);
                    System.out.println("FAIL  " + lab.module + "/solution");
                    for (String m : sol.mismatches) System.out.println("        " + m);
                    if (sol.tail != null) System.out.println(indent(sol.tail));
                } else {
                    System.out.println("ok    " + lab.module + "/solution (" + sol.executed + " of " + lab.runs.size() + " run(s))");
                }
                Outcome st = runState(lab, "start", shop, launcher, work, o, key);
                if (st.mismatches.isEmpty()) {
                    problems.add(lab.module + "/start: the start state already meets the lab's expectations, so the lab has nothing to do");
                    System.out.println("FAIL  " + lab.module + "/start is already green");
                } else {
                    System.out.println("ok    " + lab.module + "/start is not green yet (" + st.mismatches.get(0) + ")");
                }
            }
        } finally {
            shop.server.stop(0);
            if (!o.keep) deleteTree(work);
            else System.out.println("work folders kept under " + work);
        }
        System.out.println("training-labs: " + ran + " lab(s) run, " + skipped + " skipped (browser), " + todo + " TODO(wave2)"
                + (problems.isEmpty() ? ": ok" : ": " + problems.size() + " problem(s)"));
        for (String p : problems) System.out.println("  - " + p);
        return problems.isEmpty() ? 0 : 1;
    }

    /** A learner's check: their edited start/ folder must now meet every expectation of the lab. */
    static int verify(String[] a) throws Exception {
        if (a.length == 0 || a[0].startsWith("--")) {
            System.out.println("usage: java tools/training/TrainingLabs.java verify <module> [--jar gatf.jar] [--ui]");
            return 2;
        }
        String module = a[0];
        Opts o = opts(Arrays.copyOfRange(a, 1, a.length));
        Lab lab = labs(o.labs).stream().filter(l -> l.module.equals(module)).findFirst().orElse(null);
        if (lab == null) {
            System.out.println("no lab named " + module + " under " + o.labs + " (java tools/training/TrainingLabs.java list)");
            return 2;
        }
        if (lab.status.equals("todo-wave2")) {
            System.out.println(module + " is not written yet (TODO(wave2))");
            return 2;
        }
        if (lab.browser) o.ui = true;   // the learner asked for this lab: run it with their local browser
        List<String> launcher = launcher(o);
        String key = System.getenv().getOrDefault(PARTNER_KEY_ENV, DEFAULT_PARTNER_KEY);
        Shop shop = new Shop(0, key);
        Path work = Files.createTempDirectory("gatf-training-");
        try {
            Outcome mine = runState(lab, "start", shop, launcher, work, o, key);
            if (mine.mismatches.isEmpty()) {
                System.out.println("well done: " + module + " meets every check (" + mine.executed + " run(s))");
                return 0;
            }
            System.out.println("not yet: " + module);
            for (String m : mine.mismatches) System.out.println("  - " + m);
            if (mine.tail != null) System.out.println(indent(mine.tail));
            return 1;
        } finally {
            shop.server.stop(0);
            deleteTree(work);
        }
    }

    record Outcome(List<String> mismatches, String tail, int executed) {}

    static Outcome runState(Lab lab, String state, Shop shop, List<String> launcher, Path work, Opts o, String key) throws Exception {
        Path src = lab.dir.resolve(state);
        List<String> mm = new ArrayList<>();
        if (!Files.isDirectory(src)) return new Outcome(List.of("missing folder " + src), null, 0);
        Path dir = work.resolve(lab.module + "-" + state);
        deleteTree(dir);
        copyTree(src, dir);
        // the lab's shared files (data, fixtures) live next to lab.json in "shared/" and are copied into both states
        if (Files.isDirectory(lab.dir.resolve("shared"))) copyTree(lab.dir.resolve("shared"), dir);
        retarget(dir, shop.base());
        String tail = null;
        String jarOrCp = o.jar != null ? o.jar : o.cp;
        try {
            buildPlugins(dir, jarOrCp);
        } catch (Exception e) {
            return new Outcome(List.of("plugin build failed: " + e.getMessage()), null, 0);
        }
        int executed = 0;
        for (Run run : lab.runs) {
            if (run.browser && !o.ui) continue;   // a browser run inside a lab that otherwise runs headless
            executed++;
            shop.reset();
            Path cfg = dir.resolve(run.config);
            if (!Files.exists(cfg)) {
                mm.add(run.config + ": missing");
                continue;
            }
            if ("fixture".equals(lab.engine) && !o.realEngines) injectFakeEngine(dir, cfg);
            Path out = dir.resolve("out");
            deleteTree(out);
            deleteTree(dir.resolve("logs"));
            List<String> cmd = new ArrayList<>(launcher);
            cmd.add("test");
            cmd.add(run.config);
            cmd.addAll(run.args);
            ProcessBuilder pb = new ProcessBuilder(cmd).directory(dir.toFile()).redirectErrorStream(true);
            pb.environment().put(PARTNER_KEY_ENV, key);
            pb.environment().put("NO_COLOR", "1");
            pb.environment().putAll(lab.env);
            Path log = dir.resolve("run-" + executed + "-" + run.config.replaceAll("[^A-Za-z0-9.-]", "_") + ".log");
            pb.redirectOutput(log.toFile());
            Process p = pb.start();
            if (!p.waitFor(10, TimeUnit.MINUTES)) {
                p.destroyForcibly();
                mm.add(run.config + " " + run.args + ": timed out");
                continue;
            }
            int exit = p.exitValue();
            String label = run.config + (run.args.isEmpty() ? "" : " " + String.join(" ", run.args));
            int[] counts = counts(dir.resolve("out").resolve("gatf-results.json"));
            List<String> local = new ArrayList<>();
            if (exit != run.exit) local.add(label + ": exit " + exit + ", expected " + run.exit);
            if (counts == null) local.add(label + ": no out/gatf-results.json");
            else {
                if (counts[0] != run.passed) local.add(label + ": " + counts[0] + " passed, expected " + run.passed);
                if (counts[1] != run.failed) local.add(label + ": " + counts[1] + " failed, expected " + run.failed);
            }
            for (String secret : run.absent) {
                String s = secret.equals("$" + PARTNER_KEY_ENV) ? key : secret;
                List<Path> leaks = filesContaining(List.of(dir.resolve("out"), dir.resolve("logs"), log), s);
                if (!leaks.isEmpty()) local.add(label + ": " + (secret.startsWith("$") ? "the value of " + secret : "'" + secret + "'") + " leaked into " + rel(dir, leaks));
            }
            for (Map.Entry<String, List<String>> c : run.contains.entrySet()) {
                Path f = dir.resolve(c.getKey());
                String text = Files.exists(f) ? Files.readString(f, StandardCharsets.UTF_8) : null;
                if (text == null) local.add(label + ": " + c.getKey() + " is missing");
                else for (String needle : c.getValue()) if (!text.contains(needle)) local.add(label + ": " + c.getKey() + " does not contain '" + needle + "'");
            }
            if (!local.isEmpty() && tail == null) tail = tail(log, 25);
            mm.addAll(local);
            // keep each run's results apart (--keep, and the CI artifact on failure)
            if (Files.isDirectory(out)) Files.move(out, dir.resolve("out-run-" + executed));
        }
        if (executed == 0) mm.add("no run was executed");
        return new Outcome(mm, tail, executed);
    }

    /** {passed, failed} from gatf-results.json's summary, or null. Flaky tests count as passed, as in the exit code. */
    static int[] counts(Path results) throws IOException {
        if (!Files.exists(results)) return null;
        String s = Files.readString(results, StandardCharsets.UTF_8);
        Matcher sum = Pattern.compile("\"summary\"\\s*:\\s*\\{([^}]*)\\}").matcher(s);
        if (!sum.find()) return null;
        return new int[] { num(sum.group(1), "passed") + num(sum.group(1), "flaky"), num(sum.group(1), "failed") };
    }

    static int num(String obj, String key) {
        Matcher m = Pattern.compile("\"" + key + "\"\\s*:\\s*(\\d+)").matcher(obj);
        return m.find() ? Integer.parseInt(m.group(1)) : 0;
    }

    static List<String> launcher(Opts o) {
        String java = Paths.get(System.getProperty("java.home"), "bin", "java").toString();
        if (o.cp != null) return List.of(java, "-cp", o.cp, "com.gatf.generator.core.GatfTestGeneratorUtil");
        String jar = o.jar != null ? o.jar : System.getenv("GATF_JAR");
        if (jar == null) {
            File[] js = new File("alldep-jar/target").listFiles((d, n) -> n.matches("gatf-alldep-jar-.*\\.jar") && !n.matches(".*-(sources|javadoc)\\.jar"));
            if (js == null || js.length == 0) throw new IllegalStateException("no GATF jar: pass --jar <path to gatf.jar> (lib/gatf.jar in the install folder),"
                    + " set GATF_JAR, or build it (mvn -q -pl alldep-jar -am package -DskipTests)");
            Arrays.sort(js, Comparator.comparingLong(File::lastModified).reversed());
            jar = js[0].getPath();
        }
        o.jar = new File(jar).getAbsolutePath();
        return List.of(java, "-jar", o.jar);
    }

    // ---- lab.json -----------------------------------------------------------------------------------------

    static List<Lab> labs(Path root) throws IOException {
        List<Lab> out = new ArrayList<>();
        if (!Files.isDirectory(root)) return out;
        try (Stream<Path> s = Files.list(root)) {
            for (Path d : s.sorted().collect(Collectors.toList())) {
                Path lj = d.resolve("lab.json");
                if (!Files.exists(lj)) continue;
                out.add(parseLab(d, lj));
            }
        }
        return out;
    }

    @SuppressWarnings("unchecked")
    static Lab parseLab(Path dir, Path file) throws IOException {
        Map<String, Object> j = (Map<String, Object>) new Json(Files.readString(file, StandardCharsets.UTF_8)).parse();
        List<Run> runs = new ArrayList<>();
        for (Object ro : (List<Object>) j.getOrDefault("runs", List.of())) {
            Map<String, Object> r = (Map<String, Object>) ro;
            Map<String, List<String>> contains = new LinkedHashMap<>();
            for (Map.Entry<String, Object> e : ((Map<String, Object>) r.getOrDefault("contains", Map.of())).entrySet()) {
                contains.put(e.getKey(), (List<String>) e.getValue());
            }
            runs.add(new Run((String) r.get("config"), (List<String>) r.getOrDefault("args", List.of()),
                    ((Number) r.getOrDefault("exit", 0)).intValue(), ((Number) r.getOrDefault("passed", 0)).intValue(),
                    ((Number) r.getOrDefault("failed", 0)).intValue(), (List<String>) r.getOrDefault("absent", List.of()), contains,
                    ((List<Object>) r.getOrDefault("needs", List.of())).contains("browser")));
        }
        Map<String, String> env = new LinkedHashMap<>();
        for (Map.Entry<String, Object> e : ((Map<String, Object>) j.getOrDefault("env", Map.of())).entrySet()) env.put(e.getKey(), String.valueOf(e.getValue()));
        List<Object> needs = (List<Object>) j.getOrDefault("needs", List.of());
        return new Lab(dir.getFileName().toString(), dir, (String) j.getOrDefault("title", ""), (String) j.getOrDefault("page", ""),
                (String) j.getOrDefault("status", "ready"), needs.contains("browser"), (String) j.get("engine"), env, runs);
    }

    // ---- preparing a work copy ----------------------------------------------------------------------------

    /** Points every text file at the fixture: the learner's default http://127.0.0.1:8090 becomes the fixture URL. */
    static void retarget(Path dir, String base) throws IOException {
        try (Stream<Path> s = Files.walk(dir)) {
            for (Path f : s.filter(Files::isRegularFile).collect(Collectors.toList())) {
                String n = f.getFileName().toString().toLowerCase(Locale.ROOT);
                if (TEXT_EXT.stream().noneMatch(n::endsWith)) continue;
                String t = Files.readString(f, StandardCharsets.UTF_8);
                if (t.contains(LEARNER_BASE)) Files.writeString(f, t.replace(LEARNER_BASE, base), StandardCharsets.UTF_8);
            }
        }
    }

    /**
     * Load labs run against recorded engine output by default, so the SLO numbers are the same on every machine: a
     * script that prints what wperfk printed for the lab, set as wperfkPath in the JSON config.
     */
    static void injectFakeEngine(Path dir, Path cfg) throws IOException {
        Path fake = dir.resolve("fixture-wperfk.sh");
        if (!Files.exists(fake)) {
            Files.writeString(fake, "#!/bin/sh\nsleep 1\ncat <<'EOF'\n" + WPERFK_OUT + "EOF\n", StandardCharsets.UTF_8);
            if (!fake.toFile().setExecutable(true)) throw new IOException("cannot make " + fake + " executable");
        }
        String t = Files.readString(cfg, StandardCharsets.UTF_8);
        if (t.contains("\"wperfkPath\"")) return;
        int i = t.indexOf('{');
        if (i < 0) throw new IOException(cfg + " is not a JSON object");
        Files.writeString(cfg, t.substring(0, i + 1) + "\n  \"wperfkPath\": " + Shop.q(fake.toAbsolutePath().toString()) + "," + t.substring(i + 1), StandardCharsets.UTF_8);
    }

    /** What wperfk printed for 10 connections on 2 threads for 5 s against the fixture's /api/products. */
    static final String WPERFK_OUT = String.join("\n",
            "Running 5s test @ http://127.0.0.1:8090/api/products",
            "  2 threads and 10 connections",
            "  Thread Stats   Avg      Stdev     Max   +/- Stdev",
            "    Latency     1.92ms    0.71ms   21.40ms   88.10%",
            "    Req/Sec     2.61k   180.00      2.95k    74.00%",
            "  Latency Distribution",
            "     50%    1.74ms",
            "     75%    2.20ms",
            "     90%    2.81ms",
            "     99%    4.58ms",
            "  26103 requests in 5.00s, 4.12MB read",
            "Requests/sec:   5220.60",
            "Transfer/sec:    843.10KB",
            "");

    /** Compiles plugin-src/ (if any) against GATF and jars it, with its resources, into &lt;testCaseDir&gt;/plugins. */
    static void buildPlugins(Path dir, String jarOrCp) throws Exception {
        Path src = dir.resolve("plugin-src");
        if (!Files.isDirectory(src)) return;
        List<String> javas;
        try (Stream<Path> s = Files.walk(src)) {
            javas = s.filter(p -> p.toString().endsWith(".java")).map(Path::toString).collect(Collectors.toList());
        }
        Path classes = dir.resolve("plugin-classes");
        Files.createDirectories(classes);
        JavaCompiler jc = ToolProvider.getSystemJavaCompiler();
        if (jc == null) throw new IllegalStateException("no Java compiler: run with a JDK");
        List<String> args = new ArrayList<>(List.of("-proc:none", "-nowarn", "-cp", jarOrCp, "-d", classes.toString()));
        args.addAll(javas);
        ByteArrayOutputStream err = new ByteArrayOutputStream();
        int rc = jc.run(null, err, err, args.toArray(new String[0]));
        if (rc != 0) throw new IllegalStateException("javac: " + err.toString(StandardCharsets.UTF_8).lines().limit(8).collect(Collectors.joining(" | ")));
        Path plugins = dir.resolve(testCaseDir(dir)).resolve("plugins");
        Files.createDirectories(plugins);
        try (JarOutputStream jar = new JarOutputStream(Files.newOutputStream(plugins.resolve("training-plugin.jar")))) {
            for (Path root : List.of(classes, src)) {
                try (Stream<Path> s = Files.walk(root)) {
                    for (Path f : s.filter(Files::isRegularFile).sorted().collect(Collectors.toList())) {
                        if (root == src && f.toString().endsWith(".java")) continue;
                        jar.putNextEntry(new JarEntry(root.relativize(f).toString().replace('\\', '/')));
                        jar.write(Files.readAllBytes(f));
                        jar.closeEntry();
                    }
                }
            }
        }
    }

    static String testCaseDir(Path dir) throws IOException {
        Path cfg = dir.resolve("gatf-config.json");
        if (Files.exists(cfg)) {
            Matcher m = Pattern.compile("\"testCaseDir\"\\s*:\\s*\"([^\"]+)\"").matcher(Files.readString(cfg, StandardCharsets.UTF_8));
            if (m.find()) return m.group(1);
        }
        return "tests";
    }

    // ---- small helpers ------------------------------------------------------------------------------------

    static List<Path> filesContaining(List<Path> roots, String needle) throws IOException {
        List<Path> hits = new ArrayList<>();
        byte[] n = needle.getBytes(StandardCharsets.UTF_8);
        for (Path r : roots) {
            if (!Files.exists(r)) continue;
            try (Stream<Path> s = Files.walk(r)) {
                for (Path f : s.filter(Files::isRegularFile).collect(Collectors.toList())) {
                    if (indexOf(Files.readAllBytes(f), n) >= 0) hits.add(f);
                }
            }
        }
        return hits;
    }

    static int indexOf(byte[] hay, byte[] n) {
        outer:
        for (int i = 0; i <= hay.length - n.length; i++) {
            for (int k = 0; k < n.length; k++) if (hay[i + k] != n[k]) continue outer;
            return i;
        }
        return -1;
    }

    static String rel(Path base, List<Path> ps) {
        return ps.stream().map(p -> base.relativize(p).toString()).limit(5).collect(Collectors.joining(", "));
    }

    static String tail(Path log, int n) throws IOException {
        if (!Files.exists(log)) return null;
        List<String> l = Files.readAllLines(log, StandardCharsets.UTF_8).stream()
                .filter(x -> !x.startsWith("[INFO ]") && !x.startsWith("Picked up JAVA_TOOL_OPTIONS")).collect(Collectors.toList());
        return String.join("\n", l.subList(Math.max(0, l.size() - n), l.size()));
    }

    static String indent(String s) {
        return s.lines().map(x -> "          | " + x).collect(Collectors.joining("\n"));
    }

    static void copyTree(Path from, Path to) throws IOException {
        try (Stream<Path> w = Files.walk(from)) {
            for (Path p : w.collect(Collectors.toList())) {
                Path d = to.resolve(from.relativize(p).toString());
                if (Files.isDirectory(p)) Files.createDirectories(d);
                else {
                    Files.createDirectories(d.getParent());
                    Files.copy(p, d, StandardCopyOption.REPLACE_EXISTING);
                }
            }
        }
    }

    static void deleteTree(Path p) throws IOException {
        if (!Files.exists(p)) return;
        try (Stream<Path> w = Files.walk(p)) {
            for (Path x : w.sorted(Comparator.reverseOrder()).collect(Collectors.toList())) Files.deleteIfExists(x);
        }
    }

    /** A minimal JSON reader (objects, arrays, strings, numbers, booleans, null) for lab.json. */
    static final class Json {
        final String s;
        int i;

        Json(String s) {
            this.s = s;
        }

        Object parse() {
            Object v = value();
            ws();
            if (i != s.length()) throw err("trailing content");
            return v;
        }

        Object value() {
            ws();
            if (i >= s.length()) throw err("unexpected end");
            char c = s.charAt(i);
            if (c == '{') {
                i++;
                Map<String, Object> m = new LinkedHashMap<>();
                ws();
                if (peek('}')) return m;
                do {
                    ws();
                    String k = str();
                    ws();
                    expect(':');
                    m.put(k, value());
                    ws();
                } while (peek(','));
                expect('}');
                return m;
            }
            if (c == '[') {
                i++;
                List<Object> l = new ArrayList<>();
                ws();
                if (peek(']')) return l;
                do {
                    l.add(value());
                    ws();
                } while (peek(','));
                expect(']');
                return l;
            }
            if (c == '"') return str();
            if (s.startsWith("true", i)) { i += 4; return Boolean.TRUE; }
            if (s.startsWith("false", i)) { i += 5; return Boolean.FALSE; }
            if (s.startsWith("null", i)) { i += 4; return null; }
            int st = i;
            while (i < s.length() && "+-0123456789.eE".indexOf(s.charAt(i)) >= 0) i++;
            if (st == i) throw err("unexpected '" + c + "'");
            return Double.valueOf(s.substring(st, i));
        }

        String str() {
            expect('"');
            StringBuilder b = new StringBuilder();
            while (i < s.length() && s.charAt(i) != '"') {
                char c = s.charAt(i++);
                if (c == '\\') {
                    char e = s.charAt(i++);
                    switch (e) {
                        case 'n' -> b.append('\n');
                        case 't' -> b.append('\t');
                        case 'r' -> b.append('\r');
                        case 'b' -> b.append('\b');
                        case 'f' -> b.append('\f');
                        case 'u' -> { b.append((char) Integer.parseInt(s.substring(i, i + 4), 16)); i += 4; }
                        default -> b.append(e);
                    }
                } else b.append(c);
            }
            expect('"');
            return b.toString();
        }

        boolean peek(char c) {
            if (i < s.length() && s.charAt(i) == c) {
                i++;
                return true;
            }
            return false;
        }

        void expect(char c) {
            if (!peek(c)) throw err("expected '" + c + "'");
        }

        void ws() {
            while (i < s.length() && Character.isWhitespace(s.charAt(i))) i++;
        }

        IllegalArgumentException err(String m) {
            return new IllegalArgumentException("lab.json: " + m + " at offset " + i);
        }
    }

}
