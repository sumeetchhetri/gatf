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

/** Δ182 — promoted verbatim from the nested Command.SubmitCommand (element actions family; inherits the same members/nested types). */
public class SubmitCommand extends FindCommandImpl {
        String toCmd() {
            return "submit" + (cond!=null?cond.toCmd():"");
        }
        String javacode() {
            StringBuilder b = new StringBuilder();
            if(cond!=null) {
                b.append(cond.javacodeonly());
                if(state.autoWait) b.append("\nawaitActionable(___cw___, ___ce___.get(0), \"submit\");");
                b.append(cond.getActionable("submit", null, null));
            } else {
                if(state.autoWait) b.append("\nawaitActionable(___cw___, "+state.currvarname()+".get(0), \"submit\");");
                b.append("\n"+state.currvarname()+".get(0).submit();");
            }
            return b.toString();
        }
        String javacodeonly(String condvarnm) {
            StringBuilder b = new StringBuilder();
            b.append("\n"+condvarnm+".get(0).submit();");
            return b.toString();
        }
        String selcode(String varnm) {
            if(varnm==null) {
                varnm = state.currvarname();
            }
            return "\n"+varnm+".get(0).submit();";
        }
        public static String[] toSampleSelCmd() {
        	return new String[] {
        		"Submit element",
        		"\tsubmit {find-expr}",
        		"Examples :-",
        		"\tsubmit id@'ele1'",
            };
        }
        SubmitCommand(Object[] cmdDetails, CommandState state) {
            super(cmdDetails, state);
        }

    /** Δ221: element-verb factory for `submit`, bare or with a locator (moved from the Command.handleActions chain). */
    static Command parseVerb(String cmd, FindCommand fcmd, Object[] cmdDetails, CommandState state) {
        SubmitCommand comd = new SubmitCommand(cmdDetails, state);
        if(!cmd.toLowerCase().equals("submit")) {
            comd.cond = new FindCommand(cmd.substring(7), cmdDetails, state);
        }
        return comd;
    }
}
