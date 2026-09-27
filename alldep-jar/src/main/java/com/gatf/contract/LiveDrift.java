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
package com.gatf.contract;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.regex.Pattern;

import com.fasterxml.jackson.databind.JsonNode;
import com.gatf.selenium.trace.TraceRedact;

/**
 * Δ167 — OpenAPI drift between a spec and what a run actually did: operations in the spec that no executed case or
 * captured request reached ("untested"), requests under the spec's base path that match no operation
 * ("undocumented"), and responses whose status, Content-Type or JSON body disagree with the operation's response
 * schema, aggregated across the run ("shape drift"). Pure: the spec, plus a list of {@link Observation}s read by
 * {@link DriftSources} from the reports and trace HARs a run already wrote. Output is a JSON-ready map.
 */
public final class LiveDrift {

    private LiveDrift() {}

    static final String[] METHODS = { "get", "put", "post", "delete", "options", "head", "patch", "trace" };

    /** One request the run made, with its response when one was captured. */
    public static final class Observation {
        public String method;
        public String url;
        /** null = no response (connection error, skipped body capture of a failed request). */
        public Integer status;
        public String contentType;
        public String body;
        /** false = the body was not captured (HAR entry without a stored body): status is checked, the body is not. */
        public boolean bodyKnown;
        /** Where it came from (report or trace file, relative), for the report. */
        public String source;
        /** {@code <spec>#<pointer>} of the case that made it, when the case carries a contract. */
        public String contract;
        /** HAR entries: only API-looking requests (non-GET, or a JSON/XML response) count as undocumented. */
        public boolean fromBrowser;

        public Observation() {}

        public Observation(String method, String url, Integer status, String contentType, String body, boolean bodyKnown, String source) {
            this.method = method;
            this.url = url;
            this.status = status;
            this.contentType = contentType;
            this.body = body;
            this.bodyKnown = bodyKnown;
            this.source = source;
        }
    }

    /** Limits and overrides. */
    public static final class Options {
        /** Base paths to strip before matching (e.g. {@code /api/v3}); null = from the spec's servers / basePath. */
        public List<String> bases;
        public int maxSamples = 3;
        public int maxFailuresPerOperation = 20;
        public int maxChecksPerOperation = 500;
        public int maxUndocumented = 500;
    }

    /** A spec operation and its path template, split into per-segment patterns. */
    static final class Operation {
        final String pointer, method, path, label;
        final Pattern[] segs;
        final int literals, literalChars;

        Operation(String pointer, String method, String path, String label) {
            this.pointer = pointer;
            this.method = method;
            this.path = path;
            this.label = label;
            String[] t = split(path);
            segs = new Pattern[t.length];
            int lit = 0, chars = 0;
            for (int i = 0; i < t.length; i++) {
                segs[i] = segment(t[i]);
                if (t[i].indexOf('{') < 0) { lit++; chars += t[i].length(); }
                else chars += t[i].replaceAll("\\{[^}]*\\}", "").length();
            }
            literals = lit;
            literalChars = chars;
        }

        boolean matches(String[] decoded) {
            if (decoded.length != segs.length) return false;
            for (int i = 0; i < segs.length; i++) if (!segs[i].matcher(decoded[i]).matches()) return false;
            return true;
        }
    }

    /** Per-operation tallies. */
    private static final class Tally {
        int count, checked, failing, checksSkipped;
        final Map<String, Integer> failures = new LinkedHashMap<String, Integer>();
        int moreFailures;
        final Set<String> notes = new LinkedHashSet<String>();
    }

    private static final class Undoc {
        final String method, path, reason;
        int count;
        final Set<Integer> statuses = new TreeSet<Integer>();
        final List<String> samples = new ArrayList<String>();
        final Set<String> sources = new LinkedHashSet<String>();
        Undoc(String method, String path, String reason) { this.method = method; this.path = path; this.reason = reason; }
    }

