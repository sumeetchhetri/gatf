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

import org.apache.commons.lang3.StringUtils;

/** Δ182 — promoted verbatim from the nested Command.NetworkAPIInterceptCommand (messaging + network family; inherits the same members/nested types). */
public class NetworkAPIInterceptCommand extends Command {
    	boolean start = true;
    	String apiMethod = "GET";
    	String apiUrl = null;
    	String resSel = null;
    	String resSubSel = null;
    	NetworkAPIInterceptCommand(String cmd, Object[] cmdDetails, CommandState state) {
            super(cmdDetails, state);
            String[] parts = cmd.trim().split("[\t ]+");
            String mode = unSantizedUnQuoted(parts[0].trim(), state);
            if(StringUtils.isBlank(mode) || !mode.toLowerCase().matches("on|off")) {
            	throwParseError(null, new RuntimeException("netapix command needs to be enabled/disabled, valid values on|off"));
            }
            start = !mode.equalsIgnoreCase("off");
            if(mode.equalsIgnoreCase("on") && parts.length<2) {
            	throwParseError(null, new RuntimeException("netapix start command needs the api methdod and url parameters"));
            }
            if(mode.equalsIgnoreCase("on")) {
            	apiMethod = unSantizedUnQuoted(parts[1].trim(), state);
            	apiUrl = unSantizedUnQuoted(parts[2].trim(), state);
            }
            if(mode.equalsIgnoreCase("off") && parts.length<2) {
            	throwParseError(null, new RuntimeException("netapix stop command needs the response selector (status,header,json)and response sub selector (header-name, json path for body)"));
            }
            if(mode.equalsIgnoreCase("off")) {
            	resSel = unSantizedUnQuoted(parts[1].trim(), state);
            	resSubSel = unSantizedUnQuoted(parts[2].trim(), state);
            }
        }
        String toCmd() {
            return "netapix " + (start?"on":"off") + (start?"":" \"" +apiMethod+ "\"") + (start?"":" \"" +apiUrl+ "\"") + (!start?"":" \"" +resSel+ "\"") + (!start?"":" \"" +resSubSel+ "\"");
        }
        String javacode() {
        	if(start) return "\nnetworkApiInspectPre(___cw___, evaluate(\""+esc(apiMethod)+"\"), evaluate(\""+esc(apiUrl)+"\"));\n";
        	else return "\nnetworkApiInspectPost(___cw___, evaluate(\""+esc(resSel)+"\"), evaluate(\""+esc(resSubSel)+"\"));\n";
        }
        public static String[] toSampleSelCmd() {
        	return new String[] {
        		"Save URL passed to window.open",
        		"\tnetapix on {api-method} {api-url}",
        		"\tnetapix off {status|header|json} {header-name|json-path}?",
        		"Examples :-",
        		"\tnetapix on GET http://abc.com/api/person",
        		"\tnetapix off status --> creates context parameter by name ${apiStatus}=200",
        		"\tnetapix off header token --> creates context parameter by name ${apiHeader}=some-token",
        		"\tnetapix off json $.store.book[0].title --> creates context parameter by name ${apiJson}=some-value",
            };
        }
    /** Δ207: parse factory for `netapix` (moved from the Command.parse dispatch). */
    static Command parse(String cmd, Object[] cmdDetails, CommandState state) {
        Command comd = new NetworkAPIInterceptCommand(cmd.substring(8).trim(), cmdDetails, state);
        state.hasNetapixCommand = true;
        return comd;
    }
}
