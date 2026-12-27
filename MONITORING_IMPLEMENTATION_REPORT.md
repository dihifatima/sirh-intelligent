# Monitoring Implementation Report — SIRH Intelligent

**Author:** zaidan abdelhalim  
**Date:** 2026-12-27  
**Repository:** `https://github.com/dihifatima/sirh-intelligent`  
**Git Branch:** `Features/monitoring-prometheus-grafana`  
**Base Branch:** `origin/feature/v2-enhanced-yg` (commit `a317d99`) — *note: no branch named `Features/v2-enhanc` existed on the remote; `origin/feature/v2-enhanced-yg` was the matching V2 enhancement branch and was left unmodified.*  
**Reference Implementation:** `https://github.com/dihifatima/IndustryGuard-Smart/tree/main/docker`

---

## 1. Implementation Overview

This implementation integrates a complete **Prometheus + Grafana** observability stack into **SIRH Intelligent**, strictly limited to DevOps, containerization, and monitoring. No business logic, database schema, or frontend UI code was modified.

### Monitoring Components Added

1. **Spring Boot Backend Instrumentation** (`backend`):
   - Added `spring-boot-starter-actuator` and `io.micrometer:micrometer-registry-prometheus` to `backend/pom.xml`.
   - Enabled exposure of `health`, `info`, and `prometheus` endpoints with `application="sirh-backend"` tagging, Kubernetes-style health probes, `when_authorized` health detail hiding, and HTTP server request latency histograms.
   - Permitted `/actuator/health`, `/actuator/health/**`, `/actuator/info`, and `/actuator/prometheus` in `SecurityConfig.java` while keeping all protected `/api/**` endpoints secured behind JWT (`SCOPE_conseiller`).
   - Added `curl` installation in `backend/Dockerfile` to support the Docker Compose healthcheck on `eclipse-temurin:21-jre`.
2. **FastAPI AI Service Instrumentation** (`ai-service`):
   - Added `prometheus-fastapi-instrumentator>=7.0,<8` to `ai-service/requirements.txt`.
   - Instrumented the FastAPI application in `ai-service/app/api/__init__.py` to expose `/metrics` (un-grouped HTTP status codes, in-progress requests gauge, `/metrics` excluded from request histograms).
3. **Prometheus (`prom/prometheus:v2.55.1`)**:
   - Scrapes `prometheus`, `sirh-backend`, `sirh-ai-service`, `sirh-postgres`, and Blackbox HTTP probes every `15s`.
   - Loads alerting rules from `docker/prometheus/rules/sirh-alerts.yml`.
   - Stores TSDB data in persistent volume `prometheus_data` with configurable retention (`PROMETHEUS_RETENTION_TIME`, default `15d`) and hot-reload enabled (`--web.enable-lifecycle`).
4. **PostgreSQL Exporter (`prometheuscommunity/postgres-exporter:v0.16.0`)**:
   - Collects PostgreSQL + `pgvector` metrics (availability, connections, TPS, cache hit ratio, locks, deadlocks, tuple operations, database size) using environment variables (no hardcoded credentials).
5. **Blackbox Exporter (`prom/blackbox-exporter:v0.25.0`)**:
   - Probes HTTP availability and response time for `backend` (`/api/health`, `/actuator/health`), `ai-service` (`/health`), and `frontend` (`/`).
   - Uses a dedicated `http_2xx_or_redirect` module for Next.js so redirects (e.g., `307` to login) count as healthy.
6. **Grafana (`grafana/grafana:11.3.1`)**:
   - Exposed on host port `3001` (`GRAFANA_PORT`) to avoid conflicting with the Next.js frontend on port `3000`.
   - Configured with declarative datasource and dashboard provisioning and persistent volume `grafana_data`.
   - Credentials are injected via `GRAFANA_ADMIN_USER` and mandatory `GRAFANA_ADMIN_PASSWORD` (no hardcoded secrets).

### Overall Architecture

```mermaid
flowchart LR
    subgraph App["Application Services (sirh-network)"]
        FE["frontend (Next.js :3000)"]
        BE["backend (Spring Boot :18080)<br/>/actuator/prometheus"]
        AI["ai-service (FastAPI :8000)<br/>/metrics"]
        DB["postgres (pgvector :5432)"]
    end

    subgraph Obs["Monitoring Services (sirh-network)"]
        PEX["postgres-exporter (:9187)"]
        BBX["blackbox-exporter (:9115)"]
        PROM["prometheus (:9090)"]
        GRAF["grafana (:3001 -> :3000)"]
    end

    PEX --> DB
    BBX --> FE
    BBX --> BE
    BBX --> AI
    PROM --> BE
    PROM --> AI
    PROM --> PEX
    PROM --> BBX
    GRAF --> PROM
```

