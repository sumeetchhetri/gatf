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
package com.gatf.docsteps;

import java.io.IOException;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.interactive.form.PDAcroForm;
import org.apache.pdfbox.pdmodel.interactive.form.PDField;
import org.apache.pdfbox.pdmodel.interactive.form.PDTerminalField;
import org.apache.pdfbox.text.PDFTextStripper;

import com.gatf.selenium.PdfTables;

/** Δ194: PDF text (PDFBox), tables ({@link PdfTables}, the extractor {@code printpdf … text} uses) and form fields. */
public final class PdfSteps {

    private PdfSteps() {}

    /** The text of the document, or of pages {@code from}..{@code to} (1-based, inclusive; 0 = no bound). */
    public static String text(Path file, int from, int to) throws IOException {
        try (PDDocument doc = load(file)) {
            PDFTextStripper st = new PDFTextStripper();
            int n = doc.getNumberOfPages();
            if (from > n) throw new IllegalArgumentException(file.getFileName() + " has " + n + " page" + (n == 1 ? "" : "s"));
            if (from > 0) st.setStartPage(from);
            if (to > 0) st.setEndPage(Math.min(to, n));
            return st.getText(doc);
        }
    }

    /**
     * Every table (each a list of rows, header → cell text), or only table {@code index} (0-based) when it is not
     * negative. {@code header}: each | first | none. Also writes {@code <file>.txt} / {@code <file>.json} (as
     * {@code printpdf … text} does).
     */
    public static Object tables(Path file, String header, int skip, int index) {
        return tables(null, file, header, skip, index);
    }

    /**
     * As {@link #tables(Path, String, int, int)}; with {@code projectDir} set, the {@code .txt} / {@code .json}
     * sidecars the extractor writes must also stay inside it (a sidecar that is a link leading out is refused).
     */
    public static Object tables(Path projectDir, Path file, String header, int skip, int index) {
        if (projectDir != null) {
            for (String ext : new String[] {".txt", ".json"}) {
                Path side = file.resolveSibling(file.getFileName() + ext);
                Path ok = ProjectFiles.resolve(projectDir, side.toString(), false);
                if (!ok.equals(side.toAbsolutePath().normalize()) || java.nio.file.Files.isSymbolicLink(side)) {
                    throw new IllegalArgumentException("'" + ProjectFiles.rel(projectDir, side) + "' is a link; pdf tables writes that file and will not follow it");
                }
            }
        }
        String h = header == null || header.isEmpty() ? "each" : header.toLowerCase(Locale.ROOT);
        int mode = "first".equals(h) ? 1 : "none".equals(h) ? 2 : 0;
        List<List<Map<String, String>>> all = PdfTables.tables(file.toString(), "|", mode, Math.max(skip, 0));
        if (index < 0) return all;
        if (index >= all.size()) {
            throw new IllegalArgumentException(file.getFileName() + " has " + all.size() + " table" + (all.size() == 1 ? "" : "s") + "; index " + index + " does not exist");
        }
        return all.get(index);
    }

    /** The AcroForm fields, fully qualified name → value as text, in document order (empty when there is no form). */
    public static Map<String, String> fields(Path file) throws IOException {
        Map<String, String> out = new LinkedHashMap<String, String>();
        try (PDDocument doc = load(file)) {
            PDAcroForm form = doc.getDocumentCatalog().getAcroForm();
            if (form == null) return out;
            for (PDField f : form.getFieldTree()) {
                if (f instanceof PDTerminalField) out.put(f.getFullyQualifiedName(), f.getValueAsString());
            }
        }
        return out;
    }

    private static PDDocument load(Path file) throws IOException {
        try {
            return PDDocument.load(file.toFile());
        } catch (org.apache.pdfbox.pdmodel.encryption.InvalidPasswordException e) {
            throw new IllegalArgumentException(file.getFileName() + " is password-protected");
        } catch (IOException e) {
            throw new IllegalArgumentException(file.getFileName() + " is not a readable PDF (" + e.getMessage() + ")");
        }
    }
}
