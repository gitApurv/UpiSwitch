package com.upiswitch.mockcbs.web;

import com.upiswitch.mockcbs.config.MockCbsProperties;
import com.upiswitch.mockcbs.ledger.MockCbsLedgerService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@WebMvcTest({MockCbsController.class, MockInspectController.class})
@EnableConfigurationProperties(MockCbsProperties.class)
@Import(MockCbsLedgerService.class)
@ActiveProfiles("cbs-icic")
class MockCbsIcicControllerTest {

    @Autowired
    private MockMvc mockMvc;

    @Test
    void declinesCreditOnFrozenAccountWithU31() throws Exception {
        mockMvc.perform(post("/v1/cbs/credit")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                  "txnId": "TXN-FRZ-1",
                                  "rrn": "636210000099",
                                  "accountNumber": "2000000999",
                                  "ifsc": "ICIC0005678",
                                  "amountPaise": 2500,
                                  "currency": "INR",
                                  "counterpartyVpa": "alice@alpha",
                                  "timestamp": "2026-12-29T10:00:00Z"
                                }
                                """))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("FAILED"))
                .andExpect(jsonPath("$.responseCode").value("U31"));
    }
}
