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

import java.io.File;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;

import com.gatf.secret.Redactor;

/**
 * Δ194: the run time of the {@code excel}, {@code pdf} and {@code email} seleasy steps. The generated code calls
 * {@link #run} with the project folder and the step's evaluated key/value pairs (see {@link DocStepSpec#toPairs()}),
 * puts {@link Outcome#value} into the step's {@code into} variable and traces {@link Outcome#detail}. A failing step
 * throws {@link DocStepException}; every message and detail passes through the {@link Redactor}.
 */
public final class DocSteps {

    private DocSteps() {}

    /** A step's result value (null when it has none) and its one-line trace detail. */
    public static final class Outcome {
        public final Object value;
        public final String detail;

        Outcome(Object value, String detail) {
            this.value = value;
            this.detail = Redactor.mask(detail);
        }
    }

    /** A document step failed: bad arguments, a file outside the project, an unreadable document, no matching email. */
    public static final class DocStepException extends RuntimeException {
        private static final long serialVersionUID = 1L;

        DocStepException(String m) {
            super(Redactor.mask(m));
        }
    }

    /** The project folder of a run: the test-cases base path ("." when none is set); null without a context. */
    public static File projectDir(com.gatf.executor.core.AcceptanceTestContext cxt) {
        if (cxt == null) return null;
        String b = cxt.getGatfExecutorConfig() == null ? null : cxt.getGatfExecutorConfig().getTestCasesBasePath();
        return new File(b == null || b.trim().isEmpty() ? "." : b);
    }

    /**
     * Run one step.
     *
     * @param projectDir the project folder (test-cases base path); every file stays inside it
     * @param kv         evaluated (key, value) pairs
     * @param input      {@code excel write … from VAR}: the variable's value; otherwise null
     */
    public static Outcome run(File projectDir, String kind, String verb, String[] kv, Object input) {
        String w = kind + " " + verb;
        try {
            DocStepSpec s = DocStepSpec.fromPairs(kind, verb, kv, input != null);
            Path base = projectDir == null ? null : projectDir.toPath();
            switch (w) {
            case "excel read":
                return excelRead(s, base);
            case "excel write":
                return excelWrite(s, base, input);
            case "pdf text":
            case "pdf tables":
            case "pdf fields":
                return pdf(s, base);
            case "email send":
                return emailSend(s, base);
            case "email receive":
                return emailReceive(s, base);
            default:
                throw new IllegalArgumentException("unknown step");
            }
        } catch (DocStepException e) {
            throw e;
        } catch (MailSteps.NoMatch | IllegalArgumentException | IllegalStateException e) {
            String m = String.valueOf(e.getMessage());
            throw new DocStepException(m.startsWith(w + ": ") ? m : w + ": " + m);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new DocStepException(w + ": interrupted");
        } catch (Exception e) {
            Throwable c = e instanceof java.util.concurrent.ExecutionException && e.getCause() != null ? e.getCause() : e;
            Throwable root = c;
            for (int i = 0; i < 10 && root.getCause() != null && root.getCause() != root; i++) root = root.getCause();
            String m = c.getClass().getSimpleName() + (c.getMessage() == null ? "" : ": " + c.getMessage());
            if (root != c) m += " (cause: " + root.getClass().getSimpleName() + (root.getMessage() == null ? "" : ": " + root.getMessage()) + ")";
            throw new DocStepException(w + ": " + m);
        } catch (StackOverflowError e) {
            throw new DocStepException(w + ": a filter regex is too complex for the text it was matched against");
        }
    }

    private static Outcome excelRead(DocStepSpec s, Path base) throws Exception {
        Path f = ProjectFiles.resolve(base, s.file, true);
        String sheet = s.get("sheet");
        String where = (sheet == null ? "" : sheet + "!") + ProjectFiles.rel(base, f);
        if (s.has("cell")) {
            return new Outcome(ExcelSteps.readCell(f, sheet, s.get("cell")), "read cell " + s.get("cell").trim() + " of " + where);
        }
        if (s.has("range")) {
            List<List<String>> r = ExcelSteps.readRange(f, sheet, s.get("range"));
            return new Outcome(r, "read range " + s.get("range").trim() + " of " + where + " (" + r.size() + " rows)");
        }
        List<Map<String, String>> t = ExcelSteps.readTable(f, sheet, s.get("table"));
        return new Outcome(t, "read table " + (s.get("table").isEmpty() ? "" : s.get("table").trim() + " ") + "of " + where + " (" + t.size() + " rows)");
    }

