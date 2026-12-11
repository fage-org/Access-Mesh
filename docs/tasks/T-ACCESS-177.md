---
doc_type: task
id: T-ACCESS-177
title: 阶段二联合回归验收、零残留核查与权威基线回写
status: done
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
  - docs/design/architecture.md
  - docs/design/permission-center-v3.5-design.md
  - docs/design/access-service-rebuild-runbook.md
  - docs/design/frontend/biz-domain.md
  - docs/design/frontend/permission-grant.md
  - docs/design/frontend/permission-condition.md
  - docs/design/frontend/resource-dependency.md
  - docs/design/frontend/role-manage.md
  - docs/design/frontend/type-definition.md
  - docs/design/frontend/resource-operation.md
  - docs/design/iam-task-closure.md
  - docs/design/org-user-permission-contract.md
  - docs/ops/runbook-full-sync.md
depends_on:
  - T-ACCESS-169
  - T-ACCESS-170
  - T-ACCESS-171
  - T-ACCESS-172
  - T-ACCESS-173
  - T-ACCESS-174
  - T-ACCESS-175
  - T-ACCESS-176
  - T-ACCESS-179
acceptance:
  - "全仓零残留扫描通过：全库零物理外键；源码、配置、DDL、前端与测试中无 `domain_config`、`sys_org.path`、`GROUP_ROLE`、菜单 `resource_entity` 投影、`binaryBit`/`grantedBits`/`inheritMask`、旧 `QueryExecutionEngine` 混批壳、旧 JSON 条件解释器与 `permission_condition.source`/孤儿回收的活引用。"
  - "阶段二关键准出行为联检均有实跑通过证据：结构化类型与 `resource_type_relation`/`biz_domain_resource_type`、`ProjectionCleanupDomainService`/`ResourceDeletionDomainService`、`role_grant_version` 乐观锁与全改权递增、操作 DAG 传递覆盖与三执行器引擎、`preview-grant-plan` 有效操作/来源链、Google CEL 公共与内联条件及 Gateway 显式 `conditionKind` 协议。"
  - "确认本机 9100 端口空闲后，根目录执行 `mvn clean install -DskipTests` 与完整回归 `mvn test -T 1C`（不带 `-DskipE2E` 与 `-DskipHeavyIT`，整文件落盘），全模块测试、容器组与 E2E 全部 0 失败 0 跳过；前端执行 `pnpm typecheck`、`pnpm lint:check`、`pnpm test`、`pnpm contracts:check`、`pnpm build` 全通过。"
  - "阶段二受影响的权威设计文档、契约总册、技能双副本（`permission-query-pipeline`、`accessmesh-patterns`）、`.claude/rules/permission-coding-standards.md`、`AGENTS.md` 与 `docs/tasks/README.md` 完成回写与本地双轨核对，无悬空链接与轮次词残留。"
  - "操作覆盖传播跨服务 E2E 通过（T-ACCESS-174 移交）：仅持覆盖方授权的主体，经 `operation-permission/implication/add` 新增蕴含边后，对被覆盖操作的鉴权由拒绝变为放行；经 `implication/remove` 移除后恢复拒绝。"
design_writeback:
  required: true
  status: done
last_updated: 2026-12-11
---

## 背景

[重构分阶段计划](../plans/iam-architecture-refactoring-plan.md)阶段二包含三个端到端可独立构建并回归的子里程碑（2A：[T-ACCESS-169](T-ACCESS-169.md)~[T-ACCESS-171](T-ACCESS-171.md)；2B：[T-ACCESS-172](T-ACCESS-172.md)~[T-ACCESS-174](T-ACCESS-174.md)；2C：[T-ACCESS-175](T-ACCESS-175.md)~[T-ACCESS-176](T-ACCESS-176.md)）。本卡在三个子里程碑全部完成后，统一执行跨服务零残留扫描、完整 12 模块回归（含容器 heavy 组与跨服务 E2E）、前端五项门禁及阶段二全部受影响权威文档/规范/技能回写核对，确认 Flyway `V1` 核心表结构定型。阶段二的最终全量回归与准出条件由 [T-ACCESS-178](T-ACCESS-178.md) 承接：该卡 `done` 即解锁阶段三（SAS OAuth2/OIDC、网关非对称签名与两层快照、SDK 解耦）拆卡与启动。

