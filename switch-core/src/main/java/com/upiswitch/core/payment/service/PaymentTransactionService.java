package com.upiswitch.core.payment.service;

import com.upiswitch.contracts.dto.payment.PaymentRequest;
import com.upiswitch.contracts.dto.payment.PaymentResponse;
import com.upiswitch.contracts.enums.DetailedState;
import com.upiswitch.contracts.enums.PaymentStatus;
import com.upiswitch.contracts.enums.ReversalStatus;
import com.upiswitch.contracts.support.PaymentStatusMapper;
import com.upiswitch.core.payment.model.PaymentTransaction;
import com.upiswitch.core.payment.repository.PaymentTransactionRepository;
import com.upiswitch.core.payment.support.PaymentIdentifiers;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.Optional;

@Service
@RequiredArgsConstructor
public class PaymentTransactionService {

        private final PaymentTransactionRepository repository;

        @Transactional(readOnly = true)
        public Optional<PaymentTransaction> findById(String txnId) {
                return repository.findById(txnId);
        }

        @Transactional(propagation = Propagation.REQUIRES_NEW)
        public PaymentTransaction createInitiated(PaymentRequest req, String rrn) {
                Instant now = Instant.now();
                PaymentTransaction txn = new PaymentTransaction();
                txn.setTxnId(req.txnId().trim());
                txn.setRrn(rrn);
                txn.setPayerVpa(PaymentIdentifiers.normalizeLower(req.payer().vpa()));
                txn.setPayerAccountNumber(req.payer().accountNumber().trim());
                txn.setPayerIfsc(PaymentIdentifiers.normalizeUpper(req.payer().ifsc()));
                txn.setPayerName(req.payer().name().trim());
                txn.setPayeeVpa(PaymentIdentifiers.normalizeLower(req.payeeVpa()));
                txn.setAmountPaise(req.amountPaise());
                txn.setCurrency(PaymentIdentifiers.normalizeUpper(req.currency()));
                txn.setNote(req.note());
                txn.setStatus(PaymentStatus.PENDING);
                txn.setDetailedState(DetailedState.INITIATED);
                txn.setReversalStatus(ReversalStatus.NOT_REQUIRED);
                txn.setCreatedAt(now);
                txn.setUpdatedAt(now);
                return repository.saveAndFlush(txn);
        }

        @Transactional(propagation = Propagation.REQUIRES_NEW)
        public PaymentTransaction saveState(PaymentTransaction txn) {
                truncateDownstreamFields(txn);
                txn.setStatus(PaymentStatusMapper.toPaymentStatus(txn.getDetailedState()));
                txn.setUpdatedAt(Instant.now());
                return repository.saveAndFlush(txn);
        }

        private static void truncateDownstreamFields(PaymentTransaction txn) {
                txn.setPayeeAccountNumber(PaymentIdentifiers.truncate(
                                txn.getPayeeAccountNumber(), PaymentTransaction.MAX_ACCOUNT_NUMBER_LENGTH));
                txn.setPayeeName(PaymentIdentifiers.truncate(
                                txn.getPayeeName(), PaymentTransaction.MAX_HOLDER_NAME_LENGTH));
                txn.setResponseCode(PaymentIdentifiers.truncate(
                                txn.getResponseCode(), PaymentTransaction.MAX_RESPONSE_CODE_LENGTH));
                txn.setResponseMessage(PaymentIdentifiers.truncate(
                                txn.getResponseMessage(), PaymentTransaction.MAX_RESPONSE_MESSAGE_LENGTH));
                txn.setDebitCbsRefId(PaymentIdentifiers.truncate(
                                txn.getDebitCbsRefId(), PaymentTransaction.MAX_CBS_REF_ID_LENGTH));
                txn.setCreditCbsRefId(PaymentIdentifiers.truncate(
                                txn.getCreditCbsRefId(), PaymentTransaction.MAX_CBS_REF_ID_LENGTH));
                txn.setReversalCbsRefId(PaymentIdentifiers.truncate(
                                txn.getReversalCbsRefId(), PaymentTransaction.MAX_CBS_REF_ID_LENGTH));
                txn.setReversalReason(PaymentIdentifiers.truncate(
                                txn.getReversalReason(), PaymentTransaction.MAX_REVERSAL_REASON_LENGTH));
        }

        public boolean matchesCoreFields(PaymentTransaction existing, PaymentRequest incoming) {
                return existing.getPayerAccountNumber().equals(incoming.payer().accountNumber().trim())
                                && existing.getPayerIfsc()
                                                .equals(PaymentIdentifiers.normalizeUpper(incoming.payer().ifsc()))
                                && existing.getPayeeVpa().equals(PaymentIdentifiers.normalizeLower(incoming.payeeVpa()))
                                && existing.getAmountPaise() == incoming.amountPaise()
                                && existing.getCurrency()
                                                .equals(PaymentIdentifiers.normalizeUpper(incoming.currency()));
        }

        public PaymentResponse toResponse(PaymentTransaction txn) {
                return new PaymentResponse(
                                txn.getTxnId(),
                                txn.getRrn(),
                                txn.getStatus(),
                                txn.getDetailedState(),
                                txn.getResponseCode(),
                                txn.getResponseMessage(),
                                txn.getPayeeName(),
                                txn.getDebitCbsRefId(),
                                txn.getCreditCbsRefId(),
                                txn.getReversalCbsRefId(),
                                txn.getReversalStatus(),
                                txn.getAmountPaise(),
                                txn.getCurrency(),
                                txn.getCreatedAt(),
                                txn.getUpdatedAt());
        }
}
