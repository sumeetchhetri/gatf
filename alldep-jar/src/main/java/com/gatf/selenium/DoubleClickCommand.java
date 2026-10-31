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

/** Δ207 — promoted from Command's nested DoubleClickCommand (the last nested classes, left by Δ182). */
public class DoubleClickCommand extends FindCommandImpl {
        String toCmd() {
            return "doubleclick" + (cond!=null?cond.toCmd():"");
        }
        String javacode() {
            StringBuilder b = new StringBuilder();
            if(cond!=null) {
                b.append(cond.javacodeonly());
                //b.append("\nAssert.assertTrue("+cond.condition()+");");
            }
            String hvvrnm = state.varname();
            b.append("\norg.openqa.selenium.interactions.Actions "+hvvrnm+" = new org.openqa.selenium.interactions.Actions(___cw___);");
            if(state.autoWait) b.append("\nawaitActionable(___cw___, ___ce___.get(0), \"dblclick\");");
            b.append(cond.getActionable("doubleClick", null, hvvrnm));
            return b.toString();
        }
        String selcode(String varnm) {
            if(varnm==null) {
                varnm = state.currvarname();
            }
            String hvvrnm = state.varname();
            StringBuilder b = new StringBuilder();
            b.append("\norg.openqa.selenium.interactions.Actions "+hvvrnm+" = new org.openqa.selenium.interactions.Actions(___cw___);");
            b.append(cond.getActionable("doubleClick", null, hvvrnm));
            return b.toString();
        }
        public DoubleClickCommand(Object[] cmdDetails, CommandState state) {
            super(cmdDetails, state);
        }
        public static String[] toSampleSelCmd() {
        	return new String[] {
        		"Double Click element",
        		"\tdoubleclick {find-expr}",
        		"\tdblclick {find-expr}",
        		"Examples :-",
        		"\tdoubleclick id@'ele1'",
            };
        }

    /** Δ221: element-verb factory for `doubleclick` / `dblclick`, bare or with a locator (moved from the Command.handleActions chain). */
    static Command parseVerb(String cmd, FindCommand fcmd, Object[] cmdDetails, CommandState state) {
        DoubleClickCommand comd = new DoubleClickCommand(cmdDetails, state);
        String lc = cmd.toLowerCase();
        if(!lc.equals("doubleclick") && !lc.equals("dblclick")) {
            comd.cond = new FindCommand(cmd.substring(lc.startsWith("doubleclick ")?12:9), cmdDetails, state);
        }
        return comd;
    }
}
