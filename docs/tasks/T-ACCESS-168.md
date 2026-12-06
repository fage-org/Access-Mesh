---
doc_type: task
id: T-ACCESS-168
title: 阶段一联合回归验收与基线文档回写
status: done
plan: docs/plans/iam-architecture-refactoring-plan.md
domain: cross-service
design_refs:
  - docs/design/iam-architecture-refactoring-design.md#s1-2-affected-docs
  - docs/design/access-service-architecture.md
  - docs/design/access-service-capability-structure.md
  - docs/design/access-service-api-contract.md
  - docs/design/tenant-lifecycle.md
  - docs/design/redis-transaction-locks.md
  - docs/design/services/gateway.md
  - docs/design/dto-field-coverage.md
  - docs/design/project-rules.md
  - docs/design/decision-registry.md
depends_on:
  - T-ACCESS-163
  - T-ACCESS-164
  - T-ACCESS-165
  - T-ACCESS-166
  - T-ACCESS-167
acceptance:
  - "全仓零残留扫描通过：源码、配置、固定图、Gateway 白名单、前端路由与测试中无对已删三张租户审计表、五类平台杂项模块（`dict`/`notice`/`file`/`job`/`TaskLease`）、零消费 `system_config`、`CombinedL1L2Store`/`RedissonCacheInvalidationBroadcaster` 及租户门禁 `INFO`/`run_id` 的活引用。"
  - "Flyway 空库初始化、容器测试基建 `ItInfra`、平台同事务成功审计与平台失败/PENDING 切面、无 `INFO` 租户门禁（含 Key 缺失/WRONGTYPE 回源、回滚即时修复、同租户并发合并与 fail-closed 503）及事务级共享等待预算与耗时观测日志均有实跑通过证据。"
  - "先停本机 9100 dev 服务，根目录执行 `mvn clean install -DskipTests` 与完整回归 `mvn test -T 1C`（不带 `-DskipE2E` 与 `-DskipHeavyIT`，整文件落盘），全模块测试、容器组与 E2E 全部 0 失败；前端执行 `pnpm typecheck`、`pnpm lint:check`、`pnpm test`、`pnpm contracts:check`、`pnpm build` 全通过。"
  - "阶段一受影响的权威设计文档、技能双副本（`dual-layer-cache-framework`）、`AGENTS.md` 与 `docs/tasks/README.md` 完成回写与本地双轨核对，无悬空链接与轮次词残留。"
design_writeback:
  required: true
  status: done
last_updated: 2026-12-06
---

## 背景

[重构分阶段计划](../plans/iam-architecture-refactoring-plan.md)阶段一包含五张跨模块改造卡（[T-ACCESS-163](T-ACCESS-163.md) ~ [T-ACCESS-167](T-ACCESS-167.md)）。按阶段准出标准与测试运行纪律，日常单卡执行以单测与定向容器测快速反馈；本卡在五张前置卡全部完成后，先落地阶段一评审确认的五组加固与清扫项，再统一执行跨服务零残留扫尾、全量回归（含容器 heavy 组与 E2E）、前端门禁及阶段一权威文档回写核对，形成进入阶段二里程碑 2A 的洁净基线。

## 范围

- **阶段一评审加固与清扫（2026-12-06 用户逐项拍板）**：
  1. **密码修改/重置统一登出全部原生会话**：`TenantSessionCredentials.rotate(userId, credentialVersion)` 去掉 `keepCurrentToken` 分支，非强制自助改密与强制改密/管理员重置统一全量登出。
  2. **租户门禁 `BLOCKED` 协议加固**：保留 `BLOCKED` 防提交前并发读回填旧 `ENABLED`；`TenantAppServiceImpl.updateStatus` 写 `BLOCKED` 后若事务回滚立即触发 `TenantGateRepairAppService` 单租户修复；`access-service` `TenantGateResolver` 补齐同租户进程内并发回源合并；Gateway `TenantGateFilter` 遇 `WRONGTYPE` 与服务端统一按 `UNAVAILABLE` 触发回源。
  3. **事务级共享锁等待预算 + PG 主体锁超时**：同一事务内连续树写锁与 PG 主体咨询锁（`SubjectDomainServiceImpl.lockUserWrites`）共享 `accessmesh.lock.wait-timeout`（默认 8s）总等待预算；主体锁取锁前设 `SET LOCAL lock_timeout`、成功后恢复原值，PG `55P03` 转译为 `LockBusyException`（HTTP 409 / `11114 LOCK_BUSY`）。
  4. **移除零消费 `system_config`**：删除 `system_config` 表、7 条预置种子、`platform` CRUD 代码、`/api/access/system-config/*` 路由、错误码 `20047`/`20064`、DTO 契约项及前端系统配置页；保留 `ResourceTypeCode.SYSTEM_CONFIG` 及其 `VIEW`/`MANAGE` 操作与自举授权供业务域/域配置门禁使用。
  5. **零散加固与过渡审计日志**：`AuthTokenFilter` 将会话与 `credential_version` 校验前移至 `updateLastActiveToNow` 之前；高危写入口补单行 `IAM_AUDIT` `INFO` 过渡日志；移除零消费 `RequestContext.delegatedClientId`；`JsonValidationUtils` 从 `audit.util` 迁至 `infrastructure.util`；收紧 `frontend/nginx.conf` 上传上限（100m→12m）与代理超时（300s→120s）；删除历史脚本 `docs/ops/operation-admission-migrate-059.sql`。
