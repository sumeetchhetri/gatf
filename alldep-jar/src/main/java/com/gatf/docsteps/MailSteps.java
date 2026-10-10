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

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.concurrent.TimeUnit;
import java.util.regex.Pattern;

import org.simplejavamail.api.email.Email;
import org.simplejavamail.api.email.EmailPopulatingBuilder;
import org.simplejavamail.api.mailer.Mailer;
import org.simplejavamail.api.mailer.config.TransportStrategy;
import org.simplejavamail.email.EmailBuilder;
import org.simplejavamail.mailer.MailerBuilder;

import com.gatf.selenium.plugins.MailPlugin;

import jakarta.mail.Address;
import jakarta.mail.Folder;
import jakarta.mail.Message;
import jakarta.mail.MessagingException;
import jakarta.mail.Multipart;
import jakarta.mail.Part;
import jakarta.mail.Session;
import jakarta.mail.Store;

/**
 * Δ194: send an email over SMTP (simple-java-mail, as {@link MailPlugin}), and fetch one over IMAP or POP3 that
 * matches filters, waiting up to a deadline. Passwords arrive already resolved from a {@code ${secret:...}} ref (so
 * the {@link com.gatf.secret.Redactor} masks them); they are never part of a result, message or trace.
 */
public final class MailSteps {

    /** Attachments larger than this are not read (their size and name are still reported). */
    public static final long MAX_ATTACHMENT_BYTES = 50L * 1024 * 1024;
    /** At most this many of the newest messages are checked per poll. */
    public static final int MAX_SCAN = 500;
    public static final long DEFAULT_WITHIN_MS = 30_000L;
    static final int TIMEOUT_MS = 15_000;

    private MailSteps() {}

    /** An outgoing message; attachments are project files already confined by the caller. */
    public static final class Outgoing {
        public final List<String> to = new ArrayList<String>();
        public final List<String> cc = new ArrayList<String>();
        public String from, subject, body, html;
        public final List<Path> attachments = new ArrayList<Path>();
    }

    /** Send {@code m}; with {@code server} null, through the mailer configured in mail.properties. */
    public static void send(Outgoing m, MailServer server, String user, String password) throws Exception {
        EmailPopulatingBuilder b = EmailBuilder.startingBlank();
        if (m.from != null && !m.from.isEmpty()) b.from(m.from);
        for (String t : m.to) b.to(t);
        for (String c : m.cc) b.cc(c);
        if (m.subject != null) b.withSubject(m.subject);
        if (m.body != null) b.withPlainText(m.body);
        if (m.html != null) b.withHTMLText(m.html);
        for (Path a : m.attachments) {
            String type = Files.probeContentType(a);
            b.withAttachment(a.getFileName().toString(), Files.readAllBytes(a), type == null ? "application/octet-stream" : type);
        }
        Email email = b.buildEmail();
        if (server == null) {
            MailPlugin.mailer().sendMail(email, false).get(TIMEOUT_MS * 4L, TimeUnit.MILLISECONDS);
            return;
        }
        // not closed: Mailer.close() needs simple-java-mail's batch module, and a plain mailer holds no pool
        Mailer mailer = MailerBuilder.withSMTPServer(server.host, server.port, empty(user), empty(password))
                .withTransportStrategy(server.ssl() ? TransportStrategy.SMTPS : TransportStrategy.SMTP)
                .withSessionTimeout(TIMEOUT_MS).buildMailer();
        mailer.sendMail(email, false).get(TIMEOUT_MS * 4L, TimeUnit.MILLISECONDS);
    }

    private static String empty(String s) {
        return s == null || s.isEmpty() ? null : s;
    }

    /** What a received message must match; null fields match anything. Regexes are found anywhere, ignoring case. */
    public static final class Filter {
        public Pattern from, to, subject, body, attachment;
        /** sha256 (hex) one attachment must have. */
        public String attachmentSha256;

        public boolean any() {
            return from != null || to != null || subject != null || body != null || attachment != null || attachmentSha256 != null;
        }

        @Override
        public String toString() {
            List<String> p = new ArrayList<String>();
            if (from != null) p.add("from~'" + from.pattern() + "'");
            if (to != null) p.add("to~'" + to.pattern() + "'");
            if (subject != null) p.add("subject~'" + subject.pattern() + "'");
            if (body != null) p.add("body~'" + body.pattern() + "'");
            if (attachment != null) p.add("attachment~'" + attachment.pattern() + "'");
            if (attachmentSha256 != null) p.add("attachment sha256 " + attachmentSha256.substring(0, 12) + "…");
            return p.isEmpty() ? "any message" : String.join(", ", p);
        }
    }

