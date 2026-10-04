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
package com.gatf.executor.env;

import java.util.ArrayList;
import java.util.Iterator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JavaType;
import com.fasterxml.jackson.databind.JsonMappingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.introspect.BeanPropertyDefinition;
import com.fasterxml.jackson.databind.node.NullNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.fasterxml.jackson.dataformat.xml.XmlMapper;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import com.gatf.executor.core.GatfExecutorConfig;

/**
 * Δ173: environment profiles. Picks the profile for a run and overlays it on the executor config.
 * <ul>
 * <li>Selection: {@code --env} (or the UI's environment dropdown) &gt; the {@code GATF_ENV} variable &gt; the config's
 * {@code defaultProfile}. A name that is not declared fails the run before any test runs. A config that declares no
 * profiles ignores {@code GATF_ENV} (it may be set for another project), but an explicit {@code --env} still fails.</li>
 * <li>Overlay: scalars replace, maps and nested objects merge key by key, lists replace; a {@code null} inside a map removes
 * that key (a top-level {@code null} is refused). Setter aliases ({@code seleniumExecutor}) set their field.</li>
 * <li>Values are never logged or put in an error message: only the profile name and override key names are.</li>
 * </ul>
 * Pure: Jackson and the config class only. The name of the active profile is published for reports, the console,
 * JUnit and trace metadata through {@link #active()} (like {@code RunConsole}, one run per JVM at a time).
 */
public final class EnvProfiles {

    /** Environment variable that selects a profile when {@code --env} is not given. */
    public static final String ENV_VAR = "GATF_ENV";

    private static final Pattern NAME = Pattern.compile("[A-Za-z0-9][A-Za-z0-9._-]{0,63}");
    private static final Set<String> NOT_OVERRIDABLE = Set.of("profiles", "defaultProfile");
    private static final Logger LOG = LogManager.getLogger(EnvProfiles.class.getSimpleName());

    private static final ObjectMapper OM = new ObjectMapper().configure(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES, false);
    private static final XmlMapper XOM = (XmlMapper) new XmlMapper().configure(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES, false);

    private static volatile String cliEnv;
    private static volatile String active;
    private static volatile boolean activeProtected;

    private EnvProfiles() {}

    /** {@code gatf test --env NAME} (null = not given). Throws IllegalArgumentException for a malformed name. */
    public static void setCliEnv(String name) {
        cliEnv = name == null ? null : checkName(name, "--env");
    }

    /** The profile the current run uses, or null when none is active. */
    public static String active() { return active; }

    /** True when the current run's profile is marked {@code protected} (flag only; Δ201 enforces it later). */
    public static boolean activeProtected() { return active != null && activeProtected; }

    /** Validates a profile name: letters, digits, '.', '_' and '-', 1-64 characters, starting with a letter or digit. */
    public static String checkName(String name, String where) {
        String n = name == null ? "" : name.trim();
        if (!NAME.matcher(n).matches()) {
            throw new IllegalArgumentException(where + ": invalid profile name (use letters, digits, '.', '_' or '-', at most 64)");
        }
        return n;
    }

    /** Which profile was chosen and why. */
    public static final class Selection {
        public final EnvProfile profile;
        public final String source;   // "--env", "GATF_ENV" or "defaultProfile"
        Selection(EnvProfile p, String s) { profile = p; source = s; }
    }

    /**
     * Picks the profile for a run. {@code explicit} is --env or the UI choice, {@code envVar} the GATF_ENV value.
     * Returns null when no profile applies. Throws IllegalArgumentException for an unknown or malformed name and
     * for badly declared profiles (blank or duplicate names, a missing defaultProfile).
     */
    public static Selection select(EnvProfile[] profiles, String defaultProfile, String explicit, String envVar) {
        return select(profiles, defaultProfile, explicit, "--env", envVar);
    }

