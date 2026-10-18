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

/** Δ182 — promoted verbatim from the nested Command.BrowserCommand (window + browser family; inherits the same members/nested types). */
public class BrowserCommand extends Command {
        String sessionName;
        int sessionId = -1;
        BrowserCommand(String val, Object[] cmdDetails, CommandState state) {
            super(cmdDetails, state);
            String[] parts = val.trim().split("[\t ]+");
            if(parts.length>=1) {
                name = unSantizedUnQuoted(parts[0].trim(), state);
                if(parts.length>1) {
                    sessionName = unSantizedUnQuoted(parts[1].trim(), state);
                }
            } else {
                //excep
            }
        }
        String name() {
            return name;
        }

        String toCmd() {
            return "open " + name;
        }
        int weight() {
            return 2;
        }
        public static String[] toSampleSelCmd() {
        	return new String[] {
        		"Open Browser",
        		"\topen {chrome|chrome-dkr|chrome-rec|chrome-hdl|firefox|firefox-dkr|firefox-rec|firefox-hdl|opera|opera-dkr|opera-rec|opera-hdl|ie|edge|safari|appium-android|appium-ios..} {optional session-name}",
				"\t\t*-hdl -- Headless Docker based WebDriver",
				"\t\t*-dkr -- VNC Docker based WebDriver",
				"\t\t*-rec -- VNC Docker based WebDriver With Recording",
        		"Examples :-",
				"\topen chrome",
				"\topen firefox \"my-ff-sess\"",
            };
        }
    /** Δ207: parse factory for `open` (moved from the Command.parse dispatch). */
    static Command parse(String cmd, Object[] cmdDetails, CommandState state) {
        String name = cmd.substring(5).trim();
        return new BrowserCommand(name, cmdDetails, state);
    }
}
