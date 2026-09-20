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
package com.gatf.executor.distributed.elastic;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.net.ServerSocket;
import java.nio.file.Files;
import java.nio.file.Path;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import com.esotericsoftware.kryo.io.Input;
import com.esotericsoftware.kryo.io.Output;
import com.gatf.executor.core.GatfExecutorConfig;
import com.gatf.executor.core.WorkflowContextHandler;
import com.gatf.executor.distributed.DistributedTransport;

/** Δ196: the file-based secret / keystore on the transport, and the {@code workers} block in JSON and XML configs. */
class ElasticTransportAndConfigTest {

    @AfterEach
    void clear() {
        for (String p : new String[] {"gatf.dist.secret", "gatf.dist.secretFile", "gatf.dist.tls", "gatf.dist.keyStore",
                "gatf.dist.keyStorePasswordFile", "gatf.dist.keyStoreType", "gatf.dist.bind"}) {
            System.clearProperty(p);
        }
        DistributedTransport.setRunSecret(null);
    }

    static byte[] clientHello(int version) {
        ByteArrayOutputStream bos = new ByteArrayOutputStream();
        Output out = new Output(bos);
        DistributedTransport.clientHandshake(out, version);
        out.close();
        return bos.toByteArray();
    }

    @Test
    void aWorkerReadsTheSecretFromAFileAndAcceptsTheCoordinator(@TempDir Path tmp) throws Exception {
        Path f = tmp.resolve("secret");
        Files.writeString(f, "file-secret-abc\n");
        System.setProperty("gatf.dist.secretFile", f.toString());
        assertEquals("file-secret-abc", DistributedTransport.secret(), "first line, newline stripped");
        assertEquals("file-secret-abc", DistributedTransport.configuredSecret());
        byte[] hello = clientHello(DistributedTransport.PROTOCOL_VERSION);
        assertEquals(2, DistributedTransport.serverHandshakeVersion(new Input(new ByteArrayInputStream(hello))));

        // a coordinator with another secret is refused
        System.setProperty("gatf.dist.secretFile", Files.writeString(tmp.resolve("other"), "other-secret").toString());
        byte[] wrong = clientHello(2);
        System.setProperty("gatf.dist.secretFile", f.toString());
        assertEquals(0, DistributedTransport.serverHandshakeVersion(new Input(new ByteArrayInputStream(wrong))));
    }

    @Test
    void precedencePropertyThenFileThenRunSecret(@TempDir Path tmp) throws Exception {
        assertNull(DistributedTransport.secret());
        DistributedTransport.setRunSecret("run-secret-1");
        assertEquals("run-secret-1", DistributedTransport.secret());
        assertNull(DistributedTransport.configuredSecret());
        System.setProperty("gatf.dist.secretFile", Files.writeString(tmp.resolve("s"), "file-secret").toString());
        assertEquals("file-secret", DistributedTransport.secret(), "a configured secret wins over the run secret");
        System.setProperty("gatf.dist.secret", "prop-secret");
        assertEquals("prop-secret", DistributedTransport.secret());
        System.clearProperty("gatf.dist.secret");
        System.setProperty("gatf.dist.secretFile", tmp.resolve("missing").toString());
        assertEquals("run-secret-1", DistributedTransport.secret(), "an unreadable file is no secret");
        DistributedTransport.setRunSecret("");
        assertNull(DistributedTransport.secret());
    }

    @Test
    void tlsListenerFromAFileKeystore(@TempDir Path tmp) throws Exception {
        Path ks = tmp.resolve("w.p12");
        Process p = new ProcessBuilder(Path.of(System.getProperty("java.home"), "bin", "keytool").toString(), "-genkeypair", "-alias", "w",
                "-keyalg", "EC", "-groupname", "secp256r1", "-dname", "CN=gatf-worker", "-validity", "2", "-storetype", "PKCS12",
                "-keystore", ks.toString(), "-storepass", "ks-pass-789", "-keypass", "ks-pass-789").redirectErrorStream(true).start();
        p.getInputStream().readAllBytes();
        assertEquals(0, p.waitFor());
        System.setProperty("gatf.dist.tls", "true");
        System.setProperty("gatf.dist.bind", "127.0.0.1");
        System.setProperty("gatf.dist.keyStore", ks.toString());
        System.setProperty("gatf.dist.keyStorePasswordFile", Files.writeString(tmp.resolve("pass"), "ks-pass-789\n").toString());
        try (ServerSocket s = DistributedTransport.serverSocket(0)) {
            assertTrue(s instanceof javax.net.ssl.SSLServerSocket);
            assertTrue(s.getLocalPort() > 0);
        }
        System.setProperty("gatf.dist.keyStorePasswordFile", Files.writeString(tmp.resolve("bad"), "wrong").toString());
        IOException e = assertThrows(IOException.class, () -> DistributedTransport.serverSocket(0));
        assertFalse(e.getMessage().contains("ks-pass-789"));
    }

    @Test
    void workersBlockBindsFromJsonAndXml() throws Exception {
        GatfExecutorConfig j = WorkflowContextHandler.OM.readValue(
                "{\"workers\":{\"mode\":\"docker\",\"count\":3,\"memory\":\"1Gi\"}}", GatfExecutorConfig.class);
        assertNotNull(j.getWorkers());
        assertEquals("docker", j.getWorkers().getMode());
        assertEquals(3, j.getWorkers().getCount());
        assertEquals("1Gi", j.getWorkers().getMemory());

        GatfExecutorConfig x = WorkflowContextHandler.XOM.readValue(
                "<gatf-execute-config><workers><mode>kubernetes</mode><count>4</count><image>gatf-worker:1</image>"
                        + "<namespace>load</namespace></workers></gatf-execute-config>", GatfExecutorConfig.class);
        assertEquals("kubernetes", x.getWorkers().getMode());
        assertEquals(4, x.getWorkers().getCount());
        assertEquals("load", x.getWorkers().getNamespace());

        // absent block = absent on write, so existing configs serialize as before
        String out = WorkflowContextHandler.OM.writeValueAsString(new GatfExecutorConfig());
        assertFalse(out.contains("workers"), out);
    }
}
