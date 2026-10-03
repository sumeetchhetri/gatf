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

import com.fasterxml.jackson.databind.ObjectMapper;
import com.gatf.executor.report.TestCaseReport;
import java.beans.Introspector;
import java.beans.PropertyDescriptor;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import org.junit.jupiter.api.Test;

/**
 * Δ187: every simple bean property of {@link GatfExecutorConfig} (the run configuration users write
 * as gatf-config.json / .xml) and of {@link TestCaseReport} (what reports and the SPA read) survives
 * a write/read through the JSON and the XML mappers the product uses. A property that silently drops
 * (a missing setter, a wrong annotation, a getter/field name mismatch) fails here by name.
 */
class ConfigRoundTripTest {

    /** Sample values per simple type; properties of other types are not round-tripped here. */
    static Object sample(Class<?> t, String name) {
        if (t == String.class) return "v-" + name;
        if (t == int.class || t == Integer.class) return 7 + name.length();
        if (t == long.class || t == Long.class) return 70L + name.length();
        if (t == boolean.class || t == Boolean.class) return Boolean.TRUE;
        if (t == double.class || t == Double.class) return 1.5;
        if (t == String[].class) return new String[] {"a-" + name, "b"};
        return null;
    }

    /** Valid values for setters that validate their input. */
    static final Map<String, Object> OVERRIDES = Map.of("browserApiSession", "send", "traceMode", "retain-on-failure",
            "perfBudgets", "lcp<2500, requests<80", "securityChecks", "fail",
            // isAuthEnabled()/isSoapAuthEnabled() are true only with extract settings of the documented shape
            "authExtractAuth", "token,json,tok", "soapAuthExtractAuth", "token,header,tok");
    static final Set<String> REJECTED = new java.util.TreeSet<>();

    /** name -> value for every property that has a getter + setter of a simple type. */
    static Map<String, Object> fill(Object bean, Set<String> skip) throws Exception {
        Map<String, Object> set = new TreeMap<>();
        for (PropertyDescriptor pd : Introspector.getBeanInfo(bean.getClass()).getPropertyDescriptors()) {
            Method w = pd.getWriteMethod();
            Method r = pd.getReadMethod();
            if (w == null || r == null || skip.contains(pd.getName())) continue;
            Object v = OVERRIDES.containsKey(pd.getName()) ? OVERRIDES.get(pd.getName()) : sample(pd.getPropertyType(), pd.getName());
            if (v == null) continue;
            try {
                w.invoke(bean, v);
            } catch (java.lang.reflect.InvocationTargetException validated) {
                REJECTED.add(pd.getName());   // a validating setter: needs an entry in OVERRIDES
                continue;
            }
            set.put(pd.getName(), v);
        }
        return set;
    }

    static List<String> lost(Object back, Map<String, Object> expected) throws Exception {
        List<String> lost = new ArrayList<>();
        for (PropertyDescriptor pd : Introspector.getBeanInfo(back.getClass()).getPropertyDescriptors()) {
            if (!expected.containsKey(pd.getName())) continue;
            Object got = pd.getReadMethod().invoke(back);
            Object want = expected.get(pd.getName());
            boolean same = want instanceof String[] ? java.util.Arrays.equals((String[]) want, (String[]) got) : want.equals(got);
            if (!same) lost.add(pd.getName() + " (wrote " + (want instanceof String[] ? java.util.Arrays.toString((String[]) want) : want)
                    + ", read " + (got instanceof String[] ? java.util.Arrays.toString((String[]) got) : got) + ")");
        }
        return lost;
    }

    /**
     * Properties that are derived or deliberately not persisted, with the reason. Anything else that does
     * not round-trip is a bug.
     */
    static final Set<String> CONFIG_SKIP = Set.of(
            "compareBaseUrlsNum", "retryCounter",   // run state: @JsonIgnore/@XmlTransient on purpose
            "activeProfile", "activeProfileProtected", "profilesResolved");   // Δ173 run state (merge)

    @Test
    void everySimpleConfigPropertySurvivesJson() throws Exception {
        roundTrip(WorkflowContextHandler.OM, "json");
    }

    @Test
    void everySimpleConfigPropertySurvivesXml() throws Exception {
        roundTrip(WorkflowContextHandler.XOM, "xml");
    }

    private void roundTrip(ObjectMapper om, String what) throws Exception {
        GatfExecutorConfig c = new GatfExecutorConfig();
        Map<String, Object> set = fill(c, CONFIG_SKIP);
        assertThat(set).as("simple properties found").hasSizeGreaterThan(40);
        assertThat(REJECTED).as("validating setters without an OVERRIDES value").isEmpty();
        String text = om.writeValueAsString(c);
        GatfExecutorConfig back = om.readValue(text, GatfExecutorConfig.class);
        List<String> lost = lost(back, set);
        // properties the mappers ignore on purpose (JsonIgnore / transient run state) are listed by name in the
        // failure; today none of the simple ones are
        assertThat(lost).as("%s round trip of GatfExecutorConfig", what).isEmpty();
    }

    @Test
    void everySimpleReportPropertySurvivesJson() throws Exception {
        TestCaseReport r = new TestCaseReport();
        Map<String, Object> set = fill(r, Set.of("testIdentifier"));
        String text = WorkflowContextHandler.OM.writeValueAsString(r);
        TestCaseReport back = WorkflowContextHandler.OM.readValue(text, TestCaseReport.class);
        assertThat(lost(back, set)).isEmpty();
    }

    @Test
    void theAuthSettingsAreSplitIntoTrimmedParts() {
        GatfExecutorConfig c = new GatfExecutorConfig();
        c.setAuthExtractAuth(" token , header , tok ");
        assertThat(c.getAuthExtractAuthParams()).containsExactly("token", "header", "tok");
        c.setSoapAuthExtractAuth("t,header,x");
        assertThat(c.getSoapAuthExtractAuthParams()).containsExactly("t", "header", "x");
    }
}
