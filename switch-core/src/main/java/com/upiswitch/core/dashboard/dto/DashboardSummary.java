package com.upiswitch.core.dashboard.dto;

public record DashboardSummary(
        long total,
        long completed,
        long pending,
        long failed) {
}
