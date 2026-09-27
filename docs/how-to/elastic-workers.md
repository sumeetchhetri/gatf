---
title: Elastic load workers (Docker / Kubernetes)
sidebar_position: 35
---

# Elastic load workers (Docker / Kubernetes)

A distributed load run can start its own workers. Add a `workers` block and GATF does the following:

1. Starts `count` GATF listeners as Docker containers or as one Kubernetes Job.
2. Waits until every worker is ready.
3. Splits the simulated users across the workers and the coordinator, as it does for [`distributedNodes`](load-testing.md#distributed-load).
4. Merges the results.
5. Removes the workers when the run ends, including when the run fails.

## Docker

```json
{
  "testCasesBasePath": ".",
  "testCaseDir": "tests/load",
  "baseUrl": "http://host.docker.internal:8080",
  "loadTestingEnabled": true,
  "loadTestingTime": 60000,
  "concurrentUserSimulationNum": 40,
  "workers": { "mode": "docker", "count": 3 }
}
```

```bash
gatf -executor gatf-config.json
```

- Each worker runs on the official `eclipse-temurin:21-jre` image, with the coordinator's own GATF jar mounted read-only.
- Each worker's listener port is published on `127.0.0.1`, so the coordinator needs a local Docker daemon.
- The coordinator also runs users, so 40 users across 3 workers means 10 on each worker and 10 on the coordinator.
- The block applies only to runs that distribute:
  - `loadTestingEnabled` is set;
  - `loadTestingTime` is above `10000`;
  - for API suites, `concurrentUserSimulationNum` is above 1.
- If the coordinator itself runs in a container, put it and the workers on one network with `"network": "gatf-net"`. The coordinator then reaches each worker by container name.
- `baseUrl` must be reachable from inside the workers. On a Linux host, `host.docker.internal` needs `--add-host` or a real address.

## Kubernetes

Kubernetes cannot mount a local jar, so build a worker image once. [`docker/Dockerfile.worker`](https://github.com/sumeetchhetri/gatf/blob/master/docker/Dockerfile.worker) is the jar on the official JRE image:

```bash
docker build -f docker/Dockerfile.worker --build-arg JAR=alldep-jar/target/gatf-alldep-jar-5.0.1.jar -t registry.example.com/gatf-worker:5.0.1 .
docker push registry.example.com/gatf-worker:5.0.1
```

```json
"workers": {
  "mode": "kubernetes",
  "count": 5,
  "image": "registry.example.com/gatf-worker:5.0.1",
  "namespace": "load",
  "cpu": "1",
  "memory": "1Gi"
}
```

- GATF creates a Secret and a Job named `gatf-workers-<run>`, waits for the pods' readiness, then connects to them by pod IP.
- Run the coordinator in the cluster, for example as a pod or a CI runner, or on a network that routes pod IPs.
- The coordinator needs `kubectl` (or `oc`) and RBAC to create and delete Jobs and Secrets and to list pods and read pod logs in the namespace.
- `maxLifetimeSeconds` (default 6 h) is the Job's deadline: a backstop if the coordinator dies before it can clean up.

## Secrets and TLS

- The workers require the shared-secret handshake.
  - If the coordinator runs with `-Dgatf.dist.secret=…` or `-Dgatf.dist.secretFile=<file>`, that secret is used. It must be one of these when you also list `distributedNodes`.
  - Otherwise each run gets a fresh random secret.
- The secret reaches the workers only as a read-only file at `/run/secrets/gatf/secret`: a Docker bind mount, or a Kubernetes Secret volume created with `--from-file`. It is never an argument, an environment variable or part of the Job manifest, and it is masked in GATF's log lines.
- With `-Dgatf.dist.tls=true` on the coordinator, the workers serve TLS:
  - set `tlsKeyStore` to the keystore file;
  - set `tlsKeyStorePasswordEnv` to the name of the environment variable that holds its password;
  - point the coordinator's `-Djavax.net.ssl.trustStore` at a truststore that trusts the workers' certificate.
- Without TLS, the secret and the test traffic cross the worker network in the clear. GATF logs a warning when this happens.
- If the worker's secret file is missing or empty, the worker refuses to start. It never listens without the secret.
- A fresh per-run secret applies to the whole coordinator JVM while the run lasts. Configure `gatf.dist.secret` if the same JVM, such as the web console, runs other distributed runs against static nodes at the same time.

## Cleanup

Every container, Job, pod and Secret carries the labels `gatf.io/elastic=true` and `gatf.io/run=<run id>`. At the end of a run, GATF:

1. removes the workers by name;
2. sweeps by the run label;
3. deletes the local secret files.

A shutdown hook does the same if the coordinator is stopped, and the UI's stop button tears down the same way. Docker workers have no lifetime limit of their own. If cleanup could not run (for example after `kill -9`, or when the coordinator stopped during an image pull), remove what is left:

```bash
docker rm -f $(docker ps -aq --filter label=gatf.io/elastic=true)
kubectl -n load delete job,pod,secret -l gatf.io/elastic=true
```

All fields are in the [configuration reference](../reference/configuration.md#elasticworkersconfig).
