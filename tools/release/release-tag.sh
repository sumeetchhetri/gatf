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
# Δ181: resolves the release tag for .github/workflows/ci-release.yml.
#   tools/release/release-tag.sh <workflow_dispatch input> <GITHUB_REF>
# The input wins when it is not empty; a refs/tags/ prefix is stripped. Accepts X.Y.Z and vX.Y.Z (the "v" form is an
# alias: the release, its asset names and the canonical git tag are always the bare X.Y.Z, which is what the installers'
# --version, the website's Downloads links and the docs version snapshots expect).
# Prints GITHUB_OUTPUT lines: tag=<X.Y.Z> (canonical) and pushed=<the tag as given>. Exits 1 on anything else.
set -euo pipefail
raw="${1:-}"
[ -n "$raw" ] || raw="${2:-}"
raw="${raw#refs/tags/}"
re='^v?[0-9]+\.[0-9]+\.[0-9]+$'
if ! [[ "$raw" =~ $re ]]; then   # whole-string match (grep would accept "5.0.0<newline>anything")
  echo "not a version tag: '$raw' (expected X.Y.Z or vX.Y.Z)" >&2
  exit 1
fi
echo "tag=${raw#v}"
echo "pushed=$raw"
