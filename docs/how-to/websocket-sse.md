---
title: WebSocket and SSE tests
sidebar_position: 30
---

# Test WebSocket and server-sent events endpoints

Open a WebSocket or an SSE stream, send messages, and expect replies within a timeout. When a reply doesn't arrive in time, the step fails and the report shows the whole conversation (the transcript). This works in seleasy scripts (`ws` and `sse` steps) and in API test cases (a `stream` block).

## In a seleasy script

```sel title="chat.sel"
open chrome
ws connect chat "ws://localhost:8080/chat" protocol chat.v1 header "X-Client: gatf"
ws send chat '{"type":"join","room":"lobby"}'
ws expect chat json '{"type":"joined","room":"lobby"}' within 5000
ws send chat "hello"
ws expect chat regex "^echo: hel+o$"
ws close chat 1000 "done"
sse subscribe feed "http://localhost:8080/events" event price
sse expect feed event price json '{"symbol":"ACME"}' within 5000
sse close feed
```

- **`expect`** waits for the first message that matches and consumes the messages before it. `json` matches when the pattern is a subset of the message (extra fields are fine; arrays must have the same length), `regex` when the pattern is found in the message, and `text` (the default) when the message contains the pattern. The default wait is 10000 ms.
- **`ws expectclose chat 4001`** waits for the server to close the connection with that code. **`ws close`** sends code 1000, or a code you give (1000 or 3000-4999).
- **`sse subscribe … event price`** keeps only `price` events. Without `event` filters, every event type is kept. `sse expect … event price` also checks the type.
- Values may use variables (`header "Authorization: Bearer ${token}"`). A single backslash is taken literally, so write it once: `regex "\d+"`. (As in other seleasy strings, `\"` is a quote, and a doubled backslash before `b`, `n`, `t`, `r` or `f` becomes one backslash.) Connections still open when the script ends are closed.

Every step is added to the trace. A failed step shows its transcript in the report:

```text
ws expect chat text reply: no matching message within 5000ms
--- transcript ws chat ---
+0ms * connect ws://localhost:8080/chat protocols [chat.v1] headers {X-Client: gatf}
+12ms * open subprotocol chat.v1
+13ms > silent
+5015ms * expect failed: no matching message within 5000ms
```

## In an API test case

Add a `stream` block to a case. The case's URL, headers and auth are used for the handshake. A WebSocket case connects to the case's URL with `http://` changed to `ws://` (and `https://` to `wss://`). An SSE case sends `GET` with `Accept: text/event-stream`. Keep `method` as `GET`.

```xml title="tests/chat.xml"
<TestCases>
  <TestCase>
    <name>chat round trip</name>
    <url>chat</url>
    <method>GET</method>
    <headers><Authorization>Bearer ${token}</Authorization></headers>
    <stream>
      <type>ws</type>
      <protocols><protocol>chat.v1</protocol></protocols>
      <steps>
        <step><send>{"type":"join","room":"lobby"}</send></step>
        <step><expect>{"type":"joined"}</expect><match>json</match><within>5000</within></step>
        <step><close>1000</close><reason>done</reason></step>
      </steps>
    </stream>
  </TestCase>
</TestCases>
```

```json title="tests/prices.json"
[
  {
    "name": "price feed",
    "url": "events",
    "method": "GET",
    "stream": {
      "type": "sse",
      "events": ["price", "status"],
      "steps": [
        { "expect": "ready" },
        { "event": "price", "expect": "{\"symbol\":\"ACME\"}", "match": "json", "within": 5000 }
      ]
    }
  }
]
```

Each step has exactly one of `send`, `expect` (with optional `match`, `event` and `within`), `close` (with optional `reason`) or `expectClose` (a close code; `0` accepts any code). A WebSocket case that doesn't close the connection itself is closed with 1000 at the end. On the block, `timeoutMs` (default 10000) bounds the handshake and each send, and `maxMessages` (default 1000) caps the messages kept per connection. Step values may use `${name}` variables.

The report shows the transcript as the response content, with status 101 for WebSocket and 200 for SSE. A failed step fails the case, and the error shows the step and the transcript.

## Limits

- Secrets: some values are shown as `****` in transcripts, traces and reports. Matching still sees the real values. Masked:
  - header values whose names end in `authorization`, `auth`, `cookie`, `token`, `secret`, `password`, `key`, `session`, `sig` and the like;
  - query parameters with such names, and user info in URLs;
  - JSON fields named like `password`, `token`, `apiKey`, `jwt` or `secret`;
  - the credential after `Bearer` or `Basic`, when it is 8 or more characters long.

  A header value with a control character (CR, LF, …) fails the step without showing the value.
- Each connection keeps at most `max` unconsumed messages and 8 M characters of them (the oldest are dropped, and a failed `expect` says so). Transcripts keep the last 500 entries, each cut at 2048 characters. A script may have at most 32 open connections.
- Binary WebSocket messages are noted in the transcript but can't be expected. SSE subscriptions do not reconnect, and SSE is receive-only.
- Headers the client must set itself (`Connection`, `Upgrade`, `Host`, `Sec-WebSocket-*`) are skipped and noted in the transcript. So is `Accept-Encoding`: compressed streams are not decoded.
- A `stream` case runs once. It is not a load test: a case with both `stream` and a `perfConfig` engine fails.
- A `stream` case skips the usual response checks (`expectedResCode`, content type, `expectedNodes`) and post-hooks. Its steps are its assertions.

Syntax: [language reference](../seleasy/REFERENCE.md#websocket--server-sent-events). Case fields: [test-case model](../reference/test-case-model.md).
