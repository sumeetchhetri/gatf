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
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import java.util.stream.Stream;

/**
 * Δ186 feature matrix. JDK only (single-file source launcher), like tools/gen-docs.
 *
 * <pre>
 * java tools/feature-matrix/FeatureMatrix.java generate     # rewrite docs/reference/feature-matrix.md
 * java tools/feature-matrix/FeatureMatrix.java check        # what FeatureMatrixDriftTest runs; exit 1 with the problems
 * java tools/feature-matrix/FeatureMatrix.java gaps         # unmapped features, one id per line
 * java tools/feature-matrix/FeatureMatrix.java suggest [--write]   # candidate test references for unmapped features
 * java tools/feature-matrix/FeatureMatrix.java summary [jacoco.xml] [coverage-summary.json]   # CI step summary (Markdown)
 * </pre>
 *
 * The inventory is read from the sources and from the docs/reference pages tools/gen-docs generates (DocsDriftTest
 * keeps those equal to the sources). Each feature maps to tests through tools/feature-matrix/map.json plus every
 * tools/feature-matrix/map.d/*.json fragment. Unmapped features must be in allowlist.json, which may only shrink.
 */
public class FeatureMatrix {

    static final String DIR = "tools/feature-matrix/";
    static final String MAP = DIR + "map.json";
    static final String MAP_D = DIR + "map.d/";
    static final String ALLOWLIST = DIR + "allowlist.json";
    /** The Δ186 gaps, frozen: an allowlist entry must be one of them, so a closed gap can't be swapped for a new one. */
    static final String SEED = DIR + "allowlist-seed.txt";
    /** sha256 of allowlist-seed.txt (LF). Never regenerate the seed; changing it needs this constant changed too. */
    public static final String SEED_SHA256 = "d828191fdb23db6b8c824849bd429c89a3c326e96c77debbbda4b02cfa2ea223";
    static final String PAGE = "docs/reference/feature-matrix.md";

    /** Seeded by Δ186 from that day's gaps. Ratchet: only ever lower it, together with the allowlist. */
    public static final int ALLOWLIST_CEILING = 166;   // Δ230 + Δ233 + Δ240 + Δ240b + Δ240c + Δ240e + Δ240g + Δ243a: gaps closed (lowered with the list)

    /** Δ240: the share of features with tests may not fall below this (the 6.0 release gate). Ratchet: only ever raise it. */
    public static final double MIN_TESTED_PERCENT = 80.0;

    /** kind -> area title, in page order. A kind outside this map is a feature a card declares in its fragment. */
    static final Map<String, String> AREAS = new LinkedHashMap<>();
    static {
        AREAS.put("command", "Seleasy commands");
        AREAS.put("cli", "CLI commands");
        AREAS.put("flag", "CLI flags");
        AREAS.put("config", "Config fields");
        AREAS.put("rest", "REST endpoints");
        AREAS.put("route", "SPA routes");
        AREAS.put("importer", "Importers");
        AREAS.put("exporter", "Exporters");
        AREAS.put("plugin", "Plugins");
    }
    static final String DECLARED = "Declared by cards";

    static final Map<String, String> KIND_ALIASES = new LinkedHashMap<>();
    static {
        String[][] a = { { "seleasy", "command" }, { "keyword", "command" }, { "seleasy-command", "command" }, { "step", "command" },
                { "cli-command", "cli" }, { "subcommand", "cli" }, { "cli-flag", "flag" }, { "option", "flag" },
                { "config-field", "config" }, { "field", "config" }, { "endpoint", "rest" }, { "rest-endpoint", "rest" },
                { "api", "rest" }, { "spa-route", "route" }, { "ui-route", "route" }, { "import", "importer" },
                { "export", "exporter" }, { "step-plugin", "plugin" } };
        for (String[] x : a) KIND_ALIASES.put(x[0], x[1]);
    }

    /** Test roots: a test reference must resolve to a file under one of these (and match its pattern). */
    static final String[][] TEST_ROOTS = {
            { "alldep-jar/src/test/", ".*(Test|IT)\\.java|.*\\.sel" },
            { "plugin/src/test/", ".*(Test|IT)\\.java" },
            { "frontend/src/", ".*\\.test\\.(ts|tsx)" },
            { "e2e/tests/", ".*" },
            { "vscode-extension/test/", ".*\\.test\\.mjs" },
            { "tools/smoke/", "test-.*\\.mjs|.*\\.sh" },
            { "dogfood/tests/", ".*\\.sel" },
            { "sample-project/", ".*\\.sel" } };

    /** Jar command -> the class that parses it (used by suggest). */
    static final Map<String, String> CLI_CLASS = new LinkedHashMap<>();
    static {
        String[][] a = { { "test", "TestCommandArgs" }, { "docs", "DocsCli" }, { "import", "ImportCli" }, { "export", "ExportCli" },
                { "plan", "PlanCli" }, { "generate", "GenerateCli" }, { "merge-reports", "ReportMerger" }, { "mcp", "McpCli" },
                { "-configtool", "GatfConfigToolUtil" }, { "-listener", "DistributedGatfListener" } };
        for (String[] x : a) CLI_CLASS.put(x[0], x[1]);
    }

    // ------------------------------------------------------------------------------------------------ model

    public static final class Feature {
        public final String id, kind, name, source;

        Feature(String kind, String name, String source) {
            this.kind = kind;
            this.name = name;
            this.id = kind + ":" + name;
            this.source = source;
        }

        String area() {
            return AREAS.getOrDefault(kind, DECLARED);
        }
    }

    final Path repo;
    final Map<String, String> overrides = new LinkedHashMap<>();
    final List<String> problems = new ArrayList<>();
    /** id -> feature, inventory then declared. */
    final Map<String, Feature> features = new LinkedHashMap<>();
    /** id -> test refs (resolved, sorted, unique). */
    final Map<String, Set<String>> tests = new TreeMap<>();
    final Set<String> allowlist = new TreeSet<>();
    List<String> testFiles;
    /** id -> implementing class (importer, exporter) or Class@method (plugin); suggest uses it. */
    final Map<String, String> impl = new LinkedHashMap<>();

    FeatureMatrix(Path repo, Map<String, String> overrides) {
        this.repo = repo.toAbsolutePath().normalize();
        this.overrides.putAll(overrides);
    }

    // ------------------------------------------------------------------------------------------------ entry points