### Alignment with `IndustryGuard-Smart/docker`

| Convention | Reference (`IndustryGuard-Smart`) | Adapted for `SIRH Intelligent` |
|---|---|---|
| Compose split | `docker-compose-infra.yml`, `docker-compose-base.yml`, `docker-compose-observability.yml` | Same 3 modular files under `docker/`, plus root `docker-compose.yml` using `include:` |
| Shared network | `shared-network` (`bridge`) | `shared-network` with explicit name `sirh-network` (`bridge`) |
| Prometheus config | `docker/prometheus/prometheus.yml` (`15s` interval) | `docker/prometheus/prometheus.yml` + `rules/sirh-alerts.yml` |
| Grafana provisioning | `docker/grafana/provisioning/{datasources,dashboards}/` | Same structure, folder `SIRH Intelligent`, UID `sirh-prometheus` |
| Dashboards | `http-observability.json`, `spring-boot-statistics.json` | Adapted for Spring Boot 3.5 / SIRH + added Overview, AI Service, and PostgreSQL dashboards |
| Secrets handling | Committed `docker/.env` and hardcoded `admin`/`admin` in Grafana | **Improved:** No committed `.env`; mandatory `${VAR:?...}` env vars; `.env.example` documented |
| Backend Dockerfile | Installs `curl` for Docker healthcheck | Same `curl` installation added to `backend/Dockerfile` |

---

## 2. Prometheus Configuration

### Global & Scrape Settings (`docker/prometheus/prometheus.yml`)

- `scrape_interval`: `15s`
- `evaluation_interval`: `15s`
- `external_labels`: `environment: docker`, `project: sirh-intelligent`
- `rule_files`: `/etc/prometheus/rules/*.yml`

| Job Name | Target(s) | Metrics Path | Interval | Key Metrics Collected |
|---|---|---|---|---|
| `prometheus` | `127.0.0.1:9090` | `/metrics` | `15s` | Prometheus self-health (`up`, TSDB/scrape metrics) |
| `sirh-backend` | `backend:18080` | `/actuator/prometheus` | `15s` | `jvm_*`, `process_*`, `system_*`, `http_server_requests_seconds_*`, `hikaricp_*`, `logback_events_total` |
| `sirh-ai-service` | `ai-service:8000` | `/metrics` | `15s` | `http_requests_total`, `http_request_duration_seconds_*`, `http_requests_inprogress`, `process_*`, `python_gc_*` |
| `sirh-postgres` | `postgres-exporter:9187` | `/metrics` | `15s` | `pg_up`, `pg_stat_database_*`, `pg_stat_activity_count`, `pg_settings_max_connections`, `pg_database_size_bytes`, `pg_locks_count` |
| `sirh-blackbox-http` | `http://backend:18080/api/health`, `/actuator/health`, `http://ai-service:8000/health` | `/probe?module=http_2xx` | `15s` | `probe_success`, `probe_duration_seconds`, `probe_http_status_code` |
| `sirh-blackbox-frontend` | `http://frontend:3000/` | `/probe?module=http_2xx_or_redirect` | `15s` | `probe_success`, `probe_duration_seconds`, `probe_http_status_code` |

### Application Instrumentation Details

- **`backend/src/main/resources/application.properties`:**
  ```properties
  management.endpoints.web.exposure.include=health,info,prometheus
  management.endpoint.health.show-details=when_authorized
  management.endpoint.health.probes.enabled=true
  management.metrics.tags.application=${MANAGEMENT_APPLICATION_NAME:sirh-backend}
  management.metrics.distribution.percentiles-histogram.http.server.requests=true
  ```
- **`ai-service/app/api/__init__.py`:**
  ```python
  Instrumentator(
      should_group_status_codes=False,
      should_instrument_requests_inprogress=True,
      excluded_handlers=["/metrics"],
  ).instrument(application).expose(application, endpoint="/metrics", include_in_schema=False)
  ```
- **Intentional omission:** `backend/src/main/java/ma/sirh/backend/config/AiServiceConfig.java` constructs `RestClient.builder()` statically rather than injecting Spring's auto-configured `RestClient.Builder`, so `http_client_requests_seconds_*` is not emitted by default. No dashboards reference non-existent `http_client_requests_*` metrics, and `AiServiceConfig.java` was left untouched to avoid unnecessary application code changes.

