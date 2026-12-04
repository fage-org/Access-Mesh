---
doc_type: task
id: T-ACCESS-168
title: 阶段一联合回归验收与基线文档回写
status: proposed
plan: docs/plans/iam-architecture-refactoring-plan.md
domain: cross-service
design_refs:
  - docs/design/iam-architecture-refactoring-design.md#s1-2-affected-docs
  - docs/design/access-service-architecture.md
  - docs/design/access-service-capability-structure.md
  - docs/design/access-service-api-contract.md
  - docs/design/tenant-lifecycle.md
  - docs/design/redis-transaction-locks.md
  - docs/design/project-rules.md
  - docs/design/decision-registry.md
depends_on:
  - T-ACCESS-163
  - T-ACCESS-164
  - T-ACCESS-165
  - T-ACCESS-166
  - T-ACCESS-167
acceptance:
  - "全仓零残留扫描通过：源码、配置、固定图、Gateway 白名单、前端路由与测试中无对已删三张租户审计表、五类平台杂项模块（`dict`/`notice`/`file`/`job`/`TaskLease`）、`CombinedL1L2Store`/`RedissonCacheInvalidationBroadcaster` 及租户门禁 `INFO`/`run_id` 的活引用。"
  - "Flyway 空库初始化、容器测试基建 `ItInfra`、平台同事务成功审计与平台失败/PENDING 切面、无 `INFO` 租户门禁（含 Key 缺失回源与 fail-closed 503）及锁有界等待与耗时观测日志均有实跑通过证据。"
  - "先停本机 9100 dev 服务，根目录执行 `mvn clean install -DskipTests` 与完整回归 `mvn test -T 1C`（不带 `-DskipE2E` 与 `-DskipHeavyIT`，整文件落盘），全模块测试、容器组与 E2E 全部 0 失败；前端执行 `pnpm typecheck`、`pnpm lint`、`pnpm test`、`pnpm build` 全通过。"
  - "阶段一受影响的权威设计文档、技能双副本（`dual-layer-cache-framework`）、`AGENTS.md` 与 `docs/tasks/README.md` 完成回写与本地双轨核对，无悬空链接与轮次词残留。"
design_writeback:
  required: true
  status: pending
last_updated: 2026-12-04
---

## 背景

[重构分阶段计划](../plans/iam-architecture-refactoring-plan.md)阶段一包含五张跨模块改造卡（[T-ACCESS-163](T-ACCESS-163.md) ~ [T-ACCESS-167](T-ACCESS-167.md)）。按阶段准出标准与测试运行纪律，日常单卡执行以单测与定向容器测快速反馈；本卡在五张前置卡全部完成后，统一执行跨服务零残留扫尾、全量回归（含容器 heavy 组与 E2E）、前端门禁及阶段一权威文档回写核对，形成进入阶段二里程碑 2A 的洁净基线。

## 范围

- **跨模块零残留核查**：核查 `common`、`access-service`、`gateway`、`perm-sdk`、`example-service`、`frontend`、`e2e`、`docker-compose.yml`、`.github/workflows/ci.yml` 及 `docs/design/`，确认阶段一删除项无死路由、死配置、死测试或旧引用。
- **阶段一准出行为联检**：核实 Flyway 空库启动、平台成功/失败/PENDING 审计、无 `INFO` 租户门禁与回源合并、Redis 事务锁超时回滚与耗时日志五项关键行为的端到端证据。
- **全量回归与前端门禁**：执行 `mvn clean install -DskipTests`、`mvn test -T 1C`（整文件落盘，含 E2E 与 heavy）以及前端 `typecheck`/`lint`/`test`/`build`。
- **本地双轨核对与文档回写收尾**：确认 [T-ACCESS-163](T-ACCESS-163.md) ~ [T-ACCESS-167](T-ACCESS-167.md) 的 `design_writeback` 全部 `done`，完成阶段一受影响文档、技能双副本与看板/计划状态刷新。

## 当前口径

- 严格遵守仓库测试运行纪律：全量回归前先停本机 9100 dev 服务，测试期间不修改源码，命令输出整文件落盘后再解析，不得携带 `-DskipE2E` 或 `-DskipHeavyIT`。
- 发现失败先隔离复跑定性，属阶段一引入的问题直接在对应边界修复并补回归锁，不以「历史抖动」豁免新回归。
- 本卡仅执行本地代码/文档双轨核对，不自动触发外部 AI 评审。
- 本卡 `done` 即标志阶段一达成准出条件，解锁阶段二里程碑 2A 的拆卡与启动。

## 验收对照

- [ ] 全仓零残留扫描通过：源码、配置、固定图、Gateway 白名单、前端路由与测试中无对已删三张租户审计表、五类平台杂项模块（`dict`/`notice`/`file`/`job`/`TaskLease`）、`CombinedL1L2Store`/`RedissonCacheInvalidationBroadcaster` 及租户门禁 `INFO`/`run_id` 的活引用。
- [ ] Flyway 空库初始化、容器测试基建 `ItInfra`、平台同事务成功审计与平台失败/PENDING 切面、无 `INFO` 租户门禁（含 Key 缺失回源与 fail-closed 503）及锁有界等待与耗时观测日志均有实跑通过证据。
- [ ] 先停本机 9100 dev 服务，根目录执行 `mvn clean install -DskipTests` 与完整回归 `mvn test -T 1C`（不带 `-DskipE2E` 与 `-DskipHeavyIT`，整文件落盘），全模块测试、容器组与 E2E 全部 0 失败；前端执行 `pnpm typecheck`、`pnpm lint`、`pnpm test`、`pnpm build` 全通过。
- [ ] 阶段一受影响的权威设计文档、技能双副本（`dual-layer-cache-framework`）、`AGENTS.md` 与 `docs/tasks/README.md` 完成回写与本地双轨核对，无悬空链接与轮次词残留。

## 非目标 / 遗留

- 不提前展开阶段二里程碑 2A 的代码改造或 DDL 重塑。
- 不归档[重构分阶段计划](../plans/iam-architecture-refactoring-plan.md)（须待阶段一至阶段五全部完成后统一归档）。
