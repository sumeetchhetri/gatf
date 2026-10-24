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

/** Δ182 — promoted verbatim from the nested Command.ScrollCommand (element actions family; inherits the same members/nested types). */
public class ScrollCommand extends FindCommandImpl {
        String toCmd() {
            return "scroll " + name;
        }
        String javacode() {
            switch(name) {
            	case "up":
            		return "if (___ocw___ instanceof JavascriptExecutor) ((JavascriptExecutor)___ocw___).executeScript(\"window.scrollBy(0,-20)\");\n";
            	case "down":
            		return "if (___ocw___ instanceof JavascriptExecutor) ((JavascriptExecutor)___ocw___).executeScript(\"window.scrollBy(0,20)\");\n";
            	case "pageup":
            		return "if (___ocw___ instanceof JavascriptExecutor) ((JavascriptExecutor)___ocw___).executeScript(\"window.scrollBy(0,-200)\");\n";
            	case "pagedown":
            		return "if (___ocw___ instanceof JavascriptExecutor) ((JavascriptExecutor)___ocw___).executeScript(\"window.scrollBy(0,200)\");\n";
            	case "top":
            		return "if (___ocw___ instanceof JavascriptExecutor) ((JavascriptExecutor)___ocw___).executeScript(\"window.scrollTo(0,0)\");\n";
            	case "bottom":
            		return "if (___ocw___ instanceof JavascriptExecutor) ((JavascriptExecutor)___ocw___).executeScript(\"window.scrollTo(0,document.body.scrollHeight)\");\n";
            	default: {
            		StringBuilder b = new StringBuilder();
            		b.append(cond.javacodeonly());
            		b.append("if (___ocw___ instanceof JavascriptExecutor) ((JavascriptExecutor)___ocw___).executeScript(\"arguments[0].scrollIntoView(true)\", ___ce___.get(0));\nsleep(1000);\n");
            		return b.toString();
            	}
            }
        }
        ScrollCommand(String type, Object[] cmdDetails, CommandState state) {
            super(cmdDetails, state);
            name = type;
            if(!name.toLowerCase().trim().matches("up|down|pageup|pagedown|top|bottom")) {
            	try {
            		cond = new FindCommand(name, cmdDetails, state);
				} catch (Exception e) {
				}
            	if(cond==null || cond.by==null || cond.classifier==null) {
            		throwParseError(null, new RuntimeException("scroll with one of (up|down|pageup|pagedown|top|bottom|find-expr) types allowed"));
            	}
            }
        }
        public static String[] toSampleSelCmd() {
        	return new String[] {
        		"Scroll [Javascript based]",
        		"\tscroll {up|down|pageup|pagedown|top|bottom|left|right|find-expr}",
        		"Examples :-",
        		"\tscroll up",
        		"\tscroll id@dsdsd",
            };
        }
    /** Δ207: parse factory for `scroll` (moved from the Command.parse dispatch). */
    static Command parse(String cmd, Object[] cmdDetails, CommandState state) {
        return new ScrollCommand(cmd.substring(7).trim(), cmdDetails, state);
    }
}
