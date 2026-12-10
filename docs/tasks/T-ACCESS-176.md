---
doc_type: task
id: T-ACCESS-176
title: Gateway CEL 求值与快照显式条件身份协议及前端 CEL 编辑器（2C-2，含 2C 端到端回归）
status: proposed
plan: docs/plans/iam-architecture-refactoring-plan.md
domain: cross-service
design_refs:
  - docs/design/iam-architecture-refactoring-design.md#s7-1-cel
  - docs/design/iam-architecture-refactoring-design.md#s7-2-inline-condition
  - docs/design/iam-architecture-refactoring-design.md#s9-2-frontend-grant
  - docs/design/services/gateway.md
  - docs/design/access-service-api-contract.md#operation-admission-protocol
  - docs/design/frontend/permission-condition.md
  - docs/design/frontend/permission-grant.md
  - docs/design/dto-field-coverage.md
depends_on:
  - T-ACCESS-175
acceptance:
  - "`InterfaceAdmissionSnapshotResp.OperationCandidateEntry` 增加显式 `conditionKind`（`UNCONDITIONAL` / `MANAGED` / `INLINE` / `CONTEXT_DEFERRED`）、`inlineConditionHash` 与 `conditionExpression`（CEL 文本）；`AdmissionExecutor` / 快照组装器对任一公共或内联条件均不得输出 `UNCONDITIONAL`。"
  - "Gateway `InterfaceAdmissionMatcher` 切换至 `perm-common` 共享 CEL 求值器，严格按 `conditionKind` 分流，禁止以 `conditionId == null` 判定无条件放行；`MANAGED`/`INLINE` 且 `conditionExpression` 为空（`gatewayEvaluable = false`）时一律走 `FALLBACK` 回源；配置相同的表达式长度/AST 上限与编译缓存，补齐 `conditionId=null` 内联条件防误放行回归锁。"
  - "前端条件管理页与授权页内联条件编辑在 T-ACCESS-175 的 CEL 文本框与实时校验之上落地最小 CEL 双模式编辑器：基础模式提供日期/时间/星期/IP 白黑名单可视化表单并自动生成规范 CEL；高级模式保留变量提示输入框与后端实时语法、下推属性校验接口；移除已无页面引用的旧 JSON 规则编辑器（`ReConditionEditor`、`@/utils/condition-rules`）。"
  - "里程碑 2C 端到端验证通过：全仓零旧 JSON 条件模型残留（后端解释器、`permission_condition.source` 与孤儿回收已随 T-ACCESS-175 清除，本卡清除前端旧规则编辑器）；`perm-common`/`gateway`/`access-service`/`e2e` 相关测试与前端 `typecheck`/`lint:check`/`test`/`contracts:check`/`build` 全部通过。"
  - "快照协议提版：`InterfaceAdmissionSnapshotResp.schemaVersion` 由 2 提升至 3，`CURRENT_SCHEMA_VERSION` 与契约总册的准入快照协议同步；网关按已知版本校验，既能读提版前的 v2 快照（先网关后 access-service 的升级顺序），又对未知版本按 `CONFIG_FAULT` / 503 阻断，并有回归锁。"
design_writeback:
  required: true
  status: pending
last_updated: 2026-12-10
---

## 背景

