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

/** Δ182 — promoted verbatim from the nested Command.SleepCommand (navigation + waits family; inherits the same members/nested types). */
public class SleepCommand extends Command {
        long ms;
        /** Δ215: a ${...} argument, evaluated at run time (null for a literal). */
        String expr;
        SleepCommand(String val, Object[] cmdDetails, CommandState state) {
            super(cmdDetails, state);
            try
            {
                ms = Long.valueOf(val);
            }
            catch (Exception e)
            {
            }
        }
        String toCmd() {
            return "sleep " + (expr != null ? expr : ms);
        }
        String javacode() {
            if (expr != null) {
                // Δ215: the variable is evaluated when the step runs, and must then be a whole number of milliseconds
                return "sleep(com.gatf.selenium.SleepCommand.millis(evaluate(\"" + esc(expr) + "\"), \"" + esc(expr) + "\"));\n";
            }
            return "sleep("+ms+");\n";
        }
        public static String[] toSampleSelCmd() {
        	return new String[] {
        		"Sleep for milliseconds",
        		"\tsleep {time-in-ms}",
        		"Examples :-",
        		"\tsleep 10000",
        		"\tsleep ${delay}",
            };
        }
    /** Δ207: parse factory for `sleep` (moved from the Command.parse dispatch). */
    static Command parse(String cmd, Object[] cmdDetails, CommandState state) {
        // Δ215: `sleep ${t}` is evaluated at run time; any other argument must be a whole number of milliseconds
        // within long range. Before, `sleep ${t}`, `sleep 1e3` and overflowing values silently became sleep(0).
        String val = unSantizedUnQuoted(cmd.substring(6).trim(), state);
        if (TEMPLATE.matcher(val).find()) {
            SleepCommand comd = new SleepCommand("0", cmdDetails, state);
            comd.expr = val;
            return comd;
        }
        if (literalMillis(val) < 0) {
            java.util.regex.Matcher m = ARG.matcher(cmdDetails[0].toString());
            Integer column = null;
            while (m.find()) column = m.end() + 1;   // the last one: a `^key` prefix may itself say sleep
            throw new GatfSelCodeParseError("Error parsing command at line "+cmdDetails[1]+" in file "+cmdDetails[2]+" ("+cmdDetails[0].toString().trim()+")", cmdDetails,
                    new RuntimeException("sleep needs a whole number of milliseconds (0 to " + Long.MAX_VALUE + ") or a ${variable}, found '" + val + "'")).at(column, null);
        }
        return new SleepCommand(val, cmdDetails, state);
    }

    /** Δ215: where the argument starts in the raw line (after the keyword and its blanks), for the error's column. */
    static final java.util.regex.Pattern ARG = java.util.regex.Pattern.compile("(?i)\\bsleep[ \\t]+");

    /** Δ215: the template forms SeleniumTest.evaluate resolves: ${var}, $v{var}, $p{prov.pos.var}. */
    static final java.util.regex.Pattern TEMPLATE = java.util.regex.Pattern.compile("\\$[vp]?\\{");

    /** Δ215: the value of a literal argument: digits only, within long range; -1 when it is not one. */
    static long literalMillis(String val) {
        if (val == null || !val.matches("[0-9]+")) return -1;
        try {
            return Long.parseLong(val);
        } catch (NumberFormatException e) {
            return -1;
        }
    }

    /**
     * Δ215: called by the generated code for `sleep ${...}`: the evaluated value as milliseconds. A value that is not a whole
     * number of milliseconds fails the step; the message names the expression, never the value (it may hold a secret).
     */
    public static long millis(String value, String expr) {
        long ms = literalMillis(value == null ? null : value.trim());
        if (ms < 0) {
            throw new RuntimeException("sleep " + expr + ": the value is not a whole number of milliseconds (0 to " + Long.MAX_VALUE + ")");
        }
        return ms;
    }
}
