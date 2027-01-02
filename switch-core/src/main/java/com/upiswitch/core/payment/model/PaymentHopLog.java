package com.upiswitch.core.payment.model;

import com.upiswitch.contracts.enums.HopOutcome;
import com.upiswitch.contracts.enums.HopType;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Index;
import jakarta.persistence.Table;
import lombok.AccessLevel;
import lombok.Getter;
import lombok.NoArgsConstructor;

import java.time.Instant;

@Entity
@Table(name = "payment_hop_logs", indexes = @Index(name = "idx_payment_hop_logs_txn_id", columnList = "txn_id"))
@Getter
@NoArgsConstructor(access = AccessLevel.PROTECTED)
public class PaymentHopLog {

    public static final int MAX_TARGET_PARTICIPANT_LENGTH = 64;
    public static final int MAX_TARGET_URL_LENGTH = 512;
    public static final int MAX_RESPONSE_CODE_LENGTH = 8;

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "txn_id", length = 64, nullable = false)
    private String txnId;

    @Enumerated(EnumType.STRING)
    @Column(name = "hop", length = 32, nullable = false, columnDefinition = "VARCHAR(32)")
    private HopType hop;

    @Column(name = "target_participant", length = MAX_TARGET_PARTICIPANT_LENGTH, nullable = false)
    private String targetParticipant;

    @Column(name = "target_url", length = MAX_TARGET_URL_LENGTH, nullable = false)
    private String targetUrl;

    @Column(name = "http_status")
    private Integer httpStatus;

    @Enumerated(EnumType.STRING)
    @Column(name = "outcome", length = 16, nullable = false)
    private HopOutcome outcome;

    @Column(name = "response_code", length = MAX_RESPONSE_CODE_LENGTH)
    private String responseCode;

    @Column(name = "latency_ms", nullable = false)
    private long latencyMs;

    @Column(name = "created_at", nullable = false)
    private Instant createdAt;

    public PaymentHopLog(
            String txnId,
            HopType hop,
            String targetParticipant,
            String targetUrl,
            Integer httpStatus,
            HopOutcome outcome,
            String responseCode,
            long latencyMs,
            Instant createdAt) {
        this.txnId = txnId;
        this.hop = hop;
        this.targetParticipant = targetParticipant;
        this.targetUrl = targetUrl;
        this.httpStatus = httpStatus;
        this.outcome = outcome;
        this.responseCode = responseCode;
        this.latencyMs = latencyMs;
        this.createdAt = createdAt;
    }
}