    public static void main(String[] args) throws Exception {
        String cmd = args.length > 0 ? args[0] : "check";
        Path repo = Paths.get(".").toAbsolutePath().normalize();
        if (!Files.isDirectory(repo.resolve("alldep-jar/src/main/java"))) {
            System.err.println("not a GATF checkout (run from the repo root): " + repo);
            System.exit(2);
        }
        switch (cmd) {
            case "generate": {
                FeatureMatrix m = load(repo, Map.of());
                Files.write(repo.resolve(PAGE), m.renderPage().getBytes(StandardCharsets.UTF_8));
                System.out.println("feature-matrix: wrote " + PAGE + " (" + m.features.size() + " features, " + m.gaps().size() + " gaps)");
                report(m.problems.stream().filter(p -> !p.startsWith(PAGE)).collect(Collectors.toList()), "generate");
                break;
            }
            case "check": {
                List<String> p = check(repo, Map.of());
                report(p, "check");
                System.out.println("feature-matrix check: ok");
                break;
            }
            case "gaps": {
                FeatureMatrix m = load(repo, Map.of());
                for (String g : m.gaps()) System.out.println(g);
                break;
            }
            case "suggest": {
                FeatureMatrix m = load(repo, Map.of());
                Map<String, List<String>> s = m.suggest();
                boolean write = args.length > 1 && args[1].equals("--write");
                if (write) {
                    m.writeSuggestions(s);
                    System.out.println("feature-matrix: added " + s.size() + " rows to " + MAP + "; review them before committing");
                } else {
                    for (Map.Entry<String, List<String>> e : s.entrySet()) System.out.println(e.getKey() + "\t" + String.join(" ", e.getValue()));
                }
                break;
            }
            case "seed-allowlist": {
                FeatureMatrix m = load(repo, Map.of());
                if (Files.exists(repo.resolve(ALLOWLIST)) && !(args.length > 1 && args[1].equals("--force"))) {
                    System.err.println(ALLOWLIST + " exists: the allowlist may only shrink (remove entries by hand)");
                    System.exit(1);
                }
                // declared features (a card's own fragment rows) never go on the allowlist
                List<String> seed = m.gaps().stream().filter(g -> AREAS.containsKey(m.features.get(g).kind)).collect(Collectors.toList());
                Files.write(repo.resolve(ALLOWLIST), renderAllowlist(seed).getBytes(StandardCharsets.UTF_8));
                Files.write(repo.resolve(SEED), ("# \u0394186 gap seed (frozen; FeatureMatrix.SEED_SHA256). allowlist.json may only hold ids listed here.\n"
                        + String.join("\n", seed) + "\n").getBytes(StandardCharsets.UTF_8));
                System.out.println("feature-matrix: seeded " + ALLOWLIST + " with " + seed.size() + " gaps");
                break;
            }
            case "summary": {
                FeatureMatrix m = load(repo, Map.of());
                System.out.print(m.summary(args.length > 1 ? repo.resolve(args[1]) : null, args.length > 2 ? repo.resolve(args[2]) : null));
                break;
            }
            default:
                System.err.println("usage: java tools/feature-matrix/FeatureMatrix.java generate|check|gaps|suggest [--write]|seed-allowlist|summary [jacoco.xml] [coverage-summary.json]");
                System.exit(2);
        }
    }

    static void report(List<String> problems, String cmd) {
        for (String p : problems) System.err.println("  " + p);
        if (!problems.isEmpty()) {
            System.err.println("feature-matrix " + cmd + ": " + problems.size() + " problem(s)");
            System.exit(1);
        }
    }

    /** Every problem: unmapped features, bad map rows, unresolvable test refs, a stale or grown allowlist, a stale page. */
    public static List<String> check(Path repo, Map<String, String> overrides) throws IOException {
        FeatureMatrix m = load(repo, overrides);
        String want = m.renderPage();
        String disk = m.read(PAGE);
        if (disk == null) m.problems.add(PAGE + ": missing; run `java tools/feature-matrix/FeatureMatrix.java generate`");
        else if (!disk.replace("\r\n", "\n").equals(want)) m.problems.add(PAGE + ": out of date; run `java tools/feature-matrix/FeatureMatrix.java generate`");
        return m.problems;
    }

    /** The inventory (id -> kind), for tests. */
    public static Map<String, String> inventory(Path repo, Map<String, String> overrides) throws IOException {
        FeatureMatrix m = load(repo, overrides);
        Map<String, String> out = new LinkedHashMap<>();
        for (Feature f : m.features.values()) out.put(f.id, f.kind);
        return out;
    }

    static FeatureMatrix load(Path repo, Map<String, String> overrides) throws IOException {
        FeatureMatrix m = new FeatureMatrix(repo, overrides);
        m.inventory();
        m.loadMaps();
        m.loadAllowlist();
        m.gate();
        return m;
    }

    // ------------------------------------------------------------------------------------------------ file access

    String read(String rel) throws IOException {
        if (overrides.containsKey(rel)) return overrides.get(rel);
        Path p = repo.resolve(rel);
        return Files.isRegularFile(p) ? new String(Files.readAllBytes(p), StandardCharsets.UTF_8) : null;
    }

    String need(String rel) throws IOException {
        String s = read(rel);
        if (s == null) throw new IOException("feature-matrix: missing input " + rel);
        if (s.startsWith("\uFEFF")) s = s.substring(1);
        return s.replace("\r\n", "\n");
    }

    boolean exists(String rel) {
        return overrides.containsKey(rel) || Files.isRegularFile(repo.resolve(rel));
    }

    List<String> fragments() throws IOException {
        Set<String> out = new TreeSet<>();
        Path d = repo.resolve(MAP_D);
        if (Files.isDirectory(d)) {
            try (Stream<Path> s = Files.list(d)) {
                s.filter(p -> p.getFileName().toString().endsWith(".json")).forEach(p -> out.add(MAP_D + p.getFileName()));
            }
        }
        for (String k : overrides.keySet()) if (k.startsWith(MAP_D) && k.endsWith(".json") && k.indexOf('/', MAP_D.length()) < 0) out.add(k);
        out.removeIf(k -> overrides.containsKey(k) && overrides.get(k) == null);
        return new ArrayList<>(out);
    }

    List<String> testFiles() throws IOException {
        if (testFiles != null) return testFiles;
        Set<String> out = new TreeSet<>();
        for (String[] root : TEST_ROOTS) {
            Path d = repo.resolve(root[0]);
            if (!Files.isDirectory(d)) continue;
            Pattern pat = Pattern.compile(root[1]);
            try (Stream<Path> s = Files.walk(d)) {
                s.filter(Files::isRegularFile).forEach(p -> {
                    String rel = repo.relativize(p).toString().replace('\\', '/');
                    if (rel.contains("/node_modules/") || rel.contains("/target/")) return;
                    if (pat.matcher(p.getFileName().toString()).matches()) out.add(rel);
                });
            }
        }
        for (String k : overrides.keySet()) if (isTestPath(k)) out.add(k);
        testFiles = new ArrayList<>(out);
        return testFiles;
    }

