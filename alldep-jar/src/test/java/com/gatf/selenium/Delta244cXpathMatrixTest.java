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

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.ArrayList;
import java.util.List;

import javax.xml.xpath.XPathFactory;

import org.junit.jupiter.api.Test;

/**
 * Δ244c: every XPath locator spelling (and / or inside predicates, top-level and / or / |, groups, a {@code &} inside a
 * string) × every quoting that can carry it × every command form that takes a locator ({@code ??-}, {@code ??+},
 * {@code ??N}, {@code ??}, {@code ??~}, {@code click}, {@code type "v"}, the {@code ? A & B} / {@code ?! A & B} if
 * conditions). Each case checks three things: the locator the step keeps (messages and reports), the XPath the browser
 * gets, and that the action / value / property stayed in its own slot of the generated call.
 */
class Delta244cXpathMatrixTest {

    static final XPathFactory F = XPathFactory.newInstance();

    /** written locator, what the browser gets, whether it may be written unquoted */
    static final String[][] LOCATORS = {
        { "//input[@type='text' and @name='q']", "//input[@type='text' and @name='q']", "u" },
        { "//input[@type='text' or @name='q']", "//input[@type='text' or @name='q']", "u" },
        { "//tr[td[1]='x' and td[2]='y']//input", "//tr[td[1]='x' and td[2]='y']//input", "u" },
        { "//div[(@a or @b) and @c]", "//div[(@a or @b) and @c]", "u" },
        { "//a[text()='Terms and Conditions']", "//a[text()='Terms and Conditions']", "u" },
        { "//a[contains(@href,'x&y')]", "//a[contains(@href,'x&y')]", "u" },
        { "//a[@x and @y]/following-sibling::input[1]", "//a[@x and @y]/following-sibling::input[1]", "u" },
        { "(//div[@a and @b])[2]", "(//div[@a and @b])[2]", "u" },
        { "//a and //b", "(//a)[(//b)]", "" },
        { "//a or //b", "//a | (//b)[not(//a)]", "" },
        { "//a | //b", "//a | //b", "" },
        { "//a[@x] and //b[@y]", "(//a[@x])[(//b[@y])]", "" },
        { "//a AND //b", "(//a)[(//b)]", "" },
        { "//a or //b or //c", "//a | (//b)[not(//a)] | (//c)[not(//a | //b)]", "" },
        { "//a or //b and //c", "//a | ((//b)[(//c)])[not(//a)]", "" },
        { "(//a or //b) and //c", "((//a | (//b)[not(//a)]))[(//c)]", "" },
        { "(//a or //b)[2]", "(//a | (//b)[not(//a)])[2]", "" },
        { "(//a)[2] | (//b)[2]", "(//a)[2] | (//b)[2]", "u" },
        { "(//a)[1] or (//b)[1]", "(//a)[1] | ((//b)[1])[not((//a)[1])]", "u" },
        { "(//a)[1] and (//b)[1]", "((//a)[1])[((//b)[1])]", "u" },
        { "(//a[@x and @y])[1] or (//b[@p or @q])[1]", "(//a[@x and @y])[1] | ((//b[@p or @q])[1])[not((//a[@x and @y])[1])]", "u" },
        { "//a[@x='1' and @y='2'] or //b[@p='a' or @q='b']", "//a[@x='1' and @y='2'] | (//b[@p='a' or @q='b'])[not(//a[@x='1' and @y='2'])]", "" },
    };

    static List<String> spellings(String[] l) {
        List<String> s = new ArrayList<String>();
        s.add("xpath@\"" + l[0] + "\"");
        if (l[0].indexOf('"') < 0) s.add("xpath@'" + l[0].replace('\'', '"') + "'");
        if (!l[2].isEmpty()) s.add("xpath@" + l[0]);
        return s;
    }

    static String written(String spelling) {
        String c = spelling.substring(6);
        if (c.startsWith("\"") || c.startsWith("'")) c = c.substring(1, c.length() - 1);
        return c;
    }

