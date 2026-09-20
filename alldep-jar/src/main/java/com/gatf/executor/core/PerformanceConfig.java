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

import java.io.Serializable;
import java.util.List;

import com.fasterxml.jackson.annotation.JsonAutoDetect;
import com.fasterxml.jackson.annotation.JsonAutoDetect.Visibility;
import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonInclude.Include;
import com.fasterxml.jackson.dataformat.xml.annotation.JacksonXmlElementWrapper;
import com.fasterxml.jackson.dataformat.xml.annotation.JacksonXmlProperty;
import com.fasterxml.jackson.dataformat.xml.annotation.JacksonXmlRootElement;
import com.gatf.executor.perf.LoadStage;

@JacksonXmlRootElement(localName = "wrkConfig")
@JsonAutoDetect(getterVisibility=Visibility.NONE, fieldVisibility=Visibility.ANY, isGetterVisibility=Visibility.NONE)
@JsonInclude(value = Include.NON_NULL)
public class PerformanceConfig implements Serializable {

    private static final long serialVersionUID = 1L;

    private String type;//wrk, wrk2, autocannon
    
    private int connections = 0;
    
    private int durationSeconds = 0;
    
    private int threads = 0;
    
    private int rate = 0;
    
    private String filePath;
    
    private int timeout;
    
    private boolean latency;
    
    private String extras;
    
    /**
     * Δ168: open-model arrival-rate stages (`ramp`, `constant`, `spike`, `step`), run in order. When set, `rate` and `durationSeconds` come from each stage, a blank `type` means `wperfk`, and `none` still turns the load test off; the engine must have a rate mode (`wperfk`, `wrk2`, `vegeta`, `autocannon`), and `wrk` or a plugin engine fails the case. In XML: `<stages><stage>…</stage></stages>`.
     */
    @JacksonXmlElementWrapper(localName = "stages")
    @JacksonXmlProperty(localName = "stage")
    private List<LoadStage> stages;

	/** Δ168: with {@code stages} and no type, wperfk (the default engine), so staged cases never run as one plain request. */
	public String getType() {
		if ((type == null || type.trim().isEmpty()) && stages != null && !stages.isEmpty()) return "wperfk";
		return type;
	}

	public void setType(String type) {
		this.type = type;
	}

	public int getRate() {
		return rate;
	}

	public void setRate(int rate) {
		this.rate = rate;
	}

	public int getConnections() {
		return connections;
	}

	public void setConnections(int connections) {
		this.connections = connections;
	}

	public int getDurationSeconds() {
		return durationSeconds;
	}

	public void setDurationSeconds(int durationSeconds) {
		this.durationSeconds = durationSeconds;
	}

	public int getThreads() {
		return threads;
	}

	public void setThreads(int threads) {
		this.threads = threads;
	}

	public String getFilePath() {
		return filePath;
	}

	public void setFilePath(String filePath) {
		this.filePath = filePath;
	}

	public boolean isLatency() {
		return latency;
	}

	public void setLatency(boolean latency) {
		this.latency = latency;
	}

	public String getExtras() {
		return extras;
	}

	public void setExtras(String extras) {
		this.extras = extras;
	}

	public int getTimeout() {
		return timeout;
	}

	public void setTimeout(int timeout) {
		this.timeout = timeout;
	}

	public List<LoadStage> getStages() {
		return stages;
	}

	public void setStages(List<LoadStage> stages) {
		this.stages = stages;
	}
}
