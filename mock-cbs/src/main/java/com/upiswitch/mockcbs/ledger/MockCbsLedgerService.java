package com.upiswitch.mockcbs.ledger;

import com.upiswitch.contracts.dto.cbs.CbsCreditRequest;
import com.upiswitch.contracts.dto.cbs.CbsDebitRequest;
import com.upiswitch.contracts.dto.cbs.CbsReversalRequest;
import com.upiswitch.contracts.dto.cbs.CbsTxnResponse;
import com.upiswitch.contracts.dto.cbs.CbsTxnStatusRequest;
import com.upiswitch.contracts.dto.cbs.CbsTxnStatusResponse;
import com.upiswitch.contracts.enums.CbsTxnOperation;
import com.upiswitch.contracts.enums.CbsTxnQueryStatus;
import com.upiswitch.contracts.enums.CbsTxnStatus;
import com.upiswitch.contracts.enums.ResponseCode;
import com.upiswitch.mockcbs.config.MockCbsProperties;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.time.Instant;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.atomic.AtomicLong;

@Slf4j
@Service
public class MockCbsLedgerService {

    private final String bankCode;
    private final Map<String, MutableAccount> accounts = new HashMap<>();
    private final Map<IdemKey, CbsTxnResponse> idempotencyStore = new HashMap<>();
    private final Set<IdemKey> inFlight = new HashSet<>();
    private final Map<String, DebitRecord> debitsByTxnId = new HashMap<>();
    private final AtomicLong sequence = new AtomicLong(1);
    private final Object lock = new Object();

    public MockCbsLedgerService(MockCbsProperties properties) {
        this.bankCode = properties.bankCode();
        for (MockCbsProperties.AccountSeed seed : properties.accounts()) {
            accounts.put(seed.accountNumber(), new MutableAccount(
                    seed.accountNumber(),
                    seed.ifsc(),
                    seed.holderName(),
                    seed.balancePaise(),
                    seed.frozen(),
                    seed.debitDelayMs(),
                    seed.creditDelayMs(),
                    seed.failReversal()));
        }
    }

    public CbsTxnResponse debit(CbsDebitRequest request) {
        IdemKey key = new IdemKey(request.txnId(), CbsTxnOperation.DEBIT);
        long delayMs;
        boolean markedInFlight = false;
        synchronized (lock) {
            CbsTxnResponse cached = idempotencyStore.get(key);
            if (cached != null) {
                log.info("[cbs-{}] debit replay txnId={} -> {} ({})",
                        bankCode, request.txnId(), cached.status(), cached.responseCode());
                return cached;
            }
            MutableAccount account = accounts.get(request.accountNumber());
            delayMs = account == null ? 0L : account.debitDelayMs;
            if (delayMs > 0) {
                inFlight.add(key);
                markedInFlight = true;
            }
        }

        try {
            sleepIfPositive(delayMs);

            synchronized (lock) {
                CbsTxnResponse cached = idempotencyStore.get(key);
                if (cached != null) {
                    inFlight.remove(key);
                    log.info("[cbs-{}] debit replay txnId={} -> {} ({})",
                            bankCode, request.txnId(), cached.status(), cached.responseCode());
                    return cached;
                }

                MutableAccount account = accounts.get(request.accountNumber());
                CbsTxnResponse response;
                if (account == null || !account.ifsc.equalsIgnoreCase(request.ifsc())) {
                    response = failure(request.txnId(), "DR", ResponseCode.DEBIT_DECLINED, "Account not found");
                } else if (account.frozen) {
                    response = failure(request.txnId(), "DR", ResponseCode.DEBIT_DECLINED, "Account is frozen");
                } else if (account.balancePaise < request.amountPaise()) {
                    response = failure(request.txnId(), "DR", ResponseCode.INSUFFICIENT_FUNDS,
                            ResponseCode.INSUFFICIENT_FUNDS.getDefaultMessage());
                } else {
                    account.balancePaise -= request.amountPaise();
                    String refId = nextRef("DR");
                    debitsByTxnId.put(request.txnId(),
                            new DebitRecord(refId, account.accountNumber, request.amountPaise()));
                    response = success(request.txnId(), refId);
                }

                idempotencyStore.put(key, response);
                inFlight.remove(key);
                markedInFlight = false;
                log.info("[cbs-{}] debit txnId={} acct={} amt={} -> {} ({})",
                        bankCode, request.txnId(), request.accountNumber(), request.amountPaise(),
                        response.status(), response.responseCode());
                return response;
            }
        } finally {
            if (markedInFlight) {
                synchronized (lock) {
                    inFlight.remove(key);
                }
            }
        }
    }

