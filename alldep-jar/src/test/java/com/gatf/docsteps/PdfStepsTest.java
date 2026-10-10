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

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** Δ194: PDF text, tables (through PdfTables) and form fields — R1 on PDFs drawn with PDFBox. */
class PdfStepsTest {

    @TempDir
    Path tmp;

    @Test
    void textOfAllOrSomePages() throws Exception {
        Path f = TestDocs.twoPagePdf(tmp.resolve("two.pdf"));
        assertThat(PdfSteps.text(f, 0, 0)).contains("Page one says hello").contains("Page two says goodbye");
        assertThat(PdfSteps.text(f, 2, 2)).contains("Page two").doesNotContain("Page one");
        assertThat(PdfSteps.text(f, 1, 9)).contains("Page one").contains("Page two");
        assertThatThrownBy(() -> PdfSteps.text(f, 3, 3)).hasMessageContaining("has 2 pages");
    }

    @Test
    @SuppressWarnings("unchecked")
    void tablesKeepHeadersAndColumnOrder() throws Exception {
        Path f = TestDocs.invoicePdf(tmp.resolve("inv.pdf"));
        List<List<Map<String, String>>> all = (List<List<Map<String, String>>>) PdfSteps.tables(f, null, 0, -1);
        assertThat(all).hasSize(1);
        List<Map<String, String>> rows = (List<Map<String, String>>) PdfSteps.tables(f, "each", 0, 0);
        assertThat(rows).hasSize(3);
        assertThat(rows.get(0).keySet()).containsExactly("Item", "Qty", "Amount");
        assertThat(rows.get(1)).containsEntry("Item", "Gadget").containsEntry("Amount", "75.50");
        // no headers: positional keys
        List<Map<String, String>> raw = (List<Map<String, String>>) PdfSteps.tables(f, "none", 0, 0);
        assertThat(raw.get(0)).containsEntry("_p1", "Item");
        assertThat(raw).hasSize(4);
        // the extractor's sidecars, as printpdf … text writes them
        assertThat(Files.readString(tmp.resolve("inv.pdf.txt"))).contains("Service fee");
        assertThat(Files.exists(tmp.resolve("inv.pdf.json"))).isTrue();
        assertThatThrownBy(() -> PdfSteps.tables(f, "each", 0, 3)).hasMessageContaining("has 1 table; index 3 does not exist");
        // a copy each time: changing the result does not change the next read
        rows.get(0).put("Item", "changed");
        assertThat(((List<Map<String, String>>) PdfSteps.tables(f, "each", 0, 0)).get(0).get("Item")).isEqualTo("Widget");
    }

    @Test
    void formFields() throws Exception {
        Path f = TestDocs.formPdf(tmp.resolve("form.pdf"));
        Map<String, String> m = PdfSteps.fields(f);
        assertThat(m).containsExactly(Map.entry("claimant", "Jane Doe"), Map.entry("policy_number", "P-778"));
        assertThat(PdfSteps.fields(TestDocs.twoPagePdf(tmp.resolve("plain.pdf")))).isEmpty();
    }

    @Test
    void notAPdf() throws Exception {
        Path f = Files.writeString(tmp.resolve("fake.pdf"), "hello");
        assertThatThrownBy(() -> PdfSteps.text(f, 0, 0)).hasMessageContaining("is not a readable PDF");
        assertThatThrownBy(() -> PdfSteps.fields(f)).hasMessageContaining("is not a readable PDF");
        assertThatThrownBy(() -> PdfSteps.tables(f, "each", 0, -1)).hasMessageContaining("cannot read the tables of fake.pdf");
    }
}
