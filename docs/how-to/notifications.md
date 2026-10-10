---
title: Notifications
sidebar_position: 52
---

# Get notified when a scheduled run fails or recovers

The `gatf ui` server can tell you how a [scheduled run](schedules-and-triggers.md) ended, by email, in Slack, in Microsoft Teams, or by calling any webhook. Each notifier has rules:

- `fail`: every run that ends `FAILED` or `ERROR`;
- `recover`: a run that passes after the schedule's previous run failed;
- `always`: every finished run.

A message has a summary (schedule, status, trigger, duration), the failed tests, links to the report and the run history, and the environment profile. Every value is masked by the [secrets redactor](secrets.md) before it is sent, so a secret that GATF resolved (any `${secret:...}` value) never reaches a channel, even when it leaked into a test's error.

Notifications are opt-in. Nothing is sent until a `gatf-notify.json` file exists in the server folder, beside `gatf-schedules.json`. Restart the server to pick up changes.

## Example

```json title="gatf-notify.json"
{
  "baseUrl": "https://gatf.example.com",
  "timeoutSeconds": 10,
  "retries": 2,
  "notifiers": [
    {
      "id": "qa-slack",
      "type": "slack",
      "url": "${secret:SLACK_WEBHOOK_URL}",
      "on": ["fail", "recover"],
      "schedules": ["nightly-api"]
    },
    {
      "id": "qa-teams",
      "type": "teams",
      "url": "${secret:vault:kv/ci#teams-webhook}",
      "on": ["fail"]
    },
    {
      "id": "qa-mail",
      "type": "email",
      "on": ["fail", "recover"],
      "smtp": {
        "host": "smtp.example.com",
        "port": 587,
        "security": "starttls",
        "username": "gatf-bot@example.com",
        "password": "${secret:SMTP_PASSWORD}"
      },
      "from": "gatf-bot@example.com",
      "to": ["qa-team@example.com"],
      "subject": "[GATF] {{schedule}} {{event}}",
      "attachResults": true
    },
    {
      "id": "ops-hook",
      "type": "webhook",
      "url": "${secret:file:secrets/ops-hook.url}",
      "headers": { "Authorization": "Bearer ${secret:OPS_HOOK_TOKEN}" },
      "on": ["always"]
    }
  ]
}
```

Webhook URLs are secrets (anyone with a Slack or Teams webhook URL can post to the channel), so `url` must be a `${secret:...}` reference: `${secret:NAME}` for an environment variable, `${secret:file:PATH}` for a file (a relative path is read from the server folder), or `${secret:vault:MOUNT/PATH#KEY}`. The same goes for `smtp.password`, and for any webhook header whose name looks like a credential (`Authorization`, `X-Api-Key`, anything with `token`, `secret` or `signature`). A literal value is refused when the server starts.

## The notify file

| Field | Default | Meaning |
|---|---|---|
| `baseUrl` | | The address people open the console at. It prefixes the report and history links. Without it the links are relative (`/app/#/reports`). |
| `timeoutSeconds` | `10` | Limit for each call to a channel (connect and send), 1 to 120. A call that runs longer is stopped and counts as failed. |
| `retries` | `2` | Further attempts after a failed one, 0 to 5, with a pause of 1 s, then 2 s, 4 s ... (at most 10 s). Timeouts, network errors and HTTP 408, 429 and 5xx are retried. Other HTTP errors and a missing secret are not. |
| `id` | required | Letters, digits, `.`, `_` and `-`. Used in the server log. |
| `type` | required | `email`, `slack`, `teams` or `webhook`. |
| `enabled` | `true` | When `false`, the notifier sends nothing. |
| `on` | `["fail", "recover"]` | The rules: `fail`, `recover`, `always`. |
| `schedules` | every schedule | Schedule ids this notifier is for. |
| `url` | | Slack, Teams and webhook: the URL, as a secret reference. Redirects are not followed. |
| `headers` | | Webhook only: extra request headers. |
| `template` | built-in layout | The message text, with placeholders (below). For Teams it becomes the card's text; for a webhook, the `text` field. |
| `smtp.host` / `port` / `security` | — / `587` / `starttls` | The SMTP server. `security` is `starttls` (STARTTLS required), `tls` (SMTPS, usually port 465) or `none`. |
| `smtp.username` / `smtp.password` | | SMTP login; the password is a secret reference. |
| `from`, `to` | required for email | Sender and recipients. |
| `subject` | `[GATF] {{schedule}} {{event}}` | Email subject template. |
| `attachResults` | `false` | Email only: attach the run's `gatf-results.json` and `gatf-junit.xml` (masked, at most 2 MB each) when the run wrote them. |

If the file has a mistake (an unknown field, a literal secret, an unknown rule or placeholder), the server sends no notifications and logs why, naming the field but never its value. The schedules still run. Without a `gatf-schedules.json` (or with a broken one), nothing is sent and the log says so.

## Placeholders

`{{event}}` (`failed`, `recovered` or `passed`), `{{status}}`, `{{schedule}}`, `{{runId}}`, `{{trigger}}`, `{{detail}}`, `{{duration}}`, `{{message}}`, `{{profile}}`, `{{failedCount}}`, `{{failedTests}}` (one line per test, at most 20), `{{links}}`, `{{reportUrl}}` and `{{historyUrl}}`.

Values are inserted as text in one pass: a value that itself looks like `{{...}}` or `${...}` is never expanded. In Slack, `&`, `<` and `>` in values are escaped, so a test name cannot ping `@channel`.

While `gatf-notify.json` is loaded, each scheduled run uses the same reporter as `gatf test`: it writes `gatf-results.json` and `gatf-junit.xml` to the run's out folder (see [Run in CI](run-in-ci.md)), and the server log shows one line per test and a summary. The failed tests in the message come from that file, read before the next run can start. A load or multi-user run has no per-test results, so its message has the run's summary line (for example `2 testcases have failed`) and no list.

## Channels

- **Slack:** create an incoming webhook for the channel and store its URL in the secret. The message is posted as Slack text.
- **Microsoft Teams:** in the channel, add the *Post to a channel when a webhook request is received* workflow and store its URL. The message is an Adaptive Card with *Open report* and *Open history* buttons when `baseUrl` is set.
- **Webhook:** a JSON `POST` with `event`, `status`, `schedule`, `runId`, `trigger`, `detail`, `durationMs`, `message`, `profile`, `failedCount`, `failedTests` (name and error), `links` and `text`.
- **Email:** a plain-text message over SMTP, sent with Simple Java Mail, the library the mail plugin uses.

## Delivery

Notifications are sent in the background after the run is recorded in the history. Each notifier has its own queue and sends its messages in order, so a slow or failing channel never fails, delays or blocks a run, and never holds up another notifier. At most 64 notifications wait for one notifier; beyond that a notification is dropped and logged. The server log shows each one:

```text
[notify] notifier qa-slack: sent 'failed' for run mwjks1rz-1
[notify] notifier ops-hook: attempt 1 failed (HTTP 503); retrying
[notify] notifier qa-mail: gave up on run mwjks1rz-2 after 3 attempt(s): MailException: ...
```

The log never contains a webhook URL, a password or a response body.
