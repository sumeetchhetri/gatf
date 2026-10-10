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
package com.gatf.notify;

import java.io.File;
import java.util.regex.Matcher;

import com.gatf.secret.Redactor;
import com.gatf.secret.SecretException;
import com.gatf.secret.SecretRef;
import com.gatf.secret.Secrets;

/**
 * Δ198: resolves the {@code ${secret:...}} references of a notify file through Δ174's {@link Secrets}, which registers
 * every value with the global {@link Redactor}. A relative {@code file:} path is read from the server root (where
 * {@code gatf-notify.json} lives), not from the test-cases folder.
 */
final class NotifySecrets {

    private NotifySecrets() {}

    /** Every reference in {@code text} replaced by its value. A failure says which reference, never a value. */
    static String expand(String text, File root) throws Notifier.Permanent {
        if (!SecretRef.present(text)) return text;
        Matcher m = SecretRef.TOKEN.matcher(text);
        StringBuilder b = new StringBuilder();
        while (m.find()) m.appendReplacement(b, Matcher.quoteReplacement(resolve(m.group(1), root)));
        m.appendTail(b);
        return b.toString();
    }

    static String resolve(String body, File root) throws Notifier.Permanent {
        try {
            SecretRef ref = SecretRef.parse(body);
            String b = body;
            if (ref.source == SecretRef.Source.FILE && root != null && !new File(ref.locator).isAbsolute()) {
                b = "file:" + new File(root, ref.locator).getAbsolutePath();
            }
            String v = Secrets.resolve(b);
            if (v == null || v.isEmpty()) throw new Notifier.Permanent("secret ${secret:" + body + "} is empty");
            return v;
        } catch (SecretException e) {
            throw new Notifier.Permanent(Redactor.mask(e.getMessage()));
        }
    }
}
