package com.upiswitch.core.payment.service;

import com.upiswitch.contracts.dto.payment.PaymentResponse;

public record OrchestrationResult(
                PaymentResponse response,
                boolean idempotentReplay) {
}
