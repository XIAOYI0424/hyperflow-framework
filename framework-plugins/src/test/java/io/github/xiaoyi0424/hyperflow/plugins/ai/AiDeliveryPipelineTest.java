package io.github.xiaoyi0424.hyperflow.plugins.ai;

import io.github.xiaoyi0424.hyperflow.domain.context.BizContext;
import io.github.xiaoyi0424.hyperflow.domain.exception.BizException;
import io.github.xiaoyi0424.hyperflow.metadata.compile.ModelCompiler;
import io.github.xiaoyi0424.hyperflow.metadata.model.FieldType;
import io.github.xiaoyi0424.hyperflow.spi.auth.Identity;
import io.github.xiaoyi0424.hyperflow.spi.mcp.McpGovernance;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;

/** AI 辅助交付流水线与人工 review 门禁测试。 */
class AiDeliveryPipelineTest {

    private static Identity user(String id) {
        return new Identity(id, "t1", Set.of(), Set.of());
    }

    private static McpGovernance auditOnly(List<Map<String, Object>> events) {
        return new McpGovernance() {
            @Override
            public boolean authorize(Identity caller, String tool) {
                return caller != null;
            }

            @Override
            public <C extends io.github.xiaoyi0424.hyperflow.domain.command.Command, R> R execute(
                    String action, C command, BizContext context,
                    io.github.xiaoyi0424.hyperflow.spi.BusinessHandler<C, R> handler) {
                return handler.handle(command, context);
            }

            @Override
            public void audit(Map<String, Object> event) {
                events.add(event);
            }
        };
    }

    @Test
    void requirementToMetadataAndHandlerSkeletonWithImportWhitelist() {
        List<Map<String, Object>> events = new ArrayList<>();
        AiDraftService service = new AiDraftService(new RuleBasedAiModel(), auditOnly(events));
        String requirement = """
                model: Refund
                tenantScoped: true
                dataPermField: owner_user_id
                expectedQps: 500
                fields: id:LONG:pk, owner_user_id:STRING:required, amount:DECIMAL:required, internal_note:STRING:sensitive
                """;
        AiDraftService.Draft draft = service.generate(requirement, user("alice"));
        assertEquals(AiDraftService.ReviewStatus.PENDING_REVIEW, draft.status());
        assertEquals("Refund", draft.model().name());
        assertTrue(draft.model().tenantScoped());
        assertTrue(draft.model().fields().stream().anyMatch(f -> f.name().equals("tenant_id")));
        assertTrue(draft.plan().ddl().contains("CREATE TABLE t_refund"));
        assertTrue(draft.handlerSource().contains("implements BusinessHandler<"));
        assertTrue(draft.handlerSource().contains("context.tenantId()"));
        assertFalse(draft.handlerSource().contains("@Transactional"));
        assertDoesNotThrow(() -> HandlerSkeletonGenerator.validateImports(draft.handlerSource()));
        assertTrue(draft.suggestion().policy().containsKey("rateLimit.stableQps"));
        assertTrue(draft.suggestion().policy().containsKey("bulkhead.maxConcurrentPerGroup"));
        assertTrue(draft.suggestion().policy().containsKey("timeout.budgetMs"));
        assertEquals("AI_DRAFT_GENERATED", events.get(0).get("kind"));

        assertThrows(IllegalArgumentException.class,
                () -> HandlerSkeletonGenerator.validateImports(
                        "import io.github.xiaoyi0424.hyperflow.stability.pipeline.StabilityPipeline;\n"));
    }

    @Test
    void humanReviewGateSeparatesRequesterAndReviewer() {
        List<Map<String, Object>> events = new ArrayList<>();
        AiDraftService service = new AiDraftService(new RuleBasedAiModel(), auditOnly(events));
        AiDraftService.Draft draft = service.generate(
                "model: Refund\ntenantScoped: true\ndataPermField: owner_user_id\nexpectedQps: 100\n"
                        + "fields: id:LONG:pk, owner_user_id:STRING:required, amount:DECIMAL:required",
                user("alice"));
        String draftId = draft.draftId();

        assertThrows(BizException.class, () -> service.approvedDraft(draftId),
                "未审批草案严禁生效");
        BizException selfApproval = assertThrows(BizException.class,
                () -> service.approve(draftId, user("alice")));
        assertEquals(AiErrorCode.SELF_APPROVAL_FORBIDDEN.code(), selfApproval.errorCode().code());

        AiDraftService.Draft approved = service.approve(draftId, user("bob"));
        assertEquals(AiDraftService.ReviewStatus.APPROVED, approved.status());
        assertEquals("bob", approved.reviewer());
        assertEquals("Refund", service.approvedDraft(draftId).model().name());
        assertTrue(new ModelCompiler().compile(approved.model()).ddl().contains("t_refund"));
        assertTrue(events.stream().anyMatch(e -> "AI_SELF_APPROVAL_REJECTED".equals(e.get("kind"))));
        assertTrue(events.stream().anyMatch(e -> "AI_DRAFT_APPROVED".equals(e.get("kind"))));
    }

    @Test
    void jsonRequirementAndPolicyAdvisorRespectCapacityModel() {
        RuleBasedAiModel ai = new RuleBasedAiModel();
        String json = ai.generate("""
                {"modelName":"Shipment","tenantScoped":false,"expectedQps":1000,
                 "writeRatio":0.5,"writeAmplification":2.0,
                 "fields":[{"name":"id","type":"LONG","primaryKey":true},
                           {"name":"tracking_no","type":"STRING","nullable":false}]}
                """);
        AiDraftService service = new AiDraftService(prompt -> json, auditOnly(new ArrayList<>()));
        AiDraftService.Draft draft = service.generate("ignored", user("alice"));
        assertEquals("Shipment", draft.model().name());
        assertFalse(draft.model().tenantScoped());
        assertTrue(draft.plan().fields().containsKey("tracking_no"));

        PolicyAdvisor.Suggestion suggestion = PolicyAdvisor.suggest(1000, 0.5, 2.0, 200);
        assertEquals(1500L, Long.parseLong(suggestion.policy().get("rateLimit.stableQps")));
        assertEquals(160L, Long.parseLong(suggestion.policy().get("timeout.budgetMs")));
        assertEquals(1500L, suggestion.requiredDbQps());
        assertThrows(IllegalArgumentException.class, () -> PolicyAdvisor.suggest(0, 0.5, 2.0, 200));
        assertEquals(FieldType.STRING, draft.plan().field("tracking_no").orElseThrow().type());
        PolicyAdvisor.Suggestion empty = new PolicyAdvisor.Suggestion(null, null, 0);
        assertTrue(empty.policy().isEmpty());
        assertTrue(empty.rationale().isEmpty());
    }
}
