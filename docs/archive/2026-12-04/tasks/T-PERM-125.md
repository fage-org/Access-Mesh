---
doc_type: task
id: T-PERM-125
title: 授权链操作定义按类型读取与 20008 退役
status: done
plan: docs/archive/2026-12-04/architecture-boundary-remediation-plan.md
domain: access-service
design_refs:
  - docs/design/engine/implementation.md
  - docs/design/access-service-api-contract.md
  - docs/design/engine/core-flows.md
  - docs/design/access-service-capability-structure.md
  - docs/design/frontend/permission-grant.md
depends_on:
  - T-PERM-119
acceptance:
  - "授权计划预检、角色权限列表与保存后的响应组装、来源解释的目标解析都只读取相关资源类型的操作定义，主代码不再调用全租户读取；全租户读取方法零调用方后删除。"
  - "上述入口遇到「操作码存在于其他资源类型」时返回 20005，20008 不再由任何入口返回；枚举常量、错误码契约测试、契约错误码索引、前端常量与提示同步清理。"
  - "预检的类型集合覆盖新建项、被更新行、被删除行与级联子权限；只含更新或删除的计划、带级联删除的计划均有回归锁。"
  - "「码存在于其他类型返回 20005」的用例在旧实现下失败；其余校验顺序与错误码不变，access-service 单测轨道与相关容器测试通过。"
  - "契约 §11.4、§12.3.1、错误码索引与设计文档改写为目标口径，CHANGELOG 记录不兼容变更。"
design_writeback:
  required: true
  status: done
last_updated: 2026-11-28
---

## 背景

来源：[T-PERM-119](T-PERM-119.md) 核查（原报告 §三.7）。操作定义按资源类型隔离，不同类型使用相同的操作码是常态。实施前，授权计划预检、角色权限列表与保存后的响应组装、来源解释的目标解析都一次装载全租户的操作定义，其中预检与来源解释用其中的全部操作码区分「操作码不存在」（20005）与「操作码存在于其他类型」（20008）。按权威 DDL 的 `initialize_tenant_baseline`，新租户基线的操作定义是百行量级（每个预置资源类型 4 个操作，另有扩展操作），自定义类型每增加一个再加 4 行。

## 范围

| 位置 | 实施前 | 目标 |
|---|---|---|
| `PermissionGrantPlanDomainServiceImpl.prepare` | 一次装载全租户操作定义；新建项按其中的全部操作码区分 20005 与 20008 | 按类型集合读取：新建项的类型、被更新行的类型、被删除行的类型、级联子权限的类型；该类型下没有同码定义返回 20005 |
| `PermissionGrantAppServiceImpl.buildOperationIndex` | 一次装载全租户操作定义，再按角色权限行的类型过滤 | 按角色权限行的类型值集合读取 |
| `DependencyAppServiceImpl.resolveExplainTarget` | 一次装载全租户操作定义，区分 20005 与 20008 | 只读取目标类型的操作定义；没有同码定义返回 20005 |
| `OperationPermissionDomainService.selectAllOperationsByTenant` | 授权计划预检、响应组装与来源解释调用 | 零调用方后删除，类注释中「授权链路全租户口径」一句同步改写 |
| `AccessErrorCode.RESOURCE_TYPE_OPERATION_MISMATCH(20008)` | 授权计划预检与来源解释返回 | 零生产者后删除 |

## 当前口径

2026-11-26 用户确认：授权计划预检、角色权限列表与保存后的响应组装、来源解释的目标解析都改为按类型读取；取消 20008 的区分，统一返回 20005。「按类型读取、仅在未命中时补查以保留 20008」的方案不采用。

预检的读取范围与顺序：

- 类型集合是以下类型的并集：`creates` 键解析出的类型值，被更新行、被删除行与级联子权限的 `resource_type`（非空）。类型集合为空时不产生 SQL。
- 级联子权限的装载提前到操作定义读取之前。该查询只读，提前不改变任何返回结果。
- 被更新行按操作位反查操作码、被删除行与级联子权限生成审计键，使用同一份读取结果。操作定义缺失时的既有行为不变：被更新行拒绝 20036，删除审计键的操作码降级为 null。
- 新建项的操作码在该类型下找不到时返回 20005，判定位置不变：条件码存在性校验之后，构建新建行时逐项判定；新建项同时带无效操作码与不存在的条件码时返回 20006。其余校验顺序与错误码不变。

20008 退役的清扫面：

