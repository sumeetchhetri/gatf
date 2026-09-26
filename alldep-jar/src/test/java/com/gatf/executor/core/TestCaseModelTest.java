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
package com.gatf.executor.core;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import au.com.bytecode.opencsv.CSVReader;
import java.io.StringReader;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/**
 * Δ187: the API {@link TestCase} model: CSV import (positional and mapped), {@code toCSV} round
 * trip, {@code validate} (every rejection plus URL/header normalisation), the copy constructor,
 * equality and {@code toString}.
 */
class TestCaseModelTest {

    private static TestCase full() {
        TestCase t = new TestCase();
        t.setUrl("api/users");
        t.setName("createUser");
        t.setMethod("POST");
        t.setDescription("makes one");
        t.setContent("{\"a\":1}");
        t.getHeaders().put("content-type", "application/json");
        t.setExQueryPart("x=1");
        t.setExpectedResCode(201);
        t.setExpectedResContentType("application/json");
        t.setExpectedResContent("ok");
        t.getExpectedNodes().add("id");
        t.setSkipTest(false);
        t.setDetailedLog(true);
        t.setSecure(true);
        t.setSequence(3);
        t.getWorkflowContextParameterMap().put("uid", "id");
        t.setRepeatScenarioProviderName("prov");
        t.setNumberOfExecutions(2);
        t.setPreWaitMs(5L);
        t.setPostWaitMs(6L);
        t.setRelatedTestName("next");
        t.setExecuteOnCondition("$a == 1");
        t.setLogicalValidations(new ArrayList<>(List.of("$b == 2")));
        return t;
    }

    private static String[] csvParts(String line) throws Exception {
        try (CSVReader r = new CSVReader(new StringReader(line))) {
            return r.readNext();
        }
    }

    @Test
    void toCsvRoundTripsThroughTheCsvConstructor() throws Exception {
        TestCase t = full();
        String csv = t.toCSV();
        assertThat(csv).startsWith("\"api/users\",\"createUser\",\"POST\",\"makes one\",");
        TestCase back = new TestCase(csvParts(csv));
        assertThat(back.getUrl()).isEqualTo("api/users");
        assertThat(back.getName()).isEqualTo("createUser");
        assertThat(back.getMethod()).isEqualTo("POST");
        assertThat(back.getDescription()).isEqualTo("makes one");
        assertThat(back.getContent()).isEqualTo("{\"a\":1}");
        assertThat(back.getHeaders()).containsEntry("content-type", "application/json");
        assertThat(back.getExQueryPart()).isEqualTo("x=1");
        assertThat(back.getExpectedResCode()).isEqualTo(201);
        assertThat(back.getExpectedResContentType()).isEqualTo("application/json");
        assertThat(back.getExpectedNodes()).containsExactly("id");
        assertThat(back.isDetailedLog()).isTrue();
        assertThat(back.isSecure()).isTrue();
        assertThat(back.getSequence()).isEqualTo(3);
        assertThat(back.getWorkflowContextParameterMap()).containsEntry("uid", "id");
        assertThat(back.getRepeatScenarioProviderName()).isEqualTo("prov");
        assertThat(back.getNumberOfExecutions()).isEqualTo(2);
    }

    @Test
    void theDocumentedShortCsvRowParses() throws Exception {
        // docs/configuration.md "CSV (simplest; no complex bodies)"
        TestCase t = new TestCase(csvParts("jsonapi/users/1,GetUser,GET,Get a user with id = 1,,someheader:val|anotherheader:val,,200,application/json,,id,false,false,true"));
        assertThat(t.getUrl()).isEqualTo("jsonapi/users/1");
        assertThat(t.getHeaders()).containsEntry("someheader", "val").containsEntry("anotherheader", "val");
        assertThat(t.getExpectedResCode()).isEqualTo(200);
        assertThat(t.getExpectedNodes()).containsExactly("id");
        assertThat(t.isSecure()).isTrue();
        assertThat(t.isSkipTest()).isFalse();
    }

    @Test
    void mappedColumnsAreReorderedBeforeParsing() {
        Map<Integer, Integer> m = new HashMap<>();
        m.put(0, 1);   // source column 0 is the name
        m.put(1, 0);   // source column 1 is the url
        m.put(2, 2);
        m.put(3, 7);   // source column 3 is the expected status
        TestCase t = new TestCase(new String[] {"n1", "/u1", "DELETE", "204"}, m);
        assertThat(t.getName()).isEqualTo("n1");
        assertThat(t.getUrl()).isEqualTo("/u1");
        assertThat(t.getMethod()).isEqualTo("DELETE");
        assertThat(t.getExpectedResCode()).isEqualTo(204);
    }

    @Test
    void tooShortOrMissingCsvIsRejected() {
        assertThatThrownBy(() -> new TestCase(new String[] {"a", "b", "c"})).hasMessageContaining("Invalid CSV data");
        assertThatThrownBy(() -> new TestCase((String[]) null)).hasMessageContaining("Invalid CSV data");
        assertThatThrownBy(() -> new TestCase(null, new HashMap<>())).hasMessageContaining("Invalid CSV data");
    }

    private static TestCase valid() {
        TestCase t = new TestCase();
        t.setName("n");
        t.setUrl("/a");
        t.setMethod("get");
        t.setExpectedResCode(200);
        return t;
    }

    private static final Map<String, String> HEADERS = headers();

