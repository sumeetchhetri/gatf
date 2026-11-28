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
package com.gatf.imports;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Set;

import com.gatf.executor.core.TestCase;

/**
 * Single entry point for every importer, shared by the /import endpoint and {@code gatf import}.
 * API importers (jmeter, curl, postman, har, openapi) return {@link ImportResult#testCases} with kind "xml"; the caller
 * serializes them with GATF's XmlMapper. Playwright returns seleasy {@link ImportResult#content} (kind "sel").
 */
public final class Importers {

    public static final List<String> TYPES = List.of("playwright", "jmeter", "curl", "postman", "har", "openapi", "flow");

    private Importers() {}

    /**
     * @param filter optional regex: a find on the full request URL (on the test title, describe titles joined by
     *        {@code " / "}, for playwright); only matches are imported, the rest are counted in the {@code filtered} stat
     * @throws IllegalArgumentException unknown type, unreadable source, or nothing importable (Δ189: an
     *         {@link ImportException} for anything about the source itself)
     */
    public static ImportResult importSource(String type, String source, String suite, String filter) throws Exception {
        return importSource(type, source, suite, filter, null);
    }

    /** @param baseDir openapi only: the spec's folder, so relative-file {@code $ref}s resolve (null = reported) */
    public static ImportResult importSource(String type, String source, String suite, String filter, java.io.File baseDir) throws Exception {
        return importSource(type, source, suite, filter, baseDir, null);
    }

    /**
     * Δ189: as {@link #importSource(String, String, String, String, java.io.File)}, plus a Postman environment export
     * ({@code postmanEnv}, postman only) whose enabled values join (and override) the collection variables.
     */
    public static ImportResult importSource(String type, String source, String suite, String filter, java.io.File baseDir,
            String postmanEnv) throws Exception {
        String t = type == null ? "" : type.trim().toLowerCase(Locale.ROOT);
        if (!TYPES.contains(t) && !t.equals("swagger")) {
            throw new IllegalArgumentException("unknown import type '" + type + "' (expected " + String.join("|", TYPES) + ")");
        }
        if (postmanEnv != null && !t.equals("postman")) throw new IllegalArgumentException("an environment file goes with postman imports only");
        String src = source == null ? "" : source;
        return finish(t, () -> dispatch(t, src, suite, filter, baseDir, postmanEnv));
    }

    private static ImportResult dispatch(String t, String source, String suite, String filter, java.io.File baseDir,
            String postmanEnv) throws Exception {
        switch (t) {
            case "playwright":
                return new PlaywrightImporter(filter).importSource(source, suite);   // Δ240e: --filter on the test title
            case "jmeter": {
                ImportResult res = new JMeterImporter(filter).importSource(source, suite);   // Δ240e: --filter was ignored
                if (res.testCases.isEmpty()) {   // Δ189: like the other API importers, an empty result is an error
                    throw new ImportException("nothing to import: the plan has no enabled HTTP sampler"
                            + (res.unsupported.isEmpty() ? "" : " (" + res.unsupported.get(0).construct + ": " + res.unsupported.get(0).reason + ")"));
                }
                return res;
            }
            case "openapi": case "swagger":
                return new OpenApiImporter(baseDir).filter(filter).importSource(source, suite);   // Δ240e: --filter was ignored
            case FlowToLoad.TYPE:   // M17: a run's network.har → a load test of the same flow (default load settings)
                return FlowToLoad.convert(source, suite, filter, null);
            default: {               // curl | postman | har
                ImportResult res = new ImportResult();
                res.type = t;
                res.kind = "xml";
                res.fileName = safeName(suite) + ".xml";
                List<ApiRequest> reqs;
                if (t.equals("curl")) reqs = readCurl(source, res);
                else if (t.equals("postman")) {
                    PostmanImporter pi = new PostmanImporter();
                    reqs = pi.read(source, res);
                    if (postmanEnv != null) pi.environment(postmanEnv, res);
                } else reqs = new HarImporter(filter).read(source, res);
                if (!t.equals("har")) reqs = filtered(reqs, filter, res);   // Δ240: --filter was ignored for curl and postman
                ImportSecrets.scrub(reqs, res);   // Δ189: literal credentials never reach the generated file
                res.testCases = toTestCases(reqs, res);
                if (res.testCases.isEmpty()) {
                    throw new ImportException("nothing to import: no " + t + " request could be converted"
                            + (res.unsupported.isEmpty() ? "" : " (" + res.unsupported.get(0).construct + ": " + res.unsupported.get(0).reason + ")"));
                }
                return res;
            }
        }
    }

    /** Δ240: {@code --filter} for curl and postman, applied as {@link HarImporter} does (a regex find on the request URL). */
    static List<ApiRequest> filtered(List<ApiRequest> reqs, String filter, ImportResult res) {
        return filtered(reqs, filter, res, null);
    }

