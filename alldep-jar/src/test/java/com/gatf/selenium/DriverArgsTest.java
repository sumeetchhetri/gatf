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
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Random;

import org.junit.jupiter.api.Test;

/** Δ233: the quote-aware driver-arguments tokenizer. */
class DriverArgsTest {

    @Test
    void quotedValueIsOneSwitch() {
        // the card's accept line: --a --b="x y" -> two switches
        assertEquals(Arrays.asList("--a", "--b=x y"), DriverArgs.split("--a --b=\"x y\""));
        assertEquals(Arrays.asList("--a", "--b=x y"), DriverArgs.split("  --a\t\n --b='x y'  "));
        assertEquals(Collections.singletonList("--user-agent=GATF 233 agent"), DriverArgs.split("\"--user-agent=GATF 233 agent\""));
    }

    @Test
    void plainArgumentsSplitLikeWhitespace() {
        String s = " --headless=new  --window-size=1280,800 --ignore-certificate-errors ";
        assertEquals(Arrays.asList(s.trim().split("\\s+")), DriverArgs.split(s));
        assertTrue(DriverArgs.splitsLikeWhitespace(s));
        assertTrue(DriverArgs.splitsLikeWhitespace(null));
        assertFalse(DriverArgs.splitsLikeWhitespace("--b='x'"));
        assertFalse(DriverArgs.splitsLikeWhitespace("--b=\"x y\""));
        assertTrue(DriverArgs.split(null).isEmpty());
        assertTrue(DriverArgs.split("   ").isEmpty());
    }

    @Test
    void backslashesAndEscapes() {
        // Windows paths keep their backslashes, quoted or not
        assertEquals(Collections.singletonList("--user-data-dir=C:\\Users\\me\\x"), DriverArgs.split("--user-data-dir=C:\\Users\\me\\x"));
        assertEquals(Collections.singletonList("--user-data-dir=C:\\My Dir\\"), DriverArgs.split("'--user-data-dir=C:\\My Dir\\'"));
        assertEquals(Collections.singletonList("--x=a\"b"), DriverArgs.split("\"--x=a\\\"b\""));
        assertEquals(Collections.singletonList("--x=it's"), DriverArgs.split("--x=it\\'s"));
        assertEquals(Collections.singletonList("--x=say \"hi\""), DriverArgs.split("'--x=say \"hi\"'"));
    }

    @Test
    void emptyAndUnterminatedQuotes() {
        assertEquals(Arrays.asList("--a", "", "--b"), DriverArgs.split("--a \"\" --b"));
        // an unterminated quote is a literal character (the old whitespace split)
        assertEquals(Arrays.asList("--a", "--b=\"x", "y"), DriverArgs.split("--a --b=\"x y"));
        assertEquals(Collections.singletonList("a''b"), DriverArgs.split("a''b"));
    }

    @Test
    void quoteFreeConfigsWithApostrophesSplitAsBefore() {
        // verifier round 1 (MAJOR): Bob's opened a quote that swallowed --headless=new
        String s = "--lang=en --user-agent=Bob's --headless=new";
        assertEquals(Arrays.asList("--lang=en", "--user-agent=Bob's", "--headless=new"), DriverArgs.split(s));
        assertTrue(DriverArgs.splitsLikeWhitespace(s));
        assertTrue(DriverArgs.splitsLikeWhitespace("--a=it's --b=it's"));
        assertTrue(DriverArgs.splitsLikeWhitespace("--title=say\"hi\" --x"));
    }

    @Test
    void doubleQuotesFollowTheWindowsArgvRule() {
        // verifier round 1 (MAJOR): a quoted path ending in a backslash could not be written
        assertEquals(Arrays.asList("--p=C:\\dir\\", "--q"), DriverArgs.split("--p=\"C:\\dir\\\\\" --q"));
        assertEquals(Collections.singletonList("--load-extension=C:\\e x\\"), DriverArgs.split("--load-extension=\"C:\\e x\\\\\""));
        assertEquals(Collections.singletonList("--d=\\\\srv\\share x"), DriverArgs.split("--d=\"\\\\srv\\share x\""));   // UNC kept
        assertEquals(Collections.singletonList("a\\\"b"), DriverArgs.split("\"a\\\\\\\"b\""));   // 3 backslashes + quote: \ and "
    }

    @Test
    void joinRoundTrips() {
        List<String> l = Arrays.asList("--a", "--b=x y", "", "it's", "C:\\dir\\", "q\"uote", "x' \"y\\", "\\'", "tab\there");
        assertEquals(l, DriverArgs.split(DriverArgs.join(l)));
        assertEquals("--a --b", DriverArgs.join(Arrays.asList("--a", "--b")));   // plain switches are not quoted
        Random r = new Random(233);
        String alphabet = "ab -=\"'\\\t";
        for (int n = 0; n < 5000; n++) {
            List<String> t = new ArrayList<String>();
            for (int k = r.nextInt(4); k >= 0; k--) {
                StringBuilder s = new StringBuilder();
                for (int c = r.nextInt(6); c > 0; c--) s.append(alphabet.charAt(r.nextInt(alphabet.length())));
                t.add(s.toString());
            }
            assertEquals(t, DriverArgs.split(DriverArgs.join(t)), "join " + t);
        }
    }

    @Test
    void managedSwitchesComeOnceAtTheEnd() {
        assertEquals(Arrays.asList("--a", "--b=x y", "--ignore-certificate-errors", "--remote-allow-origins=*"),
                DriverArgs.withManaged("--ignore-certificate-errors --a --b=\"x y\"", "--ignore-certificate-errors", "--remote-allow-origins=*"));
        assertEquals(Arrays.asList("--m"), DriverArgs.withManaged(null, "--m"));
        assertEquals(Arrays.asList("--a", "--a"), DriverArgs.withManaged("--a '' --a"));   // as Command.withManagedArgs: duplicates kept, empties dropped
    }
}
