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
import java.util.Map;
import java.util.Set;

import javax.xml.parsers.DocumentBuilder;
import javax.xml.parsers.DocumentBuilderFactory;

import org.w3c.dom.Document;
import org.w3c.dom.Element;
import org.w3c.dom.Node;
import org.w3c.dom.NodeList;

import com.gatf.executor.core.TestCase;

/**
 * Best-effort importer: a JMeter test plan (.jmx) → GATF API test cases.
 *
 * Each HTTPSamplerProxy becomes a {@link TestCase} (baseUrl/url/method/headers/body); the sampler's
 * following-sibling hashTree supplies its HeaderManager (headers), ResponseAssertion (expected code /
 * expected nodes) and JSON/Regex post-processors (workflow variable captures). JMeter's ${var} syntax
 * is GATF's too, so it passes through untouched.
 *
 * Constructs with no GATF equivalent (script samplers, controllers, CSV data sets, timers, thread-group
 * ramp settings) are recorded in the ImportResult report — not silently dropped.
 *
 * The built TestCase list is serialized by the handler with WorkflowContextHandler.XOM — the very mapper
 * GATF uses to read/write test XML — so the output round-trips exactly and opens in the XML case editor.
 * Scoping (JMeter tree semantics): disabled elements (and everything under them) are skipped;
 * HeaderManagers on any ancestor level are inherited (nearest wins, sampler-level last); an
 * HTTP Request Defaults (ConfigTestElement) in scope supplies the fallback baseUrl; GET form args are
 * folded into the URL query. The first enabled ThreadGroup seeds {@link ImportResult#loadConfig}
 * (GatfExecutorConfig keys) — GATF keeps load settings in gatf-config, not in the test file.
 *
 * <p>Δ189: every test element of the plan is accounted for: converted, inherited, or reported with its tree location
 * ({@code Test Plan › Users › Login › [ResponseAssertion] Check code}). Assertions and extractors apply in JMeter scope
 * (an assertion on a thread group checks every sampler in it). Response-code assertions become the expected code,
 * JSON Path assertions expected nodes, JSON extractors and header regex extractors workflow variables; body-text
 * assertions and body regex extractors, which GATF cannot express, are reported instead of being turned into
 * expected nodes that could never match. User-defined variables become gatf-config variables; CSV data sets are
 * reported with their file and columns.
 */
public class JMeterImporter {

    // test elements GATF has no use for at all (listeners, visualisers): reported once as a count
    private static final Set<String> LISTENERS = Set.of("ResultCollector", "BackendListener", "Summariser", "ResultSaver",
            "SimpleDataWriter", "SummaryReport", "StatGraphVisualizer", "AggregateReport", "ViewResultsFullVisualizer");
    private static final Set<String> TIMERS = Set.of("ConstantTimer", "UniformRandomTimer", "GaussianRandomTimer", "PoissonRandomTimer",
            "ConstantThroughputTimer", "PreciseThroughputTimer", "SyncTimer", "JSR223Timer", "BeanShellTimer");
    private static final Set<String> TRANSPARENT = Set.of("GenericController", "TransactionController");

    private ImportResult res;
    // test elements converted or reported, so the final sweep can report everything else
    private final Set<Element> seen = new HashSet<Element>();
    // scoped elements already reported once; later samplers in their scope are only marked partial
    private final Set<Element> reported = new HashSet<Element>();

    private void scopedPartial(Element e, int src, String construct, String reason) {
        if (reported.add(e)) res.partial(src, location(e), construct, reason);
        else res.markPartial(src);
    }

    /** Δ240e: {@code --filter}: only samplers whose full URL (with a GET's query args) it finds a match in. */
    private final java.util.regex.Pattern filter;

    public JMeterImporter() {
        this(null);
    }

    /** Δ240e: @param filter optional regex on the request URL, as for HAR; null or blank = every sampler */
    public JMeterImporter(String filter) {
        this.filter = Importers.filterPattern(filter);
    }

