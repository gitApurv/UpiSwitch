package com.upiswitch.core.payment.exception;

import lombok.Getter;

@Getter
public class InvalidPaymentRequestException extends RuntimeException {

    private final String txnId;

    public InvalidPaymentRequestException(String txnId, String message) {
        super(message);
        this.txnId = txnId;
    }
}
