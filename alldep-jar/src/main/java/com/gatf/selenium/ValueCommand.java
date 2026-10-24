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

/** Δ207 — promoted from Command's nested ValueCommand (the last nested classes, left by Δ182). */
public class ValueCommand extends Command {
        String value;
        String value() {
            return value;
        }
        String toCmd() {
            return value;
        }
        String javacode() {
            return value;
        }
        ValueCommand(Object[] cmdDetails, CommandState state) {
            super(cmdDetails, state);
        }
        public static String[] toSampleSelCmd() {
        	return new String[] {
				"Value",
				"\t{primtive-value}",
				"Examples :-",
	    		"\t'abc'",
	    		"\t123",
	    		"\ttrue"
            };
        }
}
