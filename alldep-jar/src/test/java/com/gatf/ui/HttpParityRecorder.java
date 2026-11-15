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
package com.gatf.ui;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

/**
 * Δ220: the HTTP parity recorder. Builds one project fixture, sends a fixed list of requests to a GATF server wired as
 * {@code GatfConfigToolUtil.execute()} wires it (anonymous, loopback), and writes what came back in a stable text form:
 * status, the headers that matter, and the body (normalized). The same recorder ran against the Grizzly server of the
 * base build to make {@code http-parity/grizzly-goldens.txt}; {@link HttpParityTest} replays it on Jetty. Server-free:
 * plain sockets, HTTP/1.1, one connection per request.
 */
final class HttpParityRecorder {

    /** The headers compared. Date, Server, Content-Length/Transfer-Encoding (framing) and Keep-Alive are not. */
    static final String[] HEADERS = {"Content-Type", "Cache-Control", "Location", "Allow", "Content-Disposition",
            "Access-Control-Allow-Origin", "Access-Control-Allow-Methods", "Access-Control-Allow-Headers", "Vary",
            "WWW-Authenticate"};

    static final class Req {
        final String method, path, contentType;
        final byte[] body;
        final Map<String, String> headers = new LinkedHashMap<String, String>();

        Req(String method, String path, String contentType, byte[] body) {
            this.method = method;
            this.path = path;
            this.contentType = contentType;
            this.body = body;
        }

        Req h(String k, String v) {
            headers.put(k, v);
            return this;
        }

        String key() {
            return method + " " + path + (headers.isEmpty() ? "" : " " + headers);
        }
    }

    static Req get(String p) {
        return new Req("GET", p, null, null);
    }

    static Req req(String m, String p) {
        return new Req(m, p, null, null);
    }

    static Req json(String m, String p, String body) {
        return new Req(m, p, "application/json", body.getBytes(StandardCharsets.UTF_8));
    }

    static Req body(String m, String p, String ct, byte[] body) {
        return new Req(m, p, ct, body);
    }

    /** The project every recording starts from. */
    static void fixture(Path root) throws IOException {
        Path tests = Files.createDirectories(root.resolve("tests"));
        Files.createDirectories(tests.resolve("sub"));
        Path out = Files.createDirectories(root.resolve("out"));
        Files.writeString(root.resolve("gatf-config.json"), "{\"baseUrl\":\"http://127.0.0.1:9\",\"testCaseDir\":\"tests\","
                + "\"outFilesDir\":\"out\",\"enabled\":true,\"authEnabled\":false,\"soapAuthEnabled\":false,"
                + "\"loadTestingReportSamples\":3,\"loadTestingTime\":0,\"concurrentUserRampUpTime\":0}");
        Files.writeString(tests.resolve("cases.xml"), "<TestCases>\n  <TestCase>\n    <url>/things</url>\n"
                + "    <name>getThing</name>\n    <method>GET</method>\n    <expectedResCode>200</expectedResCode>\n"
                + "  </TestCase>\n</TestCases>\n");
        Files.writeString(tests.resolve("a.sel"), "open chrome\ngoto http://127.0.0.1:9/\n");
        Files.writeString(tests.resolve("sub").resolve("b.sel"), "open chrome\n");
        Files.writeString(out.resolve("hello.txt"), "report-bytes");
        Files.writeString(out.resolve("page.html"), "<html>report</html>");
        Files.writeString(out.resolve("data.json"), "{\"a\":1}");
        Files.writeString(out.resolve("noext"), "plain");
        byte[] big = new byte[3 * 1024 * 1024 + 17];
        for (int i = 0; i < big.length; i++) big[i] = (byte) (i * 31 + (i >> 11));
        Files.write(out.resolve("trace.zip"), big);
        Path tool = Files.createDirectories(root.resolve("gatf-config-tool"));
        Files.writeString(tool.resolve("README_BINARY"), "binary");
        Files.writeString(tool.resolve("README_MAVEN"), "maven");
        Files.writeString(tool.resolve("pom.xml"), "<project/>");
        Path app = Files.createDirectories(root.resolve("app"));
        Files.writeString(app.resolve("index.html"), "<html>spa</html>");
        Path assets = Files.createDirectories(app.resolve("assets"));
        Files.writeString(assets.resolve("app.js"), "console.log('gatf');");
        Files.writeString(assets.resolve("app.css"), "body{}");
        Files.writeString(assets.resolve("logo.svg"), "<svg/>");
        Files.writeString(assets.resolve("x.woff2"), "font");
    }

