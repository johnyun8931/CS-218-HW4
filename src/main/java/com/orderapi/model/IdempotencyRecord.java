package com.orderapi.model;

import jakarta.persistence.*;
import java.time.Instant;

/**
 * Persists idempotency state for write operations.
 *
 * Lifecycle:
 *  1. Row inserted (with orderId populated) inside the same DB transaction as the order+ledger writes.
 *     responseBody / httpStatusCode are NULL until we successfully build the response.
 *  2. After the response is ready, responseBody + httpStatusCode are updated.
 *
 * On retry:
 *  - If responseBody is NOT null  → return the stored response as-is.
 *  - If responseBody IS null but orderId IS NOT null  → the commit succeeded but the
 *    response was never sent (simulated failure). Reconstruct a 201 response from orderId.
 */
@Entity
@Table(name = "idempotency_records")
public class IdempotencyRecord {

    @Id
    @Column(name = "idempotency_key", nullable = false, unique = true, length = 128)
    private String idempotencyKey;

    /** SHA-256 hash of the request body to detect payload mismatches. */
    @Column(name = "request_hash", nullable = false, length = 128)
    private String requestHash;

    /** Set at commit time. */
    @Column(name = "order_id", length = 36)
    private String orderId;

    /** Null if the response was never sent (e.g. simulated failure). */
    @Column(name = "response_body", columnDefinition = "TEXT")
    private String responseBody;

    @Column(name = "http_status_code")
    private Integer httpStatusCode;

    @Column(name = "created_at", nullable = false)
    private Instant createdAt;

    public IdempotencyRecord() {}

    public IdempotencyRecord(String idempotencyKey, String requestHash, String orderId, Instant createdAt) {
        this.idempotencyKey = idempotencyKey;
        this.requestHash = requestHash;
        this.orderId = orderId;
        this.createdAt = createdAt;
    }

    public String getIdempotencyKey() { return idempotencyKey; }
    public void setIdempotencyKey(String idempotencyKey) { this.idempotencyKey = idempotencyKey; }

    public String getRequestHash() { return requestHash; }
    public void setRequestHash(String requestHash) { this.requestHash = requestHash; }

    public String getOrderId() { return orderId; }
    public void setOrderId(String orderId) { this.orderId = orderId; }

    public String getResponseBody() { return responseBody; }
    public void setResponseBody(String responseBody) { this.responseBody = responseBody; }

    public Integer getHttpStatusCode() { return httpStatusCode; }
    public void setHttpStatusCode(Integer httpStatusCode) { this.httpStatusCode = httpStatusCode; }

    public Instant getCreatedAt() { return createdAt; }
    public void setCreatedAt(Instant createdAt) { this.createdAt = createdAt; }
}