    /** Δ240e: as above; {@code defaultBase} (nullable) stands in front of a request without a base URL (OpenAPI's server origin). */
    static List<ApiRequest> filtered(List<ApiRequest> reqs, String filter, ImportResult res, String defaultBase) {
        java.util.regex.Pattern p = filterPattern(filter);
        if (p == null) return reqs;
        List<ApiRequest> keep = new ArrayList<ApiRequest>();
        for (ApiRequest r : reqs) {
            String u = r.fullUrl != null ? r.fullUrl : (r.baseUrl == null ? "" : r.baseUrl) + (r.url == null ? "" : r.url);
            if (defaultBase != null && r.baseUrl == null && !u.matches("(?i)^https?://.*")) u = defaultBase + u;   // Δ240e
            if (p.matcher(u).find()) keep.add(r);
        }
        if (keep.size() < reqs.size()) res.stat("filtered", reqs.size() - keep.size());
        return keep;
    }

    /** Δ240e: {@code --filter} compiled once for every importer; null for no filter. */
    static java.util.regex.Pattern filterPattern(String filter) {
        if (filter == null || filter.isBlank()) return null;
        try {
            return java.util.regex.Pattern.compile(filter);
        } catch (java.util.regex.PatternSyntaxException e) {
            throw new ImportException("--filter is not a valid regular expression: " + e.getDescription());
        }
    }

    /**
     * Δ189: runs one import and normalises how it can fail: a syntax error of the source (JSON, YAML, XML) or an
     * importer's own rejection becomes an {@link ImportException} with the location when known; any other runtime
     * exception (a bug) becomes one flagged {@code internal}. Sets {@link ImportResult#fidelity}.
     */
    static ImportResult finish(String type, java.util.concurrent.Callable<ImportResult> c) throws Exception {
        ImportResult res;
        try {
            res = c.call();
        } catch (ImportException e) {
            throw e;
        } catch (com.fasterxml.jackson.core.JsonProcessingException e) {
            com.fasterxml.jackson.core.JsonLocation l = e.getLocation();
            throw new ImportException("not valid " + (type.equals("openapi") || type.equals("swagger") ? "JSON/YAML" : "JSON") + ": "
                    + e.getOriginalMessage(), l == null || l.getLineNr() < 0 ? null : "line " + l.getLineNr() + ", column " + l.getColumnNr(), e, false);
        } catch (org.xml.sax.SAXParseException e) {
            throw new ImportException("not valid XML: " + e.getMessage(), "line " + e.getLineNumber() + ", column " + e.getColumnNumber(), e, false);
        } catch (org.xml.sax.SAXException e) {
            throw new ImportException("not valid XML: " + e.getMessage(), null, e, false);
        } catch (java.io.IOException e) {
            throw new ImportException("not readable: " + e.getMessage(), null, e, false);
        } catch (IllegalArgumentException e) {
            // a rejection raised by an importer that predates ImportException (openapi, flow): same message
            throw new ImportException(e.getMessage(), null, e, false);
        } catch (RuntimeException | StackOverflowError e) {
            // a bug in an importer: still a clean error for the caller, but flagged so the fuzz test catches it
            throw new ImportException(type + " import failed: " + e, null, e, true);
        }
        res.fidelity = res.computeFidelity();
        res.stat("fidelity", res.fidelity.summary());
        return res;
    }

    static List<ApiRequest> readCurl(String source, ImportResult res) {
        List<ApiRequest> out = new ArrayList<ApiRequest>();
        boolean insecure = false;
        for (CurlCommand.Parsed p : CurlCommand.parseAll(source)) {
            if (p.request == null) {               // not a curl command, or one without a URL
                boolean wasCurl = p.curl;
                int src = wasCurl ? res.source() : 0;
                for (ImportResult.Unsupported u : p.issues) {
                    if (wasCurl) res.skipped(src, u.location, u.construct, u.reason);
                    else res.warn(u.location, u.construct, u.reason);   // redacted by warn
                }
                continue;
            }
            insecure |= p.insecure;
            p.request.src = res.source();
            p.request.location = "line " + p.request.line;
            for (ImportResult.Unsupported u : p.issues) res.partial(p.request.src, u.location, u.construct, u.reason);   // redacted by warn
            p.request.name = p.request.upperMethod() + " " + p.request.url.replaceAll("\\?.*$", "");
            out.add(p.request);
        }
        if (insecure) {
            res.warn(null, "-k / --insecure", "per-request TLS relaxation is not carried over — the executor's HTTP client settings apply");
        }
        res.stat("format", "curl");
        res.stat("requests", out.size());
        return out;
    }

