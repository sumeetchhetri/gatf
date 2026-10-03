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
package com.gatf.notify;

/**
 * Δ198: sends one message to one destination. Implementations resolve their secret references on each send (so a rotated
 * secret is picked up), honour {@code timeoutMs} on every network call, and mask everything they send. The
 * {@link NotifyDispatcher} adds retries and a hard timeout around each call.
 */
public interface Notifier {

    void send(NotifyMessage message, int timeoutMs) throws Exception;

    /** A failure that another attempt cannot fix (HTTP 4xx other than 408/429, a missing secret, a bad URL). */
    final class Permanent extends Exception {
        private static final long serialVersionUID = 1L;

        public Permanent(String message) {
            super(message);
        }
    }
}
