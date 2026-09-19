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
package com.gatf.secret;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Function;
import java.util.regex.Matcher;

/**
 * Δ174: resolves {@code ${secret:...}} refs and registers every resolved value with the {@link Redactor}.
 * <p>
 * Resolution happens after Velocity templating, never before: a template is {@link #shield shielded} (each token
 * swapped for a sentinel Velocity leaves alone), evaluated, then {@link Shield#restore restored}. A secret value is
 * therefore never parsed as a template, and the multi-provider re-templating in {@code SeleniumTest.evaluate} sees it
 * at most once.
 */
public final class Secrets {

    private static final AtomicLong NONCE = new AtomicLong();
    private static volatile Function<String, String> env = System::getenv;
    private static volatile Path baseDir = null;
    private static volatile VaultClient vault = null;
    private static final Map<String, String> CACHE = new ConcurrentHashMap<>();

    private Secrets() {}

    /** Set the base dir for relative {@code file:} refs (the test-cases base path). Keeps resolved values. */
    public static void configure(Path base) {
        baseDir = base == null ? null : base.toAbsolutePath().normalize();
    }

    /** Tests only: a fake environment, a fresh Vault client and an empty cache. */
    static void reset(Function<String, String> environment, Path base) {
        env = environment == null ? System::getenv : environment;
        baseDir = base;
        vault = null;
        CACHE.clear();
        UNSAFE.clear();
    }

    /** The value of one ref body ({@code NAME}, {@code env:NAME}, {@code file:PATH}, {@code vault:MOUNT/PATH#KEY}). */
    public static String resolve(String body) {
        String v = CACHE.get(body);
        if (v != null) return v;
        SecretRef ref = SecretRef.parse(body);
        switch (ref.source) {
            case ENV: {
                v = env.apply(ref.locator);
                if (v == null) throw new SecretException("Secret " + ref + ": environment variable " + ref.locator + " is not set");
                break;
            }
            case FILE: {
                Path p = Path.of(ref.locator);
                if (!p.isAbsolute()) p = (baseDir != null ? baseDir : Path.of("").toAbsolutePath()).resolve(p);
                try {
                    v = new String(Files.readAllBytes(p.normalize()), StandardCharsets.UTF_8);
                } catch (IOException e) {
                    throw new SecretException("Secret " + ref + ": cannot read file " + p.normalize() + " (" + e.getClass().getSimpleName() + ")");
                }
                while (v.endsWith("\n") || v.endsWith("\r")) v = v.substring(0, v.length() - 1);
                break;
            }
            default: {
                VaultClient c = vault;
                if (c == null) {
                    synchronized (Secrets.class) {
                        if (vault == null) vault = new VaultClient(k -> env.apply(k));
                        c = vault;
                    }
                }
                v = c.read(ref);
            }
        }
        if (!Redactor.register(v) && v.length() > 0 && v.length() < Redactor.MIN_LENGTH) {
            org.apache.logging.log4j.LogManager.getLogger(Secrets.class).warn("Secret " + ref + " is shorter than "
                    + Redactor.MIN_LENGTH + " characters and cannot be masked; it may appear in reports, traces and logs");
        }
        if (v.indexOf('$') >= 0 || v.indexOf('#') >= 0) UNSAFE.add(v);
        CACHE.put(body, v);
        return v;
    }

    /** Replace every token in {@code text} with its value (no templating). Text without tokens is returned as is. */
    public static String expand(String text) {
        if (!SecretRef.present(text)) return text;
        Matcher m = SecretRef.TOKEN.matcher(text);
        StringBuilder b = new StringBuilder();
        while (m.find()) m.appendReplacement(b, Matcher.quoteReplacement(resolve(m.group(1))));
        m.appendTail(b);
        return b.toString();
    }

    /**
     * Resolve the refs in authored data rows (file and inline providers), in place, where they are loaded: every
     * consumer (auth provider, exec/code steps, validators) then sees the value. A value is never re-templated by a
     * later Velocity pass, because the engine shields registered values that hold {@code $} or {@code #} (see
     * {@link #shield}). A ref that arrives at run time is never resolved.
     */
    public static java.util.List<java.util.Map<String, String>> expandRows(java.util.List<java.util.Map<String, String>> rows) {
        if (rows == null) return rows;
        for (java.util.Map<String, String> row : rows) {
            if (row == null) continue;
            for (java.util.Map.Entry<String, String> e : row.entrySet()) {
                if (SecretRef.present(e.getValue())) e.setValue(expand(e.getValue()));
            }
        }
        return rows;
    }

    /** Random per JVM: captured text can't forge a shield placeholder. */
    private static final String KEY = Long.toHexString(new java.security.SecureRandom().nextLong())
            + Long.toHexString(new java.security.SecureRandom().nextLong());

