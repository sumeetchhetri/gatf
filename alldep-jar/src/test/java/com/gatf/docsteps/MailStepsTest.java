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

import java.io.File;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import com.gatf.secret.Redactor;
import com.gatf.secret.SecretFixture;
import com.gatf.simulators.EmailGateway;

/**
 * Δ194 R2: {@code email send} / {@code email receive} against fixture SMTP, IMAP and POP3 servers (the
 * {@link EmailGateway} simulator, GreenMail), through {@link DocSteps#run} as the generated code calls it.
 */
class MailStepsTest {

    static final String USER = "ap@example.test";
    static final String PASSWORD = "Gatf-Mail-Pw-194-xyz";

    @TempDir
    Path project;

    EmailGateway gw;
    int smtp, imap, pop3;

    @BeforeEach
    void start() {
        smtp = TestDocs.freePort();
        imap = TestDocs.freePort();
        pop3 = TestDocs.freePort();
        gw = new EmailGateway();
        gw.start(new Object[] {USER, PASSWORD, false, smtp, imap, pop3});
        // Δ240f: start from an empty Redactor; a URL another test resolved as a secret (NotifyAcceptanceTest's
        // hook URL) masks every 12-character slice of it, "//127.0.0.1:" included, in these messages
        SecretFixture.clear();
        Redactor.register(PASSWORD);   // as Secrets.resolve does for ${secret:...}
    }

    @AfterEach
    void stop() {
        gw.stop();
        SecretFixture.clear();   // Δ240f: leave no registered value to the next test
    }

    private DocSteps.Outcome run(String kind, String verb, Object input, String... kv) {
        return DocSteps.run(project.toFile(), kind, verb, kv, input);
    }

    private void send(String subject, String body, String... attach) {
        String[] kv = new String[] {"to", USER, "from", "bot@example.test", "subject", subject, "body", body, "server", "smtp://127.0.0.1:" + smtp};
        for (String a : attach) {
            kv = java.util.Arrays.copyOf(kv, kv.length + 2);
            kv[kv.length - 2] = "attach";
            kv[kv.length - 1] = a;
        }
        DocSteps.Outcome o = run("email", "send", null, kv);
        assertThat(o.value).isNull();
        assertThat(o.detail).startsWith("sent '" + subject + "' to " + USER);
    }

    @Test
    @SuppressWarnings("unchecked")
    void sendThenReceiveOverImapWithAttachmentChecks() throws Exception {
        Path xlsx = project.resolve("out/summary.xlsx");
        ExcelSteps.writeCell(Files.createDirectories(xlsx.getParent()).resolve("summary.xlsx"), null, "A1", "total");
        send("Weekly report", "nothing here");
        send("Invoice 42 summary", "Total due: 120.50", "out/summary.xlsx");

        DocSteps.Outcome o = run("email", "receive", null, "server", "imap://127.0.0.1:" + imap, "user", USER, "password", PASSWORD,
                "subject", "invoice \\d+", "attachment", "\\.xlsx$", "attachfile", "out/summary.xlsx", "body", "TOTAL DUE: 120\\.50",
                "from", "bot@", "to", "^ap@", "within", "5000", "saveto", "inbox-files");
        Map<String, Object> m = (Map<String, Object>) o.value;
        assertThat(m.get("subject")).isEqualTo("Invoice 42 summary");
        assertThat(m.get("from")).isEqualTo("bot@example.test");
        assertThat((List<String>) m.get("to")).containsExactly(USER);
        assertThat(((String) m.get("body")).trim()).isEqualTo("Total due: 120.50");
        List<Map<String, Object>> as = (List<Map<String, Object>>) m.get("attachments");
        assertThat(as).hasSize(1);
        assertThat(as.get(0)).containsEntry("name", "summary.xlsx").containsEntry("sha256", MailSteps.sha256(xlsx)).containsEntry("path", "inbox-files/summary.xlsx");
        assertThat(Files.readAllBytes(project.resolve("inbox-files/summary.xlsx"))).isEqualTo(Files.readAllBytes(xlsx));
        assertThat(o.detail).contains("received 'Invoice 42 summary'").doesNotContain(PASSWORD);
        assertThat(m.toString()).doesNotContain(PASSWORD);

        // a different file is not "that attachment"
        Path other = Files.writeString(project.resolve("other.xlsx"), "not the same bytes");
        assertThatThrownBy(() -> run("email", "receive", null, "server", "imap://127.0.0.1:" + imap, "user", USER, "password", PASSWORD,
                "attachfile", project.relativize(other).toString(), "within", "0"))
                .isInstanceOf(DocSteps.DocStepException.class)
                .hasMessageContaining("no message on imap://127.0.0.1:" + imap + "/INBOX matched attachment sha256")
                .hasMessageContaining("2 checked")
                .hasMessageNotContaining(PASSWORD);
    }

