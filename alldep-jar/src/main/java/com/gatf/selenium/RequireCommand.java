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

import java.util.List;

/** Δ182 — promoted verbatim from the nested Command.RequireCommand (blocks + structure family; inherits the same members/nested types). */
public class RequireCommand extends Command {
        String value;
        String toCmd() {
            return "require " + value;
        }
        String javacode() {
            StringBuilder b = new StringBuilder();
            String[] parts = value.split("[\t ]*,[\t ]*");
            if(parts.length>0) {
                for (String c : parts) {
                    String name = unSantizedUnQuoted(c, state);
                    b.append("import " + name + ";\n");
                }
                return b.toString();
            }
            return "";
        }
        RequireCommand(String value, Object[] cmdDetails, CommandState state) {
            super(cmdDetails, state);
            this.value = value;
        }
        int weight() {
            return 1;
        }
        public static String[] toSampleSelCmd() {
        	return new String[] {
				"Specify Java Imports",
				"\trequire fqcn|[{fqcn1},..{fqcnN}]",
				"Examples :-",
	    		"\trequire java.util.Date",
	    		"\trequire [java.util.List, java.math.BigDecimal]"
            };
        }
    /** Δ207: parse factory for `require` (moved from the Command.parse dispatch). */
    static Command parse(String cmd, Object[] cmdDetails, CommandState state) {
        return new RequireCommand(cmd.substring(8).trim(), cmdDetails, state);
    }
}
