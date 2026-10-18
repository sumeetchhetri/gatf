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

import com.gatf.selenium.ValueCommand;   // nested supertype: resolved in file scope, not via inheritance

/** Δ182 — promoted verbatim from the nested Command.FailCommand (results family; inherits the same members/nested types). */
public class FailCommand extends ValueCommand {
        String toCmd() {
            return "fail \"" + value + "\"";
        }
        String javacode() {
            return "if(true)\n{\nthrow new FailSubTestException(\""+esc(value)+"\");\n}";
        }
        FailCommand(String cmd, Object[] cmdDetails, CommandState state) {
            super(cmdDetails, state);
            if(cmd.equals("")) {
            	value = "Test/Subtest Failed";
            } else {
	            value = unSantizedUnQuoted(cmd, state);
            }
        }
        public static String[] toSampleSelCmd() {
        	return new String[] {
        		"Fail test/sub-test",
        		"\tfail {error string}",
        		"Examples :-",
        		"\tfail \"Test failed\"",
        		"\tfail \"Sub-Test failed\"",
            };
        }
    /** Δ207: parse factory for `fail` (moved from the Command.parse dispatch). */
    static Command parse(String cmd, Object[] cmdDetails, CommandState state) {
        return new FailCommand(cmd.equalsIgnoreCase("fail")?"":cmd.substring(5).trim(), cmdDetails, state);
    }
}
