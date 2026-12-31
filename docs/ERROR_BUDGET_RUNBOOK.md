# 错误预算与告警值班 Runbook（阶段 8 · SLO 持续治理）

本文件对应 `docs/SLO.md` 的可用性 99.99% / P99 < 200ms 目标与阶段 8 设计 §2.3，定义发布门禁、告警分级与值班处置流程。

## 1. 错误预算门禁（`ErrorBudgetGate`）

- 以滚动窗口的黄金四指标快照（`MetricsRegistry.snapshot()`）驱动 `observe()`。
- 错误率超过预算（1 - 可用性目标）或 P99 越界时，`allows(FEATURE)` 返回 `false`，冻结功能发布。
- 冻结期仅允许 `STABILITY_FIX` 类发布；预算恢复后方解除冻结。
- 冻结原因通过 `freezeReasons()` 输出（`ERROR_BUDGET_EXHAUSTED` / `P99_SLO_VIOLATION`），供 CI 门禁与值班告警消费。

## 2. 告警分级

| 级别 | 触发条件 | 处置 |
|---|---|---|
| P0（冻结） | 错误预算耗尽 / 可用性跌破 99.99% | 冻结功能发布，仅稳定性修复，启动故障定位 |
| P1（降级） | P99 > 200ms / 单租户舱壁饱和 | 检查限流/舱壁/熔断策略，必要时 killSwitch 或灰度回滚 |
| P2（观察） | 死信堆积 / Outbox 积压 / MCP 越权拒绝率上升 | 补投、排查消费端与权限配置，记录趋势 |

## 3. 混沌演练流水线（`ChaosDrillPipeline`）

- 按周/按版本触发 7 项故障注入，逐项记录 `DrillResult`（故障、是否达预期、恢复耗时、降级说明）与 `report()` 归档。
- 演练仅通过 `FaultInjector` 注入，业务代码零改动；注入后必须恢复故障开关。
- 演练结果与基线比对，任一故障未达 `docs/SLO.md` 预期行为则禁止放量发布。

## 4. 容量与成本校准（`CapacityCalibrator`）

- 按实测 DB QPS、读写比与写放大倒推前端安全 QPS，给出限流/舱壁/超时调优建议。
- 建议经 `PolicyAdvisor` 生成并人工审批后通过 `PushConfigCenter` 热更新生效，禁止自动直改生产策略。

## 5. 值班处置流程

1. 收到告警 → 核对黄金四指标与冻结原因 → 判定级别。
2. P0：冻结发布，按 `docs/OPERATIONS_DRILL.md` 故障清单隔离；必要时 `GatewayRouter` 一键回滚。
3. P1：检查单租户舱壁与限流，确认故障未跨舱壁扩散。
4. P2：补投 Outbox/死信，审计 MCP 拒绝记录。
5. 恢复后归档演练与事件报告，更新 `docs/SLO.md` 校准基线。
