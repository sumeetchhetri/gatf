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
import java.util.regex.Pattern;
import org.apache.commons.lang3.StringUtils;

/** Δ182 — promoted verbatim from the nested Command.FileVarCommand (data + variables family; inherits the same members/nested types). */
public class FileVarCommand extends Command {
    	String regex;
    	String[] vars, positions;
        FileVarCommand(String val, Object[] cmdDetails, CommandState state) {
            super(cmdDetails, state);
            String[] parts = val.trim().split("[\t ]+");
            if(parts.length==3) {
            	String t = unSantizedUnQuoted(parts[0].trim(), state);
            	vars= t.split(",");
            	regex = unSantizedUnQuoted(parts[1].trim(), state);
            	try {
					Pattern.compile(regex);
				} catch (Exception e) {
					throwParseError(cmdDetails, new RuntimeException("Invalid regex pattern specified " + regex));
				}
            	t = unSantizedUnQuoted(parts[2].trim(), state);
            	positions= t.split(",");
            	if(vars.length!=positions.length) {
            		throwParseError(cmdDetails, new RuntimeException("File variable command needs length of vars and regex positions to be the same"));
            	}
            	/*for (String pos : positions) {
					if(!pos.matches("[0-9]+")) {
						throwParseError(cmdDetails, new RuntimeException("File variable command needs the regex group positions to be numeric"));
					}
				}*/
            } else {
                throwParseError(cmdDetails, new RuntimeException("File variable command should have the syntax `filevar {var1,var2,..} {regex} {var1-pattern,var2-pattern..}`"));
            }
        }
        String toCmd() {
            return "filevar " + StringUtils.join(vars, ",") + " regex " + StringUtils.join(positions, ",");
        }
        String javacode() {
        	String vrs = "new String[]{", pos = "new String[]{";
        	for (int i=0;i<vars.length;i++) {
        		vrs += "evaluate(\""+esc(vars[i])+"\"),";
        		pos += "\"" + esc(positions[i]) + "\",";
			}
        	vrs = vrs.substring(0, vrs.length()-1) + "}";
        	pos = pos.substring(0, pos.length()-1) + "}";
            return "if(get__loopcontext__var(\"ft\").equals(\"t\") && !get__loopcontext__var(\"n\").equals(\"n\")) setupFileVar(\""+esc(regex)+"\", "+vrs+", "+pos+");\n";
        }
        public static String[] toSampleSelCmd() {
        	return new String[] {
				"File Variable definition",
				"\tfilevar {var1,var2,..} {regex} {var1-pattern,var2-pattern..}",
				"Examples :-",
	    		"\tfilevar v1,@v2,@v3 \"(.*)|(.*),(.*)\" \"$1,ABC_$2,BCD$3EFG\"",
	    		"\tfilevar v1 \"([a-z]+)\" \"$1\""
            };
        }
    /** Δ207: parse factory for `filevar` (moved from the Command.parse dispatch). */
    static Command parse(String cmd, Object[] cmdDetails, CommandState state) {
        return new FileVarCommand(cmd.substring(8).trim(), cmdDetails, state);
    }
}