    public ImportResult importSource(String jmx, String suiteName) throws Exception {
        ImportResult res = new ImportResult();
        this.res = res;
        res.type = "jmeter";
        res.kind = "xml";
        res.fileName = safeName(suiteName) + ".xml";
        List<TestCase> cases = new ArrayList<TestCase>();
        res.testCases = cases;
        List<Integer> srcs = new ArrayList<Integer>();
        List<String> locs = new ArrayList<String>();

        Document doc = parse(jmx);
        Element root = doc.getDocumentElement();
        if (root == null || !root.getTagName().equals("jmeterTestPlan")) {
            throw new ImportException("not a JMeter test plan (expected a <jmeterTestPlan> root element)");
        }

        userDefinedVariables(doc);

        NodeList samplers = doc.getElementsByTagName("HTTPSamplerProxy");
        int seq = 0, headerCount = 0, assertCount = 0, captureCount = 0, filtered = 0;
        for (int i = 0; i < samplers.getLength(); i++) {
            Element sampler = (Element) samplers.item(i);
            seen.add(sampler);
            if (filter != null && !filter.matcher(filterUrl(sampler)).find()) {   // Δ240e: not a source, and its own children are not reported
                filtered++;
                Element own = followingHashTree(sampler);
                if (own != null) { List<Element> kids = new ArrayList<Element>(); collect(own, kids); seen.addAll(kids); }
                continue;
            }
            int src = res.source();
            String where = location(sampler);
            if (isDisabled(sampler)) { res.skipped(src, where, "disabled sampler '" + attr(sampler, "testname") + "'", "skipped (enabled=false in the plan)"); continue; }
            if (res.loadConfig == null) seedLoadConfig(sampler, res);
            TestCase tc = new TestCase();
            String name = attr(sampler, "testname");
            tc.setName(name.isEmpty() ? ("Request " + (seq + 1)) : name);
            tc.setSecure(false);

            String path = childProp(sampler, "HTTPSampler.path");
            String method = childProp(sampler, "HTTPSampler.method");
            tc.setMethod(method.isEmpty() ? "GET" : method.toUpperCase(Locale.ROOT));
            if (!ApiRequest.SUPPORTED_METHODS.contains(tc.getMethod())) {
                res.skipped(src, where, tc.getMethod() + " " + path, "GATF API tests support GET/POST/PUT/DELETE/PATCH only — skipped");
                continue;
            }
            String[] bp = baseAndPath(sampler);   // Δ240e: shared with filterUrl (no change in what the case gets)
            if (bp[0] != null) tc.setBaseUrl(bp[0]);
            // no domain in the plan → relative path, GATF supplies baseUrl from config
            tc.setUrl(bp[1]);

            // body: raw post body, or reconstructed form/query args (Δ189: encoded when the plan says so; multipart parts)
            boolean raw = "true".equalsIgnoreCase(childProp(sampler, "HTTPSampler.postBodyRaw"));
            boolean multipart = "true".equalsIgnoreCase(childProp(sampler, "HTTPSampler.DO_MULTIPART_POST"));
            List<String> parts = new ArrayList<String>();
            String body = extractBody(sampler, multipart && !raw ? parts : null, src, where);
            if (body != null && !body.isEmpty() && !raw && "GET".equals(tc.getMethod())) {
                String u = tc.getUrl();
                tc.setUrl(u + (u.indexOf('?') >= 0 ? "&" : "?") + body);   // GET args → query string
                body = null;
            }
            files(sampler, parts, src, where);
            if (!parts.isEmpty()) tc.setMultipartContent(parts);
            else if (body != null && !body.isEmpty()) tc.setContent(body);

            // config in JMeter scope: ancestor levels (outermost first), then the sampler's own hashTree
            Map<String, String> headers = new LinkedHashMap<String, String>();
            headerCount += inheritedHeaders(sampler, headers);
            Element cfg = followingHashTree(sampler);
            if (cfg != null) headerCount += collectHeaders(cfg, headers);
            for (Element scope : scopes(sampler)) {
                assertCount += applyAssertions(scope, tc, src, scope == cfg);
                captureCount += applyExtractors(scope, tc, src, scope == cfg);
                otherScoped(scope, src, scope == cfg);
            }
            if (tc.getContent() != null && !hasHeader(headers, "Content-Type")) {
                // the executor needs a Content-Type with a body (TestCase.validate); JMeter sends none for a raw body
                String ct = raw ? guessType(tc.getContent()) : "application/x-www-form-urlencoded";
                headers.put("Content-Type", ct);
                res.note(src, where, "Content-Type", "not set in the plan — " + ct + " assumed");
            }
            if (!headers.isEmpty()) tc.setHeaders(headers);
            if ("false".equalsIgnoreCase(childProp(sampler, "HTTPSampler.follow_redirects")) && "false".equalsIgnoreCase(childProp(sampler, "HTTPSampler.auto_redirects"))) {
                res.note(src, where, "redirects off", "per-request redirect settings are not carried over — the executor's settings apply");
            }
            if (usesFunctions(tc)) {
                res.partial(src, where, "JMeter function ${__…}", "JMeter functions (${__time}, ${__Random}, ${__P}, …) are not GATF variables — replace them");
            }

            tc.setSequence(++seq);
            cases.add(tc);
            srcs.add(src);
            locs.add(where);
        }

        if (filtered > 0) res.stat("filtered", filtered);   // Δ240e
        if (filtered > 0 && cases.isEmpty()) throw new ImportException("nothing to import: --filter matched none of the " + filtered + " HTTP sampler(s)");
        ImportSecrets.scrubCases(cases, srcs, locs, res);   // Δ189 (verifier): literal credentials never reach the file
        sweep(doc);
        res.stat("requests", cases.size());
        res.stat("headers", headerCount);
        res.stat("assertions", assertCount);
        res.stat("captures", captureCount);
        res.stat("unsupported", res.unsupported.size());
        return res;
    }

    // ---- body ------------------------------------------------------------------------------------

