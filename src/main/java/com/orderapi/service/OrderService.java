package com.orderapi.service;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.orderapi.dto.CreateOrderRequest;
import com.orderapi.dto.CreateOrderResponse;
import com.orderapi.dto.OrderDetailsResponse;
import com.orderapi.exception.ConflictException;
import com.orderapi.exception.OrderNotFoundException;
import com.orderapi.exception.SimulatedFailureException;
import com.orderapi.model.IdempotencyRecord;
import com.orderapi.model.Order;
import com.orderapi.repository.IdempotencyRecordRepository;
import com.orderapi.repository.OrderRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.cache.annotation.CachePut;
import org.springframework.cache.annotation.Cacheable;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Instant;
import java.util.HexFormat;
import java.util.Optional;
import java.util.UUID;

@Service
public class OrderService {

    private static final Logger log = LoggerFactory.getLogger(OrderService.class);

    private final OrderRepository orderRepository;
    private final IdempotencyRecordRepository idempotencyRepository;
    private final OrderPersistenceService persistenceService;
    private final ObjectMapper objectMapper;

    public OrderService(OrderRepository orderRepository,
                        IdempotencyRecordRepository idempotencyRepository,
                        OrderPersistenceService persistenceService,
                        ObjectMapper objectMapper) {
        this.orderRepository = orderRepository;
        this.idempotencyRepository = idempotencyRepository;
        this.persistenceService = persistenceService;
        this.objectMapper = objectMapper;
    }

    // Create order with idempotency support
    public CreateOrderResponse createOrder(String idempotencyKey,
                                           byte[] rawBody,
                                           CreateOrderRequest request,
                                           boolean failAfterCommit) {

        String requestHash = sha256Hex(rawBody);

        // Check for existing idempotency record
        Optional<IdempotencyRecord> existing = idempotencyRepository.findByIdempotencyKey(idempotencyKey);

        if (existing.isPresent()) {
            IdempotencyRecord record = existing.get();

            // Hash mismatch → different payload with same key → 409 Conflict
            if (!record.getRequestHash().equals(requestHash)) {
                log.warn("event=idempotency_conflict key={} stored_hash={} incoming_hash={}",
                        idempotencyKey, record.getRequestHash(), requestHash);
                throw new ConflictException(
                        "Idempotency key '" + idempotencyKey + "' was already used with a different request payload.");
            }

            // Hash matches — check for cached response
            if (record.getResponseBody() != null) {
                // Return cached response
                log.info("event=idempotency_cache_hit key={} order_id={}", idempotencyKey, record.getOrderId());
                try {
                    return objectMapper.readValue(record.getResponseBody(), CreateOrderResponse.class);
                } catch (JsonProcessingException e) {
                    log.error("event=idempotency_deserialization_error key={}", idempotencyKey, e);
                    // Fall through and reconstruct
                }
            }

            // Response body is null — commit happened but response was lost, reconstruct it
            log.info("event=idempotency_reconstruct key={} order_id={}", idempotencyKey, record.getOrderId());
            CreateOrderResponse reconstructed = new CreateOrderResponse(record.getOrderId(), "created");

            // Cache reconstructed response for future retries
            updateAndCacheResponse(record, reconstructed);

            return reconstructed;
        }

        // No existing record — create new order
        validateRequest(request);

        String orderId = UUID.randomUUID().toString();
        Instant now = Instant.now();

        // Commit order, ledger, and idempotency record atomically
        persistenceService.commitOrderTransaction(idempotencyKey, requestHash, orderId, request, now);

        log.info("event=order_committed order_id={} customer_id={} item_id={} quantity={}",
                orderId, request.getCustomerId(), request.getItemId(), request.getQuantity());

        // Simulate lost response after commit
        if (failAfterCommit) {
            log.warn("event=simulated_failure_after_commit order_id={} idempotency_key={}", orderId, idempotencyKey);
            throw new SimulatedFailureException(
                    "Simulated failure: order committed but response intentionally dropped.");
        }

        // Build and cache the response
        CreateOrderResponse response = new CreateOrderResponse(orderId, "created");
        IdempotencyRecord savedRecord = idempotencyRepository.findByIdempotencyKey(idempotencyKey)
                .orElseThrow(() -> new IllegalStateException("Idempotency record disappeared after commit"));
        updateAndCacheResponse(savedRecord, response);

        log.info("event=order_response_sent order_id={}", orderId);
        return response;
    }

    // Get order by ID
    @Cacheable(value = "ordersById", key = "#orderId")
    public OrderDetailsResponse getOrder(String orderId) {
        log.info("event=order_cache_miss_load order_id={}", orderId);
        Order order = orderRepository.findByOrderId(orderId)
                .orElseThrow(() -> new OrderNotFoundException("Order not found: " + orderId));

        log.info("event=order_retrieved order_id={}", orderId);
        return new OrderDetailsResponse(
                order.getOrderId(),
                order.getCustomerId(),
                order.getItemId(),
                order.getQuantity(),
                order.getStatus(),
                order.getCreatedAt()
        );
    }

    // Update order status and refresh the cached response for this order ID
    @Transactional
    @CachePut(value = "ordersById", key = "#orderId")
    public OrderDetailsResponse updateOrderStatus(String orderId, String newStatus) {
        if (newStatus == null || newStatus.isBlank()) {
            throw new IllegalArgumentException("status is required");
        }

        Order order = orderRepository.findByOrderId(orderId)
                .orElseThrow(() -> new OrderNotFoundException("Order not found: " + orderId));

        order.setStatus(newStatus.trim());
        Order saved = orderRepository.save(order);

        log.info("event=order_status_updated order_id={} status={}", orderId, saved.getStatus());
        return new OrderDetailsResponse(
                saved.getOrderId(),
                saved.getCustomerId(),
                saved.getItemId(),
                saved.getQuantity(),
                saved.getStatus(),
                saved.getCreatedAt()
        );
    }

    // Serialize and save the response on the idempotency record
    private void updateAndCacheResponse(IdempotencyRecord record, CreateOrderResponse response) {
        try {
            record.setResponseBody(objectMapper.writeValueAsString(response));
            record.setHttpStatusCode(201);
            persistenceService.updateIdempotencyResponse(record);
        } catch (JsonProcessingException e) {
            log.error("event=response_serialization_error key={}", record.getIdempotencyKey(), e);
        }
    }

    private void validateRequest(CreateOrderRequest req) {
        if (req.getCustomerId() == null || req.getCustomerId().isBlank()) {
            throw new IllegalArgumentException("customer_id is required");
        }
        if (req.getItemId() == null || req.getItemId().isBlank()) {
            throw new IllegalArgumentException("item_id is required");
        }
        if (req.getQuantity() <= 0) {
            throw new IllegalArgumentException("quantity must be greater than 0");
        }
    }

    private static String sha256Hex(byte[] data) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            byte[] hash = digest.digest(data);
            return HexFormat.of().formatHex(hash);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 not available", e);
        }
    }
}
