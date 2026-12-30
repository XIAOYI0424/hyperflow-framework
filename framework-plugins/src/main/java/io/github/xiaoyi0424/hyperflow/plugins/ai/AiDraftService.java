package io.github.xiaoyi0424.hyperflow.plugins.ai;

import io.github.xiaoyi0424.hyperflow.domain.exception.BizException;
import io.github.xiaoyi0424.hyperflow.metadata.compile.ExecutionPlan;
import io.github.xiaoyi0424.hyperflow.metadata.compile.ModelCompiler;
import io.github.xiaoyi0424.hyperflow.metadata.model.FieldDef;
import io.github.xiaoyi0424.hyperflow.metadata.model.FieldType;
import io.github.xiaoyi0424.hyperflow.metadata.model.ModelDef;
import io.github.xiaoyi0424.hyperflow.plugins.mcp.JsonCodec;
import io.github.xiaoyi0424.hyperflow.spi.ai.AiModel;
import io.github.xiaoyi0424.hyperflow.spi.auth.Identity;
import io.github.xiaoyi0424.hyperflow.spi.mcp.McpGovernance;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * AI 辅助交付流水线：需求 → 元数据 → BusinessHandler 骨架 + 稳定性策略建议。
 *
 * <p>生成物一律处于 PENDING_REVIEW，必须经过「非提交者本人」人工审批后才可被 MCP 编译生效；
 * 生成与审批事件均通过 McpGovernance 审计，AI 永远不直接修改运行期状态。
 */
public final class AiDraftService {

    public enum ReviewStatus {
        PENDING_REVIEW, APPROVED, REJECTED
    }

    public record Draft(
            String draftId,
            String requester,
            Requirement requirement,
            ModelDef model,
            ExecutionPlan plan,
            String handlerSource,
            PolicyAdvisor.Suggestion suggestion,
            ReviewStatus status,
            String reviewer) {
    }

    private final AiModel aiModel;
    private final ModelCompiler compiler;
    private final HandlerSkeletonGenerator skeletonGenerator;
    private final McpGovernance governance;
    private final Map<String, Draft> drafts = new ConcurrentHashMap<>();

    public AiDraftService(AiModel aiModel, McpGovernance governance) {
        this.aiModel = Objects.requireNonNull(aiModel, "aiModel");
        this.governance = Objects.requireNonNull(governance, "governance");
        this.compiler = new ModelCompiler();
        this.skeletonGenerator = new HandlerSkeletonGenerator();
    }

    /** 需求文本 → 不可信草案（PENDING_REVIEW）。 */
    public Draft generate(String requirementPrompt, Identity requester) {
        if (requester == null) {
            throw new BizException(AiErrorCode.INVALID_REQUIREMENT);
        }
        Map<String, Object> raw;
        try {
            raw = JsonCodec.parseObject(aiModel.generate(requirementPrompt));
        } catch (RuntimeException e) {
            throw new BizException(AiErrorCode.INVALID_REQUIREMENT, e);
        }
        Requirement requirement = parseRequirement(raw);
        ModelDef model = toModelDef(requirement);
        ExecutionPlan plan = compiler.compile(model);
        String handlerSource = skeletonGenerator.generateCommandAndHandler(plan);
        PolicyAdvisor.Suggestion suggestion = PolicyAdvisor.suggest(
                requirement.expectedQps(), requirement.writeRatio(),
                requirement.writeAmplification(), 200);
        String draftId = UUID.randomUUID().toString();
        Draft draft = new Draft(draftId, requester.userId(), requirement, model, plan,
                handlerSource, suggestion, ReviewStatus.PENDING_REVIEW, null);
        drafts.put(draftId, draft);
        governance.audit(Map.of("kind", "AI_DRAFT_GENERATED", "draftId", draftId,
                "requester", requester.userId(), "model", model.name(),
                "status", ReviewStatus.PENDING_REVIEW.name()));
        return draft;
    }

    /** 人工审批：禁止自审，审批人身份必须非空。 */
    public Draft approve(String draftId, Identity reviewer) {
        Draft draft = requireDraft(draftId);
        if (reviewer == null || reviewer.userId() == null || reviewer.userId().isBlank()) {
            throw new BizException(AiErrorCode.SELF_APPROVAL_FORBIDDEN);
        }
        if (draft.status() != ReviewStatus.PENDING_REVIEW) {
            throw new BizException(AiErrorCode.DRAFT_NOT_APPROVED);
        }
        if (reviewer.userId().equals(draft.requester())) {
            governance.audit(Map.of("kind", "AI_SELF_APPROVAL_REJECTED", "draftId", draftId,
                    "reviewer", reviewer.userId()));
            throw new BizException(AiErrorCode.SELF_APPROVAL_FORBIDDEN);
        }
        Draft approved = withStatus(draft, ReviewStatus.APPROVED, reviewer.userId());
        drafts.put(draftId, approved);
        governance.audit(Map.of("kind", "AI_DRAFT_APPROVED", "draftId", draftId,
                "reviewer", reviewer.userId(), "model", draft.plan().modelName()));
        return approved;
    }