    @Test
    void receiveWaitsForALateMessage() throws Exception {
        Thread later = new Thread(() -> {
            try {
                Thread.sleep(800);
            } catch (InterruptedException e) {
                return;
            }
            send("Late arrival", "here now");
        });
        later.start();
        long t0 = System.currentTimeMillis();
        DocSteps.Outcome o = run("email", "receive", null, "server", "imap://127.0.0.1:" + imap, "user", USER, "password", PASSWORD,
                "subject", "late", "within", "10000");
        later.join();
        assertThat(System.currentTimeMillis() - t0).isGreaterThanOrEqualTo(700);
        assertThat(o.detail).contains("Late arrival");
    }

    @Test
    void popAndDelete() {
        send("Pop me", "one");
        String[] base = {"server", "pop3://127.0.0.1:" + pop3, "user", USER, "password", PASSWORD, "subject", "^pop me$", "within", "3000"};
        assertThat(run("email", "receive", null, base).detail).contains("Pop me");
        String[] del = java.util.Arrays.copyOf(base, base.length + 2);
        del[base.length] = "delete";
        del[base.length + 1] = "true";
        assertThat(run("email", "receive", null, del).detail).contains("Pop me");
        String[] none = base.clone();
        none[none.length - 1] = "0";
        assertThatThrownBy(() -> run("email", "receive", null, none)).hasMessageContaining("0 checked");
    }

    @Test
    void imapDeleteRemovesTheMatch() {
        send("Remove me", "x");
        String srv = "imap://127.0.0.1:" + imap;
        run("email", "receive", null, "server", srv, "user", USER, "password", PASSWORD, "subject", "remove", "delete", "true", "within", "3000");
        assertThatThrownBy(() -> run("email", "receive", null, "server", srv, "user", USER, "password", PASSWORD, "subject", "remove", "within", "0"))
                .hasMessageContaining("matched subject~'remove'");
    }

    @Test
    void failuresNeverShowThePassword() {
        // wrong password: the error names the problem, never the secret
        assertThatThrownBy(() -> run("email", "receive", null, "server", "imap://127.0.0.1:" + imap, "user", USER, "password", PASSWORD + "-wrong", "within", "0"))
                .isInstanceOf(DocSteps.DocStepException.class)
                .hasMessageStartingWith("email receive: ")
                .hasMessageNotContaining(PASSWORD);
        assertThatThrownBy(() -> run("email", "receive", null, "server", "imap://127.0.0.1:" + imap, "user", USER, "password", PASSWORD, "folder", "Nope", "within", "0"))
                .hasMessageContaining("no folder 'Nope'");
        // a secret that reaches a message through user-controlled text is masked by the Redactor
        assertThatThrownBy(() -> run("email", "receive", null, "server", "imap://127.0.0.1:" + imap, "user", USER, "password", PASSWORD,
                "subject", PASSWORD, "within", "0"))
                .hasMessageContaining(Redactor.MASK).hasMessageNotContaining(PASSWORD);
        // nothing listens: a connection error, quickly
        int dead = TestDocs.freePort();
        assertThatThrownBy(() -> run("email", "receive", null, "server", "imap://127.0.0.1:" + dead, "within", "0"))
                .hasMessageStartingWith("email receive: ");
    }