- `AccessErrorCode` 常量与 `ErrorCodeContractTest` 条目。
- 契约 §11.4 的「operationCode 适用性校验」与错误码枚举、§12.3.1 落地状态注记、错误码索引行。
- `core-flows.md` 第 6 节关键逻辑中的 20008，能力包结构文档收敛进度注记中的「保 20008/20005 区分」。
- 前端 `frontend/src/api/permission-grant.ts` 的 `GRANT_ERROR_CODE.RESOURCE_TYPE_OPERATION_MISMATCH` 与对应提示文案，授权页设计中的 20008 场景。
- `CHANGELOG.md` 记录不兼容变更。

测试：

- `PermissionGrantPlanDomainServiceImplTest`：`OperationApplicabilityValidation` 中期望 20008 的用例改为 20005；对全租户读取的模拟改为按类型读取的方法。新增回归锁：只含更新的计划能解析操作位，不被 20036 误拒；带级联删除的计划，审计键带操作码；按类型读取的入参包含新建项、被更新行、被删除行与级联子权限的类型。
- `PermissionGrantAppServiceImplTest`：对全租户读取的模拟改为按类型读取。
- `AutoGrantInsightPgIT`：目标操作码存在于其他类型时返回 20005 的真实 PG 用例。
- 红跑范围：期望 20005 的用例在旧实现下返回 20008。其余新增用例在旧实现下同样通过（旧实现读取全量），只作为收窄后的回归锁。

文档：契约与引擎实现 §4.2 改写为目标口径，去掉 T-PERM-119 留下的「当前实现（T-PERM-125 完成前）」说明。

权威回写位置：[引擎实现](../../../../docs/design/engine/implementation.md)、[契约总册](../../../../docs/design/access-service-api-contract.md)、[核心流程](../../../../docs/design/engine/core-flows.md)、[能力包结构](../../../../docs/design/access-service-capability-structure.md)、[授权页设计](../../../../docs/design/frontend/permission-grant.md)。本卡已于 2026-11-28 实施，实现与证据见完成记录。

## 验收对照

- [x] 授权计划预检、角色权限列表与保存后的响应组装、来源解释的目标解析都只读取相关资源类型的操作定义，主代码不再调用全租户读取；全租户读取方法零调用方后删除。
- [x] 上述入口遇到「操作码存在于其他资源类型」时返回 20005，20008 不再由任何入口返回；枚举常量、错误码契约测试、契约错误码索引、前端常量与提示同步清理。
- [x] 预检的类型集合覆盖新建项、被更新行、被删除行与级联子权限；只含更新或删除的计划、带级联删除的计划均有回归锁。
- [x] 「码存在于其他类型返回 20005」的用例在旧实现下失败；其余校验顺序与错误码不变，access-service 单测轨道与相关容器测试通过。
- [x] 契约 §11.4、§12.3.1、错误码索引与设计文档改写为目标口径，CHANGELOG 记录不兼容变更。

## 非目标 / 遗留

