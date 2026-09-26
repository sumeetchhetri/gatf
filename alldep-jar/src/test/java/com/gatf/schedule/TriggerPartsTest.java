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
package com.gatf.schedule;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.TimeUnit;

import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** Δ197: file drop watcher, git ref poller, secret references and masking, run history persistence. */
class TriggerPartsTest {

    @Test
    void fileDropNeedsTwoStableSightingsAndClaimsOnce(@TempDir Path dir) throws Exception {
        FileDropWatcher w = new FileDropWatcher(dir.toFile(), "*.json");
        Path f = dir.resolve("a.json");
        Files.write(f, "1".getBytes(StandardCharsets.UTF_8));
        assertThat(w.poll()).isEmpty();
        Files.write(f, "12".getBytes(StandardCharsets.UTF_8));   // still being written: size changed
        assertThat(w.poll()).isEmpty();
        List<File> got = w.poll();
        assertThat(got).extracting(File::getName).containsExactly("a.json");
        assertThat(f).doesNotExist();
        assertThat(w.poll()).isEmpty();
        // the same name dropped again fires again and does not overwrite the first
        Files.write(f, "3".getBytes(StandardCharsets.UTF_8));
        w.poll();
        assertThat(w.poll()).extracting(File::getName).containsExactly("a.json-2");
        assertThat(dir.resolve(".processed/a.json")).hasContent("12");
    }

    @Test
    void fileDropIgnoresHiddenDirectoriesAndOtherNames(@TempDir Path dir) throws Exception {
        FileDropWatcher w = new FileDropWatcher(dir.toFile(), "*.json");
        Files.write(dir.resolve(".hidden.json"), "1".getBytes(StandardCharsets.UTF_8));
        Files.createDirectories(dir.resolve("sub.json"));
        Files.write(dir.resolve("x.txt"), "1".getBytes(StandardCharsets.UTF_8));
        w.poll();
        assertThat(w.poll()).isEmpty();
        assertThat(new FileDropWatcher(dir.resolve("missing").toFile(), "*").poll()).isEmpty();
    }

    @Test
    void gitArgumentsCannotBecomeOptionsOrHelpers() {
        assertThat(GitRefPoller.checkArgs("https://github.com/a/b.git", "main")).isNull();
        assertThat(GitRefPoller.checkArgs("git@github.com:a/b.git", "refs/tags/v1.2")).isNull();
        assertThat(GitRefPoller.checkArgs("/srv/repo", "release/2026-11")).isNull();
        assertThat(GitRefPoller.checkArgs("--upload-pack=touch /tmp/x", "main")).isNotNull();
        assertThat(GitRefPoller.checkArgs("ext::sh -c touch% /tmp/x", "main")).isNotNull();
        assertThat(GitRefPoller.checkArgs("fd::3", "main")).isNotNull();
        assertThat(GitRefPoller.checkArgs("gopher://x/y", "main")).isNotNull();
        assertThat(GitRefPoller.checkArgs("https://x/y", "--exec=x")).isNotNull();
        assertThat(GitRefPoller.checkArgs("https://x/y", "a..b")).isNotNull();
        assertThat(GitRefPoller.checkArgs("https://x/y", "main\nx")).isNotNull();
        assertThat(GitRefPoller.checkArgs("", "main")).isNotNull();
    }

    @Test
    void lsRemoteOutputPicksExactThenHeadsThenTags() {
        String out = "1111111111111111111111111111111111111111\trefs/heads/main\n"
                + "2222222222222222222222222222222222222222\trefs/tags/main\n"
                + "3333333333333333333333333333333333333333\trefs/heads/feature/main\n";
        assertThat(GitRefPoller.pick(out, "main")).contains("1111111111111111111111111111111111111111");
        assertThat(GitRefPoller.pick(out, "refs/tags/main")).contains("2222222222222222222222222222222222222222");
        assertThat(GitRefPoller.pick(out, "other")).isEmpty();
        assertThat(GitRefPoller.pick("garbage\n", "main")).isEmpty();
    }

    @Test
    void pollerBaselinesThenReportsMoves() throws Exception {
        String[] sha = { null };
        GitRefPoller p = new GitRefPoller("r", "main", (r, f) -> Optional.ofNullable(sha[0]));
        assertThat(p.poll()).isEmpty();          // ref missing
        sha[0] = "a";
        assertThat(p.poll()).isEmpty();          // first sight
        assertThat(p.poll()).isEmpty();
        sha[0] = "b";
        assertThat(p.poll()).contains("b");
        assertThat(p.lastSeen()).isEqualTo("b");
    }

    @Test
    void realGitLsRemoteAgainstALocalRepo(@TempDir Path dir) throws Exception {
        Assumptions.assumeTrue(gitAvailable(), "git not on PATH");
        git(dir, "init", "-q", "-b", "main");
        git(dir, "-c", "user.email=t@t", "-c", "user.name=t", "commit", "-q", "--allow-empty", "-m", "one");
        Optional<String> first = GitRefPoller.gitLsRemote(dir.toString(), "main");
        assertThat(first).isPresent();
        assertThat(first.get()).hasSize(40);
        GitRefPoller p = new GitRefPoller(dir.toString(), "main", GitRefPoller::gitLsRemote);
        assertThat(p.poll()).isEmpty();
        git(dir, "-c", "user.email=t@t", "-c", "user.name=t", "commit", "-q", "--allow-empty", "-m", "two");
        assertThat(p.poll()).isPresent().get().isNotEqualTo(first.get());
        assertThat(GitRefPoller.gitLsRemote(dir.toString(), "nope")).isEmpty();
        assertThatThrownBy(() -> GitRefPoller.gitLsRemote(dir.resolve("missing").toString(), "main")).isInstanceOf(IOException.class)
                .hasMessageContaining("git ls-remote exited");
        assertThatThrownBy(() -> GitRefPoller.gitLsRemote("--help", "main")).hasMessageContaining("must not start with -");
    }

