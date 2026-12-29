package io.github.xiaoyi0424.hyperflow.stability;

import io.github.xiaoyi0424.hyperflow.domain.exception.ErrorCode;

/** 稳定性底座标准错误码：由接入层统一映射为对外响应。 */
public enum StabilityErrorCode implements ErrorCode {
    TIMEOUT("STABILITY.TIMEOUT", "request deadline exceeded"),
    BULKHEAD_FULL("STABILITY.BULKHEAD_FULL", "bulkhead capacity exhausted"),
    CIRCUIT_OPEN("STABILITY.CIRCUIT_OPEN", "circuit breaker open"),
    RATE_LIMITED("STABILITY.RATE_LIMITED", "rate limit exceeded"),
    KILL_SWITCH("STABILITY.KILL_SWITCH", "action disabled by kill switch");

    private final String code;
    private final String message;

    StabilityErrorCode(String code, String message) {
        this.code = code;
        this.message = message;
    }

    @Override
    public String code() {
        return code;
    }

    @Override
    public String message() {
        return message;
    }
}
