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

import static com.gatf.selenium.Command.esc;
import static com.gatf.selenium.Command.throwError;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.Set;
import java.util.Stack;
import java.util.UUID;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import javax.xml.xpath.XPathFactory;

/** Δ207 — promoted from Command's nested CommandState (the last nested classes, left by Δ182). */
class CommandState {
    	XPathFactory factory = XPathFactory.newInstance();
        boolean commentStart = false, codeStart = false, started = false;
        String origBasePath = "";
        String basePath = "";
        boolean isImportedFile = false;
        String testcaseDir = "";
        int concExec = 0;
        int starts = 0;
        int ends = 0;
       
        int ifTimeoutNum = 1;
        int timeoutNum = 60;
        long timeoutSleepGranularity = 1000;
       
        int modeExecType = 0;
        boolean isSTGenPhase = false;
        boolean modeEnableGlobalTimeouts = true;
        boolean modeEnableConcurrentWebDriver = false;
        boolean hasNetapixCommand = false;
        // E13: this file is the configured loginOnce script: a plain `close` first saves the storage state
        boolean isLoginOnceScript = false;
        // M4: the script uses route/unroute: non-Chromium sessions then ask for a BiDi socket (webSocketUrl)
        boolean hasRouteCommand = false;
        /** M8/M11: emulate / clock need CDP or the BiDi socket (webSocketUrl asked for like route's). */
        boolean hasEmulateCommand = false;
        // M1: the project's config has autoWait on; codegen then also emits probes for raw Actions drags
        boolean autoWait = false;

        int NUMBER = 1;
        int NUMBER_COND = 1;
        int NUMBER_EXC = 1;
        int NUMBER_ST = 1;
        int NUMBER_AL = 1;
        int NUMBER_RD = 1;
        int NUMBER_TH = 1;
        int loopCounter = 0;
        String invXpathErrs = "";

        int NUMBER_SC = 1;
        Stack<String> stck = new Stack<String>();
        String sc = null, psc = null;

        int NUMBER_PARC = 1;
        Stack<String> stckPar = new Stack<String>();
        String parc = null, pparc = null;

        int NUMBER_ITER = 1;
        Stack<String> stckIter = new Stack<String>();
        String itr = null, pitr = null;

        int NUMBER_ICNTXT = 1;
        Stack<String> stckifcnt = new Stack<String>();
        String ifcnt = null, pifcnt = null;

        List<Object[]> subtestDetails = new ArrayList<Object[]>();
        Set<String> systemReservedKeys = new HashSet<String>() {{
        	add("loop over");
        	add("begin code in");
        	add("end code");
        	add("if");
        	add("ifnot");
        	add("else if");
        	add("else ifnot");
        	add("else");
        	add("wait till visible");
        	add("wait for");
        }};
		Set<String> subtestDups = new HashSet<String>();
        List<Command> allSubTests = new ArrayList<Command>();
        Set<String> layers = new HashSet<String>();
        
        String layerStr = null;
        
        Properties configProps = null;
        Map<String, String> dynProps = new HashMap<String, String>();
        Map<String, String> functions = new HashMap<>();
        
        String getLayers() {
            if(layerStr==null) {
                StringBuilder b = new StringBuilder();
                for (String s : layers) {
                    b.append("evaluate(\"" + esc(s) + "\")");
                    b.append(",");
                }
                if(b.length()>0 && b.charAt(b.length()-1)==',') {
                   b.deleteCharAt(b.length()-1);
                } else {
                    b.append("\"\"");
                }
                layerStr = b.toString();
            }
            return layerStr;
        }
        
        /** M6: the file's hook block of this kind, or null. */
        SubTestCommand hook(String kind) {
            for (Command c : allSubTests) {
                if(c instanceof SubTestCommand && kind.equals(((SubTestCommand)c).hook)) return (SubTestCommand)c;
            }
            return null;
        }

        /** M6: true when a subtest of this script (not an imported one) is marked {@code only}. */
        boolean hasOnly() {
            return firstOnly() != null;
        }

        /** E10: the first subtest of this script (not an imported one) marked {@code only}, or null. */
        SubTestCommand firstOnly() {
            for (Command c : allSubTests) {
                if(c instanceof SubTestCommand && "only".equals(((SubTestCommand)c).marker) && !((SubTestCommand)c).imported) return (SubTestCommand)c;
            }
            return null;
        }

        void addSubtest(SubTestCommand st) {
            if(st.hook!=null) {
                if(isImportedFile) return;   // M6: hooks belong to their own script; an imported file lends subtests/funcs only
                if(hook(st.hook)!=null) {
                    throwError(st.fileLineDetails, new RuntimeException("Duplicate " + st.hook + " hook defined"));
                }
                allSubTests.add(st);
                return;
            }
            st.imported = isImportedFile;
            if(subtestDups.contains(st.name)) {
                throwError(st.fileLineDetails, new RuntimeException("Duplicate "+(st.isAFunc?"func":"subtest")+" defined"));
            }
            for (String rkey : systemReservedKeys) {
				if(rkey.startsWith(st.name)) {
					throwError(st.fileLineDetails, new RuntimeException((st.isAFunc?"func":"subtest") + " name cannot begin with a reserved keyword ["+rkey.trim()+"]"));
				}
			}
            subtestDups.add(st.name);
            allSubTests.add(st);
            //subtestDetails.add(new Object[]{st.name, st.sessionName, st.sessionId+"", st.fileLineDetails, st.fName, true, st.isAFunc});
        }
        
