/*
    Copyright 2013-2026, Sumeet Chhetri

    Licensed under the Apache License, Version 2.0 (the "License");
    you may not use this file except in compliance with the License.
    You may obtain a copy of the License at

    http://www.apache.org/licenses/LICENSE-2.0

    Unless required by applicable law or agreed to in writing, software
    distributed under the License is distributed on an "AS IS" BASIS,
    WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
    See the License for the specific language governing permissions and
    limitations under the License.
*/
// load.k6.js -- Δ239: the k6 twin of lib.mjs gatfLoadCase(): BENCH_VUS closed-loop users on GET /api/health for
// BENCH_SECONDS, as fast as the server answers (wperfk: BENCH_VUS connections, no rate).
import http from 'k6/http';
import { check } from 'k6';

export const options = {
  vus: Number(__ENV.BENCH_VUS || 10),
  duration: `${__ENV.BENCH_SECONDS || 15}s`,
  summaryTrendStats: ['avg', 'med', 'p(90)', 'p(99)', 'max'],
};

export default function () {
  const r = http.get(`${__ENV.BENCH_BASE}/api/health`);
  check(r, { 'status 200': (x) => x.status === 200 });
}
