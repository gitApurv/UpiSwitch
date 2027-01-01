package com.upiswitch.contracts.support;

import com.upiswitch.contracts.enums.DetailedState;
import com.upiswitch.contracts.enums.PaymentStatus;
import org.springframework.http.HttpStatus;

import java.util.Objects;

public final class PaymentStatusMapper {

    private PaymentStatusMapper() {
    }

    public static PaymentStatus toPaymentStatus(DetailedState state) {
        Objects.requireNonNull(state, "state must not be null");
        return switch (state) {
            case COMPLETED -> PaymentStatus.COMPLETED;
            case ROUTING_FAILED, VPA_FAILED, REJECTED, DEBIT_FAILED, REVERSED -> PaymentStatus.FAILED;
            case INITIATED, DEBIT_PENDING, DEBIT_UNKNOWN, DEBITED, CREDIT_PENDING,
                    CREDIT_UNKNOWN, CREDIT_FAILED, REVERSAL_PENDING, REVERSAL_UNKNOWN,
                    REVERSAL_FAILED ->
                PaymentStatus.PENDING;
        };
    }

    public static HttpStatus toHttpStatus(DetailedState state) {
        Objects.requireNonNull(state, "state must not be null");
        return switch (state) {
            case COMPLETED, DEBIT_FAILED, REVERSED -> HttpStatus.OK;
            case ROUTING_FAILED, VPA_FAILED, REJECTED -> HttpStatus.UNPROCESSABLE_CONTENT;
            case INITIATED, DEBIT_PENDING, DEBIT_UNKNOWN, DEBITED, CREDIT_PENDING,
                    CREDIT_UNKNOWN, CREDIT_FAILED, REVERSAL_PENDING, REVERSAL_UNKNOWN,
                    REVERSAL_FAILED ->
                HttpStatus.ACCEPTED;
        };
    }

    public static boolean isInFlight(DetailedState state) {
        Objects.requireNonNull(state, "state must not be null");
        return switch (state) {
            case INITIATED, DEBIT_PENDING, DEBIT_UNKNOWN, DEBITED, CREDIT_PENDING,
                    CREDIT_UNKNOWN, CREDIT_FAILED, REVERSAL_PENDING, REVERSAL_UNKNOWN ->
                true;
            case COMPLETED, ROUTING_FAILED, VPA_FAILED, REJECTED,
                    DEBIT_FAILED, REVERSED, REVERSAL_FAILED ->
                false;
        };
    }
}
