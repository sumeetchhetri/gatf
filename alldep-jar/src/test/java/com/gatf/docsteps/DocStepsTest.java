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
import java.util.Arrays;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import com.gatf.secret.Redactor;

/** Δ194: the run-time entry point the generated code calls: results, trace details, errors. */
class DocStepsTest {

    @TempDir
    Path project;

    private DocSteps.Outcome run(String kind, String verb, Object input, String... kv) {
        return DocSteps.run(project.toFile(), kind, verb, kv, input);
    }

    @Test
    @SuppressWarnings("unchecked")
    void pdfIntoExcelAndBack() {
        TestDocs.invoicePdf(project.resolve("fixtures/invoice.pdf"));
        DocSteps.Outcome t = run("pdf", "tables", null, "file", "fixtures/invoice.pdf", "index", "0");
        assertThat(t.detail).isEqualTo("read table 0 of fixtures/invoice.pdf (3 rows)");
        List<Map<String, String>> lines = (List<Map<String, String>>) t.value;
        assertThat(run("pdf", "tables", null, "file", "fixtures/invoice.pdf").detail).isEqualTo("read 1 tables of fixtures/invoice.pdf");

        DocSteps.Outcome w = run("excel", "write", lines, "file", "out/summary.xlsx", "sheet", "Summary", "table", "A1");
        assertThat(w.value).isNull();
        assertThat(w.detail).isEqualTo("wrote a table of 3 rows x 3 columns at A1 of Summary!out/summary.xlsx");
        assertThat(run("excel", "write", null, "file", "out/summary.xlsx", "sheet", "Summary", "cell", "E1", "value", "ok").detail)
                .isEqualTo("wrote cell E1 of Summary!out/summary.xlsx");
        assertThat(run("excel", "write", Arrays.asList("a", "b"), "file", "out/summary.xlsx", "sheet", "Raw", "range", "B2").detail)
                .isEqualTo("wrote 1 rows x 2 columns at B2 of Raw!out/summary.xlsx");

        assertThat(run("excel", "read", null, "file", "out/summary.xlsx", "sheet", "Summary", "cell", "C3").value).isEqualTo("75.5");
        List<List<String>> grid = (List<List<String>>) run("excel", "read", null, "file", "out/summary.xlsx", "sheet", "Summary", "range", "A1:C2").value;
        assertThat(grid).containsExactly(Arrays.asList("Item", "Qty", "Amount"), Arrays.asList("Widget", "2", "40"));
        DocSteps.Outcome back = run("excel", "read", null, "file", "out/summary.xlsx", "sheet", "Summary", "table", "A1:C4");
        assertThat((List<Map<String, String>>) back.value).extracting(m -> m.get("Item")).containsExactly("Widget", "Gadget", "Service fee");
        assertThat(back.detail).isEqualTo("read table A1:C4 of Summary!out/summary.xlsx (3 rows)");
        assertThat(run("excel", "read", null, "file", "out/summary.xlsx", "sheet", "Summary", "table", "").detail).isEqualTo("read table of Summary!out/summary.xlsx (3 rows)");
    }

    @Test
    void pdfTextAndFields() {
        TestDocs.twoPagePdf(project.resolve("two.pdf"));
        TestDocs.formPdf(project.resolve("form.pdf"));
        DocSteps.Outcome t = run("pdf", "text", null, "file", "two.pdf", "pages", "2");
        assertThat((String) t.value).contains("goodbye").doesNotContain("hello");
        assertThat(t.detail).startsWith("read the text of two.pdf pages 2 (");
        assertThat(run("pdf", "text", null, "file", "two.pdf", "pages", "1-2").value.toString()).contains("hello").contains("goodbye");
        DocSteps.Outcome f = run("pdf", "fields", null, "file", "form.pdf");
        assertThat(f.value).isEqualTo(Map.of("claimant", "Jane Doe", "policy_number", "P-778"));
        assertThat(f.detail).isEqualTo("read 2 form fields of form.pdf");
    }

