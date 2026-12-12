---
doc_type: task
id: T-ACCESS-185
title: 抽离零框架依赖的 perm-client-core 与薄自动装配 starter（§10.2-1）
status: proposed
plan: docs/plans/iam-architecture-refactoring-plan.md
domain: cross-service
design_refs:
  - docs/design/iam-architecture-refactoring-design.md#s10-2-sdk
  - docs/design/service-authentication.md#sdk-client-scope
  - docs/design/extension-guide.md
  - docs/design/access-service-api-contract.md
  - docs/design/architecture.md
  - docs/design/access-service-architecture.md
  - docs/design/project-rules.md
depends_on:
  - T-ACCESS-180
  - T-ACCESS-181
acceptance:
  - "在 `perm-sdk/` 下新增独立模块 `perm-client-core`（纳入 `perm-sdk/pom.xml` 与根 `pom.xml` dependencyManagement）：零 Spring / 零 OpenFeign / 零 Servlet 强绑定，内置统一 `R<T>` 响应拆包、类型化异常体系、纯 JDK `HttpClient` 默认传输实现及可插拔传输 SPI（提供可选 Spring `RestClient` 与响应式 `WebClient` 适配器，不强制传递其依赖）。"
  - "`perm-client-core` 完整覆盖服务凭证通道全部 M2M 端点（含显式凭证重载以支持共享多租户实例）：运行时查询四件套（`check`/`batch-check`/`query-resources`/`query-scopes`）、在线接口准入（`interface-admission`）、两层准入快照（承接 [T-ACCESS-181](T-ACCESS-181.md) 拆出的服务路由表与用户准入候选快照，延续 `service-authentication.md` §3.6 既有定案）、资源同步（`sync`/`full-sync`）、依赖清单发布，并补齐 `service-config/sync-v2` 与主体/角色/成员同步（`abstract-user`/`abstract-role`/`user-role` 的 `sync`/`full-sync`，承接并关闭 [Q-090](../pending-problems.md#q-090)），配套服务端 DTO 契约一致性测试。"
  - "`perm-client-core` 内置非对称网关凭证验签过滤核心（显式高优先级 + `perm-common` 共享 `normalizedPath` + 多 `kid` 公钥轮换，支持 Servlet 与 WebFlux 适配）。"
  - "`perm-client-spring-boot-starter` 退化为薄自动装配层，且 `perm-registration-spring-boot-starter` 同步迁移其 `PermissionManifestClient` 至 `perm-client-core` 传输，彻底移除全仓 `perm-sdk` 对 `spring-cloud-starter-openfeign` 与 Servlet 栈的强绑定（按类路径条件装配 `RestClient`/`WebClient`/JDK 传输与 Servlet/WebFlux 非对称验签过滤）；`sdk-host-probe`（WebFlux + Logback）与 `sdk-host-probe-log4j2`（Log4j2）宿主零侵入回归锁全部通过，确认零 OpenFeign/Servlet/日志后端污染。"
  - "全量 `perm-sdk`、`sdk-host-probe`、`sdk-host-probe-log4j2` 与 `access-service` 契约对账测试通过，并同步更新 `docs/design/service-authentication.md#sdk-client-scope` 与 `docs/design/extension-guide.md`。"
design_writeback:
  required: true
  status: pending
last_updated: 2026-12-12
---

## 背景

