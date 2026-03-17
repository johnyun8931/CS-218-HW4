# Order API — Idempotency, Retries, and Eventual Consistency

A Spring Boot REST API that guarantees **exactly-once order creation** even under network failures, gateway timeouts, and automatic client retries.

---

## Architecture Overview

### Technology Stack
| Layer | Choice |
|---|---|
| Language | Java 17 |
| Framework | Spring Boot 3.2 |
| Persistence | Postgres (via Hibernate + Flyway) |
| Logging | Logback + Logstash JSON encoder |

### Database Schema

**`orders`** — canonical order records  
**`ledger`** — one charge entry per order (customer billing)  
**`idempotency_records`** — tracks every write request by `Idempotency-Key`

Migrations are managed with Flyway in [src/main/resources/db/migration](src/main/resources/db/migration).

#### Idempotency record lifecycle
```
1. Client sends POST /orders

2. idempotency_records row inserted  <---- same DB transaction as order + ledger
 (responseBody = NULL, orderId = <uuid>)
  a. X-Debug-Fail-After-Commit: true  →  500 returned, responseBody stays NULL
  b. normal path  →  responseBody updated with cached JSON
```

On **retry**:
- `responseBody` present  → return cached 201 directly  
- `responseBody` absent but `orderId` set → commit happened, response was lost -> reconstruct 201 from `orderId`
- hash mismatch -> 409 Conflict

---

## Local Development (Docker Compose)

### Prerequisites
- Docker + Docker Compose

### Environment variables
Create a local `.env` (gitignored) if you want to override defaults:
```
DB_NAME=orders
DB_USER=postgres
DB_PASSWORD=postgres
```

### Build & Run
```
docker compose up -d --build
```

Check readiness:
```
curl -i http://localhost:8080/health
```

### Migrations
Flyway runs automatically on startup. The schema is defined in [src/main/resources/db/migration/V1__init.sql](src/main/resources/db/migration/V1__init.sql).

### Run without Docker (optional)
```
mvn clean package -DskipTests
DB_HOST=localhost DB_PORT=5432 DB_NAME=orders DB_USER=postgres DB_PASSWORD=postgres \
  java -jar target/order-api-1.0.0.jar
```

## Secrets Handling

- Local: use environment variables (optionally via a gitignored `.env` file).
- AWS: store the DB password in SSM Parameter Store and reference it from the ECS task definition.

## Load Testing (k6)

Run locally:
```
k6 run loadtest.js
```

Load test summary (fill in after running):
- Concurrency / rate:
- Duration:
- Latency (p95/p99) or RPS:
- Bottleneck notes:

---

## AWS ECS Fargate Deployment

This deployment uses: ALB -> ECS Fargate (API) -> RDS Postgres. The task definition template is in [deploy/ecs-task-def.json](deploy/ecs-task-def.json) and a CLI outline is in [deploy/ecs-steps.md](deploy/ecs-steps.md).

### Required AWS settings
- ECS task: Fargate, desired count = 1
- ALB target group health check path: `/health`
- RDS: Postgres (db.t3.micro recommended)
- CloudWatch logs enabled (`/ecs/order-api`)

### Secrets handling (AWS)
- Non-secrets: ECS task `environment` (DB host/user/name)
- Secrets: SSM Parameter Store for DB password (see [deploy/ecs-task-def.json](deploy/ecs-task-def.json))

### Record your deployment details
- Public ALB URL: `<FILL_ME>`
- ECS service name: `<FILL_ME>`
- ECS task size: `<FILL_ME>`
- RDS instance class: `<FILL_ME>`
- Database type: `RDS Postgres`

---

## API Reference

### GET /health

Readiness check that verifies DB connectivity.

**Success response (200 OK):**
```json
{
  "status": "ok",
  "db": "connected"
}
```

**Failure response (503):**
```json
{
  "status": "error",
  "db": "disconnected"
}
```

### POST /orders

Creates an order idempotently.

**Required headers:**
- `Content-Type: application/json`
- `Idempotency-Key: <unique-client-key>`

**Optional debug header:**
- `X-Debug-Fail-After-Commit: true` — commits to DB then intentionally returns 500 (simulates lost response)

**Request body:**
```json
{
  "customer_id": "cust-42",
  "item_id": "item-9",
  "quantity": 1
}
```

**Success response (201 Created):**
```json
{
  "order_id": "abc123",
  "status": "created"
}
```

---

### GET /orders/{order_id}

Retrieves an order by ID.

**Success response (200 OK):**
```json
{
  "order_id": "abc123",
  "customer_id": "cust-42",
  "item_id": "item-9",
  "quantity": 1,
  "status": "created",
  "created_at": "2025-01-01T00:00:00Z"
}
```

---

## Verification Steps

### 1) Local Compose Boot + DB-Aware Health Check
```
docker compose up -d --build
curl -i http://localhost:8080/health
```

Expected: HTTP 200 with `{"status":"ok","db":"connected"}`.

### 2) Persistence Across API Restart
```
curl -s -X POST http://localhost:8080/orders \
  -H "Content-Type: application/json" \
  -H "Idempotency-Key: test-123" \
  -d '{"customer_id":"cust1","item_id":"item1","quantity":1}'

docker compose restart api

curl -s http://localhost:8080/orders/<returned_id>
```

Expected: Record still exists after API restart.

### 3) Postgres Volume Persistence
```
docker compose restart postgres
curl -s http://localhost:8080/orders/<returned_id>
```

Expected: Record still exists after Postgres restart.

### 4) AWS Health Endpoint via ALB
```
curl -i https://<ALB_DNS>/health
```

Expected: HTTP 200 with `{"status":"ok","db":"connected"}`.

### 5) AWS Write + Read Verification
```
curl -s -X POST https://<ALB_DNS>/orders \
  -H "Content-Type: application/json" \
  -H "Idempotency-Key: cloud-123" \
  -d '{"customer_id":"cloud","item_id":"item","quantity":1}'

curl -s https://<ALB_DNS>/orders/<returned_id>
```

Expected: POST returns id; GET returns same record.

### 6) Local Load Test (k6)
```
k6 run loadtest.js
```

Expected: Near 0% failed requests and record latency percentiles or RPS in the Load Testing section.

---

## Error Reference

| HTTP Status | Cause |
|---|---|
| 201 Created | Order created (or idempotent replay) |
| 400 Bad Request | Missing `Idempotency-Key` header or invalid request fields |
| 404 Not Found | Order ID does not exist |
| 409 Conflict | Same `Idempotency-Key` used with a different request body |
| 500 Internal Server Error | Unexpected error or intentional simulated failure |

---

## Structured Logging

Every log line is emitted as JSON with the following fields:

```json
{
  "timestamp": "2025-01-01T00:00:00.000Z",
  "level": "INFO",
  "logger": "com.orderapi.service.OrderService",
  "message": "event=order_committed order_id=... customer_id=... item_id=... quantity=...",
  "request_id": "...",
  "service": "order-api"
}
```

Key event labels:

| event | Meaning |
|---|---|
| `request_received` | Inbound HTTP request |
| `request_completed` | HTTP response sent |
| `order_committed` | Transaction committed successfully |
| `order_response_sent` | 201 response sent to client |
| `idempotency_cache_hit` | Returning cached response |
| `idempotency_reconstruct` | Reconstructing 201 after lost response |
| `idempotency_conflict` | 409 — payload mismatch |
| `simulated_failure_after_commit` | Intentional 500 after commit |
