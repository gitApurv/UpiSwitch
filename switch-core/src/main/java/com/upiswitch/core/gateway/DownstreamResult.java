package com.upiswitch.core.gateway;

public sealed interface DownstreamResult<T>
                permits DownstreamResult.Ok,
                DownstreamResult.ClientError,
                DownstreamResult.ConnectFailure,
                DownstreamResult.Ambiguous {

        long latencyMs();

        record Ok<T>(T body, int httpStatus, long latencyMs) implements DownstreamResult<T> {
        }

        record ClientError<T>(int httpStatus, String detail, long latencyMs) implements DownstreamResult<T> {
        }

        record ConnectFailure<T>(String detail, long latencyMs) implements DownstreamResult<T> {
        }

        record Ambiguous<T>(Integer httpStatus, String detail, long latencyMs) implements DownstreamResult<T> {
        }
}
