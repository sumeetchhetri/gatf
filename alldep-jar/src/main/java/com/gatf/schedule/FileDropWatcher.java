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

import java.io.File;
import java.io.IOException;
import java.nio.file.FileSystems;
import java.nio.file.Files;
import java.nio.file.PathMatcher;
import java.nio.file.Paths;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Δ197: the file-drop trigger. Polls one directory (no {@code WatchService}: it misses events on network and container
 * mounts). A matching file fires once it is <em>stable</em>: seen on two consecutive polls with the same size and
 * modification time, so a half-copied file never starts a run. A fired file is moved into {@code <dir>/.processed/}
 * (renamed {@code name-2}, {@code name-3}... if taken), so it fires exactly once; dropping it again fires again.
 * Hidden files and directories are ignored.
 */
public final class FileDropWatcher {

    public static final String PROCESSED = ".processed";

    private final File dir;
    private final PathMatcher matcher;
    /** name → "size:mtime" seen on the previous poll. */
    private Map<String, String> last = new HashMap<>();

    public FileDropWatcher(File dir, String glob) {
        this.dir = dir;
        this.matcher = FileSystems.getDefault().getPathMatcher("glob:" + glob);
    }

    public File dir() {
        return dir;
    }

    /** One poll: returns the files claimed this time (already moved into {@code .processed}), oldest first. */
    public List<File> poll() throws IOException {
        return poll(Integer.MAX_VALUE);
    }

    /** As {@link #poll()}, claiming at most {@code max} files; stable files beyond that stay in place for a later poll. */
    public List<File> poll(int max) throws IOException {
        File[] fs = dir.listFiles();
        List<File> claimed = new ArrayList<>();
        Map<String, String> now = new HashMap<>();
        if (fs == null) {
            last = now;
            return claimed;
        }
        Arrays.sort(fs, (a, b) -> Long.compare(a.lastModified(), b.lastModified()));
        for (File f : fs) {
            String n = f.getName();
            if (n.startsWith(".") || !f.isFile() || !matcher.matches(Paths.get(n))) continue;
            String sig = f.length() + ":" + f.lastModified();
            if (sig.equals(last.get(n)) && claimed.size() < max) {
                File moved = claim(f);
                if (moved != null) {
                    claimed.add(moved);
                    continue;
                }
            }
            now.put(n, sig);
        }
        last = now;
        return claimed;
    }

    private File claim(File f) throws IOException {
        File done = new File(dir, PROCESSED);
        Files.createDirectories(done.toPath());
        String n = f.getName();
        for (int k = 1; k < 10000; k++) {
            File to = new File(done, k == 1 ? n : n + "-" + k);
            if (to.exists()) continue;
            try {
                Files.move(f.toPath(), to.toPath(), StandardCopyOption.ATOMIC_MOVE);
                return to;
            } catch (java.nio.file.FileAlreadyExistsException e) {
                continue;
            } catch (java.nio.file.NoSuchFileException e) {
                return null;   // someone else took it between list and move
            }
        }
        throw new IOException("too many processed files named " + n + " in " + done);
    }
}
