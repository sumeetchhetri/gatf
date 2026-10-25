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
package com.gatf.ui.http;

/**
 * Δ220: one GATF HTTP endpoint. Every {@code com.gatf.ui} handler implements this instead of a server type, so the
 * HTTP server underneath (Jetty 12 since Δ220, Grizzly before) is one adapter ({@link GatfHttpServer}).
 */
@FunctionalInterface
public interface GatfHttpHandler {

    /**
     * Answers one request. The response is sent when this returns, unless {@link GatfResponse#suspend()} was called;
     * then it is sent when {@link GatfResponse#resume()} is. An exception before anything was written answers 500.
     */
    void service(GatfRequest request, GatfResponse response) throws Exception;
}
