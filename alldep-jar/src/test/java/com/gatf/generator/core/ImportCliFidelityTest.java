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
package com.gatf.generator.core;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** Δ189 — {@code gatf import}: the fidelity line, located warnings, --env, and no credential in the output. */
class ImportCliFidelityTest {

    private ByteArrayOutputStream out, err;

    private int run(Path cwd, String... args) throws Exception {
        out = new ByteArrayOutputStream();
        err = new ByteArrayOutputStream();
        return ImportCli.run(args, cwd.toFile(), new PrintStream(out, true, "UTF-8"), new PrintStream(err, true, "UTF-8"));
    }

    private static void copy(String res, Path to) throws Exception {
        try (InputStream in = ImportCliFidelityTest.class.getResourceAsStream("/imports/" + res)) {
            Files.write(to, in.readAllBytes());
        }
    }

    @Test
    void postmanWithEnvironment(@TempDir Path dir) throws Exception {
        copy("corpus/postman/shop-v21.postman_collection.json", dir.resolve("shop.json"));
        copy("corpus/postman/shop.postman_environment.json", dir.resolve("staging.json"));
        assertEquals(0, run(dir, "postman", "shop.json", "--env", "staging.json"), err.toString("UTF-8"));
        String o = out.toString("UTF-8");
        assertTrue(o.contains("  fidelity: 10 requests: 3 converted, 5 partial, 2 skipped"), o);
        assertTrue(o.contains("baseUrl=https://staging.shop.example.test"), o);               // environment wins
        assertTrue(o.contains("   ! item[0].item[0].event[0].script.exec[9]: Auth / Login test script"), o);
        assertTrue(o.contains("   x item[2].item[5]: Orders / Placeholder without request"), o);
        String xml = new String(Files.readAllBytes(dir.resolve("shop.xml")), StandardCharsets.UTF_8);
        for (String s : new String[] { o, err.toString("UTF-8"), xml }) {
            assertFalse(s.matches("(?s).*corpus-[a-z0-9]+-[A-Z]{4}\\d{4}.*"), s);
        }
    }

    @Test
    void envOnlyForPostmanAndMustExist(@TempDir Path dir) throws Exception {
        Files.writeString(dir.resolve("c.txt"), "curl https://h.example.test/a");
        Files.writeString(dir.resolve("p.json"), "{\"item\":[{\"name\":\"a\",\"request\":\"https://h.example.test/a\"}]}");
        assertEquals(1, run(dir, "postman", "p.json", "--env", "missing.json"));
        assertTrue(err.toString("UTF-8").contains("environment file not found"));
        assertEquals(1, run(dir, "openapi", "p.json", "--env", "p.json"));
        assertTrue(err.toString("UTF-8").contains("postman imports only"));
        Files.writeString(dir.resolve("e.json"), "{\"values\":[]}");
        assertEquals(1, run(dir, "curl", "c.txt", "--env", "e.json"));
        assertTrue(err.toString("UTF-8").contains("postman imports only"));
    }

    @Test
    void secretVariablesAreMaskedWhenPrinted(@TempDir Path dir) throws Exception {
        // a JMeter user-defined variable named like a secret but holding a template stays, a literal one is emptied;
        // either way nothing secret-looking is printed
        Files.writeString(dir.resolve("p.jmx"), "<jmeterTestPlan><hashTree><TestPlan testname=\"p\">"
                + "<elementProp name=\"TestPlan.user_defined_variables\" elementType=\"Arguments\"><collectionProp name=\"Arguments.arguments\">"
                + "<elementProp name=\"t\" elementType=\"Argument\"><stringProp name=\"Argument.name\">token</stringProp><stringProp name=\"Argument.value\">${tokVar}</stringProp></elementProp>"
                + "</collectionProp></elementProp></TestPlan><hashTree>"
                + "<HTTPSamplerProxy testname=\"s\"><stringProp name=\"HTTPSampler.path\">https://h.example.test/a</stringProp></HTTPSamplerProxy><hashTree/>"
                + "</hashTree></hashTree></jmeterTestPlan>");
        assertEquals(0, run(dir, "jmeter", "p.jmx"), err.toString("UTF-8"));
        String o = out.toString("UTF-8");
        assertTrue(o.contains("token=****"), o);
        assertTrue(o.contains("fidelity: 1 request: 1 converted"), o);
    }
}
