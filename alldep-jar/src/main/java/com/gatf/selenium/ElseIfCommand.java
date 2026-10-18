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

import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;

/** Δ207 — promoted from Command's nested ElseIfCommand (the last nested classes, left by Δ182). */
public class ElseIfCommand extends Command {
    	List<FindCommand> conds = new ArrayList<>();
        boolean negation;
        ElseIfCommand(String cmd, boolean negation, Object[] cmdDetails, CommandState state) {
            super(cmdDetails, state);
            this.negation = negation;
            String[] parts = cmd.trim().split("&");
            for (String part : parts) {
            	if(part.charAt(0)==part.charAt(part.length()-1)) {
                    if(part.charAt(0)=='"' || part.charAt(0)=='\'') {
                    	part = part.substring(1, part.length()-1);
                    }
                }
            	conds.add(new FindCommand(part, cmdDetails, state));
			}
        }
        String toCmd() {
            StringBuilder b = new StringBuilder();
            b.append(negation?":?!":":?");   // Δ145c: was ":?" — the round-trip text lost the negation
            for (FindCommand fcmd : conds) {
            	b.append(fcmd.toCmd());
            	b.append(" ");
			}
            if(!children.isEmpty())
            {
                b.append("\n{\n");
                for (Command c : children) {
                    b.append(c.toCmd());
                    b.append("\n");
                }
                b.append("}");
            }
            return b.toString();
        }
        String javacode() {
            StringBuilder b = new StringBuilder();
            String vrd = state.currvarnameifcnt();
            b.append(IfCommand.getFp(this, conds, children, negation, state, vrd));
            return b.toString();
        }
        public static String[] toSampleSelCmd() {
        	return new String[] {
        		"Else-If block, needs to be superseded by an If block",
        		"\t:? {find-expr}\n\t{\n\t\tcode\n\t}",
				"Examples :-",
				"\t:? xpath@\"ddd\"\n\t{\n\t\texec @print(\"else-if\")\n\t}"
            };
        }
    /** Δ207: parse factory for `:?` and `:?!` (moved from the Command.parse dispatch). */
    static Command parseColon(String cmd, Object[] cmdDetails, CommandState state) {
        boolean isIfNot = cmd.startsWith(":?!");
        cmd = cmd.substring((isIfNot?3:2)).trim();
        return new ElseIfCommand(cmd, isIfNot, cmdDetails, state);
    }
    /** Δ207: parse factory for `else if` and `else ifnot` (any run of spaces/tabs between the words, Δ145b) (moved from the Command.parse dispatch). */
    static Command parse(String cmd, Object[] cmdDetails, CommandState state) {
        Matcher em = ELSE_IF.matcher(cmd);
        em.lookingAt();
        boolean isIfNot = "ifnot".equals(em.group(1));
        cmd = cmd.substring(em.end()).trim();
        return new ElseIfCommand(cmd, isIfNot, cmdDetails, state);
    }
}
