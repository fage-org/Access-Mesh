---
doc_type: task
id: T-ACCESS-173
title: 共享内核与三执行器权限查询引擎重写（2B-2）
status: done
plan: docs/plans/iam-architecture-refactoring-plan.md
domain: access-service
design_refs:
  - docs/design/iam-architecture-refactoring-design.md#module-2-engine
  - docs/design/iam-architecture-refactoring-design.md#s3-4-engine-landing
  - docs/design/engine/overview.md
  - docs/design/engine/core-flows.md
  - docs/design/engine/implementation.md
  - docs/design/access-service-api-contract.md
  - .claude/rules/permission-coding-standards.md
  - .agents/skills/permission-query-pipeline/SKILL.md
  - .claude/skills/permission-query-pipeline/SKILL.md
depends_on:
  - T-ACCESS-172
acceptance:
  - "完成共享内核（`EngineKernel` / `RunContext`）六大组件：`SubjectResolver`、`OperationCatalog`（内存传递闭包 `covers`/`covering`）、`FactStore`（`operation_permission_id IN (...)` 索引查询 + `ROLE_PERM_SNAPSHOT` 缓存 + 请求内去重）、`PolicyEvaluator`（固定先条件后互斥）、`AssociationFilter`、`ExecutionObserver`。"
  - "完成三个语义专用薄执行器（`DecisionExecutor`、`ScopeAndResourceExecutor`、`AdmissionExecutor`）并接管全部调用方（`QueryGate`、`auth/check`、`auth/batch-check`、`auth/query-resources`、`auth/query-scopes`、`getEffectivePermissionCodes`、菜单派生、`checkCanGrant`、在线 `interfaceAdmission` 与网关快照构建），彻底删除旧 `QueryExecutionEngine.execute(QueryRequest)` 混批协议壳与校验矩阵。"
  - "`ScopeAndResourceExecutor.queryScopes` 强制父权限校验与范围授权同源读取（消除读源分裂）；`listRawFacts` 显式声明 `ReadMode`（`checkCanGrant` 强制 `FRESH_DB`）；`AdmissionExecutor` 保证 20071 配置完整性校验优先于 `NO_ROLE` 且跳过互斥与资源树闭包；所有查询缓存统一收口在共享内核。"
  - "同步更新 `QueryBoundaryArchitectureTest`（退役锁保护旧壳不得复活）、`permission-query-pipeline` 双副本技能及引擎全套单测与容器集成测试全部通过。"
design_writeback:
  required: true
  status: done
last_updated: 2026-12-09
---

## 背景