    /** As {@link #select(EnvProfile[], String, String, String)}; {@code explicitSource} names where {@code explicit} came from. */
    public static Selection select(EnvProfile[] profiles, String defaultProfile, String explicit, String explicitSource, String envVar) {
        List<EnvProfile> declared = declared(profiles);
        String want = null, source = null;
        if (notBlank(explicit)) { want = checkName(explicit, explicitSource); source = explicitSource; }
        else if (notBlank(envVar)) {
            if (declared.isEmpty()) {
                LOG.debug(ENV_VAR + " is set but the config declares no profiles: ignored");   // debug: such configs run exactly as before
                return null;
            }
            want = checkName(envVar, ENV_VAR); source = ENV_VAR;
        }
        else if (notBlank(defaultProfile)) { want = defaultProfile.trim(); source = "defaultProfile"; }
        if (want == null) return null;
        for (EnvProfile p : declared) {
            if (p.getName().trim().equals(want)) return new Selection(p, source);
        }
        StringBuilder names = new StringBuilder();
        for (EnvProfile p : declared) names.append(names.length() == 0 ? "" : ", ").append(p.getName().trim());
        throw new IllegalArgumentException("unknown environment profile '" + safeName(want) + "' (from " + source + "); "
                + (declared.isEmpty() ? "the config declares no profiles" : "declared: " + names));
    }

    private static List<EnvProfile> declared(EnvProfile[] profiles) {
        List<EnvProfile> out = new ArrayList<>();
        if (profiles == null) return out;
        Set<String> seen = new LinkedHashSet<>();
        for (EnvProfile p : profiles) {
            if (p == null) continue;
            String n = checkName(p.getName(), "profiles");
            if (!seen.add(n)) throw new IllegalArgumentException("profiles: duplicate profile name '" + n + "'");
            out.add(p);
        }
        return out;
    }

    /** As {@link #apply(GatfExecutorConfig, String)} with --env (if given) as the explicit choice. */
    public static void apply(GatfExecutorConfig c) {
        apply(c, null);
    }

    /**
     * Selects and overlays the profile for this run on {@code c}, once per config object, and publishes its name.
     * {@code explicit} (the UI dropdown) wins over --env, which wins over GATF_ENV and defaultProfile. A config that
     * was already resolved only republishes its profile. Throws IllegalArgumentException before any test runs.
     */
    public static void apply(GatfExecutorConfig c, String explicit) {
        if (c == null) return;
        if (c.isProfilesResolved()) {
            publish(c);
            return;
        }
        boolean ui = notBlank(explicit);
        Selection s = select(c.getProfiles(), c.getDefaultProfile(), ui ? explicit : cliEnv, ui ? "the run's env choice" : "--env",
                System.getenv(ENV_VAR));
        if (s != null) {
            Set<String> keys = overlay(c, s.profile);
            c.setActiveProfile(s.profile.getName().trim());
            c.setActiveProfileProtected(s.profile.isProtected());
            LOG.info("environment profile '" + c.getActiveProfile() + "' (from " + s.source + ")"
                    + (keys.isEmpty() ? "" : " overrides " + String.join(", ", keys)));
        }
        com.gatf.executor.matrix.MatrixRowOverlay.apply(c);   // Δ175: a matrix row's browser, data and out dir (no-op outside a matrix child)
        c.setProfilesResolved(true);
        publish(c);
    }

    private static void publish(GatfExecutorConfig c) {
        active = c.getActiveProfile();
        activeProtected = c.isActiveProfileProtected();
    }

    /** Test hook: forget --env and the published profile. */
    public static void reset() {
        cliEnv = null;
        active = null;
        activeProtected = false;
    }

