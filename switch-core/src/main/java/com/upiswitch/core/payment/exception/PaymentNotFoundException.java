package com.upiswitch.core.payment.exception;

import lombok.Getter;

@Getter
public class PaymentNotFoundException extends RuntimeException {

    private final String txnId;

    public PaymentNotFoundException(String txnId) {
        super("Transaction not found: " + txnId);
        this.txnId = txnId;
    }
}
