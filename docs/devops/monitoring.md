# SIRH Intelligent — Prometheus & Grafana Monitoring Guide

This guide describes the Docker Compose monitoring stack integrated into **SIRH Intelligent** (Prometheus, Grafana, PostgreSQL Exporter, and Blackbox Exporter), inspired by the modular Docker structure of `IndustryGuard-Smart/docker`.

## Architecture Overview

```mermaid
flowchart LR
    subgraph App["SIRH Intelligent Application (sirh-network)"]
        FE["frontend (Next.js :3000)"]
        BE["backend (Spring Boot :18080)<br/>/actuator/prometheus<br/>/actuator/health"]
        AI["ai-service (FastAPI :8000)<br/>/metrics & /health"]
        DB["postgres (pgvector :5432)"]
    end

    subgraph Obs["Monitoring Stack (sirh-network)"]
        PEX["postgres-exporter (:9187)"]
        BBX["blackbox-exporter (:9115)"]
        PROM["prometheus (:9090)<br/>15s scrape + alerting rules"]
        GRAF["grafana (:3001 -> :3000)<br/>5 provisioned dashboards"]
    end

    PEX -->|SQL stats| DB
    BBX -->|HTTP GET /| FE
    BBX -->|HTTP GET /api/health & /actuator/health| BE
    BBX -->|HTTP GET /health| AI
    PROM -->|scrape /actuator/prometheus| BE
    PROM -->|scrape /metrics| AI
    PROM -->|scrape /metrics| PEX
    PROM -->|probe requests| BBX
    GRAF -->|PromQL queries| PROM
```

## Role of Each Service

| Service | Container | Host Port (default) | Role |
|---|---|---|---|
| `postgres` | `sirh-postgres` | `127.0.0.1:5434` | PostgreSQL 16 + `pgvector` database (`postgres_data` volume) |
| `ai-service` | `sirh-ai-service` | `127.0.0.1:8000` | FastAPI AI Service instrumented with `prometheus-fastapi-instrumentator` (`/metrics`) |
| `backend` | `sirh-backend` | `127.0.0.1:18080` | Spring Boot 3.5 API instrumented with Actuator & Micrometer (`/actuator/prometheus`) |
| `frontend` | `sirh-frontend` | `127.0.0.1:3000` | Next.js 16 standalone UI (probed by Blackbox Exporter; no app code modified) |
| `postgres-exporter` | `sirh-postgres-exporter` | `127.0.0.1:9187` | Exposes PostgreSQL metrics (connections, TPS, cache hit ratio, locks, deadlocks, DB size) |
| `blackbox-exporter` | `sirh-blackbox-exporter` | `127.0.0.1:9115` | Probes HTTP availability and response time of `frontend`, `backend`, and `ai-service` |
| `prometheus` | `sirh-prometheus` | `127.0.0.1:9090` | Scrapes all targets every `15s`, stores TSDB data (`prometheus_data`), evaluates alerting rules |
| `grafana` | `sirh-grafana` | `127.0.0.1:3001` | Auto-provisioned visualization platform with Prometheus datasource and 5 dashboards (`grafana_data`) |

> **Port note:** Grafana is exposed on host port **`3001`** (`GRAFANA_PORT`) so it does not collide with the Next.js `frontend` on host port **`3000`**.

## Docker Configuration Layout

```text
docker-compose.yml                        # Root entry point (includes base & observability; both include infra)
docker/
├── docker-compose-infra.yml              # PostgreSQL + pgvector & single sirh-network definition
├── docker-compose-base.yml               # ai-service, backend, frontend (includes infra)
├── docker-compose-observability.yml      # prometheus, postgres-exporter, blackbox-exporter, grafana (includes infra)
├── blackbox/
│   └── blackbox.yml                      # HTTP probe modules (http_2xx, http_2xx_or_redirect)
├── prometheus/
│   ├── prometheus.yml                    # Scrape configs and alerting rule loading
│   └── rules/
│       └── sirh-alerts.yml               # Availability, backend, AI service, and DB alert rules
└── grafana/
    ├── provisioning/
    │   ├── datasources/datasources.yml   # Prometheus datasource (uid: sirh-prometheus)
    │   └── dashboards/dashboards.yml     # File provider -> folder "SIRH Intelligent"
    └── dashboards/
        ├── sirh-overview.json
        ├── sirh-spring-boot-stats.json
        ├── sirh-http-observability.json
        ├── sirh-ai-service.json
        └── sirh-postgresql.json
```

All services share the bridge network `sirh-network` (`shared-network` key).

## Environment Variables

Copy `.env.example` to `.env` and fill in required secrets (never commit `.env`):

| Variable | Required | Default | Description |
|---|---|---|---|
| `POSTGRES_DB` | No | `sirh` | Database name |
| `POSTGRES_USER` | No | `sirh` | Database user |
| `POSTGRES_PASSWORD` | **Yes** | — | Database password (used by Postgres, Backend, and `postgres-exporter`) |
| `OPENROUTER_API_KEY` | **Yes** | — | OpenRouter API key for `ai-service` |
| `JWT_SECRET` | **Yes** | — | HMAC-SHA256 signing key (≥ 32 chars) |
| `CONSEILLER_PASSWORD` | **Yes** | — | Recruiter account password |
| `GRAFANA_ADMIN_USER` | No | `admin` | Grafana admin username |
| `GRAFANA_ADMIN_PASSWORD` | **Yes** | — | Grafana admin password |
| `GRAFANA_PORT` | No | `3001` | Host port mapped to Grafana container port `3000` |
| `GRAFANA_ROOT_URL` | No | `http://localhost:3001` | Public base URL for Grafana |
| `PROMETHEUS_PORT` | No | `9090` | Host port for Prometheus |
| `PROMETHEUS_RETENTION_TIME` | No | `15d` | TSDB retention period |
| `POSTGRES_EXPORTER_PORT` | No | `9187` | Host port for PostgreSQL Exporter |
| `BLACKBOX_PORT` | No | `9115` | Host port for Blackbox Exporter |

