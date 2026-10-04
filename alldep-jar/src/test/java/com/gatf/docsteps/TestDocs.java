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
import java.io.UncheckedIOException;
import java.net.ServerSocket;
import java.nio.file.Files;
import java.nio.file.Path;

import org.apache.pdfbox.cos.COSName;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDPage;
import org.apache.pdfbox.pdmodel.PDPageContentStream;
import org.apache.pdfbox.pdmodel.PDResources;
import org.apache.pdfbox.pdmodel.common.PDRectangle;
import org.apache.pdfbox.pdmodel.font.PDType1Font;
import org.apache.pdfbox.pdmodel.interactive.annotation.PDAnnotationWidget;
import org.apache.pdfbox.pdmodel.interactive.form.PDAcroForm;
import org.apache.pdfbox.pdmodel.interactive.form.PDTextField;

/** Δ194 test fixtures: PDFs drawn with PDFBox (a ruled invoice table, a fill-in form) and free ports. */
public final class TestDocs {

    private TestDocs() {}

    public static final String[][] INVOICE = {
        {"Item", "Qty", "Amount"},
        {"Widget", "2", "40.00"},
        {"Gadget", "1", "75.50"},
        {"Service fee", "1", "5.00"},
    };

    /** A one-page invoice: a title line and a ruled 3-column table (tabula needs the rulings). */
    public static Path invoicePdf(Path file) {
        try (PDDocument doc = new PDDocument()) {
            PDPage page = new PDPage(PDRectangle.A4);
            doc.addPage(page);
            float x0 = 60, y0 = 700, cw = 150, rh = 24;
            try (PDPageContentStream cs = new PDPageContentStream(doc, page)) {
                text(cs, 60, 760, 16, "Invoice 42");
                int rows = INVOICE.length, cols = INVOICE[0].length;
                cs.setLineWidth(1f);
                for (int r = 0; r <= rows; r++) {
                    cs.moveTo(x0, y0 - r * rh);
                    cs.lineTo(x0 + cols * cw, y0 - r * rh);
                }
                for (int c = 0; c <= cols; c++) {
                    cs.moveTo(x0 + c * cw, y0);
                    cs.lineTo(x0 + c * cw, y0 - rows * rh);
                }
                cs.stroke();
                for (int r = 0; r < rows; r++) {
                    for (int c = 0; c < cols; c++) text(cs, x0 + c * cw + 6, y0 - r * rh - 16, 11, INVOICE[r][c]);
                }
            }
            Files.createDirectories(file.getParent());
            doc.save(file.toFile());
            return file;
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    /** Two pages of plain text ("page one …", "page two …"). */
    public static Path twoPagePdf(Path file) {
        try (PDDocument doc = new PDDocument()) {
            for (String t : new String[] {"Page one says hello", "Page two says goodbye"}) {
                PDPage page = new PDPage(PDRectangle.A4);
                doc.addPage(page);
                try (PDPageContentStream cs = new PDPageContentStream(doc, page)) {
                    text(cs, 60, 760, 12, t);
                }
            }
            Files.createDirectories(file.getParent());
            doc.save(file.toFile());
            return file;
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    /** A form with two text fields: claimant = "Jane Doe", policy_number = "P-778". */
    public static Path formPdf(Path file) {
        try (PDDocument doc = new PDDocument()) {
            PDPage page = new PDPage(PDRectangle.A4);
            doc.addPage(page);
            PDAcroForm acro = new PDAcroForm(doc);
            doc.getDocumentCatalog().setAcroForm(acro);
            PDResources res = new PDResources();
            res.put(COSName.getPDFName("Helv"), PDType1Font.HELVETICA);
            acro.setDefaultResources(res);
            acro.setDefaultAppearance("/Helv 0 Tf 0 g");
            field(acro, page, "claimant", 700, "Jane Doe");
            field(acro, page, "policy_number", 660, "P-778");
            Files.createDirectories(file.getParent());
            doc.save(file.toFile());
            return file;
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    private static void field(PDAcroForm acro, PDPage page, String name, float y, String value) throws IOException {
        PDTextField tf = new PDTextField(acro);
        tf.setPartialName(name);
        tf.setDefaultAppearance("/Helv 12 Tf 0 g");
        acro.getFields().add(tf);
        PDAnnotationWidget w = tf.getWidgets().get(0);
        w.setRectangle(new PDRectangle(60, y, 200, 20));
        w.setPage(page);
        page.getAnnotations().add(w);
        tf.setValue(value);
    }

    private static void text(PDPageContentStream cs, float x, float y, float size, String t) throws IOException {
        cs.beginText();
        cs.setFont(PDType1Font.HELVETICA, size);
        cs.newLineAtOffset(x, y);
        cs.showText(t);
        cs.endText();
    }

    public static int freePort() {
        try (ServerSocket s = new ServerSocket(0)) {
            s.setReuseAddress(true);
            return s.getLocalPort();
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }
}
