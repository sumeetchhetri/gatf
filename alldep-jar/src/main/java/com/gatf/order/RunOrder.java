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
package com.gatf.order;

/**
 * Δ236: this JVM's {@code --shuffle} seed (null = no shuffle). Set once by {@code gatf test}; read by the API and UI
 * runners and by gatf-results.json. Δ240d: seleasy codegen no longer reads it: {@code @call}s in a script keep their order.
 */
public final class RunOrder {

    private static volatile Long seed;

    private RunOrder() {}

    public static void set(Long s) {
        seed = s;
    }

    /** The seed, or null when the run is not shuffled. */
    public static Long seed() {
        return seed;
    }

    /** The line {@code gatf test} prints, so a failing order can be replayed. */
    public static String describe(long s) {
        return "Shuffle seed " + s + " (replay this order with --shuffle " + s + ")";
    }
}
