package com.upiswitch.core.registry.psp;

import com.upiswitch.contracts.api.PspApi;

import java.util.List;
import java.util.Optional;

public interface PspRegistry {

    Optional<PspEntry> findActive(String handle);

    List<PspEntry> findAll();

    PspApi clientFor(PspEntry entry);
}
