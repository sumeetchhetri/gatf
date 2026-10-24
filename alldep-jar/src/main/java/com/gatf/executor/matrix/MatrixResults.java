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
package com.gatf.executor.matrix;

import java.io.File;
import java.io.IOException;
import java.io.StringWriter;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import javax.xml.XMLConstants;
import javax.xml.transform.OutputKeys;
import javax.xml.transform.Transformer;
import javax.xml.transform.TransformerFactory;
import javax.xml.transform.dom.DOMSource;
import javax.xml.transform.stream.StreamResult;

import org.w3c.dom.Document;
import org.w3c.dom.Element;
import org.w3c.dom.Node;
import org.w3c.dom.NodeList;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import com.gatf.secret.Redactor;

/**
 * Δ175: tags one row's out dir after its child run, so the row's reports describe themselves and any later
 * {@code gatf merge-reports} (of a sharded matrix run) keeps rows apart.
 * <ul>
 * <li>{@code gatf-results.json}: every test record gets {@code matrixRow} (the stable row id), and {@code profile},
 *     {@code browser}, {@code axes} (Δ218: named axis → value), {@code row} for the axes the matrix has (what {@code gatf docs} reads as the run variant); the
 *     summary gets {@code matrixRow}, {@code matrixLabel} and the child's {@code exitCode}.</li>
 * <li>{@code gatf-junit.xml}: each suite is renamed {@code [<label>] <suite>} and carries a {@code gatf.matrix.row}
 *     property, so CI tools list rows separately.</li>
 * <li>A row whose child wrote no results (it crashed, or the config failed for that profile) gets a results file with
 *     one failed record that says so, so the row is never silently missing.</li>
 * </ul>
 * Data values are never written; text goes through {@link Redactor#mask}. File-in/file-out; Jackson + JDK XML.
 */
public final class MatrixResults {

    public static final String RESULTS = "gatf-results.json", JUNIT = "gatf-junit.xml";
    private static final ObjectMapper OM = new ObjectMapper().enable(SerializationFeature.INDENT_OUTPUT);

    private MatrixResults() {}

    /** Tags (or creates) the row's reports in {@code rowDir}. Returns true when the child wrote its own results. */
    @SuppressWarnings("unchecked")
    public static boolean tag(File rowDir, MatrixRow r, int exitCode, long wallMs) throws IOException {
        Files.createDirectories(rowDir.toPath());
        File res = new File(rowDir, RESULTS);
        boolean own = res.isFile();
        Map<String, Object> root;
        if (own) {
            try {
                root = OM.readValue(res, Map.class);
            } catch (IOException e) {
                own = false;
                root = null;
            }
        } else {
            root = null;
        }
        if (root == null) root = synthetic(r, exitCode, wallMs);
        Object s = root.get("summary");
        Map<String, Object> summary = s instanceof Map ? (Map<String, Object>) s : new LinkedHashMap<String, Object>();
        summary.put("matrixRow", r.id);
        summary.put("matrixLabel", Redactor.mask(r.label));
        summary.put("exitCode", exitCode);
        root.put("summary", summary);
        Object tl = root.get("tests");
        if (tl instanceof List) {
            for (Object o : (List<?>) tl) if (o instanceof Map) fields((Map<String, Object>) o, r);
        }
        OM.writeValue(res, root);
        File j = new File(rowDir, JUNIT);
        if (!own) {
            // the row's failed record in JUnit too (replacing a half-written file), so the XML and the JSON agree
            Files.write(j.toPath(), syntheticJunit(r, exitCode, wallMs).getBytes(StandardCharsets.UTF_8));
        }
        if (j.isFile()) {
            try {
                Files.write(j.toPath(), junit(j, r).getBytes(StandardCharsets.UTF_8));
            } catch (Exception e) {
                // a JUnit file the child left half-written stays as it is: the JSON is the source of truth
                System.err.println("[gatf] matrix row " + r.id + ": could not tag " + JUNIT + ": " + e);
            }
        }
        return own;
    }

    /** The matrix fields of one test record. */
    static void fields(Map<String, Object> t, MatrixRow r) {
        t.put("matrixRow", r.id);
        if (r.profile != null) t.put("profile", r.profile);
        if (r.browser != null) t.put("browser", r.browser);
        if (!r.axes.isEmpty()) t.put("axes", new LinkedHashMap<String, Object>(r.axes));   // Δ218: named axes
        if (r.dataKey != null) t.put("row", Redactor.mask(r.dataKey));
    }