### Alerting Rules (`docker/prometheus/rules/sirh-alerts.yml`)

| Group | Alert | Condition | For | Severity |
|---|---|---|---|---|
| `sirh_availability` | `SirhServiceDown` | `up{job=~"sirh-backend\|sirh-ai-service\|sirh-postgres"} == 0` | `1m` | critical |
| `sirh_availability` | `SirhEndpointProbeFailed` | `probe_success{job=~"sirh-blackbox-.*"} == 0` | `1m` | critical |
| `sirh_availability` | `SirhPostgresDown` | `pg_up{job="sirh-postgres"} == 0` | `1m` | critical |
| `sirh_backend_performance` | `SirhBackendHigh5xxRate` | Backend 5xx ratio > 5% (with > 0.1 req/s) | `2m` | warning |
| `sirh_backend_performance` | `SirhBackendHighLatencyP95` | Backend p95 latency > 2s | `5m` | warning |
| `sirh_backend_performance` | `SirhBackendHighJvmHeapUsage` | JVM heap used / max > 85% | `5m` | warning |
| `sirh_backend_performance` | `SirhBackendHikariPoolPending` | `hikaricp_connections_pending > 0` | `2m` | warning |
| `sirh_backend_performance` | `SirhBackendHighCpuUsage` | `process_cpu_usage > 0.85` | `5m` | warning |
| `sirh_ai_service_performance` | `SirhAiServiceHigh5xxRate` | AI Service 5xx ratio > 5% (with > 0.05 req/s) | `2m` | warning |
| `sirh_ai_service_performance` | `SirhAiServiceHighMemory` | AI Service RSS > 3 GiB | `5m` | warning |
| `sirh_postgres_health` | `SirhPostgresHighConnections` | Active connections > 80% of `max_connections` | `5m` | warning |
| `sirh_postgres_health` | `SirhPostgresDeadlocksDetected` | `increase(pg_stat_database_deadlocks[5m]) > 0` | `1m` | warning |
| `sirh_postgres_health` | `SirhPostgresLowCacheHitRatio` | Buffer cache hit ratio < 90% on `sirh` (with > 10 reads/s) | `10m` | warning |

---

## 3. Grafana Configuration

### Datasource Provisioning (`docker/grafana/provisioning/datasources/datasources.yml`)

```yaml
apiVersion: 1

datasources:
  - name: Prometheus
    uid: sirh-prometheus
    type: prometheus
    access: proxy
    url: http://prometheus:9090
    isDefault: true
    editable: false
    jsonData:
      timeInterval: 15s
      httpMethod: POST
```

### Dashboard Provisioning (`docker/grafana/provisioning/dashboards/dashboards.yml`)

- Provider name: `SIRH Intelligent`
- Folder: `SIRH Intelligent`
- Path: `/var/lib/grafana/dashboards` (mounted read-only from `./grafana/dashboards`)
- Auto-refresh interval: `30s`

### Dashboards Created

| File | UID | Panels | Metrics Visualized |
|---|---|---|---|
| `sirh-overview.json` | `sirh-overview` | 18 | Scrape UP status (Backend, AI, Postgres, Frontend probe, Prometheus), firing alerts count, Blackbox probe latency, service request rates, 5xx errors, p95 latency, JVM heap, backend CPU, AI RSS memory, PostgreSQL connections |
| `sirh-spring-boot-stats.json` | `sirh-spring-boot-stats` | 16 | Uptime, start time, heap/non-heap memory, live threads, loaded classes, process/system CPU, open vs max FDs, GC pause rate/time, HikariCP active/idle/pending/max, Logback events by level |
| `sirh-http-observability.json` | `sirh-http-observability` | 13 | Total requests, 4xx/5xx counts, exceptions, RPS by URI, average duration by URI, p95/p99 latency percentiles, 2xx success ratio, 5xx error ratio |
| `sirh-ai-service.json` | `sirh-ai-service` | 14 | Status, total requests, 5xx errors, in-progress requests, RSS memory, RPS by handler/method, requests by HTTP status, p50/p95/p99 latency, average duration by handler, RSS vs virtual memory, CPU rate & open FDs |
| `sirh-postgresql.json` | `sirh-postgresql` | 12 | `pg_up`, active backends, database size, cache hit ratio, deadlocks, connections by state vs `max_connections`, commit/rollback TPS, tuple operations, locks by mode |

