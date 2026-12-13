---
doc_type: task
id: T-ACCESS-181
title: Gateway 两层准入缓存、PathPattern 路由匹配与全链响应式化（§10.1）
status: proposed
plan: docs/plans/iam-architecture-refactoring-plan.md
domain: cross-service
design_refs:
  - docs/design/iam-architecture-refactoring-design.md#s10-1-gateway
  - docs/design/iam-architecture-refactoring-design.md#s8-2-gateway-sign
  - docs/design/services/gateway.md
  - docs/design/access-service-api-contract.md#operation-admission-protocol
  - docs/design/engine/implementation.md
  - docs/design/access-service-architecture.md
  - docs/ops/deployment.md
depends_on:
  - T-ACCESS-180
acceptance:
  - "准入快照拆分为两层独立协议与本地缓存：① 服务路由表缓存 Key = `(tenantId, serviceCode)`，同服务所有用户共享 1 份，精确路径存 `HashMap` O(1) 查找、通配路径预编译为 Spring `PathPattern` 列表，匹配前经 `perm-common` 共享 `normalizedPath` 规范化，保留 `configGeneration` 自一致校验；② 用户准入候选缓存 Key = `(tenantId, subjectType, userId, serviceCode)`，仅存用户命中的 `(type, op)` 候选、显式 `conditionKind` 与可下推 CEL 表达式及 `conditionTimeZone`；消除 O(U × R) 内存膨胀与单快照 240 KiB 合并载荷瓶颈。"
  - "补齐矩阵参数 `;` 绕过负测（如 `/api/example/demo;a=1/...`）、精确与 `PathPattern` 混合歧义检测（多匹配异要求 `CONFIG_FAULT`/503、多匹配同要求去重、无注册匹配 `DENY`/403）、两层快照各自回源去重与配置代次失效自一致回归锁。"
  - "`BrowserSessionFilter` 改为仅在请求携带浏览器 Cookie 时按需切异步线程（或响应式 Redis 读取），不带 Cookie 的 Bearer / M2M / OAuth2 / 匿名请求在 `BrowserSessionFilter` 内不发生线程切换（有线程断言单测；其中 M2M / OAuth2 透传 / 匿名白名单流量全程留在 Netty EventLoop，Bearer 流量在 `AuthTokenFilter` 内的阻塞 Sa-Token 校验不在本卡改造范围）。"
  - "`InvalidationMarker` 改为按 `tenantId` 分片（`ConcurrentHashMap<Long, TenantEpochState>` + 无锁 `AtomicLong`），消除全局 `synchronized` 锁与跨租户清空失效标记窗口；快照有效期比较统一使用 UTC `Instant`；核验网关 403 同步审计调用已清除、保留本地结构化日志，并消除单飞缓存取消滞留引发的 `PermissionFilterTest` 跨用例超时告警串扰。"
  - "网关其余按路径放行的匹配统一经 `perm-common` 共享 `normalizedPath`：`PermissionFilter` 的准入路由匹配、`BrowserSessionFilter` 的入口分类与 `M2mCredentialFilter` 的端点匹配（现读解码后的请求路径）、`TenantGateFilter` 的强制改密放行（现读原始请求路径），以及 access-service 匿名公开路径判定 `RequestContextInterceptor.isPublicPath`（现按原始请求 URI）；改后同一资源的尾斜杠、重复斜杠与非保留字符编码变体在各处结论一致，逐处补行为回归锁。"
  - "`access-service`、`perm-common`、`gateway` 相关单测/容器测（含 `InterfaceAdmissionHeavyPgIT`、`InterfaceAdmissionMatcherTest`、`PermissionFilterTest`、`InvalidationMarkerTest`）与 `ExampleProtectedApiE2EIT` 通过。"
design_writeback:
  required: true
  status: pending
last_updated: 2026-12-13
---

## 背景

