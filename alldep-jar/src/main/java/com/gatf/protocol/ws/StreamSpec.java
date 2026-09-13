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
package com.gatf.protocol.ws;

import java.io.Serializable;
import java.util.ArrayList;
import java.util.List;

import com.fasterxml.jackson.annotation.JsonAutoDetect;
import com.fasterxml.jackson.annotation.JsonAutoDetect.Visibility;
import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonInclude.Include;
import com.fasterxml.jackson.dataformat.xml.annotation.JacksonXmlElementWrapper;
import com.fasterxml.jackson.dataformat.xml.annotation.JacksonXmlProperty;

/**
 * Δ166: the {@code stream} block of an API test case. With it, the case opens a WebSocket ({@code type: ws}) or an
 * SSE subscription ({@code type: sse}) on the case's URL (http→ws, https→wss for WebSocket) with the case's headers,
 * runs the steps in order and puts the transcript in the report as the response content.
 */
@JsonAutoDetect(getterVisibility = Visibility.NONE, fieldVisibility = Visibility.ANY, isGetterVisibility = Visibility.NONE)
@JsonInclude(Include.NON_NULL)
public class StreamSpec implements Serializable {

    private static final long serialVersionUID = 1L;

    /** {@code ws} (WebSocket) or {@code sse} (server-sent events). */
    private String type;
    /** WebSocket subprotocols to offer. XML: {@code <protocols><protocol>…</protocol></protocols>}. */
    @JacksonXmlElementWrapper(localName = "protocols")
    @JacksonXmlProperty(localName = "protocol")
    private List<String> protocols;
    /** SSE event types to keep (all when empty). XML: {@code <events><event>…</event></events>}. */
    @JacksonXmlElementWrapper(localName = "events")
    @JacksonXmlProperty(localName = "event")
    private List<String> events;
    /** Handshake / subscribe timeout and send timeout in ms (default 10000). */
    private Long timeoutMs;
    /** Messages buffered per connection (default 1000, oldest dropped first). */
    private Integer maxMessages;
    /** The steps, run in order (see {@code StreamStep}). XML: {@code <steps><step>…</step></steps>}. */
    @JacksonXmlElementWrapper(localName = "steps")
    @JacksonXmlProperty(localName = "step")
    private List<StreamStep> steps = new ArrayList<StreamStep>();

    public String getType() { return type; }
    public void setType(String type) { this.type = type; }
    public List<String> getProtocols() { return protocols; }
    public void setProtocols(List<String> protocols) { this.protocols = protocols; }
    public List<String> getEvents() { return events; }
    public void setEvents(List<String> events) { this.events = events; }
    public Long getTimeoutMs() { return timeoutMs; }
    public void setTimeoutMs(Long timeoutMs) { this.timeoutMs = timeoutMs; }
    public Integer getMaxMessages() { return maxMessages; }
    public void setMaxMessages(Integer maxMessages) { this.maxMessages = maxMessages; }
    public List<StreamStep> getSteps() { return steps; }
    public void setSteps(List<StreamStep> steps) { this.steps = steps; }

    /** The normalised type ("ws" or "sse"); throws on anything else. */
    public String kind() {
        String t = type == null ? "" : type.trim().toLowerCase(java.util.Locale.ROOT);
        if (t.equals("websocket")) t = "ws";
        if (!t.equals("ws") && !t.equals("sse")) throw new IllegalArgumentException("stream.type must be ws or sse (" + type + ")");
        return t;
    }

    /** Check the block before anything connects. */
    public void validate() {
        String k = kind();
        if (timeoutMs != null && (timeoutMs < 1 || timeoutMs > StreamStepSpec.MAX_WAIT_MS)) throw new IllegalArgumentException("stream.timeoutMs out of range");
        if (maxMessages != null && (maxMessages < 1 || maxMessages > StreamStepSpec.MAX_MESSAGES_LIMIT)) throw new IllegalArgumentException("stream.maxMessages out of range");
        if (steps == null || steps.isEmpty()) throw new IllegalArgumentException("stream.steps is empty");
        for (int i = 0; i < steps.size(); i++) {
            StreamStep s = steps.get(i);
            String w = "stream.steps[" + i + "]";
            if (s == null || s.actions() != 1) throw new IllegalArgumentException(w + ": exactly one of send, expect, close, expectClose");
            if (s.getWithin() != null && (s.getWithin() < 0 || s.getWithin() > StreamStepSpec.MAX_WAIT_MS)) throw new IllegalArgumentException(w + ": within out of range");
            if ("sse".equals(k) && (s.getSend() != null || s.getExpectClose() != null)) throw new IllegalArgumentException(w + ": SSE is receive-only (no send / expectClose)");
            if ("ws".equals(k) && s.getClose() != null && s.getClose() != 1000 && (s.getClose() < 3000 || s.getClose() > 4999)) {
                throw new IllegalArgumentException(w + ": close code must be 1000 or 3000-4999");
            }
            if (s.getExpect() != null && !StreamStepSpec.dyn(s.getExpect())) {
                MessageMatcher.of(s.getMatch(), s.getExpect());   // fails early on a bad regex / JSON pattern
            } else if (s.getMatch() != null) {
                MessageMatcher.Mode.of(s.getMatch());
            }
        }
    }
}