    /**
     * @param specName how the spec is named in the report (its path as given)
     * @param obs      every request of the run, in any order
     */
    public static Map<String, Object> compute(SpecDoc spec, String specName, List<Observation> obs, Options o) {
        if (o == null) o = new Options();
        List<Operation> ops = operations(spec);
        List<String> bases = o.bases != null ? normBases(o.bases) : basePaths(spec);
        Map<String, Operation> byPointer = new LinkedHashMap<String, Operation>();
        for (Operation op : ops) byPointer.put(op.pointer, op);
        Set<String> names = propertyNames(spec.root);
        Set<String> apiHosts = apiHosts(spec, ops, bases, obs);
        Map<String, Tally> tallies = new LinkedHashMap<String, Tally>();
        Map<String, Undoc> undoc = new TreeMap<String, Undoc>();
        Map<String, Integer> perSource = new TreeMap<String, Integer>();
        int matched = 0, outOfScope = 0, undocObs = 0, droppedUndoc = 0;

        for (Observation ob : obs) {
            if (ob == null || ob.method == null || ob.url == null) continue;
            String method = ob.method.trim().toUpperCase(Locale.ROOT);
            if (ob.source != null) perSource.merge(ob.source, 1, Integer::sum);
            Operation op = null;
            String ptr = ob.contract == null ? null : ContractCheck.pointer(ob.contract);
            if (ptr != null && !ptr.isEmpty() && sameSpec(ContractCheck.specFile(ob.contract), specName)) op = byPointer.get(ptr);
            String path = pathOf(ob.url);
            String rel = null;
            Operation pathOnly = null;
            if (op == null) {
                rel = strip(path, bases);
                if (rel == null && ob.fromBrowser) { outOfScope++; continue; }   // a page/asset outside the API, even if it looks like a path
                String[] segs = decodedSegments(rel != null ? rel : path);
                Operation[] m = match(ops, method, segs);
                op = m[0];
                pathOnly = m[1];
                if (op == null && rel == null) {   // outside every base path and no operation at the root either
                    outOfScope++;
                    continue;
                }
            }
            if (op != null) {
                matched++;
                Tally t = tallies.computeIfAbsent(op.pointer, k -> new Tally());
                t.count++;
                if (ob.status != null && ob.status > 0) {
                    if (t.checked >= o.maxChecksPerOperation) { t.checksSkipped++; continue; }
                    t.checked++;
                    ContractCheck.Result r;
                    try {
                        r = ContractCheck.check(spec, op.pointer, ob.status, ob.bodyKnown ? ob.contentType : null, ob.bodyKnown ? ob.body : null);
                    } catch (RuntimeException e) {
                        r = null;
                        t.failing++;
                        addFailure(t, "check error: " + e.getClass().getSimpleName(), o);
                    }
                    if (r != null) {
                        if (!r.ok()) t.failing++;
                        Set<String> once = new LinkedHashSet<String>();
                        for (String f : r.failures) once.add(failureKey(f, names));
                        for (String f : once) addFailure(t, f, o);
                        for (String n : r.notes) if (t.notes.size() < 5) t.notes.add(n);
                    }
                }
                continue;
            }
            // in scope, no operation
            if (method.equals("HEAD") || method.equals("OPTIONS")) { outOfScope++; continue; }   // preflights / probes
            if (ob.fromBrowser && (!apiLooking(method, ob.contentType) || !apiHosts.contains(host(ob.url)))) { outOfScope++; continue; }
            undocObs++;
            String norm = normalisePath(rel);
            String reason = pathOnly != null ? "method not documented for " + pathOnly.path : "path not in the spec";
            String key = method + " " + (pathOnly != null ? pathOnly.path : norm);
            Undoc u = undoc.get(key);
            if (u == null) {
                if (undoc.size() >= o.maxUndocumented) { droppedUndoc++; continue; }
                u = new Undoc(method, pathOnly != null ? pathOnly.path : norm, reason);
                undoc.put(key, u);
            }
            u.count++;
            if (ob.status != null && ob.status > 0) u.statuses.add(ob.status);
            String sample = mask(ob.url);
            if (u.samples.size() < o.maxSamples && !u.samples.contains(sample)) u.samples.add(sample);
            if (ob.source != null && u.sources.size() < o.maxSamples) u.sources.add(ob.source);
        }

        List<Map<String, Object>> untested = new ArrayList<Map<String, Object>>();
        List<Map<String, Object>> tested = new ArrayList<Map<String, Object>>();
        List<Map<String, Object>> shapes = new ArrayList<Map<String, Object>>();
        int checked = 0, failing = 0;
        for (Operation op : ops) {
            Tally t = tallies.get(op.pointer);
            Map<String, Object> row = opRow(op);
            if (t == null) { untested.add(row); continue; }
            checked += t.checked;
            failing += t.failing;
            row.put("count", t.count);
            row.put("checked", t.checked);
            row.put("failing", t.failing);
            tested.add(row);
            if (t.failing > 0 || !t.notes.isEmpty()) {
                Map<String, Object> s = opRow(op);
                s.put("checked", t.checked);
                s.put("failing", t.failing);
                List<Map<String, Object>> fl = new ArrayList<Map<String, Object>>();
                for (Map.Entry<String, Integer> e : t.failures.entrySet()) {
                    Map<String, Object> f = new LinkedHashMap<String, Object>();
                    f.put("message", e.getKey());
                    f.put("count", e.getValue());
                    fl.add(f);
                }
                fl.sort((a, b) -> Integer.compare((Integer) b.get("count"), (Integer) a.get("count")));
                s.put("failures", fl);
                if (t.moreFailures > 0) s.put("moreFailures", t.moreFailures);
                if (t.checksSkipped > 0) s.put("checksSkipped", t.checksSkipped);
                if (!t.notes.isEmpty()) s.put("notes", new ArrayList<String>(t.notes));
                shapes.add(s);
            }
        }
        List<Undoc> ul = new ArrayList<Undoc>(undoc.values());
        ul.sort((a, b) -> a.count != b.count ? Integer.compare(b.count, a.count) : (a.method + a.path).compareTo(b.method + b.path));
        List<Map<String, Object>> undocumented = new ArrayList<Map<String, Object>>();
        for (Undoc u : ul) {
            Map<String, Object> m = new LinkedHashMap<String, Object>();
            m.put("method", u.method);
            m.put("path", u.path);
            m.put("reason", u.reason);
            m.put("count", u.count);
            m.put("statuses", new ArrayList<Integer>(u.statuses));
            m.put("samples", u.samples);
            m.put("sources", new ArrayList<String>(u.sources));
            undocumented.add(m);
        }
        int shapeDrift = 0;
        for (Map<String, Object> s : shapes) if (((Integer) s.get("failing")) > 0) shapeDrift++;

        Map<String, Object> summary = new LinkedHashMap<String, Object>();
        summary.put("operations", ops.size());
        summary.put("tested", tested.size());
        summary.put("untested", untested.size());
        summary.put("undocumented", undocumented.size());
        summary.put("shapeDrift", shapeDrift);
        summary.put("observations", obs.size());
        summary.put("matched", matched);
        summary.put("undocumentedRequests", undocObs);
        summary.put("outOfScope", outOfScope);
        summary.put("checked", checked);
        summary.put("failing", failing);
        if (droppedUndoc > 0) summary.put("undocumentedDropped", droppedUndoc);

        Map<String, Object> out = new LinkedHashMap<String, Object>();
        out.put("type", "openapi-drift");
        out.put("version", 1);
        out.put("spec", specName);
        out.put("title", spec.root.path("info").path("title").asText(""));
        out.put("specVersion", spec.isV2() ? spec.root.path("swagger").asText("") : spec.root.path("openapi").asText(""));
        out.put("bases", bases);
        out.put("drift", !untested.isEmpty() || !undocumented.isEmpty() || shapeDrift > 0);
        out.put("summary", summary);
        out.put("untested", untested);
        out.put("undocumented", undocumented);
        out.put("shapes", shapes);
        out.put("tested", tested);
        List<Map<String, Object>> srcs = new ArrayList<Map<String, Object>>();
        for (Map.Entry<String, Integer> e : perSource.entrySet()) {
            Map<String, Object> m = new LinkedHashMap<String, Object>();
            m.put("path", e.getKey());
            m.put("observations", e.getValue());
            srcs.add(m);
        }
        out.put("sources", srcs);
        return out;
    }

