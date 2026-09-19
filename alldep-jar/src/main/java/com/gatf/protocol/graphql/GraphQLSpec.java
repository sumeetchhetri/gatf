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
package com.gatf.protocol.graphql;

import java.io.Serializable;
import java.util.ArrayList;
import java.util.List;

import com.fasterxml.jackson.annotation.JsonAutoDetect;
import com.fasterxml.jackson.annotation.JsonAutoDetect.Visibility;
import com.fasterxml.jackson.annotation.JsonIgnore;
import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonInclude.Include;
import com.fasterxml.jackson.annotation.JsonSetter;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.dataformat.xml.annotation.JacksonXmlCData;

/**
 * Δ164: the GraphQL request of an API test case ({@code <graphql>} in XML, {@code "graphql"} in JSON). A case with
 * this element is sent as a GraphQL POST: the body is built from {@code query}, {@code variables} and
 * {@code operationName}; the case's {@code content} is ignored. The response must carry no GraphQL {@code errors}
 * unless {@code expectErrors} is set, even with HTTP 200.
 */
@JsonAutoDetect(getterVisibility = Visibility.NONE, fieldVisibility = Visibility.ANY, isGetterVisibility = Visibility.NONE,
        setterVisibility = Visibility.NONE)
@JsonInclude(value = Include.NON_NULL)
public class GraphQLSpec implements Serializable {

    private static final long serialVersionUID = 1L;

    /** The query or mutation document, sent exactly as written: `${var}` is never resolved in it. Pass values through `variables`. Required unless `persistedQueryHash` is set. */
    @JacksonXmlCData
    private String query;

    /** Variables as a JSON object. Each string value is resolved on its own (`${var}`, like `content`) and stays a JSON string; end it with `::int`, `::float`, `::bool` or `::json` to send the resolved text as that JSON type, e.g. `"${userId}::int"`. In JSON cases this may be a JSON object or a string holding one. */
    @JacksonXmlCData
    private String variables;

    /** Operation to run when `query` holds several operations (`operationName` in the request body). */
    private String operationName;

    /** Apollo automatic persisted queries: when `true`, the first request sends only the SHA-256 hash of `query` (`extensions.persistedQuery`); if the server answers `PersistedQueryNotFound`, the request is sent once more with the query. Default `false`. */
    private Boolean persisted;

    /** A known persisted-query hash (64 hex digits) to send instead of hashing `query`; implies `persisted`. Without a `query` there is no retry. */
    private String persistedQueryHash;

    /** When `true`, the case passes only if the response has a non-empty `errors` array (a negative test). Default `false`: any GraphQL error fails the case, whatever the HTTP status. */
    private Boolean expectErrors;

    /** Texts that must each appear in at least one GraphQL error message; implies `expectErrors`. */
    private List<String> errorsContain;

    /** Assertions on `data`, one per entry: `path`, `path == value`, `path != value`, `path contains value`, `path matches regex`, `path isnull` or `path notnull`. `path` is a JSONPath relative to `data` (`user.name`, `$.users[0].id`); values accept `${var}`. */
    private List<String> dataNodes;

    /** When `true`, the top-level fields of the operation are checked against the server's schema (one introspection request per endpoint and run, cached) and unknown fields fail the case. Default `false`. */
    private Boolean schemaCheck;

    // ---------------------------------------------------------------- per-execution state (never serialized)

    /** First body to send (hash-only when persisted). */
    @JsonIgnore
    transient String firstBody;
    /** Body with the query, for the persisted-query retry. */
    @JsonIgnore
    transient String fullBody;
    /** {@code dataNodes} after `${var}` resolution. */
    @JsonIgnore
    transient List<String> resolvedDataNodes;
    /** Values of sensitive-looking variables, masked in reports. */
    @JsonIgnore
    transient List<String> sensitiveValues;
    /** Schema-check findings, filled by the send path. */
    @JsonIgnore
    transient volatile List<String> schemaFindings;
    /** True when the persisted-query retry was sent. */
    @JsonIgnore
    transient volatile boolean retried;

