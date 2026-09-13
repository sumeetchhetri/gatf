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
package com.gatf.xml;

import javax.xml.XMLConstants;
import javax.xml.parsers.DocumentBuilder;
import javax.xml.parsers.DocumentBuilderFactory;
import javax.xml.parsers.ParserConfigurationException;

/**
 * Δ188: XML parsing that is safe on untrusted input (HTTP response bodies, SOAP replies, data files, coordinator
 * messages). External entities, external DTDs and XInclude are off, and secure processing caps entity expansion
 * (billion laughs). A {@code DOCTYPE} with only internal content still parses, so existing documents keep working;
 * an entity that points outside the document fails the parse instead of being read.
 *
 * <p>Always the JDK's built-in parser ({@code newDefaultInstance}). Use {@link #documentBuilderFactory()} wherever {@code DocumentBuilderFactory.newInstance()} would parse
 * anything that did not come from GATF's own jar.
 */
public final class SafeXml {

    private SafeXml() {
    }

    public static DocumentBuilderFactory documentBuilderFactory() {
        // The JDK's own parser, not whatever newInstance() finds on the classpath: soapui brings an old Xerces that
        // ignores ACCESS_EXTERNAL_* and does not bound entity expansion.
        DocumentBuilderFactory f = DocumentBuilderFactory.newDefaultInstance();
        try {
            f.setFeature(XMLConstants.FEATURE_SECURE_PROCESSING, true);
            f.setFeature("http://xml.org/sax/features/external-general-entities", false);
            f.setFeature("http://xml.org/sax/features/external-parameter-entities", false);
            f.setFeature("http://apache.org/xml/features/nonvalidating/load-external-dtd", false);
        } catch (ParserConfigurationException e) {
            // every feature above is supported by the JDK's built-in parser; a replacement parser that lacks one
            // must not silently parse unsafely
            throw new IllegalStateException("XML parser does not support the XXE hardening features: " + f.getClass().getName(), e);
        }
        f.setAttribute(XMLConstants.ACCESS_EXTERNAL_DTD, "");
        f.setAttribute(XMLConstants.ACCESS_EXTERNAL_SCHEMA, "");
        f.setXIncludeAware(false);
        // entity references stay expanded (internal entities keep working for XPath); external ones are off above
        return f;
    }

    /** {@link #documentBuilderFactory()} with namespace awareness as given. */
    public static DocumentBuilder documentBuilder(boolean namespaceAware) throws ParserConfigurationException {
        DocumentBuilderFactory f = documentBuilderFactory();
        f.setNamespaceAware(namespaceAware);
        return f.newDocumentBuilder();
    }
}
