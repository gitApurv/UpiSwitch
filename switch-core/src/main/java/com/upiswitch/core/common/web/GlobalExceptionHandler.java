package com.upiswitch.core.common.web;

import com.upiswitch.contracts.dto.common.ErrorResponse;
import com.upiswitch.contracts.enums.ResponseCode;
import com.upiswitch.core.payment.exception.IdempotencyConflictException;
import com.upiswitch.core.payment.exception.InvalidPaymentRequestException;
import com.upiswitch.core.payment.exception.PaymentNotFoundException;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;

import java.time.Instant;
import java.util.stream.Collectors;

@RestControllerAdvice
@Slf4j
public class GlobalExceptionHandler {

    @ExceptionHandler(MethodArgumentNotValidException.class)
    public ResponseEntity<ErrorResponse> handleValidation(MethodArgumentNotValidException ex) {
        String message = ex.getBindingResult().getFieldErrors().stream()
                .map(err -> err.getField() + ": " + err.getDefaultMessage())
                .collect(Collectors.joining("; "));
        return build(HttpStatus.BAD_REQUEST, null, ResponseCode.INVALID_REQUEST.getCode(), message);
    }

    @ExceptionHandler(HttpMessageNotReadableException.class)
    public ResponseEntity<ErrorResponse> handleUnreadable(HttpMessageNotReadableException ex) {
        return build(HttpStatus.BAD_REQUEST, null,
                ResponseCode.INVALID_REQUEST.getCode(), "Malformed request body");
    }

    @ExceptionHandler(MethodArgumentTypeMismatchException.class)
    public ResponseEntity<ErrorResponse> handleTypeMismatch(MethodArgumentTypeMismatchException ex) {
        return build(HttpStatus.BAD_REQUEST, null,
                ResponseCode.INVALID_REQUEST.getCode(), "Invalid parameter '" + ex.getName() + "'");
    }

    @ExceptionHandler(InvalidPaymentRequestException.class)
    public ResponseEntity<ErrorResponse> handleInvalidPayment(InvalidPaymentRequestException ex) {
        return build(HttpStatus.BAD_REQUEST, ex.getTxnId(),
                ResponseCode.INVALID_REQUEST.getCode(), ex.getMessage());
    }

    @ExceptionHandler(PaymentNotFoundException.class)
    public ResponseEntity<ErrorResponse> handleNotFound(PaymentNotFoundException ex) {
        return build(HttpStatus.NOT_FOUND, ex.getTxnId(),
                ResponseCode.TXN_NOT_FOUND.getCode(), ex.getMessage());
    }

    @ExceptionHandler(IdempotencyConflictException.class)
    public ResponseEntity<ErrorResponse> handleConflict(IdempotencyConflictException ex) {
        return build(HttpStatus.CONFLICT, ex.getTxnId(),
                ResponseCode.IDEMPOTENCY_CONFLICT.getCode(), ex.getMessage());
    }

    @ExceptionHandler(Exception.class)
    public ResponseEntity<ErrorResponse> handleUnexpected(Exception ex) {
        log.error("Unhandled exception in switch-core", ex);
        return build(HttpStatus.INTERNAL_SERVER_ERROR, null,
                ResponseCode.DOWNSTREAM_TIMEOUT.getCode(), "Internal switch error");
    }

    private static ResponseEntity<ErrorResponse> build(
            HttpStatus status,
            String txnId,
            String responseCode,
            String message) {
        return ResponseEntity.status(status)
                .body(new ErrorResponse(txnId, responseCode, message, Instant.now()));
    }
}
