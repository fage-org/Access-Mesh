---
doc_type: task
id: T-ACCESS-176
title: Gateway CEL 求值与快照显式条件身份协议及前端 CEL 编辑器（2C-2，含 2C 端到端回归）
status: done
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
  status: done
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

- **快照协议 `schemaVersion = 3`**：每个准入候选带显式条件身份——`conditionKind`（`UNCONDITIONAL` / `MANAGED` / `INLINE` / `CONTEXT_DEFERRED`）与 `conditionExpression`，快照顶层单源携带部署级条件时区 `conditionTimeZone`；旧 `conditionRules` 字段随协议删除，网关不消费的 `inlineConditionHash` 不在线格式冗余下发。装配器按「type-operation＋条件身份＋候选类别」归并（可下发内联条件按规范化文本去重，不可下发内联条件同要求同类别合为单条回源占位），公共条件或内联条件任一存在（含 `hasCondition` 标志为真而两列为空）都不输出 `UNCONDITIONAL`；条件文本只在表达式只引用 `request.*` 时下发。
- **网关按 `conditionKind` 分流**：唯一允许本地无条件放行的条件身份是 `UNCONDITIONAL`，且候选类别须为 `ALL` / `INSTANCE`；`MANAGED` / `INLINE` 带条件文本的用共享 CEL 运行时在本地求值——通过放行，未通过或求值失败（畸形地址、变量未绑定、求值异常）按该分支不成立、不回源；不带文本的回源（`FALLBACK`）；`CONTEXT_DEFERRED` 与候选类别为上下文子行的候选恒回源；`conditionKind` 缺失或未知、或 v3 快照 `conditionTimeZone` 缺失或非法按配置故障（`CONFIG_FAULT` / 503）。不以 `conditionId` 是否为空判定无条件。
- **旧版快照兼容**：网关兼容接收 1、2——没有条件身份与 `conditionTimeZone` 字段，按过渡口径识别（`conditionId` 为空、`gatewayEvaluable=true` 且候选类别为 `ALL` / `INSTANCE` 是无条件分支，其余带条件候选回源）；未知版本按 `CONFIG_FAULT` / 503 阻断。升级顺序仍是先网关后 access-service（升级期间 access-service 产出的旧版快照仍可读），回滚顺序相反；只认到 2 的旧版网关遇到 3 立即 `CONFIG_FAULT` / 503。
- **双端同源求值**：Gateway 与 `access-service` 消费同一份 `perm-common` CEL 运行时（长度与 AST 节点数上限、编译缓存、`cidrMatch` 取默认参数）；部署级条件时区 `access.condition.timezone`（环境变量 `ACCESS_CONDITION_TIMEZONE`）只在 `access-service` 配置，经 v3 快照顶层 `conditionTimeZone` 单源下发给网关，消除两侧漂移；`request.ip` 取网关自身观测的客户端地址。
- **前端最小双模式编辑器**：共享组件 `ReCelConditionEditor`，值与完整性分离。基础模式用条件项表单（日期范围、时间范围、星期、IP 白名单、IP 黑名单，条件项之间选「全部满足」或「任一满足」）生成与服务端规范化文本同形的表达式；高级模式直接输入表达式并经 `check-expression` 实时校验、显示可下发属性。存在未填完的条件项时不覆写宿主已有表达式（避免切换模式或授权弹窗切换焦点时丢失已有项），经 `isIncomplete()` 在提交前给出明确提示拦截；日期校验按真实公历、星期拒绝重复项、禁用态禁止删除 CIDR 标签。
- **本地判定观测**：Gateway 指标 `gateway.perm.local-decision{decision=ALLOW|FALLBACK|DENY|CONFIG_FAULT}` 记录准入判定落在本地与回源的分布。
- **里程碑 2C 准出门禁**：本卡完成即标志 Flyway `V1` 核心表结构定型，解锁阶段二联合验收卡 [T-ACCESS-177](T-ACCESS-177.md)。

## 验收对照

