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
package com.gatf.executor.distributed;

import java.io.Serializable;
import java.util.List;
import java.util.Map;

import com.gatf.executor.report.TestSuiteStats;

public class DistributedTestStatus implements Serializable {

	private static final long serialVersionUID = 1L;
	
	private String node;
	
	private String identifier;
	
	private String zipFileName;
	
	private Map<String, List<Long>> testPercentileTimes;
	
	private Map<String, List<Long>> runPercentileTimes;
	
	private TestSuiteStats suiteStats;
	
	Map<String, Map<Integer, String>> indexes;
	
	/** H8 (delta 162): the functional traces the worker wrote (protocol v2; null from older nodes). Untrusted on the coordinator. */
	private List<TraceRef> traces;

	/** Δ221: see {@link #getDegraded()} (a new field: an older coordinator ignores it, an older node leaves it null). */
	private Map<String, String> degraded;
	
	public String getNode() {
		return node;
	}

	public void setNode(String node) {
		this.node = node;
	}

	public String getIdentifier() {
		return identifier;
	}

	public void setIdentifier(String identifier) {
		this.identifier = identifier;
	}

	public TestSuiteStats getSuiteStats() {
		return suiteStats;
	}

	public void setSuiteStats(TestSuiteStats suiteStats) {
		this.suiteStats = suiteStats;
	}

	public String getZipFileName() {
		return zipFileName;
	}

	public void setZipFileName(String zipFileName) {
		this.zipFileName = zipFileName;
	}

	public Map<String, List<Long>> getTestPercentileTimes() {
		return testPercentileTimes;
	}

	public void setTestPercentileTimes(Map<String, List<Long>> percentileTimes) {
		this.testPercentileTimes = percentileTimes;
	}

	public Map<String, List<Long>> getRunPercentileTimes() {
		return runPercentileTimes;
	}

	public void setRunPercentileTimes(Map<String, List<Long>> runPercentileTimes) {
		this.runPercentileTimes = runPercentileTimes;
	}

    public Map<String, Map<Integer, String>> getIndexes() {
        return indexes;
    }

    public void setIndexes(Map<String, Map<Integer, String>> indexes) {
        this.indexes = indexes;
    }

    /** Δ221: the CDP features this node turned off in its selenium run (feature → "method: why"); null from older nodes. Untrusted on the coordinator. */
    public Map<String, String> getDegraded() {
        return degraded;
    }

    public void setDegraded(Map<String, String> degraded) {
        this.degraded = degraded;
    }

    public List<TraceRef> getTraces() {
        return traces;
    }

    public void setTraces(List<TraceRef> traces) {
        this.traces = traces;
    }
}
