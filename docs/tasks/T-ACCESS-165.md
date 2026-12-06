---
doc_type: task
id: T-ACCESS-165
title: 剥离非 IAM 平台杂项（dict/notice/file/job/TaskLease）
status: done
plan: docs/plans/iam-architecture-refactoring-plan.md
domain: cross-service
design_refs:
  - docs/design/iam-architecture-refactoring-design.md#s11-3-platform-trim
  - docs/design/access-service-capability-structure.md
  - docs/design/access-service-api-contract.md
  - docs/design/access-service-architecture.md
  - docs/design/architecture.md
  - docs/design/dependency-auto-grant.md#reconciliation
  - docs/design/redis-transaction-locks.md
  - docs/design/tenant-lifecycle.md
  - docs/design/services/gateway.md
  - docs/design/frontend/README.md
  - docs/design/frontend/file-management.md
  - docs/design/frontend/topbar-notifications.md
  - docs/design/decision-registry.md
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
  status: done
last_updated: 2026-12-06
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
- **自动授权对账任务一并删除**：对账任务（`AutoGrantReconcileJob`、`AutoGrantReconcileDomainService` 与 bootstrap 的 `sys_job` 种子）的唯一触发通道是本卡删除的任务设施，随之一并删除，不新建替代入口；来源解释与声明诊断保留（2026-12-06 用户确认，[自动授权设计 §13](../design/dependency-auto-grant.md#reconciliation)）。
- **退役值不复用**：资源类型值 20、21、24、25、26 与字典、通知公告、文件、定时任务四段错误码退役后不复用；管理面新建资源类型时，自动分配跳过 `ResourceTypeCode.RETIRED_TYPE_VALUES` 登记的退役值（全新租户第一个新建类型为 32）。
- **网关白名单同批撤销**：公告自服务两端点从 Gateway yml、Java 默认清单、`SecurityWebMvcConfig` 密钥豁免与 `GatewayApplicationConfigTest` 一致性断言同批撤销，测试保留「不再出现」的负向锁。
- **文件上传例外保留**：`@RequestParam` 的 `MultipartFile` 例外继续有效（example-service 的 CSV 导入在用）；access-service 自身已无 multipart 端点与相应配置。

## 验收对照

- [x] Flyway `V1__init_schema.sql` 移除 `sys_dict_type`、`sys_dict_data`、`sys_notice`、`sys_user_notice`、`sys_file`、`sys_job`、`sys_job_log`、`sys_task_execution` 表及其索引、序列与种子数据；`system_config` 完整保留。（`AccessServiceSchemaPostgresTest`：表数、退役表不得出现、`system_config` 保留、类型与操作种子行数；`TenantOpeningPgIT` 的租户基线行数）
- [x] `access-service` 彻底移除 `platform` 下的 `dict`/`notice`/`file`/`job` 全部 Controller/AppService/DomainService/Mapper/Entity/DTO/Registrar，以及 `infrastructure/task/` 下的 `TaskLease`（`SysTaskExecution*`、`TaskExecution*`、`TaskLeaseTakeoverScheduler`、`JobScheduleReconciler`、`JobInvokeDomainService*`、`DeploymentJobTargets`、`JobInvocable`）；`TenantGateRepairScheduler` 维持纯 `@Scheduled` + PG `FOR UPDATE SKIP LOCKED` 不受破坏。（`HttpApiPathSnapshotTest.RETIRED_PATHS`、`ErrorCodeContractTest` 退役登记；`TenantGateRepairScheduler` 未改动，租户门禁修复链路由 `TenantOpeningPgIT` 覆盖）
- [x] 同步清理 `AccessBootstrapInitializer`、`BootstrapGraphDefinition`、租户开通 SQL 函数中的五类固定图类型/资源/操作/菜单/默认授权种子，以及 `SecurityWebMvcConfig` 排除路径、`GatewayProperties`/白名单配置与 `docker-compose.yml` 文件卷配置。（`AccessBootstrapPgIT` 固定图计数与幂等用例、`GatewayApplicationConfigTest`）
- [x] `frontend` 移除独立文件管理页（`views/system/file`、`api/file.ts` 等）及任何指向 dict/notice/job/file 的路由、菜单与测试；前端构建与 Vitest 单测通过。
- [x] 清理已失效的五类模块单测、容器测（含 `TaskExecutionLeaseConcurrencyTest`）与 E2E 步骤；保留模块的单测轨道、`AccessServiceSchemaPostgresTest` 与架构测试全绿。

## 非目标 / 遗留

- 不移除 `system_config`（系统配置仍由 IAM 底座使用）。
- 不改动 `example-service` 自身的导出文件演示或内部定时任务（属于演示业务，不依赖 `access-service` 的 `file`/`job`）。
- `docs/ops/operation-admission-migrate-059.sql` 是 T-PERM-059 的历史升级脚本，其中公告与定时任务相关段落未改。
- 迁移脚本的章节序号与菜单排序号留有空隙，不重排。
- 已初始化的存量库须按[部署说明](../ops/deployment.md)备份重建，不提供原地迁移；被删表的数据与本地盘文件内容不迁移。
- `sys_org.org_type` 的列注释「仅分类用」是既有措辞（门禁实际按 orgType 分发组织/岗位操作码），本卡只去掉其中的「字典管理」字样，未改其余。
- `frontend/nginx.conf` 的请求体上限 `client_max_body_size 100m` 与反代超时未调整：access-service 文件上传删除后，经 `/api` 反代的 multipart 上传只剩 example-service 的 CSV 导入（上限按其自身配置），100MB 高于现需。

## 完成记录

实施与验证完成于 2026-12-06。

**回归证据（2026-12-06）**

- access-service 整模块（单测轨 + 容器组，单 fork 串行）连同其余模块：`mvn -B -o test -pl access-service,common,gateway,example-service --fail-at-end -Dit.forkCount=1`（29 分 09 秒）。common 126、gateway 151、example-service 91 + 85 项全过；access-service 单测轨 1916 项全过，容器组 571 项中 3 项失败，均为用例对已删能力的适配问题（见「实施中订正的事项」），修正后定向复跑通过。各模块 0 跳过。
- e2e（最终代码）：`mvn -B -o test -pl e2e -am -Dtest='*E2EIT,E2eProcessSupportTest' -DskipTestcontainers=true -Dsurefire.failIfNoSpecifiedTests=false` → BUILD SUCCESS（9 分 13 秒），41 项 0 失败 0 跳过。较上一张卡少的一项即删除的标准文件能力用例。
- 订正后的回归（在最终代码上重跑）：access-service 单测轨 `mvn -B -o test -pl access-service -DskipTestcontainers=true` → BUILD SUCCESS（2 分 22 秒），1918 项 0 失败 0 跳过；受影响的容器类分两批串行运行（`mvn -B -o test -pl access-service -Dit.forkCount=1 -Dtest=<对应类> -Dsurefire.failIfNoSpecifiedTests=false`）：租户开通、类型定义投影、自有资源类型链路、资源操作键、自动授权引擎契约、表结构（1 分 06 秒）55 项，双租户同码隔离、空库 bootstrap、OAuth2 客户端可达性、自动授权解释、后端写并发（1 分 11 秒）55 项，均 0 失败 0 跳过；前端 `pnpm -C frontend` 的 `typecheck`、`lint:check`、`test`（59 个文件 727 项）、`contracts:check`（44 组）、`build` 退出码均为 0。
- 订正后未重跑：common/gateway/example-service。这三个模块的代码在首轮回归之后没有再改动。
- 活文档相对链接与锚点扫描无断链。残留扫描（`rg` 与脚本扫描，以含全部退役关键字的样本文件做阳性对照）在源码、配置、固定图、网关白名单、前端与活文档中，修正后未发现活引用，命中的只有有意保留的退役登记与负向锁；扫描漏掉的现状表述由外部评审补出（见「实施中订正的事项」）。

**回归锁强度**

反向变异后对应用例变红，恢复源码后复跑通过：

- 退役路径以控制器形式复活 → `HttpApiPathSnapshotTest.retiredPaths_haveNoControllerMappings`。
- 退役错误码 `NOTICE_STATUS_CONFLICT(10402)` 加回 → `ErrorCodeContractTest.postMergeRetiredAdminCodes_removedAndNotReused`。
- 退役名字 `DICT_TYPE_NOT_FOUND` 换新码值加回 → `ErrorCodeContractTest.preMergeBaseline_preserved`。
- 公告路径分别加回 Gateway yml 与 Java 默认清单 → `GatewayApplicationConfigTest.gatewayCustomPropertiesLoad`。
- 迁移脚本加回 `sys_dict_type` 表 → `AccessServiceSchemaPostgresTest.shouldNotHaveRetiredTables` 与表数断言。
- 拿掉资源类型自动分配里的退役值跳过 → `TypeDefinitionAppServiceImplTest.shouldSkipRetiredTypeValuesWhenAllocatingResourceType`（期望 32、得到 30）与 `TenantOpeningPgIT.firstCustomResourceTypeSkipsRetiredValues`。

**实施中订正的事项**

- 容器组首跑的 3 项失败均为用例适配：`TenantOpeningPgIT` 的类型与操作种子行数按迁移脚本逐行推导改为 26 与 92；同类的强制改密探针原走公告自助端点，MockMvc 直连下只有豁免会话入口族能凭登录令牌到达会话校验，改用不在放行清单内的 `oauth2/authorize`（改密前后同一端点：之前返回 10012，之后不再返回 10012）；`DualTenantSameCodeIsolationPgIT` 的 Flex 租户插件样本表由字典表换为 `sys_oauth2_client`，两列非空的有效期须显式赋值。
- `ErrorCodeContractTest` 的归并前退役名单原先只锁「码值不复用」，补上「退役名字不得存在」，与归并后退役名单的断言对齐。
- `HttpApiPathSnapshotTest` 退役用例的显示名补上审计日志与本次两批退役路径。
- 评审订正（2026-12-06）：删除代码后遗留的空行与断括号——`AccessCacheCatalog` 的 Javadoc 表格、`LocalProjectionGuard` 与 `Oauth2ClientBootstrapReachabilityPgIT` 的注释、迁移脚本注释块，以及 `BusinessFieldValidationTest`、`AccessBootstrapPgIT`、`PaginationPolicyTest`、`AutoGrantInsightPgIT` 的导入与实参表。
- 评审订正（2026-12-06）：文档中被空行截断的表格与列表——契约总册导航表、`architecture.md` §3.1、服务架构 §5.1 与 §8.2、README 特性列表。
- 评审订正（2026-12-06）：残留复扫补出的现在时表述——服务架构 §9 的错误码段举例、`architecture.md` 服务表、`README.md` 服务树、公共锁规范的「字典父子生命周期」一节与 Q-088 行、部署文档恢复演练中的文件步骤。
- 评审订正（2026-12-06）：注释与用例名里仍指向已删能力或借用「字典」说法的措辞——`AccessRequestContext`、`CallerType`、`RequestContext`、`PermEvalContext`、`HttpRequestUtils` 的「定时任务」举例改为仍在用的无请求上下文执行面（固定图初始化、租户开通等）；`OrgOperationCodeMapper` 及其测试、前端 `user-manage.ts` 与 `subject-tree.spec.ts` 的 orgType 说明改按值域表述（1=组织、2=岗位）；`frontend/nginx.conf` 的请求体上限注释不再指向 access-service 的文件上传。
- claude 外部评审订正（2026-12-06）：资源类型自动分配仍是「最大值加一」，全新租户第一个新建类型会分到退役值 30——迁移脚本头注释与架构文档写的是「退役值不复用」，本卡此前只改了文档。按用户选定的修法，`TypeDefinitionAppServiceImpl.createType` 对 `resource_type` 跳过 `ResourceTypeCode.RETIRED_TYPE_VALUES`；契约 `create` 语义、`TypeCreateReq` 注释、`ResourceTypeCode` 头注释（原写「从 30 起顺延」）、迁移脚本头注释、服务架构 §13、前端 `type-def.ts` 注释与类型定义页设计文档同步。
- claude 外部评审订正（2026-12-06）：残留扫描漏掉的现状表述——服务架构缓存段里的 `DICT_TYPES` 括注、`iam-task-closure.md` 遗留登记里的 job 端点；同族扫描另改 `AutoGrantEngineContractPgIT` 注释里的种子最大值（31 改 29）与 `CustomResourceTypeSlicePgIT` 注释里指向已删测试类的引用。
- 收尾清理（2026-12-06，用户确认）：上一轮移除演示通知（提交 a1e98c720）留下的残余——`lay-navbar/index.vue`、`NavHorizontal.vue`、`NavMix.vue` 里的空注释 `<!-- 消息通知 -->`，以及 `sidebar.scss` 里模板已无元素使用的 `.dropdown-badge` 样式；清理后前端五项检查重跑通过。

**实施中自行决定的连带处置**（可在评审中翻案）

- `spring.servlet.multipart.*`、`access.task.executor.*` 与 `spring.task.scheduling.pool.size` 随功能删除；调度线程回到 Boot 默认（当前只有 `TenantGateRepairScheduler` 一个 `@Scheduled` 任务）。
- `admin.FILE_UPLOAD_MAX_SIZE`、`admin.FILE_ALLOWED_TYPES` 两项系统配置不再种子化。
- `AdminPermissionValidator.getDeniedResourceCodes` 的唯一外部调用方是文件分页，随文件能力删除后由接口方法改为实现类私有方法。
- 一并删除无调用方的常量与方法：`OperationCode.PUBLISH`/`TRIGGER`、`ResourceTypeCode` 的 `ADMIN_DICT`/`ADMIN_DICT_DATA`/`ADMIN_NOTICE`/`ADMIN_FILE`/`ADMIN_JOB` 常量、`AccessCacheCatalog.DICT_TYPES`、`LocalProjectionDomainService.ensureAdminFileFolder`、bootstrap 的 `FolderSeed`/`JobSeed`/`insertJobIfAbsent`。
- 测试夹具替换：`DualInstanceContainerTest` 只保留跨实例缓存共享与失效用例（任务抢占与接管用例随被测设施删除）；`DualTenantSameCodeIsolationPgIT` 的 Flex 样本表换为 `sys_oauth2_client`；`TenantNativeSessionTest` 的样本路径换为 `/api/access/user/page`。
- 缓存键示例由字典目录换为 `access:org-visibility`（common 的 Javadoc 与测试、工程规范、缓存技能双副本）。
- 前端文件页面设计文档 `frontend/file-management.md` 原位转 `superseded`，未归档。
- 卡面列举的 `DeploymentJobDomainService*` 与 `DeploymentJobTargets` 在本卡实施前已不存在（随 T-ACCESS-164 删除），本卡无对应改动。

**未确认**

- Nacos 配置中心对退役键（`FILE_STORAGE_PATH`、`spring.servlet.multipart.*`、`access.task.executor.*`、`spring.task.scheduling.pool.size`）与 Gateway 白名单列表有无覆盖未核。仓库内这些键已无读取方；Gateway 白名单远端清单为整体替换语义，须自行同步（[网关设计](../design/services/gateway.md)）。
- 全仓全量回归（`mvn test -T 1C`，含 heavy 组）未在本卡执行，归 T-ACCESS-168 联合回归验收。
- OWASP 依赖扫描未在本地执行（CI 对应 job 为门禁）。
- 归档快照内指向本次已删源码文件的链接（`docs/archive/2026-09-30/pending-problems-before-consolidation.md` 链接 `NoticeUpdateReq` 与 `JobAppServiceImpl`）未改，归档内容只作历史追溯。
