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

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Base64;
import java.util.Iterator;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TreeSet;
import java.util.stream.Stream;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

/**
 * Δ167 — the requests a run already recorded, as {@link LiveDrift.Observation}s: API runs' report sidecars
 * ({@code *.data.json} of type {@code api-report}: every executed case with its URL, status and body), UI runs'
 * trace zips ({@code network.har} plus the stored bodies), and plain {@code .har} files. No new capture path: it
 * only reads what is on disk. Every read is size-capped; unreadable files are listed as skipped, never fatal.
 */
public final class DriftSources {

    private static final ObjectMapper OM = new ObjectMapper();

    private DriftSources() {}

    public static final class Limits {
        public long maxJson = 64L << 20;
        public long maxHar = 32L << 20;
        public long maxBody = 2L << 20;
        public long maxBodies = 64L << 20;
        public int maxDepth = 6;
        public int maxFiles = 2000;
    }

    public static final class Result {
        public final List<LiveDrift.Observation> observations = new ArrayList<LiveDrift.Observation>();
        /** Files read, relative to the base dir. */
        public final List<String> read = new ArrayList<String>();
        /** "file: reason" for files that were not used. */
        public final List<String> skipped = new ArrayList<String>();
        /** Spec files named by the cases' {@code contract} attributes, as written there. */
        public final TreeSet<String> contractSpecs = new TreeSet<String>();
        long bodyBytes;
    }

    /** @param relTo names in the result are relative to this dir when under it */
    public static Result read(List<Path> inputs, Path relTo, Limits l) {
        if (l == null) l = new Limits();
        Result r = new Result();
        for (Path in : inputs) {
            if (Files.isDirectory(in)) {
                List<Path> files = new ArrayList<Path>();
                try (Stream<Path> s = Files.walk(in, l.maxDepth)) {
                    s.filter(DriftSources::candidate).filter(Files::isRegularFile).limit(l.maxFiles + 1L).forEach(files::add);
                    java.util.Collections.sort(files);
                } catch (IOException | RuntimeException e) {
                    r.skipped.add(name(in, relTo) + ": " + e.getClass().getSimpleName());
                }
                for (Path f : files) {
                    if (r.read.size() + r.skipped.size() >= l.maxFiles) { r.skipped.add(name(f, relTo) + ": file limit reached"); break; }
                    file(f, relTo, l, r, false);
                }
            } else if (Files.isRegularFile(in)) {
                file(in, relTo, l, r, true);
            } else {
                r.skipped.add(name(in, relTo) + ": not found");
            }
        }
        return r;
    }

    private static final java.util.regex.Pattern CONTRACT = java.util.regex.Pattern.compile("([^\"'<>#\\r\\n]+?\\.(?:ya?ml|json))#/paths/");

    /**
     * Spec files the test files under {@code testDir} name in their {@code contract} values ({@code <spec>#/paths/…}),
     * relative to {@code testDir} with '/' separators. A spec resolves against the referring file's folder, as at run
     * time; ones that do not exist or leave {@code testDir} are dropped. Run reports don't keep the case's contract.
     */
    public static TreeSet<String> contractSpecsIn(Path testDir, Limits l) {
        if (l == null) l = new Limits();
        TreeSet<String> out = new TreeSet<String>();
        Path base;
        try {
            base = testDir.toRealPath();
        } catch (IOException e) {
            return out;
        }
        List<Path> files = new ArrayList<Path>();
        try (Stream<Path> s = Files.walk(base, 4)) {
            s.filter(p -> p.getFileName().toString().toLowerCase(Locale.ROOT).endsWith(".xml")).filter(Files::isRegularFile)
                    .limit(l.maxFiles).forEach(files::add);
        } catch (IOException | RuntimeException e) {
            return out;
        }
        for (Path f : files) {
            try {
                byte[] b = readCapped(f, 4L << 20);
                if (b == null) continue;
                java.util.regex.Matcher m = CONTRACT.matcher(new String(b, StandardCharsets.UTF_8));
                while (m.find()) {
                    String ref = m.group(1).trim().replace('\\', '/');
                    if (ref.isEmpty() || ref.indexOf('\0') >= 0) continue;
                    // as at run time: beside the referring file first, then the test dir
                    for (Path spec : new Path[] { f.getParent().resolve(ref).normalize(), base.resolve(ref).normalize() }) {
                        if (spec.startsWith(base) && Files.isRegularFile(spec)) {
                            out.add(base.relativize(spec).toString().replace('\\', '/'));
                            break;
                        }
                    }
                }
            } catch (IOException | RuntimeException e) {
                // unreadable test file: no candidates from it
            }
        }
        return out;
    }

