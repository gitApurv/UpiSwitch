package com.upiswitch.mockcbs.web;

import com.upiswitch.mockcbs.config.MockCbsProperties;
import com.upiswitch.mockcbs.ledger.MockCbsLedgerService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@WebMvcTest({MockCbsController.class, MockInspectController.class})
@EnableConfigurationProperties(MockCbsProperties.class)
@Import(MockCbsLedgerService.class)
@ActiveProfiles("cbs-hdfc")
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_EACH_TEST_METHOD)
class MockCbsControllerTest {

    @Autowired
    private MockMvc mockMvc;

    @Test
    void debitsAccountDecrementsBalanceAndReplaysIdempotently() throws Exception {
        String body = """
                {
                  "txnId": "TXN-D1",
                  "rrn": "636210000001",
                  "accountNumber": "1000000001",
                  "ifsc": "HDFC0001234",
                  "amountPaise": 10000,
                  "currency": "INR",
                  "counterpartyVpa": "bob@beta",
                  "note": "Dinner",
                  "timestamp": "2026-12-29T10:00:00Z"
                }
                """;

        String firstResponse = mockMvc.perform(post("/v1/cbs/debit")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.txnId").value("TXN-D1"))
                .andExpect(jsonPath("$.status").value("SUCCESS"))
                .andExpect(jsonPath("$.responseCode").value("00"))
                .andExpect(jsonPath("$.cbsRefId").isNotEmpty())
                .andReturn().getResponse().getContentAsString();

        // Replay must return same cbsRefId and NOT debit again
        String cbsRefId = com.jayway.jsonpath.JsonPath.read(firstResponse, "$.cbsRefId");
        mockMvc.perform(post("/v1/cbs/debit")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.cbsRefId").value(cbsRefId))
                .andExpect(jsonPath("$.status").value("SUCCESS"));

        mockMvc.perform(get("/mock/accounts/1000000001"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.balancePaise").value(990000));
    }

    @Test
    void declinesDebitWithInsufficientFunds() throws Exception {
        mockMvc.perform(post("/v1/cbs/debit")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                  "txnId": "TXN-D2",
                                  "rrn": "636210000002",
                                  "accountNumber": "1000000002",
                                  "ifsc": "HDFC0001234",
                                  "amountPaise": 5000,
                                  "currency": "INR",
                                  "counterpartyVpa": "bob@beta",
                                  "timestamp": "2026-12-29T10:00:00Z"
                                }
                                """))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("FAILED"))
                .andExpect(jsonPath("$.responseCode").value("U51"));

        mockMvc.perform(get("/mock/accounts/1000000002"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.balancePaise").value(500));
    }

    @Test
    void creditsAccountIncrementsBalanceAndReplaysIdempotently() throws Exception {
        String body = """
                {
                  "txnId": "TXN-C1",
                  "rrn": "636210000003",
                  "accountNumber": "1000000001",
                  "ifsc": "HDFC0001234",
                  "amountPaise": 2500,
                  "currency": "INR",
                  "counterpartyVpa": "bob@beta",
                  "timestamp": "2026-12-29T10:00:00Z"
                }
                """;

        String first = mockMvc.perform(post("/v1/cbs/credit")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("SUCCESS"))
                .andExpect(jsonPath("$.responseCode").value("00"))
                .andReturn().getResponse().getContentAsString();

        String ref = com.jayway.jsonpath.JsonPath.read(first, "$.cbsRefId");
        mockMvc.perform(post("/v1/cbs/credit")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.cbsRefId").value(ref));

        mockMvc.perform(get("/mock/accounts/1000000001"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.balancePaise").value(1002500));
    }

    @Test
    void reversesDebitRestoresBalanceAndReplaysIdempotently() throws Exception {
        String debitResp = mockMvc.perform(post("/v1/cbs/debit")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                  "txnId": "TXN-R1",
                                  "rrn": "636210000004",
                                  "accountNumber": "1000000001",
                                  "ifsc": "HDFC0001234",
                                  "amountPaise": 2500,
                                  "currency": "INR",
                                  "counterpartyVpa": "frozen@beta",
                                  "timestamp": "2026-12-29T10:00:00Z"
                                }
                                """))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("SUCCESS"))
                .andReturn().getResponse().getContentAsString();

        String debitRef = com.jayway.jsonpath.JsonPath.read(debitResp, "$.cbsRefId");
        String reversalBody = """
                {
                  "txnId": "TXN-R1",
                  "rrn": "636210000004",
                  "originalDebitCbsRefId": "%s",
                  "accountNumber": "1000000001",
                  "ifsc": "HDFC0001234",
                  "amountPaise": 2500,
                  "currency": "INR",
                  "reason": "U31",
                  "timestamp": "2026-12-29T10:00:01Z"
                }
                """.formatted(debitRef);

        String revResp = mockMvc.perform(post("/v1/cbs/reversal")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(reversalBody))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("SUCCESS"))
                .andExpect(jsonPath("$.responseCode").value("00"))
                .andReturn().getResponse().getContentAsString();

        String revRef = com.jayway.jsonpath.JsonPath.read(revResp, "$.cbsRefId");
        mockMvc.perform(post("/v1/cbs/reversal")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(reversalBody))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.cbsRefId").value(revRef));

        mockMvc.perform(get("/mock/accounts/1000000001"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.balancePaise").value(1000000));
    }

    @Test
    void returnsU04WhenReversingUnknownTxn() throws Exception {
        mockMvc.perform(post("/v1/cbs/reversal")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                  "txnId": "TXN-UNKNOWN",
                                  "rrn": "636210000005",
                                  "originalDebitCbsRefId": "HDFC-DR-NOPE",
                                  "accountNumber": "1000000001",
                                  "ifsc": "HDFC0001234",
                                  "amountPaise": 1000,
                                  "currency": "INR",
                                  "reason": "U31",
                                  "timestamp": "2026-12-29T10:00:01Z"
                                }
                                """))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("FAILED"))
                .andExpect(jsonPath("$.responseCode").value("U04"));
    }

    @Test
    void failsReversalWhenAccountConfiguredWithFailReversal() throws Exception {
        String debitResp = mockMvc.perform(post("/v1/cbs/debit")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                  "txnId": "TXN-RF1",
                                  "rrn": "636210000006",
                                  "accountNumber": "1000000998",
                                  "ifsc": "HDFC0001234",
                                  "amountPaise": 1000,
                                  "currency": "INR",
                                  "counterpartyVpa": "revfail@beta",
                                  "timestamp": "2026-12-29T10:00:00Z"
                                }
                                """))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("SUCCESS"))
                .andReturn().getResponse().getContentAsString();

