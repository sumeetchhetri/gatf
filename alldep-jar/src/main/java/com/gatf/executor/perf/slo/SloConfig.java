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

import java.io.Serializable;

import com.fasterxml.jackson.annotation.JsonAutoDetect;
import com.fasterxml.jackson.annotation.JsonAutoDetect.Visibility;
import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonInclude.Include;
import com.fasterxml.jackson.dataformat.xml.annotation.JacksonXmlRootElement;

/**
 * Δ169: the executor config's {@code slo} block: SLO thresholds evaluated on the load-engine results
 * ({@code PerfSummary}) of the run. Absent or without thresholds = off (no behaviour change).
 */
@JacksonXmlRootElement(localName = "slo")
@JsonAutoDetect(getterVisibility = Visibility.NONE, fieldVisibility = Visibility.ANY, isGetterVisibility = Visibility.NONE)
@JsonInclude(value = Include.NON_NULL)
public class SloConfig implements Serializable {

    private static final long serialVersionUID = 1L;

    /**
     * Thresholds separated by {@code ;}, {@code ,} or new lines, each {@code [case-glob:] metric op value[unit]}, e.g.
     * {@code p95 < 300ms; error_rate <= 1%}. Metrics: {@code p50}, {@code p90}, {@code p95}, {@code p99}, {@code avg},
     * {@code max} (latency; {@code ms} default, {@code s}, {@code us}), {@code error_rate} (fraction or {@code %}),
     * {@code errors} (count), {@code rps}. Operators: {@code <}, {@code <=}, {@code >}, {@code >=} or {@code lt},
     * {@code le}, {@code gt}, {@code ge}. A bad threshold fails the run before any load starts.
     */
    private String thresholds;

    /**
     * Opt-in (default {@code false}): once a threshold is lost for good (a percentile, {@code max}, {@code rps} or
     * {@code errors} breach; never {@code avg} or {@code error_rate}), the remaining load-engine cases are skipped and
     * no further load iteration starts.
     */
    private Boolean abortEarly;

    /**
     * {@code fail} (default): a metric a load case's engine did not report (e.g. percentiles from the wrk family
     * without {@code latency=true}) breaches its threshold. {@code ignore}: it is listed as not evaluated and does not
     * fail the run. A threshold no load case matched never fails the run.
     */
    private String onMissing;

    public String getThresholds() {
        return thresholds;
    }

    public void setThresholds(String thresholds) {
        this.thresholds = thresholds;
    }

    public boolean isAbortEarly() {
        return abortEarly != null && abortEarly;
    }

    public void setAbortEarly(Boolean abortEarly) {
        this.abortEarly = abortEarly;
    }

    public String getOnMissing() {
        return onMissing;
    }

    public void setOnMissing(String onMissing) {
        this.onMissing = onMissing;
    }

    /** True when {@code onMissing} is {@code ignore}; throws for a value other than fail/ignore. */
    public boolean ignoreMissing() {
        if (onMissing == null || onMissing.trim().isEmpty() || onMissing.trim().equalsIgnoreCase("fail")) return false;
        if (onMissing.trim().equalsIgnoreCase("ignore")) return true;
        throw new IllegalArgumentException("slo.onMissing must be 'fail' or 'ignore', not '" + onMissing + "'");
    }
}
