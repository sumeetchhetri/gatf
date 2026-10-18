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
# trace-e2e.sh -- end-to-end trace validation.
#
# Runs GATF with the FULL recorder suite enabled (network, console, snapshots,
# metrics, web-vitals, cpu, coverage, video) against a real Selenium Grid over a
# tiny UI scenario that fires a real click, then validates the produced
# trace.zip with tools/smoke/validate-trace.mjs (node).
#
# This is the run that de-risks all the CDP-facing recorder code at once -- the
# screencast ack loop, the Profiler/Performance command shapes, the per-action
# hook -- none of which can be exercised without a live browser. The dev
# container has no browser, so run this on a workstation / CI that has a Grid.
# It also validates the se:cdp acquisition path, which is the prerequisite for
# retiring the Docker override classes (finishing D-1).
#
# Usage:
#   SELENIUM_REMOTE_URL=http://localhost:4444 JAVA_HOME=/path/to/jdk \
#     tools/smoke/trace-e2e.sh --build
#
# To exercise the BiDi transport instead of CDP, add TRACE_PROTOCOL=bidi.
#
# Δ212: --protocol cdp|hybrid|auto|bidi|noop-cdp sets browserProtocol (noop-cdp = auto with
# -Dgatf.cdp.disable=true, i.e. a session with no usable CDP). cdp, hybrid and auto must pass 15/15;
# under bidi and noop-cdp the CDP-only checks (cpu, coverage, video) are reported as skipped.
#   SELENIUM_REMOTE_URL=http://localhost:4444 JAVA_HOME=... tools/smoke/trace-e2e.sh --protocol hybrid
#
# Env:
#   SELENIUM_REMOTE_URL   required, e.g. http://localhost:4444 (official image / Grid)
#   JAVA_HOME             required, a full JDK (the generated-test javac)
#   GATF_JAR              explicit shaded jar (else auto-resolved / built)
#   BUILD=1 | --build     force the Maven build
#   TRACE_PROTOCOL        traceProtocol override: bidi | hybrid (unset: follows --protocol)
#   --protocol P          browserProtocol: cdp | hybrid | auto | bidi | noop-cdp (unset: the config default, auto)
#   --browser B           chrome (default) | edge | firefox: the script's `open chrome` opens B instead. Firefox has
#                         no CDP, so its CDP-only checks are reported as skipped
#   TRACE_SEL             the script to run (default sample-project/tests/trace-smoke.sel, which opens
#                         https://example.com); point it at a local page where the Grid has no internet
#
set -euo pipefail
SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
REPO_ROOT="$(cd "${SCRIPT_DIR}/../.." && pwd)"
cd "${REPO_ROOT}"

BUILD="${BUILD:-0}"
PROTOCOL=""
BROWSER="chrome"
while [ $# -gt 0 ]; do
  case "$1" in
    --build) BUILD=1 ;;
    --protocol) PROTOCOL="${2:-}"; shift ;;
    --protocol=*) PROTOCOL="${1#--protocol=}" ;;
    --browser) BROWSER="${2:-}"; shift ;;
    --browser=*) BROWSER="${1#--browser=}" ;;
    -h|--help) sed -n '2,45p' "$0"; exit 0 ;;
  esac
  shift
done
JAVA_PROPS=()
CDP_FEATURES=""
case "${PROTOCOL}" in
  "") ;;
  cdp|hybrid|auto) CDP_FEATURES="required" ;;
  bidi) CDP_FEATURES="skip" ;;
  noop-cdp) CDP_FEATURES="skip"; JAVA_PROPS+=("-Dgatf.cdp.disable=true") ;;
  *) echo "--protocol must be cdp, hybrid, auto, bidi or noop-cdp (got '${PROTOCOL}')"; exit 2 ;;
esac
case "${BROWSER}" in
  chrome|edge) BROWSER_ARGS="--headless=new --no-sandbox --disable-dev-shm-usage" ;;
  firefox) BROWSER_ARGS="-headless"; CDP_FEATURES="skip" ;;
  *) echo "--browser must be chrome, edge or firefox (got '${BROWSER}')"; exit 2 ;;
esac
BROWSER_PROTOCOL="${PROTOCOL}"
# without --protocol, trace over CDP as before; with it, an unset TRACE_PROTOCOL follows the session's protocol
TRACE_PROTOCOL_XML="${TRACE_PROTOCOL:-}"
[ -z "${PROTOCOL}" ] && [ -z "${TRACE_PROTOCOL_XML}" ] && TRACE_PROTOCOL_XML="cdp"
[ "${PROTOCOL}" = "noop-cdp" ] && BROWSER_PROTOCOL="auto"

log()  { printf '\n\033[1m== %s ==\033[0m\n' "$*"; }
note() { printf '   %s\n' "$*"; }

if [ -z "${SELENIUM_REMOTE_URL:-}" ]; then
  note "SELENIUM_REMOTE_URL is required (e.g. http://localhost:4444)."
  note "  docker run -d -p 4444:4444 --shm-size=2g selenium/standalone-chrome:latest"
  exit 2