    private static Map<String, Object> opRow(Operation op) {
        Map<String, Object> m = new LinkedHashMap<String, Object>();
        m.put("operation", op.label);
        m.put("method", op.method);
        m.put("path", op.path);
        m.put("pointer", op.pointer);
        return m;
    }

    private static void addFailure(Tally t, String key, Options o) {
        Integer c = t.failures.get(key);
        if (c != null) t.failures.put(key, c + 1);
        else if (t.failures.size() < o.maxFailuresPerOperation) t.failures.put(key, 1);
        else t.moreFailures++;
    }

    /**
     * Hosts whose browser traffic can be undocumented API calls: the spec's own server hosts and every host where a
     * request matched an operation. Third-party calls in a UI trace (analytics, CDNs) are on neither.
     */
    static Set<String> apiHosts(SpecDoc spec, List<Operation> ops, List<String> bases, List<Observation> obs) {
        Set<String> h = new java.util.HashSet<String>();
        if (spec.isV2()) {
            String x = spec.root.path("host").asText("");
            if (!x.isEmpty()) h.add(x.toLowerCase(Locale.ROOT));
        } else {
            for (JsonNode s : spec.root.path("servers")) {
                String u = s.path("url").asText("");
                JsonNode vars = s.path("variables");
                for (Iterator<String> it = vars.fieldNames(); it.hasNext();) {
                    String v = it.next();
                    u = u.replace("{" + v + "}", vars.path(v).path("default").asText(""));
                }
                String x = host(u);
                if (!x.isEmpty()) h.add(x);
            }
        }
        for (Observation ob : obs) {
            if (ob == null || ob.method == null || ob.url == null) continue;
            String rel = strip(pathOf(ob.url), bases);
            if (rel == null) continue;
            if (match(ops, ob.method.trim().toUpperCase(Locale.ROOT), decodedSegments(rel))[0] != null) h.add(host(ob.url));
        }
        return h;
    }

