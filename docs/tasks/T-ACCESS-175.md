---
doc_type: task
id: T-ACCESS-175
title: Google CEL 共享运行时、授权行内联条件与互斥规则即时失效（2C-1）
status: proposed
plan: docs/plans/iam-architecture-refactoring-plan.md
domain: cross-service
design_refs:
  - docs/design/iam-architecture-refactoring-design.md#s7-1-cel
  - docs/design/iam-architecture-refactoring-design.md#s7-2-inline-condition
  - docs/design/iam-architecture-refactoring-design.md#module-6-rule
  - docs/design/access-service-api-contract.md#condition-lifecycle
  - docs/design/dto-field-coverage.md
depends_on:
  - T-ACCESS-174
acceptance:
  - "`perm-common` 引入 Google CEL（`dev.cel:cel`）共享运行时：实现纯字节级 `cidrMatch(ip, cidrList)` 自定义函数（畸形 IP fail-closed）、表达式最大长度（4,096 字符）与 AST 节点数上限、编译缓存、表达式规范化与 SHA-256 哈希，以及基于部署级单一条件时区配置（`access.condition.timezone`）的 `request.date`/`time`/`hour`/`dayOfWeek` 换算。"
  - "Flyway `V1__init_schema.sql` 完成：`permission_condition` 改为 `expression TEXT NOT NULL` 并移除旧 JSON 规则列与 `source` 列；`role_resource_permission` 新增 `inline_condition TEXT`、`inline_condition_hash CHAR(64)`、`inline_gateway_evaluable BOOLEAN`、五项数据库 CHECK 约束（二选一互斥、三列同步联动、有条件不可转授、子权限不可带条件、`AUTHORITY_ROOT` 不可带条件）以及 `MANUAL`/`AUTO_DEP` 两张唯一索引。"
  - "后端条件域与引擎切换至 CEL：移除客户端 `gatewayEvaluable` 写参数（由服务端 AST 静态变量分析自动判定），提供表达式实时语法与下推属性校验接口；彻底移除旧 JSON 条件解释器（`ConditionEvalUtils`）、`INLINE` 假模板行、预览期负数合成 ID 与各删除路径孤儿条件回收代码。"
  - "互斥规则增强：全部互斥规则写入口接入 `@PermissionChange` 实时失效 `ROLE_MUTEX_RULE` 缓存并通知网关；`PERM_MUTEX` 与 `operation_permission_id` 按 `resource_type` 作用域精确匹配（维持 `BLOCK_BOTH`）；相关单测与 PG 容器测试全部通过。"
  - "授权预检管线正式拆类（2026-12-08 拍板承接自 T-ACCESS-171）：在去位掩码与移除旧内联假模板行后，将 `PermissionGrantPlanDomainServiceImpl.prepare` 正式拆分为结构校验、解析装配、规则守卫、委托校验四个独立内部组件类，阶段顺序与错误码优先级不变。"
design_writeback:
  required: true
  status: pending
last_updated: 2026-12-06
---

## 背景

