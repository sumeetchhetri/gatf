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

import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Test;

import com.gatf.executor.core.TestCase;

/** Δ189: regressions for the blind verifier's round-1 findings (BLOCKER 1–2, MAJOR 3–8, MINOR 9–13, 15). */
class ImportVerifierRegressionTest {

    private static ImportResult imp(String type, String src) throws Exception {
        return Importers.importSource(type, src, "v", null);
    }

    private static String out(ImportResult r) throws Exception {
        return ImportCorpusTest.allOutput(r);
    }

    @Test
    void longJsonStringsDoNotOverflow() throws Exception {   // BLOCKER 1
        String big = "A".repeat(50000);
        String har = "{\"log\":{\"entries\":[{\"request\":{\"method\":\"POST\",\"url\":\"https://x.test/a\",\"headers\":[{\"name\":\"Content-Type\",\"value\":\"application/json\"}],"
                + "\"postData\":{\"mimeType\":\"application/json\",\"text\":\"{\\\"image\\\":\\\"" + big + "\\\",\\\"password\\\":\\\"P1SECRET\\\"}\"}},\"response\":{\"status\":200}}]}}";
        ImportResult r = imp("har", har);
        assertThat(r.testCases.get(0).getContent()).contains(big).contains("\"password\":\"${password}\"");
        imp("curl", "curl -d '{\"image\":\"" + big + "\"}' https://x.test/a");
        PostmanScripts.Out o = PostmanScripts.tests("var j = pm.response.json();\npm.expect(j.a).to.equal('" + "b".repeat(20000) + "');");
        assertThat(o.nodes).hasSize(1);
    }

    @Test
    void jmeterCredentialsAreScrubbed() throws Exception {   // BLOCKER 2
        String jmx = "<jmeterTestPlan><hashTree><TestPlan testname=\"p\"/><hashTree>"
                + "<HeaderManager testname=\"h\"><collectionProp name=\"HeaderManager.headers\">"
                + "<elementProp name=\"\" elementType=\"Header\"><stringProp name=\"Header.name\">Authorization</stringProp><stringProp name=\"Header.value\">Bearer JMHDRSECRET</stringProp></elementProp>"
                + "<elementProp name=\"\" elementType=\"Header\"><stringProp name=\"Header.name\">X-API-Key</stringProp><stringProp name=\"Header.value\">JMKEYSECRET</stringProp></elementProp>"
                + "</collectionProp></HeaderManager><hashTree/>"
                + "<HTTPSamplerProxy testname=\"login\"><boolProp name=\"HTTPSampler.postBodyRaw\">true</boolProp><elementProp name=\"HTTPsampler.Arguments\" elementType=\"Arguments\"><collectionProp name=\"Arguments.arguments\">"
                + "<elementProp name=\"\" elementType=\"HTTPArgument\"><stringProp name=\"Argument.value\">{\"password\":\"JMBODYSECRET\"}</stringProp></elementProp></collectionProp></elementProp>"
                + "<stringProp name=\"HTTPSampler.path\">https://x.test/login?api_key=JMQSECRET</stringProp><stringProp name=\"HTTPSampler.method\">POST</stringProp></HTTPSamplerProxy><hashTree/>"
                + "<HTTPSamplerProxy testname=\"form\"><elementProp name=\"HTTPsampler.Arguments\" elementType=\"Arguments\"><collectionProp name=\"Arguments.arguments\">"
                + "<elementProp name=\"password\" elementType=\"HTTPArgument\"><stringProp name=\"Argument.name\">password</stringProp><stringProp name=\"Argument.value\">JMFORMSECRET</stringProp></elementProp></collectionProp></elementProp>"
                + "<stringProp name=\"HTTPSampler.path\">https://x.test/form</stringProp><stringProp name=\"HTTPSampler.method\">POST</stringProp></HTTPSamplerProxy><hashTree/>"
                + "<CookieManager testname=\"c\"><collectionProp name=\"CookieManager.cookies\"><elementProp name=\"JSESSIONID\" elementType=\"Cookie\"><stringProp name=\"Cookie.value\">JMCOOKIESECRET</stringProp></elementProp></collectionProp></CookieManager><hashTree/>"
                + "</hashTree></hashTree></jmeterTestPlan>";
        ImportResult r = imp("jmeter", jmx);
        assertThat(out(r)).doesNotContain("SECRET");
        TestCase login = r.testCases.get(0);
        assertThat(login.getHeaders()).containsEntry("Authorization", "Bearer ${bearerToken}").containsEntry("X-API-Key", "${X_API_Key}");
        assertThat(login.getUrl()).isEqualTo("/login?api_key=${api_key}");
        assertThat(r.testCases.get(1).getContent()).isEqualTo("password=${password_2}");
        assertThat(r.unsupported).anyMatch(u -> u.construct.contains("predefined cookie"));   // MINOR 12
    }

    @Test
    void relativeGotoWithHashStaysLiteral() {   // MAJOR 3
        String c = new PlaywrightImporter().importSource("test('t', async ({ page }) => {\n  await page.goto('/docs#end');\n"
                + "  await page.goto('/a#[[x');\n  await expect(page).toHaveURL(process.env.BASE_URL + '/d#end');\n});\n", "t").content;
        assertThat(c).contains("goto ${baseUrl}#[[/docs#end]]#").contains("?? currentUrl =\"${baseUrl}#[[/d#end]]#\"")
                .doesNotContain("/a#[[x");
    }