    public Draft reject(String draftId, Identity reviewer, String reason) {
        Draft draft = requireDraft(draftId);
        String reviewerId = reviewer == null ? "anonymous" : reviewer.userId();
        Draft rejected = withStatus(draft, ReviewStatus.REJECTED, reviewerId);
        drafts.put(draftId, rejected);
        governance.audit(Map.of("kind", "AI_DRAFT_REJECTED", "draftId", draftId,
                "reviewer", reviewerId, "reason", reason == null ? "" : reason));
        return rejected;
    }

    /** 仅已审批草案可用于模型编译与生效。 */
    public Draft approvedDraft(String draftId) {
        Draft draft = requireDraft(draftId);
        if (draft.status() != ReviewStatus.APPROVED) {
            throw new BizException(AiErrorCode.DRAFT_NOT_APPROVED);
        }
        return draft;
    }

    public Draft get(String draftId) {
        return requireDraft(draftId);
    }

    private Draft requireDraft(String draftId) {
        Draft draft = drafts.get(draftId);
        if (draft == null) {
            throw new IllegalArgumentException("Unknown draft: " + draftId);
        }
        return draft;
    }

    private static Draft withStatus(Draft draft, ReviewStatus status, String reviewer) {
        return new Draft(draft.draftId(), draft.requester(), draft.requirement(), draft.model(),
                draft.plan(), draft.handlerSource(), draft.suggestion(), status, reviewer);
    }

    private static Requirement parseRequirement(Map<String, Object> raw) {
        String modelName = str(raw.get("modelName"));
        boolean tenantScoped = Boolean.TRUE.equals(raw.get("tenantScoped"));
        String dataPermField = str(raw.get("dataPermField"));
        long expectedQps = raw.get("expectedQps") == null ? 100 : ((Number) raw.get("expectedQps")).longValue();
        double writeRatio = raw.get("writeRatio") == null ? 0.3 : ((Number) raw.get("writeRatio")).doubleValue();
        double writeAmplification = raw.get("writeAmplification") == null
                ? 1.5 : ((Number) raw.get("writeAmplification")).doubleValue();
        Object rawFields = raw.get("fields");
        if (!(rawFields instanceof List<?> list)) {
            throw new BizException(AiErrorCode.INVALID_REQUIREMENT);
        }
        List<Requirement.FieldSpec> fields = new ArrayList<>();
        for (Object item : list) {
            if (!(item instanceof Map<?, ?> map)) {
                throw new BizException(AiErrorCode.INVALID_REQUIREMENT);
            }
            Map<String, Object> field = new LinkedHashMap<>();
            map.forEach((k, v) -> field.put(String.valueOf(k), v));
            fields.add(new Requirement.FieldSpec(
                    str(field.get("name")),
                    FieldType.valueOf(str(field.get("type"))),
                    Boolean.TRUE.equals(field.get("primaryKey")),
                    Boolean.TRUE.equals(field.get("nullable")),
                    Boolean.TRUE.equals(field.get("sensitive")),
                    str(field.get("label"))));
        }
        return new Requirement(modelName, fields, tenantScoped, dataPermField,
                expectedQps, writeRatio, writeAmplification);
    }

    private static ModelDef toModelDef(Requirement requirement) {
        List<FieldDef> fields = new ArrayList<>();
        for (Requirement.FieldSpec spec : requirement.fields()) {
            FieldDef base = spec.primaryKey()
                    ? FieldDef.pk(spec.name(), spec.type())
                    : new FieldDef(spec.name(), spec.type(), false, spec.nullable(),
                            false, false, spec.sensitive(), spec.label());
            fields.add(base);
        }
        if (requirement.tenantScoped() && fields.stream().noneMatch(f -> f.name().equals("tenant_id"))) {
            fields.add(FieldDef.of("tenant_id", FieldType.STRING).required().withIndex());
        }
        return new ModelDef(requirement.modelName(), 1, requirement.tenantScoped(),
                requirement.dataPermField(), 0, fields);
    }

    private static String str(Object value) {
        return value == null ? null : String.valueOf(value);
    }
}