## 范围

- **全仓零残留扫描**：覆盖 `common`、`access-service`、`gateway`、`perm-sdk`、`example-service`、`frontend`、`e2e`、`tools` 与 `docs/design/`，核查阶段二全部退役模型、旧列、位掩码、混批引擎壳与旧 JSON 条件解释器零活引用。
- **阶段二准出联检**：核实里程碑 2A、2B、2C 全部核心行为、并发锁序、乐观锁版本冲突、DAG 传递覆盖与网关 CEL 显式条件身份的端到端实跑证据。
- **操作覆盖传播跨服务用例（T-ACCESS-174 移交）**：补一条跨服务 E2E——仅持覆盖方授权的主体，经 `operation-permission/implication/add` 新增蕴含边后，对被覆盖操作的鉴权由拒绝变为放行；经 `implication/remove` 移除后恢复拒绝。
- **全量回归与前端门禁**：执行 `mvn clean install -DskipTests`、`mvn test -T 1C`（整文件落盘，不带 `-DskipE2E` 与 `-DskipHeavyIT`）以及前端 `typecheck`/`lint:check`/`test`/`contracts:check`/`build`。
- **本地双轨核对与基线回写**：确认 [T-ACCESS-169](T-ACCESS-169.md) ~ [T-ACCESS-176](T-ACCESS-176.md) 与里程碑内的后续修正卡 [T-ACCESS-179](T-ACCESS-179.md) 的 `design_writeback` 全部 `done`（[T-ACCESS-178](T-ACCESS-178.md) 的回写与阶段二最终全量回归由该卡自行承接），完成阶段二受影响权威设计、契约、规则、双副本技能与看板/计划状态刷新。

## 当前口径

- 严格遵守仓库测试运行纪律：全量回归前先停本机 9100 dev 服务，测试期间不修改源码，命令输出整文件落盘后再解析，不得携带 `-DskipE2E` 或 `-DskipHeavyIT`。
- 发现失败先隔离复跑定性，属阶段二引入的问题直接在对应边界修复并补回归锁，不以「历史抖动」豁免新回归。
- 本卡仅执行本地代码/文档双轨核对，不自动触发外部 AI 评审。
- 本卡不依赖 [T-ACCESS-178](T-ACCESS-178.md)：该卡落地后自行执行阶段二最终全量回归，其 `done` 即标志阶段二达成准出条件，解锁阶段三（SAS OAuth2/OIDC、网关非对称签名与两层快照、SDK 解耦）拆卡与启动。

## 验收对照

- [x] 全仓零残留扫描通过：全库零物理外键；源码、配置、DDL、前端与测试中无 `domain_config`、`sys_org.path`、`GROUP_ROLE`、菜单 `resource_entity` 投影、`binaryBit`/`grantedBits`/`inheritMask`、旧 `QueryExecutionEngine` 混批壳、旧 JSON 条件解释器与 `permission_condition.source`/孤儿回收的活引用。
- [x] 阶段二关键准出行为联检均有实跑通过证据：结构化类型与 `resource_type_relation`/`biz_domain_resource_type`、`ProjectionCleanupDomainService`/`ResourceDeletionDomainService`、`role_grant_version` 乐观锁与全改权递增、操作 DAG 传递覆盖与三执行器引擎、`preview-grant-plan` 有效操作/来源链、Google CEL 公共与内联条件及 Gateway 显式 `conditionKind` 协议。
- [x] 确认本机 9100 端口空闲后，根目录执行 `mvn clean install -DskipTests` 与完整回归 `mvn test -T 1C`（不带 `-DskipE2E` 与 `-DskipHeavyIT`，整文件落盘），全模块测试、容器组与 E2E 全部 0 失败 0 跳过；前端执行 `pnpm typecheck`、`pnpm lint:check`、`pnpm test`、`pnpm contracts:check`、`pnpm build` 全通过。
- [x] 阶段二受影响的权威设计文档、契约总册、技能双副本（`permission-query-pipeline`、`accessmesh-patterns`）、`.claude/rules/permission-coding-standards.md`、`AGENTS.md` 与 `docs/tasks/README.md` 完成回写与本地双轨核对，无悬空链接与轮次词残留。
- [x] 操作覆盖传播跨服务 E2E 通过（T-ACCESS-174 移交）：仅持覆盖方授权的主体，经 `operation-permission/implication/add` 新增蕴含边后，对被覆盖操作的鉴权由拒绝变为放行；经 `implication/remove` 移除后恢复拒绝。