    /** {@code host[:port]} of an absolute URL, lower-cased; "" for a relative one. */
    static String host(String url) {
        String u = url == null ? "" : url.trim();
        int scheme = u.indexOf("://");
        if (scheme < 0) return "";
        int end = u.length();
        for (char c : new char[] { '/', '?', '#' }) {
            int i = u.indexOf(c, scheme + 3);
            if (i >= 0 && i < end) end = i;
        }
        String a = u.substring(scheme + 3, end);
        int at = a.lastIndexOf('@');
        String h = (at >= 0 ? a.substring(at + 1) : a).toLowerCase(Locale.ROOT);
        String sch = u.substring(0, scheme).toLowerCase(Locale.ROOT);
        if ((sch.equals("https") || sch.equals("wss")) && h.endsWith(":443")) h = h.substring(0, h.length() - 4);
        if ((sch.equals("http") || sch.equals("ws")) && h.endsWith(":80")) h = h.substring(0, h.length() - 3);
        return h;
    }

    /** Every property name the spec declares ({@code properties} keys, {@code required} entries): pointer segments that are not one are data. */
    static Set<String> propertyNames(JsonNode root) {
        Set<String> out = new java.util.HashSet<String>();
        java.util.ArrayDeque<JsonNode> todo = new java.util.ArrayDeque<JsonNode>();
        todo.add(root);
        int seen = 0;
        while (!todo.isEmpty() && seen++ < 200_000) {
            JsonNode n = todo.poll();
            if (n.isObject()) {
                for (Iterator<Map.Entry<String, JsonNode>> it = n.fields(); it.hasNext();) {
                    Map.Entry<String, JsonNode> e = it.next();
                    if (e.getKey().equals("properties") && e.getValue().isObject()) e.getValue().fieldNames().forEachRemaining(out::add);
                    if (e.getKey().equals("required") && e.getValue().isArray()) for (JsonNode r : e.getValue()) if (r.isTextual()) out.add(r.asText());
                    todo.add(e.getValue());
                }
            } else if (n.isArray()) {
                for (JsonNode x : n) todo.add(x);
            }
        }
        return out;
    }

