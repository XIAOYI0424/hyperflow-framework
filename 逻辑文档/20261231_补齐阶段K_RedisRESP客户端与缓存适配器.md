# 2026-12-31 补齐阶段 K · Redis RESP 客户端与缓存适配器（prod）

> 开始第二轮补齐：真实中间件客户端接入。全部实现位于 `-Pprod-adapters` 可选模块 `framework-adapters-prod`，**纯 JDK 实现真实协议**（Redis RESP2 over TCP），保持「默认构建零第三方 compile 依赖」红线不变。

## 一、本阶段改动

| 项 | 实现 | 说明 |
|---|---|---|
| RESP 协议客户端 | `adapters.prod.redis.RespClient`（纯 JDK Socket） | 发送 RESP2 命令数组（`*N` + `$len` 批量字符串），解析全部回复类型（简单字符串/错误/整数/批量字符串/空/数组）；`-ERR` 回复抛 `RedisProtocolError`；线程安全（单连接串行）；超时与连接参数可配 |
| Redis 缓存适配器 | `adapters.prod.redis.RedisCachePort implements CachePort` | `GET/SETEX/DEL/PING` 映射 SPI 契约；`ping()` 供健康探针；Redis 不可达抛 `IllegalStateException`，由阶段 2 的 `ResilientCache` 捕获降级直连 DB（业务零改动） |
| 生产探针绑定 | `ProductionAdapterBootstrap.bindProbe("cache", cache::ping)` | Redis 就绪时 cache 端口探针转 true；宕机即 fail-closed，实例不计入就绪容量 |
| 测试基建 | `FakeRespServer`（测试用最小 RESP 服务器） | 实现真实 RESP2 协议的 PING/SET/SETEX/GET/DEL；close 时强制断开全部已接受连接（模拟宕机）；参数错误返回 `-ERR`（与真实 Redis 语义一致） |

## 二、测试（4 项新增，`framework-adapters-prod` 4 → 8 项）

1. `respClientSpeaksRealProtocolAndRoundTrips`：PING/SET/GET/DEL 回复解析、nil 回复、`-ERR` 错误回复、参数数量错误。
2. `redisCachePortImplementsCachePortContract`：CachePort 契约（put 带 TTL/不带 TTL/evict/get Optional）+ 健康探针 PING。
3. `cachePortFailsClosedWhenRedisGoesDown`：Redis 宕机后抛异常 + `ResilientCache` 业务零改动降级（fallbackCount=1）。
4. `cacheProbeBindsIntoProductionBootstrap`：探针绑定 `cache` 端口转 true（其余端口仍 fail-closed）；宕机后探针转 false。

双构建：默认 **186 项**全绿；`-Pprod-adapters` **194 项**全绿（原 190 + 4）。

## 三、说明

- RESP2 是 `redis-cli`/Lettuce/Jedis 所使用的同一线缆协议，因此该客户端可直连任意真实 Redis 实例（`new RespClient(host, 6379, timeout)`）。
- 上一轮评估遗留的「缺真实中间件客户端」缺口开始收敛；下一阶段（L/M）覆盖 JDBC 分片路由与 Nacos/ShenYu/RocketMQ-HTTP 适配器。