    public CbsTxnResponse credit(CbsCreditRequest request) {
        IdemKey key = new IdemKey(request.txnId(), CbsTxnOperation.CREDIT);
        long delayMs;
        boolean markedInFlight = false;
        synchronized (lock) {
            CbsTxnResponse cached = idempotencyStore.get(key);
            if (cached != null) {
                log.info("[cbs-{}] credit replay txnId={} -> {} ({})",
                        bankCode, request.txnId(), cached.status(), cached.responseCode());
                return cached;
            }
            MutableAccount account = accounts.get(request.accountNumber());
            delayMs = account == null ? 0L : account.creditDelayMs;
            if (delayMs > 0) {
                inFlight.add(key);
                markedInFlight = true;
            }
        }

        try {
            sleepIfPositive(delayMs);

            synchronized (lock) {
                CbsTxnResponse cached = idempotencyStore.get(key);
                if (cached != null) {
                    inFlight.remove(key);
                    log.info("[cbs-{}] credit replay txnId={} -> {} ({})",
                            bankCode, request.txnId(), cached.status(), cached.responseCode());
                    return cached;
                }

                MutableAccount account = accounts.get(request.accountNumber());
                CbsTxnResponse response;
                if (account == null || !account.ifsc.equalsIgnoreCase(request.ifsc())) {
                    response = failure(request.txnId(), "CR", ResponseCode.CREDIT_DECLINED, "Account not found");
                } else if (account.frozen) {
                    response = failure(request.txnId(), "CR", ResponseCode.CREDIT_DECLINED, "Account is frozen");
                } else {
                    account.balancePaise += request.amountPaise();
                    response = success(request.txnId(), nextRef("CR"));
                }

                idempotencyStore.put(key, response);
                inFlight.remove(key);
                markedInFlight = false;
                log.info("[cbs-{}] credit txnId={} acct={} amt={} -> {} ({})",
                        bankCode, request.txnId(), request.accountNumber(), request.amountPaise(),
                        response.status(), response.responseCode());
                return response;
            }
        } finally {
            if (markedInFlight) {
                synchronized (lock) {
                    inFlight.remove(key);
                }
            }
        }
    }

    public CbsTxnResponse reverse(CbsReversalRequest request) {
        synchronized (lock) {
            IdemKey key = new IdemKey(request.txnId(), CbsTxnOperation.REVERSAL);
            CbsTxnResponse cached = idempotencyStore.get(key);
            if (cached != null) {
                log.info("[cbs-{}] reversal replay txnId={} -> {} ({})",
                        bankCode, request.txnId(), cached.status(), cached.responseCode());
                return cached;
            }

            DebitRecord debitRecord = debitsByTxnId.get(request.txnId());
            MutableAccount account = accounts.get(request.accountNumber());
            CbsTxnResponse response;
            if (debitRecord == null
                    || !debitRecord.cbsRefId().equals(request.originalDebitCbsRefId())
                    || !debitRecord.accountNumber().equals(request.accountNumber())) {
                response = failure(request.txnId(), "RV", ResponseCode.TXN_NOT_FOUND,
                        "Original debit not found for reversal");
            } else if (account == null || !account.ifsc.equalsIgnoreCase(request.ifsc())) {
                response = failure(request.txnId(), "RV", ResponseCode.REVERSAL_FAILED, "Account not found");
            } else if (account.failReversal) {
                response = failure(request.txnId(), "RV", ResponseCode.REVERSAL_FAILED,
                        "Reversal failed (mock fault trigger)");
            } else {
                account.balancePaise += debitRecord.amountPaise();
                response = success(request.txnId(), nextRef("RV"));
            }

            idempotencyStore.put(key, response);
            log.info("[cbs-{}] reversal txnId={} acct={} origRef={} -> {} ({})",
                    bankCode, request.txnId(), request.accountNumber(), request.originalDebitCbsRefId(),
                    response.status(), response.responseCode());
            return response;
        }
    }

