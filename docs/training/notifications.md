---
title: "Module 6b: Notifications"
sidebar_label: "6b. Notifications"
sidebar_position: 13
---

# Module 6b: Notifications

**Track:** CI · **Time:** 45 minutes (lesson 20, lab 25) · **Lab:** [`notifications`](https://github.com/sumeetchhetri/gatf/tree/master/sample-project/training/notifications)

## Objectives

After this module you can:

- run a suite on a schedule from the `gatf ui` server, and start it by hand with **Run now**;
- send a run's outcome to Slack, Teams, email or any webhook;
- notify only when a schedule fails and when it recovers, so a channel stays worth reading;
- keep webhook URLs, tokens and every resolved secret out of files and messages.

It builds on [module 6](ci-integration.md): CI tells you about the runs a change triggers; notifications tell you about the runs nobody is watching.

## Lesson

### Scheduled runs live in the server

`gatf test` runs once and exits; its exit code and reports are the whole story. A nightly regression or an hourly health check runs inside the `gatf ui` server instead, from a `gatf-schedules.json` file in the server's folder:

```json title="gatf-schedules.json"
{
  "schedules": [
    {
      "id": "nightly-api",
      "name": "Nightly API checks",
      "cron": "0 2 * * *",
      "timezone": "UTC",
      "pluginType": "executor-api",
      "config": "gatf-config.json",
      "overlap": "SKIP"
    }
  ]
}
```

A schedule needs a `cron` expression, a trigger (a signed webhook, a dropped file, a new commit) or both. **More → Schedules** in the console shows each schedule's next run and its history, and **Run now** starts it at once (the same as `POST /schedules/run?id=nightly-api`). Every run is recorded as `PASSED`, `FAILED` or `ERROR` in `gatf-schedules-history.jsonl`. See [schedules and triggers](../how-to/schedules-and-triggers.md) for every option.

### Notifiers and their rules

A `gatf-notify.json` file beside the schedules file turns notifications on. Each notifier has a channel and rules:

```json title="gatf-notify.json"
{
  "timeoutSeconds": 10,
  "retries": 2,
  "notifiers": [
    {
      "id": "shop-hook",
      "type": "webhook",
      "url": "${secret:file:secrets/shop-hook.txt}",
      "headers": { "Authorization": "Bearer ${secret:TRAINING_HOOK_TOKEN}" },
      "on": ["fail", "recover"],
      "schedules": ["nightly-api"],
      "template": "{{schedule}} {{event}}: {{failedCount}} failed\n{{failedTests}}"
    }
  ]
}
```

- `type` is `slack`, `teams`, `email` or `webhook`. A webhook gets a JSON `POST` with `event`, `status`, `schedule`, `failedCount`, `failedTests` (name and error), `links` and `text`, the rendered `template`.
- `on` picks the rules: `fail` (a run ends `FAILED` or `ERROR`), `recover` (a run passes after the schedule's previous run failed), `always` (every run). `fail` and `recover` is the default and usually right: one message when something breaks, one when it is fixed, and silence while nothing changes.
- `schedules` limits a notifier to some schedules; `template` uses placeholders such as `{{schedule}}`, `{{event}}`, `{{failedCount}}`, `{{failedTests}}` and `{{reportUrl}}`.

Delivery happens in the background after the run is recorded, with `retries` on timeouts and server errors; a slow channel never delays or fails a run. The server log has one line per message: `[notify] notifier shop-hook: sent 'failed' for run mwti5y3b-1`. Restart the server after changing either file.

### Secrets stay secret

A webhook URL is itself a secret (anyone who has a Slack webhook URL can post to the channel), so `url` must be a `${secret:...}` reference: `${secret:NAME}` for an environment variable, `${secret:file:PATH}` for a file (relative to the server's folder), or `${secret:vault:...}`. The same goes for an SMTP password and for any credential-looking header (`Authorization`, `X-Api-Key`). A literal value is refused when the server starts, and the log names the field, never the value.

Messages are masked too: every value GATF resolved from a secret is replaced by `***` before it is sent, even when it leaked into a test's error. The log never shows a webhook URL, a password or a response body.

## Lab

Folder: `sample-project/training/notifications`. Start the [training shop](index.md#start-the-training-shop). Its webhook inbox records what is posted to `http://127.0.0.1:8090/api/hooks/<name>` with the header `Authorization: Bearer hook-token-51c2e8` (its default token), and `GET` on the same URL lists it.

1. From `start/`, set the two secrets your server will need: `export TRAINING_PARTNER_KEY=rotated-key-0000` (a key the partner API no longer accepts) and `export TRAINING_HOOK_TOKEN=hook-token-51c2e8`. Run `gatf ui 9080 .`, open **More → Schedules** and click **Run now** on `nightly-api`: it ends `FAILED`, and nobody hears about it.
2. Create `secrets/shop-hook.txt` holding the inbox URL `http://127.0.0.1:8090/api/hooks/nightly`.
3. Create `gatf-notify.json` with the `shop-hook` notifier above. Restart the server and click **Run now** again. The log says `sent 'failed'`; `curl -s http://127.0.0.1:8090/api/hooks/nightly` shows the message, with `Partner stock` among the failed tests.
4. Fix the key: `export TRAINING_PARTNER_KEY=partner-key-7f3a9c`, restart, **Run now**: the run passes and the inbox gets a `recovered` message. Run it once more: it passes, and no message is sent.
5. Search the server log, `out/` and the inbox for the hook token and for both partner keys: none of them is there.
6. Check your work: `java tools/training/TrainingLabs.java verify notifications`. It starts `gatf ui` twice, once with the rotated key and once with the right one, fires the schedule each time and checks what the inbox received.

The solution is in `solution/`. As in [module 3b](live-load-view.md), note that the console rewrites `gatf-config.json` with every default filled in when it runs it.

## Self-check

1. Why doesn't `gatf test` send notifications?
2. A schedule fails five nights in a row. How many messages does a notifier with `["fail", "recover"]` send? And with `["recover"]`?
3. Why must a Slack webhook URL be a secret reference?
4. A test's error message contains the partner key. What does the notification show?
5. The Slack channel is down for a minute. Does the scheduled run fail?

### Answers

1. Notifications belong to scheduled runs in the `gatf ui` server; a one-off run reports through its exit code and report files, which CI reads.
2. Five (one per failed run); none, until a run passes after a failure.
3. The URL is the credential: whoever has it can post to the channel.
4. `***`: every resolved secret is masked before a message is sent.
5. No: delivery is in the background, retried on timeouts and server errors, and never fails or delays a run.

## Next

[Module 7: Extending with plugins](extending-with-plugins.md). Going further: [notifications](../how-to/notifications.md), [schedules and triggers](../how-to/schedules-and-triggers.md), [use secrets](../how-to/secrets.md).
