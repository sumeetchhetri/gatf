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

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.InvalidPathException;
import java.nio.file.LinkOption;
import java.nio.file.Path;

/**
 * Δ194: every file a document step reads or writes stays inside the project folder (the test-cases base path).
 * Relative paths resolve against it; absolute paths are allowed only when they point inside it. Symbolic links are
 * resolved first, so a link inside the project cannot lead out of it.
 */
public final class ProjectFiles {

    private ProjectFiles() {}

    /**
     * Resolve {@code path} under {@code projectDir}.
     *
     * @param mustExist true to read (the file must exist and be a regular file); false to write (the parent folders
     *                  are created inside the project when missing)
     */
    public static Path resolve(Path projectDir, String path, boolean mustExist) {
        if (projectDir == null) throw new IllegalArgumentException("no project folder to resolve '" + path + "' against");
        if (path == null || path.trim().isEmpty()) throw new IllegalArgumentException("empty file path");
        if (path.indexOf('\0') >= 0) throw new IllegalArgumentException("file path holds a NUL character");
        Path abs = projectDir.toAbsolutePath().normalize();
        Path base;
        try {
            base = Files.exists(abs) ? abs.toRealPath() : abs;
        } catch (IOException e) {
            throw new IllegalArgumentException("project folder " + projectDir + " is not readable");
        }
        Path p;
        try {
            p = Path.of(path.trim());
        } catch (InvalidPathException e) {
            throw new IllegalArgumentException("invalid file path '" + path + "'");
        }
        if (!p.isAbsolute()) p = base.resolve(p);
        p = p.toAbsolutePath().normalize();
        // an absolute path may name the project the way it was configured (through a link) or its real location
        if (!p.startsWith(base) && !p.startsWith(abs)) throw outside(path);
        // follow links on the deepest existing ancestor (or the file itself)
        Path existing = p;
        while (existing != null && !Files.exists(existing, LinkOption.NOFOLLOW_LINKS)) existing = existing.getParent();
        if (existing == null) throw outside(path);
        try {
            Path real = existing.toRealPath();
            if (!real.startsWith(base)) throw outside(path);
            p = real.resolve(existing.relativize(p)).normalize();
        } catch (java.nio.file.NoSuchFileException e) {
            // a dangling link: refuse it, saying where it points when that is outside
            try {
                if (Files.isSymbolicLink(existing)) {
                    Path target = existing.getParent().resolve(Files.readSymbolicLink(existing)).toAbsolutePath().normalize();
                    if (!target.startsWith(base)) throw outside(path);
                    throw new IllegalArgumentException("'" + base.relativize(existing) + "' is a link to a missing file");
                }
            } catch (IOException e2) {
                // fall through
            }
            throw new IllegalArgumentException("cannot resolve '" + path + "' (" + e.getClass().getSimpleName() + ")");
        } catch (IOException e) {
            throw new IllegalArgumentException("cannot resolve '" + path + "' (" + e.getClass().getSimpleName() + ")");
        }
        if (!p.startsWith(base) || p.equals(base)) throw outside(path);
        if (mustExist) {
            if (!Files.isRegularFile(p)) throw new IllegalArgumentException("file not found: " + base.relativize(p));
        } else {
            if (Files.isDirectory(p)) throw new IllegalArgumentException("'" + base.relativize(p) + "' is a folder, not a file");
            try {
                Files.createDirectories(p.getParent());
            } catch (IOException e) {
                throw new IllegalArgumentException("cannot create the folder for " + base.relativize(p) + " (" + e.getClass().getSimpleName() + ")");
            }
        }
        return p;
    }

    /** As {@link #resolve} for a folder to write into (created when missing). */
    public static Path folder(Path projectDir, String path) {
        Path probe = resolve(projectDir, path.trim().replaceAll("[/\\\\]+$", "") + "/.gatf-probe", false);
        return probe.getParent();
    }

    /** The project-relative form of {@code p}, for messages and traces. */
    public static String rel(Path projectDir, Path p) {
        try {
            Path base = projectDir.toAbsolutePath().normalize();
            base = Files.exists(base) ? base.toRealPath() : base;
            return p.startsWith(base) ? base.relativize(p).toString().replace('\\', '/') : p.getFileName().toString();
        } catch (IOException e) {
            return p.getFileName().toString();
        }
    }

    private static IllegalArgumentException outside(String path) {
        return new IllegalArgumentException("'" + path + "' is outside the project folder; document steps only read and write files inside it");
    }
}