    /** Every operation of the spec in document order; a path item that is a {@code $ref} is followed. */
    static List<Operation> operations(SpecDoc spec) {
        List<Operation> ops = new ArrayList<Operation>();
        JsonNode paths = spec.root.path("paths");
        for (Iterator<String> it = paths.fieldNames(); it.hasNext();) {
            String p = it.next();
            if (p.startsWith("x-")) continue;
            SpecDoc.Node item = spec.deref(spec.node(paths.get(p), ""));
            if (item == null || item.json == null || !item.json.isObject()) continue;
            for (String m : METHODS) {
                if (!item.json.path(m).isObject()) continue;
                String pointer = "/paths/" + p.replace("~", "~0").replace("/", "~1") + "/" + m;
                ops.add(new Operation(pointer, m.toUpperCase(Locale.ROOT), p, ContractCheck.label(spec, pointer)));
            }
        }
        return ops;
    }

    /** Base paths from {@code basePath} (2.0) or every {@code servers[].url} (3.x, variables at their default); longest first. */
    static List<String> basePaths(SpecDoc spec) {
        List<String> raw = new ArrayList<String>();
        if (spec.isV2()) {
            raw.add(spec.root.path("basePath").asText("/"));
        } else {
            for (JsonNode s : spec.root.path("servers")) {
                String u = s.path("url").asText("");
                JsonNode vars = s.path("variables");
                for (Iterator<String> it = vars.fieldNames(); it.hasNext();) {
                    String v = it.next();
                    u = u.replace("{" + v + "}", vars.path(v).path("default").asText(""));
                }
                raw.add(u.matches("^[A-Za-z][A-Za-z0-9+.-]*://.*") ? pathOf(u) : u);
            }
            if (raw.isEmpty()) raw.add("/");
        }
        return normBases(raw);
    }

    static List<String> normBases(List<String> raw) {
        Set<String> out = new LinkedHashSet<String>();
        for (String b : raw) {
            String s = b == null ? "" : b.trim();
            int q = s.indexOf('?');
            if (q >= 0) s = s.substring(0, q);
            while (s.startsWith("./")) s = s.substring(2);
            if (s.equals(".")) s = "";
            if (!s.startsWith("/")) s = "/" + s;
            while (s.endsWith("/")) s = s.substring(0, s.length() - 1);
            out.add(s);   // "" = the root
        }
        List<String> l = new ArrayList<String>(out);
        l.sort((a, b) -> Integer.compare(b.length(), a.length()));
        return l;
    }

    /** The path of an absolute or relative URL, without query or fragment; never empty. */
    static String pathOf(String url) {
        String u = url.trim();
        int h = u.indexOf('#');
        if (h >= 0) u = u.substring(0, h);
        int q = u.indexOf('?');
        if (q >= 0) u = u.substring(0, q);
        int scheme = u.indexOf("://");
        if (scheme >= 0 && u.substring(0, scheme).matches("[A-Za-z][A-Za-z0-9+.-]*")) {
            int slash = u.indexOf('/', scheme + 3);
            u = slash < 0 ? "/" : u.substring(slash);
        }
        if (!u.startsWith("/")) u = "/" + u;
        return u;
    }

    /** The path below the longest base it falls under ("/" for the base itself); null when under none. */
    static String strip(String path, List<String> bases) {
        String p = path.length() > 1 && path.endsWith("/") ? path.substring(0, path.length() - 1) : path;
        for (String b : bases) {
            if (b.isEmpty()) return p;
            if (p.equals(b)) return "/";
            if (p.startsWith(b + "/")) return p.substring(b.length());
        }
        return null;
    }

    static String[] split(String path) {
        String p = path.trim();
        while (p.startsWith("/")) p = p.substring(1);
        while (p.endsWith("/")) p = p.substring(0, p.length() - 1);
        return p.isEmpty() ? new String[0] : p.split("/", -1);
    }

    static String[] decodedSegments(String path) {
        String[] s = split(path);
        for (int i = 0; i < s.length; i++) s[i] = pctDecode(matrixless(s[i]));
        return s;
    }

