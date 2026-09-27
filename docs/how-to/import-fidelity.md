---
title: Check what an import carried over
sidebar_position: 189
---

# Check what an import carried over

Every `gatf import` (and the **Import** view in the UI) ends with a fidelity line and a review list, so you know which requests or steps came over whole and where to look for the rest.

```bash
gatf import postman shop.postman_collection.json --env staging.postman_environment.json
```

```text
Imported 8 test case(s) → shop_postman_collection.xml  {format=postman v2, …}
  variables for gatf-config globalVariables: {baseUrl=https://staging.shop.example.test, accessToken=, api_version=v2, password=, …}
  fidelity: 10 requests: 3 converted, 5 partial, 2 skipped (13 warnings)
  13 item(s) need review:
   ! item[0].item[0].event[0].script.exec[9]: Auth / Login test script: pm.expect(pm.response.responseTime).to.be.below(500); — only status codes, body field values and variable captures are translated
   ! item[2].item[1]: header Authorization — literal credential replaced by ${basicAuth}: set basicAuth from an environment variable or secret reference (the value is not written anywhere)
   x item[2].item[4]: HEAD /health — GATF API tests support GET/POST/PUT/DELETE/PATCH only — skipped
   i variable[2]: variable 'api.version' — renamed to 'api_version': GATF variables are letters, digits and '_'
```

## Reading the summary

- **converted**: the request (a statement, for Playwright) came over with nothing to review.
- **partial**: it was converted, but at least one `!` line belongs to it (an assertion GATF cannot express, a script, a credential to set).
- **skipped**: it is not in the output (`x` lines): an unsupported HTTP method, a non-HTTP sampler, an item without a request.
- `i` lines are information (a renamed variable, a relative URL that needs `baseUrl`) and do not make a request partial.

Each line starts with where the construct is in your file: a line number for cURL and Playwright, a JSON path for Postman (`item[1].item[0].request.auth`) and HAR (`entries[5]`), and the tree path for JMeter (`Shop plan › Buyers › Login › [RegexExtractor] token`).

## What maps to what

| Source | GATF |
|---|---|
| Postman `pm.response.to.have.status(201)`, JMeter response-code assertion | `expectedResCode` |
| `pm.expect(json.a.b).to.eql('x')`, `.to.include('x')`, `.to.exist`; JMeter JSON Path assertion | `expectedNodes` (`$.a.b,==,x`, `$.a.b,contains,x`, `$.a.b`) |
| `pm.environment.set('t', json.token)`, a header or cookie; JMeter JSON extractor, header regex extractor | `workflowContextParameterMap` (`$.token`, `#responseHeader[X]`, `#responseCookie[c]`) |
| Postman bearer / basic / API key / OAuth 2.0 token; cURL `-u`; HAR `Authorization` | an `Authorization` (or key) header with a `${variable}` |
| Postman collection and environment variables, JMeter user-defined variables | `globalVariables` in gatf-config (`{{a.b}}` becomes `${a_b}`) |
| Playwright `test()`, hooks, `test.extend` fixtures, page objects in the spec | `subtest` + `@call`, seleasy hooks, inlined steps |

## Credentials stay out of the files

A literal credential in the source never reaches the generated file or the output: an `Authorization` header, an API key (header or `?key=` style parameter), `user:password@` in a URL, a session cookie, a `password` or `token` field in a JSON, XML or form body, a Postman or JMeter secret variable, and in Playwright specs a value typed into a password field or a `?token=` in a `goto` URL. Each becomes a variable with an empty value (`${bearerToken}`, `${password}`), and one review line tells you which; source text echoed in a review line is shown with such values as `****`. Set the variables in `globalVariables` from an environment variable or a secret reference.

The `flow` type (a run's `network.har` turned into a load test) replays the recorded requests as they are, so use it on recordings of test accounts.

## Playwright specs

Specs that define their page objects and fixtures in the same file import completely; a page object imported from another file is reported (`defined in another file`), so put the classes into the spec you import. A relative `page.goto('/login')` becomes `goto ${baseUrl}/login`, and `test.use({ baseURL })` fills `baseUrl`:

```sel
open chrome

beforeEach
{
  goto ${baseUrl}/
}

subtest "checkout / buyer signs in"
{
  type "ada@example.test" label@'~Email address'
  click role@button[name='~Sign in']
  ?? role@heading[name='~My account'][level=1] visible ="true"
}

@call "checkout / buyer signs in"
```

A spec that GATF's own Playwright export wrote imports back to the same steps.
