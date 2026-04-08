package com.orderapi.controller;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.orderapi.dto.CreateOrderRequest;
import com.orderapi.dto.CreateOrderResponse;
import com.orderapi.dto.OrderDetailsResponse;
import com.orderapi.dto.UpdateOrderStatusRequest;
import com.orderapi.service.OrderService;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.io.IOException;

@RestController
@RequestMapping("/orders")
public class OrderController {

    private final OrderService orderService;
    private final ObjectMapper objectMapper;

    public OrderController(OrderService orderService, ObjectMapper objectMapper) {
        this.orderService = orderService;
        this.objectMapper = objectMapper;
    }

    /**
     * POST /orders
     *
     * Required headers:
     *   Content-Type: application/json
     *   Idempotency-Key: <unique key>
     *
     * Optional debug header:
     *   X-Debug-Fail-After-Commit: true  -> commits to DB but returns 500 (simulates lost response)
     */
    @PostMapping(consumes = "application/json", produces = "application/json")
    public ResponseEntity<CreateOrderResponse> createOrder(
            @RequestHeader(value = "Idempotency-Key", required = false) String idempotencyKey,
            @RequestHeader(value = "X-Debug-Fail-After-Commit", defaultValue = "false") boolean failAfterCommit,
            HttpServletRequest httpRequest,
            @RequestBody byte[] rawBody) throws IOException {

        if (idempotencyKey == null || idempotencyKey.isBlank()) {
            return ResponseEntity.status(HttpStatus.BAD_REQUEST)
                    .body(null);
        }

        CreateOrderRequest request = objectMapper.readValue(rawBody, CreateOrderRequest.class);

        CreateOrderResponse response = orderService.createOrder(
                idempotencyKey, rawBody, request, failAfterCommit);

        return ResponseEntity.status(HttpStatus.CREATED).body(response);
    }

    /** GET /orders/{order_id} */
    @GetMapping(value = "/{orderId}", produces = "application/json")
    public ResponseEntity<OrderDetailsResponse> getOrder(@PathVariable String orderId) {
        OrderDetailsResponse response = orderService.getOrder(orderId);
        return ResponseEntity.ok(response);
    }

    /** PATCH /orders/{orderId}/status */
    @PatchMapping(value = "/{orderId}/status", consumes = "application/json", produces = "application/json")
    public ResponseEntity<OrderDetailsResponse> updateOrderStatus(
            @PathVariable String orderId,
            @RequestBody UpdateOrderStatusRequest request) {
        OrderDetailsResponse response = orderService.updateOrderStatus(orderId, request.getStatus());
        return ResponseEntity.ok(response);
    }
}
