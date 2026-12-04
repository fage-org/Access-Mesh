---
doc_type: task
id: T-ACCESS-165
title: 剥离非 IAM 平台杂项（dict/notice/file/job/TaskLease）
status: proposed
plan: docs/plans/iam-architecture-refactoring-plan.md
domain: cross-service
design_refs:
  - docs/design/iam-architecture-refactoring-design.md#s11-3-platform-trim
  - docs/design/access-service-capability-structure.md
  - docs/design/access-service-api-contract.md
  - docs/design/services/gateway.md
  - docs/design/frontend/README.md
depends_on:
  - T-ACCESS-163
acceptance:
  - "Flyway `V1__init_schema.sql` 移除 `sys_dict_type`、`sys_dict_data`、`sys_notice`、`sys_user_notice`、`sys_file`、`sys_job`、`sys_job_log`、`sys_task_execution` 表及其索引、序列与种子数据；`system_config` 完整保留。"
  - "`access-service` 彻底移除 `platform` 下的 `dict`/`notice`/`file`/`job` 全部 Controller/AppService/DomainService/Mapper/Entity/DTO/Registrar，以及 `infrastructure/task/` 下的 `TaskLease`（`SysTaskExecution*`、`TaskExecution*`、`TaskLeaseTakeoverScheduler`、`JobScheduleReconciler`、`JobInvokeDomainService*`、`DeploymentJobTargets`、`JobInvocable`）；`TenantGateRepairScheduler` 维持纯 `@Scheduled` + PG `FOR UPDATE SKIP LOCKED` 不受破坏。"
  - "同步清理 `AccessBootstrapInitializer`、`BootstrapGraphDefinition`、租户开通 SQL 函数中的五类固定图类型/资源/操作/菜单/默认授权种子，以及 `SecurityWebMvcConfig` 排除路径、`GatewayProperties`/白名单配置与 `docker-compose.yml` 文件卷配置。"
  - "`frontend` 移除独立文件管理页（`views/system/file`、`api/file.ts` 等）及任何指向 dict/notice/job/file 的路由、菜单与测试；前端构建与 Vitest 单测通过。"
  - "清理已失效的五类模块单测、容器测（含 `TaskExecutionLeaseConcurrencyTest`）与 E2E 步骤；保留模块的单测轨道、`AccessServiceSchemaPostgresTest` 与架构测试全绿。"
design_writeback:
  required: true
  status: pending
last_updated: 2026-12-04
---

## 背景

