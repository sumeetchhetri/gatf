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

/** Δ207 — promoted from Command's nested ElseCommand (the last nested classes, left by Δ182). */
public class ElseCommand extends Command {
        ElseCommand(Object[] cmdDetails, CommandState state) {
            super(cmdDetails, state);
        }
        String toCmd() {
            StringBuilder b = new StringBuilder();
            b.append(":");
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
            if(!children.isEmpty())
            {
                b.append("\n");
                for (Command c : children) {
                	b.append(genDebugInfo(c));
                    b.append(c.javacode());
                    b.append("\n");
                }
            }
            return b.toString();
        }
        public static String[] toSampleSelCmd() {
        	return new String[] {
        		"Else block, needs to be superseded by an If or Else-If block",
        		"\t:\n\t{\n\t\tcode\n\t}",
				"Examples :-",
				"\t:\n\t{\n\t\texec @print(\"else\")\n\t}"
            };
        }
    /** Δ207: parse factory for `:` and `else` (moved from the Command.parse dispatch). */
    static Command parse(String cmd, Object[] cmdDetails, CommandState state) {
        return new ElseCommand(cmdDetails, state);
    }
}
