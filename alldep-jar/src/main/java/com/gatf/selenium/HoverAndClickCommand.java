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

/** Δ207 — promoted from Command's nested HoverAndClickCommand (the last nested classes, left by Δ182). */
public class HoverAndClickCommand extends FindCommandImpl {
        FindCommand cond;//hover element
        FindCommand condCe;
        public HoverAndClickCommand(Object[] cmdDetails, CommandState state) {
            super(cmdDetails, state);
        }
        HoverAndClickCommand(String val, Object[] cmdDetails, CommandState state) {
            super(cmdDetails, state);
            String[] t = val.trim().split("[\t ]+");
            if(t.length>0) {
                cond = new FindCommand(t[0], fileLineDetails, state);
            }
            if(t.length>1) {
                condCe = new FindCommand(t[1], fileLineDetails, state);
            }
        }
        String toCmd() {
            return "hoverclick " + (cond!=null?cond.toCmd():"") +  (condCe!=null?(" "+condCe.toCmd()):"");
        }
        String javacode() {
            StringBuilder b = new StringBuilder();
            if(cond!=null) {
                b.append(cond.javacodeonly());
                //b.append("\nAssert.assertTrue("+condHe.condition()+");");
            }
            // Δ145c: both finds now leave their match in ___ce___ (handleWaitFuncWL); keep the hover match before the
            // second find overwrites it (was currvarname()/topele(), which no longer name the found elements → null[0])
            String hevarnm = state.varname();
            b.append("\nList<WebElement> "+hevarnm+" = ___ce___;\n");
            if(state.autoWait && condCe!=null) {
                // Δ163o: under autoWait, hover first and only then find the CLICK target and wait until it is actionable:
                // a menu item that the hover reveals (CSS :hover, or inserted on mouseover) does not exist / is hidden before it
                String hvvrnm = state.varname();
                b.append("\norg.openqa.selenium.interactions.Actions "+hvvrnm+" = new org.openqa.selenium.interactions.Actions(___cw___);");
                b.append("\nawaitActionable(___cw___, "+hevarnm+".get(0), \"hover\");");
                b.append("\n"+hvvrnm+".moveToElement("+hevarnm+".get(0)).perform();");
                b.append(condCe.javacodeonly());
                b.append("\nawaitActionable(___cw___, ___ce___.get(0), \"click\");");
                b.append("\nnew org.openqa.selenium.interactions.Actions(___cw___).moveToElement(___ce___.get(0)).click().perform();");
                return b.toString();
            }
            if(condCe!=null) {
                b.append(condCe.javacodeonly());
            }
            String hvvrnm = state.varname();
            b.append("\norg.openqa.selenium.interactions.Actions "+hvvrnm+" = new org.openqa.selenium.interactions.Actions(___cw___);");
            if(state.autoWait) b.append("\nawaitActionable(___cw___, "+hevarnm+".get(0), \"hover\");");
            b.append("\n"+hvvrnm+".moveToElement("+hevarnm+".get(0)).click("+(condCe!=null?"___ce___":hevarnm)+".get(0)).perform();");
            return b.toString();
        }
        String selcode(String varnm) {
            if(varnm==null) {
                varnm = state.currvarname();
            }
            String hvvrnm = state.varname();
            StringBuilder b = new StringBuilder();
            b.append("\norg.openqa.selenium.interactions.Actions "+hvvrnm+" = new org.openqa.selenium.interactions.Actions(___cw___);");
            b.append("\n"+hvvrnm+".moveToElement("+varnm+".get(0)).click().perform();");
            return b.toString();
        }
        public static String[] toSampleSelCmd() {
        	return new String[] {
        		"Hover over an element and click some other element",
        		"\thoverclick {find-expr} {find-expr}",
        		"Examples :-",
        		"\thoverclick id@'hoverele' id@'clickele'",
            };
        }

    /** Δ221: element-verb factory for `hoverclick` (moved from the Command.handleActions chain). */
    static Command parseVerb(String cmd, FindCommand fcmd, Object[] cmdDetails, CommandState state) {
        return new HoverAndClickCommand(cmd.substring(11), cmdDetails, state);
    }
}
