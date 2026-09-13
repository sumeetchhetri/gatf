---
title: Plugin names and reloading
sidebar_position: 29
---

# Plugin names and reloading

## Built-in names win

A step plugin from `plugins.txt` or from a jar in `plugins/` cannot replace a built-in plugin (`jsonread`, `jsonwrite`, `jsonpath`, `xmlread`, `xmlwrite`, `xmlpath`, `api`, `curl`). Names are compared trimmed and lower-cased, so `Curl` and `curl ` are `curl` too. The built-in is used and the compile log names the plugin that was ignored:

```text
plugins.txt: 'curl' (com.acme.MyCurl@run) has the name of a built-in plugin and is ignored: 'curl' stays the built-in. Rename the plugin.
plugins/: 'curl' (com.acme.Curl in acme-1.0.jar) has the name of a built-in plugin and is ignored: 'curl' stays the built-in. Rename the plugin.
```

Rename it, for example in `plugins.txt`:

```text
acmecurl=com.acme.MyCurl@run
```

Between two non-built-in plugins, the first definition wins (`plugins.txt` before `plugins/`), with a warning for the other one. An entry you remove from `plugins.txt` is gone at the next compile; you don't need to restart the server.

The built-ins keep working as before:

```sel title="builtin-plugins.sel"
open chrome
jsonpath '{"a": "abc", "b": 1}' '$.a'
```

## Reloading a rebuilt jar

GATF re-scans `plugins/` before each script compile and run. A jar counts as changed when its name, size, modification time or content changes; the content is compared by SHA-256, so a jar rebuilt with the same size and time stamp (a reproducible build, `cp -p`) is still reloaded. Each reload creates new plugin instances and calls their `init` again.

See [Extend GATF with plugins](plugins.md) for writing plugins.