    /** Raw body or form args; with {@code parts} non-null (multipart) the args become text parts instead. */
    private String extractBody(Element sampler, List<String> parts, int src, String where) {
        boolean raw = "true".equalsIgnoreCase(childProp(sampler, "HTTPSampler.postBodyRaw"));
        Element args = childElementPropByName(sampler, "HTTPsampler.Arguments");
        if (args == null) return null;
        Element coll = firstChildByTag(args, "collectionProp");
        if (coll == null) return null;
        List<Element> argEls = childrenByTag(coll, "elementProp");
        if (raw) {
            // raw body → a single argument whose Argument.value is the body
            for (Element a : argEls) {
                String v = propOf(a, "Argument.value");
                if (v != null) return v;
            }
            return null;
        }
        // form/query args → name=value&... (the method decides if it's query vs form)
        StringBuilder sb = new StringBuilder();
        for (Element a : argEls) {
            String n = propOf(a, "Argument.name");
            String v = propOf(a, "Argument.value");
            if (n == null) continue;
            if (v == null) v = "";
            if (parts != null) {
                if (!v.isEmpty() && ApiRequest.formPartExpressible(n, v)) parts.add(n + ":text:" + v + ":" + nz(propOf(a, "HTTPArgument.content_type")).replaceAll("^$", "text/plain"));
                else res.partial(src, where, "form field " + n, "empty or contains ':' — add this multipart part by hand");
                continue;
            }
            boolean encode = "true".equalsIgnoreCase(propOf(a, "HTTPArgument.always_encode"));
            if (sb.length() > 0) sb.append("&");
            sb.append(encode ? enc(n) : n);
            if (!"false".equalsIgnoreCase(propOf(a, "HTTPArgument.use_equals")) || !v.isEmpty()) sb.append("=").append(encode ? enc(v) : v);
        }
        return sb.length() > 0 ? sb.toString() : null;
    }

    /** Δ189: HTTPsampler.Files → multipart file parts. */
    private void files(Element sampler, List<String> parts, int src, String where) {
        Element files = childElementPropByName(sampler, "HTTPsampler.Files");
        Element coll = files == null ? null : firstChildByTag(files, "collectionProp");
        if (coll == null) return;
        for (Element f : childrenByTag(coll, "elementProp")) {
            String path = nz(propOf(f, "File.path")), param = nz(propOf(f, "File.paramname")), mime = nz(propOf(f, "File.mimetype"));
            if (path.isEmpty()) continue;
            if (param.isEmpty()) {
                res.partial(src, where, "file upload " + path, "a file sent as the whole body (no parameter name) — set contentFile on the test case");
            } else if (!ApiRequest.formPartExpressible(param, path)) {
                res.partial(src, where, "file part " + param, "GATF multipart parts cannot contain ':' — add this part by hand");
            } else {
                parts.add(param + ":file:" + path + (mime.isEmpty() ? "" : ":" + mime));
            }
        }
    }

    private static String enc(String s) {
        if (s.contains("${")) return s;    // keep variable references readable
        return java.net.URLEncoder.encode(s, java.nio.charset.StandardCharsets.UTF_8);
    }

    private static String guessType(String body) {
        String t = body.trim();
        if (t.startsWith("{") || t.startsWith("[")) return "application/json";
        if (t.startsWith("<")) return "application/xml";
        return "text/plain";
    }

    private static boolean hasHeader(Map<String, String> h, String name) {
        for (String k : h.keySet()) if (k.equalsIgnoreCase(name)) return true;
        return false;
    }

    private static boolean usesFunctions(TestCase tc) {
        String all = tc.getUrl() + "\n" + nz(tc.getContent()) + "\n" + (tc.getHeaders() == null ? "" : tc.getHeaders().values().toString());
        return all.contains("${__");
    }

    // ---- headers ---------------------------------------------------------------------------------

    private int collectHeaders(Element cfg, Map<String, String> headers) {
        int n = 0;
        for (Element hm : childrenByTag(cfg, "HeaderManager")) {
            seen.add(hm);
            if ("false".equalsIgnoreCase(hm.getAttribute("enabled"))) continue;
            Element coll = firstChildByTag(hm, "collectionProp");
            if (coll == null) continue;
            for (Element e : childrenByTag(coll, "elementProp")) {
                String name = propOf(e, "Header.name");
                String value = propOf(e, "Header.value");
                if (name != null && !name.isEmpty()) {
                    headers.put(name, value == null ? "" : value);
                    n++;
                }
            }
        }
        return n;
    }

    // ---- assertions → expectedResCode / expectedNodes --------------------------------------------

    private static final int MATCH = 1, CONTAINS = 2, NOT = 4, EQUALS = 8, SUBSTRING = 16, OR = 32;

