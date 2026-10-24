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

import java.util.ArrayList;
import java.util.List;
import org.apache.commons.lang3.StringUtils;

/** Δ182 — promoted verbatim from the nested Command.CloseCommand (window + browser family; inherits the same members/nested types). */
public class CloseCommand extends Command {
        String toCmd() {
            return "close" + (StringUtils.isNotBlank(name)?(" "+name):"");
        }
        String javacode() {
        	if(StringUtils.isNotBlank(name)) {
        		StringBuilder b = new StringBuilder();
        		String acvn = state.varname();
        		String whl = "List<String> "+acvn+" = new java.util.ArrayList<String> (__handles__(___ocw___));\n";
        		if(name.equals("others")) {
        			String cntvar = state.varnamerandom();
	        		whl += "for(int "+cntvar+"=1;"+cntvar+"<"+state.currvarname()+".size();"+cntvar+"++)\n{\n";
	                b.append(whl + "___ocw___.switchTo().window("+acvn+".get("+cntvar+")).close();\n}");
        		} else {
	        		whl += "if("+state.currvarname()+"!=null && "+name+">=0 && "+state.currvarname()+".size()>"+name+")\n{\n";
	                b.append(whl + "___ocw___.switchTo().window("+acvn+".get("+name+")).close();\n}");
        		}
        		return b.toString();
        	}
            // E13: in the loginOnce script, save the login while the last window is still open (nothing is left at quit)
            return (state.isLoginOnceScript ? "__loginOnceSave__(___cw___);\n" : "") + "___cw___.close();";
        }
        public static String[] toSampleSelCmd() {
        	return new String[] {
        		"Close window",
        		"\tclose {tab-index|others}?",
        		"Examples :-",
        		"\tclose",
        		"\tclose 1",
        		"\tclose others",
            };
        }
        CloseCommand(String cmd, Object[] cmdDetails, CommandState state) {
            super(cmdDetails, state);
            name = unSantizedUnQuoted(cmd, state);
            if(StringUtils.isNotBlank(name)) {
	            if(name.equalsIgnoreCase("others")) {
	            	name = "others";
	            } else {
		            try {
		        		Integer.parseInt(name);
					} catch (Exception e) {
						throwParseError(cmdDetails, new RuntimeException("close tab index should be an integer"));
					}
	            }
            }
        }
    /** Δ207: parse factory for `close` (moved from the Command.parse dispatch). */
    static Command parse(String cmd, Object[] cmdDetails, CommandState state) {
        return new CloseCommand(cmd.substring(5), cmdDetails, state);
    }
}