    static boolean isTestPath(String rel) {
        // repo-relative, forward slashes, no . or .. segments: a ref can't climb out of its test root
        if (rel.isEmpty() || rel.startsWith("/") || rel.contains("\\") || rel.contains(":") || rel.contains("//")) return false;
        for (String seg : rel.split("/")) if (seg.equals("..") || seg.equals(".")) return false;
        for (String[] root : TEST_ROOTS) {
            if (rel.startsWith(root[0]) && !rel.contains("/node_modules/") && !rel.contains("/target/")
                    && rel.substring(rel.lastIndexOf('/') + 1).matches(root[1])) return true;
        }
        return false;
    }

    // ------------------------------------------------------------------------------------------------ inventory

    void add(String kind, String name, String source) {
        Feature f = new Feature(kind, name, source);
        features.putIfAbsent(f.id, f);
    }

    void inventory() throws IOException {
        // seleasy commands: the generated catalog (tools/gen-commands) of Command.java
        Object cj = Json.parse(need("docs/seleasy/commands.json"));
        for (Object c : list(map(cj).get("commands"))) add("command", str(map(c).get("keyword")), "docs/seleasy/commands.json");

        // CLI commands and flags: docs/reference/cli.md (generated from GatfCli, the launcher and each parser)
        String cli = need("docs/reference/cli.md");
        for (String section : new String[] { "Launcher commands", "Jar commands" }) {
            for (List<String> row : table(h2(cli, section), "| Command |")) {
                String c = firstCode(row.get(0));
                if (c != null) add("cli", c, "docs/reference/cli.md");
            }
        }
        Matcher sec = Pattern.compile("(?m)^### gatf (\\S+)$").matcher(cli);
        List<int[]> starts = new ArrayList<>();
        List<String> names = new ArrayList<>();
        while (sec.find()) {
            starts.add(new int[] { sec.start() });
            names.add(sec.group(1));
        }
        for (int i = 0; i < names.size(); i++) {
            int s = starts.get(i)[0], e = i + 1 < names.size() ? starts.get(i + 1)[0] : cli.length();
            int stop = cli.indexOf("\n## ", s);
            if (stop >= 0 && stop < e) e = stop;
            for (List<String> row : table(cli.substring(s, e), "| Flag |")) {
                String f = firstCode(row.get(0));
                if (f != null && f.startsWith("-")) add("flag", names.get(i) + ":" + f, "docs/reference/cli.md");
            }
        }

        // config fields: docs/reference/configuration.md (generated from GatfExecutorConfig and the types it references)
        String conf = need("docs/reference/configuration.md");
        Matcher t = Pattern.compile("(?m)^## (\\w+)$").matcher(conf);
        List<Integer> ts = new ArrayList<>();
        List<String> tn = new ArrayList<>();
        while (t.find()) {
            ts.add(t.start());
            tn.add(t.group(1));
        }
        for (int i = 0; i < tn.size(); i++) {
            String body = conf.substring(ts.get(i), i + 1 < tn.size() ? ts.get(i + 1) : conf.length());
            for (List<String> row : table(body, "| Field | Type |")) {
                String f = firstCode(row.get(0));
                if (f != null) add("config", tn.get(i) + "." + f, "docs/reference/configuration.md");
            }
        }

        // REST endpoints: docs/reference/rest-api.md (generated from GatfConfigToolUtil routes and the handlers)
        String rest = need("docs/reference/rest-api.md");
        for (List<String> row : table(rest.substring(0, Math.max(0, rest.indexOf("\n## "))), "| Path |")) {
            String r = firstCode(row.get(0));
            if (r != null) add("rest", r, "docs/reference/rest-api.md");
        }
        Matcher rs = Pattern.compile("(?m)^## (/\\S*)").matcher(rest);
        List<Integer> rss = new ArrayList<>();
        List<String> rsn = new ArrayList<>();
        while (rs.find()) {
            rss.add(rs.start());
            rsn.add(rs.group(1));
        }
        for (int i = 0; i < rsn.size(); i++) {
            String body = rest.substring(rss.get(i), i + 1 < rsn.size() ? rss.get(i + 1) : rest.length());
            for (List<String> row : table(body, "| Value |")) {
                String v = firstCode(row.get(0));
                if (v != null) add("rest", rsn.get(i) + "#" + v, "docs/reference/rest-api.md");
            }
        }

        // SPA routes: the hash map in frontend/src/Shell.tsx
        String shell = need("frontend/src/Shell.tsx");
        int h = shell.indexOf("const HASH");
        if (h >= 0) {
            int end = shell.indexOf("};", h);
            String block = shell.substring(h, end < 0 ? shell.length() : end);
            Matcher hm = Pattern.compile("['\"](#/[\\w/-]+)['\"]\\s*:").matcher(block);
            while (hm.find()) add("route", hm.group(1), "frontend/src/Shell.tsx");
        }

        // importers: Importers.TYPES
        String imp = need("alldep-jar/src/main/java/com/gatf/imports/Importers.java");
        Matcher im = Pattern.compile("TYPES\\s*=\\s*List\\.of\\(([^)]*)\\)").matcher(imp);
        if (im.find()) for (String s : quoted(im.group(1))) add("importer", s, "alldep-jar/src/main/java/com/gatf/imports/Importers.java");
        Matcher ic = Pattern.compile("case \"(\\w+)\":[^\\n]*\\n\\s*return new (\\w+)\\(").matcher(imp);
        while (ic.find()) impl.put("importer:" + ic.group(1), ic.group(2));

        // exporters: each register(new XExporter()) in Exporters, id from the class
        String exp = need("alldep-jar/src/main/java/com/gatf/export/Exporters.java");
        Matcher em = Pattern.compile("register\\(new (\\w+)\\(\\)\\)").matcher(exp);
        while (em.find()) {
            String rel = "alldep-jar/src/main/java/com/gatf/export/" + em.group(1) + ".java";
            String src = need(rel);
            Matcher idm = Pattern.compile("String id\\(\\)\\s*\\{\\s*return\\s+\"([^\"]+)\"").matcher(src);
            Matcher idc = Pattern.compile("String ID\\s*=\\s*\"([^\"]+)\"").matcher(src);
            String id = idm.find() ? idm.group(1) : idc.find() ? idc.group(1) : em.group(1);
            add("exporter", id, rel);
            impl.put("exporter:" + id, em.group(1));
        }

        // plugins: the built-in step plugins (PluginCatalog.BUILTIN) and the plugin SDK (plugins/*.jar, PluginRegistry)
        String pc = need("alldep-jar/src/main/java/com/gatf/selenium/PluginCatalog.java");
        int b = pc.indexOf("BUILTIN");
        if (b >= 0) {
            for (String s : quoted(pc.substring(b, pc.indexOf(");", b)))) {
                if (!s.contains("=")) continue;
                String name = s.substring(0, s.indexOf('=')).trim(), target = s.substring(s.indexOf('=') + 1).trim();
                add("plugin", name, "alldep-jar/src/main/java/com/gatf/selenium/PluginCatalog.java");
                impl.put("plugin:" + name, target.substring(target.lastIndexOf('.') + 1));
            }
        }
        if (exists("alldep-jar/src/main/java/com/gatf/selenium/plugins/sdk/PluginRegistry.java")) add("plugin", "sdk", "alldep-jar/src/main/java/com/gatf/selenium/plugins/sdk/PluginRegistry.java");

        for (String kind : AREAS.keySet()) {
            if (features.values().stream().noneMatch(f -> f.kind.equals(kind))) problems.add("inventory: found no " + AREAS.get(kind).toLowerCase(Locale.ROOT) + " (did a source page change shape?)");
        }
    }

