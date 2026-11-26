---
doc_type: task
id: T-PERM-125
title: 授权链操作定义按类型读取与 20008 退役
status: proposed
plan: docs/plans/architecture-boundary-remediation-plan.md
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
  status: pending
last_updated: 2026-11-26
---

## 背景

来源：[T-PERM-119](T-PERM-119.md) 核查（原报告 §三.7）。操作定义按资源类型隔离，不同类型使用相同的操作码是常态。当前授权计划预检、角色权限列表与保存后的响应组装、来源解释的目标解析都一次装载全租户的操作定义，其中预检与来源解释用其中的全部操作码区分「操作码不存在」（20005）与「操作码存在于其他类型」（20008）。按权威 DDL 的 `initialize_tenant_baseline`，新租户基线的操作定义是百行量级（每个预置资源类型 4 个操作，另有扩展操作），自定义类型每增加一个再加 4 行。

## 范围

| 位置 | 当前 | 目标 |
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
- 新建项的操作码在该类型下找不到时返回 20005，位置不变：在资源类型、资源实例解析之后，条件解析之前。其余校验顺序与错误码不变。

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

权威回写位置：[引擎实现](../../docs/design/engine/implementation.md)、[契约总册](../../docs/design/access-service-api-contract.md)、[核心流程](../../docs/design/engine/core-flows.md)、[能力包结构](../../docs/design/access-service-capability-structure.md)、[授权页设计](../../docs/design/frontend/permission-grant.md)。本卡只建卡未启动；启动与实施细节以本节为准，现有明确取舍按原范围消费，不重复要求用户决定。

## 验收对照

- [ ] 授权计划预检、角色权限列表与保存后的响应组装、来源解释的目标解析都只读取相关资源类型的操作定义，主代码不再调用全租户读取；全租户读取方法零调用方后删除。
- [ ] 上述入口遇到「操作码存在于其他资源类型」时返回 20005，20008 不再由任何入口返回；枚举常量、错误码契约测试、契约错误码索引、前端常量与提示同步清理。
- [ ] 预检的类型集合覆盖新建项、被更新行、被删除行与级联子权限；只含更新或删除的计划、带级联删除的计划均有回归锁。
- [ ] 「码存在于其他类型返回 20005」的用例在旧实现下失败；其余校验顺序与错误码不变，access-service 单测轨道与相关容器测试通过。
- [ ] 契约 §11.4、§12.3.1、错误码索引与设计文档改写为目标口径，CHANGELOG 记录不兼容变更。

## 非目标 / 遗留

- 不拆分 `PermissionGrantPlanDomainServiceImpl.prepare`：T-PERM-119 核查后用户确认先不拆，后续再考虑（[Q-065](../pending-problems.md#q-065)）。
- 委托校验（`PermissionGrantDomainServiceImpl.checkCanGrant`）与自动授权物化已经按类型读取，不改。
- 授权页设计对契约总册的旧章节编号由 [T-FE-084](T-FE-084.md) 统一订正；本卡只改 20008 相关表述。
- `AccessErrorCode` 中 20013、20014 等历史常量的去留不在本卡范围。

不自动启动本计划外暂缓事项。新发现缺陷或范围变化须先核实；有现有任务/问题载体则回链，无载体且暂不可执行才按治理登记。需要增加实现卡时从看板计数器取未占用编号，同步计划与 T-ACCESS-159 的依赖；不以本卡结论自动授权其他实施。
