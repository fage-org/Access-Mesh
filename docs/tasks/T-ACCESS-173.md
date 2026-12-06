---
doc_type: task
id: T-ACCESS-173
title: 共享内核与三执行器权限查询引擎重写（2B-2）
status: proposed
plan: docs/plans/iam-architecture-refactoring-plan.md
domain: access-service
design_refs:
  - docs/design/iam-architecture-refactoring-design.md#module-2-engine
  - docs/design/engine/overview.md
  - docs/design/engine/core-flows.md
  - docs/design/engine/implementation.md
  - .agents/skills/permission-query-pipeline/SKILL.md
  - .claude/skills/permission-query-pipeline/SKILL.md
depends_on:
  - T-ACCESS-172
acceptance:
  - "完成共享内核（`EngineKernel` / `RunContext`）六大组件：`SubjectResolver`、`OperationCatalog`（内存传递闭包 `covers`/`coveredBy`）、`FactStore`（`operation_permission_id IN (...)` 索引查询 + `ROLE_PERM_SNAPSHOT` 缓存 + 请求内去重）、`PolicyEvaluator`（固定先条件后互斥）、`AssociationFilter`、`ExecutionObserver`。"
  - "完成三个语义专用薄执行器（`DecisionExecutor`、`ScopeAndResourceExecutor`、`AdmissionExecutor`）并接管全部调用方（`QueryGate`、`auth/check`、`auth/batch-check`、`auth/query-resources`、`auth/query-scopes`、`getEffectivePermissionCodes`、菜单派生、`checkCanGrant`、在线 `interfaceAdmission` 与网关快照构建），彻底删除旧 `QueryExecutionEngine.execute(QueryRequest)` 混批协议壳与校验矩阵。"
  - "`ScopeAndResourceExecutor.queryScopes` 强制父权限校验与范围授权同源读取（消除读源分裂）；`listRawFacts` 显式声明 `ReadMode`（`checkCanGrant` 强制 `FRESH_DB`）；`AdmissionExecutor` 保证 20071 配置完整性校验优先于 `NO_ROLE` 且跳过互斥与资源树闭包；所有查询缓存统一收口在共享内核。"
  - "同步更新 `QueryBoundaryArchitectureTest`（退役锁保护旧壳不得复活）、`permission-query-pipeline` 双副本技能及引擎全套单测与容器集成测试全部通过。"
design_writeback:
  required: true
  status: pending
last_updated: 2026-12-06
---

## 背景