    static String h2(String md, String title) {
        int s = md.indexOf("\n## " + title + "\n");
        if (s < 0) return "";
        int e = md.indexOf("\n## ", s + 4);
        return md.substring(s, e < 0 ? md.length() : e);
    }

    /** Rows (cells) of every Markdown table in text whose header line starts with headerPrefix. */
    static List<List<String>> table(String text, String headerPrefix) {
        List<List<String>> rows = new ArrayList<>();
        String[] lines = text.split("\n", -1);
        for (int i = 0; i < lines.length; i++) {
            if (!lines[i].startsWith(headerPrefix)) continue;
            int j = i + 2;
            for (; j < lines.length && lines[j].startsWith("|"); j++) rows.add(cells(lines[j]));
            i = j;
        }
        return rows;
    }

    static List<String> cells(String line) {
        List<String> out = new ArrayList<>();
        StringBuilder cur = new StringBuilder();
        boolean code = false;
        for (int i = 1; i < line.length(); i++) {
            char c = line.charAt(i);
            if (c == '\\' && i + 1 < line.length() && line.charAt(i + 1) == '|') {
                cur.append('|');
                i++;
            } else if (c == '`') {
                code = !code;
                cur.append(c);
            } else if (c == '|' && !code) {
                out.add(cur.toString().trim());
                cur.setLength(0);
            } else cur.append(c);
        }
        return out;
    }

    static String firstCode(String cell) {
        int s = cell.indexOf('`');
        if (s < 0) return null;
        int e = cell.indexOf('`', s + 1);
        return e < 0 ? null : cell.substring(s + 1, e);
    }

    static List<String> quoted(String s) {
        List<String> out = new ArrayList<>();
        Matcher m = Pattern.compile("\"((?:[^\"\\\\]|\\\\.)*)\"").matcher(s);
        while (m.find()) out.add(m.group(1));
        return out;
    }

    // ------------------------------------------------------------------------------------------------ maps

    /** Normalises a map row to an id: "kind:name"; a known kind's alias is accepted, and a bare name gets the row's kind. */
    String normalise(String id, String kind) {
        String k = kind == null ? null : kind.trim().toLowerCase(Locale.ROOT);
        if (k != null) k = KIND_ALIASES.getOrDefault(k, k);
        int c = id.indexOf(':');
        if (c > 0) {
            String pre = id.substring(0, c).toLowerCase(Locale.ROOT);
            pre = KIND_ALIASES.getOrDefault(pre, pre);
            if (AREAS.containsKey(pre) || pre.equals(k)) return pre + ":" + id.substring(c + 1);
        }
        if (k == null || k.isEmpty()) return id;
        return k + ":" + id;
    }

    void loadMaps() throws IOException {
        List<String> files = new ArrayList<>();
        if (exists(MAP)) files.add(MAP);
        else problems.add(MAP + ": missing");
        files.addAll(fragments());
        for (String file : files) {
            Object doc;
            try {
                doc = Json.parse(need(file));
            } catch (RuntimeException e) {
                problems.add(file + ": not valid JSON (" + e.getMessage() + ")");
                continue;
            }
            if (!(doc instanceof Map) || !(map(doc).get("features") instanceof List)) {
                problems.add(file + ": expected {\"features\": [{\"id\", \"kind\", \"tests\": [...]}]}");
                continue;
            }
            for (Object o : list(map(doc).get("features"))) {
                if (!(o instanceof Map) || !(map(o).get("id") instanceof String)) {
                    problems.add(file + ": a row has no string id");
                    continue;
                }
                Map<String, Object> row = map(o);
                String id = normalise(str(row.get("id")), row.get("kind") instanceof String ? str(row.get("kind")) : null);
                int c = id.indexOf(':');
                String kind = c > 0 ? id.substring(0, c) : "";
                if (c <= 0 || c == id.length() - 1) {
                    problems.add(file + ": " + row.get("id") + ": give a kind (\"kind\" or an id like command:goto)");
                    continue;
                }
                if (AREAS.containsKey(kind)) {
                    if (!features.containsKey(id)) {
                        final String want = id;
                        String ci = features.keySet().stream().filter(x -> x.equalsIgnoreCase(want)).findFirst().orElse(null);
                        if (ci == null) {
                            problems.add(file + ": " + id + " is not in the inventory (" + AREAS.get(kind) + "); see tools/feature-matrix/README.md for ids");
                            continue;
                        }
                        id = ci;
                    }
                } else if (Boolean.TRUE.equals(row.get("declared"))) {
                    features.putIfAbsent(id, new Feature(kind, id.substring(c + 1), file));
                } else {
                    problems.add(file + ": " + id + ": unknown kind '" + kind + "' (one of " + String.join(", ", AREAS.keySet())
                            + "); a feature the inventory can't see needs \"declared\": true");
                    continue;
                }
                Object tl = row.get("tests");
                if (!(tl instanceof List) || list(tl).isEmpty()) {
                    problems.add(file + ": " + id + ": no tests listed (leave an untested inventory feature out of the map)");
                    continue;
                }
                for (Object t : list(tl)) {
                    String ref = t instanceof String ? resolve(file, id, (String) t) : null;
                    if (!(t instanceof String)) problems.add(file + ": " + id + ": test reference " + t + " is not a string");
                    if (ref != null) tests.computeIfAbsent(id, x -> new TreeSet<>()).add(ref);
                }
            }
        }
    }

