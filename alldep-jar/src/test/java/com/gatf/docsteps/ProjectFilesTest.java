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
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import java.nio.file.Files;
import java.nio.file.Path;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** Δ194: document steps never read or write outside the project folder. */
class ProjectFilesTest {

    @TempDir
    Path tmp;

    @Test
    void relativeAndInsideAbsolutePathsResolve() throws Exception {
        Path project = Files.createDirectories(tmp.resolve("project"));
        Files.writeString(Files.createDirectories(project.resolve("data")).resolve("a.txt"), "x");
        Path real = project.toRealPath();
        assertThat(ProjectFiles.resolve(project, "data/a.txt", true)).isEqualTo(real.resolve("data/a.txt"));
        assertThat(ProjectFiles.resolve(project, "data/../data/a.txt", true)).isEqualTo(real.resolve("data/a.txt"));
        assertThat(ProjectFiles.resolve(project, real.resolve("data/a.txt").toString(), true)).isEqualTo(real.resolve("data/a.txt"));
        // writing creates the parent folders, inside the project
        Path out = ProjectFiles.resolve(project, "out/deep/new.xlsx", false);
        assertThat(out).isEqualTo(real.resolve("out/deep/new.xlsx"));
        assertThat(Files.isDirectory(real.resolve("out/deep"))).isTrue();
        assertThat(ProjectFiles.rel(project, out)).isEqualTo("out/deep/new.xlsx");
        assertThat(ProjectFiles.folder(project, "saved/")).isEqualTo(real.resolve("saved"));
        assertThat(ProjectFiles.folder(project, ".")).isEqualTo(real);
    }

    @Test
    void escapesAreRefused() throws Exception {
        Path project = Files.createDirectories(tmp.resolve("project"));
        Files.writeString(tmp.resolve("secret.txt"), "top secret");
        for (String p : new String[] {"../secret.txt", "data/../../secret.txt", tmp.resolve("secret.txt").toString(), "/etc/passwd", ".", ""}) {
            assertThatThrownBy(() -> ProjectFiles.resolve(project, p, true)).as(p).isInstanceOf(IllegalArgumentException.class);
        }
        assertThatThrownBy(() -> ProjectFiles.resolve(project, "../escape.xlsx", false)).hasMessageContaining("outside the project folder");
        assertThat(Files.exists(tmp.resolve("escape.xlsx"))).isFalse();
        assertThatThrownBy(() -> ProjectFiles.resolve(project, "a\0b", false)).hasMessageContaining("NUL");
        assertThatThrownBy(() -> ProjectFiles.resolve(null, "a", false)).hasMessageContaining("no project folder");
        assertThatThrownBy(() -> ProjectFiles.resolve(project, "missing.pdf", true)).hasMessageContaining("file not found: missing.pdf");
        Files.createDirectories(project.resolve("dir"));
        assertThatThrownBy(() -> ProjectFiles.resolve(project, "dir", false)).hasMessageContaining("is a folder");
        assertThatThrownBy(() -> ProjectFiles.resolve(project, "dir", true)).hasMessageContaining("file not found");
        assertThatThrownBy(() -> ProjectFiles.folder(project, "../out")).hasMessageContaining("outside the project folder");
    }

    @Test
    void symlinksCannotLeadOut() throws Exception {
        Path project = Files.createDirectories(tmp.resolve("project"));
        Path outside = Files.createDirectories(tmp.resolve("outside"));
        Files.writeString(outside.resolve("x.txt"), "x");
        try {
            Files.createSymbolicLink(project.resolve("link"), outside);
            Files.createSymbolicLink(project.resolve("file-link.txt"), outside.resolve("x.txt"));
        } catch (UnsupportedOperationException | java.io.IOException e) {
            assumeTrue(false, "no symbolic links here");
        }
        assertThatThrownBy(() -> ProjectFiles.resolve(project, "link/x.txt", true)).hasMessageContaining("outside the project folder");
        assertThatThrownBy(() -> ProjectFiles.resolve(project, "link/new.xlsx", false)).hasMessageContaining("outside the project folder");
        assertThatThrownBy(() -> ProjectFiles.resolve(project, "link/sub/new.xlsx", false)).hasMessageContaining("outside the project folder");
        assertThatThrownBy(() -> ProjectFiles.resolve(project, "file-link.txt", true)).hasMessageContaining("outside the project folder");
        assertThat(Files.exists(outside.resolve("sub"))).isFalse();
    }

    @Test
    void projectBehindASymlinkStillWorks() throws Exception {
        Path realProject = Files.createDirectories(tmp.resolve("real-project"));
        Files.writeString(realProject.resolve("a.txt"), "x");
        Path linked = tmp.resolve("linked-project");
        try {
            Files.createSymbolicLink(linked, realProject);
        } catch (UnsupportedOperationException | java.io.IOException e) {
            assumeTrue(false, "no symbolic links here");
        }
        assertThat(ProjectFiles.resolve(linked, "a.txt", true)).isEqualTo(realProject.toRealPath().resolve("a.txt"));
        assertThat(ProjectFiles.resolve(linked, linked.resolve("a.txt").toString(), true)).isEqualTo(realProject.toRealPath().resolve("a.txt"));
    }

    @Test
    void mailServerAddresses() {
        MailServer s = MailServer.parse("imaps://mail.example.test", "imap", "imaps");
        assertThat(s.port).isEqualTo(993);
        assertThat(s.ssl()).isTrue();
        assertThat(s.toString()).isEqualTo("imaps://mail.example.test:993");
        assertThat(MailServer.parse("SMTP://h:2525", "smtp").port).isEqualTo(2525);
        assertThat(MailServer.parse("smtp://h", "smtp").ssl()).isFalse();
        assertThat(MailServer.parse("pop3://h", "pop3").port).isEqualTo(110);
        assertThat(MailServer.parse("pop3s://h", "pop3s").ssl()).isTrue();
        assertThat(MailServer.parse("smtps://h", "smtps").port).isEqualTo(465);
        assertThat(MailServer.parse("imap://h/", "imap").port).isEqualTo(143);
        assertThatThrownBy(() -> MailServer.parse("imap://h:99999", "imap")).hasMessageContaining("port");
        assertThatThrownBy(() -> MailServer.parse("h:143", "imap")).hasMessageContaining("server must be");
        assertThatThrownBy(() -> MailServer.parse("imap://h?x=1", "imap")).hasMessageContaining("HOST[:PORT] only");
        assertThatThrownBy(() -> MailServer.parse("imap://a b", "imap")).hasMessageContaining("server must be");
        assertThatThrownBy(() -> MailServer.parse(null, "imap")).hasMessageContaining("server must be");
        // verifier minor 1: a refused address never echoes credentials written into it
        assertThatThrownBy(() -> MailServer.parse("imap://bob:hunter22@mail_host:143", "imap")).hasMessageNotContaining("hunter22").hasMessageContaining("//***@");
        assertThatThrownBy(() -> MailServer.parse("imap://bob:hunter22@mail.example.test", "imap")).hasMessageNotContaining("hunter22");
    }
}
