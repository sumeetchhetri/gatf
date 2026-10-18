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
package com.gatf.selenium;

/** Δ182 — promoted verbatim from the nested Command.RefreshCommand (navigation + waits family; inherits the same members/nested types). */
public class RefreshCommand extends Command {
        String toCmd() {
            return "refresh";
        }
        String javacode() {
            return "refresh(___cw___);\n";
        }
        public static String[] toSampleSelCmd() {
        	return new String[] {
        		"Refresh window",
        		"\trefresh",
            };
        }
        RefreshCommand(Object[] cmdDetails, CommandState state) {
            super(cmdDetails, state);
        }
    /** Δ207: parse factory for `refresh` (moved from the Command.parse dispatch). */
    static Command parse(String cmd, Object[] cmdDetails, CommandState state) {
        return new RefreshCommand(cmdDetails, state);
    }
}