    /** A test reference: a repo path under a test root, or a unique test file name (with or without extension), plus an optional #member. */
    String resolve(String file, String id, String ref) throws IOException {
        String path = ref, member = null;
        int hash = ref.indexOf('#');
        if (hash >= 0) {
            path = ref.substring(0, hash);
            member = ref.substring(hash + 1);
        }
        String rel;
        if (path.contains("/")) {
            if (!isTestPath(path)) {
                problems.add(file + ": " + id + ": " + ref + " is not under a test root (" + Stream.of(TEST_ROOTS).map(r -> r[0]).collect(Collectors.joining(", ")) + ")");
                return null;
            }
            if (!exists(path)) {
                problems.add(file + ": " + id + ": test " + path + " does not exist");
                return null;
            }
            rel = path;
        } else {
            final String base = path;
            List<String> hits = testFiles().stream().filter(f -> {
                String n = f.substring(f.lastIndexOf('/') + 1);
                return n.equals(base) || (n.indexOf('.') > 0 && n.substring(0, n.indexOf('.')).equals(base));
            }).collect(Collectors.toList());
            if (hits.size() != 1) {
                problems.add(file + ": " + id + ": test " + ref + (hits.isEmpty() ? " matches no test file" : " is ambiguous " + hits + "; use the path"));
                return null;
            }
            rel = hits.get(0);
        }
        if (member != null) {
            String text = read(rel);
            if (member.isEmpty() || text == null || !Pattern.compile("(?<![\\w$])" + Pattern.quote(member) + "(?![\\w$])").matcher(text).find()) {
                problems.add(file + ": " + id + ": " + rel + " has no member '" + member + "'");
                return null;
            }
            return rel + "#" + member;
        }
        return rel;
    }

    void loadAllowlist() throws IOException {
        String s = read(ALLOWLIST);
        if (s == null) {
            problems.add(ALLOWLIST + ": missing");
            return;
        }
        Object doc = Json.parse(s.replace("\r\n", "\n"));
        Object g = doc instanceof Map ? map(doc).get("gaps") : null;
        if (!(g instanceof List)) {
            problems.add(ALLOWLIST + ": expected {\"gaps\": [ids]}");
            return;
        }
        for (Object o : list(g)) {
            if (!(o instanceof String)) problems.add(ALLOWLIST + ": " + o + " is not a string");
            else if (!allowlist.add((String) o)) problems.add(ALLOWLIST + ": " + o + " is listed twice");
        }
    }

    void checkSeed() throws IOException {
        String seed = read(SEED);
        if (seed == null) {
            problems.add(SEED + ": missing");
            return;
        }
        seed = seed.replace("\r\n", "\n");
        String sha;
        try {
            byte[] d = java.security.MessageDigest.getInstance("SHA-256").digest(seed.getBytes(StandardCharsets.UTF_8));
            StringBuilder h = new StringBuilder();
            for (byte x : d) h.append(String.format("%02x", x));
            sha = h.toString();
        } catch (java.security.NoSuchAlgorithmException e) {
            throw new IOException(e);
        }
        if (!sha.equals(SEED_SHA256)) problems.add(SEED + ": changed (sha256 " + sha + "); the Δ186 seed is frozen");
        Set<String> ids = new TreeSet<>();
        for (String l : seed.split("\n")) if (!l.isBlank() && !l.startsWith("#")) ids.add(l.trim());
        for (String a : allowlist) if (!ids.contains(a)) problems.add(ALLOWLIST + ": " + a + " was not a gap on the Δ186 seed day; a new feature needs a test, not an allowlist entry");
    }

    void gate() throws IOException {
        checkSeed();
        for (Feature f : features.values()) {
            boolean mapped = tests.containsKey(f.id);
            if (!mapped && !allowlist.contains(f.id)) {
                problems.add(f.id + ": no test reference (map it in " + MAP_D + "<NNN>.json; the allowlist may not grow)");
            }
        }
        for (String a : allowlist) {
            if (!features.containsKey(a)) problems.add(ALLOWLIST + ": " + a + " is not a feature any more; remove it");
            else if (tests.containsKey(a)) problems.add(ALLOWLIST + ": " + a + " now has tests; remove it (the allowlist only shrinks)");
            else if (!AREAS.containsKey(features.get(a).kind)) problems.add(ALLOWLIST + ": " + a + " is a declared feature; declared features need tests");
        }
        if (allowlist.size() > ALLOWLIST_CEILING) {
            problems.add(ALLOWLIST + ": " + allowlist.size() + " entries, ceiling " + ALLOWLIST_CEILING + " (the allowlist may only shrink)");
        }
        long tested = features.keySet().stream().filter(tests::containsKey).count();
        if (!features.isEmpty() && tested * 100.0 / features.size() < MIN_TESTED_PERCENT) {
            problems.add("features with tests: " + tested + " of " + features.size() + " (" + pct((int) tested, features.size())
                    + "), below the " + MIN_TESTED_PERCENT + " % floor (FeatureMatrix.MIN_TESTED_PERCENT)");
        }
    }

    List<String> gaps() {
        return features.values().stream().filter(f -> !tests.containsKey(f.id)).map(f -> f.id).collect(Collectors.toList());
    }

    // ------------------------------------------------------------------------------------------------ page

    String renderPage() {
        StringBuilder b = new StringBuilder();
        b.append("---\ntitle: Feature matrix\nsidebar_position: 7\n---\n\n# Feature matrix\n\n");
        b.append("> Generated by `tools/feature-matrix` from the GATF sources and the test map. Do not edit this page by hand: add test references in `tools/feature-matrix/map.d/<NNN>.json`, then run `java tools/feature-matrix/FeatureMatrix.java generate`.\n\n");
        b.append("Every user-facing feature of GATF (seleasy commands, CLI commands and flags, config fields, server REST endpoints, console routes, importers, exporters and plugins) with the tests that exercise it: JUnit classes, vitest files, Playwright e2e specs and the codegen corpus scripts. A feature with no test is a gap. `FeatureMatrixDriftTest` fails when a new feature has no test, and the list of today's gaps may only shrink.\n\n");
        Map<String, List<Feature>> byArea = byArea();
        b.append("| Area | Features | With tests | Gaps | Covered |\n|---|---|---|---|---|\n");
        int tf = 0, tt = 0;
        for (Map.Entry<String, List<Feature>> e : byArea.entrySet()) {
            int n = e.getValue().size(), w = (int) e.getValue().stream().filter(f -> tests.containsKey(f.id)).count();
            tf += n;
            tt += w;
            b.append("| ").append(e.getKey()).append(" | ").append(n).append(" | ").append(w).append(" | ").append(n - w).append(" | ").append(pct(w, n)).append(" |\n");
        }
        b.append("| **Total** | ").append(tf).append(" | ").append(tt).append(" | ").append(tf - tt).append(" | ").append(pct(tt, tf)).append(" |\n\n");
        for (Map.Entry<String, List<Feature>> e : byArea.entrySet()) {
            b.append("## ").append(e.getKey()).append("\n\n| Feature | Tests |\n|---|---|\n");
            for (Feature f : e.getValue()) {
                Set<String> t = tests.get(f.id);
                b.append("| ").append(code(f.name)).append(" | ");
                b.append(t == null ? "*gap*" : t.stream().map(FeatureMatrix::shortRef).map(FeatureMatrix::code).collect(Collectors.joining(", ")));
                b.append(" |\n");
            }
            b.append("\n");
        }
        b.append("## Gap list\n\nThe unmapped features, as ids (`tools/feature-matrix/allowlist.json`):\n\n```text\n");
        for (String g : gaps()) b.append(g).append("\n");
        b.append("```\n");
        return b.toString();
    }