fi
: "${JAVA_HOME:?trace-e2e needs a full JDK in JAVA_HOME (for the generated-test javac)}"

log "resolve / build the shaded fat jar"
resolve_jar() {
  if [ -n "${GATF_JAR:-}" ] && [ -f "${GATF_JAR}" ]; then echo "${GATF_JAR}"; return; fi
  # the shaded (runnable) main artifact -- NOT original-*.jar (pre-shade, no Main-Class)
  ls -t alldep-jar/target/gatf-alldep-jar-*.jar 2>/dev/null | grep -Ev '\-(sources|javadoc)\.jar$' | head -1 || true
}
GATF_JAR="$(resolve_jar || true)"
if [ -z "${GATF_JAR:-}" ] || [ "${BUILD}" = "1" ]; then
  command -v mvn >/dev/null 2>&1 || { note "mvn not found and no prebuilt jar -- install Maven or set GATF_JAR."; exit 1; }
  note "mvn -q -pl alldep-jar -am package -DskipTests"
  mvn -q -pl alldep-jar -am package -DskipTests
  GATF_JAR="$(resolve_jar || true)"
fi
[ -n "${GATF_JAR:-}" ] || { note "no shaded jar produced"; exit 1; }
GATF_JAR="$(cd "$(dirname "${GATF_JAR}")" && pwd)/$(basename "${GATF_JAR}")"   # absolute: we cd into WORK to run
note "jar: ${GATF_JAR}"

WORK="$(mktemp -d)"
trap 'rm -rf "${WORK}"' EXIT
mkdir -p "${WORK}/data" "${WORK}/out"
sed "s/^open chrome\b/open ${BROWSER}/" "${TRACE_SEL:-sample-project/tests/trace-smoke.sel}" > "${WORK}/data/trace-smoke.sel"

CONFIG="${WORK}/gatf-trace-config.xml"
cat > "${CONFIG}" <<EOF
<gatf-execute-config>
  <testCasesBasePath>${WORK}</testCasesBasePath>
  <testCaseDir>data</testCaseDir>
  <outFilesBasePath>${WORK}</outFilesBasePath>
  <outFilesDir>out</outFilesDir>
  <authEnabled>false</authEnabled>
  <numConcurrentExecutions>1</numConcurrentExecutions>
  <concurrentUserSimulationNum>0</concurrentUserSimulationNum>
  <enabled>true</enabled>
  <loadTestingEnabled>false</loadTestingEnabled>
  <isSeleniumExecutor>true</isSeleniumExecutor>
  <enableTrace>true</enableTrace>
${TRACE_PROTOCOL_XML:+  <traceProtocol>${TRACE_PROTOCOL_XML}</traceProtocol>}
${BROWSER_PROTOCOL:+  <browserProtocol>${BROWSER_PROTOCOL}</browserProtocol>}
  <traceNetwork>true</traceNetwork>
  <traceConsole>true</traceConsole>
  <traceSnapshots>true</traceSnapshots>
  <autoWait>true</autoWait>
  <webFirstAssertions>true</webFirstAssertions>
  <traceMetrics>true</traceMetrics>
  <traceWebVitals>true</traceWebVitals>
  <traceCpu>true</traceCpu>
  <traceCoverage>true</traceCoverage>
  <traceVideo>true</traceVideo>
  <seleniumScripts>
    <string>trace-smoke.sel</string>
  </seleniumScripts>
  <seleniumDriverConfigs>
    <seleniumDriverConfig>
      <name>${BROWSER}</name>
      <arguments>${BROWSER_ARGS}</arguments>
    </seleniumDriverConfig>
  </seleniumDriverConfigs>
  <javaHome>${JAVA_HOME}/</javaHome>
  <gatfJarPath>${GATF_JAR}</gatfJarPath>
  <selDebugger>false</selDebugger>
</gatf-execute-config>
EOF

log "run (all recorders enabled, browser=${BROWSER}, browserProtocol=${PROTOCOL:-default}, traceProtocol=${TRACE_PROTOCOL_XML:-session}) against ${SELENIUM_REMOTE_URL}"
note "workdir: ${WORK}"
# The -selenium executor resolves testCases/out AND the config file relative to the current
# dir (new File(testCasesBasePath, configFile)), so run from WORK and pass the config by name.
# SELENIUM_REMOTE_URL is already exported, so addWdm drives the official Grid via se:cdp.
if ! ( cd "${WORK}" && "${JAVA_HOME}/bin/java" ${JAVA_PROPS[@]+"${JAVA_PROPS[@]}"} -jar "${GATF_JAR}" -selenium "$(basename "${CONFIG}")" ); then
  note "GATF exited non-zero -- validating any trace.zip that was still produced."
fi

log "validate the produced trace.zip"
node "${REPO_ROOT}/tools/smoke/validate-trace.mjs" "${WORK}/out" ${CDP_FEATURES:+--cdp-features "${CDP_FEATURES}"}
