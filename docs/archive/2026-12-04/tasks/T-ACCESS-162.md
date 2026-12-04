---
doc_type: task
id: T-ACCESS-162
title: 个人角色随用户创建的生命周期方案定稿
status: cancelled
plan: docs/archive/2026-12-04/personal-role-lifecycle-plan.md
domain: cross-service
design_refs:
  - docs/design/default-org-tree-user-lifecycle.md
  - docs/design/frontend/permission-grant.md
  - docs/design/access-service-api-contract.md
  - docs/design/schema/access-service.sql
depends_on: []
acceptance:
  - "定稿个人角色的适用主体、业务键与每用户一个的保证方式、创建与删除的触发点和事务边界，以及停用用户时的处理。"
  - "定稿已有用户的补建方式与已建环境的处理步骤。"
  - "定稿通用接口对个人角色的限制（创建、更新、删除、移动、分配给他人）；同步通道的拒绝以 T-PERM-124 的口径为准。"
  - "定稿个人角色的授权入口及其门禁；未确认项保持待定，不记为已定稿。"
  - "用户确认后的长期结论归 design_refs；实施拆为未占用实现卡并同步本计划、看板和依赖。"
  - "定稿阶段仅做必要只读核对；不改动生产代码、测试与数据。"
design_writeback:
  required: true
  status: pending
last_updated: 2026-12-04
---

## 背景

来源：[T-PERM-118](T-PERM-118.md) 的核查结论。`PERSONAL` 类型当前只保留类型码与类型种子：创建主体不自动创建个人角色，后端没有专属逻辑，没有每用户一个的约束。通用接口可以创建、更新、删除 PERSONAL 角色并把它分配给任意用户；用户详情的分配候选包含它；授权页的个人入口已移除（[授权页设计](../../../../docs/design/frontend/permission-grant.md) §1.1）。[表结构](../../../../docs/design/schema/access-service.sql)头注释保留了原设计意图「PERSONAL(3) 个人：平铺，每用户1个，独立」，`abstract_user` 表注释写明生命周期机制未实现。

建设方向已确认：创建用户时同事务创建对应的个人角色并绑定（2026-11-25 用户确认）。

## 范围

定稿个人角色的生命周期、通用接口限制与授权入口，提出实施拆卡建议。只覆盖 `PERSONAL`，不涉及功能角色与分组角色。

## 当前口径

2026-12-04 用户确认取消本卡并随[原计划](../personal-role-lifecycle-plan.md)归档：已采纳的[重构方案 §4.2](../../../design/iam-architecture-refactoring-design.md#module-3-subject-org-role)明确冻结未定稿的 `PERSONAL` 手工创建入口，待未来明确定义生命周期时再另行立项，本计划不再推进。编号冻结，不再执行。

---

原口径（历史保留）：

方向已确认，方案未定稿。实施前 `PERSONAL` 维持现状，各入口支持面以[契约总册 §10.6](../../../../docs/design/access-service-api-contract.md#contract-section-10-6) 为准。本卡只做方案定稿，不改动生产代码、测试与数据；实施由用户确认后另行登记实现卡。

待定项：

- **适用主体**：管理员在管理台新建张三时为张三建个人角色。外部系统同步进来的主体（如 `REPORT_JOB/rjob-01`）是否也建。
- **已有用户的补建**：库中现有用户（含 `bootstrap-admin`）创建时没有生成个人角色。补建方式在重建库、一条补建语句、用户首次被打开时补建之间选择，并定已建环境的执行步骤。
- **「个人」的限制**：手工创建、改名、删除、移动与分配给他人的操作是否一律拒绝。不拒绝的话，张三的个人角色可以分给李四，「每人一个」失去意义。
- **授权入口**：是否恢复授权页的个人入口（选用户后给其个人角色配权限）及其门禁。不恢复则个人角色在界面上无法配权限。
- **删除与停用**：删除用户时个人角色是否随之删除；停用用户时个人角色是否一起失效。

权威回写位置：[组织与用户生命周期](../../../../docs/design/default-org-tree-user-lifecycle.md)、[授权页设计](../../../../docs/design/frontend/permission-grant.md)、契约总册 §10.6、[表结构](../../../../docs/design/schema/access-service.sql)。

## 验收对照

- [ ] 定稿个人角色的适用主体、业务键与每用户一个的保证方式、创建与删除的触发点和事务边界，以及停用用户时的处理。
- [ ] 定稿已有用户的补建方式与已建环境的处理步骤。
- [ ] 定稿通用接口对个人角色的限制（创建、更新、删除、移动、分配给他人）；同步通道的拒绝以 T-PERM-124 的口径为准。
- [ ] 定稿个人角色的授权入口及其门禁；未确认项保持待定，不记为已定稿。
- [ ] 用户确认后的长期结论归 design_refs；实施拆为未占用实现卡并同步本计划、看板和依赖。
- [ ] 定稿阶段仅做必要只读核对；不改动生产代码、测试与数据。

## 非目标 / 遗留

不恢复分组角色；不改变功能角色的管理方式与同步规则。不自动启动其他暂缓事项。新发现缺陷或范围变化须先核实；有现有任务/问题载体则回链，无载体且暂不可执行才按治理登记。
