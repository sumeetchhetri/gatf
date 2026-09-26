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
package com.gatf.ui;

import java.util.concurrent.atomic.AtomicReference;

/**
 * Δ197: one run at a time between the console's Execute ({@code /execute}) and scheduled runs, because both write the
 * same output folder and set the server's current context. The console refuses to start while a scheduled run holds the
 * gate; a scheduled run waits for a console run to end ({@link ScheduleRunLauncher}).
 */
public final class RunGate {

    public static final String CONSOLE = "console";
    public static final String SCHEDULE = "schedule";

    private static final AtomicReference<String> OWNER = new AtomicReference<>();

    private RunGate() {}

    public static boolean tryEnter(String who) {
        return OWNER.compareAndSet(null, who);
    }

    public static void exit(String who) {
        OWNER.compareAndSet(who, null);
    }

    public static String owner() {
        return OWNER.get();
    }
}
