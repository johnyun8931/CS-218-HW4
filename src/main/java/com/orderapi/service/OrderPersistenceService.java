package com.orderapi.service;

import com.orderapi.dto.CreateOrderRequest;
import com.orderapi.model.IdempotencyRecord;
import com.orderapi.model.LedgerEntry;
import com.orderapi.model.Order;
import com.orderapi.repository.IdempotencyRecordRepository;
import com.orderapi.repository.LedgerRepository;
import com.orderapi.repository.OrderRepository;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;

/**
 * Handles the atomic write of order + ledger + idempotency_record in a single transaction.
 *
 * Extracted into its own @Service so that Spring's @Transactional proxy is properly applied.
 * Calling @Transactional methods on "this" from within the same class bypasses the proxy
 * (self-invocation), so this class is injected into OrderService to avoid that pitfall.
 */
@Service
public class OrderPersistenceService {

    private final OrderRepository orderRepository;
    private final LedgerRepository ledgerRepository;
    private final IdempotencyRecordRepository idempotencyRepository;

    public OrderPersistenceService(OrderRepository orderRepository,
                                   LedgerRepository ledgerRepository,
                                   IdempotencyRecordRepository idempotencyRepository) {
        this.orderRepository = orderRepository;
        this.ledgerRepository = ledgerRepository;
        this.idempotencyRepository = idempotencyRepository;
    }

    /**
     * Atomically commits:
     *  1. The order record
     *  2. The ledger entry (customer charge)
     *  3. An idempotency_record skeleton (responseBody = null)
     *
     * The idempotency record has responseBody=null intentionally; it is updated by
     * OrderService after the response is successfully constructed.
     */
    @Transactional
    public void commitOrderTransaction(String idempotencyKey, String requestHash,
                                       String orderId, CreateOrderRequest request, Instant now) {

        Order order = new Order(orderId, request.getCustomerId(), request.getItemId(),
                request.getQuantity(), "created", now);
        orderRepository.save(order);

        LedgerEntry ledger = new LedgerEntry(
                orderId,
                request.getCustomerId(),
                request.getItemId(),
                request.getQuantity(),
                "charge for order " + orderId,
                now
        );
        ledgerRepository.save(ledger);

        // Idempotency record — responseBody stays null until response is sent
        IdempotencyRecord record = new IdempotencyRecord(idempotencyKey, requestHash, orderId, now);
        idempotencyRepository.save(record);
    }

    /**
     * Persists the serialised response body onto an existing idempotency record.
     * Called after a successful response is constructed so future retries are served from cache.
     */
    @Transactional
    public void updateIdempotencyResponse(IdempotencyRecord record) {
        idempotencyRepository.save(record);
    }
}
