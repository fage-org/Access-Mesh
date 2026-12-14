---
doc_type: task
id: T-ACCESS-181
title: Gateway 两层准入缓存、PathPattern 路由匹配与全链响应式化（§10.1）
status: done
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
  - docs/ops/runbook-service-mode-switch.md#runtime-inventory
depends_on:
  - T-ACCESS-180
acceptance:
  - "准入快照拆分为两层独立协议与本地缓存：① 服务路由表缓存 Key = `(tenantId, serviceCode)`，同服务所有用户共享 1 份，精确路径存 `HashMap` O(1) 查找、通配路径预编译为 Spring `PathPattern` 列表，匹配前经 `perm-common` 共享 `normalizedPath` 规范化，保留 `configGeneration` 自一致校验；② 用户准入候选缓存 Key = `(tenantId, subjectType, userId, serviceCode)`，仅存用户命中的 `(type, op)` 候选、显式 `conditionKind` 与可下推 CEL 表达式及 `conditionTimeZone`；消除 O(U × R) 内存膨胀与单快照 240 KiB 合并载荷瓶颈。"
  - "补齐矩阵参数 `;` 绕过负测（如 `/api/example/demo;a=1/...`）、精确与 `PathPattern` 混合歧义检测（多匹配异要求 `CONFIG_FAULT`/503、多匹配同要求去重、无注册匹配 `DENY`/403）、两层快照各自回源去重与配置代次失效自一致回归锁。"
  - "`BrowserSessionFilter` 改为仅在请求携带浏览器 Cookie 时按需切异步线程（或响应式 Redis 读取），不带 Cookie 的 Bearer / M2M / OAuth2 / 匿名请求在 `BrowserSessionFilter` 内不发生线程切换（有线程断言单测；其中 M2M / OAuth2 透传 / 匿名白名单流量全程留在 Netty EventLoop，Bearer 流量在 `AuthTokenFilter` 内的阻塞 Sa-Token 校验不在本卡改造范围）。"
  - "`InvalidationMarker` 改为按 `tenantId` 分片（`ConcurrentHashMap<Long, TenantEpochState>` + 无锁 `AtomicLong`），消除全局 `synchronized` 锁与跨租户清空失效标记窗口；快照时效字段沿用仓库统一的 `LocalDateTime`，有效期比较用同一个进程时钟；核验网关 403 同步审计调用已清除、保留本地结构化日志，并消除单飞缓存取消滞留引发的 `PermissionFilterTest` 跨用例超时告警串扰。"
  - "网关其余按路径放行的匹配统一经 `perm-common` 共享 `normalizedPath`：`PermissionFilter` 的准入路由匹配、`BrowserSessionFilter` 的入口分类与 `M2mCredentialFilter` 的端点匹配（现读解码后的请求路径）、`TenantGateFilter` 的强制改密放行（现读原始请求路径），以及 access-service 匿名公开路径判定 `RequestContextInterceptor.isPublicPath`（现按原始请求 URI）；改后同一资源的尾斜杠、重复斜杠与非保留字符编码变体在各处结论一致，逐处补行为回归锁。"
  - "`access-service`、`perm-common`、`gateway` 相关单测/容器测（含 `InterfaceAdmissionHeavyPgIT`、`InterfaceAdmissionMatcherTest`、`PermissionFilterTest`、`InvalidationMarkerTest`）与 `ExampleProtectedApiE2EIT` 通过。"
design_writeback:
  required: true
  status: done
last_updated: 2026-12-14
---

## 背景

