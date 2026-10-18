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

/** Δ207 — promoted from Command's nested FrameCommand (the last nested classes, left by Δ182). */
public class FrameCommand extends Command {
        // Δ145c: the `timeout ... <granularity>` in effect where this frame is written (as FindCommand): a later
        // `timeout` line must not change this statement's retry sleep
        long sleepGranularity = state.timeoutSleepGranularity;
        // Δ145d: and the retry count (`timeout` seconds) in effect here, for the same reason
        int timeoutNum = state.timeoutNum;
        FrameCommand(String cmd, Object[] cmdDetails, CommandState state) {
            super(cmdDetails, state);
            name = unSantizedUnQuoted(cmd, state);
        }
        String name() {
            return name;
        }
        String toCmd() {
            return "frame " + name;
        }
        String javacode() {
        	if(children.size()>0) {
        		StringBuilder b = new StringBuilder();
        		String cntvar = state.varnamerandom();
        		b.append("int "+cntvar+" = 0;\n");
                b.append("\nwhile(true) {\n");
        		b.append("\ntry {\n");
        		b.append("switchToFrame(___ocw___, \""+esc(name)+"\");\n");
        		for (Command c : children) {
                	b.append(genDebugInfo(c));
                    b.append(c.javacode());
                    b.append("\n");
                }
        		b.append("\nbreak;\n} catch(Exception e){}\n");
                b.append("sleep("+sleepGranularity+");\n");
                b.append("if("+cntvar+"++=="+timeoutNum+")throw new RuntimeException(\"Unable to move to frame ("+name+")\");\n");
                b.append("}\n");
        		b.append("switchToFrame(___ocw___, \"\");\n");//Switch to main frame
        		return b.toString();
        	}
            return "switchToFrame(___ocw___, \""+esc(name)+"\");\n";
        }
        public static String[] toSampleSelCmd() {
        	return new String[] {
        		"Select frame or use a scoped frame block",
        		"\tframe main|parent|1..N|{some-name}",
				"Examples :-",
				"\tframe main",
				"\tframe parent",
				"\tframe 2",
				"\tframe \"my-frame\"",
				"\tframe\n\t{...\n\t}"
            };
        }
    /** Δ207: parse factory for `frame` (moved from the Command.parse dispatch). */
    static Command parse(String cmd, Object[] cmdDetails, CommandState state) {
        return new FrameCommand(cmd.substring(6).trim(), cmdDetails, state);
    }
}
