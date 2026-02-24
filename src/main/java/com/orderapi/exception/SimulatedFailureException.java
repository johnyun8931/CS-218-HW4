package com.orderapi.exception;

/**
 * Thrown intentionally after a successful DB commit to simulate a "lost response" scenario.
 * Maps to HTTP 500.
 */
public class SimulatedFailureException extends RuntimeException {
    public SimulatedFailureException(String message) {
        super(message);
    }
}