    /**
     * Overlays {@code p}'s overrides on {@code c} in place and returns the top-level keys it set. Keys the config
     * does not know, and {@code profiles}/{@code defaultProfile}, are refused.
     */
    public static Set<String> overlay(GatfExecutorConfig c, EnvProfile p) {
        Set<String> keys = new LinkedHashSet<>();
        if (p.getOverrides() == null || p.getOverrides().raw == null || p.getOverrides().raw.isNull()) return keys;
        String who = "profile '" + safeName(p.getName()) + "'";
        ObjectNode patch = jsonOverlay(p.getOverrides(), who);
        ObjectNode base = OM.valueToTree(c);
        ObjectNode merged = OM.createObjectNode();
        for (Iterator<Map.Entry<String, JsonNode>> it = patch.fields(); it.hasNext();) {
            Map.Entry<String, JsonNode> e = it.next();
            merged.set(e.getKey(), merge(base.get(e.getKey()), e.getValue()));
            keys.add(e.getKey());
        }
        try {
            OM.readerForUpdating(c).readValue(merged);
        } catch (Exception ex) {
            throw new IllegalArgumentException(who + ": overrides do not fit the config" + where(ex));
        }
        return keys;
    }

    /**
     * The overrides as a JSON-shaped tree holding only the keys the profile sets, with values typed as the config
     * types them (whatever mapper read the profile). This is what the overlay applies.
     */
    public static ObjectNode jsonOverlay(EnvProfile.Overrides o, String who) {
        if (o.raw == null || !o.raw.isObject()) {
            if (o.raw == null || o.raw.isNull() || (o.raw.isTextual() && o.raw.asText().trim().isEmpty())) return OM.createObjectNode();
            throw new IllegalArgumentException(who + ": overrides must be an object of config keys");
        }
        ObjectNode raw = canonical((ObjectNode) o.raw, who);
        GatfExecutorConfig typed = typed(new EnvProfile.Overrides(raw, o.xml), who);
        ObjectNode t = OM.valueToTree(typed);
        return (ObjectNode) keep(raw, t);
    }

    /**
     * The overrides with every top-level key checked and written as the config field it sets: the setter aliases a
     * config file may use ({@code seleniumExecutor} for {@code isSeleniumExecutor}, ...) become the field name, so the
     * overlay never loses them. Unknown keys, {@code profiles}/{@code defaultProfile}, a key given twice (field and
     * alias) and a top-level {@code null} are refused.
     */
    static ObjectNode canonical(ObjectNode raw, String who) {
        Set<String> known = knownKeys(), fields = fieldKeys();
        ObjectNode out = raw.objectNode();
        for (Iterator<Map.Entry<String, JsonNode>> it = raw.fields(); it.hasNext();) {
            Map.Entry<String, JsonNode> e = it.next();
            String k = e.getKey();
            if (NOT_OVERRIDABLE.contains(k)) throw new IllegalArgumentException(who + ": '" + k + "' cannot be set by a profile");
            if (!known.contains(k)) throw new IllegalArgumentException(who + ": unknown config key '" + safeName(k) + "'");
            String f = k;
            if (!fields.contains(k)) {
                f = "is" + Character.toUpperCase(k.charAt(0)) + k.substring(1);
                if (!fields.contains(f)) throw new IllegalArgumentException(who + ": config key '" + safeName(k) + "' cannot be set by a profile");
            }
            if (out.has(f)) throw new IllegalArgumentException(who + ": '" + f + "' is set twice (as '" + f + "' and an alias)");
            if (e.getValue().isNull()) {
                throw new IllegalArgumentException(who + ": '" + f + "' is null; leave the key out to keep the config's value");
            }
            out.set(f, e.getValue());
        }
        return out;
    }

    /** The XML-shaped tree for writing overrides with an XmlMapper (lists wrapped as the config's XML has them). */
    public static JsonNode xmlShape(EnvProfile.Overrides o) throws JsonProcessingException {
        if (o.xml || o.raw == null || !o.raw.isObject()) return o.raw;
        ObjectNode raw = canonical((ObjectNode) o.raw, "profile");
        GatfExecutorConfig typed = typed(new EnvProfile.Overrides(raw, false), "profile");
        JsonNode x = XOM.readTree(XOM.writeValueAsString(typed));
        return keep(raw, x == null || !x.isObject() ? XOM.createObjectNode() : (ObjectNode) x);
    }