    Map<String, List<Feature>> byArea() {
        Map<String, List<Feature>> out = new LinkedHashMap<>();
        for (String a : AREAS.values()) out.put(a, new ArrayList<>());
        for (Feature f : features.values()) out.computeIfAbsent(f.area(), x -> new ArrayList<>()).add(f);
        out.values().removeIf(List::isEmpty);
        return out;
    }

    static String shortRef(String ref) {
        String p = ref, m = "";
        int h = ref.indexOf('#');
        if (h >= 0) {
            p = ref.substring(0, h);
            m = ref.substring(h);
        }
        String n = p.substring(p.lastIndexOf('/') + 1);
        if (n.endsWith(".java")) n = n.substring(0, n.length() - 5);
        return n + m;
    }

    static String code(String s) {
        String esc = s.replace("|", "\\|");
        return s.contains("`") ? "`` " + esc + " ``" : "`" + esc + "`";
    }

    static String pct(int a, int n) {
        return n == 0 ? "-" : String.format(Locale.ROOT, "%.1f %%", 100.0 * a / n);
    }

    static String renderAllowlist(List<String> gaps) {
        StringBuilder b = new StringBuilder("{\n  \"_note\": \"Δ186 gap allowlist: features with no test reference on the day the gate was added. It may only shrink: map a feature in map.d/<NNN>.json and delete its line here. FeatureMatrix.ALLOWLIST_CEILING caps its size.\",\n  \"gaps\": [\n");
        for (int i = 0; i < gaps.size(); i++) b.append("    ").append(Json.quote(gaps.get(i))).append(i + 1 < gaps.size() ? ",\n" : "\n");
        return b.append("  ]\n}\n").toString();
    }

    // ------------------------------------------------------------------------------------------------ CI summary

    String summary(Path jacocoXml, Path vitestSummary) throws IOException {
        StringBuilder b = new StringBuilder("## Feature matrix\n\n| Area | Features | Gaps |\n|---|---|---|\n");
        for (Map.Entry<String, List<Feature>> e : byArea().entrySet()) {
            long g = e.getValue().stream().filter(f -> !tests.containsKey(f.id)).count();
            b.append("| ").append(e.getKey()).append(" | ").append(e.getValue().size()).append(" | ").append(g).append(" |\n");
        }
        b.append("\n## Coverage\n\n| Suite | Lines | Branches | Functions |\n|---|---|---|---|\n");
        if (jacocoXml != null && Files.isRegularFile(jacocoXml)) {
            // the report-level counters are the last of each type in jacoco.xml (JaCoCo's own bundle numbers; summing
            // the per-class csv double-counts lines shared by a class and its inner classes/lambdas)
            String x = new String(Files.readAllBytes(jacocoXml), StandardCharsets.UTF_8);
            Map<String, long[]> c = new LinkedHashMap<>();
            Matcher cm = Pattern.compile("<counter type=\"(\\w+)\" missed=\"(\\d+)\" covered=\"(\\d+)\"/>").matcher(x);
            while (cm.find()) c.put(cm.group(1), new long[] { Long.parseLong(cm.group(2)), Long.parseLong(cm.group(3)) });
            b.append("| Backend (JaCoCo) | ").append(jpct(c, "LINE")).append(" | ").append(jpct(c, "BRANCH")).append(" | ").append(jpct(c, "METHOD")).append(" (methods) |\n");
        } else b.append("| Backend (JaCoCo) | not run | | |\n");
        if (vitestSummary != null && Files.isRegularFile(vitestSummary)) {
            Map<String, Object> total = map(map(Json.parse(new String(Files.readAllBytes(vitestSummary), StandardCharsets.UTF_8))).get("total"));
            b.append("| Frontend (vitest) | ").append(vpct(total, "lines")).append(" | ").append(vpct(total, "branches")).append(" | ").append(vpct(total, "functions")).append(" |\n");
        } else b.append("| Frontend (vitest) | not run | | |\n");
        return b.toString();
    }

    static String jpct(Map<String, long[]> c, String type) {
        long[] v = c.get(type);
        return v == null ? "-" : pctL(v[1], v[0] + v[1]);
    }

    static String pctL(long a, long n) {
        return n == 0 ? "-" : String.format(Locale.ROOT, "%.2f %% (%d/%d)", 100.0 * a / n, a, n);
    }

    static String vpct(Map<String, Object> total, String k) {
        Map<String, Object> m = map(total.get(k));
        return String.format(Locale.ROOT, "%.2f %% (%d/%d)", ((Number) m.get("pct")).doubleValue(), ((Number) m.get("covered")).longValue(), ((Number) m.get("total")).longValue());
    }

    // ------------------------------------------------------------------------------------------------ suggest (seeding aid)

