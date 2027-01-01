package com.upiswitch.contracts.api;

import com.upiswitch.contracts.dto.psp.VpaResolveRequest;
import com.upiswitch.contracts.dto.psp.VpaResolveResponse;
import jakarta.validation.Valid;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.service.annotation.HttpExchange;
import org.springframework.web.service.annotation.PostExchange;

@HttpExchange("/v1/psp")
public interface PspApi {

    @PostExchange("/vpa/resolve")
    VpaResolveResponse resolveVpa(@Valid @RequestBody VpaResolveRequest request);
}
