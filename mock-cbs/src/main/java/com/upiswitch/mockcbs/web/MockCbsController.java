package com.upiswitch.mockcbs.web;

import com.upiswitch.contracts.api.CbsApi;
import com.upiswitch.contracts.dto.cbs.CbsCreditRequest;
import com.upiswitch.contracts.dto.cbs.CbsDebitRequest;
import com.upiswitch.contracts.dto.cbs.CbsReversalRequest;
import com.upiswitch.contracts.dto.cbs.CbsTxnResponse;
import com.upiswitch.contracts.dto.cbs.CbsTxnStatusRequest;
import com.upiswitch.contracts.dto.cbs.CbsTxnStatusResponse;
import com.upiswitch.mockcbs.ledger.MockCbsLedgerService;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequiredArgsConstructor
public class MockCbsController implements CbsApi {

    private final MockCbsLedgerService ledgerService;

    @Override
    public CbsTxnResponse debit(CbsDebitRequest request) {
        return ledgerService.debit(request);
    }

    @Override
    public CbsTxnResponse credit(CbsCreditRequest request) {
        return ledgerService.credit(request);
    }

    @Override
    public CbsTxnResponse reverse(CbsReversalRequest request) {
        return ledgerService.reverse(request);
    }

    @Override
    public CbsTxnStatusResponse checkStatus(CbsTxnStatusRequest request) {
        return ledgerService.checkStatus(request);
    }
}
