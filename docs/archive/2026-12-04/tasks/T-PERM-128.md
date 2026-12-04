---
doc_type: task
id: T-PERM-128
title: org_type 表结构注释订正与等价判定合并
status: cancelled
plan: docs/archive/2026-12-04/architecture-boundary-remediation-plan.md
domain: access-service
design_refs:
  - docs/design/schema/access-service.sql
  - docs/design/default-org-tree-user-lifecycle.md
depends_on: []
acceptance:
  - "sys_org 的表结构注释与实际行为一致：org_type 取值 1=组织、2=岗位，只由组织写编排与开通初始化写入，其他取值只可能来自直接改库。"
  - "OrgOperationCodeMapper 只保留一个岗位判定方法，全部调用点改用它，判定行为不变；现有判定测试与组织写编排测试不变并通过。"
  - "岗位判定由参数化用例锁定取值集合：null、空串、1、2、ORG、POSITION 及其大小写变体、未知值；线格式解析的 null 降级与数值原样解析由既有用例继续覆盖。"
  - "无接口、DTO、实体字段与存储类型改动；access-service 单测轨道通过。"
design_writeback:
  required: true
  status: pending
last_updated: 2026-12-04
---

## 背景

来源：[T-PERM-117](T-PERM-117.md) 核查，2026-11-30 用户确认「类型不动，订正注释」。

`sys_org.org_type` 的表结构注释写「组织类型标签（字典管理），仅分类用」，表头注释写「org_type 仅标签」。全仓没有这个字段的字典；取值 `"2"` 在投影与操作码分派上有硬含义（岗位）。

`OrgOperationCodeMapper` 里有两个行为相同的岗位判定：`isPositionOrg` 与 `isPositionOrgType`。前者有单测，调用点在组织写编排、组织查询与成员关系写入；后者没有单测，调用点在本地投影与用户查询。后者的 Javadoc 自称是「全仓该判定的唯一入口」，与事实不符。

## 范围

| 位置 | 实施前 | 目标 |
|---|---|---|
| `docs/design/schema/access-service.sql` 的 `sys_org` 表头注释与列注释 | 「字典管理，仅分类用」 | 与[主体生命周期设计 §4.1](../../../../docs/design/default-org-tree-user-lifecycle.md) 的 org_type 口径一致 |
| `OrgOperationCodeMapper` | 两个等价的岗位判定 | 保留 `isPositionOrg`，删除 `isPositionOrgType`，迁移其调用点 |
| `OrgOperationCodeMapperTest` | 岗位判定只覆盖 null、`"1"`、`"ORG"`、`"2"`、`"POSITION"` | 岗位判定改为参数化用例，补空串、大小写变体、其他数值串、未知值；线格式解析沿用既有用例 |

## 当前口径

2026-12-04 用户确认取消本卡并随[原计划](../architecture-boundary-remediation-plan.md)归档：已采纳的[重构方案 §4.2](../../../design/iam-architecture-refactoring-design.md#module-3-subject-org-role)将 `sys_org.org_type` 直接收紧为 `SMALLINT NOT NULL CHECK (org_type IN (1, 2))` 并淘汰字符串等价判定逻辑，与本卡「保持 `VARCHAR(32)` 仅订正注释」的前提直接冲突。编号冻结，不再执行。

---

原待审阅口径（历史保留）：

- **注释文本**：表头注释去掉「org_type 仅标签」；列注释改为「组织类型：1=组织，2=岗位；仅由组织写编排与开通初始化写入，其他取值只可能来自直接改库，读取按兼容规则处理」。`docs/ops` 下没有携带 `sys_org` 的迁移脚本，迁移快照比对的用例不含该表，注释变更只落权威 DDL。
- **合并方向**：保留 `isPositionOrg`。它的判定是「取值是 `"2"` 或 `"POSITION"`（不分大小写）」，其余一律不是岗位；把「唯一入口」的说明移到它的 Javadoc 上。删除 `isPositionOrgType`，迁移 `LocalProjectionDomainServiceImpl`、`UserAppServiceImpl`、`UserWriteAppServiceImpl` 的调用。
- **不动的判定**：`OrgWriteAppServiceImpl.isRegularOrgType` 回答的是「能否作为父节点」。它对未知取值（如 `"3"`）返回否，与岗位判定不是同一个命题；若改写成「不是岗位」，未知取值会变成可作父节点，属于行为变化。读取侧其余读面的规则（线格式解析、开通校验、按类型筛选）见[主体生命周期设计 §4.1](../../../../docs/design/default-org-tree-user-lifecycle.md)，彼此不等价，本卡不合并、不改写其中任何一个。
- 测试：`OrgOperationCodeMapperTest` 的岗位判定改为参数化用例，覆盖上列取值集合；线格式解析的 null 降级与数值原样解析由该测试类既有的 `parseWireOrgType` 用例继续覆盖，不以岗位判定的布尔用例代替。新增用例在合并前后都通过，作用是冻结岗位判定的取值集合，不是修复锁；合并本身由现有调用点测试守护。
- 无接口、DTO、实体字段与存储类型改动；列保持 `VARCHAR(32)` 可空。

权威回写位置：[表结构](../../../../docs/design/schema/access-service.sql)（注释）、[主体生命周期设计 §4.1](../../../../docs/design/default-org-tree-user-lifecycle.md)（该口径已由 T-PERM-117 写入，其中「表结构注释随 T-PERM-128 订正」在本卡完成时改为完成态）。本卡为待审阅的实施稿，卡内细节经用户确认后启动。

## 验收对照

- [ ] sys_org 的表结构注释与实际行为一致：org_type 取值 1=组织、2=岗位，只由组织写编排与开通初始化写入，其他取值只可能来自直接改库。
- [ ] OrgOperationCodeMapper 只保留一个岗位判定方法，全部调用点改用它，判定行为不变；现有判定测试与组织写编排测试不变并通过。
- [ ] 岗位判定由参数化用例锁定取值集合：null、空串、1、2、ORG、POSITION 及其大小写变体、未知值；线格式解析的 null 降级与数值原样解析由既有用例继续覆盖。
- [ ] 无接口、DTO、实体字段与存储类型改动；access-service 单测轨道通过。

## 非目标 / 遗留

- 不把列改成 `SMALLINT` 加 CHECK，不迁移数据（T-PERM-117 拍板）。
- 不处理 `OrgAppServiceImpl` 按 orgType 筛选时的字符串精确比较：它只影响直接改库产生的取值。

不自动启动本计划外暂缓事项。新发现缺陷或范围变化须先核实；有现有任务/问题载体则回链，无载体且暂不可执行才按治理登记。需要增加实现卡时从看板计数器取未占用编号，同步计划与 T-ACCESS-159 的依赖；不以本卡结论自动授权其他实施。
