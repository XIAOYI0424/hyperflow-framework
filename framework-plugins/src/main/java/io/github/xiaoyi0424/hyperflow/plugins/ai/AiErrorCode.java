package io.github.xiaoyi0424.hyperflow.plugins.ai;

import io.github.xiaoyi0424.hyperflow.domain.exception.ErrorCode;

/** AI / MCP 插件标准错误码：由宿主接入层统一映射为对外响应。 */
public enum AiErrorCode implements ErrorCode {
    INVALID_REQUIREMENT("AI.INVALID_REQUIREMENT", "invalid AI requirement"),
    DRAFT_NOT_APPROVED("AI.DRAFT_NOT_APPROVED", "generated artifact requires human review"),
    SELF_APPROVAL_FORBIDDEN("AI.SELF_APPROVAL_FORBIDDEN", "reviewer must differ from requester"),
    MCP_FORBIDDEN("MCP.FORBIDDEN", "caller lacks permission for MCP tool"),
    MCP_UNKNOWN_TOOL("MCP.UNKNOWN_TOOL", "unknown MCP tool"),
    MCP_INVALID_ARGUMENT("MCP.INVALID_ARGUMENT", "invalid MCP tool argument");

    private final String code;
    private final String message;

    AiErrorCode(String code, String message) {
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
