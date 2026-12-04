---
doc_type: plan
title: example 内存报表路由族证据迁出
status: archived
domain: cross-service
design_refs:
  - docs/design/services/example-service.md
  - docs/design/example-permission-demo.md
  - docs/design/example-service-api-contract.md
tasks:
  - T-ACCESS-161
acceptance: "内存报表路由族的独有证据各有已通过的替代载体，引用改指新载体后删除该路由族；hello 与持久化演示行为不受影响，SDK 方法保留。"
last_updated: 2026-12-04
---

# example 内存报表路由族证据迁出计划

## 目标

按[服务设计的过渡定位](../../design/services/example-service.md#report-probe-transition)，把内存报表路由族（`/api/example/report/**`）的独有证据迁到持久化演示与相应文档，迁出完成后删除该路由族，使 example 只保留 hello 与持久化演示两族。批量判定、列表范围与带父资源检查的 SDK 调用形态由持久化演示新增行为承接。

## 非目标

不改变最终权限检查的口径（[契约总册 §25.7](../../design/access-service-api-contract.md#contract-section-25-7)的检查表不变）；不新增通用 SQL 自动改写或 SDK 注解式封装；不改动 hello 的定位；不重启其他暂缓事项。方案定稿前不删除、不改动内存报表路由族及其测试、清单与示例脚本。

## 准入条件

- 计划启动须经用户确认；当前只建卡未启动。
- 先完成方案定稿卡，再登记获准的实施卡并重连依赖。每项取舍向用户展示真实场景、数据与后果，未确认项保持待定；不把原报告建议或 agent 倾向当作确认。
- 实施前读取任务 design_refs、适用 Rules/Skills 与有效例外，复查工作树增量。新增演示接口沿既有 FULL 清单声明，并保持 `DemoInterfaceManifestTest` 的声明与实现一致。
- 验收采用适用性覆盖，优先复用 `ExampleBusinessFinalCheckE2EIT` 与 example 的 PG 测试设施，不默认新增框架或每卡全量回归。

## 任务清单

唯一清单及状态见[任务看板](../../tasks/README.md)，详细范围与待定门槛只在任务卡。

| ID | 标题 | 状态 | 直接依赖 |
|---|---|---|---|
| [T-ACCESS-161](tasks/T-ACCESS-161.md) | 内存报表路由族迁出方案定稿 | ❌ | — |

## 归档条件

全部任务 done/cancelled；内存报表路由族代码及其接口声明已删除，引用已改指新载体，各 design_writeback 完成，用户确认事项无未落地安排。收口回归与本地双轨核对完成后，按[生命周期规范](../../../.agents/skills/design-plan-task-lifecycle/SKILL.md#65-归档)迁移计划、任务及证据，同步文档/计划/任务索引。

## 当前进度

2026-11-24 建卡，未启动。来源为 T-ACCESS-156 的核查结论；待迁出证据与待定项见[任务卡](tasks/T-ACCESS-161.md)。

2026-12-03 用户暂停：方案定稿卡 [T-ACCESS-161](tasks/T-ACCESS-161.md) 保持 proposed，待依据新的审计报告重订项目计划与演进方向后，由用户决定恢复或取消；在此之前不启动。

2026-12-04 终态归档：经用户确认，取消 [T-ACCESS-161](tasks/T-ACCESS-161.md) 并归档本计划至 `docs/archive/2026-12-04/`；过渡内存报表路由族（`/api/example/report/**`）的清理及独有 SDK/E2E 证据迁出统一并入[AccessMesh 通用 IAM 架构重构分阶段计划](../../plans/iam-architecture-refactoring-plan.md)阶段三（[重构方案 §10.2](../../design/iam-architecture-refactoring-design.md#s10-2-sdk)）。
