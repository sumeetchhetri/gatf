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

/** Δ207 — promoted from Command's nested MultiCommentCommand (the last nested classes, left by Δ182). */
public class MultiCommentCommand extends Command {
        StringBuilder b = new StringBuilder();
        String javacode() {
            // Δ145b: a quoted '*/' in the comment text must not end the generated Java comment early
            return "/*" + b.substring(2).replace("\\", "\\\\").replace("*/", "* /") + "*/";   // Δ163a: backslash-u escapes inert, as above
        }
        MultiCommentCommand(Object[] cmdDetails, CommandState state) {
            super(cmdDetails, state);
            b.append("/*");
        }
        public static String[] toSampleSelCmd() {
        	return new String[] {
				"Block level comment",
				"\t/*\n\t Some multi line comment\n\t Some multi line comment 2\n\t*/"
        	};
        }
    /** Δ207: parse factory for `/*` (moved from the Command.parse dispatch). */
    static Command parse(String cmd, Object[] cmdDetails, CommandState state) {
        cmd = cmd.substring(2);
        if(!cmd.contains("*/")) {
            MultiCommentCommand comd = new MultiCommentCommand(cmdDetails, state);
            comd.b.append(state.unsanitize(cmd)+"\n");
            state.commentStart = true;
            return comd;
        }
        // Δ145b: /* … */ on one line is a whole comment and opens no block (as sel-lint and SelDocs read it)
        return new CommentCommand(cmd.substring(0, cmd.indexOf("*/")), cmdDetails, state);
    }
}
