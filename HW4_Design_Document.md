# HW4 - Cloud Architecture Synthesis and System Evolution

## 1. System Context and Goal

This system is an idempotent Order API built with Spring Boot and Postgres, containerized with Docker, and previously deployed on ECS Fargate behind an ALB with CloudWatch logging.

For HW4, the system is evolved to better handle higher read load and real-world failures without changing AWS infrastructure.

### HW4 Targeted Improvement

I implemented Option 1 (Caching):
- Added an in-memory Caffeine cache for read-heavy order fetches.
- Cached endpoint: `GET /orders/{orderId}`.
- Added update behavior with cache correctness using `PATCH /orders/{orderId}/status`.

This extension is connected to architecture design decisions around latency reduction, read scaling, and consistency correctness.

## 2. Architecture and Request Flow

### 2.1 Components

- Client: browser, mobile app, CLI, or load test client.
- Load Balancer: ALB routes requests to healthy ECS tasks.
- Compute/API Layer: Spring Boot containers on ECS Fargate (stateless app tier).
- Cache Layer (new): per-instance in-memory Caffeine cache in each API container.
- Database: Amazon RDS Postgres (stateful source of truth).
- Logging/Observability: CloudWatch logs with structured JSON events.

### 2.2 Stateless vs Stateful

- Stateless:
  - ALB routing behavior.
  - ECS API containers (business logic and ephemeral in-memory cache).
- Stateful:
  - RDS Postgres (`orders`, `ledger`, `idempotency_records`).
  - CloudWatch logs (persistent operational telemetry).

### 2.3 Architecture Diagram

```mermaid
flowchart LR
    C[Client] --> A[ALB]
    A --> S1[ECS Task: Order API Instance 1]
    A --> S2[ECS Task: Order API Instance 2]

    S1 --> C1[(Caffeine Cache)]
    S2 --> C2[(Caffeine Cache)]

    S1 --> D[(RDS Postgres)]
    S2 --> D

    S1 --> L[CloudWatch Logs]
    S2 --> L

    subgraph DBTables[Postgres Tables]
      O[orders]
      I[idempotency_records]
      G[ledger]
    end

    D --> O
    D --> I
    D --> G
```

### 2.4 Request Flow

#### Create flow: `POST /orders`

1. Client sends request with `Idempotency-Key`.
2. API checks `idempotency_records` by key.
3. If key exists:
   - hash mismatch -> `409 Conflict`.
   - hash match with cached response -> return cached `201`.
   - hash match with null response body -> reconstruct successful response from committed order ID.
4. If key does not exist:
   - API validates request.
   - API atomically writes to `orders`, `ledger`, and `idempotency_records` in one DB transaction.
   - API stores serialized response body in idempotency record.
   - API returns `201 Created`.

#### Read flow: `GET /orders/{orderId}` (cached)

1. API checks local Caffeine cache by `orderId`.
2. Cache hit -> immediate response from memory.
3. Cache miss -> query Postgres, map response DTO, place item in cache (TTL-based), return response.

#### Update flow: `PATCH /orders/{orderId}/status`

1. API updates order status in Postgres.
2. API refreshes cache entry for that order in the same operation (`@CachePut`).
3. Subsequent GET returns updated status without stale value from old cache content.

## 3. Scaling and Fault Tolerance

### 3.1 Scaling Scenario (10x Traffic)

#### What scales horizontally

- ALB can distribute across more ECS tasks.
- API containers are stateless and can scale out horizontally.
- Read throughput improves because repeated GETs are served by in-memory cache.

#### Likely bottlenecks

- RDS write capacity and connection limits remain primary bottleneck under heavy write traffic.
- Hot keys not present in cache (or expiring frequently) can still cause concentrated DB reads.
- Per-instance cache means hit rate can drop if load balancing frequently shifts clients to different instances.

#### Why caching helps

For repeated GET requests on same order IDs, average latency drops and database read load is reduced. Under 10x mixed traffic, this leaves more DB capacity for writes and idempotency checks.

### 3.2 Failure Scenario

#### Container failure

- ALB health checks remove failed task.
- ECS replaces task.
- In-memory cache on failed task is lost, but correctness is unaffected because RDS is source of truth.

#### Database issues (slowdown/outage)

- GET behavior:
  - Cached hot data may still be served while entries remain valid in each instance cache.
  - Cache misses fail when DB unavailable.
- POST/PATCH behavior:
  - Writes fail fast because durable commit requires DB.
  - Idempotency and transaction boundaries still preserve correctness once DB recovers.

#### Partial service failures

- Simulated post-commit response loss remains safe:
  - transaction already committed.
  - retry with same key reconstructs response from idempotency metadata.

## 4. Data, Consistency, and Correctness

### 4.1 Data choices and access patterns

