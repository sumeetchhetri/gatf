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
// fixture.mjs -- Δ239: the one app every tool in the comparison bench talks to. Node's own http module, no
// dependencies, so it favours neither the JVM nor Node-based tools more than the other.
//
//   GET  /app            a sign-in form; after "Sign in" a to-do list with an input, an "Add" button and a counter
//   GET  /api/health     {"ok":true}                       (the load target)
//   GET  /api/items/:id  {"id":":id","ok":true,"items":[1,2,3]}
//   POST /api/items      echoes the JSON body with "created":true, status 201
//
// Standalone: node tools/bench/compare/fixture.mjs [port]   (prints "listening <port>")
import http from 'node:http';
import { fileURLToPath } from 'node:url';

export const APP_HTML = `<!doctype html>
<html lang="en"><head><meta charset="utf-8"><title>Bench app</title></head>
<body>
<main>
  <form id="login">
    <label for="user">User</label> <input id="user" name="user">
    <label for="pass">Password</label> <input id="pass" name="pass" type="password">
    <button id="signin" type="submit">Sign in</button>
  </form>
  <section id="todos" hidden>
    <h1 id="welcome"></h1>
    <label for="item">New item</label> <input id="item" name="item">
    <button id="add" type="button">Add</button>
    <ul id="list"></ul>
    <p>Items: <span id="count">0</span></p>
  </section>
</main>
<script>
  const $ = (id) => document.getElementById(id);
  $('login').addEventListener('submit', (e) => {
    e.preventDefault();
    if (!$('user').value || !$('pass').value) return;
    setTimeout(() => {           // a small async hop, like a real sign-in round trip
      $('login').hidden = true;
      $('todos').hidden = false;
      $('welcome').textContent = 'Welcome ' + $('user').value;
    }, 50);
  });
  $('add').addEventListener('click', () => {
    const v = $('item').value.trim();
    if (!v) return;
    const li = document.createElement('li');
    li.textContent = v;
    $('list').appendChild(li);
    $('item').value = '';
    $('count').textContent = String($('list').children.length);
  });
</script>
</body></html>
`;

function send(res, status, type, body) {
  res.writeHead(status, { 'Content-Type': type, 'Content-Length': Buffer.byteLength(body) });
  res.end(body);
}

export function handler(req, res) {
  const url = new URL(req.url, 'http://x');
  const p = url.pathname;
  const chunks = [];
  req.on('data', (c) => chunks.push(c));
  req.on('end', () => {
    if (req.method === 'GET' && (p === '/app' || p === '/app/')) return send(res, 200, 'text/html; charset=utf-8', APP_HTML);
    if (req.method === 'GET' && p === '/api/health') return send(res, 200, 'application/json', '{"ok":true}');
    let m;
    if (req.method === 'GET' && (m = /^\/api\/items\/([\w-]+)$/.exec(p))) {
      return send(res, 200, 'application/json', JSON.stringify({ id: m[1], ok: true, items: [1, 2, 3] }));
    }
    if (req.method === 'POST' && p === '/api/items') {
      let body;
      try { body = JSON.parse(Buffer.concat(chunks).toString('utf8') || '{}'); } catch { return send(res, 400, 'application/json', '{"error":"bad json"}'); }
      return send(res, 201, 'application/json', JSON.stringify({ ...body, created: true }));
    }
    send(res, 404, 'application/json', '{"error":"not found"}');
  });
}

/** Starts the fixture on 127.0.0.1 (port 0 = any free port); resolves to { server, port }. */
export function start(port = 0) {
  return new Promise((resolve, reject) => {
    const server = http.createServer(handler);
    server.keepAliveTimeout = 60_000;
    server.on('error', reject);
    server.listen(port, '127.0.0.1', () => resolve({ server, port: server.address().port }));
  });
}

if (process.argv[1] === fileURLToPath(import.meta.url)) {
  const { port } = await start(Number(process.argv[2] || 0));
  console.log(`listening ${port}`);
}