All 5 dashboards reference datasource UID `sirh-prometheus` and are pre-configured with `15s` refresh.

---

## 4. Docker Compose Infrastructure

### File Structure

```text
docker-compose.yml                        # Root compose using `include:` for the 3 files below
docker/
├── docker-compose-infra.yml              # postgres
├── docker-compose-base.yml               # ai-service, backend, frontend
├── docker-compose-observability.yml      # prometheus, postgres-exporter, blackbox-exporter, grafana
├── blackbox/blackbox.yml
├── prometheus/prometheus.yml
├── prometheus/rules/sirh-alerts.yml
└── grafana/
    ├── provisioning/datasources/datasources.yml
    ├── provisioning/dashboards/dashboards.yml
    └── dashboards/*.json
```

### Services, Volumes, Networks, and Health Checks

- **Network:** `shared-network` with explicit name `sirh-network` (`driver: bridge`), shared across all 3 compose files.
- **Persistent volumes:**
  - `postgres_data` → `/var/lib/postgresql/data`
  - `docling_models` → `/root/.cache/docling/models`
  - `hf_models` → `/root/.cache/huggingface`
  - `prometheus_data` → `/prometheus`
  - `grafana_data` → `/var/lib/grafana`
- **Health checks:**
  - `postgres`: `pg_isready -U $$POSTGRES_USER -d $$POSTGRES_DB`
  - `ai-service`: Python `urllib.request.urlopen('http://127.0.0.1:8000/health', timeout=3)`
  - `backend`: `curl -fsS http://127.0.0.1:18080/actuator/health || exit 1`
  - `frontend`: Node `http.get('http://127.0.0.1:3000/', ...)` (healthy if HTTP status `< 500`)
  - `prometheus`: `wget --quiet --tries=1 --spider http://127.0.0.1:9090/-/healthy`
  - `postgres-exporter`: `wget --quiet --tries=1 --spider http://127.0.0.1:9187/metrics`
  - `blackbox-exporter`: `wget --quiet --tries=1 --spider http://127.0.0.1:9115/-/healthy`
  - `grafana`: `wget --quiet --tries=1 --spider http://127.0.0.1:3000/api/health || exit 1`
- **Service dependencies:**
  - `backend` waits for `postgres` (`service_healthy`) and `ai-service` (`service_healthy`).
  - `frontend` waits for `backend` (`service_healthy`).
  - `postgres-exporter` waits for `postgres` (`service_healthy`).
  - `prometheus` depends on `blackbox-exporter` and `postgres-exporter`.
  - `grafana` waits for `prometheus` (`service_healthy`).

---

## 5. Testing and Validation

### What Was Actually Tested and Passed

| Check | Status | Details |
|---|---|---|
| Baseline backend Maven build (`mvn -B package -DskipTests`, JDK 21) | **PASSED** | Built cleanly before monitoring changes (`backend-0.1.0.jar`) |
| Baseline backend unit tests (non-DB tests) | **PASSED** | `40/40` tests passed (0 failures, 0 errors) |
| Baseline Python syntax check (`python -m compileall -q ai-service/app`) | **PASSED** | Exit code `0` |
| Instrumented backend build & unit tests (incl. `ActuatorMonitoringTest`) | **PASSED** | `43/43` unit tests passed (0 failures, 0 errors); `backend-0.1.0.jar` packaged cleanly with JDK 21 |
| Instrumented Python syntax check (`app/` + `tests/test_metrics.py`) | **PASSED** | Exit code `0` |
| Grafana dashboard JSON validation (all 5 files) | **PASSED** | Valid JSON, unique UIDs, unique panel IDs, no `gridPos` overlaps, width ≤ 24, consistent `sirh-prometheus` datasource UID, non-empty PromQL expressions |
| YAML syntax validation (all 9 `.yml` files via SnakeYAML) | **PASSED** | All 9 files parsed cleanly into `LinkedHashMap` with zero tabs or syntax errors |

### Issues Encountered & Resolved