    public CbsTxnStatusResponse checkStatus(CbsTxnStatusRequest request) {
        synchronized (lock) {
            IdemKey key = new IdemKey(request.txnId(), request.operation());
            CbsTxnResponse cached = idempotencyStore.get(key);
            if (cached != null) {
                CbsTxnQueryStatus status = cached.status() == CbsTxnStatus.SUCCESS
                        ? CbsTxnQueryStatus.SUCCESS
                        : CbsTxnQueryStatus.FAILED;
                log.info("[cbs-{}] status txnId={} op={} -> {} ({})",
                        bankCode, request.txnId(), request.operation(), status, cached.responseCode());
                return new CbsTxnStatusResponse(
                        request.txnId(),
                        request.operation(),
                        status,
                        cached.cbsRefId(),
                        cached.responseCode(),
                        cached.responseMessage(),
                        cached.processedAt());
            }
            if (inFlight.contains(key)) {
                log.info("[cbs-{}] status txnId={} op={} -> PENDING",
                        bankCode, request.txnId(), request.operation());
                return new CbsTxnStatusResponse(
                        request.txnId(),
                        request.operation(),
                        CbsTxnQueryStatus.PENDING,
                        null,
                        ResponseCode.DOWNSTREAM_TIMEOUT.getCode(),
                        "Transaction is currently processing",
                        null);
            }
            log.info("[cbs-{}] status txnId={} op={} -> NOT_FOUND",
                    bankCode, request.txnId(), request.operation());
            return new CbsTxnStatusResponse(
                    request.txnId(),
                    request.operation(),
                    CbsTxnQueryStatus.NOT_FOUND,
                    null,
                    ResponseCode.TXN_NOT_FOUND.getCode(),
                    ResponseCode.TXN_NOT_FOUND.getDefaultMessage(),
                    null);
        }
    }

    public Optional<AccountSnapshot> inspectAccount(String accountNumber) {
        synchronized (lock) {
            MutableAccount account = accounts.get(accountNumber);
            if (account == null) {
                return Optional.empty();
            }
            return Optional.of(new AccountSnapshot(
                    account.accountNumber,
                    account.ifsc,
                    account.holderName,
                    account.balancePaise,
                    account.frozen));
        }
    }

    private CbsTxnResponse success(String txnId, String cbsRefId) {
        return new CbsTxnResponse(
                txnId,
                cbsRefId,
                CbsTxnStatus.SUCCESS,
                ResponseCode.SUCCESS.getCode(),
                ResponseCode.SUCCESS.getDefaultMessage(),
                Instant.now());
    }

    private CbsTxnResponse failure(String txnId, String refPrefix, ResponseCode code, String message) {
        return new CbsTxnResponse(
                txnId,
                nextRef(refPrefix),
                CbsTxnStatus.FAILED,
                code.getCode(),
                message,
                Instant.now());
    }

    private String nextRef(String prefix) {
        return bankCode + "-" + prefix + "-" + String.format("%06d", sequence.getAndIncrement());
    }

    private static void sleepIfPositive(long delayMs) {
        if (delayMs <= 0) {
            return;
        }
        try {
            Thread.sleep(delayMs);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    public record AccountSnapshot(
            String accountNumber,
            String ifsc,
            String holderName,
            long balancePaise,
            boolean frozen) {
    }

    private record IdemKey(String txnId, CbsTxnOperation operation) {
    }

    private record DebitRecord(String cbsRefId, String accountNumber, long amountPaise) {
    }

    private static final class MutableAccount {
        private final String accountNumber;
        private final String ifsc;
        private final String holderName;
        private long balancePaise;
        private final boolean frozen;
        private final long debitDelayMs;
        private final long creditDelayMs;
        private final boolean failReversal;

        private MutableAccount(
                String accountNumber,
                String ifsc,
                String holderName,
                long balancePaise,
                boolean frozen,
                long debitDelayMs,
                long creditDelayMs,
                boolean failReversal) {
            this.accountNumber = accountNumber;
            this.ifsc = ifsc;
            this.holderName = holderName;
            this.balancePaise = balancePaise;
            this.frozen = frozen;
            this.debitDelayMs = debitDelayMs;
            this.creditDelayMs = creditDelayMs;
            this.failReversal = failReversal;
        }
    }
}
