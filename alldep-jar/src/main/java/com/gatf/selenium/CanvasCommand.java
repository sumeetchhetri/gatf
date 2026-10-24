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

import com.gatf.selenium.FindCommandImpl;   // nested supertype: resolved in file scope, not via inheritance

/** Δ182 — promoted verbatim from the nested Command.CanvasCommand (element actions family; inherits the same members/nested types). */
public class CanvasCommand extends FindCommandImpl {
        CanvasCommand(String cmd, Object[] cmdDetails, CommandState state) {
            super(cmdDetails, state);
            try {
                cond = new FindCommand(cmd, cmdDetails, state);
			} catch (Exception e) {
				throwParseErrorS(cmdDetails, e);
			}
        }
        String toCmd() {
            return "canvas " + cond.toCmd();
        }
        String javacode() {
        	StringBuilder b = new StringBuilder();
            b.append(cond.javacodeonly());
            b.append("if (___ocw___ instanceof JavascriptExecutor) {((JavascriptExecutor)___ocw___).executeScript(\"var c = arguments[0];var ctx = c.getContext(\\\"2d\\\");" + 
                		"ctx.beginPath();ctx.arc(30, 30, 10, 0, 2 * Math.PI);ctx.stroke();\", ___ce___.get(0));}");
            return b.toString();
        }
        public static String[] toSampleSelCmd() {
        	return new String[] {
				"Draw a circle on a canvas element",
				"\tcanvas {find-expr}",
				"Examples :-",
	    		"\tcanvas xpath@\"asds\"",
            };
        }
    /** Δ207: parse factory for `canvas` (moved from the Command.parse dispatch). */
    static Command parse(String cmd, Object[] cmdDetails, CommandState state) {
        return new CanvasCommand(cmd.substring(7).trim(), cmdDetails, state);
    }
}
