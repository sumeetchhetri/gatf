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
package com.gatf.executor.perf;

import java.io.Serializable;

import com.fasterxml.jackson.annotation.JsonAutoDetect;
import com.fasterxml.jackson.annotation.JsonAutoDetect.Visibility;
import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonInclude.Include;

/**
 * Δ168: one arrival-rate stage of an open-model load test ({@code perfConfig.stages}). Rates are requests per second
 * that the engine starts regardless of how fast the server answers (open model), unlike {@code connections}, which caps
 * concurrency (closed model). The stages run in order; {@link OpenModelPlan} turns them into constant-rate segments.
 */
@JsonAutoDetect(getterVisibility = Visibility.NONE, fieldVisibility = Visibility.ANY, isGetterVisibility = Visibility.NONE)
@JsonInclude(value = Include.NON_NULL)
public class LoadStage implements Serializable {

    private static final long serialVersionUID = 1L;

    /** Stage shape: `constant` (hold `rate`), `ramp` (linear from `from` to `rate`), `step` (`steps` equal stairs from `from` to `rate`) or `spike` (jump straight to `rate`, usually short). */
    private String type;

    /** Stage length in seconds, 1 to 86400. */
    private int durationSeconds;

    /** Target arrival rate in requests per second (1 to 10000000): the held rate for `constant` and `spike`, the end rate for `ramp` and `step`. */
    private int rate;

    /** Start rate for `ramp` and `step`; zero or negative = the previous stage's last rate (1 for the first stage). Ignored by `constant` and `spike`. */
    private int from;

    /** Number of stairs for `step`, 2 to 100; zero or negative = 4. Ignored by the other types. */
    private int steps;

    public LoadStage() {}

    public LoadStage(String type, int durationSeconds, int rate) {
        this.type = type;
        this.durationSeconds = durationSeconds;
        this.rate = rate;
    }

    public static LoadStage of(String type, int durationSeconds, int from, int rate) {
        LoadStage s = new LoadStage(type, durationSeconds, rate);
        s.from = from;
        return s;
    }

    public String getType() { return type; }
    public void setType(String type) { this.type = type; }
    public int getDurationSeconds() { return durationSeconds; }
    public void setDurationSeconds(int durationSeconds) { this.durationSeconds = durationSeconds; }
    public int getRate() { return rate; }
    public void setRate(int rate) { this.rate = rate; }
    public int getFrom() { return from; }
    public void setFrom(int from) { this.from = from; }
    public int getSteps() { return steps; }
    public void setSteps(int steps) { this.steps = steps; }

    @Override
    public String toString() {
        return type + " " + durationSeconds + "s" + (from > 0 ? " " + from + "→" : " ") + rate + "/s" + (steps > 0 ? " x" + steps : "");
    }
}
