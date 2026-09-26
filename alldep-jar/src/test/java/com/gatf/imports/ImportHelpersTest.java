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
package com.gatf.imports;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

import org.junit.jupiter.api.Test;

import com.gatf.imports.JsLite.T;
import com.gatf.imports.JsLite.Tok;

/** Δ189: the small JS lexer, the Postman script translator and the credential scrubber. */
class ImportHelpersTest {

    // ------------------------------------------------------------------ JsLite

    @Test
    void lexesStringsWithEscapesTemplatesRegexAndComments() {
        List<Tok> t = JsLite.lex("a('it\\'s \\u0041\\x42\\n', \"q\\\"\", `x ${y} z`, `plain`) // c\n/* b\nlock */ x = 4 / 2; r = /a\\/b[/]/gi");
        assertThat(t.get(2).type).isEqualTo(T.STRING);
        assertThat(t.get(2).text).isEqualTo("it's AB\n");
        assertThat(t.get(4).text).isEqualTo("q\"");
        assertThat(t.get(6).type).isEqualTo(T.TEMPLATE);
        assertThat(t.get(6).interpolated).isTrue();
        assertThat(t.get(8).isString()).isTrue();
        Tok div = t.stream().filter(k -> k.text.equals("/")).findFirst().orElseThrow();
        assertThat(div.type).isEqualTo(T.PUNCT);                     // 4 / 2 divides
        Tok re = t.stream().filter(k -> k.type == T.REGEX).findFirst().orElseThrow();
        assertThat(re.text).isEqualTo("/a\\/b[/]/gi");
        assertThat(re.line).isEqualTo(3);                               // the block comment's line break counted
    }

    @Test
    void neverThrowsOnUnterminatedInput() {
        for (String s : List.of("'abc", "`abc ${", "/* x", "\"a\\", "a(/[", "\\", "${", "`", "/")) {
            JsLite.lex(s);
            JsLite.statements(JsLite.lex(s), 0, JsLite.lex(s).size());
        }
    }

    @Test
    void splitsStatementsLikeASI() {
        String src = "const a = 1\nawait page\n  .locator('x')\n  .click();\nif (a) {\n  b()\n}\nfoo(1,\n 2)\nbar()";
        List<Tok> t = JsLite.lex(src);
        List<String> st = new ArrayList<String>();
        for (int[] s : JsLite.statements(t, 0, t.size())) st.add(JsLite.text(t, s[0], s[1]));
        assertThat(st).containsExactly("const a = 1", "await page.locator('x').click()", "if(a) { b() }", "foo(1, 2)", "bar()");
    }

    // ------------------------------------------------------------------ PostmanScripts

    @Test
    void postmanTestScriptLines() {
        PostmanScripts.Out o = PostmanScripts.tests(String.join("\n",
                "var body = JSON.parse(responseBody);",
                "pm.test('x', () => {",
                "  pm.response.to.have.status(201);",
                "  pm.expect(body.items[0][\"name\"]).to.equal('a b');",
                "  pm.expect(body.count).to.not.eql(0);",
                "  pm.expect(body.tags).to.include('new');",
                "  pm.expect(body.id).to.match(/^[0-9]+$/);",
                "  pm.expect(body.note).to.not.be.null;",
                "  pm.expect(body.list.length).to.eql(3);",
                "  pm.expect(body.csv).to.eql('a,b');",
                "});",
                "pm.globals.set('id', body.id);",
                "postman.setEnvironmentVariable('etag', postman.getResponseHeader('ETag'));",
                "pm.variables.set('sid', pm.cookies.get('sid'));",
                "pm.environment.set('now', Date.now());",
                "console.log(body);"));
        assertThat(o.status).isEqualTo(201);
        assertThat(o.nodes).containsExactly("$.items[0]['name'],==,a b", "$.count,!=,0", "$.tags,contains,new", "$.id,regex,(?:^[0-9]+$)", "$.note");
        assertThat(o.captures).containsEntry("id", "$.id").containsEntry("etag", "#responseHeader[ETag]").containsEntry("sid", "#responseCookie[sid]");
        assertThat(o.untranslated).extracting(u -> u[1]).containsExactly("pm.expect(body.list.length).to.eql(3);",
                "pm.expect(body.csv).to.eql('a,b');", "pm.environment.set('now', Date.now());", "console.log(body);");
        assertThat(o.untranslated.get(1)[2]).contains("','");
        assertThat(o.untranslated.get(0)[0]).isEqualTo("8");          // its line index in the script
    }