    /** Δ189: assertions directly in {@code scope}; {@code own} = the sampler's own hashTree (else inherited). */
    private int applyAssertions(Element scope, TestCase tc, int src, boolean own) {
        int n = 0;
        List<String> nodes = new ArrayList<String>(tc.getExpectedNodes());
        for (Element ra : childrenByTag(scope, "ResponseAssertion")) {
            seen.add(ra);
            if (isDisabledSelf(ra)) continue;
            String field = nz(propOf(ra, "Assertion.test_field"));
            int type = toInt(nz(propOf(ra, "Assertion.test_type")), SUBSTRING);
            Element strings = childCollectionByName(ra, "Asserion.test_strings"); // JMeter's (sic) element name
            if (strings == null) strings = childCollectionByName(ra, "Assertion.test_strings");
            List<String> vals = new ArrayList<String>();
            if (strings != null) {
                NodeList sp = strings.getElementsByTagName("stringProp");
                for (int i = 0; i < sp.getLength(); i++) {
                    String t = text(sp.item(i));
                    if (t != null && !t.isEmpty()) vals.add(t);
                }
            }
            if (field.contains("response_code")) {
                boolean single = vals.size() == 1 && vals.get(0).trim().matches("[1-5]\\d\\d");
                boolean plain = (type & NOT) == 0 && (type & (EQUALS | SUBSTRING | CONTAINS | MATCH)) != 0;
                if (single && plain) {
                    tc.setExpectedResCode(Integer.parseInt(vals.get(0).trim()));
                    n++;
                } else {
                    scopedPartial(ra, src, "response code assertion " + vals, ((type & NOT) != 0 ? "a negated" : (type & OR) != 0 || vals.size() > 1
                            ? "an any-of" : "a pattern") + " code check has no GATF equivalent — GATF checks one expected code");
                }
            } else {
                scopedPartial(ra, src, "assertion on " + fieldName(field) + " " + abbreviate(String.valueOf(vals)),
                        "GATF asserts JSON/XML nodes, not " + fieldName(field) + " text — use a JSON Path assertion or expected nodes");
            }
        }
        for (Element ja : childrenByTag(scope, "JSONPathAssertion")) {
            seen.add(ja);
            if (isDisabledSelf(ja)) continue;
            String path = nz(propOf(ja, "JSON_PATH")).trim();
            boolean validate = "true".equalsIgnoreCase(propOf(ja, "JSONVALIDATION"));
            boolean invert = "true".equalsIgnoreCase(propOf(ja, "INVERT")), expectNull = "true".equalsIgnoreCase(propOf(ja, "EXPECT_NULL"));
            boolean regex = "true".equalsIgnoreCase(propOf(ja, "ISREGEX"));
            String expected = nz(propOf(ja, "EXPECTED_VALUE"));
            if (path.isEmpty() || invert || expectNull) {
                scopedPartial(ja, src, "JSON assertion " + path, path.isEmpty() ? "no JSON path" : "an inverted or expect-null JSON assertion has no GATF equivalent");
            } else if (path.indexOf(',') >= 0 || (validate && expected.indexOf(',') >= 0)) {
                scopedPartial(ja, src, "JSON assertion " + path, "GATF expected nodes are comma separated — a path or value with ',' cannot be expressed");
            } else {
                nodes.add(!validate ? path : path + "," + (regex ? "regex" : "==") + "," + expected);
                n++;
            }
        }
        if (!nodes.isEmpty()) tc.setExpectedNodes(nodes);
        return n;
    }

    private static String fieldName(String field) {
        String f = field.replaceFirst("^Assertion\\.", "");
        return f.isEmpty() ? "response text" : f.replace('_', ' ');
    }

    // ---- extractors → workflowContextParameterMap ------------------------------------------------

    private int applyExtractors(Element scope, TestCase tc, int src, boolean own) {
        int n = 0;
        Map<String, String> caps = new LinkedHashMap<String, String>(tc.getWorkflowContextParameterMap());
        for (Element jp : childrenByTag(scope, "JSONPostProcessor")) {
            seen.add(jp);
            if (isDisabledSelf(jp)) continue;
            String names = propOf(jp, "JSONPostProcessor.referenceNames");
            String exprs = propOf(jp, "JSONPostProcessor.jsonPathExprs");
            String match = nz(propOf(jp, "JSONPostProcessor.match_numbers")).trim();
            if (!match.isEmpty() && !match.equals("1") && !match.replace(";", "").replace("1", "").isEmpty()) {
                scopedPartial(jp, src, "match number " + match, "GATF captures the JSON path's value as is (no random or N-th match)");
            }
            if (names != null && exprs != null) {
                String[] nm = names.split(";");
                String[] ex = exprs.split(";");
                for (int i = 0; i < nm.length; i++) {
                    String key = nm[i].trim();
                    String val = i < ex.length ? ex[i].trim() : "";
                    if (!key.isEmpty()) {
                        caps.put(ImportSecrets.varName(key), val);
                        n++;
                    }
                }
            }
        }
        for (Element re : childrenByTag(scope, "RegexExtractor")) {
            seen.add(re);
            if (isDisabledSelf(re)) continue;
            String ref = nz(propOf(re, "RegexExtractor.refname")).trim();
            String rex = nz(propOf(re, "RegexExtractor.regex"));
            String from = nz(propOf(re, "RegexExtractor.useHeaders"));
            java.util.regex.Matcher hm = java.util.regex.Pattern.compile("^\\^?([A-Za-z0-9!#$%&'*+.^_`|~-]+)\\s*:\\s*\\\\?s?\\*?\\s*\\((?:\\.\\+\\??|\\.\\*\\??|\\[\\^[^\\]]*\\]\\+)\\)\\s*\\$?$").matcher(rex.trim());
            if (!ref.isEmpty() && "true".equalsIgnoreCase(from) && hm.matches()) {
                caps.put(ImportSecrets.varName(ref), "#responseHeader[" + hm.group(1) + "]");   // Δ189: a whole header value
                n++;
            } else if (!ref.isEmpty()) {
                // Δ189: the regex used to be written as a JSON path, which could never match
                scopedPartial(re, src, "regex extractor " + ref + " = /" + abbreviate(rex) + "/",
                        "GATF captures JSON/XML nodes, headers and cookies, not regex groups — capture " + ref + " with a JSON path or a #responseHeader[…]");
            }
        }
        if (!caps.isEmpty()) tc.setWorkflowContextParameterMap(caps);
        return n;
    }

