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

import java.util.List;

import javax.xml.xpath.XPathExpressionException;
import javax.xml.xpath.XPathFactory;

/**
 * Δ163n (bug 3): an xpath locator that is not valid XPath 1.0 SYNTAX is a parse error on its .sel line again (the
 * throwError in FindCommand had been commented out, leaving a stdout warning, so the editor showed no X for it).
 * Conservative, so a script that runs today keeps running:
 * <ul>
 * <li>templated xpaths ({@code $v{x}}, Velocity {@code ${x}}, {@code @{x}}) are not checked: they only become XPath at run time;</li>
 * <li>an unknown function ("Could not find function") stays a warning: JAXP knows only the XPath 1.0 core library;</li>
 * <li>XPath 2.0-style doubled quotes in a literal ({@code 'it''s'}) stay a warning too.</li>
 * </ul>
 */
public final class XpathCheck {

    private XpathCheck() {
    }

    /** The reason {@code xpath} is not valid XPath 1.0 syntax, or null (valid, templated, or only an unknown function). */
    public static String syntaxError(XPathFactory factory, String xpath) {
        if (xpath == null || xpath.indexOf('$') != -1 || xpath.contains("@{")) return null;
        XPathFactory f = factory != null ? factory : XPathFactory.newInstance();
        // seleasy writes the selector into a Java string literal as-is, so \" and \' reach the browser as " and '
        String xp = xpath.replace("\\\"", "\"").replace("\\'", "'");
        try {
            compile(f, xp);
            return null;
        } catch (XPathExpressionException e) {
            String m = reason(e);
            if (m.contains("Could not find function")) return null;
            // loop placeholders (xpath@"ddd-@index") are substituted at run time: if the xpath is valid once every @name
            // is a value, it is templated, not wrong
            // ... and XPath 2.0-style doubled quotes ('it''s') are left to the browser, as before
            try {
                compile(f, xp.replaceAll("@[A-Za-z_][\\w.]*", "1").replace("''", "").replace("\"\"", ""));
                return null;
            } catch (XPathExpressionException still) {
                return "Invalid xpath expression " + xpath + ": " + m;
            }
        }
    }

    static final String UNION_OPERANDS = "Operands for a union must be node-sets";

    /**
     * Δ244b: the JDK refuses an XPath with more than 10 parenthesised groups or 100 operators (JAXP0801, a guard
     * against hostile input, not an XPath rule); a rewritten {@code A or B or C} locator can exceed it. Browsers have
     * no such limit, so the syntax check retries with the guards off.
     */
    static final XPathFactory LENIENT = lenient();

    private static XPathFactory lenient() {
        XPathFactory f = XPathFactory.newInstance();
        for (String p : new String[] { "jdk.xml.xpathExprGrpLimit", "jdk.xml.xpathExprOpLimit", "jdk.xml.xpathTotalOpLimit" }) {
            try {
                f.setProperty(p, "0");
            } catch (RuntimeException e) {
                // an XPath engine without these properties has no such limits either
            }
        }
        return f;
    }

    /**
     * Δ244b (E2): compiles {@code xp} with the JDK's XPath engine, which refuses a filter expression ({@code (//a)[2]})
     * as a {@code |} operand anywhere but first ("Operands for a union must be node-sets"); browsers accept it. On that
     * message the expression is split at its top-level {@code |} and accepted when every operand compiles on its own;
     * a union nested in a predicate or group (as in a rewritten {@code or} / {@code and} locator) is checked with each
     * {@code |} read as {@code or}, which has the same grammar without the node-set rule.
     *
     * @throws XPathExpressionException the JDK's own error, when the expression is not valid XPath 1.0 syntax
     */
    public static void compile(XPathFactory f, String xp) throws XPathExpressionException {
        try {
            f.newXPath().compile(xp);
        } catch (XPathExpressionException e) {
            if (reason(e).contains("JAXP080") && f != LENIENT) {   // a JDK size guard (groups / operators), not a syntax error
                compile(LENIENT, xp);
                return;
            }
            if (!reason(e).contains(UNION_OPERANDS)) throw e;
            List<String> ops = XpathLocator.unionOperands(xp);
            try {
                if (ops.size() > 1) {
                    for (String op : ops) {
                        if (op.trim().isEmpty()) throw e;
                        compile(f, op);
                    }
                } else {
                    f.newXPath().compile(XpathLocator.unionsAsOr(xp));
                }
            } catch (XPathExpressionException operand) {
                throw reason(operand).contains(UNION_OPERANDS) ? e : operand;
            }
        }
    }

    static String reason(Throwable e) {
        Throwable t = e;
        String m = null;
        while (t != null && m == null) {
            m = t.getMessage();
            t = t.getCause();
        }
        if (m == null) return "syntax error";
        int i = m.indexOf("TransformerException: ");
        return i == -1 ? m : m.substring(i + "TransformerException: ".length());
    }
}
