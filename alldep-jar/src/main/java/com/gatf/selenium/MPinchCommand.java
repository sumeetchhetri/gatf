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

/** Δ182 — promoted verbatim from the nested Command.MPinchCommand (mobile gestures family; inherits the same members/nested types). */
public class MPinchCommand extends FindCommandImpl {
        int x, y;
        String toCmd() {
            return "";
        }
        String javacode() {
            StringBuilder b = new StringBuilder();
            if(cond!=null) {
                b.append(cond.javacodeonly());
                b.append("\nmzoompinch(___cw___, ___ce___.get(0), -1, -1, false);");
            } else {
                b.append("\nmzoompinch(___cw___, null, "+x+", "+y+", false);");
            }
            return b.toString();
        }
        String selcode(String varnm) {
            if(varnm==null) {
                varnm = state.currvarname();
            }
            return "\nmzoompinch(___cw___, ___ce___.get(0), -1, -1, false);";   // Δ158: pinch, not zoom
        }
        public MPinchCommand(String info, Object[] cmdDetails, CommandState state) {
            super(cmdDetails, state);
            String[] t = info.trim().split("[\t ]+");
            if(t.length==1)
            {
                cond = new FindCommand(t[0].trim(), fileLineDetails, state);
            }
            else if(t.length==2)
            {
                try
                {
                    x = Integer.parseInt(t[0].trim());
                    y = Integer.parseInt(t[1].trim());
                }
                catch (Exception e)
                {
                    throwParseError(null, new RuntimeException("pinch command needs valid x/y co-ordinates"));
                }
            }
            else
            {
                throwParseError(null, new RuntimeException("pinch command needs valid x/y co-ordinates"));
            }
        }
        public static String[] toSampleSelCmd() {
        	return new String[] {
        		"Mobile Pinch",
        		"\tpinch ({x-co-ordinate} {y-co-ordinate}|{find-expr})",
        		"Examples :-",
        		"\tpinch 123 234",
        		"\tpinch id@'ele'",
            };
        }
    /** Δ207: parse factory for `pinch` (moved from the Command.parse dispatch). */
    static Command parse(String cmd, Object[] cmdDetails, CommandState state) {
        return new MPinchCommand(cmd.substring(6).trim(), cmdDetails, state);
    }
}
