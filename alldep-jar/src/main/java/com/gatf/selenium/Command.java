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

import static com.gatf.selenium.CommandKeyword.kw;
import static com.gatf.selenium.CommandKeyword.when;
import static com.gatf.selenium.CommandKeyword.Match.*;
import static com.gatf.selenium.ActionKeyword.act;
import static com.gatf.selenium.ActionKeyword.actWhen;

import java.awt.event.KeyEvent;
import java.io.File;
import java.io.FileInputStream;
import java.lang.reflect.Method;
import java.security.Security;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Comparator;
import java.util.Enumeration;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.ListIterator;
import java.util.Map;
import java.util.Properties;
import java.util.Set;
import java.util.Stack;
import java.util.UUID;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import javax.xml.xpath.XPathExpressionException;
import javax.xml.xpath.XPathFactory;

import org.apache.commons.io.FileUtils;
import org.apache.commons.lang3.StringUtils;
import org.apache.commons.lang3.SystemUtils;
import org.apache.commons.lang3.exception.ExceptionUtils;
import org.apache.commons.lang3.tuple.ImmutablePair;
import org.apache.commons.text.StringEscapeUtils;
import org.openqa.selenium.Keys;
import org.openqa.selenium.logging.LoggingPreferences;
import org.reflections.Reflections;

import com.gatf.executor.core.AcceptanceTestContext;
import com.gatf.executor.core.GatfExecutorConfig;
import com.gatf.executor.core.WorkflowContextHandler;
import com.gatf.selenium.ProviderLoopCommand.ProviderType;
import com.gatf.selenium.SeleniumTest.GatfRunTimeError;
import com.gatf.selenium.plugins.ApiPlugin;
import com.gatf.selenium.plugins.CurlPlugin;
import com.gatf.selenium.plugins.JsonPlugin;
import com.gatf.selenium.plugins.XmlPlugin;

//https://www.autoitscript.com/site/autoit/
//http://sikulix.com/

public class Command {
	
    protected boolean isTop = false;
    // Q1: concurrent - loaded and read by parallel sessions/servers (was a plain HashMap)
    protected static Map<String, String> plugins = new java.util.concurrent.ConcurrentHashMap<String, String>();
    protected CommandState state;
    protected String name;
    protected Object[] fileLineDetails;
    protected Map<String, SeleniumDriverConfig> mp;
    protected String className = "STC_" + System.nanoTime() + "";
    protected List<Command> children = new ArrayList<Command>();
    protected static boolean isSubtestScope = false;
    // M1: statement written as `nowait <action> ...` or `<action>! ...`: its actions skip the auto-wait
    protected boolean noWait = false;

    static Pattern p = Pattern.compile("\"([^\"]*)\"");
    static Pattern WAIT = Pattern.compile("^\\?\\?([0-9]*)");
    static Pattern WAIT_IF = Pattern.compile("^\\?\\?(\\+|\\-)([0-9]*)");
    // Δ145b: `else if <cond>` / `else ifnot <cond>`
    static final Pattern ELSE_IF = Pattern.compile("^else[ \\t]+(ifnot|if)[ \\t]+");
    static Pattern WAIT_SOFT = Pattern.compile("^\\?\\?~([0-9]*)");
    // M6: hook blocks and subtest markers
    static Pattern HOOK_BLOCK = Pattern.compile("(?i)^(beforeall|beforeeach|aftereach|afterall)$");
    static Pattern SUBTEST_MARKER = Pattern.compile("(?i)^(only|skip|fixme)\\s+subtest\\s+");
    /** E10: the transpile error for an {@code only} marker under forbidOnly. */
    static final String FORBID_ONLY = "'only' is not allowed (forbidOnly)";
    /** M6: canonical hook name (beforeAll, beforeEach, afterEach, afterAll) of a HOOK_BLOCK line, any case. */
    static String hookName(String line) {
        for (String h : new String[] {"beforeAll", "beforeEach", "afterEach", "afterAll"}) {
            if (h.equalsIgnoreCase(line)) return h;
        }
        return null;
    }
    static Pattern CONCNUM = Pattern.compile("^\\^[\t ]*([0-9]+)");
    // M1: auto-wait opt-out forms for element actions: `nowait click id@x`, `nowait ??10 id@x click`, `click! id@x`
    static final String NOWAIT_VERBS = "(?:click(?:fo|nf)?|(?:type|sendkeys|chord|randomize)(?:bl|ch|bk|cl|fo)?|select|hover|hoverclick"
            + "|clear|submit|upload|doubleclick|dblclick)";
    static Pattern NOWAIT_PREFIX = Pattern.compile("^nowait[\t ]+(?=(?:" + NOWAIT_VERBS + "|actions)(?:[\t ]|$)|\\?\\?)", Pattern.CASE_INSENSITIVE);
    static Pattern NOWAIT_BANG = Pattern.compile("^(" + NOWAIT_VERBS + ")!(?=[\t ]|$)", Pattern.CASE_INSENSITIVE);

    /** M1: strips an auto-wait opt-out marker; returns null when the statement has none. */
    static String stripNoWait(String cmd) {
        Matcher m = NOWAIT_PREFIX.matcher(cmd);
        if(m.find()) return cmd.substring(m.end());
        m = NOWAIT_BANG.matcher(cmd);
        if(m.find()) return m.group(1) + cmd.substring(m.end());
        return null;
    }

    Command(Object[] fileLineDetails, CommandState state) {
        this.fileLineDetails = fileLineDetails;
        this.state = state;
    }
    
    public static Object[] getSubtestFromCall(String line, String testcaseFileName, AcceptanceTestContext context, Command allcmds) {
    	List<String> commands = new ArrayList<String>();
    	try {
    		allcmds = allcmds!=null?allcmds:Command.read(context.getResourceFile(testcaseFileName), commands, context);
    		CommandState state = new CommandState();
    		state.allSubTests = allcmds.state.allSubTests;
    		Object[] cmdDetails = new Object[]{line, 1, null, "", state, ""};
			if(line.trim().startsWith("@call")) {
				String cmd = utf8Trim(line.substring(6).trim().trim());
		        cmd = state.sanitize(cmd);
				ExecSubTestCommand ecmd = new ExecSubTestCommand(cmd, cmdDetails, state);
				for (Command c : allcmds.children) {
					if(c instanceof SubTestCommand) {
						if(((SubTestCommand)c).name.equals(ecmd.name)) {
							return c.fileLineDetails;
						}
					}
				}
			} else {
				NlpExecSubTestCommand ecmd = new NlpExecSubTestCommand(line.trim(), cmdDetails, state);
				for (Command c : allcmds.children) {
					if(c instanceof SubTestCommand) {
						if(((SubTestCommand)c).name.equals(ecmd.name)) {
							return c.fileLineDetails;
						}
					}
				}
			}
		} catch (Exception e) {
			e.printStackTrace();
		}
    	return new Object[] {};
    }
    
    public static List<String> getSubtestsForFile(String testcaseFileName, AcceptanceTestContext context, boolean withException) throws Exception {
    	List<String> subtests = new ArrayList<String>();
    	try {
    		List<String> commands = new ArrayList<String>();
    		Command allcmds = Command.read(context.getResourceFile(testcaseFileName), commands, context);
    		CommandState state = new CommandState();
    		state.allSubTests = allcmds.state.allSubTests;
    		for(Command cmd: allcmds.state.allSubTests) {
    			if(cmd instanceof SubTestCommand && ((SubTestCommand)cmd).hook==null) {
    				SubTestCommand scmd = (SubTestCommand)cmd;
    				subtests.add("@call \"" + scmd.name.replace('"', '\"') + "\"");
    			}
    		}
		} catch (Exception e) {
			if(withException) throw e;
			else e.printStackTrace();
		}
    	return subtests;
    }

    public String getClassName() {
        return className;
    }

    /** Δ163n (bug 5): generated method names ({@code __st__N}) of the real subtests (not funcs, not hooks) of a parsed script. */
    public static java.util.Set<String> subtestMethodNames(Command root) {
        java.util.Set<String> s = new java.util.HashSet<String>();
        if(root!=null && root.state!=null && root.state.allSubTests!=null) {
            for(Command c: root.state.allSubTests) {
                if(c instanceof SubTestCommand && !((SubTestCommand)c).isAFunc && ((SubTestCommand)c).hook==null) {
                    s.add(((SubTestCommand)c).fName);
                }
            }
        }
        return s;
    }

    /** Δ163p (bug 6): a lexical error (SelLexer) as one parse error on its line, with the column. */
    static GatfSelCodeParseError lexError(Object[] o, SelLexer.LexError lx) {
        return new GatfSelCodeParseError("Error parsing command at line "+o[1]+" in file "+o[2]+" ("+o[0].toString().trim()+")", o,
                new RuntimeException(lx.message)).at(lx.column, null);
    }

    /** Δ163o: one line per parse error ("<message>: <cause>"), for -validate-sel's error text. */
    static String parseErrorText(GatfSelCodeParseError e) {
        List<GatfSelCodeParseError> all = e.multiple != null && !e.multiple.isEmpty() ? e.multiple : java.util.Collections.singletonList(e);
        StringBuilder b = new StringBuilder();
        for (GatfSelCodeParseError x : all) {
            String m = x.getMessage() == null ? "" : x.getMessage().trim();
            String why = x.details != null && x.details.length > 3 && x.details[3] != null ? x.details[3].toString().trim() : "";
            if (!why.isEmpty() && !m.contains(why)) m = m.isEmpty() ? why : m + ": " + why;
            if (m.isEmpty()) continue;
            if (b.length() > 0) b.append('\n');
            b.append(m);
        }
        return b.length() > 0 ? b.toString() : "parse error";
    }

    void throwParseError(Object[] o) {
        throwParseError(o, null);
    }

    void throwParseError(Object[] o, Throwable e) {
        // Δ163n: 25 call sites pass null; GatfSelCodeParseError dereferences o, so the user saw an NPE message
        // ("Cannot load from object array because o is null") instead of the reason, on no line. Use this command's line.
        if(o==null) o = fileLineDetails;
        if(o==null) {   // Δ240d: no statement and no line either (SpotBugs, Δ238): a parse error without a location, not an NPE
            Object[] none = new Object[6];
            if(e!=null) throw new GatfSelCodeParseError("Error parsing command", none, e);
            throw new GatfSelCodeParseError("Error parsing command", none);
        }
        if(e!=null) {
            if(o!=null) {
                throw new GatfSelCodeParseError("Error parsing command at line "+o[1]+" in file "+o[2]+" ("+o[0].toString().trim()+")", o, e);
            }
            throw new GatfSelCodeParseError("Error parsing command at line "+fileLineDetails[1]+" in file "+fileLineDetails[2]+" ("+fileLineDetails[0].toString().trim()+")", o, e);
        }
        if(o!=null) {
            throw new GatfSelCodeParseError("Error parsing command at line "+o[1]+" in file "+o[2]+" ("+o[0].toString().trim()+")", o);
        }
        throw new GatfSelCodeParseError("Error parsing command at line "+fileLineDetails[1]+" in file "+fileLineDetails[2]+" ("+fileLineDetails[0].toString().trim()+")", o);
    }

    static void throwParseErrorS(Object[] o, Throwable e) throws GatfSelCodeParseError {
        if(e!=null) {
            throw new GatfSelCodeParseError("Error parsing command at line "+o[1]+" in file "+o[2]+" ("+o[0].toString().trim()+")", o, e);
        }
        throw new GatfSelCodeParseError("Error parsing command at line "+o[1]+" in file "+o[2]+" ("+o[0].toString().trim()+")", o);
    }

    static void throwError(Object[] o, Throwable e) {
        if(e!=null) {
            throw new GatfSelCodeParseError("Error at line "+o[1]+" in file "+o[2]+" ("+o[0].toString().trim()+")", o, e);
        }
        throw new GatfSelCodeParseError("Error at line "+o[1]+" in file "+o[2]+" ("+o[0].toString().trim()+")", o);
    }

    int weight() {
        return 100;
    }

    static String utf8Trim(String str) {
    	if(str!=null && str.length()>0 && !StringUtils.isAsciiPrintable(str.substring(0, 1))) {
        	for (String utf8 : WHT_SPC_CHARS) {
        		if(str.startsWith(utf8)) {
        			str = str.substring(1);
        		}
			}
        	/*if(str.toCharArray()[0]==(char)-96) {
        		str = str.substring(1);
        	}*/
        	return utf8Trim(str);
        }
    	return str;
    }
    
    //Refer to the utf8 whitespace characters list -- https://unicode-explorer.com/articles/space-characters
    static final String[] WHT_SPC_CHARS = {"\u0000", "\u0020", "\u00A0", "\u2000", "\u2001", "\u2002", "\u2003", "\u2004", "\u2005", "\u2006", "\u2007", "\u2008", "\u2009", "\u200A", "\u202F", "\u205F", "\u3000", "\u200B", "\u2060", "\uFEFF", "\u180E", "\u2800", "\u3164", "\uFFA0"};
    // Phase 7: strip a trailing end-of-line // comment from a (sanitized) command line.
    // The '//' must be whitespace-preceded, so URL schemes (http://, https://, ws://,
    // file:///) are never mistaken for a comment; a full-line // (index 0) is left intact so
    // it still becomes a CommentCommand. Quoted text is already placeholder-masked by
    // sanitize(), so a // inside a string is invisible here. Returns the line up to the
    // comment marker, right-trimmed.
    static String stripTrailingLineComment(String cmd) {
        if(cmd==null || cmd.length()<3) return cmd;
        for(int i=1; i<cmd.length()-1; i++) {
            if(cmd.charAt(i)=='/' && cmd.charAt(i+1)=='/') {
                char prev = cmd.charAt(i-1);
                if(prev==' ' || prev=='\t') {
                    return cmd.substring(0, i).replaceAll("[ \\t]+$", "");
                }
            }
        }
        return cmd;
    }

