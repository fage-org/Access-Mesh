---
doc_type: task
id: T-ACCESS-186
title: example-service 接入新 SDK、CRUD/@RequirePermission 范例与内存报表路由族清理（§10.2-2，承接 T-ACCESS-161）
status: proposed
plan: docs/plans/iam-architecture-refactoring-plan.md
domain: cross-service
design_refs:
  - docs/design/iam-architecture-refactoring-design.md#s10-2-sdk
  - docs/design/services/example-service.md
  - docs/design/example-permission-demo.md
  - docs/design/example-service-api-contract.md
  - docs/design/access-service-api-contract.md#contract-section-25-7
  - docs/design/extension-guide.md
  - docs/design/architecture.md
  - docs/ops/runbook-service-mode-switch.md
  - docs/ops/example-database.md
depends_on:
  - T-ACCESS-188
  - T-ACCESS-181
acceptance:
  - "`example-service` 全面切换消费 [T-ACCESS-185](T-ACCESS-185.md) 与 [T-ACCESS-188](T-ACCESS-188.md) 的新 `perm-client-spring-boot-starter`（零 OpenFeign 依赖，使用统一拆包与类型化异常及非对称网关验签），并补充常规 ORM/Mapper CRUD + `@RequirePermission` 注解鉴权最小接入范例（含创建、查看、更新、删除与反向拒绝回归锁，维持单一强顺序同步协议）。"
  - "完成过渡内存报表路由族（`/api/example/report/**`）全部独有 SDK 调用形态（`batchCheck`、`queryResources`、带父资源 `check`）与独有 E2E/单测证据（服务暂停与恢复演练、`PERM_MUTEX` 业务最终检查、类型级创建完整前提、直连伪造身份头拒绝、共享实例第二租户凭证错主体/未接入/吊销不回落组合、撤销后执行拒绝、候选转移后新提交在提交时点被拒、批量整批拒绝无数据泄漏、他人结果与不存在同响应等）向持久化演示/新 CRUD 范例的逐项等价迁出，同时核对并补齐持久化演示逐路由的反向拒绝与 HTTP 入参边界证据，迁出映射表记录于本卡「完成记录」（或 `docs/tasks/evidence/T-ACCESS-186/`）可逐项核对且无证据流失。"
  - "彻底删除 `/api/example/report/**` 内存报表路由族（`ReportController`、`ReportStore`、`ExportJobRunner`、`ReportControllerTest`、`ReportControllerValidationTest` 等）及其在 `DemoInterfaceManifestTest`、FULL 清单与初始化脚本中的旧声明。"
  - "同步更新 `example-service/examples/first-access.md`、`permission-demo.md`、`docs/quickstart.md`、仓库 `README.md`、`docs/design/services/example-service.md`、`docs/design/example-permission-demo.md`、`docs/design/example-service-api-contract.md`、`docs/design/access-service-api-contract.md#contract-section-25-7`、`docs/design/extension-guide.md`、`docs/design/architecture.md`、`docs/ops/runbook-service-mode-switch.md` 与 `docs/ops/example-database.md` 中的示例路由与演练引用。"
  - "`example-service` 全量测试（含 PG 容器测试）与跨服务 `ExampleProtectedApiE2EIT`、`ExampleBusinessFinalCheckE2EIT`（运行在两层快照与非对称签名之上）全部通过。"
design_writeback:
  required: true
  status: pending
last_updated: 2026-12-12
---

## 背景

