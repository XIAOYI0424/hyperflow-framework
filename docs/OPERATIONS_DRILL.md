# 运维演练手册（阶段 6.4 · 故障注入 / 灰度回滚 / PITR）

本手册与 `docs/SLO.md` 的故障注入验收清单一一对应。纯 JDK 内核的本地复验由 `mvn -B verify` 中的 `FaultInjectionAcceptanceTest`、`Stage5AcceptanceTest`、`Stage6AcceptanceTest` 与 `Stage6ClosedLoopBenchmarkTest` 覆盖；集群环境复验按下列步骤执行并记录证据。

## 1. 七项故障注入清单

| # | 注入故障 | 操作方式 | 期望行为 | 本地复验 |
|---|---|---|---|---|
| 1 | Redis 宕机 | 停止 Redis 或注入 `FaultInjector.REDIS_DOWN` | 降级直连 DB + 收紧限流保护 DB，业务代码零改动 | `FaultInjectionAcceptanceTest` |
| 2 | MQ 不可用 | 停止 RocketMQ 或注入 `FaultInjector.MQ_DOWN` | Outbox 累积待投递，恢复后补投，不丢不重 | `FaultInjectionAcceptanceTest`、`Stage5AcceptanceTest` |
| 3 | 下游服务超时 | 注入 `FaultInjector.DOWNSTREAM_TIMEOUT` 或人为增加延迟 | 命中超时预算与熔断，走 Fallback，舱壁隔离 | `FaultInjectionAcceptanceTest`、`Stage5AcceptanceTest` |
| 4 | DB 慢查询 | 注入 `FaultInjector.DB_SLOW` | 连接池舱壁限流 + 熔断，核心链路保活 | `FaultInjectionAcceptanceTest` |
| 5 | 元数据服务不可用 | 注入 `FaultInjector.METADATA_DOWN` | 运行节点沿用本地 `ExecutionPlan`（Fail-static） | `FaultInjectionAcceptanceTest`、`Stage5AcceptanceTest` |
| 6 | 单租户流量突刺 | 注入 `FaultInjector.TENANT_SPIKE` | 仅影响该租户舱壁，其他租户 P99 不变 | `FaultInjectionAcceptanceTest`、`Stage5AcceptanceTest` |
| 7 | 单模块发布故障 | 注入 `FaultInjector.MODULE_RELEASE` | 灰度 + 秒级回滚，故障限制在该模块舱壁 | `FaultInjectionAcceptanceTest`、`GatewayRouterTest` |

**集群执行顺序**：先单故障、后组合故障；每次注入前记录黄金四指标基线，注入后检查可用性 99.99%、P99 < 200ms 与错误预算；恢复后确认 Outbox 清零、死信队列与审计完整。

## 2. 灰度发布与一键回滚演练

1. 通过 `GatewayRouter` 将新版本灰度权重设为 10%，观察 5 分钟黄金四指标与告警规则。
2. 逐步提升权重 10% → 30% → 100%；任一步 P99 或错误率越界即触发回滚。
3. 一键回滚：`GatewayRouter.rollback()`（或 `PushConfigCenter.rollbackTo(version)`）恢复上一稳定版本权重与策略快照，目标秒级生效。
4. 验证旧版本舱壁与 Outbox 消费无重复、无丢失；保留演练记录与时间点。

## 3. 备份 + PITR 恢复演练

1. 在隔离恢复环境创建全量备份 + 持续归档（binlog/WAL）。
2. 模拟误删订单表数据，记录故障时间点 `T`。
3. 执行全量恢复 + 增量重放至 `T - 1s`，校验数据一致性与 Outbox/审计记录。
4. 校验应用就绪探针 `/mcp/health` 与 `/openapi.json`，恢复业务流量并归档演练报告。

## 4. 同业务闭环基准口径

使用同一「带权限隔离的订单模块」执行：声明模型 → 写 `BusinessHandler` → 压测 → 配置中心热更新改需求 → 复测。
本地内核基准见 `Stage6ClosedLoopBenchmarkTest`（同订单模块 300 次 × 3 轮：基线 / 热更新 / 回滚，P99 < 200ms、错误率 0、审计 900 条；吞吐随 JIT 预热与机器负载波动，稳定验收口径为错误率 0、P99 < 200ms、审计 900 条）与 `逻辑文档/20261230_阶段5测试验证报告.md` 第四节的 MCP/AI 链路采样；生产外部中间件基准需在集群环境按同一口径复测并归档。

## 5. 准入与冻结规则

- 任一故障注入未达预期行为，禁止进入下一阶段或放量发布。
- 错误预算耗尽即冻结功能发布，只允许稳定性修复（见 `docs/SLO.md`）。