## 非目标 / 遗留

- 不提前展开阶段三的 SAS OAuth2/OIDC、网关非对称签名或两层快照改造。
- 不归档[重构分阶段计划](../plans/iam-architecture-refactoring-plan.md)（须待阶段一至阶段五全部完成后统一归档）。
- `V1__init_schema.sql` 的 `initialize_tenant_baseline` 里 SYSTEM_CONFIG 种子行的注释仍含「域配置」字样。`V1` 核心表结构已在 T-ACCESS-176 定型，不为改一行注释触发 Flyway checksum 变化；该注释只描述门禁用途，不影响行为。
- gateway 的 `PermissionFilterTest` 有跨用例串扰，本卡不改 gateway 模块。`deniedRequestIsLoggedLocallyWithoutCallingDownstreamAndReturns403` 临时把 `PermissionFilter` logger 调到 WARN，并断言捕获到的日志恰好一条。装载单飞缓存（`InterfaceSnapshotLoadRegistry` 的 `cache()`）不随订阅方的超时取消，短期限配 1 秒 `delayElement` 装载器的用例（`PermissionFilterMetricsTest`、`SnapshotLoadDeadline`）在用例结束后仍会收到晚到的装载结果，并触发 `PermissionFilter` 的「exceeded full-chain deadline」告警。各次回归日志的 gateway 段里，这个 logger 的 WARN 只出现在上述捕获窗口内，晚到告警平时不可见，恰好落进窗口时用例失败。完整回归在模块并行的高负载下出现过一次：紧邻之前执行的 `PermissionFilterMetricsTest` 比平时多耗时约 0.2 秒，它的晚到结果落进该用例的捕获窗口（按执行顺序与耗时推断，未单独复现）；隔离复跑与重跑完整回归均通过。

## 完成记录

