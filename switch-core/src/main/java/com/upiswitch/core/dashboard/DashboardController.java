package com.upiswitch.core.dashboard;

import com.upiswitch.contracts.enums.PaymentStatus;
import com.upiswitch.core.dashboard.dto.CbsParticipantDto;
import com.upiswitch.core.dashboard.dto.DashboardParticipantsResponse;
import com.upiswitch.core.dashboard.dto.DashboardTransactionsResponse;
import com.upiswitch.core.dashboard.dto.PspParticipantDto;
import com.upiswitch.core.dashboard.dto.TransactionDetailDto;
import com.upiswitch.core.registry.cbs.CbsRegistry;
import com.upiswitch.core.registry.psp.PspRegistry;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

@RestController
@RequestMapping("/api/dashboard")
@RequiredArgsConstructor
@Tag(name = "Dashboard", description = "Internal read-only API for inspecting switch transactions and hop logs.")
public class DashboardController {

    private final DashboardService dashboardService;
    private final PspRegistry pspRegistry;
    private final CbsRegistry cbsRegistry;

    @GetMapping("/transactions")
    @Operation(summary = "List recent transactions with global KPI summary counts")
    public DashboardTransactionsResponse listTransactions(
            @RequestParam(name = "status", required = false) PaymentStatus status,
            @RequestParam(name = "q", required = false) String query,
            @RequestParam(name = "limit", defaultValue = "50") int limit) {
        return dashboardService.listTransactions(status, query, limit);
    }

    @GetMapping("/transactions/{txnId}")
    @Operation(summary = "Get full current snapshot and ordered downstream hops for a transaction")
    public TransactionDetailDto getTransactionDetail(@PathVariable("txnId") String txnId) {
        return dashboardService.getTransactionDetail(txnId);
    }

    @GetMapping("/participants")
    @Operation(summary = "List all partnered PSP handles and CBS bank participants")
    public DashboardParticipantsResponse listParticipants() {
        List<PspParticipantDto> psps = pspRegistry.findAll().stream()
                .map(entry -> new PspParticipantDto(
                        entry.handle(),
                        entry.baseUrl(),
                        entry.status(),
                        entry.connectTimeoutMs(),
                        entry.readTimeoutMs()))
                .toList();
        List<CbsParticipantDto> banks = cbsRegistry.findAll().stream()
                .map(entry -> new CbsParticipantDto(
                        entry.bankCode(),
                        entry.baseUrl(),
                        entry.status(),
                        entry.connectTimeoutMs(),
                        entry.readTimeoutMs()))
                .toList();
        return new DashboardParticipantsResponse(psps, banks);
    }
}