    /** Resolved values that Velocity would interpret ({@code $} or {@code #}): shielded in every template. */
    private static final java.util.Set<String> UNSAFE = new java.util.concurrent.CopyOnWriteArraySet<>();

    /** A new run: values and the Vault login are fetched again (registered values stay masked). */
    public static void newRun() {
        CACHE.clear();
        vault = null;
    }

    /**
     * Resolve every ref in {@code texts} now, so a missing env var, file or an unreachable Vault stops the run before
     * any test. Returns the number of distinct refs.
     */
    public static int preflight(List<String> texts) {
        List<String> bodies = new ArrayList<>();
        for (String t : texts) for (String b : SecretRef.bodies(t)) if (!bodies.contains(b)) bodies.add(b);
        for (String b : bodies) resolve(b);
        return bodies.size();
    }

    /** Walk limits for {@link #suiteTexts}: paths visited, directory depth, bytes read. */
    static final int MAX_VISITED = 20000, MAX_DEPTH = 12;
    static final long MAX_BYTES = 64L * 1024 * 1024;

    /**
     * Collect the text of the suite: text files under {@code root} that hold a ref, skipping {@code skip} (the out
     * dir), VCS, dependency, build and log dirs, files over 4 MB, and stopping after {@link #MAX_VISITED} paths or
     * {@link #MAX_BYTES} read. Used by {@link #preflight}; a ref in a file past the limits resolves when used.
     */
    public static List<String> suiteTexts(File root, File skip, int maxFiles) {
        List<String> out = new ArrayList<>();
        if (root == null || !root.isDirectory()) return out;
        Path rootP = root.toPath().toAbsolutePath().normalize();
        Path skipP = skip == null ? null : skip.toPath().toAbsolutePath().normalize();
        long[] budget = { MAX_BYTES, Math.min(maxFiles, MAX_VISITED) };
        try {
            Files.walkFileTree(rootP, java.util.EnumSet.noneOf(java.nio.file.FileVisitOption.class), MAX_DEPTH,
                    new java.nio.file.SimpleFileVisitor<Path>() {
                @Override
                public java.nio.file.FileVisitResult preVisitDirectory(Path d, java.nio.file.attribute.BasicFileAttributes a) {
                    if (--budget[1] < 0) return java.nio.file.FileVisitResult.TERMINATE;
                    String n = d.getFileName() == null ? "" : d.getFileName().toString();
                    if (!d.equals(rootP) && (n.equals(".git") || n.equals("node_modules") || n.equals("target") || n.equals("logs")
                            || (skipP != null && d.normalize().startsWith(skipP)))) {
                        return java.nio.file.FileVisitResult.SKIP_SUBTREE;
                    }
                    return java.nio.file.FileVisitResult.CONTINUE;
                }

                @Override
                public java.nio.file.FileVisitResult visitFile(Path f, java.nio.file.attribute.BasicFileAttributes a) {
                    if (--budget[1] < 0 || budget[0] <= 0) return java.nio.file.FileVisitResult.TERMINATE;
                    if (!a.isRegularFile() || a.size() > 4L * 1024 * 1024 || !TEXT_EXT.matcher(f.getFileName().toString()).matches()) {
                        return java.nio.file.FileVisitResult.CONTINUE;
                    }
                    try {
                        budget[0] -= a.size();
                        String s = new String(Files.readAllBytes(f), StandardCharsets.UTF_8);
                        if (SecretRef.present(s)) out.add(s);
                    } catch (IOException ignored) { }
                    return java.nio.file.FileVisitResult.CONTINUE;
                }

                @Override
                public java.nio.file.FileVisitResult visitFileFailed(Path f, IOException e) {
                    return java.nio.file.FileVisitResult.CONTINUE;
                }
            });
        } catch (IOException | RuntimeException ignored) { }
        return out;
    }

    private static final java.util.regex.Pattern TEXT_EXT =
            java.util.regex.Pattern.compile("(?i).*\\.(sel|json|xml|csv|txt|yaml|yml|properties|props|tsv)$");

    // ---- shielding around Velocity ----

    /** A template with its tokens swapped for sentinels. */
    public static final class Shield {
        private final String text;
        private final String prefix;
        private final Map<Integer, String> bodies;
        private final Map<Integer, String> raw;
        Shield(String text, String prefix, Map<Integer, String> bodies, Map<Integer, String> raw) {
            this.text = text; this.prefix = prefix; this.bodies = bodies; this.raw = raw;
        }

        /** The template to evaluate: tokens replaced by sentinels without {@code $} or {@code #}. */
        public String text() { return text; }

