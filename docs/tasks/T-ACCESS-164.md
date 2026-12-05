---
doc_type: task
id: T-ACCESS-164
title: 移除租户旧审计并保留平台审计与失败切面
status: done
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
  status: done
last_updated: 2026-12-06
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
- **判定冲突证据改为本地日志**（2026-12-05 用户拍板）：引擎冲突判定证据不再写库，由 `QueryAuditCollector` 在判定线程内同步输出 `CONFLICT_DETECTED` WARN 日志；角色对证据按「租户×用户×角色对」每 JVM 1 小时去重，PERM 规则证据不去重，旧判定入口的命中通知同样只输出日志。专属提交线程池、共享审计异步池（`AsyncConfig`/`@EnableAsync`）与证据失败指标 `access.query.evidence.failed` 随落库通道一并退役，引擎阶段终态与执行时长指标不变；`ROLE_MUTEX` 可选 `AUDIT_ONLY` 留待阶段五随新一代租户审计统一设计。卡面原文有两处与实际不符：冲突证据原写入 `operation_log` 而非 `permission_change_log`；证据失败指标属于被退役的部分而非保留项。
- **登录与令牌失败改为本地日志**（2026-12-05 用户拍板）：租户登录失败与 OAuth2 令牌兑换/刷新失败每次拒绝输出一条 WARN 日志（`LOGIN_FAILED` / `OAUTH2_FAILED`：租户、clientId、失败原因、客户端 IP、User-Agent；不含密码、令牌、验证码、授权码或 secret），登录成功不输出。这些日志是排障线索而非审计记录：不提供查询或导出接口，不承诺留存期限。字段与口径见[契约总册 §16.2](../design/access-service-api-contract.md#contract-section-16-2)。
- **公共工具检查**：`common/csv` 的 `BoundedCsvWriter` 仍被 `example-service` 的演示导出使用，保留不动。
- **跨模块编译**：本卡删除了 `common` 的 `GatewayDenialAuditReq`，下游编译前已执行 `mvn install -pl common -DskipTests` 刷新上游 SNAPSHOT。

## 验收对照

- [x] Flyway `V1__init_schema.sql` 移除 `operation_log`、`permission_change_log`、`sys_login_log` 三张租户审计表及其索引、种子菜单与固定图 API 登记；`platform_audit_log` 完整保留。（`AccessServiceSchemaPostgresTest` 锁定三表不在最终 DDL、平台审计表保留、两个退役资源类型缺席；`FlywayEmptyDatabaseBootPgIT` 锁定空库迁移并启动）
- [x] `access-service` 移除租户审计实体/Mapper/DomainService/AppService/Controller/DTO、CSV 导出（`AuditExportController`/`AuditCsvWriter`）、审计保留清理任务（`AuditRetentionTask`）、`GatewayAuditController` 及全仓租户侧审计写调用；移除 `@OperationLog` 切面的租户分支，完整保留平台运营同事务成功审计与平台专用失败/PENDING 独立切面（含 `TenantGateUnavailableException` 记录 `PENDING`）。（`HttpApiPathSnapshotTest` 退役路径负向锁；`AppServiceOperationLogCoverageTest` 平台写入口全覆盖与租户侧零标注双向锁；`OperationLogAspectTest`）
- [x] `gateway` 移除 403 同步调用下游写审计接口的阻塞逻辑，改为网关本地结构化日志。（`PermissionFilterTest`：拒绝输出 `GATEWAY_DENY`，不再调用下游）
- [x] `frontend` 移除租户侧 `operation-log`、`permission-change-log`、`login-log` 页面、API 模块、路由与测试，保留平台运营审计查询页面并确认构建与单测通过。
- [x] 架构测试（如 `AppServiceOperationLogCoverageTest` 等）与容器/单测更新为反映新审计边界；平台运营开通/启停/重置首管理员密码的同事务成功审计及失败/PENDING 审计回归测试全部通过。（`OperationLogAspectTest` 锁定失败/PENDING 切面语义与审计写入失败不覆盖原异常；`TenantOpeningPgIT`、`PlatformAccountsPgIT`、`PlatformAuthenticationPgIT` 在真实 PostgreSQL 上锁定成功审计同事务、审计写失败整体回滚与失败记录）

## 非目标 / 遗留

- 不在本卡设计或实现新一代租户审计体系与权限排障面板（阶段五，[Q-060](../pending-problems.md#q-060)）。
- 不改动 `platform_audit_log` 表结构与平台审计对外查询契约。
- `RequestContext.delegatedClientId` 暂留：原消费方是租户操作审计，当前主代码无消费方，是否删除归后续清扫。
- `JsonValidationUtils` 留在 `audit.util`：消费方是条件、域配置与系统配置的 JSON 校验，不是审计设施；是否迁往 `infrastructure.util` 归后续结构收敛。
- `docs/ops/operation-admission-migrate-059.sql` 是 T-PERM-059 的历史升级脚本，其中针对两个已退役资源类型的段落未改。

## 完成记录

实施与验证完成于 2026-12-05。

**回归证据（2026-12-05）**

- access-service 整模块（单测轨 + 容器组，单 fork 串行）：`mvn -B -o test -pl access-service -Dit.forkCount=1` → BUILD SUCCESS（29 分 49 秒）；单测轨 1984 项、容器组 609 项，0 失败 0 错误 0 跳过，与 surefire 报告的 testcase 条目一致。
- 前端：`pnpm -C frontend typecheck`、`lint`、`test`、`build` 退出码均为 0（vitest 61 个文件 746 项通过）；`pnpm -C frontend contracts:check` 通过。
- 其他模块单测轨：`mvn -B -o test -pl common,gateway,example-service` → BUILD SUCCESS（common 126、gateway 151、example-service 91，0 失败 0 跳过）。
- e2e：`mvn -B -o test -pl e2e -am -Dtest='*E2EIT,E2eProcessSupportTest' -DskipTestcontainers=true` → BUILD SUCCESS（14 分 02 秒），42 项 0 失败 0 跳过。
- 活文档相对链接与锚点扫描无断链。

**评审订正后的回归证据（2026-12-06）**

- 新增的回归用例在订正前的代码上全部失败（`OAuth2AuthCodeClientBindingTest` 7 项、`PermissionConflictDomainServiceImplTest` 1 项），订正后通过。
- access-service 单测轨：`mvn -B -o clean test -pl access-service -DskipTestcontainers=true` → BUILD SUCCESS，1992 项，0 失败 0 错误 0 跳过。
- 受影响的容器用例（覆盖 OAuth2 令牌、登录、角色互斥判定、租户开通与平台认证）：`mvn -B -o test -pl access-service -Dit.forkCount=1 -Dtest=<对应类> -Dsurefire.failIfNoSpecifiedTests=false` → BUILD SUCCESS（2 分 53 秒），119 项，0 失败 0 跳过。首次运行时本机 Docker 未启动，119 项全部跳过且构建成功，不计入证据；启动 Docker 后重跑得到上述结果。
- 订正后未重跑：access-service 整模块容器组、e2e、前端。

**实施中订正的事项**

- DDL 清理补丁曾把 `initialize_tenant_baseline` 的 `MENU` 资源类型行并入上一行注释，新租户基线缺 `MENU` 类型（开通与空库 bootstrap 报 20021）。单测轨无法发现，由容器定向暴露；恢复换行后 `MENU` 行与实施前逐字节一致，同类问题全仓扫描无其他命中。
- 固定图与种子计数断言随删除同步：`AccessBootstrapPgIT`（API 登记资源、映射、种子授权、菜单）、`TenantOpeningPgIT`（类型与操作种子行数）、`AccessServiceSchemaPostgresTest`。
- `AccessBootstrapPgIT` 的授权属性漂移、墓碑孪生、缺行墓碑三段幂等用例原以 `OPERATION_LOG:VIEW` 种子行为夹具，改用固定图中同为单行的 `DOMAIN:VIEW`。
- OAuth2 令牌端点有三条拒绝路径未调用失败留痕（不支持的 grant type、授权码兑换与刷新时的未知或停用客户端），与 Javadoc 声称不符；补齐并各加回归锁（撤掉补丁时对应用例变红）。
- 前端两份日志页面设计文档（`frontend/operation-log.md`、`frontend/permission-change-log.md`）原位转 `superseded`，未归档。
- 契约总册 §16 重写为「平台审计」与「失败尝试与冲突证据的本地 WARN 日志」两节，旧 §16.3~§16.7 锚点随之移除。
- 评审订正（2026-12-06）：令牌兑换与刷新在授权码、刷新令牌被一次性消费后的租户门禁拒绝分支未留痕，补齐并加回归锁。
- 评审订正（2026-12-06）：`OAUTH2_FAILED` 的原因文本拼接签发方 clientId 却未压成单行（客户端创建入口只校验非空），在唯一输出点统一压成单行并截断。
- 评审订正（2026-12-06）：旧判定入口的角色互斥日志在改为本地日志时丢失「输出失败回滚去重标记」的处理，日志后端异常会直接打断判定；恢复为回滚标记且不外抛。
- 评审订正（2026-12-06）：服务架构的任务对账描述、引擎实现的「非阻塞」措辞，以及 `requireActiveUser` 注释中的「平台会话态、另有平台审计」，均与代码不符，已订正。
- 评审订正（2026-12-06，用户拍板）：`LOGIN_FAILED`、`OAUTH2_FAILED`、`GATEWAY_DENY` 的输出调用与平台审计切面在审计写入失败后的告警不做异常隔离，依赖日志框架默认吞掉 appender 异常；契约与服务架构原先「日志后端故障不改变业务响应」的表述改为实情。

**实施中自行决定的连带处置**（可在评审中翻案）

- `@OperationLog` 删除无消费方的 `module`/`summary` 属性；切面 `target_id` 截断上限由 256 调整为 128，对齐 `platform_audit_log.target_id` 列宽。
- 租户审计写通道消失后无调用方的设施一并删除：`AsyncConfig`/`@EnableAsync` 与 `spring.task.execution.*`、`QueryEvidenceExecutorConfig`、`SensitiveDataUtils`。
- 「部署方管理任务」机制随审计保留清理任务整体移除：只读守卫错误码 `10603`、任务响应字段 `deploymentManaged` 与相关只读校验；导出超限错误码 `11201` 随导出移除。两个码值不复用。
- 退役资源类型 `OPERATION_LOG`(30)/`PERMISSION_CHANGE_LOG`(31) 不复用；菜单序号不重排。
- `batchBindUserOrg` 改为无返回值（原返回值只服务变更日志装配）；授权计划预检不再为删除项与级联子权限读取操作定义、类型码与资源实例（原只为装配变更日志审计键），死 Mapper 方法 `selectValidByDependOns` 删除。
- `login()` 未经业务失败点的异常（提交阶段失败、存储异常）同样留痕，租户以编码记。
- 网关准入拒绝（`PermissionFilter` 返回的 403）输出 `GATEWAY_DENY`；网关租户门禁的 403（`11112`、`10012`）不在此列，与改前下游审计的触发范围一致。
- 删除孤儿工具与文案：前端 `wall-clock` 工具（唯一消费方为日志页）、同步状态页指向操作日志的提示。
- `TenantAdminContinuityPgIT.shouldRecordActorTargetAndValidityWithoutCredentials` 随被测的成员变更日志删除，成员变更审计归阶段五。
- 保留项：会话键 `operatorName`、引擎参数名 `maxAuditEvidence`（只观测证据数量，不是硬上限）。

**未确认**

- Nacos 配置中心对退役键（`access.audit.*`、`access.query-evidence.executor.*`、`spring.task.execution.pool.*`）有无覆盖未核（本机 Nacos 未运行）；仓库内这些键已无读取方，保留不影响启动。
- 失败日志在生产规模下的量级与采集成本未观测。
- 全仓全量回归（`mvn test -T 1C`，含 e2e 模块与 heavy 组）未在本卡执行，归 T-ACCESS-168 联合回归验收。