    static byte[] zip(String name, String content) throws IOException {
        ByteArrayOutputStream b = new ByteArrayOutputStream();
        try (ZipOutputStream z = new ZipOutputStream(b)) {
            z.putNextEntry(new ZipEntry(name));
            z.write(content.getBytes(StandardCharsets.UTF_8));
            z.closeEntry();
        }
        return b.toByteArray();
    }

    /** The requests, in order (later ones see what earlier ones changed). */
    static List<Req> requests() throws IOException {
        List<Req> l = new ArrayList<Req>();
        // root, SPA, 404/405 shapes
        l.add(get("/"));
        l.add(get("/anything/else"));
        l.add(req("POST", "/"));
        l.add(get("/app"));
        l.add(get("/app?tab=runs&x=1"));   // Δ240b: the bare-prefix redirect keeps the query
        l.add(req("HEAD", "/app"));
        l.add(req("POST", "/app"));        // Δ240b: only GET/HEAD redirect; other methods keep the 404
        l.add(get("/app/"));
        l.add(get("/app/index.html"));
        l.add(get("/app/assets/app.js"));
        l.add(get("/app/assets/app.css"));
        l.add(get("/app/assets/logo.svg"));
        l.add(get("/app/assets/x.woff2"));
        l.add(get("/app/missing.js"));
        l.add(get("/app/assets/../index.html"));
        l.add(req("POST", "/app/index.html"));
        l.add(req("DELETE", "/app/index.html"));
        l.add(req("OPTIONS", "/app/index.html"));
        l.add(get("/app/index.html?x=1"));
        // login (anonymous mode)
        l.add(req("POST", "/login?username=a&password=b"));
        l.add(get("/login"));
        // reports: downloads, 204, paths
        l.add(get("/reports/hello.txt"));
        l.add(get("/reports/page.html"));
        l.add(get("/reports/data.json"));
        l.add(get("/reports/noext"));
        l.add(get("/reports/trace.zip"));
        l.add(get("/reports/missing.txt"));
        l.add(get("/reports/gatf-results.json"));
        l.add(get("/reports?action=paths&type=api"));
        l.add(json("PUT", "/reports?action=validateTest&testcaseFileName=../x.sel", "{}"));
        l.add(json("PUT", "/reports?action=bogus&testcaseFileName=cases.xml", "{}"));
        l.add(req("DELETE", "/reports"));
        // api (read-only JSON)
        for (String p : new String[] {"/api/health", "/api/configs", "/api/config", "/api/plugins", "/api/history", "/api/reports",
                "/api/testfiles", "/api/testfile?path=cases.xml", "/api/testfile?path=sub/b.sel", "/api/testfile?path=../x",
                "/api/coverage?report=x", "/api/live?file=x.sel", "/api/nope", "/api"}) {
            l.add(get(p));
        }
        l.add(json("POST", "/api/health", "{}"));
        // configure
        l.add(get("/configure"));
        l.add(get("/configure?configType=executor"));
        l.add(get("/configure?configType=generator"));
        l.add(json("POST", "/configure?configType=nope", "{}"));
        l.add(req("DELETE", "/configure"));
        // misc
        l.add(get("/misc"));
        l.add(get("/misc?action=nope"));
        l.add(req("DELETE", "/misc"));
        // test case files
        l.add(get("/testcasefiles"));
        l.add(get("/testcasefiles?testcaseFileName=a.sel"));
        l.add(get("/testcasefiles?testcaseFileName=sub/b.sel"));
        l.add(get("/testcasefiles?testcaseFileName=nope.sel"));
        l.add(json("POST", "/testcasefiles?testcaseFileName=made.xml", "{}"));
        l.add(json("PUT", "/testcasefiles?testcaseFileName=made.xml&testcaseFileNameTo=renamed.xml", "{}"));
        l.add(req("DELETE", "/testcasefiles?testcaseFileName=renamed.xml"));
        l.add(body("POST", "/testcasefiles?upload=true&testcaseFileName=up.sel", "application/octet-stream",
                "open chrome\n".getBytes(StandardCharsets.UTF_8)));
        l.add(body("POST", "/testcasefiles?upload=true&testcaseFileName=pack.zip", "application/zip", zip("z/one.sel", "open chrome\n")));
        l.add(get("/testcasefiles?testcaseFileName=up.sel"));
        l.add(get("/testcasefiles?testcaseFileName=%C3%A9t%C3%A9.sel"));
        // test cases
        l.add(get("/testcases"));
        l.add(get("/testcases?testcaseFileName=cases.xml"));
        l.add(get("/testcases?testcaseFileName=nope.xml"));
        l.add(get("/testcases?testcaseFileName="));
        l.add(json("POST", "/testcases?testcaseFileName=cases.xml", "{\"name\":\"made\",\"url\":\"/m\",\"method\":\"GET\"}"));
        l.add(get("/testcases?testcaseFileName=cases.xml"));
        l.add(req("DELETE", "/testcases?testcaseFileName=cases.xml&tcName=made"));
        // execute / profile
        l.add(get("/execute?pluginType=executor-api"));
        l.add(req("DELETE", "/execute?pluginType=executor-api"));
        l.add(get("/execute"));
        l.add(get("/profile"));
        l.add(get("/profile?dsnames=all"));
        // import / record / crawl
        l.add(body("PUT", "/import?type=curl", "text/plain", "curl -X POST http://127.0.0.1:9/x -d '{}'".getBytes(StandardCharsets.UTF_8)));
        l.add(get("/import?type=curl"));
        l.add(json("POST", "/record?action=list", "{}"));
        l.add(get("/record?action=tid"));
        l.add(json("POST", "/record?action=steps&sessionId=missing", "{}"));
        l.add(get("/crawl?action=status&sessionId=missing"));
        l.add(get("/crawl?action=nope"));
        // schedules / trigger
        l.add(get("/schedules"));
        l.add(get("/schedules/history"));
        l.add(get("/schedules/history?limit=x"));
        l.add(json("POST", "/schedules", "{}"));
        l.add(get("/schedules/nope"));
        l.add(json("POST", "/trigger/deploy", "{}"));
        l.add(get("/trigger"));
        // data sources
        l.add(get("/datasources"));
        l.add(json("POST", "/datasources/test", "{\"name\":\"nope\"}"));
        l.add(json("POST", "/datasources/query", "{\"name\":\"nope\",\"query\":\"select 1\"}"));
        l.add(get("/datasources/nope"));
        // live load view (the stream itself is covered by GatfLoadLiveHandlerTest)
        l.add(get("/loadlive/snapshot"));
        l.add(get("/loadlive/snapshot?after=x"));
        l.add(get("/loadlive/nope"));
        l.add(req("POST", "/loadlive"));
        // project zip
        l.add(get("/projectZip"));
        // browser rules (Δ188): cross-site Origin refused, allowed preflight, bad Host
        l.add(get("/api/health").h("Origin", "http://evil.example"));
        l.add(req("OPTIONS", "/api/health").h("Origin", "http://127.0.0.1:1"));
        l.add(get("/api/health").h("Host", "evil.example"));
        l.add(get("/").h("Host", "evil.example"));
        // HEAD
        l.add(req("HEAD", "/app/index.html"));
        l.add(req("HEAD", "/api/health"));
        return l;
    }