    public GraphQLSpec() {
    }

    /** Copy of the definition (not the per-execution state). */
    public GraphQLSpec(GraphQLSpec o) {
        this.query = o.query;
        this.variables = o.variables;
        this.operationName = o.operationName;
        this.persisted = o.persisted;
        this.persistedQueryHash = o.persistedQueryHash;
        this.expectErrors = o.expectErrors;
        this.errorsContain = o.errorsContain == null ? null : new ArrayList<String>(o.errorsContain);
        this.dataNodes = o.dataNodes == null ? null : new ArrayList<String>(o.dataNodes);
        this.schemaCheck = o.schemaCheck;
    }

    /** True when nothing is set (every field null, blank, empty or false). */
    @JsonIgnore
    public boolean isBlank() {
        return blank(query) && blank(variables) && blank(operationName) && !Boolean.TRUE.equals(persisted) && blank(persistedQueryHash)
                && !Boolean.TRUE.equals(expectErrors) && empty(errorsContain) && empty(dataNodes) && !Boolean.TRUE.equals(schemaCheck);
    }

    private static boolean blank(String s) {
        return s == null || s.trim().isEmpty();
    }

    private static boolean empty(List<String> l) {
        if (l == null) return true;
        for (String s : l) if (!blank(s)) return false;
        return true;
    }

    public String getQuery() {
        return query;
    }

    public void setQuery(String query) {
        this.query = query;
    }

    public String getVariables() {
        return variables;
    }

    public void setVariables(String variables) {
        this.variables = variables;
    }

    /** JSON cases may give {@code variables} as an object; XML gives CDATA text. Both end up as JSON text. */
    @JsonSetter("variables")
    void variablesFromJson(JsonNode n) {
        if (n == null || n.isNull()) {
            this.variables = null;
        } else if (n.isTextual()) {
            this.variables = n.asText();
        } else if (n.isObject() && n.size() == 1 && n.has("") && n.get("").isTextual()) {
            this.variables = n.get("").asText();   // XML element text read as an object
        } else {
            this.variables = n.toString();
        }
    }

    public String getOperationName() {
        return operationName;
    }

    public void setOperationName(String operationName) {
        this.operationName = operationName;
    }

    public boolean isPersisted() {
        return Boolean.TRUE.equals(persisted) || (persistedQueryHash != null && !persistedQueryHash.trim().isEmpty());
    }

    public void setPersisted(Boolean persisted) {
        this.persisted = persisted;
    }

    public String getPersistedQueryHash() {
        return persistedQueryHash;
    }

    public void setPersistedQueryHash(String persistedQueryHash) {
        this.persistedQueryHash = persistedQueryHash;
    }

    public boolean isExpectErrors() {
        return Boolean.TRUE.equals(expectErrors) || (errorsContain != null && !errorsContain.isEmpty());
    }

    public void setExpectErrors(Boolean expectErrors) {
        this.expectErrors = expectErrors;
    }

    public List<String> getErrorsContain() {
        return errorsContain;
    }

    public void setErrorsContain(List<String> errorsContain) {
        this.errorsContain = errorsContain;
    }

    public List<String> getDataNodes() {
        return dataNodes;
    }

    public void setDataNodes(List<String> dataNodes) {
        this.dataNodes = dataNodes;
    }

    public boolean isSchemaCheck() {
        return Boolean.TRUE.equals(schemaCheck);
    }

    public void setSchemaCheck(Boolean schemaCheck) {
        this.schemaCheck = schemaCheck;
    }

    @JsonIgnore
    public String getFirstBody() {
        return firstBody;
    }

    @JsonIgnore
    public String getFullBody() {
        return fullBody;
    }

    @JsonIgnore
    public boolean isRetried() {
        return retried;
    }

    @JsonIgnore
    public List<String> getSchemaFindings() {
        return schemaFindings;
    }
}
