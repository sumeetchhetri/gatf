// Exported from 17-relative.sel by GATF (gatf export playwright). Review every TODO(gatf-export) line.
// 3 of 28 statement(s) exported, 25 TODO, 1 note(s): see the export report.
// Environment variables (names only): ${baseUrl} -> GATF_BASEURL
import { test, expect } from '@playwright/test';

function env(name: string): string {
  const value = process.env[name];
  if (value === undefined) throw new Error('gatf-export: set the environment variable ' + name);
  return value;
}

test('17-relative', async ({ page }) => {
  const vars: Record<string, string> = {};
  // Δ237 export corpus (playwright): relative locators have no Playwright equivalent, so every relative line is a TODO that
  // names the reason (the Selenium Java export maps them: export-corpus/selenium-java/19-relative.sel).
  // gatf-export: 'open chrome' - the browser comes from the Playwright project (playwright.config)
  await page.goto(env('GATF_BASEURL') + '/index.html');
  vars['anchorId'] = 'header';
  // TODO(gatf-export): click relative tag@input rightof label@Email
  // TODO(gatf-export): dblclick relative tag@td near testid@total
  // TODO(gatf-export): hover relative tag@button above css@.footer
  // TODO(gatf-export): clear relative tag@input leftof role@button[name='Go']
  // TODO(gatf-export): submit relative tag@form below text@=Checkout
  // TODO(gatf-export): type 'abc' relative tag@input below label@'Email address'
  // TODO(gatf-export): nowait type 'fast' relative tag@input below id@$v{anchorId}
  // TODO(gatf-export): click! relative tag@a rightof text@Terms
  // TODO(gatf-export): select text@IN relative tag@select rightof label@Country
  // TODO(gatf-export): select last relative tag@select below xpath@//h2
  // TODO(gatf-export): upload 'files/a.txt' relative tag@input below name@uploader
  // TODO(gatf-export): ?? relative tag@span near testid@total
  // TODO(gatf-export): ??10 relative tag@input rightof label@Email click
  // TODO(gatf-export): ??5 relative tag@input below placeholder@Search type 'shoes'
  // TODO(gatf-export): ?? relative tag@span near testid@total text ='42'
  // TODO(gatf-export): ?? relative tag@a below linktext@Help attr@href %help%
  // TODO(gatf-export): ??~ relative tag@em near alt@Logo text ='new'
  // TODO(gatf-export): ??+ relative tag@div below class@spinner
  // TODO(gatf-export): wait for relative tag@li below role@heading[name=Orders]
  // TODO(gatf-export): if relative tag@button rightof label@Email
  // TODO(gatf-export): {
  // TODO(gatf-export): click relative tag@button rightof label@Email
  // TODO(gatf-export): }
  // TODO(gatf-export): else if relative tag@button leftof partiallinktext@More
  // TODO(gatf-export): {
  // TODO(gatf-export): click id@more
  // TODO(gatf-export): }
  // TODO(gatf-export): ifnot relative tag@p above title@Close
  // TODO(gatf-export): {
  // TODO(gatf-export): click id@close
  // TODO(gatf-export): }
});
