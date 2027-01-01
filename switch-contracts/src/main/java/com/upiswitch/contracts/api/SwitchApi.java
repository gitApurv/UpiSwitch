package com.upiswitch.contracts.api;

import com.upiswitch.contracts.dto.payment.PaymentRequest;
import com.upiswitch.contracts.dto.payment.PaymentResponse;
import jakarta.validation.Valid;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.service.annotation.GetExchange;
import org.springframework.web.service.annotation.HttpExchange;
import org.springframework.web.service.annotation.PostExchange;

@HttpExchange("/v1/payments")
public interface SwitchApi {

    String IDEMPOTENT_REPLAY_HEADER = "X-Idempotent-Replay";

    @PostExchange("/pay")
    ResponseEntity<PaymentResponse> pay(@Valid @RequestBody PaymentRequest request);

    @GetExchange("/{txnId}")
    ResponseEntity<PaymentResponse> getStatus(@PathVariable("txnId") String txnId);
}
