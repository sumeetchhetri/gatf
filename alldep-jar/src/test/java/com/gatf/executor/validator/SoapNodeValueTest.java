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
package com.gatf.executor.validator;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;

import org.junit.jupiter.api.Test;
import org.w3c.dom.Document;

/** Δ238 (SpotBugs RE_BAD_SYNTAX_FOR_REGULAR_EXPRESSION): getNodeValue no longer throws a regex error on "/[". */
class SoapNodeValueTest {

    static final String XML = "<Envelope><Body><getResp><item>a</item><item>b</item></getResp></Body></Envelope>";

    private static Object doc() throws Exception {
        Document d = com.gatf.xml.SafeXml.documentBuilderFactory().newDocumentBuilder()
            .parse(new ByteArrayInputStream(XML.getBytes(StandardCharsets.UTF_8)));
        return d;
    }

    @Test
    void readsAPlainPath() throws Exception {
        assertEquals("a", new SOAPResponseValidator().getNodeValue(doc(), "Envelope.Body.getResp.item"));
        assertEquals("b", new SOAPResponseValidator().getNodeValue(doc(), "Envelope.Body.getResp.item[2]"));
    }

    @Test
    void aBracketAfterADotStillYieldsNoValueButNoRegexError() throws Exception {
        // "item.[2]" puts "/[" in the expression: before Δ238 the replaceAll threw PatternSyntaxException (swallowed)
        assertNull(new SOAPResponseValidator().getNodeValue(doc(), "Envelope.Body.getResp.item.[2]"));
    }
}
