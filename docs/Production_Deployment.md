# Production Deployment

This document describes a single-host Docker Compose deployment for the
CausalRisk clinical research platform. The Compose file is intentionally a
production-shaped baseline, not a substitute for the hospital's own ingress,
identity, backup and monitoring standards.

## Topology

| Service | Image | Exposure | Purpose |
|---|---|---|---|
| `mysql` | `mysql:8.0` | internal `3306` | Business database, Flyway V1–V51 |
| `python-host` | `ad-causalrisk-python-host:local` | `127.0.0.1:16301` for local debugging | Dynamic research host, loads `Model_Manifest.json` + `final__logistic.joblib` |
| `backend` | `ad-causalrisk-backend:local` | internal `8080` | Spring Boot API; also contains the Python runtime used by the validation-report calculator |
| `frontend` | `ad-causalrisk-frontend:local` | host `${FRONTEND_PORT}` (default `80`) | Vue build served by Nginx; `/api/` is reverse-proxied to `backend:8080` |

Only Nginx should be reachable from users. MySQL, the Java management port,
and the research host must not be published to the Internet.

The backend image includes Python 3.12 and `research_runtime` because
`ValidationReportService` shells out to
`.venv/bin/python -m research_runtime.cohort_validation`. Omitting that runtime
would make report generation fail only in production, which is worse than a
larger image.

## Prerequisites

