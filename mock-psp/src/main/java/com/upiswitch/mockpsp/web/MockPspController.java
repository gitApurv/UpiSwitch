package com.upiswitch.mockpsp.web;

import com.upiswitch.contracts.api.PspApi;
import com.upiswitch.contracts.dto.psp.VpaResolveRequest;
import com.upiswitch.contracts.dto.psp.VpaResolveResponse;
import com.upiswitch.contracts.enums.ResponseCode;
import com.upiswitch.contracts.enums.VpaStatus;
import com.upiswitch.mockpsp.config.MockPspProperties;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.web.bind.annotation.RestController;

@Slf4j
@RestController
@RequiredArgsConstructor
public class MockPspController implements PspApi {

    private final MockPspProperties properties;

    @Override
    public VpaResolveResponse resolveVpa(VpaResolveRequest request) {
        String normalizedVpa = MockPspProperties.normalize(request.vpa());
        var entryOpt = properties.findByVpa(normalizedVpa);

        if (entryOpt.isEmpty()) {
            log.info("[psp-{}] resolve txnId={} vpa={} -> NOT_FOUND",
                    properties.getHandle(), request.txnId(), normalizedVpa);
            return new VpaResolveResponse(
                    request.txnId(),
                    normalizedVpa,
                    VpaStatus.NOT_FOUND,
                    null,
                    null,
                    null,
                    ResponseCode.PAYEE_VPA_NOT_FOUND.getCode(),
                    ResponseCode.PAYEE_VPA_NOT_FOUND.getDefaultMessage());
        }

        MockPspProperties.VpaEntry entry = entryOpt.get();
        if (entry.status() == VpaStatus.INACTIVE) {
            log.info("[psp-{}] resolve txnId={} vpa={} -> INACTIVE",
                    properties.getHandle(), request.txnId(), normalizedVpa);
            return new VpaResolveResponse(
                    request.txnId(),
                    normalizedVpa,
                    VpaStatus.INACTIVE,
                    null,
                    null,
                    null,
                    ResponseCode.PAYEE_VPA_INACTIVE.getCode(),
                    ResponseCode.PAYEE_VPA_INACTIVE.getDefaultMessage());
        }

        if (entry.status() != VpaStatus.ACTIVE) {
            log.info("[psp-{}] resolve txnId={} vpa={} -> {} (treating as NOT_FOUND)",
                    properties.getHandle(), request.txnId(), normalizedVpa, entry.status());
            return new VpaResolveResponse(
                    request.txnId(),
                    normalizedVpa,
                    VpaStatus.NOT_FOUND,
                    null,
                    null,
                    null,
                    ResponseCode.PAYEE_VPA_NOT_FOUND.getCode(),
                    ResponseCode.PAYEE_VPA_NOT_FOUND.getDefaultMessage());
        }

        log.info("[psp-{}] resolve txnId={} vpa={} -> ACTIVE ({}/{})",
                properties.getHandle(), request.txnId(), normalizedVpa, entry.ifsc(), entry.accountNumber());
        return new VpaResolveResponse(
                request.txnId(),
                normalizedVpa,
                VpaStatus.ACTIVE,
                entry.accountNumber(),
                entry.ifsc(),
                entry.holderName(),
                ResponseCode.SUCCESS.getCode(),
                ResponseCode.SUCCESS.getDefaultMessage());
    }
}