依据[重构方案 §10.2](../design/iam-architecture-refactoring-design.md#s10-2-sdk) 与[分阶段计划](../plans/iam-architecture-refactoring-plan.md)阶段三编排（承接 2026-12-04 归档取消的 [T-ACCESS-161](../archive/2026-12-04/tasks/T-ACCESS-161.md)），当前 `example-service` 仍保留过渡性的内存报表路由族（`/api/example/report/**`，依赖 `ReportStore`/`ExportJobRunner`）作为多项 SDK 调用与 E2E 证据的唯一宿主，同时缺少贴近普通业务服务日常开发的「常规 ORM/Mapper CRUD + `@RequirePermission` 注解鉴权」最小接入范例。待 [T-ACCESS-185](T-ACCESS-185.md) 落地零 Feign 的 `perm-client-core`、[T-ACCESS-188](T-ACCESS-188.md) 落地 `@RequirePermission` 注解契约与 AOP 切面，且 [T-ACCESS-181](T-ACCESS-181.md) 落地 Gateway 两层快照后，本卡一次性完成 `example-service` 升级、独有证据等价迁出与过渡内存报表路由族清扫，避免重复改造。

## 范围

| 位置 | 改动内容 |
|---|---|
| `example-service`（新 SDK 接入与 CRUD 范例） | 彻底移除对旧 `PermissionFeignClient` 的引用，全面切换消费 `perm-client-core` / `perm-client-spring-boot-starter`；在持久化演示模块旁或模块内补充常规 MyBatis-Flex Mapper CRUD + `@RequirePermission` 注解鉴权最小范例（含资源同步与业务最终检查，维持单一强顺序同步协议）；同步更新 `DemoDataPermissions` 与共享多租户显式凭证调用。 |
| `example-service` + `e2e`（独有证据迁出） | 逐项将 [T-ACCESS-161](../archive/2026-12-04/tasks/T-ACCESS-161.md) 盘点的全部独有证据迁入持久化演示与新 CRUD 范例：① SDK 调用形态：`batchCheck`、`queryResources`（`accessibleScope`）、带父资源与父操作的 `check`；② E2E 场景：服务暂停与恢复演练、`PERM_MUTEX` 业务最终检查（跨实例不误拒、同实例被拒且网关准入放行）、类型级创建完整前提（实例 CREATE 过网关、业务类型级拒、类型级授予后放行）、直连伪造身份头拒绝、共享实例第二租户凭证异常组合（错主体/未接入/吊销不回落）、导出/任务提交与执行间撤权拒绝、候选转移后新提交在提交时点被拒、批量整批拒绝无数据泄漏、他人结果与不存在同响应、异步线程捕获租户选凭证；③ 逐路由核对持久化演示是否具备反向拒绝与 HTTP 入参边界证据并补齐缺口（承接 `T-ACCESS-161` 核对范围）。 |
| `example-service`（清理过渡内存路由族） | 在全部独有证据于新载体上跑绿后，删除 `ReportController`、`ReportStore`、`ExportJobRunner`、`ReportControllerTest`、`ReportControllerValidationTest` 等内存报表实现与测试；保留 `DemoController`（hello 探针）；同步更新 `DemoInterfaceManifestTest`、FULL 清单与示例脚本；清理 `ExampleServiceApplication`/`DemoController` 中指向 `ReportController` 的过时注释。 |
| 文档与示例脚本 | 更新 `example-service/examples/first-access.md`、`permission-demo.md`、`docs/quickstart.md`、仓库 `README.md`、`docs/design/services/example-service.md`、`docs/design/example-service-api-contract.md`、`docs/design/example-permission-demo.md`、`docs/design/access-service-api-contract.md#contract-section-25-7`、`docs/design/extension-guide.md`、`docs/ops/runbook-service-mode-switch.md`、`docs/ops/example-database.md`、`docs/design/architecture.md`。 |

## 当前口径

- **承接 [T-ACCESS-161](../archive/2026-12-04/tasks/T-ACCESS-161.md) 处置口径与确认节奏（2026-12-12 / 2026-12-13 定案）**：
  - 已锁定两项：① 不再保留「内存导出提交时捕获 IP、后台执行时重放」的过渡演示形态（持久化演示后台任务已确认不带 IP）；② 项目未上线，开发库已登记的 `/api/example/report/**` 旧接口映射随空库重建或 `service-config/sync-v2` FULL 同步清理。
  - **开工前交用户确认三项**（待 [T-ACCESS-185](T-ACCESS-185.md)/[T-ACCESS-188](T-ACCESS-188.md) 签名落地后一次性定稿并提交用户确认，确认后再进入编码）：① 持久化演示/新 CRUD 范例承接 `batchCheck`/`queryResources`/带父资源 `check` 的具体接口路径与字段；② `first-access.md` 首次接入示例的替代路由载体；③ 尚未等价承接 E2E 场景在新范例中的具体落点。
  - **删旧节奏**：上述三项经用户确认后直接执行「先迁绿、后删旧」，删旧前不另设二次人工停顿，逐项迁出映射表由实现时自检并由 [T-ACCESS-187](T-ACCESS-187.md) 联合验收逐条核对。
- **先迁绿、后删旧**：严禁在对应独有场景未于新载体上跑通回归测试前删除 `/api/example/report/**` 及其旧测试；删除前逐项核对 [T-ACCESS-161](../archive/2026-12-04/tasks/T-ACCESS-161.md) 证据清单，确保零证据降级或丢失。
- **保留 `hello` 探针**：迁出与清理范围仅限 `/api/example/report/**` 内存报表路由族，`DemoController` 的最小探针路由保留。
- **单一同步协议**：新 CRUD + `@RequirePermission` 范例与持久化演示均复用既有强顺序资源同步与 `service-config/sync-v2`（经新 SDK `PermClient` 调用），不另建轻量同步协议。
- **不误伤同名历史/夹具字面量**：`LegacyInterfaceRetirementTest` 中的退役协议字面量等与内存报表实现无关的反向回归锁保持不变。

## 验收对照

- [ ] `example-service` 全面切换消费 [T-ACCESS-185](T-ACCESS-185.md) 与 [T-ACCESS-188](T-ACCESS-188.md) 的新 `perm-client-spring-boot-starter`（零 OpenFeign 依赖，使用统一拆包与类型化异常及非对称网关验签），并补充常规 ORM/Mapper CRUD + `@RequirePermission` 注解鉴权最小接入范例（含创建、查看、更新、删除与反向拒绝回归锁，维持单一强顺序同步协议）。
- [ ] 完成过渡内存报表路由族（`/api/example/report/**`）全部独有 SDK 调用形态（`batchCheck`、`queryResources`、带父资源 `check`）与独有 E2E/单测证据（服务暂停与恢复演练、`PERM_MUTEX` 业务最终检查、类型级创建完整前提、直连伪造身份头拒绝、共享实例第二租户凭证错主体/未接入/吊销不回落组合、撤销后执行拒绝、候选转移后新提交在提交时点被拒、批量整批拒绝无数据泄漏、他人结果与不存在同响应等）向持久化演示/新 CRUD 范例的逐项等价迁出，同时核对并补齐持久化演示逐路由的反向拒绝与 HTTP 入参边界证据，迁出映射表记录于本卡「完成记录」（或 `docs/tasks/evidence/T-ACCESS-186/`）可逐项核对且无证据流失。
- [ ] 彻底删除 `/api/example/report/**` 内存报表路由族（`ReportController`、`ReportStore`、`ExportJobRunner`、`ReportControllerTest`、`ReportControllerValidationTest` 等）及其在 `DemoInterfaceManifestTest`、FULL 清单与初始化脚本中的旧声明。
- [ ] 同步更新 `example-service/examples/first-access.md`、`permission-demo.md`、`docs/quickstart.md`、仓库 `README.md`、`docs/design/services/example-service.md`、`docs/design/example-permission-demo.md`、`docs/design/example-service-api-contract.md`、`docs/design/access-service-api-contract.md#contract-section-25-7`、`docs/design/extension-guide.md`、`docs/design/architecture.md`、`docs/ops/runbook-service-mode-switch.md` 与 `docs/ops/example-database.md` 中的示例路由与演练引用。
- [ ] `example-service` 全量测试（含 PG 容器测试）与跨服务 `ExampleProtectedApiE2EIT`、`ExampleBusinessFinalCheckE2EIT`（运行在两层快照与非对称签名之上）全部通过。

## 非目标 / 遗留

- 不在 `example-service` 新增前端业务管理页面。
- 不在本卡引入通用 SQL 自动改写引擎（数据权限过滤继续沿用持久化演示既有显式构造口径）。
