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

/** Δ182 — promoted verbatim from the nested Command.ModeCommand (window + browser family; inherits the same members/nested types). */
public class ModeCommand extends Command {
    	boolean enableGlobalTimeouts = true;
    	long sleepGranularity = 1000;
        ModeCommand(String val, Object[] cmdDetails, CommandState state) {
            super(cmdDetails, state);
            String[] parts = val.trim().split("[\t ]+");
            if(parts.length>=1) {
                name = state.unsanitize(parts[0].trim());
                if(parts.length>1 && !parts[1].toLowerCase().matches("true|1|yes")) {
                	enableGlobalTimeouts = false;
                }
            } else {
                //excep
            }
        }
        String name() {
            return name;
        }
        boolean getEnableGlobalTimeouts() {
            return enableGlobalTimeouts;
        }

        String toCmd() {
            return "mode " + name + (enableGlobalTimeouts?"true":"false");
        }
        int weight() {
            return 2;
        }
        public static String[] toSampleSelCmd() {
        	return new String[] {
        		"Define test mode",
        		"\tmode {normal|integration} {true|false}",
				"Examples :-",
				"\tmode normal",
				"\tmode integration",
            };
        }
    /** Δ207: parse factory for `mode` (moved from the Command.parse dispatch). */
    static Command parse(String cmd, Object[] cmdDetails, CommandState state) {
        String name = cmd.substring(5).trim();
        return new ModeCommand(name, cmdDetails, state);
    }
}
