# Importer fixture corpus (Δ189)

Hand-written for GATF and released with it under Apache-2.0. Each file reproduces the *shape* of a real-world
export (Postman v2.0/v2.1 collections and an environment, Chrome and Firefox HAR files, cURL lines as copied from
browser dev tools, a JMeter plan, Playwright specs with fixtures and page objects) with sanitised content:

- hosts are `*.test` / `example.test` (RFC 2606), never real services;
- every credential is a made-up placeholder (`corpus-…`); `ImportCorpusTest` checks none of them reaches the output;
- no third-party text is copied.

`ImportCorpusTest` pins each file's fidelity numbers (requests, converted, partial, skipped) and the key mappings;
`ImportFuzzTest` mutates these files.