    private static Map<String, String> headers() {
        try {
            return AcceptanceTestContext.getHttpHeadersMap();
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    @Test
    void validateNormalisesHeadersQueryAndAccept() {
        TestCase t = valid();
        t.setMethod("POST");
        t.setContent("{}");
        t.getHeaders().put("content-type", "application/json");
        t.getHeaders().put("X-Custom", "1");
        t.setExpectedResContentType("application/json");
        t.setExQueryPart("q=1");
        t.validate(HEADERS, "http://h:1");
        assertThat(t.getHeaders()).containsEntry("Content-Type", "application/json").containsEntry("X-Custom", "1")
                .containsEntry("Accept", "application/json");
        assertThat(t.getUrl()).isEqualTo("/a?q=1");
        assertThat(t.getDescription()).isEmpty();

        TestCase q = valid();
        q.setUrl("/a?x=1");
        q.setExQueryPart("y=2");
        q.validate(HEADERS, "http://h:1");
        assertThat(q.getUrl()).isEqualTo("/a?x=1&y=2");

        TestCase patch = valid();
        patch.setMethod("patch");
        patch.setBaseUrl("https://own.example/v1");
        patch.validate(HEADERS, null);   // the case's own base URL is enough
    }

    @Test
    void validateRejectsEachInvalidField() {
        TestCase noName = valid();
        noName.setName(" ");
        assertThatThrownBy(() -> noName.validate(HEADERS, "http://h")).hasMessageContaining("Blank Name");

        assertThatThrownBy(() -> valid().validate(HEADERS, null)).hasMessageContaining("No Base URL");

        TestCase badBase = valid();
        badBase.setBaseUrl("not a url");
        // DELTA-187 finding T2: isValidUrl returns true for any URL the validator rejects (unless it starts with
        // host.docker.internal), so "Base URL is not valid" never fires
        badBase.validate(HEADERS, null);
        assertThat(AcceptanceTestContext.isValidUrl("not a url")).isTrue();
        assertThat(AcceptanceTestContext.isValidUrl("host.docker.internal:x")).isFalse();
        assertThat(AcceptanceTestContext.isValidUrl("host.docker.internal:8080/a")).isTrue();
        assertThat(AcceptanceTestContext.isValidUrl("http://localhost:8080/a")).isTrue();

        TestCase noMethod = valid();
        noMethod.setMethod("");
        assertThatThrownBy(() -> noMethod.validate(HEADERS, "http://h")).hasMessageContaining("Blank HTTP Method");

        TestCase badMethod = valid();
        badMethod.setMethod("FETCH");
        assertThatThrownBy(() -> badMethod.validate(HEADERS, "http://h")).hasMessageContaining("Invalid HTTP Method");

        TestCase noType = valid();
        noType.setMethod("POST");
        noType.setContent("{}");
        assertThatThrownBy(() -> noType.validate(HEADERS, "http://h")).hasMessageContaining("No Content-Type");

        TestCase badCode = valid();
        badCode.setExpectedResCode(999);
        // DELTA-187 finding T1: Status.fromStatusCode returns null (never throws), so any code passes this check
        badCode.validate(HEADERS, "http://h");

        TestCase soap = valid();
        soap.setSoapBase(true);
        assertThatThrownBy(() -> soap.validate(HEADERS, null)).hasMessageContaining("wsdlkey/operationName");

        TestCase badVar = valid();
        badVar.getWorkflowContextParameterMap().put("9lives", "id");
        assertThatThrownBy(() -> badVar.validate(HEADERS, "http://h")).hasMessageContaining("Invalid workflow variable name 9lives");

        TestCase both = valid();
        both.getRepeatScenarios().add(Map.of("a", "1"));
        both.setRepeatScenarioProviderName("p");
        assertThatThrownBy(() -> both.validate(HEADERS, "http://h")).hasMessageContaining("Only one of repeatScenarios");
    }

    @Test
    void underscoreVariableNamesAreAllowed() {
        TestCase t = valid();
        t.getWorkflowContextParameterMap().put("_tok", "id");
        t.getWorkflowContextParameterMap().put("a_1", "id");
        t.validate(HEADERS, "http://h");
    }

    @Test
    void theCopyConstructorIsADeepEnoughEqualCopy() {
        TestCase t = full();
        t.setSourcefileName("f.xml");
        t.setSimulationNumber(2);
        TestCase c = new TestCase(t);
        assertThat(c).isEqualTo(t).hasSameHashCodeAs(t);
        assertThat(c.getHeaders()).isEqualTo(t.getHeaders());
        assertThat(c.getSourcefileName()).isEqualTo("f.xml");
        assertThat(c.getIdentifier()).isEqualTo("Run-2");
        c.setName("other");
        assertThat(c).isNotEqualTo(t);
        assertThat(t).isNotEqualTo(null).isNotEqualTo("x").isEqualTo(t);
    }

    @Test
    void identifierIsTheFileForSingleRunsAndRunNForSimulations() {
        TestCase t = valid();
        t.setSourcefileName("a.xml");
        assertThat(t.getIdentifier()).isEqualTo("a.xml");
        t.setSimulationNumber(0);
        assertThat(t.getIdentifier()).isEqualTo("a.xml");
        t.setSimulationNumber(3);
        t.setIdentifierPrefix(null);
        assertThat(t.getIdentifier()).isEqualTo("Run-3");
    }

    @Test
    void toStringNamesTheMainFields() {
        String s = full().toString();
        assertThat(s).contains("createUser").contains("api/users").contains("POST").contains("expectedNodes=");
    }
}
