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
package com.gatf.executor.dataprovider;

import java.io.Serializable;

import com.fasterxml.jackson.annotation.JsonAutoDetect;
import com.fasterxml.jackson.annotation.JsonAutoDetect.Visibility;
import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonInclude.Include;

import com.fasterxml.jackson.dataformat.xml.annotation.JacksonXmlRootElement;

@JacksonXmlRootElement(localName = "gatf-testdata-source")
@JsonAutoDetect(getterVisibility=Visibility.NONE, fieldVisibility=Visibility.ANY, isGetterVisibility=Visibility.NONE)
@JsonInclude(value = Include.NON_NULL)
public class GatfTestDataSource implements Serializable {

	private static final long serialVersionUID = 1L;
	
	private String dataSourceName;
	
	private String dataSourceClass;
	
	private int poolSize = 1;
	
	private long newResourceCheckoutTimeMs = 1000;
	
	private String[] args;
	
	// Δ184: per-statement timeout in seconds for SQL data sources; 0 (the default) keeps the driver's (none)
	private int queryTimeoutSec;
	
	/** Δ201: let fixtures (db seed / restore / teardown and fixture hooks) write to this data source. Default false; a protected environment profile refuses writes whatever this says. */
	private boolean allowWrites;

	public String getDataSourceName() {
		return dataSourceName;
	}

	public void setDataSourceName(String dataSourceName) {
		this.dataSourceName = dataSourceName;
	}

	public String[] getArgs() {
		return args;
	}

	public void setArgs(String[] args) {
		this.args = args;
	}

	public String getDataSourceClass() {
		return dataSourceClass;
	}

	public void setDataSourceClass(String dataSourceClass) {
		this.dataSourceClass = dataSourceClass;
	}

	public int getPoolSize() {
		return poolSize;
	}

	public void setPoolSize(int poolSize) {
		this.poolSize = poolSize;
	}
	
	public long getNewResourceCheckoutTimeMs() {
		return newResourceCheckoutTimeMs;
	}

	public void setNewResourceCheckoutTimeMs(long newResourceCheckoutTimeMs) {
		this.newResourceCheckoutTimeMs = newResourceCheckoutTimeMs;
	}

	public int getQueryTimeoutSec() {
		return queryTimeoutSec;
	}

	public void setQueryTimeoutSec(int queryTimeoutSec) {
		this.queryTimeoutSec = queryTimeoutSec;
	}

	public boolean isAllowWrites() {
		return allowWrites;
	}

	public void setAllowWrites(boolean allowWrites) {
		this.allowWrites = allowWrites;
	}

	/** Δ219: a db diff on this data source also reports a Redis/Valkey key's TTL change (added, removed or moved by more than a second). Default false. */
	private boolean compareTtl;

	public boolean isCompareTtl() {
		return compareTtl;
	}

	public void setCompareTtl(boolean compareTtl) {
		this.compareTtl = compareTtl;
	}
}