- **操作覆盖传播跨服务用例**：`BasicRoleGrantVerticalSliceE2EIT` 在固定 8 步之后追加三步，原顺序不变。角色只持类型级手工授权 `ORG:MANAGE_MEMBER`：第 10 步先将目标接口 `/api/access/role/my-info` 的准入要求经 `resource-api-mapping/update` 改为 `ORG:MANAGE_MEMBER` 验证 403 → 200（证明 Gateway 已加载新授权），再改为被覆盖操作 `ORG:VIEW_POSITION` 验证 200 → 403（证明新快照下加边前真实拒绝，消除与第 8 步 403 的不可观测区间）；第 11 步经 `operation-permission/implication/add` 新增 `MANAGE_MEMBER → VIEW_POSITION` 后，自加边响应起 30 秒内放行；第 12 步经 `implication/remove` 移除后 30 秒内恢复 403。加边前后各核一次角色的授权行恰好一条（`role-resource-permission/list`），放行只能来自操作蕴含闭包。等待期只容忍过渡状态（陈旧快照的旧结论、失效竞争回源的瞬时 503），出现被证性质的反面状态立即失败。
- **覆盖方的取值依据**：bootstrap 固定图里租户首管理员可转授的操作只有 `USER:VIEW`、`SERVICE:MANAGE`、`SERVICE:MANAGE_API_MAPPING`、`ORG:MANAGE_MEMBER`，ORG 类型上只有 `ORG:MANAGE_MEMBER`；种子蕴含边只有写类操作 → `VIEW`，`MANAGE_MEMBER` 不覆盖 `VIEW_POSITION`。
- **零残留扫描**：主扫描覆盖阶段二全部退役标识符（物理外键、`domain_config`、`sys_org.path`、`GROUP_ROLE`、菜单 `resource_entity` 投影、位掩码列与字段、混批引擎壳、旧 JSON 条件解释器、`permission_condition.source` 与孤儿回收、SUB_PERM 通配、前端来源链复刻、INLINE 假模板行），以 `docs/archive` 做阳性对照；补充扫描覆盖中文表述与英文同义写法（域配置、操作位、菜单资源投影、`extra` 安全键、旧版快照过渡口径等）；收尾用 `git grep` 扫全部已跟踪文件，含 `.claude` 与 `.agents`；自动分拣的退役标注按窄口径认定（「已随 T-xxx 落地/收口」是完成标记，不计入退役标注），并按「系统设置在 `extra` 里」「操作位带 (位值,掩码)」等中文写法补扫。剩余命中逐条归类：退役说明、「字段不得再现」的反向回归锁、历史件与冻结基线表，以及同名但语义现行的标识符（查询 DTO `MenuProjection`、缓存目录码 `perm:condition-rules`、授权页承载后端生效集合的 `sourceChain`、特征化用例类名 `TargetModeClosurePgIT`）。
- **残留清理**（表述、注释与提示文案，行为不变）：
  - 活文档里 `domain_config`/`domain-config` 与 `DOMAIN_ONLY` 的现在时表述改 `biz_domain.classification_declared` + `biz_domain_resource_type` 口径；`type_definition.extra` 安全键改结构化列；条件实例投影去 `source=MANAGED` 限定；授权行内联条件不再有孤儿回收；资源依赖页设计的位运算字段改操作码；`frontend/biz-domain.md` 按 T-ACCESS-169 落地后的单表加域分类实现重写；`frontend/type-definition.md` 按 T-ACCESS-169、T-ACCESS-172 落地后的实现回写（系统设置是请求顶层字段、编辑态 `extraClear` 真清空、联动预置为无位值的操作行——T-ACCESS-169 卡移交的回写项；§1 的 typeKey 分组说明对齐现行表注释、系统预置项按钮口径改为系统预置 `resource_type` 开放编辑），`frontend/resource-operation.md` 对类型表单分工与联动预置的两条同步；授权页设计 §12 决策 16、角色管理页 §2 布局注记与引擎实现 §4.2 预检阶段顺序的墓碑判定改现行表述；`iam-task-closure.md` 的 U003 目录过滤口径改蕴含边覆盖措辞。
  - 整体架构文档的 `sys_org` 字段表去掉已随 T-ACCESS-170 删除的 `path` 列，`org_type` 行改回两值约束，`parent_id` 行的根节点表述对齐列注释；授权页设计去掉已取消的通配 `ALLOW_ALL`；工程规范的提交信息示例去掉已退役的分组角色；契约总册的资源列举与 `query-resources` 说明去掉域配置与菜单资源投影口径；引擎概念模型的 Resource 行与建模指引去掉「菜单建模为 `resource_entity`」；能力结构的 menu 能力包说明与 `JsonValidationUtils` 归位行改现行消费面；自动授权设计的边界段去掉「菜单可见性走既有投影」；重建手册的核验步骤去掉「MENU 资源行正常生成」；example 演示文档的停止条件改域分类口径；契约总册 §19.1、§19.4、§19.5，整体架构 §3.4，默认组织树设计 §5.5 与组织与用户权限契约里的「user/org/menu 能力写编排」改为不含菜单（菜单不做资源投影，T-ACCESS-170）。
  - 主代码与测试注释里「继承 VIEW 位」「位覆盖」「MANAGE 位」「操作位种子」改蕴含边覆盖口径；`LocalProjectionOwner` 的类 Javadoc 改为写入方不含菜单、MENU 种子声明只作类型级保护；业务域删除保护的 Javadoc 改「存在有效资源类型归类时拒删」；`SYSTEM_CONFIG` 的说明去掉域配置；授权事实门面接口 Javadoc 的同事务可见性举例去掉条件引用归零回收；基线用例的展示名同步；清空协议用例与所有者迁移用例的注释、展示名改 `extraClear` 真清空与顶层所有者字段的现行口径。
  - 前端条件、冲突规则、授权页与用户页的注释；类型表单的所有者变更提示改「补齐全部操作首授行」；`extra-system-settings.ts` 的头注释改只剩服务表单使用。