依据[重构方案 §10.1](../design/iam-architecture-refactoring-design.md#s10-1-gateway)，现行网关准入快照按 `(tenantId, subjectType, userId, serviceCode)` 将「服务全部启用路由表」与「用户准入候选」合装在同一份缓存对象中，导致在线用户数 U 与服务路由数 R 呈 O(U × R) 内存膨胀并逼近 240 KiB 单快照上限；路径匹配仍使用 `AntPathMatcher` 线性扫描且未剥离矩阵参数 `;`；`BrowserSessionFilter` 无条件对全部流量执行 `.subscribeOn(Schedulers.boundedElastic())`；`InvalidationMarker` 使用全局 `synchronized` 锁与全局 epoch，单租户清理会波及其他租户。同时，T-ACCESS-177 遗留记录显示 `InterfaceSnapshotLoadRegistry` 单飞缓存未随订阅方超时取消导致网关用例间偶发晚到超时告警串扰。本卡完成 Gateway 两层缓存、路由匹配与全链响应式化升级。另有 T-ACCESS-180 遗留的路径匹配口径不统一（[Q-104](../pending-problems.md#q-104)、[Q-105](../pending-problems.md#q-105)）：网关还有四处、access-service 一处按路径放行的判定未使用共享 `normalizedPath`，并入本卡一并统一。

## 范围

| 位置 | 改动内容 |
|---|---|
| `perm-sdk/perm-common` + `access-service`（`engine`） | 拆分准入快照契约与组装逻辑：提供独立的服务路由表快照（routes + `configGeneration` + `expiresAt`）与用户准入候选快照（`operationCandidates` + `conditionKind`/`conditionExpression` + `conditionTimeZone` + `expiresAt`）；服务配置/映射变更触发的 `serviceCode` 失效广播由网关联动驱逐该服务的路由表缓存及该服务下全部用户的候选缓存；角色/权限/互斥变更只动候选层（带角色维度的广播按租户整体清，仅带用户维度的按用户精确清）；租户级失效覆盖该租户两层；保留 `configGeneration` 构建期自一致与 20070/20071 配置故障语义。 |
| `gateway`（`cache` + `service` + `filter`） | 在 `GatewayCacheCatalog` 注册两层独立 `L1_ONLY` 缓存目录（服务路由表 + 用户准入候选）并分别接入 `InterfaceSnapshotLoadRegistry`（修正取消/超时清理防晚到告警串扰）；路由表缓存装载时编译为「精确路径 `HashMap` + 预编译 `PathPattern` 列表」，经 `perm-common` 共享 `normalizedPath` 匹配；`InterfaceAdmissionMatcher` 接收两层快照完成四态判定（`ALLOW`/`FALLBACK`/`DENY`/`CONFIG_FAULT`），有效期按进程时钟比较；`PermissionFilter` 与 `PermInvalidationSubscriber` 按两层粒度精确驱逐。 |
| `gateway`（响应式化与分片失效） | 改造 `BrowserSessionFilter`：先在当前 EventLoop 检查请求是否携带浏览器会话 Cookie，无 Cookie 的 Bearer / M2M / OAuth2 / 匿名流量零线程切换直接放行 `chain.filter`；仅携带浏览器 Cookie 时按需走异步/响应式会话绑定校验。重写 `InvalidationMarker` 为按 `tenantId` 分片的 `ConcurrentHashMap<Long, TenantEpochState>` + `AtomicLong`，单租户清理/重连互不干扰。 |
| `gateway`（`filter`）+ `access-service`（`infrastructure`） | 其余按路径放行的匹配改用共享 `normalizedPath`：`PermissionFilter` 准入路由匹配、`BrowserSessionFilter` 入口分类、`M2mCredentialFilter` 端点匹配、`TenantGateFilter` 强制改密放行与 `RequestContextInterceptor.isPublicPath`，与白名单、凭证签发同口径。 |
| 技能与文档 | 同步更新 `dual-layer-cache-framework` 与 `permission-query-pipeline` 双副本技能、`.claude/rules/security-standards.md`、`docs/design/services/gateway.md`、`docs/design/access-service-api-contract.md#operation-admission-protocol`、`docs/design/access-service-architecture.md`、`docs/ops/deployment.md`、暂停恢复手册的存量自查语句、`CHANGELOG.md`，以及管理台映射表单的路径模式提示。 |

## 当前口径

- **两层独立加载与固定 fail-closed**：任一层缓存未命中均置于同一 5 秒全链路硬截止内回源加载；任一层不可达、超时、服务端配置故障或版本/时效异常均固定 fail-closed 503，绝不降级放行。
- **路由匹配确定性**：先经 `perm-common` 共享 `normalizedPath` 规范化（拒绝 `..` 穿越段、剥离矩阵参数 `;...`），再同时查精确 `HashMap` 与预编译 `PathPattern` 列表收集全部命中——多匹配同要求去重、多匹配异要求 `CONFIG_FAULT`/503、无注册匹配 `DENY`/403（`ALL` 仍不放行未注册路径）。
- **零旧合并快照残留**：两层快照切链后移除旧单层合并路由+候选的 O(U × R) 缓存目录与 `AntPathMatcher` 路由匹配代码（保留 `schemaVersion` 校验与版本护栏）。
- **两层缓存协同失效（2026-12-12 定案，已回写重构方案 §10.1）**：服务配置或接口映射变更触发 `serviceCode` 维度失效广播时，网关同步驱逐该 `(tenantId, serviceCode)` 的服务路由表缓存及该服务下全部用户的候选缓存（按跟踪索引驱逐），避免新增路由后已有用户候选缓存漏新操作并在 15s TTL 内误拒 403，同时维持契约 §25.2「接收侧（网关）不消费 `configGeneration`」既有拍板；角色/授权/互斥变更只动候选层、不动服务路由表缓存：网关无法枚举角色影响到的用户，带角色维度的广播按租户整体清理候选层，仅带用户维度的按用户精确清理。
- **403 审计现状核验**：网关 403 同步调用下游审计接口已随 T-ACCESS-164 删除，本卡核验全模块无残留同步审计调用并维持本地结构化 WARN 日志。
- **路径匹配同口径**：全部按路径放行的判定（含 access-service 匿名公开路径判定）经共享 `normalizedPath` 匹配，同一资源的不同写法结论一致，不出现「网关放行、下游拒绝」的分裂。
- **两层端点与协议版本（2026-12-13 定案）**：`interface-admission-snapshot` 由 `interface-admission-routes`（服务路由表，请求体只有 `serviceCode`）与 `interface-admission-candidates`（用户准入候选，请求体沿原三字段）取代，合并快照 DTO 删除。两层协议 `schemaVersion = 4`，网关只认 4——版本号沿准入快照协议的编号序列续排，1 至 3 是拆分前的合并快照，不复用。时效字段沿用仓库统一的 `LocalDateTime`（线格式 ISO-8601、不带偏移）。未上线不留兼容期：网关与 access-service 整批切换，回滚同样整批。
- **路由模式语法（2026-12-13 定案）**：准入路由的 `pathPattern` 只接受两种形态——规范化精确路径，或规范化路径前缀加尾部 `/**`（前缀非空时不能是根路径，`//**` 不算）；`*`、`?`、`{}` 等其他写法在保存入口拒绝，请求里的每一行都校验，只改为停用的行同样拒绝。手工新增/修改、`sync-v2` 与 bootstrap 共用保存入口 `ApiMappingWriteDomainServiceImpl.saveAll`，校验单点生效。网关本地匹配与 access-service 在线判定消费 `perm-common` 同一份编译结果（精确路径 `HashMap` + 预编译 `PathPattern` 列表）。
- **服务端同款判定一并统一（2026-12-13 定案）**：access-service 侧与验收所列五处同款、按原始请求 URI 判定的三处一并改用共享 `normalizedPath`：`ServiceAuthArbiter` 的凭证白名单、`RequestContextInterceptor` 内的平台端点与 M2M 判定、服务端 `BrowserSessionFilter` 的入口分类。
- **失效标记的清理约定**：清理与租户级失效按「取快照 → 递增代际 → 删除」丢弃标记，标记代际取自租户内的发号器，取 token 先读层代际后读键代际、校验相反；四条缺一不可，理由见 `InvalidationMarker` 类注释，规范落点见[公共锁规范](../design/redis-transaction-locks.md)「Gateway 清理代际」。

## 验收对照

- [x] 准入快照拆分为两层独立协议与本地缓存：① 服务路由表缓存 Key = `(tenantId, serviceCode)`，同服务所有用户共享 1 份，精确路径存 `HashMap` O(1) 查找、通配路径预编译为 Spring `PathPattern` 列表，匹配前经 `perm-common` 共享 `normalizedPath` 规范化，保留 `configGeneration` 自一致校验；② 用户准入候选缓存 Key = `(tenantId, subjectType, userId, serviceCode)`，仅存用户命中的 `(type, op)` 候选、显式 `conditionKind` 与可下推 CEL 表达式及 `conditionTimeZone`；消除 O(U × R) 内存膨胀与单快照 240 KiB 合并载荷瓶颈。
  - 两层协议与缓存目录：`InterfaceAdmissionRoutesResp` / `InterfaceAdmissionCandidatesResp`（`schemaVersion = 4`）对应 `gw:interface-admission-routes` 与 `gw:interface-admission-candidates`，均为 `L1_ONLY`；合并快照的端点、DTO 与缓存目录删除，旧端点不再有控制器映射（`HttpApiPathSnapshotTest.retiredPaths_haveNoControllerMappings`），旧目录的覆盖键不影响启动校验（`GatewayCacheBoundaryValidatorTest.overrideOfTheRetiredMergedSnapshotCatalogDoesNotAffectTheBoundary`）。
  - 路由表按服务共享：同服务的两个用户先后请求只拉一次路由表、各拉一次候选，第二次请求两层都不再回源——`PermissionFilterTest.routesAreSharedAcrossUsersOfTheSameService`、`secondRequestIsServedFromBothLayersWithoutRefetching`。路由表在装配时编译为精确路径 `HashMap` 加预编译 `PathPattern`（`perm-common` 的 `AdmissionRouteTable`），匹配规则见 `AdmissionRouteTableTest`。
  - 候选只存候选：候选快照带 `conditionKind` / `conditionExpression` 与 `conditionTimeZone`、不带路由字段——`InterfaceAdmissionSnapshotProjectionTest.should_carryConditionIdentityAndTimeZoneOnTheWire_withoutRouteFields`；路由表带 `configGeneration`，时效字段是不带偏移的 ISO-8601 本地时间——`should_carryRoutesAndConfigGenerationOnTheWire_withLocalDateTimeValidity`；网关经真实 HTTP 解码两层并得到同一时间——`SnapshotDecodeBudgetTest.should_decodeBothLayersOverRealHttp_keepingLocalDateTimes`；真实端点上的线格式——`InterfaceAdmissionPgIT.endpointsShouldServeInternalSecretFormAndRejectOldSecretSelfReportedService`。
  - 构建期自一致校验两层各自保留：代次在构建期间变化即废弃重建，至多三次后仍不稳定按技术故障失败；入口校验之后才停用的服务由启用状态终检识别、返回空快照——`PermissionAdmissionAppServiceImplTest.RoutesSnapshotBuild` 与 `CandidatesSnapshotBuild`；终检时服务行已不存在，空路由表的 `configGeneration` 按未登记语义取 0——`RoutesSnapshotBuild.serviceDeletedDuringBuild_finalCheckReturnsEmptyRoutesWithUnregisteredGeneration`。路由表的真库并发路径（另一连接真实提交「新增路由＋代次递增」）——`InterfaceAdmissionPgIT.snapshotBuildShouldDiscardAndRebuildWhenGenerationChangesMidBuild`。
  - 载荷上限对两层分别计量，路由表越限整份失败、不裁剪——`InterfaceAdmissionSnapshotLimitsTest`；大规模路由表与授权量下两层都可构建——`InterfaceAdmissionHeavyPgIT`.snapshotUnderLargeRouteTableAndGrantVolumeShouldNotTruncateOrExplode`。
- [x] 补齐矩阵参数 `;` 绕过负测（如 `/api/example/demo;a=1/...`）、精确与 `PathPattern` 混合歧义检测（多匹配异要求 `CONFIG_FAULT`/503、多匹配同要求去重、无注册匹配 `DENY`/403）、两层快照各自回源去重与配置代次失效自一致回归锁。
  - 矩阵参数绕过：服务只有精确路由 `GET /api/test/export`（要求 EXPORT）与通配路由 `GET /api/test/**`（要求 VIEW）、用户只有 VIEW 时，`/api/test/export`、`/api/test/export;x=1`、`/api/test/export/` 都是 503（多匹配异要求＝配置故障）。按原始路径匹配时后两种写法只命中通配路由，会按较弱的 VIEW 放行——`PermissionFilterTest.matrixParameterBypassOfAStricterExactRoute_isNotPossible`。
  - 同一请求的各种写法与规范写法到达同一匹配集合：带矩阵参数、尾斜杠、重复斜杠、非保留字符编码变体的精确路由请求照常命中——`pathVariantsOfAnExactRouteAreDecidedLikeTheCanonicalPath`；矩阵参数与重复斜杠之后的路径段仍是路径的一部分——`variantAndItsCanonicalFormReachTheSameMatchSet`；编码的分隔符不当成路径结构——`encodedSeparatorIsNotPromotedToAPathSeparator`。
  - 多匹配同要求去重、多匹配异要求 `CONFIG_FAULT`、无注册匹配 `DENY`（持 ALL 也不放行未注册路径）——`InterfaceAdmissionMatcherTest.RouteMatching`（`sameRequirementDeduped_multiMatch_n15`、`ambiguousRequirement_configFault_n14`、`twoWildcardMatchesWithDifferentRequirements_configFault`、`unregisteredPath_denied_allDoesNotBypass_n15`）。在线判定用同一路由表实现取同一组命中——`PermissionAdmissionAppServiceImplTest.OnlineRouteMatching`。配置代次失效自一致的回归锁见上一条的 `InterfaceAdmissionPgIT.snapshotBuildShouldDiscardAndRebuildWhenGenerationChangesMidBuild`。
  - 两层快照各自回源去重：同服务两个用户并发首访，路由表只回源一次、候选各回源一次——`PermissionFilterTest.inFlightLoadsAreDeduplicatedPerLayer`；逐层回源登记下并发订阅共享同一次上游调用——`InterfaceSnapshotLoadRegistryTest.concurrentSubscribersShareOneUpstreamCall`。
  - 失效与在途回源：服务级失效广播到达时，在途的两层回源都被作废并重新拉取——`GatewayInvalidationRaceTest.serviceLevelEvictDuringFirstLoad_shouldMarkBothInFlightLayersAndRefetch`；用户级失效只作废在途的候选——`userLevelEvictDuringFirstLoad_shouldMarkInFlightCandidatesAndDiscardStaleCommit`。失效竞争只重试一次，重试后再次被标记即固定 fail-closed，远端恰好调用 2 次——`PermissionFilterTest.shouldReturn503_whenTheTokenKeepsBeingInvalidatedMidFlight`。
- [x] `BrowserSessionFilter` 改为仅在请求携带浏览器 Cookie 时按需切异步线程（或响应式 Redis 读取），不带 Cookie 的 Bearer / M2M / OAuth2 / 匿名请求在 `BrowserSessionFilter` 内不发生线程切换（有线程断言单测；其中 M2M / OAuth2 透传 / 匿名白名单流量全程留在 Netty EventLoop，Bearer 流量在 `AuthTokenFilter` 内的阻塞 Sa-Token 校验不在本卡改造范围）。
  - 不带浏览器 Cookie 的 Bearer、M2M、OAuth2 透传、匿名、首次登录请求，后续过滤链在调用线程上执行（线程断言）——`BrowserSessionFilterTest.requestsWithoutBrowserCookieStayOnTheCallingThread`；带浏览器 Cookie 的请求把会话绑定校验放到 boundedElastic——`browserCookieRequestsRunSessionValidationOffTheCallingThread`。
- [x] `InvalidationMarker` 改为按 `tenantId` 分片（`ConcurrentHashMap<Long, TenantEpochState>` + 无锁 `AtomicLong`），消除全局 `synchronized` 锁与跨租户清空失效标记窗口；快照时效字段沿用仓库统一的 `LocalDateTime`，有效期比较用同一个进程时钟；核验网关 403 同步审计调用已清除、保留本地结构化日志，并消除单飞缓存取消滞留引发的 `PermissionFilterTest` 跨用例超时告警串扰。
  - 分片与层代际：标记按租户分片，路由表与候选各一个代际，类里没有 `synchronized`；一个租户的租户级清理不动其他租户的标记与在途回源，递增一层的代际只清该层的标记——`InvalidationMarkerTest.layerEpochBumpInvalidatesOnlyThatTenantAndLayer`、`bumpingOneLayerClearsOnlyThatLayersMarks`、`tenantWideClearOfOneTenantKeepsTheOtherTenantsMarksAndTokens`。
  - 清理与标记交错不复活旧回源：清理与租户级失效按「取快照 → 递增代际 → 删除」丢弃标记，标记代际取自租户内发号器，取 token 与校验的两次读取次序相反——`InvalidationMarkerTest.orphanCleanupBumpsTheEpochBeforeDroppingAnyMark`、`cleanupWithAnOldLiveSetMustNotReviveAnInvalidatedLoad`、`cleanupRacingWithFreshMarksMustNotReviveLoadsTakenBeforeThem`、`beginLoadReadsTheLayerEpochBeforeTheKeyGeneration`、`isCurrentReadsTheKeyGenerationBeforeTheLayerEpoch`。
  - 两层协同失效：只带 `userIds` 只清该用户的候选；带 `serviceCodes` 清该服务的路由表与该服务下全部用户的候选；带 `roleIds` 候选按租户整体清；租户级失效与订阅重连两层都清——`InterfaceSnapshotCacheInvalidatorTest`。
  - 有效期比较用同一个进程时钟：任一层缺时效字段或已过期都是配置故障，不按陈旧快照放行——`InterfaceAdmissionMatcherTest.expiredLayer_isConfigFault_notStaleAllow`、`missingExpiryOnEitherLayer_isConfigFault`；30 秒预算推导——`SnapshotSafetyBoundaryTest`。
  - 回显校验：两层快照的 `serviceCode`、`tenantId` 与请求一致，候选层的 `subject` 与请求主体一致，不符都是配置故障——`InterfaceAdmissionMatcherTest.serviceCodeMismatchOnEitherLayer_isConfigFault`、`snapshotsOfAnotherTenant_isConfigFault`、`candidatesOfAnotherSubject_isConfigFault`。
  - 403 留痕：网关主代码里没有审计调用（全模块检索零命中），拒绝只记本地日志、不调下游——`PermissionFilterTest.deniedRequestIsLoggedLocallyWithoutCallingDownstreamAndReturns403`。
  - 单飞取消：最后一个等待者取消即取消上游并删除登记，之后到达的请求开始新的回源；部分等待者取消不影响其余等待者——`InterfaceSnapshotLoadRegistryTest.cancellingTheLastWaiterCancelsTheUpstreamLoadAndDropsTheEntry`、`aRequestArrivingAfterAllWaitersCancelledStartsAFreshLoad`、`cancellingOneWaiterKeepsTheSharedLoadForTheOthers`。
- [x] 网关其余按路径放行的匹配统一经 `perm-common` 共享 `normalizedPath`：`PermissionFilter` 的准入路由匹配、`BrowserSessionFilter` 的入口分类与 `M2mCredentialFilter` 的端点匹配（现读解码后的请求路径）、`TenantGateFilter` 的强制改密放行（现读原始请求路径），以及 access-service 匿名公开路径判定 `RequestContextInterceptor.isPublicPath`（现按原始请求 URI）；改后同一资源的尾斜杠、重复斜杠与非保留字符编码变体在各处结论一致，逐处补行为回归锁。
  - 网关：准入路由匹配、authenticated-only 清单与在线回源传参（`PermissionFilterTest.NormalizedPathMatching`，含 `onlineFallbackReceivesTheNormalizedPath`）、浏览器会话入口分类（`BrowserSessionFilterTest.entryClassificationUsesTheNormalizedPath`、`realmOfPlatformEndpointsSurvivesMatrixParameters`）、M2M 凭证通道端点匹配（`M2mCredentialFilterTest.pathVariantsOfM2mEndpoint_setSkipAuth`）、强制改密放行（`TenantGateFilterTest.forcedUserReachesPasswordChangeWrittenAsPathVariant`）。
  - access-service：匿名公开路径（`RequestContextInterceptorTest.shouldBindAnonymous_whenPublicAuthPathWrittenAsPathVariant`）、平台公开端点（`shouldBindAnonymous_whenPlatformPublicEndpointWrittenAsPathVariant`）、M2M 判定（`ServiceAuthArbiterTest.shouldBindPrincipal_whenM2mPathWrittenAsPathVariant`）、浏览器会话入口分类（`BrowserAuthenticationTest.originCheckCoversLoginEntryWrittenAsPathVariant`）。
  - 写法变体不放宽放行面：同步端点的变体写法配纯内部密钥仍拒绝、非 M2M 路径的变体写法仍拒绝、形似改密端点的其他路径仍被租户门禁拦住、编码分隔符与相邻路径不进凭证通道——`RequestContextInterceptorTest.shouldRejectPlainInternalSecret_whenSyncEndpointWrittenAsPathVariant`、`ServiceAuthArbiterTest.shouldReject_whenNonM2mPathWrittenAsPathVariant`、`TenantGateFilterTest.forcedUserCannotReachOtherEndpointsWrittenToResemblePasswordChange`、`M2mCredentialFilterTest.encodedSeparatorOrSiblingPaths_doNotSkipAuth`。
  - 请求路径无法规范化时拒绝，不当成公开路径或 M2M 端点——`RequestContextInterceptorTest.shouldReject_whenRequestPathCannotBeNormalized`、`ServiceAuthArbiterTest.shouldReject_whenRequestPathCannotBeNormalized`。
  - 配套的保存入口校验：不支持的路径模式在写库之前整批拒绝（20071），精确路径与尾部 `/**` 可以保存——`ApiMappingWriteDomainServiceImplTest.should_rejectUnsupportedPathPattern_beforeAnyWrite`、`should_saveExactAndTrailingDoubleStarPatterns`；库里已有不合规写法的映射只改为停用同样被拒，同一次请求里改掉路径后可以停用——`should_rejectDisablingAlone_whenStoredPatternIsNotSupported`、`should_allowDisabling_whenUnsupportedPatternIsCorrectedInTheSameRequest`。
- [x] `access-service`、`perm-common`、`gateway` 相关单测/容器测（含 `InterfaceAdmissionHeavyPgIT`、`InterfaceAdmissionMatcherTest`、`PermissionFilterTest`、`InvalidationMarkerTest`）与 `ExampleProtectedApiE2EIT` 通过。
  - 证据：见完成记录的回归证据。

## 非目标 / 遗留

- 不改变网关 fail-closed 安全边界与 30 秒失效传播时序推导（缓存目录边界校验 `GatewayCacheBoundaryValidator` 按两层目录同步覆盖）。
- 不在本卡修改 `AuthTokenFilter` 对 Redis 不可用返回 500 还是 503 的既有状态码（见 [Q-092](../pending-problems.md#q-092)，待单独决策）。
- 不在本卡引入 OAuth2 `/oauth2/**` 网关路由（归 [T-ACCESS-184](T-ACCESS-184.md)）。
- 映射变更联动清空该服务全部用户的候选缓存：维持现行做法（2026-12-13 定案），用户规模上来后的集中回源登记为 [Q-107](../pending-problems.md#q-107)。

## 完成记录

- **共享路由表（`perm-common`）**：`AdmissionRouteTable` 把一个服务的启用路由编译成精确路径表加预编译 `PathPattern` 列表，网关本地判定与 access-service 在线判定共用同一个类。路径模式只有两种受支持的形态——规范化精确路径，或规范化前缀加尾部 `/**`；「规范化」即与共享 `normalizedPath` 对自身求值的结果相等，`*`、`?`、`{var}`、矩阵参数、重复或尾斜杠（含 `//**` 这类根前缀的重复斜杠——剥掉尾部 `/**` 后只剩 `/`，编译后只命中根路径）、小写或非保留字符的 `%XX` 转义都不满足。`match` 取一个请求的全部命中，由调用方裁决（无命中拒绝，多命中且要求不同按配置故障），匹配的输入必须是 `normalizedPath` 的结果。协议版本只有一个来源 `AdmissionSnapshotSchema.CURRENT_SCHEMA_VERSION = 4`，其余版本一律不识别。
- **两层快照协议**：`interface-admission-snapshot` 由 `interface-admission-routes`（请求 `{serviceCode}`）与 `interface-admission-candidates`（请求 `{subjectTypeCode, subjectExternalId, serviceCode}`）取代；合并快照的请求/响应 DTO、Feign 方法、网关缓存目录 `gw:interface-admission-snapshot` 与配置键 `gateway.permission.interface-admission-snapshot-path` 删除。时效字段沿用仓库统一的 `LocalDateTime`。路由条数与载荷字节的边界对两层分别计量，越限整份失败、不裁剪。未登记或停用的服务返回成功的空快照（终检时服务行已不存在，`configGeneration` 按未登记语义取 0），网关本地无命中即拒绝。契约见[契约总册 §25](../design/access-service-api-contract.md#operation-admission-protocol)。
- **保存入口的路径模式校验**：手工新增/修改、`sync-v2` 与 bootstrap 共用 `ApiMappingWriteDomainServiceImpl.saveAll`，不支持的写法在写库之前整批拒绝（20071）。存量里不合规的映射只能来自直写或升级前的数据：路由表快照整份失败，在线判定对该服务同一请求方法的请求同样返回 20071，网关对终端 503；候选快照不校验路径模式。库里已有不合规写法的映射只改为停用同样被拒，须在同一次请求里改掉路径或删除。升级前按[部署基线](../ops/deployment.md#admission-snapshot-two-layers)执行[暂停恢复手册](../ops/runbook-service-mode-switch.md#runtime-inventory)的查询⑦自查；该查询的判定与 `AdmissionRouteTable.supports` 在 44382 条样本上逐条比对一致，样本含空串、根前缀的重复斜杠与被普通字符打断的多字节转义。在本机恢复快照库（2026-10-18 的数据，246 条启用映射）上执行的结果为空。管理台映射表单的提示文案与新建默认值随新规则调整。
- **Gateway 两层缓存**：`GatewayCacheCatalog.INTERFACE_ADMISSION_ROUTES`（15s / 4096 条）与 `INTERFACE_ADMISSION_CANDIDATES`（15s / 50000 条），都是 `L1_ONLY`，`GatewayCacheBoundaryValidator` 逐目录校验有效 TTL 不超过 15 秒。`PermissionFilter` 逐层判断缓存是否可用（缺失、被失效标记、已过期都驱逐并回源），两层在同一个截止时间内并行加载，失效竞争时只重拉被作废的那一层；任一层回源不可达或超时，或两层的版本、时效、租户／服务／主体回显不合规，都回 503。空路由表按「无命中即拒绝」缓存；错误信封与无法编译的路由表不缓存。
- **失效协同**：`PermInvalidateEvent` 只带 `userIds` 时只清候选层；带 `serviceCodes` 时清该服务的路由表，并清该服务下全部用户的候选；带 `roleIds`，或 `userIds` 与 `serviceCodes` 并存时，候选层按租户整体清；租户级失效与订阅重连两层都清。`InvalidationMarker` 按租户分片，路由表与候选各一个代际，提交沿用「先校验、写入、再校验」；清理与租户级失效按「取快照 → 递增代际 → 删除」丢弃标记，配合标记代际发号与两次读取的次序约定，清理与标记交错时旧回源不复活。回源登记按层各一份，最后一个等待者取消时取消上游并删除登记。
- **`BrowserSessionFilter`**：先看请求是否带浏览器会话 Cookie。只有带 Cookie 的请求才把后续处理放到 boundedElastic（会话绑定校验要同步读 Redis），其余请求不切线程。
- **按路径放行的判定读同一份规范化路径**：网关侧是准入路由匹配、authenticated-only 清单、在线回源传参、浏览器会话入口分类、M2M 凭证通道端点匹配、强制改密放行；access-service 侧是匿名公开路径与平台端点判定、M2M 判定与凭证白名单、浏览器会话入口分类。白名单、OAuth2 透传与 authenticated-only 清单的配置式匹配仍用 `AntPathMatcher`，匹配对象是规范化后的路径。
- **文档与技能**：Gateway 服务设计、契约总册 §12.2 / §18.4 / §24.1 / §25、架构与引擎三册、服务认证、重构方案 §7.1 / §8.2 / §10.1、access-service 架构与能力包结构、DTO 对账、扩展指南、公共锁规范「Gateway 清理代际」、部署基线与暂停恢复手册、待解决问题登记册、`CHANGELOG.md`；`dual-layer-cache-framework` 与 `permission-query-pipeline` 技能双副本、`.claude/rules/security-standards.md`。[Q-104](../pending-problems.md#q-104)、[Q-105](../pending-problems.md#q-105) 随本卡收敛。
- **未实测项**：
  - 没有做新旧版本并排运行的部署演练。「整批切换」的依据是 `InterfaceAdmissionMatcherTest.unknownSchemaVersionOnEitherLayer_isConfigFault_n22`、旧端点已无控制器映射与旧目录覆盖键不影响启动校验的断言，不是两套版本真实混跑的结果。
  - 候选层的构建期代次校验只有单元测试（`PermissionAdmissionAppServiceImplTest.CandidatesSnapshotBuild`），真库并发用例只做了路由表层。
  - 存量不合规映射让服务回 503 这一条没有在真实存量库上验证，依据是 `InterfaceAdmissionSnapshotProjectionTest.should_compileRouteTable_andRejectUnsupportedPatternAsConfigFault`、`PermissionAdmissionAppServiceImplTest.throwsConfigFault_whenStoredPatternIsNotSupported` 与上面的查询⑦比对。
  - 管理台映射表单没有组件级测试，本次只改了提示文案与新建默认值；`service-interface` 目录的 vitest 用例通过。
- **回归证据**：2026-12-14 `mvn clean test -T 1C -Dtest.useLocalInfra=true -De2e.forkCount=1`（收口形态，含 e2e 与 heavy；两个参数分别指向常驻测试容器与 E2E 串行，都不是跳过开关）——surefire 报告合计 3945 项，0 失败、0 错误、0 跳过，12 个 reactor 模块全部 SUCCESS，用时 17:33 min (Wall Clock)；e2e 模块 48 项全部实跑（`ExampleProtectedApiE2EIT` 14 项、`BasicRoleGrantVerticalSliceE2EIT` 13 项），`InterfaceAdmissionHeavyPgIT` 2 项已执行。前端：本卡改动的两个文件 eslint / prettier / stylelint 通过，`service-interface` 目录 vitest 46 项通过，`pnpm typecheck` 通过（2026-12-13，之后前端没有改动）。
