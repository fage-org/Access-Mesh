---
doc_type: task
id: T-ACCESS-180
title: 共享路径规范化与网关非对称内部身份签名（§8.2）
status: proposed
plan: docs/plans/iam-architecture-refactoring-plan.md
domain: cross-service
design_refs:
  - docs/design/iam-architecture-refactoring-design.md#s8-2-gateway-sign
  - docs/design/services/gateway.md
  - docs/design/services/example-service.md
  - docs/design/access-service-architecture.md
  - docs/design/access-service-rebuild-runbook.md
  - docs/design/service-authentication.md
  - docs/design/extension-guide.md
  - docs/design/access-service-api-contract.md
  - docs/ops/deployment.md
depends_on:
  - T-ACCESS-178
acceptance:
  - "`perm-common` 提供唯一路径规范化工具 `normalizedPath`（统一剥离查询串、剥离路径段矩阵参数 `;...`、折叠重复斜杠、拒绝含 `..` 穿越段、统一尾斜杠与百分号解码归一化规则）及共享 Ed25519 非对称签名/验签核心工具（支持多 `kid` 公钥平滑轮换），零重型第三方依赖，覆盖矩阵参数、双斜杠、`..` 穿越与编码变体单测。"
  - "Gateway 在最前置过滤阶段（早于 `WhitelistFilter` -80 与 `OAuth2PassthroughFilter` -79）统一执行 `normalizedPath`：含 `..` 穿越段直接 HTTP 400 拒绝，规范化结果写入 exchange attribute 供 `WhitelistFilter`、`OAuth2PassthroughFilter`、`SignatureEnrichFilter` 及后续 [T-ACCESS-181](T-ACCESS-181.md) 路由匹配统一消费；`SignatureEnrichFilter` 切换为独占私钥签发短时内部身份凭证（含 `kid`），签名载荷完整覆盖 `tenantId | userId | subjectType | targetService | httpMethod | normalizedPath | clientIp | exp`（`clientIp` 缺失时以空串占位）；`HeaderCleanFilter` 同步清洗外部伪造的新签名与 `kid` 头，彻底废弃 `ACCESSMESH_SIGNATURE_SECRET` 与 HMAC-SHA256 逻辑。"
  - "`access-service`（`SignatureVerifier` / `HeaderSignatureInterceptor` / `RequestContextInterceptor`）与 `perm-client-spring-boot-starter`（现有 `GatewaySignatureFilter`）切换为仅配置公钥（支持多 `kid` 轮换）的同源验签；篡改路径、HTTP 方法、目标服务、主体类型、客户端 IP、未知 `kid` 或过期凭证均 fail-closed 拒绝。"
  - "`docker-compose.yml`、`.env.example`、`application.yml`、测试夹具与 `e2e` 启动脚本切换为公私钥环境变量配置；`perm-common`/`gateway`/`access-service`/`perm-sdk`/`example-service` 相关测试与 `BasicRoleGrantVerticalSliceE2EIT`/`ExampleProtectedApiE2EIT` 通过。"
design_writeback:
  required: true
  status: pending
last_updated: 2026-12-12
---

## 背景

