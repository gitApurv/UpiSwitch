package com.upiswitch.core.dashboard;

import com.upiswitch.contracts.enums.DetailedState;
import com.upiswitch.contracts.enums.HopOutcome;
import com.upiswitch.contracts.enums.HopType;
import com.upiswitch.contracts.enums.ParticipantStatus;
import com.upiswitch.contracts.enums.PaymentStatus;
import com.upiswitch.contracts.enums.ReversalStatus;
import com.upiswitch.core.dashboard.dto.DashboardSummary;
import com.upiswitch.core.dashboard.dto.DashboardTransactionsResponse;
import com.upiswitch.core.dashboard.dto.HopLogDto;
import com.upiswitch.core.dashboard.dto.TransactionDetailDto;
import com.upiswitch.core.dashboard.dto.TransactionSummaryDto;
import com.upiswitch.core.payment.exception.PaymentNotFoundException;
import com.upiswitch.core.registry.cbs.CbsEntry;
import com.upiswitch.core.registry.cbs.CbsRegistry;
import com.upiswitch.core.registry.psp.PspEntry;
import com.upiswitch.core.registry.psp.PspRegistry;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

import java.time.Instant;
import java.util.List;

import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@WebMvcTest(DashboardController.class)
class DashboardControllerTest {

    @Autowired
    private MockMvc mockMvc;

    @MockitoBean
    private DashboardService dashboardService;

    @MockitoBean
    private PspRegistry pspRegistry;

    @MockitoBean
    private CbsRegistry cbsRegistry;

    private DashboardTransactionsResponse sampleListResponse() {
        Instant now = Instant.parse("2026-12-29T10:00:00Z");
        return new DashboardTransactionsResponse(
                new DashboardSummary(1, 1, 0, 0),
                List.of(new TransactionSummaryDto(
                        "TXN-1001", "636210000001", "alice@alpha", "bob@beta",
                        10_000L, "INR", PaymentStatus.COMPLETED, DetailedState.COMPLETED,
                        "00", ReversalStatus.NOT_REQUIRED, now, now)));
    }

    @Test
    void listsTransactionsWithDefaultLimit() throws Exception {
        when(dashboardService.listTransactions(null, null, 50))
                .thenReturn(sampleListResponse());

        mockMvc.perform(get("/api/dashboard/transactions"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.summary.total").value(1))
                .andExpect(jsonPath("$.summary.completed").value(1))
                .andExpect(jsonPath("$.transactions[0].txnId").value("TXN-1001"));

        verify(dashboardService).listTransactions(null, null, 50);
    }

    @Test
    void forwardsStatusQueryAndLimitFilters() throws Exception {
        when(dashboardService.listTransactions(PaymentStatus.FAILED, "TXN-9", 25))
                .thenReturn(new DashboardTransactionsResponse(new DashboardSummary(0, 0, 0, 0), List.of()));

        mockMvc.perform(get("/api/dashboard/transactions")
                        .param("status", "FAILED")
                        .param("q", "TXN-9")
                        .param("limit", "25"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.summary.total").value(0));

        verify(dashboardService).listTransactions(PaymentStatus.FAILED, "TXN-9", 25);
    }

    @Test
    void returnsTransactionDetailWithHops() throws Exception {
        Instant now = Instant.parse("2026-12-29T10:00:00Z");
        TransactionDetailDto detail = new TransactionDetailDto(
                "TXN-1001", "636210000001",
                "alice@alpha", "1000000001", "HDFC0001234", "Alice Sharma",
                "bob@beta", "2000000001", "ICIC0005678", "Bob Verma",
                10_000L, "INR", "Dinner",
                PaymentStatus.COMPLETED, DetailedState.COMPLETED, "00", "OK",
                "DR-1", "CR-1", null,
                ReversalStatus.NOT_REQUIRED, null, 0, null,
                1, now.plusSeconds(30),
                now, now, 1L,
                List.of(new HopLogDto(
                        1L, HopType.VPA_RESOLVE, "beta",
                        "http://localhost:8082/v1/psp/vpa/resolve",
                        200, HopOutcome.SUCCESS, "00", 18L, now)));

        when(dashboardService.getTransactionDetail("TXN-1001")).thenReturn(detail);

        mockMvc.perform(get("/api/dashboard/transactions/TXN-1001"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.txnId").value("TXN-1001"))
                .andExpect(jsonPath("$.payerAccountNumber").value("1000000001"))
                .andExpect(jsonPath("$.payeeAccountNumber").value("2000000001"))
                .andExpect(jsonPath("$.debitCbsRefId").value("DR-1"))
                .andExpect(jsonPath("$.creditCbsRefId").value("CR-1"))
                .andExpect(jsonPath("$.reversalAttempts").value(0))
                .andExpect(jsonPath("$.statusCheckAttempts").value(1))
                .andExpect(jsonPath("$.hops[0].hop").value("VPA_RESOLVE"))
                .andExpect(jsonPath("$.hops[0].latencyMs").value(18));
    }

    @Test
    void returns404ErrorResponseWhenTxnMissing() throws Exception {
        when(dashboardService.getTransactionDetail("MISSING"))
                .thenThrow(new PaymentNotFoundException("MISSING"));

        mockMvc.perform(get("/api/dashboard/transactions/MISSING"))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.txnId").value("MISSING"))
                .andExpect(jsonPath("$.responseCode").value("U04"));
    }

    @Test
    void returns400ErrorResponseForInvalidStatusEnum() throws Exception {
        mockMvc.perform(get("/api/dashboard/transactions")
                        .param("status", "BOGUS"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.responseCode").value("U13"));
    }

    @Test
    void listsPartneredPspsAndCbsBanks() throws Exception {
        when(pspRegistry.findAll()).thenReturn(List.of(
                new PspEntry("alpha", "http://localhost:8081", ParticipantStatus.ACTIVE, 2000, 3000),
                new PspEntry("gamma", "http://localhost:8089", ParticipantStatus.SUSPENDED, 1000, 2500)));
        when(cbsRegistry.findAll()).thenReturn(List.of(
                new CbsEntry("HDFC", "http://localhost:9081", ParticipantStatus.ACTIVE, 2000, 5000),
                new CbsEntry("ICIC", "http://localhost:9082", ParticipantStatus.ACTIVE, 2000, 5000)));

        mockMvc.perform(get("/api/dashboard/participants"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.psps[0].handle").value("alpha"))
                .andExpect(jsonPath("$.psps[0].status").value("ACTIVE"))
                .andExpect(jsonPath("$.psps[1].handle").value("gamma"))
                .andExpect(jsonPath("$.psps[1].status").value("SUSPENDED"))
                .andExpect(jsonPath("$.banks[0].bankCode").value("HDFC"))
                .andExpect(jsonPath("$.banks[0].baseUrl").value("http://localhost:9081"))
                .andExpect(jsonPath("$.banks[1].bankCode").value("ICIC"));
    }
}
