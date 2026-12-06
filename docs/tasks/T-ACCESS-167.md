---
doc_type: task
id: T-ACCESS-167
title: 租户门禁云原生化与原生会话 credential_version
status: done
plan: docs/plans/iam-architecture-refactoring-plan.md
domain: cross-service
design_refs:
  - docs/design/iam-architecture-refactoring-design.md#s8-4-tenant-gate
  - docs/design/iam-architecture-refactoring-design.md#s8-1-oauth2
  - docs/design/tenant-lifecycle.md#redis-gate
  - docs/design/services/gateway.md
  - docs/ops/deployment.md
  - docs/design/access-service-api-contract.md#contract-section-26-4
  - docs/design/access-service-architecture.md
  - docs/ops/tenant-operations.md
  - docs/design/frontend/login.md
depends_on:
  - T-ACCESS-163
  - T-ACCESS-165
acceptance:
  - "Flyway `V1__init_schema.sql` 中 `sys_tenant` 新增 `gate_revision BIGINT NOT NULL DEFAULT 1`（每次 `1→0` 与 `0→1` 启停变更均递增；`session_epoch` 保持仅 `1→0` 递增），`sys_user` 新增 `credential_version BIGINT NOT NULL DEFAULT 1`（改密与重置密码递增）。"
  - "`common` 租户门禁协议与 `tenant-gate.lua` 彻底移除 `INFO`、`run_id` 与多 Key `READ_BATCH` Lua；单租户单 Key `access:tenant-gate:{tenantId}` 存储 `\"{status}|{session_epoch}|{gate_revision}\"` 并带短 TTL（15~30s，可配置）；读路径走普通单 Key `GET`，写路径走无 `INFO` 单 Key Lua 按严格 `new_gate_revision > current_gate_revision` 条件写入。"
  - "`TenantGateRepairScheduler` 维持纯 `@Scheduled` + PG `FOR UPDATE SKIP LOCKED`，只把「记录存在但落后于数据库」的租户交修复流程：修复在行锁内从 PG 重读最新 `status`/`session_epoch`/`gate_revision` 后按单 Key 条件写入；键缺失由读路径按需回源，巡检不重建也不续期，不再调用多 Key `READ_BATCH` 或盲目延长 TTL。"
  - "`access-service` 提供受控内部端点 `/internal/tenant-gate/resolve`（走内部服务认证）；`gateway` `TenantGateFilter` 遇 Key 缺失或 `BLOCKED` 时执行单租户进程内合并回源（短超时默认 500ms），回源失败或超时一律 fail-closed 返回 503。"
  - "`TenantSessionStamp`、`TenantAccessGuard`、`TenantGateFilter` 及登录/改密/重置密码链路移除 `redisProcessId` 依赖，补齐 `credential_version` 校验（改密/重置密码后旧原生会话被拒绝）；同步回写 `tenant-lifecycle.md`「Redis 即时门禁」一节与 `docs/ops/deployment.md`（关闭门禁/会话 Redis 旧 RDB 恢复基线）；定向容器测试与单测全绿。"
design_writeback:
  required: true
  status: done
last_updated: 2026-12-06
---

## 背景

