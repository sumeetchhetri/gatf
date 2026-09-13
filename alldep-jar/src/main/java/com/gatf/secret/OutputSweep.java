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
package com.gatf.secret;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.Enumeration;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.stream.Stream;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;
import java.util.zip.ZipOutputStream;

/**
 * Δ174: file-level masking. {@link #maskEntry} is the rule every file writer uses (by name: JSON-safe for
 * {@code .json/.ndjson/.har/.cpuprofile}, skipped for images and video, plain otherwise); {@link #sweep} applies it
 * to every file a run wrote under its out dir (reports, CI results, trace zips) as the last step of the run, so a
 * writer that has no mask of its own still never leaves a secret behind. Log files are left to {@link LogMasking}.
 */
public final class OutputSweep {

    private static final Set<String> SKIP = Set.of("png", "jpg", "jpeg", "gif", "webp", "bmp", "ico", "mp4", "webm",
            "avi", "mov", "woff", "woff2", "ttf", "otf", "class", "jar", "gz", "tgz", "7z", "log");
    private static final Set<String> JSON = Set.of("json", "ndjson", "har", "cpuprofile", "map");

    private OutputSweep() {}

    static String ext(String name) {
        String n = name.replace('\\', '/');
        n = n.substring(n.lastIndexOf('/') + 1);
        int d = n.lastIndexOf('.');
        return d < 0 ? "" : n.substring(d + 1).toLowerCase(Locale.ROOT);
    }

    /** The masked bytes of a file called {@code name}; {@code bytes} itself when nothing matched or it is skipped. */
    public static byte[] maskEntry(String name, byte[] bytes) {
        if (!Redactor.active()) return bytes;
        String e = ext(name);
        if (SKIP.contains(e)) return bytes;
        return Redactor.maskBytes(bytes, JSON.contains(e));
    }

    /**
     * Mask every file under {@code outDir} modified at or after {@code sinceMillis}; zips are rewritten entry by
     * entry. A no-op while nothing is registered. Returns the number of files changed.
     */
    public static int sweep(Path outDir, long sinceMillis) {
        if (!Redactor.active() || outDir == null || !Files.isDirectory(outDir)) return 0;
        List<Path> files = new ArrayList<>();
        try (Stream<Path> w = Files.walk(outDir)) {
            w.filter(Files::isRegularFile).filter(p -> {
                try { return Files.getLastModifiedTime(p).toMillis() >= sinceMillis; } catch (IOException e) { return false; }
            }).forEach(files::add);
        } catch (IOException | RuntimeException e) {
            return 0;
        }
        int changed = 0;
        for (Path p : files) {
            try {
                if (ext(p.toString()).equals("zip")) {
                    if (sweepZip(p)) changed++;
                } else if (!SKIP.contains(ext(p.toString()))) {
                    byte[] b = Files.readAllBytes(p);
                    byte[] m = maskEntry(p.toString(), b);
                    if (m != b) { replace(p, m); changed++; }
                }
            } catch (IOException | RuntimeException ignored) { }
        }
        return changed;
    }

    /** Rewrite a zip with every entry masked; untouched when no entry changes. */
    static boolean sweepZip(Path zip) throws IOException {
        boolean any = false;
        Path tmp = zip.resolveSibling(zip.getFileName() + ".masking");
        try (ZipFile zf = new ZipFile(zip.toFile()); OutputStream fo = Files.newOutputStream(tmp);
             ZipOutputStream zo = new ZipOutputStream(fo)) {
            Enumeration<? extends ZipEntry> en = zf.entries();
            while (en.hasMoreElements()) {
                ZipEntry e = en.nextElement();
                ZipEntry ne = new ZipEntry(e.getName());
                if (e.getTime() >= 0) ne.setTime(e.getTime());
                zo.putNextEntry(ne);
                if (!e.isDirectory()) {
                    byte[] b;
                    try (InputStream in = zf.getInputStream(e)) { b = readAll(in); }
                    byte[] m = ext(e.getName()).equals("zip") ? b : maskEntry(e.getName(), b);
                    if (m != b) any = true;
                    zo.write(m);
                }
                zo.closeEntry();
            }
        } catch (IOException | RuntimeException e) {
            Files.deleteIfExists(tmp);
            throw e;
        }
        if (any) Files.move(tmp, zip, StandardCopyOption.REPLACE_EXISTING);
        else Files.deleteIfExists(tmp);
        return any;
    }

    private static byte[] readAll(InputStream in) throws IOException {
        ByteArrayOutputStream o = new ByteArrayOutputStream();
        in.transferTo(o);
        return o.toByteArray();
    }

    private static void replace(Path p, byte[] b) throws IOException {
        Path tmp = p.resolveSibling(p.getFileName() + ".masking");
        Files.write(tmp, b);
        Files.move(tmp, p, StandardCopyOption.REPLACE_EXISTING);
    }
}
