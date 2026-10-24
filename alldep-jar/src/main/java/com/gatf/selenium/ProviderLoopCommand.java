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
import java.util.Map;
import java.util.UUID;
import org.apache.commons.lang3.StringUtils;
import com.gatf.executor.core.WorkflowContextHandler;
import com.gatf.selenium.ProviderLoopCommand.ProviderType;

/** Δ207 — promoted from Command's nested ProviderLoopCommand (the last nested classes, left by Δ182). */
public class ProviderLoopCommand extends Command {
    	enum ProviderType {
    		Counter, Provided, InlineSQL, InlineMongo, InlineFile, Optional
    	}
    	
        String name, dsn, query, filePath, collName;
        String[] vars, props;
        int index = Integer.MIN_VALUE;
        int end = Integer.MIN_VALUE;
        boolean isStateFul = false;
        boolean isValid = true;
        ProviderType type = ProviderType.Provided;
        ProviderLoopCommand(String val, Object[] cmdDetails, CommandState state, boolean isStateFul, ProviderType type) {
            super(cmdDetails, state);
            this.isStateFul = isStateFul;
            this.type = type;
            String[] parts = val.trim().split("[\t ]+");
            if(type==ProviderType.Optional) {
            	isValid = false;
    			if(state.dynProps.containsKey(parts[0].trim()) && state.dynProps.get(parts[0].trim()).toLowerCase().matches("yes|true|1|enabled|on")) {
    				isValid = true;
    			}
            } else if(type==ProviderType.Counter) {
            	if(parts.length==1 && !parts[0].trim().isEmpty()) {
            		try
                    {
            			index = 0;
                        end = Integer.valueOf(parts[0].trim());
                    }
                    catch (Exception e)
                    {
                        throwError(fileLineDetails, new RuntimeException("Counter end should be a number"));
                    }
            	} else if(parts.length==2) {
	                if(!parts[0].trim().isEmpty()) {
	                    try
	                    {
	                        index = Integer.valueOf(parts[0].trim());
	                    }
	                    catch (Exception e)
	                    {
	                        throwError(fileLineDetails, new RuntimeException("Counter start should be a number"));
	                    }
	                }
	                if(!parts[1].trim().isEmpty()) {
	                    try
	                    {
	                        end = Integer.valueOf(parts[1].trim());
	                    }
	                    catch (Exception e)
	                    {
	                        throwError(fileLineDetails, new RuntimeException("Counter end should be a number"));
	                    }
	                }
            	}
                if(index!=Integer.MIN_VALUE && end!=Integer.MIN_VALUE && index<end) {
                } else {
                    throwError(fileLineDetails, new RuntimeException("Counter needs both start and end values and start should be less than end"));
                }
            } else if(type==ProviderType.InlineSQL) {
                if(parts.length==3) {
                	String t = unSantizedUnQuoted(parts[0].trim(), state);
                	dsn = t.trim();
                	t = unSantizedUnQuoted(parts[1].trim(), state);
                	query = t.trim();
                	// Δ199a (wave-2 merge): a Redis data source takes a read command (HGETALL user:1); Δ199 changed the runtime
                	// but not this parse rule, so the documented Redis form never parsed
                	if(!query.toLowerCase().matches("^(select|with|call)[\t ]+.*") && type==ProviderType.InlineSQL
                			&& !com.gatf.db.RedisCommand.READ.contains(query.trim().split("[\t ]+")[0].toUpperCase(java.util.Locale.ROOT))) {
                		throwParseError(cmdDetails, new RuntimeException("SQL provider only allows select|with|call queries, or a Redis read command on a Redis data source"));
                	}
                	t = unSantizedUnQuoted(parts[2].trim(), state);
                	vars= t.split(",");
                } else {
                    throwParseError(cmdDetails, new RuntimeException("SQL provider command should have the syntax `#sql {dsn} {query} {var1,var2,..}`"));
                }
            } else if(type==ProviderType.InlineMongo) {
                // Δ184: was parts.length==3 while reading parts[3] and parts[4], so #mongo never parsed; the 4th argument is
                // the document fields and the 5th the variable names, as documented and as toCmd() writes them
                if(parts.length==5) {
                	String t = unSantizedUnQuoted(parts[0].trim(), state);
                	dsn = t.trim();
                	t = unSantizedUnQuoted(parts[1].trim(), state);
                	collName = t.trim();
                	t = unSantizedUnQuoted(parts[2].trim(), state);
                	query = t.trim();
            		try {
						WorkflowContextHandler.OM.readTree(query);
					} catch (Exception e) {
						throwParseError(cmdDetails, new RuntimeException("Mongo provider needs valid json queries"));
					}
                	t = unSantizedUnQuoted(parts[3].trim(), state);
                	props= t.split(",");
                	t = unSantizedUnQuoted(parts[4].trim(), state);
                	vars= t.split(",");
                	if(vars.length!=props.length) {
                		throwParseError(cmdDetails, new RuntimeException("Mongo provider needs same number of source/target property names"));
                	}
                } else {
                	if(type==ProviderType.InlineMongo)
                		throwParseError(cmdDetails, new RuntimeException("Mongo provider command should have the syntax `#mongo {dsn} {collection-name} {query} {col1,col2,..} {var1,var2,..}`"));
                    throwParseError(cmdDetails, new RuntimeException("SQL provider command should have the syntax `#sql {dsn} {query} {var1,var2,..}`"));
                }
            } else if(type==ProviderType.InlineFile) {
                if(parts.length==2) {
                	String t = unSantizedUnQuoted(parts[0].trim(), state);
                	filePath = t.trim();
                	t = unSantizedUnQuoted(parts[1].trim(), state);
                	vars= t.split(",");
                } else {
                    throwParseError(cmdDetails, new RuntimeException("File provider command should have the syntax `#file {filepath} {var1,var2,..}`"));
                }
            } else {
                name = unSantizedUnQuoted(parts[0].trim(), state);
                if(parts.length>1 && !parts[1].trim().isEmpty()) {
                	if(isStateFul) {
                		throwError(fileLineDetails, new RuntimeException("Stateful Providers cannot specify index/start"));
                	}
                    try
                    {
                        index = Integer.valueOf(parts[1].trim());
                    }
                    catch (Exception e)
                    {
                        throwError(fileLineDetails, new RuntimeException("Provider index/start should be a number"));
                    }
                }
                if(parts.length>2 && !parts[2].trim().isEmpty()) {
                	if(isStateFul) {
                		throwError(fileLineDetails, new RuntimeException("Stateful Providers cannot specify end"));
                	}
                    try
                    {
                        end = Integer.valueOf(parts[2].trim());
                    }
                    catch (Exception e)
                    {
                        throwError(fileLineDetails, new RuntimeException("Provider end should be a number"));
                    }
                }
            }
        }
        String toCmd() {
            StringBuilder b = new StringBuilder();
            if(type==ProviderType.InlineSQL) {
                b.append("#sql ");
                b.append(dsn);
                b.append(" ");
                b.append(query);
                b.append(" ");
                b.append(StringUtils.join(vars, ","));
            } else if(type==ProviderType.InlineMongo) {
                b.append("#mongo ");
                b.append(dsn);
                b.append(" ");
                b.append(collName);
                b.append(" ");
                b.append(query);
                b.append(" ");
                b.append(StringUtils.join(props, ","));
                b.append(" ");
                b.append(StringUtils.join(vars, ","));
            } else if(type==ProviderType.InlineFile) {
                b.append("#sql ");
                b.append(dsn);
                b.append(" ");
                b.append(query);
                b.append(" ");
                b.append(StringUtils.join(vars, ","));
            } else {
            	if(type==ProviderType.Counter) {
            		b.append("#counter ");
            		b.append(index);
            		b.append(" ");
            		b.append(end);
            	} else {
	            	if(isStateFul) {
		            	b.append("#provider-sf ");
		            	b.append(name);
		            } else {
		            	b.append("#provider ");
		            	b.append(name);
	            		b.append(" ");
	            		b.append(index);
	            		b.append(" ");
	            		b.append(end);
		            }
            	}
            }
            if(!children.isEmpty())
            {
                b.append("\n{\n");
                for (Command c : children) {
                    b.append(c.toCmd());
                    b.append("\n");
                }
                b.append("}");
            }
            return b.toString();
        }
        String javacode() {
        	StringBuilder b = new StringBuilder();
        	if(type==ProviderType.Optional)
            {
        		if(isValid) {
	        		for (Command c : children) {
	                	b.append(genDebugInfo(c));
	                    b.append(c.javacode());
	                    b.append("\n");
	                }
        		}
        		return b.toString();
            }
            String vrn1 = state.varname();
            b.append("Map<String, Object> "+vrn1+" = get__loopcontext__();\n");
            b.append("\nset__loopcontext__(\"\");\n");
            if(type==ProviderType.Counter)
            {
                state.loopCounter++;
                state.pushItr();
                String loopname = state.currvarnameitr();
                b.append("\nfor(int " + loopname + "="+index+";"+loopname+"<" + end + ";"+loopname+"++) {\n");
                b.append("\nadd__loopcontext__arg(\"a1\","+loopname+");\n");
                for (Command c : children) {
                	b.append(genDebugInfo(c));
                    b.append(c.javacode());
                    b.append("\n");
                }
                b.append("}");
                state.prevvarnameitr();
                state.loopCounter--;
            }
            else if(index>=0)
            {
                b.append("set__provname__(\"" + esc(name) + "\");\n");
                b.append("set__provpos__(\"" + esc(name) + "\", " + index + ");\n{\n");
                state.pushItr();
                String loopname = state.currvarnameitr();
                b.append("int "+loopname + " = " + index +";\n");
                b.append("\nadd__loopcontext__arg(\"a1\","+loopname+");\n");
                for (Command c : children) {
                	b.append(genDebugInfo(c));
                    b.append(c.javacode());
                    b.append("\n");
                }
                b.append("}");
                state.prevvarnameitr();
                b.append("rem__provname__(\"" + esc(name) + "\");\n");
            }
            else if(!children.isEmpty())
            {
                state.loopCounter++;
                if(type==ProviderType.InlineSQL) {
                	name = UUID.randomUUID().toString();
                	b.append("int "+state.varname()+" = getSQLProviderTestDataMap(\""+esc(name)+"\", \""+esc(dsn)+"\", evaluate(\""+esc(query)+"\"), \""+esc(StringUtils.join(vars, ","))+"\").size();\n");
                } else if(type==ProviderType.InlineMongo) {
                	name = UUID.randomUUID().toString();
                	b.append("int "+state.varname()+" = getMongoProviderTestDataMap(\""+esc(name)+"\", \""+esc(dsn)+"\", evaluate(\""+esc(query)+"\"), \""+esc(collName)+"\", \""+esc(StringUtils.join(props, ","))+"\", \""+esc(StringUtils.join(vars, ","))+"\").size();\n");
                } else if(type==ProviderType.InlineFile) {
                	name = UUID.randomUUID().toString();
                	b.append("int "+state.varname()+" = getFileProviderTestDataMap(\""+esc(name)+"\", \""+esc(filePath)+"\", \""+esc(StringUtils.join(vars, ","))+"\").size();\n");
                } else {
                	b.append("int "+state.varname()+" = getProviderTestDataMap(\""+esc(name)+"\").size();\n");
                }
                b.append("set__provname__(\"" + esc(name) + "\");\n");
                String provLength = state.currvarname();
                state.pushItr();
                String loopname = state.currvarnameitr();
                if(isStateFul) {
                	b.append("initStateFulProvider(\""+esc(name)+"\");");
                }
                String indx = index>=0?index+"":"0";
                String endx = "((" + end + ">" + index + " && " + end + "<" + provLength + ")?"+end+":"+provLength+")";
                if(index==Integer.MIN_VALUE && end==Integer.MIN_VALUE) {
                	indx = "0";
                	endx = provLength;
                } else if(end==Integer.MIN_VALUE) {
                	endx = provLength;
                }
                if(isStateFul) {
                	b.append("\nfor(int " + loopname + "=preStateFulProvider(\""+esc(name)+"\", 0);"+loopname+"<" + provLength + ";"+loopname+"++) {\n");
                } else {
                	b.append("\nfor(int " + loopname + "="+indx+";"+loopname+"<" + endx + ";"+loopname+"++) {\n");
                }
                b.append("\nadd__loopcontext__arg(\"a1\","+loopname+");\n");
                b.append("set__provpos__(\"" + esc(name) + "\", " + loopname + ");\n");
                for (Command c : children) {
                	b.append(genDebugInfo(c));
                    b.append(c.javacode());
                    b.append("\n");
                }
                if(isStateFul) {
                	b.append("postStateFulProvider(\""+esc(name)+"\", "+loopname+");\n");
                }
                b.append("}");
                state.prevvarnameitr();
                b.append("rem__provname__(\"" + esc(name) + "\");\n");
                if(type==ProviderType.InlineSQL || type==ProviderType.InlineMongo || type==ProviderType.InlineFile) {
                	b.append("delProvider(\""+esc(name)+"\");\n");
                }
                state.loopCounter--;
            }
            b.append("\nset__loopcontext__("+vrn1+");\n");
            return b.toString();
        }
        public static String[] toSampleSelCmd() {
        	return new String[] {
        		"Provider Loop block",
        		"\t#provider {find-expr}\n\t{\n\t\tcode\n\t}",
        		"\t#p {find-expr}\n\t{\n\t\tcode\n\t}",
        		"\t#counter {start-index} {end-index}\n\t{\n\t\tcode\n\t}",
        		"\t#counter {end-index}\n\t{\n\t\tcode\n\t}",
        		"\t#c {start-index} {end-index}\n\t{\n\t\tcode\n\t}",
        		"\t#c {end-index}\n\t{\n\t\tcode\n\t}",
        		"\t#sql {dsn} {query} {var1,var2,..}\n\t{\n\t\tcode\n\t}",
        		"\t#mongo {dsn} {collection-name} {query} {col1,col2,..} {var1,var2,..}\n\t{\n\t\tcode\n\t}",
        		"\t#file {filepath} {var1,var2,..}\n\t{\n\t\tcode\n\t}",
				"Examples :-",
				"\t#provider \"provider-name\"\n\t{\n\t\texec @print(@index)\n\t\tclick xpath@'$provider-variable-1'\n\t}",
				"\t#provider \"provider-name\" 0 3\n\t{\n\t\texec @print(@index)\n\t\tclick xpath@'$provider-variable-1'\n\t}",
				"\t#provider \"provider-name\" 2\n\t{\n\t\texec @print(@index)\n\t\tclick xpath@'$provider-variable-1'\n\t}",
				"\t#p \"provider-name\"\n\t{\n\t\texec @print(@index)\n\t\tclick xpath@'$provider-variable-1'\n\t}",
				"\t#p \"provider-name\" 0 3\n\t{\n\t\texec @print(@index)\n\t\tclick xpath@'$provider-variable-1'\n\t}",
				"\t#p \"provider-name\" 2\n\t{\n\t\texec @print(@index)\n\t\tclick xpath@'$provider-variable-1'\n\t}",
				"\t#counter 0 5\n\t{\n\t\texec @print(@index)\n\t}",
				"\t#counter 5\n\t{\n\t\texec @print(@index)\n\t}",
				"\t#c 0 5\n\t{\n\t\texec @print(@index)\n\t}",
				"\t#c 5\n\t{\n\t\texec @print(@index)\n\t}",
				"\t#sql sqldsn \"select col1,col2 from some_table\" \"var1,var2\"\n\t{\n\t\texec @print(@index)\n\t\texec @print(@var1)\n\t\tclick xpath@'$var2'\n\t}",
				"\t#file \"/tmp/path/file.txt\" \"var1,var2\"\n\t{\n\t\texec @print(@index)\n\t\texec @print(@var1)\n\t\tclick xpath@'$var2'\n\t}"
            };
        }
    /** Δ207: parse factory for `#sql` (moved from the Command.parse dispatch). */
    static Command parseSql(String cmd, Object[] cmdDetails, CommandState state) {
        cmd = cmd.substring(5).trim();
        if(cmd.isEmpty()) {
        	throwParseErrorS(cmdDetails, new RuntimeException("Provider details required"));
        }
        return new ProviderLoopCommand(cmd.trim(), cmdDetails, state, false, ProviderType.InlineSQL);
    }
    /** Δ207: parse factory for `#mongo` (moved from the Command.parse dispatch). */
    static Command parseMongo(String cmd, Object[] cmdDetails, CommandState state) {
        cmd = cmd.substring(7).trim();
        if(cmd.isEmpty()) {
        	throwParseErrorS(cmdDetails, new RuntimeException("Provider details required"));
        }
        return new ProviderLoopCommand(cmd.trim(), cmdDetails, state, false, ProviderType.InlineMongo);
    }
    /** Δ207: parse factory for `#file` (moved from the Command.parse dispatch). */
    static Command parseFile(String cmd, Object[] cmdDetails, CommandState state) {
        cmd = cmd.substring(6).trim();
        if(cmd.isEmpty()) {
        	throwParseErrorS(cmdDetails, new RuntimeException("Provider details required"));
        }
        return new ProviderLoopCommand(cmd.trim(), cmdDetails, state, false, ProviderType.InlineFile);
    }
    /** Δ207: parse factory for `#provider` (moved from the Command.parse dispatch). */
    static Command parseProvider(String cmd, Object[] cmdDetails, CommandState state) {
        cmd = cmd.substring(10).trim();
        if(cmd.isEmpty()) {
        	throwParseErrorS(cmdDetails, new RuntimeException("Provider details required"));
        }
        return new ProviderLoopCommand(cmd.trim(), cmdDetails, state, false, ProviderType.Provided);
    }
    /** Δ207: parse factory for `#p` (moved from the Command.parse dispatch). */
    static Command parseP(String cmd, Object[] cmdDetails, CommandState state) {
        cmd = cmd.substring(3).trim();
        if(cmd.isEmpty()) {
        	throwParseErrorS(cmdDetails, new RuntimeException("Provider details required"));
        }
        return new ProviderLoopCommand(cmd.trim(), cmdDetails, state, false, ProviderType.Provided);
    }
    /** Δ207: parse factory for `#provider-sf` (moved from the Command.parse dispatch). */
    static Command parseProviderSf(String cmd, Object[] cmdDetails, CommandState state) {
        cmd = cmd.substring(13).trim();
        if(cmd.isEmpty()) {
        	throwParseErrorS(cmdDetails, new RuntimeException("Provider details required"));
        }
        return new ProviderLoopCommand(cmd.trim(), cmdDetails, state, true, ProviderType.Provided);
    }
    /** Δ207: parse factory for `#p-sf` (moved from the Command.parse dispatch). */
    static Command parsePSf(String cmd, Object[] cmdDetails, CommandState state) {
        cmd = cmd.substring(6).trim();
        if(cmd.isEmpty()) {
        	throwParseErrorS(cmdDetails, new RuntimeException("Provider details required"));
        }
        return new ProviderLoopCommand(cmd.trim(), cmdDetails, state, true, ProviderType.Provided);
    }
    /** Δ207: parse factory for `#counter` (moved from the Command.parse dispatch). */
    static Command parseCounter(String cmd, Object[] cmdDetails, CommandState state) {
        cmd = cmd.substring(9).trim();
        if(cmd.isEmpty()) {
        	throwParseErrorS(cmdDetails, new RuntimeException("Counter details required"));
        }
        return new ProviderLoopCommand(cmd.trim(), cmdDetails, state, false, ProviderType.Counter);
    }
    /** Δ207: parse factory for `#c` (moved from the Command.parse dispatch). */
    static Command parseC(String cmd, Object[] cmdDetails, CommandState state) {
        cmd = cmd.substring(3).trim();
        if(cmd.isEmpty()) {
        	throwParseErrorS(cmdDetails, new RuntimeException("Counter details required"));
        }
        return new ProviderLoopCommand(cmd.trim(), cmdDetails, state, false, ProviderType.Counter);
    }
    /** Δ207: parse factory for `#optional` (moved from the Command.parse dispatch). */
    static Command parseOptional(String cmd, Object[] cmdDetails, CommandState state) {
        cmd = cmd.substring(10).trim();
        if(cmd.isEmpty()) {
        	throwParseErrorS(cmdDetails, new RuntimeException("Optional condition/dynprops variable for code enablement required"));
        }
        return new ProviderLoopCommand(cmd.trim(), cmdDetails, state, false, ProviderType.Optional);
    }
    /** Δ207: parse factory for `#o` (moved from the Command.parse dispatch). */
    static Command parseO(String cmd, Object[] cmdDetails, CommandState state) {
        cmd = cmd.substring(3).trim();
        if(cmd.isEmpty()) {
        	throwParseErrorS(cmdDetails, new RuntimeException("Optional condition/dynprops variable for code enablement required"));
        }
        return new ProviderLoopCommand(cmd.trim(), cmdDetails, state, false, ProviderType.Optional);
    }
}
