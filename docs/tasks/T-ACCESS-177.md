---
doc_type: task
id: T-ACCESS-177
title: 阶段二联合回归验收、零残留核查与权威基线回写
status: proposed
plan: docs/plans/iam-architecture-refactoring-plan.md
domain: cross-service
design_refs:
  - docs/design/iam-architecture-refactoring-design.md#s1-2-affected-docs
  - docs/design/access-service-architecture.md
  - docs/design/access-service-capability-structure.md
  - docs/design/access-service-api-contract.md
  - docs/design/engine/overview.md
  - docs/design/engine/core-flows.md
  - docs/design/engine/implementation.md
  - docs/design/resource-association.md
  - docs/design/dependency-auto-grant.md
  - docs/design/default-org-tree-user-lifecycle.md
  - docs/design/redis-transaction-locks.md
  - docs/design/services/gateway.md
  - docs/design/dto-field-coverage.md
  - docs/design/project-rules.md
  - docs/design/decision-registry.md
depends_on:
  - T-ACCESS-169
  - T-ACCESS-170
  - T-ACCESS-171
  - T-ACCESS-172
  - T-ACCESS-173
  - T-ACCESS-174
  - T-ACCESS-175
  - T-ACCESS-176
  - T-ACCESS-178
  - T-ACCESS-179
acceptance:
  - "全仓零残留扫描通过：全库零物理外键；源码、配置、DDL、前端与测试中无 `domain_config`、`sys_org.path`、`GROUP_ROLE`、菜单 `resource_entity` 投影、`binaryBit`/`grantedBits`/`inheritMask`、旧 `QueryExecutionEngine` 混批壳、旧 JSON 条件解释器与 `permission_condition.source`/孤儿回收的活引用。"
  - "阶段二关键准出行为联检均有实跑通过证据：结构化类型与 `resource_type_relation`/`biz_domain_resource_type`、`ProjectionCleanupDomainService`/`ResourceDeletionDomainService`、`role_grant_version` 乐观锁与全改权递增、操作 DAG 传递覆盖与三执行器引擎、`preview-grant-plan` 有效操作/来源链、Google CEL 公共与内联条件及 Gateway 显式 `conditionKind` 协议。"
  - "确认本机 9100 端口空闲后，根目录执行 `mvn clean install -DskipTests` 与完整回归 `mvn test -T 1C`（不带 `-DskipE2E` 与 `-DskipHeavyIT`，整文件落盘），全模块测试、容器组与 E2E 全部 0 失败 0 跳过；前端执行 `pnpm typecheck`、`pnpm lint:check`、`pnpm test`、`pnpm contracts:check`、`pnpm build` 全通过。"
  - "阶段二受影响的权威设计文档、契约总册、技能双副本（`permission-query-pipeline`、`accessmesh-patterns`）、`.claude/rules/permission-coding-standards.md`、`AGENTS.md` 与 `docs/tasks/README.md` 完成回写与本地双轨核对，无悬空链接与轮次词残留。"
  - "操作覆盖传播跨服务 E2E 通过（T-ACCESS-174 移交）：仅持覆盖方授权的主体，经 `operation-permission/implication/add` 新增蕴含边后，对被覆盖操作的鉴权由拒绝变为放行；经 `implication/remove` 移除后恢复拒绝。"
design_writeback:
  required: true
  status: pending
last_updated: 2026-12-10
---

## 背景

[重构分阶段计划](../plans/iam-architecture-refactoring-plan.md)阶段二包含三个端到端可独立构建并回归的子里程碑（2A：[T-ACCESS-169](T-ACCESS-169.md)~[T-ACCESS-171](T-ACCESS-171.md)；2B：[T-ACCESS-172](T-ACCESS-172.md)~[T-ACCESS-174](T-ACCESS-174.md)；2C：[T-ACCESS-175](T-ACCESS-175.md)~[T-ACCESS-176](T-ACCESS-176.md)）。本卡在三个子里程碑全部完成后，统一执行跨服务零残留扫描、完整 12 模块回归（含容器 heavy 组与跨服务 E2E）、前端五项门禁及阶段二全部受影响权威文档/规范/技能回写核对，确认 Flyway `V1` 核心表结构定型，解锁阶段三拆卡与启动。

## 范围

