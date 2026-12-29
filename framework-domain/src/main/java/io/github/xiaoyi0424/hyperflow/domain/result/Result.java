package io.github.xiaoyi0424.hyperflow.domain.result;

import io.github.xiaoyi0424.hyperflow.domain.exception.ErrorCode;

import java.util.Objects;
import java.util.Optional;

/**
 * 统一结果封装：领域层可独立使用，不依赖任何框架。
 *
 * @param <T> 成功返回值类型
 */
public final class Result<T> {
    private final boolean success;
    private final T data;
    private final ErrorCode errorCode;
    private final String message;

    private Result(boolean success, T data, ErrorCode errorCode, String message) {
        this.success = success;
        this.data = data;
        this.errorCode = errorCode;
        this.message = message;
    }

    public static <T> Result<T> ok(T data) {
        return new Result<>(true, data, null, null);
    }

    public static <T> Result<T> fail(ErrorCode errorCode) {
        Objects.requireNonNull(errorCode, "errorCode");
        return new Result<>(false, null, errorCode, errorCode.message());
    }

    public static <T> Result<T> fail(ErrorCode errorCode, String message) {
        Objects.requireNonNull(errorCode, "errorCode");
        return new Result<>(false, null, errorCode, message);
    }

    public boolean success() {
        return success;
    }

    public Optional<T> data() {
        return Optional.ofNullable(data);
    }

    public Optional<ErrorCode> errorCode() {
        return Optional.ofNullable(errorCode);
    }

    public Optional<String> message() {
        return Optional.ofNullable(message);
    }
}
