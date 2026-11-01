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
package com.gatf.selenium.gatfjdb;

/** JDI debuggee for {@link GatfSelDebuggerIT}: line 2 runs for a few seconds, like a slow WebDriver call. */
public class DebuggeeSleepy {
    static int x;

    public static void main(String[] a) throws Exception {
        Thread.sleep(200);
        x = 0;      // L1
        for (int i = 0; i < 60; i++) Thread.sleep(100);     // L2
        x += 1;     // L3
        x += 2;     // L4
        System.out.println("sleepy done " + x);
    }
}
