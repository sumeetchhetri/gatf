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
# run-smoke.sh -- Phase-0 smoke guardrail for GATF / seleasy.
#
# Stages, cheapest first. Each stage only runs if its prerequisites are present,
# so the same script works in CI (lint only) and on a full workstation (lint +
# build + real browser run against a Selenium endpoint).
#
#   1. LINT     (always) offline structural check of every sample-project/tests/**/*.sel
#               via sel-lint.py (Δ181: was the deleted top-level sample folder)
#               -- no JDK, no build, no browser. This is the CI gate.
#   2. BUILD    (opt-in) build the shaded fat jar with Maven, unless a jar is
#               already provided/resolved.  Enable with --build or BUILD=1.
#   3. RUN      (opt-in) drive GATF over the standalone sample scripts end-to-end
#               (sample-project/tests/*.sel; the ui/ flows need the sample app)
#               (parse -> transpile -> compile -> headless run). Requires a full
#               JDK and, per decision D-1, a Selenium endpoint in
#               SELENIUM_REMOTE_URL (official selenium/standalone-* or a Grid).
#               Skipped with a clear notice when no endpoint is configured.
#
# Env / flags:
#   GATF_JAR=<path>            explicit shaded jar (else auto-resolved / built)
#   JAVA_HOME=<path>           full JDK (needed for the in-process javac in RUN)
#   SELENIUM_REMOTE_URL=<url>  e.g. http://localhost:4444  (enables RUN)
#   BUILD=1 | --build          force the Maven build stage
#   --strict                   fail the lint on unrecognised keywords too
#   --lint-only                stop after stage 1
#
# Exit non-zero if any enabled stage fails.
set -euo pipefail

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
REPO_ROOT="$(cd "${SCRIPT_DIR}/../.." && pwd)"
cd "${REPO_ROOT}"

STRICT=""
LINT_ONLY=0
BUILD="${BUILD:-0}"
for arg in "$@"; do
  case "$arg" in
    --strict)    STRICT="--strict" ;;
    --lint-only) LINT_ONLY=1 ;;
    --build)     BUILD=1 ;;
    -h|--help)   sed -n '2,40p' "$0"; exit 0 ;;
    *) echo "unknown argument: $arg" >&2; exit 2 ;;
  esac
done

log()  { printf '\n\033[1m== %s ==\033[0m\n' "$*"; }
note() { printf '   %s\n' "$*"; }

# ---------------------------------------------------------------------------
log "Stage 1/3  LINT  (offline structural check)"
SAMPLES="sample-project/tests"
LINT_FILES=()
while IFS= read -r f; do LINT_FILES+=("$f"); done < <(find "${SAMPLES}" -name '*.sel' -type f | LC_ALL=C sort)
[ "${#LINT_FILES[@]}" -gt 0 ] || { echo "no .sel scripts under ${SAMPLES}" >&2; exit 1; }
python3 tools/smoke/sel-lint.py --regen ${STRICT} "${LINT_FILES[@]}"
note "lint passed (${#LINT_FILES[@]} scripts under ${SAMPLES})"

# Editor logic unit test (seleasy cross-file nav wiring) — runs only when the frontend toolchain
# is available (needs node + a local bundler: the frontend's rolldown, or esbuild); skipped in a bare CI lint otherwise.
# Δ240b: Vite 8 dropped esbuild from frontend/node_modules, which made this stage skip on every machine.
if command -v node >/dev/null 2>&1 && { [ -x frontend/node_modules/.bin/esbuild ] || [ -x frontend/node_modules/.bin/rolldown ] \
    || [ -x vscode-extension/node_modules/.bin/esbuild ]; }; then
  node tools/smoke/test-nav-wiring.mjs
  note "nav-wiring test passed"
else
  note "nav-wiring test skipped (node or a bundler not present: npm ci in frontend/)"
fi

# M1 auto-wait probe (injected JS) against a mocked DOM — needs node only.
if command -v node >/dev/null 2>&1; then
  node tools/smoke/test-actionability.mjs >/dev/null
  note "actionability probe test passed"
else
  note "actionability probe test skipped (node not present)"
fi

# Q9 per-navigation web-vitals observer (injected JS) against a mocked Performance API — needs node only.
if command -v node >/dev/null 2>&1; then
  node tools/smoke/test-web-vitals.mjs >/dev/null
  note "web-vitals observer test passed"
else
  note "web-vitals observer test skipped (node not present)"
fi

# M3 semantic-locator resolver (injected JS) against jsdom — needs node + the frontend dev deps.
if command -v node >/dev/null 2>&1 && [ -d frontend/node_modules/jsdom ]; then
  node tools/smoke/test-semantic.mjs >/dev/null
  note "semantic locator resolver test passed"
else
  note "semantic locator resolver test skipped (node/jsdom not present)"
fi

# M11 fake clock (injected JS) in a node vm — needs node only.
if command -v node >/dev/null 2>&1; then
  node tools/smoke/test-clock.mjs >/dev/null
  note "fake clock test passed"
else
  note "fake clock test skipped (node not present)"
fi

