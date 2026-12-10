---
doc_type: task
id: T-ACCESS-175
title: Google CEL 共享运行时、授权行内联条件与互斥规则即时失效（2C-1）
status: done
plan: docs/plans/iam-architecture-refactoring-plan.md
domain: cross-service
design_refs:
  - docs/design/iam-architecture-refactoring-design.md#s7-1-cel
  - docs/design/iam-architecture-refactoring-design.md#s7-2-inline-condition
  - docs/design/iam-architecture-refactoring-design.md#module-6-rule
  - docs/design/access-service-api-contract.md#condition-lifecycle
  - docs/design/dto-field-coverage.md
  - docs/design/engine/implementation.md
  - docs/design/engine/core-flows.md
  - docs/design/dependency-auto-grant.md
  - docs/design/services/gateway.md
  - docs/design/access-service-architecture.md
  - docs/design/extension-guide.md
  - docs/design/frontend/permission-condition.md
  - docs/design/frontend/permission-grant.md
  - docs/design/frontend/conflict-rule.md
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
  status: done
last_updated: 2026-12-10
---

## 背景

依据[重构方案 §7](../design/iam-architecture-refactoring-design.md#module-6-rule)，现行自研 JSON 条件解释器（`{logic, items[]}`）表达力受限且需客户端手填 `gatewayEvaluable`；内联条件借用 `permission_condition(source='INLINE')` 假模板行导致预览期负数合成 ID 与多处孤儿回收复杂度；互斥规则写入缺少 `@PermissionChange` 即时失效。本卡在里程碑 2C 首步完成 `perm-common` Google CEL 共享运行时、数据库内联条件约束、后端条件与互斥规则重构。

## 范围

| 位置 | 改动内容 |
|---|---|
| `perm-sdk/perm-common` | 引入 `dev.cel:cel` 依赖，构建共享 CEL 编译/规范化/哈希/静态变量分析与求值运行时；实现纯字节级 `cidrMatch(ip, cidrList)`（畸形 `clientIp` fail-closed）；提供表达式长度（默认 4,096 字符）与 AST 节点数上限及编译缓存；按部署级单一时区配置（`access.condition.timezone`，UTC `Instant` 换算）填充 `request.*` 变量；移除旧 JSON 解释器 `ConditionEvalUtils`。 |
| `V1__init_schema.sql` | `permission_condition` 移除 `condition_rules`/`source`，改为 `expression TEXT NOT NULL`（仅存公共条件模板）；`role_resource_permission` 新增 `inline_condition TEXT`、`inline_condition_hash CHAR(64)`、`inline_gateway_evaluable BOOLEAN`，补全五项数据库 CHECK 约束与 `uk_role_resource_permission_manual_direct` / `uk_role_resource_permission` 两张唯一索引。 |
| `access-service`（`rule`/`grant`/`engine`） | 移除条件写请求（含 `ApplyGrantPlanReq`）中的客户端 `gatewayEvaluable` 入参，保存前经 CEL 编译与规范化并由 AST 静态分析自动置位 `gateway_evaluable`（仅引 `request.*` → `true`，引 `subject.*`/`resource.*` → `false`，语法/未声明变量/超复杂度/非 `bool` 返回直接拒绝，20031）；新增条件表达式实时校验接口供前端高级编辑器调用；删除 `ConditionSource.INLINE` 假模板行、预览期负数合成 ID 与孤儿条件回收逻辑；`PolicyEvaluator` 切换至共享 CEL 运行时（服务端提供 `request.*`/`subject.*`/`resource.*` 上下文）；承接 T-ACCESS-171 将 `PermissionGrantPlanDomainServiceImpl.prepare` 正式抽离为四个独立内部组件类（结构校验、解析装配、规则守卫、委托校验）。 |
| `access-service`（`rule` 互斥） | 全部互斥规则写入口（创建/更新/删除）接入 `@PermissionChange` 实时失效 `ROLE_MUTEX_RULE` 缓存并触发网关失效广播；`PERM_MUTEX` 与 `operation_permission_id` 按 `resource_type` 作用域精确匹配，维持 `BLOCK_BOTH`。 |
| `gateway`（过渡口径） | 旧 JSON 规则求值随 `ConditionEvalUtils` 删除而移除；[T-ACCESS-176](T-ACCESS-176.md) 落地前网关不做本地条件求值，带条件候选一律回源在线判定；互斥规则变更的租户级失效广播（`PermInvalidateEvent.tenantWide`）。 |
| `frontend`（最小联动） | 契约是破坏性变更，前后端须同批切换：条件页与授权页内联条件改为 CEL 文本框加 `check-expression` 实时校验，互斥表单操作候选按所选资源类型过滤；可视化 CEL 编辑器仍归 T-ACCESS-176。 |

## 当前口径

- **条件即 CEL 表达式（单轨）**：公共条件模板存 `permission_condition.expression`（规范化文本），授权页以 `conditionCode` 引用；授权页内联条件是授权行上的表达式（`inline_condition` 规范化文本、`inline_condition_hash` 其 SHA-256、`inline_gateway_evaluable`），随授权行同生共死，不可被 `conditionCode` 显式引用。旧 `{logic, items[]}` JSON 规则、`source` 列、INLINE 模板行与 `includeInline` 退役。
- **三维变量与部署级单一条件时区**：`request.ip` 取请求的客户端地址；`request.date`、`time`、`hour`、`dayOfWeek` 取评估时刻，按 `access.condition.timezone` 换算（缺省 UTC，非法时区名启动失败；环境变量 `ACCESS_CONDITION_TIMEZONE`）；`subject.*` 取 IAM 用户，`attrs` 读 `abstract_user.extra`，仅表达式引用时才读取；`resource.typeCode`、`code` 取被访问的资源，`resource.attrs` 取检查请求给出的资源属性。引用未绑定变量或求值出错的条件一律不通过。
- **可下发属性由服务端派生**：表达式仅引用 `request.*` 为 `gatewayEvaluable=true`，引用 `subject.*` 或 `resource.*` 为 false，写请求不再接受该字段。语法错误、引用未声明变量、超过长度上限（4096 码点）、AST 节点数超限、正则程序指令数超限或返回类型非 bool 一律拒绝 20031 `CONDITION_RULES_INVALID`；`POST /api/access/permission-condition/check-expression` 按同一套规则返回 `valid` 与 `reason`，不落库。标准宏只开放 `has()`（属性存在性，只作用于 `subject.attrs`、`resource.attrs` 的键），其余标准宏与 bytes 字面量按无效表达式拒绝。
- **内联条件的数据库不变量**：`MANUAL` 直接授权唯一索引忽略条件列（公共/内联条件为可变属性）；`AUTO_DEP` 唯一索引纳入 `COALESCE(condition_id, 0)`、`COALESCE(inline_condition_hash, '')` 按规范化哈希去重；三列同步、与公共条件二选一、带条件不可转授、子权限与 `AUTHORITY_ROOT` 不可带条件均由 CHECK 约束表达。
- **内联条件身份**：预览与来源解释以规范化文本的 SHA-256 作身份（`ConditionRef.kind=INLINE` 加 `inlineConditionHash`），保存前后不变，同一表达式在不同计划条目上是同一身份；`PREVIEW_INLINE` 与预览期负数合成 ID 退役。来源解释的目标可用 `inlineConditionHash` 定位内联条件变体（与 `conditionId` 二选一，只校验形态）。
- **网关过渡口径**：[T-ACCESS-176](T-ACCESS-176.md) 落地前网关不做本地条件求值。快照协议提版至 **`schemaVersion = 2`**（新版网关兼容接收 1 与 2；旧版网关仅认 1，遇到新版 2 立即 `CONFIG_FAULT` 503 阻断，关闭版本偏斜静默放行窗口），带条件候选（公共或内联）一律 `gatewayEvaluable=false` 回源在线判定；只有「`conditionId` 为空、`gatewayEvaluable=true` 且非 `CONTEXT_DEFERRED`」的候选按无条件分支本地放行。部署顺序为先网关后 access-service。`POST /api/access/permission-condition/check-expression` 作为无状态只读预检端点配置在 Gateway `gateway.permission.authenticated-only-paths`（须已登录且过租户门禁，免操作准入快照校验，不占固定图 `CONDITION:VIEW` 路由）。
- **互斥规则即时失效与作用域**：涉及 `ROLE_MUTEX` 的新增、修改（含类型切换）、删除经 `@PermissionChange` 登记 `markConflictRules`，提交后清除 `ROLE_MUTEX_RULE` 租户级键并按 `tenantWide=true` 广播网关；纯 `PERM_MUTEX` 变更（判定直读 DB 且准入不执行权限互斥）仅登记 `markVisibility` 清理 `ORG_VISIBILITY`，不触发网关整租户风暴。`PERM_MUTEX` 规则的两端操作必须均存在且同属一个资源类型（否则 20027），请求省略 `resourceTypeValue` 时由服务端按两端操作自动推导并用于去重与落库，判定仅对该资源类型上的授权生效（兼作对历史/直插 `NULL` 行的全局兜底）；维持 `BLOCK_BOTH`。
- **授权预检管线**：`prepare` 拆分为四个独立包私有组件类（同包独立文件，各自仅注入最小必要依赖）——`PlanStructureValidator`（零依赖结构校验）、`PlanAssembler`（解析装配，含内联条件编译）、`PlanRuleGuard`（规则守卫）、`DelegationVerifier`（委托校验），阶段间中间态由 `GrantPlanContext` 承载；阶段顺序与错误码优先级不变。
- **前端过渡形态**：条件页与授权页内联条件为 CEL 文本框加 `check-expression` 实时校验；校验端点不可用（网络异常）时不以前端校验阻断提交，合法性由后端保存校验兜底。可视化表单生成 CEL 归 T-ACCESS-176。
- **`ROLE_MUTEX` 模式边界**：维持强阻断 `BLOCK_BOTH`，不预先建设无审计承载期的 `AUDIT_ONLY` 空扩展点（归阶段五新一代租户审计）。
- **存量库处置**：`V1__init_schema.sql` 为重写形态（列增删、CHECK 与索引变更），存量开发库须按[重建手册](../design/access-service-rebuild-runbook.md)重建。

## 验收对照

- [x] `perm-common` 引入 Google CEL（`dev.cel:cel`）共享运行时：实现纯字节级 `cidrMatch(ip, cidrList)` 自定义函数（畸形 IP fail-closed）、表达式最大长度（4,096 字符）与 AST 节点数上限、编译缓存、表达式规范化与 SHA-256 哈希，以及基于部署级单一条件时区配置（`access.condition.timezone`）的 `request.date`/`time`/`hour`/`dayOfWeek` 换算。
- [x] Flyway `V1__init_schema.sql` 完成：`permission_condition` 改为 `expression TEXT NOT NULL` 并移除旧 JSON 规则列与 `source` 列；`role_resource_permission` 新增 `inline_condition TEXT`、`inline_condition_hash CHAR(64)`、`inline_gateway_evaluable BOOLEAN`、五项数据库 CHECK 约束（二选一互斥、三列同步联动、有条件不可转授、子权限不可带条件、`AUTHORITY_ROOT` 不可带条件）以及 `MANUAL`/`AUTO_DEP` 两张唯一索引。
- [x] 后端条件域与引擎切换至 CEL：移除客户端 `gatewayEvaluable` 写参数（由服务端 AST 静态变量分析自动判定），提供表达式实时语法与下推属性校验接口；彻底移除旧 JSON 条件解释器（`ConditionEvalUtils`）、`INLINE` 假模板行、预览期负数合成 ID 与各删除路径孤儿条件回收代码。
- [x] 互斥规则增强：全部互斥规则写入口接入 `@PermissionChange` 实时失效 `ROLE_MUTEX_RULE` 缓存并通知网关；`PERM_MUTEX` 与 `operation_permission_id` 按 `resource_type` 作用域精确匹配（维持 `BLOCK_BOTH`）；相关单测与 PG 容器测试全部通过。
- [x] 将 `PermissionGrantPlanDomainServiceImpl.prepare` 正式拆分为结构校验、解析装配、规则守卫、委托校验四个职责单一的独立内部组件类。

## 非目标 / 遗留

- 不在本卡升级 Gateway 快照显式条件身份字段、Gateway CEL 求值器与前端 CEL 双模式编辑器（归 [T-ACCESS-176](T-ACCESS-176.md)）；`ReConditionEditor` 与 `@/utils/condition-rules` 暂时保留但已无页面引用，由该卡改造成「表单生成 CEL」后删除旧 JSON 模型。
- 不在本卡引入 `ROLE_MUTEX` 的 `AUDIT_ONLY` 告警模式（归阶段五）。
- 版本偏斜窗口已在本卡通过 `InterfaceAdmissionSnapshotResp.schemaVersion` 提版至 `2` 关闭运行时静默放行风险（旧网关仅认 1，遇到新版 2 立即 `CONFIG_FAULT` 503 阻断；新版网关兼容接收 1 与 2）。
- 内联条件随自动授权派生行逐行复制，角色授权快照与授权列表体积随行数线性增长（[Q-102](../pending-problems.md#q-102)）：上线前测量，超阈值再做去重改造，本卡不改载荷形态。

## 完成记录

- **共享 CEL 运行时（`perm-common` `cel` 包）**：`CelConditionRuntime` 承担编译、规范化与求值——长度上限 4096 码点、AST 节点数上限 1000、编译缓存 4096 条、返回类型强制 bool、未声明变量在编译期拒绝、正则程序指令数上限 500（常量正则编译期按无效表达式拒绝，动态正则求值期不通过）、整数运算溢出按求值失败处理而不回绕；标准宏只开放 `has()`（展开为属性存在性测试，只作用于 `subject.attrs`、`resource.attrs` 的键），其余标准宏与 bytes 字面量按无效表达式拒绝；`CompiledCelCondition` 携带规范化文本、SHA-256 哈希、可下发位与引用变量集；`CelConditionVariables` 绑定 request、subject、resource 三维变量并做部署级时区换算；`CidrMatch` 做字节级网段匹配。依赖在 `perm-common` 内声明为 optional，由求值方（access-service）显式引入。回归锁：`CelConditionRuntimeCompileTest`、`CelConditionRuntimeEvaluateTest`、`CelConditionVariablesTest`、`CidrMatchTest`。
- **DDL**：`permission_condition.expression TEXT NOT NULL` 取代 `condition_rules` 与 `source`；`role_resource_permission` 增三列与五项 CHECK，`uk_role_resource_permission` 纳入公共条件 ID 与内联条件哈希。回归锁：`AccessServiceSchemaPostgresTest`（表达式必填、旧列不得再现、授权行唯一索引、CHECK 不变量）。
- **条件域与引擎**：条件写入口（管理页 create/update、授权计划内联条件、实时校验）经 `PermissionConditionDomainService` 同一入口编译，落库的是规范化文本。引擎经 `ConditionEvaluator` 会话评估条件：公共条件按条件 ID 预载并共享请求级读令牌，内联条件取行上表达式、编译结果请求级记忆，求值环境 `ConditionEnvironment` 按被访问资源分组绑定 `resource.code`（清单与范围查询仅为带条件行追加一次批量资源读取），`subject.*` 仅在表达式引用时经 `SubjectProfileSource` 读取 IAM 用户。删除 `ConditionEvalUtils`、`GatewayPushableRules`、`PermEvalContext`、`ConditionSource`，以及 INLINE 模板行、预览期负数合成 ID 与孤儿条件回收（`selectConditionIdsByPermIds`、`finishPublications`、`selectValidByIdsNoTenant`、`GrantRecycleResult.conditionIds`）。回归锁：`ConditionProjectionAndInlineRowPgIT`、`ConditionAppServiceImplTest`、`PermissionGrantPlanDomainServiceImplTest`、`DecisionStagesTest` 与 `AdmissionStagesTest` 的内联条件组、`BatchConditionEvaluatorTest`、`AutoGrantMaterializationPgIT`、`AutoGrantInsightPgIT`、`ProjectionCleanupPgIT`。
- **互斥规则**：`ConflictRuleAppServiceImpl` 的新增、修改、删除入口均经 `@PermissionChange`：仅涉及 `ROLE_MUTEX` 的变更登记 `markConflictRules`（提交后清除 `ROLE_MUTEX_RULE` 租户级键并按 `tenantWide=true` 广播网关），纯 `PERM_MUTEX` 变更仅登记 `markVisibility` 不触发网关风暴；`PERM_MUTEX` 写入口强制校验两端操作均存在且同属一个资源类型，留空时由服务端推导并写入非空 `resource_type_value`；`BatchPermMutexEvaluator` 按规则资源类型作用域匹配。回归锁：`PermissionChangeAspectTest`、`ConflictRuleAppServiceImplTest`、`BatchPermMutexEvaluatorTest`、`MutexSemanticsCharacterizationPgIT`（作用域正反例）。
- **授权预检拆类**：`PermissionGrantPlanDomainServiceImpl.prepare` 拆分为同包四个独立包私有类 `PlanStructureValidator`、`PlanAssembler`、`PlanRuleGuard`、`DelegationVerifier` 及上下文 `GrantPlanContext`（各自仅注入最小必要依赖），阶段与组件的对应见[引擎实现](../design/engine/implementation.md)「预检阶段顺序」；错误码优先级由 `PermissionGrantPlanDomainServiceImplTest` 锁定。
- **网关过渡**：`InterfaceAdmissionSnapshotResp.CURRENT_SCHEMA_VERSION` 提版至 `2`，`InterfaceAdmissionMatcher` 兼容接收 `1` 与 `2` 并对带条件候选一律回源（无条件分支须同时看 `gatewayEvaluable`），旧网关遇到 `2` 立刻 fail-closed 503；`gateway.permission.authenticated-only-paths` 放行已登录用户的 `/api/access/permission-condition/check-expression`；`InterfaceSnapshotCacheInvalidator` 与 `PermInvalidationSubscriber` 支持租户级清理并兼容旧载荷。回归锁：`InterfaceAdmissionMatcherTest`、`PermissionFilterTest`、`GatewayApplicationConfigTest`、`InterfaceSnapshotCacheInvalidatorTest`、`PermInvalidationSubscriberTest`。
- **前端最小联动**：接口类型随契约切换（`ConditionCheckReq`/`ConditionCheckResp`、`InlineConditionDef {expression}`、`RolePermissionItem.inlineCondition`、`ConditionRef` 的 `INLINE` 哈希身份、`ExplainTargetReq.inlineConditionHash`）并登记 DTO 对账清单；条件页与授权弹窗用 CEL 文本框加 `check-expression` 防抖校验，确认内联条件前经 `useExpressionCheck.verdict` 裁决——只认当前表达式的校验结论（防抖窗口内可能残留上一条表达式的失败原因），由 `cel-condition-check.spec.ts` 锁定；互斥表单与检测对话框的操作候选按所选资源类型过滤。
- **与卡面原验收的差异**：卡面范围只列 `perm-sdk`、DDL 与 `access-service`，实现另含网关过渡与前端最小联动——旧 JSON 规则求值随 `ConditionEvalUtils` 删除后，网关若不同批改为回源并提版 `schemaVersion = 2`，旧版网关会把 `conditionId` 为空的内联条件候选当作无条件分支放行；契约是破坏性变更，前端不同步则接口类型对账与两个页面立即失配。表达式无效沿用 20031（枚举名 `CONDITION_RULES_INVALID`，消息改「条件表达式无效」），未新增码值；20060 `CONDITION_INLINE_NOT_MANAGEABLE` 随 INLINE 模板行退役，码值不复用且已在 `ErrorCodeContractTest` 登记退役。验收条目写的是「全部互斥规则写入口即时失效 `ROLE_MUTEX_RULE` 缓存并通知网关」；实际只有涉及 `ROLE_MUTEX` 的变更这样做——纯 `PERM_MUTEX` 判定直读库、准入快照不含权限互斥，不需要失效缓存或通知网关，只登记可见范围清理。`PERM_MUTEX` 的资源类型由两端操作推导且两端必须同属一个类型，验收条目只写了「按 `resource_type` 作用域精确匹配」。
- **文档回写**：[重构方案 §7](../design/iam-architecture-refactoring-design.md#module-6-rule)（含落地状态）、[契约总册](../design/access-service-api-contract.md#condition-lifecycle) §11.4、§11.4.1、§12、§15 与 §25.2、[引擎实现](../design/engine/implementation.md)、[引擎核心流程](../design/engine/core-flows.md)、[网关设计](../design/services/gateway.md)、[自动授权设计](../design/dependency-auto-grant.md)、[服务架构](../design/access-service-architecture.md)、[能力包结构](../design/access-service-capability-structure.md)、[扩展指南](../design/extension-guide.md)、[工程规范](../design/project-rules.md)、[DTO 字段对账](../design/dto-field-coverage.md)、[条件页前端设计](../design/frontend/permission-condition.md)、[授权页前端设计](../design/frontend/permission-grant.md)、[冲突规则页前端设计](../design/frontend/conflict-rule.md)、[重建手册](../design/access-service-rebuild-runbook.md)、[部署手册](../ops/deployment.md)（升级与回滚顺序、条件时区）、[定案入口](../design/decision-registry.md)；技能与规则同步（`permission-query-pipeline` 双副本、`permission-coding-standards`、`security-standards`）。
- **遗留**：网关 CEL 求值、准入快照显式条件身份（`schemaVersion` 2→3）与前端 CEL 双模式编辑器由 [T-ACCESS-176](T-ACCESS-176.md) 承接；阶段二联合回归由 [T-ACCESS-177](T-ACCESS-177.md) 承接。

回归证据（2026-12-10，基线 `bdd5b4ecf` 加未提交工作区）：

- `mvn clean test -T 1C`（收口形态：含 e2e 与 heavy，不带跳过开关）：BUILD SUCCESS，3387 项 0 失败 0 错误 0 跳过（耗时 13 分 05 秒）——access-service 2706（单元测试 2067、容器测试 639，含 heavy 组）、common 143、gateway 175、example-service 176、e2e 41、perm-sdk 141（perm-common 92、registration starter 19、client starter 30）、sdk-host-probe 5。计数取自本次回归 surefire XML 的 `testcase` 条目，access-service 的单元/容器拆分与日志里两个 surefire execution 的汇总行一致；e2e 的 `BasicRoleGrantVerticalSliceE2EIT`、`ExampleBusinessFinalCheckE2EIT`、`ExampleProtectedApiE2EIT`、`E2eProcessSupportTest` 与 heavy 组（`InterfaceAdmissionHeavyPgIT`、`ResourcePublicationHeavyPgIT`）全部执行。`clean` 后全部模块重新编译（access-service 主代码 647、测试 294 个源文件）。
- 前端：`frontend/` 下 `pnpm typecheck`、`lint:check`、`contracts:check`、`test`、`build` 全部通过（退出码 0；测试 60 个文件 714 项）。
- 回归锁强度（产品代码逐处变异后只跑对应测试类，前端变异只跑对应 spec，随即还原并逐字节核对；还原后的源码即上述全量回归与前端五道门的输入）：网关把 `conditionId` 为空的候选一律当无条件分支时，`InterfaceAdmissionMatcherTest` 的 `inlineConditionCandidate_nullConditionId_fallsBack`、`nullConditionIdWithoutEvaluableFlag_allKinds_fallBack`、`contextDeferredUnconditional_fallsBack_notTreatedAsMain` 失败；网关只认当前版本号、拒收 `schemaVersion = 1` 时，同类的 `legacySchemaVersion1AndCurrentVersion2_bothAccepted` 失败；去掉网关 `authenticated-only-paths` 放行分支时，`PermissionFilterTest` 的 `authenticatedOnlyPath_allowsAuthenticatedUserWithoutFetchingSnapshot_butDeniesUnauthenticated` 失败；准入候选不再剔除编译失败的内联条件时，`AdmissionStagesTest` 的 `should_excludeCorruptedInlineCondition_inBothOnlineAndSnapshotFacts` 失败；类型级阶段不再绑定 `resource.code` 时，`DecisionStagesTest` 的 `should_bindResourceCodeInTypeGrantStage_forByCodeAndByEntityId_whileKeepingTypeOnlyDenied` 失败；`cidrMatch` 不再拒绝畸形 IP 时，`CidrMatchTest` 的 `malformedClientIpRejected`、`hostnameAndMalformedPrefixesRejected` 与 `CelConditionRuntimeEvaluateTest` 的 `malformedIpFailsClosedForBothLists`、`evaluationErrorsFailClosed` 失败；运行时不再开放 `has` 标准宏时，`CelConditionRuntimeCompileTest` 的 `onlyHasMacroIsEnabled`、`normalizationIsIdempotent` 与 `CelConditionRuntimeEvaluateTest` 的 `hasMacroPresenceTest` 失败；去掉正则程序指令数上限时，`CelConditionRuntimeEvaluateTest` 的 `runtimeSafetyGuardsFailClosed` 失败；`PERM_MUTEX` 判定忽略资源类型作用域时，`BatchPermMutexEvaluatorTest` 的 `scopedRuleMustOnlyTriggerWhenBothEndsAreGrantedOnItsResourceType` 失败；`ROLE_MUTEX` 的新增、修改、删除任一入口不登记 `markConflictRules`，或纯 `PERM_MUTEX` 写入也登记它时，`ConflictRuleAppServiceImplTest` 的 `roleMutexWrites_mustMarkConflictRules_whilePurePermMutexMarksVisibilityOnly` 失败；`PERM_MUTEX` 的资源类型照抄请求值而不按两端操作推导时，同类的 `shouldDeriveResourceTypeValue_andPreventDuplicates_whenRequestOmitsScope` 与 `shouldDeriveResourceTypeValueFromOperations_whenPermMutexUpdatePassesNull` 失败；前端 `verdict` 退回先取残留的失败原因时，`cel-condition-check.spec.ts` 的两条 `verdict` 用例失败；前端内联条件不再强制不可转授时，`grant-plan.spec.ts` 的 `applyDialogResultToDraft` 用例失败。
- 未实测项：网关版本偏斜没有做真实的新旧版本混跑部署演练，依据是 `InterfaceAdmissionMatcherTest` 的版本号用例与「先网关后 access-service」的部署顺序约束；`check-expression` 从网关到 access-service 的整条链路没有跨服务用例，网关侧只有 `PermissionFilterTest` 的过滤器单测，access-service 侧只有 `ConditionAppServiceImplTest` 的服务层单测；内联条件随行复制的载荷体积没有压测数据（[Q-102](../pending-problems.md#q-102)）。