    /** The JSON-shaped tree for writing overrides with a JSON mapper. */
    public static JsonNode jsonShape(EnvProfile.Overrides o) {
        if (!o.xml || o.raw == null || !o.raw.isObject()) return o.raw;
        return jsonOverlay(o, "profile");
    }

    private static GatfExecutorConfig typed(EnvProfile.Overrides o, String who) {
        try {
            if (o.xml) {
                String xml = XOM.writer().withRootName("gatf-execute-config").writeValueAsString(o.raw);
                return XOM.readValue(xml, GatfExecutorConfig.class);
            }
            return OM.treeToValue(o.raw, GatfExecutorConfig.class);
        } catch (Exception ex) {
            throw new IllegalArgumentException(who + ": overrides do not fit the config" + where(ex));
        }
    }

    /** {@code typed} restricted to the keys present in {@code raw}; nested objects recurse, a key typed away is null. */
    private static JsonNode keep(ObjectNode raw, ObjectNode typed) {
        ObjectNode out = typed.objectNode();
        for (Iterator<String> it = raw.fieldNames(); it.hasNext();) {
            String k = it.next();
            JsonNode r = raw.get(k), t = typed.get(k);
            if (t == null || t.isNull()) out.set(k, NullNode.getInstance());
            else if (r.isObject() && t.isObject()) out.set(k, keep((ObjectNode) r, (ObjectNode) t));
            else out.set(k, t);
        }
        return out;
    }

    /** Objects merge key by key (a null removes the key); anything else replaces. */
    static JsonNode merge(JsonNode base, JsonNode over) {
        if (over == null) return base;
        if (base == null || !base.isObject() || !over.isObject()) return over.deepCopy();
        ObjectNode out = ((ObjectNode) base).deepCopy();
        for (Iterator<Map.Entry<String, JsonNode>> it = over.fields(); it.hasNext();) {
            Map.Entry<String, JsonNode> e = it.next();
            if (e.getValue().isNull()) out.remove(e.getKey());
            else out.set(e.getKey(), merge(out.get(e.getKey()), e.getValue()));
        }
        return out;
    }

    private static volatile Set<String> knownKeys, fieldKeys;

    /** The names the config serializes (its fields); what the overlay's typed tree holds. */
    private static Set<String> fieldKeys() {
        Set<String> k = fieldKeys;
        if (k == null) {
            k = new LinkedHashSet<>();
            JavaType t = OM.constructType(GatfExecutorConfig.class);
            for (BeanPropertyDefinition d : OM.getSerializationConfig().introspect(t).findProperties()) {
                if (d.couldSerialize()) k.add(d.getName());
            }
            fieldKeys = k;
        }
        return k;
    }

    private static Set<String> knownKeys() {
        Set<String> k = knownKeys;
        if (k == null) {
            k = new LinkedHashSet<>();
            JavaType t = OM.constructType(GatfExecutorConfig.class);
            for (BeanPropertyDefinition d : OM.getDeserializationConfig().introspect(t).findProperties()) {
                if (d.couldDeserialize()) k.add(d.getName());
            }
            knownKeys = k;
        }
        return k;
    }

    /** The JSON path of a binding error, never Jackson's message (it can quote the value). */
    private static String where(Exception ex) {
        if (!(ex instanceof JsonMappingException)) return "";
        StringBuilder b = new StringBuilder();
        for (JsonMappingException.Reference r : ((JsonMappingException) ex).getPath()) {
            if (r.getFieldName() != null) b.append(b.length() == 0 ? "" : ".").append(r.getFieldName().replaceAll("[^A-Za-z0-9_]", ""));
            else if (r.getIndex() >= 0) b.append('[').append(r.getIndex()).append(']');
        }
        return b.length() == 0 ? "" : " at " + b;
    }

    private static String safeName(String s) {
        if (s == null) return "";
        String t = s.trim();
        return NAME.matcher(t).matches() ? t : "<invalid>";
    }

    private static boolean notBlank(String s) {
        return s != null && !s.trim().isEmpty();
    }
}