    @Test
    void errorsAreDocStepExceptionsWithTheStepName() throws Exception {
        assertThatThrownBy(() -> run("pdf", "text", null, "file", "../outside.pdf")).isInstanceOf(DocSteps.DocStepException.class)
                .hasMessage("pdf text: '../outside.pdf' is outside the project folder; document steps only read and write files inside it");
        assertThatThrownBy(() -> run("excel", "read", null, "file", "nope.xlsx", "cell", "A1")).hasMessage("excel read: file not found: nope.xlsx");
        assertThatThrownBy(() -> run("excel", "write", null, "file", "x.xlsx", "table", "A1")).hasMessageContaining("excel write: table needs 'from VAR'");
        assertThatThrownBy(() -> run("excel", "read", null, "file", "x.xlsx", "cell", "nope")).hasMessageStartingWith("excel read: cell must be");
        assertThatThrownBy(() -> run("pdf", "fields", null, "file", "x.pdf", "bogus", "1")).hasMessageContaining("unknown argument bogus");
        assertThatThrownBy(() -> DocSteps.run(null, "pdf", "text", new String[] {"file", "a.pdf"}, null)).hasMessageContaining("no project folder");
        Files.writeString(project.resolve("broken.xlsx"), "PK not really");
        assertThatThrownBy(() -> run("excel", "read", null, "file", "broken.xlsx", "cell", "A1")).isInstanceOf(DocSteps.DocStepException.class)
                .hasMessageStartingWith("excel read: ");
    }

    @Test
    void pdfSidecarsCannotLeadOutOfTheProject() throws Exception {
        // verifier MAJOR: the extractor's .txt / .json sidecars followed links out of the project
        TestDocs.invoicePdf(project.resolve("fixtures/invoice.pdf"));
        Path outside = Files.createTempDirectory("gatf-194-outside");
        try {
            Path victim = Files.writeString(outside.resolve("victim.json"), "keep me");
            Files.createSymbolicLink(project.resolve("fixtures/invoice.pdf.json"), victim);
            assertThatThrownBy(() -> run("pdf", "tables", null, "file", "fixtures/invoice.pdf")).isInstanceOf(DocSteps.DocStepException.class)
                    .hasMessageContaining("outside the project folder");
            assertThat(Files.readString(victim)).isEqualTo("keep me");
            Files.delete(project.resolve("fixtures/invoice.pdf.json"));
            Files.createSymbolicLink(project.resolve("fixtures/invoice.pdf.txt"), outside.resolve("victim2.txt"));
            assertThatThrownBy(() -> run("pdf", "tables", null, "file", "fixtures/invoice.pdf")).hasMessageContaining("outside the project folder");
            assertThat(Files.exists(outside.resolve("victim2.txt"))).isFalse();
            Files.delete(project.resolve("fixtures/invoice.pdf.txt"));
            // a link to a file inside the project is refused too: the step writes that file
            Path inside = Files.writeString(project.resolve("notes.txt"), "mine");
            Files.createSymbolicLink(project.resolve("fixtures/invoice.pdf.txt"), inside);
            assertThatThrownBy(() -> run("pdf", "tables", null, "file", "fixtures/invoice.pdf")).hasMessageContaining("is a link");
            assertThat(Files.readString(inside)).isEqualTo("mine");
        } catch (UnsupportedOperationException e) {
            org.junit.jupiter.api.Assumptions.assumeTrue(false, "no symbolic links here");
        } finally {
            try (var w = Files.walk(outside)) {
                w.sorted(java.util.Comparator.reverseOrder()).forEach(f -> f.toFile().delete());
            }
        }
    }

    @Test
    void projectDirComesFromTheContext() {
        assertThat(DocSteps.projectDir(null)).isNull();
        com.gatf.executor.core.AcceptanceTestContext c = new com.gatf.executor.core.AcceptanceTestContext();
        assertThat(DocSteps.projectDir(c).getPath()).isEqualTo(".");   // no config yet
        com.gatf.executor.core.GatfExecutorConfig cfg = new com.gatf.executor.core.GatfExecutorConfig();
        c.setGatfExecutorConfig(cfg);
        assertThat(DocSteps.projectDir(c).getPath()).isEqualTo(".");   // no base path
        cfg.setTestCasesBasePath(project.toString());
        assertThat(DocSteps.projectDir(c).toPath()).isEqualTo(project);
    }

    @Test
    void detailsAndErrorsAreMasked() {
        String secret = "Doc-Step-Secret-194-abcdef";
        Redactor.register(secret);
        assertThatThrownBy(() -> run("excel", "read", null, "file", secret + ".xlsx", "cell", "A1"))
                .hasMessageNotContaining(secret).hasMessageContaining(Redactor.MASK);
        TestDocs.twoPagePdf(project.resolve(secret + ".pdf"));
        DocSteps.Outcome o = run("pdf", "text", null, "file", secret + ".pdf");
        assertThat(o.detail).doesNotContain(secret).contains(Redactor.MASK);
    }
}