    static String browser(String spelling, String[] l) {
        return spelling.startsWith("xpath@'") ? l[1].replace('\'', '"') : l[1];
    }

    static Command parse(String line) {
        CommandState st = new CommandState();
        return Command.parse(new Object[] { line, 7, new java.io.File("t.sel"), "", st, "t.sel" }, st, null);
    }

    static String gen(String line) {
        try {
            java.lang.reflect.Method m = Command.class.getDeclaredMethod("javacode");
            m.setAccessible(true);
            return String.valueOf(m.invoke(parse(line)));
        } catch (ReflectiveOperationException e) {
            throw new AssertionError(e);
        }
    }

    static String lit(String x) {
        return "evaluate(\"" + x.replace("\\", "\\\\").replace("\"", "\\\"") + "\")";
    }

    @Test
    void everySpellingSavesAndReachesTheBrowserRewritten() throws Exception {
        for (String[] l : LOCATORS) {
            XpathCheck.compile(F, l[1]);   // the server's save check takes what the browser gets
            assertThat(XpathLocator.forBrowser(l[0])).as(l[0]).isEqualTo(l[1]);
            assertThat(XpathLocator.forBrowser(l[1])).as("idempotent: " + l[1]).isEqualTo(l[1]);
            for (String sp : spellings(l)) {
                assertThat(Delta244bXpathTest.find("click " + sp).classifier()).as(sp).isEqualTo(written(sp));
            }
        }
    }

    @Test
    void theActionValueAndPropertyStayInTheirSlotsForEveryCommandForm() {
        String[][] forms = {
            // line template (L = locator), what the generated call must contain after the locator
            { "??- L type \"v 1\"", "new String[]{}, \"type\", null, evaluate(\"v 1\")" },
            { "??+ L click", "new String[]{}, \"click\", null, null" },
            { "??5 L clear", "new String[]{}, \"clear\", null, null" },
            { "??~ L click", "new String[]{}, \"click\", null, null" },
            { "?? L text =\"Save and Close\"", "evaluate(\"text\"), false, evaluate(\"Save and Close\")" },
            { "click L", "new String[]{}, \"click\", null, null" },
            { "type \"v\" L", "new String[]{}, \"type\", null, evaluate(\"v\")" },
        };
        int n = 0;
        for (String[] l : LOCATORS) {
            for (String sp : spellings(l)) {
                for (String[] f : forms) {
                    String line = f[0].replace("L", sp);
                    String g = gen(line);
                    assertThat(g).as(line).contains(lit(browser(sp, l))).contains(f[1]);
                    assertThat(g).as(line).doesNotContain("evaluate(\"type\")").doesNotContain("evaluate(\"click\")")
                            .doesNotContain("evaluate(\"clear\")").doesNotContain("evaluate(\"or\")").doesNotContain("evaluate(\"and\")")
                            .doesNotContain("evaluate(\"|\")");
                    n++;
                }
            }
        }
        assertThat(n).isGreaterThan(300);
    }

    @Test
    void ifConditionsJoinedWithAmpersandEachGetTheirOwnRewrittenXpath() {
        for (String neg : new String[] { "? ", "?! " }) {
            for (String[] a : LOCATORS) {
                for (String[] b : new String[][] { LOCATORS[0], LOCATORS[8], LOCATORS[9], LOCATORS[17] }) {
                    for (String sa : spellings(a)) {
                        String sb = spellings(b).get(0);
                        for (String amp : new String[] { " & ", "&" }) {
                            if (amp.equals("&") && !sa.startsWith("xpath@\"")) continue;   // an unquoted locator needs a space before &
                            String line = neg + sa + amp + sb;
                            String g = gen(line);
                            assertThat(g).as(line).contains(lit(browser(sa, a))).contains(lit(b[1]));
                        }
                    }
                }
            }
        }
        String g = gen("? xpath@\"//a and //b\" & id@\"q\" & xpath@\"//c or //d\"");
        assertThat(g).contains(lit("(//a)[(//b)]")).contains(lit("q")).contains(lit("//c | (//d)[not(//c)]"));
    }

