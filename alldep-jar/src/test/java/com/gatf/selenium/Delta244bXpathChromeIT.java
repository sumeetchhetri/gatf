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

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import javax.xml.xpath.XPathFactory;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.openqa.selenium.JavascriptExecutor;
import org.openqa.selenium.WebDriver;
import org.openqa.selenium.WebElement;
import org.openqa.selenium.chrome.ChromeDriver;
import org.openqa.selenium.chrome.ChromeOptions;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.gatf.ai.heal.Healer;
import com.gatf.ai.heal.TraceFailure;

/**
 * Δ244b, on a real local Chrome: the locators the testers wrote go through GATF's own save check
 * ({@link XpathCheck#compile}) and then GATF's own runtime finder ({@code SeleniumTest.getElements}), which rewrites
 * or / and for the browser. Also: a non-node-set XPath fails at once with the one-line {@link XpathLocator.InvalidXpath},
 * and a heal proposal made from the page Chrome rendered finds the right element in that same page.
 * Runs when a chromedriver is on the PATH (or {@code webdriver.chrome.driver} is set).
 */
class Delta244bXpathChromeIT {

    static WebDriver d;

    @BeforeAll
    static void open() {
        assumeTrue(LocalChromeLaunchIT.chromedriver(), "no chromedriver on the PATH");
        ChromeOptions o = new ChromeOptions();
        o.addArguments("--headless=new", "--no-sandbox", "--disable-gpu");
        SeleniumTest.applyChromeBinary(o, LocalChromeBinary.configured());
        d = new ChromeDriver(LocalChromeLaunchIT.service(), o);
    }

    @AfterAll
    static void close() {
        if (d != null) d.quit();
    }

    static void page(String body) {
        d.get("about:blank");
        ((JavascriptExecutor) d).executeScript("document.body.innerHTML = arguments[0]", body);
    }

    /** Saved like a .sel line (the server's save check), then found by GATF in Chrome: the ids, in document order. */
    static String find(String xpath) throws Exception {
        XpathCheck.compile(XPathFactory.newInstance(), xpath);   // throws if the save would be refused
        List<String> ids = new ArrayList<String>();
        for (WebElement e : SeleniumTest.getElements(d, d, "xpath@\"" + xpath + "\"", null)) ids.add(e.getAttribute("id"));
        return String.join(",", ids);
    }

    static final String SPO2 = "<div data-vitaltype='Spo2'><input id='s1'><input id='s2'></div>";
    static final String SPO2_UPPER = "<div data-vitaltype='SPO2'><input id='S1'><input id='S2'></div>";
    static final String AB = "<a id='a1'></a><a id='a2'></a><b id='b1'></b><b id='b2'></b>";

    @Test
    void theTestersUnionSavesAndFindsTheSecondInputForEitherSpelling() throws Exception {
        String u = "(//div[@data-vitaltype='Spo2']/.//input)[2] | (//div[@data-vitaltype='SPO2']/.//input)[2]";
        page(SPO2);
        assertEquals("s2", find(u));
        page(SPO2_UPPER);
        assertEquals("S2", find(u));
        page(AB);
        assertEquals("a2,b2", find("(//a)[2] | (//b)[2]"));
        assertEquals("a2,b1,b2", find("//b | (//a)[2]"));
    }

    @Test
    void orFallsBackAndAndIntersects() throws Exception {
        String or = "(//div[@data-vitaltype='Spo2']/.//input)[2] or (//div[@data-vitaltype='SPO2']/.//input)[2]";
        page(SPO2);
        assertEquals("s2", find(or));
        page(SPO2_UPPER);
        assertEquals("S2", find(or));
        page(SPO2 + SPO2_UPPER);
        assertEquals("s2", find(or), "both on the page: the first side wins");
        page(AB);
        assertEquals("a1,a2", find("//a or //b"));
        assertEquals("b2", find("(//a)[3] or (//b)[2]"));
        page("<i id='c1'></i>");
        assertEquals("c1", find("//a or //b or //i"));
        page("<p id='p1' class='x'></p><p id='p2' class='x' title='t'></p><p id='p3' title='t'></p>");
        assertEquals("p2", find("//p[@class='x'] and //p[@title='t']"));
        assertEquals("p2", find("(//p[@id='none'] or //p[@title='t']) and //p[@class='x']"));
        assertEquals("p1,p2", find("//p[@class='x' or @id='p9']"), "an or inside a predicate is plain XPath, untouched");
    }

    @Test
    void anExpressionThatIsNotANodeSetFailsAtOnceInOneLine() {
        page(AB);
        XpathLocator.InvalidXpath e = assertThrows(XpathLocator.InvalidXpath.class,
                () -> SeleniumTest.getElements(d, d, "xpath@\"count(//a)\"", null));
        assertEquals("Invalid XPath at line 4: count(//a): the expression is not a node set", e.at(4));
        XpathLocator.InvalidXpath r = assertThrows(XpathLocator.InvalidXpath.class,
                () -> SeleniumTest.getElements(d, d, "xpath@\"//a or .//b\"", null));
        assertTrue(r.getMessage().contains("not an absolute location path"), r.getMessage());
    }

    @Test
    void aHealProposalMadeFromChromesPageFindsTheRightElementThere() throws Exception {
        ObjectMapper om = new ObjectMapper();
        page("<div class=toolbar><input id=addServiceFilterBox placeholder='Filter services'><button id=addServiceBtn>Add service</button></div>");
        assertHealsTo(om, "??- xpath@\"//*[@id='addServiceFilter']\" click", "addServiceFilterBox");
        assertHealsTo(om, "??- xpath@\"//*[@id='addServiceFilter']\" type \"x\"", "addServiceFilterBox");
        page("<div data-vitaltype='Pulse'><label>Pulse</label><input id=p1><input id=p2></div>"
                + "<div data-vitaltype='SPO2'><label>SpO2</label><input id=v1><input id=v2></div>");
        assertHealsTo(om, "??- xpath@\"(//div[@data-vitaltype='Spo2']/.//input)[2]\" type \"9\"", "v2");
    }

    @SuppressWarnings("unchecked")
    static void assertHealsTo(ObjectMapper om, String step, String id) {
        Map<String, Object> r = new Healer(om).heal(step, null, 0, null, TraceFailure.of("Element not found", d.getPageSource(), null), null, null);
        assertEquals("proposed", r.get("status"), r.toString());
        List<Map<String, Object>> ps = (List<Map<String, Object>>) r.get("proposals");
        assertFalse(ps == null || ps.isEmpty(), r.toString());
        String loc = String.valueOf(ps.get(0).get("locator"));
        List<WebElement> hit = SeleniumTest.getElements(d, d, loc, null);
        assertEquals(1, hit.size(), loc);
        assertEquals(id, hit.get(0).getAttribute("id"), loc);
    }
}
