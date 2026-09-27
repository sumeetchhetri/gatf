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
package com.gatf.executor.perf.metrics;

import java.io.Serializable;
import java.util.LinkedHashMap;
import java.util.Map;

import com.fasterxml.jackson.annotation.JsonAutoDetect;
import com.fasterxml.jackson.annotation.JsonAutoDetect.Visibility;
import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonInclude.Include;

/**
 * Δ170: one destination of the {@code <loadMetrics>} block. Header values are never logged or reported; a value
 * written {@code env:NAME} is read from the environment variable {@code NAME} when each load case starts, and
 * `${secret:…}` references in a value (env, file or Vault) are resolved then too.
 */
@JsonAutoDetect(getterVisibility = Visibility.NONE, fieldVisibility = Visibility.ANY, isGetterVisibility = Visibility.NONE)
@JsonInclude(value = Include.NON_NULL)
public class LoadMetricsExporterConfig implements Serializable {

    private static final long serialVersionUID = 1L;

    /** {@code otlp} (OTLP HTTP/JSON, e.g. {@code http://collector:4318/v1/metrics}), {@code prometheus} (remote-write, e.g. {@code http://prometheus:9090/api/v1/write}) or {@code influx} (line protocol, e.g. {@code http://influx:8086/api/v2/write?org=o&bucket=b&precision=ns}). */
    private String type;

    /** The full push URL (http or https). */
    private String url;

    /** A label for logs and the run's {@code metrics_export} stats (default: the type). */
    private String name;

    /** Request headers, for example {@code Authorization}. A value {@code env:NAME} is read from the environment; `${secret:…}` references in a value (`Bearer ${secret:OTLP_TOKEN}`) are resolved and masked. Values are treated as secrets. */
    private Map<String, String> headers = new LinkedHashMap<String, String>();

    public String getType() { return type; }
    public void setType(String type) { this.type = type; }
    public String getUrl() { return url; }
    public void setUrl(String url) { this.url = url; }
    public String getName() { return name; }
    public void setName(String name) { this.name = name; }
    public Map<String, String> getHeaders() { return headers; }
    public void setHeaders(Map<String, String> headers) { this.headers = headers; }
}
