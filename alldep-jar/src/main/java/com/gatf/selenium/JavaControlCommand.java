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

import java.util.regex.Matcher;

/** Δ182 — promoted verbatim from the nested Command.JavaControlCommand (blocks + structure family; inherits the same members/nested types). */
public class JavaControlCommand extends Command {
        String code;
        JavaControlCommand(String code, Object[] cmdDetails, CommandState state) {
            super(cmdDetails, state);
            this.code = state.unsanitize(code);
        }
        String toCmd() {
            return "#j" + code;
        }
        String javacode() {
            code = code.replace("@driver", "___cw___");
            code = code.replace("@window", "___ocw___");
            code = code.replace("@element", "___ce___.get(0)");
            code = code.replace("@sc", "get__loopcontext__var(\"s\")");
            code = code.replace("@printProvJson", "___cxt___print_provider__json");
            code = code.replace("@printProv", "___cxt___print_provider__");
            code = code.replace("@print", "System.out.println");
            code = code.replace("@index", "get__loopcontext__indx()");
            code = code.replace("@line", "get__loopcontext__var(\"a1\")");
        	Matcher m = CodeCommand.p.matcher(code);
            while(m.find()) {
            	code = code.replaceFirst("\\$"+m.group(1)+"\\{"+m.group(2)+"\\}", "getProviderDataValueO(\""+esc(m.group(2))+"\", "+(m.group(1).toLowerCase().trim().equals("v")?"true":"false")+")");
            }
            //System.out.println(code);
            return code;
        }
        public static String[] toSampleSelCmd() {
        	return new String[] {
				"Java control command, block statements",
				"\t#j{if|try|catch|finally|else|else if|while|for|continue|break|\\{|\\}|synchronized} {java statement}",
				"Examples :-",
	    		"\t#jif(1==1) {} else {}",
	    		"\t#jfor(int i=0;i<10;i++){}"
            };
        }
    /** Δ207: parse factory for `#j` (moved from the Command.parse dispatch). */
    static Command parse(String cmd, Object[] cmdDetails, CommandState state) {
        cmd = cmd.substring(2).trim();
        if(!cmd.matches("(if|try|catch|finally|else|else if|while|for|continue|break|\\{|\\}|synchronized).*")) {
        	throwParseErrorS(cmdDetails, new RuntimeException("Only following java control statements allowed - if|try|catch|finally|else|else if|while|for|continue|break|\\{|\\}|synchronized"));
        }
        return new JavaControlCommand(cmd, cmdDetails, state);
    }
}
