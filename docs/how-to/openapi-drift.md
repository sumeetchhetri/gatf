---
title: OpenAPI drift report
sidebar_position: 28
---

# Find drift between an OpenAPI spec and your runs

`gatf drift` compares a spec with what your runs actually did, and lists three things:

- **Untested operations**: operations in the spec that no executed test case (and no captured browser request) reached. Skipped cases don't count.
- **Undocumented endpoints**: requests under the spec's base path that match no path in the spec, or that use a method the path doesn't declare.
- **Response shape drift**: responses whose status, `Content-Type` or JSON body disagree with the operation's response schema. The same difference is counted once per response across the whole run.

It only reads what runs have already written, so you don't need to run anything again:

- API runs: the report sidecars (`*.data.json` of type `api-report`) with every executed case, its URL, status and, when the case keeps it, the response body.
- UI runs: the `network.har` inside each `*-trace.zip`, with the stored response bodies.
- Plain `.har` files exported from a browser or proxy.

## From the command line

```bash
gatf drift petstore-v3.yaml out/api-run -o drift --fail-on-drift
```

```text
OpenAPI drift: 10 operations, 6 tested, 4 untested, 2 undocumented endpoints, 3 with response shape drift (11 requests read)
Wrote drift/openapi-drift.json and openapi-drift.html
```

Pass any mix of run folders, `*.data.json` reports, trace zips and `.har` files after the spec. The command writes `openapi-drift.json` and a self-contained `openapi-drift.html` to `-o` (default: the working directory). With `--fail-on-drift` it exits `2` when anything drifted, so a CI step can fail on it; usage and read errors exit `1`.

An undocumented endpoint in the JSON looks like this. Query values are redacted in samples:

```json
{
  "method": "GET",
  "path": "/store/stats",
  "reason": "path not in the spec",
  "count": 1,
  "statuses": [200],
  "samples": ["https://petstore3.swagger.io/api/v3/store/stats?api_key=[redacted]"]
}
```

Shape differences drop the actual value (it is response data), fold array indices to `*`, and show map keys and other data in the JSON pointer as `{key}`. For example, `/*/name: required property missing (expected 'name' present)` means some array items had no `name`. Path segments that look like IDs or tokens are grouped as `{id}` and redacted in samples.

## In the console

Open **More → API Drift** (`#/drift`), pick a run and a spec (relative to the test directory), then click **Compare**. If you leave the spec empty, the console uses the spec that the test files name in their `contract` values (the importer writes them; see [Import API tests](import-api-tests.md)). When there are none or several, it lists them for you to pick. The page shows the same three lists and has a **Download JSON** link. The data comes from `GET /api/drift`.

## How requests are matched

- **Base paths** come from `basePath` (Swagger 2) or every `servers[].url` (OpenAPI 3, with variables at their defaults). A test case's request outside them is ignored unless it still matches an operation at the root; browser traffic outside them is always ignored. If your runs hit a different prefix (for example `http://localhost:8080/` while the spec says `/api/v3`), pass `--base /` (or `base=/` in the console) to treat the root as the base.
- Concrete paths win over templated ones: `/pet/findByStatus` before `/pet/{petId}`.
- From HARs, only API-looking traffic counts as undocumented: requests that aren't `GET`, or responses with JSON or XML bodies, sent to the spec's host or to a host where other requests matched an operation. Pages, scripts, images, third-party calls (analytics, CDNs), `OPTIONS` preflights and `HEAD` probes are ignored.
- With no base path (servers without a path), a browser page whose path matches an operation, such as `/pet/123`, counts as a call to it; give the spec a base path or pass `--base`.
- A response whose body was not stored (a HAR entry without a body, or a case with `reportResponseContent` off) has its status checked but not its body.