        String debitRef = com.jayway.jsonpath.JsonPath.read(debitResp, "$.cbsRefId");
        mockMvc.perform(post("/v1/cbs/reversal")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                  "txnId": "TXN-RF1",
                                  "rrn": "636210000006",
                                  "originalDebitCbsRefId": "%s",
                                  "accountNumber": "1000000998",
                                  "ifsc": "HDFC0001234",
                                  "amountPaise": 1000,
                                  "currency": "INR",
                                  "reason": "U31",
                                  "timestamp": "2026-12-29T10:00:01Z"
                                }
                                """.formatted(debitRef)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("FAILED"))
                .andExpect(jsonPath("$.responseCode").value("U96"));
    }

    @Test
    void returns404WhenInspectingMissingAccount() throws Exception {
        mockMvc.perform(get("/mock/accounts/9999999999"))
                .andExpect(status().isNotFound());
    }

    @Test
    void checkStatusReturnsNotFoundSuccessAndFailed() throws Exception {
        // Absent -> NOT_FOUND
        mockMvc.perform(post("/v1/cbs/status")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"txnId": "TXN-ST-NONE", "rrn": "636210000010", "operation": "DEBIT"}
                                """))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("NOT_FOUND"))
                .andExpect(jsonPath("$.responseCode").value("U04"));

        // Debit success -> SUCCESS with matching ref
        String debitResp = mockMvc.perform(post("/v1/cbs/debit")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                  "txnId": "TXN-ST-OK",
                                  "rrn": "636210000011",
                                  "accountNumber": "1000000001",
                                  "ifsc": "HDFC0001234",
                                  "amountPaise": 500,
                                  "currency": "INR",
                                  "counterpartyVpa": "bob@beta",
                                  "timestamp": "2026-12-29T10:00:00Z"
                                }
                                """))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();
        String ref = com.jayway.jsonpath.JsonPath.read(debitResp, "$.cbsRefId");

        mockMvc.perform(post("/v1/cbs/status")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"txnId": "TXN-ST-OK", "rrn": "636210000011", "operation": "DEBIT"}
                                """))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("SUCCESS"))
                .andExpect(jsonPath("$.cbsRefId").value(ref))
                .andExpect(jsonPath("$.responseCode").value("00"));

        // Debit decline -> FAILED with U51
        mockMvc.perform(post("/v1/cbs/debit")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                  "txnId": "TXN-ST-FAIL",
                                  "rrn": "636210000012",
                                  "accountNumber": "1000000002",
                                  "ifsc": "HDFC0001234",
                                  "amountPaise": 99999,
                                  "currency": "INR",
                                  "counterpartyVpa": "bob@beta",
                                  "timestamp": "2026-12-29T10:00:00Z"
                                }
                                """))
                .andExpect(status().isOk());

        mockMvc.perform(post("/v1/cbs/status")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"txnId": "TXN-ST-FAIL", "rrn": "636210000012", "operation": "DEBIT"}
                                """))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("FAILED"))
                .andExpect(jsonPath("$.responseCode").value("U51"));
    }
}
