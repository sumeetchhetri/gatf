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

import java.io.IOException;
import java.io.StringWriter;
import java.io.UncheckedIOException;
import java.io.Writer;

import org.apache.velocity.app.VelocityEngine;
import org.apache.velocity.context.Context;

/**
 * Δ174: the workflow's Velocity engine, with {@code ${secret:...}} support. Velocity cannot parse the token, so each
 * template is shielded, evaluated and restored ({@link Secrets#finish}). A template without {@code $} or {@code #} takes the plain
 * path, so nothing changes for suites that use no secret refs.
 */
public class SecretAwareVelocityEngine extends VelocityEngine {

    @Override
    public boolean evaluate(Context context, Writer out, String logTag, String instring) {
        if (instring == null || (instring.indexOf('$') < 0 && instring.indexOf('#') < 0)) {
            return super.evaluate(context, out, logTag, instring);
        }
        Secrets.Shield s = Secrets.shield(instring);
        StringWriter w = new StringWriter();
        boolean ok;
        try {
            ok = super.evaluate(context, w, logTag, s == null ? instring : s.text());
        } catch (RuntimeException e) {
            // as before: what Velocity rendered before failing still reaches the writer (tokens put back, unresolved)
            write(out, s == null ? w.toString() : s.restoreTokens(w.toString()));
            throw e;
        }
        write(out, Secrets.finish(s, w.toString()));
        return ok;
    }

    private static void write(Writer out, String s) {
        try {
            out.write(s);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }
}