    // ------------------------------------------------------------------ ImportSecrets

    @Test
    void secretNames() {
        for (String s : List.of("password", "client_secret", "X-API-Key", "access_token", "apiKey", "JSESSIONID", "sid", "auth", "db.pwd")) {
            assertThat(ImportSecrets.isSecretName(s)).as(s).isTrue();
        }
        for (String s : List.of("author", "token_type", "auth_url", "expires_in", "user", "page", "accept", "baseUrl")) {
            assertThat(ImportSecrets.isSecretName(s)).as(s).isFalse();
        }
        assertThat(ImportSecrets.varName("api.version")).isEqualTo("api_version");
        assertThat(ImportSecrets.varName("1st-key")).isEqualTo("_1st_key");
        assertThat(ImportSecrets.mask("abc")).isEqualTo("****");
    }

    @Test
    void scrubbingKeepsTemplatesAndReusesOneVariablePerValue() {
        ImportResult res = new ImportResult();
        List<ApiRequest> reqs = new ArrayList<ApiRequest>();
        for (int i = 0; i < 2; i++) {
            ApiRequest r = new ApiRequest();
            r.src = res.source();
            r.location = "line " + (i + 1);
            r.setFullUrl("https://h.test/a?api_key=K1&q=x&token=${t}");
            r.putHeader("Authorization", i == 0 ? "Bearer T1" : "Bearer ${already}");
            r.putHeader("Cookie", "theme=dark; session=S1");
            r.putHeader("Content-Type", "application/json");
            r.body = "{\"user\":\"u\",\"nested\":{\"password\":\"P1\"},\"token\":\"\"}";
            reqs.add(r);
        }
        ImportSecrets.scrub(reqs, res);
        ApiRequest a = reqs.get(0), b = reqs.get(1);
        assertThat(a.url).isEqualTo("/a?api_key=${api_key}&q=x&token=${t}");
        assertThat(b.url).isEqualTo(a.url);                                          // same value → same variable
        assertThat(a.header("Authorization")).isEqualTo("Bearer ${bearerToken}");
        assertThat(b.header("Authorization")).isEqualTo("Bearer ${already}");
        assertThat(a.header("Cookie")).isEqualTo("theme=dark; session=${session}");
        assertThat(a.body).isEqualTo("{\"user\":\"u\",\"nested\":{\"password\":\"${password}\"},\"token\":\"\"}");
        assertThat(res.variables).containsOnlyKeys("api_key", "bearerToken", "session", "password").allSatisfy((k, v) -> assertThat(v).isEqualTo(""));
        Set<String> firstSeen = new HashSet<String>();
        for (ImportResult.Unsupported u : res.unsupported) if (u.reason.contains("set ")) firstSeen.add(u.construct);
        assertThat(firstSeen).hasSize(4);                                            // explained once per variable
        assertThat(res.computeFidelity().partial).isEqualTo(2);
        String all = String.valueOf(reqs) + res.unsupported.stream().map(ImportResult.Unsupported::describe).toList() + res.variables;
        assertThat(all).doesNotContain("K1").doesNotContain("T1").doesNotContain("S1").doesNotContain("P1");
    }

    @Test
    void twoDifferentSecretsUnderOneNameGetTwoVariables() {
        ImportResult res = new ImportResult();
        List<ApiRequest> reqs = new ArrayList<ApiRequest>();
        for (String v : List.of("one", "two")) {
            ApiRequest r = new ApiRequest();
            r.setFullUrl("https://h.test/");
            r.putHeader("X-Api-Key", v);
            reqs.add(r);
        }
        ImportSecrets.scrub(reqs, res);
        assertThat(reqs.get(0).header("X-Api-Key")).isEqualTo("${X_Api_Key}");
        assertThat(reqs.get(1).header("X-Api-Key")).isEqualTo("${X_Api_Key_2}");
    }

    @Test
    void jmeterRejectsExternalEntities() {
        String xxe = "<?xml version=\"1.0\"?><!DOCTYPE x [<!ENTITY e SYSTEM \"file:///etc/passwd\">]><jmeterTestPlan><hashTree>&e;</hashTree></jmeterTestPlan>";
        org.assertj.core.api.Assertions.assertThatThrownBy(() -> Importers.importSource("jmeter", xxe, "x", null))
                .isInstanceOf(ImportException.class).hasMessageContaining("not valid XML");
    }
}