        /**
         * Put this shield's values back into an evaluated template. Only the refs written in the template resolve: a
         * ref that a variable inserted (a captured response value, page text) stays literal text, so data can never
         * pull a secret into a request. Authored test data resolves where it is loaded ({@link #expandRows}).
         */
        public String restore(String evaluated) {
            if (evaluated == null) return null;
            StringBuilder b = new StringBuilder();
            int from = 0, at;
            while ((at = evaluated.indexOf(prefix, from)) >= 0) {
                int end = evaluated.indexOf(END, at + prefix.length());
                Integer idx = end < 0 ? null : parseIdx(evaluated.substring(at + prefix.length(), end));
                String body = idx == null ? null : bodies.get(idx);
                String value = idx == null ? null : raw.get(idx);
                if (body == null && value == null) { b.append(evaluated, from, at + 1); from = at + 1; continue; }
                b.append(evaluated, from, at).append(value != null ? value : resolve(body));
                from = end + 1;
            }
            b.append(evaluated.substring(from));
            return b.toString();
        }

        /** Put the original tokens back (no resolution): used by inner passes of an {@link #outer} evaluation. */
        public String restoreTokens(String evaluated) {
            if (evaluated == null) return null;
            String out = evaluated;
            for (Map.Entry<Integer, String> e : bodies.entrySet()) {
                out = out.replace(prefix + e.getKey() + END, "${secret:" + e.getValue() + "}");
            }
            for (Map.Entry<Integer, String> e : raw.entrySet()) out = out.replace(prefix + e.getKey() + END, e.getValue());
            return out;
        }

        private static Integer parseIdx(String s) {
            try { return Integer.valueOf(s); } catch (NumberFormatException e) { return null; }
        }
    }

    private static final ThreadLocal<int[]> OUTER = ThreadLocal.withInitial(() -> new int[1]);

    /** True while an {@link #outer} evaluation runs on this thread. */
    public static boolean inOuter() { return OUTER.get()[0] > 0; }

    /**
     * Evaluate a multi-pass template once for secrets: tokens are shielded for every pass {@code eval} makes and
     * resolved only at the end, so a value is never re-templated by a later pass (SeleniumTest.evaluate).
     */
    public static String outer(String template, java.util.function.UnaryOperator<String> eval) {
        int[] d = OUTER.get();
        d[0]++;
        try {
            Shield s = shield(template);
            String r = eval.apply(s == null ? template : s.text());
            return s == null ? r : s.restore(r);
        } finally {
            d[0]--;
        }
    }

    /**
     * One Velocity evaluation with secret tokens: shield, evaluate, restore. Inside {@link #outer} the tokens are put
     * back unresolved for the outer call; otherwise they are resolved. Tokens a variable inserted are left as text.
     */
    public static String evaluate(String template, java.util.function.UnaryOperator<String> velocity) {
        Shield s = shield(template);
        return finish(s, velocity.apply(s == null ? template : s.text()));
    }

    /** The second half of {@link #evaluate}: {@code s} is the template's shield (null if it had no token). */
    public static String finish(Shield s, String evaluated) {
        if (s == null) return evaluated;
        return inOuter() ? s.restoreTokens(evaluated) : s.restore(evaluated);
    }

    private static final char START = '';
    private static final char END = '';

    /**
     * Shield {@code template}, or return null when there is nothing to shield (the caller then evaluates it as is):
     * each ref token, and each resolved value holding {@code $} or {@code #} (inserted by an earlier pass), becomes a
     * placeholder Velocity leaves alone.
     */
    public static Shield shield(String template) {
        boolean tokens = SecretRef.present(template);
        boolean values = false;
        if (template != null && !UNSAFE.isEmpty()) for (String v : UNSAFE) if (template.contains(v)) { values = true; break; }
        if (!tokens && !values) return null;
        String prefix = START + KEY + "s" + NONCE.incrementAndGet() + ".";
        Map<Integer, String> bodies = new HashMap<>();
        Map<Integer, String> raw = new HashMap<>();
        String t = template;
        int i = 0;
        if (values) {
            List<String> vs = new ArrayList<>(UNSAFE);
            vs.sort((x, y) -> y.length() - x.length());
            for (String v : vs) {
                if (!t.contains(v)) continue;
                raw.put(i, v);
                t = t.replace(v, prefix + i + END);
                i++;
            }
        }
        if (tokens) {
            Matcher m = SecretRef.TOKEN.matcher(t);
            StringBuilder b = new StringBuilder();
            while (m.find()) {
                bodies.put(i, m.group(1));
                m.appendReplacement(b, Matcher.quoteReplacement(prefix + i + END));
                i++;
            }
            m.appendTail(b);
            t = b.toString();
        }
        return i == 0 ? null : new Shield(t, prefix, bodies, raw);
    }
}
