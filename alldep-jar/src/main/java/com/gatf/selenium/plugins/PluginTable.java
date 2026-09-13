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
package com.gatf.selenium.plugins;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.function.BiFunction;

/**
 * Δ181 (Δ139 carry): which definition a seleasy plugin name resolves to, computed fresh on every load. Pure: no
 * Selenium, no class loading of its own (the caller passes the signature check).
 * <ul>
 *  <li>Order: the built-ins, then {@code plugins.txt}, then SDK v2 plugins from {@code plugins/*.jar}. The first
 *      definition of a name wins, so a built-in is never replaced.</li>
 *  <li>Names are trimmed and lower-cased ({@link Locale#ROOT}) before they are compared: {@code "Curl =x@y"} is
 *      {@code curl}, and cannot slip past the built-in (the old check compared the untrimmed name).</li>
 *  <li>Every shadowed definition is a warning that names the plugin (its class, and its jar for an SDK plugin).</li>
 *  <li>The table is the whole truth: an entry removed from {@code plugins.txt} or {@code plugins/} is gone after the
 *      next load (the old static map kept removed {@code plugins.txt} entries until the JVM restarted).</li>
 * </ul>
 */
public final class PluginTable {

    /** Signature prefix of an SDK v2 plugin ({@code v2:<name>}); resolved through PluginRegistry at run time. */
    public static final String V2 = "v2:";

    /** name → {@code class@method} (or {@code v2:<name>}), in resolution order. */
    public final Map<String, String> table;
    /** One line per entry that was skipped, each naming the entry (logged as warnings). */
    public final List<String> warnings;
    /** Duplicates of a non-built-in name: first wins, as before; logged at debug, as before (not a warning per compile). */
    public final List<String> notes;
    /** The built-in names, for callers that report them. */
    public final Set<String> builtins;

    private PluginTable(Map<String, String> table, List<String> warnings, List<String> notes, Set<String> builtins) {
        this.table = Collections.unmodifiableMap(table);
        this.warnings = Collections.unmodifiableList(warnings);
        this.notes = Collections.unmodifiableList(notes);
        this.builtins = Collections.unmodifiableSet(builtins);
    }

    /** {@code " Curl "} → {@code "curl"}; null stays null. */
    public static String norm(String name) {
        return name == null ? null : name.trim().toLowerCase(Locale.ROOT);
    }

    /**
     * @param builtinLines   {@code name=class@method} lines of the built-ins
     * @param txtLines       the lines of {@code plugins.txt} (null = no file); blank and {@code #} lines are ignored
     * @param v2             SDK v2 plugins: name → a description of where it came from (e.g. {@code acme.Greet in acme.jar})
     * @param signatureError (class, method) → null when the static method is usable, else the reason
     */
    public static PluginTable resolve(List<String> builtinLines, List<String> txtLines, Map<String, String> v2,
            BiFunction<String, String, String> signatureError) {
        Map<String, String> table = new LinkedHashMap<String, String>();
        Map<String, String> origin = new LinkedHashMap<String, String>();
        List<String> warnings = new ArrayList<String>(), notes = new ArrayList<String>();
        Set<String> builtins = new LinkedHashSet<String>();
        legacy(builtinLines, "built-in", table, origin, builtins, warnings, notes, signatureError);
        legacy(txtLines, "plugins.txt", table, origin, builtins, warnings, notes, signatureError);
        if (v2 != null) {
            for (Map.Entry<String, String> e : v2.entrySet()) {
                String name = norm(e.getKey());
                if (name == null || name.isEmpty()) continue;
                String what = "plugins/: '" + name + "' (" + e.getValue() + ")";
                if (table.containsKey(name)) {
                    (builtins.contains(name) ? warnings : notes).add(shadowed(what, name, origin.get(name), builtins));
                    continue;
                }
                table.put(name, V2 + name);
                origin.put(name, "plugins/ " + e.getValue());
            }
        }
        return new PluginTable(table, warnings, notes, builtins);
    }

    private static void legacy(List<String> lines, String source, Map<String, String> table, Map<String, String> origin,
            Set<String> builtins, List<String> warnings, List<String> notes, BiFunction<String, String, String> signatureError) {
        if (lines == null) return;
        boolean isBuiltin = source.equals("built-in");
        for (String raw : lines) {
            if (raw == null) continue;
            String line = raw.trim();
            if (line.isEmpty() || line.startsWith("#")) continue;
            int eq = line.indexOf('=');
            if (eq < 0) continue;   // as before: lines without '=' are ignored
            String name = norm(line.substring(0, eq));
            String signature = line.substring(eq + 1).trim();
            if (name.isEmpty()) {
                warnings.add(source + ": invalid plugin entry (empty name): " + line);
                continue;
            }
            String cls = signature, method = "execute";
            int at = signature.indexOf('@');
            if (at >= 0) {
                cls = signature.substring(0, at).trim();
                String[] parts = signature.split("@");
                method = parts.length > 1 ? parts[1].trim() : "";
            }
            String what = source + ": '" + name + "' (" + cls + "@" + method + ")";
            if (table.containsKey(name)) {
                (builtins.contains(name) ? warnings : notes).add(shadowed(what, name, origin.get(name), builtins));
                continue;
            }
            String err = signatureError == null ? null : signatureError.apply(cls, method);
            if (err != null) {
                warnings.add(source + ": invalid plugin '" + name + "' (" + line + "): " + err);
                continue;
            }
            table.put(name, cls + "@" + method);
            origin.put(name, isBuiltin ? "built-in" : source + " " + cls + "@" + method);
            if (isBuiltin) builtins.add(name);
        }
    }

    private static String shadowed(String what, String name, String winner, Set<String> builtins) {
        if (builtins.contains(name)) {
            return what + " has the name of a built-in plugin and is ignored: '" + name + "' stays the built-in. Rename the plugin.";
        }
        return what + " is defined twice; keeping the first definition (" + winner + ")";
    }
}
