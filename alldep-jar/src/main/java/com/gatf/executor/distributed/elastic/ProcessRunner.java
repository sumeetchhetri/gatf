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
package com.gatf.executor.distributed.elastic;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.concurrent.TimeUnit;

/**
 * Δ196: runs the docker / kubectl CLI. Injectable so tests drive the backends with a fake CLI or an in-memory fake.
 * The default never goes through a shell: arguments are passed as a list.
 */
@FunctionalInterface
public interface ProcessRunner {

    /** Exit code (-1 on timeout or a failure to start) and the combined stdout + stderr. */
    record Result(int code, String output) {
        public boolean ok() {
            return code == 0;
        }
    }

    /**
     * @param stdin bytes for the process's stdin (null: none)
     */
    Result run(List<String> argv, byte[] stdin, long timeoutMs);

    /** The real one: ProcessBuilder, no shell, stdout and stderr merged, killed on timeout. */
    ProcessRunner SYSTEM = (argv, stdin, timeoutMs) -> {
        Process p;
        try {
            p = new ProcessBuilder(argv).redirectErrorStream(true).start();
        } catch (IOException e) {
            return new Result(-1, "cannot start " + argv.get(0) + ": " + e.getMessage());
        }
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        Thread reader = new Thread(() -> {
            try (InputStream in = p.getInputStream()) {
                in.transferTo(out);
            } catch (IOException ignored) {
                // the process went away; what was read is kept
            }
        }, "gatf-elastic-cli");
        reader.setDaemon(true);
        reader.start();
        try (OutputStream os = p.getOutputStream()) {
            if (stdin != null) os.write(stdin);
        } catch (IOException ignored) {
            // the CLI closed stdin early; its exit code says what happened
        }
        try {
            if (!p.waitFor(timeoutMs, TimeUnit.MILLISECONDS)) {
                p.destroyForcibly();
                reader.join(1000);
                return new Result(-1, out.toString(StandardCharsets.UTF_8) + "\n(timed out after " + timeoutMs + " ms)");
            }
            reader.join(5000);
            return new Result(p.exitValue(), out.toString(StandardCharsets.UTF_8));
        } catch (InterruptedException e) {
            p.destroyForcibly();
            Thread.currentThread().interrupt();
            return new Result(-1, "interrupted");
        }
    };
}