- `orders`: canonical current order state.
- `ledger`: durable accounting-side record per order creation.
- `idempotency_records`: correctness mechanism for retries and exactly-once semantics.

Access patterns:
- Write-heavy path: POST does transactional multi-table write.
- Read-heavy path: GET by `orderId`, now cache-accelerated.

### 4.2 Where eventual consistency appears

Because cache is local to each API instance, there is cross-instance cache divergence for a short interval:
- Instance A may have old cached value while Instance B has newer value.
- TTL bounds staleness window.

### 4.3 How correctness is preserved

- Source of truth remains Postgres.
- Idempotency key + request hash prevents duplicate-but-different writes.
- Atomic transaction prevents partial write anomalies.
- Cache update on status write (`@CachePut`) prevents stale reads on same instance immediately after update.
- TTL ensures stale entries naturally expire even if not actively refreshed.

Net result: system may be eventually consistent for reads across instances, but write correctness and exactly-once creation are preserved.

## 5. Trade-offs

### Trade-off 1: Consistency vs Availability/Latency

- Choice: local in-memory cache with TTL for GET requests.
- Sacrifice: potential short-lived stale reads across instances.
- Benefit: lower latency and reduced DB pressure for hot keys.
- Why: assignment prioritizes scale and performance evolution without infra changes.

### Trade-off 2: Latency vs Durability

- Choice: keep writes synchronous and transactional to Postgres before success response.
- Sacrifice: write latency is higher than async fire-and-forget writes.
- Benefit: stronger durability and correctness guarantees for order creation.
- Why: financial/order workflows require commit-before-ack behavior.

### Trade-off 3: Cost vs Performance

- Choice: in-memory cache inside existing API containers instead of adding Redis.
- Sacrifice: cache is per-instance and non-shared; hit rate lower than centralized cache.
- Benefit: no additional AWS service cost and minimal operational complexity.
- Why: satisfies targeted evolution while respecting no-infra-change constraint.

### Trade-off 4: Simplicity vs Feature Richness

- Choice: simple status-only update endpoint to demonstrate cache correctness on updates.
- Sacrifice: not a full order lifecycle workflow.
- Benefit: clear, testable proof that cache remains correct after mutation.

## 6. Architectural Expansion (Beyond HW3)

### New pattern introduced

Application-level caching layer (Caffeine) integrated into API service logic.

### Problem solved

Repeated GET calls created unnecessary database load and avoidable response latency.

### Why needed

Under higher traffic (10x scenario), read amplification can dominate DB load and raise tail latency. Caching is a direct mitigation for read-heavy access patterns.

### New trade-offs introduced

- Eventual consistency window due to per-instance cache.
- Memory usage in API containers.
- Need explicit cache invalidation/refresh behavior on writes.

## 7. Part B Implementation Summary

### Implemented endpoints

- Cached read: `GET /orders/{orderId}` with `@Cacheable("ordersById")`.
- Update and cache refresh: `PATCH /orders/{orderId}/status` with `@CachePut("ordersById")`.

### Cache configuration

- Provider: Caffeine (in-memory).
- Cache name: `ordersById`.
- TTL: 60 seconds.
- Max size: 10,000 entries.

### Why this is correct

- Reads always derive from DB on cache miss.
- Updates write to DB and refresh cache entry in same service path.
- Idempotent order creation logic remains unchanged and continues to enforce exactly-once behavior.

## 8. Required Scenarios

### 8.1 Scaling Scenario (10x traffic)

- Scales: ALB + ECS tasks horizontally.
- Bottleneck: RDS writes and cache-miss reads.
- Mitigation: cache absorbs repeated GET load.

### 8.2 Failure Scenario (component failure)

- If API task fails: ALB routes around failure, ECS replaces task.
- If DB fails: writes fail, some reads still served from warm cache until expiry.
- Recovery: once DB restored, cache repopulates naturally on misses.

### 8.3 Consistency Scenario (stale read)

- Happens when one instance has stale cached value while another already updated DB.
- Correctness maintained by:
  - DB as source of truth.
  - write-through refresh on update path.
  - bounded TTL staleness.

### 8.4 Extension Scenario (caching demo)

- First GET for an order -> DB-backed cache miss.
- Repeated GET for same order -> faster cache hits.
- PATCH status -> immediate updated response.
- Next GET returns updated value due to cache refresh.

## 9. Demo Video Script Outline (5 to 7 min)

1. Brief architecture walkthrough using the diagram.
2. Show POST idempotent creation still works.
3. Show first GET and repeated GET latency difference.
4. Show PATCH status update.
5. Show GET returns updated status (cache correctness after updates).
6. Briefly explain 10x scaling and failure behavior.
7. Conclude with trade-offs and why caching was selected.
