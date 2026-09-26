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

import java.io.InputStream;
import java.nio.charset.StandardCharsets;

import org.junit.jupiter.api.Test;

import com.gatf.executor.core.TestCase;

/** Java importers — replaces the retired Python references + tools/import/test-importers.sh (G2). */
class ImportersTest {

    private static String res(String name) throws Exception {
        try (InputStream in = ImportersTest.class.getResourceAsStream("/imports/" + name)) {
            return new String(in.readAllBytes(), StandardCharsets.UTF_8);
        }
    }

    @Test
    void playwrightFixture() throws Exception {
        ImportResult r = new PlaywrightImporter().importSource(res("login.spec.ts"), "login");
        assertThat(r.content).contains("subtest \"walk-in registration\"")
                .contains("@call \"walk-in registration\"")         // Δ189: a subtest runs only when called
                .contains("beforeEach\n{\n  goto https://demo.gatf.example/login\n}")   // Δ189: a seleasy hook
                .contains("type \"Asha\" css@\"input.patient-fname\"")
                .contains("?? css@\"div.toast-success\" text =\"Patient registered\"")
                .contains("?? text@\"Welcome\"");                    // expect(getByText) no longer mis-parsed; Δ145c: found = ??
        assertThat(r.stats.get("hooks")).isEqualTo(1);
    }

    @Test
    void playwrightHooksNavAndMsSleep() {
        String src = "test.beforeEach(async ({ page }) => {\n  await page.goto('https://x.test/login');\n});\n"
                + "test('one', async ({ page }) => {\n  await page.goBack();\n  await page.reload();\n"
                + "  await page.waitForTimeout(1500);\n"
                + "  await expect(page.locator('#name')).toHaveValue('bob');\n"
                + "  await expect(page.locator('#agree')).toBeChecked();\n});\n";
        ImportResult r = new PlaywrightImporter().importSource(src, "t");
        assertThat(r.content).contains("beforeEach\n{\n  goto https://x.test/login\n}").contains("  back\n  refresh\n  sleep 1500\n")
                .contains("?? id@name attr@value =\"bob\"")
                .contains("?? id@agree attr@checked =\"true\"");
    }

    @Test
    void playwrightWaitDirection() {
        // Δ145c: ?? waits until found, ??+ until no longer found (REFERENCE.md); the importer had them inverted
        String src = "test('w', async ({ page }) => {\n"
                + "  await page.waitForSelector('#a');\n"
                + "  await page.waitForSelector('#b', { state: 'detached' });\n"
                + "  await page.locator('#c').waitFor();\n"
                + "  await page.locator('#d').waitFor({ state: 'hidden' });\n"
                + "  await expect(page.locator('#e')).toBeVisible();\n"
                + "  await expect(page.locator('#f')).toBeAttached();\n"
                + "  await expect(page.locator('#g')).toBeEnabled();\n"
                + "  await expect(page.locator('#h')).toBeHidden();\n"
                + "  await expect(page.locator('#i')).toBeDisabled();\n"
                + "  await expect(page.locator('#j')).toHaveText('x');\n"
                + "  await expect(page.getByText('k')).toContainText('k');\n"
                + "  await page.waitForSelector(\"text=Order state: 'hidden'\");\n});\n";   // the selector text is not an option
        String c = new PlaywrightImporter().importSource(src, "w").content;
        // Δ189: visibility is asserted (visible ="true"/"false"), not just presence; enabled carries a value the exporter reads
        assertThat(c).contains("  ?? id@a\n").contains("  ??+ id@b\n").contains("  ?? id@c\n").contains("  ??+ id@d\n")
                .contains("  ?? id@e visible =\"true\"\n").contains("  ?? id@f\n").contains("  ?? id@g enabled =\"true\"\n")
                .contains("  ?? id@h visible =\"false\"\n").contains("  ?? id@i enabled =\"false\"\n")   // Δ163o: disabled is a state, not "not found"
                .contains("  ?? id@j text =\"x\"\n").contains("  ?? text@\"k\" text %'k'%\n").contains("  ?? text@\"Order state: 'hidden'\"\n")
                .doesNotContain("??-");
    }

    @Test
    void jmeterFixtureDefaultsInheritedHeadersQueryAndLoad() throws Exception {
        ImportResult r = new JMeterImporter().importSource(res("sample-plan.jmx"), "plan");
        assertThat(r.testCases).hasSize(2);
        TestCase login = r.testCases.get(0), list = r.testCases.get(1);
        assertThat(login.getBaseUrl()).isEqualTo("http://localhost:8880");   // HTTP Request Defaults
        assertThat(login.getMethod()).isEqualTo("POST");
        assertThat(list.getUrl()).isEqualTo("/api/users?page=1");           // GET args → query
        assertThat(list.getHeaders()).containsEntry("Accept", "application/json"); // inherited HeaderManager
        assertThat(r.loadConfig).containsEntry("concurrentUserSimulationNum", 50)
                .containsEntry("concurrentUserRampUpTime", 10000L)
                .containsEntry("loadTestingTime", 60000L);
    }
}