依据[重构方案 §8.4](../design/iam-architecture-refactoring-design.md#s8-4-tenant-gate)与[§8.1](../design/iam-architecture-refactoring-design.md#s8-1-oauth2)，实施前的租户门禁在每次请求的 Lua 脚本内调用 `redis.call('INFO', 'server')` 读取 `run_id`，并使用多 Key `READ_BATCH` Lua，与公有云托管 Redis（常禁用 `INFO`）及 Redis Cluster 跨槽限制不兼容；同时 `session_epoch` 仅在停用时递增，若只用 `session_epoch` 做条件写会在「停用后重新启用」时产生同代次写竞争。本卡落地无 `INFO` 的租户门禁与 `credential_version` 会话校验，显式取代 [tenant-lifecycle.md](../design/tenant-lifecycle.md#redis-gate)「Redis 即时门禁」一节的单主 `run_id` 绑定条款。

## 范围

| 模块 / 位置 | 实施前 | 目标 |
|---|---|---|
| `V1__init_schema.sql`、`SysTenant`、`SysUser`、`TenantMapper`、`UserMapper` | 无 `gate_revision`、`credential_version` | `sys_tenant` 增 `gate_revision BIGINT NOT NULL DEFAULT 1`；`sys_user` 增 `credential_version BIGINT NOT NULL DEFAULT 1`；启停状态变更同时递增 `gate_revision`（停用时同步递增 `session_epoch`）；改密/重置密码递增 `credential_version` |
| `common/security` 与 `security/tenant-gate.lua` | Lua 调 `INFO`/`run_id`、多 Key `READ_BATCH`；`TenantSessionStamp` 存 `redisProcessId` | 去掉 `INFO`/`run_id`/`READ_BATCH`；单 Key `access:tenant-gate:{tenantId}` 值 `"{status}\|{session_epoch}\|{gate_revision}"` + 短 TTL（15~30s）；单 Key 写 Lua 严格比较 `new_gate_revision > current_gate_revision`；`TenantSessionStamp` 改存 `epoch`、`credentialVersion`、`forceResetPwd` |
| `access-service/tenant`、`auth`、`user` | `TenantGateRepairScheduler` 调 `readBatch`；无内部回源端点；改密靠截取密码盐前缀 | 新增受控内部端点 `/internal/tenant-gate/resolve`（查 PG 并按 `gate_revision` 条件回填 Redis）；`TenantGateRepairScheduler` 只把记录存在但落后于数据库的租户交修复流程；`TenantAccessGuard` 与登录/改密链路按 `credential_version` 签发与校验 |
| `gateway` | `TenantGateFilter` 执行 `READ_SESSION` Lua 并核对 `redisProcessId` | 正常流量执行单 Key `GET`；遇 Key 缺失或 `BLOCKED` 时走单租户进程内合并回源 `/internal/tenant-gate/resolve`（短超时 ~500ms，失败 fail-closed 503）；校验 `session_epoch`、`credential_version` 与 `forceResetPwd` |
| 文档与部署基线 | `tenant-lifecycle.md`「Redis 即时门禁」一节要求单主 `run_id` | 显式回写云原生门禁协议，并在 `docs/ops/deployment.md` 写明承载门禁与会话的 Redis 须关闭旧 RDB 快照自动恢复（或放流量前清空门禁与会话键） |

## 当前口径

- **单键记录与读路径**：每租户一个键 `access:tenant-gate:{tenantId}`，值 `{status}|{session_epoch}|{gate_revision}`，存活时间取 `access.tenant.gate.ttl`（默认 20 秒，限定 15~30 秒，超出范围启动失败）。正常流量只做普通单键 `GET`，不执行 Lua、不调用 `INFO`。记录缺失、格式非法或处于预阻断（`BLOCKED`）时回源数据库已提交事实，再按代次条件回填：access-service 进程内直接查库，Gateway 经内部端点回源、不直连数据库。类型不符的键在 access-service 侧按格式非法处理，在 Gateway 侧按 Redis 读取故障处理。
- **写路径**：单键 Lua 只调用 `GET` 与 `SET`。预阻断无条件覆盖；发布要求新代次严格大于当前代次，同代次与更小代次返回 `REJECTED`；修复在此基础上还可以替换同代次的预阻断记录，因此只有持行锁的修复能清掉状态变更留下的预阻断。代次按十进制数字字符串比较，超出双精度整数范围仍精确；超出 64 位有符号整数范围的记录视为无法识别。协议权威见[租户生命周期](../design/tenant-lifecycle.md#redis-gate)。
- **状态变更顺序**：租户行锁内先写预阻断记录，再更新数据库（`gate_revision` 随每次启停状态变化递增，`session_epoch` 仍只在停用时递增），事务提交后按严格大于条件发布。发布失败时数据库事实已生效，残留的预阻断记录使读路径回源；迟到的旧状态写入因代次落后被拒绝。
- **巡检只修不一致**（2026-12-06 用户确认，[重构方案 §8.4](../design/iam-architecture-refactoring-design.md#s8-4-tenant-gate)）：`TenantGateRepairScheduler` 维持纯 `@Scheduled` + PG `FOR UPDATE SKIP LOCKED`，只把「记录存在但落后于数据库」的租户（预阻断、无法识别、代次更小）交修复流程，修复在行锁内重读数据库事实后按条件写入。键缺失是短存活时间下的常态，由读路径按需回填，巡检不重建也不续期；取代建卡时「续期前核对一致再写入」的口径。
- **Gateway 回源**：`/internal/tenant-gate/resolve` 只接受内部密钥的纯服务调用，不在网关路由表内（[契约 §26.4](../design/access-service-api-contract.md#contract-section-26-4)）；Gateway 按租户合并进程内的并发回源、不缓存结果，超时取 `gateway.permission.tenant-gate-resolve-timeout`（默认 500ms，上限 5 秒）。Redis 读取故障不回源，直接返回 503/11113；回源失败、超时或没有返回可信事实同样 503/11113。判定顺序：门禁未就绪 503 → 租户停用 403/11112 → 租户代次或凭据代次落后 401。
- **原生会话凭据代次**：登录在用户行锁内把当前 `credential_version` 写入令牌会话标记（租户代次、凭据代次、强制改密标记），并把同一值镜像到账号会话。自助改密、管理员重置与平台重置首管理员密码在同一事务内把 `sys_user.credential_version` 加一并同步账号会话镜像；此后仍持旧标记的令牌按会话失效（401）拒绝，不再截取 BCrypt 盐前缀比对。
- **比对基准是账号会话镜像**（2026-12-06 用户确认）：Gateway 与 access-service 用已加载的账号会话完成比对，不增加 Redis 往返。登录与改密都在用户行锁内写镜像，重新登录只会写入不小于旧值的代次，被撤销的旧令牌不会因此复活；用户最后一个令牌登出后账号会话随之删除。
- **改密后的会话去向**（2026-12-06 用户确认，[契约 §7.7](../design/access-service-api-contract.md#contract-section-7-7)）：自助改密（非强制）续用当前设备的会话，该账号在其它设备上的会话失效；管理员重置、强制改密与平台重置登出该账号的全部租户原生会话。
- **显式取代与安全边界**：本卡取代 `tenant-lifecycle.md`「Redis 即时门禁」一节基于 `INFO`/`run_id` 的防线。防旧快照复活改由部署基线、代次校验与短存活时间共同承接——承载门禁与会话的 Redis 不得自动加载旧快照后对外服务 + `session_epoch`/`credential_version` 校验 + 15~30 秒存活时间的收敛窗口。
- **上游 SNAPSHOT 刷新**：改动 `common` 后须先执行 `mvn install -pl common -DskipTests`（或把 `common` 放进同一 reactor）再编译/测试 `access-service` 与 `gateway`。

## 验收对照

- [x] Flyway `V1__init_schema.sql` 中 `sys_tenant` 新增 `gate_revision BIGINT NOT NULL DEFAULT 1`（每次 `1→0` 与 `0→1` 启停变更均递增；`session_epoch` 保持仅 `1→0` 递增），`sys_user` 新增 `credential_version BIGINT NOT NULL DEFAULT 1`（改密与重置密码递增）。（`AccessServiceSchemaPostgresTest.shouldCarryGateAndCredentialGenerations` 锁列类型、非空、默认值与正数约束；`TenantOpeningPgIT.tenantCodeLoginRequiresDifferentPasswordAndFreshSessionAfterResume` 与 `credentialVersionRetiresOnlyOtherDevicesOnSelfChangeAndEveryDeviceOnPlatformReset` 锁递增行为）
- [x] `common` 租户门禁协议与 `tenant-gate.lua` 彻底移除 `INFO`、`run_id` 与多 Key `READ_BATCH` Lua；单租户单 Key `access:tenant-gate:{tenantId}` 存储 `"{status}|{session_epoch}|{gate_revision}"` 并带短 TTL（15~30s，可配置）；读路径走普通单 Key `GET`，写路径走无 `INFO` 单 Key Lua 按严格 `new_gate_revision > current_gate_revision` 条件写入。（`TenantGateProtocolTest.scriptShouldStaySingleKeyWithoutInfoOrBatchCommands` 锁脚本只含 `GET`/`SET`；`TenantGateRedisIT` 对真实 Redis 锁预阻断、条件发布、修复、存活时间，以及禁用 `INFO` 且只放行门禁键的账号可完成全部读写）
- [x] `TenantGateRepairScheduler` 维持纯 `@Scheduled` + PG `FOR UPDATE SKIP LOCKED`，只把「记录存在但落后于数据库」的租户交修复流程：修复在行锁内从 PG 重读最新 `status`/`session_epoch`/`gate_revision` 后按单 Key 条件写入；键缺失由读路径按需回源，巡检不重建也不续期，不再调用多 Key `READ_BATCH` 或盲目延长 TTL。（口径按 2026-12-06 用户确认收窄，取代建卡时「续期前核对一致再写入」；`TenantGateRepairSchedulerTest`、`TenantGateRepairAppServiceImplTest`、`TenantOpeningPgIT.failedSuspensionKeepsTheCommittedFactWhileTheLeftoverBlockIsReadThroughAndThenRepaired`）
- [x] `access-service` 提供受控内部端点 `/internal/tenant-gate/resolve`（走内部服务认证）；`gateway` `TenantGateFilter` 遇 Key 缺失或 `BLOCKED` 时执行单租户进程内合并回源（短超时默认 500ms），回源失败或超时一律 fail-closed 返回 503。（`TenantGateFilterTest`、Gateway 的 `TenantGateResolverTest`、`SecurityMatrixIT.tenantGateResolve_acceptsOnlyPlainInternalServiceCalls`、`GatewayApplicationConfigTest.routesAreDefined` 锁回源端点不被任何路由匹配、`HttpApiPathSnapshotTest.internalPaths_matchRegisteredOnes`）
- [x] `TenantSessionStamp`、`TenantAccessGuard`、`TenantGateFilter` 及登录/改密/重置密码链路移除 `redisProcessId` 依赖，补齐 `credential_version` 校验（改密/重置密码后旧原生会话被拒绝）；同步回写 `tenant-lifecycle.md`「Redis 即时门禁」一节与 `docs/ops/deployment.md`（关闭门禁/会话 Redis 旧 RDB 恢复基线）；定向容器测试与单测全绿。（`TenantNativeSessionTest`、`UserAppServiceResetPasswordGateTest`、`AuthTokenFilterTest`、`TenantSessionStampTest`）

## 非目标 / 遗留

- 认证防爆破限流（登录/验证码/OAuth2 滑动窗口限流及登录锁定前置）排入阶段三，不在本卡实现。
- OAuth2/OIDC 令牌的 `se`/`cv` 校验随阶段三 Spring Authorization Server 一并落地；OAuth2 旧链继续按密码盐前缀指纹核对密码代际，不读取 `sys_user.credential_version`。
- 已初始化的存量库须按[部署说明](../ops/deployment.md)备份重建，不提供原地迁移；升级后升级前签发的租户原生 token 缺少凭据代次标记，按会话失效处理，用户重新登录。
- 仓库 Compose 的本地预览 Redis 仍为默认 RDB 加数据卷，只用于本机开发，未随生产基线调整。
- 全仓全量回归（含 heavy 组与前端）归 [T-ACCESS-168](T-ACCESS-168.md) 联合回归验收。
- Redis 整体不可用时网关在会话校验阶段返回 500/`99999` 而不是 503，属网关存量行为；本卡只在运维文档写明现状，是否统一映射另议（Q-092）。

## 完成记录

实施与验证完成于 2026-12-06。

**回归证据（2026-12-06）**

- access-service 整模块（单测轨 + 容器组，单 fork 串行，common 同 reactor）：`mvn -B -o test -pl common,access-service --fail-at-end -Dit.forkCount=1` → BUILD SUCCESS（17 分 55 秒）。common 143 项全过；access-service 单测轨 1946 项全过，容器组 577 项全过，均 0 跳过。这是最终代码：评审之后只改了文档。
- e2e：`mvn -B -o test -pl e2e -am -Dtest='*E2EIT,E2eProcessSupportTest' -DskipTestcontainers=true -Dsurefire.failIfNoSpecifiedTests=false` → BUILD SUCCESS（12 分 44 秒），41 项 0 失败 0 跳过。
- gateway 与 example-service：`mvn -B -o test -pl access-service,common,gateway,example-service --fail-at-end -Dit.forkCount=1`（7 分 15 秒）中 gateway 166 项、example-service 91 + 85 项全过，0 跳过；这两个模块的代码此后没有改动。
- 此前两次没有跑完的记录：
  - 上面这次四模块运行里，access-service 单测轨 1945 项中 1 项出错（`TenantGateResolverTest` 的设桩写法，见「实施中订正的事项」），容器组没有执行。
  - 修正后的首次整模块运行（common 同 reactor，25 分 07 秒）单测轨 1946 项全过，容器组 577 项中 1 项失败：`ResourceAssociationAuthorizationPgIT.shouldSerializeGrantAndUnbindUntilCommit` 等待树写锁 8 秒超时。该类本卡没有改动，当时机器同时在跑外部评审。隔离复跑（`mvn -B -o test -pl common,access-service -Dit.forkCount=1 -Dtest=ResourceAssociationAuthorizationPgIT -Dsurefire.failIfNoSpecifiedTests=false`）10 项全过，随后整模块重跑即上面这次全绿。定性为负载抖动，成因没有证实。
- 未在本卡执行：全仓全量回归（`mvn test -T 1C`，含 heavy 组）、前端检查与依赖扫描，归 T-ACCESS-168。
- 活文档相对链接与锚点扫描无断链。残留扫描按英文标识符与中文关键词各做一遍（中文一遍是评审补出的），修正后活文档与源码中的命中只有有意保留的取代声明、负向断言与任务卡。

**回归锁强度**

反向变异后对应用例变红，恢复源码后复跑通过：

- 发布条件放宽为「大于或等于」 → `TenantGateRedisIT.publicationOfAnOlderOrEqualRevisionIsRejected`、`blockReplacesAnyRecordAndUnlockedReaderCannotClearItAtTheSameRevision`、`revisionsAndEpochsBeyondDoublePrecisionCompareExactly`。
- 会话标记不再比对凭据代次 → `TenantNativeSessionTest.sessionIssuedBeforePasswordChangeIsRejected`、`accountSessionWithoutCurrentCredentialVersionIsRejected`。
- access-service 读路径不再回源 → `TenantNativeSessionTest.missingOrMalformedGateRecordIsResolvedFromDatabase`、`preBlockRecordIsResolvedNotTrusted`、`resolveFailureOrMissingTenantIsUnavailable`。
- Gateway 读路径不再回源 → `TenantGateFilterTest.missingKeyIsResolvedFromDatabaseAndCacheFillIsLeftToAccessService`、`blockedOrMalformedRecordIsResolvedNotTrusted`。
- 新增用户不再补默认凭据代次 → `UserDomainServiceImplTest.shouldDefaultCredentialVersionOnInsert`。
- 门禁存储不再容错类型不符的键 → `TenantGateRedisIT.recordOfAnotherRedisTypeIsMalformedAndIsReplacedOnResolve`、`readAllReturnsPresentRecordsAndReportsCorruptOnesForRepair`。
- 状态变更不再递增 `gate_revision` → `TenantOpeningPgIT.delayedResumePublicationCannotOverwriteLaterSuspension`、`publishFailureAfterCommitLeavesTheCommittedFactAndTheLeftoverBlockIsRepaired`、`tenantCodeLoginRequiresDifferentPasswordAndFreshSessionAfterResume`。
- 巡检把缺失记录也交修复 → `TenantGateRepairSchedulerTest.doesNotRepairWhenEveryRecordMatchesOrIsMissing`、`cursorFollowsTheScannedPage`、`repairsOnlyRecordsThatAreBehindTheDatabase`。

**实施中订正的事项**

实现过程中由用例先变红、随后修正的缺陷：

- Lua 脚本把超出 64 位有符号整数范围的代次当作合法当前值：记录 `ENABLED|1|9223372036854775808` 存在时仍可继续发布。补 64 位上界校验，由 `TenantGateRedisIT.revisionsAndEpochsBeyondDoublePrecisionCompareExactly` 与 `malformedRecordsNeverPermitAndAreReplacedByTheResolvedFact` 锁定。
- `TenantAccessGuard` 先比对会话标记再取门禁事实，租户已停用时返回 401 而不是 403。改为门禁结论在前，由 `TenantNativeSessionTest.disabledTenantRejectsSession` 锁定。
- `userMapper.insert(entity)` 逐列写入且不忽略 null，新增用户的 `credential_version` 落库为 NULL 违反非空约束，用户创建全部失败。写入前补默认值 1，由 `UserDomainServiceImplTest.shouldDefaultCredentialVersionOnInsert` 与租户开通旅程用例覆盖。

实现与自审中的其它订正：

- 回源失败口径收口：`TenantGateResolver` 把查库与回填的任何运行时异常统一包装为门禁未就绪（503/11113），回源端点与进程内读路径同口径；Gateway 侧回源失败、超时与空结果统一为 503/11113。
- 删除 Gateway 配置项 `gateway.permission.tenant-gate-resolve-path`：回源路径与 access-service 同源常量（`TenantGateProtocol.RESOLVE_PATH`），可配置只会让两端有对不上的可能。
- 删除 `TenantGateRepairAppServiceImplTest` 的空输入用例：空列表直接透传领域服务，不是修复服务的行为。
- `TenantGateResolverTest`（access-service）初版对已桩成抛异常的方法再次用 `when(...)` 设桩，设桩时即抛出，模块回归因此停在单测轨；拆成两个用例后通过。
- 文档订正：`services/gateway.md` 配置表删除路径配置项后留下空行把表格截断，已修复。
- claude 外部评审订正（2026-12-06，均为文档一致性，代码未改）：
  - 重构方案 §8.4「防旧快照复活替代边界」第 ② 点把 OAuth2 令牌写成已核对 `credential_version`，与同节实施口径互斥；改为按阶段表述——OAuth2 令牌在阶段三嵌入并核对，此前旧链按密码盐前缀指纹核对。
  - 租户生命周期「读路径」一条把类型不符的键写成两侧都回源，与同节「网关按门禁未就绪拒绝」矛盾；改为两侧分别表述，网关设计与 CHANGELOG 同步。
  - 部署说明称旧格式门禁记录会被读路径替换；实际旧协议键名是 `{tenantId}:access:tenant-gate:state`，与新键名不同，新协议不读取，旧键也没有过期时间；改为如实说明并给出清理方式。
  - 租户运营文档称 Redis 不可读时请求返回 503；实际 Redis 整体不可用时网关在会话校验阶段即出错，返回 500/`99999`（`SaTokenDaoForRedisTemplate` 不包装异常，用本地 jar 字节码核实）；改为区分两个故障面，行为本身登记为 Q-092。
  - CHANGELOG 同一 Unreleased 节内，「租户登录与初始化切换」一条仍写 Redis 重启后原生会话须重新登录，与本卡新增条目相反；按现行行为改写。
  - 评审补出、中文关键词扫描漏掉的现状表述：`frontend/login.md` 仍写「Redis 重启后的租户进程代次门禁」，按现行规则改写。同批补扫「进程代次」「进程标识」「重启与会话」等中文关键词，活文档中未再发现其它残留。

**实施中自行决定的连带处置**（可在评审中翻案）

- Gateway 读到类型不符的键按 Redis 读取故障处理（503/11113，不回源），直到巡检用合法记录替换它；access-service 读路径把类型不符的键按「无法识别」回源。`RedisTenantGateStore.readAll` 的流水线里任一命令因类型不符失败时退回逐键读取。
- access-service 进程内回源不做并发合并，每个请求直接查库；只有 Gateway 侧合并。
- 租户列表与详情的既有字段 `accessState` 取值调整（[契约 §26.2](../design/access-service-api-contract.md#contract-section-26)）：记录与数据库事实一致取记录状态；键缺失或格式非法取数据库状态（读路径按需回源，不再显示为未就绪）；Redis 不可读、预阻断中或记录与数据库事实不一致时为 `UNAVAILABLE`。
- 删除无调用方的 `SysUserMapper.batchUpdatePassword` 与旧多键快照类型 `TenantGateSnapshot`（由 `TenantGateState` 取代）。
- 新增用户未指定 `credential_version` 时由领域服务补 1（`insert(entity)` 不走列默认值）。
- `TenantGateController` 的回源端点在内部密钥认证通过后按匿名请求上下文绑定，不建立用户或服务身份；`HttpApiPathSnapshotTest` 为它单列内部端点清单。

**未确认**

- Nacos 配置中心对新增键（`access.tenant.gate.ttl`、`gateway.permission.tenant-gate-resolve-timeout`）有无覆盖未核。仓库内两键分别只在 `application.yml` 与代码默认值中出现。
- Redis Cluster 拓扑未实测。对真实 Redis 验证的是禁用 `INFO`、只放行 `access:tenant-gate:*` 键的账号（`TenantGateRedisIT`）；协议只使用单键命令，集群下可运行属于据此的推论。
- OWASP 依赖扫描未在本地执行（CI 对应 job 为门禁）。