    /**
     * Δ207: the seleasy statement dispatch, keyword → parse factory (a static method on the command's class). Command.parse
     * tries the rows in order once the block states (value list, block comment, code block) are handled; the first match
     * wins, so a longer keyword must come before a shorter one it starts with ("??+" before "??", "screenshot compare"
     * before "screenshot"). A line no row matches is blank (a no-op), a plugin, a func/subtest call, or an error.
     * tools/gen-commands/gen_commands.py builds docs/seleasy/commands.json from the kw(...) rows; see CommandKeyword.
     */
    static final List<CommandKeyword> KEYWORDS = List.of(
        kw(STARTS, "??+", WaitTillElementVisibleOrInvisibleCommand::parseVisibleIf),
        kw(STARTS, "wait till visible ", WaitTillElementVisibleOrInvisibleCommand::parseWaitTillVisible),
        kw(STARTS, "??-", WaitTillElementVisibleOrInvisibleCommand::parseInvisibleIf),
        kw(STARTS, "wait for ", WaitTillElementVisibleOrInvisibleCommand::parseWaitFor),
        kw(STARTS, "??~", WaitTillElementVisibleOrInvisibleCommand::parseSoft),
        kw(STARTS, "??", WaitTillElementVisibleOrInvisibleCommand::parseWait),
        kw(STARTS, "//", CommentCommand::parse),
        kw(STARTS, "/*", MultiCommentCommand::parse),
        // Δ145b: a '*/' with no open block comment is an error, no longer a silent no-op; a '*/' elsewhere in a
        // line (route **/api/x, xpath@//div/*/a) is ordinary text and the statement runs
        when((c, lc) -> c.indexOf("*/")==0, Command::parseStrayCommentEnd),
        kw(EQUALS, "<<<", CodeCommand::parseBlock),
        kw(STARTS, "<<<(", CodeCommand::parseBlock),
        kw(EQUALS, ">>>", EndCodeCommand::parse),
        kw(STARTS, "begin code in ", CodeCommand::parseBeginCode),
        kw(EQUALS, "end code", EndCodeCommand::parse),
        kw(STARTS, "?", IfCommand::parseQ),
        kw(STARTS, "?!", IfCommand::parseQ),
        kw(STARTS, "if ", IfCommand::parse),
        kw(STARTS, "ifnot ", IfCommand::parse),
        kw(STARTS, ":?", ElseIfCommand::parseColon),
        kw(STARTS, ":?!", ElseIfCommand::parseColon),
        // Δ145b: the condition starts after the matched keyword, with any run of spaces/tabs between the words
        // (ELSE_IF); the two literal rows are subsumed by it and stay for tools/gen-commands
        kw(STARTS, "else if ", ElseIfCommand::parse),
        kw(STARTS, "else ifnot ", ElseIfCommand::parse),
        when((c, lc) -> ELSE_IF.matcher(c).lookingAt(), ElseIfCommand::parse),
        kw(STARTS, ":", ElseCommand::parse),
        kw(EQUALS, "else", ElseCommand::parse),
        kw(STARTS, "#j", JavaControlCommand::parse),
        kw(STARTS, "#sql ", ProviderLoopCommand::parseSql),
        kw(STARTS, "#mongo ", ProviderLoopCommand::parseMongo),
        kw(STARTS, "#file ", ProviderLoopCommand::parseFile),
        kw(STARTS, "#provider ", ProviderLoopCommand::parseProvider),
        kw(STARTS, "#p ", ProviderLoopCommand::parseP),
        kw(STARTS, "#provider-sf ", ProviderLoopCommand::parseProviderSf),
        kw(STARTS, "#p-sf ", ProviderLoopCommand::parsePSf),
        kw(STARTS, "#counter ", ProviderLoopCommand::parseCounter),
        kw(STARTS, "#c ", ProviderLoopCommand::parseC),
        kw(STARTS, "#optional ", ProviderLoopCommand::parseOptional),
        kw(STARTS, "#o ", ProviderLoopCommand::parseO),
        kw(STARTS, "#transient-provider ", TransientProviderCommand::parse),
        kw(STARTS, "#transient-variable ", TransientVariableCommand::parse),
        kw(STARTS, "#tv ", TransientVariableCommand::parseTv),
        kw(STARTS, "#tp ", TransientProviderCommand::parseTp),
        // #transient-suite-provider / #tsp (TransientProviderCommand with suite=true) stay disabled
        kw(STARTS, "## ", ScopedLoopCommand::parseScoped),
        kw(STARTS, "# ", ScopedLoopCommand::parseHash),
        kw(STARTS, "loop over ", ScopedLoopCommand::parseLoopOver),
        kw(STARTS, "readfile ", ReadFileCommand::parse),
        kw(STARTS, "#readfile ", ReadFileCommand::parse),   // Δ163o: #readfile is the documented form
        kw(STARTS, "filevar ", FileVarCommand::parse),
        kw(STARTS, "dsq ", DSQueryCommand::parseDsq),
        kw(STARTS, "ds query ", DSQueryCommand::parse),
        kw(STARTS, "[", ValueListCommand::parse),
        kw(STARTS, "]", EndValueListCommand::parse),
        kw(STARTS, "{", StartCommand::parse),
        kw(STARTS, "}", EndCommand::parse),
        kw(STARTS, "pass ", PassCommand::parse),
        kw(EQUALS_IC, "pass", PassCommand::parse),
        kw(STARTS, "fail ", FailCommand::parse),
        kw(EQUALS_IC, "fail", FailCommand::parse),
        kw(STARTS, "warn ", WarnCommand::parse),
        kw(EQUALS_IC, "warn", WarnCommand::parse),
        kw(STARTS_LC, "open ", BrowserCommand::parse),
        kw(STARTS_LC, "mode ", ModeCommand::parse),
        // capability_set (CapabilitySetPropertyCommand) stays disabled
        kw(STARTS_LC, "goto ", GotoCommand::parse),
        kw(STARTS_LC, "timeout ", TimeoutCommand::parse),
        kw(STARTS_LC, "layer ", LayerCommand::parse),
        kw(EQUALS_LC, "break", BreakCommand::parse),
        kw(EQUALS_LC, "continue", ContinueCommand::parse),
        kw(EQUALS_LC, "back", BackCommand::parse),
        kw(EQUALS_LC, "forward", ForwardCommand::parse),
        kw(EQUALS_LC, "refresh", RefreshCommand::parse),
        kw(STARTS_LC, "close", CloseCommand::parse),
        kw(STARTS_LC, "scroll ", ScrollCommand::parse),
        kw(EQUALS_LC, "waitready", WaitForReady::parse),
        kw(EQUALS_LC, "maximize", MaximizeCommand::parse),
        kw(STARTS_LC, "setting ", SettingCommand::parse),
        kw(STARTS_LC, "frame ", FrameCommand::parse),
        kw(STARTS_LC, "tab ", TabCommand::parse),
        kw(STARTS_LC, "window ", WindowCommand::parse),
        kw(EQUALS_IC, "window", WindowCommand::parse),
        kw(STARTS_LC, "printpdf ", PrintPDFCommand::parse),   // re-enabled (transport-agnostic print)
        kw(STARTS_LC, "mail ", MailCommand::parse),
        kw(STARTS_LC, "http", HttpCommand::parse),
        kw(STARTS_LC, "wopensave ", WindowOpenSaveInterceptJsCommand::parse),
        kw(STARTS_LC, "netapix ", NetworkAPIInterceptCommand::parse),
        kw(STARTS_LC, "a11y ", A11yCommand::parse),   // M10 accessibility
        kw(STARTS_LC, "db seed ", DbFixtureCommand::parse),   // Δ201 DB fixtures + state diff
        kw(STARTS_LC, "db restore ", DbFixtureCommand::parse),
        kw(STARTS_LC, "db teardown ", DbFixtureCommand::parse),
        kw(STARTS_LC, "db snapshot ", DbFixtureCommand::parse),
        kw(STARTS_LC, "db diff ", DbFixtureCommand::parse),
        kw(STARTS_LC, "graphql ", GraphQLCommand::parse),   // Δ164 GraphQL request
        kw(STARTS_LC, "ws ", WsCommand::parse),   // Δ166 WebSocket steps
        kw(STARTS_LC, "sse ", SseCommand::parse),   // Δ166 server-sent events steps
        kw(STARTS_LC, "db ", DbCommand::parse),   // Δ185 database query / assert steps
        kw(STARTS_LC, "excel ", DocStepCommand::parseExcel),   // Δ194 Excel cells / ranges / tables
        kw(STARTS_LC, "pdf ", DocStepCommand::parsePdf),   // Δ194 PDF text / tables / form fields
        kw(STARTS_LC, "email ", DocStepCommand::parseEmail),   // Δ194 email send / receive-and-check
        kw(STARTS_LC, "clock ", ClockCommand::parse),   // M11 clock control
        kw(STARTS_LC, "emulate ", EmulateCommand::parse),   // M8 emulation
        kw(STARTS_LC, "state ", StateCommand::parse),   // M5 auth state
        kw(STARTS_LC, "route ", RouteCommand::parse),   // M4 network mocking
        kw(EQUALS_LC, "unroute", RouteCommand::parse),
        kw(STARTS_LC, "unroute ", RouteCommand::parse),
        kw(STARTS_LC, "sleep ", SleepCommand::parse),
        // the element verbs: handleActions dispatches them (typeExStr / clickExStr cover type|sendkeys|chord|randomize and click)
        when((c, lc) -> lc.matches(Command.typeSwStr) || lc.matches(Command.typeExStr), Command::parseAction),
        kw(STARTS_LC, "select ", Command::parseAction),
        when((c, lc) -> lc.matches(Command.clickSwStr) || lc.matches(Command.clickExStr), Command::parseAction),
        kw(STARTS_LC, "doubleclick ", Command::parseAction),
        kw(EQUALS_LC, "doubleclick", Command::parseAction),
        kw(STARTS_LC, "dblclick ", Command::parseAction),
        kw(EQUALS_LC, "dblclick", Command::parseAction),
        kw(STARTS_LC, "hover ", Command::parseAction),
        kw(EQUALS_LC, "hover", Command::parseAction),
        kw(STARTS_LC, "actions ", Command::parseAction),
        kw(STARTS_LC, "hoverclick ", Command::parseAction),
        kw(STARTS_LC, "clear ", Command::parseAction),
        kw(EQUALS_LC, "clear", Command::parseAction),
        kw(STARTS_LC, "submit ", Command::parseAction),
        kw(EQUALS_LC, "submit", Command::parseAction),
        kw(STARTS_LC, "upload ", Command::parseAction),
        kw(STARTS_LC, "robot ", RobotCommand::parse),
        kw(EQUALS_LC, "scrollup", RobotCommand::parse),
        kw(EQUALS_LC, "scrolldown", RobotCommand::parse),
        kw(EQUALS_LC, "scrollpageup", RobotCommand::parse),
        kw(EQUALS_LC, "scrollpagedown", RobotCommand::parse),
        kw(STARTS_LC, "var ", VarCommand::parse),
        kw(STARTS_LC, "jsvar ", JsVarCommand::parse),
        kw(STARTS_LC, "exec ", ExecCommand::parse),
        kw(STARTS_LC, "execjs ", ExecJsCommand::parse),
        kw(STARTS_LC, "execjsfile ", ExecJsFileCommand::parse),
        kw(STARTS_LC, "canvas ", CanvasCommand::parse),
        // M6: beforeAll / beforeEach / afterEach / afterAll blocks (HOOK_BLOCK) and only|skip|fixme subtest (SUBTEST_MARKER)
        when((c, lc) -> HOOK_BLOCK.matcher(c.trim()).matches(), SubTestCommand::parseHook),
        when((c, lc) -> SUBTEST_MARKER.matcher(c).find(), SubTestCommand::parseMarker),
        kw(STARTS_LC, "subtest ", SubTestCommand::parse),
        kw(STARTS_LC, "func ", SubTestCommand::parseFunc),
        kw(STARTS_LC, "@call ", ExecSubTestCommand::parse),
        kw(STARTS_LC, "@lock ", LockCommand::parse),   // Δ236: named test locks
        // `@<name>` (ExecSubTestCommand) stays disabled
        kw(STARTS_LC, "require ", RequireCommand::parse),
        kw(STARTS_LC, "import ", ImportCommand::parse),
        kw(STARTS_LC, "include ", IncludeCommand::parse),
        kw(STARTS_LC, "config ", ConfigPropsCommand::parse),
        kw(STARTS_LC, "dynprops ", DynPropsCommand::parse),
        kw(STARTS_LC, "screenshot compare ", ScreenshotCompareCommand::parse),   // M9 visual regression
        when((c, lc) -> lc.matches("screenshot\\s+compare(\\s.*)?"), ScreenshotCompareCommand::parse),
        kw(STARTS_LC, "screenshot", ScreenshotCommand::parse),
        kw(STARTS_LC, "ele-screenshot ", EleScreenshotCommand::parse),
        kw(STARTS_LC, "imgsave ", SaveImageCommand::parse),
        kw(STARTS_LC, "readimgtext ", ReadImageTextCommand::parse),
        kw(STARTS_LC, "ocr ", ReadImageTextCommand::parseOcr),
        kw(STARTS_LC, "readqrbar ", ReadQRCodeBarCodeCommand::parse),
        kw(STARTS_LC, "qrcode ", ReadQRCodeBarCodeCommand::parseQrcode),
        kw(STARTS_LC, "barcode ", ReadQRCodeBarCodeCommand::parseBarcode),
        kw(STARTS_LC, "alert ", AlertCommand::parse),
        kw(STARTS_LC, "alert", AlertCommand::parseBare),
        kw(STARTS_LC, "confirm ", ConfirmCommand::parse),
        kw(STARTS_LC, "confirm", ConfirmCommand::parseBare),
        kw(STARTS_LC, "zoom ", MZoomCommand::parse),
        kw(STARTS_LC, "pinch ", MPinchCommand::parse),
        kw(STARTS_LC, "tap ", MTapCommand::parse),
        kw(EQUALS_LC, "rotate", MRotateCommand::parse),
        kw(EQUALS_LC, "hidekeypad", MHideKeyPadCommand::parse),
        kw(STARTS_LC, "touch ", MTouchActionCommand::parse),
        kw(STARTS_LC, "swipe ", MSwipeCommand::parse),
        kw(EQUALS_LC, "shake", MShakeCommand::parse)
    );

