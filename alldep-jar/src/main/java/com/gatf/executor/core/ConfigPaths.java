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
package com.gatf.executor.core;

import java.io.File;
import java.io.PrintStream;

/**
 * Δ240c: where a CLI run ({@code gatf test}, {@code -executor}, {@code -selenium}, {@code -validate-sel}) looks for a
 * config file and what its relative paths are relative to. Pure: no I/O other than {@code File.exists}.
 * <ul>
 * <li>An absolute config path is used as-is (it was joined onto the working directory, so it never loaded).</li>
 * <li>A {@code testCasesBasePath} / {@code outFilesBasePath} that is unset defaults to the config file's folder (it
 * was the working directory, so {@code gatf test /abs/cfg.json} or {@code gatf test sub/cfg.json} looked for
 * {@code testCaseDir} in the wrong place); a relative one resolves against that folder too.</li>
 * <li>Compatibility: when both bases are unset and {@code testCaseDir} exists only under the working directory, the
 * working directory stays the base, with one line saying so.</li>
 * </ul>
 */
public final class ConfigPaths {

    private ConfigPaths() {}

    /** The config file a name points at: absolute as-is, else relative to {@code baseDir} (null: the JVM's working directory). */
    public static File locate(String configFile, String baseDir) {
        File f = new File(configFile.trim());
        if (f.isAbsolute() || baseDir == null) return f;
        return new File(baseDir, configFile.trim());
    }

    /**
     * Anchors {@code cfg}'s base paths for a CLI run of the config file in {@code configDir}, started in {@code cwd}.
     * Returns the note printed to {@code warn} (null when none).
     */
    public static String anchor(GatfExecutorConfig cfg, File configDir, File cwd, PrintStream warn) {
        if (cfg == null || configDir == null) return null;
        File dir = configDir.getAbsoluteFile();
        String note = null;
        boolean bothUnset = cfg.getTestCasesBasePath() == null && cfg.getOutFilesBasePath() == null;
        File base = dir;
        if (bothUnset && cwd != null && !same(dir, cwd) && cfg.getTestCaseDir() != null && !cfg.getTestCaseDir().trim().isEmpty()) {
            String tcd = cfg.getTestCaseDir().trim();
            if (!new File(tcd).isAbsolute() && !new File(dir, tcd).exists() && new File(cwd, tcd).exists()) {
                base = cwd.getAbsoluteFile();
                note = "gatf: testCaseDir '" + tcd + "' is not next to " + dir + " but is in the working directory " + base
                        + "; using the working directory (set testCasesBasePath, or move the config, to silence this)";
            }
        }
        cfg.setTestCasesBasePath(resolve(cfg.getTestCasesBasePath(), dir, base));
        cfg.setOutFilesBasePath(resolve(cfg.getOutFilesBasePath(), dir, base));
        if (note != null && warn != null) warn.println(note);
        return note;
    }

    /** {@code value} unset → {@code dflt}; relative → under {@code dir}; absolute → unchanged. */
    static String resolve(String value, File dir, File dflt) {
        if (value == null || value.trim().isEmpty()) return dflt.getPath();
        File f = new File(value.trim());
        if (f.isAbsolute()) return value.trim();
        return new File(dir, value.trim()).toPath().normalize().toString();
    }

    private static boolean same(File a, File b) {
        try {
            return a.getCanonicalFile().equals(b.getCanonicalFile());
        } catch (java.io.IOException e) {
            return a.getAbsoluteFile().equals(b.getAbsoluteFile());
        }
    }
}
