---
doc_type: plan
title: 个人角色随用户创建的生命周期
status: archived
domain: cross-service
design_refs:
  - docs/design/default-org-tree-user-lifecycle.md
  - docs/design/frontend/permission-grant.md
  - docs/design/access-service-api-contract.md
tasks:
  - T-ACCESS-162
acceptance: "个人角色随用户创建、变更与删除的生命周期有确定设计并经用户确认；实施后每个适用用户有且只有一个个人角色，通用接口的限制与授权入口按定稿落地。"
last_updated: 2026-12-04
---

# 个人角色随用户创建的生命周期计划

## 目标

让个人角色成为随用户自动生成的一对一授权载体：创建用户时同事务创建其个人角色并绑定，管理员可以给单个用户追加权限，不必新建一个只有他持有的功能角色。当前 `PERSONAL` 只保留类型码与类型种子，没有生命周期（[契约总册 §10.6](../../design/access-service-api-contract.md#contract-section-10-6)）。

## 非目标

不恢复分组角色；不改变功能角色（`BASIC_ROLE`）的管理方式与同步规则；外部同步通道不写入个人角色。方案定稿前不改动生产代码、测试与数据。

## 准入条件

- 计划启动须经用户确认；当前只建卡未启动。
- 先完成方案定稿卡，再登记获准的实施卡并重连依赖。每项取舍向用户展示真实场景、数据与后果，未确认项保持待定；不把原报告建议或 agent 倾向当作确认。
- 实施前读取任务 design_refs、适用 Rules/Skills 与有效例外，复查工作树增量。
- 验收采用适用性覆盖，优先复用现有测试与 ItInfra，不默认新增框架或每卡全量回归。

## 任务清单

唯一清单及状态见[任务看板](../../tasks/README.md)，详细范围与待定门槛只在任务卡。

| ID | 标题 | 状态 | 直接依赖 |
|---|---|---|---|
| [T-ACCESS-162](tasks/T-ACCESS-162.md) | 个人角色随用户创建的生命周期方案定稿 | ❌ | — |

## 归档条件

全部任务 done/cancelled；个人角色的生命周期、通用接口限制与授权入口已按定稿实施并验证，各 design_writeback 完成，用户确认事项无未落地安排。收口回归与本地双轨核对完成后，按[生命周期规范](../../../.agents/skills/design-plan-task-lifecycle/SKILL.md#65-归档)迁移计划、任务及证据，同步文档/计划/任务索引。

## 当前进度

2026-11-25 建卡，未启动。来源为 T-PERM-118 的核查与用户确认的方向；待定项见[任务卡](tasks/T-ACCESS-162.md)。

2026-12-03 用户暂停：方案定稿卡 [T-ACCESS-162](tasks/T-ACCESS-162.md) 保持 proposed，待依据新的审计报告重订项目计划与演进方向后，由用户决定恢复或取消；在此之前不启动。

2026-12-04 终态归档：经用户确认，因已采纳的[重构方案 §4.2](../../design/iam-architecture-refactoring-design.md#module-3-subject-org-role)明确冻结未定稿的 `PERSONAL` 手工创建入口，取消 [T-ACCESS-162](tasks/T-ACCESS-162.md) 并归档本计划至 `docs/archive/2026-12-04/`，待未来明确定义生命周期时再另行立项。
