package com.upiswitch.core.payment.web;

import com.upiswitch.contracts.api.SwitchApi;
import com.upiswitch.contracts.dto.payment.PaymentResponse;
import com.upiswitch.contracts.enums.DetailedState;
import com.upiswitch.contracts.enums.PaymentStatus;
import com.upiswitch.contracts.enums.ReversalStatus;
import com.upiswitch.core.payment.exception.IdempotencyConflictException;
import com.upiswitch.core.payment.exception.InvalidPaymentRequestException;
import com.upiswitch.core.payment.exception.PaymentNotFoundException;
import com.upiswitch.core.payment.service.OrchestrationResult;
import com.upiswitch.core.payment.service.PaymentOrchestrator;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.http.MediaType;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

import java.time.Instant;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@WebMvcTest(SwitchController.class)
class SwitchControllerTest {

    private static final String VALID_PAY_BODY = """
            {
              "txnId": "TXN-1001",
              "payer": {
                "vpa": "alice@alpha",
                "accountNumber": "1000000001",
                "ifsc": "HDFC0001234",
                "name": "Alice Sharma"
              },
              "payeeVpa": "bob@beta",
              "amountPaise": 10000,
              "currency": "INR",
              "note": "Dinner",
              "timestamp": "2026-12-28T10:00:00Z"
            }
            """;

    @Autowired
    private MockMvc mockMvc;

    @MockitoBean
    private PaymentOrchestrator orchestrator;

    private PaymentResponse sampleResponse(PaymentStatus status, DetailedState state, String code, String msg) {
        Instant now = Instant.parse("2026-12-28T10:00:01Z");
        return new PaymentResponse(
                "TXN-1001", "636210000001", status, state, code, msg,
                state == DetailedState.ROUTING_FAILED ? null : "Bob Verma",
                state == DetailedState.ROUTING_FAILED ? null : "DR-1",
                state == DetailedState.COMPLETED ? "CR-1" : null,
                null, ReversalStatus.NOT_REQUIRED, 10_000L, "INR", now, now
        );
    }

    @Test
    void returns200WithoutReplayHeaderForCompletedLivePay() throws Exception {
        when(orchestrator.processPay(any()))
                .thenReturn(new OrchestrationResult(
                        sampleResponse(PaymentStatus.COMPLETED, DetailedState.COMPLETED, "00", "OK"), false));

        mockMvc.perform(post("/v1/payments/pay")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(VALID_PAY_BODY))
                .andExpect(status().isOk())
                .andExpect(header().doesNotExist(SwitchApi.IDEMPOTENT_REPLAY_HEADER))
                .andExpect(jsonPath("$.txnId").value("TXN-1001"))
                .andExpect(jsonPath("$.rrn").value("636210000001"))
                .andExpect(jsonPath("$.status").value("COMPLETED"))
                .andExpect(jsonPath("$.detailedState").value("COMPLETED"))
                .andExpect(jsonPath("$.responseCode").value("00"))
                .andExpect(jsonPath("$.amountPaise").value(10000));
    }

    @Test
    void returns200WithReplayHeaderForIdempotentReplay() throws Exception {
        when(orchestrator.processPay(any()))
                .thenReturn(new OrchestrationResult(
                        sampleResponse(PaymentStatus.COMPLETED, DetailedState.COMPLETED, "00", "OK"), true));

        mockMvc.perform(post("/v1/payments/pay")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(VALID_PAY_BODY))
                .andExpect(status().isOk())
                .andExpect(header().string(SwitchApi.IDEMPOTENT_REPLAY_HEADER, "true"))
                .andExpect(jsonPath("$.status").value("COMPLETED"));
    }

    @Test
    void returns202ForPendingState() throws Exception {
        when(orchestrator.processPay(any()))
                .thenReturn(new OrchestrationResult(
                        sampleResponse(PaymentStatus.PENDING, DetailedState.DEBIT_PENDING, "U90", "Timeout"), false));

        mockMvc.perform(post("/v1/payments/pay")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(VALID_PAY_BODY))
                .andExpect(status().isAccepted())
                .andExpect(jsonPath("$.status").value("PENDING"))
                .andExpect(jsonPath("$.detailedState").value("DEBIT_PENDING"))
                .andExpect(jsonPath("$.responseCode").value("U90"));
    }

    @Test
    void returns422WithPaymentResponseForPreDebitFailure() throws Exception {
        when(orchestrator.processPay(any()))
                .thenReturn(new OrchestrationResult(
                        sampleResponse(PaymentStatus.FAILED, DetailedState.ROUTING_FAILED, "U16", "Unknown PSP"), false));

        mockMvc.perform(post("/v1/payments/pay")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(VALID_PAY_BODY))
                .andExpect(status().isUnprocessableContent())
                .andExpect(jsonPath("$.rrn").value("636210000001"))
                .andExpect(jsonPath("$.detailedState").value("ROUTING_FAILED"))
                .andExpect(jsonPath("$.responseCode").value("U16"));
    }

    @Test
    void returns400ErrorResponseForBeanValidationFailure() throws Exception {
        String invalidBody = VALID_PAY_BODY.replace("10000", "0");

        mockMvc.perform(post("/v1/payments/pay")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(invalidBody))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.responseCode").value("U13"))
                .andExpect(jsonPath("$.timestamp").exists());
    }

    @Test
    void returns400ErrorResponseForUpfrontSameVpa() throws Exception {
        when(orchestrator.processPay(any()))
                .thenThrow(new InvalidPaymentRequestException("TXN-1001", "Payer and payee VPA cannot be identical"));

        mockMvc.perform(post("/v1/payments/pay")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(VALID_PAY_BODY))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.txnId").value("TXN-1001"))
                .andExpect(jsonPath("$.responseCode").value("U13"));
    }

    @Test
    void returns409ErrorResponseForIdempotencyConflict() throws Exception {
        when(orchestrator.processPay(any()))
                .thenThrow(new IdempotencyConflictException("TXN-1001", "Conflict"));

        mockMvc.perform(post("/v1/payments/pay")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(VALID_PAY_BODY))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.txnId").value("TXN-1001"))
                .andExpect(jsonPath("$.responseCode").value("U19"));
    }

    @Test
    void getStatusReturns200WhenFoundAnd404WhenMissing() throws Exception {
        when(orchestrator.getStatus("TXN-1001"))
                .thenReturn(sampleResponse(PaymentStatus.COMPLETED, DetailedState.COMPLETED, "00", "OK"));
        when(orchestrator.getStatus("MISSING"))
                .thenThrow(new PaymentNotFoundException("MISSING"));

        mockMvc.perform(get("/v1/payments/TXN-1001"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.txnId").value("TXN-1001"))
                .andExpect(jsonPath("$.status").value("COMPLETED"));

        mockMvc.perform(get("/v1/payments/MISSING"))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.txnId").value("MISSING"))
                .andExpect(jsonPath("$.responseCode").value("U04"));
    }
}