    private static Outcome excelWrite(DocStepSpec s, Path base, Object input) throws Exception {
        Path f = ProjectFiles.resolve(base, s.file, false);
        String sheet = s.get("sheet");
        String where = (sheet == null ? "" : sheet + "!") + ProjectFiles.rel(base, f);
        if (s.has("cell")) {
            ExcelSteps.writeCell(f, sheet, s.get("cell"), s.get("value"));
            return new Outcome(null, "wrote cell " + s.get("cell").trim() + " of " + where);
        }
        if (input == null) throw new IllegalArgumentException((s.has("range") ? "range" : "table") + " needs 'from VAR' holding the rows");
        if (s.has("range")) {
            int[] n = ExcelSteps.writeRange(f, sheet, s.get("range"), input);
            return new Outcome(null, "wrote " + n[0] + " rows x " + n[1] + " columns at " + s.get("range").trim() + " of " + where);
        }
        int[] n = ExcelSteps.writeTable(f, sheet, s.get("table"), input);
        return new Outcome(null, "wrote a table of " + n[0] + " rows x " + n[1] + " columns at " + s.get("table").trim() + " of " + where);
    }

    private static Outcome pdf(DocStepSpec s, Path base) throws Exception {
        Path f = ProjectFiles.resolve(base, s.file, true);
        String rel = ProjectFiles.rel(base, f);
        switch (s.verb) {
        case "text": {
            int from = 0, to = 0;
            if (s.has("pages")) {
                String[] a = s.get("pages").trim().split("-");
                from = Integer.parseInt(a[0]);
                to = a.length > 1 ? Integer.parseInt(a[1]) : from;
            }
            String t = PdfSteps.text(f, from, to);
            return new Outcome(t, "read the text of " + rel + (s.has("pages") ? " pages " + s.get("pages").trim() : "") + " (" + t.length() + " characters)");
        }
        case "tables": {
            int idx = s.has("index") ? Integer.parseInt(s.get("index").trim()) : -1;
            int skip = s.has("skip") ? Integer.parseInt(s.get("skip").trim()) : 0;
            Object t = PdfSteps.tables(base, f, s.get("header"), skip, idx);
            return new Outcome(t, idx >= 0 ? "read table " + idx + " of " + rel + " (" + ((List<?>) t).size() + " rows)"
                    : "read " + ((List<?>) t).size() + " tables of " + rel);
        }
        default: {
            Map<String, String> m = PdfSteps.fields(f);
            return new Outcome(m, "read " + m.size() + " form fields of " + rel);
        }
        }
    }

    private static Outcome emailSend(DocStepSpec s, Path base) throws Exception {
        MailSteps.Outgoing m = new MailSteps.Outgoing();
        m.to.addAll(s.all("to"));
        m.cc.addAll(s.all("cc"));
        m.from = s.get("from");
        m.subject = s.get("subject");
        m.body = s.get("body");
        m.html = s.get("html");
        for (String a : s.all("attach")) m.attachments.add(ProjectFiles.resolve(base, a, true));
        MailServer server = s.has("server") ? MailServer.parse(s.get("server"), "smtp", "smtps") : null;
        MailSteps.send(m, server, s.get("user"), s.get("password"));
        return new Outcome(null, "sent '" + (m.subject == null ? "" : m.subject) + "' to " + String.join(", ", m.to)
                + (m.attachments.isEmpty() ? "" : " with " + m.attachments.size() + " attachment" + (m.attachments.size() == 1 ? "" : "s"))
                + (server == null ? "" : " via " + server));
    }

    private static Outcome emailReceive(DocStepSpec s, Path base) throws Exception {
        MailServer server = MailServer.parse(s.get("server"), "imap", "imaps", "pop3", "pop3s");
        MailSteps.Filter f = new MailSteps.Filter();
        f.from = MailSteps.regex(s.get("from"));
        f.to = MailSteps.regex(s.get("to"));
        f.subject = MailSteps.regex(s.get("subject"));
        f.body = MailSteps.regex(s.get("body"));
        f.attachment = MailSteps.regex(s.get("attachment"));
        if (s.has("attachfile")) f.attachmentSha256 = MailSteps.sha256(ProjectFiles.resolve(base, s.get("attachfile"), true));
        long within = s.has("within") ? Long.parseLong(s.get("within").trim()) : MailSteps.DEFAULT_WITHIN_MS;
        Path saveTo = s.has("saveto") ? ProjectFiles.folder(base, s.get("saveto")) : null;
        Map<String, Object> m = MailSteps.receive(server, s.get("user"), s.get("password"), s.get("folder"), f, within, base, saveTo, s.has("delete"));
        return new Outcome(m, "received '" + m.get("subject") + "' from " + m.get("from") + " on " + server + " ("
                + m.get("attachmentCount") + " attachments, matched " + f + ")");
    }
}