依据[重构方案 §7](../design/iam-architecture-refactoring-design.md#module-6-rule)，现行自研 JSON 条件解释器（`{logic, items[]}`）表达力受限且需客户端手填 `gatewayEvaluable`；内联条件借用 `permission_condition(source='INLINE')` 假模板行导致预览期负数合成 ID 与多处孤儿回收复杂度；互斥规则写入缺少 `@PermissionChange` 即时失效。本卡在里程碑 2C 首步完成 `perm-common` Google CEL 共享运行时、数据库内联条件约束、后端条件与互斥规则重构。

## 范围

| 位置 | 改动内容 |
|---|---|
| `perm-sdk/perm-common` | 引入 `dev.cel:cel` 依赖，构建共享 CEL 编译/规范化/哈希/静态变量分析与求值运行时；实现纯字节级 `cidrMatch(ip, cidrList)`（畸形 `clientIp` fail-closed）；提供表达式长度（默认 4,096 字符）与 AST 节点数上限及编译缓存；按部署级单一时区配置（`access.condition.timezone`，UTC `Instant` 换算）填充 `request.*` 变量；移除旧 JSON 解释器 `ConditionEvalUtils`。 |
| `V1__init_schema.sql` | `permission_condition` 移除 `condition_rules`/`source`，改为 `expression TEXT NOT NULL`（仅存公共条件模板）；`role_resource_permission` 新增 `inline_condition TEXT`、`inline_condition_hash CHAR(64)`、`inline_gateway_evaluable BOOLEAN`，补全五项数据库 CHECK 约束与 `uk_role_resource_permission_manual_direct` / `uk_role_resource_permission` 两张唯一索引。 |
| `access-service`（`rule`/`grant`/`engine`） | 移除条件写请求（含 `ApplyGrantPlanReq`）中的客户端 `gatewayEvaluable` 入参，保存前经 CEL 编译与规范化并由 AST 静态分析自动置位 `gateway_evaluable`（仅引 `request.*` → `true`，引 `subject.*`/`resource.*` → `false`，语法/未声明变量/超复杂度/非 `bool` 返回直接 400）；新增条件表达式实时校验接口供前端高级编辑器调用；删除 `ConditionSource.INLINE` 假模板行、预览期负数合成 ID 与孤儿条件回收逻辑；`PolicyEvaluator` 切换至共享 CEL 运行时（服务端提供 `request.*`/`subject.*`/`resource.*` 上下文）；承接 T-ACCESS-171 将 `PermissionGrantPlanDomainServiceImpl.prepare` 正式抽离为四个独立内部组件类（结构校验、解析装配、规则守卫、委托校验）。 |
| `access-service`（`rule` 互斥） | 全部互斥规则写入口（创建/更新/删除）接入 `@PermissionChange` 实时失效 `ROLE_MUTEX_RULE` 缓存并触发网关失效广播；`PERM_MUTEX` 与 `operation_permission_id` 按 `resource_type` 作用域精确匹配，维持 `BLOCK_BOTH`。 |

## 当前口径

- **全链路 UTC + 单一部署级条件时区**：不建设多租户时区体系，仅用部署级 `access.condition.timezone` 换算条件中的本地日期、时间与星期变量。
- **内联条件随授权行同生共死**：`MANUAL` 直接授权唯一索引忽略条件列（公共/内联条件为可变属性）；`AUTO_DEP` 唯一索引纳入 `COALESCE(condition_id, 0), COALESCE(inline_condition_hash, '')` 按规范化哈希去重；授权行软删时内联条件随行消亡，零孤儿回收代码。
- **复杂度与安全防护**：CEL 编译器强制返回类型 `bool`，限制表达式长度、AST 节点数并拒绝未声明变量；`cidrMatch` 仅做字节级校验且对畸形 IP fail-closed。
- **`ROLE_MUTEX` 模式边界**：维持强阻断 `BLOCK_BOTH`，不预先建设无审计承载期的 `AUDIT_ONLY` 空扩展点（归阶段五新一代租户审计）。

## 验收对照

- [ ] `perm-common` 引入 Google CEL（`dev.cel:cel`）共享运行时：实现纯字节级 `cidrMatch(ip, cidrList)` 自定义函数（畸形 IP fail-closed）、表达式最大长度（4,096 字符）与 AST 节点数上限、编译缓存、表达式规范化与 SHA-256 哈希，以及基于部署级单一条件时区配置（`access.condition.timezone`）的 `request.date`/`time`/`hour`/`dayOfWeek` 换算。
- [ ] Flyway `V1__init_schema.sql` 完成：`permission_condition` 改为 `expression TEXT NOT NULL` 并移除旧 JSON 规则列与 `source` 列；`role_resource_permission` 新增 `inline_condition TEXT`、`inline_condition_hash CHAR(64)`、`inline_gateway_evaluable BOOLEAN`、五项数据库 CHECK 约束（二选一互斥、三列同步联动、有条件不可转授、子权限不可带条件、`AUTHORITY_ROOT` 不可带条件）以及 `MANUAL`/`AUTO_DEP` 两张唯一索引。
- [ ] 后端条件域与引擎切换至 CEL：移除客户端 `gatewayEvaluable` 写参数（由服务端 AST 静态变量分析自动判定），提供表达式实时语法与下推属性校验接口；彻底移除旧 JSON 条件解释器（`ConditionEvalUtils`）、`INLINE` 假模板行、预览期负数合成 ID 与各删除路径孤儿条件回收代码。
- [ ] 互斥规则增强：全部互斥规则写入口接入 `@PermissionChange` 实时失效 `ROLE_MUTEX_RULE` 缓存并通知网关；`PERM_MUTEX` 与 `operation_permission_id` 按 `resource_type` 作用域精确匹配（维持 `BLOCK_BOTH`）；相关单测与 PG 容器测试全部通过。
- [ ] 将 `PermissionGrantPlanDomainServiceImpl.prepare` 正式拆分为结构校验、解析装配、规则守卫、委托校验四个职责单一的独立内部组件类。

## 非目标 / 遗留

- 不在本卡升级 Gateway 快照协议、Gateway CEL 求值器与前端 CEL 双模式编辑器（归 [T-ACCESS-176](T-ACCESS-176.md)）。
- 不在本卡引入 `ROLE_MUTEX` 的 `AUDIT_ONLY` 告警模式（归阶段五）。
