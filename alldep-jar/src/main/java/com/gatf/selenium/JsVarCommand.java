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

/** Δ182 — promoted verbatim from the nested Command.JsVarCommand (data + variables family; inherits the same members/nested types). */
public class JsVarCommand extends Command {
        String name;
        String script;
        JsVarCommand(String val, Object[] cmdDetails, CommandState state) {
            super(cmdDetails, state);
            if(val.indexOf(" ")!=-1) {
                name = val.substring(0, val.indexOf(" ")).trim();
                script = val.substring(val.indexOf(" ")+1).trim();
                script = unSantizedUnQuoted(script, state);
            } else {
                //excep
            }
        }
        String toCmd() {
            return "jsvar " + name + " \"" + script + "\"";
        }
        String javacode() {
            return "Object " + name + " = null;\nif (___ocw___ instanceof JavascriptExecutor) {\n" + 
                    name + " = ((JavascriptExecutor)___ocw___).executeScript(evaluate(\""+esc(script)+"\"));\n}";
        }
        public static String[] toSampleSelCmd() {
        	return new String[] {
				"Js Variable definition",
				"\tjsvar {javascript statement returning value}",
				"Examples :-",
	    		"\tjsvar var1 'return \"123\"'",
	    		"\tjsvar var1 'return $(\"#elid\").val()'"
            };
        }
    /** Δ207: parse factory for `jsvar` (moved from the Command.parse dispatch). */
    static Command parse(String cmd, Object[] cmdDetails, CommandState state) {
        return new JsVarCommand(cmd.substring(6).trim(), cmdDetails, state);
    }
}
