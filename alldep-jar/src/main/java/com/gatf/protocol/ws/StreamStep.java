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

import com.fasterxml.jackson.annotation.JsonAutoDetect;
import com.fasterxml.jackson.annotation.JsonAutoDetect.Visibility;
import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonInclude.Include;

/**
 * One step of a {@code stream} block: exactly one of {@code send}, {@code expect}, {@code close} or {@code expectClose}.
 */
@JsonAutoDetect(getterVisibility = Visibility.NONE, fieldVisibility = Visibility.ANY, isGetterVisibility = Visibility.NONE)
@JsonInclude(Include.NON_NULL)
public class StreamStep implements Serializable {

    private static final long serialVersionUID = 1L;

    /** Text message to send (WebSocket). */
    private String send;
    /** Pattern a received message must match. */
    private String expect;
    /** {@code json}, {@code regex} or {@code text} (default {@code text}). */
    private String match;
    /** SSE: the event type the expected event must have. */
    private String event;
    /** Wait for expect / expectClose, in ms (default 10000). */
    private Long within;
    /** Close with this code (WebSocket: 1000 or 3000-4999; SSE: any value just closes). */
    private Integer close;
    /** Close reason sent with {@code close} (WebSocket). */
    private String reason;
    /** WebSocket: wait for the server to close with this code (0 = any code). */
    private Integer expectClose;

    public String getSend() { return send; }
    public void setSend(String send) { this.send = send; }
    public String getExpect() { return expect; }
    public void setExpect(String expect) { this.expect = expect; }
    public String getMatch() { return match; }
    public void setMatch(String match) { this.match = match; }
    public String getEvent() { return event; }
    public void setEvent(String event) { this.event = event; }
    public Long getWithin() { return within; }
    public void setWithin(Long within) { this.within = within; }
    public Integer getClose() { return close; }
    public void setClose(Integer close) { this.close = close; }
    public String getReason() { return reason; }
    public void setReason(String reason) { this.reason = reason; }
    public Integer getExpectClose() { return expectClose; }
    public void setExpectClose(Integer expectClose) { this.expectClose = expectClose; }

    int actions() {
        return (send != null ? 1 : 0) + (expect != null ? 1 : 0) + (close != null ? 1 : 0) + (expectClose != null ? 1 : 0);
    }
}