    static boolean candidate(Path p) {
        String n = p.getFileName().toString().toLowerCase(Locale.ROOT);
        return n.endsWith(".data.json") || n.endsWith("-trace.zip") || n.endsWith(".har");
    }

    private static void file(Path f, Path relTo, Limits l, Result r, boolean explicit) {
        String n = name(f, relTo);
        String lower = f.getFileName().toString().toLowerCase(Locale.ROOT);
        try {
            if (lower.endsWith(".zip")) {
                zip(f, n, l, r);
                return;
            }
            byte[] b = readCapped(f, lower.endsWith(".har") ? l.maxHar : l.maxJson);
            if (b == null) { r.skipped.add(n + ": too large"); return; }
            JsonNode root = OM.readTree(b);
            if (root.path("log").path("entries").isArray()) {
                int c = har(root, n, null, l, r);
                r.read.add(n + " (" + c + " requests)");
            } else if ("api-report".equals(root.path("type").asText(""))) {
                int c = apiReport(root, n, l, r);
                r.read.add(n + " (" + c + " cases)");
            } else if (explicit) {
                r.skipped.add(n + ": neither an API report sidecar nor a HAR");
            }   // other sidecars (selenium, load, index) are silently not relevant
        } catch (Exception e) {
            r.skipped.add(n + ": unreadable (" + e.getClass().getSimpleName() + ")");
        }
    }

    private static void zip(Path f, String n, Limits l, Result r) throws IOException {
        try (ZipFile zf = new ZipFile(f.toFile())) {
            ZipEntry e = zf.getEntry("network.har");
            if (e == null) { r.skipped.add(n + ": no network.har"); return; }
            byte[] b = entry(zf, e, l.maxHar);
            if (b == null) { r.skipped.add(n + ": network.har too large"); return; }
            int c = har(OM.readTree(b), n, zf, l, r);
            r.read.add(n + " (" + c + " requests)");
        }
    }

    /** API report sidecar: {@code testcaseReports} is {source file: [TestCaseReport]}. Skipped cases did not run. */
    static int apiReport(JsonNode root, String source, Limits l, Result r) {
        int c = 0;
        JsonNode trs = root.path("testcaseReports");
        List<JsonNode> all = new ArrayList<JsonNode>();
        if (trs.isObject()) for (JsonNode arr : trs) for (JsonNode x : arr) all.add(x);
        else if (trs.isArray()) for (JsonNode x : trs) all.add(x);
        for (JsonNode tr : all) {
            if ("Skipped".equalsIgnoreCase(tr.path("status").asText(""))) continue;
            JsonNode tc = tr.path("testCase");
            String method = text(tr, "method", text(tc, "method", null));
            String url = text(tr, "actualUrl", text(tr, "url", text(tc, "url", null)));
            if (method == null || url == null) continue;
            LiveDrift.Observation o = new LiveDrift.Observation();
            o.method = method;
            o.url = url;
            JsonNode code = tr.get("responseStatusCode");
            o.status = code != null && code.canConvertToInt() && code.asInt() > 0 ? code.asInt() : null;
            o.contentType = header(tr.path("resHeaders"), "content-type");
            if (o.contentType == null) o.contentType = text(tr, "responseContentType", null);
            // the body is known only when the report kept it: reportResponseContent=false (and non-text bodies) leave it out
            o.body = text(tr, "responseContent", null);
            o.bodyKnown = o.status != null && o.body != null && o.body.length() <= l.maxBody && r.bodyBytes + o.body.length() <= l.maxBodies;
            if (o.bodyKnown) r.bodyBytes += o.body.length();
            else o.body = null;
            o.source = source;
            String contract = text(tc, "contract", null);
            if (contract != null && !contract.trim().isEmpty()) {
                o.contract = contract.trim();
                String sf = ContractCheck.specFile(o.contract);
                if (!sf.isEmpty()) r.contractSpecs.add(sf);
            }
            r.observations.add(o);
            c++;
        }
        return c;
    }