    /** Thrown when no message matched in time; the message lists what was checked. */
    public static final class NoMatch extends RuntimeException {
        private static final long serialVersionUID = 1L;

        NoMatch(String m) {
            super(m);
        }
    }

    /**
     * Wait up to {@code withinMs} for a message in {@code folder} that matches {@code f}; return it as a map (from,
     * to, cc, subject, date, body, html, attachments[name, contentType, size, sha256, path]). With {@code saveTo}
     * the attachments are written there (inside the project). With {@code delete} the matched message is removed.
     */
    public static Map<String, Object> receive(MailServer server, String user, String password, String folder, Filter f,
            long withinMs, Path projectDir, Path saveTo, boolean delete) throws Exception {
        long deadline = System.currentTimeMillis() + Math.max(0, withinMs);
        String fname = folder == null || folder.isEmpty() ? "INBOX" : folder;
        List<String> seen = new ArrayList<String>();
        int checked = 0;
        while (true) {
            seen.clear();
            checked = 0;
            Properties p = new Properties();
            String pr = "mail." + server.protocol();
            p.put(pr + ".host", server.host);
            p.put(pr + ".port", String.valueOf(server.port));
            p.put(pr + ".connectiontimeout", String.valueOf(TIMEOUT_MS));
            p.put(pr + ".timeout", String.valueOf(TIMEOUT_MS));
            Session s = Session.getInstance(p);
            Store st = s.getStore(server.protocol());
            st.connect(server.host, server.port, empty(user), empty(password));
            try {
                Folder fo = st.getFolder(fname);
                if (!fo.exists()) throw new IllegalArgumentException("no folder '" + fname + "' on " + server);
                fo.open(delete ? Folder.READ_WRITE : Folder.READ_ONLY);
                boolean expunge = false;
                try {
                    int n = fo.getMessageCount();
                    for (int i = n; i >= 1 && i > n - MAX_SCAN; i--) {
                        Message m = fo.getMessage(i);
                        if (m.isSet(jakarta.mail.Flags.Flag.DELETED)) continue;
                        checked++;
                        Parsed pm = headers(m);
                        // the content (body, attachments) is downloaded only for a message whose headers match
                        boolean hit = matchesHeaders(pm, f);
                        if (hit) walk(m, pm, 0, false);
                        if (hit && matches(pm, f)) {
                            Map<String, Object> out = pm.toMap(projectDir, saveTo);
                            out.put("server", server.toString());
                            out.put("folder", fname);
                            if (delete) {
                                m.setFlag(jakarta.mail.Flags.Flag.DELETED, true);
                                expunge = true;
                            }
                            return out;
                        }
                        if (seen.size() < 5) seen.add("'" + (pm.subject == null ? "" : pm.subject) + "'");
                    }
                } finally {
                    if (fo.isOpen()) fo.close(expunge);
                }
            } finally {
                st.close();
            }
            long left = deadline - System.currentTimeMillis();
            if (left <= 0) break;
            Thread.sleep(Math.min(500L, left));
        }
        throw new NoMatch("no message on " + server + "/" + fname + " matched " + f + " within " + Math.max(0, withinMs) + " ms ("
                + checked + " checked" + (seen.isEmpty() ? "" : ": " + String.join(", ", seen) + (checked > seen.size() ? ", …" : "")) + ")");
    }

    /** The header filters only (from, to/cc, subject): checked before the message content is downloaded. */
    static boolean matchesHeaders(Parsed m, Filter f) {
        if (f.from != null && !anyFind(f.from, m.from)) return false;
        if (f.to != null) {
            List<String> r = new ArrayList<String>(m.to);
            r.addAll(m.cc);
            if (!anyFind(f.to, r)) return false;
        }
        return f.subject == null || f.subject.matcher(m.subject == null ? "" : m.subject).find();
    }

