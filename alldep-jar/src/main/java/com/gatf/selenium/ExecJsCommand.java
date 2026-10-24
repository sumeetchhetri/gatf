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

/** Δ182 — promoted verbatim from the nested Command.ExecJsCommand (javascript family; inherits the same members/nested types). */
public class ExecJsCommand extends Command {
        String code;
        ExecJsCommand(String code, Object[] cmdDetails, CommandState state) {
            super(cmdDetails, state);
            code = unSantizedUnQuoted(code, state);
            this.code = code;
        }
        String toCmd() {
            return "execjs \"" + code + "\"";
        }
        String javacode() {
            code = code.replace("@index", "get__loopcontext__indx()");
            return "if (___ocw___ instanceof JavascriptExecutor) {\n((JavascriptExecutor)___ocw___).executeScript(evaluate(\""+esc(code)+"\"));\n}";
        }
        public static String[] toSampleSelCmd() {
        	return new String[] {
				"Execute javascript code in the browser",
				"\texecjs {javascript statement}",
				"Examples :-",
	    		"\texecjs 'console.log(\"Hello\");'",
	    		"\texecjs '$(\"#elid\").click();'"
            };
        }
    /** Δ207: parse factory for `execjs` (moved from the Command.parse dispatch). */
    static Command parse(String cmd, Object[] cmdDetails, CommandState state) {
        return new ExecJsCommand(cmd.substring(7).trim(), cmdDetails, state);
    }
}