    static boolean gitAvailable() {
        try {
            return new ProcessBuilder("git", "--version").start().waitFor(10, TimeUnit.SECONDS);
        } catch (Exception e) {
            return false;
        }
    }

    static void git(Path dir, String... args) throws Exception {
        String[] cmd = new String[args.length + 1];
        cmd[0] = "git";
        System.arraycopy(args, 0, cmd, 1, args.length);
        Process p = new ProcessBuilder(cmd).directory(dir.toFile()).redirectErrorStream(true).start();
        p.getInputStream().readAllBytes();
        assertThat(p.waitFor()).isZero();
    }

    @Test
    void secretReferencesResolveAndAreMasked(@TempDir Path root) throws Exception {
        assertThat(SecretRef.isReference("env:HOOK")).isTrue();
        assertThat(SecretRef.isReference("file:secrets/hook")).isTrue();
        assertThat(SecretRef.isReference("hunter2-literal-secret")).isFalse();
        assertThat(SecretRef.isReference("env:")).isFalse();
        assertThat(SecretRef.isReference("env:A B")).isFalse();
        String v = SecretRef.resolve("env:HOOK", root.toFile(), Map.of("HOOK", " env-secret-value-123 \n"));
        assertThat(v).isEqualTo("env-secret-value-123");
        Files.createDirectories(root.resolve("secrets"));
        Files.write(root.resolve("secrets/hook"), "file-secret-value-456\n".getBytes(StandardCharsets.UTF_8));
        assertThat(SecretRef.resolve("file:secrets/hook", root.toFile(), Map.of())).isEqualTo("file-secret-value-456");
        assertThat(ScheduleRedactor.mask("a env-secret-value-123 b file-secret-value-456")).isEqualTo("a *** b ***");
        assertThatThrownBy(() -> SecretRef.resolve("env:MISSING", root.toFile(), Map.of())).hasMessageContaining("not set");
        assertThatThrownBy(() -> SecretRef.resolve("env:SHORT", root.toFile(), Map.of("SHORT", "short"))).hasMessageContaining("shorter than 16");
        assertThatThrownBy(() -> SecretRef.resolve("plain", root.toFile(), Map.of())).hasMessageContaining("not a secret reference");
    }

    @Test
    void urlCredentialsAreMasked() {
        assertThat(ScheduleRedactor.mask("fetch https://bot:tok3n@git.example.com/a.git failed"))
                .isEqualTo("fetch https://***@git.example.com/a.git failed");
        assertThat(ScheduleRedactor.mask("ssh://git@host/x")).isEqualTo("ssh://***@host/x");
        assertThat(ScheduleRedactor.mask("no url here")).isEqualTo("no url here");
        assertThat(ScheduleRedactor.mask(null)).isNull();
    }

    static RunRecord rec(String id, String sid, RunRecord.Status st) {
        RunRecord r = new RunRecord();
        r.id = id;
        r.scheduleId = sid;
        r.status = st;
        r.trigger = RunRecord.Trigger.MANUAL;
        return r;
    }

    @Test
    void historyPersistsTrimsAndClosesInterruptedRuns(@TempDir Path root) throws Exception {
        File f = root.resolve("h.jsonl").toFile();
        ScheduleHistory h = new ScheduleHistory(f, 3);
        h.put(rec("1", "a", RunRecord.Status.PASSED));
        h.put(rec("2", "a", RunRecord.Status.FAILED));
        h.put(rec("3", "b", RunRecord.Status.PASSED));
        h.put(rec("4", "a", RunRecord.Status.RUNNING));
        assertThat(h.list(null, 10)).extracting(r -> r.id).containsExactly("4", "3", "2");
        assertThat(h.list("a", 10)).extracting(r -> r.id).containsExactly("4", "2");
        assertThat(h.lastFinished("a", "4").id).isEqualTo("2");
        RunRecord upd = rec("3", "b", RunRecord.Status.ERROR);
        h.put(upd);
        assertThat(h.list("b", 1).get(0).status).isEqualTo(RunRecord.Status.ERROR);
        Files.write(f.toPath(), (new String(Files.readAllBytes(f.toPath()), StandardCharsets.UTF_8) + "not json\n").getBytes(StandardCharsets.UTF_8));
        ScheduleHistory again = new ScheduleHistory(f, 3);
        List<RunRecord> l = again.list(null, 10);
        assertThat(l).extracting(r -> r.id).containsExactly("4", "3", "2");
        assertThat(l.get(0).status).isEqualTo(RunRecord.Status.ERROR);
        assertThat(l.get(0).message).contains("stopped before");
        // stored copies are isolated from the caller
        RunRecord mine = rec("9", "c", RunRecord.Status.QUEUED);
        again.put(mine);
        mine.status = RunRecord.Status.PASSED;
        assertThat(again.list("c", 1).get(0).status).isEqualTo(RunRecord.Status.QUEUED);
    }
}
