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
import java.io.OutputStream;
import java.io.PrintStream;

/**
 * Δ174: a {@link PrintStream} that masks registered secrets before the bytes reach the wrapped stream. Output is held
 * until a newline or a flush, so a value printed in one call is masked whole; a long line without a newline is
 * flushed (masked) every {@link #MAX_HOLD} bytes.
 */
final class MaskingPrintStream extends PrintStream {

    static final int MAX_HOLD = 64 * 1024;

    MaskingPrintStream(PrintStream target) {
        super(new LineMasker(target), false);   // not autoflush: PrintStream would flush (and drain) after every print
    }

    private static final class LineMasker extends OutputStream {
        private final PrintStream target;
        private final ByteArrayOutputStream buf = new ByteArrayOutputStream();

        LineMasker(PrintStream target) { this.target = target; }

        @Override
        public synchronized void write(int b) {
            buf.write(b);
            if (b == '\n' || buf.size() >= MAX_HOLD) drain();
        }

        @Override
        public synchronized void write(byte[] b, int off, int len) {
            for (int i = 0; i < len; i++) write(b[off + i]);
        }

        @Override
        public synchronized void flush() {
            drain();
            target.flush();
        }

        @Override
        public synchronized void close() throws IOException {
            flush();
        }

        private void drain() {
            if (buf.size() == 0) return;
            byte[] out = Redactor.maskBytes(buf.toByteArray(), false);
            buf.reset();
            target.write(out, 0, out.length);
            target.flush();
        }
    }
}
