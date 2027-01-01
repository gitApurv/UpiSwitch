package com.upiswitch.contracts.api;

import com.upiswitch.contracts.dto.cbs.CbsCreditRequest;
import com.upiswitch.contracts.dto.cbs.CbsDebitRequest;
import com.upiswitch.contracts.dto.cbs.CbsReversalRequest;
import com.upiswitch.contracts.dto.cbs.CbsTxnResponse;
import com.upiswitch.contracts.dto.cbs.CbsTxnStatusRequest;
import com.upiswitch.contracts.dto.cbs.CbsTxnStatusResponse;
import jakarta.validation.Valid;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.service.annotation.HttpExchange;
import org.springframework.web.service.annotation.PostExchange;

@HttpExchange("/v1/cbs")
public interface CbsApi {

    @PostExchange("/debit")
    CbsTxnResponse debit(@Valid @RequestBody CbsDebitRequest request);

    @PostExchange("/credit")
    CbsTxnResponse credit(@Valid @RequestBody CbsCreditRequest request);

    @PostExchange("/reversal")
    CbsTxnResponse reverse(@Valid @RequestBody CbsReversalRequest request);

    @PostExchange("/status")
    CbsTxnStatusResponse checkStatus(@Valid @RequestBody CbsTxnStatusRequest request);
}