    /** The results of a row whose child wrote none: one failed record. */
    static Map<String, Object> synthetic(MatrixRow r, int exitCode, long wallMs) {
        Map<String, Object> t = new LinkedHashMap<String, Object>();
        t.put("suite", "matrix");
        t.put("name", "matrix row " + r.id);
        t.put("title", "matrix row " + Redactor.mask(r.label));
        t.put("status", "failed");
        t.put("attempts", 1);
        t.put("durationMs", wallMs);
        t.put("error", "the row's run wrote no results (exit code " + exitCode + "); see " + r.dirName() + "/ and the run log");
        t.put("softFailures", 0);
        t.put("tags", new ArrayList<Object>());
        t.put("attachments", new ArrayList<Object>());
        Map<String, Object> summary = new LinkedHashMap<String, Object>();
        summary.put("total", 1);
        summary.put("passed", 0);
        summary.put("failed", 1);
        summary.put("flaky", 0);
        summary.put("skipped", 0);
        summary.put("softFailures", 0);
        summary.put("durationMs", wallMs);
        summary.put("workers", 1);
        summary.put("shard", null);
        if (r.profile != null) summary.put("env", r.profile);
        List<Object> tests = new ArrayList<Object>();
        tests.add(t);
        Map<String, Object> root = new LinkedHashMap<String, Object>();
        root.put("summary", summary);
        root.put("tests", tests);
        return root;
    }

    static String syntheticJunit(MatrixRow r, int exitCode, long wallMs) {
        String sec = String.format(java.util.Locale.ROOT, "%.3f", wallMs / 1000.0);
        String msg = "the row's run wrote no results (exit code " + exitCode + ")";
        return "<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n<testsuites name=\"gatf\" tests=\"1\" failures=\"1\" skipped=\"0\" time=\"" + sec + "\">\n"
                + "  <testsuite name=\"matrix\" tests=\"1\" failures=\"1\" skipped=\"0\" time=\"" + sec + "\">\n"
                + "    <testcase name=\"matrix row " + r.id + "\" classname=\"matrix\" time=\"" + sec + "\">\n"
                + "      <failure message=\"" + msg + "\">" + msg + "</failure>\n    </testcase>\n  </testsuite>\n</testsuites>\n";
    }

    static String junit(File f, MatrixRow r) throws Exception {
        Document d = com.gatf.xml.SafeXml.documentBuilder(false).parse(f);
        NodeList ss = d.getElementsByTagName("testsuite");
        String label = Redactor.mask(r.label);
        for (int i = 0; i < ss.getLength(); i++) {
            Element s = (Element) ss.item(i);
            s.setAttribute("name", "[" + label + "] " + s.getAttribute("name"));
            Element props = null;
            for (Node c = s.getFirstChild(); c != null; c = c.getNextSibling()) {
                if (c instanceof Element && "properties".equals(c.getNodeName())) { props = (Element) c; break; }
            }
            if (props == null) {
                props = d.createElement("properties");
                s.insertBefore(props, s.getFirstChild());
            }
            Element p = d.createElement("property");
            p.setAttribute("name", "gatf.matrix.row");
            p.setAttribute("value", r.id);
            props.appendChild(p);
        }
        // the JDK's own transformer: with Saxon 9.1 on the classpath newInstance() returns Saxon, whose setAttribute
        // rejects ACCESS_EXTERNAL_* (and whose DOMSource needs saxon-dom), so the tagging silently did nothing
        TransformerFactory tf = TransformerFactory.newDefaultInstance();
        tf.setAttribute(XMLConstants.ACCESS_EXTERNAL_DTD, "");
        tf.setAttribute(XMLConstants.ACCESS_EXTERNAL_STYLESHEET, "");
        Transformer tr = tf.newTransformer();
        tr.setOutputProperty(OutputKeys.INDENT, "yes");
        tr.setOutputProperty(OutputKeys.ENCODING, "UTF-8");
        StringWriter w = new StringWriter();
        tr.transform(new DOMSource(d), new StreamResult(w));
        return w.toString();
    }
}
