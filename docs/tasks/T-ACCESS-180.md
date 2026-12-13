---
doc_type: task
id: T-ACCESS-180
title: 共享路径规范化与网关非对称内部身份签名（§8.2）
status: done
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
  - "Gateway 在最前置过滤阶段（早于 `WhitelistFilter` -80 与 `OAuth2PassthroughFilter` -79）统一执行 `normalizedPath`：含 `..` 穿越段的请求在网关入口被拒、不转发下游，规范化结果写入 exchange attribute 供 `WhitelistFilter`、`OAuth2PassthroughFilter`、`SignatureEnrichFilter` 及后续 [T-ACCESS-181](T-ACCESS-181.md) 路由匹配统一消费；`SignatureEnrichFilter` 切换为独占私钥签发短时内部身份凭证（含 `kid`），签名载荷完整覆盖 `tenantId | userId | subjectType | targetService | httpMethod | normalizedPath | clientIp | exp`（`clientIp` 缺失时以空串占位）；`HeaderCleanFilter` 同步清洗外部伪造的新签名与 `kid` 头，彻底废弃 `ACCESSMESH_SIGNATURE_SECRET` 与 HMAC-SHA256 逻辑。"
  - "`access-service`（`SignatureVerifier` / `HeaderSignatureInterceptor` / `RequestContextInterceptor`）与 `perm-client-spring-boot-starter`（现有 `GatewaySignatureFilter`）切换为仅配置公钥（支持多 `kid` 轮换）的同源验签；篡改路径、HTTP 方法、目标服务、主体类型、客户端 IP、未知 `kid` 或过期凭证均 fail-closed 拒绝。"
  - "`docker-compose.yml`、`.env.example`、`application.yml`、测试夹具与 `e2e` 启动脚本切换为公私钥环境变量配置；`perm-common`/`gateway`/`access-service`/`perm-sdk`/`example-service` 相关测试与 `BasicRoleGrantVerticalSliceE2EIT`/`ExampleProtectedApiE2EIT` 通过。"
design_writeback:
  required: true
  status: done
last_updated: 2026-12-13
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