    /** Runs every request against {@code host:port} and returns the recording. {@code root} is masked as $ROOT. */
    static String record(String host, int port, Path root) throws Exception {
        StringBuilder sb = new StringBuilder();
        for (Req r : requests()) {
            sb.append("### ").append(r.key()).append('\n');
            sb.append(render(send(host, port, r), root, port));
            sb.append('\n');
        }
        return sb.toString();
    }

    static final class Resp {
        int status;
        final Map<String, List<String>> headers = new LinkedHashMap<String, List<String>>();
        byte[] body = new byte[0];

        String header(String n) {
            List<String> v = headers.get(n.toLowerCase(Locale.ROOT));
            return v == null ? null : String.join(", ", v);
        }
    }

    static Resp send(String host, int port, Req r) throws IOException {
        try (Socket s = new Socket(host, port)) {
            s.setSoTimeout(30000);
            OutputStream o = s.getOutputStream();
            StringBuilder h = new StringBuilder();
            h.append(r.method).append(' ').append(r.path).append(" HTTP/1.1\r\n");
            if (!r.headers.containsKey("Host")) h.append("Host: ").append(host).append(':').append(port).append("\r\n");
            for (Map.Entry<String, String> e : r.headers.entrySet()) h.append(e.getKey()).append(": ").append(e.getValue()).append("\r\n");
            if (r.contentType != null) h.append("Content-Type: ").append(r.contentType).append("\r\n");
            if (r.body != null) h.append("Content-Length: ").append(r.body.length).append("\r\n");
            else if (!r.method.equals("GET") && !r.method.equals("HEAD") && !r.method.equals("OPTIONS")) h.append("Content-Length: 0\r\n");
            h.append("Connection: close\r\n\r\n");
            o.write(h.toString().getBytes(StandardCharsets.ISO_8859_1));
            if (r.body != null) o.write(r.body);
            o.flush();
            return parse(s.getInputStream(), r.method.equals("HEAD"));
        }
    }