依据[重构方案 §3](../design/iam-architecture-refactoring-design.md#module-2-engine)，现行 `QueryExecutionEngine.execute(QueryRequest)` 将点查、全量清单与网关准入合装于同一混批请求壳中，依赖复杂的参数组合校验矩阵维护非法组合拒绝，且 `queryScopes` 在父权限校验与范围查询间存在读源分裂风险。本卡在 [T-ACCESS-172](T-ACCESS-172.md) 去位掩码完成后，将引擎重写为「共享内核 + 三个语义专用执行器」，显式取代 `engine/implementation.md` 的单入口混批模型。

## 范围

| 位置 | 改动内容 |
|---|---|
| `access-service/.../engine/kernel/`（或 `engine/query/` 重组） | 实现 `EngineKernel`、`RunContext`、`SubjectResolver`（收口 `EFFECTIVE_ROLES` 与 `ROLE_MUTEX_RULE` 缓存）、`OperationCatalog`（加载操作定义与 `operation_implication` 边并一次性计算内存传递闭包 `covers(opId)`/`coveredBy(targetOpId)`）、`FactStore`（按 `(roleIds, operationPermissionIds, [resourceIds])` 走索引查库 + 仅 `ScopeAndResourceExecutor` 按 `ReadMode.CACHED_SNAPSHOT` 消费 `ROLE_PERM_SNAPSHOT`）、`PolicyEvaluator`（固定先条件后互斥 + 收口 `CONDITION_RULES` 缓存）、`AssociationFilter`、`ExecutionObserver`（单时钟与耗时/规模观测）。 |
| `access-service/.../engine/executor/` | 实现 `DecisionExecutor.check(DecisionRequest)`（`TYPE_GRANT` 命中即短路 → `INSTANCE` + 祖先闭包 → 父上下文 → 条件/互斥）、`ScopeAndResourceExecutor`（`listAccessibleResources`、`queryScopes` 同源读取、`listRawFacts` 显式 `ReadMode`）、`AdmissionExecutor`（`checkAdmission`、`collectCandidates` 按去重 `Set<TypeOperation>` 批量收集）。 |
| 调用方迁移与旧壳清除 | `QueryGate`、`PermissionCheckAppServiceImpl`、`PermissionQueryAppServiceImpl`、`PermissionViewAppServiceImpl`、`PermissionGrantPlanDomainServiceImpl`（`checkCanGrant`）、`UserMenuQueryAppServiceImpl`、`InterfaceAdmissionSnapshotAssembler` 切换至对应执行器；删除旧 `QueryExecutionEngine`、`QueryRequest`、`QueryRequestValidator` 等混批协议壳，更新架构测试守卫；单查与批量类型解析统一走 `TYPE_VALUE`/`TYPE_CODE` 缓存。 |
| 技能与文档 | 同步更新 `.agents/skills/permission-query-pipeline/SKILL.md` 与 `.claude/skills/permission-query-pipeline/SKILL.md` 双副本。 |

## 当前口径

- **类型系统防非法组合**：通过三个独立执行器与各自强类型 Request/Result，在编译期禁止向点查传入清单参数、向准入传入互斥/树闭包等非法组合，不再维持运行时混批校验矩阵。
- **读源一致性**：`queryScopes` 内父资源权限判定与范围授权查询共享同一次 `ReadMode`（同走 `ROLE_PERM_SNAPSHOT` 或同走 `FRESH_DB`）；`checkCanGrant` 强制 `ReadMode.FRESH_DB`；`DecisionExecutor` 与 `AdmissionExecutor` 直接精确查库。
- **缓存集中治理**：全部查询侧缓存收口于共享内核与 `TypeResolutionService`，写路径继续经 `@PermissionChange` 按 `AccessCacheCatalog` 失效。
- **条件评估过渡边界**：本卡中 `PolicyEvaluator` 仍对接现有条件存储接口，Google CEL 运行时与授权行内联条件协议在里程碑 2C（[T-ACCESS-175](T-ACCESS-175.md)）接入，本卡须为 `PolicyEvaluator` 预留清晰的条件求值抽象边界。

## 验收对照

- [ ] 完成共享内核（`EngineKernel` / `RunContext`）六大组件：`SubjectResolver`、`OperationCatalog`（内存传递闭包 `covers`/`coveredBy`）、`FactStore`（`operation_permission_id IN (...)` 索引查询 + `ROLE_PERM_SNAPSHOT` 缓存 + 请求内去重）、`PolicyEvaluator`（固定先条件后互斥）、`AssociationFilter`、`ExecutionObserver`。
- [ ] 完成三个语义专用薄执行器（`DecisionExecutor`、`ScopeAndResourceExecutor`、`AdmissionExecutor`）并接管全部调用方（`QueryGate`、`auth/check`、`auth/batch-check`、`auth/query-resources`、`auth/query-scopes`、`getEffectivePermissionCodes`、菜单派生、`checkCanGrant`、在线 `interfaceAdmission` 与网关快照构建），彻底删除旧 `QueryExecutionEngine.execute(QueryRequest)` 混批协议壳与校验矩阵。
- [ ] `ScopeAndResourceExecutor.queryScopes` 强制父权限校验与范围授权同源读取（消除读源分裂）；`listRawFacts` 显式声明 `ReadMode`（`checkCanGrant` 强制 `FRESH_DB`）；`AdmissionExecutor` 保证 20071 配置完整性校验优先于 `NO_ROLE` 且跳过互斥与资源树闭包；所有查询缓存统一收口在共享内核。
- [ ] 同步更新 `QueryBoundaryArchitectureTest`（退役锁保护旧壳不得复活）、`permission-query-pipeline` 双副本技能及引擎全套单测与容器集成测试全部通过。

## 非目标 / 遗留

- 不在本卡切换 Google CEL 条件引擎或升级网关快照条件协议（归 [T-ACCESS-175](T-ACCESS-175.md)、[T-ACCESS-176](T-ACCESS-176.md)）。
- 不在本卡改造 `preview-grant-plan` 响应与前端授权页（归 [T-ACCESS-174](T-ACCESS-174.md)）。