- [x] `InterfaceAdmissionSnapshotResp.OperationCandidateEntry` 增加显式 `conditionKind`（`UNCONDITIONAL` / `MANAGED` / `INLINE` / `CONTEXT_DEFERRED`）、`inlineConditionHash` 与 `conditionExpression`（CEL 文本）；`AdmissionExecutor` / 快照组装器对任一公共或内联条件均不得输出 `UNCONDITIONAL`。
- [x] Gateway `InterfaceAdmissionMatcher` 切换至 `perm-common` 共享 CEL 求值器，严格按 `conditionKind` 分流，禁止以 `conditionId == null` 判定无条件放行；`MANAGED`/`INLINE` 且 `conditionExpression` 为空（`gatewayEvaluable = false`）时一律走 `FALLBACK` 回源；配置相同的表达式长度/AST 上限与编译缓存，补齐 `conditionId=null` 内联条件防误放行回归锁。
- [x] 前端条件管理页与授权页内联条件编辑在 T-ACCESS-175 的 CEL 文本框与实时校验之上落地最小 CEL 双模式编辑器：基础模式提供日期/时间/星期/IP 白黑名单可视化表单并自动生成规范 CEL；高级模式保留变量提示输入框与后端实时语法、下推属性校验接口；移除已无页面引用的旧 JSON 规则编辑器（`ReConditionEditor`、`@/utils/condition-rules`）。
- [x] 里程碑 2C 端到端验证通过：全仓零旧 JSON 条件模型残留（后端解释器、`permission_condition.source` 与孤儿回收已随 T-ACCESS-175 清除，本卡清除前端旧规则编辑器）；`perm-common`/`gateway`/`access-service`/`e2e` 相关测试与前端 `typecheck`/`lint:check`/`test`/`contracts:check`/`build` 全部通过。
- [x] 快照协议提版：`InterfaceAdmissionSnapshotResp.schemaVersion` 由 2 提升至 3，`CURRENT_SCHEMA_VERSION` 与契约总册的准入快照协议同步；网关按已知版本校验，既能读提版前的 v2 快照（先网关后 access-service 的升级顺序），又对未知版本按 `CONFIG_FAULT` / 503 阻断，并有回归锁。

## 非目标 / 遗留

