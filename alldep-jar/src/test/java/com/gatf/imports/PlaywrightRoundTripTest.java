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
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Test;

import com.gatf.export.ExportOptions;
import com.gatf.export.ExportResult;
import com.gatf.export.Exporters;
import com.gatf.export.SelParser;
import com.gatf.export.SelScript;
import com.gatf.export.SelScript.Kind;
import com.gatf.export.SelScript.Step;

/**
 * Δ189: Playwright import → seleasy → Playwright export → import again gives the same steps, in the same order, for
 * the Playwright corpus. "The same" is semantic: both seleasy scripts are parsed with the exporter's own
 * {@link SelParser} and flattened as they run ({@code @call} expands the subtest with its beforeEach/afterEach hooks,
 * skipped subtests are named, comments and browser setup drop out), then compared step by step.
 *
 * <p>Known exporter gaps (findings for the exporter audit, Δ203) are listed in {@link #EXPORTER_GAPS}; each entry must
 * still be needed, so the list shrinks when the exporter is fixed.
 */
class PlaywrightRoundTripTest {

    /** Steps the exporter does not export faithfully today: {regex on the flattened step, finding}. */
    static final String[][] EXPORTER_GAPS = {
        // E-1: "?? x text %'v'%" (contains) is exported as expect.poll(() => 'v'.includes(actual)): the operands are swapped
        { "^ASSERT .* text %'.*'%$", "E-1" },
        // E-2: a value in Velocity unparsed content ("#[[a $5]]#", how seleasy carries a literal '$') is exported with the markers
        { "^.*#\\[\\[.*\\]\\]#.*$", "E-2" },
        // E-3: an escaped quote in a seleasy value ("a \"q\" b") is exported as a\\"q\\" b (the backslash is kept)
        { "^.*\\\\\".*$", "E-3" },
    };

    static final String INLINE = "import { test, expect } from '@playwright/test';\n"
            + "test.beforeAll(async ({ page }) => { await page.goto('https://rt.example.test/setup'); });\n"
            + "test.afterEach(async ({ page }) => { await page.goto('https://rt.example.test/reset'); });\n"
            + "test('forms', async ({ page }) => {\n"
            + "  await page.goto('/form');\n"
            + "  await page.locator('#name').fill('O\\'Brien \"Jr\" $5');\n"
            + "  await page.locator('#nick').fill('the \"boss\"');\n"
            + "  await page.getByLabel('Country', { exact: true }).selectOption({ label: 'India' });\n"
            + "  await page.locator('select#lang').selectOption('hi');\n"
            + "  await page.locator('#size').selectOption({ index: 2 });\n"
            + "  await page.getByRole('checkbox', { name: 'Terms' }).check();\n"
            + "  await page.locator('#file').setInputFiles('fixtures/cv.pdf');\n"
            + "  await page.locator('#q').press('Enter');\n"
            + "  await page.getByTestId('notes').clear();\n"
            + "  await page.locator('#footer').scrollIntoViewIfNeeded();\n"
            + "  await page.locator('a.more').dblclick();\n"
            + "  await page.getByTitle('Help').hover();\n"
            + "  await page.waitForTimeout(250);\n"
            + "  await page.reload();\n"
            + "  await page.goBack();\n"
            + "  await page.goForward();\n"
            + "  await page.waitForLoadState();\n"
            + "  await page.waitForSelector('.spinner', { state: 'detached' });\n"
            + "});\n"
            + "test.fixme('later', async ({ page }) => { await page.locator('#todo').click(); });\n"
            + "test('assertions', async ({ page }) => {\n"
            + "  await expect(page).toHaveTitle('Done');\n"
            + "  await expect(page).not.toHaveURL('https://rt.example.test/error');\n"
            + "  await expect(page.locator('#msg')).toHaveText('Saved');\n"
            + "  await expect(page.locator('#msg')).not.toHaveText('Failed');\n"
            + "  await expect(page.locator('#n')).toHaveValue('42');\n"
            + "  await expect(page.locator('a#home')).toHaveAttribute('href', '/');\n"
            + "  await expect(page.locator('#btn')).toBeDisabled();\n"
            + "  await expect(page.locator('#btn2')).toBeEnabled();\n"
            + "  await expect(page.locator('.modal')).toBeHidden();\n"
            + "  await expect(page.locator('.row')).toHaveCount(0);\n"
            + "  await expect(page.getByPlaceholder('Search')).toBeVisible();\n"
            + "  await expect(page.getByAltText('Logo', { exact: true })).toBeAttached();\n"
            + "  await expect(page.getByText(/total: \\d+/i)).toBeVisible();\n"
            + "  await expect.soft(page.locator('#soft')).toHaveText('maybe');\n"
            + "  await expect(page.locator('#c')).toContainText('part');\n"
            + "});\n";

