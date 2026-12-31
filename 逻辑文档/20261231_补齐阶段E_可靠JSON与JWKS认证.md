# 2026-12-31 补齐阶段 E · 可靠 JSON 编解码与 RS256 JWKS 认证

> 针对补齐后评估报告指出的两项工程细节：①`CrudHttpAdapter` 手写扁平 JSON 解析不支持嵌套/转义；②认证仅为共享密钥 HMAC（无真实 OAuth2/JWKS 入口）。

## 一、本阶段改动

| 项 | 实现 | 说明 |
|---|---|---|
| 纯 JDK JSON 编解码 | `control.json.JsonCodec`（framework-control） | 递归下降解析：对象/数组/字符串（完整转义 `\\\" \\\\ \\/ \\b \\f \\n \\r \\t \\uXXXX`）/整数 Long/小数 Double/布尔/null；`write` 序列化完整转义与嵌套；`parseObject` 强类型对象入口 |
| 替换手写解析 | `CrudHttpAdapter` POST 改用 `JsonCodec.parseObject`；删除 `parseSimpleJson`/`parseValue`；`OpenApiGenerator.toJson` 委托 `JsonCodec.write` | HTTP 入口解析与 OpenAPI/响应序列化统一到可靠实现 |
| OAuth2/JWKS 兼容认证 | `adapters.auth.JwksTokenVerifier`（纯 JDK） | 解析 JWKS JSON（RSA `n`/`e`，base64url）构造公钥；校验 RS256 头部 alg/kid、`SHA256withRSA` 签名、`exp` 过期（支持 clockSkew）；从 `sub/tenant/roles/perms`（数组或逗号串）提取 `Identity`；未知 kid/算法不符/签名失败/无 exp 均 fail-closed 返回 empty |
| SPI 兼容 | 实现 `spi.auth.TokenVerifier`，可直接被 `HeaderTokenVerifier` 包装 | 与 `JwtTokenService`（HS256）可互换，业务身份契约不变 |

零第三方依赖，符合默认构建零第三方 compile 依赖红线。

## 二、测试

- 新增 `StageEJsonAndJwksTest`（2 项）：
  1. JSON：嵌套对象/数组、转义（引号/换行/反斜杠/斜杠）、负数、往返序列化；非法 JSON 抛 `IllegalArgumentException`。
  2. JWKS：运行时生成 RSA 2048 密钥对构造 JWKS 与 RS256 JWT，验证通过并提取身份；篡改 payload 被拒、过期被拒、未知 kid 被拒、`HeaderTokenVerifier` Bearer 前缀兼容、空 keys 构造抛异常。
- 默认构建 **169 项**、`-Pprod-adapters` **173 项**测试全绿（原 167/171 + 2）。

## 三、效果

- HTTP 入口与持久化层共享同一套可靠 JSON 能力，消除扁平解析限制。
- 提供可对接真实身份提供方（JWKS/OAuth2）的 RS256 认证适配器，保留 SPI 契约不变。
