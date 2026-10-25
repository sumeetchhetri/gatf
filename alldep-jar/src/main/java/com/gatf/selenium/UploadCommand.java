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

import java.util.stream.Collectors;
import java.util.stream.Stream;
import com.gatf.selenium.FindCommandImpl;   // nested supertype: resolved in file scope, not via inheritance

/** Δ182 — promoted verbatim from the nested Command.UploadCommand (element actions family; inherits the same members/nested types). */
public class UploadCommand extends FindCommandImpl {
        String value;
        int count = 1;
        UploadCommand(String val, Object[] cmdDetails, CommandState state) {
            super(cmdDetails, state);
            String[] parts = val.trim().split("[\t ]+");
            if(parts.length>0) {
                parts[0] = parts[0].trim();
                value = unSantizedUnQuoted(parts[0], state);
                if(value.matches(".*@[0-9]+")) {
                	try {
                		count = Integer.parseInt(value.substring(value.lastIndexOf("@")+1));
					} catch (Exception e) {
						throwParseError(null, new RuntimeException("Upload multi command expects the number of uploads to be specified as a numeric value eg:- [upload ]"));
					}
                }
                if(parts.length>1) {
                	String cstr = Stream.<String>of(parts).skip(1).collect(Collectors.joining(" "));
                    cond = new FindCommand(cstr.trim(), fileLineDetails, state);
                }
            } else {
                //excep
            }
        }
        String toCmd() {
            return "upload \"" + value + "\"" + (cond!=null?cond.toCmd():"");
        }
        String javacode() {
            StringBuilder b = new StringBuilder();
            if(cond!=null) {
                b.append(cond.javacodeonly());
                b.append(cond.getActionable("upload", "evaluate(\""+esc(value)+"\")", null));
            } else {
                b.append("\nuploadFile(___ocw___, "+state.currvarname()+", evaluate(\""+esc(value)+"\"), "+count+");");
            }
            return b.toString();
        }
        String selcode(String varnm) {
            if(varnm==null) {
                varnm = state.currvarname();
            }
            return "\nuploadFile(___ocw___, "+varnm+", evaluate(\""+esc(value)+"\"), "+count+");";
        }
        public static String[] toSampleSelCmd() {
        	return new String[] {
        		"Upload file",
        		"\tupload {filepath} {find-expr}",
        		"Examples :-",
        		"\tupload '/path/to/file.txt' id@'ele1'",
            };
        }

    /** Δ221: element-verb factory for `upload` (moved from the Command.handleActions chain). */
    static Command parseVerb(String cmd, FindCommand fcmd, Object[] cmdDetails, CommandState state) {
        return new UploadCommand(cmd.substring(7), cmdDetails, state);
    }
}