    /** RFC 3986 percent-decoding of one segment ('+' stays literal); a malformed escape is kept as written. */
    static String pctDecode(String s) {
        if (s.indexOf('%') < 0) return s;
        java.io.ByteArrayOutputStream b = new java.io.ByteArrayOutputStream();
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c == '%' && i + 2 < s.length() && hex(s.charAt(i + 1)) >= 0 && hex(s.charAt(i + 2)) >= 0) {
                b.write(hex(s.charAt(i + 1)) * 16 + hex(s.charAt(i + 2)));
                i += 2;
            } else {
                byte[] x = String.valueOf(c).getBytes(StandardCharsets.UTF_8);
                b.write(x, 0, x.length);
            }
        }
        return new String(b.toByteArray(), StandardCharsets.UTF_8);
    }

    private static int hex(char c) {
        if (c >= '0' && c <= '9') return c - '0';
        if (c >= 'a' && c <= 'f') return c - 'a' + 10;
        if (c >= 'A' && c <= 'F') return c - 'A' + 10;
        return -1;
    }

    /** {@code {id}} → any non-empty segment; {@code {a}.{b}} → literal dot between two; literals match exactly. */
    static Pattern segment(String t) {
        if (t.indexOf('{') < 0) return Pattern.compile(Pattern.quote(t));
        StringBuilder b = new StringBuilder();
        int i = 0;
        while (i < t.length()) {
            int o = t.indexOf('{', i);
            if (o < 0) { b.append(Pattern.quote(t.substring(i))); break; }
            int c = t.indexOf('}', o);
            if (c < 0) { b.append(Pattern.quote(t.substring(i))); break; }
            if (o > i) b.append(Pattern.quote(t.substring(i, o)));
            b.append(".+?");
            i = c + 1;
        }
        return Pattern.compile(b.toString());
    }

    /**
     * [0] the operation for the request, [1] the most specific documented path when the path matched but not the
     * method. Concrete paths win over templated ones ({@code /pet/findByStatus} before {@code /pet/{petId}}).
     */
    static Operation[] match(List<Operation> ops, String method, String[] segs) {
        List<Operation> hits = new ArrayList<Operation>();
        for (Operation op : ops) if (op.matches(segs)) hits.add(op);
        if (hits.isEmpty()) return new Operation[] { null, null };
        hits.sort((a, b) -> a.literals != b.literals ? Integer.compare(b.literals, a.literals) : Integer.compare(b.literalChars, a.literalChars));
        for (Operation op : hits) if (op.method.equals(method)) return new Operation[] { op, null };
        return new Operation[] { null, hits.get(0) };
    }

    private static final Pattern ID_SEG = Pattern.compile(
            "\\d+|[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}|[0-9a-fA-F]{16,}");

    /** Groups undocumented requests: numeric, UUID, long hex and long token-like segments become {@code {id}}. */
    static String normalisePath(String path) {
        String[] s = split(path);
        if (s.length == 0) return "/";
        StringBuilder b = new StringBuilder();
        for (String x : s) {
            String seg = matrixless(x);
            String d = pctDecode(seg);
            b.append('/').append(ID_SEG.matcher(d).matches() || TOKEN_SEG.matcher(d).matches() ? "{id}" : seg);
        }
        return b.toString();
    }

    /**
     * The failure without its per-response actual value (which is response data), with array indices in the JSON
     * pointer folded to {@code *} and every pointer segment that is not a property name the spec declares (a map key,
     * a discriminator value: data) folded to {@code {key}}, so the same drift across many responses counts once and
     * no response data reaches the report.
     */
    static String failureKey(String f, Set<String> names) {
        String s = f.replaceFirst("(?s), actual .*\\)$", ")");
        if (s.startsWith("/")) {
            int c = messageStart(s);
            StringBuilder p = new StringBuilder();
            for (String seg : s.substring(1, c).split("/", -1)) {
                if (seg.isEmpty() && p.length() == 0 && c == 1) break;
                String raw = seg.replace("~1", "/").replace("~0", "~");
                p.append('/').append(seg.matches("\\d+") ? "*" : names != null && !names.contains(raw) ? "{key}" : seg);
            }
            s = (p.length() == 0 ? "/" : p.toString()) + s.substring(c);
        }
        if (s.indexOf('\n') >= 0 || s.indexOf('\r') >= 0) s = s.replaceAll("[\\r\\n].*", "") + " …";   // never more than one line
        return s;
    }

    /** Messages SchemaValidator / ContractCheck put after "pointer: " (a map key may itself contain ": "). */
    private static final String[] MESSAGES = { "not allowed here", "matches ", "discriminator value", "wrong type", "not in enum",
            "not the const value", "too short", "too long", "does not match pattern", "invalid ", "below ", "above ", "not a multiple",
            "out of ", "too few", "too many", "duplicate items", "required property missing", "additional property not allowed",
            "empty body", "body is not valid JSON" };

    /** Index of the ": " that ends the pointer: the last one followed by a known message; else the first. */
    static int messageStart(String s) {
        int best = -1;
        for (int i = s.indexOf(": "); i >= 0; i = s.indexOf(": ", i + 1)) {
            for (String m : MESSAGES) if (s.startsWith(m, i + 2)) { best = i; break; }
        }
        if (best >= 0) return best;
        int c = s.indexOf(": ");
        return c < 0 ? s.length() : c;
    }

    static String failureKey(String f) {
        return failureKey(f, null);
    }

    /** HAR traffic counts as an undocumented API call only when it looks like one. */
    static boolean apiLooking(String method, String contentType) {
        if (!method.equals("GET")) return true;
        String ct = ContractCheck.mediaType(contentType);
        return ContractCheck.isJson(ct) || ct.endsWith("/xml") || ct.endsWith("+xml");
    }

    static boolean sameSpec(String contractSpec, String specName) {
        if (specName == null || contractSpec == null || contractSpec.isEmpty()) return true;
        return base(contractSpec).equals(base(specName));
    }

    private static String base(String p) {
        String s = p.replace('\\', '/');
        int i = s.lastIndexOf('/');
        return i >= 0 ? s.substring(i + 1) : s;
    }

    /**
     * A sample URL safe for the report: query/fragment values and user-info redacted, long token-like path
     * segments redacted. Δ174b: resolved {@code ${secret:…}} values are masked first by the global
     * {@link com.gatf.secret.Redactor}.
     */
    static String mask(String url) {
        String u = TraceRedact.url(com.gatf.secret.Redactor.mask(url));   // Δ174b
        StringBuilder b = new StringBuilder();
        int q = u.indexOf('?');
        String head = q >= 0 ? u.substring(0, q) : u, tail = q >= 0 ? u.substring(q) : "";
        int scheme = head.indexOf("://");
        int start = scheme >= 0 ? head.indexOf('/', scheme + 3) : 0;
        if (start < 0) return u;
        b.append(head, 0, start);
        String[] segs = head.substring(start).split("/", -1);
        for (int i = 0; i < segs.length; i++) {
            if (i > 0) b.append('/');
            String seg = segs[i];
            int semi = seg.indexOf(';');
            String m = semi >= 0 ? seg.substring(0, semi) + ";" + TraceRedact.REDACTED : seg;   // ;jsessionid=… matrix params
            String core = matrixless(seg);
            b.append(TOKEN_SEG.matcher(pctDecode(core)).matches() ? TraceRedact.REDACTED + (semi >= 0 ? ";" + TraceRedact.REDACTED : "") : m);
        }
        return b.append(tail).toString();
    }

    /** Token-like: 16+ chars of [A-Za-z0-9_-.~+=] with a letter and a digit (API keys, reset tokens, JWTs). */
    static final Pattern TOKEN_SEG = Pattern.compile("(?=[A-Za-z0-9_\\-.~+=]*\\d)(?=[A-Za-z0-9_\\-.~+=]*[A-Za-z])[A-Za-z0-9_\\-.~+=]{16,}");

    /** A path segment without its {@code ;matrix} parameters. */
    static String matrixless(String seg) {
        int semi = seg.indexOf(';');
        return semi >= 0 ? seg.substring(0, semi) : seg;
    }
}