    static Resp parse(InputStream in, boolean head) throws IOException {
        Resp rs = new Resp();
        String status = line(in);
        rs.status = Integer.parseInt(status.split(" ")[1]);
        String l;
        while (!(l = line(in)).isEmpty()) {
            int c = l.indexOf(':');
            rs.headers.computeIfAbsent(l.substring(0, c).trim().toLowerCase(Locale.ROOT), k -> new ArrayList<String>())
                    .add(l.substring(c + 1).trim());
        }
        if (head || rs.status == 204 || rs.status == 304) return rs;
        String te = rs.header("Transfer-Encoding");
        String cl = rs.header("Content-Length");
        ByteArrayOutputStream b = new ByteArrayOutputStream();
        if (te != null && te.toLowerCase(Locale.ROOT).contains("chunked")) {
            while (true) {
                String sz = line(in);
                int n = Integer.parseInt(sz.split(";")[0].trim(), 16);
                if (n == 0) {
                    while (!line(in).isEmpty()) { /* trailers */ }
                    break;
                }
                b.write(in.readNBytes(n));
                line(in);
            }
        } else if (cl != null) {
            b.write(in.readNBytes(Integer.parseInt(cl.trim())));
        } else {
            b.write(in.readAllBytes());
        }
        rs.body = b.toByteArray();
        return rs;
    }

    static String line(InputStream in) throws IOException {
        ByteArrayOutputStream b = new ByteArrayOutputStream();
        int c;
        while ((c = in.read()) >= 0) {
            if (c == '\n') break;
            if (c != '\r') b.write(c);
        }
        if (c < 0 && b.size() == 0) throw new IOException("connection closed");
        return b.toString(StandardCharsets.ISO_8859_1);
    }

    static String render(Resp rs, Path root, int port) throws Exception {
        StringBuilder sb = new StringBuilder();
        sb.append("status: ").append(rs.status).append('\n');
        for (String h : HEADERS) {
            String v = rs.header(h);
            if (v != null) sb.append(h).append(": ").append(v).append('\n');
        }
        String ct = rs.header("Content-Type");
        boolean text = ct == null || ct.startsWith("text/") || ct.contains("json") || ct.contains("xml") || ct.contains("javascript");
        if (rs.body.length == 0) {
            sb.append("body: (empty)\n");
        } else if (text && rs.body.length <= 4096) {
            sb.append("body: ").append(normalize(new String(rs.body, StandardCharsets.UTF_8), root, port)).append('\n');
        } else {
            sb.append("body: ").append(rs.body.length).append(" bytes sha256 ").append(sha(rs.body)).append('\n');
        }
        return sb.toString();
    }

    static String normalize(String s, Path root, int port) {
        String r = s;
        String abs = root.toAbsolutePath().toString();
        r = r.replace(abs.replace("\\", "\\\\"), "$ROOT").replace(abs, "$ROOT");
        r = r.replace(":" + port, ":$PORT");
        r = r.replaceAll("\\b1[6-9]\\d{11}\\b", "\\$TIME");
        r = r.replaceAll("[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}", "\\$UUID");
        r = r.replaceAll("\"(uptime|uptimeMs|freeMemory|totalMemory|maxMemory|usedMemory|heap\\w*|threads|cpus|pid|startedAt|time|lastModified|modified|mtime|size)\"\\s*:\\s*-?[0-9.]+", "\"$1\":\\$N");
        // wave-5 merge: the config echoes the JVM that runs it (21.0.13.1 where the goldens were recorded, 25 on a Mac)
        r = r.replaceAll("\"javaVersion\"\\s*:\\s*\"[^\"]*\"", "\"javaVersion\":\"\\$JAVA\"");
        r = r.replaceAll("\\s+", " ");
        return r;
    }

    static String sha(byte[] b) throws Exception {
        byte[] d = MessageDigest.getInstance("SHA-256").digest(b);
        StringBuilder sb = new StringBuilder();
        for (byte x : d) sb.append(String.format("%02x", x));
        return sb.toString();
    }
}