    /**
     * Candidate tests for each unmapped inventory feature, by plain text evidence (a corpus line that starts with the
     * keyword, a test that names the flag together with its parser, ...). Seeding aid only: a human reviews the rows.
     */
    Map<String, List<String>> suggest() throws IOException {
        Map<String, String> text = new LinkedHashMap<>();
        for (String f : testFiles()) {
            // drift tests name features only to check the docs; they are not evidence that a feature works
            if (f.matches(".*\\.(java|ts|tsx|mjs|js|sel|sh|py)$") && !f.endsWith("DriftTest.java")) text.put(f, read(f));
        }
        List<String> keywords = features.values().stream().filter(f -> f.kind.equals("command")).map(f -> f.name).collect(Collectors.toList());
        Map<String, Set<String>> cmdHits = new TreeMap<>();
        for (Map.Entry<String, String> e : text.entrySet()) {
            if (!e.getKey().endsWith(".sel")) continue;
            for (String line : e.getValue().split("\r?\n")) {
                String kw = longestKeyword(line.trim(), keywords);
                if (kw != null) cmdHits.computeIfAbsent("command:" + kw, x -> new TreeSet<>(this::preferCorpus)).add(e.getKey());
            }
        }
        Map<String, List<String>> out = new LinkedHashMap<>();
        for (Feature f : features.values()) {
            if (tests.containsKey(f.id) || !AREAS.containsKey(f.kind)) continue;
            Set<String> hits = new TreeSet<>(this::preferCorpus);
            switch (f.kind) {
                case "command":
                    hits.addAll(cmdHits.getOrDefault(f.id, Set.of()));
                    break;
                case "cli": {
                    String cls = CLI_CLASS.get(f.name);
                    for (Map.Entry<String, String> e : text.entrySet()) {
                        String n = e.getKey().substring(e.getKey().lastIndexOf('/') + 1);
                        if (!e.getKey().endsWith(".java")) continue;
                        if (cls != null && (n.startsWith(cls) || e.getValue().contains(cls + ".") || e.getValue().contains("new " + cls + "(")))
                            hits.add(e.getKey());
                        else if (e.getValue().contains("GatfCli.main(") && e.getValue().contains("\"" + f.name + "\"")) hits.add(e.getKey());
                    }
                    break;
                }
                case "flag": {
                    String cmd = f.name.substring(0, f.name.indexOf(':')), flag = f.name.substring(f.name.indexOf(':') + 1);
                    String cls = CLI_CLASS.get(cmd);
                    if (cls == null) break;
                    // a test of only this parser that names the flag; a test of several parsers must pass it in a call to this one
                    Pattern call = Pattern.compile("\\b" + cls + "\\.\\w+\\([^;]*\"" + Pattern.quote(flag) + "\"");
                    for (Map.Entry<String, String> e : text.entrySet()) {
                        String v = e.getValue();
                        if (!e.getKey().endsWith(".java") || !v.contains(cls) || !v.contains("\"" + flag + "\"")) continue;
                        long parsers = CLI_CLASS.values().stream().filter(c -> Pattern.compile("\\b" + c + "\\b").matcher(v).find()).count();
                        if (parsers <= 1 || call.matcher(v).find()) hits.add(e.getKey());
                    }
                    break;
                }
                case "config": {
                    String type = f.name.substring(0, f.name.indexOf('.')), field = f.name.substring(f.name.indexOf('.') + 1);
                    String cap = Character.toUpperCase(field.charAt(0)) + field.substring(1);
                    Pattern use = Pattern.compile("\\.(set|get|is)" + Pattern.quote(cap) + "\\(|\"" + Pattern.quote(field) + "\"");
                    for (Map.Entry<String, String> e : text.entrySet()) {
                        if (e.getKey().endsWith(".java") && e.getValue().contains(type) && use.matcher(e.getValue()).find()) hits.add(e.getKey());
                    }
                    break;
                }
                case "rest": {
                    String route = f.name, value = null;
                    int h = route.indexOf('#');
                    if (h >= 0) {
                        value = route.substring(h + 1);
                        route = route.substring(0, h);
                    }
                    Pattern rp = Pattern.compile("[\"'`]" + Pattern.quote(route.equals("/") ? "/\"" : route) + (route.equals("/") ? "" : "(?![\\w-])"));
                    Pattern vp = value == null ? null
                            : route.equals("/api") ? Pattern.compile(Pattern.quote("/api/" + value) + "(?![\\w-])")
                            : Pattern.compile("=" + Pattern.quote(value) + "(?![\\w-])|\"" + Pattern.quote(value) + "\"");
                    for (Map.Entry<String, String> e : text.entrySet()) {
                        // only tests that drive the server: ui/* tests, ITs, handler tests and the e2e specs
                        boolean be = e.getKey().startsWith("e2e/") || e.getKey().contains("/com/gatf/ui/") || e.getKey().endsWith("IT.java")
                                || (e.getKey().endsWith(".java") && Pattern.compile("Gatf\\w+Handler|GatfConfigToolUtil").matcher(e.getValue()).find());
                        if (!be) continue;
                        String s = e.getValue();
                        if (vp != null && route.equals("/api") ? vp.matcher(s).find() : rp.matcher(s).find() && (vp == null || vp.matcher(s).find())) hits.add(e.getKey());
                    }
                    break;
                }
                case "route": {
                    Pattern rp = Pattern.compile(Pattern.quote(f.name) + "(?![\\w-])");
                    for (Map.Entry<String, String> e : text.entrySet()) {
                        if ((e.getKey().startsWith("frontend/") || e.getKey().startsWith("e2e/")) && rp.matcher(e.getValue()).find()) hits.add(e.getKey());
                    }
                    break;
                }
                case "importer":
                case "exporter": {
                    // a call through the registry with this id, or the implementing class constructed directly
                    String cls = impl.get(f.id);
                    String reg = f.kind.equals("importer") ? "Importers\\.importSource" : "Exporters\\.(?:export|get)";
                    String ids = Pattern.quote("\"" + f.name + "\"") + (f.name.equals("openapi") ? "|\"swagger\"" : "") + (cls != null ? "|" + cls + "\\.ID\\b" : "");
                    Pattern use = Pattern.compile(reg + "\\(\\s*(?:" + ids + ")" + (cls != null ? "|new " + cls + "\\(" : ""));
                    for (Map.Entry<String, String> e : text.entrySet()) {
                        if (e.getKey().endsWith(".java") && use.matcher(e.getValue()).find()) hits.add(e.getKey());
                    }
                    break;
                }
                case "plugin": {
                    if (f.name.equals("sdk")) {
                        for (String k : text.keySet()) if (k.contains("/com/gatf/selenium/plugins/sdk/")) hits.add(k);
                        break;
                    }
                    // the plugin's Class@method called directly
                    String t = impl.get(f.id);
                    if (t == null || !t.contains("@")) break;
                    Pattern use = Pattern.compile("\\b" + Pattern.quote(t.substring(0, t.indexOf('@'))) + "\\." + Pattern.quote(t.substring(t.indexOf('@') + 1)) + "\\(");
                    for (Map.Entry<String, String> e : text.entrySet()) {
                        if (e.getKey().endsWith(".java") && use.matcher(e.getValue()).find()) hits.add(e.getKey());
                    }
                    break;
                }
                default:
            }
            if (!hits.isEmpty()) out.put(f.id, hits.stream().limit(3).collect(Collectors.toList()));
        }
        return out;
    }