1. **Branch name mismatch:** `Features/v2-enhanc` does not exist in the remote repository. Created `Features/monitoring-prometheus-grafana` from `origin/feature/v2-enhanced-yg` (the closest matching V2 enhancement branch) and left `origin/feature/v2-enhanced-yg` untouched.
2. **Host port 3000 conflict:** Existing Next.js `frontend` binds host port `3000`, which would conflict with Grafana's default port from the reference repo. Mapped Grafana to `127.0.0.1:${GRAFANA_PORT:-3001}:3000`.
3. **Missing `curl` in `eclipse-temurin:21-jre`:** Added `apt-get install -y --no-install-recommends curl` to `backend/Dockerfile` so the Compose healthcheck succeeds.
4. **Actuator `/actuator/prometheus` returning `404` in `ActuatorMonitoringTest`:** Spring Boot tests override `src/main/resources/application.properties` with `src/test/resources/application.properties` and disable observability export by default under `@AutoConfigureMockMvc`. Added the actuator properties and `@AutoConfigureObservability` to `ActuatorMonitoringTest`.
5. **Default JDK on PATH was JDK 11:** Backend requires Java 21; executed Maven with `JAVA_HOME="C:\Program Files\Java\jdk-21"`.
6. **Hardcoded secrets in reference repo:** Avoided copying `docker/.env` and hardcoded `admin`/`admin` Grafana credentials from `IndustryGuard-Smart`; used mandatory environment variables and updated `.env.example` instead.

### What Was **NOT** Tested on This Workstation (Environment Limitations)

The following runtime checks could **not** be executed because **Docker / Docker Compose**, **Node.js**, **pytest / FastAPI / Docling**, and a running **PostgreSQL + pgvector** instance are **not installed** on this Windows workstation (WSL also has no installed Linux distribution):

- `docker compose config` and Docker image builds (`backend`, `ai-service`, `frontend`).
- Starting containers via `docker compose up -d --build` and verifying container healthchecks.
- `promtool check config` and `promtool check rules` inside Prometheus.
- Live Prometheus target scraping (`/api/v1/targets`) and rule evaluation.
- Live Grafana connectivity to Prometheus and live dashboard rendering with real runtime metrics.
- Backend PostgreSQL integration tests (7 test classes requiring PostgreSQL + `pgvector` on `127.0.0.1:5434`).
- `ai-service` `pytest` execution (including `tests/test_metrics.py`) and `frontend` `npm run build` / tests.

---

## 6. Files Created and Modified

### Modified Files

| File | Purpose |
|---|---|
| `backend/pom.xml` | Added `spring-boot-starter-actuator` and `micrometer-registry-prometheus` dependencies |
| `backend/src/main/resources/application.properties` | Configured Actuator exposure (`health,info,prometheus`), health probes, `application=sirh-backend` tag, and HTTP histogram buckets |
| `backend/src/main/java/ma/sirh/backend/auth/SecurityConfig.java` | Permitted `/actuator/health`, `/actuator/health/**`, `/actuator/info`, and `/actuator/prometheus` without JWT |
| `backend/Dockerfile` | Installed `curl` for the Docker Compose healthcheck |
| `ai-service/requirements.txt` | Added `prometheus-fastapi-instrumentator>=7.0,<8` |
| `ai-service/app/api/__init__.py` | Instrumented FastAPI app to expose `/metrics` |
| `docker-compose.yml` | Updated root entry point to `include:` the 3 modular compose files under `docker/` |
| `.env.example` | Documented optional port overrides and Grafana/Prometheus environment variables |

### Created Files

| File | Purpose |
|---|---|
| `backend/src/test/java/ma/sirh/backend/health/ActuatorMonitoringTest.java` | Verifies `/actuator/health`, `/actuator/prometheus`, and protection of `/api/candidates` |
| `ai-service/tests/test_metrics.py` | Contract test verifying FastAPI `/metrics` endpoint |
| `docker/docker-compose-infra.yml` | PostgreSQL 16 + `pgvector` infrastructure service |
| `docker/docker-compose-base.yml` | Application services (`ai-service`, `backend`, `frontend`) with healthchecks |
| `docker/docker-compose-observability.yml` | Monitoring services (`prometheus`, `postgres-exporter`, `blackbox-exporter`, `grafana`) |
| `docker/prometheus/prometheus.yml` | Scrape configuration for all 6 jobs |
| `docker/prometheus/rules/sirh-alerts.yml` | 13 Prometheus alerting rules across availability, backend, AI service, and PostgreSQL |
| `docker/blackbox/blackbox.yml` | HTTP probe modules for Blackbox Exporter |
| `docker/grafana/provisioning/datasources/datasources.yml` | Auto-provisioned Prometheus datasource (`sirh-prometheus`) |
| `docker/grafana/provisioning/dashboards/dashboards.yml` | Auto-provisioned dashboard provider (`SIRH Intelligent` folder) |
| `docker/grafana/dashboards/sirh-overview.json` | Stack overview dashboard |
| `docker/grafana/dashboards/sirh-spring-boot-stats.json` | Backend Spring Boot 3.5 & JVM dashboard |
| `docker/grafana/dashboards/sirh-http-observability.json` | Backend HTTP observability dashboard |
| `docker/grafana/dashboards/sirh-ai-service.json` | AI Service FastAPI & Python dashboard |
| `docker/grafana/dashboards/sirh-postgresql.json` | PostgreSQL & `pgvector` dashboard |
| `docs/devops/monitoring.md` | Operational documentation for the monitoring stack |
| `MONITORING_IMPLEMENTATION_REPORT.md` | This implementation report |

