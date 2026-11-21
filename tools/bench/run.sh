#!/usr/bin/env bash
#    Copyright 2013-2026, Sumeet Chhetri
#
#    Licensed under the Apache License, Version 2.0 (the "License");
#    you may not use this file except in compliance with the License.
#    You may obtain a copy of the License at
#
#    http://www.apache.org/licenses/LICENSE-2.0
#
#    Unless required by applicable law or agreed to in writing, software
#    distributed under the License is distributed on an "AS IS" BASIS,
#    WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
#    See the License for the specific language governing permissions and
#    limitations under the License.
#
# run.sh -- the Δ204 benchmark suite: every scenario of Bench.java in its own JVM, results as JSON.
#
#   tools/bench/run.sh [--jar <shaded jar>] [--out <dir>] [--quick] [scenario ...]
#
# Defaults: the newest alldep-jar/target/gatf-alldep-jar-*.jar, out dir tools/bench/out/<timestamp>, every scenario.
# --quick runs smaller sizes (a smoke check of the harness, not numbers to compare).
# To compare two builds, run it once per jar on the same machine and diff the JSON (see README.md).
#
# Δ239: tools/bench/run.sh compare [ui] [api] [load] [--runs N] [--label "..."] [--publish] [--require-all] [--quick]
# runs GATF next to Playwright, newman and k6 (compare/compare.mjs) and writes summary.json + summary.md to
# <out>/compare (default tools/bench/out/<timestamp>/compare). Options are in tools/bench/README.md.
set -euo pipefail
HERE="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
REPO="$(cd "${HERE}/../.." && pwd)"
if [ "${1:-}" = compare ]; then
  shift; JAR=""; OUT=""; REST=()
  while [ $# -gt 0 ]; do
    case "$1" in
      --jar) JAR="${2:?--jar needs a value}"; shift 2 ;;
      --out) OUT="${2:?--out needs a value}"; shift 2 ;;
      *) REST+=("$1"); shift ;;
    esac
  done
  if [ -z "${JAR}" ]; then
    JAR="$(ls -t "${REPO}"/alldep-jar/target/gatf-alldep-jar-*.jar 2>/dev/null | grep -Ev '(original-|-sources|-javadoc)' | head -1 || true)"
  fi
  [ -n "${JAR}" ] && [ -f "${JAR}" ] || { echo "No shaded jar: mvn -q -pl alldep-jar -am package -DskipTests (or --jar)" >&2; exit 1; }
  OUT="${OUT:-${HERE}/out/$(date +%Y%m%d-%H%M%S)/compare}"
  exec node "${HERE}/compare/compare.mjs" --jar "${JAR}" --out "${OUT}" ${REST[@]+"${REST[@]}"}
fi
JAR=""; OUT=""; QUICK=0; SC=()
while [ $# -gt 0 ]; do
  case "$1" in
    --jar) JAR="$2"; shift 2 ;;
    --out) OUT="$2"; shift 2 ;;
    --quick) QUICK=1; shift ;;
    *) SC+=("$1"); shift ;;
  esac
done
if [ -z "${JAR}" ]; then
  JAR="$(ls -t "${REPO}"/alldep-jar/target/gatf-alldep-jar-*.jar 2>/dev/null | grep -Ev '(original-|-sources|-javadoc)' | head -1 || true)"
fi
[ -n "${JAR}" ] && [ -f "${JAR}" ] || { echo "No shaded jar: mvn -q -pl alldep-jar -am package -DskipTests (or --jar)" >&2; exit 1; }
OUT="${OUT:-${HERE}/out/$(date +%Y%m%d-%H%M%S)}"
mkdir -p "${OUT}"
[ ${#SC[@]} -gt 0 ] || SC=(api ecj report trace soak soak-sel)
JAVA_OPTS="${BENCH_JAVA_OPTS:--Xms512m -Xmx2g}"
for s in "${SC[@]}"; do
  case "$s" in
    api)      size=5000;   reps=5; [ $QUICK = 1 ] && size=200 reps=1 ;;
    ecj)      size=200;    reps=3; [ $QUICK = 1 ] && size=10 reps=1 ;;
    report)   size=10000;  reps=5; [ $QUICK = 1 ] && size=500 reps=1 ;;
    trace)    size=200000; reps=5; [ $QUICK = 1 ] && size=5000 reps=1 ;;
    soak)     size=50;     reps=1; [ $QUICK = 1 ] && size=4 ;;
    soak-sel) size=20;     reps=1; [ $QUICK = 1 ] && size=2 ;;
    *) echo "unknown scenario $s" >&2; exit 2 ;;
  esac
  # shellcheck disable=SC2086
  (cd "${REPO}" && java ${JAVA_OPTS} -Dgatf.repo="${REPO}" -cp "${JAR}" "${HERE}/Bench.java" "$s" "$size" --reps "$reps" --json "${OUT}/$s.json" 2> "${OUT}/$s.log") \
    | grep '^\[bench\]' || { echo "scenario $s failed" >&2; exit 1; }
done
echo "results: ${OUT}"
