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

/** Δ182 — promoted verbatim from the nested Command.DSQueryCommand (data + variables family; inherits the same members/nested types). */
public class DSQueryCommand extends Command {
        String dsn, query;
        DSQueryCommand(String val, Object[] cmdDetails, CommandState state) {
            super(cmdDetails, state);
            String[] parts = val.trim().split("[\t ]+");
            if(parts.length==2) {
                String t = unSantizedUnQuoted(parts[0].trim(), state);
                dsn = t;
                t = unSantizedUnQuoted(parts[1].trim(), state);
                query = t;
            } else {
            	throwParseError(cmdDetails, new RuntimeException("DS query command needs dsn name and query to execute"));
            }
        }
        String toCmd() {
            StringBuilder b = new StringBuilder();
            b.append("dsq ");
            b.append(dsn);
            b.append(" ");
            b.append(query);
            return b.toString();
        }
        String javacode() {
            return "executeQuery(\""+esc(dsn)+"\", evaluate(\""+esc(query)+"\"));\n";
        }
        public static String[] toSampleSelCmd() {
        	return new String[] {
        		"Data Source Query definition",
        		"\t#dsq {dsn} {query}",
				"Examples :-",
				"\t#dsq sqldb \"update some_table set cola = 'value' where colb = 1\""
            };
        }
    /** Δ207: parse factory for `dsq` (moved from the Command.parse dispatch). */
    static Command parseDsq(String cmd, Object[] cmdDetails, CommandState state) {
        cmd = cmd.substring(4).trim();
        return new DSQueryCommand(cmd, cmdDetails, state);
    }
    /** Δ207: parse factory for `ds query` (moved from the Command.parse dispatch). */
    static Command parse(String cmd, Object[] cmdDetails, CommandState state) {
        cmd = cmd.substring(9).trim();
        return new DSQueryCommand(cmd, cmdDetails, state);
    }
}