- **契约总册 §18.6 的一条规则按代码改写**：原文「主操作和范围操作不同名时应通过域配置声明映射规则，未配置时默认只做同名操作匹配」不成立。`ScopeAndResourceExecutor.project` 只按 `(resourceTypeCode, operationCode)` 匹配经主资源上下文过滤后保留的授权行，不比较主操作与范围操作是否同名，也不存在映射配置；`QuerySemanticsBaselinePgIT` 的范围四态用例里，主操作为 VIEW 时范围操作 UPDATE 仍由直接授权行给出 INSTANCE。
- **技能与规则**：
  - `accessmesh-patterns`（双副本同步）：DomainService 复用表里「用户有效角色解析 → `SubjectDomainService.resolveEffectiveRoles()`」改为写守卫用的原始持有入口。T-ACCESS-173 起判定面的角色解析只经共享内核 `SubjectResolver`，`resolveEffectiveRoles` 的生产调用方只剩内核，业务代码直调会被 `QueryBoundaryArchitectureTest` 的缓存入口锁拒绝。
  - `testing-standards`：行为测试示例里的 `batchResolveEffectiveRoles`（已不存在）改 `batchResolveRawHoldings`；「测试私有实现细节」反例补「仅作反例；生产代码仅限 `engine.kernel` 调用」注记。
  - `project-rules` §8.4：必须复用表与复用案例改为现行调用链——`PermissionGrantAppServiceImpl` 对 `SubjectDomainService` 只调 `selectValidRoleById`，`PermissionViewAppServiceImpl` 经 `ScopeAndResourceExecutor.listAccessibleResources` 与 `QueryGate`；扩展性要求的缓存示例补「仅限 `engine.kernel` 调用」限定。
  - 核对无改动：`permission-query-pipeline` 双副本已是共享内核加三执行器、CEL 与显式条件身份口径；`permission-coding-standards` 引用的 Service/Mapper 方法全部存在；`AGENTS.md` 无阶段二退役表述。
- **文档回写**：[契约总册](../design/access-service-api-contract.md) §1.2、§5、§12.1、§15.2、§18.5、§18.6、§19.1、§21.2；[服务架构](../design/access-service-architecture.md)；[能力结构](../design/access-service-capability-structure.md)；[整体架构](../design/architecture.md)；[引擎概念模型](../design/engine/overview.md)、[核心流程](../design/engine/core-flows.md)、[引擎实现](../design/engine/implementation.md)；[自动授权设计](../design/dependency-auto-grant.md)；[默认组织树设计](../design/default-org-tree-user-lifecycle.md)；[重构方案](../design/iam-architecture-refactoring-design.md)；[工程规范](../design/project-rules.md)；[v3.5 设计](../design/permission-center-v3.5-design.md)；[重建手册](../design/access-service-rebuild-runbook.md)；[全量同步运维手册](../ops/runbook-full-sync.md)；[业务域页设计](../design/frontend/biz-domain.md)、[授权页设计](../design/frontend/permission-grant.md)、[条件页设计](../design/frontend/permission-condition.md)、[资源依赖页设计](../design/frontend/resource-dependency.md)、[角色管理页设计](../design/frontend/role-manage.md)、[类型定义页设计](../design/frontend/type-definition.md)、[资源与操作定义页设计](../design/frontend/resource-operation.md)；[任务闭环方案](../design/iam-task-closure.md)；[组织与用户权限契约](../design/org-user-permission-contract.md)；`example-service/examples/permission-demo.md`。
- **与卡面原验收的差异**：
  - 用例追加在既有 E2E 类内，不新建类：避免多起一套 access-service/Gateway 子进程栈与 `e2e.forkCount` 调整（先例：T-ACCESS-176 在 `ExampleProtectedApiE2EIT` 内追加用例）。
  - 零残留扫描发现的活引用不在源码、DDL 与测试的标识符上，而在活文档的现在时表述、主代码与测试注释、界面提示文案，以及技能与规则里的示例调用链，随本卡一并清理。`V1__init_schema.sql` 保持与 `T-ACCESS-176` 定型基线一致，不因函数体内注释改动触发 Flyway checksum 变化。
  - 全量回归命令带 `-Dtest.useLocalInfra=true -De2e.forkCount=1`（都不是跳过开关）：前者让 access-service/example-service 容器组走本机常驻测试 PG/Redis，后者让三个 E2E 类单 fork 串行，避免多 fork 下单个 fork 的 Docker 探测失败造成整类跳过。
  - 卡面依赖调整：`depends_on` 去掉 T-ACCESS-178。阶段二的最终全量回归与准出条件移至该卡——本卡的全量回归时点是 T-ACCESS-178 落地之前的工作区，该卡落地后由它重新执行并覆盖本卡的改动。