# M10 a11y check runner with the bundled axe-core against jsdom — needs node + the frontend dev deps.
if command -v node >/dev/null 2>&1 && [ -d frontend/node_modules/jsdom ]; then
  node tools/smoke/test-a11y.mjs >/dev/null
  note "a11y check runner test passed"
else
  note "a11y check runner test skipped (node/jsdom not present)"
fi

# H1 (Δ149) healer: the Java snapshot resolver's pinned counts still match the page resolver on jsdom.
if command -v node >/dev/null 2>&1 && [ -d frontend/node_modules/jsdom ]; then
  node tools/smoke/test-heal-parity.mjs >/dev/null
  note "healer snapshot-resolver parity test passed"
else
  note "healer snapshot-resolver parity test skipped (node/jsdom not present)"
fi

if [ "${LINT_ONLY}" = "1" ]; then
  log "done (--lint-only)"; exit 0
fi

# ---------------------------------------------------------------------------
log "Stage 2/3  BUILD  (resolve or build the shaded fat jar)"
resolve_jar() {
  if [ -n "${GATF_JAR:-}" ] && [ -f "${GATF_JAR}" ]; then echo "${GATF_JAR}"; return; fi
  # newest shaded jar under the module target dir
  local cand
  cand="$(ls -t alldep-jar/target/gatf-alldep-jar-*.jar 2>/dev/null | grep -Ev '\-(sources|javadoc)\.jar$' | head -1 || true)"
  [ -n "${cand}" ] && echo "${cand}"
}

GATF_JAR="$(resolve_jar || true)"
if [ -z "${GATF_JAR:-}" ] || [ "${BUILD}" = "1" ]; then
  if command -v mvn >/dev/null 2>&1; then
    note "running: mvn -q -pl alldep-jar -am package -DskipTests"
    mvn -q -pl alldep-jar -am package -DskipTests
    GATF_JAR="$(resolve_jar || true)"
  else
    note "mvn not found and no prebuilt jar -- cannot build."
    note "install Maven or set GATF_JAR=<path to shaded jar>."
    exit 1
  fi
fi
[ -n "${GATF_JAR:-}" ] || { echo "no shaded jar produced" >&2; exit 1; }
GATF_JAR="$(cd "$(dirname "${GATF_JAR}")" && pwd)/$(basename "${GATF_JAR}")"   # absolute: we cd into WORK to run
note "using jar: ${GATF_JAR}"

# ---------------------------------------------------------------------------
log "Stage 3/3  RUN  (parse -> transpile -> compile -> headless run)"
if [ -z "${SELENIUM_REMOTE_URL:-}" ]; then
  note "SELENIUM_REMOTE_URL not set -- skipping the browser run stage."
  note "Per D-1, point this at an official Selenium endpoint to run headlessly, e.g.:"
  note "  docker run -d -p 4444:4444 --shm-size=2g selenium/standalone-chrome:latest"
  note "  SELENIUM_REMOTE_URL=http://localhost:4444 JAVA_HOME=/path/to/jdk \\"
  note "    tools/smoke/run-smoke.sh --build"
  log "done (lint + build only; run stage skipped)"
  exit 0
fi

: "${JAVA_HOME:?RUN stage needs a full JDK in JAVA_HOME (for the generated-test javac)}"

WORK="$(mktemp -d)"
trap 'rm -rf "${WORK}"' EXIT
mkdir -p "${WORK}/data" "${WORK}/out"
cp "${SAMPLES}"/*.sel "${WORK}/data/"

# scripts list for the config
SCRIPTS_XML=""
for f in "${WORK}"/data/*.sel; do
  SCRIPTS_XML="${SCRIPTS_XML}    <string>$(basename "${f}")</string>"$'\n'
done

CONFIG="${WORK}/gatf-smoke-config.xml"
cat > "${CONFIG}" <<EOF
<gatf-execute-config>
  <testCasesBasePath>${WORK}</testCasesBasePath>
  <testCaseDir>data</testCaseDir>
  <outFilesBasePath>${WORK}</outFilesBasePath>
  <outFilesDir>out</outFilesDir>
  <authEnabled>false</authEnabled>
  <numConcurrentExecutions>1</numConcurrentExecutions>
  <enabled>true</enabled>
  <loadTestingEnabled>false</loadTestingEnabled>
  <debugEnabled>false</debugEnabled>
  <isSeleniumExecutor>true</isSeleniumExecutor>
  <seleniumScripts>
${SCRIPTS_XML}  </seleniumScripts>
  <seleniumDriverConfigs>
    <seleniumDriverConfig>
      <name>chrome</name>
      <arguments>--headless=new --no-sandbox --disable-dev-shm-usage</arguments>
    </seleniumDriverConfig>
  </seleniumDriverConfigs>
  <javaHome>${JAVA_HOME}/</javaHome>
  <gatfJarPath>${GATF_JAR}</gatfJarPath>
  <selDebugger>false</selDebugger>
</gatf-execute-config>
EOF

note "endpoint: ${SELENIUM_REMOTE_URL}"
note "workdir:  ${WORK}"
( cd "${WORK}" && "${JAVA_HOME}/bin/java" -jar "${GATF_JAR}" -selenium "$(basename "${CONFIG}")" )
note "run complete -- reports under ${WORK}/out"
log "done (lint + build + run)"