依据[重构方案 §8.2](../design/iam-architecture-refactoring-design.md#s8-2-gateway-sign)，现行网关与下游服务共享同一对称 HMAC 密钥 `ACCESSMESH_SIGNATURE_SECRET`，且签名载荷仅覆盖 `userId | tenantId | timestamp`，存在任一下游服务泄露即全网伪造任意用户身份、以及跨目标服务/跨路径重放的风险。同时，网关两层路由匹配（§10.1）与新 SDK 验签过滤（§10.2）均依赖与签名侧完全同源的路径规范化函数。本卡作为阶段三的首个基础底座，在 `perm-common` 落地共享 `normalizedPath` 与非对称签名/验签实现，并完成全仓签名协议切换。

## 范围

| 位置 | 改动内容 |
|---|---|
| `perm-sdk/perm-common` | 新增共享路径规范化工具（剥离查询串、剥离矩阵参数 `;...`、折叠重复斜杠、拒绝含 `..` 穿越段、统一尾斜杠与百分号解码归一化规则）与非对称内部身份凭证签发/验签核心（基于 Java 21 标准 JCA `Ed25519`，支持 `kid` 多公钥轮换、短时 `exp` 与异常 fail-closed 处理）。 |
| `gateway` | 新增前置路径规范化（早于 `WhitelistFilter` -80 与 `OAuth2PassthroughFilter` -79），拒绝 `..` 穿越段并将 `normalizedPath` 写入 exchange attribute；`WhitelistFilter` 与 `OAuth2PassthroughFilter` 改用 `normalizedPath` 匹配；改造 `SignatureEnrichFilter`、`GatewayProperties`、`HeaderCleanFilter` 与配置校验：Gateway 独占私钥签发内部身份凭证（带 `kid`），载荷绑定 `tenantId | userId | subjectType | targetService | httpMethod | normalizedPath | clientIp | exp`；清洗外部伪造的签名、时间戳/`exp`、`kid` 与身份头；移除对称密钥 `gateway.signature.secret` 与 HMAC 实现。 |
| `access-service` | 改造 `SignatureVerifier`、`HeaderSignatureInterceptor`、`RequestContextInterceptor`、`application.yml` 及安全矩阵测试：仅配置公钥映射（`kid -> publicKey`）与本服务标识 `targetService=access-service`，与 Gateway 共用同一 `normalizedPath` 验签；密钥缺失启动 fail-fast。 |
| `perm-sdk/perm-client-spring-boot-starter` + `example-service` | 同步改造现有 `GatewaySignatureFilter` 与 `PermClientServletSecurityAutoConfiguration` 消费 `perm-common` 非对称验签与共享 `normalizedPath`（不阻塞本卡独立编译与 E2E，后续由 `T-ACCESS-185` 迁入 `perm-client-core`）；`example-service` 切换为仅配置公钥。 |
| `e2e` + 部署基线 | 更新 `e2e` 子进程启动参数、`docker-compose.yml`、`.env.example`、`docs/ops/deployment.md`、测试夹具，彻底移除 `ACCESSMESH_SIGNATURE_SECRET`。 |

## 当前口径

- **算法与轮换（2026-12-12 定案）**：锁定 Java 21 原生 JCA 支持的 **`Ed25519`**（密钥短、确定性签名不依赖随机源、验签开销低，零重型第三方密码学传递依赖）；Gateway 配置当前签名私钥及 `activeKid`，下游与 `access-service` 配置 `Map<String, String>` 多公钥集合支持平滑轮换，未知 `kid` 直接拒绝。
- **网关前置路径规范化**：在 `WhitelistFilter`（-80）之前对请求路径统一执行 `normalizedPath`；含 `..` 穿越段直接 400 阻断；`WhitelistFilter`、`OAuth2PassthroughFilter`、`SignatureEnrichFilter` 及后续 `T-ACCESS-181` 路由匹配均消费同一规范化结果，消除原始路径与验签路径分裂。
- **签名载荷固定 8 元组**：`tenantId | userId | subjectType | targetService | httpMethod | normalizedPath | clientIp | exp`；`clientIp` 取网关可信重建后的客户端 IP，缺失时固定空串占位参与签名；路径规范化拒绝 `..` 穿越段并直接阻断。
- **零对称兼容期**：项目尚未上线，直接整体替换对称 HMAC，不保留双协议并行分支；测试与 compose 同步切换至密钥对配置。
- **失败语义**：私钥或公钥未配置时启动 fail-fast（`GatewaySignatureFilter` 保持无公钥时对携带身份头请求 fail-closed 拒绝）；篡改任意载荷字段、过期或跨服务重放一律拒绝。

## 验收对照

- [ ] `perm-common` 提供唯一路径规范化工具 `normalizedPath`（统一剥离查询串、剥离路径段矩阵参数 `;...`、折叠重复斜杠、拒绝含 `..` 穿越段、统一尾斜杠与百分号解码归一化规则）及共享 Ed25519 非对称签名/验签核心工具（支持多 `kid` 公钥平滑轮换），零重型第三方依赖，覆盖矩阵参数、双斜杠、`..` 穿越与编码变体单测。
- [ ] Gateway 在最前置过滤阶段（早于 `WhitelistFilter` -80 与 `OAuth2PassthroughFilter` -79）统一执行 `normalizedPath`：含 `..` 穿越段直接 HTTP 400 拒绝，规范化结果写入 exchange attribute 供 `WhitelistFilter`、`OAuth2PassthroughFilter`、`SignatureEnrichFilter` 及后续 [T-ACCESS-181](T-ACCESS-181.md) 路由匹配统一消费；`SignatureEnrichFilter` 切换为独占私钥签发短时内部身份凭证（含 `kid`），签名载荷完整覆盖 `tenantId | userId | subjectType | targetService | httpMethod | normalizedPath | clientIp | exp`（`clientIp` 缺失时以空串占位）；`HeaderCleanFilter` 同步清洗外部伪造的新签名与 `kid` 头，彻底废弃 `ACCESSMESH_SIGNATURE_SECRET` 与 HMAC-SHA256 逻辑。
- [ ] `access-service`（`SignatureVerifier` / `HeaderSignatureInterceptor` / `RequestContextInterceptor`）与 `perm-client-spring-boot-starter`（现有 `GatewaySignatureFilter`）切换为仅配置公钥（支持多 `kid` 轮换）的同源验签；篡改路径、HTTP 方法、目标服务、主体类型、客户端 IP、未知 `kid` 或过期凭证均 fail-closed 拒绝。
- [ ] `docker-compose.yml`、`.env.example`、`application.yml`、测试夹具与 `e2e` 启动脚本切换为公私钥环境变量配置；`perm-common`/`gateway`/`access-service`/`perm-sdk`/`example-service` 相关测试与 `BasicRoleGrantVerticalSliceE2EIT`/`ExampleProtectedApiE2EIT` 通过。

## 非目标 / 遗留

- 不在本卡拆离 `perm-client-core` 或移除 OpenFeign（归 [T-ACCESS-185](T-ACCESS-185.md)）。
- 不在本卡拆分 Gateway 两层准入快照（归 [T-ACCESS-181](T-ACCESS-181.md)）。
- 不替换 Gateway 与 `access-service` 之间内部运维端点（如 `/internal/tenant-gate/resolve`）的 `X-Internal-Secret` 边界，仅替换用户身份头签名通道。
