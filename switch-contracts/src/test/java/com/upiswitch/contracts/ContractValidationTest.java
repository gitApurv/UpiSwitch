package com.upiswitch.contracts;

import com.upiswitch.contracts.dto.cbs.CbsTxnStatusRequest;
import com.upiswitch.contracts.dto.payment.PayerDetails;
import com.upiswitch.contracts.dto.payment.PaymentRequest;
import com.upiswitch.contracts.enums.CbsTxnOperation;
import com.upiswitch.contracts.enums.HopType;
import jakarta.validation.ConstraintViolation;
import jakarta.validation.Validation;
import jakarta.validation.Validator;
import jakarta.validation.ValidatorFactory;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;

class ContractValidationTest {

    private static Validator validator;

    @BeforeAll
    static void setUpValidator() {
        try (ValidatorFactory factory = Validation.buildDefaultValidatorFactory()) {
            validator = factory.getValidator();
        }
    }

    private PaymentRequest validRequest() {
        return new PaymentRequest(
                "TXN-0001",
                new PayerDetails("alice@alpha", "1000000001", "HDFC0001234", "Alice Sharma"),
                "bob@beta",
                10_000L,
                "INR",
                "Lunch split",
                Instant.parse("2026-12-28T10:00:00Z")
        );
    }

    @Test
    void acceptsValidPaymentRequest() {
        Set<ConstraintViolation<PaymentRequest>> violations = validator.validate(validRequest());
        assertThat(violations).isEmpty();
    }

    @Test
    void rejectsZeroAmount() {
        PaymentRequest req = new PaymentRequest(
                "TXN-0002",
                validRequest().payer(),
                "bob@beta",
                0L,
                "INR",
                null,
                Instant.now()
        );
        assertThat(validator.validate(req))
                .extracting(v -> v.getPropertyPath().toString())
                .contains("amountPaise");
    }

    @Test
    void rejectsNonInrCurrency() {
        PaymentRequest req = new PaymentRequest(
                "TXN-0003",
                validRequest().payer(),
                "bob@beta",
                500L,
                "USD",
                null,
                Instant.now()
        );
        assertThat(validator.validate(req))
                .extracting(v -> v.getPropertyPath().toString())
                .contains("currency");
    }

    @Test
    void rejectsInvalidPayeeVpa() {
        PaymentRequest req = new PaymentRequest(
                "TXN-0004",
                validRequest().payer(),
                "bob-no-at-symbol",
                500L,
                "INR",
                null,
                Instant.now()
        );
        assertThat(validator.validate(req))
                .extracting(v -> v.getPropertyPath().toString())
                .contains("payeeVpa");
    }

    @Test
    void rejectsInvalidIfsc() {
        PayerDetails badPayer = new PayerDetails("alice@alpha", "1000000001", "HDFC123", "Alice");
        PaymentRequest req = new PaymentRequest(
                "TXN-0005",
                badPayer,
                "bob@beta",
                500L,
                "INR",
                null,
                Instant.now()
        );
        assertThat(validator.validate(req))
                .extracting(v -> v.getPropertyPath().toString())
                .contains("payer.ifsc");
    }

    @Test
    void rejectsBlankTxnIdAndOverlongTxnId() {
        PaymentRequest blank = new PaymentRequest(
                "   ",
                validRequest().payer(),
                "bob@beta",
                500L,
                "INR",
                null,
                Instant.now()
        );
        assertThat(validator.validate(blank))
                .extracting(v -> v.getPropertyPath().toString())
                .contains("txnId");

        PaymentRequest tooLong = new PaymentRequest(
                "X".repeat(65),
                validRequest().payer(),
                "bob@beta",
                500L,
                "INR",
                null,
                Instant.now()
        );
        assertThat(validator.validate(tooLong))
                .extracting(v -> v.getPropertyPath().toString())
                .contains("txnId");
    }

    @Test
    void rejectsInvalidPayerVpa() {
        PayerDetails badPayer = new PayerDetails("badvpa", "1000000001", "HDFC0001234", "Alice");
        PaymentRequest req = new PaymentRequest(
                "TXN-0006",
                badPayer,
                "bob@beta",
                500L,
                "INR",
                null,
                Instant.now()
        );
        assertThat(validator.validate(req))
                .extracting(v -> v.getPropertyPath().toString())
                .contains("payer.vpa");
    }

    @Test
    void validatesCbsTxnStatusRequest() {
        CbsTxnStatusRequest valid = new CbsTxnStatusRequest("TXN-1", "636210000001", CbsTxnOperation.CREDIT);
        assertThat(validator.validate(valid)).isEmpty();
        assertThat(HopType.CBS_STATUS_CHECK).isNotNull();

        CbsTxnStatusRequest invalid = new CbsTxnStatusRequest(" ", "", null);
        assertThat(validator.validate(invalid))
                .extracting(v -> v.getPropertyPath().toString())
                .contains("txnId", "rrn", "operation");
    }
}
