package com.upiswitch.mockcbs.web;

import com.upiswitch.mockcbs.ledger.MockCbsLedgerService;
import lombok.RequiredArgsConstructor;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/mock/accounts")
@RequiredArgsConstructor
public class MockInspectController {

    private final MockCbsLedgerService ledgerService;

    @GetMapping("/{accountNumber}")
    public ResponseEntity<MockCbsLedgerService.AccountSnapshot> getAccount(
            @PathVariable("accountNumber") String accountNumber) {
        return ledgerService.inspectAccount(accountNumber)
                .map(ResponseEntity::ok)
                .orElseGet(() -> ResponseEntity.notFound().build());
    }
}
