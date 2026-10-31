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
package com.gatf.ui.http;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Test;

/** Δ220: the pure parts of the GATF HTTP seam (no server). */
class HttpSeamTest {

    static final GatfHttpHandler A = (rq, rs) -> { };
    static final GatfHttpHandler B = (rq, rs) -> { };
    static final GatfHttpHandler ROOT = (rq, rs) -> { };

    @Test
    void routesUseTheLongestPrefixOnASegmentBoundaryAndFallBackToRoot() {
        GatfRoutes r = new GatfRoutes();
        assertNull(r.match("/x"), "nothing registered");
        r.add("/api", A);
        r.add("/api/v2/", B);
        assertSame(A, r.match("/api").handler);
        assertEquals("/api", r.match("/api").contextPath);
        assertSame(A, r.match("/api/").handler);
        assertSame(A, r.match("/api/health").handler);
        assertSame(B, r.match("/api/v2").handler);
        assertSame(B, r.match("/api/v2/x/y").handler);
        assertEquals("/api/v2", r.match("/api/v2/x").contextPath);
        assertNull(r.match("/apix"), "not a segment boundary, and no root");
        r.add("/", ROOT);
        assertSame(ROOT, r.match("/apix").handler);
        assertEquals("", r.match("/apix").contextPath);
        assertSame(ROOT, r.match("/").handler);
        assertSame(ROOT, r.match("").handler);
        assertSame(ROOT, r.match(null).handler);
        r.add("", A);   // "" is the root too: replaced
        assertSame(A, r.match("/zzz").handler);
        assertEquals(3, r.snapshot().size());
        assertSame(B, r.remove("api/v2"));
        assertSame(A, r.match("/api/v2/x").handler);
        assertThrows(NullPointerException.class, () -> r.add("/n", null));
        assertThrows(UnsupportedOperationException.class, () -> r.snapshot().clear());
    }

    @Test
    void normalizeAddsTheLeadingAndDropsTrailingSlashes() {
        assertEquals("", GatfRoutes.normalize(null));
        assertEquals("", GatfRoutes.normalize("/"));
        assertEquals("", GatfRoutes.normalize("//"));
        assertEquals("/a", GatfRoutes.normalize("a/"));
        assertEquals("/a/b", GatfRoutes.normalize(" /a/b// "));
    }

    @Test
    void formDecoderDecodesUtf8PlusAndKeepsBadEscapes() {
        Map<String, List<String>> m = FormDecoder.parse("a=1&b=x+y&c=%C3%A9t%C3%A9&a=2&flag&=nokey&d=%zz&e=%4&&f=", StandardCharsets.UTF_8);
        assertEquals(List.of("1", "2"), m.get("a"));
        assertEquals(List.of("x y"), m.get("b"));
        assertEquals(List.of("été"), m.get("c"));
        assertEquals(List.of(""), m.get("flag"));
        assertEquals(List.of("%zz"), m.get("d"));
        assertEquals(List.of("%4"), m.get("e"));
        assertEquals(List.of(""), m.get("f"));
        assertFalse(m.containsKey(""));
        assertTrue(FormDecoder.parse(null, StandardCharsets.UTF_8).isEmpty());
        assertTrue(FormDecoder.parse("", StandardCharsets.UTF_8).isEmpty());
        assertEquals("a+b c", FormDecoder.decodePath("a+b%20c", StandardCharsets.UTF_8));
        assertEquals("/plain", FormDecoder.decodePath("/plain", StandardCharsets.UTF_8));
        assertNull(FormDecoder.decodePath(null, StandardCharsets.UTF_8));
    }

    @Test
    void methodAndStatusCompareByValue() {
        assertEquals(Method.POST, Method.valueOf("post"));
        assertSame(Method.GET, Method.valueOf(" GET "));
        assertEquals("PROPFIND", Method.valueOf("propfind").toString());
        assertEquals(Method.valueOf("PROPFIND"), Method.valueOf("PROPFIND"));
        assertEquals(Method.valueOf("PROPFIND").hashCode(), Method.valueOf("PROPFIND").hashCode());
        assertNotEquals(Method.GET, Method.POST);
        assertFalse(Method.GET.equals("GET"));
        assertEquals("DELETE", Method.DELETE.getMethodString());
        assertEquals(405, HttpStatus.METHOD_NOT_ALLOWED_405.getStatusCode());
        assertSame(HttpStatus.NOT_FOUND_404, HttpStatus.getHttpStatus(404));
        assertEquals(418, HttpStatus.getHttpStatus(418).getStatusCode());
        assertEquals("", HttpStatus.getHttpStatus(418).getReasonPhrase());
        assertEquals(HttpStatus.getHttpStatus(418), HttpStatus.getHttpStatus(418));
        assertEquals(418, HttpStatus.getHttpStatus(418).hashCode());
        assertEquals("200 OK", HttpStatus.OK_200.toString());
        assertThrows(NullPointerException.class, () -> Method.valueOf(null));
    }

    @Test
    void mimeTypesAreTheOldTable() {
        assertEquals("text/html", MimeTypes.forPath("/a/index.html"));
        assertEquals("text/javascript", MimeTypes.forPath("app.js"));
        assertEquals("text/css", MimeTypes.forPath("x.css"));
        assertEquals("image/svg+xml", MimeTypes.forPath("logo.svg"));
        assertEquals("application/zip", MimeTypes.forPath("trace.zip"));
        assertEquals("text/plain", MimeTypes.forPath("data.json"), "unknown extensions were text/plain");
        assertEquals("text/plain", MimeTypes.forPath("x.woff2"));
        assertEquals("text/html", MimeTypes.forPath("noext"));
        assertEquals("text/html", MimeTypes.forPath(".hidden"), "a leading dot is not an extension");
    }

