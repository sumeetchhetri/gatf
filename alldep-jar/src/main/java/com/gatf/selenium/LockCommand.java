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
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeSet;

import com.gatf.order.TestLocks;

/**
 * Δ236: {@code @lock name [name...]}: tests that share a lock name never run at the same time (across workers, browser
 * contexts and distributed nodes). At script level the script holds the lock from start to finish; directly inside a
 * subtest, that subtest holds it while it runs. Emits nothing in place: the root codegen adds {@code __locks__()} /
 * {@code __subtest_locks__()} to the generated class (see {@link #classMethods}), and only when a script uses
 * {@code @lock}, so scripts without it generate the same Java as before.
 */
public class LockCommand extends Command {

    List<String> names = new ArrayList<String>();

    LockCommand(String val, Object[] cmdDetails, CommandState state) {
        super(cmdDetails, state);
        List<String> raw = new ArrayList<String>();
        for (String p : val.trim().split("[\\s,]+")) {
            if (!p.trim().isEmpty()) raw.add(unSantizedUnQuoted(p.trim(), state));
        }
        try {
            names = TestLocks.names(raw);
        } catch (IllegalArgumentException e) {
            throwParseError(null, new RuntimeException(e.getMessage()));
        }
        if (names.isEmpty()) {
            throwParseError(null, new RuntimeException("Please specify a lock name, e.g. `@lock db`"));
        }
    }

    String toCmd() {
        return "@lock " + String.join(" ", names);
    }

    public static String[] toSampleSelCmd() {
        return new String[] {
            "Test lock (tests sharing a name never run at the same time)",
            "\t@lock {name} [{name}...]",
            "where",
            "\tat script level the whole script holds the lock; directly inside a subtest, that subtest holds it while it runs",
            "Examples :-",
            "\t@lock db",
            "\t@lock db, mail-server",
        };
    }

    public String javacode() {
        return "";
    }

    static Command parse(String cmd, Object[] cmdDetails, CommandState state) {
        return new LockCommand(cmd.substring(6), cmdDetails, state);
    }

    /**
     * The generated class's lock methods for a script: {@code __locks__()} for top-level {@code @lock}s and
     * {@code __subtest_locks__(stName)} for {@code @lock}s directly in a subtest; empty when the script has none. Fails
     * the parse for an {@code @lock} anywhere else (in a block, a func or a hook).
     */
    static String classMethods(List<Command> rootChildren, List<Command> allSubTests) {
        Map<Command, Boolean> placed = new IdentityHashMap<Command, Boolean>();
        TreeSet<String> script = new TreeSet<String>();
        for (Command c : rootChildren) {
            if (c instanceof LockCommand) {
                script.addAll(((LockCommand) c).names);
                placed.put(c, Boolean.TRUE);
            }
        }
        Map<String, TreeSet<String>> perSubtest = new LinkedHashMap<String, TreeSet<String>>();
        for (Command c : allSubTests) {
            if (!(c instanceof SubTestCommand)) continue;
            SubTestCommand st = (SubTestCommand) c;
            if (st.hook != null || st.isAFunc) continue;
            for (Command k : st.children) {
                if (k instanceof LockCommand) {
                    perSubtest.computeIfAbsent(st.fName, x -> new TreeSet<String>()).addAll(((LockCommand) k).names);
                    placed.put(k, Boolean.TRUE);
                }
            }
        }
        List<Command> all = new ArrayList<Command>(rootChildren);
        all.addAll(allSubTests);
        misplaced(all, placed, new IdentityHashMap<Command, Boolean>());

        StringBuilder b = new StringBuilder();
        if (!script.isEmpty()) {
            b.append("public String[] __locks__() {\nreturn new String[] {").append(list(script)).append("};\n}\n");
        }
        if (!perSubtest.isEmpty()) {
            b.append("protected String[] __subtest_locks__(String ___st___) {\nswitch(___st___) {\n");
            for (Map.Entry<String, TreeSet<String>> e : perSubtest.entrySet()) {
                b.append("case \"").append(esc(e.getKey())).append("\": return new String[] {").append(list(e.getValue())).append("};\n");
            }
            b.append("}\nreturn null;\n}\n");
        }
        return b.toString();
    }

    private static void misplaced(List<Command> cmds, Map<Command, Boolean> placed, Map<Command, Boolean> seen) {
        for (Command c : cmds) {
            if (c == null || seen.put(c, Boolean.TRUE) != null) continue;
            if (c instanceof LockCommand && !placed.containsKey(c)) {
                c.throwParseError(null, new RuntimeException("`@lock` goes at script level or directly inside a subtest (not in a block, func or hook)"));
            }
            misplaced(c.children, placed, seen);
        }
    }

    private static String list(TreeSet<String> names) {
        StringBuilder b = new StringBuilder();
        for (String n : names) {
            if (b.length() > 0) b.append(", ");
            b.append('"').append(esc(n)).append('"');
        }
        return b.toString();
    }
}