    /** ApiRequests → TestCases: unique names, sequence order; unsupported HTTP methods are reported and skipped. */
    public static List<TestCase> toTestCases(List<ApiRequest> reqs, ImportResult res) {
        List<TestCase> cases = new ArrayList<TestCase>();
        Set<String> names = new HashSet<String>();
        for (ApiRequest r : reqs) {
            String m = r.upperMethod();
            if (r.src > 0 && res.isSkipped(r.src)) continue;
            if (!ApiRequest.SUPPORTED_METHODS.contains(m)) {
                if (r.src > 0) res.skipped(r.src, r.location, m + " " + r.url, "GATF API tests support GET/POST/PUT/DELETE/PATCH only — skipped");
                else res.unsupported(r.line, m + " " + r.url, "GATF API tests support GET/POST/PUT/DELETE/PATCH only — skipped");
                continue;
            }
            TestCase tc = new TestCase();
            String base = r.name == null || r.name.isBlank() ? m + " " + r.url : r.name.trim();
            String name = base;
            for (int i = 2; !names.add(name.toLowerCase(Locale.ROOT)); i++) name = base + " (" + i + ")";
            tc.setName(name);
            if (r.description != null) tc.setDescription(r.description);
            tc.setMethod(m);
            if (r.baseUrl != null) tc.setBaseUrl(r.baseUrl);
            tc.setUrl(r.url == null || r.url.isEmpty() ? "/" : r.url);
            if (!r.headers.isEmpty()) tc.setHeaders(new LinkedHashMap<String, String>(r.headers));
            if (r.body != null && !r.body.isEmpty()) tc.setContent(r.body);
            if (r.contentFile != null) tc.setContentFile(r.contentFile);
            if (!r.formParts.isEmpty()) tc.setMultipartContent(new ArrayList<String>(r.formParts));
            if (r.expectedStatus > 0) tc.setExpectedResCode(r.expectedStatus);
            if (r.expectedContentType != null) tc.setExpectedResContentType(r.expectedContentType);
            if (!r.expectedNodes.isEmpty()) tc.setExpectedNodes(new ArrayList<String>(r.expectedNodes));
            if (!r.captures.isEmpty()) tc.setWorkflowContextParameterMap(new LinkedHashMap<String, String>(r.captures));
            if (r.contract != null) tc.setContract(r.contract);
            if (r.contractHash != null) tc.setContractHash(r.contractHash);
            if (r.graphql != null) tc.setGraphql(new com.gatf.protocol.graphql.GraphQLSpec(r.graphql));   // Δ164
            tc.setSequence(cases.size() + 1);
            cases.add(tc);
        }
        res.stat("testCases", cases.size());
        return cases;
    }

    /**
     * OA2 — OpenAPI import with contract pointers.
     * @param specRef  the spec file as the generated .xml will reference it (relative to the .xml's folder)
     * @param negative also generate negative cases (missing required parameter / wrong body type → expect 4xx)
     */
    public static ImportResult importOpenApi(String source, String suite, java.io.File baseDir, String specRef, boolean negative) throws Exception {
        return finish("openapi", () -> new OpenApiImporter(baseDir, specRef, negative).importSource(source, suite));
    }

    /** {@link #importOpenApi} for an uploaded bundle: relative-file {@code $ref}s may not leave {@code confineTo}. */
    public static ImportResult importOpenApi(String source, String suite, java.io.File baseDir, String specRef, boolean negative,
            java.io.File confineTo) throws Exception {
        return importOpenApi(source, suite, baseDir, specRef, negative, confineTo, null);
    }

    /** Δ240e: as above, with {@code gatf import --filter} (a regex find on each operation's full URL; null = all). */
    public static ImportResult importOpenApi(String source, String suite, java.io.File baseDir, String specRef, boolean negative,
            java.io.File confineTo, String filter) throws Exception {
        return finish("openapi", () -> new OpenApiImporter(baseDir, specRef, negative).confineRefsTo(confineTo).filter(filter).importSource(source, suite));
    }

    /** OA2 — operation pointer → fingerprint of already generated cases (for the drift list on re-import). */
    public static java.util.Map<String, String> contractIndex(List<TestCase> cases) {
        java.util.Map<String, String> m = new java.util.LinkedHashMap<String, String>();
        if (cases == null) return m;
        for (TestCase tc : cases) {
            if (tc.getContract() == null || tc.getContract().indexOf('#') < 0) continue;
            m.putIfAbsent(tc.getContract().substring(tc.getContract().indexOf('#') + 1), tc.getContractHash());
        }
        return m;
    }

    public static String safeName(String s) {
        if (s == null || s.trim().isEmpty()) return "imported";
        return s.trim().replaceAll("\\.(sel|xml)$", "").replaceAll("[^A-Za-z0-9_-]", "_");
    }
}
