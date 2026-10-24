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
package com.gatf.selenium;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.Map;

import org.junit.jupiter.api.Test;
import org.openqa.selenium.WebDriver;
import org.openqa.selenium.chrome.ChromeOptions;

import com.gatf.selenium.cdp.CdpClient;
import com.gatf.selenium.cdp.CdpClients;
import com.gatf.selenium.cdp.FakeCdpServer;
import com.sun.net.httpserver.HttpServer;

/**
 * Δ216: a device-cloud session authenticates through Selenium's ClientConfig (not URL user info), and the same
 * credentials reach the CDP websocket handshake. A fake hub (Basic auth required) advertises {@code se:cdp} on the fake
 * CDP server; every output is checked for the key, the user name and the encoded pair (CloudDriversTest.Capture).
 */
public class CloudCdpAuthTest {

    @Test
    public void clientConfigAuthReachesTheCdpHandshakeAndNeverTheOutput() throws Exception {
        try (FakeCdpServer cdp = new FakeCdpServer(); CloudDriversTest.Capture c = new CloudDriversTest.Capture()) {
            HttpServer hub = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
            hub.createContext("/", ex -> {
                ex.getRequestBody().readAllBytes();
                String out;
                int code = 200;
                if (ex.getRequestHeaders().getFirst("Authorization") == null) {
                    ex.getResponseHeaders().add("WWW-Authenticate", "Basic realm=\"hub\"");
                    code = 401;
                    out = "{\"value\":{\"error\":\"invalid argument\",\"message\":\"auth required\"}}";
                } else if (ex.getRequestMethod().equals("POST") && ex.getRequestURI().getPath().endsWith("/session")) {
                    out = "{\"value\":{\"sessionId\":\"cloud-216\",\"capabilities\":{\"browserName\":\"chrome\",\"browserVersion\":\"153\","
                            + "\"se:cdp\":\"" + cdp.uri().toString().replace("/devtools/browser/fake", "/session/cloud-216/se/cdp") + "\"}}}";
                } else {
                    code = 404;
                    out = "{\"value\":{\"error\":\"unknown command\",\"message\":\"fake hub\",\"stacktrace\":\"\"}}";
                }
                byte[] b = out.getBytes(StandardCharsets.UTF_8);
                ex.getResponseHeaders().add("Content-Type", "application/json; charset=utf-8");
                ex.sendResponseHeaders(code, b.length);
                try (OutputStream os = ex.getResponseBody()) { os.write(b); }
            });
            hub.start();
            WebDriver d = null;
            try {
                CloudDrivers.HUB_FOR_TESTS = "http://127.0.0.1:" + hub.getAddress().getPort();
                d = CloudDrivers.createIfSelected("chrome", new ChromeOptions(), null, CloudDriversTest.bs(), CloudDriversTest.env());
                assertNotNull(d);
                CdpClient client = CdpClients.get(d);
                assertNotNull(client, c.text());
                assertEquals(1, cdp.handshakes.size());
                assertEquals("Basic " + CloudDriversTest.B64, cdp.handshakes.get(0).get("authorization"));
                assertTrue(String.valueOf(CdpClients.endpoint(d)).contains("/session/cloud-216/se/cdp"));
                CloudDriversTest.assertClean("endpoint", String.valueOf(CdpClients.endpoint(d)));
                CloudDriversTest.assertClean("client", String.valueOf(client));
                // a reconnect (initBrowser's fresh) keeps the auth; the script's close forgets it
                assertNotNull(CdpClients.fresh(d));
                assertEquals("Basic " + CloudDriversTest.B64, cdp.handshakes.get(1).get("authorization"));
                CdpClients.close(d);
                Map<String, String> after = CdpClients.endpoint(d).headers;
                assertTrue(after.isEmpty(), "forgotten after close: " + after.keySet());
            } finally {
                CloudDrivers.HUB_FOR_TESTS = null;
                if (d != null) CdpClients.close(d);
                hub.stop(0);
            }
            CloudDriversTest.assertClean("console/log output", c.text());
        }
    }
}
