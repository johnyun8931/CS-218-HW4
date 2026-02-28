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
 * Handles atomic writes for order, ledger, and idempotency record in a single transaction.
 *
 * Extracted into its own @Service to avoid Spring @Transactional self-invocation issues.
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
     * Atomically saves the order, ledger entry, and idempotency record.
     * The idempotency record is saved with responseBody=null until the response is built.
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

        // Idempotency record — responseBody is null until response is successfully sent
        IdempotencyRecord record = new IdempotencyRecord(idempotencyKey, requestHash, orderId, now);
        idempotencyRepository.save(record);
    }

    // Update the idempotency record with the serialized response
    @Transactional
    public void updateIdempotencyResponse(IdempotencyRecord record) {
        idempotencyRepository.save(record);
    }
}