- **全仓零残留扫描**：覆盖 `common`、`access-service`、`gateway`、`perm-sdk`、`example-service`、`frontend`、`e2e`、`tools` 与 `docs/design/`，核查阶段二全部退役模型、旧列、位掩码、混批引擎壳与旧 JSON 条件解释器零活引用。
- **阶段二准出联检**：核实里程碑 2A、2B、2C 全部核心行为、并发锁序、乐观锁版本冲突、DAG 传递覆盖与网关 CEL 显式条件身份的端到端实跑证据。
- **操作覆盖传播跨服务用例（T-ACCESS-174 移交）**：补一条跨服务 E2E——仅持覆盖方授权的主体，经 `operation-permission/implication/add` 新增蕴含边后，对被覆盖操作的鉴权由拒绝变为放行；经 `implication/remove` 移除后恢复拒绝。
- **全量回归与前端门禁**：执行 `mvn clean install -DskipTests`、`mvn test -T 1C`（整文件落盘，不带 `-DskipE2E` 与 `-DskipHeavyIT`）以及前端 `typecheck`/`lint:check`/`test`/`contracts:check`/`build`。
- **本地双轨核对与基线回写**：确认 [T-ACCESS-169](T-ACCESS-169.md) ~ [T-ACCESS-176](T-ACCESS-176.md) 与里程碑内的后续修正卡 [T-ACCESS-178](T-ACCESS-178.md)、[T-ACCESS-179](T-ACCESS-179.md) 的 `design_writeback` 全部 `done`，完成阶段二受影响权威设计、契约、规则、双副本技能与看板/计划状态刷新。

## 当前口径

- 严格遵守仓库测试运行纪律：全量回归前先停本机 9100 dev 服务，测试期间不修改源码，命令输出整文件落盘后再解析，不得携带 `-DskipE2E` 或 `-DskipHeavyIT`。
- 发现失败先隔离复跑定性，属阶段二引入的问题直接在对应边界修复并补回归锁，不以「历史抖动」豁免新回归。
- 本卡仅执行本地代码/文档双轨核对，不自动触发外部 AI 评审。
- 本卡 `done` 即标志阶段二达成准出条件，解锁阶段三（SAS OAuth2/OIDC、网关非对称签名与两层快照、SDK 解耦）拆卡与启动。

## 验收对照

- [ ] 全仓零残留扫描通过：全库零物理外键；源码、配置、DDL、前端与测试中无 `domain_config`、`sys_org.path`、`GROUP_ROLE`、菜单 `resource_entity` 投影、`binaryBit`/`grantedBits`/`inheritMask`、旧 `QueryExecutionEngine` 混批壳、旧 JSON 条件解释器与 `permission_condition.source`/孤儿回收的活引用。
- [ ] 阶段二关键准出行为联检均有实跑通过证据：结构化类型与 `resource_type_relation`/`biz_domain_resource_type`、`ProjectionCleanupDomainService`/`ResourceDeletionDomainService`、`role_grant_version` 乐观锁与全改权递增、操作 DAG 传递覆盖与三执行器引擎、`preview-grant-plan` 有效操作/来源链、Google CEL 公共与内联条件及 Gateway 显式 `conditionKind` 协议。
- [ ] 确认本机 9100 端口空闲后，根目录执行 `mvn clean install -DskipTests` 与完整回归 `mvn test -T 1C`（不带 `-DskipE2E` 与 `-DskipHeavyIT`，整文件落盘），全模块测试、容器组与 E2E 全部 0 失败 0 跳过；前端执行 `pnpm typecheck`、`pnpm lint:check`、`pnpm test`、`pnpm contracts:check`、`pnpm build` 全通过。
- [ ] 阶段二受影响的权威设计文档、契约总册、技能双副本（`permission-query-pipeline`、`accessmesh-patterns`）、`.claude/rules/permission-coding-standards.md`、`AGENTS.md` 与 `docs/tasks/README.md` 完成回写与本地双轨核对，无悬空链接与轮次词残留。
- [ ] 操作覆盖传播跨服务 E2E 通过（T-ACCESS-174 移交）：仅持覆盖方授权的主体，经 `operation-permission/implication/add` 新增蕴含边后，对被覆盖操作的鉴权由拒绝变为放行；经 `implication/remove` 移除后恢复拒绝。

## 非目标 / 遗留

- 不提前展开阶段三的 SAS OAuth2/OIDC、网关非对称签名或两层快照改造。
- 不归档[重构分阶段计划](../plans/iam-architecture-refactoring-plan.md)（须待阶段一至阶段五全部完成后统一归档）。
