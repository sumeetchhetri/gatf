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
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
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
 *     --ocr                also run the runs that need Tesseract OCR ("needs": ["ocr"]), as well as Chrome
 *     --real-engines       load labs use the real wperfk instead of the recorded fixture engine output
 *     --keep               keep the work folders (printed) for inspection
 * </pre>
 *
 * Each lab is a folder with lab.json, start/ and solution/ (see sample-project/training/README.md). The runner copies
 * a state into a temp folder, points it at the fixture (every "http://127.0.0.1:8090" becomes the fixture's URL),
 * resets the fixture, runs "gatf test" once per entry of "runs", and compares the exit code and the pass/fail counts
 * of gatf-results.json with the entry. The solution must match every run; the start state must differ in at least
 * one, so a lab is always a real exercise. A lab with "status": "stub" is listed and skipped. A run with "console"
 * (Δ206a) drives `gatf ui` instead of `gatf test`: see {@link Run}.
 */
public class TrainingLabs {

    static final String LEARNER_BASE = "http://127.0.0.1:8090";
    static final String PARTNER_KEY_ENV = "TRAINING_PARTNER_KEY";
    static final String DEFAULT_PARTNER_KEY = "partner-key-7f3a9c";
    /** Δ206a: the bearer token the shop's webhook inbox (/api/hooks/NAME) expects; the notifications lab sends it. */
    static final String HOOK_TOKEN_ENV = "TRAINING_HOOK_TOKEN";
    static final String DEFAULT_HOOK_TOKEN = "hook-token-51c2e8";
    static final List<String> TEXT_EXT = List.of(".json", ".xml", ".sel", ".props", ".properties", ".csv", ".txt", ".yml", ".yaml");

    public static void main(String[] args) throws Exception {
        String cmd = args.length > 0 ? args[0] : "help";
        switch (cmd) {
            case "serve" -> serve(args.length > 1 ? Integer.parseInt(args[1]) : 8090);
            case "check" -> System.exit(check(Arrays.copyOfRange(args, 1, args.length)));
            case "verify" -> System.exit(verify(Arrays.copyOfRange(args, 1, args.length)));
            case "list" -> System.exit(list(Arrays.copyOfRange(args, 1, args.length)));
            default -> {
                System.out.println("usage: java tools/training/TrainingLabs.java serve [port] | check [--jar j|--cp cp] [--labs dir] [--only a,b] [--ui] [--ocr] [--real-engines] [--keep]"
                        + " | verify <module> [--jar j] [--ui] [--ocr] | list");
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
        /** Δ206a: the search store at /search (indexes of documents by id); "orders" mirrors every placed order. */
        final Map<String, Map<String, Map<String, Object>>> store = new ConcurrentHashMap<>();
        /** Δ206a: the webhook inbox at /api/hooks/NAME: the bodies posted to each name, in order. */
        final Map<String, List<String>> hooks = new ConcurrentHashMap<>();
        final String hookToken = System.getenv().getOrDefault(HOOK_TOKEN_ENV, DEFAULT_HOOK_TOKEN);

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
            store.clear();
            hooks.clear();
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
            if (p.equals("/kiosk") || p.equals("/kiosk/legend/")) {
                redirect(ex, p.equals("/kiosk") ? "/kiosk/" : "/kiosk/legend");
                return;
            }
            if (p.equals("/kiosk/")) {
                send(ex, 200, "text/html; charset=utf-8", KIOSK_HTML);
                return;
            }
            if (p.equals("/kiosk/legend")) {
                send(ex, 200, "text/html; charset=utf-8", KIOSK_LEGEND_HTML);
                return;
            }
            if (p.startsWith("/kiosk/icons/") && p.endsWith(".png") && ICONS.containsKey(p.substring(13, p.length() - 4))) {
                byte[] png = ICONS.get(p.substring(13, p.length() - 4));
                ex.getResponseHeaders().add("Content-Type", "image/png");
                ex.sendResponseHeaders(200, png.length);
                try (OutputStream os = ex.getResponseBody()) {
                    os.write(png);
                }
                return;
            }
            if (p.startsWith("/search/")) {
                Search.handle(this, ex, m, p.substring("/search".length()), body);
                return;
            }
            if (p.startsWith("/api/hooks/")) {
                hook(ex, m, p.substring("/api/hooks/".length()), body);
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
                Map<String, Object> doc = new LinkedHashMap<>(o);
                doc.remove("id");
                doc.put("user", "trainee");
                store.computeIfAbsent("orders", k -> java.util.Collections.synchronizedMap(new LinkedHashMap<>())).put(id, doc);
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
                    // the search store keeps a cancelled order, as a real order history would
                    Map<String, Object> doc = store.getOrDefault("orders", Map.of()).get(id);
                    if (doc != null) doc.put("status", "cancelled");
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

        /**
         * Δ206a: the webhook inbox. POST /api/hooks/NAME with "Authorization: Bearer &lt;hook token&gt;" records the body;
         * GET /api/hooks/NAME lists what was posted. A wrong or missing token is refused with 401, like a real endpoint.
         */
        void hook(HttpExchange ex, String m, String name, String body) throws IOException {
            if (!name.matches("[A-Za-z0-9_-]{1,40}")) {
                send(ex, 404, "application/json", "{\"error\":\"not found\"}");
                return;
            }
            if (m.equals("POST")) {
                if (!("Bearer " + hookToken).equals(ex.getRequestHeaders().getFirst("Authorization"))) {
                    send(ex, 401, "application/json", "{\"error\":\"bad or missing bearer token\"}");
                    return;
                }
                hooks.computeIfAbsent(name, k -> java.util.Collections.synchronizedList(new ArrayList<>())).add(body);
                send(ex, 200, "application/json", "{\"ok\":true}");
                return;
            }
            send(ex, 200, "application/json", hooksJson(name));
        }

        /** {"count": n, "items": [posted bodies]}; a body that is not JSON is listed as a string. */
        String hooksJson(String name) {
            List<String> got;
            List<String> l = hooks.getOrDefault(name, List.of());
            synchronized (l) {
                got = new ArrayList<>(l);
            }
            StringBuilder b = new StringBuilder("{\"count\":").append(got.size()).append(",\"items\":[");
            for (int i = 0; i < got.size(); i++) {
                if (i > 0) b.append(',');
                String t = got.get(i).trim();
                boolean json;
                try {
                    new Json(t).parse();
                    json = true;
                } catch (RuntimeException e) {
                    json = false;
                }
                b.append(json ? t : q(got.get(i)));
            }
            return b.append("]}").toString();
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

    /**
     * Δ206a: the kiosk's icons, 64x64 PNGs drawn once with Java2D. The kiosk page paints them onto a canvas with
     * {@code drawImage} at their own size, so the canvas holds exactly these pixels and the legend page's
     * {@code <img>} (which {@code imgsave} saves as a template) matches them.
     */
    static final Map<String, byte[]> ICONS = icons();

    static Map<String, byte[]> icons() {
        Map<String, byte[]> m = new LinkedHashMap<>();
        for (String kind : List.of("pay", "cancel", "help")) {
            java.awt.image.BufferedImage img = new java.awt.image.BufferedImage(64, 64, java.awt.image.BufferedImage.TYPE_INT_RGB);
            java.awt.Graphics2D g = img.createGraphics();
            g.setColor(java.awt.Color.WHITE);
            g.fillRect(0, 0, 64, 64);
            g.setColor(switch (kind) { case "pay" -> new java.awt.Color(0x1b7f3b); case "cancel" -> new java.awt.Color(0xb3261e); default -> new java.awt.Color(0x1f5fbf); });
            g.fillRoundRect(0, 0, 64, 64, 24, 24);
            g.setColor(java.awt.Color.WHITE);
            g.setStroke(new java.awt.BasicStroke(8, java.awt.BasicStroke.CAP_ROUND, java.awt.BasicStroke.JOIN_ROUND));
            switch (kind) {
                case "pay" -> g.drawPolyline(new int[] { 16, 28, 48 }, new int[] { 34, 46, 20 }, 3);
                case "cancel" -> {
                    g.drawLine(20, 20, 44, 44);
                    g.drawLine(44, 20, 20, 44);
                }
                default -> {
                    g.drawArc(22, 14, 20, 20, 180, -270);
                    g.drawLine(32, 34, 32, 40);
                    g.fillRect(28, 48, 8, 8);
                }
            }
            g.dispose();
            ByteArrayOutputStream png = new ByteArrayOutputStream();
            try {
                javax.imageio.ImageIO.write(img, "png", png);
            } catch (IOException e) {
                throw new java.io.UncheckedIOException(e);
            }
            m.put(kind, png.toByteArray());
        }
        return m;
    }

    /** The kiosk: one canvas with three icon buttons, their labels and the basket total, all painted. */
    static final String KIOSK_HTML = """
            <!doctype html>
            <html lang="en">
            <head><meta charset="utf-8"><title>Self-service kiosk</title>
            <style>body{font-family:sans-serif;margin:2em}canvas{display:block;border:1px solid #ccc}</style></head>
            <body>
            <h1>Self-service kiosk</h1>
            <canvas id="screen" width="520" height="240"></canvas>
            <p id="kiosk-status" role="status">Waiting</p>
            <script>
            var ctx = document.getElementById('screen').getContext('2d');
            ctx.fillStyle = '#ffffff'; ctx.fillRect(0, 0, 520, 240);
            ctx.fillStyle = '#222222'; ctx.font = 'bold 28px sans-serif'; ctx.fillText('Total 12.50', 24, 48);
            var buttons = [ { kind: 'help', x: 40, label: 'Help' }, { kind: 'cancel', x: 220, label: 'Cancel' }, { kind: 'pay', x: 400, label: 'Pay now' } ];
            buttons.forEach(function (b) {
              var img = new Image();
              img.onload = function () { ctx.drawImage(img, b.x, 100); };
              img.src = '/kiosk/icons/' + b.kind + '.png';
              ctx.fillStyle = '#222222'; ctx.font = '22px sans-serif'; ctx.fillText(b.label, b.x - 4, 200);
            });
            var said = { pay: 'Paid 12.50', cancel: 'Cancelled', help: 'Help is on the way' };
            document.getElementById('screen').addEventListener('click', function (ev) {
              var r = ev.target.getBoundingClientRect(), x = ev.clientX - r.left, y = ev.clientY - r.top;
              buttons.forEach(function (b) {
                if (x >= b.x && x <= b.x + 64 && y >= 100 && y <= 210) document.getElementById('kiosk-status').textContent = said[b.kind];
              });
            });
            </script>
            </body>
            </html>
            """;

    /** The kiosk's legend: each icon as an image with an id, so a script can save it as a template with imgsave. */
    static final String KIOSK_LEGEND_HTML = """
            <!doctype html>
            <html lang="en">
            <head><meta charset="utf-8"><title>Kiosk icons</title>
            <style>body{font-family:sans-serif;margin:2em}figure{display:inline-block;margin:0 2em 0 0}</style></head>
            <body>
            <h1>Kiosk icons</h1>
            <figure><img id="icon-pay" src="/kiosk/icons/pay.png" width="64" height="64" alt="Pay"><figcaption>Pay</figcaption></figure>
            <figure><img id="icon-cancel" src="/kiosk/icons/cancel.png" width="64" height="64" alt="Cancel"><figcaption>Cancel</figcaption></figure>
            <figure><img id="icon-help" src="/kiosk/icons/help.png" width="64" height="64" alt="Help"><figcaption>Help</figcaption></figure>
            </body>
            </html>
            """;

    // =====================================================================================================
    // Δ206a: the search store (an Elasticsearch-style subset) for the database-testing lab
    // =====================================================================================================

    /**
     * A small in-memory document store under /search that answers the part of the Elasticsearch REST API the
     * database-testing lab uses, so GATF's {@code elasticsearch} data source can query it with no server installed:
     * {@code POST /<index>/_search} and {@code /_count} with the query DSL ({@code match_all}, {@code term},
     * {@code terms}, {@code match}, {@code range}, {@code ids}, {@code bool} with {@code filter} / {@code must} /
     * {@code must_not}), and {@code PUT|POST|GET|DELETE /<index>/_doc/<id>}. Anything else answers 400 with an
     * Elasticsearch-style error that says what the store understands. The shop mirrors every order it places into
     * the {@code orders} index and marks it {@code cancelled} when the order is deleted.
     */
    static final class Search {

        static final String UNDERSTANDS = "the training store understands match_all, term, terms, match, range, ids and bool (filter, must, must_not)";

        static void handle(Shop shop, HttpExchange ex, String m, String path, String body) throws IOException {
            String[] seg = path.replaceAll("^/+", "").split("/");
            try {
                if (seg.length == 1 && seg[0].isEmpty()) {
                    send(ex, 200, "{\"name\":\"training-shop\",\"version\":{\"number\":\"8.15.0\"},\"tagline\":\"You Know, for Search\"}");
                    return;
                }
                String index = seg[0];
                if (index.startsWith("_")) {
                    error(ex, 400, "illegal_argument_exception", index.equals("_sql") ? "the training store has no SQL: use the query DSL"
                            : "the training store does not support " + index);
                    return;
                }
                if (!index.matches("[a-z0-9][a-z0-9_-]{0,63}")) {
                    error(ex, 400, "invalid_index_name_exception", "the training store takes one index name, like orders");
                    return;
                }
                String op = seg.length > 1 ? seg[1] : "";
                Map<String, Map<String, Object>> docs = shop.store.get(index);
                switch (op) {
                    case "_search", "_count" -> {
                        if (docs == null) {
                            error(ex, 404, "index_not_found_exception", "no such index [" + index + "]");
                            return;
                        }
                        Map<String, Object> req = body.isBlank() ? Map.of() : object(new Json(body, "the request body").parse(), "the request body");
                        if (req.containsKey("aggs") || req.containsKey("aggregations")) throw new IllegalArgumentException("the training store has no aggregations");
                        Object query = req.get("query");
                        int size = req.get("size") instanceof Number n ? n.intValue() : 10;
                        List<Map.Entry<String, Map<String, Object>>> hits = new ArrayList<>();
                        synchronized (docs) {
                            for (Map.Entry<String, Map<String, Object>> e : docs.entrySet()) {
                                if (matches(query, e.getKey(), e.getValue())) hits.add(Map.entry(e.getKey(), new LinkedHashMap<>(e.getValue())));
                            }
                        }
                        if (op.equals("_count")) {
                            send(ex, 200, "{\"count\":" + hits.size() + "}");
                            return;
                        }
                        StringBuilder b = new StringBuilder("{\"took\":1,\"timed_out\":false,\"hits\":{\"total\":{\"value\":").append(hits.size())
                                .append(",\"relation\":\"eq\"},\"max_score\":1.0,\"hits\":[");
                        for (int i = 0; i < Math.min(size, hits.size()); i++) {
                            if (i > 0) b.append(',');
                            b.append("{\"_index\":").append(Shop.q(index)).append(",\"_id\":").append(Shop.q(hits.get(i).getKey()))
                                    .append(",\"_score\":1.0,\"_source\":").append(toJson(hits.get(i).getValue())).append('}');
                        }
                        send(ex, 200, b.append("]}}").toString());
                    }
                    case "_doc" -> {
                        if (seg.length != 3 || !seg[2].matches("[A-Za-z0-9_.-]{1,64}")) throw new IllegalArgumentException("use /" + index + "/_doc/<id>");
                        String id = seg[2];
                        String head = "{\"_index\":" + Shop.q(index) + ",\"_id\":" + Shop.q(id);
                        switch (m) {
                            case "PUT", "POST" -> {
                                Map<String, Object> src = object(new Json(body, "the document").parse(), "the document");
                                Map<String, Map<String, Object>> idx = shop.store.computeIfAbsent(index, k -> java.util.Collections.synchronizedMap(new LinkedHashMap<>()));
                                boolean had = idx.put(id, new LinkedHashMap<>(src)) != null;
                                send(ex, had ? 200 : 201, head + ",\"result\":\"" + (had ? "updated" : "created") + "\"}");
                            }
                            case "DELETE" -> {
                                boolean had = docs != null && docs.remove(id) != null;
                                send(ex, had ? 200 : 404, head + ",\"result\":\"" + (had ? "deleted" : "not_found") + "\"}");
                            }
                            default -> {
                                Map<String, Object> d = docs == null ? null : docs.get(id);
                                send(ex, d == null ? 404 : 200, head + ",\"found\":" + (d != null) + (d == null ? "" : ",\"_source\":" + toJson(d)) + "}");
                            }
                        }
                    }
                    case "_refresh" -> send(ex, 200, "{\"_shards\":{\"total\":1,\"successful\":1,\"failed\":0}}");
                    default -> error(ex, 400, "illegal_argument_exception", "use /" + index + "/_search, /_count or /_doc/<id>");
                }
            } catch (IllegalArgumentException e) {
                error(ex, 400, "parsing_exception", e.getMessage());
            }
        }

        @SuppressWarnings("unchecked")
        static Map<String, Object> object(Object o, String what) {
            if (!(o instanceof Map)) throw new IllegalArgumentException(what + " must be a JSON object");
            return (Map<String, Object>) o;
        }

        /** Does the document match the query DSL clause (null: match_all)? */
        @SuppressWarnings("unchecked")
        static boolean matches(Object query, String id, Map<String, Object> doc) {
            if (query == null) return true;
            Map<String, Object> q = object(query, "a query clause");
            if (q.size() != 1) throw new IllegalArgumentException("a query clause has exactly one key; " + UNDERSTANDS);
            Map.Entry<String, Object> c = q.entrySet().iterator().next();
            switch (c.getKey()) {
                case "match_all":
                    return true;
                case "term":
                case "match": {
                    Map.Entry<String, Object> f = single(c.getValue(), c.getKey());
                    Object want = f.getValue() instanceof Map<?, ?> mm ? (mm.containsKey("value") ? mm.get("value") : mm.get("query")) : f.getValue();
                    Object have = field(f.getKey(), id, doc);
                    if (c.getKey().equals("term") || !(want instanceof String) || !(have instanceof String)) return same(have, want);
                    // match on text: lower-cased words, any word in common (as Elasticsearch's standard analyzer, roughly)
                    Set<String> words = new HashSet<>(List.of(((String) have).toLowerCase(Locale.ROOT).split("\\W+")));
                    for (String w : ((String) want).toLowerCase(Locale.ROOT).split("\\W+")) if (!w.isEmpty() && words.contains(w)) return true;
                    return false;
                }
                case "terms": {
                    Map.Entry<String, Object> f = single(c.getValue(), "terms");
                    if (!(f.getValue() instanceof List)) throw new IllegalArgumentException("terms takes a list of values");
                    Object have = field(f.getKey(), id, doc);
                    for (Object v : (List<Object>) f.getValue()) if (same(have, v)) return true;
                    return false;
                }
                case "ids": {
                    Object vals = object(c.getValue(), "ids").get("values");
                    if (!(vals instanceof List)) throw new IllegalArgumentException("ids takes {\"values\": [...]}");
                    for (Object v : (List<Object>) vals) if (same(id, v)) return true;
                    return false;
                }
                case "range": {
                    Map.Entry<String, Object> f = single(c.getValue(), "range");
                    Double have = number(field(f.getKey(), id, doc));
                    if (have == null) return false;
                    for (Map.Entry<String, Object> b : object(f.getValue(), "range").entrySet()) {
                        Double lim = number(b.getValue());
                        if (lim == null) throw new IllegalArgumentException("range bounds must be numbers");
                        boolean ok = switch (b.getKey()) {
                            case "gt" -> have > lim;
                            case "gte" -> have >= lim;
                            case "lt" -> have < lim;
                            case "lte" -> have <= lim;
                            default -> throw new IllegalArgumentException("range takes gt, gte, lt and lte");
                        };
                        if (!ok) return false;
                    }
                    return true;
                }
                case "bool": {
                    for (Map.Entry<String, Object> part : object(c.getValue(), "bool").entrySet()) {
                        List<Object> clauses = part.getValue() instanceof List ? (List<Object>) part.getValue() : List.of(part.getValue());
                        for (Object cl : clauses) {
                            boolean hit = matches(cl, id, doc);
                            switch (part.getKey()) {
                                case "filter", "must" -> {
                                    if (!hit) return false;
                                }
                                case "must_not" -> {
                                    if (hit) return false;
                                }
                                default -> throw new IllegalArgumentException("bool takes filter, must and must_not");
                            }
                        }
                    }
                    return true;
                }
                default:
                    throw new IllegalArgumentException("unknown query [" + c.getKey() + "]: " + UNDERSTANDS);
            }
        }

        static Map.Entry<String, Object> single(Object o, String what) {
            Map<String, Object> m = object(o, what);
            if (m.size() != 1) throw new IllegalArgumentException(what + " takes one field");
            return m.entrySet().iterator().next();
        }

        /** A field of the document: {@code _id}, a name, or a dotted path; a {@code .keyword} suffix is ignored. */
        @SuppressWarnings("unchecked")
        static Object field(String name, String id, Map<String, Object> doc) {
            String n = name.endsWith(".keyword") ? name.substring(0, name.length() - ".keyword".length()) : name;
            if (n.equals("_id")) return id;
            Object cur = doc;
            for (String part : n.split("\\.")) {
                if (!(cur instanceof Map)) return null;
                cur = ((Map<String, Object>) cur).get(part);
            }
            return cur;
        }

        static boolean same(Object have, Object want) {
            if (have == null || want == null) return have == want;
            Double a = number(have), b = number(want);
            if (a != null && b != null) return a.doubleValue() == b.doubleValue();
            return String.valueOf(have).equals(String.valueOf(want));
        }

        static Double number(Object o) {
            if (o instanceof Number n) return n.doubleValue();
            if (o instanceof String s && s.matches("-?\\d+(\\.\\d+)?")) return Double.valueOf(s);
            return null;
        }

        static void send(HttpExchange ex, int code, String json) throws IOException {
            Shop.send(ex, code, "application/json", json);
        }

        static void error(HttpExchange ex, int code, String type, String reason) throws IOException {
            send(ex, code, "{\"error\":{\"type\":" + Shop.q(type) + ",\"reason\":" + Shop.q(reason) + "},\"status\":" + code + "}");
        }
    }

    /** JSON text for a parsed or built value: maps, lists, strings, numbers (whole numbers without ".0"), booleans, null. */
    static String toJson(Object v) {
        if (v == null) return "null";
        if (v instanceof String s) return Shop.q(s);
        if (v instanceof Boolean) return v.toString();
        if (v instanceof Double d && d == Math.rint(d) && !d.isInfinite() && Math.abs(d) < 1e15) return Long.toString(d.longValue());
        if (v instanceof Number) return v.toString();
        if (v instanceof Map<?, ?> m) {
            return m.entrySet().stream().map(e -> Shop.q(String.valueOf(e.getKey())) + ":" + toJson(e.getValue())).collect(Collectors.joining(",", "{", "}"));
        }
        if (v instanceof List<?> l) return l.stream().map(TrainingLabs::toJson).collect(Collectors.joining(",", "[", "]"));
        return Shop.q(v.toString());
    }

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

    /**
     * One run of a lab. {@code console} (Δ206a) is null for a {@code gatf test} run; {@code "execute"} runs
     * {@code files} from the web console (and with {@code watch} records the live load feed to loadlive.txt);
     * {@code "schedule"} fires the {@code schedule} with Run now and records its history (history.json) and what the
     * shop's webhook inbox received (hooks.json). A console run checks counts only when lab.json gives them.
     */
    record Run(String config, List<String> args, int exit, int passed, int failed, List<String> absent, Map<String, List<String>> contains,
               boolean browser, String console, List<String> files, String schedule, String status, boolean watch, Map<String, String> env,
               boolean counted, boolean ocr) {}

    record Lab(String module, Path dir, String title, String page, String status, boolean browser, String engine,
               Map<String, String> env, List<Run> runs) {}

    static final class Opts {
        String jar, cp;
        Path labs = Paths.get("sample-project", "training");
        List<String> only = new ArrayList<>();
        boolean ui, ocr, realEngines, keep;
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
                case "--ocr" -> o.ocr = true;
                case "--real-engines" -> o.realEngines = true;
                case "--keep" -> o.keep = true;
                default -> throw new IllegalArgumentException("unknown option " + a[i]);
            }
        }
        if (o.ocr) o.ui = true;   // the OCR runs drive Chrome too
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
                if (lab.status.equals("stub")) {
                    System.out.println("stub  " + lab.module + ": not written yet, not run");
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
        System.out.println("training-labs: " + ran + " lab(s) run, " + skipped + " skipped (browser), " + todo + " stub(s)"
                + (problems.isEmpty() ? ": ok" : ": " + problems.size() + " problem(s)"));
        for (String p : problems) System.out.println("  - " + p);
        return problems.isEmpty() ? 0 : 1;
    }

    /** A learner's check: their edited start/ folder must now meet every expectation of the lab. */
    static int verify(String[] a) throws Exception {
        if (a.length == 0 || a[0].startsWith("--")) {
            System.out.println("usage: java tools/training/TrainingLabs.java verify <module> [--jar gatf.jar] [--ui] [--ocr]");
            return 2;
        }
        String module = a[0];
        Opts o = opts(Arrays.copyOfRange(a, 1, a.length));
        Lab lab = labs(o.labs).stream().filter(l -> l.module.equals(module)).findFirst().orElse(null);
        if (lab == null) {
            System.out.println("no lab named " + module + " under " + o.labs + " (java tools/training/TrainingLabs.java list)");
            return 2;
        }
        if (lab.status.equals("stub")) {
            System.out.println(module + " is not written yet (a stub)");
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
            if (run.ocr && !o.ocr) continue;      // Δ206a: OCR needs Tesseract and its language data on the machine
            executed++;
            shop.reset();
            String cfgName = run.config != null ? run.config : "gatf-config.json";
            Path cfg = dir.resolve(cfgName);
            if (!Files.exists(cfg)) {
                mm.add(cfgName + ": missing");
                continue;
            }
            if ("fixture".equals(lab.engine) && !o.realEngines) injectFakeEngine(dir, cfg);
            Path out = dir.resolve("out");
            deleteTree(out);
            deleteTree(dir.resolve("logs"));
            for (String f : CONSOLE_FILES) Files.deleteIfExists(dir.resolve(f));
            Path log = dir.resolve("run-" + executed + "-" + cfgName.replaceAll("[^A-Za-z0-9.-]", "_") + ".log");
            List<String> local = new ArrayList<>();
            String label;
            if (run.console != null) {
                label = "console " + run.console + " " + (run.schedule != null ? run.schedule : cfgName + " " + run.files);
                local.addAll(Console.run(run, cfgName, dir, shop, launcher, env(lab, run, key, shop), log));
            } else {
                List<String> cmd = new ArrayList<>(launcher);
                cmd.add("test");
                cmd.add(cfgName);
                cmd.addAll(run.args);
                ProcessBuilder pb = new ProcessBuilder(cmd).directory(dir.toFile()).redirectErrorStream(true);
                pb.environment().putAll(env(lab, run, key, shop));
                pb.redirectOutput(log.toFile());
                Process p = pb.start();
                if (!p.waitFor(10, TimeUnit.MINUTES)) {
                    p.destroyForcibly();
                    mm.add(cfgName + " " + run.args + ": timed out");
                    continue;
                }
                int exit = p.exitValue();
                label = cfgName + (run.args.isEmpty() ? "" : " " + String.join(" ", run.args));
                if (exit != run.exit) local.add(label + ": exit " + exit + ", expected " + run.exit);
            }
            if (run.counted) {
                int[] counts = counts(dir.resolve("out").resolve("gatf-results.json"));
                if (counts == null) local.add(label + ": no out/gatf-results.json");
                else {
                    if (counts[0] != run.passed) local.add(label + ": " + counts[0] + " passed, expected " + run.passed);
                    if (counts[1] != run.failed) local.add(label + ": " + counts[1] + " failed, expected " + run.failed);
                }
            }
            for (String secret : run.absent) {
                String s = secret.startsWith("$") ? env(lab, run, key, shop).get(secret.substring(1)) : secret;
                if (s == null || s.isEmpty()) {
                    local.add("absent " + secret + ": no such variable in the run's environment");
                    continue;
                }
                List<Path> roots = new ArrayList<>(List.of(dir.resolve("out"), dir.resolve("logs"), log, dir.resolve(SCHEDULE_HISTORY)));
                for (String f : CONSOLE_FILES) roots.add(dir.resolve(f));
                List<Path> leaks = filesContaining(roots, s);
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

    /** The environment of every GATF process a run starts: the secrets the shop expects, then the lab's and the run's. */
    static Map<String, String> env(Lab lab, Run run, String key, Shop shop) {
        Map<String, String> e = new LinkedHashMap<>();
        e.put(PARTNER_KEY_ENV, key);
        e.put(HOOK_TOKEN_ENV, shop.hookToken);
        e.put("NO_COLOR", "1");
        e.putAll(lab.env);
        e.putAll(run.env);
        // OCR runs: `readimgtext` uses Tesseract's own lookup (TESSDATA_PREFIX, else ./), unlike ocr@ locators, which also
        // try the usual install folders; point it at the first of those that has English data, unless the trainee set one.
        if (run.ocr && !e.containsKey("TESSDATA_PREFIX") && System.getenv("TESSDATA_PREFIX") == null) {
            for (String d : TESSDATA_DIRS) {
                if (Files.isRegularFile(Paths.get(d, "eng.traineddata"))) {
                    e.put("TESSDATA_PREFIX", d);
                    break;
                }
            }
        }
        return e;
    }

    /** Where Tesseract's language data usually is (the same folders GATF's ocr@ locators try). */
    static final List<String> TESSDATA_DIRS = List.of("/usr/share/tesseract-ocr/5/tessdata", "/usr/share/tesseract-ocr/4.00/tessdata",
            "/usr/share/tessdata", "/usr/local/share/tessdata", "/opt/homebrew/share/tessdata", "/usr/local/share/tesseract-ocr/tessdata");

    // =====================================================================================================
    // Δ206a: console runs (the live load view and scheduled notifications happen in `gatf ui`, not `gatf test`)
    // =====================================================================================================

    /** Files a console run writes into the work folder; they are checked with "contains" and scanned for "absent". */
    static final List<String> CONSOLE_FILES = List.of("loadlive.txt", "history.json", "hooks.json");
    /** The console's whole schedule history (kept across runs, since "recover" needs the last status); scanned for "absent" too. */
    static final String SCHEDULE_HISTORY = "gatf-schedules-history.jsonl";

    static final class Console {

        /**
         * Starts {@code gatf ui} on a free loopback port in the work folder, does what the run asks (an Execute run of
         * {@code files}, optionally recording the live load feed, or Run now on a schedule), writes what it saw into
         * the work folder and stops the server. Returns the mismatches.
         */
        static List<String> run(Run run, String cfgName, Path dir, Shop shop, List<String> launcher, Map<String, String> env, Path log) throws Exception {
            List<String> mm = new ArrayList<>();
            int port;
            try (java.net.ServerSocket s = new java.net.ServerSocket(0, 1, java.net.InetAddress.getLoopbackAddress())) {
                port = s.getLocalPort();
            }
            List<String> cmd = new ArrayList<>(launcher);
            cmd.addAll(List.of("-configtool", String.valueOf(port), "127.0.0.1", dir.toAbsolutePath().toString()));
            ProcessBuilder pb = new ProcessBuilder(cmd).directory(dir.toFile()).redirectErrorStream(true);
            pb.environment().putAll(env);
            pb.redirectOutput(log.toFile());
            Process p = pb.start();
            String base = "http://127.0.0.1:" + port;
            java.net.http.HttpClient http = java.net.http.HttpClient.newBuilder().proxy(java.net.http.HttpClient.Builder.NO_PROXY)
                    .connectTimeout(java.time.Duration.ofSeconds(5)).build();
            try {
                if (!up(http, base, p)) {
                    mm.add("the console did not start on port " + port + " (see " + log.getFileName() + ")");
                    return mm;
                }
                String cfgQ = "config=" + java.net.URLEncoder.encode(cfgName, StandardCharsets.UTF_8);
                if ("execute".equals(run.console)) execute(run, cfgQ, dir, http, base, mm);
                else if ("schedule".equals(run.console)) schedule(run, dir, shop, http, base, mm);
                else mm.add("unknown console run '" + run.console + "' (execute or schedule)");
            } catch (Exception e) {
                // An unexpected answer from the console is this run's mismatch, not the end of the whole check.
                mm.add("console " + run.console + ": " + e);
            } finally {
                p.descendants().forEach(ProcessHandle::destroy);
                p.destroy();
                if (!p.waitFor(15, TimeUnit.SECONDS)) {
                    p.descendants().forEach(ProcessHandle::destroyForcibly);
                    p.destroyForcibly();
                }
            }
            return mm;
        }

        static boolean up(java.net.http.HttpClient http, String base, Process p) throws InterruptedException {
            long end = System.currentTimeMillis() + 120_000;
            while (System.currentTimeMillis() < end && p.isAlive()) {
                try {
                    http.send(req(base + "/").GET().build(), java.net.http.HttpResponse.BodyHandlers.discarding());
                    return true;
                } catch (IOException e) {
                    Thread.sleep(500);
                }
            }
            return false;
        }

        static java.net.http.HttpRequest.Builder req(String url) {
            return java.net.http.HttpRequest.newBuilder(java.net.URI.create(url)).timeout(java.time.Duration.ofSeconds(30));
        }

        static java.net.http.HttpResponse<String> call(java.net.http.HttpClient http, java.net.http.HttpRequest r) throws Exception {
            return http.send(r, java.net.http.HttpResponse.BodyHandlers.ofString());
        }

        /** Execute view: start the API run, poll it to the end; with watch, record GET /loadlive meanwhile. */
        static void execute(Run run, String cfgQ, Path dir, java.net.http.HttpClient http, String base, List<String> mm) throws Exception {
            List<String> lines = java.util.Collections.synchronizedList(new ArrayList<>());
            java.util.concurrent.CompletableFuture<java.net.http.HttpResponse<Void>> feed = null;
            if (run.watch) {
                feed = http.sendAsync(java.net.http.HttpRequest.newBuilder(java.net.URI.create(base + "/loadlive?" + cfgQ))
                        .header("Accept", "text/event-stream").GET().build(), java.net.http.HttpResponse.BodyHandlers.fromLineSubscriber(
                                new java.util.concurrent.Flow.Subscriber<String>() {
                                    public void onSubscribe(java.util.concurrent.Flow.Subscription s) { s.request(Long.MAX_VALUE); }
                                    public void onNext(String line) { lines.add(line); }
                                    public void onError(Throwable t) { }
                                    public void onComplete() { }
                                }));
                // sampling starts for cases that begin while a view is attached: wait for the hello event first
                if (!waitFor(lines, "hello", 1, 20_000)) mm.add("loadlive: no hello event within 20 s");
            }
            String url = base + "/execute?pluginType=executor-api&" + cfgQ;
            String files = run.files.stream().map(Shop::q).collect(Collectors.joining(",", "[", "]"));
            java.net.http.HttpResponse<String> r = call(http, req(url).header("Content-Type", "application/json")
                    .PUT(java.net.http.HttpRequest.BodyPublishers.ofString(files)).build());
            if (!r.body().contains("Execution Started")) {
                mm.add("execute: the run did not start: " + r.statusCode() + " " + clip(r.body()));
            } else {
                long end = System.currentTimeMillis() + 10 * 60_000;
                String body = "";
                boolean done = false;
                while (!done && System.currentTimeMillis() < end) {
                    Thread.sleep(1000);
                    body = call(http, req(url).GET().build()).body();
                    // anything but the end of the run is "still going": right after the start, a poll can answer an
                    // error before the run's context exists
                    done = body.contains("Execution completed") || body.contains("Execution failed");
                }
                if (!done) mm.add("execute: no end of the run after 10 minutes: " + clip(body));
                else if (!body.contains("Execution completed")) mm.add("execute: " + clip(body));
            }
            if (feed != null) {
                if (!waitFor(lines, "\"phase\":\"final\"", Math.max(1, run.files.size()), 20_000)) mm.add("loadlive: no final frame within 20 s of the run's end");
                feed.cancel(true);
                synchronized (lines) {
                    Files.write(dir.resolve("loadlive.txt"), lines, StandardCharsets.UTF_8);
                }
            }
        }

        static boolean waitFor(List<String> lines, String needle, int times, long ms) throws InterruptedException {
            long end = System.currentTimeMillis() + ms;
            while (System.currentTimeMillis() < end) {
                long n;
                synchronized (lines) {
                    n = lines.stream().filter(l -> l.contains(needle)).count();
                }
                if (n >= times) return true;
                Thread.sleep(200);
            }
            return false;
        }

        /** Run now on a schedule, wait for its history entry to finish, then for the notifications it sends. */
        @SuppressWarnings("unchecked")
        static void schedule(Run run, Path dir, Shop shop, java.net.http.HttpClient http, String base, List<String> mm) throws Exception {
            String id = java.net.URLEncoder.encode(run.schedule == null ? "" : run.schedule, StandardCharsets.UTF_8);
            java.net.http.HttpResponse<String> r = call(http, req(base + "/schedules/run?id=" + id).POST(java.net.http.HttpRequest.BodyPublishers.noBody()).build());
            if (r.statusCode() != 202) {
                mm.add("schedule " + run.schedule + ": Run now answered " + r.statusCode() + " " + clip(r.body()));
                return;
            }
            long end = System.currentTimeMillis() + 10 * 60_000;
            String status = null, history = "";
            while (System.currentTimeMillis() < end) {
                Thread.sleep(1000);
                history = call(http, req(base + "/schedules/history?limit=1&id=" + id).GET().build()).body();
                Object runs = ((Map<String, Object>) new Json(history, "the schedule history").parse()).get("runs");
                if (runs instanceof List<?> l && !l.isEmpty() && l.get(0) instanceof Map<?, ?> last) {
                    String st = String.valueOf(last.get("status"));
                    if (List.of("PASSED", "FAILED", "ERROR", "SKIPPED").contains(st)) {
                        status = st;
                        break;
                    }
                }
            }
            Files.writeString(dir.resolve("history.json"), history, StandardCharsets.UTF_8);
            if (status == null) {
                mm.add("schedule " + run.schedule + ": no finished run within 10 minutes");
                return;
            }
            if (run.status != null && !run.status.equals(status)) mm.add("schedule " + run.schedule + ": " + status + ", expected " + run.status);
            // notifications go out in the background after the run is recorded: give them a moment
            long until = System.currentTimeMillis() + 15_000;
            while (System.currentTimeMillis() < until && shop.hooks.values().stream().mapToInt(List::size).sum() == 0) Thread.sleep(250);
            Thread.sleep(1000);
            String hooks = shop.hooks.keySet().stream().sorted().map(n -> Shop.q(n) + ":" + shop.hooksJson(n)).collect(Collectors.joining(",", "{", "}"));
            Files.writeString(dir.resolve("hooks.json"), hooks, StandardCharsets.UTF_8);
        }

        static String clip(String s) {
            String t = s.replaceAll("\\s+", " ").trim();
            return t.length() > 200 ? t.substring(0, 200) + "..." : t;
        }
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
                    ((List<Object>) r.getOrDefault("needs", List.of())).contains("browser"),
                    (String) r.get("console"), (List<String>) r.getOrDefault("files", List.of()), (String) r.get("schedule"),
                    (String) r.get("status"), Boolean.TRUE.equals(r.get("watch")), strings((Map<String, Object>) r.getOrDefault("env", Map.of())),
                    r.get("console") == null || r.containsKey("passed") || r.containsKey("failed"),
                    ((List<Object>) r.getOrDefault("needs", List.of())).contains("ocr")));
        }
        Map<String, String> env = strings((Map<String, Object>) j.getOrDefault("env", Map.of()));
        List<Object> needs = (List<Object>) j.getOrDefault("needs", List.of());
        return new Lab(dir.getFileName().toString(), dir, (String) j.getOrDefault("title", ""), (String) j.getOrDefault("page", ""),
                (String) j.getOrDefault("status", "ready"), needs.contains("browser"), (String) j.get("engine"), env, runs);
    }

    static Map<String, String> strings(Map<String, Object> m) {
        Map<String, String> out = new LinkedHashMap<>();
        for (Map.Entry<String, Object> e : m.entrySet()) out.put(e.getKey(), String.valueOf(e.getValue()));
        return out;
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
        final String what;
        int i;

        Json(String s) {
            this(s, "lab.json");
        }

        Json(String s, String what) {
            this.s = s;
            this.what = what;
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
            return new IllegalArgumentException(what + ": " + m + " at offset " + i);
        }
    }

}
