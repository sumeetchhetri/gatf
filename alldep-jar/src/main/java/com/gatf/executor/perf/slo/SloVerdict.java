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
package com.gatf.executor.perf.slo;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import com.gatf.executor.perf.slo.SloEvaluator.Outcome;
import com.gatf.executor.perf.slo.SloEvaluator.Status;

/**
 * Δ169: a run's SLO verdict and its renderings: the report/JSON map, JUnit XML, GitHub Actions annotations and the
 * console lines. Pure.
 */
public final class SloVerdict {

    /** The CLI exit code of a run whose tests passed but whose SLO thresholds were breached. */
    public static final int EXIT_SLO_BREACH = 3;

    public final List<Outcome> outcomes;
    public final boolean ignoreMissing;
    /** The threshold that triggered abort-early, or null when the run was not aborted. */
    public final String abortedBy;
    public final int samples;

    public SloVerdict(List<Outcome> outcomes, boolean ignoreMissing, String abortedBy, int samples) {
        this.outcomes = Collections.unmodifiableList(new ArrayList<Outcome>(outcomes));
        this.ignoreMissing = ignoreMissing;
        this.abortedBy = abortedBy;
        this.samples = samples;
    }

    /** True when the outcome fails the run: FAIL, or UNKNOWN unless onMissing=ignore. NO_DATA never does. */
    public boolean isBreach(Outcome o) {
        return o.status == Status.FAIL || (o.status == Status.UNKNOWN && !ignoreMissing);
    }

    public List<Outcome> breaches() {
        List<Outcome> b = new ArrayList<Outcome>();
        for (Outcome o : outcomes) if (isBreach(o)) b.add(o);
        return b;
    }

    public boolean breached() {
        return !breaches().isEmpty();
    }

    /** The exit code given the suite's own: a failed suite keeps its code; a green suite with a breach gets 3. */
    public int exitCode(int suiteRc) {
        return suiteRc != 0 ? suiteRc : breached() ? EXIT_SLO_BREACH : 0;
    }

    /** The {@code slo} section of the report sidecars and {@code gatf-slo.json}. */
    public Map<String, Object> toMap() {
        Map<String, Object> m = new LinkedHashMap<String, Object>();
        m.put("type", "slo");
        m.put("passed", !breached());
        m.put("samples", samples);
        m.put("abortedBy", abortedBy);
        m.put("onMissing", ignoreMissing ? "ignore" : "fail");
        List<Map<String, Object>> all = new ArrayList<Map<String, Object>>(), br = new ArrayList<Map<String, Object>>();
        for (Outcome o : outcomes) {
            Map<String, Object> om = o.toMap();
            om.put("breach", isBreach(o));
            all.add(om);
            if (isBreach(o)) br.add(om);
        }
        m.put("breaches", br);
        m.put("thresholds", all);
        return m;
    }

    /** JUnit XML: one testsuite {@code gatf-slo}, one testcase per threshold. */
    public String junitXml() {
        List<Outcome> br = breaches();
        int skipped = 0;
        for (Outcome o : outcomes) if (!isBreach(o) && o.status != Status.PASS) skipped++;
        StringBuilder b = new StringBuilder("<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n");
        b.append("<testsuites name=\"gatf-slo\" tests=\"").append(outcomes.size()).append("\" failures=\"").append(br.size())
                .append("\" skipped=\"").append(skipped).append("\">\n");
        b.append("  <testsuite name=\"gatf-slo\" tests=\"").append(outcomes.size()).append("\" failures=\"").append(br.size())
                .append("\" skipped=\"").append(skipped).append("\">\n");
        for (Outcome o : outcomes) {
            b.append("    <testcase name=\"").append(xml(o.threshold.text)).append("\" classname=\"gatf-slo\"");
            if (isBreach(o)) {
                b.append(">\n      <failure message=\"").append(xml(o.line())).append("\" type=\"SloBreach\"/>\n    </testcase>\n");
            } else if (o.status != Status.PASS) {
                b.append(">\n      <skipped message=\"").append(xml(o.line())).append("\"/>\n    </testcase>\n");
            } else {
                b.append("/>\n");
            }
        }
        if (abortedBy != null) {
            b.append("    <system-out>").append(xml("aborted early: " + abortedBy)).append("</system-out>\n");
        }
        b.append("  </testsuite>\n</testsuites>\n");
        return b.toString();
    }

    /** {@code ::error} per breach, for GitHub Actions. */
    public List<String> githubAnnotations() {
        List<String> out = new ArrayList<String>();
        for (Outcome o : breaches()) out.add("::error title=SLO breach::" + gh(o.line()));
        return out;
    }

    /** The console summary lines (no colour). */
    public List<String> consoleLines() {
        List<String> out = new ArrayList<String>();
        List<Outcome> br = breaches();
        int met = 0;
        List<Outcome> other = new ArrayList<Outcome>();
        for (Outcome o : outcomes) {
            if (o.status == Status.PASS) met++;
            else if (!isBreach(o)) other.add(o);
        }
        StringBuilder head = new StringBuilder("SLO: ");
        if (br.isEmpty()) head.append(met).append(" threshold(s) met");
        else head.append(br.size()).append(" of ").append(outcomes.size()).append(" threshold(s) breached");
        if (!other.isEmpty()) head.append(", ").append(other.size()).append(" not evaluated");
        out.add(head.toString());
        for (Outcome o : br) out.add("  " + o.line());
        for (Outcome o : other) out.add("  " + o.line());
        if (abortedBy != null) out.add("  aborted early on: " + abortedBy);
        return out;
    }

    static String xml(String s) {
        if (s == null) return "";
        StringBuilder b = new StringBuilder(s.length());
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            switch (c) {
                case '<': b.append("&lt;"); break;
                case '>': b.append("&gt;"); break;
                case '&': b.append("&amp;"); break;
                case '"': b.append("&quot;"); break;
                case '\'': b.append("&apos;"); break;
                case '\n': b.append("&#10;"); break;
                case '\r': b.append("&#13;"); break;
                case '\t': b.append("&#9;"); break;
                default:
                    if (c < 0x20 || c == 0xFFFE || c == 0xFFFF) continue;   // not allowed in XML 1.0
                    b.append(c);
            }
        }
        return b.toString();
    }

    static String gh(String s) {
        return s.replace("%", "%25").replace("\r", "%0D").replace("\n", "%0A");
    }
}