依据[重构方案 §10.2](../design/iam-architecture-refactoring-design.md#s10-2-sdk)，现行 `perm-client-spring-boot-starter` 通过 `PermissionFeignClient` 强绑定 `spring-cloud-starter-openfeign` 与 Servlet 栈，且未内置统一 `R<T>` 拆包、类型化异常与可选 `@RequirePermission` AOP 注解鉴权，同时缺少 `service-config/sync-v2` 与主体/角色/成员同步接口（已登记于 [Q-090](../pending-problems.md#q-090)）。本卡抽离零框架依赖的 `perm-client-core` 模块，将 `perm-client-spring-boot-starter` 收敛为薄自动装配层，并补齐全部凭证通道端点与多传输适配，为非 Spring / WebFlux / 普通 Spring Boot 宿主提供轻量化接入能力。

## 范围

| 位置 | 改动内容 |
|---|---|
| `perm-sdk/perm-client-core`（新建模块） | 零 Spring / 零 OpenFeign / 零 Servlet 强绑定核心库：统一 `PermClient`（或分组子客户端）API、响应拆包器（`R<T>` 校验与类型化异常 `PermClientException` 子类）、传输层 SPI 与 JDK `HttpClient` 默认实现、可选 Spring `RestClient` / `WebClient` 适配器（optional 依赖）、完整覆盖 `M2mCredentialEndpoints` 凭证通道端点（含在线准入与 [T-ACCESS-181](T-ACCESS-181.md) 两层准入快照读取方法，并补齐 `service-config/sync-v2` 与 `abstract-user`/`abstract-role`/`user-role` 的 `sync`/`full-sync`，全部支持配置默认凭证与按请求显式传入凭证）、非对称网关凭证验签过滤核心（消费 [T-ACCESS-180](T-ACCESS-180.md) `perm-common` 验签与 `normalizedPath`）。 |
| `perm-sdk/perm-client-spring-boot-starter` | 退化为薄自动装配层：移除 `spring-cloud-starter-openfeign` 依赖与 `PermissionFeignClient`；按条件装配 `PermClient`（根据宿主类路径优先匹配 `RestClient`/`WebClient` 或退回 JDK `HttpClient`）以及 Servlet（显式高优先级）或 WebFlux 网关验签过滤器。 |
| `perm-sdk/perm-common` + `perm-registration-spring-boot-starter` | 迁入补齐端点所需的请求/响应 DTO 至 `perm-common`（避免依赖 `access-service` 内部 DTO）；将 `perm-common/pom.xml` 中强制 compile 依赖 `spring-boot-http-converter` 降级为 `optional` 或迁至 Spring 适配层，确保 `perm-client-core` 依赖 `perm-common` 时不传递任何 Spring 依赖；将 `perm-registration-spring-boot-starter`（仅 1 个 Feign 接口 `PermissionManifestClient`）同步迁至 `perm-client-core` 传输并彻底移除 `spring-cloud-starter-openfeign` 与 `perm-common` 旧 `FeignCredentialInterceptor` / `PermFeignClientsConfiguration`，实现全仓零 OpenFeign 依赖；同步回写 `docs/design/project-rules.md`（退役/取代 §14 OpenFeign 服务调用规范与 §3.3/§5 中 OpenFeign 表格行）、`docs/design/architecture.md` 与 `docs/design/access-service-architecture.md`。 |
| `sdk-host-probe` + `sdk-host-probe-log4j2` | 更新并增强宿主探针测试：锁定 `perm-client-spring-boot-starter` 不传递 `openfeign`、不传递 Servlet 栈、不覆写宿主日志后端/时区/全局异常处理，且在 WebFlux 宿主下可零冲突装配 `PermClient`。 |
| `example-service`（最小编译适配） | 若 `PermissionFeignClient` 退役影响 `example-service` 编译，先做最小适配或保留过渡桥接由 [T-ACCESS-186](T-ACCESS-186.md) 彻底切换，确保本卡提交时全仓 `mvn clean install -DskipTests` 与既有测试全绿。 |

## 当前口径

- **零框架核心边界**：`perm-client-core` 编译与运行期不得引入 `spring-*`（可选适配器以 `optional=true` 或独立适配类按条件加载）、`openfeign` 或 `jakarta.servlet` 强依赖；纯 Java 应用仅引入 `perm-client-core` 即可通过 JDK `HttpClient` 调用 AccessMesh 全部凭证通道接口并完成网关凭证验签。
- **统一响应拆包与类型化异常**：`PermClient` 方法直接返回解包后的业务 DTO（不再把 `R<T>` 泄漏给每个业务调用点）；网络/超时故障、认证凭证失效（401/403）、业务错误码分别映射为明确的类型化异常，便于业务方区分「鉴权拒绝」与「服务不可达 fail-closed」。
- **显式高优先级验签过滤**：Servlet 与 WebFlux 验签过滤器声明明确高优先级顺序，确保早于业务拦截器与后续 `@RequirePermission` AOP 执行，且复用 `perm-common` 共享 `normalizedPath` 与多 `kid` Ed25519 公钥验签。
- **全仓彻底去 OpenFeign 与拆卡分工（2026-12-12 定案）**：`perm-registration-spring-boot-starter` 同步迁至 `perm-client-core` 传输，彻底移除全仓 OpenFeign 依赖；`@RequirePermission` 注解契约定稿、SpEL 执行器与条件装配 AOP 切面拆为独立任务 [T-ACCESS-188](T-ACCESS-188.md)（紧随本卡执行），控制单卡复杂度。
- **承接并收敛 Q-090**：本卡补齐 `service-config/sync-v2`、`abstract-user/sync|full-sync`、`abstract-role/sync|full-sync`、`user-role/sync|full-sync` 后，在契约固化测试覆盖全部新端点且本卡验收完成时将 [Q-090](../pending-problems.md#q-090) 收敛至已收敛索引表。

## 验收对照

- [ ] 在 `perm-sdk/` 下新增独立模块 `perm-client-core`（纳入 `perm-sdk/pom.xml` 与根 `pom.xml` dependencyManagement）：零 Spring / 零 OpenFeign / 零 Servlet 强绑定，内置统一 `R<T>` 响应拆包、类型化异常体系、纯 JDK `HttpClient` 默认传输实现及可插拔传输 SPI（提供可选 Spring `RestClient` 与响应式 `WebClient` 适配器，不强制传递其依赖）。
- [ ] `perm-client-core` 完整覆盖服务凭证通道全部 M2M 端点（含显式凭证重载以支持共享多租户实例）：运行时查询四件套（`check`/`batch-check`/`query-resources`/`query-scopes`）、在线接口准入（`interface-admission`）、两层准入快照（承接 [T-ACCESS-181](T-ACCESS-181.md) 拆出的服务路由表与用户准入候选快照，延续 `service-authentication.md` §3.6 既有定案）、资源同步（`sync`/`full-sync`）、依赖清单发布，并补齐 `service-config/sync-v2` 与主体/角色/成员同步（`abstract-user`/`abstract-role`/`user-role` 的 `sync`/`full-sync`，承接并关闭 [Q-090](../pending-problems.md#q-090)），配套服务端 DTO 契约一致性测试。
- [ ] `perm-client-core` 内置非对称网关凭证验签过滤核心（显式高优先级 + `perm-common` 共享 `normalizedPath` + 多 `kid` 公钥轮换，支持 Servlet 与 WebFlux 适配）。
- [ ] `perm-client-spring-boot-starter` 退化为薄自动装配层，且 `perm-registration-spring-boot-starter` 同步迁移其 `PermissionManifestClient` 至 `perm-client-core` 传输，彻底移除全仓 `perm-sdk` 对 `spring-cloud-starter-openfeign` 与 Servlet 栈的强绑定（按类路径条件装配 `RestClient`/`WebClient`/JDK 传输与 Servlet/WebFlux 非对称验签过滤）；`sdk-host-probe`（WebFlux + Logback）与 `sdk-host-probe-log4j2`（Log4j2）宿主零侵入回归锁全部通过，确认零 OpenFeign/Servlet/日志后端污染。
- [ ] 全量 `perm-sdk`、`sdk-host-probe`、`sdk-host-probe-log4j2` 与 `access-service` 契约对账测试通过，并同步更新 `docs/design/service-authentication.md#sdk-client-scope` 与 `docs/design/extension-guide.md`。

## 非目标 / 遗留

- 不新增第二套「轻量同步协议」；所有同步接口严格遵循既有强顺序契约（§19）。
- 不在本卡实现 `@RequirePermission` 注解契约与 AOP 切面（拆至 [T-ACCESS-188](T-ACCESS-188.md)）。
- 不在本卡改造 `example-service` 业务范例与清理内存报表路由族（归 [T-ACCESS-186](T-ACCESS-186.md)）。
- 不在 SDK 凭证通道中暴露用户管理面端点（维持 [service-authentication.md §3.6](../design/service-authentication.md#sdk-client-scope) 边界）。
