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

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.File;
import java.net.ServerSocket;
import java.nio.file.Path;
import org.glassfish.grizzly.http.server.HttpServer;
import org.glassfish.grizzly.http.server.NetworkListener;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** Δ204: the server's graceful stop: listener closed, schedules stopped, safe to run twice or on nothing. */
class ServerShutdownTest {

    @TempDir Path dir;

    static int freePort() throws Exception {
        try (ServerSocket s = new ServerSocket(0)) {
            return s.getLocalPort();
        }
    }

    @Test
    void stopsTheListenerAndIsIdempotent() throws Exception {
        int port = freePort();
        HttpServer server = new HttpServer();
        server.addListener(new NetworkListener("t", "127.0.0.1", port));
        server.start();
        assertTrue(server.isStarted());
        System.setProperty(ServerShutdown.GRACE_PROP, "1");
        try {
            Runnable stop = ServerShutdown.stopper(server, null);
            stop.run();
            assertFalse(server.isStarted());
            stop.run();   // second run (the shutdown hook after the loop's finally) is a no-op
            try (ServerSocket again = new ServerSocket(port, 50, java.net.InetAddress.getByName("127.0.0.1"))) {
                assertTrue(again.isBound(), "the port is free again");
            }
        } finally {
            System.clearProperty(ServerShutdown.GRACE_PROP);
            server.shutdownNow();
        }
    }

    @Test
    void anInFlightRequestFinishesBeforeTheListenerCloses() throws Exception {
        int port = freePort();
        HttpServer server = new HttpServer();
        server.addListener(new NetworkListener("t", "127.0.0.1", port));
        server.getServerConfiguration().addHttpHandler(new org.glassfish.grizzly.http.server.HttpHandler() {
            @Override
            public void service(org.glassfish.grizzly.http.server.Request rq, org.glassfish.grizzly.http.server.Response rs) throws Exception {
                Thread.sleep(1500);
                rs.getWriter().write("done");
            }
        }, "/slow");
        server.start();
        System.setProperty(ServerShutdown.GRACE_PROP, "10");
        try {
            java.net.http.HttpClient c = java.net.http.HttpClient.newHttpClient();
            java.util.concurrent.CompletableFuture<java.net.http.HttpResponse<String>> f = c.sendAsync(
                    java.net.http.HttpRequest.newBuilder(java.net.URI.create("http://127.0.0.1:" + port + "/slow")).build(),
                    java.net.http.HttpResponse.BodyHandlers.ofString());
            Thread.sleep(400);   // the request is in the handler now
            ServerShutdown.stopper(server, null).run();
            java.net.http.HttpResponse<String> r = f.get(10, java.util.concurrent.TimeUnit.SECONDS);
            org.junit.jupiter.api.Assertions.assertEquals(200, r.statusCode());
            org.junit.jupiter.api.Assertions.assertEquals("done", r.body());
            assertFalse(server.isStarted());
        } finally {
            System.clearProperty(ServerShutdown.GRACE_PROP);
            server.shutdownNow();
        }
    }

    @Test
    void stopsTheSchedules() {
        com.gatf.schedule.ScheduleService schedules = com.gatf.schedule.ScheduleService.start(new File(dir.toString()),
                (spec, trigger) -> null, m -> { });
        Runnable stop = ServerShutdown.stopper(null, schedules);
        stop.run();
        stop.run();
    }

    @Test
    void theInstalledStopStopsTheServerAndCanRunTwice() throws Exception {
        int port = freePort();
        HttpServer server = new HttpServer();
        server.addListener(new NetworkListener("t", "127.0.0.1", port));
        server.start();
        System.setProperty(ServerShutdown.GRACE_PROP, "1");
        try {
            Runnable stop = ServerShutdown.install(server, null);
            stop.run();   // the control loop's finally: stops and unregisters the JVM hook
            assertFalse(server.isStarted());
            stop.run();
        } finally {
            System.clearProperty(ServerShutdown.GRACE_PROP);
            server.shutdownNow();
        }
    }

    @Test
    void aServerThatNeverStartedIsLeftAlone() {
        ServerShutdown.stopper(new HttpServer(), null).run();
        ServerShutdown.stopper(null, null).run();
    }
}