    static boolean matches(Parsed m, Filter f) {
        if (!matchesHeaders(m, f)) return false;
        if (f.body != null && !f.body.matcher(m.body).find() && !f.body.matcher(m.html).find()) return false;
        if (f.attachment != null) {
            boolean ok = false;
            for (Attachment a : m.attachments) ok |= f.attachment.matcher(a.name).find();
            if (!ok) return false;
        }
        if (f.attachmentSha256 != null) {
            boolean ok = false;
            for (Attachment a : m.attachments) ok |= f.attachmentSha256.equalsIgnoreCase(a.sha256);
            if (!ok) return false;
        }
        return true;
    }

    private static boolean anyFind(Pattern p, List<String> vals) {
        for (String v : vals) if (p.matcher(v).find()) return true;
        return false;
    }

    /** Compile a filter regex: found anywhere, ignoring case, {@code .} matches newlines. */
    public static Pattern regex(String re) {
        return re == null ? null : Pattern.compile(re, Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE | Pattern.DOTALL);
    }

    static final class Attachment {
        String name, contentType, sha256;
        long size;
        byte[] bytes;
    }

    /** A received message, read once. */
    static final class Parsed {
        final List<String> from = new ArrayList<String>(), to = new ArrayList<String>(), cc = new ArrayList<String>();
        String subject, date;
        String body = "", html = "";
        final List<Attachment> attachments = new ArrayList<Attachment>();

        Map<String, Object> toMap(Path projectDir, Path saveTo) throws IOException {
            Map<String, Object> o = new LinkedHashMap<String, Object>();
            o.put("from", from.isEmpty() ? "" : from.get(0));
            o.put("to", new ArrayList<String>(to));
            o.put("cc", new ArrayList<String>(cc));
            o.put("subject", subject == null ? "" : subject);
            o.put("date", date == null ? "" : date);
            o.put("body", body);
            o.put("html", html);
            List<Map<String, Object>> as = new ArrayList<Map<String, Object>>();
            java.util.Set<String> used = new java.util.HashSet<String>();
            int i = 0;
            for (Attachment a : attachments) {
                i++;
                Map<String, Object> m = new LinkedHashMap<String, Object>();
                m.put("name", a.name);
                m.put("contentType", a.contentType);
                m.put("size", a.size);
                m.put("sha256", a.sha256);
                if (saveTo != null && a.bytes != null) {
                    String n = safeName(a.name, i);
                    int dot = n.lastIndexOf('.') > 0 ? n.lastIndexOf('.') : n.length();
                    for (int k = 2; !used.add(n.toLowerCase(java.util.Locale.ROOT)); k++) n = safeName(a.name, i).substring(0, dot) + "-" + k + safeName(a.name, i).substring(dot);
                    Path f = ProjectFiles.resolve(projectDir, saveTo.resolve(n).toString(), false);
                    Files.write(f, a.bytes);
                    m.put("path", ProjectFiles.rel(projectDir, f));
                }
                as.add(m);
            }
            o.put("attachments", as);
            o.put("attachmentCount", as.size());
            return o;
        }
    }

    private static final java.nio.charset.Charset FS_NAMES = fsNames();

    private static java.nio.charset.Charset fsNames() {
        try {
            String e = System.getProperty("sun.jnu.encoding");
            return e == null ? java.nio.charset.StandardCharsets.UTF_8 : java.nio.charset.Charset.forName(e);
        } catch (RuntimeException e) {
            return java.nio.charset.StandardCharsets.UTF_8;
        }
    }

    /** A file name for a saved attachment: no folders, no leading dots, no characters Windows refuses. */
    static String safeName(String name, int i) {
        String n = name == null ? "" : name.replace('\\', '/');
        n = n.substring(n.lastIndexOf('/') + 1).replaceAll("[\\x00-\\x1f<>:\"|?*]", "_").replaceAll("^[.\\s]+", "").trim();
        // characters the file system's name encoding cannot hold (e.g. a POSIX locale) become '_'
        java.nio.charset.CharsetEncoder enc = FS_NAMES.newEncoder();
        StringBuilder b = new StringBuilder(n.length());
        for (int k = 0; k < n.length(); ) {
            int cp = n.codePointAt(k);
            String ch = new String(Character.toChars(cp));
            b.append(enc.canEncode(ch) ? ch : "_");
            k += Character.charCount(cp);
        }
        n = b.toString();
        if (n.length() > 120) n = n.substring(n.length() - 120);
        return n.isEmpty() ? "attachment-" + i : n;
    }

    static Parsed parse(Message m) throws MessagingException, IOException {
        Parsed p = headers(m);
        walk(m, p, 0, false);
        return p;
    }

