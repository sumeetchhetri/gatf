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

/** Δ182 — promoted verbatim from the nested Command.StartCommand (blocks + structure family; inherits the same members/nested types). */
public class StartCommand extends Command {
        String type;
        StartCommand(Object[] cmdDetails, CommandState state) {
            super(cmdDetails, state);
        }
        String toCmd() {
            return type;
        }
        String javacode() {
            return "\n{\n";
        }
		public static String[] toSampleSelCmd() {
			return null;
		}
    /** Δ207: parse factory for `{` (moved from the Command.parse dispatch). */
    static Command parse(String cmd, Object[] cmdDetails, CommandState state) {
        if(!cmd.trim().equals("{")) {
        	throwError(cmdDetails, new RuntimeException("Start command should not have any following statements"));
        }
        StartCommand comd = new StartCommand(cmdDetails, state);
        comd.type = "{";
        return comd;
    }
}