    /** HAR 1.2: bodies inline ({@code content.text}) or, in a GATF trace zip, stored as {@code content._file}. */
    static int har(JsonNode har, String source, ZipFile zf, Limits l, Result r) {
        int c = 0;
        for (JsonNode e : har.path("log").path("entries")) {
            JsonNode req = e.path("request"), res = e.path("response");
            String method = text(req, "method", null), url = text(req, "url", null);
            if (method == null || url == null || url.startsWith("data:") || url.startsWith("blob:")) continue;
            LiveDrift.Observation o = new LiveDrift.Observation();
            o.method = method;
            o.url = url;
            o.fromBrowser = true;
            o.source = source;
            int st = res.path("status").asInt(0);
            o.status = st > 0 ? st : null;
            JsonNode content = res.path("content");
            o.contentType = text(content, "mimeType", null);
            if (o.contentType == null || o.contentType.isEmpty()) o.contentType = headerList(res.path("headers"), "content-type");
            if (o.status != null) {
                if (content.has("text")) {
                    String t = content.path("text").asText("");
                    if ("base64".equalsIgnoreCase(content.path("encoding").asText(""))) {
                        try { t = new String(Base64.getDecoder().decode(t.replaceAll("\\s", "")), StandardCharsets.UTF_8); } catch (IllegalArgumentException x) { t = null; }
                    }
                    if (t != null && t.length() <= l.maxBody && r.bodyBytes + t.length() <= l.maxBodies) {
                        o.body = t;
                        o.bodyKnown = true;
                        r.bodyBytes += t.length();
                    }
                } else if (zf != null && content.has("_file")) {
                    String file = content.path("_file").asText("");
                    int s = file.lastIndexOf('/');
                    String sha = s >= 0 ? file.substring(s + 1) : file;
                    if (sha.matches("[0-9a-f]{40}") && r.bodyBytes < l.maxBodies) {
                        try {
                            ZipEntry be = zf.getEntry("resources/" + sha);
                            byte[] b = be == null ? null : entry(zf, be, Math.min(l.maxBody, l.maxBodies - r.bodyBytes));
                            if (b != null) {
                                o.body = new String(b, StandardCharsets.UTF_8);
                                o.bodyKnown = true;
                                r.bodyBytes += b.length;
                            }
                        } catch (IOException x) {
                            // body not readable: status is still checked
                        }
                    }
                }
            }
            r.observations.add(o);
            c++;
        }
        return c;
    }

    private static String text(JsonNode n, String field, String dflt) {
        JsonNode v = n.get(field);
        return v != null && v.isValueNode() && !v.isNull() ? v.asText() : dflt;
    }

    /** {@code resHeaders}: {name: [values]} with any name case. */
    private static String header(JsonNode headers, String name) {
        if (!headers.isObject()) return null;
        for (Iterator<Map.Entry<String, JsonNode>> it = headers.fields(); it.hasNext();) {
            Map.Entry<String, JsonNode> h = it.next();
            if (!h.getKey().equalsIgnoreCase(name)) continue;
            JsonNode v = h.getValue();
            if (v.isArray() && v.size() > 0) return v.get(0).asText();
            if (v.isValueNode()) return v.asText();
        }
        return null;
    }

    /** HAR headers: [{name, value}]. */
    private static String headerList(JsonNode headers, String name) {
        for (JsonNode h : headers) if (name.equalsIgnoreCase(h.path("name").asText(""))) return h.path("value").asText(null);
        return null;
    }

    static byte[] readCapped(Path f, long max) throws IOException {
        if (Files.size(f) > max) return null;
        try (InputStream in = Files.newInputStream(f)) {
            return capped(in, max);
        }
    }

    private static byte[] entry(ZipFile zf, ZipEntry e, long max) throws IOException {
        if (e.getSize() > max) return null;
        try (InputStream in = zf.getInputStream(e)) {
            return capped(in, max);
        }
    }

    /** null when the stream is longer than {@code max} (a zip entry's declared size can lie). */
    private static byte[] capped(InputStream in, long max) throws IOException {
        byte[] b = in.readNBytes((int) Math.min(Integer.MAX_VALUE - 8, max + 1));
        return b.length > max ? null : b;
    }

    static String name(Path p, Path relTo) {
        try {
            if (relTo != null) {
                Path a = p.toAbsolutePath().normalize(), base = relTo.toAbsolutePath().normalize();
                if (a.startsWith(base) && !a.equals(base)) return base.relativize(a).toString().replace('\\', '/');
            }
        } catch (RuntimeException e) {
            // fall through
        }
        Path fn = p.getFileName();
        return fn == null ? p.toString() : fn.toString();
    }
}
