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
package com.gatf.selenium;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

/**
 * Δ182 pin, messaging + network family (HttpCommand, MailCommand, NetworkAPIInterceptCommand): each line's parse result (class tree, toCmd() and javacode()), or its
 * parse error, exactly as the nested Command classes produced it before the move. Generated from a probe of the
 * base build and first run green against the base; UUIDs and nanoTime screenshot names are normalised.
 */
class Delta182MessagingPinTest {

    static String dump(Command c) {
        StringBuilder b = new StringBuilder(c.getClass().getSimpleName()).append('{').append(c.toCmd()).append(" => ").append(c.javacode()).append('}');
        if (c.children != null && !c.children.isEmpty()) {
            b.append('[');
            for (Command k : c.children) b.append(dump(k)).append(';');
            b.append(']');
        }
        return b.toString();
    }

    static String norm(String s) {
        return s == null ? null : s.replaceAll("[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}", "<uuid>")
                .replaceAll("[0-9]{10,}\\.png", "<n>.png");
    }

    static String run(String line) {
        CommandState st = new CommandState();
        try {
            Command c = Command.parse(new Object[] { line, 3, new java.io.File("t.sel"), "", st, "t.sel" }, st, null);
            return c == null ? "NULL" : norm(dump(c));
        } catch (Throwable t) {
            // a NullPointerException is pinned by type only: its helpful-NPE text depends on JVM flags
            return t instanceof NullPointerException ? "ERR:NullPointerException" : "ERR:" + t.getClass().getSimpleName() + ":" + norm(String.valueOf(t.getMessage()));
        }
    }

    // Δ203: the five mail / http rows that leave out an optional argument were index errors (the documented forms); they now parse
    static final String[][] ROWS = {
        { "MailCommand", "mail 'mail for appointment' 'abc@a.com' 'abc@b.com' 'Hello There'", "MailCommand{mail \"mail for appointment\" \"abc@a.com\" \"abc@b.com\" \"Hello There\" \"\" 20000 => checkMail(\"mail for appointment\", \"abc@a.com\", \"abc@b.com\", \"Hello There\", \"\", 20000);\n}" },
        { "MailCommand", "mail 'mail for appointment' 'abc@a.com' 'abc@b.com' 'Hello There' 'How are you doing today'", "MailCommand{mail \"mail for appointment\" \"abc@a.com\" \"abc@b.com\" \"Hello There\" \"How are you doing today\" 20000 => checkMail(\"mail for appointment\", \"abc@a.com\", \"abc@b.com\", \"Hello There\", \"How are you doing today\", 20000);\n}" },
        { "MailCommand", "mail 'mail for appointment' 'abc@a.com' 'abc@b.com' 'Hello There' 'How are you doing today (.*)'", "MailCommand{mail \"mail for appointment\" \"abc@a.com\" \"abc@b.com\" \"Hello There\" \"How are you doing today (.*)\" 20000 => checkMail(\"mail for appointment\", \"abc@a.com\", \"abc@b.com\", \"Hello There\", \"How are you doing today (.*)\", 20000);\n}" },
        { "MailCommand", "mail 'mail for appointment' 'abc@a.com' 'abc@b.com' 'Hello There' 'How are you doing today (.*)' 50000", "MailCommand{mail \"mail for appointment\" \"abc@a.com\" \"abc@b.com\" \"Hello There\" \"How are you doing today (.*)\" 50000 => checkMail(\"mail for appointment\", \"abc@a.com\", \"abc@b.com\", \"Hello There\", \"How are you doing today (.*)\", 50000);\n}" },
        { "HttpCommand", "http 'http request message for sms' 'from' 'to' 'How are you doing today'", "HttpCommand{http \"http request message for sms\" \"from\" \"to\" \"How are you doing today\" 20000 => checkHttpRequest(\"http request message for sms\", \"from\", \"to\", \"How are you doing today\", 20000);\n}" },
        { "HttpCommand", "http 'http request message for sms' 'from' 'to' 'How are you doing today (.*)'", "HttpCommand{http \"http request message for sms\" \"from\" \"to\" \"How are you doing today (.*)\" 20000 => checkHttpRequest(\"http request message for sms\", \"from\", \"to\", \"How are you doing today (.*)\", 20000);\n}" },
        { "HttpCommand", "http 'http request message for sms' 'from' 'to' 'How are you doing today (.*)' 50000", "HttpCommand{http \"http request message for sms\" \"from\" \"to\" \"How are you doing today (.*)\" 50000 => checkHttpRequest(\"http request message for sms\", \"from\", \"to\", \"How are you doing today (.*)\", 50000);\n}" },
        { "NetworkAPIInterceptCommand", "netapix on GET http://abc.com/api/person", "NetworkAPIInterceptCommand{netapix on \"null\" \"null\" => \nnetworkApiInspectPre(___cw___, evaluate(\"GET\"), evaluate(\"http://abc.com/api/person\"));\n}" },
        { "NetworkAPIInterceptCommand", "netapix off status --> creates context parameter by name ${apiStatus}=200", "NetworkAPIInterceptCommand{netapix off \"GET\" \"null\" => \nnetworkApiInspectPost(___cw___, evaluate(\"status\"), evaluate(\"-->\"));\n}" },
        { "NetworkAPIInterceptCommand", "netapix off header token --> creates context parameter by name ${apiHeader}=some-token", "NetworkAPIInterceptCommand{netapix off \"GET\" \"null\" => \nnetworkApiInspectPost(___cw___, evaluate(\"header\"), evaluate(\"token\"));\n}" },
        { "NetworkAPIInterceptCommand", "netapix off json $.store.book[0].title --> creates context parameter by name ${apiJson}=some-value", "NetworkAPIInterceptCommand{netapix off \"GET\" \"null\" => \nnetworkApiInspectPost(___cw___, evaluate(\"json\"), evaluate(\"$.store.book[0].title\"));\n}" }
    };

    @Test
    void everyLineParsesAndEmitsAsBefore() {
        for (String[] r : ROWS) assertThat(run(r[1])).as(r[0] + ": " + r[1]).isEqualTo(r[2]);
    }
}
