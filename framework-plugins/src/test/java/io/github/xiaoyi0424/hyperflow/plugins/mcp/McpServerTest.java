package io.github.xiaoyi0424.hyperflow.plugins.mcp;

import io.github.xiaoyi0424.hyperflow.domain.context.BizContext;
import io.github.xiaoyi0424.hyperflow.spi.auth.Identity;
import io.github.xiaoyi0424.hyperflow.spi.mcp.McpRequest;
import io.github.xiaoyi0424.hyperflow.spi.mcp.McpResult;
import io.github.xiaoyi0424.hyperflow.spi.mcp.McpTool;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;

/** MCP JSON-RPC 2.0 契约与权限过滤测试。 */
class McpServerTest {

    private static Identity identity(String userId, String permission) {
        return new Identity(userId, "t1", Set.of(), Set.of(permission));
    }

    private static McpTool echoTool(List<String> executed) {
        return new McpTool() {
            @Override
            public String name() {
                return "echo.ping";
            }

            @Override
            public String description() {
                return "Echo ping";
            }

            @Override
            public Map<String, Object> inputSchema() {
                return Map.of("type", "object", "properties", Map.of("msg", Map.of("type", "string")));
            }

            @Override
            public McpResult call(McpRequest request) {
                executed.add(request.context().tenantId());
                return McpResult.ok(Map.of("echo", request.arguments().getOrDefault("msg", "")));
            }
        };
    }

    @Test
    void initializeListAndCallRespectCallerPermissions() {
        List<String> executed = new ArrayList<>();
        List<Map<String, Object>> audits = new ArrayList<>();
        McpServer server = new McpServer(new io.github.xiaoyi0424.hyperflow.spi.mcp.McpGovernance() {
            @Override
            public boolean authorize(Identity caller, String tool) {
                return caller != null && caller.permissions().contains("mcp." + tool);
            }

            @Override
            public <C extends io.github.xiaoyi0424.hyperflow.domain.command.Command, R> R execute(
                    String action, C command, BizContext context,
                    io.github.xiaoyi0424.hyperflow.spi.BusinessHandler<C, R> handler) {
                return handler.handle(command, context);
            }

            @Override
            public void audit(Map<String, Object> event) {
                audits.add(event);
            }
        });
        server.register(echoTool(executed));
        BizContext ctx = BizContext.of("t1", "alice", "trace-1", "req-1");

        String init = server.handle("{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"initialize\"}",
                identity("alice", ""), ctx);
        assertTrue(init.contains(McpServer.PROTOCOL_VERSION));
        assertTrue(init.contains("plugin-ai-mcp"));

        String allowedList = server.handle("{\"jsonrpc\":\"2.0\",\"id\":2,\"method\":\"tools/list\"}",
                identity("alice", "mcp.echo.ping"), ctx);
        assertTrue(allowedList.contains("echo.ping"));

        String deniedList = server.handle("{\"jsonrpc\":\"2.0\",\"id\":3,\"method\":\"tools/list\"}",
                identity("bob", "mcp.other"), ctx);
        assertFalse(deniedList.contains("echo.ping"), "无权限工具不得出现在 tools/list");

        String deniedCall = server.handle("""
                {"jsonrpc":"2.0","id":4,"method":"tools/call","params":{"name":"echo.ping","arguments":{"msg":"hi"}}}
                """, identity("bob", "mcp.other"), ctx);
        assertTrue(deniedCall.contains("MCP.FORBIDDEN"));
        assertTrue(deniedCall.contains("\"isError\":true"));
        assertEquals(0, executed.size());
        assertTrue(audits.stream().anyMatch(a -> "MCP_FORBIDDEN".equals(a.get("kind"))));

        String allowedCall = server.handle("""
                {"jsonrpc":"2.0","id":5,"method":"tools/call","params":{"name":"echo.ping","arguments":{"msg":"hi"}}}
                """, identity("alice", "mcp.echo.ping"), ctx);
        assertTrue(allowedCall.contains("\"echo\":\"hi\""));
        assertTrue(allowedCall.contains("\"isError\":false"));
        assertEquals(List.of("t1"), executed);

        String unknown = server.handle("""
                {"jsonrpc":"2.0","id":6,"method":"tools/call","params":{"name":"missing","arguments":{}}}
                """, identity("alice", "mcp.echo.ping"), ctx);
        assertTrue(unknown.contains("MCP.UNKNOWN_TOOL"));

        String parseError = server.handle("{broken", identity("alice", "mcp.echo.ping"), ctx);
        assertTrue(parseError.contains("-32700"));
    }
}
