package com.upiswitch.core.payment.web;

import com.upiswitch.contracts.api.SwitchApi;
import com.upiswitch.contracts.dto.payment.PaymentRequest;
import com.upiswitch.contracts.dto.payment.PaymentResponse;
import com.upiswitch.contracts.support.PaymentStatusMapper;
import com.upiswitch.core.payment.service.OrchestrationResult;
import com.upiswitch.core.payment.service.PaymentOrchestrator;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequiredArgsConstructor
public class SwitchController implements SwitchApi {

    private final PaymentOrchestrator orchestrator;

    @Override
    public ResponseEntity<PaymentResponse> pay(PaymentRequest request) {
        OrchestrationResult result = orchestrator.processPay(request);
        PaymentResponse response = result.response();
        HttpStatus status = PaymentStatusMapper.toHttpStatus(response.detailedState());

        ResponseEntity.BodyBuilder builder = ResponseEntity.status(status);
        if (result.idempotentReplay()) {
            builder.header(IDEMPOTENT_REPLAY_HEADER, "true");
        }
        return builder.body(response);
    }

    @Override
    public ResponseEntity<PaymentResponse> getStatus(String txnId) {
        return ResponseEntity.ok(orchestrator.getStatus(txnId));
    }
}
