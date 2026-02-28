# Order API — Idempotency, Retries, and Eventual Consistency

A Spring Boot REST API that guarantees **exactly-once order creation** even under network failures, gateway timeouts, and automatic client retries.

---

## Architecture Overview

### Technology Stack
| Layer | Choice |
|---|---|
| Language | Java 17 |
| Framework | Spring Boot 3.2 |
| Persistence | SQLite (via Hibernate + sqlite-jdbc) |
| Logging | Logback + Logstash JSON encoder |

### Database Schema

**`orders`** — canonical order records  
**`ledger`** — one charge entry per order (customer billing)  
**`idempotency_records`** — tracks every write request by `Idempotency-Key`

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

## Local Development

### Prerequisites
- Java 17+
- Maven 3.8+

### Build & Run

```bash
# From the project root (HW2/)
mvn clean package -DskipTests
java -jar target/order-api-1.0.0.jar
```

The service starts on **port 8080** and creates `orders.db` (SQLite) in the working directory.

---

## AWS EC2 Deployment

### Instance Configuration
| Setting | Value |
|---|---|
| Instance type | `t3.micro` |
| AMI | Amazon Linux 2025 |
| Storage | 8 GB gp2 |
| Java | Amazon Corretto 17 |

### Security Group Rules
| Type | Protocol | Port | Source | Purpose |
|---|---|---|---|---|
| Inbound | TCP | 22 | Your IP | SSH access |
| Inbound | TCP | 8080 | 0.0.0.0/0 | API traffic | 
| Outbound | All | All | 0.0.0.0/0 | General egress |

### Deployment Steps

```bash
# 1. SSH into the instance
ssh -i your-key.pem ec2-user@<PUBLIC_IPADDR>

# 2. Install Java 17
sudo dnf install -y java-17-amazon-corretto

# 3. Copy the JAR to the instance (run from your local machine)
scp -i my-orders-service.pem target/order-api-1.0.0.jar ec2-user@<PUBLIC_IPADDR>:~/

# 4. Run the service (on EC2)
java -jar order-api-1.0.1.jar

# Or run as a background process
nohup java -jar order-api-1.0.1.jar > server.log 2>&1 &
```

---

## API Reference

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

Replace `http://3.235.4.233:8080` with your deployed EC2 endpoint, e.g. `http://<EC2_PUBLIC_IP>:8080`.

---

### Step 1 — Basic Order Creation

windows:
```powershell
curl -X POST http://3.235.4.233:8080/orders ^
  -H "Content-Type: application/json" ^
  -H "Idempotency-Key: test-123" ^
  -d "{\"customer_id\":\"cust1\",\"item_id\":\"item1\",\"quantity\":1}"
```

linux:
```bash
curl -X POST $http://3.235.4.233:8080/orders \
  -H "Content-Type: application/json" \
  -H "Idempotency-Key: test-123" \
  -d '{"customer_id":"cust1","item_id":"item1","quantity":1}'
```

**Expected:** HTTP 201, JSON with `order_id` and `"status": "created"`.

---

### Step 2 — Retry with Same Idempotency Key

```powershell
curl -X POST http://3.235.4.233:8080/orders ^
  -H "Content-Type: application/json" ^
  -H "Idempotency-Key: test-123" ^
  -d "{\"customer_id\":\"cust1\",\"item_id\":\"item1\",\"quantity\":1}"
```

```bash
curl -X POST $http://3.235.4.233:8080/orders \
  -H "Content-Type: application/json" \
  -H "Idempotency-Key: test-123" \
  -d {"customer_id":"cust1","item_id":"item1","quantity":1}'
```

**Expected:** Same HTTP 201, identical `order_id`, no new DB rows.

---

### Step 3 — Same Key, Different Payload (Conflict)

windows: 
```powershell
curl -X POST http://3.235.4.233:8080/orders ^
  -H "Content-Type: application/json" ^
  -H "Idempotency-Key: test-123" ^
  -d "{\"customer_id\":\"cust1\",\"item_id\":\"item1\",\"quantity\":5}"
```

linux: 
```bash
curl -X POST $http://3.235.4.233:8080/orders \
  -H "Content-Type: application/json" \
  -H "Idempotency-Key: test-123" \
  -d '{"customer_id":"cust1","item_id":"item1","quantity":5}'
```

**Expected:** HTTP 409 Conflict, no DB modifications.

---

### Step 4 — Simulated Failure After Commit
windows:
```powershell
curl -X POST http://3.235.4.233:8080/orders ^
  -H "Content-Type: application/json" ^
  -H "Idempotency-Key: test-fail-1" ^
  -H "X-Debug-Fail-After-Commit: true" ^
  -d "{\"customer_id\":\"cust2\",\"item_id\":\"item2\",\"quantity\":1}"
```

linux:
```bash
curl -X POST $http://3.235.4.233:8080/orders \
  -H "Content-Type: application/json" \
  -H "Idempotency-Key: test-fail-1" \
  -H "X-Debug-Fail-After-Commit: true" \
  -d '{"customer_id":"cust2","item_id":"item2","quantity":1}'
```

**Expected:** HTTP 500. The order **and** ledger entry are committed to the database.  
You can verify with `sqlite3 orders.db "SELECT * FROM orders; SELECT * FROM ledger;"`.

---

### Step 5 — Retry After Simulated Failure

windows:
```powershell
curl -X POST http://3.235.4.233:8080/orders ^
  -H "Content-Type: application/json" ^
  -H "Idempotency-Key: test-fail-1" ^
  -d "{\"customer_id\":\"cust2\",\"item_id\":\"item2\",\"quantity\":1}"
```

linux:
```bash
curl -X POST $http://3.235.4.233:8080/orders \
  -H "Content-Type: application/json" \
  -H "Idempotency-Key: test-fail-1" \
  -d '{"customer_id":"cust2","item_id":"item2","quantity":1}'
```
**Expected:** HTTP 201. Only **one** order and **one** ledger row exist.

---

### Step 6 — Verify Order Exists
```powershell
# Replace <order_id> with the order_id returned in Step 1
curl http://3.235.4.233:8080/orders/b22c3a61-8708-462e-8135-9d46c7f9216d|
```

```bash
# Replace <order_id> with the order_id returned in Step 1
curl $http://3.235.4.233:8080/orders/<order_id>
```

**Expected:** HTTP 200, full order details.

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
