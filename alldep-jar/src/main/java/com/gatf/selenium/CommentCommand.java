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

/** Δ207 — promoted from Command's nested CommentCommand (the last nested classes, left by Δ182). */
public class CommentCommand extends Command {
        String val;
        String javacode() {
            // Δ163a: javac decodes backslash-u unicode escapes before it reads comments, so an escaped line feed in the text (a crawled page
            // title, an imported line) would end this comment and compile the rest as code; doubled backslashes are inert
            return "//" + val.replace("\\", "\\\\");
        }
        CommentCommand(String val, Object[] cmdDetails, CommandState state) {
            super(cmdDetails, state);
            this.val = state.unsanitize(val);
        }
        public static String[] toSampleSelCmd() {
        	return new String[] {
				"Single line comment",
				"\t//..."
        	};
        }
    /** Δ207: parse factory for `//` (moved from the Command.parse dispatch). */
    static Command parse(String cmd, Object[] cmdDetails, CommandState state) {
        cmd = cmd.substring(2);
        return new CommentCommand(cmd, cmdDetails, state);
    }
}
