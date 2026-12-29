package io.github.xiaoyi0424.hyperflow.domain.exception;

/**
 * 业务异常：仅表达业务语义，不承载 HTTP 状态码或基础设施细节。
 * 由接入层适配器统一映射为对外错误响应。
 */
public class BizException extends RuntimeException {
    private final ErrorCode errorCode;

    public BizException(ErrorCode errorCode) {
        super(errorCode.message());
        this.errorCode = errorCode;
    }

    public BizException(ErrorCode errorCode, Throwable cause) {
        super(errorCode.message(), cause);
        this.errorCode = errorCode;
    }

    public ErrorCode errorCode() {
        return errorCode;
    }
}
