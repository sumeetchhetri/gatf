---
title: Schedules and triggers
sidebar_position: 38
---

# Run suites on a schedule or from a trigger

The `gatf ui` server can run suites unattended. A schedule can start a run in five ways:

- a cron expression, read in a time zone;
- a signed webhook, so CI or a git host can call it;
- a file dropped into a watched folder;
- a new commit on a git branch or tag (polled);
- **Run now** in the console.

Every fire is recorded in a run history with its status, duration and a link to the report. A schedule never runs over itself: a fire that arrives while its previous run is still going is skipped (and logged), or queued if you ask for that.

Schedules are opt-in. Nothing runs until a `gatf-schedules.json` file exists in the server folder (the folder `gatf ui` serves). Edit the file, then restart the server to pick up the changes.

## Example

```json title="gatf-schedules.json"
{
  "historyKeep": 200,
  "schedules": [
    {
      "id": "nightly-api",
      "name": "Nightly API regression",
      "cron": "0 2 * * MON-FRI",
      "timezone": "Asia/Kolkata",
      "pluginType": "executor-api",
      "config": "gatf-config.xml",
      "tag": "regression",
      "overlap": "SKIP"
    },
    {
      "id": "deploy-smoke",
      "pluginType": "executor-sel",
      "files": ["smoke/login.sel", "smoke/checkout.sel"],
      "overlap": "QUEUE",
      "triggers": {
        "webhook": { "secret": "env:GATF_HOOK_SECRET", "github": true },
        "fileDrop": { "dir": "drops", "glob": "*.ready", "pollSeconds": 5 },
        "gitRef": { "repo": "https://github.com/acme/shop.git", "ref": "main", "pollSeconds": 60 }
      }
    }
  ]
}
```

Open **More → Schedules** in the console to see each schedule's next fire time, its state and the run history, and to start one with **Run now**.

## The schedules file

| Field | Default | Meaning |
|---|---|---|
| `historyKeep` | `200` | History entries to keep, for all schedules together. They are stored in `gatf-schedules-history.jsonl` beside the file. |
| `id` | required | Letters, digits, `.`, `_` and `-`, at most 64 characters. Also the webhook path. |
| `name` | | A label for the console. |
| `enabled` | `true` | When `false`, the schedule is listed but nothing starts it. |
| `cron` | | Five fields: minute, hour, day of month, month and day of week. Each field takes `*`, lists, ranges and steps (`*/15`, `1-5`). Months and days also take names (`JAN`, `MON-FRI`), and day of week `0` and `7` are both Sunday. The macros `@hourly`, `@daily`, `@weekly`, `@monthly` and `@yearly` work too. If both day fields are set, a day matches when either matches (as in Vixie cron). |
| `timezone` | `UTC` | The IANA zone the cron expression is read in, for example `Asia/Kolkata`. In the spring daylight-saving change, a time that does not exist fires an hour later (02:30 fires at 03:30). In the autumn change, a time that happens twice fires once, unless the hour field is `*` (as in Vixie cron, `*/5 * * * *` keeps firing every 5 minutes through the repeated hour). |
| `pluginType` | `executor-api` | Use `executor-api` for API and load suites, `executor-sel` for seleasy UI suites. |
| `config` | the default config | A config file relative to the server folder, as in the console's config picker. |
| `files` | everything | The test files to run, as in the Execute view. |
| `grep`, `grepInvert`, `tag` | | The same filters as the CLI's `--grep`, `--grep-invert` and `--tag`. |
| `overlap` | `SKIP` | What to do with a fire while this schedule has a run in flight. `SKIP` drops it. `QUEUE` keeps at most one run waiting behind the running one. A dropped fire appears in the history as `SKIPPED` with the reason. |
| `triggers.webhook.secret` | | A secret reference: `env:NAME`, `file:path` (relative to the server folder), or one [`${secret:...}` reference](secrets.md) such as `${secret:vault:kv/ci#hook}` (a relative `file:` path again starts at the server folder). It must be at least 16 characters. A literal secret in the file is refused. |
| `triggers.webhook.github` | `false` | Also accept GitHub's `X-Hub-Signature-256` header. |
| `triggers.fileDrop.dir` / `glob` / `pollSeconds` | — / `*` / `5` | The watched folder, which file names count, and how often to look. |
| `triggers.gitRef.repo` / `ref` / `pollSeconds` | — / `main` / `60` | The repository as `git ls-remote` takes it (https, http, ssh, git or file), the branch or tag to watch, and how often to poll (at least 10 seconds). |