    /** Δ189: other config/pre/post elements in a sampler's scope: reported against that sampler. */
    private void otherScoped(Element scope, int src, boolean own) {
        for (Element e : testElements(scope)) {
            String tag = e.getTagName();
            if (isDisabledSelf(e) || tag.endsWith("Sampler") || tag.endsWith("SamplerProxy")) continue;   // samplers: the sweep
            if (tag.startsWith("JSR223") || tag.startsWith("BeanShell") || tag.equals("RegExUserParameters") || tag.equals("UserParameters")
                    || tag.equals("BoundaryExtractor") || tag.equals("XPathExtractor") || tag.equals("XPath2Extractor") || tag.equals("HtmlExtractor")
                    || tag.equals("JSONPathAssertion2") || tag.endsWith("Assertion") && !tag.equals("ResponseAssertion") && !tag.equals("JSONPathAssertion")
                    || tag.endsWith("PreProcessor") || tag.endsWith("PostProcessor") && !tag.equals("JSONPostProcessor")) {
                seen.add(e);
                scopedPartial(e, src, "[" + tag + "] " + attr(e, "testname"), tag.endsWith("Assertion")
                        ? "this assertion type has no GATF equivalent" : "scripts, pre/post processors and these extractors are not converted");
            }
        }
    }

    /** Hash trees whose direct children apply to {@code sampler}: ancestors outermost first, then its own. */
    private List<Element> scopes(Element sampler) {
        List<Element> trees = ancestorTrees(sampler);
        List<Element> out = new ArrayList<Element>();
        for (int i = trees.size() - 1; i >= 0; i--) out.add(trees.get(i));
        Element own = followingHashTree(sampler);
        if (own != null) out.add(own);
        return out;
    }

    /** Element children of a hashTree that are test elements (each followed by its own hashTree). */
    private List<Element> testElements(Element tree) {
        List<Element> out = new ArrayList<Element>();
        for (Element c : childElements(tree)) if (!c.getTagName().equals("hashTree")) out.add(c);
        return out;
    }

    // ---- variables -------------------------------------------------------------------------------

    /** Δ189: Test Plan and standalone User Defined Variables → {@link ImportResult#variables}. */
    private void userDefinedVariables(Document doc) {
        Map<String, Object> vars = new LinkedHashMap<String, Object>();
        int n = 0;
        NodeList plans = doc.getElementsByTagName("TestPlan");
        for (int i = 0; i < plans.getLength(); i++) {
            Element tp = (Element) plans.item(i);
            seen.add(tp);
            Element udv = childElementPropByName(tp, "TestPlan.user_defined_variables");
            if (udv != null) n += readArguments(udv, vars, location(tp));
        }
        NodeList args = doc.getElementsByTagName("Arguments");
        for (int i = 0; i < args.getLength(); i++) {
            Element a = (Element) args.item(i);
            seen.add(a);
            if (isDisabled(a)) continue;
            n += readArguments(a, vars, location(a));
        }
        if (!vars.isEmpty()) {
            res.variables = vars;
            res.warn(null, n + " user-defined variable(s)", "JMeter variables map to gatf-config globalVariables (see variables); ${var} references are kept as-is");
        }
    }

    private int readArguments(Element holder, Map<String, Object> vars, String where) {
        Element coll = firstChildByTag(holder, "collectionProp");
        if (coll == null) return 0;
        int n = 0;
        for (Element e : childrenByTag(coll, "elementProp")) {
            String k = propOf(e, "Argument.name"), v = nz(propOf(e, "Argument.value"));
            if (k == null || k.isEmpty()) continue;
            String name = ImportSecrets.varName(k);
            if (!name.equals(k)) res.warn(where, "variable '" + k + "'", "renamed to '" + name + "': GATF variables are letters, digits and '_'");
            if (ImportSecrets.isSecretName(k) && !v.isEmpty() && !ImportSecrets.templated(v)) {
                res.warn(where, "variable '" + k + "'", "secret value not carried over: set " + name + " from an environment variable or secret reference");
                v = "";
            }
            if (v.contains("${__")) res.warn(where, "variable '" + k + "'", "its value calls a JMeter function — replace it with a literal or a GATF variable");
            vars.put(name, v);
            n++;
        }
        return n;
    }

    // ---- the sweep: everything not converted above ------------------------------------------------