- 不拆分 `PermissionGrantPlanDomainServiceImpl.prepare`：T-PERM-119 核查后用户确认先不拆，后续再考虑（[Q-065](../../../pending-problems.md#q-065)）。
- 委托校验（`PermissionGrantDomainServiceImpl.checkCanGrant`）与自动授权物化已经按类型读取，不改。
- 授权页设计对契约总册的旧章节编号由 [T-FE-084](T-FE-084.md) 统一订正；本卡只改 20008 相关表述。T-FE-084 已于 2026-12-03 取消，订正转登记 [Q-091](../../../pending-problems.md#q-091)。
- `AccessErrorCode` 中 20013、20014 等历史常量的去留不在本卡范围。

不自动启动本计划外暂缓事项。新发现缺陷或范围变化须先核实；有现有任务/问题载体则回链，无载体且暂不可执行才按治理登记。需要增加实现卡时从看板计数器取未占用编号，同步计划与 T-ACCESS-159 的依赖；不以本卡结论自动授权其他实施。

## 完成记录

2026-11-28 完成。

实现：`PermissionGrantPlanDomainServiceImpl.prepare` 把级联子权限的装载提前到操作定义读取之前，读取的类型集合是新建项解析出的类型值与被更新行、被删除行、级联子权限的资源类型值的并集，经 `OperationPermissionDomainService.selectByTenantAndResourceTypes` 一次读取；新建项的适用性判定、被更新行按操作位反查操作码、删除审计键共用这一份结果。`PermissionGrantAppServiceImpl.buildOperationIndex` 按权限行的类型值集合读取，`DependencyAppServiceImpl.resolveExplainTarget` 只读取目标类型的操作定义。授权计划预检与来源解释遇到目标类型下没有同码定义时统一返回 20005。`OperationPermissionDomainService.selectAllOperationsByTenant` 与 `AccessErrorCode.RESOURCE_TYPE_OPERATION_MISMATCH(20008)` 删除，前端 `GRANT_ERROR_CODE` 与提示文案中的 20008 条目删除。

`ErrorCodeContractTest` 中 20008 属于归并前基线条目：基线行保留，枚举名登记进退役清单，继续锁定码值不被复用。

测试：

- `PermissionGrantPlanDomainServiceImplTest`：原期望 20008 的用例（主权限、嵌套子权限、挂父子权限）改为 20005；操作定义的桩改为按类型读取并精确匹配入参集合；只含更新或删除的计划，类型解析的桩改为按实际的空类型码集合严格匹配。新增 `OperationDefinitionReadScope`：新建项、被更新行、被删除行与级联子权限的类型互不相同时，读取入参包含全部类型，审计键带各自的类型码与操作码；没有行携带资源类型时以空集合调用读取。
- `PermissionGrantAppServiceImplTest`：操作定义的桩改为按权限行的类型值集合精确匹配。
- `AutoGrantInsightPgIT`：来源解释的目标操作码存在于其他类型、目标类型下没有同码定义时返回 20005。

断言有效性实证（2026-11-27，旧实现下运行）：`PermissionGrantPlanDomainServiceImplTest` 82 项中 3 项失败，均为改为 20005 的用例，报 `expected: <20005> but was: <20008>`；`AutoGrantInsightPgIT.shouldRejectExplainTargetResolutionFailures` 报同样的失败。

回归锁强度核查（2026-11-27）：临时去掉「被更新行、被删除行与级联子权限的类型并入读取集合」后，`PermissionGrantPlanDomainServiceImplTest` 84 项中 21 项失败，包含只含更新的计划、带级联删除的计划与多类型入参的回归锁。类型解析的桩加严之前，同一变异下只有多类型入参用例失败：其余用例的 `anySet()` 桩让读取集合里始终有类型值，掩盖了错误。核查后代码恢复，已确认无残留。

验证（2026-11-28）：

- `mvn test -pl access-service -am -Dtest='AutoGrantInsightPgIT,AutoGrantMaterializationPgIT,AuthorizationChangeInvalidationPgIT,ConditionProjectionDualTrackPgIT,ResourceAssociationAuthorizationPgIT' -Dsurefire.failIfNoSpecifiedTests=false` — 60 项 0 失败 0 错误 0 跳过（`AutoGrantInsightPgIT` 21、`AutoGrantMaterializationPgIT` 20、`AuthorizationChangeInvalidationPgIT` 3、`ResourceAssociationAuthorizationPgIT` 10、`ConditionProjectionDualTrackPgIT` 6）。
- `mvn test -pl access-service -am -DskipTestcontainers=true` — access-service 2018 项 0 失败 0 错误 0 跳过，BUILD SUCCESS。
- 前端（frontend 目录）`pnpm typecheck`、`pnpm lint`、`pnpm test`、`pnpm build` — 均通过；`pnpm test` 62 个文件 662 项通过；`pnpm lint` 运行后没有文件被改写。
- E2E 与 heavy 未运行，由 T-ACCESS-159 联合验收覆盖；e2e 源码没有 20005、20008 的断言。

本地双轨核对：代码轨核对三处读取的实参与 SQL（`selectByTenantAndResourceTypes` 与原全租户读取的过滤条件相同，只多类型过滤）、错误码先后（级联子权限的装载只读，提前不改变任何拒绝的先后；被更新行操作定义缺失仍为 20036，删除审计键的操作码仍降级为空）、锁与事务边界（`prepare` 的调用方未变）；回归锁强度见上述核查。文档轨核对契约总册 §11.4、§12.3.1 与错误码索引，引擎实现 §4.2 的阶段表与「操作定义读取」，核心流程、能力包结构、授权页设计与 CHANGELOG 表述一致；看板与计划的状态同步，关联卡（T-PERM-119、T-PERM-120、T-FE-084）的指向改为已实施；被删方法与错误码在主代码、测试桩、前端常量和活文档中没有现在时残留。已废弃的旧契约册 `permission-center/api-contract.md`（superseded）不作实现依据，未改。

**codex sol 外评（2026-11-28，gpt-6.1-sol + max，read-only，multi_agent 硬关）**：评审范围 `3a6a19296..52b7546b8`，P0、P1、P2、P3 均为零，过度设计可裁剪项无。存量观察一项经代码核实属实：本卡当前口径称新建项返回 20005 位于条件解析之前，实际 `prepare` 中条件码存在性校验先于 `creates` 循环，新建项同时带无效操作码与不存在的条件码时返回 20006。已订正本卡当前口径。类推核对引擎实现 §4.2 的阶段表：20004、20005 原列在「身份解析」行，实际在「构建新建行」的逐项循环内判定，靠前的 `creates` 项触发的 20041、20042 会先于靠后项的 20005；同批订正，并在「身份解析」行补上内联条件规则校验的 20031。
