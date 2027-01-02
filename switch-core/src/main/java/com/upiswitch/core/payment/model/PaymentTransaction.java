package com.upiswitch.core.payment.model;

import com.upiswitch.contracts.enums.DetailedState;
import com.upiswitch.contracts.enums.PaymentStatus;
import com.upiswitch.contracts.enums.ReversalStatus;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Id;
import jakarta.persistence.Index;
import jakarta.persistence.Table;
import jakarta.persistence.Version;
import lombok.AccessLevel;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

import java.time.Instant;

@Entity
@Table(name = "payment_transactions", indexes = {
        @Index(name = "idx_payment_txn_reversal_retry", columnList = "detailed_state, next_reversal_retry_at"),
        @Index(name = "idx_payment_txn_status_check", columnList = "detailed_state, next_status_check_at")
})
@Getter
@Setter
@NoArgsConstructor
public class PaymentTransaction {

        public static final int MAX_VPA_LENGTH = 321;
        public static final int MAX_ACCOUNT_NUMBER_LENGTH = 64;
        public static final int MAX_HOLDER_NAME_LENGTH = 128;
        public static final int MAX_RESPONSE_CODE_LENGTH = 8;
        public static final int MAX_RESPONSE_MESSAGE_LENGTH = 255;
        public static final int MAX_CBS_REF_ID_LENGTH = 64;
        public static final int MAX_REVERSAL_REASON_LENGTH = 255;

        @Id
        @Column(name = "txn_id", length = 64, nullable = false)
        private String txnId;

        @Column(name = "rrn", length = 12, nullable = false, unique = true)
        private String rrn;

        @Column(name = "payer_vpa", length = MAX_VPA_LENGTH, nullable = false)
        private String payerVpa;

        @Column(name = "payer_account_number", length = MAX_ACCOUNT_NUMBER_LENGTH, nullable = false)
        private String payerAccountNumber;

        @Column(name = "payer_ifsc", length = 11, nullable = false)
        private String payerIfsc;

        @Column(name = "payer_name", length = MAX_HOLDER_NAME_LENGTH, nullable = false)
        private String payerName;

        @Column(name = "payee_vpa", length = MAX_VPA_LENGTH, nullable = false)
        private String payeeVpa;

        @Column(name = "payee_account_number", length = MAX_ACCOUNT_NUMBER_LENGTH)
        private String payeeAccountNumber;

        @Column(name = "payee_ifsc", length = 11)
        private String payeeIfsc;

        @Column(name = "payee_name", length = MAX_HOLDER_NAME_LENGTH)
        private String payeeName;

        @Column(name = "amount_paise", nullable = false)
        private long amountPaise;

        @Column(name = "currency", length = 3, nullable = false)
        private String currency;

        @Column(name = "note", length = 100)
        private String note;

        @Enumerated(EnumType.STRING)
        @Column(name = "status", length = 16, nullable = false)
        private PaymentStatus status;

        @Enumerated(EnumType.STRING)
        @Column(name = "detailed_state", length = 32, nullable = false)
        private DetailedState detailedState;

        @Column(name = "response_code", length = MAX_RESPONSE_CODE_LENGTH)
        private String responseCode;

        @Column(name = "response_message", length = MAX_RESPONSE_MESSAGE_LENGTH)
        private String responseMessage;

        @Column(name = "debit_cbs_ref_id", length = MAX_CBS_REF_ID_LENGTH)
        private String debitCbsRefId;

        @Column(name = "credit_cbs_ref_id", length = MAX_CBS_REF_ID_LENGTH)
        private String creditCbsRefId;

        @Column(name = "reversal_cbs_ref_id", length = MAX_CBS_REF_ID_LENGTH)
        private String reversalCbsRefId;

        @Enumerated(EnumType.STRING)
        @Column(name = "reversal_status", length = 16, nullable = false)
        private ReversalStatus reversalStatus;

        @Column(name = "reversal_reason", length = MAX_REVERSAL_REASON_LENGTH)
        private String reversalReason;

        @Column(name = "reversal_attempts", nullable = false)
        private int reversalAttempts;

        @Column(name = "reversal_status_check_started_at")
        private Instant reversalStatusCheckStartedAt;

        @Column(name = "next_reversal_retry_at")
        private Instant nextReversalRetryAt;

        @Column(name = "status_check_attempts", nullable = false, columnDefinition = "integer default 0")
        private int statusCheckAttempts;

        @Column(name = "status_check_started_at")
        private Instant statusCheckStartedAt;

        @Column(name = "next_status_check_at")
        private Instant nextStatusCheckAt;

        @Column(name = "created_at", nullable = false)
        private Instant createdAt;

        @Column(name = "updated_at", nullable = false)
        private Instant updatedAt;

        @Version
        @Setter(AccessLevel.NONE)
        @Column(name = "version", nullable = false)
        private Long version;
}
