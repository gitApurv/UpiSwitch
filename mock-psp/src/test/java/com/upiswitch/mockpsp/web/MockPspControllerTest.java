package com.upiswitch.mockpsp.web;

import com.upiswitch.mockpsp.config.MockPspProperties;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.http.MediaType;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@WebMvcTest(MockPspController.class)
@EnableConfigurationProperties(MockPspProperties.class)
@ActiveProfiles("psp-beta")
class MockPspControllerTest {

    @Autowired
    private MockMvc mockMvc;

    @Test
    void resolvesActiveVpaCaseInsensitively() throws Exception {
        mockMvc.perform(post("/v1/psp/vpa/resolve")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"txnId": "TXN-1001", "vpa": "  Bob@BETA  "}
                                """))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.txnId").value("TXN-1001"))
                .andExpect(jsonPath("$.vpa").value("bob@beta"))
                .andExpect(jsonPath("$.status").value("ACTIVE"))
                .andExpect(jsonPath("$.accountNumber").value("2000000001"))
                .andExpect(jsonPath("$.ifsc").value("ICIC0005678"))
                .andExpect(jsonPath("$.holderName").value("Bob Verma"))
                .andExpect(jsonPath("$.responseCode").value("00"));
    }

    @Test
    void returnsNotFoundForUnknownVpa() throws Exception {
        mockMvc.perform(post("/v1/psp/vpa/resolve")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"txnId": "TXN-1002", "vpa": "nobody@beta"}
                                """))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.txnId").value("TXN-1002"))
                .andExpect(jsonPath("$.vpa").value("nobody@beta"))
                .andExpect(jsonPath("$.status").value("NOT_FOUND"))
                .andExpect(jsonPath("$.accountNumber").doesNotExist())
                .andExpect(jsonPath("$.responseCode").value("U28"));
    }

    @Test
    void returnsInactiveForInactiveVpa() throws Exception {
        mockMvc.perform(post("/v1/psp/vpa/resolve")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"txnId": "TXN-1003", "vpa": "inactive@beta"}
                                """))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.txnId").value("TXN-1003"))
                .andExpect(jsonPath("$.vpa").value("inactive@beta"))
                .andExpect(jsonPath("$.status").value("INACTIVE"))
                .andExpect(jsonPath("$.accountNumber").doesNotExist())
                .andExpect(jsonPath("$.responseCode").value("U29"));
    }

    @Test
    void rejectsBlankVpaWith400() throws Exception {
        mockMvc.perform(post("/v1/psp/vpa/resolve")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"txnId": "TXN-1004", "vpa": "   "}
                                """))
                .andExpect(status().isBadRequest());
    }
}