    private void sweep(Document doc) {
        Element root = doc.getDocumentElement();
        int listeners = 0, disabled = 0;
        Map<String, Integer> timers = new LinkedHashMap<String, Integer>();
        String firstTimer = null;
        List<Element> all = new ArrayList<Element>();
        collect(root, all);
        for (Element e : all) {
            String tag = e.getTagName();
            if (seen.contains(e)) continue;
            if (isDisabled(e)) { disabled++; continue; }
            if (LISTENERS.contains(tag)) { listeners++; continue; }
            if (TRANSPARENT.contains(tag)) continue;                                   // a simple / transaction controller: its samplers just run
            if (TIMERS.contains(tag)) { timers.merge(tag, 1, Integer::sum); if (firstTimer == null) firstTimer = location(e); continue; }
            String where = location(e);
            if (tag.endsWith("ThreadGroup")) {
                if (tag.equals("SetupThreadGroup") || tag.equals("PostThreadGroup")) {
                    res.warn(where, "[" + tag + "] " + attr(e, "testname"), "setUp/tearDown semantics are not converted: its samplers run in plan order");
                } else if (res.loadConfig == null || !String.valueOf(res.stats.get("threadGroup")).startsWith(attr(e, "testname") + " (")) {
                    res.warn(where, "[" + tag + "] " + attr(e, "testname"), "only the first thread group seeds the load settings; this one's settings are not carried over");
                }
                continue;
            }
            if (tag.equals("ConfigTestElement")) {
                if (childProp(e, "HTTPSampler.domain").isEmpty() && childProp(e, "HTTPSampler.protocol").isEmpty() && childProp(e, "HTTPSampler.port").isEmpty()) {
                    res.warn(where, "[HTTP Request Defaults] " + attr(e, "testname"), "only the protocol, server and port of HTTP Request Defaults are used");
                }
                continue;
            }
            if (tag.equals("CookieManager")) {   // GATF keeps a cookie jar per run; predefined cookies are not carried over
                Element coll = firstChildByTag(e, "collectionProp");
                int n = coll == null ? 0 : childrenByTag(coll, "elementProp").size();
                if (n > 0) res.warn(where, "[HTTP Cookie Manager] " + n + " predefined cookie(s)", "not carried over (values not shown): send a Cookie header with ${variables}");
                continue;
            }
            if (tag.equals("CacheManager")) continue;   // caching is moot for a functional run
            if (tag.equals("CSVDataSet")) {
                res.warn(where, "[CSV Data Set] " + nz(propOf(e, "filename")) + " (" + nz(propOf(e, "variableNames")) + ")",
                        "not converted: give the cases a GATF file data provider (repeatScenarioProviderName) over this file, or list the rows in repeatScenarios");
                csv(e);
                continue;
            }
            if (tag.equals("AuthManager")) {
                res.warn(where, "[HTTP Authorization Manager] " + attr(e, "testname"),
                        "credentials are not carried over: send Authorization: Basic ${basicAuth} (or Bearer ${token}) and set the variable from an env var or secret reference");
                continue;
            }
            if (tag.endsWith("Sampler") || tag.endsWith("SamplerProxy") || tag.equals("DebugSampler")) {
                res.skipped(res.source(), where, "[" + tag + "] " + attr(e, "testname"), "only HTTP samplers are converted — skipped");
                continue;
            }
            if (tag.endsWith("Controller")) {
                res.warn(where, "[" + tag + "] " + attr(e, "testname"), "controller logic (loops, conditions, ordering) is not converted: its samplers run once, in plan order");
                continue;
            }
            res.warn(where, "[" + tag + "] " + attr(e, "testname"), "not converted (no GATF equivalent)");
        }
        if (!timers.isEmpty()) res.warn(firstTimer, timers + "", "think times and pacing are not reproduced in a functional run; for load tests use the load settings");
        if (listeners > 0) res.stat("listenersIgnored", listeners);
        if (disabled > 0) res.stat("disabledElements", disabled);
    }

    @SuppressWarnings("unchecked")
    private void csv(Element e) {
        List<Map<String, String>> l = (List<Map<String, String>>) res.stats.computeIfAbsent("csvDataSets", k -> new ArrayList<Map<String, String>>());
        Map<String, String> m = new LinkedHashMap<String, String>();
        m.put("filename", nz(propOf(e, "filename")));
        m.put("variableNames", nz(propOf(e, "variableNames")));
        m.put("delimiter", nz(propOf(e, "delimiter")));
        l.add(m);
    }

    /** Every test element (a hashTree child that is not a hashTree) under {@code el}, in document order. */
    private void collect(Element el, List<Element> out) {
        for (Element c : childElements(el)) {
            if (c.getTagName().equals("hashTree")) collect(c, out);
            else if (el.getTagName().equals("hashTree")) out.add(c);
        }
    }

    /** Δ189: "Test Plan › Users › Login › [ResponseAssertion] Check code" for a test element. */
    String location(Element el) {
        List<String> names = new ArrayList<String>();
        List<Element> trees = ancestorTrees(el);
        for (int i = trees.size() - 1; i >= 0; i--) {
            Element o = ownerOf(trees.get(i));
            if (o != null) names.add(label(o));
        }
        names.add("[" + el.getTagName() + "] " + attr(el, "testname"));
        return String.join(" › ", names).trim();
    }

    private String label(Element o) {
        String n = attr(o, "testname");
        return n.isEmpty() ? o.getTagName() : n;
    }

    private static String abbreviate(String s) {
        return s.length() > 80 ? s.substring(0, 77) + "..." : s;
    }

    // ---- scope: ancestors, disabled, inherited config ---------------------------------------------

    // The element owning a <hashTree> = its preceding element sibling (JMeter's Element/hashTree pairing).
    private Element ownerOf(Element hashTree) {
        Node n = hashTree.getPreviousSibling();
        while (n != null && n.getNodeType() != Node.ELEMENT_NODE) n = n.getPreviousSibling();
        return n == null ? null : (Element) n;
    }

    // Enclosing hashTrees of an element, nearest first.
    private List<Element> ancestorTrees(Element el) {
        List<Element> out = new ArrayList<Element>();
        Node p = el.getParentNode();
        while (p != null && p.getNodeType() == Node.ELEMENT_NODE) {
            if (((Element) p).getTagName().equals("hashTree")) out.add((Element) p);
            p = p.getParentNode();
        }
        return out;
    }