    /** Δ207: the element verbs. Δ145c: hoverclick is never force-wrapped: HoverAndClickCommand waits for both of its elements itself. */
    static Command parseAction(String cmd, Object[] cmdDetails, CommandState state) {
        if(state.modeEnableGlobalTimeouts && !cmd.toLowerCase().startsWith("hoverclick ")) {
            return new WaitTillElementVisibleOrInvisibleCommand(state.timeoutNum+"", cmd, cmdDetails, state, false, true);
        }
        return handleActions(cmd, null, cmdDetails, state);
    }

    /** Δ207: a line starting with '*' + '/' while no block comment is open. */
    static Command parseStrayCommentEnd(String cmd, Object[] cmdDetails, CommandState state) {
        throwParseErrorS(cmdDetails, new RuntimeException("'*/' without an open '/*' block comment"));
        return null;
    }

    static Command parse(Object[] cmdDetails, CommandState state, Command parent) {
        String cmd = utf8Trim(cmdDetails[0].toString().trim());
        Command comd = null;
        // Δ244d: `? xpath@"A" and xpath@"B"` (two xpath locators joined by and / or) is the one locator `xpath@"A and B"`
        if(!state.commentStart && !state.codeStart && !(parent instanceof ValueListCommand) && !cmd.startsWith("//") && !cmd.startsWith("/*")
                && !cmd.toLowerCase().startsWith("exec")) {
            cmd = XpathLocator.joinLocators(cmd);
        }
        CommandKeyword hit;
        cmd = state.sanitize(cmd);
        // Phase 7: drop a trailing end-of-line // comment before dispatch (values inside
        // quotes are already placeholder-masked by sanitize; :// URL schemes are preserved).
        // Δ145b: not on a '/*' line, so `/* a // b */` keeps its '*/' and stays a one-line comment
        if(!state.commentStart && !state.codeStart && !(parent instanceof ValueListCommand) && !cmd.startsWith("/*")) {
            cmd = stripTrailingLineComment(cmd);
        }
        if(!state.commentStart && cmd.trim().startsWith("^")) {
        	String skipKey = null;
        	for (String dkey : state.dynProps.keySet()) {
    			if(cmd.trim().startsWith("^"+dkey+" ") && state.dynProps.get(dkey).toLowerCase().matches("yes|true|1|enabled|on")) {
    				skipKey = dkey;
    				break;
    			}
    		}
        	if(skipKey!=null) {
        		cmd = cmd.replaceFirst("\\^"+skipKey+" ", "").trim();
        	} else {
        		return new NoopCommand(cmdDetails, state);
        	}
        }
        boolean noWait = false;
        if(!state.commentStart && !state.codeStart && !(parent instanceof ValueListCommand)) {
            String nw = stripNoWait(cmd);
            if(nw!=null) {
                cmd = nw;
                noWait = true;
            }
        }
        // Δ163p (bug 6): an unbalanced " is one seleasy error with its column, not javac errors on the generated Java.
        // Not in block comments, code blocks, value lists, // comments or exec/execjs (Java/JS text, checked by javac).
        if(!state.commentStart && !state.codeStart && !(parent instanceof ValueListCommand) && !cmd.startsWith("//")
                && !cmd.startsWith("/*") && !cmd.toLowerCase().startsWith("exec")) {
            SelLexer.LexError lx = SelLexer.check(cmdDetails[0].toString());
            if(lx != null) throw lexError(cmdDetails, lx);
        }
        if(parent instanceof ValueListCommand && !cmd.trim().equals("]")) {
    		comd = new ValueCommand(cmdDetails, state);
            if(cmd.charAt(0)==cmd.charAt(cmd.length()-1)) {
                if(cmd.charAt(0)=='"' || cmd.charAt(0)=='\'') {
                    cmd = cmd.substring(1, cmd.length()-1);
                }
            }
            ((ValueCommand)comd).value = state.unsanitize(cmd);
    	} else if(state.commentStart && !cmd.contains("*/")) {
            comd = new ValueCommand(cmdDetails, state);
            ((ValueCommand)comd).value = cmd;
        } else if(state.commentStart) {
            // Δ145b: '*/' ends a block comment only while one is open (sanitize() has masked quoted text, so a
            // quoted '*/' never counts); text after the first '*/' on the closing line is ignored, as before
            state.commentStart = false;
            comd = new EndMultiCommentCommand(cmd.substring(0, cmd.indexOf("*/")), cmdDetails, state);
        } else if(state.codeStart && (!cmd.equals(">>>") && !cmd.equals("end code"))) {
            comd = new ValueCommand(cmdDetails, state);
            ((ValueCommand)comd).value = cmd;
        } else if ((hit = CommandKeyword.find(KEYWORDS, cmd)) != null) {
            // Δ207: a statement keyword (KEYWORDS): the matching row's parse factory builds the command
            try {
                comd = hit.factory.parse(cmd, cmdDetails, state);
            } catch (IndexOutOfBoundsException e) {
                // Wave-4 merge (found by Δ203): a statement cut short (`??`, `:?`, `http`, `else if '`) failed inside its
                // factory with a JDK index error; say what is wrong instead
                throw new GatfSelCodeParseError("Error parsing command at line "+cmdDetails[1]+" in file "+cmdDetails[2]+" ("+cmd.trim()+")",
                        cmdDetails, "Incomplete statement: '"+state.unsanitize(cmd).trim()+"' is missing its argument or condition");
            }
        } else if (cmd.trim().isEmpty()) {
            comd = new NoopCommand(cmdDetails, state);
        } else {
            try {
                comd = new PluginCommand(cmd, cmdDetails, state);
            } catch (GatfSelCodeParseError e) {
            	if(e.getCause()!=null && String.valueOf(e.getCause().getMessage()).startsWith("curl: ")) {
            		throw e;   // Q2: a raw cURL line that failed to convert — keep the specific reason
            	}
            	try {
            		 comd = new NlpExecSubTestCommand(cmd, cmdDetails, state);
				} catch (Exception e2) {
	            	if(parent instanceof PluginCommand) {
		                comd = new ValueCommand(cmdDetails, state);
		                ((ValueCommand)comd).value = unSantizedUnQuoted(cmd, state);
	            	} else if(parent instanceof VarCommand && ((VarCommand)parent).pcomd!=null) {
		                comd = new ValueCommand(cmdDetails, state);
		                ((ValueCommand)comd).value = unSantizedUnQuoted(cmd, state);
	            	} else {
	            		if(e2 instanceof GatfSelCodeParseError && !((GatfSelCodeParseError)e2).getMessage().startsWith("No func/subtest with that name found - ")) {
	            			throw e2;
	            		}
	            		throwError(cmdDetails, new RuntimeException("Invalid command found ["+state.unsanitize(cmd)+"]"));
	            	}
				}
            }
        } /* else if (cmd.startsWith("^")) {
	        Matcher m = CONCNUM.matcher(cmd);
	        concExec = Runtime.getRuntime().availableProcessors();
	        if(m.find()) {
	            try
	            {
	                concExec = Integer.parseInt(m.group(1));
	            }
	            catch (Exception e)
	            {
	            }
	        }
	    }*/
        if(noWait && comd!=null) {
            comd.noWait = true;
        }
        return comd;
    }

    protected static String typeExStr = "^(type|sendkeys|chord|randomize)(bl|ch|bk|cl|fo)?";
    protected static String typeSwStr = "^(type|sendkeys|chord|randomize)(bl|ch|bk|cl|fo)?\\s+(.*)";
    protected static Pattern typeEx = Pattern.compile(typeExStr);
    protected static Pattern typeSw = Pattern.compile(typeSwStr);
    
    protected static String clickExStr = "^click(fo|nf)?";
    protected static String clickSwStr = "^click(fo|nf)?\\s+(.*)";
    protected static Pattern clickEx = Pattern.compile(clickExStr);
    protected static Pattern clickSw = Pattern.compile(clickSwStr);
    
    /**
     * Δ221: the element-verb sub-dispatch, verb → parse factory (a static method on the command's class, given the element
     * a wait statement already found, or null). handleActions tries the rows in order and the first match wins, so
     * "hoverclick " stays a row of its own after "hover "/"hover" (neither matches it). The bare type verbs
     * (typeExStr) have no row: as before, they build nothing here. tools/gen-commands/gen_commands.py reads the
     * act(...) rows for docs/seleasy/commands.json; see ActionKeyword.
     */
    static final List<ActionKeyword> ACTIONS = List.of(
        actWhen((c, lc) -> lc.matches(typeSwStr), TypeCommand::parseVerb),
        act(STARTS_LC, "upload ", UploadCommand::parseVerb),
        act(STARTS_LC, "select ", SelectCommand::parseVerb),
        actWhen((c, lc) -> lc.matches(clickSwStr), ClickCommand::parseVerb),
        actWhen((c, lc) -> lc.matches(clickExStr), ClickCommand::parseBareVerb),
        act(STARTS_LC, "doubleclick ", DoubleClickCommand::parseVerb),
        act(EQUALS_LC, "doubleclick", DoubleClickCommand::parseVerb),
        act(STARTS_LC, "dblclick ", DoubleClickCommand::parseVerb),
        act(EQUALS_LC, "dblclick", DoubleClickCommand::parseVerb),
        act(STARTS_LC, "hover ", HoverCommand::parseVerb),
        act(EQUALS_LC, "hover", HoverCommand::parseVerb),
        act(STARTS_LC, "hoverclick ", HoverAndClickCommand::parseVerb),
        act(STARTS_LC, "clear ", ClearCommand::parseVerb),
        act(EQUALS_LC, "clear", ClearCommand::parseVerb),
        act(STARTS_LC, "submit ", SubmitCommand::parseVerb),
        act(EQUALS_LC, "submit", SubmitCommand::parseVerb),
        act(STARTS_LC, "actions ", ActionsCommand::parseVerb),
        act(STARTS_LC, "robot ", RobotCommand::parseVerb),
        act(EQUALS_LC, "scrollup", RobotCommand::parseVerb),
        act(EQUALS_LC, "scrolldown", RobotCommand::parseVerb),
        act(EQUALS_LC, "scrollpageup", RobotCommand::parseVerb),
        act(EQUALS_LC, "scrollpagedown", RobotCommand::parseVerb)
    );

    /** The element verb's command (Δ221: from the ACTIONS table), or null when the line is not an element verb. */
    static Command handleActions(String cmd, FindCommand fcmd, Object[] cmdDetails, CommandState state) {
        ActionKeyword hit = ActionKeyword.find(ACTIONS, cmd);
        return hit == null ? null : hit.factory.parse(cmd, fcmd, cmdDetails, state);
    }
    
    static ImmutablePair<Command, Object[]> nextCommand(Command parent, ListIterator<Object[]> iter, CommandState state) throws GatfSelCodeParseError {
    	Command tmp = null;
        Object[] o = iter.next();
        
    	for (String dkey : state.dynProps.keySet()) {
			o[0] = o[0].toString().replace("!"+dkey+"!", state.dynProps.get(dkey));
		}

        try
        {
            tmp = parse(o, state, parent);
            /*if(o[0].toString().trim().startsWith("func \"pre1\"")) {
            	System.out.println();
            }*/
        }
        catch (GatfSelCodeParseError e)
        {
            throw e;
        }
        catch (Throwable e)
        {
            throwParseErrorS(o, e);
        }
        return new ImmutablePair<Command, Object[]>(tmp, o);
    }

