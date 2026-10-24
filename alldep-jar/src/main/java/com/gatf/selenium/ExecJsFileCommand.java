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

/** Δ182 — promoted verbatim from the nested Command.ExecJsFileCommand (javascript family; inherits the same members/nested types). */
public class ExecJsFileCommand extends Command {
        String code;
        ExecJsFileCommand(String code, Object[] cmdDetails, CommandState state) {
            super(cmdDetails, state);
            code = unSantizedUnQuoted(code, state);
            this.code = code;
        }
        String toCmd() {
            return "execjsfile \"" + code + "\"";
        }
        String javacode() {
            return "if (___ocw___ instanceof JavascriptExecutor) {\n((JavascriptExecutor)___ocw___).executeScript(readFileToStr(\""+esc(code)+"\"));\n}";
        }
        public static String[] toSampleSelCmd() {
        	return new String[] {
				"Execute javascript code from file in the browser",
				"\texecjsfile {javascript file path}",
				"Examples :-",
	    		"\texecjsfile 'file.js'"
            };
        }
    /** Δ207: parse factory for `execjsfile` (moved from the Command.parse dispatch). */
    static Command parse(String cmd, Object[] cmdDetails, CommandState state) {
        return new ExecJsFileCommand(cmd.substring(11).trim(), cmdDetails, state);
    }
}