A schedule needs a `cron` expression, at least one trigger, or both. If the file has any mistake (an unknown field, a bad cron expression, an unknown time zone, a literal secret), the server does not start any schedule. The console's Schedules view then shows the error, and so does the server log.

Scheduled runs execute one at a time, and never at the same time as a run started from the console's Execute view: a scheduled run waits for a console run to end (up to 2 hours, then it is recorded as `ERROR`), and Execute says a scheduled run is in progress instead of starting. While a scheduled run waits for the console, later fires of every schedule wait behind it (or are skipped, by their overlap rule). A run with failing tests is `FAILED`, a run that could not finish is `ERROR`, and a run that passed is `PASSED`.

## Webhook

`POST /trigger/<id>` with the raw body you want to sign, plus two headers:

- `X-Gatf-Timestamp`: the current Unix time in seconds;
- `X-Gatf-Signature`: `sha256=` followed by the hex HMAC-SHA256 of `<timestamp>.<body>`, keyed with the secret.

The server answers:

- `202` with `runId` when the run is queued;
- `409` with status `SKIPPED` when the fire overlaps a running one, or the schedule is disabled;
- `401` for a missing, wrong, stale or replayed signature. Stale means more than 5 minutes off the server clock. An unknown schedule gets the same `401`.

The webhook does not use the console login, and bodies over 1 MiB are refused with `413`.

```bash
SECRET="$GATF_HOOK_SECRET"
BODY='{"commit":"4f2a9c1"}'
TS=$(date +%s)
SIG=$(printf '%s.%s' "$TS" "$BODY" | openssl dgst -sha256 -hmac "$SECRET" -hex | sed 's/^.* //')
curl -sS -X POST "http://localhost:9080/trigger/deploy-smoke" \
  -H "X-Gatf-Timestamp: $TS" -H "X-Gatf-Signature: sha256=$SIG" \
  -H 'Content-Type: application/json' --data "$BODY"
```

For GitHub, set `"github": true` and add a webhook whose payload URL is `http://<server>/trigger/deploy-smoke`, with content type `application/json` and the same secret. GitHub signs the body alone and sends no timestamp, so the server refuses a repeated `X-GitHub-Delivery` id or an identical signed body for 24 hours. A captured call older than that could be replayed, so prefer the GATF headers where that matters.

The signature covers the timestamp and the body, not the schedule id: give each schedule its own secret.

## File drop and git ref

- **File drop.** A file that matches the glob fires once it has stopped changing, that is, after two polls in a row with the same size and time. It is then moved into `drops/.processed/`, so the same drop never fires twice. While the schedule is busy (its overlap rule would skip a fire), new files stay in the folder and are picked up later, so no drop is lost. Hidden files and folders are ignored.
- **Git ref.** The first poll after the server starts only notes the current commit. Each later change of the ref fires one run. `git` must be on the server's `PATH`. It runs with prompts off and a 30-second timeout, and credentials in the URL are masked in the history and the log.

## Run history and notifications

`GET /schedules/history?limit=50&id=<id>` returns the newest runs first. Each run has the trigger, a detail (the cron slot, the file name, the new commit), the status, the timings, the message and links. The history never contains a secret. To be told when a run fails or recovers, by email, Slack, Teams or a webhook, see [Notifications](notifications.md). An extension can also react to finished runs by implementing `com.gatf.schedule.RunListener` and registering it in `META-INF/services/com.gatf.schedule.RunListener`.

See the [Server REST API](../reference/rest-api.md) for `/schedules` and `/trigger`.
