package com.upiswitch.core.registry.cbs;

import com.upiswitch.contracts.api.CbsApi;

import java.util.List;
import java.util.Optional;

public interface CbsRegistry {

    Optional<CbsEntry> findActive(String bankCode);

    List<CbsEntry> findAll();

    CbsApi clientFor(CbsEntry entry);
}
