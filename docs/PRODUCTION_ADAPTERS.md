# 生产适配器映射与配置契约（阶段 6.2）

阶段 0~5 的内核适配器均为纯 JDK 内存实现，用于保证可运行性与可复现测试。生产接入时**只替换实现，不改 SPI 契约**，业务代码与 ArchUnit 红线保持不变。声明式模板见 [`deploy/production-adapters.yaml`](../deploy/production-adapters.yaml)。

## 1. 端口 → 生产实现映射

| SPI 端口 | 生产实现 | 许可证 | 能力 | 降级策略 |
|---|---|---|---|---|
| `RecordStorePort` | ShardingSphere-JDBC | Apache-2.0 | 读写分离、分库分表、租户路由 | 连接池舱壁限流 + 熔断，核心链路保活 |
| `CachePort` | Redis | BSD-3-Clause | 可降级缓存、热点 Key 打散 | 降级直连 DB + 收紧限流保护 DB |
| `OutboxPort` | RocketMQ Transactional Outbox | Apache-2.0 | 本地事务表、至少一次投递 | MQ 不可用持续累积，恢复后补投 |
| `EventBus` | RocketMQ / Kafka | Apache-2.0 | 指数退避重试、死信、消费幂等 | 死信队列，不阻塞受理链路 |
| `PolicyPort` | Nacos Push + Sentinel | Apache-2.0 | 版本化推送、热更新、回滚 | 沿用本地已验证策略快照（Fail-static） |
| `GatewayRouter` | Apache ShenYu | Apache-2.0 | 路径路由、灰度权重、一键回滚 | 灰度权重归零并回滚上一稳定版 |
| `AuditSink` | ELK | Apache-2.0 | traceId 贯通、治理审计留痕 | 本地缓冲，恢复后补写 |
| `MetricsRegistry` | Prometheus + Grafana + SkyWalking | Apache-2.0 | 黄金四指标、告警、链路追踪 | 本地继续采集，恢复后上报 |

## 2. 适配器描述符与健康治理

`ExternalAdapterDescriptor`（`spi.adapter`）声明 `name / port / implementation / license / capabilities`；`AdapterHealthProbe` 提供健康探针；宿主 `AdapterRegistry`（`framework-adapters.adapters.production`）强制：

- 许可证白名单：`MIT` / `Apache-2.0` / `BSD-3-Clause`；AGPL / BSL / SUL 一律拒绝注册。
- 端口覆盖：`strictCoverage=true` 时，必须覆盖全部 `requiredPorts` 才判定 `allHealthy()=true`，供 K8s 就绪探针使用。
- 故障 fail-closed：探针抛异常或返回 false 即判定不健康，不把故障适配器计入可用容量。

## 3. 上线与灰度顺序

1. 依赖许可证扫描通过后，按 `deploy/production-adapters.yaml` 注入宿主配置。
2. 先只读适配器（RecordStore / Cache / Audit / Metrics）灰度，验证黄金四指标与 SLO。
3. 再切 Outbox / EventBus，验证 7 项故障注入清单（尤其 MQ 不可用不丢不重）。
4. 最后切 Policy / Gateway 灰度路由，保留一键回滚开关。
5. 任一环节 P99 超 200ms 或错误预算耗尽，立即冻结功能发布并回滚。

## 4. 边界

适配器实体依赖外部中间件与真实集群，不在纯 JDK 内核 compile 依赖范围内；本契约与注册表保证「替换实现不改契约」和许可证/健康红线在 CI 中可执行。集群故障注入复验、PITR 演练见 `docs/OPERATIONS_DRILL.md`。
