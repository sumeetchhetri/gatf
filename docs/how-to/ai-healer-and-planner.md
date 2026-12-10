---
title: AI healer and planner
sidebar_position: 21
---

# AI healer, planner and generator

These features work without AI and use a model only when the config has an `ai` block. Without it nothing calls a model.

```json title="gatf-config.json"
{
  "testCaseDir": "tests",
  "outFilesDir": "out",
  "ai": {
    "provider": "anthropic",
    "model": "your-model-id",
    "apiKeyEnv": "ANTHROPIC_API_KEY",
    "maxCallsPerRun": 10,
    "maxTokensPerRun": 50000
  }
}
```

The key is read from the environment variable named by `apiKeyEnv` (or the first line of `apiKeyFile`) and never appears in reports, traces or logs. `provider` is `anthropic`, `openai` or `local` (an OpenAI-compatible `endpoint`). Budgets per session cap calls, tokens and, with prices set, cost. All fields: [AiConfig](../reference/configuration.md#aiconfig).

## Healer

When a step fails, **🩹 Heal failed step** in the Trace Viewer (or **🩹 Heal** in the editor's toolbar, for the newest failed run of the open script) proposes fixes as diffs. It first tries deterministic fixes (a wait, or a strict locator for the element the old locator meant) using the trace's failure snapshot (`traceDomSnapshots` on), and asks the model only when those find nothing. Every proposal must match exactly one element in the snapshot. When the old locator matches nothing, the healer looks for the element it most likely meant (its id, test id, name, label, text and `data-*` values, so a renamed `data-` attribute that kept its value is found) and never proposes an element that clearly cannot take the step's verb: no link, button or checkbox for a `type`, nothing but a drop-down for a `select`, nothing but a file input for an `upload`. A click may go to anything, a text field, drop-down or option included (testers click the filter box before typing). A locator that names a container and an index (`(//div[@data-x='Spo2']//input)[2]`, `//select[@id='s']/option[2]`) heals to the n-th matching element inside the renamed container, never to the container. A locator with a variable (`${row}`) is not replaced: Heal says so, because a fixed locator would freeze the variable's run-time value. A trace recorded for another script, or older than the script and missing its failing step, is refused in one line. Proposals come best match first, then by locator kind (test id, role, label, id or name, CSS, XPath). When nothing fits it says there is no good match rather than offer an unrelated element. **Accept** writes the fix only if the line has not changed since and the script still validates; the healer never edits a script on its own. The MCP `heal` tool returns the same proposals without writing.

What Heal needs: a failed run of the script under the reports directory that kept its trace (`traceMode` on, or `retain-on-failure`, the default for configs that set neither `traceMode` nor `enableTrace`), recorded on a browser that takes DOM snapshots (Chromium over CDP or BiDi). The failing step is the script line the failure names. Without such a run the editor says so and offers **▶ Run it now**; let the step fail, then Heal again. Save or discard edits before you Accept.

## Planner and generator

```bash
gatf plan tests/shop-coverage.json --no-ai      # → tests/shop-plan.json and tests/shop-plan.md
gatf generate tests/shop-plan.json --no-ai      # → tests/generated/shop/*.sel
```

- `gatf plan` turns a crawl's coverage map into a test plan. Every crawled route gets an entry and deterministic journeys (page load, fill and submit each form, submit empty when fields are required); with AI the model only adds journeys and priorities over the elements the crawl saw.
- `gatf generate` turns a plan into seleasy scripts by a fixed mapping (the model never writes seleasy). Each script must pass validation and the suite must compile; only passing scripts are written. Journeys with side effects need `--include-side-effects`. With AI, a failing script gets up to 3 repair rounds limited to dropping a step, picking another locator or changing fill data. It exits `2` when some scripts failed the gate.

Neither overwrites files without `--force`. Flags: [plan](../reference/cli.md#gatf-plan), [generate](../reference/cli.md#gatf-generate).
