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


## Secrets Handling

- Local: use environment variables (optionally via a gitignored `.env` file). (not used in this project)
- AWS: stored the DB password in SSM Parameter Store and reference it from the ECS task definition.

## Load Testing (k6)

Run locally:
```
k6 run loadtest.js (need to install)
```

Load test summary (fill in after running):
- Concurrency / rate: 542/542 checks succeeded
- Duration: 17.637s
- Latency (p95/p99) or RPS: 1.2s

```
TOTAL RESULTS

    checks_total.......: 542     17.637885/s
    checks_succeeded...: 100.00% 542 out of 542
    checks_failed......: 0.00%   0 out of 542

    ✓ status is 201

    HTTP
    http_req_duration..............: avg=108.22ms min=21.19ms med=53.83ms max=1.02s p(90)=171.22ms p(95)=199.27ms
      { expected_response:true }...: avg=108.22ms min=21.19ms med=53.83ms max=1.02s p(90)=171.22ms p(95)=199.27ms
    http_req_failed................: 0.00%  0 out of 542
    http_reqs......................: 542    17.637885/s

    EXECUTION
    iteration_duration.............: avg=1.11s    min=1.02s   med=1.05s   max=2.05s p(90)=1.17s    p(95)=1.2s
    iterations.....................: 542    17.637885/s
    vus............................: 20     min=20       max=20
    vus_max........................: 20     min=20       max=20

    NETWORK
    data_received..................: 134 kB 4.4 kB/s
    data_sent......................: 118 kB 3.8 kB/s
```

---

## AWS ECS Fargate Deployment

This deployment uses: ALB -> ECS Fargate (API) -> RDS Postgres. The task definition template is in [deploy/ecs-task-def.json](deploy/ecs-task-def.json), the ECS service template is in [deploy/ecs-service.json](deploy/ecs-service.json), and a CLI outline is in [deploy/ecs-steps.md](deploy/ecs-steps.md).

### Required AWS settings
- ECS task: Fargate, desired count = 1
- ALB target group health check path: `/health`
- RDS: Postgres (default)
- CloudWatch logs enabled (`/ecs/order-api`)

### Secrets handling (AWS)
- Non-secrets: ECS task `environment` (DB host/user/name)
- Secrets: SSM Parameter Store for DB password (see [deploy/ecs-task-def.json](deploy/ecs-task-def.json))

### Deployment details
- Public ALB URL: `order-api-alb-1836578855.us-east-1.elb.amazonaws.com`
- ECS service name: `order-api`
- ECS task size: `Fargate 0.25 vCPU / 0.5 GB (256/512)`
- RDS instance class: `db.t4g.micro`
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
_Unix/macOS_
```
docker compose up -d --build
curl -i http://localhost:8080/health
```

_Windows (cmd.exe)_
```cmd
docker compose up -d --build
curl -i http://localhost:8080/health
```

Expected: HTTP 200 with `{"status":"ok","db":"connected"}`.

### 2) Persistence Across API Restart
_Unix/macOS_
```
curl -s -X POST http://localhost:8080/orders \
  -H "Content-Type: application/json" \
  -H "Idempotency-Key: test-123" \
  -d '{"customer_id":"cust1","item_id":"item1","quantity":1}'

docker compose restart api

curl -s http://localhost:8080/orders/<returned_id>
```

_Windows (cmd.exe)_
```cmd
curl -X POST http://localhost:8080/orders ^
-H "Content-Type: application/json" ^
-H "Idempotency-Key: test-123" ^
-d "{\"customer_id\":\"cloud\",\"item_id\":\"item\",\"quantity\":1}"

docker compose restart api

curl -s http://localhost:8080/orders/<returned_id>
```

Expected: Record still exists after API restart.

### 3) Postgres Volume Persistence
_Unix/macOS_
```
docker compose restart postgres
curl -s http://localhost:8080/orders/<returned_id>
```

_Windows (cmd.exe)_
```cmd
docker compose restart postgres
curl -s http://localhost:8080/orders/<returned_id>
```

Expected: Record still exists after Postgres restart.

### 4) AWS Health Endpoint via ALB
_Unix/macOS_
```
curl -i http://order-api-alb-1836578855.us-east-1.elb.amazonaws.com/health
```

_Windows (cmd.exe)_
```cmd
curl -i http://order-api-alb-1836578855.us-east-1.elb.amazonaws.com/health
```

Expected: HTTP 200 with `{"status":"ok","db":"connected"}`.

