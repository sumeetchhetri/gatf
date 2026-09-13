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

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.w3c.dom.Document;

import com.gatf.executor.report.TestCaseReport;
import com.gatf.selenium.plugins.XmlPlugin;
import com.gatf.xml.SafeXml;

/**
 * Δ188: XML from the system under test (response bodies, SOAP replies) must not read local files or expand entities
 * without bound. Each case is a real payload against the real parse path.
 */
class XxeHardeningTest {

    @TempDir Path dir;

    String fileXxe() throws Exception {
        Path secret = dir.resolve("secret.txt");
        Files.writeString(secret, "TOP-SECRET-LINE");
        return "<?xml version=\"1.0\"?><!DOCTYPE r [<!ENTITY x SYSTEM \"" + secret.toUri() + "\">]><r><v>&x;</v></r>";
    }

    static final String BILLION_LAUGHS = "<?xml version=\"1.0\"?><!DOCTYPE lolz [<!ENTITY lol \"lol\">"
            + "<!ENTITY lol1 \"&lol;&lol;&lol;&lol;&lol;&lol;&lol;&lol;&lol;&lol;\">"
            + "<!ENTITY lol2 \"&lol1;&lol1;&lol1;&lol1;&lol1;&lol1;&lol1;&lol1;&lol1;&lol1;\">"
            + "<!ENTITY lol3 \"&lol2;&lol2;&lol2;&lol2;&lol2;&lol2;&lol2;&lol2;&lol2;&lol2;\">"
            + "<!ENTITY lol4 \"&lol3;&lol3;&lol3;&lol3;&lol3;&lol3;&lol3;&lol3;&lol3;&lol3;\">"
            + "<!ENTITY lol5 \"&lol4;&lol4;&lol4;&lol4;&lol4;&lol4;&lol4;&lol4;&lol4;&lol4;\">"
            + "<!ENTITY lol6 \"&lol5;&lol5;&lol5;&lol5;&lol5;&lol5;&lol5;&lol5;&lol5;&lol5;\">"
            + "<!ENTITY lol7 \"&lol6;&lol6;&lol6;&lol6;&lol6;&lol6;&lol6;&lol6;&lol6;&lol6;\">"
            + "<!ENTITY lol8 \"&lol7;&lol7;&lol7;&lol7;&lol7;&lol7;&lol7;&lol7;&lol7;&lol7;\">"
            + "<!ENTITY lol9 \"&lol8;&lol8;&lol8;&lol8;&lol8;&lol8;&lol8;&lol8;&lol8;&lol8;\">]><lolz>&lol9;</lolz>";

    static TestCaseReport report(String body) {
        TestCaseReport r = new TestCaseReport();
        r.setResponseContent(body);
        return r;
    }

    /** Parsed text of the document, or the exception message: either way the secret must not appear. */
    static String outcome(ThrowingSupplier<Object> s) {
        try {
            Object o = s.get();
            return o instanceof Document ? ((Document) o).getDocumentElement().getTextContent() : String.valueOf(o);
        } catch (Throwable t) {
            return "refused: " + t;
        }
    }

    interface ThrowingSupplier<T> {
        T get() throws Exception;
    }

    @Test
    void xmlResponseValidatorDoesNotReadLocalFiles() throws Exception {
        String xxe = fileXxe();
        String out = outcome(() -> new XMLResponseValidator().getInternalObject(report(xxe)));
        assertThat(out).doesNotContain("TOP-SECRET-LINE");
    }

    @Test
    void soapResponseValidatorDoesNotReadLocalFiles() throws Exception {
        String xxe = fileXxe();
        String out = outcome(() -> new SOAPResponseValidator().getInternalObject(report(xxe)));
        assertThat(out).doesNotContain("TOP-SECRET-LINE");
    }

    @Test
    void xmlPathStepDoesNotReadLocalFiles() throws Exception {
        String xxe = fileXxe();
        String out = outcome(() -> XmlPlugin.path(new Object[] {"/r/v", xxe, null, null, null}));
        assertThat(out).doesNotContain("TOP-SECRET-LINE");
    }

    @Test
    void billionLaughsIsBounded() {
        assertThatThrownBy(() -> new XMLResponseValidator().getInternalObject(report(BILLION_LAUGHS)))
                .hasMessageContaining("entity");
    }

    @Test
    void externalDtdIsNotFetched() throws Exception {
        Path dtd = dir.resolve("ext.dtd");
        Files.writeString(dtd, "<!ENTITY leak \"FROM-EXTERNAL-DTD\">");
        String xml = "<?xml version=\"1.0\"?><!DOCTYPE r SYSTEM \"" + dtd.toUri() + "\"><r>x</r>";
        String out = outcome(() -> SafeXml.documentBuilder(false).parse(new ByteArrayInputStream(xml.getBytes(StandardCharsets.UTF_8))));
        assertThat(out).doesNotContain("FROM-EXTERNAL-DTD");
    }

    @Test
    void ordinaryAndInternalDoctypeDocumentsStillParse() throws Exception {
        Document a = (Document) new XMLResponseValidator().getInternalObject(report("<a><b>1</b></a>"));
        assertThat(a.getDocumentElement().getTextContent()).isEqualTo("1");
        String internal = "<?xml version=\"1.0\"?><!DOCTYPE a [<!ENTITY n \"two\">]><a>&n;</a>";
        Document d = (Document) new XMLResponseValidator().getInternalObject(report(internal));
        assertThat(d.getDocumentElement().getTextContent()).isEqualTo("two");
        String soap = "<soap:Envelope xmlns:soap=\"http://schemas.xmlsoap.org/soap/envelope/\"><soap:Body><r>ok</r></soap:Body></soap:Envelope>";
        Document s = (Document) new SOAPResponseValidator().getInternalObject(report(soap));
        assertThat(s.getDocumentElement().getTextContent()).isEqualTo("ok");
    }
}