    private boolean isDisabledSelf(Element el) {
        return "false".equalsIgnoreCase(el.getAttribute("enabled"));
    }

    private boolean isDisabled(Element el) {
        if ("false".equalsIgnoreCase(el.getAttribute("enabled"))) return true;
        for (Element t : ancestorTrees(el)) {
            Element o = ownerOf(t);
            if (o != null && "false".equalsIgnoreCase(o.getAttribute("enabled"))) return true;
        }
        return false;
    }

    // HeaderManagers that are direct children of ancestor hashTrees (outermost applied first → nearest wins).
    private int inheritedHeaders(Element sampler, Map<String, String> headers) {
        List<Element> trees = ancestorTrees(sampler);
        int n = 0;
        for (int i = trees.size() - 1; i >= 0; i--) {
            for (Element hm : childrenByTag(trees.get(i), "HeaderManager")) {
                seen.add(hm);
                if ("false".equalsIgnoreCase(hm.getAttribute("enabled"))) continue;
                Element coll = firstChildByTag(hm, "collectionProp");
                if (coll == null) continue;
                for (Element e : childrenByTag(coll, "elementProp")) {
                    String name = propOf(e, "Header.name");
                    if (name != null && !name.isEmpty()) { headers.put(name, nz(propOf(e, "Header.value"))); n++; }
                }
            }
        }
        return n;
    }

    // Nearest enabled HTTP Request Defaults (ConfigTestElement carrying an HTTPSampler.domain) in scope.
    private Element inScopeDefaults(Element sampler) {
        for (Element t : ancestorTrees(sampler)) {
            for (Element c : childrenByTag(t, "ConfigTestElement")) {
                if ("false".equalsIgnoreCase(c.getAttribute("enabled"))) continue;
                if (!childProp(c, "HTTPSampler.domain").isEmpty()) { seen.add(c); return c; }
            }
        }
        return null;
    }

    // First enabled ThreadGroup enclosing a sampler → GatfExecutorConfig load keys (ms). GATF only
    // load-tests when loadTestingTime > 10000 ms, so a loop-count plan is seeded with 30 s.
    private void seedLoadConfig(Element sampler, ImportResult res) {
        for (Element t : ancestorTrees(sampler)) {
            Element o = ownerOf(t);
            if (o == null || !o.getTagName().endsWith("ThreadGroup")) continue;
            seen.add(o);
            int threads = toInt(childProp(o, "ThreadGroup.num_threads"), 1);
            long rampMs = toInt(childProp(o, "ThreadGroup.ramp_time"), 0) * 1000L;
            long durMs = toInt(childProp(o, "ThreadGroup.duration"), 0) * 1000L;
            long loadMs = durMs > 10000 ? durMs : 30000L;
            Map<String, Object> lc = new LinkedHashMap<String, Object>();
            lc.put("loadTestingEnabled", Boolean.TRUE);
            lc.put("concurrentUserSimulationNum", threads);
            lc.put("concurrentUserRampUpTime", rampMs);
            lc.put("loadTestingTime", loadMs);
            res.loadConfig = lc;
            res.stat("threadGroup", attr(o, "testname") + " (threads=" + threads + ", rampUp=" + rampMs + "ms, time=" + loadMs + "ms)");
            res.warn(location(o), "ThreadGroup '" + attr(o, "testname") + "'",
                    "load settings go in gatf-config (see loadConfig): concurrentUserSimulationNum=" + threads
                            + ", concurrentUserRampUpTime=" + rampMs + ", loadTestingTime=" + loadMs
                            + ("-1".equals(childProp(o, "LoopController.loops")) || toInt(loopsOf(o), 1) > 1 ? " (loop count " + loopsOf(o) + " not carried over)" : ""));
            return;
        }
    }

    private String loopsOf(Element tg) {
        Element mc = childElementPropByName(tg, "ThreadGroup.main_controller");
        return mc == null ? "1" : nz(propOf(mc, "LoopController.loops")).replaceAll("^$", "1");
    }

    private static int toInt(String v, int d) {
        try { return Integer.parseInt(v.trim()); } catch (Exception e) { return d; }
    }

    private static String nz(String v) { return v == null ? "" : v; }

    // ---- DOM helpers -----------------------------------------------------------------------------

