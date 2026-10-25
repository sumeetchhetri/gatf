---
title: Share the web console safely
sidebar_position: 42
---

# Share the web console safely

`gatf ui` listens on `127.0.0.1:9080` and needs no login there. To open it from another machine, a container or a reverse proxy, pick one of these. Every option keeps the console closed to other websites in the same browser. The [security page](../security.md) explains the rules.

## From another machine: access token

```bash
GATF_UI_HOST=0.0.0.0 gatf ui
cat ~/.gatf/ui-token
```

Then open `http://<server>:9080/app/?token=<token>`. The token is new at every start. For a stable one, set it yourself:

```bash
export GATF_UI_TOKEN="$(openssl rand -hex 32)"
GATF_UI_HOST=0.0.0.0 gatf ui
```

## Several people: users in `auth.props`

Create `auth.props` in the folder you start `gatf ui` from. Each user gets a line `name=password`, plus an optional `session.timeout` in milliseconds:

```properties
alice=change-me
bob=change-me-too
session.timeout=3600000
```

The console then shows a login page. Scripts get a token from `POST /login` and send it as `X-Gatf-Token`.

## Behind a reverse proxy

Keep the bind on `127.0.0.1` and allow the proxy's host name:

```bash
GATF_UI_ALLOWED_HOSTS=gatf.example.internal gatf ui
```

The proxy must pass the browser's `Host` header through. In nginx:

```nginx
location / {
    proxy_pass http://127.0.0.1:9080;
    proxy_set_header Host $host;
}
```

## HTTPS and HTTP/2 without a proxy

The console server speaks HTTP/1.1 and cleartext HTTP/2 (h2c) on the same port. Give it a keystore and it serves HTTPS instead, with HTTP/2 negotiated by ALPN:

```bash
keytool -genkeypair -alias gatf -keyalg EC -groupname secp256r1 -validity 365 \
  -dname CN=gatf.example.internal -ext san=dns:gatf.example.internal \
  -storetype PKCS12 -keystore gatf-ui.p12 -storepass "$GATF_UI_TLS_KEYSTORE_PASSWORD"
GATF_UI_TLS_KEYSTORE=gatf-ui.p12 GATF_UI_HOST=0.0.0.0 \
  GATF_UI_ALLOWED_HOSTS=gatf.example.internal gatf ui
curl --http2 -k -s -o /dev/null -w '%{http_version}\n' https://gatf.example.internal:9080/api/health   # prints 2
```

- `GATF_UI_TLS_KEYSTORE` (or `-Dgatf.ui.tls.keystore`) is the keystore path. A missing file stops the start with an error.
- `GATF_UI_TLS_KEYSTORE_PASSWORD` is read from the environment only, and is never printed or logged.
- `GATF_UI_TLS_KEYSTORE_TYPE` (or `-Dgatf.ui.tls.keystoreType`) defaults to `PKCS12`.

Without a keystore nothing changes: the server stays on plain `http`. The thread pool and timeouts are tuned with the `gatf.ui.*` properties in [Benchmark and tune](benchmark-and-tune.md).

## A front end on another port

For a dev server such as Vite on `localhost:5173`, list its origin:

```bash
GATF_UI_CORS_ORIGINS=http://localhost:5173 gatf ui
```

## If a call gets `403`

The response body says which rule refused it:

- **Host not allowed:** add the name to `GATF_UI_ALLOWED_HOSTS`.
- **Cross-origin request refused:** open the console from its own address, or add the origin to `GATF_UI_CORS_ORIGINS`.
