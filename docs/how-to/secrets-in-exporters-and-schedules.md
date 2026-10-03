---
title: Secrets in exporters and schedules
sidebar_position: 59
---

# Use secret references in metrics exporters and schedules

Two settings that hold credentials outside a test also take a [secret reference](secrets.md): the headers of a load-metrics exporter and the secret of a schedule's webhook. The value comes from the environment, a file or Vault, and GATF masks it in every output.

## A metrics exporter token

Write the reference inside the header value. GATF resolves it when the load case starts and sends the real value:

```json title="gatf-config-metrics.json"
{
  "baseUrl": "http://localhost:8880",
  "testCaseDir": "tests",
  "outFilesDir": "out-load",
  "loadMetrics": {
    "exporters": [
      {
        "type": "otlp",
        "url": "https://otel.example.com/v1/metrics",
        "headers": { "Authorization": "Bearer ${secret:vault:kv/observability#otlp-token}" }
      }
    ]
  }
}
```

The run-start check scans the config, so a reference that can't be resolved stops the run before any test, with a message that names the reference and never a value. `env:NAME` values keep working as before.

## A webhook secret

A schedule's `triggers.webhook.secret` takes one whole reference. A relative `file:` path starts at the server folder, as `file:path` does:

```json title="gatf-schedules.json"
{
  "schedules": [
    {
      "id": "deploy-smoke",
      "pluginType": "executor-sel",
      "files": ["smoke/login.sel"],
      "triggers": { "webhook": { "secret": "${secret:file:.secrets/hook}" } }
    }
  ]
}
```

The value must still be at least 16 characters, and a literal secret is refused. If the reference can't be resolved when the server starts, the webhook is disabled and the Schedules view shows why, naming the reference and never a value.

## Where a resolved value is masked

Besides reports, traces, logs and MCP replies, every feature that writes its own text masks a resolved value as `***`: GraphQL reports, the gRPC `grpcurl` line and response metadata, WebSocket and SSE transcripts, load reports and metric tags, SLO labels, OpenAPI drift samples, database messages, `gatf docs` pages, `gatf import` output, elastic-worker logs, desktop-app session errors and schedule history.