- Docker Engine 24+ with Compose v2 (`docker compose version`).
- TLS certificate for the public hostname (for example from the hospital PKI
  or Let's Encrypt).
- A controlled model directory containing:
  - `Model_Manifest.json`
  - `final__logistic.joblib`
- At least 4 GB RAM and 2 vCPU; adjust JVM and MySQL limits for real cohorts.

The model directory is mounted read-only. The current manifest declares
multiple model families, but this deployment has only the logistic artifact.
Do not claim a dual-model comparison until a second artifact with the same
cohort predictions is supplied and verified.

## First deployment

1. Copy the environment template and set every `CHANGE_ME` value:

   ```powershell
   Copy-Item .env.example .env
   ```

   Use a password manager or `openssl rand -hex 32` for
   `MYSQL_PASSWORD`, `MYSQL_ROOT_PASSWORD` and `RESEARCH_HOST_TOKEN`.
   Never commit `.env`.

2. Set `MODEL_DIR` to the controlled model directory. An absolute path is
   safest on Windows:

   ```dotenv
   MODEL_DIR=C:/controlled-model
   ```

3. Build and start:

   ```powershell
   docker compose config
   docker compose up -d --build
   docker compose ps
   ```

4. Wait until `mysql`, `python-host` and `backend` are healthy:

   ```powershell
   docker compose ps
   docker compose logs -f backend
   ```

   The first start runs Flyway V1–V51. Do not run the backend against a
   pre-existing schema with an unknown migration history.

5. Open `http://localhost:${FRONTEND_PORT}` and change every seeded demo
   password before exposing the service. The demo accounts are for acceptance
   only and must not be used in a real environment.

6. For a local HTTP trial, keep `COOKIE_SECURE=false`. For TLS, set it to
   `true` before accepting real users (see below).

## TLS / HTTPS reverse proxy

Terminate TLS on the hospital ingress or a host Nginx in front of the Compose
frontend. The outer proxy must send `X-Forwarded-Proto: https`; the bundled
frontend Nginx forwards that value to Java and Java's
`server.forward-headers-strategy=framework` uses it for secure redirects and
cookies.

A minimal host Nginx configuration:

```nginx
server {
    listen 80;
    server_name adcr.example.org;
    return 301 https://$host$request_uri;
}

server {
    listen 443 ssl http2;
    server_name adcr.example.org;

    ssl_certificate     /etc/letsencrypt/live/adcr.example.org/fullchain.pem;
    ssl_certificate_key /etc/letsencrypt/live/adcr.example.org/privkey.pem;
    ssl_protocols TLSv1.2 TLSv1.3;
    ssl_prefer_server_ciphers off;
    add_header Strict-Transport-Security "max-age=31536000; includeSubDomains" always;

    client_max_body_size 32m;

    location / {
        proxy_pass http://127.0.0.1:80;
        proxy_http_version 1.1;
        proxy_set_header Host $host;
        proxy_set_header X-Real-IP $remote_addr;
        proxy_set_header X-Forwarded-For $proxy_add_x_forwarded_for;
        proxy_set_header X-Forwarded-Proto https;
        proxy_read_timeout 650s;
        proxy_send_timeout 650s;
    }
}
```

Then set in `.env`:

```dotenv
COOKIE_SECURE=true
COOKIE_SAME_SITE=lax
```

Do not expose `/actuator` through the public Nginx. Probe it from the Compose
network or a private monitoring network.

## Cookie and session policy

The backend uses a cookie-backed Spring Security session and a
Double-Submit CSRF cookie:

| Cookie | HttpOnly | Secure | SameSite | Notes |
|---|---|---|---|---|
| `JSESSIONID` | yes | yes in production | `Lax` | Session credential; never readable by JavaScript |
| `XSRF-TOKEN` | no (by design) | yes in production | `Lax` | Must be readable by the SPA so it can send `X-CSRF-TOKEN`; not an authentication credential |
| `JSESSIONID` with `SameSite=None` | — | — | — | Only for a genuinely cross-site SPA; this deployment is same-origin and should not need it |

Relevant settings:

```dotenv
COOKIE_SECURE=true
COOKIE_SAME_SITE=lax
```

In Compose these map to `SERVER_SERVLET_SESSION_COOKIE_SECURE`,
`SERVER_SERVLET_SESSION_COOKIE_SAME_SITE` and
`SERVER_SERVLET_SESSION_COOKIE_HTTP_ONLY=true`. The `XSRF-TOKEN` cookie is
deliberately JavaScript-readable; CSRF protection still requires the matching
`X-CSRF-TOKEN` header. Login is exempt from CSRF; every other mutating request
must carry the token. If the UI is served from a different site than the API,
do not simply disable CSRF: configure an explicit trusted origin and a
cross-site cookie policy.

Additional requirements:

- Use HTTPS for every production URL.
- Set a finite session timeout appropriate to the hospital's policy.
- Rotate `RESEARCH_HOST_TOKEN` and database passwords through a secret store,
  not Git.
- Do not expose the backend's `8080` port or the Python host's `16301` port.

## Database backup and recovery

Flyway owns the schema. Back up the database before every upgrade, and keep
the MySQL data volume on durable encrypted storage.

### Logical backup

Run from the host with the Compose project:

```bash
mkdir -p backups
docker compose exec -T mysql sh -c \
  'exec mysqldump --single-transaction --routines --triggers -uroot -p"$MYSQL_ROOT_PASSWORD" ad_causalrisk' \
  > "backups/ad_causalrisk-$(date +%Y%m%d-%H%M%S).sql"
```

PowerShell equivalent:

```powershell
New-Item -ItemType Directory -Force backups | Out-Null
$stamp = Get-Date -Format "yyyyMMdd-HHmmss"
docker compose exec -T mysql sh -c `
  'exec mysqldump --single-transaction --routines --triggers -uroot -p"$MYSQL_ROOT_PASSWORD" ad_causalrisk' |
  Set-Content -Encoding utf8 "backups/ad_causalrisk-$stamp.sql"
```

The password comes from the MySQL container's own environment, so the host
shell does not need to load `.env` first. Encrypt it at rest, restrict access, and apply
the hospital's retention policy. A file merely named `.sql` is not a backup
until a restore has been tested.

### Restore (maintenance window)

1. Stop frontend and backend so no writes land during restore.
2. Take a safety dump of the current database.
3. Recreate the database and load the dump.
4. Start the backend and verify Flyway/Actuator, then the UI.
5. Verify a sample patient, an audit row and a research task.

```bash
docker compose stop frontend backend
docker compose exec -T mysql sh -c \
  'exec mysql -uroot -p"$MYSQL_ROOT_PASSWORD" -e "DROP DATABASE IF EXISTS ad_causalrisk; CREATE DATABASE ad_causalrisk CHARACTER SET utf8mb4 COLLATE utf8mb4_0900_ai_ci;"'
cat backups/ad_causalrisk-YYYYMMDD-HHMMSS.sql |
  docker compose exec -T mysql sh -c \
    'exec mysql -uroot -p"$MYSQL_ROOT_PASSWORD" ad_causalrisk'
docker compose start backend frontend
```

For large databases, use the MySQL data-volume snapshot instead of a logical
dump, but quiesce writes first. Record an RPO/RTO target with the hospital and
test the restore at least quarterly.

## Health checks and monitoring

The backend has Spring Boot Actuator with only `health` exposed:

- `GET /actuator/health` — overall health (includes DB health); details are
  hidden.
- `GET /actuator/health/liveness` — process is alive.
- `GET /actuator/health/readiness` — application is ready.

The Actuator endpoints are `permitAll` only for `GET`, and are not proxied by
the public Nginx. Probe them from the Compose network:

```bash
docker compose exec backend curl -fsS http://127.0.0.1:8080/actuator/health
```

Collect at least:

- Compose health status for `mysql`, `python-host`, `backend`, `frontend`.
- Backend health DOWN for 2 minutes, 5xx rate, p95 latency and DB pool
  exhaustion.
- MySQL disk usage, slow queries, replication/backup success.
- Python host `/models` availability with the bearer token, and recent
  `OUTCOME_UNKNOWN` / lease-recovery counts.
- Research task queue age and stuck `RUNNING` tasks.
- Certificate expiry and host disk > 80%.

Route alerts to the on-call channel. Never place patient identifiers, model
weights or full audit payloads in alert messages.

## Upgrade and rollback

1. Back up the database and model directory.
2. Pull/build the new images; run `docker compose config` first.
3. Run `docker compose up -d`; watch Flyway and health.
4. Smoke-test login, patient summary, research report generation and audit
   read.
5. If a migration fails, stop writes and restore the pre-upgrade dump; do not
   edit Flyway history in place.

Keep the previous image tags and the pre-upgrade dump until the new version is
accepted.

## Verification before go-live

- `.\mvnw.cmd clean verify` (Windows) / `./mvnw clean verify` (Linux) passes.
- `npm run build` in `frontend/` passes.
- `docker compose config` accepts the environment.
- Health endpoint is reachable only from the private network.
- TLS redirect, HSTS, cookie flags and CSRF rejection are checked in a browser
  with developer tools.
- A backup has been restored into a disposable database.
- The model directory is read-only and its SHA-256 values match `.env`.
- The dual-model comparison is disabled in the UI/roadmap until a second
  verified artifact and matching cohort predictions exist. This is a known
  research boundary, not a deployment checkbox.

## Roadmap / known production gaps

These items are deliberately outside the current single-model deployment and
must not be presented as completed during a go-live review:

1. **Docker runtime acceptance.** The Compose file, Dockerfiles, Nginx config,
   health checks and environment template are in the repository, but Docker is
   not installed in the development environment used for this review. Build,
   `docker compose config`, startup, TLS and cookie behavior must still be
   verified on a Docker-capable host.
2. **Second model artifact and paired predictions.** The controlled model
   directory currently contains only `final__logistic.joblib`. A truthful
   dual-model comparison requires a second verified artifact plus predictions
   for the same frozen enrollment set. Do not synthesize the second artifact or
   relax the same-cohort check to make the comparison screen pass.
3. **Hospital-managed ingress, identity and monitoring.** TLS termination,
   certificate renewal, SMTP/notification delivery, centralized logs, alert
   routing and backup scheduling must be wired to the hospital's production
   systems. The local Compose health checks are a baseline, not a monitoring
   product.
4. **Restore and interruption drills on the target platform.** The Java task
   recovery drill (`scripts/research-task-recovery-drill.ps1`) verifies
   `RUNNING` → `OUTCOME_UNKNOWN` with
   `RESEARCH_EXECUTION_INTERRUPTED` on a persistent H2 test database. Repeat the
   equivalent kill/restart drill against the deployed MySQL + container
   topology, including orphaned research-host calls and audit counts.
5. **Production-scale research cohorts.** The real-host acceptance used a
   small synthetic cohort to exercise calibration, DCA and bootstrap plumbing.
   Those results are software evidence only; they are not external validation,
   clinical evidence or a model-performance claim.