    @Test
    void twoXpathLocatorsJoinedByAndOrOrAreOneLocator() {
        // Δ244d: `xpath@"A" and xpath@"B"` = `xpath@"A and B"`, in any command, with either quote, chained
        String a = "//select[contains(@class,'labTestsCls')]/option[contains(.,'!Investigationsorder1!')]";
        String b = "//select[contains(@class,'labTestsCls')]/option[contains(.,'Investigationsorder2')]";
        String both = "(" + a + ")[(" + b + ")]";
        assertThat(gen("? xpath@\"" + a + "\" and xpath@\"" + b + "\"")).contains(lit(both));
        assertThat(gen("?! xpath@\"" + a + "\" AND xpath@\"" + b + "\" & id@\"q\"")).contains(lit(both)).contains(lit("q"));
        String[][] cases = {
            { "click xpath@\"//a\" or xpath@\"//b\"", "//a | (//b)[not(//a)]", "new String[]{}, \"click\"" },
            { "??- xpath@\"//a\" or xpath@\"//b\" or xpath@\"//c\" type \"x\"", "//a | (//b)[not(//a)] | (//c)[not(//a | //b)]", "new String[]{}, \"type\", null, evaluate(\"x\")" },
            { "??5 xpath@'//a' and xpath@'//b' clear", "(//a)[(//b)]", "new String[]{}, \"clear\"" },
            { "click xpath@\"//a[@x='1']\" or xpath@'//b'", "//a[@x='1'] | (//b)[not(//a[@x='1'])]", "new String[]{}, \"click\"" },
            { "click xpath@'//a' and xpath@\"//b[@x='1']\"", "(//a)[(//b[@x='1'])]", "new String[]{}, \"click\"" },
            { "?? xpath@\"//a\" and xpath@\"//b\" text =\"x\"", "(//a)[(//b)]", "evaluate(\"text\"), false, evaluate(\"x\")" },
            { "type \"v\" xpath@\"//a\" or xpath@\"//b\"", "//a | (//b)[not(//a)]", "new String[]{}, \"type\", null, evaluate(\"v\")" },
        };
        for (String[] c : cases) assertThat(gen(c[0])).as(c[0]).contains(lit(c[1])).contains(c[2]);
        assertThat(XpathLocator.joinLocators("click xpath@\"//a\" or id@\"b\"")).isEqualTo("click xpath@\"//a\" or id@\"b\"");   // xpath only
        assertThat(XpathLocator.joinLocators("exec @print(\"x\")")).isEqualTo("exec @print(\"x\")");
        assertThat(XpathLocator.forBrowser("//a and //b and //c")).isEqualTo("(//a)[(//b) and (//c)]");
    }

    @Test
    void wrongSpellingsAreParseErrorsNotSilentSteps() {
        String[][] bad = {
            { "??- xpath@//a or //b click", "Quote an xpath@ locator" },
            { "click xpath@//a and //b", "Quote an xpath@ locator" },
            { "??+ xpath@//a | //b type \"x\"", "Quote an xpath@ locator" },
            { "click xpath@\"//a or .//b\"", "not an absolute location path" },
            { "click xpath@\"//a and b\"", "not an absolute location path" },
            { "click xpath@\"//a or \"", "nothing on one side" },
            { "click xpath@\"and //b\"", "nothing on one side" },
            { "click xpath@\"(//a or .//b)[2]\"", "not an absolute location path" },
            { "click xpath@\"//a or count(//b)\"", "not an absolute location path" },
            { "? xpath@\"//a or .//b\" & id@\"q\"", "not an absolute location path" },
        };
        for (String[] b : bad) {
            assertThatThrownBy(() -> parse(b[0])).as(b[0]).isInstanceOf(GatfSelCodeParseError.class)
                    .satisfies(e -> assertThat(String.valueOf(((GatfSelCodeParseError) e).getDetails()[3])).as(b[0]).contains(b[1]));
        }
    }
}
