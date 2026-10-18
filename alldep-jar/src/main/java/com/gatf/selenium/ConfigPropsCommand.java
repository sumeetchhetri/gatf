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

import java.util.Enumeration;

/** Δ182 — promoted verbatim from the nested Command.ConfigPropsCommand (data + variables family; inherits the same members/nested types). */
public class ConfigPropsCommand extends Command {
        String name;
        ConfigPropsCommand(String cmd, Object[] cmdDetails, CommandState state) {
            super(cmdDetails, state);
            name = unSantizedUnQuoted(cmd, state);
        }
        String toCmd() {
            return "config " + name;
        }
        String javacode() {
        	StringBuilder b = new StringBuilder();
            b.append("newTopLevelProvider();\n");
            @SuppressWarnings("unchecked")
            Enumeration<String> enums = (Enumeration<String>) state.configProps.propertyNames();
            while (enums.hasMoreElements()) {
            	String key = enums.nextElement();
                String value = state.configProps.getProperty(key);
                b.append("addToTopLevelProviderTestDataMap(\""+esc(key)+"\", \""+esc(value)+"\");\n"); 
            }
            return b.toString();
        }
        public static String[] toSampleSelCmd() {
        	return new String[] {
				"Import config properties file",
				"\tconfig {file-path}",
				"Examples :-",
	    		"\tconfig a/b/c/t1.props",
	    		"\tconfig t2.props"
            };
        }
    /** Δ207: parse factory for `config` (moved from the Command.parse dispatch). */
    static Command parse(String cmd, Object[] cmdDetails, CommandState state) {
        return new ConfigPropsCommand(cmd.substring(7).trim(), cmdDetails, state);
    }
}
