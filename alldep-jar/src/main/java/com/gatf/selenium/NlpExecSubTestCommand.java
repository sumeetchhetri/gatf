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

/** Δ182 — promoted verbatim from the nested Command.NlpExecSubTestCommand (data + variables family; inherits the same members/nested types). */
public class NlpExecSubTestCommand extends ExecSubTestCommand {
		NlpExecSubTestCommand(String val, Object[] cmdDetails, CommandState state) {
            super(cmdDetails, state);
            String[] parts = val.trim().split("[\t ]+");
            if(parts.length==0) {
            	throwError(fileLineDetails, new RuntimeException("Please specify a subtest name to execute"));
            }
            
            int iters = parts.length;
            if(parts.length>0) {
	            String trialname = unSantizedUnQuoted(val, state);
	            outer: while(true) {
	            	for (Command c : state.allSubTests) {
	                	SubTestCommand st = (SubTestCommand)c;
	    				if(st.hook==null && st.name.equalsIgnoreCase(trialname)) {
	    					subt = st;
	    					break outer;
	    				}
	            	}
	            	if(trialname.lastIndexOf(" ")==-1) break;
	            	iters--;
	            	trialname = trialname.substring(0, trialname.lastIndexOf(" "));
	            }
	            if(subt!=null) name = trialname;
            }
            
            int counter = name==null?1:iters;
            name = name==null?unSantizedUnQuoted(parts[0].trim(), state):name;
            for (Command c : state.allSubTests) {
            	SubTestCommand st = (SubTestCommand)c;
				if(st.hook==null && st.name.equalsIgnoreCase(name)) {
					subt = st;
					if(StringUtils.isBlank(sessionName)) {
						sessionName = subt.sessionName;
					}
					if(sessionId==null) {
						sessionId = subt.sessionId;
					}
					break;
				}
            }
            if(subt==null) {
            	// Δ221: also name the nearest keyword (`clik id@x` → did you mean `click`?), never for a declared subtest/func
            	List<String> declared = new ArrayList<String>();
            	for (Command c : state.allSubTests) declared.add(((SubTestCommand)c).name);
            	throwError(fileLineDetails, new RuntimeException("No func/subtest with that name found - " + name + KeywordSuggest.didYouMean(name, declared)));
            }
            
            for (; counter < parts.length; counter++) {
				String param = unSantizedUnQuoted(parts[counter].trim(), state);
				String[] pdet = param.split(":");
				if(pdet.length!=2) {
					throwError(fileLineDetails, new RuntimeException("Invalid parameter syntax, please use param-name:param-value syntax"));
				}
				if(subt.params.contains(pdet[0].trim())) {
					if(params.containsKey(pdet[0].trim())) {
						throwError(fileLineDetails, new RuntimeException("Duplicate parameter name `"+pdet[0].trim()+"`"));
					}
					if(pdet[1]!=null && pdet[1].length()>=2 && pdet[1].charAt(0)==pdet[1].charAt(pdet[1].length()-1)) {
			            if(pdet[1].charAt(0)=='"' || pdet[1].charAt(0)=='\'') {
			            	pdet[1] = pdet[1].substring(1, pdet[1].length()-1);
			            }
			        }
					params.put(pdet[0].trim(), pdet[1]);
				} else {
					if(subt.params.size()==0) {
						throwError(fileLineDetails, new RuntimeException((subt.isAFunc?"func":"subtest")+" does not specify any parameters"));
					} else {
						throwError(fileLineDetails, new RuntimeException("Invalid "+(subt.isAFunc?"func":"subtest")+" parameter name, allowed parameters are " + subt.params.toString()));
					}
				}
			}
            
    		/*if(counter<parts.length && !subt.isAFunc) {
    			if(parts[counter].trim().matches("@[0-9]+")) {
                    sessionId = Integer.parseInt(parts[counter].trim().substring(1)) - 1;
                    if(sessionId<0) {
                    	throwError(fileLineDetails, new RuntimeException("Session id should be greater than 0"));
                    }
                } else {
                    sessionName = unSantizedUnQuoted(parts[counter].trim(), state);
                }
    		}*/
            
            if(subt.params.size()!=params.size()) {
            	throwError(fileLineDetails, new RuntimeException("Please provide all the arguments for execution"));
            }

            if(!subt.isAFunc) {
	            state.addSubtest(this);
            }
        }
}