- **算法与轮换（2026-12-12 定案）**：锁定 Java 21 原生 JCA 支持的 **`Ed25519`**（密钥短、确定性签名不依赖随机源、验签开销低，零重型第三方密码学传递依赖）；Gateway 配置当前签名私钥及其密钥标识（`gateway.signature.active-kid` / `private-key`）；下游与 `access-service` 配置 `kid=<公钥 Base64>` 逗号分隔的公钥清单（环境变量 `ACCESSMESH_SIGNATURE_PUBLIC_KEYS`，解析为 `Map<String, PublicKey>`），新旧并存即平滑轮换，未知 `kid` 直接拒绝。协议与配置的权威见 [Gateway 服务设计](../design/services/gateway.md#gateway-identity-credential)。
- **网关前置路径规范化**：在 `WhitelistFilter`（-80）之前对请求路径统一执行 `normalizedPath`；含 `..` 穿越段的请求在入口阻断——默认配置下先被 Sa-Token 防火墙以 HTTP 200 + 文本拒绝，网关自身的过滤器回 HTTP 400（防火墙默认行为作为已接受的边界，不另行配置）；`WhitelistFilter`、`OAuth2PassthroughFilter`、`SignatureEnrichFilter` 及后续 `T-ACCESS-181` 路由匹配均消费同一规范化结果，消除原始路径与验签路径分裂。
- **签名载荷固定 8 元组**：`tenantId | userId | subjectType | targetService | httpMethod | normalizedPath | clientIp | exp`；`clientIp` 取网关可信重建后的客户端 IP，缺失时固定空串占位参与签名；路径规范化拒绝 `..` 穿越段并直接阻断。
- **协议常量（不可配置）**：租户、用户、主体类型三枚身份头的头名与下游可接受的有效期上限（300 秒）取 `perm-common` 的 `GatewayIdentityCredential` 常量；有效期只在网关配置（`gateway.signature.time-to-live`，默认 60 秒，须短于上限）。
- **零对称兼容期**：项目尚未上线，直接整体替换对称 HMAC，不保留双协议并行分支；测试与 compose 同步切换至密钥对配置。
- **失败语义**：私钥或公钥未配置时启动 fail-fast（`GatewaySignatureFilter` 保持无公钥时对携带身份头请求 fail-closed 拒绝）；篡改任意载荷字段、过期或跨服务重放一律拒绝。

## 验收对照

- [x] `perm-common` 提供唯一路径规范化工具 `normalizedPath`（统一剥离查询串、剥离路径段矩阵参数 `;...`、折叠重复斜杠、拒绝含 `..` 穿越段、统一尾斜杠与百分号解码归一化规则）及共享 Ed25519 非对称签名/验签核心工具（支持多 `kid` 公钥平滑轮换），零重型第三方依赖，覆盖矩阵参数、双斜杠、`..` 穿越与编码变体单测。
  - 证据：`RequestPathUtilTest`（每条规则一项、规范化幂等、拒绝原因不回显原始路径）、`GatewayIdentityVerifierTest`（凭据挪用到别的请求、签给别的服务、过期、有效期超上限、密钥轮换与撤销）、`Ed25519KeysTest`（与 OpenSSL 导出形态互通、PEM 容忍、公钥清单语法）。

- [x] Gateway 在最前置过滤阶段（早于 `WhitelistFilter` -80 与 `OAuth2PassthroughFilter` -79）统一执行 `normalizedPath`：含 `..` 穿越段的请求在网关入口被拒、不转发下游，规范化结果写入 exchange attribute 供 `WhitelistFilter`、`OAuth2PassthroughFilter`、`SignatureEnrichFilter` 及后续 [T-ACCESS-181](T-ACCESS-181.md) 路由匹配统一消费；`SignatureEnrichFilter` 切换为独占私钥签发短时内部身份凭证（含 `kid`），签名载荷完整覆盖 `tenantId | userId | subjectType | targetService | httpMethod | normalizedPath | clientIp | exp`（`clientIp` 缺失时以空串占位）；`HeaderCleanFilter` 同步清洗外部伪造的新签名与 `kid` 头，彻底废弃 `ACCESSMESH_SIGNATURE_SECRET` 与 HMAC-SHA256 逻辑。
  - 已满足：`PathNormalizationFilter`（order -88）把规范化路径写入 exchange attribute，`WhitelistFilter` / `OAuth2PassthroughFilter` / `SignatureEnrichFilter` 只消费该属性；签发三枚头、清洗外部伪造的签名头与身份头（`PathNormalizationFilterTest`、`WhitelistFilterTest`、`OAuth2PassthroughFilterTest`、`HeaderEnrichFilterTest`、`SignatureEnrichFilterTest`、`HeaderCleanFilterTest`、`GatewayApplicationConfigTest`）。
  - 真实链路：含 `..` 的请求在入口被拒、不转发下游——默认配置下先被 Sa-Token 1.46 的防火墙以 HTTP 200 + 文本「非法请求：<原始路径>」结束（E2E `BasicRoleGrantVerticalSliceE2EIT.step13_gatewayRejectsParentSegmentAtEntry`、`ExampleProtectedApiE2EIT.step14_gatewayRejectsParentSegmentAtEntry`）；网关自身的 `PathNormalizationFilter` 回 HTTP 400（`PathNormalizationFilterTest`），是防火墙未拦时的第二层。防火墙按框架默认生效并作为已接受的边界，不另行配置。

- [x] `access-service`（`SignatureVerifier` / `HeaderSignatureInterceptor` / `RequestContextInterceptor`）与 `perm-client-spring-boot-starter`（现有 `GatewaySignatureFilter`）切换为仅配置公钥（支持多 `kid` 轮换）的同源验签；篡改路径、HTTP 方法、目标服务、主体类型、客户端 IP、未知 `kid` 或过期凭证均 fail-closed 拒绝。
  - 证据：`HeaderSignatureInterceptorTest`（篡改路径、方法、目标服务、主体类型、客户端 IP、密钥标识未登记、过期、有效期超上限均拒绝，每个反例带「原样到达放行」对照）、`RequestContextInterceptorTest`、`GatewaySignatureFilterTest`、`PermClientServletSecurityAutoConfigurationTest`；真实链路由 E2E 覆盖（直连凭据只对签发路径有效、密钥标识未登记即拒）。

- [x] `docker-compose.yml`、`.env.example`、`application.yml`、测试夹具与 `e2e` 启动脚本切换为公私钥环境变量配置；`perm-common`/`gateway`/`access-service`/`perm-sdk`/`example-service` 相关测试与 `BasicRoleGrantVerticalSliceE2EIT`/`ExampleProtectedApiE2EIT` 通过。
  - 证据：全仓旧标识只剩否定性断言与退役说明；E2E 三类通过，回归见完成记录。

## 非目标 / 遗留

- 不在本卡拆离 `perm-client-core` 或移除 OpenFeign（归 [T-ACCESS-185](T-ACCESS-185.md)）。
- 不在本卡拆分 Gateway 两层准入快照（归 [T-ACCESS-181](T-ACCESS-181.md)）。
- 不替换 Gateway 与 `access-service` 之间内部运维端点（如 `/internal/tenant-gate/resolve`）的 `X-Internal-Secret` 边界，仅替换用户身份头签名通道。
- 网关还有四处按路径放行的判定未改用共享 `normalizedPath`——`PermissionFilter` 的准入路由匹配、`BrowserSessionFilter` 的入口分类、`M2mCredentialFilter` 的端点匹配（读解码后的请求路径）与 `TenantGateFilter` 的强制改密放行（读原始请求路径）；access-service 判定匿名公开路径仍按原始请求 URI。五处一并归 [T-ACCESS-181](T-ACCESS-181.md)（[Q-104](../pending-problems.md#q-104)、[Q-105](../pending-problems.md#q-105)）。

## 完成记录

- **共享核心（`perm-common`）**：`RequestPathUtil.normalizedPath` 是全仓唯一的路径规范化实现（规则以其 Javadoc 为准）；`GatewayIdentityCredential` / `GatewayIdentitySigner` / `GatewayIdentityVerifier` / `Ed25519Keys` 只用 JDK 自带的 JCA，不引入密码学依赖。签发侧与验签侧的请求头名和签名域编码都只经由 `GatewayIdentityCredential`。`normalizedPath` 的输入只有查询串或片段、路径部分为空时同样返回根路径。身份头名与下游可接受的有效期上限（300 秒）是它的协议常量，不提供配置；主代码不提供密钥导出方法，配置文本由部署方用 OpenSSL 生成。
- **Gateway**：`PathNormalizationFilter` 在请求头清洗之后、全部通道过滤器之前求规范化路径；`SignatureEnrichFilter` 签发三枚头（签名、过期时刻、密钥标识），签名域按「UTF-8 字节长度:字节」逐字段成帧；私钥、密钥标识缺失/非法或 `time-to-live` 越界（须满足 `1s <= ttl < 300s`）时启动失败。租户、用户、主体类型三枚身份头的头名取协议常量（`gateway.header.enrich` 只保留请求 ID 与用户名）；目标服务取自路由元数据 `serviceCode`（缺失或空白回退路由 ID），不设「无路由」分支（Spring Cloud Gateway 只在路由命中后才进入过滤器链）。
- **下游验签**：access-service 与 perm-client starter 只持公钥清单，按本次请求的方法、原始请求 URI（经同一 `normalizedPath`）与转发 IP 头首段重建签名域后验签。access-service 的公钥清单或本服务标识缺失时启动失败；starter 未配公钥时对携带身份头的请求 fail-closed 拒绝，配了公钥却缺本服务标识时启动失败（`GatewayIdentityVerifier` 同样在公钥非空且 `targetService` 空白时构造失败）；它的拒绝日志对请求方控制的身份头值与请求路径截断后再写入。两侧的可接受有效期上限取同一协议常量。
- **部署与接入文档**：`docker-compose.yml`、`.env.example`（含 OpenSSL 生成命令，已实测与本实现互通）、各服务 `application.yml`、[部署基线](../ops/deployment.md)、[接入指南](../design/extension-guide.md)、[快速上手](../quickstart.md)、`CHANGELOG.md`、总索引与计划索引。部署基线写明新旧凭证协议不兼容、整批切换与整批回滚；接入指南与 Gateway 服务设计写明路由不得改写路径、客户端 IP 只约束经网关的重放。
- **真实链路**：E2E `BasicRoleGrantVerticalSliceE2EIT` 与 `ExampleProtectedApiE2EIT` 覆盖编码路径变体经 Gateway 验签一致、直连凭据只对签发路径有效、密钥标识未登记即拒、含 `..` 的路径在入口被拒。
- **回归证据**：2026-12-13 `mvn clean test -T 1C`（收口形态，含 e2e 与 heavy）——surefire 报告合计 3737 项，0 失败、0 错误、0 跳过，12 个 reactor 模块全部 SUCCESS，用时 18 分 50 秒；e2e 模块 4 个测试类 48 项，`InterfaceAdmissionHeavyPgIT` 已执行，example-service 的容器测试类随本轮执行。