依据[重构方案 §7.1](../design/iam-architecture-refactoring-design.md#s7-1-cel) 与 [§7.2](../design/iam-architecture-refactoring-design.md#s7-2-inline-condition)，当内联条件收归授权行后，`condition_id` 为 `NULL` 不再等价于「无条件放行」——网关快照若继续以 `conditionId == null` 判定无条件放行，将直接产生内联条件被绕过的安全漏洞。同时，前端条件与授权内联条件表单须与后端 CEL 表达式模型同步切换。本卡完成网关快照协议与 CEL 本地求值升级及前端最小双模式编辑器，并达成里程碑 2C 准出标准。

## 范围

| 位置 | 改动内容 |
|---|---|
| `perm-sdk/perm-common` + `access-service`（`engine`） | 升级 `InterfaceAdmissionSnapshotResp.OperationCandidateEntry`，新增显式 `conditionKind`（`UNCONDITIONAL` / `MANAGED` / `INLINE` / `CONTEXT_DEFERRED`）、`inlineConditionHash`、`conditionExpression`；`AdmissionExecutor` 与快照组装器按 `fact.hasCondition()` 严格分流，凡公共条件或内联条件存在均不得输出 `UNCONDITIONAL`，不可下推条件输出 `conditionExpression = null`（或 `CONTEXT_DEFERRED`）。 |
| `gateway` | T-ACCESS-175 过渡期网关对带条件候选一律回源、不做本地条件求值；本卡在此基础上把 `InterfaceAdmissionMatcher` 与快照校验/缓存层切换至 `perm-common` 共享 CEL 求值器，按部署级 `access.condition.timezone` 构造 `request.*` 变量；严格按 `conditionKind` 分流，彻底删除 `conditionId == null` 放行分支；补齐 `MANAGED`/`INLINE` 可下推求值、不可下推回源 `FALLBACK`、畸形 IP fail-closed 与复杂度拒绝单测；快照 `schemaVersion` 提版并按已知版本校验（须兼容读提版前的快照）。 |
| `frontend` + `tools/contracts/dto-fields.json` | 在 T-ACCESS-175 已落地的 CEL 文本框与实时校验之上改造条件管理页与授权页内联条件编辑为最小 CEL 双模式编辑器（基础可视化表单生成 CEL，高级模式保留表达式输入与实时校验接口）；移除已无页面引用的旧 JSON 规则编辑器文件（`ReConditionEditor`、`@/utils/condition-rules`；`ConditionResp.source`/`conditionRules` 已随 T-ACCESS-175 删除）；更新 DTO 字段契约与 Vitest 单测。 |
| `e2e` | 更新跨服务准入 E2E 测试夹具，验证公共 CEL 条件与授权行内联 CEL 条件经 Gateway 本地评估及不可下推条件 `FALLBACK` 回源全链路。 |

## 当前口径

- **承接 T-ACCESS-175 的过渡口径**：网关当前对带条件候选一律回源（快照字段集不变、`conditionRules` 恒 null、带条件候选 `gatewayEvaluable=false`），前端已是 CEL 文本框加 `check-expression` 实时校验；本卡升级快照显式条件身份、网关本地 CEL 求值与前端双模式编辑器，并清除契约 §25.2、网关设计与重构方案 §7 落地状态里的过渡期说明。
- **阻断 `conditionId == null` 误放行**：Gateway 侧唯一允许本地无条件放行的条件身份是 `conditionKind == UNCONDITIONAL`；缺失/未知 `conditionKind` 一律按配置异常（`CONFIG_FAULT` / 503）或 fail-closed 处理。
- **快照协议提版**：T-ACCESS-175 已将 `InterfaceAdmissionSnapshotResp.schemaVersion` 由 1 提版至 2 以关闭无显式字段过渡期的旧网关误放行风险；本卡引入显式 `conditionKind`/`inlineConditionHash`/`conditionExpression` 协议时再由 2 提版至 3。升级顺序仍是先网关后 access-service，因此新版网关须同时接受 v2（按过渡口径：带条件候选一律回源）与 v3（按显式条件身份本地求值）；未知版本按 `CONFIG_FAULT` / 503 阻断。回滚顺序相反，回滚 access-service 后快照回到 v2，新版网关仍可读。
- **双端同源求值**：Gateway 与 `access-service` 消费同一份 `perm-common` CEL 运行时、`cidrMatch` 实现与部署级条件时区配置，确保同一条 `request.*` 表达式两侧求值语义一致。
- **前端最小双模式边界**：本卡聚焦 CEL 双模式编辑能力与接口切透，不提前展开阶段四的 `GrantDialog.vue` 深度组件拆分与高级交互优化。
- **里程碑 2C 准出门禁**：本卡完成即标志 Flyway `V1` 核心表结构定型，解锁阶段二联合验收卡 [T-ACCESS-177](T-ACCESS-177.md)。

## 验收对照

- [ ] `InterfaceAdmissionSnapshotResp.OperationCandidateEntry` 增加显式 `conditionKind`（`UNCONDITIONAL` / `MANAGED` / `INLINE` / `CONTEXT_DEFERRED`）、`inlineConditionHash` 与 `conditionExpression`（CEL 文本）；`AdmissionExecutor` / 快照组装器对任一公共或内联条件均不得输出 `UNCONDITIONAL`。
- [ ] Gateway `InterfaceAdmissionMatcher` 切换至 `perm-common` 共享 CEL 求值器，严格按 `conditionKind` 分流，禁止以 `conditionId == null` 判定无条件放行；`MANAGED`/`INLINE` 且 `conditionExpression` 为空（`gatewayEvaluable = false`）时一律走 `FALLBACK` 回源；配置相同的表达式长度/AST 上限与编译缓存，补齐 `conditionId=null` 内联条件防误放行回归锁。
- [ ] 前端条件管理页与授权页内联条件编辑在 T-ACCESS-175 的 CEL 文本框与实时校验之上落地最小 CEL 双模式编辑器：基础模式提供日期/时间/星期/IP 白黑名单可视化表单并自动生成规范 CEL；高级模式保留变量提示输入框与后端实时语法、下推属性校验接口；移除已无页面引用的旧 JSON 规则编辑器（`ReConditionEditor`、`@/utils/condition-rules`）。
- [ ] 里程碑 2C 端到端验证通过：全仓零旧 JSON 条件模型残留（后端解释器、`permission_condition.source` 与孤儿回收已随 T-ACCESS-175 清除，本卡清除前端旧规则编辑器）；`perm-common`/`gateway`/`access-service`/`e2e` 相关测试与前端 `typecheck`/`lint:check`/`test`/`contracts:check`/`build` 全部通过。
- [ ] 快照协议提版：`InterfaceAdmissionSnapshotResp.schemaVersion` 由 2 提升至 3，`CURRENT_SCHEMA_VERSION` 与契约总册的准入快照协议同步；网关按已知版本校验，既能读提版前的 v2 快照（先网关后 access-service 的升级顺序），又对未知版本按 `CONFIG_FAULT` / 503 阻断，并有回归锁。

## 非目标 / 遗留

- 不在本卡展开阶段三的 SAS OAuth2/OIDC 或 Gateway 两层路由/用户快照拆分（归阶段三）。
- 不在本卡展开阶段四的 `sys_menu.visibility_rules` 或 `GrantDialog.vue` 拆解（归阶段四）。