    /** Sender, recipients, subject and date only (no content download). */
    static Parsed headers(Message m) throws MessagingException {
        Parsed p = new Parsed();
        addrs(m.getFrom(), p.from);
        addrs(m.getRecipients(Message.RecipientType.TO), p.to);
        addrs(m.getRecipients(Message.RecipientType.CC), p.cc);
        p.subject = m.getSubject();
        if (m.getSentDate() != null) p.date = m.getSentDate().toInstant().toString();
        return p;
    }

    private static void addrs(Address[] as, List<String> out) {
        if (as == null) return;
        for (Address a : as) out.add(a instanceof jakarta.mail.internet.InternetAddress ? ((jakarta.mail.internet.InternetAddress) a).toUnicodeString() : a.toString());
    }

    /** An RFC 2047 encoded-word name ({@code =?UTF-8?B?…?=}) as text. */
    static String decode(String name) {
        if (name == null) return null;
        try {
            return jakarta.mail.internet.MimeUtility.decodeText(name);
        } catch (java.io.UnsupportedEncodingException e) {
            return name;
        }
    }

    private static void walk(Part part, Parsed p, int depth, boolean attachmentsOnly) throws MessagingException, IOException {
        if (depth > 20) return;
        String disp = part.getDisposition();
        String fileName = null;
        try {
            fileName = decode(part.getFileName());
        } catch (MessagingException e) {
            // unparsable name: treat as unnamed
        }
        if (part.isMimeType("multipart/*")) {
            Object c = part.getContent();
            if (c instanceof Multipart) {
                Multipart mp = (Multipart) c;
                for (int i = 0; i < mp.getCount(); i++) walk(mp.getBodyPart(i), p, depth + 1, attachmentsOnly);
            }
            return;
        }
        if (part.isMimeType("message/rfc822")) {
            // a forwarded message: listed as an attachment, and its own attachments are listed too
            p.attachments.add(attachment(part, fileName == null ? "forwarded-message.eml" : fileName));
            Object c = part.getContent();
            if (c instanceof Part) walk((Part) c, p, depth + 1, true);
            return;
        }
        if (Part.ATTACHMENT.equalsIgnoreCase(disp) || fileName != null) {
            p.attachments.add(attachment(part, fileName));
        } else if (attachmentsOnly) {
            return;
        } else if (part.isMimeType("text/plain")) {
            p.body = p.body.isEmpty() ? text(part) : p.body + "\n" + text(part);
        } else if (part.isMimeType("text/html")) {
            p.html = p.html.isEmpty() ? text(part) : p.html + "\n" + text(part);
        }
    }

    private static String text(Part part) throws MessagingException, IOException {
        Object c = part.getContent();
        if (c instanceof String) return (String) c;
        try (InputStream in = part.getInputStream()) {
            return new String(in.readNBytes((int) MAX_ATTACHMENT_BYTES), java.nio.charset.StandardCharsets.UTF_8);
        }
    }

    private static Attachment attachment(Part part, String fileName) throws MessagingException, IOException {
        Attachment a = new Attachment();
        a.name = fileName == null ? "" : fileName;
        String ct = part.getContentType();
        a.contentType = ct == null ? "" : ct.split(";")[0].trim().toLowerCase(java.util.Locale.ROOT);
        try (InputStream in = part.getInputStream()) {
            ByteArrayOutputStream bo = new ByteArrayOutputStream();
            byte[] buf = new byte[65536];
            long total = 0;
            int r;
            MessageDigest md = sha();
            while ((r = in.read(buf)) > 0) {
                total += r;
                md.update(buf, 0, r);
                if (total <= MAX_ATTACHMENT_BYTES) bo.write(buf, 0, r);
            }
            a.size = total;
            a.sha256 = HexFormat.of().formatHex(md.digest());
            a.bytes = total <= MAX_ATTACHMENT_BYTES ? bo.toByteArray() : null;
        }
        return a;
    }

    /** sha256 (hex) of a file, for {@code attachfile}. */
    public static String sha256(Path f) throws IOException {
        MessageDigest md = sha();
        try (InputStream in = Files.newInputStream(f)) {
            byte[] buf = new byte[65536];
            int r;
            while ((r = in.read(buf)) > 0) md.update(buf, 0, r);
        }
        return HexFormat.of().formatHex(md.digest());
    }

    private static MessageDigest sha() {
        try {
            return MessageDigest.getInstance("SHA-256");
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }
}
