package com.upiswitch.core.payment.exception;

import lombok.Getter;

@Getter
public class IdempotencyConflictException extends RuntimeException {

    private final String txnId;

    public IdempotencyConflictException(String txnId, String message) {
        super(message);
        this.txnId = txnId;
    }
}