    private Document parse(String xml) throws Exception {
        DocumentBuilderFactory f = DocumentBuilderFactory.newInstance();
        f.setNamespaceAware(false);
        // harden the parser against XXE — this is untrusted uploaded content
        try { f.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true); } catch (Exception ignore) {}
        try { f.setFeature("http://xml.org/sax/features/external-general-entities", false); } catch (Exception ignore) {}
        try { f.setFeature("http://xml.org/sax/features/external-parameter-entities", false); } catch (Exception ignore) {}
        f.setExpandEntityReferences(false);
        DocumentBuilder b = f.newDocumentBuilder();
        b.setErrorHandler(new org.xml.sax.helpers.DefaultHandler());   // Δ189: errors are thrown (and reported), not printed to stderr
        // Δ189: parse the already-decoded text (a bogus encoding="…" in the XML declaration cannot fail the import)
        return b.parse(new org.xml.sax.InputSource(new java.io.StringReader(xml)));
    }

    private String attr(Element e, String name) {
        String v = e.getAttribute(name);
        return v == null ? "" : v;
    }

    // value of a direct-child <stringProp name="key">value</stringProp> (or boolProp/intProp)
    private String childProp(Element parent, String name) {
        String v = propOf(parent, name);
        return v == null ? "" : v;
    }

    private String propOf(Element parent, String name) {
        NodeList kids = parent.getChildNodes();
        for (int i = 0; i < kids.getLength(); i++) {
            Node k = kids.item(i);
            if (k.getNodeType() != Node.ELEMENT_NODE) continue;
            Element e = (Element) k;
            String tag = e.getTagName();
            if ((tag.equals("stringProp") || tag.equals("boolProp") || tag.equals("intProp") || tag.equals("longProp"))
                    && name.equals(e.getAttribute("name"))) {
                return text(e);
            }
        }
        return null;
    }

    private Element childElementPropByName(Element parent, String name) {
        for (Element e : childrenByTag(parent, "elementProp")) {
            if (name.equals(e.getAttribute("name"))) return e;
        }
        return null;
    }

    private Element childCollectionByName(Element parent, String name) {
        for (Element e : childrenByTag(parent, "collectionProp")) {
            if (name.equals(e.getAttribute("name"))) return e;
        }
        return null;
    }

    private Element firstChildByTag(Element parent, String tag) {
        List<Element> l = childrenByTag(parent, tag);
        return l.isEmpty() ? null : l.get(0);
    }

    private List<Element> childElements(Element parent) {
        List<Element> out = new ArrayList<Element>();
        NodeList kids = parent.getChildNodes();
        for (int i = 0; i < kids.getLength(); i++) if (kids.item(i).getNodeType() == Node.ELEMENT_NODE) out.add((Element) kids.item(i));
        return out;
    }

    private List<Element> childrenByTag(Element parent, String tag) {
        List<Element> out = new ArrayList<Element>();
        NodeList kids = parent.getChildNodes();
        for (int i = 0; i < kids.getLength(); i++) {
            Node k = kids.item(i);
            if (k.getNodeType() == Node.ELEMENT_NODE && ((Element) k).getTagName().equals(tag)) {
                out.add((Element) k);
            }
        }
        return out;
    }

    /**
     * Δ240e: {base URL (null = GATF's baseUrl from config), path} for a sampler: a full URL in the path field, else
     * protocol/domain/port from the sampler or the HTTP Request Defaults in scope.
     */
    private String[] baseAndPath(Element sampler) {
        String protocol = childProp(sampler, "HTTPSampler.protocol");
        String domain = childProp(sampler, "HTTPSampler.domain");
        String port = childProp(sampler, "HTTPSampler.port");
        String path = childProp(sampler, "HTTPSampler.path");
        String base = null;
        if (domain.isEmpty() && path.matches("(?i)^https?://.*")) {   // a full URL in the path field
            String[] p = ApiRequest.splitUrl(path);
            base = p[0];
            path = p[1];
            domain = null;
        }
        if (domain != null && domain.isEmpty()) {
            // HTTP Request Defaults in scope → fallback scheme/domain/port
            Element def = inScopeDefaults(sampler);
            if (def != null) {
                domain = childProp(def, "HTTPSampler.domain");
                if (protocol.isEmpty()) protocol = childProp(def, "HTTPSampler.protocol");
                if (port.isEmpty()) port = childProp(def, "HTTPSampler.port");
            }
        }
        if (domain != null && !domain.isEmpty()) {
            String scheme = protocol.isEmpty() ? "https" : protocol;
            base = scheme + "://" + domain + (port.isEmpty() || port.equals("80") || port.equals("443") ? "" : ":" + port);
        }
        return new String[] { base, path.isEmpty() ? "/" : path };
    }

    /** Δ240e: the URL {@code --filter} is matched against: base + path, plus a GET's form args as its query string. */
    private String filterUrl(Element sampler) {
        String[] bp = baseAndPath(sampler);
        String url = (bp[0] == null ? "" : bp[0]) + bp[1];
        String method = childProp(sampler, "HTTPSampler.method");
        boolean raw = "true".equalsIgnoreCase(childProp(sampler, "HTTPSampler.postBodyRaw"));
        if (!raw && (method.isEmpty() || method.equalsIgnoreCase("GET"))) {
            String q = extractBody(sampler, null, 0, location(sampler));   // no parts, no source: reports nothing
            if (q != null && !q.isEmpty()) url += (url.indexOf('?') >= 0 ? "&" : "?") + q;
        }
        return url;
    }

    // the <hashTree> immediately following an element = that element's children/config in a .jmx
    private Element followingHashTree(Element el) {
        Node n = el.getNextSibling();
        while (n != null && n.getNodeType() != Node.ELEMENT_NODE) n = n.getNextSibling();
        if (n != null && ((Element) n).getTagName().equals("hashTree")) return (Element) n;
        return null;
    }

    private String text(Node n) {
        return n == null ? null : n.getTextContent();
    }

    private String safeName(String s) {
        if (s == null || s.trim().isEmpty()) return "imported";
        return s.trim().replaceAll("[^A-Za-z0-9_-]", "_");
    }
}