    static void get(Command parent, ListIterator<Object[]> iter, CommandState state, List<GatfSelCodeParseError> allSynErrs) throws Exception {
        while(iter.hasNext()) {
        	ImmutablePair<Command, Object[]> ip = null;
        	try {
				ip = nextCommand(parent, iter, state);
			} catch (GatfSelCodeParseError e) {
				allSynErrs.add(e);
				continue;
			}
        	
            Command tmp = ip.left;
            Object[] o = ip.right;
            
            try {
                if(parent instanceof SubTestCommand && tmp instanceof SubTestCommand) {
                	throwParseErrorS(o, new RuntimeException("Nested subtests/functions not allowed"));
                }
                if(tmp instanceof SubTestCommand) {
                	if(!parent.isTop) {
                    	throwParseErrorS(o, new RuntimeException("subtests/functions are allowed only at the top level"));
                    }
                }
                if(parent instanceof FrameCommand && tmp instanceof FrameCommand) {
                	//throwParseErrorS(o, new RuntimeException("Nested frame scopes not allowed"));
                }
                if(parent instanceof TabCommand && tmp instanceof TabCommand) {
                	//throwParseErrorS(o, new RuntimeException("Nested tab scopes not allowed"));
                }
                if(parent instanceof WindowCommand && tmp instanceof WindowCommand) {
                	//throwParseErrorS(o, new RuntimeException("Nested window scopes not allowed"));
                }
                if(parent instanceof ValueListCommand) {
                	if(!(tmp instanceof ValueCommand) && !(tmp instanceof EndValueListCommand)) {
                		throwParseErrorS(o, new RuntimeException("ValueList command can only contain values"));
                	}
                }

                if(tmp instanceof IfCommand || tmp instanceof ElseCommand || tmp instanceof ElseIfCommand 
                        || tmp instanceof ProviderLoopCommand || tmp instanceof SubTestCommand || tmp instanceof ScopedLoopCommand
                        || tmp instanceof ReadFileCommand || tmp instanceof TransientProviderCommand || tmp instanceof PluginCommand
                        || tmp instanceof VarCommand || tmp instanceof FrameCommand|| tmp instanceof TabCommand|| tmp instanceof WindowCommand) {
                	if(!iter.hasNext()) {   // last statement of the file: no block can follow it
                		if(tmp instanceof VarCommand || tmp instanceof FrameCommand || tmp instanceof PluginCommand || tmp instanceof TabCommand
                				|| tmp instanceof WindowCommand || tmp instanceof TransientProviderCommand) {
                			parent.children.add(tmp);
                			if(tmp instanceof PluginCommand) {
                				((PluginCommand)tmp).reconcile();
                			} else if(tmp instanceof VarCommand) {
                				((VarCommand)tmp).reconcile();
                			}
                			continue;
                		}
                		throwParseErrorS(o, new RuntimeException(tmp.getClass().getSimpleName() + " should have a proceeding block"));
                	}
                	ImmutablePair<Command, Object[]> ipn = nextCommand(tmp, iter, state);
                    Command tmpn = ipn.left;
                    Object[] on = ipn.right;
                	if(!(tmpn instanceof StartCommand) && !(tmp instanceof VarCommand) && !(tmp instanceof FrameCommand) && !(tmp instanceof PluginCommand) 
                			&& !(tmp instanceof TabCommand) && !(tmp instanceof WindowCommand) && !(tmp instanceof TransientProviderCommand)) {
                		boolean err = true;
                    	if(tmp instanceof IfCommand || tmp instanceof ElseCommand) {
                    		if(tmpn instanceof ValueListCommand) {
                    			get(tmpn, iter, state, allSynErrs);
                    			if(tmpn.children.size()==0 || !(tmpn.children.get(tmpn.children.size()-1) instanceof EndValueListCommand)) {
                                	throwParseErrorS(o, new RuntimeException("ValueList command should close with a EndCommand `]`"));
                                }
                    			ipn = nextCommand(tmp, iter, state);
                    			Command tmpn1 = ipn.left;
                                err = !(tmpn1 instanceof StartCommand);
                                if(tmpn1 instanceof StartCommand) {
                                	tmp.children.add(tmpn);
                                	tmpn = tmpn1;
                                }
                    		}
                    	}
                    	if(err) {
                    		throwError(on, new RuntimeException(tmp.getClass().getSimpleName() + " should have a proceeding block"));
                    	}
                    	
                    	parent.children.add(tmp);
                    	if(tmpn instanceof StartCommand) {
        	        		get(tmp, iter, state, allSynErrs);
        	        		tmp.children.remove(tmp.children.size()-1);
        	        		state.ends--;
                    	} else {
                    		state.unpeek(tmpn);   // Δ163o
                    		iter.previous();
        	        		get(parent, iter, state, allSynErrs);
                    	}
                    	
                    	if(tmp instanceof PluginCommand) {
                            ((PluginCommand)tmp).reconcile();
                        } else if(tmp instanceof VarCommand) {
                        	((VarCommand)tmp).reconcile();
                        }
            		} else if(!(tmpn instanceof StartCommand) && (tmp instanceof TransientProviderCommand || tmp instanceof PluginCommand
                        || tmp instanceof VarCommand || tmp instanceof FrameCommand|| tmp instanceof TabCommand|| tmp instanceof WindowCommand)) {
            			state.unpeek(tmpn);   // Δ163o
            			iter.previous();
                    	parent.children.add(tmp);
                    	
                    	if(tmp instanceof PluginCommand) {
                            ((PluginCommand)tmp).reconcile();
                        } else if(tmp instanceof VarCommand) {
                        	((VarCommand)tmp).reconcile();
                        }
            		} else {
                    	parent.children.add(tmp);
                    	if(tmpn instanceof StartCommand) {
        	        		get(tmp, iter, state, allSynErrs);
        	        		tmp.children.remove(tmp.children.size()-1);
        	        		state.ends--;
                    	} else {
                    		state.unpeek(tmpn);   // Δ163o
                    		iter.previous();
        	        		get(parent, iter, state, allSynErrs);
                    	}
            		}
                } else if(tmp instanceof ValueListCommand) {
                	parent.children.add(tmp);
                    get(tmp, iter, state, allSynErrs);
                    if(tmp.children.size()==0 || !(tmp.children.get(tmp.children.size()-1) instanceof EndValueListCommand)) {
                    	throwParseErrorS(o, new RuntimeException("ValueListCommand command should close with a EndCommand `]`"));
                    }
                } else if(tmp instanceof StartCommand) {
                	state.starts++;
                	int stindx = parent.children.size();
                    parent.children.add(tmp);
                    get(parent, iter, state, allSynErrs);
                    boolean flag = false;
                    for (int i = stindx+1; i < parent.children.size(); i++) {
                    	if(parent.children.get(i) instanceof EndCommand) {
                        	flag = true;
                        }
    				}
                    if(!flag) {
                    	throwParseErrorS(o, new RuntimeException("StartCommand command should close with a EndCommand `}`"));
                    }
                } else if(tmp instanceof MultiCommentCommand) {
                    parent.children.add(tmp);
                    get(tmp, iter, state, allSynErrs);
                    if(tmp.children.size()==0 || !(tmp.children.get(tmp.children.size()-1) instanceof EndMultiCommentCommand)) {
                    	throwParseErrorS(o, new RuntimeException("MultiCommentCommand command should close with a EndMultiCommentCommand `*/`"));
                    }
                }  else if(tmp instanceof CodeCommand) {
                    parent.children.add(tmp);
                    get(tmp, iter, state, allSynErrs);
                    if(tmp.children.size()==0 || !(tmp.children.get(tmp.children.size()-1) instanceof EndCodeCommand)) {
                    	throwParseErrorS(o, new RuntimeException("CodeCommand command should close with a EndCodeCommand `>>>|end code`"));
                    }
                } /*else if((tmp instanceof CommentCommand && state.commentStart) || tmp instanceof CodeCommand) {
                    if(tmp instanceof CommentCommand) {
                        ((CommentCommand)tmp).b.append(((ValueCommand)tmp.children.get(0)).value+"\n");
                    }
                    get(tmp, iter, state);
                    parent.children.add(tmp);
                }*/ else if(tmp instanceof EndMultiCommentCommand) {
                	if(parent instanceof MultiCommentCommand) {
                		 ((MultiCommentCommand)parent).b.append(state.unsanitize(((EndMultiCommentCommand)tmp).value)+"\n");
                	}
                	parent.children.add(tmp);
                    if(!parent.isTop) {
                    	return;
                    }
                } else if(tmp instanceof EndCommand) {
                    parent.children.add(tmp);
                    state.ends++;
                    if(!parent.isTop) {
                    	return;
                    }
                } else if(tmp instanceof EndCodeCommand) {
                    parent.children.add(tmp);
                    if(!parent.isTop) {
                    	return;
                    }
                } else if(tmp instanceof EndValueListCommand) {
                    parent.children.add(tmp);
                    if(!parent.isTop) {
                    	return;
                    }
                } else if(tmp instanceof ImportCommand) {
                	String parentPath = state.basePath;
                    if(StringUtils.isNotBlank(o[3].toString())) {
                        parentPath = o[3].toString();
                    }
                    File f = new File(parentPath + File.separator + ((ImportCommand)tmp).name);
                    if(!f.exists()) {
                        f = new File(state.basePath + File.separator + ((ImportCommand)tmp).name);
                        if(!f.exists() && StringUtils.isNotBlank(state.testcaseDir)) {
                        	if(state.testcaseDir.trim().equals(".")) {
                        		f = new File(state.origBasePath + File.separator + ((ImportCommand)tmp).name);
                        	} else {
                        		f = new File(state.origBasePath + File.separator + state.testcaseDir.trim() + File.separator + ((ImportCommand)tmp).name);
                        	}
                        }
                    }
                    if(!f.exists()) {
                        f = new File(new File(parentPath).getParent() + File.separator + ((ImportCommand)tmp).name);
                        parentPath = new File(parentPath).getParent();
                        if(!f.exists() && new File(parentPath).exists()) {
                            f = new File(new File(parentPath).getParent() + File.separator + ((ImportCommand)tmp).name);
                        }
                    }
                    if(!f.exists()) {
                    	f = new File(state.origBasePath + File.separator + ((ImportCommand)tmp).name);
                    }
                    if(!f.exists()) {
                        throwParseErrorS(o, new RuntimeException("Include script not found in any of the search paths"));
                    }
                    if(state.visitedFiles.contains(f.getAbsolutePath())) {
                        throwParseErrorS(o, new RuntimeException("Possible include script recursion observed"));
                    }
                    String currBasePath = state.basePath;
                    state.basePath = f.getParent();
                    state.isImportedFile = true;
                    Command imported = Command.read(f.getAbsolutePath(), state);
                    for (Command cmd : imported.children) {
    					if(cmd instanceof SubTestCommand && ((SubTestCommand)cmd).hook==null) {
    						parent.children.add(cmd);
    						//SubTestCommand st = (SubTestCommand)cmd;
    						//st.state = state;
    						//st.fName = "__st__" + state.NUMBER_ST++;
    						//if(!st.hasName) {
    					    //    st.name = "Subtest " + (state.NUMBER_ST - 1);
    						//}
    						//state.addSubtest((SubTestCommand)cmd);
    					}
    				}
                    state.basePath = currBasePath;
                    state.isImportedFile = false;
                } else if(tmp instanceof IncludeCommand) {
                    String parentPath = state.basePath;
                    if(StringUtils.isNotBlank(o[3].toString())) {
                        parentPath = o[3].toString();
                    }
                    File f = new File(parentPath + File.separator + ((IncludeCommand)tmp).name);
                    if(!f.exists()) {
                        f = new File(state.basePath + File.separator + ((IncludeCommand)tmp).name);
                        if(!f.exists() && StringUtils.isNotBlank(state.testcaseDir)) {
                        	if(state.testcaseDir.trim().equals(".")) {
                        		f = new File(state.origBasePath + File.separator + ((IncludeCommand)tmp).name);
                        	} else {
                        		f = new File(state.origBasePath + File.separator + state.testcaseDir.trim() + File.separator + ((IncludeCommand)tmp).name);
                        	}
                        }
                    }
                    if(!f.exists()) {
                    	f = new File(state.origBasePath + File.separator + ((IncludeCommand)tmp).name);
                    }
                    if(!f.exists()) {
                        throwParseErrorS(o, new RuntimeException("Include script not found in any of the search paths"));
                    }
                    if(state.visitedFiles.contains(f.getAbsolutePath())) {
                        throwParseErrorS(o, new RuntimeException("Possible include script recursion observed"));
                    }
                    state.visitedFiles.add(f.getAbsolutePath());
                    List<String> commands = FileUtils.readLines(f, "UTF-8");
                    int cnt = 1;
                    String fnm = ((IncludeCommand)tmp).name;
                    if(fnm.lastIndexOf("\\")!=-1) {
                        fnm = fnm.substring(0, fnm.lastIndexOf("\\")+1);
                    } else if(fnm.lastIndexOf("/")!=-1) {
                        fnm = fnm.substring(0, fnm.lastIndexOf("/")+1);
                    }
                    
                    String relfn = f.getName();
                    if(StringUtils.isNotBlank(state.origBasePath)) {
                    	String path = state.origBasePath.trim();
                    	if(StringUtils.isNotBlank(state.testcaseDir) && !state.testcaseDir.trim().equals(".")) {
                    		path += File.separator + state.testcaseDir.trim();
                    	}
                    	relfn = f.getAbsolutePath().replace(path, "");
                    	if(relfn.startsWith(File.separator)) {
                    		relfn = relfn.substring(1);
                    	}
                    }
                    
                    for (String c : commands) {
                        iter.add(new Object[]{c, cnt++, f, f.getParentFile().getAbsolutePath(), state, relfn});
                    }
                    for (@SuppressWarnings("unused") String c : commands) {
                        iter.previous();
                    }
                } else if(tmp instanceof ConfigPropsCommand) {
                    String parentPath = state.basePath;
                    if(StringUtils.isNotBlank(o[3].toString())) {
                        parentPath = o[3].toString();
                    }
                    File f = new File(parentPath + File.separator + ((ConfigPropsCommand)tmp).name);
                    if(!f.exists()) {
                        f = new File(state.basePath + File.separator + ((ConfigPropsCommand)tmp).name);
                        if(!f.exists() && StringUtils.isNotBlank(state.testcaseDir)) {
                        	if(state.testcaseDir.trim().equals(".")) {
                        		f = new File(state.origBasePath + File.separator + ((ConfigPropsCommand)tmp).name);
                        	} else {
                        		f = new File(state.origBasePath + File.separator + state.testcaseDir.trim() + File.separator + ((ConfigPropsCommand)tmp).name);
                        	}
                        }
                    }
                    if(!f.exists()) {
                    	f = new File(state.origBasePath + File.separator + ((ConfigPropsCommand)tmp).name);
                    }
                    if(!f.exists()) {
                        throwParseErrorS(o, new RuntimeException("Config properties file not found in any of the search paths"));
                    }
                    Properties tprops = new Properties();
                    try {
    					tprops.load(new FileInputStream(f));
    				} catch (Exception e) {
    					throwError(o, new RuntimeException("Config properties file not a valid properties file"));
    				}
                    state.configProps = tprops;
                    if(!parent.isTop) {
                    	throwParseErrorS(o, new RuntimeException("mode command allowed only at the top level"));
                    }
                    parent.children.add(tmp);
                } else if(tmp instanceof DynPropsCommand) {
                    String parentPath = state.basePath;
                    if(StringUtils.isNotBlank(o[3].toString())) {
                        parentPath = o[3].toString();
                    }
                    File f = new File(parentPath + File.separator + ((DynPropsCommand)tmp).name);
                    if(!f.exists()) {
                        f = new File(state.basePath + File.separator + ((DynPropsCommand)tmp).name);
                        if(!f.exists() && StringUtils.isNotBlank(state.testcaseDir)) {
                        	if(state.testcaseDir.trim().equals(".")) {
                        		f = new File(state.origBasePath + File.separator + ((DynPropsCommand)tmp).name);
                        	} else {
                        		f = new File(state.origBasePath + File.separator + state.testcaseDir.trim() + File.separator + ((DynPropsCommand)tmp).name);
                        	}
                        }
                    }
                    if(!f.exists()) {
                        f = new File(new File(parentPath).getParent() + File.separator + ((DynPropsCommand)tmp).name);
                        parentPath = new File(parentPath).getParent();
                        if(!f.exists() && new File(parentPath).exists()) {
                            f = new File(new File(parentPath).getParent() + File.separator + ((DynPropsCommand)tmp).name);
                        }
                    }
                    if(!f.exists()) {
                    	f = new File(state.origBasePath + File.separator + ((DynPropsCommand)tmp).name);
                    }
                    if(!f.exists()) {
                        throwParseErrorS(o, new RuntimeException("Dynamic properties file not found in any of the search paths"));
                    }
                    Properties tprops = new Properties();
                    try {
    					tprops.load(new FileInputStream(f));
    					if(tprops.size()>0) {
    						@SuppressWarnings("unchecked")
    		                Enumeration<String> enums = (Enumeration<String>) tprops.propertyNames();
    		                while (enums.hasMoreElements()) {
    		                	String key = enums.nextElement();
    		                    String value = tprops.getProperty(key);
    		                	state.dynProps.put(key, value);
    		                }
    					}
    				} catch (Exception e) {
    					throwError(o, new RuntimeException("Dynamic properties file not a valid properties file"));
    				}
                } else {
                    if(parent instanceof CodeCommand) {
                        ((CodeCommand)parent).b.append(((ValueCommand)tmp).value+"\n");
                    } else if(parent instanceof MultiCommentCommand) {
                        ((MultiCommentCommand)parent).b.append(state.unsanitize(((ValueCommand)tmp).value)+"\n");
                    } else if(tmp instanceof BrowserCommand) {
                        state.started = true;
                        if(state.modeExecType==0) {
                            state.modeExecType = 1;
                        }
                        if(!parent.isTop) {
                        	throwParseErrorS(o, new RuntimeException("open command allowed only at the top level"));
                        }
                        parent.children.add(tmp);
                    } else if(tmp instanceof ModeCommand) {
                        if(!((ModeCommand)tmp).name.toLowerCase().matches("normal|integration")) {
                            throwParseErrorS(o, new RuntimeException("mode can have only 2 options normal or integration"));
                        }
                        state.modeExecType = ((ModeCommand)tmp).name.toLowerCase().matches("integration")?2:0;
                        state.modeExecType = ((ModeCommand)tmp).name.toLowerCase().matches("normal")?1:state.modeExecType;
                        
                        state.modeEnableGlobalTimeouts = ((ModeCommand)tmp).enableGlobalTimeouts;
                        if(!parent.isTop) {
                        	throwParseErrorS(o, new RuntimeException("mode command allowed only at the top level"));
                        }
                        parent.children.add(tmp);
                    } else if(tmp instanceof SleepCommand) {
                        parent.children.add(tmp);
                    } else if(tmp instanceof CommentCommand) {
                        parent.children.add(tmp);
                    } else {
                        parent.children.add(tmp);
                    }
                }
			} catch (GatfSelCodeParseError e) {
                if(e.multiple.size()>0) {
                    allSynErrs.addAll(e.multiple);
                } else {
				    allSynErrs.add(e);
                }
			}
        }
    }

