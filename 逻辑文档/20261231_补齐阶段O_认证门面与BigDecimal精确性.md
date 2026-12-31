# 2026-12-31 补齐阶段 O · 认证门面统一与 JSON BigDecimal 精确性

> 针对补齐后评估报告指出的「认证入口未统一」与「JSON 数字精度丢失」两项。

## 一、本阶段改动

| 项 | 实现 | 说明 |
|---|---|---|
| 统一认证门面 | `adapters.auth.UnifiedTokenVerifier` | 按 JWT 头部 `alg` 字段自动路由到 HS256（`JwtTokenService`）或 RS256（`JwksTokenVerifier`），业务代码只依赖此门面 |
| JSON BigDecimal | `control.json.JsonCodec` | 小数解析改为 `BigDecimal`（替代 `Double`），`write` 支持输出 `BigDecimal.toPlainString()`；金额等精度敏感场景不再丢失精度 |

## 二、测试（2 项新增）

1. `unifiedVerifierRoutesByAlgorithm`：HS256 与 RS256 token 经门面自动路由并正确提取身份；篡改任一算法均拒绝。
2. `jsonCodecBigDecimalRoundTrip`：BigDecimal 精确序列化/反序列化往返。

## 三、联动修复

- `StageEJsonAndJwksTest` / `JdbcRecordStoreTest` 中小数断言从 Double 改为 BigDecimal/compareTo。

## 四、双构建

- 默认 **188 项**全绿；`-Pprod-adapters` **207 项**全绿（原 186/202 + 2）。
