package com.upiswitch.core.dashboard;

import com.upiswitch.contracts.enums.PaymentStatus;
import com.upiswitch.core.dashboard.dto.DashboardSummary;
import com.upiswitch.core.dashboard.dto.DashboardTransactionsResponse;
import com.upiswitch.core.dashboard.dto.HopLogDto;
import com.upiswitch.core.dashboard.dto.TransactionDetailDto;
import com.upiswitch.core.dashboard.dto.TransactionSummaryDto;
import com.upiswitch.core.payment.exception.PaymentNotFoundException;
import com.upiswitch.core.payment.model.PaymentHopLog;
import com.upiswitch.core.payment.model.PaymentTransaction;
import com.upiswitch.core.payment.repository.PaymentHopLogRepository;
import com.upiswitch.core.payment.repository.PaymentTransactionRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.data.domain.PageRequest;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;
import java.util.Locale;

@Service
@RequiredArgsConstructor
@Transactional(readOnly = true)
public class DashboardService {

    static final int MIN_LIMIT = 1;
    static final int MAX_LIMIT = 200;

    private final PaymentTransactionRepository transactionRepository;
    private final PaymentHopLogRepository hopLogRepository;

    public DashboardTransactionsResponse listTransactions(PaymentStatus status, String query, int limit) {
        int clampedLimit = Math.clamp(limit, MIN_LIMIT, MAX_LIMIT);
        String pattern = toContainsPattern(query);

        DashboardSummary summary = new DashboardSummary(
                transactionRepository.count(),
                transactionRepository.countByStatus(PaymentStatus.COMPLETED),
                transactionRepository.countByStatus(PaymentStatus.PENDING),
                transactionRepository.countByStatus(PaymentStatus.FAILED));

        List<TransactionSummaryDto> transactions = transactionRepository
                .searchDashboardTransactions(status, pattern, PageRequest.of(0, clampedLimit))
                .stream()
                .map(DashboardService::toSummaryDto)
                .toList();

        return new DashboardTransactionsResponse(summary, transactions);
    }

    public TransactionDetailDto getTransactionDetail(String txnId) {
        String normalized = txnId == null ? "" : txnId.trim();
        if (normalized.isEmpty()) {
            throw new PaymentNotFoundException(normalized);
        }

        PaymentTransaction txn = transactionRepository.findById(normalized)
                .orElseThrow(() -> new PaymentNotFoundException(normalized));

        List<HopLogDto> hops = hopLogRepository.findByTxnIdOrderByIdAsc(txn.getTxnId())
                .stream()
                .map(DashboardService::toHopLogDto)
                .toList();

        return toDetailDto(txn, hops);
    }

    private static String toContainsPattern(String query) {
        if (query == null) {
            return null;
        }
        String trimmed = query.trim();
        if (trimmed.isEmpty()) {
            return null;
        }
        String escaped = trimmed
                .toLowerCase(Locale.ROOT)
                .replace("\\", "\\\\")
                .replace("%", "\\%")
                .replace("_", "\\_");
        return "%" + escaped + "%";
    }

    private static TransactionSummaryDto toSummaryDto(PaymentTransaction txn) {
        return new TransactionSummaryDto(
                txn.getTxnId(),
                txn.getRrn(),
                txn.getPayerVpa(),
                txn.getPayeeVpa(),
                txn.getAmountPaise(),
                txn.getCurrency(),
                txn.getStatus(),
                txn.getDetailedState(),
                txn.getResponseCode(),
                txn.getReversalStatus(),
                txn.getCreatedAt(),
                txn.getUpdatedAt());
    }

    private static HopLogDto toHopLogDto(PaymentHopLog hop) {
        return new HopLogDto(
                hop.getId(),
                hop.getHop(),
                hop.getTargetParticipant(),
                hop.getTargetUrl(),
                hop.getHttpStatus(),
                hop.getOutcome(),
                hop.getResponseCode(),
                hop.getLatencyMs(),
                hop.getCreatedAt());
    }

    private static TransactionDetailDto toDetailDto(PaymentTransaction txn, List<HopLogDto> hops) {
        return new TransactionDetailDto(
                txn.getTxnId(),
                txn.getRrn(),
                txn.getPayerVpa(),
                txn.getPayerAccountNumber(),
                txn.getPayerIfsc(),
                txn.getPayerName(),
                txn.getPayeeVpa(),
                txn.getPayeeAccountNumber(),
                txn.getPayeeIfsc(),
                txn.getPayeeName(),
                txn.getAmountPaise(),
                txn.getCurrency(),
                txn.getNote(),
                txn.getStatus(),
                txn.getDetailedState(),
                txn.getResponseCode(),
                txn.getResponseMessage(),
                txn.getDebitCbsRefId(),
                txn.getCreditCbsRefId(),
                txn.getReversalCbsRefId(),
                txn.getReversalStatus(),
                txn.getReversalReason(),
                txn.getReversalAttempts(),
                txn.getNextReversalRetryAt(),
                txn.getStatusCheckAttempts(),
                txn.getNextStatusCheckAt(),
                txn.getCreatedAt(),
                txn.getUpdatedAt(),
                txn.getVersion() == null ? 0L : txn.getVersion(),
                hops);
    }
}
