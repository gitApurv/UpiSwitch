package com.upiswitch.contracts;

import com.upiswitch.contracts.enums.DetailedState;
import com.upiswitch.contracts.enums.PaymentStatus;
import com.upiswitch.contracts.support.PaymentStatusMapper;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;

import static org.assertj.core.api.Assertions.assertThat;

class PaymentStatusMapperTest {

    @Test
    void mapsCompletedState() {
        assertThat(PaymentStatusMapper.toPaymentStatus(DetailedState.COMPLETED))
                .isEqualTo(PaymentStatus.COMPLETED);
        assertThat(PaymentStatusMapper.toHttpStatus(DetailedState.COMPLETED))
                .isEqualTo(HttpStatus.OK);
        assertThat(PaymentStatusMapper.isInFlight(DetailedState.COMPLETED))
                .isFalse();
    }

    @Test
    void mapsTerminalPostDebitFailures() {
        for (DetailedState state : new DetailedState[]{DetailedState.DEBIT_FAILED, DetailedState.REVERSED}) {
            assertThat(PaymentStatusMapper.toPaymentStatus(state)).isEqualTo(PaymentStatus.FAILED);
            assertThat(PaymentStatusMapper.toHttpStatus(state)).isEqualTo(HttpStatus.OK);
            assertThat(PaymentStatusMapper.isInFlight(state)).isFalse();
        }
    }

    @Test
    void mapsPreDebitPersistedFailuresTo422() {
        for (DetailedState state : new DetailedState[]{
                DetailedState.ROUTING_FAILED,
                DetailedState.VPA_FAILED,
                DetailedState.REJECTED
        }) {
            assertThat(PaymentStatusMapper.toPaymentStatus(state)).isEqualTo(PaymentStatus.FAILED);
            assertThat(PaymentStatusMapper.toHttpStatus(state).value()).isEqualTo(422);
            assertThat(PaymentStatusMapper.isInFlight(state)).isFalse();
        }
    }

    @Test
    void mapsInFlightPendingStatesTo202() {
        for (DetailedState state : new DetailedState[]{
                DetailedState.INITIATED,
                DetailedState.DEBIT_PENDING,
                DetailedState.DEBIT_UNKNOWN,
                DetailedState.DEBITED,
                DetailedState.CREDIT_PENDING,
                DetailedState.CREDIT_UNKNOWN,
                DetailedState.CREDIT_FAILED,
                DetailedState.REVERSAL_PENDING,
                DetailedState.REVERSAL_UNKNOWN
        }) {
            assertThat(PaymentStatusMapper.toPaymentStatus(state)).isEqualTo(PaymentStatus.PENDING);
            assertThat(PaymentStatusMapper.toHttpStatus(state)).isEqualTo(HttpStatus.ACCEPTED);
            assertThat(PaymentStatusMapper.isInFlight(state)).isTrue();
        }
    }

    @Test
    void mapsReversalFailedToPendingAndNotInFlight() {
        assertThat(PaymentStatusMapper.toPaymentStatus(DetailedState.REVERSAL_FAILED))
                .isEqualTo(PaymentStatus.PENDING);
        assertThat(PaymentStatusMapper.toHttpStatus(DetailedState.REVERSAL_FAILED))
                .isEqualTo(HttpStatus.ACCEPTED);
        assertThat(PaymentStatusMapper.isInFlight(DetailedState.REVERSAL_FAILED))
                .isFalse();
    }

    @Test
    void coversEveryDetailedStateValue() {
        for (DetailedState state : DetailedState.values()) {
            assertThat(PaymentStatusMapper.toPaymentStatus(state)).isNotNull();
            assertThat(PaymentStatusMapper.toHttpStatus(state)).isNotNull();
        }
    }
}
