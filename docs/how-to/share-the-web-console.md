---
title: Share the web console safely
sidebar_position: 28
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

## A front end on another port

For a dev server such as Vite on `localhost:5173`, list its origin:

```bash
GATF_UI_CORS_ORIGINS=http://localhost:5173 gatf ui
```

## If a call gets `403`

The response body says which rule refused it:

- **Host not allowed:** add the name to `GATF_UI_ALLOWED_HOSTS`.
- **Cross-origin request refused:** open the console from its own address, or add the origin to `GATF_UI_CORS_ORIGINS`.
