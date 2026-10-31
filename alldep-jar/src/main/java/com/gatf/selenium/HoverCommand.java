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

/** Δ182 — promoted verbatim from the nested Command.HoverCommand (element actions family; inherits the same members/nested types). */
public class HoverCommand extends FindCommandImpl {
        String toCmd() {
            return "hover" + (cond!=null?cond.toCmd():"");
        }
        String javacode() {
            StringBuilder b = new StringBuilder();
            if(cond!=null) {
                b.append(cond.javacodeonly());
                //b.append("\nAssert.assertTrue("+cond.condition()+");");o
            }
            String cvarnm = null;
            if(cond!=null) {
                cvarnm = cond.getActionableVar();
            }
            if(cond.getActionableVar()==null) {
                cvarnm = state.currvarname();
            }
            String hvvrnm = state.varname();
            b.append("\norg.openqa.selenium.interactions.Actions "+hvvrnm+" = new org.openqa.selenium.interactions.Actions(___cw___);");
            if(state.autoWait) b.append("\nawaitActionable(___cw___, "+cvarnm+".get(0), \"hover\");");
            b.append("\n"+hvvrnm+".moveToElement("+cvarnm+".get(0)).perform();");
            return b.toString();
        }
        String selcode(String varnm) {
            if(varnm==null) {
                varnm = state.currvarname();
            }
            String hvvrnm = state.varname();
            StringBuilder b = new StringBuilder();
            b.append("\norg.openqa.selenium.interactions.Actions "+hvvrnm+" = new org.openqa.selenium.interactions.Actions(___cw___);");
            b.append("\n"+hvvrnm+".moveToElement("+varnm+".get(0)).perform();");
            return b.toString();
        }
        public HoverCommand(Object[] cmdDetails, CommandState state) {
            super(cmdDetails, state);
        }
        public static String[] toSampleSelCmd() {
        	return new String[] {
        		"Hover over an element",
        		"\thover {find-expr}",
        		"Examples :-",
        		"\thover id@'abc'",
            };
        }

    /** Δ221: element-verb factory for `hover`, bare or with a locator (moved from the Command.handleActions chain). */
    static Command parseVerb(String cmd, FindCommand fcmd, Object[] cmdDetails, CommandState state) {
        HoverCommand comd = new HoverCommand(cmdDetails, state);
        if(!cmd.toLowerCase().equals("hover")) {
            comd.cond = new FindCommand(cmd.substring(6), cmdDetails, state);
        }
        return comd;
    }
}