依据[重构方案 §11.3](../design/iam-architecture-refactoring-design.md#s11-3-platform-trim)，`dict`、`notice`、`file`、`job` 及自建动态调度租约 `TaskLease` 属于通用后台管理脚手架遗留，不属于开源通用 IAM 核心职责，却持续占用固定图种子、白名单、表结构与容器测试维护成本。阶段一将其从主干彻底剥离，只保留系统参数配置 `SystemConfig` 与纯 `@Scheduled` 机制。

## 范围

| 层面 | 删除范围 | 保留范围 |
|---|---|---|
| DDL（`V1__init_schema.sql`） | `sys_dict_type`、`sys_dict_data`、`sys_notice`、`sys_user_notice`、`sys_file`、`sys_job`、`sys_job_log`、`sys_task_execution` 表、索引、约束、菜单与默认授权种子 | `system_config` 表与 IAM 核心表 |
| `access-service/platform` | `DictController`/`DictAppService*`/`SysDict*`、`NoticeController`/`NoticeAppService*`/`SysNotice*`/`SysUserNotice*`、`FileController`/`FileAppService*`/`SysFile*`/`AdminFileFolderRegistrar*`、`JobController`/`JobAppService*`/`DeploymentJobDomainService*`/`JobLogDomainService*`/`SysJob*` | `SystemConfigController`/`SystemConfigAppService*`/`SystemConfigMapper`/`SystemConfig` |
| `access-service/infrastructure/task` | `SysTaskExecution`、`SysTaskExecutionMapper`、`TaskExecutionDomainService*`、`TaskExecutionContext`、`TaskLeaseTakeoverScheduler`、`JobScheduleReconciler`、`JobInvokeDomainService*`、`JobInvocable`、`DeploymentJobTargets`、无调用方的 `TaskExecutorConfig` 调度器配置 | `TenantGateRepairScheduler`（纯 `@Scheduled` + PG `FOR UPDATE SKIP LOCKED`） |
| 固定图、安全配置与网关 | `BootstrapGraphDefinition` / `AccessBootstrapInitializer` 中五类资源类型、操作、固定 API 与菜单项；`SecurityWebMvcConfig` 排除路径；`gateway` 白名单与路由残留；`docker-compose.yml` 文件存储目录配置 | 其余 IAM 固定图与白名单配置 |
| `frontend` | `src/views/system/file/`、`src/api/file.ts`、对应路由/测试及 dict/notice/job 残留（如有） | `views/system/config`（系统配置）及全部 IAM 管理页面 |
| 测试与文档 | 五类模块专属单测/容器测/E2E、`TaskExecutionLeaseConcurrencyTest`；过时页面设计说明（如 `frontend/file-management.md` 标注退役/归档） | 全部 IAM 核心单测/容器测/E2E |

## 当前口径

- **不新建替代租约表**：`TenantGateRepairScheduler` 维持现有纯 `@Scheduled` + PostgreSQL `FOR UPDATE SKIP LOCKED` 分页扫描（[重构方案 §11.3](../design/iam-architecture-refactoring-design.md#s11-3-platform-trim)），不引入新调度框架或轻量租约表。
- **零残留要求**：删除 `dict`/`notice`/`file`/`job`/`TaskLease` 后，全仓源码、配置、固定图、Gateway 白名单、前端路由与测试中不得残留对已删表、已删资源类型或 `/api/access/{dict,notice,file,job}/**` 路由的活引用。
- **固定图一致性**：`AccessBootstrapInitializer`、`BootstrapGraphDefinition`、`V1__init_schema.sql` 的 `initialize_tenant_baseline` 与 `AccessServiceSchemaPostgresTest` 的表数/种子数断言同批更新一致。

## 验收对照

- [ ] Flyway `V1__init_schema.sql` 移除 `sys_dict_type`、`sys_dict_data`、`sys_notice`、`sys_user_notice`、`sys_file`、`sys_job`、`sys_job_log`、`sys_task_execution` 表及其索引、序列与种子数据；`system_config` 完整保留。
- [ ] `access-service` 彻底移除 `platform` 下的 `dict`/`notice`/`file`/`job` 全部 Controller/AppService/DomainService/Mapper/Entity/DTO/Registrar，以及 `infrastructure/task/` 下的 `TaskLease`（`SysTaskExecution*`、`TaskExecution*`、`TaskLeaseTakeoverScheduler`、`JobScheduleReconciler`、`JobInvokeDomainService*`、`DeploymentJobTargets`、`JobInvocable`）；`TenantGateRepairScheduler` 维持纯 `@Scheduled` + PG `FOR UPDATE SKIP LOCKED` 不受破坏。
- [ ] 同步清理 `AccessBootstrapInitializer`、`BootstrapGraphDefinition`、租户开通 SQL 函数中的五类固定图类型/资源/操作/菜单/默认授权种子，以及 `SecurityWebMvcConfig` 排除路径、`GatewayProperties`/白名单配置与 `docker-compose.yml` 文件卷配置。
- [ ] `frontend` 移除独立文件管理页（`views/system/file`、`api/file.ts` 等）及任何指向 dict/notice/job/file 的路由、菜单与测试；前端构建与 Vitest 单测通过。
- [ ] 清理已失效的五类模块单测、容器测（含 `TaskExecutionLeaseConcurrencyTest`）与 E2E 步骤；保留模块的单测轨道、`AccessServiceSchemaPostgresTest` 与架构测试全绿。

## 非目标 / 遗留

- 不移除 `system_config`（系统配置仍由 IAM 底座使用）。
- 不改动 `example-service` 自身的导出文件演示或内部定时任务（属于演示业务，不依赖 `access-service` 的 `file`/`job`）。