    public static Command findCommandByLineNum(Command parent, String testFile, int lineNum) {
        if(parent.fileLineDetails!=null && ((File)parent.fileLineDetails[2]).getAbsolutePath().equals(testFile) && parent.fileLineDetails[1].equals(lineNum)) return parent;
        for (Command c : parent.children) {
            if(((File)c.fileLineDetails[2]).getAbsolutePath().equals(testFile) && c.fileLineDetails[1].equals(lineNum)) {
                return c;
            }
            if(c.children!=null) {
                Command ct = findCommandByLineNum(c, testFile, lineNum);
                if(ct!=null) {
                    return ct;
                }
            }
        }
        return null;
    }

    static void mergeIfElses(Command cmd) {
        if(cmd==null || cmd.children==null || cmd.children.isEmpty())return;
        IfCommand ifc = null;
        List<Command> ncl = new ArrayList<Command>();
        for (Command c : cmd.children) {
            if(c instanceof IfCommand) {
                ifc = (IfCommand)c;
                ncl.add(c);
            } else if(c instanceof ElseIfCommand) {
                if(ifc!=null) {
                    ifc.elseifs.add((ElseIfCommand)c);
                } else {
                	throwParseErrorS(c.fileLineDetails, new RuntimeException("else if found without a preceeding if"));
                }
            } else if(c instanceof ElseCommand) {
                if(ifc!=null) {
                    ifc.elsecmd = (ElseCommand)c;
                } else {
                	throwParseErrorS(c.fileLineDetails, new RuntimeException("else found without a preceeding if"));
                }
            } else {
                ifc = null;
                ncl.add(c);
            }
            mergeIfElses(c);
        }
        cmd.children = ncl;
    }

    static Command getAll(List<String> scmds, File fn, CommandState state) throws Exception {
        state.commentStart = false;
        Command tcmd = new Command(null, state);
        tcmd.name = fn.getAbsolutePath();

        String relfn = fn.getName();
        if(StringUtils.isNotBlank(state.origBasePath)) {
        	String path = state.origBasePath.trim();
        	if(StringUtils.isNotBlank(state.testcaseDir) && !state.testcaseDir.trim().equals(".")) {
        		path += File.separator + state.testcaseDir.trim();
        	}
        	relfn = fn.getAbsolutePath().replace(path, "");
        	if(relfn.startsWith(File.separator)) {
        		relfn = relfn.substring(1);
        	}
        }
        
        List<Object[]> lio = new ArrayList<Object[]>();
        int cnt = 1;
        for (String s : scmds)
        {
            lio.add(new Object[]{s, cnt++, fn, fn.getParentFile()!=null?fn.getParentFile().getAbsolutePath():"", state, relfn});
        }

        tcmd.isTop = true;
        List<GatfSelCodeParseError> allSynErrs = new ArrayList<>();
        get(tcmd, lio.listIterator(), state, allSynErrs);
        try {
        	mergeIfElses(tcmd);
		} catch (GatfSelCodeParseError e) {
			allSynErrs.add(e);
		}
        if(state.starts!=state.ends) {
        	throwParseErrorS(lio.get(0), new RuntimeException("Blocks not balanced..."));
        } else if(allSynErrs.size()>0) {
        	//allSynErrs.get(0).getCause().printStackTrace();
        	throw new GatfSelCodeParseError(allSynErrs);
        }
        // Δ163p: forward @calls register their subtest now, so an unreached one is reported as not run
        ExecSubTestCommand.resolveForward(tcmd);

        if(allSynErrs.size()>0) {
            Collections.sort(tcmd.children, new Comparator<Command>() {
                public int compare(Command o1, Command o2) {
                    return Integer.valueOf(o1.weight()).compareTo(o2.weight());
                }
            });
        }

        return tcmd;
    }

    static Command read(String filename, CommandState state) throws Exception {
        List<String> commands = FileUtils.readLines(new File(filename), "UTF-8");
        state.basePath = new File(filename).getParent();
        state.visitedFiles.add(new File(filename).getAbsolutePath());
        Command cmd = Command.getAll(commands, new File(filename), state);
        return cmd;
    }

    static Command read(String filename) throws Exception {
        List<String> commands = FileUtils.readLines(new File(filename), "UTF-8");
        CommandState state = new CommandState();
        state.basePath = new File(filename).getParent();
        state.visitedFiles.add(new File(filename).getAbsolutePath());
        Command cmd = Command.getAll(commands, new File(filename), state);
        return cmd;
    }

    static Command read(File file, List<String> commands, AcceptanceTestContext context) throws Exception {
        if(commands==null) {
            commands = new ArrayList<String>();
        } else {
            commands.clear();
        }
        SeleniumTest.CONC_WD = context.getGatfExecutorConfig().isSelConcWebdriver();
        commands.addAll(FileUtils.readLines(file, "UTF-8"));
        CommandState state = new CommandState();
        state.origBasePath = context.getGatfExecutorConfig().getTestCasesBasePath();
        state.basePath = state.origBasePath;
		if(context.getGatfExecutorConfig().getGatfTestDataConfig()!=null && context.getGatfExecutorConfig().getGatfTestDataConfig().getGlobalVariables()!=null) {
			state.dynProps.putAll(context.getGatfExecutorConfig().getGatfTestDataConfig().getGlobalVariables());
		}
        if(context.getGatfExecutorConfig().getTestCaseDir()!=null) {
            state.testcaseDir = context.getGatfExecutorConfig().getTestCaseDir();
        }
        state.autoWait = context.getGatfExecutorConfig().autoWaitEnabled();
        String lo = context.getGatfExecutorConfig().getLoginOnce();
        state.isLoginOnceScript = lo != null && !lo.trim().isEmpty() && com.gatf.executor.core.SetupScripts.sameFile(file.getPath(), lo.trim(),
                n -> n.equals(file.getPath()) ? file : context.getResourceFile(n));
        loadPlugins(state, context);
        state.visitedFiles.add(file.getAbsolutePath());
        Command cmd = Command.getAll(commands, file, state);
        SubTestCommand only = state.firstOnly();
        if(only!=null && Boolean.TRUE.equals(context.getGatfExecutorConfig().getForbidOnly())) {
            throwError(only.fileLineDetails, new RuntimeException(FORBID_ONLY));
        }
        cmd.mp = context.getGatfExecutorConfig().getSelDriverConfigMap();
        return cmd;
    }

    static void loadPlugins(CommandState state, AcceptanceTestContext cntxt) throws Exception {
    	// M13: plugins/*.jar (SDK v2 via ServiceLoader, and plugins.txt classes shipped in jars) - re-scanned on every load
    	com.gatf.selenium.plugins.sdk.PluginRegistry.loadAndInit(cntxt.getResourceFile("plugins"), Command.class.getClassLoader(), cntxt);
    	for (String w : com.gatf.selenium.plugins.sdk.PluginRegistry.warnings()) {
    		org.apache.logging.log4j.LogManager.getLogger(Command.class).warn("plugins/: {}", w);
    	}
    	// Δ181 (Δ139 carry): one fresh table per load (built-ins, plugins.txt, plugins/); built-ins always win, and every
    	// shadowed or invalid entry is a warning that names it. Removed entries no longer linger in the static map.
    	List<String> txt = cntxt.getResourceFile("plugins.txt").exists() ? FileUtils.readLines(cntxt.getResourceFile("plugins.txt"), "UTF-8") : null;
    	Map<String, String> v2src = new java.util.LinkedHashMap<String, String>();
    	for (Map.Entry<String, com.gatf.selenium.plugins.sdk.GatfStepPlugin> e : com.gatf.selenium.plugins.sdk.PluginRegistry.all().entrySet()) {
    		v2src.put(e.getKey(), e.getValue().getClass().getName() + " in " + com.gatf.selenium.plugins.sdk.PluginRegistry.sourceOf(e.getKey()));
    	}
    	com.gatf.selenium.plugins.PluginTable pt = com.gatf.selenium.plugins.PluginTable.resolve(PluginCatalog.BUILTIN, txt, v2src, Command::pluginSignatureError);
    	for (String w : pt.warnings) {
    		org.apache.logging.log4j.LogManager.getLogger(Command.class).warn("{}", w);
    	}
    	for (String n : pt.notes) {
    		org.apache.logging.log4j.LogManager.getLogger(Command.class).debug("{}", n);
    	}
    	plugins.keySet().retainAll(pt.table.keySet());
    	plugins.putAll(pt.table);
        for (String name : plugins.keySet()) {
        	String signature = plugins.get(name);
        	if (signature.startsWith(V2_PLUGIN)) continue;
	        try {
	            String[] parts = signature.split("@");
	            String clsname = parts[0].trim();

	            Class<?> cls = Class.forName(clsname, true, com.gatf.selenium.plugins.sdk.PluginRegistry.classLoader());
	            Method meth = cls.getMethod("init", new Class[]{AcceptanceTestContext.class});
	            
	            meth.invoke(null, new Object[] {cntxt});
	        } catch (NoSuchMethodException e) {
	        } catch (Exception e) {
	        	org.apache.logging.log4j.LogManager.getLogger(Command.class).warn("Plugin '{}' init(AcceptanceTestContext) failed", name, e);
	        }
		}
    }

    /**
     * Q1: validates a plugin entry. Returns null when {@code clsname} has a {@code public static} method named
     * {@code method} taking {@code (Object[])} or {@code (String, Object[])} and returning a value; otherwise returns
     * the reason. The old check compared against {@code Void.class}, which never matches the primitive
     * {@code void.class}, so void methods were accepted. It also didn't check {@code static}, so an instance method
     * failed later with an NPE at {@code invoke(null, ...)}.
     */
    /** M13: the {@code plugins} signature of an SDK v2 plugin ({@code v2:<name>}); resolved via PluginRegistry at run time. */
    static final String V2_PLUGIN = "v2:";