    @Test
    void errorPageHasNoDetail() throws Exception {
        String p = new String(ErrorPage.html(500), StandardCharsets.ISO_8859_1);
        assertEquals("<html><head><title>500 Internal Server Error</title></head><body><h1>500 Internal Server Error</h1></body></html>", p);
        assertEquals("<html><head><title>418</title></head><body><h1>418</h1></body></html>", new String(ErrorPage.html(418), StandardCharsets.ISO_8859_1));
    }

    static final class Net extends ByteArrayOutputStream {
        int flushes;
        boolean closed;

        @Override
        public void flush() {
            flushes++;
        }

        @Override
        public void close() {
            closed = true;
        }
    }

    @Test
    void commitBufferHoldsSmallBodiesUntilCloseWithTheExactLength() throws Exception {
        Net net = new Net();
        List<String> commits = new ArrayList<String>();
        CommitBuffer b = new CommitBuffer(10, (complete, len) -> commits.add(complete + ":" + len), net);
        b.write("hello".getBytes(StandardCharsets.US_ASCII));
        b.write('!');
        assertFalse(b.isCommitted());
        assertEquals(6, b.buffered());
        assertEquals(0, net.size(), "nothing on the wire before close");
        b.close();
        assertEquals(List.of("true:6"), commits);
        assertEquals("hello!", net.toString(StandardCharsets.US_ASCII));
        assertTrue(net.closed);
        b.close();   // idempotent
        assertEquals(1, commits.size());
        assertThrows(IOException.class, () -> b.write(1));
        assertThrows(IOException.class, b::flush);
    }

    @Test
    void commitBufferStreamsPastTheLimitOrOnFlush() throws Exception {
        Net net = new Net();
        List<String> commits = new ArrayList<String>();
        CommitBuffer b = new CommitBuffer(4, (complete, len) -> commits.add(complete + ":" + len), net);
        b.write("abc".getBytes(StandardCharsets.US_ASCII));
        b.write("defg".getBytes(StandardCharsets.US_ASCII));   // passes the limit: commit, then write through
        assertTrue(b.isCommitted());
        assertEquals(List.of("false:3"), commits);
        assertEquals("abcdefg", net.toString(StandardCharsets.US_ASCII));
        assertEquals(0, b.buffered());
        b.reset();   // no effect once committed
        b.write("h".getBytes(StandardCharsets.US_ASCII));
        b.close();
        assertEquals("abcdefgh", net.toString(StandardCharsets.US_ASCII));
        assertEquals(1, commits.size());

        Net net2 = new Net();
        List<String> c2 = new ArrayList<String>();
        CommitBuffer f = new CommitBuffer(1024, (complete, len) -> c2.add(complete + ":" + len), net2);
        f.write("data: x\n\n".getBytes(StandardCharsets.US_ASCII));
        f.flush();   // an event stream: commit and push now
        assertEquals(List.of("false:9"), c2);
        assertEquals(1, net2.flushes);
        assertArrayEquals("data: x\n\n".getBytes(StandardCharsets.US_ASCII), net2.toByteArray());
    }

    @Test
    void commitBufferResetDropsTheBodyBeforeCommit() throws Exception {
        Net net = new Net();
        CommitBuffer b = new CommitBuffer(100, (complete, len) -> { }, net);
        b.write("partial".getBytes(StandardCharsets.US_ASCII));
        b.reset();
        b.write("error".getBytes(StandardCharsets.US_ASCII));
        b.close();
        assertEquals("error", net.toString(StandardCharsets.US_ASCII));
    }

    @Test
    void serverOptionsMaskTheKeystorePassword() {
        GatfServerOptions plain = GatfServerOptions.of("127.0.0.1", 9080);
        assertFalse(plain.tls());
        assertSame(plain, plain.withTls(" ", "x".toCharArray(), null));
        assertEquals("http://127.0.0.1:9080", plain.toString());
        char[] pw = "s3cr3t-Pass".toCharArray();
        GatfServerOptions tls = plain.withTls("/k/ui.p12", pw, null);
        assertTrue(tls.tls());
        assertEquals("PKCS12", tls.keystoreType);
        assertEquals("JKS", plain.withTls("/k/ui.JKS", pw, "").keystoreType);
        assertEquals("BKS", plain.withTls("/k/ui.ks", pw, "BKS").keystoreType);
        assertFalse(tls.toString().contains("s3cr3t"), tls.toString());
        assertTrue(tls.toString().contains("****"));
        pw[0] = 'X';
        assertEquals('s', tls.keystorePassword()[0], "the options keep their own copy");
        assertEquals(0, plain.withTls("/k/a.p12", null, null).keystorePassword().length);
        assertNull(plain.keystorePassword());
    }

    @Test
    void fakeRequestDecodesLikeTheServer() throws Exception {
        FakeRequest r = new FakeRequest("post", "/a%20b?x=%C3%A9&y").header("Content-Type", "text/plain").body("hi");
        assertEquals(Method.POST, r.getMethod());
        assertEquals("/a%20b", r.getRequestURI());
        assertEquals("/a b", r.getDecodedRequestURI());
        assertEquals("é", r.getParameter("x"));
        assertEquals("", r.getParameter("y"));
        assertEquals("text/plain", r.getContentType());
        assertEquals(2, r.getContentLength());
        assertEquals("hi", new String(r.getInputStream().readAllBytes(), StandardCharsets.UTF_8));
    }
}
