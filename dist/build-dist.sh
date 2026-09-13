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
# Build the distributable:  dist/build-dist.sh <gatf-alldep-jar> <version> [outdir]
# Produces in outdir: gatf.zip (holding gatf-<ver>/; the one distribution zip, Δ181: the stable name the online
# installers fetch from /releases/latest/download), gatf.zip.sha256, and install.sh / install.ps1 (uploaded standalone
# for the one-line installers).
set -euo pipefail
jar="$1"; ver="$2"; out="${3:-target-dist}"
root="$(cd "$(dirname "$0")/.." && pwd)"
[ -f "$jar" ] || { echo "no jar: $jar" >&2; exit 1; }
rm -rf "$out"; stage="$out/gatf-$ver"; mkdir -p "$stage/lib" "$stage/bin"
cp "$jar" "$stage/lib/gatf.jar"
cp "$root/dist/bin/gatf" "$root/dist/bin/gatf.cmd" "$stage/bin/"
cp "$root/dist/install.sh" "$root/dist/install.ps1" "$stage/"
chmod +x "$stage/bin/gatf" "$stage/install.sh"
cp "$root/LICENSE" "$stage/"
printf '%s\n' "$ver" > "$stage/VERSION"
(
  cd "$out"
  zip -qrX gatf.zip "gatf-$ver"
  if command -v sha256sum >/dev/null; then sha256sum gatf.zip > gatf.zip.sha256; else shasum -a 256 gatf.zip > gatf.zip.sha256; fi
  cp "$root/dist/install.sh" "$root/dist/install.ps1" .
)
echo "built $out/gatf.zip (gatf-$ver)"