- 不在本卡展开阶段三的 SAS OAuth2/OIDC 或 Gateway 两层路由/用户快照拆分（归阶段三）。
- 不在本卡展开阶段四的 `sys_menu.visibility_rules` 或 `GrantDialog.vue` 拆解（归阶段四）。
- 规范化同构校验对「同运算符右侧分组」合法表达式的拒绝不在本卡修复：随 [T-ACCESS-179](T-ACCESS-179.md) 落地（[Q-103](../pending-problems.md#q-103) 已收敛）。
- 阶段二联合回归由 [T-ACCESS-177](T-ACCESS-177.md) 承接。

## 完成记录

- **快照协议 `schemaVersion = 3`**：`OperationCandidateEntry` 增 `conditionKind`、`conditionExpression`（网关不消费的 `inlineConditionHash` 不在线格式冗余下发），快照顶层单源携带 `conditionTimeZone`，`conditionRules` 字段随协议删除；`CURRENT_SCHEMA_VERSION = 3`、`TRANSITIONAL_SCHEMA_VERSION = 2`，`isKnownSchemaVersion` 给出网关能识别的版本集。回归锁：`SnapshotDecodeBudgetTest`（带旧字段、缺 `conditionTimeZone` 的 v2 快照仍能解码）。
- **装配器**：`InterfaceAdmissionSnapshotAssembler.projectCandidates` 消费准入执行器随候选给出的编译结果（`AdmissionCandidatesResult.conditions`，授权行 ID → 编译结果），不自编译、不读条件表；内联条件可下发时按规范化文本去重、不可下发时合为同要求同类别单条回源分支；`assemble` 注入 `access-service` 的 `ZoneId` 写入顶层 `conditionTimeZone`；`AdmissionExecutor.collectCandidates` 经 `PolicyEvaluator.compiledCondition` 取编译结果，`BatchConditionEvaluator` 增 `compiledRule` / `compiledInline`（公共条件须已预载，否则抛错）。回归锁：`InterfaceAdmissionSnapshotProjectionTest`、`InterfaceAdmissionPgIT`、`AdmissionStagesTest`、`BatchConditionEvaluatorTest`。
- **网关本地求值**：`InterfaceAdmissionMatcher` 改为 Spring 组件，由 `GatewayConditionConfiguration` 注入 `perm-common` 共享 `CelConditionRuntime`（不另设独立时区 Bean 与 YAML 配置）；`request.ip` 取网关自身观测的 `remoteAddr`，时间类变量按快照顶层单源下发的 `conditionTimeZone` 换算，v3 快照缺时区或非法时区按 `CONFIG_FAULT` / 503 阻断。回归锁：`InterfaceAdmissionMatcherTest`、`PermissionFilterTest.LocalConditionEvaluation`、`GatewayConditionConfigurationTest`、`PermissionFilterMetricsTest.LocalDecisionMetrics`。
- **跨服务验收**：`ExampleProtectedApiE2EIT.celConditionsAreEvaluatedByGatewayAndNonPushableFallBack` 经 Gateway 实调——公共条件绑定后由网关本地放行；同一条件改写为不含回环地址后本地拒绝（403，响应体不带在线判定的原因）；可下发的内联条件本地放行；引用主体变量的内联条件回源在线判定，覆盖放行与 `CONDITION_NOT_MET` 拒绝两种结论。每一步以管理端口的 `gateway.perm.local-decision` 计数增量确认结论来自本地判定还是回源。
- **前端**：共享组件 `ReCelConditionEditor`（`model.ts` 承载模式与草稿规则，值与完整性分离——未填完条件项不覆写宿主已有表达式、经 `isIncomplete()` 拦截提交，SFC 只做模板与宿主接线）；`@/utils/cel-basic-rules` 负责基础表单与表达式互转（严格公历校验、拒绝重复星期），生成文本与服务端规范化文本同形（前端 `cel-basic-rules.spec.ts` 与服务端 `CelConditionRuntimeCompileTest.frontendBasicModeShapesAreAlreadyNormalized` 两侧锁定）；`useExpressionCheck` 增 `gatewayEvaluable`；条件页表单与授权弹窗内联条件区接入新编辑器；`ReConditionEditor`、`@/utils/condition-rules` 及其 spec 删除。回归锁：`cel-basic-rules.spec.ts`、`ReCelConditionEditor/src/model.spec.ts`、`cel-condition-check.spec.ts`。
- **与卡面原验收的差异**：
  - 快照顶层新增 `conditionTimeZone` 单源下发部署级条件时区（网关不再独立配置 `access.condition.timezone`，消除两侧配置漂移）；候选线格式裁剪掉网关不消费的 `inlineConditionHash`（同要求同类别多条不可下发内联条件合并为一条回源占位）。
  - 网关兼容接收的旧版快照含 v1（验收只点名 v2），跨两跳升级（1→3）时旧快照仍可读；v1/v2 与 v3 统一要求无条件放行的候选类别为 `ALL` / `INSTANCE`。
  - 当前协议下 `UNCONDITIONAL` 的候选类别不是 `ALL` / `INSTANCE`（缺失或未知）时回源而不放行。
  - 高级模式沿用 T-ACCESS-175 的 `permission-condition/check-expression`，未新增校验接口，可下发属性取该接口响应的 `gatewayEvaluable`。
  - `tools/contracts/dto-fields.json` 未改：前端消费的 DTO 字段集不变（准入快照 DTO 不由前端消费），范围表的「更新 DTO 字段契约」落为核对无新增登记。
  - 基础模式的表单语义：日期范围含两端；时间范围含开始不含结束，开始晚于结束表示跨午夜；条件项之间用同一个逻辑连接，单个条件项时逻辑从文本上不可见；整点写法 `request.hour >= 9 && request.hour < 18` 解析时等价折算成时间范围。
  - 新增网关指标 `gateway.perm.local-decision{decision=ALLOW|FALLBACK|DENY|CONFIG_FAULT}`（卡面未列），跨服务验收与运维观测都用它区分本地判定与回源。
  - [引擎核心流程 §9](../design/engine/core-flows.md) 的步骤表与拒绝原因表仍是 `check-interface` 旧协议口径，随本卡按现行在线端点修正（卡面未列）。
- **文档回写**：[重构方案](../design/iam-architecture-refactoring-design.md#module-6-rule) §3.4、§7、§9.2、[契约总册](../design/access-service-api-contract.md#operation-admission-protocol) §25、[引擎实现](../design/engine/implementation.md)、[引擎核心流程](../design/engine/core-flows.md)、[网关设计](../design/services/gateway.md)、[部署手册](../ops/deployment.md)（升级与回滚口径、条件时区两端同值、本地判定观测）、[DTO 字段对账](../design/dto-field-coverage.md)、[条件页前端设计](../design/frontend/permission-condition.md)、[授权页前端设计](../design/frontend/permission-grant.md)、`CHANGELOG.md`；技能与规则同步（`permission-query-pipeline` 双副本、`permission-coding-standards`、`security-standards`）。

回归证据（2026-12-10，基线 `3c4350ade` 加未提交工作区）：

- `mvn clean install -DskipTests` 后 `mvn test -T 1C -Dtest.useLocalInfra=true`（收口形态：含 e2e 与 heavy，不带跳过开关）：BUILD SUCCESS，3426 项 0 失败 0 错误，其中 19 项被跳过（耗时 9 分 00 秒）——`ExampleBusinessFinalCheckE2EIT` 整类 19 项因所在 fork 的 Docker 探测失败被跳过（`disabledWithoutDocker is true and Docker is not available`），其余 3407 项通过。随后单独补跑 `mvn test -pl e2e -am -Dtest=ExampleBusinessFinalCheckE2EIT -Dsurefire.failIfNoSpecifiedTests=false -DskipTestcontainers=true -De2e.forkCount=1`：19 项 0 失败 0 跳过（耗时 4 分 17 秒）。合计 access-service 2716（单元测试 2076、容器测试 640，含 heavy 组）、common 143、gateway 202、example-service 176、e2e 42、perm-sdk 142（perm-common 93、registration starter 19、client starter 30）、sdk-host-probe 5。计数取自 surefire XML 的 `testcase` 条目，access-service 的单元/容器拆分与日志里两个 surefire execution 的汇总行一致；e2e 的 `BasicRoleGrantVerticalSliceE2EIT`、`ExampleBusinessFinalCheckE2EIT`、`ExampleProtectedApiE2EIT`、`E2eProcessSupportTest` 与 heavy 组（`InterfaceAdmissionHeavyPgIT`、`ResourcePublicationHeavyPgIT`）全部执行。全量运行前后工作区内容未变（对 `git status` 列出的文件逐个比对 SHA-256）；补跑 e2e 期间只改了 `CHANGELOG.md` 与看板两份文档，被测代码未动。
- 前端：`frontend/` 下 `pnpm typecheck`、`lint:check`、`contracts:check`、`test`、`build` 全部通过（退出码 0；测试 61 个文件 722 项，DTO 对账 53 组）。
- 回归锁强度（产品代码逐处变异后只跑对应测试类，前端变异只跑对应 spec，随即还原并逐字节核对；还原后的源码即上述全量回归与前端五道门的输入）：
  - 网关匹配器：所有版本都按旧版过渡口径解读时，`InterfaceAdmissionMatcherTest` 的 `inlineCondition_evaluatedLocally_whenPushable`、`managedCondition_evaluatedLocally_whenPushable`、`nullConditionId_neverTakenAsUnconditional` 失败；`conditionKind` 缺失或未知不再判配置故障时，同类的 `missingOrUnknownConditionKind_isConfigFault` 失败；可下发条件不在本地求值、一律回源时，`inlineCondition_evaluatedLocally_whenPushable` 与 `managedCondition_evaluatedLocally_whenPushable` 失败；求值失败改为回源时，`evaluationError_failsClosed`、`malformedIp_failsClosed`、`missingClientIp_failsClosed`、`unboundSubjectVariable_failsClosed` 失败；时间类变量固定按 UTC 换算时，`timeVariables_boundFromDecisionClockAndConditionZone` 失败；上下文子行候选不再强制回源时，`contextDeferred_fallsBack_notTreatedAsMain` 与 `contextDeferredCandidate_notTakenAsUnconditional_evenIfFlaggedEvaluable` 失败；网关拒收旧版快照时，`knownSchemaVersions_allAccepted`、`unconditionalBranch_allows`、`interpretation_followsSchemaVersion_notStrayConditionFields`、`publicCondition_fallsBack_regardlessOfEvaluableFlag` 失败；当前协议下重新引入「`conditionId` 为空即放行」时，`nullConditionId_neverTakenAsUnconditional` 与 `PermissionFilterTest` 的 `inlineConditionWithNullConditionId_isNotTakenAsUnconditional` 失败。
  - access-service：装配器不再看 `hasCondition` 标志时，`InterfaceAdmissionSnapshotProjectionTest` 的 `should_projectExplicitConditionIdentity_andNeverUnconditionalForConditionedRows` 失败；不看可下发属性、引用主体或资源变量的条件也下发文本时，同一用例与 `should_mergeInlineCandidatesByExpressionHash_withinRequirementAndCandidateKind` 失败；内联条件不按哈希细分归并时，`should_mergeInlineCandidatesByExpressionHash_withinRequirementAndCandidateKind` 失败；候选收集不再携带编译结果、或内联条件不再给出编译结果时，`AdmissionStagesTest` 的 `should_exposeCompiledConditionOfEachConditionedCandidate_whenCollectingCandidates` 失败；公共条件编译结果的读取不再要求先预载时，`BatchConditionEvaluatorTest` 的 `compiledRuleMustExposeCompiledConditionOfUsableRulesWithoutExtraIo` 失败。
  - 跨服务：网关不在本地求值可下发条件（退回 T-ACCESS-175 的回源行为）、或装配器下发引用主体变量的内联条件文本时，`ExampleProtectedApiE2EIT` 的 `celConditionsAreEvaluatedByGatewayAndNonPushableFallBack` 失败。
  - 前端：`cel-basic-rules.ts` 的变异除一处等价变异（IPv6 zone 段行被八位组正则兜住）外全部被 `cel-basic-rules.spec.ts` 杀死；`ReCelConditionEditor/src/model.ts` 的变异全部被 `model.spec.ts` 杀死。
- 组件级浏览器冒烟：用临时页面挂载真实的 `ReCelConditionEditor`（Element Plus 与全局样式同主应用），在内置浏览器里走通添加与删除条件项、类型切换、日期与时间手输回填、逻辑切换、星期勾选、网段录入（非法片段被拦截并提示）、标签删除、两种模式间的切换与草稿保留、宿主重置表达式后的回填、从高级模式切回基础模式时的回填（含整点写法折算）、高级模式的三种校验状态与变量说明弹层；临时页面验完即删，不入库。
- 未实测项：网关版本偏斜没有做真实的新旧版本混跑部署演练，依据是 `InterfaceAdmissionMatcherTest` 的版本号用例与「先网关后 access-service」的部署顺序约束；编辑器只做了上面的组件级冒烟，没有在条件页与授权弹窗的真实页面上联调，日期与时间选择器只验了手输路径（没有点日历面板），视觉布局没有确认（冒烟时内置浏览器不重绘，截图是旧帧）；条件时区两侧配置不同值的后果没有实测，依据是匹配器与条件领域服务读同一个配置键的实现。