    @Test
    void corpusRoundTripsThroughTheExporter() throws Exception {
        Map<String, String> specs = new java.util.LinkedHashMap<String, String>();
        specs.put("checkout", ImportCorpusTest.res("corpus/playwright/checkout.spec.ts"));
        specs.put("imported-pages", ImportCorpusTest.res("corpus/playwright/imported-pages.spec.ts"));
        specs.put("login", ImportCorpusTest.res("login.spec.ts"));
        specs.put("inline", INLINE);
        boolean[] gapUsed = new boolean[EXPORTER_GAPS.length];
        for (Map.Entry<String, String> e : specs.entrySet()) {
            ImportResult first = new PlaywrightImporter().importSource(e.getValue(), e.getKey());
            ExportResult exported = Exporters.export("playwright", e.getKey(), first.content, new ExportOptions());
            ImportResult second = new PlaywrightImporter().importSource(exported.content, e.getKey());
            List<String> a = flatten(e.getKey(), first.content), b = flatten(e.getKey(), second.content);
            List<String> expected = new ArrayList<String>();
            for (String step : a) {
                int gap = gap(step);
                if (gap >= 0) gapUsed[gap] = true;
                else expected.add(step);
            }
            b.removeIf(step -> gap(step) >= 0);   // a gap step may come back altered (E-3) or not at all (E-1, E-2)
            assertThat(b).as(e.getKey() + "\n--- first import:\n" + first.content + "\n--- export:\n" + exported.content + "\n--- second import:\n" + second.content)
                    .containsExactlyElementsOf(expected);
            assertThat(a).as(e.getKey() + ": the corpus spec exercises real steps").hasSizeGreaterThan(3);
        }
        for (int i = 0; i < gapUsed.length; i++) {
            assertThat(gapUsed[i]).as("exporter gap " + EXPORTER_GAPS[i][1] + " no longer occurs in the corpus: drop it from EXPORTER_GAPS").isTrue();
        }
    }

    @Test
    void exporterGapsStillExist() {
        // when the exporter is fixed these fail: remove the entry from EXPORTER_GAPS (and the finding from the list)
        String c = Exporters.export("playwright", "g", "open chrome\n?? id@c text %'part'%\ntype \"#[[a $5]]#\" id@n\ntype \"a \\\"q\\\" b\" id@n\n",
                new ExportOptions()).content;
        assertThat(c).contains("'part'.includes(actual)")             // E-1
                .contains("pressSequentially('#[[a $5]]#')")          // E-2
                .contains("pressSequentially('a \\\\\"q\\\\\" b')");    // E-3
    }

    @Test
    void secondImportIsAFixedPoint() throws Exception {
        String once = new PlaywrightImporter().importSource(INLINE, "inline").content;
        String exported = Exporters.export("playwright", "inline", once, new ExportOptions()).content;
        String twice = new PlaywrightImporter().importSource(exported, "inline").content;
        String exported2 = Exporters.export("playwright", "inline", twice, new ExportOptions()).content;
        String thrice = new PlaywrightImporter().importSource(exported2, "inline").content;
        List<String> two = flatten("twice", twice), three = flatten("thrice", thrice);
        two.removeIf(step -> gap(step) >= 0);
        three.removeIf(step -> gap(step) >= 0);
        assertThat(three).isEqualTo(two);
    }

    private static int gap(String step) {
        for (int i = 0; i < EXPORTER_GAPS.length; i++) if (step.matches(EXPORTER_GAPS[i][0])) return i;
        return -1;
    }

    /** The script's steps in the order they run, each as "KIND source-line". Fails on a step SelParser cannot read. */
    static List<String> flatten(String name, String sel) {
        SelScript sc = new SelParser().parse(name, sel);
        Map<String, Step> defs = new HashMap<String, Step>(), hooks = new HashMap<String, Step>();
        for (Step s : sc.steps) {
            if (s.kind == Kind.SUBTEST || s.kind == Kind.FUNC) defs.put(s.text, s);
            if (s.kind == Kind.HOOK) hooks.put(s.text, s);
        }
        List<String> out = new ArrayList<String>();
        if (hooks.containsKey("beforeAll")) run(sc, hooks.get("beforeAll").children, defs, hooks, out, 0);
        run(sc, sc.steps, defs, hooks, out, 0);
        if (hooks.containsKey("afterAll")) run(sc, hooks.get("afterAll").children, defs, hooks, out, 0);
        return out;
    }

    private static void run(SelScript sc, List<Step> steps, Map<String, Step> defs, Map<String, Step> hooks, List<String> out, int depth) {
        for (Step s : steps) {
            switch (s.kind) {
                case COMMENT: case OPEN: case MAXIMIZE: case SUBTEST: case FUNC: case HOOK:
                    continue;
                case UNSUPPORTED:
                    throw new AssertionError("SelParser cannot read line " + s.line + ": " + sc.line(s.line) + " (" + s.reason + ")");
                case CALL: {
                    Step d = defs.get(s.text);
                    if (d == null) throw new AssertionError("@call of an undefined subtest " + s.text);
                    String marker = d.args.get("marker");
                    // skip and fixme both mean "not run" (the exporter writes both as test.step.skip)
                    if (marker != null && !marker.equals("only")) { out.add("SKIPPED " + d.text); continue; }
                    if (depth > 10) throw new AssertionError("call depth");
                    out.add("SUBTEST " + d.text);
                    if (hooks.containsKey("beforeEach")) run(sc, hooks.get("beforeEach").children, defs, hooks, out, depth + 1);
                    run(sc, d.children, defs, hooks, out, depth + 1);
                    if (hooks.containsKey("afterEach")) run(sc, hooks.get("afterEach").children, defs, hooks, out, depth + 1);
                    continue;
                }
                default:
                    out.add(s.kind + " " + sc.line(s.line).trim());
            }
        }
    }
}
