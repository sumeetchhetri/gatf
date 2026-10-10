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
# test-bidi-probe.sh -- Δ208: offline selftest of tools/bidi-probe (no browser), then, when
# BIDI_PROBE_BROWSER is set (chrome|edge|firefox|safari), one live probe of that browser.
# Extra probe options go in BIDI_PROBE_ARGS (e.g. "--headless --driver-arg --disable-build-check").
set -euo pipefail
ROOT="$(cd "$(dirname "$0")/../.." && pwd)"
java "$ROOT/tools/bidi-probe/BidiProbe.java" selftest --repo "$ROOT"
if [ -n "${BIDI_PROBE_BROWSER:-}" ]; then
  OUT="$(mktemp -d)"
  # shellcheck disable=SC2086
  java "$ROOT/tools/bidi-probe/BidiProbe.java" probe --browser "$BIDI_PROBE_BROWSER" --out "$OUT" ${BIDI_PROBE_ARGS:-}
  ls "$OUT"/*.json >/dev/null
fi
echo "bidi-probe ok"