### 5) AWS Write + Read Verification
_Unix/macOS_
```
curl -s -X POST http://order-api-alb-1836578855.us-east-1.elb.amazonaws.com/orders \
  -H "Content-Type: application/json" \
  -H "Idempotency-Key: cloud-123" \
  -d '{"customer_id":"cloud","item_id":"item","quantity":1}'

curl -s http://order-api-alb-1836578855.us-east-1.elb.amazonaws.com/orders/<returned_id>
```

_Windows (cmd.exe)_
```cmd
curl -s -X POST http://order-api-alb-1836578855.us-east-1.elb.amazonaws.com/orders ^
  -H "Content-Type: application/json" ^
  -H "Idempotency-Key: cloud-123" ^
  -d "{\"customer_id\":\"cloud\",\"item_id\":\"item\",\"quantity\":1}"

curl -s http://order-api-alb-1836578855.us-east-1.elb.amazonaws.com/orders/<returned_id>
```

Expected: POST returns id; GET returns same record.

### 5.1) PATCH


### 6) Local Load Test (k6)
```
k6 run loadtest.js
```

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

---

## HW4 - Cloud Architecture Synthesis

### Deliverables in this repository

- Design document: [HW4_Design_Document.md](HW4_Design_Document.md)
- Architecture diagram: included in the design document (Mermaid)
- Code extension (Part B): in-memory caching for read-heavy order fetches

### Part B Extension Chosen: Caching

Implemented using Spring Cache + Caffeine:

- `GET /orders/{orderId}` is cache-backed (`ordersById` cache).
- `PATCH /orders/{orderId}/status` updates DB and refreshes cached entry.
- Cache TTL: 60s
- Cache max size: 10,000

### New Endpoint for Update + Cache Correctness

`PATCH /orders/{orderId}/status`

Request:

```json
{
  "status": "shipped"
}
```

Success response (200):

```json
{
  "order_id": "...",
  "customer_id": "...",
  "item_id": "...",
  "quantity": 1,
  "status": "shipped",
  "created_at": "..."
}
```

### How to Run (HW4)

1) Start services:

```bash
docker compose up -d --build
```

2) Health check:

```bash
curl -i http://localhost:8080/health
```

3) Create order (save returned `order_id`):

```bash
curl -s -X POST http://localhost:8080/orders \
  -H "Content-Type: application/json" \
  -H "Idempotency-Key: hw4-demo-1" \
  -d '{"customer_id":"cust-hw4","item_id":"item-hw4","quantity":1}'
```

Windows (cmd.exe):

```cmd
curl -s -X POST http://localhost:8080/orders ^
  -H "Content-Type: application/json" ^
  -H "Idempotency-Key: hw4-demo-1" ^
  -d "{\"customer_id\":\"cust-hw4\",\"item_id\":\"item-hw4\",\"quantity\":1}"
```

4) First read (cache miss), then repeated reads (cache hits):

```bash
curl -s http://localhost:8080/orders/<order_id>
curl -s http://localhost:8080/orders/<order_id>
curl -s http://localhost:8080/orders/<order_id>
```

5) Update status and verify cache correctness:

```bash
curl -s -X PATCH http://localhost:8080/orders/<order_id>/status \
  -H "Content-Type: application/json" \
  -d '{"status":"shipped"}'

curl -s http://localhost:8080/orders/<order_id>
```

Windows (cmd.exe):

```cmd
curl -s -X PATCH http://localhost:8080/orders/<order_id>/status ^
  -H "Content-Type: application/json" ^
  -d "{\"status\":\"shipped\"}"

curl -s http://localhost:8080/orders/<order_id>
```

Expected: GET now returns `"status":"shipped"`.

### Optional quick latency demo

Unix/macOS (`curl` has `time_total`):

```bash
curl -s -o /dev/null -w "first GET: %{time_total}s\n" http://localhost:8080/orders/<order_id>
curl -s -o /dev/null -w "second GET: %{time_total}s\n" http://localhost:8080/orders/<order_id>
curl -s -o /dev/null -w "third GET: %{time_total}s\n" http://localhost:8080/orders/<order_id>
```

Windows PowerShell:

```powershell
Measure-Command { curl.exe -s http://localhost:8080/orders/<order_id> > $null }
Measure-Command { curl.exe -s http://localhost:8080/orders/<order_id> > $null }
Measure-Command { curl.exe -s http://localhost:8080/orders/<order_id> > $null }
```

### Build without Docker

```bash
./mvnw clean package
./mvnw spring-boot:run
```

On Windows:

```cmd
mvnw.cmd clean package
mvnw.cmd spring-boot:run
```
