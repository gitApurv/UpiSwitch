package com.upiswitch.core.dashboard.dto;

import java.util.List;

public record DashboardParticipantsResponse(
        List<PspParticipantDto> psps,
        List<CbsParticipantDto> banks) {
}
