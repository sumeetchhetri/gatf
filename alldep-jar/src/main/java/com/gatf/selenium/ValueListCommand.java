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

/** Δ182 — promoted verbatim from the nested Command.ValueListCommand (blocks + structure family; inherits the same members/nested types). */
public class ValueListCommand extends Command {
        ValueListCommand(Object[] cmdDetails, CommandState state) {
            super(cmdDetails, state);
        }
        String toCmd() {
            StringBuilder b = new StringBuilder();
            b.append("[\n");
            for (Command c : children) {
                b.append(c.toCmd());
                b.append("\n");
            }
            b.append("]");
            return b.toString();
        }
        String javacode() {
            return "";
        }
        List<String> getValues() {
            List<String> s = new ArrayList<String>();
            for (Command c : children) {
            	if(c instanceof ValueCommand) {
            		s.add(((ValueCommand)c).value);
            	}
            }
            return s;
        }
        public static String[] toSampleSelCmd() {
        	return new String[] {
				"Value List",
				"\t[{primtive-value},...,{primtive-value}]",
				"Examples :-",
	    		"\t['abc', 'sss']",
	    		"\t[123, 234]",
	    		"\t[true, false]"
            };
        }
    /** Δ207: parse factory for `[` (moved from the Command.parse dispatch). */
    static Command parse(String cmd, Object[] cmdDetails, CommandState state) {
        return new ValueListCommand(cmdDetails, state);
    }
}