依据[重构方案 §10.1](../design/iam-architecture-refactoring-design.md#s10-1-gateway)，现行网关准入快照按 `(tenantId, subjectType, userId, serviceCode)` 将「服务全部启用路由表」与「用户准入候选」合装在同一份缓存对象中，导致在线用户数 U 与服务路由数 R 呈 O(U × R) 内存膨胀并逼近 240 KiB 单快照上限；路径匹配仍使用 `AntPathMatcher` 线性扫描且未剥离矩阵参数 `;`；`BrowserSessionFilter` 无条件对全部流量执行 `.subscribeOn(Schedulers.boundedElastic())`；`InvalidationMarker` 使用全局 `synchronized` 锁与全局 epoch，单租户清理会波及其他租户；快照有效期校验仍混用 `LocalDateTime`。同时，T-ACCESS-177 遗留记录显示 `InterfaceSnapshotLoadRegistry` 单飞缓存未随订阅方超时取消导致网关用例间偶发晚到超时告警串扰。本卡完成 Gateway 两层缓存、路由匹配与全链响应式化升级。另有 T-ACCESS-180 遗留的路径匹配口径不统一（[Q-104](../pending-problems.md#q-104)、[Q-105](../pending-problems.md#q-105)）：网关还有四处、access-service 一处按路径放行的判定未使用共享 `normalizedPath`，并入本卡一并统一。

## 范围

| 位置 | 改动内容 |
|---|---|
| `perm-sdk/perm-common` + `access-service`（`engine`） | 拆分准入快照契约与组装逻辑：提供独立的服务路由表快照（routes + `configGeneration` + `expiresAt` UTC `Instant`）与用户准入候选快照（`operationCandidates` + `conditionKind`/`conditionExpression` + `conditionTimeZone` + `expiresAt` UTC `Instant`）；服务配置/映射变更触发的 `serviceCode` 失效广播由网关联动驱逐该服务的路由表缓存及该服务下全部用户的候选缓存；角色/权限/互斥变更仅驱逐受影响用户候选缓存；租户级失效覆盖该租户两层；保留 `configGeneration` 构建期自一致与 20070/20071 配置故障语义。 |
| `gateway`（`cache` + `service` + `filter`） | 在 `GatewayCacheCatalog` 注册两层独立 `L1_ONLY` 缓存目录（服务路由表 + 用户准入候选）并分别接入 `InterfaceSnapshotLoadRegistry`（修正取消/超时清理防晚到告警串扰）；路由表缓存装载时编译为「精确路径 `HashMap` + 预编译 `PathPattern` 列表」，经 `perm-common` 共享 `normalizedPath` 匹配；`InterfaceAdmissionMatcher` 接收两层快照完成四态判定（`ALLOW`/`FALLBACK`/`DENY`/`CONFIG_FAULT`），有效期统一用 UTC `Instant` 比较；`PermissionFilter` 与 `PermInvalidationSubscriber` 按两层粒度精确驱逐。 |
| `gateway`（响应式化与分片失效） | 改造 `BrowserSessionFilter`：先在当前 EventLoop 检查请求是否携带浏览器会话 Cookie，无 Cookie 的 Bearer / M2M / OAuth2 / 匿名流量零线程切换直接放行 `chain.filter`；仅携带浏览器 Cookie 时按需走异步/响应式会话绑定校验。重写 `InvalidationMarker` 为按 `tenantId` 分片的 `ConcurrentHashMap<Long, TenantEpochState>` + `AtomicLong`，单租户清理/重连互不干扰。 |
| `gateway`（`filter`）+ `access-service`（`infrastructure`） | 其余按路径放行的匹配改用共享 `normalizedPath`：`PermissionFilter` 准入路由匹配、`BrowserSessionFilter` 入口分类、`M2mCredentialFilter` 端点匹配、`TenantGateFilter` 强制改密放行与 `RequestContextInterceptor.isPublicPath`，与白名单、凭证签发同口径。 |
| 技能与文档 | 同步更新 `dual-layer-cache-framework` 双副本技能、`docs/design/services/gateway.md`、`docs/design/access-service-api-contract.md#operation-admission-protocol`、`docs/design/access-service-architecture.md` 与 `docs/ops/deployment.md`。 |

## 当前口径

- **两层独立加载与固定 fail-closed**：任一层缓存未命中均置于同一 5 秒全链路硬截止内回源加载；任一层不可达、超时、服务端配置故障或版本/时效异常均固定 fail-closed 503，绝不降级放行。
- **路由匹配确定性**：先经 `perm-common` 共享 `normalizedPath` 规范化（拒绝 `..` 穿越段、剥离矩阵参数 `;...`），再同时查精确 `HashMap` 与预编译 `PathPattern` 列表收集全部命中——多匹配同要求去重、多匹配异要求 `CONFIG_FAULT`/503、无注册匹配 `DENY`/403（`ALL` 仍不放行未注册路径）。
- **零旧合并快照残留**：两层快照切链后移除旧单层合并路由+候选的 O(U × R) 缓存目录与 `AntPathMatcher` 路由匹配代码（保留 `schemaVersion` 校验与版本护栏）。
- **两层缓存协同失效（2026-12-12 定案，已回写重构方案 §10.1）**：服务配置或接口映射变更触发 `serviceCode` 维度失效广播时，网关同步驱逐该 `(tenantId, serviceCode)` 的服务路由表缓存及该服务下全部用户的候选缓存（按跟踪索引驱逐），避免新增路由后已有用户候选缓存漏新操作并在 15s TTL 内误拒 403，同时维持契约 §25.2「接收侧（网关）不消费 `configGeneration`」既有拍板；角色/授权/互斥变更仍只驱逐受影响用户的候选缓存，不动服务路由表缓存。
- **403 审计现状核验**：网关 403 同步调用下游审计接口已随 T-ACCESS-164 删除，本卡核验全模块无残留同步审计调用并维持本地结构化 WARN 日志。
- **路径匹配同口径**：全部按路径放行的判定（含 access-service 匿名公开路径判定）经共享 `normalizedPath` 匹配，同一资源的不同写法结论一致，不出现「网关放行、下游拒绝」的分裂。

## 验收对照

- [ ] 准入快照拆分为两层独立协议与本地缓存：① 服务路由表缓存 Key = `(tenantId, serviceCode)`，同服务所有用户共享 1 份，精确路径存 `HashMap` O(1) 查找、通配路径预编译为 Spring `PathPattern` 列表，匹配前经 `perm-common` 共享 `normalizedPath` 规范化，保留 `configGeneration` 自一致校验；② 用户准入候选缓存 Key = `(tenantId, subjectType, userId, serviceCode)`，仅存用户命中的 `(type, op)` 候选、显式 `conditionKind` 与可下推 CEL 表达式及 `conditionTimeZone`；消除 O(U × R) 内存膨胀与单快照 240 KiB 合并载荷瓶颈。
- [ ] 补齐矩阵参数 `;` 绕过负测（如 `/api/example/demo;a=1/...`）、精确与 `PathPattern` 混合歧义检测（多匹配异要求 `CONFIG_FAULT`/503、多匹配同要求去重、无注册匹配 `DENY`/403）、两层快照各自回源去重与配置代次失效自一致回归锁。
- [ ] `BrowserSessionFilter` 改为仅在请求携带浏览器 Cookie 时按需切异步线程（或响应式 Redis 读取），不带 Cookie 的 Bearer / M2M / OAuth2 / 匿名请求在 `BrowserSessionFilter` 内不发生线程切换（有线程断言单测；其中 M2M / OAuth2 透传 / 匿名白名单流量全程留在 Netty EventLoop，Bearer 流量在 `AuthTokenFilter` 内的阻塞 Sa-Token 校验不在本卡改造范围）。
- [ ] `InvalidationMarker` 改为按 `tenantId` 分片（`ConcurrentHashMap<Long, TenantEpochState>` + 无锁 `AtomicLong`），消除全局 `synchronized` 锁与跨租户清空失效标记窗口；快照有效期比较统一使用 UTC `Instant`；核验网关 403 同步审计调用已清除、保留本地结构化日志，并消除单飞缓存取消滞留引发的 `PermissionFilterTest` 跨用例超时告警串扰。
- [ ] 网关其余按路径放行的匹配统一经 `perm-common` 共享 `normalizedPath`：`PermissionFilter` 的准入路由匹配、`BrowserSessionFilter` 的入口分类与 `M2mCredentialFilter` 的端点匹配（现读解码后的请求路径）、`TenantGateFilter` 的强制改密放行（现读原始请求路径），以及 access-service 匿名公开路径判定 `RequestContextInterceptor.isPublicPath`（现按原始请求 URI）；改后同一资源的尾斜杠、重复斜杠与非保留字符编码变体在各处结论一致，逐处补行为回归锁。
- [ ] `access-service`、`perm-common`、`gateway` 相关单测/容器测（含 `InterfaceAdmissionHeavyPgIT`、`InterfaceAdmissionMatcherTest`、`PermissionFilterTest`、`InvalidationMarkerTest`）与 `ExampleProtectedApiE2EIT` 通过。

## 非目标 / 遗留

- 不改变网关 fail-closed 安全边界与 30 秒失效传播时序推导（缓存目录边界校验 `GatewayCacheBoundaryValidator` 按两层目录同步覆盖）。
- 不在本卡修改 `AuthTokenFilter` 对 Redis 不可用返回 500 还是 503 的既有状态码（见 [Q-092](../pending-problems.md#q-092)，待单独决策）。
- 不在本卡引入 OAuth2 `/oauth2/**` 网关路由（归 [T-ACCESS-184](T-ACCESS-184.md)）。