    static String pluginSignatureError(String clsname, String method) {
        Class<?> cls;
        try {
            cls = Class.forName(clsname, true, com.gatf.selenium.plugins.sdk.PluginRegistry.classLoader());   // M13: plugins/*.jar too
        } catch (Throwable e) {
            return "class not found: " + clsname;
        }
        Method meth = null;
        for (Class<?>[] sig : new Class<?>[][] { {Object[].class}, {String.class, Object[].class} }) {
            try {
                meth = cls.getMethod(method, sig);
                break;
            } catch (NoSuchMethodException e) {
                // try the next signature
            }
        }
        if(meth == null) {
            return "no public method " + method + "(Object[]) or " + method + "(String, Object[]) in " + clsname;
        }
        if(!java.lang.reflect.Modifier.isStatic(meth.getModifiers())) {
            return "method " + method + " must be static";
        }
        if(meth.getReturnType() == void.class || meth.getReturnType() == Void.class) {
            return "method " + method + " must return a value (Object), not void";
        }
        return null;
    }

    public static String[] toSampleSelCmd() {
    	return null;
    }

    String toCmd() {
        StringBuilder b = new StringBuilder();
        for (Command c : children) {
            b.append(c.toCmd());
            b.append("\n");
        }
        return b.toString();
    }

    String selcode(String varnm) {
        return "";
    }

    void commonImports(StringBuilder b) {
        b.append("package com.gatf.selenium;\n");
        for (Command c : children) {
            if(c instanceof RequireCommand) {
                String cc = c.javacode();
                b.append(cc);
                if(!cc.isEmpty()) {
                    b.append("\n");
                }
            }
        }
        b.append("import java.io.Serializable;\n");
        b.append("import com.gatf.selenium.SeleniumException;\n");
        b.append("import org.openqa.selenium.remote.DesiredCapabilities;\n");
        b.append("import org.openqa.selenium.logging.LoggingPreferences;\n");
        b.append("import org.openqa.selenium.remote.CapabilityType;\n");
        b.append("import org.openqa.selenium.logging.Logs;\n");
        b.append("import java.util.List;\n");
        b.append("import org.openqa.selenium.SearchContext;\n");
        b.append("import org.openqa.selenium.WebDriver;\n");
        b.append("import org.openqa.selenium.WebElement;\n");
        b.append("import org.openqa.selenium.JavascriptExecutor;\n");
        b.append("import org.openqa.selenium.TakesScreenshot;\n");
        b.append("import org.openqa.selenium.OutputType;\n");
        b.append("import com.gatf.executor.core.AcceptanceTestContext;\n");
        b.append("import com.gatf.selenium.SeleniumTest;\n");
        b.append("import com.gatf.selenium.SeleniumTest.Util;\n");
        b.append("import com.gatf.selenium.SeleniumTestSession;\n");
        b.append("import org.openqa.selenium.Dimension;\n");
        b.append("import org.openqa.selenium.Point;\n");
        b.append("import org.openqa.selenium.By;\n");
        b.append("import org.openqa.selenium.support.ui.WebDriverWait;\n");
        b.append("import org.openqa.selenium.support.ui.Select;\n");
        b.append("import org.openqa.selenium.interactions.Actions;\n");
        b.append("import java.util.function.Function;\n");
        b.append("import javax.imageio.ImageIO;\n");
        b.append("import java.awt.image.BufferedImage;\n");
        b.append("import org.apache.commons.io.FileUtils;\n");
        b.append("import java.io.File;\n");
        b.append("import groovy.lang.Binding;\n");
        b.append("import groovy.lang.GroovyShell;\n");
        b.append("import org.jruby.embed.LocalVariableBehavior;\n");
        b.append("import org.jruby.embed.ScriptingContainer;\n");
        b.append("import org.python.util.PythonInterpreter;\n");
        b.append("import org.python.core.*;\n");
        b.append("import java.util.Map;\n");
        b.append("import com.gatf.GatfAssert;\nimport com.gatf.GatfAssert.Assert;\n");   // M16: no junit at runtime; Assert = alias for inline #j code
        b.append("import org.openqa.selenium.Keys;\n");
        b.append("import ru.yandex.qatools.ashot.AShot;\n");
        b.append("import ru.yandex.qatools.ashot.shooting.ShootingStrategies;\n\n@SuppressWarnings({\"unused\", \"unchecked\", \"serial\"})\n");
    }
    
    String javacode() {
        StringBuilder b = new StringBuilder();
        commonImports(b);
        b.append("/*GATF_ST_CLASS_START_*/public class "+className+" extends SeleniumTest implements Serializable {\n");
        b.append("public "+className+"(AcceptanceTestContext ___cxt___, int index) {\n/*GATF_ST_CLASS_INIT_*/super(\""+esc(name)+"\", ___cxt___, index);\n}\n");
        b.append("public void close() {\n/*GATF_ST_CLASS_CLOSE_*/if(get___d___()!=null)get___d___().close();\n}\n");
        b.append("public SeleniumTest copy(AcceptanceTestContext ctx, int index) {\nreturn new "+className+"(ctx, index);}\n");
        List<ConfigPropsCommand> cmds = new ArrayList<>();
        if(mp==null || mp.size()==0) {
        	for (Command c : children) {
                if(c instanceof BrowserCommand) {
                	SeleniumDriverConfig dummy = new SeleniumDriverConfig();
                	dummy.setArguments("");
                	dummy.setVersion("");
                	dummy.setName(c.name);
                	mp.put(c.name, dummy);
                }
            }
        }
        for (SeleniumDriverConfig driverConfig : mp.values())
        {
            b.append("public void setupDriver"+driverConfig.getName().toLowerCase().replaceAll("[^0-9A-Za-z]+", "")+"(LoggingPreferences ___lp___) throws Exception {\n");
            DriverCommand cmd = new DriverCommand(driverConfig, new Object[]{}, state);
            String cc = cmd.javacode();
            b.append(cc);
            if(!cc.isEmpty()) {
                b.append("\n");
            }
            for (Command c : children) {
            	if(c instanceof ConfigPropsCommand) {
            		cmds.add((ConfigPropsCommand)c);
            		b.append(c.javacode());
            	}
            }
            b.append("}\n"); 
        }
        List<Object[]> bn = new ArrayList<Object[]>();
        Set<String> sessDups = new HashSet<String>();
        int lastSessionId = 0;
        for (Command c : children) {
            if(c instanceof BrowserCommand) {
                if(state.modeExecType==2 && ((BrowserCommand)c).sessionName!=null && sessDups.contains(((BrowserCommand)c).sessionName)) {
                    throwError(c.fileLineDetails, new RuntimeException("In integration mode duplicate session names are not allowed " + c.name + "/" + ((BrowserCommand)c).sessionName));
                }
                if(((BrowserCommand)c).sessionName!=null) {
                    sessDups.add(((BrowserCommand)c).sessionName);
                }
                ((BrowserCommand)c).sessionId = lastSessionId;
                if(mp.containsKey(c.name)) {
                    bn.add(new Object[]{c.name.toLowerCase(), ((BrowserCommand)c).sessionName, ((BrowserCommand)c).sessionId+"", c});
                } else {
                	b.append("public void setupDriver"+c.name.toLowerCase().replaceAll("[^0-9A-Za-z]+", "")+"(LoggingPreferences ___lp___) throws Exception {\n");
                	SeleniumDriverConfig sd = new SeleniumDriverConfig();
                	sd.setName(c.name);
                	sd.setArguments("");
                    DriverCommand cmd = new DriverCommand(sd, new Object[]{}, state);
                    String cc = cmd.javacode();
                    b.append(cc);
                    if(!cc.isEmpty()) {
                        b.append("\n");
                    }
                    for (ConfigPropsCommand cfp : cmds) {
                    	b.append(cfp.javacode());
                    }
                    b.append("}\n");
                    bn.add(new Object[]{c.name.toLowerCase(), ((BrowserCommand)c).sessionName, ((BrowserCommand)c).sessionId+"", c});
                    //throwError(c.fileLineDetails, new RuntimeException("Driver configuration not found for " + c.name));
                }
                lastSessionId++;
            } else if(c instanceof SubTestCommand) {
            }
        }
        if(bn.size()==0) {
        	throw new RuntimeException("No open command found...");
        }
        for (Object[] st : state.subtestDetails)
        {
        	String stsessionName = StringUtils.isNotBlank((String)st[1])?(String)st[1]:null;
            String stsessionId = null;
            try {
                stsessionId = Integer.parseInt((String)st[2])+"";
            } catch (Exception e) {
            }
            
            if(stsessionName!=null || stsessionId!=null) {
	            boolean flag = false;
	        	for (Object[] brn : bn)
	            {
	                String sessionName = (String)brn[1];
	                String sessionId =  (String)brn[2];
	                
	                flag |= (sessionName!=null && sessionName.equalsIgnoreCase(stsessionName)) || sessionId.equalsIgnoreCase(stsessionId);
	            }
	        	if(!flag) {
	        		throwError((Object[])st[3], new RuntimeException("Session Details not found for \"" + (stsessionName!=null?stsessionName:stsessionId+1) + "\""));
	        	} else {
	        		
	        	}
            }
        }
        b.append("public List<SeleniumTestSession> execute(LoggingPreferences ___lp___, String outPath) throws Exception {\nthis.setOutPath(outPath);\n");
        b.append("/*GATF_ST_START_*/");
        for (Object[] brn : bn)
        {
        	String bsessionName =  (String)brn[1];
            b.append("addTest("+(StringUtils.isNotBlank(bsessionName)?("\""+esc(bsessionName)+"\""):"null")+", \""+esc(brn[0].toString())+"\");\n");
        }
        for (Object[] st : state.subtestDetails)
        {
        	if(!(Boolean)st[6]) {
        		// Δ163p: a session-bound call registers its subtest only in the session(s) it can run in (same match as the call)
        		String rsn = StringUtils.isNotBlank((String)st[1])?(String)st[1]:null;
        		int rsi = -1;
        		try {
        			int v = Integer.parseInt((String)st[2]);
        			if(v>0) rsi = state.modeExecType==2 ? v-1 : v;
        		} catch (Exception e) {
        		}
        		if(rsn==null && rsi==-1) {
        			b.append("addSubTest(\""+esc((String)st[0])+"\");\n\n");
        		} else {
        			b.append("addSubTest(\""+esc((String)st[0])+"\", "+(rsn!=null?"\""+esc(rsn)+"\"":"null")+", "+rsi+");\n\n");
        		}
        	}
        }
        b.append("\n\n");
        
        if(state.modeExecType==2) {
            if(bn.size()>1 && state.subtestDetails.size()==0) {
                throw new RuntimeException("In integration mode subtests are required per browser session");
            }
            for (int y=bn.size()-1;y>=0;y--)
            {
                Object[] brn = bn.get(y);
                b.append("quit();\n");
                b.append(genDebugInfo(((Command)brn[3])));
                b.append("setupDriver"+brn[0].toString().replaceAll("[^0-9A-Za-z]+", "")+"(___lp___);\n");
            }
            b.append("_execute(___lp___);\n");
        } else {
            for (Object[] brn : bn)
            {
                b.append("setSession(null, " + (brn[2]!=null?brn[2]:"-1")+", true);\n");
                //b.append("startTest();\n");
                b.append("quit();\n");
                b.append(genDebugInfo(((Command)brn[3])));
                b.append("setupDriver"+brn[0].toString().replaceAll("[^0-9A-Za-z]+", "")+"(___lp___);\n");
                b.append("_execute(___lp___);\n");
            }
        }
        
        b.append("return get__sessions__();\n}\n");
        b.append("public int concurrentExecutionNum() {\n");
        b.append("return " + state.concExec+";\n");
        b.append("}\n");
        b.append(LockCommand.classMethods(children, state.allSubTests));   // Δ236: `@lock` (nothing when unused)
        b.append("public void _execute(LoggingPreferences ___lp___) throws Exception {\n");
        b.append("WebDriver ___ocw___ = null;\n");
        // M6: beforeAll runs before the first top-level statement, afterAll after the last (and on failure)
        SubTestCommand bah = state.hook("beforeAll"), aah = state.hook("afterAll");
        if(aah!=null) {
        	b.append("boolean ___aa___ = false;\n");
        }
        b.append("try {\n<<<<---->>>>");
        state.pushSc();
        b.append("SearchContext "+state.currvarnamesc()+" = get___d___();\n");
        b.append("WebDriver ___cw___ = get___d___();\n");
        b.append("___ocw___ = ___cw___;\n");
        b.append("List<WebElement> ___ce___ = null;\n");
        if(bah!=null) {
        	b.append(bah.hookCall(state.currvarnamesc()));
        }
        int subtestcount = 0;
        state.isSTGenPhase = false;
        // Δ240d: `--shuffle` reorders files only; @call statements keep their order (a later call may depend on an earlier one). Δ236 permuted them.
        List<Command> top = children;
        for (Command c : top) {
            if((c instanceof RequireCommand) || (c instanceof BrowserCommand) || (c instanceof ModeCommand) || (c instanceof ConfigPropsCommand) || (c instanceof SubTestCommand) || (c instanceof LockCommand)) {
                continue;
            }
            String cc = null;
            /*if(c instanceof SubTestCommand) {
                cc = ((SubTestCommand)c).javacodesubtest(subtestcount>0);
                subtestcount++;
            } else*/ if(c instanceof ExecSubTestCommand) {
                cc = ((ExecSubTestCommand)c).javacodesubtest(subtestcount>0);
                subtestcount++;
            } else {
            	cc = genDebugInfo(c);
                cc += c.javacode();
            }
            b.append(cc);
            if(!cc.isEmpty()) {
                b.append("\n");
            }
        }
        if(aah!=null) {
        	b.append("___aa___ = true;\n");
        	b.append(aah.hookCall(state.currvarnamesc()));
        }
        b.append("pushResult(new SeleniumTestResult(get___d___(), this, ___lp___));\n");
        String ex = state.evarname();
        b.append("}\ncatch(Throwable "+ex+")\n{");
        String aares = "new SeleniumTestResult(get___d___(), this, "+ex+", getOutDir() + java.io.File.separator + \""+UUID.randomUUID().toString()+".png\", ___lp___, null)";
        if(aah!=null) {
        	// the script's failure result (line, screenshot) is taken before afterAll changes the page
        	b.append("SeleniumTestResult ___aar___ = " + aares + ";\n");
        	aares = "___aar___";
        	b.append("if(!___aa___) {\n___aa___ = true;\ntry {\n___invoke_sub_test_dyn___(getClass(), \"" + aah.fName + "\", \"afterAll\", get___d___(), get___d___(), get___d___(), ___lp___);\n"
        			+ "} catch(Throwable ___hk___) {\n__hook_failed__(\"afterAll\", ___hk___);\n}\n__hook_soft__(\"afterAll\");\n}\n");
        }
        state.isSTGenPhase = true;
        //b.append("\ntry{");
        //b.append(ex+".printStackTrace();\n");
        //b.append("java.lang.System.out.println(\"_main_exec.png\");");
        //ScreenshotCommand tm = new ScreenshotCommand("_main_exec.png", new Object[] {}, state, true);
        //b.append(tm.javacode());
        //b.append("}catch(java.io.IOException _ioe){}");
        //b.append("if("+ex+" instanceof XPathException) {}\n");
        //b.append("else if("+ex+" instanceof FailSubTestException) "+ex+" = new RuntimeException("+ex+");\n");
    	//b.append("else if("+ex+" instanceof SubTestException) "+ex+" = new RuntimeException("+ex+");\n");
        b.append("pushResult(" + aares + ");\n}");
        b.append("}\n");
        for (Command c : state.allSubTests) {
            if(c instanceof SubTestCommand) {
                SubTestCommand st = (SubTestCommand)c;
                b.append(st.javacode());
            }
        }
        b.append("}\n");
        String bs = b.toString();
        bs = bs.replace("<<<<---->>>>", state.invXpathErrs);
        return bs;
    }
    
