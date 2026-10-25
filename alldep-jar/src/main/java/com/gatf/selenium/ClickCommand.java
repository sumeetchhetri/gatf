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

import java.util.regex.Matcher;

import com.gatf.selenium.FindCommandImpl;   // nested supertype: resolved in file scope, not via inheritance

/** Δ182 — promoted verbatim from the nested Command.ClickCommand (element actions family; inherits the same members/nested types). */
public class ClickCommand extends FindCommandImpl {
        String toCmd() {
            return "click" + (name!=null?name:"") + (cond!=null?cond.toCmd():"");
        }
        ClickCommand(Object[] cmdDetails, CommandState state, String qualifier) {
            super(cmdDetails, state);
            name = qualifier;
        }
        String javacode() {
            StringBuilder b = new StringBuilder();
            if(cond!=null) {
                b.append(cond.javacodeonly());
                b.append("\nclickAction(___ocw___, ___ce___, "+(name!=null?("\""+name+"\""):null)+", \""+(cond.by!=null?esc(cond.by):"")+(cond.classifier!=null?"@"+esc(cond.classifier):"")+"\");\n");
                //b.append(cond.getActionable("click", null, null));
            } else {
                b.append("\nclickAction(___ocw___, "+state.currvarname()+", \""+name+"\");\n");
            }
            return b.toString();
        }
        String javacodeonly(String condvarnm) {
            StringBuilder b = new StringBuilder();
            b.append("\nclickAction(___ocw___, "+condvarnm+", \""+name+"\");\n");
            return b.toString();
        }
        String selcode(String varnm) {
            if(varnm==null) {
                varnm = state.currvarname();
            }
            return "\nclickAction(___ocw___, "+varnm+", \""+name+"\");\n";
        }
        public static String[] toSampleSelCmd() {
        	return new String[] {
        		"Click element",
        		"\tclick(fo|nf) {find-expr}",
        		"Examples :-",
        		"\tclick id@'ele1'",
        		"\tclickfo id@'ele1'",
        		"\tclicknf id@'ele1'",
            };
        }

    /** Δ221: element-verb factory for `click[fo|nf] <locator>` (moved from the Command.handleActions chain). */
    static Command parseVerb(String cmd, FindCommand fcmd, Object[] cmdDetails, CommandState state) {
        Matcher m = Command.clickSw.matcher(cmd.toLowerCase());
        m.matches();
        ClickCommand comd = new ClickCommand(cmdDetails, state, m.group(1));
        String locator = m.group(2);
        if(!locator.trim().isEmpty()) {
            comd.cond = new FindCommand(locator, cmdDetails, state);
        }
        return comd;
    }

    /** Δ221: element-verb factory for a bare `click[fo|nf]` (moved from the Command.handleActions chain). */
    static Command parseBareVerb(String cmd, FindCommand fcmd, Object[] cmdDetails, CommandState state) {
        Matcher m = Command.clickEx.matcher(cmd.toLowerCase());
        m.matches();
        return new ClickCommand(cmdDetails, state, m.group(1));
    }
}