## How Metrics Are Collected

1. **Spring Boot Backend** (`docker/prometheus/prometheus.yml` job `sirh-backend`)
   - Exposes `http://backend:18080/actuator/prometheus` via `spring-boot-starter-actuator` and `micrometer-registry-prometheus`.
   - Tagged with `application="sirh-backend"` via `management.metrics.tags.application`.
   - HTTP latency histogram buckets enabled via `management.metrics.distribution.percentiles-histogram.http.server.requests=true`.
   - Only `/actuator/health`, `/actuator/health/**`, `/actuator/info`, and `/actuator/prometheus` are permitted without JWT; all `/api/**` routes remain protected.
2. **FastAPI AI Service** (job `sirh-ai-service`)
   - Exposes `http://ai-service:8000/metrics` via `prometheus-fastapi-instrumentator`.
   - Configured with `should_group_status_codes=False`, `should_instrument_requests_inprogress=True`, and `excluded_handlers=["/metrics"]`.
3. **PostgreSQL + pgvector** (job `sirh-postgres`)
   - `postgres-exporter` queries PostgreSQL system catalogs and exposes Prometheus metrics on `:9187/metrics`.
4. **Blackbox HTTP Probes** (jobs `sirh-blackbox-http` and `sirh-blackbox-frontend`)
   - `blackbox-exporter` probes `http://backend:18080/api/health`, `http://backend:18080/actuator/health`, `http://ai-service:8000/health`, and `http://frontend:3000/`.
   - The `http_2xx_or_redirect` module accepts `200`, `301`, `302`, `307`, and `308` for the Next.js frontend.

## Provisioned Grafana Dashboards

All dashboards are auto-loaded into the **SIRH Intelligent** folder in Grafana:

1. **SIRH Intelligent - Stack Overview** (`sirh-overview`): service UP status, firing alerts count, probe latencies, request rates, 5xx errors, p95 latency, backend JVM/CPU, AI RSS memory, and PostgreSQL connections.
2. **SIRH Backend - Spring Boot 3.5 & JVM** (`sirh-spring-boot-stats`): uptime, start time, heap/non-heap memory, threads, loaded classes, CPU usage, open file descriptors, GC pause rate, HikariCP pool, and Logback events.
3. **SIRH Backend - HTTP Observability** (`sirh-http-observability`): total requests (excl. actuator), 4xx/5xx counts, exceptions, RPS by URI, average duration, p95/p99 latency percentiles, and 2xx/5xx ratios.
4. **SIRH AI Service - FastAPI & Python** (`sirh-ai-service`): status, total requests, 5xx count, in-progress requests, RPS by endpoint and HTTP status, p50/p95/p99 latency, average duration, RSS/virtual memory, CPU cores, and open FDs.
5. **SIRH Database - PostgreSQL & pgvector** (`sirh-postgresql`): `pg_up`, active backends, database size, cache hit ratio, deadlocks, connections by state, commit/rollback TPS, tuple operations, and locks by mode.

## Operations Commands

### Start the complete stack (from repository root)

```bash
cp .env.example .env
# Edit .env with required secrets
docker compose up -d --build
```

Alternatively, launch the modular files explicitly (matching the `IndustryGuard-Smart` workflow):

```bash
docker compose --env-file .env \
  -f docker/docker-compose-infra.yml \
  -f docker/docker-compose-base.yml \
  -f docker/docker-compose-observability.yml \
  up -d --build
```

### Start only infrastructure + monitoring

```bash
docker compose --env-file .env \
  -f docker/docker-compose-infra.yml \
  -f docker/docker-compose-observability.yml \
  up -d
```

### Check container status and health

```bash
docker compose ps
docker compose logs -f prometheus grafana backend ai-service
```

### Hot-reload Prometheus configuration / alert rules

```bash
curl -X POST http://127.0.0.1:9090/-/reload
```

### Restart or stop services

```bash
# Restart monitoring services only
docker compose restart prometheus grafana postgres-exporter blackbox-exporter

# Stop stack (keep volumes)
docker compose down

# Stop stack and delete persistent data (destructive!)
docker compose down -v
```

### Access URLs

| Component | URL |
|---|---|
| Frontend (Next.js) | `http://localhost:3000` |
| Backend API | `http://127.0.0.1:18080` |
| Backend Health / Metrics | `http://127.0.0.1:18080/actuator/health` / `http://127.0.0.1:18080/actuator/prometheus` |
| AI Service Health / Metrics | `http://127.0.0.1:8000/health` / `http://127.0.0.1:8000/metrics` |
| Prometheus UI / Targets / Alerts | `http://127.0.0.1:9090` (`/targets`, `/alerts`) |
| Grafana UI | `http://localhost:3001` |
| PostgreSQL Exporter | `http://127.0.0.1:9187/metrics` |
| Blackbox Exporter | `http://127.0.0.1:9115` |

## Validation Commands (Once Docker Is Available)

```bash
docker compose config
docker exec sirh-prometheus promtool check config /etc/prometheus/prometheus.yml
docker exec sirh-prometheus promtool check rules /etc/prometheus/rules/sirh-alerts.yml
curl -fsS http://127.0.0.1:9090/api/v1/targets
curl -fsS http://127.0.0.1:3001/api/health
```
