---
doc_type: task
id: T-ACCESS-161
title: 内存报表路由族迁出方案定稿
status: cancelled
plan: docs/archive/2026-12-04/example-report-probe-migration-plan.md
domain: cross-service
design_refs:
  - docs/design/services/example-service.md
  - docs/design/example-permission-demo.md
  - docs/design/example-service-api-contract.md
  - docs/design/access-service-api-contract.md
  - docs/design/extension-guide.md
depends_on: []
acceptance:
  - "逐项列明内存报表路由族的独有证据及各自的迁出载体与接替门槛；未确认项保持待定，不记为已迁出。"
  - "定稿持久化演示承接批量判定、列表范围与带父资源检查的具体接口：请求、响应、门禁与错误语义写入 example API 契约，FULL 清单的变更范围一并落卡。"
  - "定稿端到端场景、首次接入示例、单元测试与文档引用的替代安排；删除内存报表路由族的前提与顺序交用户逐项确认。"
  - "用户确认后的长期结论归 design_refs；实施拆为未占用实现卡并同步本计划、看板和依赖。"
  - "定稿阶段仅做必要只读/最小验证；不删除、不改动内存报表路由族及其测试、清单与示例脚本。"
design_writeback:
  required: true
  status: pending
last_updated: 2026-12-04
---

## 背景