        void addSubtest(ExecSubTestCommand st) {
            if(!st.state.isImportedFile) {
            	subtestDetails.add(new Object[]{st.subt.name, st.sessionName, st.sessionId+"", st.fileLineDetails, st.subt.fName, false, st.subt.isAFunc});
            }
        }

        /**
         * Δ163o: the parser peeks at the statement after a var / plugin / frame / tab / window / transient-provider line
         * (nextCommand) and, when no block follows, rewinds and parses it again. Constructing a subtest/func or an @call
         * registers it, so the re-parse failed with "Duplicate subtest defined" (or listed the call twice). Undo that.
         */
        void unpeek(Command peeked) {
            // Wave-4 merge (found by Δ203): a peeked '/*' or code-block start opened the comment / code state, so the
            // re-parse read that line as comment or code text and wrote it into the Java raw (an untrusted-text path)
            if(peeked instanceof MultiCommentCommand) commentStart = false;
            if(peeked instanceof CodeCommand) codeStart = false;
            if(peeked instanceof SubTestCommand) {
                SubTestCommand st = (SubTestCommand) peeked;
                allSubTests.remove(st);
                if(st.hook == null) subtestDups.remove(st.name);
            } else if(peeked instanceof ExecSubTestCommand && !subtestDetails.isEmpty()) {
                ExecSubTestCommand ec = (ExecSubTestCommand) peeked;
                Object[] last = subtestDetails.get(subtestDetails.size() - 1);
                if(last[3] == ec.fileLineDetails) subtestDetails.remove(subtestDetails.size() - 1);
            }
        }
        Map<String, String> qss = new HashMap<String, String>();
        Set<String> visitedFiles = new HashSet<String>();

        String varnamerandom() {
            return "___vd___" + NUMBER_RD++;
        }

        String alvarname() {
            return "___a___" + NUMBER_AL++;
        }

        String varname() {
            return "___w___" + NUMBER++;
        }

        String currvarname() {
            return "___w___" + (NUMBER-1);
        }

        String evarname() {
            return "___e___" + NUMBER_EXC++;
        }

        String currvarnamesc() {
            return sc;
        }

        String thisat() {
            return "___th___" + NUMBER_TH++;
        }

        String currthisat() {
            return "___th___" + (NUMBER_TH-1);
        }

        String prevvarnamesc() {
            stck.pop();
            sc = stck.size()==1?stck.peek():psc;
            return psc;
        }

        void pushSc() {
            psc = sc;
            sc = "___sc___" + NUMBER_SC++;
            stck.push(sc);
        }

        String currvarnameparc() {
            return parc;
        }

        String prevvarnameparc() {
            stckPar.pop();
            parc = stckPar.size()==1?stckPar.peek():pparc;
            return pparc;
        }

        void pushParc() {
            pparc = parc;
            parc = "___pc___" + NUMBER_PARC++;
            stckPar.push(parc);
        }

        String currvarnameifcnt() {
            return ifcnt;
        }

        String prevvarnameifcnt() {
            stckifcnt.pop();
            ifcnt = stckifcnt.isEmpty()?pifcnt:stckifcnt.peek();   // Δ240d: the enclosing if's flag at any depth (was the single pifcnt below depth 2)
            return pifcnt;
        }

        void pushifcnt() {
            pifcnt = ifcnt;
            ifcnt = "___ifcnt___" + NUMBER_ICNTXT++;
            stckifcnt.push(ifcnt);
        }

        String condvarname() {
            return "___c___" + NUMBER_COND++;
        }

        String currcondvarname() {
            return "___c___" + (NUMBER_COND-1);
        }

        String currvarnameitr() {
            return itr;
        }

        String prevvarnameitr() {
            stckIter.pop();
            itr = stckIter.size()==1?stckIter.peek():pitr;
            return pitr;
        }

        void pushItr() {
            pitr = itr;
            itr = "___itr___" + NUMBER_ITER++;
            stckIter.push(itr);
        }

        String unsanitize(String val) {
            if(val.trim().isEmpty())return val;
            for (String qs : qss.keySet())
            {
                val = val.replace(qss.get(qs), qs);
            }
            for (String qs : qss.keySet())
            {
                val = val.replace(qss.get(qs), qs);
            }
            return val;
        }

        String sanitize(String cmd) {
            Pattern p = Pattern.compile("\"(?:\\\\\\\"|[^\\\"])*\"");
            Matcher m = p.matcher(cmd);
            while (m.find()) {
            	String g = m.toMatchResult().group();
                if(!qss.containsKey(g)) {
                	String repl = "######" + UUID.randomUUID().toString() + "######";
                    qss.put(g, repl);
                    cmd = cmd.replace(g, repl);
                } else {
                	cmd = cmd.replace(g, qss.get(g));
                }
            }
            /*for (String qs : qss.keySet())
            {
                cmd = cmd.replace(qs, qss.get(qs));
            }*/
            p = Pattern.compile("'(?:\\\\'|[^'])*'");
            m = p.matcher(cmd);
            while (m.find()) {
            	String g = m.toMatchResult().group();
                if(!qss.containsKey(g)) {
                	String repl = "######" + UUID.randomUUID().toString() + "######";
                    qss.put(g, repl);
                    cmd = cmd.replace(g, repl);
                } else {
                	cmd = cmd.replace(g, qss.get(g));
                }
            }
            /*for (String qs : qss.keySet())
            {
                cmd = cmd.replace(qs, qss.get(qs));
            }*/
            return cmd;
        }
}
