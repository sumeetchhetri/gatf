---
title: "Module 7: Extending with plugins"
sidebar_label: "7. Extending with plugins"
sidebar_position: 14
---

# Module 7: Extending with plugins

**Track:** Extending · **Time:** 70 minutes (lesson 30, lab 40) · **Lab:** [`extending-plugins`](https://github.com/sumeetchhetri/gatf/tree/master/sample-project/training/extending-plugins) · **Needs:** a JDK (`javac`, `jar`) and some Java

## Objectives

After this module you can:

- name GATF's extension points and pick the right one for a need;
- write a load engine plugin against the `PerfEngine` interface;
- package a plugin so GATF finds it in `plugins/` without being rebuilt;
- feed your plugin's numbers into the same SLO gate as the built-in engines.

## Lesson

### Extension points

| You need | Extend with |
|---|---|
| a new seleasy statement | a step plugin: a static method mapped in `plugins.txt`, or a class implementing `GatfStepPlugin` |
| a new `perfConfig.type` | a load engine implementing `com.gatf.executor.perf.PerfEngine` |
| rows from a new source | a `TestDataProvider` or `TestDataSource` class |
| code around every API case | `@PreTestCaseExecutionHook` / `@PostTestCaseExecutionHook` methods |

Step plugins and load engines are jars in a `plugins/` folder (under the test-case folder, the base path or the working folder), loaded in their own class loader through `META-INF/services`. See [Extend GATF with plugins](../how-to/plugins.md) and [plugin names and reloading](../how-to/plugin-names-and-reloading.md).

### A load engine

`PerfEngine` has two methods to write: `name()`, the `perfConfig.type` value, and `execute`, which runs the load for one case and reports it:

```java
public interface PerfEngine {
    String name();                       // [a-z][a-z0-9_-]*, e.g. "sequential"
    default String description() { return ""; }
    void execute(AcceptanceTestContext context, TestCase tc, TestCaseReport tcr, boolean singleExecutionContext) throws Exception;
}
```

Inside `execute`:

- `tc.getPerfConfig()` holds the shared settings (`connections`, `threads`, `rate`, `durationSeconds`, `timeout`, …) and `tc.getAurl()`, `tc.getMethod()` and `tc.getHeaders()` the request;
- add one map per target to `tcr.getPerfResult()`, with the common keys (`total_requests`, `rps`, `lat_avg_ms`, `lat_p50_ms`, `lat_p90_ms`, `lat_p99_ms`, `lat_max_ms`, `transport_errors`, `non_2xx`), so reports and SLO thresholds treat your engine like a built-in one;
- set the status with `tcr.setStatus(TestStatus.Success.status)` (or `Failed`, with `tcr.setErrorText(...)`), and a short summary with `tcr.setResponseContent(...)`.

A built-in name cannot be taken, and an unknown type fails the case with the list of valid names.

### Package it

```text
plugin-src/
  com/example/training/SequentialEngine.java
  META-INF/services/com.gatf.executor.perf.PerfEngine    (one line: com.example.training.SequentialEngine)
```

Compile against the GATF jar and put the jar in `tests/plugins/`:

```bash
GATF_JAR=~/.gatf/versions/5.0.1/lib/gatf.jar
javac -cp "$GATF_JAR" -d build/classes $(find plugin-src -name '*.java')
cp -r plugin-src/META-INF build/classes/
mkdir -p tests/plugins
jar cf tests/plugins/training-plugin.jar -C build/classes .
```

Then `<type>sequential</type>` in a case's `perfConfig` selects it, and the config's `slo` thresholds apply to its numbers.

## Lab

Folder: `sample-project/training/extending-plugins`. Start the [training shop](index.md#start-the-training-shop).

1. From `start/`, build the plugin as above and run `gatf test`. The case fails with `Unknown perfConfig.type 'sequential'`: the jar has no `META-INF/services` entry yet.
2. Add `plugin-src/META-INF/services/com.gatf.executor.perf.PerfEngine` naming your class, rebuild, and run again. Now it fails with the engine's own `UnsupportedOperationException`.
3. Write `execute` as the `TODO` comments say: send `connections` × 20 requests to `tc.getAurl()` one after another with `java.net.http.HttpClient`, time each one, and report the common keys (sort the latencies for the percentiles).
4. Rebuild and run: the case passes and the summary ends with `SLO: 2 threshold(s) met`. Open the report and compare your engine's numbers with wperfk's from module 3.
5. Point the case at `api/products/p9` (a 404) and run: your engine should count `non_2xx`, fail the case and breach `error_rate <= 0%`. Change it back.
6. Check your work: `java tools/training/TrainingLabs.java verify extending-plugins`. It compiles your `plugin-src/` against GATF, packages it the same way and runs the case.

The solution is in `solution/plugin-src/`.

## Self-check

1. Which extension point adds a new `perfConfig.type`, and which adds a seleasy statement?
2. Why must the engine report `lat_p99_ms` and `non_2xx` under exactly those names?
3. The jar is in `tests/plugins/`, but GATF says the type is unknown. What is the likely cause?
4. Can a plugin replace the built-in `wrk` engine?
5. Why is a sequential engine a poor tool for capacity testing?

### Answers

1. A `PerfEngine` in a `plugins/` jar; a step plugin (`plugins.txt` or `GatfStepPlugin`).
2. Reports and SLO thresholds read the common keys; with other names the gate sees the metric as missing.
3. No `META-INF/services/com.gatf.executor.perf.PerfEngine` entry in the jar (or a typo in the class name in it).
4. No: a built-in name cannot be replaced; the plugin is skipped with a warning.
5. One request at a time measures latency without concurrency: it never shows how the system behaves when many requests compete.

## Next

The [capstone project](capstone.md). Going further: [load tools](../load-tools.md#your-own-engine-perf-engine-spi), [MCP server](../how-to/mcp-server.md), the [plugins section](../seleasy/REFERENCE.md#plugins) of the language reference.
