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

import java.io.File;
import java.util.ArrayList;
import java.util.List;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;

/**
 * Δ174: the run-start check. Called from {@code AcceptanceTestContext.validateAndInit}, before any test: it arms
 * log masking, then resolves every {@code ${secret:...}} ref in the executor config and the suite's text files. Any
 * ref that cannot be resolved (a missing env var or file, Vault unreachable or denied) stops the run with one clear
 * message that names the ref and never a value.
 */
public final class SecretPreflight {

    static final int MAX_FILES = 20000;
    /** Start of the current run (set by the first {@link #run} of a run, cleared by {@link #sweep}); null between runs. */
    private static volatile Long runStart = null;

    private SecretPreflight() {}

    /**
     * @param config        the executor config (scanned as JSON: global variables, base URL, headers, ...)
     * @param testCasesBase the test-cases base path (scanned recursively; also the base for relative file refs)
     * @param outDir        skipped while scanning
     * @param realRun       false for contexts that are not a run (validation, transpile, the debuggee): masking is
     *                      armed and file refs get their base dir, but nothing is resolved up front
     * @return the number of distinct refs resolved
     */
    public static int run(Object config, File testCasesBase, File outDir, boolean realRun) {
        return run(config, testCasesBase, testCasesBase, outDir, realRun);
    }

    /** As above; {@code scanRoot} is the dir scanned for refs (the test-case dir), {@code testCasesBase} the file-ref base. */
    public static int run(Object config, File testCasesBase, File scanRoot, File outDir, boolean realRun) {
        LogMasking.arm();
        if (testCasesBase != null) Secrets.configure(testCasesBase.toPath());
        if (!realRun) return 0;
        if (runStart == null) {   // once per run (retry rounds re-enter); mtimes can be coarse
            runStart = System.currentTimeMillis() - 2000;
            Secrets.newRun();
        }
        List<String> texts = new ArrayList<>();
        if (config != null) {
            try {
                texts.add(new ObjectMapper().disable(SerializationFeature.FAIL_ON_EMPTY_BEANS).writeValueAsString(config));
            } catch (Exception ignored) {
                // a config that does not serialise is still scanned through its files below
            }
        }
        texts.addAll(Secrets.suiteTexts(scanRoot, outDir, MAX_FILES));
        try {
            int n = Secrets.preflight(texts);
            if (Redactor.active()) LogMasking.install(); // re-front appenders added by a log4j reconfiguration
            if (Redactor.tooShortSeen()) {
                org.apache.logging.log4j.LogManager.getLogger(SecretPreflight.class).warn("A secret value shorter than "
                        + Redactor.MIN_LENGTH + " characters cannot be masked; it may appear in reports, traces and logs");
            }
            return n;
        } catch (SecretException e) {
            throw new SecretException("Secret refs could not be resolved, so no test was run: " + e.getMessage(), e);
        }
    }

    /** {@code path} as a dir, or null when unset (a distributed node without a test-cases base path). */
    public static File dir(String path) {
        return path == null || path.isBlank() ? null : new File(path.trim());
    }

    /**
     * The end-of-run sweep over {@code outDir} (files written since the run's first {@link #run}). A no-op without
     * secrets or when no real run started.
     */
    public static int sweep(File outDir) {
        Long since = runStart;
        runStart = null;
        return outDir == null || since == null ? 0 : OutputSweep.sweep(outDir.toPath(), since);
    }
}