    @Test
    void sendChecksItsAttachmentsAreProjectFiles() throws Exception {
        Path outside = Files.writeString(project.getParent().resolve("outside-" + System.nanoTime() + ".txt"), "x");
        try {
            assertThatThrownBy(() -> run("email", "send", null, "to", USER, "body", "x", "attach", outside.toString(), "server", "smtp://127.0.0.1:" + smtp))
                    .hasMessageContaining("outside the project folder");
            assertThatThrownBy(() -> run("email", "send", null, "to", USER, "body", "x", "attach", "missing.pdf", "server", "smtp://127.0.0.1:" + smtp))
                    .hasMessageContaining("file not found: missing.pdf");
        } finally {
            Files.deleteIfExists(outside);
        }
        assertThatThrownBy(() -> run("email", "receive", null, "server", "imap://127.0.0.1:" + imap, "saveto", "../escape", "within", "0"))
                .hasMessageContaining("outside the project folder");
    }

    @Test
    void sendThroughTheConfiguredMailerWhenNoServerIsGiven() throws Exception {
        java.util.Properties p = new java.util.Properties();
        p.setProperty("simplejavamail.smtp.host", "127.0.0.1");
        p.setProperty("simplejavamail.smtp.port", String.valueOf(smtp));
        p.setProperty("simplejavamail.transportstrategy", "SMTP");
        org.simplejavamail.config.ConfigLoader.loadProperties(p, false);
        try {
            java.lang.reflect.Field f = com.gatf.selenium.plugins.MailPlugin.class.getDeclaredField("mailer");
            f.setAccessible(true);
            f.set(null, null);   // build it from the properties just loaded
            DocSteps.Outcome o = run("email", "send", null, "to", USER, "from", "bot@example.test", "subject", "Via mail.properties", "body", "x");
            assertThat(o.detail).doesNotContain(" via ");
            assertThat(run("email", "receive", null, "server", "imap://127.0.0.1:" + imap, "user", USER, "password", PASSWORD,
                    "subject", "mail\\.properties", "within", "5000").detail).contains("Via mail.properties");
            f.set(null, null);
        } finally {
            org.simplejavamail.config.ConfigLoader.loadProperties(new java.util.Properties(), false);
        }
    }

    /** Deliver a hand-built MIME message over SMTP (jakarta.mail works now that the activation clash is gone). */
    private void deliver(jakarta.mail.internet.MimeMessage m) throws Exception {
        java.util.Properties p = new java.util.Properties();
        p.put("mail.smtp.host", "127.0.0.1");
        p.put("mail.smtp.port", String.valueOf(smtp));
        m.saveChanges();
        jakarta.mail.Transport.send(m);
    }

    private static jakarta.mail.internet.MimeBodyPart file(String name, String content) throws Exception {
        jakarta.mail.internet.MimeBodyPart b = new jakarta.mail.internet.MimeBodyPart();
        b.setContent(content, "application/octet-stream");
        b.setDisposition(jakarta.mail.Part.ATTACHMENT);
        b.setFileName(name);
        return b;
    }

