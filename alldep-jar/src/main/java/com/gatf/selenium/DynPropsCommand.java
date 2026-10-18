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

/** Δ182 — promoted verbatim from the nested Command.DynPropsCommand (data + variables family; inherits the same members/nested types). */
public class DynPropsCommand extends Command {
        String name;
        DynPropsCommand(String cmd, Object[] cmdDetails, CommandState state) {
            super(cmdDetails, state);
            name = unSantizedUnQuoted(cmd, state);
        }
        String toCmd() {
            return "dynprops " + name;
        }
        String javacode() {
        	return "";
        }
        public static String[] toSampleSelCmd() {
        	return new String[] {
				"Import dynamic (code vars) properties file, dynamic variables provide support for configurable code",
				"\tdynprops {file-path}",
				"Examples :-",
	    		"\tdynprops a/b/c/t1.props",
	    		"\tdynprops t2.props"
            };
        }
    /** Δ207: parse factory for `dynprops` (moved from the Command.parse dispatch). */
    static Command parse(String cmd, Object[] cmdDetails, CommandState state) {
        return new DynPropsCommand(cmd.substring(9).trim(), cmdDetails, state);
    }
}