- **跨模块零残留核查**：核查 `common`、`access-service`、`gateway`、`perm-sdk`、`example-service`、`frontend`、`e2e`、`docker-compose.yml`、`.github/workflows/ci.yml` 及 `docs/design/`，确认阶段一删除项无死路由、死配置、死测试或旧引用。
- **阶段一准出行为联检**：核实 Flyway 空库启动、平台成功/失败/PENDING 审计、无 `INFO` 租户门禁与回源合并、Redis/PG 锁有界等待与耗时日志五项关键行为的端到端证据。
- **全量回归与前端门禁**：执行 `mvn clean install -DskipTests`、`mvn test -T 1C`（整文件落盘，含 E2E 与 heavy）以及前端 `typecheck`/`lint:check`/`test`/`contracts:check`/`build`。
- **本地双轨核对与文档回写收尾**：确认 [T-ACCESS-163](T-ACCESS-163.md) ~ [T-ACCESS-167](T-ACCESS-167.md) 的 `design_writeback` 全部 `done`，完成阶段一受影响文档、技能双副本与看板/计划状态刷新。

## 当前口径

- 严格遵守仓库测试运行纪律：全量回归前先停本机 9100 dev 服务，测试期间不修改源码，命令输出整文件落盘后再解析，不得携带 `-DskipE2E` 或 `-DskipHeavyIT`。
- 发现失败先隔离复跑定性，属阶段一引入的问题直接在对应边界修复并补回归锁，不以「历史抖动」豁免新回归。
- 本卡仅执行本地代码/文档双轨核对，不自动触发外部 AI 评审。
- 本卡 `done` 即标志阶段一达成准出条件，解锁阶段二里程碑 2A 的拆卡与启动。

## 验收对照

- [x] 全仓零残留扫描通过：源码、配置、固定图、Gateway 白名单、前端路由与测试中无对已删三张租户审计表、五类平台杂项模块（`dict`/`notice`/`file`/`job`/`TaskLease`）、零消费 `system_config`、`CombinedL1L2Store`/`RedissonCacheInvalidationBroadcaster` 及租户门禁 `INFO`/`run_id` 的活引用（全仓扫描仅剩 7 处退役说明注释与测试负向锁）。
- [x] Flyway 空库初始化、容器测试基建 `ItInfra`、平台同事务成功审计与平台失败/PENDING 切面、无 `INFO` 租户门禁（含 Key 缺失/`WRONGTYPE` 回源、回滚即时修复、同租户并发合并与 fail-closed 503）及事务级共享等待预算与耗时观测日志均有实跑通过证据（`AccessServiceSchemaPostgresTest`、`AccessBootstrapPgIT` 20/20、`TenantOpeningPgIT` 10/10、`TreeCycleHardeningPgIT`、`TenantGateResolverTest`、`TenantGateFilterTest`、`AuthTokenFilterTest`、`LockObserveSupportTest`、`TreeWriteLockSupportTest`、`SubjectDomainServiceImplTest` 均实跑通过）。
- [x] 确认本机 9100 端口空闲后，根目录执行 `mvn -B clean install -DskipTests -T 1C` 与完整回归 `mvn -B test -T 1C`（未带 `-DskipE2E` 与 `-DskipHeavyIT`，全量日志落盘）：12 个模块全部 `BUILD SUCCESS`，共 **3,145 条测试通过、0 失败、0 错误、0 跳过**（含 `access-service` 单测 1,939 条、容器/heavy 组 570 条、跨服务 E2E 41 条及 `common`/`gateway`/`perm-sdk`/`example-service`/`sdk-host-probe*` 595 条）；前端 5 项门禁全通过（`typecheck`、`lint:check`、`test` 58 文件/722 用例、`contracts:check` 42 组 DTO、`build` 3.31 MB）。
- [x] 阶段一受影响的权威设计文档（`iam-architecture-refactoring-design.md`、`tenant-lifecycle.md`、`redis-transaction-locks.md`、`access-service-api-contract.md`、`access-service-architecture.md`、`access-service-capability-structure.md`、`services/gateway.md`、`frontend/system-config.md`、`frontend/README.md`、`dto-field-coverage.md`、`architecture.md`、`engine/overview.md`、`engine/core-flows.md`）、技能双副本（`dual-layer-cache-framework` 哈希一致）与计划/看板完成回写与本地核对。

## 非目标 / 遗留

- 不提前展开阶段二里程碑 2A 的代码改造或 DDL 重塑。
- 不归档[重构分阶段计划](../plans/iam-architecture-refactoring-plan.md)（须待阶段一至阶段五全部完成后统一归档）。
