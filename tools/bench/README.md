# tools/bench

The repeatable GATF benchmark (Δ204). JDK only: `Bench.java` is a single-file program run against the shaded jar; `spa-bench.mjs` uses the frontend's own `node_modules`.

```bash
tools/bench/run.sh [--jar <shaded jar>] [--out <dir>] [--quick] [api|ecj|report|trace|soak|soak-sel ...]
java -cp alldep-jar/target/gatf-alldep-jar-<v>.jar tools/bench/Bench.java <scenario> [size] [--reps N] [--json out.json]
node tools/bench/spa-bench.mjs [results] [--reps N] [--json out.json]
```

Scenarios, defaults and how to read the results are in `docs/how-to/benchmark-and-tune.md`. Each scenario runs in its own JVM (`-Xms512m -Xmx2g`, override with `BENCH_JAVA_OPTS`), warms up once and reports the median. The fixture service sets `sun.net.httpserver.nodelay=true`: without it the JDK server's split writes meet the client's delayed ACK and every request costs about 44 ms, which measures the fixture rather than GATF.

Profile a scenario with JFR by adding the recorder to the JVM options:

```bash
BENCH_JAVA_OPTS="-Xmx2g -XX:StartFlightRecording=filename=api.jfr,settings=profile" tools/bench/run.sh api
jfr summary api.jfr
```

Compare builds only on the same idle machine; `out/` is ignored by git.