依据[重构方案 §3](../design/iam-architecture-refactoring-design.md#module-2-engine)，现行 `QueryExecutionEngine.execute(QueryRequest)` 将点查、全量清单与网关准入合装于同一混批请求壳中，依赖复杂的参数组合校验矩阵维护非法组合拒绝，且 `queryScopes` 在父权限校验与范围查询间存在读源分裂风险。本卡在 [T-ACCESS-172](T-ACCESS-172.md) 去位掩码完成后，将引擎重写为「共享内核 + 三个语义专用执行器」，显式取代 `engine/implementation.md` 的单入口混批模型。

## 范围

| 位置 | 改动内容 |
|---|---|
| `access-service/.../engine/kernel/`（或 `engine/query/` 重组） | 实现 `EngineKernel`、`RunContext`、`SubjectResolver`（收口 `EFFECTIVE_ROLES` 与 `ROLE_MUTEX_RULE` 缓存）、`OperationCatalog`（加载操作定义与 `operation_implication` 边并一次性计算内存传递闭包 `covers(opId)`/`covering(targetOpId)`）、`FactStore`（按 `(roleIds, operationPermissionIds, [resourceIds])` 走索引查库 + 仅 `ScopeAndResourceExecutor` 按 `ReadMode.CACHED_SNAPSHOT` 消费 `ROLE_PERM_SNAPSHOT`）、`PolicyEvaluator`（固定先条件后互斥 + 收口 `CONDITION_RULES` 缓存）、`AssociationFilter`、`ExecutionObserver`（单时钟与耗时/规模观测）。 |
| `access-service/.../engine/executor/` | 实现 `DecisionExecutor.check(DecisionRequest)`（`TYPE_GRANT` 命中即短路 → `INSTANCE` + 祖先闭包 → 父上下文 → 条件/互斥）、`ScopeAndResourceExecutor`（`listAccessibleResources`、`queryScopes` 同源读取、`listRawFacts` 显式 `ReadMode`）、`AdmissionExecutor`（`checkAdmission`、`collectCandidates` 按去重 `Set<TypeOperation>` 批量收集）。 |
| 调用方迁移与旧壳清除 | `QueryGate`、`PermissionCheckAppServiceImpl`、`PermissionQueryAppServiceImpl`、`PermissionViewAppServiceImpl`、`PermissionGrantDomainServiceImpl`（`checkCanGrant`）、`UserMenuQueryAppServiceImpl`、`InterfaceAdmissionSnapshotAssembler` 切换至对应执行器；删除旧 `QueryExecutionEngine`、`QueryRequest`、`QueryRequestValidator` 等混批协议壳，更新架构测试守卫；单点类型解析与引擎查询路径批量类型解析走 `TYPE_VALUE`/`TYPE_CODE` 缓存（普通批量保持 DB 新鲜读以保写锁新鲜度）。 |
| 技能与文档 | 同步更新 `.agents/skills/permission-query-pipeline/SKILL.md` 与 `.claude/skills/permission-query-pipeline/SKILL.md` 双副本。 |

## 当前口径

- **类型系统防非法组合**：通过三个独立执行器与各自强类型 Request/Result，在编译期禁止向点查传入清单参数、向准入传入互斥/树闭包等非法组合，不再维持运行时混批校验矩阵。
- **读取来源与评估口径在入口上固定**：`DecisionExecutor.check` 与 `AdmissionExecutor` 的授权行精确查库（判定分类型级与实例两个阶段，类型级阶段保留即短路）；`listAccessibleResources` 固定读 `ROLE_PERM_SNAPSHOT` 并完整评估；`listRawFacts` 只读取不评估，`ReadMode` 必须显式给出（`checkCanGrant` 固定 `FRESH_DB`）；`queryScopes` 的父权限判定与范围授权读取同一份授权清单，来源由请求的 `ReadMode` 指定。请求里没有可组合的「读哪里、评不评」开关。
- **query-scopes 读取来源**：端点固定 `ReadMode.CACHED_SNAPSHOT`，父权限判定与范围授权两步读同一份快照；撤权经事务提交后的缓存失效生效，广播丢失时存在最长一个快照 TTL（10s）的窗口——期间 `query-scopes` 仍返回范围而 `auth/check` 已返回拒绝。
- **缓存集中治理**：查询侧缓存读取入口只允许 `engine.kernel` 调用（`EFFECTIVE_ROLES`/`ROLE_MUTEX_RULE` 经 `SubjectResolver`，`CONDITION_RULES` 经 `PolicyEvaluator`，`ROLE_PERM_SNAPSHOT` 经 `FactStore`，架构测试缓存入口锁）；引擎查询路径的类型码批量解析走缓存批量入口，能力包内的单点类型解析沿用既有缓存读写；写路径继续经 `@PermissionChange` 按 `AccessCacheCatalog` 失效。
- **条件评估过渡边界**：本卡中 `PolicyEvaluator` 仍对接现有条件存储接口，Google CEL 运行时与授权行内联条件协议在里程碑 2C（[T-ACCESS-175](T-ACCESS-175.md)）接入，本卡须为 `PolicyEvaluator` 预留清晰的条件求值抽象边界。

## 验收对照

- [x] 完成共享内核（`EngineKernel` / `RunContext`）六大组件：`SubjectResolver`、`OperationCatalog`（内存传递闭包 `covers`/`covering`）、`FactStore`（`operation_permission_id IN (...)` 索引查询 + `ROLE_PERM_SNAPSHOT` 缓存 + 请求内去重）、`PolicyEvaluator`（固定先条件后互斥）、`AssociationFilter`、`ExecutionObserver`。
- [x] 完成三个语义专用薄执行器（`DecisionExecutor`、`ScopeAndResourceExecutor`、`AdmissionExecutor`）并接管全部调用方（`QueryGate`、`auth/check`、`auth/batch-check`、`auth/query-resources`、`auth/query-scopes`、`getEffectivePermissionCodes`、菜单派生、`checkCanGrant`、在线 `interfaceAdmission` 与网关快照构建），彻底删除旧 `QueryExecutionEngine.execute(QueryRequest)` 混批协议壳与校验矩阵。
- [x] `ScopeAndResourceExecutor.queryScopes` 强制父权限校验与范围授权同源读取（消除读源分裂）；`listRawFacts` 显式声明 `ReadMode`（`checkCanGrant` 强制 `FRESH_DB`）；`AdmissionExecutor` 保证 20071 配置完整性校验优先于 `NO_ROLE` 且跳过互斥与资源树闭包；所有查询缓存统一收口在共享内核。
- [x] 同步更新 `QueryBoundaryArchitectureTest`（退役锁保护旧壳不得复活）、`permission-query-pipeline` 双副本技能及引擎全套单测与容器集成测试全部通过。

## 非目标 / 遗留

- 不在本卡切换 Google CEL 条件引擎或升级网关快照条件协议（归 [T-ACCESS-175](T-ACCESS-175.md)、[T-ACCESS-176](T-ACCESS-176.md)）。
- 不在本卡改造 `preview-grant-plan` 响应与前端授权页（归 [T-ACCESS-174](T-ACCESS-174.md)）。
- `auth/query-resources` 按被覆盖的操作查询时条目消失的语义未在本卡处理（行为原样保留，[Q-098](../pending-problems.md#q-098)）。

## 完成记录

- **包结构与装配**：`engine.kernel` 承载共享内核（`EngineKernel` / `RunContext` 与 `SubjectResolver`、`OperationCatalog`、`FactStore`、`PolicyEvaluator`、`AssociationFilter`、`ExecutionObserver`）和各执行器共用的词汇类型；`engine.executor` 承载三个执行器及各自的强类型请求/结果；`engine.query` 只保留判定面薄门面 `QueryGate`。装配集中在 `EngineConfiguration`（内核一个 Bean、三个执行器各一个 Bean，上下文存在 `MeterRegistry` 时接 `MicrometerQueryEngineMetrics`）。单入口混批执行器及其协议类型、混批校验矩阵整删；`QueryBoundaryArchitectureTest` 的退役锁扩到混批协议壳清单，并新增查询侧缓存入口锁与 `AccessCacheCatalog.ROLE_PERM_SNAPSHOT` 读取锁（均带负向自证夹具与双向存在性核对）。每次调用经 `EngineKernel.execute` 打开一个运行态：结构校验零权限 I/O、固定评估时刻、调用方上下文边界先于任何权限读取、单次预算与观测线，结束时统一输出冲突证据、执行摘要日志与终态指标；技术故障包装为 `QueryExecutionException`。
- **判定执行器**：`DecisionExecutor.check(DecisionRequest)` 服务 `QueryGate`、`auth/check` 与 `auth/batch-check`；空目标短路前同样执行请求头结构校验；一次请求内全部目标共享主体解析、操作解析、授权行装载、关联资源核验/过滤与条件规则装载，每个目标独立成判。授权行按「角色 × 能命中目标的操作 ID 集合 × 资源实体」分类型级与实例两个阶段精确查库（`operation_permission_id IN (...)`），类型级阶段保留即短路；带主资源上下文的目标在类型级判定之前按主资源上下文合批核验关系适用性。`RunContext` 关联资源记忆按 `ParentRequirement` 分桶隔离，同一判定请求支持携带多个不同主资源上下文（同值父要求只判定一次）；目标子句与主资源上下文的资源定位（业务编码非空白、实体 ID 为正数）在构造时按结构错误拒绝。`QueryGate.getDeniedEntityIds` 对 `null`/非正数 ID 按与 `getDeniedResourceCodes` 相同的单目标 fail-closed 口径隔离。拒绝原因词表与线格式不变。
- **范围与资源执行器**：`listAccessibleResources` 返回保留事实、展示投影、有效操作投影、描述块与类型码映射（`CollectionStatus` 区分无角色/无候选/全被剔除/有保留事实）；`PermViewAssembler` 对 `presentation` 按 `entries` 来源同步过滤，保持 `PermViewResult` 三个视图一致且菜单派生子孙扩展行为与旧实现等价；`queryScopes` 先读一份授权清单，再用同一份清单完成主资源权限判定（父证据登记 `SCOPES_ROOT`）与范围授权收集，四态分组在执行器内完成，不查无消费方的角色描述且只按覆盖范围要求的保留实例装载资源描述；`listRawFacts` 不评估、不携带 `CallerContext`，只留存储损坏诊断。无主上下文的清单展示展开沿资源树闭包派生展示行（只按 `delete_flag` 过滤，停用节点也会出现——沿旧实现）。
- **准入执行器**：`checkAdmission` 在线评估本行条件；`collectCandidates` 只核授权结构与条件规则可用性、完整保留条件身份，全部要求合并一次条件规则预载，保持请求顺序输出。操作定义缺失的配置故障（20071）先于 `NO_ROLE`；两者都不执行权限互斥与资源树闭包。条件求值经 `ConditionEvaluator` 端口（现行实现 `DomainConditionEvaluator`），CEL 接入时只替换该端口的实现 Bean。
- **调用方迁移与死代码清理**：`QueryGate`、`PermissionCheckAppServiceImpl`、`PermissionQueryAppServiceImpl`、`PermissionViewAppServiceImpl`、`UserMenuQueryAppServiceImpl`、`PermissionAdmissionAppServiceImpl`、`InterfaceAdmissionSnapshotAssembler` 与 `PermissionGrantDomainServiceImpl.checkCanGrant` 全部切到三执行器。`TypeResolutionService` 新增缓存批量解析入口 `batchResolveTypeValuesCached` / `batchResolveTypeCodesCached` 供内核使用。引擎重写后遗留的零调用领域方法（`resolveJudgementRoleIds`、`filterRoleMutex`、`batchResolveEffectiveRoles`、`relatedDescendantClosures` 及对应 XML 分支）已同卡清理并收敛 [Q-099](../pending-problems.md#q-099)。`query-scopes` 的重复范围码沿旧实现：执行器按去重后的范围要求判定，线格式按请求的类型×操作全组合逐项给出（重复项给重复分组）。对外线格式与错误码不变。
- **与重构方案原稿的差异**（已回写该方案 §3.4）：`listRawFacts` 不提供「是否评条件/互斥」开关；`queryScopes` 的执行器结果区分 `NO_ROLE` 与 `NO_PERMISSION`，线格式同为整体 `NO_PERMISSION`；`OperationCatalog` 的反向覆盖查询方法名为 `covering`（§2.1 原稿写作 `coveredBy(targetOpId)`，已订正）；类型码缓存的批量入口只在引擎查询路径使用（普通批量维持 DB 新鲜读以保 Q-084 写锁新鲜度）。落地口径见[重构方案 §3.4](../design/iam-architecture-refactoring-design.md#s3-4-engine-landing)，引擎设计见[引擎实现 §3](../design/engine/implementation.md#permission-query)。
- **文档与规范回写**：引擎实现/概念模型/核心流程三册、重构方案 §3、契约总册（§15 运行时共同判定语义、§16.2 冲突证据输出点、§18.6 query-scopes 快照一致性窗口、§25 准入）、`permission-query-pipeline` 技能双副本、`permission-coding-standards` 规则（含 §11 角色解析双轨更新）、`AGENTS.md` 与受影响的外围设计文档已按共享内核与三执行器口径更新。

回归证据（2026-12-09）：

- `mvn -B test -T 1C`（收口形态：含 e2e 与 heavy，不带任何跳过开关）：BUILD SUCCESS，3288 项 0 失败 0 错误 0 跳过（耗时 12 分 13 秒）——access-service 2653（单测轨 2028、容器轨 625，含 heavy 组）、common 143、gateway 168、example-service 176、e2e 41、perm-sdk 102、sdk-host-probe 5。计数取自回归时间窗内 surefire XML 的 `testcase` 条目：`ExampleBusinessFinalCheckE2EIT` 19 项全部执行，heavy 组（`InterfaceAdmissionHeavyPgIT`、`ResourcePublicationHeavyPgIT`）全部执行；运行期间工作区未改动。
- 架构测试的两类锁各带负向自证（`QueryBoundaryArchitectureTest`）：退役锁用占用混批协议壳 FQCN 的测试源集夹具（`engine.query.QueryRequest`）证明会红；缓存入口锁用 `CacheEntryBypassFixture` 证明内核之外的调用会红，并核对入口集合无陈旧条目。
- 服务面行为由既有 golden 与特征化用例在新引擎上原样通过锁定（`QuerySemanticsBaselinePgIT`、`MutexSemanticsCharacterizationPgIT`、`TargetModeClosurePgIT`、`BatchAuthCheckPgIT`、`AutoGrantEngineContractPgIT`、`AuthorizationChangeInvalidationPgIT` 等）；`ResourceAssociationAuthorizationPgIT` 中依赖「父上下文展示投影」的断言随该投影面退役改为对判定结果的断言。引擎内核与执行器的单测和容器用例（`engine/kernel`、`engine/executor` 测试包：`ExecutorPgIT`、`FactStorePgIT`、`QueryBudgetPgIT` 及单测族）覆盖请求模型、阶段算法、证据输出、预算与装配。