    @Test
    @SuppressWarnings("unchecked")
    void oddMimeShapes() throws Exception {
        java.util.Properties sp = new java.util.Properties();
        sp.put("mail.smtp.host", "127.0.0.1");
        sp.put("mail.smtp.port", String.valueOf(smtp));
        jakarta.mail.Session session = jakarta.mail.Session.getInstance(sp);
        // verifier minors 2-4: an encoded-word name, a forwarded message with its own attachment, two files with one name
        jakarta.mail.internet.MimeMessage inner = new jakarta.mail.internet.MimeMessage(session);
        inner.setFrom("old@example.test");
        inner.setSubject("original");
        jakarta.mail.internet.MimeMultipart im = new jakarta.mail.internet.MimeMultipart();
        jakarta.mail.internet.MimeBodyPart it = new jakarta.mail.internet.MimeBodyPart();
        it.setText("inner body");
        im.addBodyPart(it);
        im.addBodyPart(file("nested.pdf", "PDF-ish"));
        inner.setContent(im);
        inner.saveChanges();

        jakarta.mail.internet.MimeMessage m = new jakarta.mail.internet.MimeMessage(session);
        m.setFrom(new jakarta.mail.internet.InternetAddress("bot@example.test", "Böt Sender", "UTF-8"));
        m.setRecipients(jakarta.mail.Message.RecipientType.TO, USER);
        m.setSubject("Odd shapes", "UTF-8");
        jakarta.mail.internet.MimeMultipart mp = new jakarta.mail.internet.MimeMultipart();
        jakarta.mail.internet.MimeBodyPart t = new jakarta.mail.internet.MimeBodyPart();
        t.setText("outer body");
        mp.addBodyPart(t);
        mp.addBodyPart(file(jakarta.mail.internet.MimeUtility.encodeText("résumé.pdf", "UTF-8", "B"), "CV"));
        mp.addBodyPart(file("data.csv", "ONE"));
        mp.addBodyPart(file("data.csv", "TWO"));
        jakarta.mail.internet.MimeBodyPart fwd = new jakarta.mail.internet.MimeBodyPart();
        fwd.setContent(inner, "message/rfc822");
        mp.addBodyPart(fwd);
        m.setContent(mp);
        deliver(m);

        DocSteps.Outcome o = run("email", "receive", null, "server", "imap://127.0.0.1:" + imap, "user", USER, "password", PASSWORD,
                "from", "Böt", "attachment", "résumé", "within", "5000", "saveto", "in");
        Map<String, Object> r = (Map<String, Object>) o.value;
        assertThat(((String) r.get("body")).trim()).isEqualTo("outer body");   // the forwarded body is not mixed in
        List<Map<String, Object>> as = (List<Map<String, Object>>) r.get("attachments");
        assertThat(as).extracting(a -> a.get("name")).containsExactly("résumé.pdf", "data.csv", "data.csv", "forwarded-message.eml", "nested.pdf");
        assertThat(as).extracting(a -> a.get("path")).containsExactly("in/" + MailSteps.safeName("résumé.pdf", 1), "in/data.csv", "in/data-2.csv", "in/forwarded-message.eml", "in/nested.pdf");
        assertThat(Files.readString(project.resolve("in/data.csv"))).isEqualTo("ONE");
        assertThat(Files.readString(project.resolve("in/data-2.csv"))).isEqualTo("TWO");
        assertThat(run("email", "receive", null, "server", "imap://127.0.0.1:" + imap, "user", USER, "password", PASSWORD,
                "attachment", "^nested\\.pdf$", "within", "0").detail).contains("Odd shapes");
    }

    @Test
    void sendFailuresShowTheirCause() {
        int dead = TestDocs.freePort();
        assertThatThrownBy(() -> run("email", "send", null, "to", USER, "from", "bot@example.test", "body", "x", "server", "smtp://127.0.0.1:" + dead))
                .hasMessageStartingWith("email send: ").hasMessageContaining("cause: ");
    }

    @Test
    void safeAttachmentNames() {
        assertThat(MailSteps.safeName("../../etc/passwd", 1)).isEqualTo("passwd");
        assertThat(MailSteps.safeName("C:\\x\\..\\report.pdf", 1)).isEqualTo("report.pdf");
        assertThat(MailSteps.safeName(".hidden", 1)).isEqualTo("hidden");
        assertThat(MailSteps.safeName("a:b?.txt", 1)).isEqualTo("a_b_.txt");
        assertThat(MailSteps.safeName("..", 3)).isEqualTo("attachment-3");
        assertThat(MailSteps.safeName(null, 2)).isEqualTo("attachment-2");
        assertThat(new File(MailSteps.safeName("x".repeat(500) + ".pdf", 1)).getName()).hasSize(120).endsWith(".pdf");
    }
}
