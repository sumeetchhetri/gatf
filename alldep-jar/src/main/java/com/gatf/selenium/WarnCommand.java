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

import java.io.File;
import java.util.UUID;
import org.apache.commons.lang3.StringUtils;
import com.gatf.selenium.ValueCommand;   // nested supertype: resolved in file scope, not via inheritance

/** Δ182 — promoted verbatim from the nested Command.WarnCommand (results family; inherits the same members/nested types). */
public class WarnCommand extends ValueCommand {
        String toCmd() {
            return "warn \"" + value + "\"";
        }
        String javacode() {
            return "pushResult(new SeleniumTestResult(get___d___(), this, new WarnSubTestException(\""+esc(value)+"\"), getOutDir() + java.io.File.separator + \""+UUID.randomUUID().toString()+".png\", ___lp___, null));\n";
            //return "if(true)\n{\nthrow new WarnSubTestException(\""+esc(value)+"\");\n}";
        }
        WarnCommand(String cmd, Object[] cmdDetails, CommandState state) {
            super(cmdDetails, state);
	        value = unSantizedUnQuoted(cmd, state);
            if(StringUtils.isBlank(value)) {
                throwParseError(cmdDetails, new RuntimeException("Warn needs a mandatory message"));
            }
        }
        public static String[] toSampleSelCmd() {
        	return new String[] {
        		"Fail test/sub-test and continue",
        		"\twarn {error string}",
        		"Examples :-",
        		"\twarn \"Test failed\"",
        		"\twarn \"Sub-Test failed\"",
            };
        }
    /** Δ207: parse factory for `warn` (moved from the Command.parse dispatch). */
    static Command parse(String cmd, Object[] cmdDetails, CommandState state) {
        return new WarnCommand(cmd.equalsIgnoreCase("warn")?"":cmd.substring(5).trim(), cmdDetails, state);
    }
}