    @Test
    void echoedSourceTextIsRedacted() throws Exception {   // MAJOR 4
        ImportResult p = imp("postman", "{\"item\":[{\"name\":\"a\",\"request\":\"https://x.test/a\",\"event\":[{\"listen\":\"test\",\"script\":{\"exec\":["
                + "\"pm.environment.set('tok2', 'PMSETSECRET2');\",\"pm.request.headers.add({key: 'Authorization', value: 'Bearer PMHDRSECRET1'});\"]}}]}]}");
        assertThat(out(p)).doesNotContain("PMSETSECRET2").doesNotContain("PMHDRSECRET1");
        ImportResult c = imp("curl", "curl -E cert.pem:CERTPASSSECRET --proxy-user pu:PROXYSECRET --pass KEYPASSSECRET https://x.test/a");
        assertThat(out(c)).doesNotContain("SECRET");
        ImportResult w = new PlaywrightImporter().importSource("test('t', async ({ page, context }) => {\n"
                + "  await page.setExtraHTTPHeaders({ Authorization: 'Bearer PWHDRSECRET' });\n"
                + "  await context.addCookies([{ name: 'sid', value: 'PWCOOKIESECRET', url: 'https://x.test' }]);\n});\n", "t");
        assertThat(w.content + w.unsupported.stream().map(ImportResult.Unsupported::describe).toList()).doesNotContain("SECRET");
    }

    @Test
    void playwrightCredentialsBecomeVariables() {   // MAJOR 5
        ImportResult r = new PlaywrightImporter().importSource("test('t', async ({ page }) => {\n"
                + "  await page.fill('#password', 'PWFILLSECRET');\n  await page.goto('https://x.test/a?token=PWQSECRET&q=1');\n"
                + "  await page.getByLabel('Name').fill('Ada');\n});\n", "t");
        assertThat(r.content).contains("type \"${password}\" id@password").contains("goto https://x.test/a?token=${token}&q=1")
                .contains("type \"Ada\" label@~Name").doesNotContain("SECRET");
        assertThat(r.variables).containsEntry("password", "").containsEntry("token", "");
    }

    @Test
    void curlUrlCredentials() throws Exception {   // MAJOR 6
        ImportResult r = imp("curl", "curl 'https://admin:URLPASSSECRET@x.test/a?key=GOOGKEYSECRET'\ncurl -U pu:PUSECRET https://x.test/b");
        assertThat(out(r)).doesNotContain("SECRET");
        assertThat(r.testCases.get(0).getBaseUrl()).isEqualTo("https://x.test");
        assertThat(r.testCases.get(0).getHeaders()).containsEntry("Authorization", "Basic ${basicAuth}");
        assertThat(r.testCases.get(0).getUrl()).isEqualTo("/a?key=${key}");
        assertThat(r.testCases.get(1).getBaseUrl()).isEqualTo("https://x.test");
    }

    @Test
    void conditionalStatusIsNotAnAssertion() {   // MAJOR 7
        PostmanScripts.Out o = PostmanScripts.tests("if (responseCode.code === 401) { postman.setNextRequest(null); }");
        assertThat(o.status).isZero();
        assertThat(o.untranslated).hasSize(1);
    }

    @Test
    void clickOptionsAreReported() {   // MAJOR 8
        ImportResult r = new PlaywrightImporter().importSource("test('t', async ({ page }) => {\n  await page.click('#a', { button: 'right' });\n"
                + "  await page.locator('#c').click({ timeout: 500 });\n});\n", "t");
        assertThat(r.unsupported).hasSize(1).allMatch(u -> u.reason.contains("[button]"));
        assertThat(r.fidelity == null ? r.computeFidelity().partial : r.fidelity.partial).isEqualTo(1);
    }

    @Test
    void oneLineClassesRecursionAndDeepArguments() throws Exception {   // MINOR 9–11
        ImportResult r = Importers.importSource("playwright", "class P { constructor(page){ this.page = page; this.b = page.locator('#b'); } "
                + "async a(){ await this.b.click(); } async go() { await this.go(); } }\n"
                + "test('t', async ({ page }) => { const p = new P(page); await p.a(); await p.go(); });", "t", null);
        assertThat(r.content).contains("click id@b");
        assertThat(r.fidelity.partial).isEqualTo(1);
        assertThat(r.unsupported).anyMatch(u -> u.reason.contains("nested too deeply"));
        Importers.importSource("playwright", "test('t', async ({ page }) => { await page.click(" + "(".repeat(3000) + "'#a'" + ")".repeat(3000) + "); });", "t", null);
    }

    @Test
    void otherSilentDropsAndGaps() throws Exception {   // MINOR 13, 15
        ImportResult r = imp("curl", "curl --digest -u u:DIGSECRET https://x.test/a\n"
                + "curl -H 'Content-Type: text/xml' -d '<login><password>XMLSECRET</password></login>' https://x.test/b\n"
                + "curl -d '[{\"token\":\"ARRSECRET\"}]' https://x.test/c\n"
                + "curl -H 'X-Secret: {{x REALSECRET' https://x.test/d");
        assertThat(out(r)).doesNotContain("SECRET");
        assertThat(r.unsupported).anyMatch(u -> u.reason.contains("digest"));
        long t0 = System.nanoTime();
        assertThat(ApiRequest.hasDynamicVar("{{$".repeat(40000))).isFalse();
        assertThat((System.nanoTime() - t0) / 1_000_000).isLessThan(1000);
        List<String> none = List.of();
        assertThat(none).isEmpty();
        Map<String, Object> m = ImportSecrets.masked(Map.of("remember_me", "x"));
        assertThat(m).containsEntry("remember_me", "****");
    }
}