    /** Corpus scripts and focused unit tests first, then the rest alphabetically. */
    int preferCorpus(String a, String b) {
        int ra = rank(a), rb = rank(b);
        return ra != rb ? Integer.compare(ra, rb) : a.compareTo(b);
    }

    static int rank(String p) {
        if (p.contains("/codegen-corpus/")) return 0;
        if (p.endsWith("Test.java")) return 1;
        if (p.contains(".test.")) return 2;
        return 3;
    }

    static String longestKeyword(String line, List<String> keywords) {
        String best = null;
        String low = line.toLowerCase(Locale.ROOT);
        for (String kw : keywords) {
            String k = kw.toLowerCase(Locale.ROOT);
            if (!low.startsWith(k)) continue;
            if (Character.isLetterOrDigit(k.charAt(k.length() - 1)) && low.length() > k.length()) {
                char n = low.charAt(k.length());
                if (Character.isLetterOrDigit(n) || n == '-' || n == '_') continue;
            }
            if (best == null || k.length() > best.length()) best = kw;
        }
        return best;
    }

    void writeSuggestions(Map<String, List<String>> s) throws IOException {
        Object doc = exists(MAP) ? Json.parse(need(MAP)) : null;
        List<Object> rows = doc instanceof Map && map(doc).get("features") instanceof List ? new ArrayList<>(list(map(doc).get("features"))) : new ArrayList<>();
        for (Map.Entry<String, List<String>> e : s.entrySet()) {
            Map<String, Object> r = new LinkedHashMap<>();
            r.put("id", e.getKey());
            r.put("kind", e.getKey().substring(0, e.getKey().indexOf(':')));
            r.put("tests", new ArrayList<Object>(e.getValue()));
            rows.add(r);
        }
        Files.write(repo.resolve(MAP), renderMap(rows).getBytes(StandardCharsets.UTF_8));
    }

    static String renderMap(List<Object> rows) {
        StringBuilder b = new StringBuilder("{\n  \"features\": [\n");
        for (int i = 0; i < rows.size(); i++) {
            Map<String, Object> r = map(rows.get(i));
            b.append("    {\"id\": ").append(Json.quote(str(r.get("id")))).append(", \"kind\": ").append(Json.quote(str(r.get("kind")))).append(", \"tests\": [");
            List<Object> t = list(r.get("tests"));
            for (int j = 0; j < t.size(); j++) b.append(j > 0 ? ", " : "").append(Json.quote(str(t.get(j))));
            b.append("]}").append(i + 1 < rows.size() ? ",\n" : "\n");
        }
        return b.append("  ]\n}\n").toString();
    }

    // ------------------------------------------------------------------------------------------------ JSON

    @SuppressWarnings("unchecked")
    static Map<String, Object> map(Object o) {
        if (!(o instanceof Map)) throw new IllegalArgumentException("expected a JSON object");
        return (Map<String, Object>) o;
    }

    @SuppressWarnings("unchecked")
    static List<Object> list(Object o) {
        if (!(o instanceof List)) throw new IllegalArgumentException("expected a JSON array");
        return (List<Object>) o;
    }

    static String str(Object o) {
        if (!(o instanceof String)) throw new IllegalArgumentException("expected a JSON string");
        return (String) o;
    }

    /** Minimal strict JSON reader (objects keep their key order) and string quoting. */
    static final class Json {
        final String s;
        int i;

        Json(String s) {
            this.s = s;
        }

        static Object parse(String s) {
            Json j = new Json(s);
            j.ws();
            Object v = j.value();
            j.ws();
            if (j.i != s.length()) throw j.err("trailing text");
            return v;
        }

        RuntimeException err(String m) {
            int line = 1;
            for (int k = 0; k < Math.min(i, s.length()); k++) if (s.charAt(k) == '\n') line++;
            return new IllegalArgumentException(m + " at line " + line);
        }

        void ws() {
            while (i < s.length() && Character.isWhitespace(s.charAt(i))) i++;
        }

        Object value() {
            if (i >= s.length()) throw err("unexpected end");
            char c = s.charAt(i);
            if (c == '{') {
                i++;
                Map<String, Object> m = new LinkedHashMap<>();
                ws();
                if (peek('}')) return m;
                do {
                    ws();
                    if (i >= s.length() || s.charAt(i) != '"') throw err("expected a key");
                    String k = string();
                    ws();
                    expect(':');
                    ws();
                    if (m.put(k, value()) != null) throw err("duplicate key " + k);
                    ws();
                } while (peek(','));
                expect('}');
                return m;
            }
            if (c == '[') {
                i++;
                List<Object> l = new ArrayList<>();
                ws();
                if (peek(']')) return l;
                do {
                    ws();
                    l.add(value());
                    ws();
                } while (peek(','));
                expect(']');
                return l;
            }
            if (c == '"') return string();
            for (String lit : new String[] { "true", "false", "null" }) {
                if (s.startsWith(lit, i)) {
                    i += lit.length();
                    return lit.equals("null") ? null : Boolean.valueOf(lit);
                }
            }
            int st = i;
            while (i < s.length() && "+-0123456789.eE".indexOf(s.charAt(i)) >= 0) i++;
            if (st == i) throw err("unexpected '" + c + "'");
            return Double.valueOf(s.substring(st, i));
        }

        boolean peek(char c) {
            if (i < s.length() && s.charAt(i) == c) {
                i++;
                return true;
            }
            return false;
        }

        void expect(char c) {
            if (!peek(c)) throw err("expected '" + c + "'");
        }

        String string() {
            expect('"');
            StringBuilder b = new StringBuilder();
            while (true) {
                if (i >= s.length()) throw err("unterminated string");
                char c = s.charAt(i++);
                if (c == '"') return b.toString();
                if (c == '\\') {
                    if (i >= s.length()) throw err("unterminated string");
                    char e = s.charAt(i++);
                    switch (e) {
                        case 'n': b.append('\n'); break;
                        case 't': b.append('\t'); break;
                        case 'r': b.append('\r'); break;
                        case 'b': b.append('\b'); break;
                        case 'f': b.append('\f'); break;
                        case 'u':
                            if (i + 4 > s.length()) throw err("bad \\u escape");
                            b.append((char) Integer.parseInt(s.substring(i, i + 4), 16));
                            i += 4;
                            break;
                        default: b.append(e);
                    }
                } else b.append(c);
            }
        }

        static String quote(String v) {
            StringBuilder b = new StringBuilder("\"");
            for (char c : v.toCharArray()) {
                if (c == '"' || c == '\\') b.append('\\').append(c);
                else if (c == '\n') b.append("\\n");
                else if (c < 0x20) b.append(String.format("\\u%04x", (int) c));
                else b.append(c);
            }
            return b.append('"').toString();
        }
    }
}