    public static String genDebugInfo(Command c) {
    	String dbg = genDebugInfo_(c);
    	return c.noWait && !dbg.isEmpty() ? dbg + "__nowait__();" : dbg;
    }

    /**
     * Wave-4 merge (found by Δ203): the .sel path goes into a Java block comment marker; a '*' '/' in it (a directory
     * name) ended the comment. esc() already doubles backslashes, so "*\/" can only come from here; readers decode it.
     */
    static String markerPath(Object path) {
        return esc(path.toString().trim()).replace("*/", "*\\/");
    }

    /** The inverse of {@link #markerPath} for the path text read back from a marker. */
    public static String markerPathDecode(String p) {
        return p.replace("*\\/", "*/");
    }

    private static String genDebugInfo_(Command c) {
    	if(c.fileLineDetails!=null && c.fileLineDetails.length>0) {
    		if(c instanceof CommentCommand || c instanceof MultiCommentCommand || c instanceof NoopCommand) return "";
    		if(isSubtestScope || c instanceof SubTestCommand) {
    			return "/*GATF_ST_LINE@" + markerPath(c.fileLineDetails[2])+":"+c.fileLineDetails[1] + "*/__set__cln__(\""+(esc(c.fileLineDetails[2].toString().trim())+":"+c.fileLineDetails[1])+"\");";
    		} else if(c instanceof BrowserCommand) {
    			return "/*GATF_OP_LINE@" + markerPath(c.fileLineDetails[2])+":"+c.fileLineDetails[1] + "*/__set__cln__(\""+(esc(c.fileLineDetails[2].toString().trim())+":"+c.fileLineDetails[1])+"\");";
    		}
    		return "/*GATF_LINE@" + markerPath(c.fileLineDetails[2])+":"+c.fileLineDetails[1] + "*/__set__cln__(\""+(esc(c.fileLineDetails[2].toString().trim())+":"+c.fileLineDetails[1])+"\");";
    	}
    	return "";
    }

    // G8: ExecCommand promoted to its own file (ExecCommand.java)

    // G8: CodeCommand promoted to its own file (CodeCommand.java)

    // G8: ExecSubTestCommand promoted to its own file (ExecSubTestCommand.java)

    static Pattern tagRgx = Pattern.compile("(\\[[a-zA-Z0-9_\\-]+\\])");
    // G8: SubTestCommand promoted to its own file (SubTestCommand.java)

    // G8: VarCommand promoted to its own file (VarCommand.java)

    // G8: WaitTillElementVisibleOrInvisibleCommand promoted to its own file (WaitTillElementVisibleOrInvisibleCommand.java)
    
    /*public static class ValidateCommand extends FindCommandImpl {
        ValidateCommand(String time, String val, Object[] cmdDetails, CommandState state) {
            super(cmdDetails, state);
            String[] parts = val.trim().split("[\t ]+");
            String cmd = parts[0];
            if(parts.length>1) {
                if (parts[1].toLowerCase().matches(typeExStr) || parts[1].toLowerCase().equals("select") 
                        || parts[1].toLowerCase().matches(clickExStr) || parts[1].toLowerCase().equals("hover")
                        || parts[1].toLowerCase().equals("hoverclick") || parts[1].toLowerCase().equals("clear")
                        || parts[1].toLowerCase().equals("submit") || parts[1].toLowerCase().equals("actions")) {
                    cmd = "";
                    for (int i = 1; i < parts.length; i++)
                    {
                        cmd += parts[i] + " ";
                    }
                    cond = time.equals("0")?new FindCommand(parts[0], cmdDetails, state):new WaitAndFindCommand(parts[0], Long.valueOf(time), cmdDetails, state);
                    cmd = cmd.trim();
                    if(!cmd.isEmpty()) {
                        if (cmd.toLowerCase().matches(typeSwStr) || cmd.toLowerCase().startsWith("select ") 
                        		|| cmd.toLowerCase().matches(clickSwStr) || cmd.toLowerCase().equals("hover")
                                || cmd.toLowerCase().startsWith("hoverclick") || cmd.toLowerCase().equals("clear")
                                || cmd.toLowerCase().equals("submit") || cmd.toLowerCase().startsWith("actions")) {
                            //cmd = unsanitize(cmd);
                            Command comd = handleActions(cmd, cond, cmdDetails, state);
                            children.add(comd);
                        }
                    }
                } else {
                    cmd = val;
                    cond = time.equals("0")?new FindCommand(cmd, cmdDetails, state):new WaitAndFindCommand(cmd, Long.valueOf(time), cmdDetails, state);
                }
            } else {
                cmd = val;
                cond = time.equals("0")?new FindCommand(cmd, cmdDetails, state):new WaitAndFindCommand(cmd, Long.valueOf(time), cmdDetails, state);
            }
        }
        String toCmd() {
            StringBuilder b = new StringBuilder();
            b.append("??");
            b.append(cond.toCmd());
            if(!children.isEmpty())
            {
                b.append("\n");
                for (Command c : children) {
                    b.append(c.toCmd());
                }
            }
            return b.toString();
        }
        String javacode() {
            StringBuilder b = new StringBuilder();
            b.append(cond.javacodeonly(children));
            //if(!(cond instanceof WaitAndFindCommand))
            //b.append("\nAssert.assertTrue("+cond.condition()+");");
            return b.toString();
        }
        public static String[] toSampleSelCmd() {
        	return new String[] {
				"Wait till an element is found and optionally execute actions on it",
				"\t??[:wait-time-in-secs] {find-expr} {optional action type|hover|hoverclick|click|clear|submit}",
				"Examples :-",
	    		"\t??10 id@'eleid'",
	    		"\t??20 id@'eleid' click",
	    		"\t??20 class@'eleid' type 'abc'",
            };
        }
    }*/

    // G8: IfCommand promoted to its own file (IfCommand.java)

    /*public static class LoopCommand extends Command {
		FindCommand cond;
		LoopCommand() {}
		LoopCommand(Object[] cmdDetails) {
        }
		String toCmd() {
			StringBuilder b = new StringBuilder();
			b.append("#");
			b.append(cond.toCmd());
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
			if(!children.isEmpty())
			{
				b.append(cond.javacodeonly(null));
				String cvarname = state.currvarname();
				//pushSc();
				b.append("\nif("+cond.condition()+") {\n");
				b.append("\nfor(final WebElement " + varname() + " : " + cvarname + ") {\nint index = 0;\n");
				//b.append("final SearchContext "+state.currvarnamesc()+" = "+state.currvarname()+";");
				String vr = state.currvarname();
				b.append("\n@SuppressWarnings(\"serial\")\nList<WebElement> "+ varname()+" = new java.util.ArrayList<WebElement>(){{add("+vr+");}};");
				for (Command c : children) {
					b.append(c.javacode());
					b.append("\n");
				}
				b.append("index++;\n}\n}");
				//prevvarnamesc();
			}
			return b.toString();
		}
        public String toSampleSelCmd() {
            return "# {find-expr}\n\t{\n\t}";
        }
	}*/

    // G8: ScopedLoopCommand promoted to its own file (ScopedLoopCommand.java)

    // G8: ReadFileCommand promoted to its own file (ReadFileCommand.java)

    // G8: TransientVariableCommand promoted to its own file (TransientVariableCommand.java)

    // G8: TransientProviderCommand promoted to its own file (TransientProviderCommand.java)

    // G8: TimeoutCommand promoted to its own file (TimeoutCommand.java)

    // G8: WindowCommand promoted to its own file (WindowCommand.java)

    // G8: TabCommand promoted to its own file (TabCommand.java)

    static String esc(String cmd) {
        String blid = "######" + UUID.randomUUID().toString() + "######";
        String nlid = "######" + UUID.randomUUID().toString() + "######";
        String tbid = "######" + UUID.randomUUID().toString() + "######";
        String crid = "######" + UUID.randomUUID().toString() + "######";
        String ffid = "######" + UUID.randomUUID().toString() + "######";
        String dqid = "######" + UUID.randomUUID().toString() + "######";
        String tmp = cmd.replace("\\\\b", blid).replace("\\\\n", nlid).replace("\\\\t", tbid)
                .replace("\\\\r", crid).replace("\\\\f", ffid).replace("\\\"", dqid);
        tmp = tmp.replace("\\", "\\\\").replace("\"", "\\\"");
        tmp = tmp.replace(blid, "\\\\b").replace(nlid, "\\\\n").replace(tbid, "\\\\t")
                .replace(crid, "\\\\r").replace(ffid, "\\\\f").replace(dqid, "\\\"");
        return tmp;
    }
    
    static String esc1(String cmd) {
        String blid = "######" + UUID.randomUUID().toString() + "######";
        String nlid = "######" + UUID.randomUUID().toString() + "######";
        String tbid = "######" + UUID.randomUUID().toString() + "######";
        String crid = "######" + UUID.randomUUID().toString() + "######";
        String ffid = "######" + UUID.randomUUID().toString() + "######";
        String tmp = cmd.replace("\\\\b", blid).replace("\\\\n", nlid).replace("\\\\t", tbid)
                .replace("\\\\r", crid).replace("\\\\f", ffid);
        tmp = tmp.replace(blid, "\\\\b").replace(nlid, "\\\\n").replace(tbid, "\\\\t")
                .replace(crid, "\\\\r").replace(ffid, "\\\\f");
        return tmp.replace("\\", "\\\\").replace("\"", "\\\"");
    }

    // G8: FindCommand promoted to its own file (FindCommand.java)

    /*public static class WaitAndFindCommand extends FindCommand {
        long waitfor = 0;
        long waitfor() {
            return waitfor;
        }
        WaitAndFindCommand(String val, long wf, Object[] cmdDetails, CommandState state) {
            super(val, cmdDetails, state);
            waitfor = wf;
        }
        String toCmd() {
            return waitfor + " " + by + "@\"" + classifier + "\"" + (StringUtils.isEmpty(subselector)?"":" \"" + subselector + "\"");
        }
        String javacode() {
            return "";
        }
        String javacodeonly(List<Command> children) {
            return super.javacodeonly(children, waitfor);
        }
    }*/

    // G8: TypeCommand promoted to its own file (TypeCommand.java)
    
    // G8: WindowOpenSaveInterceptJsCommand promoted to its own file (WindowOpenSaveInterceptJsCommand.java)
    
    // G8: RandomizeCommand promoted to its own file (RandomizeCommand.java)

    // G8: ChordCommand promoted to its own file (ChordCommand.java)

    // G8: SelectCommand promoted to its own file (SelectCommand.java)

    // G8: ActionsCommand promoted to its own file (ActionsCommand.java)

    // G8: RobotCommand promoted to its own file (RobotCommand.java)

    // G8: MTapCommand promoted to its own file (MTapCommand.java)

    // G8: MTouchActionCommand promoted to its own file (MTouchActionCommand.java)

    public static String unSantizedUnQuoted(String value, CommandState state) {
        value = state.unsanitize(value.trim());
        if(value!=null && value.length()>=2 && value.charAt(0)==value.charAt(value.length()-1)) {
            if(value.charAt(0)=='"' || value.charAt(0)=='\'') {
                value = value.substring(1, value.length()-1);
            }
        }
        return value;
    }

    // G8: PluginCommand promoted to its own file (PluginCommand.java)
    
