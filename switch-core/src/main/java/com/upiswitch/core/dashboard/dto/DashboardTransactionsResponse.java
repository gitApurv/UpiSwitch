package com.upiswitch.core.dashboard.dto;

import java.util.List;

public record DashboardTransactionsResponse(
        DashboardSummary summary,
        List<TransactionSummaryDto> transactions) {
}
