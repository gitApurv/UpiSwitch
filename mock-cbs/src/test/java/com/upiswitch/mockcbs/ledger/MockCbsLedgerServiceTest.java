package com.upiswitch.mockcbs.ledger;

import com.upiswitch.contracts.dto.cbs.CbsCreditRequest;
import com.upiswitch.contracts.dto.cbs.CbsTxnStatusRequest;
import com.upiswitch.contracts.dto.cbs.CbsTxnStatusResponse;
import com.upiswitch.contracts.enums.CbsTxnOperation;
import com.upiswitch.contracts.enums.CbsTxnQueryStatus;
import com.upiswitch.mockcbs.config.MockCbsProperties;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.CompletableFuture;

import static org.assertj.core.api.Assertions.assertThat;

class MockCbsLedgerServiceTest {

    @Test
    void reportsPendingWhileDelayedCreditIsInFlightThenSuccess() throws Exception {
        MockCbsProperties props = new MockCbsProperties(
                "ICIC",
                List.of(new MockCbsProperties.AccountSeed(
                        "2000000888", "ICIC0005678", "Slow Account",
                        0L, false, 0L, 400L, false)));
        MockCbsLedgerService service = new MockCbsLedgerService(props);

        CompletableFuture<?> creditFuture = CompletableFuture.runAsync(() ->
                service.credit(new CbsCreditRequest(
                        "TXN-DELAY-1", "636210000100", "2000000888", "ICIC0005678",
                        1500L, "INR", "alice@alpha", "slow", Instant.now())));

        // Poll briefly until in-flight PENDING is observed
        CbsTxnStatusResponse pending = null;
        for (int i = 0; i < 20; i++) {
            CbsTxnStatusResponse res = service.checkStatus(new CbsTxnStatusRequest(
                    "TXN-DELAY-1", "636210000100", CbsTxnOperation.CREDIT));
            if (res.status() == CbsTxnQueryStatus.PENDING) {
                pending = res;
                break;
            }
            Thread.sleep(20);
        }
        assertThat(pending).isNotNull();
        assertThat(Objects.requireNonNull(pending).status()).isEqualTo(CbsTxnQueryStatus.PENDING);

        creditFuture.join();

        CbsTxnStatusResponse done = service.checkStatus(new CbsTxnStatusRequest(
                "TXN-DELAY-1", "636210000100", CbsTxnOperation.CREDIT));
        assertThat(done.status()).isEqualTo(CbsTxnQueryStatus.SUCCESS);
        assertThat(done.cbsRefId()).isNotBlank();
    }
}