    /**
     * User arguments with each managed flag removed (token-exact) and then appended once, space-separated
     * with a leading space, e.g. " --ignore-certificate-errors --remote-allow-origins=*" for blank input.
     * Pure: never mutates the driver config (generation must be repeatable).
     */
    static String withManagedArgs(String userArgs, String... managed) {
        StringBuilder b = new StringBuilder();
        if (userArgs != null) {
            java.util.Set<String> m = new java.util.HashSet<String>(java.util.Arrays.asList(managed));
            for (String t : userArgs.trim().split("\\s+")) {
                if (!t.isEmpty() && !m.contains(t)) b.append(b.length() == 0 ? "" : " ").append(t);
            }
        }
        for (String f : managed) b.append(' ').append(f);
        return b.toString();
    }

    public static String validateSel(String[] args, String className, boolean testExecution) throws Exception {
        // Δ240c: one workdir for the config and a bare script name (the name was always read from /workdir); a config's
        // unset/relative base paths resolve against the config file's folder, as for gatf test / -executor / -selenium
        String vsWorkdir = args.length>3 && !args[3].trim().isEmpty() ? args[3].trim() : "/workdir";
        String vsCfgName = args.length>2 && !args[2].trim().isEmpty() ? args[2].trim() : (new File(vsWorkdir, "gatf-config.json").exists()?"gatf-config.json":"gatf-config.xml");
        File vsCfg = new File(vsCfgName).isAbsolute() || (!new File(vsWorkdir, vsCfgName).exists() && new File(vsCfgName).exists()) ? new File(vsCfgName) : new File(vsWorkdir, vsCfgName);   // the workdir's config first
        GatfExecutorConfig config = getConfig(vsCfg.getPath(), vsCfg.getAbsoluteFile().getParent());
        if(config==null) {   // Δ163o: was an NPE on the next line
            throw new IllegalArgumentException("no gatf-config.json / gatf-config.xml found in " + vsWorkdir + " (looked for " + vsCfg.getPath() + ")"
                    + "; use -validate-sel <file> [<config> [<workdir>]] (the workdir defaults to /workdir)");
        }
        com.gatf.executor.core.ConfigPaths.anchor(config, vsCfg.getAbsoluteFile().getParentFile(), new File(vsWorkdir), null);
        config.setSeleniumLoggerPreferences("browser(OFF),client(OFF),driver(OFF),performance(OFF),profiler(OFF),server(OFF)");
        for (SeleniumDriverConfig selConf : config.getSeleniumDriverConfigs())
        {
            if(selConf.getDriverName()!=null && selConf.getPath()!=null && new File(selConf.getPath()).exists()) {
                System.setProperty(selConf.getDriverName(), selConf.getPath());
            }
        }
        
        //System.setProperty("java.home", configuration.getJavaHome());
        System.setProperty("jdk.tls.client.protocols", "TLSv1,TLSv1.1,TLSv1.2");
        Security.setProperty("crypto.policy", "unlimited");
        System.setProperty("webdriver.http.factory", "jdk-http-client");
        if(!SystemUtils.IS_OS_WINDOWS) {
        	System.setProperty("jna.library.path", "/usr/local/lib:/usr/lib");
        }
        
        if(config.getExtraProperties()!=null) {
        	if(config.getExtraProperties().containsKey("jdk.tls.client.protocols")) {
        		System.setProperty("jdk.tls.client.protocols", config.getExtraProperties().get("jdk.tls.client.protocols"));
        	} else if(config.getExtraProperties().containsKey("crypto.policy")) {
        		System.setProperty("crypto.policy", config.getExtraProperties().get("crypto.policy"));
        	} else if(config.getExtraProperties().containsKey("webdriver.http.factory")) {
        		System.setProperty("webdriver.http.factory", config.getExtraProperties().get("webdriver.http.factory"));
        	} else if(config.getExtraProperties().containsKey("jna.library.path")) {
        		System.setProperty("jna.library.path", config.getExtraProperties().get("jna.library.path"));
        	}
        }
        
        AcceptanceTestContext c = new AcceptanceTestContext(); 
        c.setGatfExecutorConfig(config);
        c.validateAndInit(true, false);   // Δ163h: validating never cleans the out dir
        c.getWorkflowContextHandler().initializeSuiteContext(1);
        
        if(args[1].indexOf(File.separator)==-1 && args[1].indexOf('/')==-1) {
        	args[1] = new File(vsWorkdir, args[1]).getPath();   // Δ240c: the given workdir (was always /workdir)
        }
    	
        Object[] retvals = new Object[5];
        try {
        	Command[] out = new Command[1];
        	Map<String, List<List<Integer[]>>> selToJavaLineMap = new LinkedHashMap<>();
        	SeleniumTest dyn = null;
        	if(className!=null) {
        		dyn = (SeleniumTest)Class.forName(className).getConstructor(new Class[] {AcceptanceTestContext.class, int.class}).newInstance(new Object[] {c, 0});
        	} else {
        		dyn = SeleniumCodeGeneratorAndUtil.getSeleniumTest(args[1], Command.class.getClassLoader(), c, retvals, config, args.length>4?args[4].trim().equalsIgnoreCase("true"):false, selToJavaLineMap, out);
        	}
            System.out.println(dyn!=null?"SUCCESS":"FAILURE");
            if(dyn!=null) {
            	if(testExecution) {
            		try {
            			final LoggingPreferences lp = SeleniumCodeGeneratorAndUtil.getLp(config);
						dyn.execute(lp, "");
					} catch (Exception e) {
						e.printStackTrace();
					} finally {
						dyn.quitAll();
					}
            	}
            	return "{\"status\": \"SUCCESS\"}";
            }
        	Map<String, String> mpe = new HashMap<String, String>();
        	mpe.put("status", "FAILURE");
        	mpe.put("error", retvals[4].toString());
            return WorkflowContextHandler.OM.writeValueAsString(mpe);
        } catch (GatfSelCodeParseError e) {
        	e.printStackTrace();
        	if(e.multiple!=null && e.multiple.size()>0) {
        		for (GatfSelCodeParseError ec : e.multiple) {
					ec.printStackTrace();
				}
        	}
        	Map<String, String> mpe = new HashMap<String, String>();
        	mpe.put("status", "FAILURE");
        	mpe.put("error", parseErrorText(e));   // Δ163o: was e.getMessage(), "" for the multi-error wrapper
            return WorkflowContextHandler.OM.writeValueAsString(mpe);
        } catch (Throwable e) {
        	e.printStackTrace();
        	Map<String, String> mpe = new HashMap<String, String>();
        	mpe.put("status", "FAILURE");
        	mpe.put("error", "Unable to compile seleasy script " + args[1]);
            return WorkflowContextHandler.OM.writeValueAsString(mpe);
        }
    }
    
    @SuppressWarnings({ "unchecked", "rawtypes" })
	public static void main(String[] args) throws Exception {
    	Pattern p = Pattern.compile("'(?:\\\\'|[^'])*'");
        Matcher m1 = p.matcher(".. '\\\\\"test me'..'Say \\'Hello\\'!'..'\\\\\\\\ \\\\'' .. ");
        while (m1.find()) {
            System.out.println(m1.toMatchResult().group());
        }
        
        p = Pattern.compile("\"(?:\\\\\\\"|[^\\\"])*\"");
        m1 = p.matcher("? eval ${a}==\"a\" & eval ${a}==\"a\"");
        while (m1.find()) {
            System.out.println(m1.toMatchResult().group());
        }
    	
    	System.out.println(Command.toSampleSelCmd());
    	Reflections r = new Reflections("com.gatf.selenium");
    	Set<Class<? extends Command>> classes = r.getSubTypesOf(Command.class);
    	Set<Class<?>> pclasses = new HashSet<Class<?>>();
    	pclasses.add(ApiPlugin.class);
    	pclasses.add(CurlPlugin.class);
    	pclasses.add(JsonPlugin.class);
    	pclasses.add(XmlPlugin.class);
    	for (Class c : classes) {
    		Method m = c.getMethod("toSampleSelCmd", new Class[]{});
    		String[] cmds = (String[])m.invoke(null, new Object[] {});
    		//System.out.println(c.getName());
    		if(cmds==null) {
    			continue;
    		}
    		for (String s : cmds) {
				System.out.println(s);
			}
    		System.out.println("\n");
		}
    	for (Class c : pclasses) {
    		Method m = c.getMethod("toSampleSelCmd", new Class[]{});
    		String[] cmds = (String[])m.invoke(null, new Object[] {});
    		//System.out.println(c.getName());
    		if(cmds==null) {
    			continue;
    		}
    		for (String s : cmds) {
				System.out.println(s);
			}
    		System.out.println("\n");
		}

    	validateSel(new String[] {"-validate-sel", "data/test.sel",
        		"/path/to/project/gatf-config.xml",
                "/path/to/project/", "true"}, null, false);
    	/*validateSel(new String[] {"-validate-sel", "data/ui-auto.sel",
        		"/path/to/project/gatf-config.xml",
        		"/path/to/project/", "true"}, null, false);
    	validateSel(new String[] {"-validate-sel", "main/clinical.sel",
        		"/path/to/project/gatf-config.xml",
        		"/path/to/project/", "true"}, null, false);*/

        /*List<String> ___a___1 = new ArrayList<String>();
        ___a___1.add("{\"a\": 1}");
        Object o = t.pluginize("jsonread", "com.gatf.selenium.plugins.JsonPlugin@read", ___a___1, null);
        System.out.println(o);
        t.___add_var__("o", o);
        ___a___1.clear();
        ___a___1.add("$v{o}");
        System.out.println(t.pluginize("jsonwrite", "com.gatf.selenium.plugins.JsonPlugin@write", ___a___1, null));
        ___a___1.clear();
        ___a___1.add("a");
        ___a___1.add("$v{o}");
        System.out.println(t.pluginize("jsonpath", "com.gatf.selenium.plugins.JsonPlugin@path", ___a___1, null));

        ___a___1 = new ArrayList<String>();
        ___a___1.add("<as><a><b>1</b></a></as>");
        o = t.pluginize("xmlread", "com.gatf.selenium.plugins.XmlPlugin@read", ___a___1, null);
        System.out.println(o);
        t.___add_var__("xo", o);
        ___a___1.clear();
        ___a___1.add("$v{xo}");
        System.out.println(t.pluginize("xmlwrite", "com.gatf.selenium.plugins.XmlPlugin@write", ___a___1, null));
        ___a___1.clear();
        ___a___1.add("as/a/b");
        ___a___1.add("$v{xo}");
        System.out.println(t.pluginize("xmlpath", "com.gatf.selenium.plugins.XmlPlugin@path", ___a___1, null));
        ___a___1.clear();
        ___a___1.add("get");
        ___a___1.add("http://google.co.in");
         o = t.pluginize("curl", "com.gatf.selenium.plugins.CurlPlugin@execute@true", ___a___1, null);
         System.out.println(o);

         t.___add_var__("xxo", o);
         ___a___1.clear();
         ___a___1.add("headers.X-Frame-Options");
         ___a___1.add("$v{xxo}");
         System.out.println(t.pluginize("jsonpath", "com.gatf.selenium.plugins.JsonPlugin@path", ___a___1, null));*/

        //testSelScript(c);
    }
    
    public static GatfExecutorConfig getConfig(String configFile, String testCasesBasePath) {
        GatfExecutorConfig configuration = null;
        if(configFile!=null) {
            try {
                File resource = new File(configFile);
                if(!resource.exists())
                {
                	resource = new File(new File(testCasesBasePath), configFile);
                }
                if(resource.exists()) {
                	if(configFile.trim().endsWith(".xml")) {
	                    configuration = WorkflowContextHandler.XOM.readValue(resource, GatfExecutorConfig.class);
                	} else if(configFile.trim().endsWith(".json")) {
                		configuration = WorkflowContextHandler.OM.readValue(resource, GatfExecutorConfig.class);
                	} else {
                		throw new RuntimeException("Invalid Config file, please provide either an xml or a json config file");
                	}
                    
                    if(configuration.getTestCasesBasePath()==null)
                        configuration.setTestCasesBasePath(testCasesBasePath);
                    
                    if(configuration.getOutFilesBasePath()==null)
                        configuration.setOutFilesBasePath(testCasesBasePath);
                    
                    //if(configuration.getTestCaseDir()==null)
                        //configuration.setTestCaseDir("");
                    
                    if(configuration.getNumConcurrentExecutions()==null)
                        configuration.setNumConcurrentExecutions(1);
                    
                    if(configuration.getHttpConnectionTimeout()==null)
                        configuration.setHttpConnectionTimeout(10000);
                    
                    if(configuration.getHttpRequestTimeout()==null)
                        configuration.setHttpRequestTimeout(10000);
                    
                    if(!configuration.isHttpCompressionEnabled())
                        configuration.setHttpCompressionEnabled(true);
                    
                    if(configuration.getConcurrentUserSimulationNum()==null)
                        configuration.setConcurrentUserSimulationNum(1);
                    
                    if(configuration.getLoadTestingReportSamples()==null)
                        configuration.setLoadTestingReportSamples(1);
                    
                    if(configuration.getConcurrentUserRampUpTime()==null)
                        configuration.setConcurrentUserRampUpTime(10000L);
                    
                    if(configuration.isEnabled()==null)
                        configuration.setEnabled(true);
                    
                    if(configuration.getRepeatSuiteExecutionNum()==null)
                        configuration.setRepeatSuiteExecutionNum(0);
                    
                    configuration.setJavaVersion(System.getProperty("java.version"));
                }
            } catch (Exception e) {
                throw new AssertionError(e);
            }
        }
        return configuration;
    }

    public static void testSelScript(AcceptanceTestContext c) throws Exception {
        Map<String, Object> _mt = new HashMap<String, Object>();
        _mt.put("a", "test");
        c.getWorkflowContextHandler().templatize(_mt, "dsadasd ${a} $v{f}");
    }
}
