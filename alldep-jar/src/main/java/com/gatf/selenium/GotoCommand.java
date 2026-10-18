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

/** Δ182 — promoted verbatim from the nested Command.GotoCommand (navigation + waits family; inherits the same members/nested types). */
public class GotoCommand extends Command {
        String url;
        String url() {
            return url;
        }
        String toCmd() {
            return "goto " + url;
        }
        String javacode() {
            //String exnm = state.evarname();
            // Δ203: was state.sanitize(url), which put a ######uuid###### placeholder in place of any quoted part of the URL
            // (goto 'http://x/?q="a"' navigated to the placeholder) and left a lone " unescaped (the Java did not compile)
            return "navigateTo(___cw___, evaluate(\""+url.replace("\\", "\\\\").replace("\"", "\\\"")+"\"));\n";
        }
        GotoCommand(Object[] cmdDetails, CommandState state) {
            super(cmdDetails, state);
        }
        public static String[] toSampleSelCmd() {
        	return new String[] {
        		"Open URL in window",
        		"\tgoto {url}",
        		"Examples :-",
        		"\tgoto http://abc.com/testpage.html"
            };
        }
    /** Δ207: parse factory for `goto` (moved from the Command.parse dispatch). */
    static Command parse(String cmd, Object[] cmdDetails, CommandState state) {
        String url = cmd.substring(5).trim();
        url = unSantizedUnQuoted(url, state);
        GotoCommand comd = new GotoCommand(cmdDetails, state);
        comd.url = url;
        return comd;
    }
}