来源：[T-ACCESS-156](T-ACCESS-156.md) 的核查结论——内存报表路由族（`/api/example/report/**`）过渡保留，独有证据迁出后删除；批量判定、列表范围与带父资源检查由持久化演示新增行为承接。当前定位见[服务设计](../../../../docs/design/services/example-service.md#report-probe-transition)。

待迁出证据（按 T-ACCESS-156 核查时的工作树列出，执行前须复核增量）：

- **SDK 调用形态**：批量判定 `batchCheckAuth`（`BusinessPermChecker` 的 `batchCheck`）、列表范围 `queryResources`（`accessibleScope`）、带父资源与父操作的 `checkAuth`（`Target.childOf`），生产源码中只被 `ReportController` 调用；持久化演示的数据入口只用 `checkAuth` 与 `queryScopes`（`DemoDataPermissions`）。
- **端到端场景**（`ExampleBusinessFinalCheckE2EIT` 的内存报表各步）：实际目标双路判定、批量逐项、列表范围、类型级创建、子权限真实父、导出提交与执行时重查、直连伪造身份头拒绝、服务暂停与恢复演练、权限互斥（`PERM_MUTEX`）的业务最终检查、共享实例第二租户凭证选择。
- **其中持久化演示侧尚未等价承接的部分**（其余场景已有对应测试，逐项映射在本卡定稿）：
  - 服务暂停与恢复演练；权限互斥的业务最终检查，即跨实例不误拒、同实例被拒且网关准入照常放行；类型级创建的完整前提，即实例 CREATE 候选通过网关、业务类型级拒绝、类型级授予后放行。
  - 直连伪造身份头拒绝：服务级 HTTP 测试已覆盖未签名请求，端到端各步没有同类断言。
  - 共享实例第二租户凭证：第二租户真实凭证的读写已有，错主体、未接入租户、吊销后不回落的组合没有。
  - EXPORT 本身在提交与执行之间撤销后执行拒绝；候选转移后新提交在提交时点被拒。
  - 批量整批拒绝无数据泄漏；他人结果与不存在同响应的成对比较；异步线程按捕获租户选择凭证的断言只见于内存导出。
- **首次接入示例**：[first-access.md](../../../../example-service/examples/first-access.md) 用 `report/view` 与 `report/list` 做允许/拒绝对照；配套 FULL 清单只声明 hello 与 `report/view`、`report/list`、`report/create`。
- **依赖内存实现的测试**：`ReportControllerTest`、`ReportControllerValidationTest`；`BusinessPermCheckerTest` 直接实例化 `ExportJobRunner` 与 `ReportStore`；`DemoInterfaceManifestTest` 按控制器枚举已声明的路由。
- **文档与注释引用**：[契约总册 §25.7](../../../../docs/design/access-service-api-contract.md#contract-section-25-7)的参考路由族与演练证据；[扩展指南](../../../../docs/design/extension-guide.md)的路由声明示例（§2.1）、子权限示例（§2.4）与拒绝形态示例（§2.5）；服务设计演示场景表；[运维手册](../../../../docs/ops/runbook-service-mode-switch.md)的演练证据；[快速开始](../../../../docs/quickstart.md)与[仓库 README](../../../../README.md)的接入示例条目；`architecture.md` 与 `docs/ops/example-database.md` 的过渡定位；`ExampleServiceApplication` 与 `DemoController` 中指向 `ReportController` 的注释。
- **清单与脚本约束**：[permission-demo.md](../../../../example-service/examples/permission-demo.md)与初始化脚本的 FULL 清单保留约束和已有路由预检——迁出方案须明确已登记旧映射的处置。名称相同但与该路由族无关的引用不属迁出范围：`PermissionFeignClientContractTest` 与 `QueryStagesTest` 的夹具名称、`LegacyInterfaceRetirementTest` 的退役协议路径字面量。

持久化演示侧已有的行为层接替证据以 `DemoDataPgIT`、`MetadataPersistencePgIT`、`ExampleServiceApplicationTest` 与 `ExampleBusinessFinalCheckE2EIT` 的持久化演示各步为准。持久化演示是否逐路由具备反向拒绝与 HTTP 入参边界证据，T-ACCESS-156 未核实，列入本卡核对范围。

## 范围

定稿批量判定、列表范围与带父资源检查的承接接口；逐项确定其余证据的替代载体、接替门槛与删除前提；提出实施拆卡建议。迁出范围只含内存报表路由族，hello 不在范围内。

## 当前口径

2026-12-04 用户确认取消本卡并随[原计划](../example-report-probe-migration-plan.md)归档：过渡内存报表路由族（`/api/example/report/**`）的清理及独有 SDK/E2E 证据迁出统一并入[AccessMesh 通用 IAM 架构重构分阶段计划](../../../plans/iam-architecture-refactoring-plan.md)阶段三（[重构方案 §10.2](../../../design/iam-architecture-refactoring-design.md#s10-2-sdk) SDK 解耦与 `example-service` 改造），避免与阶段三重写重复改造。编号冻结，不再执行。

---

原口径（历史保留）：

本卡只做方案定稿，未授权删除或改动内存报表路由族、测试、清单与示例脚本；实施由用户确认后另行登记实现卡。新增演示行为只加在持久化演示族。不得只凭服务设计中的概括删除旧测试，删除前须有逐项映射。

待定项：上述调用的承接接口形态；首次接入示例的替代载体；尚未等价承接各场景的改排；已登记旧接口映射的处置；内存导出在提交时捕获 IP 并在执行时重放的形态是否需要演示载体（持久化后台执行不带 IP 属已确认差异）；迁出前是否订正 `ReportStore` 的过时类注释（仍写「演示服务无数据库」）。

权威回写位置：[example API 契约](../../../../docs/design/example-service-api-contract.md)、[权限演示设计](../../../../docs/design/example-permission-demo.md)、[服务设计](../../../../docs/design/services/example-service.md)。删除实施完成时，由实施卡把契约总册 §25.7、扩展指南与运维手册的引用改指新载体。

## 验收对照

- [ ] 逐项列明内存报表路由族的独有证据及各自的迁出载体与接替门槛；未确认项保持待定，不记为已迁出。
- [ ] 定稿持久化演示承接批量判定、列表范围与带父资源检查的具体接口：请求、响应、门禁与错误语义写入 example API 契约，FULL 清单的变更范围一并落卡。
- [ ] 定稿端到端场景、首次接入示例、单元测试与文档引用的替代安排；删除内存报表路由族的前提与顺序交用户逐项确认。
- [ ] 用户确认后的长期结论归 design_refs；实施拆为未占用实现卡并同步本计划、看板和依赖。
- [ ] 定稿阶段仅做必要只读/最小验证；不删除、不改动内存报表路由族及其测试、清单与示例脚本。

## 非目标 / 遗留

不改变最终权限检查口径；不新增通用 SQL 自动改写或 SDK 注解式封装；不自动启动其他暂缓事项。新发现缺陷或范围变化须先核实；有现有任务/问题载体则回链，无载体且暂不可执行才按治理登记。
