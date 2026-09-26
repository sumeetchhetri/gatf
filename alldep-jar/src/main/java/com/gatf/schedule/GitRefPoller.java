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

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.TimeUnit;
import java.util.regex.Pattern;

/**
 * Δ197: the git-ref trigger. Polls {@code git ls-remote} for one branch or tag and reports when its commit changes. The
 * first successful poll only records the current commit (a server restart does not start a run); every later change fires
 * once. {@code git} runs with prompts off, a 30 s timeout and {@code GIT_ALLOW_PROTOCOL=file:git:http:https:ssh} (no
 * {@code ext::}), and the repository and ref are validated so neither can be read as an option.
 */
public final class GitRefPoller {

    /** Returns the commit the ref points at (empty when the ref does not exist); throws on a git failure. */
    @FunctionalInterface
    public interface LsRemote {
        Optional<String> resolve(String repo, String ref) throws IOException;
    }

    private static final Pattern REF = Pattern.compile("[A-Za-z0-9._][A-Za-z0-9._/-]{0,199}");
    private static final Pattern SCHEME = Pattern.compile("(?i)([a-z][a-z0-9+.-]*)://.*");

    static long TIMEOUT_SECONDS = 30;

    private final String repo, ref;
    private final LsRemote ls;
    private String seen;

    public GitRefPoller(String repo, String ref, LsRemote ls) {
        this.repo = repo;
        this.ref = ref;
        this.ls = ls;
    }

    /** Null when usable, otherwise why not. */
    public static String checkArgs(String repo, String ref) {
        if (repo == null || repo.trim().isEmpty()) return "repo is required";
        if (repo.startsWith("-") || repo.chars().anyMatch(c -> c < 0x20 || c == 0x7f || c == ' ')) return "repo must not start with - or contain spaces";
        if (repo.contains("::")) return "repo must not use a git remote helper (ext::, fd::...)";
        java.util.regex.Matcher m = SCHEME.matcher(repo);
        if (m.matches()) {
            String s = m.group(1).toLowerCase();
            if (!(s.equals("https") || s.equals("http") || s.equals("ssh") || s.equals("git") || s.equals("file"))) {
                return "repo scheme must be https, http, ssh, git or file";
            }
        }
        if (ref == null || !REF.matcher(ref).matches() || ref.contains("..") || ref.endsWith(".lock")) {
            return "ref must be a branch or tag name such as main or refs/tags/v1";
        }
        return null;
    }

    /** One poll: the new commit when the ref moved since the last successful poll, otherwise empty. */
    public Optional<String> poll() throws IOException {
        Optional<String> sha = ls.resolve(repo, ref);
        if (!sha.isPresent()) return Optional.empty();
        String prev = seen;
        seen = sha.get();
        if (prev == null || prev.equals(seen)) return Optional.empty();
        return sha;
    }

    public String lastSeen() {
        return seen;
    }

    /** The real {@code git ls-remote}; the {@code git} binary must be on the PATH. */
    public static Optional<String> gitLsRemote(String repo, String ref) throws IOException {
        String why = checkArgs(repo, ref);
        if (why != null) throw new IOException(why);
        ProcessBuilder pb = new ProcessBuilder("git", "ls-remote", "--", repo, ref);
        pb.environment().put("GIT_TERMINAL_PROMPT", "0");
        pb.environment().put("GIT_ALLOW_PROTOCOL", "file:git:http:https:ssh");
        pb.environment().put("GIT_SSH_COMMAND", "ssh -o BatchMode=yes");
        pb.redirectErrorStream(true);
        Process p = pb.start();
        p.getOutputStream().close();
        // drain on a side thread so a remote that never answers cannot block past the timeout
        byte[][] box = new byte[1][];
        Thread drain = new Thread(() -> {
            try (InputStream in = p.getInputStream()) {
                box[0] = readCapped(in, 1 << 20);
            } catch (IOException e) {
                box[0] = new byte[0];
            }
        }, "gatf-git-ls-remote-out");
        drain.setDaemon(true);
        drain.start();
        try {
            if (!p.waitFor(TIMEOUT_SECONDS, TimeUnit.SECONDS)) {
                kill(p);
                throw new IOException("git ls-remote timed out after " + TIMEOUT_SECONDS + " s");
            }
            drain.join(5000);
        } catch (InterruptedException e) {
            kill(p);
            Thread.currentThread().interrupt();
            throw new IOException("interrupted");
        }
        byte[] out = box[0] == null ? new byte[0] : box[0];
        String text = new String(out, StandardCharsets.UTF_8);
        if (p.exitValue() != 0) {
            String first = text.trim().isEmpty() ? "" : text.trim().split("\\R", 2)[0];
            throw new IOException("git ls-remote exited " + p.exitValue() + ": " + ScheduleRedactor.mask(first));
        }
        return pick(text, ref);
    }

    /**
     * Kills git and its helpers ({@code git-remote-http} and the like hold the output pipe open), then closes the pipe so
     * the drain thread ends too.
     */
    private static void kill(Process p) {
        p.descendants().forEach(ProcessHandle::destroyForcibly);
        p.destroyForcibly();
        try {
            p.getInputStream().close();
        } catch (IOException ignored) {
        }
    }

    /** Picks the commit for {@code ref} from ls-remote output: exact name, then refs/heads/, then refs/tags/. */
    static Optional<String> pick(String lsRemoteOutput, String ref) {
        List<String> want = new ArrayList<>();
        want.add(ref);
        if (!ref.startsWith("refs/")) {
            want.add("refs/heads/" + ref);
            want.add("refs/tags/" + ref);
        }
        String[] lines = lsRemoteOutput.split("\\R");
        for (String w : want) {
            for (String line : lines) {
                int tab = line.indexOf('\t');
                if (tab != 40 && tab != 64) continue;
                if (line.substring(tab + 1).trim().equals(w)) return Optional.of(line.substring(0, tab));
            }
        }
        return Optional.empty();
    }

    private static byte[] readCapped(InputStream in, int cap) throws IOException {
        ByteArrayOutputStream b = new ByteArrayOutputStream();
        byte[] buf = new byte[8192];
        int n;
        while ((n = in.read(buf)) > 0) {
            if (b.size() < cap) b.write(buf, 0, Math.min(n, cap - b.size()));
        }
        return b.toByteArray();
    }
}
