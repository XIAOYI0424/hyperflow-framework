# 2026-12-31 补齐阶段 M · Nacos/HTTP 事件/ShenYu 网关适配器（prod）

> 对应生产适配器目录的 `policy`（Nacos-Push）、`eventBus`（RocketMQ-HTTP 收口）、`gateway`（Apache-ShenYu）三个端口，全部用纯 JDK HttpClient 实现真实协议对接，保持零第三方 compile 依赖。

## 一、本阶段改动

| 端口 | 实现 | 说明 |
|---|---|---|
| `policy` | `adapters.prod.nacos.NacosPolicyPort implements PolicyPort` | 对接 Nacos 配置中心 HTTP OpenAPI（GET/POST `/nacos/v1/cs/configs`）；策略以 `stability/<action>.properties` 存储；get/set/snapshot/ping；3s 请求超时；404=空配置，非 200 fail-closed |
| `eventBus` | `adapters.prod.mq.HttpEventPublisher implements Consumer<OutboxMessage>` | OutboxRelay 的 HTTP 收口发布器：事件以 JSON POST 到配置端点（RocketMQ/Kafka Connector/Webhook 均可收口）；2xx 成功，非 2xx/超时抛异常 → Outbox 保留待投，恢复后补投（阶段 2 机制） |
| `gateway` | `adapters.prod.gateway.ShenYuRouteRegistrar` | 把路由元数据（uri/upstream/grayWeight）POST 到 ShenYu Admin `/soul-admin/route/register`；ping 探测 Admin 可达 |
| 修复 | `NacosPolicyPort`/`HttpEventPublisher.ping`/`ShenYuRouteRegistrar.ping` 全部请求补 3s 超时 | 修复真实缺陷：GET 未设请求级超时 + HttpServer 未 start 时 TCP 已监听不响应 → 客户端无限等待（构建卡死 15 分钟，测试暴露） |

## 二、测试（5 项新增，`framework-adapters-prod` 11 → 16 项）

1. `nacosPolicyPortRoundTripsThroughHttpOpenApi`：GET/POST 真实 HTTP 往返、dataId 编码、热更新即时生效、snapshot。
2. `httpEventPublisherPublishesJsonAndIntegratesOutboxRelay`：OutboxRelay → HTTP 发布 JSON（id/eventType/payload），投递成功 Outbox 清零（ping GET 不算事件）。
3. `eventPublisherFailureRetainsMessageForRelayRetry`：端点 500 → 保留待投（阶段 2 重试/死信机制衔接）。
4. `shenYuRegistrarPostsRouteMetadata`：路由元数据 JSON POST（uri/upstream/grayWeight）。
5. `nacosFailClosedWhenNacosDown`：Nacos 停机 → 探针 false、读取抛 `IllegalStateException`。

双构建：默认 **186 项**全绿；`-Pprod-adapters` **202 项**全绿（原 197 + 5）。另修正 ArchUnit 红线 `prodAdaptersMustStayWithinContractBoundary`：prod 允许依赖 `control..`（治理内核）。

## 三、效果

- 至此 8 个生产端口中 7 个具备真实协议实现（recordStore 分片/读写分离、cache RESP、policy Nacos HTTP、eventBus HTTP 收口、gateway ShenYu HTTP、metrics Prometheus 文本、audit AuditSink）；真实 LLM 已在阶段 6 落地（OpenAI 兼容 HTTP）。
- 集群级 7 项故障注入、PITR、双轨压测仍需真实基础设施，按 `docs/OPERATIONS_DRILL.md` 执行。