- **阶段二准出行为联检**（下列测试类在本轮回归里均有实跑报告，0 失败 0 跳过）：
  - 结构化类型与关系表：`BizDomainClassificationPgIT`、`ResourceAssociationDomainPgIT`、`ResourceAssociationAuthorizationPgIT`、`TypeDefinitionProjectionPgIT`、`TypeDefinitionAppServiceImplTest`、`AccessServiceSchemaPostgresTest`（全库零物理外键、退役表与列不得再现）。
  - 统一投影清理与统一资源删除：`ProjectionCleanupPgIT`、`ProjectionCleanupDomainServiceImplTest`、`ResourceDeletionDomainServiceImplTest`、`ResourceSoftDeleteBoundaryTest`、`ServiceConfigCascadePgIT`。
  - 授权乐观锁版本：`RoleGrantVersionPgIT`、`RoleGrantVersionDomainServiceImplTest`、`AutoGrantMaterializationPgIT`。
  - 操作蕴含 DAG 与三执行器：`OperationImplicationDomainServiceImplTest`、`OperationCatalogTest`、`OperationPermissionFreshnessPgIT`、`GoldenFixturePgIT`、`QuerySemanticsBaselinePgIT`、`MutexSemanticsCharacterizationPgIT`、`ExecutorPgIT`、`QueryBoundaryArchitectureTest`、`BasicRoleGrantVerticalSliceE2EIT`。
  - 预览生效集合：`AutoGrantInsightPgIT`、`GoldenFixturePgIT`。
  - CEL 条件与 Gateway 显式条件身份：`CelConditionRuntimeCompileTest`、`CelConditionRuntimeEvaluateTest`、`ConditionProjectionAndInlineRowPgIT`、`InterfaceAdmissionSnapshotProjectionTest`、`InterfaceAdmissionPgIT`、`InterfaceAdmissionHeavyPgIT`、`InterfaceAdmissionMatcherTest`、`SnapshotDecodeBudgetTest`、`ExampleProtectedApiE2EIT`。
- **回写状态核对**：T-ACCESS-169 ~ T-ACCESS-176 与 T-ACCESS-179 的 `design_writeback` 均为 `done`。

回归证据（2026-12-11，基线 `4fa213bd0` 加本次提交的工作区，T-ACCESS-178 之前）：

- 本机 9100/8080/9300 端口空闲、Docker 引擎在线。根目录 `mvn clean install -DskipTests`：BUILD SUCCESS。随后 `mvn test -T 1C -Dtest.useLocalInfra=true -De2e.forkCount=1`（含 e2e 与 heavy，不带 `-DskipE2E` 与 `-DskipHeavyIT`，输出整文件保存后解析）：BUILD SUCCESS，12 个 reactor 模块全部 SUCCESS，3441 项 0 失败 0 错误 0 跳过。日志的 execution 汇总行合计与各模块 `TEST-*.xml` 的 testcase 条目合计一致（access-service 2718、common 143、perm-common 103、perm-registration-starter 19、perm-client-starter 30、gateway 202、example-service 176、sdk-host-probe 4、sdk-host-probe-log4j2 1、e2e 45）。回归前后工作区指纹一致（HEAD 与全部未提交文件的 SHA-256），回归期间无文件改动，回归之后只改写本段并补充「非目标 / 遗留」里 gateway 用例串扰一条。
- 同一工作区的第一次完整回归失败：gateway 模块 `PermissionFilterTest` 的 `deniedRequestIsLoggedLocallyWithoutCallingDownstreamAndReturns403` 断言捕获到的日志恰好一行，实际两行，多出的一行是「Admission snapshot load exceeded full-chain deadline」告警；gateway 202 项里 1 项失败，e2e 模块 SKIPPED，其余模块通过。隔离复跑 `mvn test -pl gateway -Dtest=PermissionFilterTest` 三次均通过（每次 18 项，含该用例），随后重跑完整回归得到上面的结果。gateway 模块相对基线无改动，原因见「非目标 / 遗留」。
- `BasicRoleGrantVerticalSliceE2EIT` 12 项全部通过，含操作覆盖传播三步。
- 前端：`frontend/` 下 `pnpm typecheck`、`lint:check`、`test`、`contracts:check`、`build` 全部通过（退出码 0；vitest 61 个文件 722 项），在最终工作区上执行。
- 未实测项：
  - 新 E2E 三步只在单 fork 串行形态下实跑，`e2e.forkCount=3` 并行形态下未单独验证。
