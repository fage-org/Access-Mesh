---
doc_type: task
id: T-ACCESS-164
title: 移除租户旧审计并保留平台审计与失败切面
status: proposed
plan: docs/plans/iam-architecture-refactoring-plan.md
domain: cross-service
design_refs:
  - docs/design/iam-architecture-refactoring-design.md#s11-1-audit-boundary
  - docs/design/tenant-lifecycle.md#platform-audit
  - docs/design/access-service-api-contract.md
  - docs/design/access-service-architecture.md
  - docs/design/services/gateway.md
depends_on:
  - T-ACCESS-163
acceptance:
  - "Flyway `V1__init_schema.sql` 移除 `operation_log`、`permission_change_log`、`sys_login_log` 三张租户审计表及其索引、种子菜单与固定图 API 登记；`platform_audit_log` 完整保留。"
  - "`access-service` 移除租户审计实体/Mapper/DomainService/AppService/Controller/DTO、CSV 导出（`AuditExportController`/`AuditCsvWriter`）、审计保留清理任务（`AuditRetentionTask`）、`GatewayAuditController` 及全仓租户侧审计写调用；移除 `@OperationLog` 切面的租户分支，完整保留平台运营同事务成功审计与平台专用失败/PENDING 独立切面（含 `TenantGateUnavailableException` 记录 `PENDING`）。"
  - "`gateway` 移除 403 同步调用下游写审计接口的阻塞逻辑，改为网关本地结构化日志。"
  - "`frontend` 移除租户侧 `operation-log`、`permission-change-log`、`login-log` 页面、API 模块、路由与测试，保留平台运营审计查询页面并确认构建与单测通过。"
  - "架构测试（如 `AppServiceOperationLogCoverageTest` 等）与容器/单测更新为反映新审计边界；平台运营开通/启停/重置首管理员密码的同事务成功审计及失败/PENDING 审计回归测试全部通过。"
design_writeback:
  required: true
  status: pending
last_updated: 2026-12-04
---

## 背景

依据[重构方案 §11.1](../design/iam-architecture-refactoring-design.md#s11-1-audit-boundary)，现行租户侧三张旧审计表（`operation_log`、`permission_change_log`、`sys_login_log`）及其分散在各能力包的 36 处写调用、CSV 导出、保留清理任务与网关 403 同步审计调用与核心数据模型强耦合，且网关同步写审计造成请求阻塞。阶段一先整体剥离租户旧审计，待阶段一至四架构稳定后再在阶段五独立设计新一代租户审计与权限排障面板（[Q-060](../pending-problems.md#q-060)）；同时完整保留独立平台审计契约（[tenant-lifecycle.md](../design/tenant-lifecycle.md#platform-audit)）。

## 范围

| 层面 | 移除对象 | 明确保留对象 |
|---|---|---|
| DDL（`V1__init_schema.sql`）与种子 | `operation_log`、`permission_change_log`、`sys_login_log` 表/索引、租户审计菜单种子与固定图 API 行、`initialize_tenant_baseline` 相关授权种子 | `platform_audit_log` 表/索引 |
| `access-service/audit` | `AuditExportController`、`GatewayAuditController`、`LoginLogController`、`LogQueryController`、对应 App/Domain Service、Mapper、Entity、DTO、`AuditRetentionTask`、`AuditCsvWriter`、`AuditLogSettings`、`OperationLogRuntimeContext`；全仓租户侧 `AuditDomainService`/`LoginLogDomainService` 写调用与租户 `@OperationLog` 标注 | `PlatformAuditController`、`PlatformAuditAppService`、`PlatformAuditDomainService`、`PlatformAuditLogMapper`、`PlatformAuditLog`、`PlatformAuditPageReq`/`Resp`；平台运营同事务成功审计；平台专用失败/PENDING 独立切面（维持 [tenant-lifecycle.md](../design/tenant-lifecycle.md#platform-audit) §43/§110–112） |
| `gateway` | `PermissionFilter`/`PermissionClient` 中 403 同步调下游 `/api/access/gateway-audit/*` 的逻辑与配置 | 网关本地结构化 403 拒绝日志 |
| `frontend` | `views/system/operation-log`、`views/system/permission-change-log`、`views/system/login-log`、对应 `src/api/*`、路由与测试 | `views/platform` 下的平台运营审计查询界面及 API |
| 测试与架构守卫 | 租户旧审计专属单测/容器测/E2E 步骤；原要求全租户 AppService 挂 `@OperationLog` 的架构断言 | 平台审计成功/失败/PENDING 回归测试与平台端点审计覆盖守卫 |

## 当前口径

- **平台审计不可破坏**：平台租户开通、启停、改名、重置首管理员密码、平台管理员账号管理等写操作必须继续保持「业务变更与 `platform_audit_log` 同事务提交，审计写失败则业务回滚」；异常回滚或发生 `TenantGateUnavailableException` 时，由外层平台专用切面独立记录 `FAILURE` 或 `PENDING` 尝试。
- **判定冲突证据通道清理**：`QueryEvidenceExecutorConfig` 及引擎内指向旧 `permission_change_log` 的冲突审计落库调用同步移除，保留引擎结构化日志与既有监控指标；`ROLE_MUTEX` 可选 `AUDIT_ONLY` 留待阶段五随新一代租户审计统一设计。
- **公共工具检查**：`common/csv` 若随 `AuditCsvWriter` 移除后全仓零引用，检查 `example-service` 是否复用；若仍有 `example-service` 消费则保留。
- **跨模块编译**：若触及 `common` 或 `perm-sdk`，须先执行 `mvn install -pl <上游模块> -DskipTests` 再验证下游模块。

## 验收对照

- [ ] Flyway `V1__init_schema.sql` 移除 `operation_log`、`permission_change_log`、`sys_login_log` 三张租户审计表及其索引、种子菜单与固定图 API 登记；`platform_audit_log` 完整保留。
- [ ] `access-service` 移除租户审计实体/Mapper/DomainService/AppService/Controller/DTO、CSV 导出（`AuditExportController`/`AuditCsvWriter`）、审计保留清理任务（`AuditRetentionTask`）、`GatewayAuditController` 及全仓租户侧审计写调用；移除 `@OperationLog` 切面的租户分支，完整保留平台运营同事务成功审计与平台专用失败/PENDING 独立切面（含 `TenantGateUnavailableException` 记录 `PENDING`）。
- [ ] `gateway` 移除 403 同步调用下游写审计接口的阻塞逻辑，改为网关本地结构化日志。
- [ ] `frontend` 移除租户侧 `operation-log`、`permission-change-log`、`login-log` 页面、API 模块、路由与测试，保留平台运营审计查询页面并确认构建与单测通过。
- [ ] 架构测试（如 `AppServiceOperationLogCoverageTest` 等）与容器/单测更新为反映新审计边界；平台运营开通/启停/重置首管理员密码的同事务成功审计及失败/PENDING 审计回归测试全部通过。

## 非目标 / 遗留

- 不在本卡设计或实现新一代租户审计体系与权限排障面板（阶段五，[Q-060](../pending-problems.md#q-060)）。
- 不改动 `platform_audit_log` 表结构与平台审计对外查询契约。