---

## 7. Deployment Instructions

### 1. Configure Environment

```bash
cp .env.example .env
```

Set at minimum in `.env`:
- `POSTGRES_PASSWORD`
- `OPENROUTER_API_KEY`
- `JWT_SECRET` (≥ 32 characters)
- `CONSEILLER_PASSWORD`
- `GRAFANA_ADMIN_PASSWORD`

Optional monitoring variables: `PROMETHEUS_PORT` (`9090`), `PROMETHEUS_RETENTION_TIME` (`15d`), `GRAFANA_PORT` (`3001`), `GRAFANA_ROOT_URL` (`http://localhost:3001`), `GRAFANA_ADMIN_USER` (`admin`), `POSTGRES_EXPORTER_PORT` (`9187`), `BLACKBOX_PORT` (`9115`).

### 2. Build and Launch

```bash
# Recommended (uses root docker-compose.yml with include:)
docker compose up -d --build

# Or explicit modular invocation:
docker compose --env-file .env \
  -f docker/docker-compose-infra.yml \
  -f docker/docker-compose-base.yml \
  -f docker/docker-compose-observability.yml \
  up -d --build
```

### 3. Stop, Restart, and Reload

```bash
docker compose restart prometheus grafana postgres-exporter blackbox-exporter
curl -X POST http://127.0.0.1:9090/-/reload
docker compose down          # preserve volumes
docker compose down -v       # remove persistent volumes as well
```

### 4. Access URLs

| Service | URL |
|---|---|
| Frontend | `http://localhost:3000` |
| Backend API | `http://127.0.0.1:18080` |
| Backend Actuator Health / Prometheus | `http://127.0.0.1:18080/actuator/health` / `http://127.0.0.1:18080/actuator/prometheus` |
| AI Service Health / Metrics | `http://127.0.0.1:8000/health` / `http://127.0.0.1:8000/metrics` |
| Prometheus | `http://127.0.0.1:9090` |
| Grafana | `http://localhost:3001` |
| PostgreSQL Exporter | `http://127.0.0.1:9187/metrics` |
| Blackbox Exporter | `http://127.0.0.1:9115` |

---

## 8. Conclusion

The Prometheus, Grafana, PostgreSQL Exporter, Blackbox Exporter, and modular Docker Compose monitoring stack has been fully implemented on branch `Features/monitoring-prometheus-grafana` (based on `origin/feature/v2-enhanced-yg`) with minimal application instrumentation, zero business logic changes, auto-provisioned dashboards, alerting rules, persistent volumes, healthchecks, and no hardcoded credentials.

### Remaining Limitations & Recommended Next Steps

1. **Runtime Docker validation:** Execute `docker compose config`, `promtool check config/rules`, `docker compose up -d --build`, and verify live Prometheus targets and Grafana dashboards on a host with Docker Desktop / Docker Engine installed.
2. **Database integration tests & Python pytest:** Run the full CI pipelines (`.github/workflows/ci-backend.yml`, `ci-ai-service.yml`, `ci-frontend.yml`) on GitHub Actions or a local environment with Docker, PostgreSQL + `pgvector`, Python dependencies, and Node.js 22.
3. **Alertmanager integration:** Alert rules are evaluated in Prometheus; add Alertmanager (Slack/email/webhook) for active alert notifications in staging/production.
4. **Container/host metrics:** Consider adding `cAdvisor` and `node_exporter` on Linux production hosts for container CPU/memory throttling and host disk/network visibility.
5. **Outbound AI client metrics (optional):** Inject Spring's auto-configured `RestClient.Builder` in `AiServiceConfig.java` if you later want `http_client_requests_seconds_*` latency metrics from backend → AI Service calls.
