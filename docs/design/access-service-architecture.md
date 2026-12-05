---
doc_type: design
title: access-service 目标架构与归并约束
status: adopted
domain: cross-service
supersedes: docs/archive/2026-08-15/admin-permission-sync.md
last_reviewed: 2026-12-05
---

# access-service 目标架构与归并约束

本文定义 `admin-service` 与 `permission-center` 归并为 `access-service` 后的权威目标架构。实施编排见
[`../archive/2026-08-22/access-service-merge-plan.md`](../archive/2026-08-22/access-service-merge-plan.md)（T-ACCESS-001~012 已于 2026-08-22 全部完成归档；后续强化 T-ACCESS-013~015 亦已完成，其计划见 [`../archive/2026-08-27/access-post-merge-plan.md`](../archive/2026-08-27/access-post-merge-plan.md)）。新增和修改不得恢复旧服务边界或内部异步同步链路。

接口字段、权限语义和领域规则仍以现行设计文档为准（契约总册 `access-service-api-contract.md` 与 engine 三册；原 admin/permission 两册已 superseded）；当服务拓扑、事务边界、数据源、缓存或调用方式与旧文档冲突时，以本文为准。

## 1. 目标与非目标

### 1.1 目标

- 将 `admin-service` 与 `permission-center` 物理归并为一个 Maven 模块、一个 Spring Boot 进程和一个部署单元 `access-service`。
- 当前采用能力包模块化单体（T-ACCESS-033 终态：18 顶层包，管理面/权限面两轨语义由双轨表承载；原「保留管理域与权限域代码边界」已随 T-ACCESS-032~041 能力包融合消亡）。
- 使用单一 PostgreSQL 数据库 `access_db` 和单一 `public` schema。
- 将原 admin 到 permission 的异步同步改为单库本地强事务。
- 保持既有 HTTP 路径、请求/响应结构和错误码兼容。
- 支持至少两个 `access-service` 实例并行运行。

### 1.2 非目标

- 不在归并过程中增加新的业务功能或改变权限产品语义。
- 不提供 `admin-service`、`permission-center` 旧部署单元、旧服务名或旧端口的兼容代理。
- 不迁移历史数据；项目尚未部署，数据库从空库创建。
- 本阶段不引入 Flyway、Liquibase 或权限版本号机制。
- 本阶段不把两个领域立即完全扁平化。（**已启用**：两域能力包融合由 [access-service-capability-structure.md](access-service-capability-structure.md) 承接，2026-09-13 立项——T-ACCESS-032~041；终态结构契约见该文档 §2/§8，代码迁移由 T-ACCESS-033 执行。）

## 2. 目标工程与部署单元

| 项目 | 目标值 |
|---|---|
| Maven 模块 | `access-service` |
| Spring 应用名 / Nacos 服务名 | `access-service` |
| 启动类 | `AccessServiceApplication` |
| Java 基线 | Java 21 |
| 建议端口 | `9100` |
| 数据库 | `access_db` |
| schema | `public` |
| Redis logical DB | `0` |

根 Maven 聚合在归并完成后不得继续包含 `admin-service` 或 `permission-center`。Gateway、Docker Compose、Nacos、日志应用名、指标标签和 SDK 目标服务统一使用 `access-service`。

旧 HTTP 路径继续有效，但服务发现不保留 `admin-service`、`permission-center` 别名。

## 3. 模块边界

> **能力包口径（T-ACCESS-032 重写，2026-09-13；T-ACCESS-033 迁移完成注记）**：目标结构契约唯一权威为 [access-service-capability-structure.md](access-service-capability-structure.md) §2（包结构）与 §8（归属清单与边界断言）；本节为其摘要。T-ACCESS-033 已于 2026-09-13 完成机械迁移（500 类搬迁 + 17 对改名 + 旧包清零），代码包结构即本节所述能力包结构，本节与代码同步生效。

目标包结构（18 顶层包 = 13 能力包 + sync 通道包 + engine 引擎子系统 + projection 投影门面 + bootstrap 空库自举 + infrastructure 底座）：

```text
cn.ac.fage.accessmesh.access
├── AccessServiceApplication
├── auth user org menu role grant resource type domain rule audit platform tenant   # 13 能力包
├── sync          # sync 通道包（4 组 sync/full-sync Controller + 守卫 + 记账 + 策略）
├── engine        # 权限引擎子系统（QueryExecutionEngine + 管线 + 对外查询编排 + QueryGate 门禁门面/操作码册）
├── projection    # 内部事实投影统一门面（LocalProjectionDomainService）
├── bootstrap     # 空库自举（固定图种子，BootstrapSeedWriter 断言锁定）
└── infrastructure # 底座（请求上下文/拦截器/TypeHandler/任务租约/横切 AOP/共享 DTO/错误码册）
```

每个能力包内含 Controller → AppService → DomainService → Mapper 全链；逐类归属映射与十项裁决见 capability-structure §8。

边界规则（能力口径）：

- `application` 包解散：写编排随主实体归位各能力包 AppService；原跨域组合查询按主实体归位（UserMenuQuery→menu、UserRoleQuery→role、OrgVisibilityQuery→org，改名 `XxxQueryAppService`）。
- **能力包之间不互读 Mapper**（数据边界断言面=mapper 包；`QueryBoundaryArchitectureTest` 以能力为对象重建，豁免面=engine 输入面装载、projection 投影写路径、sync 记账、bootstrap 种子写入器，逐条声明见 capability-structure §8.4；存量 19 类 30 边冻结白名单已随 Q-009 收敛退役为零容忍绝对禁断，T-ACCESS-043~046，2026-09-15）。
- AppService/DomainService 同层横向跨能力调用允许（2026-08-22 放开口径延续；仅限同层、禁循环依赖、复用优先于重实现，project-rules §8.2）。
- 引擎核心（`engine.core`：类型解析/主体装载/批量评估器；执行主体在 `engine.query`）对能力包 **Service/DomainService** 的依赖仅限 rule 域条件/冲突评估 DomainService（引擎管线内条件四态与互斥评估的既有形态，拆包前同包直调）；其余能力包的 Service/DomainService 不依赖（对实体/DTO/枚举的跨包 import 与 mapper 直读为既有输入面形态，capability-structure §8.4 豁免 1，非断言对象）；`engine.service` 对外查询编排与能力包 DomainService 同层互调为既有形态（query-resources 域分类过滤→`DomainClassifyService`、互斥检测→`PermissionConflictDomainService`）。能力包 → engine（门禁查码/校验）为既有依赖方向。
- QueryMapper 归位各能力包（XML 随迁 `resources/mapper/{org,menu,role}/`）；只读前缀、显式租户条件、禁写 SQL 契约不变（`QueryMapperXmlContractTest`）。
- URL 维持两风格（admin 裸路径 + perm `/api/access/**`）——已知问题登记 [docs/pending-problems.md](../pending-problems.md) Q-001，后续单独改。
- 架构测试将上述边界固化（五测试能力口径重建设计见 capability-structure §8.4）。

组合查询族归位形态（T-ACCESS-006 建立；T-ACCESS-033 归位能力包并改名，接口在 `{menu,role,org}.service`、实现 `impl/` 同构）：

- 查询服务（接口 + `impl/` 同包实现，方法标注 `@Transactional(readOnly = true)`）：
  - `UserMenuQueryAppService`（menu.service）：`/api/access/auth/user-menu`、`/api/access/user/user-menus`、`/api/access/role/my-info` 聚合（sys_menu 树 + 角色/权限码 + 菜单可见性判定）。
  - `UserRoleQueryAppService`（role.service）：`/api/access/user-role/view` 聚合查询（POSITION 补所属组织名）；原 `/role/list` 功能角色候选已随 T-FE-058 退役（迁 `/abstract-role/list` keyword+分页，2026-09-23）。
  - `OrgVisibilityQueryAppService`（org.service）：组织可见性过滤（含 ORG_VISIBILITY 缓存，租户级失效由 PermissionChangeAspect 统一执行）。
- 专用 QueryMapper（`{menu,role,org}.mapper`，XML 在 `resources/mapper/{org,menu,role}/`）：只 SELECT、显式 `tenant_id` 条件、返回 `dto/projection` 包 Projection record，不暴露或修改领域实体；权限判定一律经 `QueryGate`/`TypeResolutionService`，不直查权限表判定。
- 数据访问白名单（架构测试固化，能力口径见 capability-structure §8.4）：能力包互不使用对方 **Mapper**（实体 import 不禁，断言面=mapper 包）；QueryMapper 归位各能力包后只读前缀契约不变；组合查询的跨能力表读取经 QueryMapper XML 直读（非 Java 类依赖）；引擎输入面装载、projection 投影写路径、sync 记账封装、bootstrap 种子写入器为显式豁免。（Service 层横向依赖不限白名单，2026-08-22 同层调用全局放开。）

菜单可见性判定（v3.5 §4.1 派生公式）：

- `UserMenuQueryAppServiceImpl` 不再按「用户菜单 = 角色授权的子集」的 ADMIN_MENU 模型（v3.5 已删除 ADMIN_MENU 资源类型），改为按 v3.5 §4.1 派生：业务菜单（`resource_type` 非空；`resource_code` 为空按不可解析资源 fail-closed，评审 P2-1）→ 用户对该资源有任意有效操作码即可见；纯展示菜单（`resource_type IS NULL`）→ 全员可见；DIR → 存在可见子节点（树构建剪枝）；HIDDEN/EXTERNAL/IFRAME → 派生方式同业务菜单（HIDDEN 不进 `menus[]`）。
- 有效操作码判定经 `PermissionViewAppService.getEffectiveResourceAccess`：复用 `buildEffectiveView` 公共 pipeline 收集两类事实——资源类型 `scopeAll` 全范围授权（`allScopeTypes`）与用户有任意有效操作码的资源实例 ID 集合（`resourceEntityIds`）；菜单资源实例经 `TypeResolutionService.batchResolveResourceIds` 解析后匹配（未解析 fail-closed 不可见）。读取失败的表达见下段。
- 递归环保护（P2-4）：菜单树构建以 `visited` 集合防脏数据 parent 环/重复（重复祖先导致死循环时停止递归），避免脏数据引发栈溢出。

<a id="menu-read-failure"></a>
**菜单聚合读取失败的表达**（[T-ADMIN-038](../archive/2026-12-04/tasks/T-ADMIN-038.md) 交付，方向由 T-ADMIN-036 核查、2026-11-24 用户确认）：`/api/access/auth/user-menu`、`/api/access/user/user-menus`、`/api/access/role/my-info` 聚合读取中，角色、权限码、有效资源访问、类型与资源解析、组织关系的读取失败一律使请求失败：`UserMenuQueryAppServiceImpl` 不捕获这些读取的异常，失败按全局异常处理返回通用系统错误，日志记录根因异常；前端按加载失败处理并提供重试（[登录设计](frontend/login.md#session-permissions)）。不返回空角色、空权限码或只含纯展示菜单的成功响应，不新增响应字段与错误码。解析不到投影主体（`resolveUserId` 为空）不是读取失败，仍按无角色处理。回归锁见 `UserMenuQueryAppServiceImplTest`（各读取点异常原样抛出）与 `UserMenuQueryAppServiceTransactionTest`（经 `PermissionViewAppService` 事务代理的失败抛出原始异常）。

门禁与限额：

- `/api/access/user/user-menus` 查询他人时需 `USER:VIEW@目标用户`，查自己豁免（方案1+2，P1-2；T-ACCESS-018 类型收敛后为 USER）：`AdminUserController.getUserMenus` 在 `req.id() != 当前登录用户` 时经 `AdminPermissionValidator.checkInstanceLevel(USER, id, VIEW)` 门禁。
- 权限码下发门禁下放入口（方案「门禁下放入口」）：`PermissionViewAppService.buildEffectiveView` 公共管线不再设 `USER:VIEW` 门禁；权限面独立 HTTP 入口 `/effective-permission-codes` 走 `getEffectivePermissionCodesForManage`（自查豁免 + 查他人需 `USER:VIEW`）；menu/role/org 查询入口（原 application.query，T-ACCESS-033 随能力包归位）内部调用由其入口 Controller 门禁（自查豁免 + `USER:VIEW`，P1-2）兜底。（原 `getEffectivePermissions` 管理员视图已随 T-PERM-059 删除，2026-09-10）
- 原 `/api/access/role/list` 的 `LIMIT 0,200` 上限声明（P2-3 定案「保持 + 文档声明上限」）已随端点退役失效（T-FE-058，2026-09-23）：功能角色候选迁 `/abstract-role/list` keyword+分页（`roleTypeCodes` 三类型过滤，门禁对齐角色管理页实例准入），超 200 静默截断问题随迁移消除；`UserRoleQueryAppService` 仅存 `/user-role/view` 聚合查询。
- `OrgVisibilityQueryAppServiceImpl` 缓存读写故障旁路 DB（P2-1）：`CacheService.get/put` 异常时记 `log.warn` 并降级直查 DB，不阻断可见性计算（fail-open 至数据库层，权限判定本身仍经 engine fail-closed）。
- 角色数据走 query 服务（P2-2，设计定案「角色走 query 服务 + 权限保留 AppService」）：`UserRoleQueryAppService` 经 `UserRoleQueryMapper` 直读 `user_role ⨝ abstract_role`（原 query 包跨域只读形态，T-ACCESS-033 后随 role 能力包归位包内），权限事实（有效权限码/资源访问）保留经 `PermissionViewAppService`。

角色代理退役（T-ACCESS-006，设计定案「角色直接由 permission 管理」）：

- `RoleProxyService`/`RoleProxyServiceImpl`、`OrgVisibilityService`/`OrgVisibilityServiceImpl`（Feign 时代遗留的 admin 接口 + application 实现代理形态）已删除，改直接依赖查询服务（原 `application.query`，T-ACCESS-033 后为 role 能力包 `UserRoleQueryAppService`）。
- admin 侧角色写代理端点已删除（T-ADMIN-024，无存量调用方直删、无映射 404）：`/api/access/role/create`、`/api/access/role/grant-menu`、`/api/access/role/revoke-menu`、`/api/access/user-role/assign`、`/api/access/user-role/revoke`；错误码 `10111`（ROLE_API_RETIRED）随端点删除退役、码值不复用（退役登记见 ErrorCodeContractTest）；运行时观察值按入口区分——匿名直连 admin 路径族 401（RequestContextInterceptor）、带身份直连 404、经 Gateway 未注册路径 403（未注册接口固定拒绝），无 Handler 映射的注册表证据见 HttpApiPathSnapshotTest。角色与授权管理由权限面直接提供（`/api/access/abstract-role`、`/api/access/user-role`、`/api/access/role-resource-permission`）。
- 菜单查询按权威 schema（`display_name`/DIR-MENU 枚举）读取；schema 收敛后 `sys_menu` 无 `component`/`visible`/`perm_code` 等旧列，菜单树构建对缺失字段取默认值（component=null、showLink=true、keepAlive=false、auths=null；EXTERNAL/IFRAME 类型 frameSrc=path；HIDDEN 不进 menus[]）。存量 DDL-实体漂移已由 T-ACCESS-015 收口（2026-08-22）：菜单 CRUD 写路径（实体/Mapper/DTO/`MenuWriteAppServiceImpl`）对齐权威 DDL，BUTTON 类型与 `perm_code` 唯一性退役，唯一性由 `uk_sys_menu_tenant_path`/`uk_sys_menu_tenant_resource` 及错误码 10205/10206 承接，MENU 投影对五值枚举全量维护；对外契约见本文件所引契约总册 access-service-api-contract.md §9（menu 章）。

## 4. 管理事实与权限投影

### 4.1 所有权

- `sys_user`、`sys_org`、`sys_menu` 等是 AccessMesh 管理事实源。
- `abstract_user`、`abstract_role`、`resource_entity`、`user_role` 等继续承担权限计算事实。
- 管理事实对应的权限记录属于本地权限投影，由 `access-service` 管理；权限管理 API 不得绕过管理事实直接修改这些投影。
- 外部业务服务同步的权限主体与资源继续独立存在，并由外部同步所有权规则约束。

### 4.2 标识与事务

- 管理事实和权限投影保留独立主键，不强制共享数值 ID（本条为统一前口径；本地用户已由 §12.2 定稿取代——`sys_user.id = abstract_user.id` 序列预取共享主体 ID。其余管理事实表如 `sys_org`/`sys_menu` 与投影仍保持独立主键、以稳定外部键关联，不受 §12 影响）。
- 本地投影通过稳定外部键关联，例如本地用户投影的 `external_id = sys_user.id.toString()`。
- 权限投影必须具有明确的来源/所有权标识，AccessMesh 本地投影统一标记为 `access-service` 管理。
- 能力写编排层（原 access.application，现为 user/org/menu 能力包 Write AppService）在同一 PostgreSQL 事务内更新管理事实、权限投影和强事务审计；任一步骤失败，全部回滚。
- 内部投影不写 `sync_metadata`。`sync_metadata` 仅保留给外部服务的增量/全量同步。
- **门禁主体（两套 ID 空间 → 已由 §12 终态取代）**：本段为统一前过渡态口径。登录会话 / 签名代理主体持有的操作者 ID 是 admin 域 `sys_user.id`；权限引擎按 `abstract_user.id` 匹配 `user_role.abstract_user_id`；所有 engine 门禁（`hasPermission` / `validateBatch` / `getDeniedIds`）与投影空间自查逻辑，操作者 ID 必须先经 `OperatorSubjectResolver.requireSubjectId(tenantId, operatorId, engine)` 转换为投影主体；转换失败（投影不存在）fail-closed 抛 `SecurityException`。非门禁用途（createdBy 戳记、审计 `ChangeLogContext`、日志消息）保留 `sys_user.id`。**终态（T-ACCESS-016 定稿，T-ORG-001 已实施）**：`sys_user.id = abstract_user.id`（§12.2 唯一 ID 源），操作者 ID 即主体 ID，`OperatorSubjectResolver`/`resolveOperatorSubjectId` 已删除，上述转换与"非门禁用途保留 sys_user.id"的区分整体消失——本段仅为统一前过渡口径的历史记录。

### 4.3 内部同步退役

以下内部 admin→permission 机制全部退役：

- `sys_sync_task` 表及管理 API（Gateway 对外路径 `/admin/sync-task/*`，服务内路径 `/sync-task/*`）。T-ACCESS-005 已将过渡表与内部同步代码一并删除，最终 DDL 不再包含该表。
- 同步任务 builder、handler、scheduler、重试、乱序版本、人工补偿和内部 full-sync 编排。
- access 内部 `PermissionFeignClient` / `SyncTaskFeignClient` 及 `@EnableFeignClients`。
- 为旧同步链路存在的配置、测试和运行手册。

面向外部服务的 `/api/access/**/sync`、`/full-sync` 契约和 `sync_metadata` 继续保留。外部 sync 不得使用 `sourceService∈{access-service,admin-service}`，也不得写入保留业务键（subject `LOCAL_USER`（原 ADMIN_USER 更名）/ `ORG|POSITION` / `SYS_USER_ORG`；resource 侧为类型级所有权——T-PERM-052 定案 2026-09-05，类型声明 `extra.managedMode=SYNC`+`syncSourceService` 独占同步，原行级防线已收编删除，终态见下方注记）。本地投影只能经 `LocalProjectionDomainService` 写入——调用方为管理面写编排（user/org/menu 能力包，原 access.application）与权限面管理入口（role/user 能力包 `RoleManageAppService`/`UserManageAppService`，T-ACCESS-019），事务由调用方 AppService 声明。

**保留业务键终态（T-ACCESS-016 定稿，收敛后按所有权保护，实施归 T-ACCESS-018）**：

- subject 保留类型（user_type）：`ADMIN_USER`→`LOCAL_USER`（类型解析与保留清单同步更名，无兼容别名）；role 保留类型 `ORG|POSITION` 不变（role_type 未收敛）；`SYS_USER_ORG` 不变。
- **resource 侧类型级所有权（T-PERM-052 定案，2026-09-05，取代 T-ACCESS-018「取消类型级保留」的行级口径）**：每个 resource_type 类型经 `type_definition.extra` 声明唯一所有权——`managedMode=MANAGED`（缺省，管理面维护；`SERVICE` 等非事实链路公共类型属之——事实链路类型见下条属 SYNC，外部服务同步自有用户/菜单须建自有类型如 `HR_EMP`/`BI_MENU`；`API` 原属之，T-PERM-069（2026-09-18 Q-008「仅 API 收紧」定案）改归下条种子声明 SYNC+access-service——唯一事实入口=service-config/sync-v2 接口声明通道+bootstrap 固定图，管理面 20055）/ `SYNC`（`syncSourceService` 声明来源服务独占同步，管理面 create/update/move/remove 只读含级联删除全集守卫，20055）。resource-entity sync/full-sync 入口执行类型门禁（非 SYNC 或来源不匹配 → `SECURITY_DENIED`/`RESOURCE_TYPE_OWNERSHIP_DENIED`，取代原 syncTypes.resourceTypeCodes 白名单维度）；声明有效值变更：系统预置类型（is_system）钉死不可变更（20056，2026-09-05 设计定案——事实链路类型空行翻转后事实写入方照旧写即双 writer）；自定义类型在类型下存在有效资源行时拒绝（20056，无有效行才可改）。原行级防线（`rejectIfLocalResource/rejectIfForeignResource/类型保留清单`）已随内部来源统一收编删除（见下条）；新建撞本地投影 code 由 `uk_resource_entity (tenant_id, resource_type, code, code_type)` 唯一约束 fail-closed 兜底；资源实体 full-sync 的清理范围按 api-contract §19.2 以 `sync_metadata(entityKind=RESOURCE_ENTITY, sourceService, scopeKey)` 界定（`owner_service_code/maintain_source` 不是本接口清理依据；`sync_key` 列已删除，2026-09-05），本地投影不写 `sync_metadata`（§4.2），天然不在清理集合内。
- **内部来源统一（T-PERM-052 补充定案，2026-09-05；T-ADMIN-025 增 ADMIN_FILE，2026-09-06；T-PERM-051 增 TYPE_DEFINITION，2026-09-07；T-PERM-048 增 CONDITION，2026-09-11）**：原管理入口类型保留清单 `{USER, ORG, MENU, ROLE}`（create 拦截）与行级投影防线（update/move/remove 按 `owner=access-service` 拒 20045、投影 upsert 的 rejectIfForeignResource 接管防线、投影禁用/删除的 isOwnResource 过滤）**全部收编删除**——事实链路类型由种子声明 `SYNC + syncSourceService=access-service`（内部来源豁免：仅 is_system 预置类型可声明，access-service 不要求 service_config 注册行），外部 sync 对该类类型一律入口拒绝（来源不匹配，较旧口径更严），管理面资源 CRUD 一律 20055（message 指向事实链路管理入口），投影写入方为该类类型唯一合法 writer（命中行只可能是本投影的行，无需行级判定）。T-ADMIN-025 将 `ADMIN_FILE` 加入该族（2026-09-05 保留清单定案的机制落点）：文件夹实例（code=`sys_file.bucket_name`）由 bootstrap 预置四文件夹 + 上传惰性登记两条事实链产出（`LocalProjectionDomainService.ensureAdminFileFolder`，insert-if-absent），人工经 resource-entity 管理入口构造一律 20055。T-PERM-051 将 `TYPE_DEFINITION` 加入该族（2026-09-05「保留清单新增」定案的机制落点，清单机制已被本族收编故直接声明）：类型定义自身实例投影（code=`{typeKey}:{typeCode}` 复合业务键，见 §12.3）由 type-definition 写路径同事务维护 + bootstrap 自愈补种（`LocalProjectionDomainService.backfillTypeDefinitionProjections`，对齐 ADMIN_FILE 先例）两条事实链产出，人工构造一律 20055；类型软删同事务级联投影行与投影行下授权行（deleteResources 同款，2026-09-07 用户定案），并级联软删该类型全部有效操作定义行与该类型下有效授权行（T-PERM-050，2026-09-09 用户定案）。T-PERM-048 将 `CONDITION` 加入该族：管理页条件实例投影（code=条件 code，租户内唯一无需复合键，见 §12.3）由条件写路径同事务维护（create/update 投影镜像 name/enabled）+ bootstrap 自愈补种（`backfillConditionProjections`，仅 source=MANAGED；INLINE 内联条件不投影——无资源身份消费者，2026-09-11 定案⑤；附带野行 WARN 告警不自动清理）两条事实链产出，人工构造一律 20055；条件删除走引用守卫（20059，挂靠引用/投影行实例授权两类命中整批拒绝，零引用才放行同事务软删条件行+投影行——2026-09-11 定案③，弃级联：授权资产静默消失比显式解绑更危险）。T-PERM-069 将 `API` 加入该种子声明族（2026-09-18「仅 API 收紧」定案，Q-008；与七类型不同处：API 非 LocalProjectionDomainService 投影写入方——事实入口为 service-config/sync-v2 接口声明通道（§19.8）与 bootstrap 固定图两通道领域直写；旧 /sync 端点已随 T-ACCESS-062 删除），管理面资源 CRUD 一律 20055；SERVICE 维持 MANAGED（新 SERVICE 行唯一通道=管理面手工建行，做按服务实例级授权目标行，收紧即零 writer）。`owner_service_code/maintain_source` 两列保留：读取面收敛为 service-config 接口声明通道的行归属判定（API 类型多服务共享写，接管拒绝/孤儿清理/服务注销级联）+ 前端展示标签；`resource_entity.sync_key` 列删除（写-only 死列，全仓零读取方，2026-09-05）。该「判定走类型声明、两列仅记录」分工经 T-PERM-021 F1.c 定案（2026-09-12）钉死为终态——外部同步 ownership 以 `sync_metadata` 为单源，不再以删列形式收敛（评审勿再建议）。保存边界与运行时入口同规则（2026-09-05 设计定案）：来源须注册、未软删且 status=1；保留内部来源（`admin-service` 等）拒绝声明——运行时拒绝其冒充，声明即锁死类型；已知键显式 null 保存拒绝（清除声明=删除键），未知键开放不视为声明（拼错键=无声明按缺省 MANAGED）。

## 5. 数据库与共享表

### 5.1 单库单 schema

- 所有表物理归并到 `access_db.public`。
- 最终 DDL 的唯一权威编辑源为 Flyway 迁移脚本 `access-service/src/main/resources/db/migration/V1__init_schema.sql`（应用启动自动迁移并校验 checksum，T-ACCESS-163）；`docs/design/schema/access-service.sql` 仅为索引，不再承载 DDL。
- 最终 DDL 必须同时包含 §8.1 所需的任务执行键、唯一约束、租约、状态与幂等持久化结构，不允许运行时临时建表补齐。
- `admin-service.sql` 和 `permission-center.sql` 已随 T-ACCESS-012 物理归档至 `docs/archive/2026-08-22/schema/`，不再作为实现依据。
- 因无部署和历史数据，不提供旧库搬迁、兼容视图或升级脚本。
- 数据库迁移由 Flyway 承担：应用连接空 PostgreSQL 启动即完整建成最终 DDL，测试基建（ItInfra、AccessServiceSchemaPostgresTest）与 E2E 走同一迁移脚本；首个正式版本发布前允许重写 V1，发布后只新增 `V<n>` 脚本（重构方案 §8.3）。

### 5.2 表合并边界

| 目标表 | 来源 | 约束 |
|---|---|---|
| `system_config` | `sys_config` + 原 `system_config` | `tenant_id + config_key` 唯一；JSONB 值；键使用 `admin.*`、`permission.*`、`access.*` 命名空间 |
| `operation_log` | `sys_audit_log` + 原 `operation_log` | 字段取超集；`target_id` 使用字符串；模块标识 `ADMIN/PERMISSION/ACCESS`；敏感内容脱敏并限长 |

以下表保持独立：

- `sys_login_log`：认证安全日志。
- `permission_change_log`：权限关系详细变更日志。
- `sys_job_log`：定时任务执行日志。
- 管理事实表与权限计算表：因语义不同不强行合并。
- `sys_dict_*` 与 `type_definition`：分别承担业务字典和权限类型定义，不合并。

**配置键命名空间（T-ACCESS-007 §5.2 落地）**：`system_config.config_key` 的唯一合法前缀为 `admin.`/`permission.`/`access.` 三值。存量种子键已全部迁移至 `admin.*`；`SystemConfigAppServiceImpl.upsertSystemConfig` 在权限校验后、触达数据访问前校验前缀，非法键 fail-closed 抛 `BizException`（`CONFIG_KEY_NAMESPACE_INVALID`），防止无命名空间键扩散。

**`operation_log` 合并列（T-ACCESS-007 落地）**：`target_id` 为 `VARCHAR(256)`（覆盖 `configKey`(128) / `roleExternalId`(256) 等业务键上限），由原数值列字符串化；`module` 三值化 `ADMIN/PERMISSION/ACCESS`（判定见 §8.2）；补充 `(tenant_id, module, created_at DESC)` 排序索引及列注释，操作者索引为 `(tenant_id, operator_id, created_at DESC)`。`sys_audit_log` 的 `user_id`/`username` 列并入 `operator_id`/`operator_name` 承载，不复用。

<a id="resource-association-storage"></a>
### 5.2.1 资源关系持久化与写生命周期基础

资源能力包以 ResourceAssociationDomainService 承接关系存储、声明守卫、single/FULL 原子发布及生命周期；类型声明校验复用类型所有权边界，跨能力消费者只经领域入口批量读写，不互读 Mapper。候选/SDK、授权清理及运行时消费已接线，原页面和 example 联合验收完成。对外字段和发布协议见[资源关系契约](access-service-api-contract.md#resource-association-contract)，正式可执行结构在唯一 schema。

关系表保存主资源的内部身份和二选一目标：专属资源实例身份，或通用类型定义身份。用行内 CHECK 保证目标二选一且不能自身归属；用有效行部分唯一索引保证一个专属实例最多一个主资源、同一主资源对同一通用类型不重复引用。租户与身份用复合唯一键及同租户外键校验；外键不能保证软删除状态、类型模式或来源合法，这些由共同事务锁内的新鲜事实校验承担，不能声称普通 CHECK 能跨表读取模式。专属实例与归属同时提交；不另存一列可独立修改的 owner 副本。软删除使用现有 `delete_flag=id` 与审计字段；重绑创建新关系身份，同名删建的资源/类型不能承接旧关系。

参与关系的业务资源持久化 source_entity_id，同业务键的历史来源身份由不排除软删行的唯一索引防复用。归属请求对照当前主资源来源身份；校验先于重放确认。资源删除清理对应发布确认摘要并保留版本屏障，避免旧事件把已删除的专属实例标为当前已发布。FULL 的关系预校验按批装载，应用阶段不逐项查询关系；声明、身份、树边、引用失败不消费该项版本。

归属/引用写入、single/FULL、资源树变更、主/子删除、类型声明变更、手工授权保存与自动依赖物化复用 RESOURCE_ENTITY 树锁，持有至事务结束；需要其他树锁时遵守既有总顺序，禁止从已持 PG 行锁路径反向获取 Redis 锁。类型与资源首次决定性读取置于锁内，写侧不用类型缓存，批量解析避免 N+1。数据库唯一性与外键提供持久化兜底，锁不代替约束。

主资源删除在同一事务内收集并删除其专属实例（含相关授权及依赖影响）、解除其通用类型引用；不得删除通用实例或他方引用。专属树边只允许同一主资源归属内连接；通用树仍为同类型树，整类引用不产生实例子集边界。先收集最终删除集合，再统一执行授权/依赖回收及 afterCommit 失效，不能只在管理 remove 接线而遗漏 sync DELETE 与 FULL 缺失清理。声明引用的主类型也属于类型删除检查范围，不能删除后留下可重新解释为另一身份的声明。

服务停用/注销沿现役维护入口拒绝新发布，不隐式删除仍保留的业务实例；业务关系不得成为绕过服务状态门禁的另一个写入口。当前租户生命周期未提供删除端点，关系首期只接入租户隔离、开通事务及现有启停门禁，不建设假想租户清理作业。bootstrap 维持原固定图，只补正式只读端点的接口声明；新关系类型由显式初始化声明。

新关系读首期批量查库；实体启停与关系变化在共享消费边界核验。权限清理标记实际受影响角色，快照相关入口按现有 mark/afterCommit 协议失效；不新增全局版本、专属缓存或无限期保存的业务快照。

T-ACCESS-148 的实现把目录适用性放入资源领域，将其交给现有查询引擎在候选求值前消费；资源领域不读取角色授权来作运行时权限决定。授权保存按批验证主/子绑定，解绑清理名单在发布预校验阶段批量准备，应用阶段只写入已接受项；内联条件统一在应用后按引用归零回收。删除资源的授权级联通过 mapper-only 授权事实领域门面读取和删除，复用自动授权物化服务处理来源收缩。清理审计与角色/条件失效见契约总册，不在同步循环内逐字段调用鉴权。

### 5.3 生成 SQL 的租户边界

`global-config.tenant-column=tenant_id` 使实体租户列进入 Flex 生成 SQL；TenantFactory 在无可信租户时抛错。自定义 XML 保留显式 tenant 参数及 WHERE，不宣称自动改写全部 SQL。BaseMapper INSERT 已设置的 tenantId 保持不变，空值才从上下文填充；日志/任务内部条目的 tenant 必须显式传递。

租户开通固定图 `initialize(tenantId,password)` 绑定目标租户 TASK 上下文，生成 SQL 仍带租户条件；不再用 `withoutTenantCondition` 绕过租户条件。独立平台三表使用明确全局 SQL，边界见租户生命周期设计。定时扫描使用既有全局任务 SQL，执行体绑定 TASK 上下文。接线前逐文件清点见 [Flex 调用清单](../archive/2026-10-06/tasks/evidence/usage-review-20261006/flex-tenant-inventory.md)，真实生成 SQL 的查/改隔离、缺上下文拒绝及插入填充由 DualTenantSameCodeIsolationPgIT 验证。

## 6. 可信请求上下文与安全策略

### 6.1 唯一请求上下文

`access-service` 内只保留一个可信请求上下文 `AccessRequestContext`（infrastructure，T-ACCESS-004 落地），承载六要素：

- `tenantId`（已验证租户 ID）
- `operatorId`（已验证操作者 ID）
- `callerType`（五态：`PLATFORM` 独立平台运营账号 / `USER` 租户用户 / `SERVICE` 注册业务服务 / `TASK` 定时任务 / `ANONYMOUS` 公开路径）
- `verifiedServiceCode`（已验证服务编码，仅 SERVICE 调用非 null）
- `delegatedClientId`（OAuth2 委托客户端标识，仅 OAuth2 JWT 分支非 null，T-ACCESS-013 第五要素）
- `requestId`（请求 ID：X-Request-Id 头值或拦截器兜底生成 UUID，仅 HTTP 入口绑定——T-PERM-021 F1.d 第六要素 2026-09-12；与 MDC traceId 单源同值，审计两表 `request_id` 的关联取值入口，无上下文写入由审计落库点合成）

只有统一安全入口 `RequestContextInterceptor` 可以绑定上下文，业务代码只能读取（`AccessRequestContext` 提供便捷 getter 与 `snapshot()/restore()` 快照 API）。原始请求头不能未经验证直接成为租户、操作人或服务身份。`TenantContextHolder` 保留为兼容门面（set/get/clear 委托新上下文，约 60 处存量引用零迁移；T-ACCESS-012 收口时扁平化）。管理面与权限面共用一套 MyBatis-Flex 租户配置（`MybatisFlexTenantConfig` 的 TenantFactory 从 `TenantContextHolder` 取值；原共用 `TenantIdProvider` 已随 T-ACCESS-009 跨租户批量加载删除）。

请求完成必须在 `afterCompletion` 清理上下文（拦截器统一执行，含异常路径）。异步任务显式传递上下文快照（现有 @Async 均显式传 tenantId 参数，不读 ThreadLocal），定时任务通过显式 set 建立有界作用域（任务执行线程绑定 `RequestContext.task(tenantId)`，T-ACCESS-009），禁止盲目继承 ThreadLocal。

日志 MDC 由同一拦截器注入（`traceId`=X-Request-Id 或 UUID、`userId`、`tenantId`、`serviceCode`，配合 log4j2 JsonLayout properties=true；外部可控值截断 64 字符），afterCompletion 同步清理。

**统一安全链**（`SecurityWebMvcConfig` 唯一 WebMvcConfigurer，T-ACCESS-004 替换原 admin/permission 双链）：

| order | 拦截器 | 覆盖 | 职责 |
|---|---|---|---|
| 1 | `ServiceAuthArbiter`（T-PERM-070 重构，前 InternalApiSecretInterceptor） | `/api/access/**`（豁免会话入口族） | 服务认证仲裁双策略：凭证头（X-Credential-Id/Secret）验证 → `SERVICE_PRINCIPAL` + M2M 白名单强制（白名单外 403 禁止降级）；无凭证头回落旧密钥（X-Internal-Secret）验证，通过写 `INTERNAL_AUTHENTICATED` attribute |
| 2 | `HeaderSignatureInterceptor` | `/api/**`、`/internal/**` | X-User-Id 头恒需验签（内部凭证路径不再无条件信任用户头；凭证路径 SERVICE_PRINCIPAL 放行不采信用户头），通过写 `SIGNATURE_VERIFIED` attribute |
| 3 | `RequestContextInterceptor` | `/**` | 唯一上下文绑定入口：安全策略矩阵决策 + MDC 注入 + afterCompletion 清理；/error ERROR dispatch 放行（防真实错误被 401 掩蔽） |

操作者绑定规则（T-ACCESS-004 落地；T-ACCESS-013 扩展 OAuth2 JWT 资源服务器）：`operatorId` 只在 Sa-Token 会话、签名验证通过或 OAuth2 JWT 验签通过后绑定（JWT 来源：`OAuth2JwtSupport`（Nimbus JOSE + JWT） HS256 + loginType + 超时校验 + `oauth2:blacklist:<jti>` 撤销检查）；内部凭证单独不授予操作者身份（SERVICE 调用 operatorId=null，管理接口权限判定 fail-closed）。服务身份绑定规则：内部凭证验证通过后 `X-Service-Code` 视为凭证持有者声明的服务身份（防无凭证外部伪造）；凭证持有者互冒充为已知限制，T-ACCESS-005/010 服务白名单收敛。**主体 ID 语义（§12 定稿）**：统一后 `operatorId` 承载的即主体 ID（`abstract_user.id` = `sys_user.id`），会话 `loginId` 与审计操作者同源，无需转换。

OAuth2 密码代际与生命周期（T-ACCESS-082）：授权码、刷新记录和 JWT 同携密码盐前缀指纹、链首次签发时间及固定到期时间；兑换/刷新/JWT 入口复用 `OAuth2JwtSupport` 检查当前密码指纹和绝对期限，不新增用户表列、不使用 updated_at。首次授权以客户端 refresh TTL 固定链期限，轮换不续长、访问 JWT 不超出剩余期限。旧凭据缺字段即拒绝；管理员非自身重置在原写事务内调用 Sa-Token logout 吊销目标租户原生会话，普通自身改密保留原生会话；强制改密则撤销旧原生会话并重新登录。完整线格式与发布影响见 [契约 §6.1/§7.7](access-service-api-contract.md#61-授权端点authoauth2)。

OAuth2 资源服务器与开放路径清单（T-ACCESS-013 落地，2026-08-22 设计定案）：

- **开放路径白名单配置化**（`access.oauth2.resource-paths`，application.yml 静态配置、全量替换语义）：默认仅 `/api/access/auth/oauth2/userinfo`；每条规则 = path（Ant 通配允许）+ `requiredScopes` + `audience` + `clientIds`。未配置路径上 OAuth2 JWT 默认拒绝（落到会话分支 → 401）。启动防护 fail-fast（`OAuth2ResourcePathProperties.afterPropertiesSet`）：① 模式不得覆盖 `/api/access/auth/**` 会话端点（userinfo/user-menu/oauth2/authorize——有限端点集逐样本匹配即完备，宽通配/URI 模板覆盖保留端点同样拦截），不得以 `/api/access/auth/oauth2/**` 通配放开；② 原「内部凭证空间重叠」防护（静态前缀判定 /api/perm 空间）已随 T-ACCESS-042 单命名空间退役——合法流量恒经 Gateway 携带密钥、OAuth2 JWT 验证在密钥拦截器之后独立执行，双凭证并存不构成机制冲突；③ **业务开放路径（非 userinfo 豁免路径）必须声明 `requiredScopes` 与 `audience`**——空值在运行时直接跳过两项授权门禁，属配置遗漏放行面（fail-fast 拒绝启动）。
- **授权链**（`RequestContextInterceptor.authenticateOAuth2Jwt`）：验签 → 必填 claim（loginId/jti/client_id）→ 撤销黑名单（对全部开放路径生效，路径限定不产生绕过）→ 客户端启用动态校验（`OAuth2ClientDomainService.findActiveByClientId(tenantId, clientId)` 按验签载荷 tenant_id claim 租户内唯一键点查〔T-ACCESS-097：跨租户同名互不可见〕，不经缓存保证禁用立即失效；客户端禁用/删除 → 401）→ 路径门禁三重校验（`clientIds` 限定 / `requiredScopes` 令牌 scope 子集校验 / `audience` 令牌 aud 匹配；不满足 → 403 授权不足）→ 绑定委托用户上下文。
- **scope → 权限映射采用独立映射模型**（设计定案，不接入权限判定面）：scope 保持 OAuth2 标准委托范围语义（签发时空格分隔、授权时校验 ⊆ 客户端注册 scopes），授权判定即"开放路径声明所需 scope、令牌 scope 必须全部包含"；委托主体是客户端而非用户，与平台权限正交互不冲突。
- **audience**（设计定案：客户端注册配置加列）：`sys_oauth2_client.audiences`（逗号分隔资源服务器标识）非空时签发写入 JWT `aud` claim（List 形态）；`/api/access/auth/oauth2/userinfo` 默认豁免 audience 校验（旧令牌无 aud 兼容）；其他开放路径**强制** audience 匹配（令牌 aud 缺失或不含路径声明的受众 → 403）。不预置客户端（各租户经管理入口自行注册，audiences 按需配置）。
- **委托上下文第五要素**：`RequestContext` 增加 `delegatedClientId`（仅 OAuth2 JWT 分支非 null，callerType 维持 USER——operatorId=JWT loginId 委托用户身份）；审计/日志经 `AccessRequestContext.getDelegatedClientId()` 区分第三方委托调用与用户直调。
- **Gateway 透传**（设计定案：同步支持；评审 P1 修复：仅委托 JWT 启用）：`gateway.oauth2.passthrough-paths`（外部路径口径，默认为空 = 无业务路径默认开放）命中**且 Authorization 为 Bearer 三段式 JWT**（形态识别与下游 JWT 分支同口径，不验签——伪造 JWT 透传后下游验签 401）时 `OAuth2PassthroughFilter`（order -79）设 skipAuth=true——跳过会话校验（否则 OAuth2 JWT 被 uuid 会话校验 401）、权限校验与身份头注入/签名，Authorization 头原样透传下游验签。**租户用户 uuid 会话令牌与无 Authorization 头的请求不启用透传**（skipAuth 不设置）：走正常 AuthTokenFilter 会话校验 + PermissionFilter 接口鉴权，租户原生会话认证路径不变——否则透传路径上 uuid 会话会被下游共享 Redis 会话分支接受，绕过 Gateway 接口权限（评审 P1）。公开/自服务入口与 `/api/access/auth/oauth2/**` 按 Gateway 精确白名单覆盖（oauth2/userinfo 无需重复配置），运行时查询不在此豁免范围。**双侧路径口径（T-ACCESS-042 起同形）**：无 StripPrefix，Gateway 与下游匹配同一路径，开放业务路径双侧配置天然同形；`InternalSecretFilter` 在未带服务凭证头时向透传请求注入 X-Internal-Secret——原「启动防护禁止开放路径位于 `/api/access/**`」已随单命名空间退役（双凭证并存不构成机制冲突），仅 SecurityWebMvcConfig 的精确 excludePathPatterns 入口（含 oauth2/**）豁免服务密钥；其他开放业务路径直连仍须通过服务认证，JWT 校验独立执行。

租户用户会话只保留一套：`/api/access/auth` 下的登录与自服务端点承担会话入口（同前缀还包括运行时查询，并非整族会话端点），Gateway 负责校验并向 `access-service` 注入可信身份。Gateway 与 `access-service` 在 Redis logical DB 0 上使用兼容且唯一的 Sa-Token 权威配置（T-ACCESS-003 落实）：`token-name=Authorization`、`token-style=uuid`（uuid 模式无会话密钥概念，会话身份来自共享 Redis 条目，并同时检查租户门禁代次和 Redis 进程标识；Redis 清空或进程改变后旧原生会话失效）、`timeout=7200`（2 小时绝对有效期）、`active-timeout=1800`（30 分钟无操作滑动续期）、`is-concurrent=true`、`is-share=false`、token-prefix 均为 `Bearer`（Gateway 配置，access 签发返回 tokenType=Bearer）；登录类型两侧均为 `StpUtil.login()` 默认 `login`（Sa-Token 无 login-type 配置键，文档口径而非配置项）。`jwt-secret-key` 仅用于 OAuth2 访问令牌签发（HS256，`OAuth2JwtSupport`（Nimbus JOSE + JWT）），不属于租户用户会话密钥。租户用户会话固定为 2 小时绝对有效期和 30 分钟无操作有效期，登录、校验、续期、注销和失效必须端到端一致。Sa-Token 键命名空间只与业务缓存隔离，不得在 Gateway 与 `access-service` 之间相互隔离。两端配置一致性由部署配置约束保障，代码不实现跨进程启动校验（T-ACCESS-003 设计定案：运维部署部分不影响代码逻辑）；`jwt-secret-key` 配置无默认值（`${JWT_SECRET_KEY}`），缺失时 Spring 占位符解析失败导致启动失败。

登录响应 `LoginResp.expiresIn` 的单一权威来源为 `sa-token.timeout`（`SaManager.getConfig().getTimeout()`，即真实会话 TTL），无独立展示键——避免 Nacos 只覆盖一项配置时展示与真实会话漂移（T-ACCESS-003 评审 P2，2026-08-14）。Gateway 配置经 T-ACCESS-003 评审 P1 从 `bootstrap.yml` 迁移至 `application.yml`（Boot 3 标准 ConfigData + `spring.config.import: optional:nacos:gateway.yml`，与 access-service 同模式）；原 bootstrap.yml 在 Boot 3 默认不加载（无 starter-bootstrap），Gateway 的 sa-token/Redis/路由/Nacos 配置实际从未生效，且存在 7 个启动缺陷（WebMvc 组件冲突、Bean 名冲突、spring-webmvc 在 classpath 触发 SCG 异常、路由前缀错误等）已随迁移修复；Gateway 上下文配置测试（`GatewayApplicationConfigTest`）固化为回归保障。

独立平台账号另使用 `platform-operator` Sa-Token 认证域，令牌会话保存数据库凭据代次，不消费租户 `login` 域会话；平台不投影成租户用户。平台与租户两套前端状态独立，平台关键写入与平台审计同事务。完整边界见[租户生命周期](tenant-lifecycle.md)。

OAuth2 客户端令牌继续使用各客户端注册配置的有效期，不套用租户用户会话的 2 小时/30 分钟口径。`perm-sdk`、外部 `sync/full-sync` 和注册业务服务调用属于服务身份认证，不复用租户用户 Sa-Token 会话，继续按权限 API 契约使用签名或内部服务凭证建立 `callerType=SERVICE` 的可信上下文。

会话参数与 Gateway 的共有配置由 `SaTokenConfigParityTest` 对解析后有效值检查；access-service 的 `is-read-header` 保持 Sa-Token 默认 true，Gateway 显式 true，另有专用断言。JWT 密钥仅在 access-service 声明，签名验签窗口与 example-service 的窗口各自独立。

### 6.2 安全策略矩阵

T-ACCESS-004 落地实现（2026-08-14，`SecurityMatrixIT` 固化）：

| 入口 | 调用方要求 | 关键约束 | 实现 |
|---|---|---|---|
| `/api/access/auth/**` 公开子集 | 匿名/会话/OAuth2 JWT | 精确拆分：{captcha, login, oauth2/token, oauth2/refresh, oauth2/revoke, logout} 匿名放行（logout 保持未登录 200 幂等）；{userinfo, user-menu, oauth2/authorize} 需会话 → USER 分支；{oauth2/userinfo} 需 OAuth2 JWT（验签 + 撤销黑名单 + 客户端启用校验后绑定；revoke 验签后写黑名单防匿名 Redis 键 DoS） | ANONYMOUS / USER 上下文；登录会话键 tenantId + subjectTypeCode |
| OAuth2 开放业务路径（`access.oauth2.resource-paths` 显式配置，默认零开放） | OAuth2 JWT（验签 + 黑名单 + 客户端启用 + scope/audience/clientIds 门禁） | 默认拒绝；启动防护禁覆盖保留会话端点；userinfo 豁免 audience、业务路径强制 requiredScopes 与 audience | USER + delegatedClientId 委托上下文 |
| 用户管理接口（`/api/access/user/**` 等） | 有效用户会话 | 租户与会话一致；X-Tenant-Id/X-User-Id 头存在必须与会话一致（不一致 403）；未登录显式 401 | 会话权威：operatorId=loginId、tenantId=session 租户 |
| `/api/access/auth/**` | 已验证 Gateway 或注册业务服务 | 保持现有 SDK 请求头兼容；按服务和操作授权 | 内部凭证 → SERVICE（或签名用户态）；请求体主体非操作者 |
| `/api/access/**/sync`、`/full-sync` | 已验证服务身份 | `sourceService` 必须等于已验证服务身份（凭证通过后绑定的 X-Service-Code，`SyncAuthVerifier` 从上下文比对） | SERVICE 上下文；不匹配 → SECURITY_DENIED |
| 其他 `/api/access/**` 管理接口 | 已验证 Gateway + 用户身份，或显式服务白名单 | 内部凭证不隐式获得全量管理权限：纯凭证调用 operatorId=null → 权限判定 fail-closed；X-User-Id 恒需验签才绑定操作者 | USER（验签）/ SERVICE（无操作者） |
| `/internal/**` | 已签名/凭证调用 | 与 /api/** 同签名链；匿名放行后由 RequestContext 显式 401 | HeaderSignature 覆盖 |
| `/actuator/**` | 匿名 | 主端口 9100 未注册 actuator 端点（请求经 NoResourceFound 全局映射返回 404，Q-064 2026-10-07 收敛）；独立管理端口 9101（默认回环 127.0.0.1 绑定，`ACCESS_MANAGEMENT_PORT/ADDRESS` 覆盖）匿名提供 health,info,prometheus,metrics——无认证，信任边界为网络隔离 | ANONYMOUS；不在签名链 |

`access-service` 端口仅在内部网络开放，Gateway 是用户流量唯一入口。本地跨域调用不模拟 HTTP 请求头，但仍使用可信上下文和权限校验器。管理端口（T-PERM-094 起 9101）无认证、默认仅回环可达：放开 `ACCESS_MANAGEMENT_ADDRESS` 必须同配网络 ACL，其暴露面（含 prometheus/metrics 的 API 拓扑与指标枚举）以网络隔离为唯一信任边界；`SecurityMatrixIT` 对 `/actuator/health` 匿名可达的断言锁定的是拦截器放行语义（MOCK 上下文），不代表生产主端口存在该路径。

## 7. 缓存与多实例一致性

### 7.1 统一缓存框架

- 业务代码只注入唯一 `CacheService`。
- Redis 统一使用 logical DB 0；Sa-Token 使用与业务缓存隔离、但由 Gateway 与 `access-service` 共享的唯一会话键命名空间。
- `access-service` 内缓存目录按领域使用 `admin:*`、`perm:*`、`access:*` 前缀；独立部署的 Gateway 继续使用 `gw:*` 前缀，不并入 `access-service` 的目录命名空间。
- 统一缓存 TTL 类型使用 `java.time.Duration`：`CacheCatalogEntry`、`CacheProperties`、Caffeine 与 Redisson store 均支持秒级精度，YAML 使用 Spring Boot Duration 文法（例如 `15s`、`5m`），禁止业务侧硬编码换算。
- 现有 `l1TtlMinutes`、`l2TtlMinutes`、`l1-expire-minutes`、`l2-ttl-minutes` 在 T-ACCESS-008 中一次性迁移并删除，不保留分钟字段或兼容别名。
- 删除 admin 的 Spring Cache/裸 Caffeine 和 permission 的自定义 RedisTemplate/ObjectMapper 分叉。
- 普通写路径使用事务提交后失效；多实例非授权 L1 通过失效事件及时清理。

<a id="cache-boundaries"></a>

### 7.2 授权读取边界

- 数据库业务事实与跨域写入保持强事务一致。
- 第一阶段不引入 `permission_revision`。
- `access-service` 内所有可能影响接口权限快照的授权缓存统一使用 `L2_ONLY`，TTL 均不得超过 10 秒且不创建授权 L1。
- 每次授权 L2 miss 必须在开始数据库读取事务或快照查询前记录单调时钟起点，回填值的绝对过期时刻不得晚于“读取起点 + catalog TTL”；写入时只使用扣除数据库处理时间后的剩余 TTL，剩余 TTL 小于等于零时不得回填。单条、批量、并发合并及重试不得重置该读取起点。
- `CacheService` 与底层 Store SPI 必须支持单次写入的有效 TTL，并同时受 catalog TTL 上限约束；单条与批量写入语义一致。业务代码不得直接操作 Redis/Caffeine，也不得把单次有效 TTL 放大到 catalog 上限之外；非授权普通缓存继续使用 catalog TTL。
- `access-service` 缓存不可用时绕过缓存查询数据库；无法获得可信授权结果时 fail-closed。
- Gateway 本地权限快照使用 `L1_ONLY`，TTL 不得超过 15 秒；删除 `gateway.permission.fail-mode` 配置及 `open`、`stale-allow` 分支，权限回源失败固定 fail-closed，不得绕过授权或使用过期的放行结果。
- Gateway 一次授权请求触发的整个权限快照加载流程必须具有不超过 5 秒的墙钟硬截止时间。计时范围覆盖服务发现与负载均衡、连接、请求发送、`access-service` 处理、响应读取与解码，以及失效竞争触发的重试；连接超时、响应超时等分段限制不能代替该全链路截止时间。超过截止时间不得写入 Gateway 缓存并固定 fail-closed。
- 串行总预算必须满足“上游授权 L2 TTL + Gateway 快照回源全链路截止时间 + Gateway 权限 L1 TTL ≤ 30 秒”；第一阶段固定采用 10 秒 + 5 秒 + 15 秒。配置覆盖值超过任一分项上限时必须启动失败，不在 `InterfaceSnapshotResp` 增加版本号或 `validUntil`。
- 接受广播丢失、提交后缓存删除失败或失效后旧读取完成回填时最长 30 秒的授权读取不一致窗口；正常失效目标为毫秒到亚秒级。
- 后续只有在性能数据证明必须启用授权 L1 时，才评估租户级权限版本屏障。

**落地实现（T-ACCESS-008，2026-08-21）**：

- **快照链路 6 目录**（`perm:effective-roles`、`perm:role-perm-snapshot`、`perm:type-value`、`perm:type-code`、`perm:condition-rules`、`perm:role-mutex-rule`）L2_ONLY + 10s（设计定案①）；操作定义不进缓存（`OPERATION_PERMISSIONS_BY_TYPE` 已随 T-PERM-113 退役，判定面每请求新鲜库读）；`ORG_VISIBILITY` 保持 L2_ONLY 60s。`PermCacheBoundaryValidator` 启动强制有效 L2 TTL≤10s（含 YAML 覆盖）。
- **剩余 TTL 回填**：`CacheService.beginRead` 令牌记录单调时钟起点（DB 读取前），`put(token,...)` 只写「读取起点 + catalog 有效 TTL」剩余 TTL、≤0 不写、批量/重试不重置；`put(..., Duration)` 单次有效 TTL 强制 cap catalog TTL。
- **缓存模式收敛**（T-ACCESS-166）：access-service 全册目录一律 L2_ONLY（含原 L1_L2 的 `DICT_TYPES`），无本地副本。原「普通 L1 跨实例失效广播」（RTopic `accessmesh:cache:l1-invalidate`）随 L1_L2 复合存储一并删除，跨实例一致只靠共享 L2；`access-service` 到 gateway 的权限变更发布/订阅通道不在其列，保持不变。
- **Gateway**：快照缓存迁统一 CacheService（L1_ONLY `gw:interface-admission-snapshot` 15s/50000——T-ACCESS-059 操作准入快照，schema 与旧目录隔离；`accessmesh.cache.catalogs` 运维覆盖）；失效粒度用户级精确（跟踪索引 + 在途回源注册表候选；索引缺失由快照 TTL 兜底）+ 租户级兜底（设计定案③）；失效先递增代际再清缓存（防旧回源复活窗口）；固定 fail-closed（fail-mode/open/stale-allow 删除）；`snapshot-load-deadline` 5s 全链路墙钟硬截止（重试共享截止、超时不写缓存 503）；`GatewayCacheBoundaryValidator` 启动强制 L1≤15s、截止≤5s。

<a id="operation-catalog-consistency"></a>
### 普通操作目录统一（已实施）

2026-11-01 确认，[T-PERM-113](../archive/2026-12-04/tasks/T-PERM-113.md) 于 2026-11-02 实施。普通最终判定复用本次执行已从数据库批量装载的新鲜操作目录（`freshOperations`，与 `resolveOperations`/准入同桶共享），与准入的目录来源保持一致；请求内保留首次读取记忆，不承诺在途请求与后续数据库提交线性化。

原 `OPERATION_PERMISSIONS_BY_TYPE` 的长 TTL 目录（查库旧值越过提交后失效再回填的窗口来源）已整体退役：目录条目、`QueryReadSupport.maskOperations`、写路径五处 evict 失效（create/update/deleteOperations、resource_type 创建预置、type-definition/remove 级联）与线格式约束同批删除；其他缓存目录与授权快照剩余 TTL 不变，未新增跨实例版本协调框架（当时的普通 L1 跨实例广播协议已随 T-ACCESS-166 删除）。缓存技能双副本已同步。

<a id="query-observation-boundary"></a>
### 查询规模与时间观测（已实施）

2026-11-01 确认目标，[T-PERM-114](../archive/2026-12-04/tasks/T-PERM-114.md) 于 2026-11-02 定稿（三项实现取舍同日用户拍板：观测阈值复用 `accessmesh.query.limits` 原键原默认、摘要补 tenantId 字段、失败执行同样输出摘要），[T-PERM-115](../archive/2026-12-04/tasks/T-PERM-115.md) 同日实施完毕。以日志观察实际批量和复杂查询负载，不再以内部计算数量或引擎执行时间阈值拒绝查询。本目标仅取代下表所列计算预算，其他独立校验保持。

| 当前 EngineLimits 字段 | 定稿去向 |
|---|---|
| maxItems（10000，含输入项与展开要求） | 只观测，不按此拒绝内部执行；外部 DTO 批量约束保留 |
| maxGrantRows（50000） | 只观测累计授权读取量，不新增 SQL 返回硬限 |
| maxClosureEntries（200000） | 只观测闭包规模，防环保留 |
| maxCandidatePairs（250000） | 只观测候选配对规模 |
| maxOutputEntries（250000） | 只观测输出规模；`outputReadLimit` 输出探测读取上限整体移除，`exclusiveScope` 去掉 limit 参数按真实范围全量读（不截断语义不变，契约 §12.6 专属范围叙述随实施订正） |
| maxAuditEvidence（10000） | 只观测证据数量，提交饱和按下方专属通道处理（T-ACCESS-151/152） |
| deadline（5s） | 只观测引擎耗时，不再抛执行时间预算异常；Gateway 自身回源截止不变 |
| maxContextDepth / maxContextNodes / maxContextCharacters | 保留输入边界（32 / 10000 / 262144），继续硬拒绝 |
| maxSnapshotRoutes / maxSnapshotBytes | 保留准入快照边界（10000 / 245760 字节），继续硬拒绝 |

**配置形态（2026-11-02 拍板）**：退役字段复用 `accessmesh.query.limits` 原键名与原默认值，语义由硬拒绝阈值改为 WARN 观测线（0=该项不告警）；保留字段语义不变。本仓 yml 无显式配置实例，Nacos 既有覆盖键零迁移、语义随版本说明更新。

**观测摘要（日志定稿）**：落点为 `QueryExecutionEngine.execute` 的 finally（与执行终态指标同点、RunState 释放前）；成功与失败执行各输出一条（失败摘要终态字段区分），任一原阈值触发时该次仅输出一条 WARN（含触发项清单）替代 DEBUG。字段：executionId、tenantId（2026-11-02 拍板增补）、输入项数与展开要求数、累计授权读取/闭包/候选/输出/证据数量、耗时毫秒、终态（SUCCESS / TECHNICAL_FAILURE / BUDGET_EXCEEDED）。结构化单行，不记录上下文内容、授权明细或凭证，不逐行打日志；计数和日志失败不得改变查询结果（沿用 GuardedQueryEngineMetrics 防御形态）。

**异常与指标分类**：`QueryBudgetExceededException` 与指标终态 `BUDGET_EXCEEDED` 收窄为仅保留边界（上下文三字段、准入快照两字段）超限时出现，对外仍技术失败 500+99999、不冒充 NO_PERMISSION；退役字段超阈不再是失败终态（只升 WARN）。契约总册 §25.4 执行容量叙述随实施订正，准入快照容量边界（§25.4 末段）不动。

租户隔离、权限/条件/互斥/继承与资源关系语义、非法组合校验、DTO 分页/批量约束、防环、Gateway 加载截止及其 30 秒授权陈旧预算保持；数据库或其他技术故障仍整体失败，不返回截断事实。保留不设置全局 SQL 超时的现有决定。T-PERM-115（2026-11-02）已按 [engine/implementation §3.11 实施清单](engine/implementation.md#implementation-query-observation-plan) 落地：退役字段 check 移除（计数与触发记录保留）、`outputReadLimit` 与 `exclusiveScope` limit 参数删除（SQL LIMIT 同批去除）、观测摘要接入 execute 终态路径、`BUDGET_EXCEEDED` 收窄为保留边界语义、配置键语义注释更新；保留边界（上下文/快照）超限仍按独立保护处理，不误写成已撤除全部限制。

## 8. 任务、异步与审计

### 8.1 多实例任务协调

- **写前校验与注册观测（T-ADMIN-032，2026-10-04 确认）**：create/update 在持久化与撤旧调度前用 Spring `CronExpression` 校验，非法返回 10602。合法配置遇到本实例注册失败时，保留数据库启用配置，由现有 60 秒对账重试；详情/分页展示带实例标识的本地注册状态，不将单实例故障写成全局停用，不增加数据库状态或告警框架。字段定义见契约 §17.3。

- 同一计划触发使用稳定的数据库执行键（例如 `jobId + scheduledTime`）和唯一约束。
- 通过 `lease_owner`、`lease_until`、状态和原子抢占保证同一时刻最多一个活动执行者。
- 长任务续租，实例故障后允许其他实例接管。
- 任务处理必须幂等；外部副作用携带执行键。
- 语义为“最多一个并发执行者 + 失败后至少一次重试”，不承诺端到端 exactly-once。
- Redis 不承担任务正确性。
- 仅为旧内部同步兜底的维护任务随同步子系统一起删除；外部同步仍需要的维护任务才保留。

**落地实现（T-ACCESS-009，2026-08-21，7 项设计定案）**：

- **执行键**：`job:{jobId}:{yyyyMMdd'T'HHmmss}`（计划触发时刻秒级截断）；手动触发为 `job:{jobId}:manual:{epochMilli}-{UUID}`（独立执行，不与计划执行竞争，UUID 防同毫秒并发触发碰撞）。`JobServiceImpl` 通过 `ExecutionKeyCronTrigger` 在 Trigger 计算时捕获本轮触发时刻传入执行编排。cron 按 JVM 时区计算，JVM 默认时区由 common `UtcTimezoneEnvironmentPostProcessor` 启动即强制 UTC（§16，2026-08-25 起），**各实例天然同时区（项目约定，不做跨时区支持）**。多实例继续各自触发 Spring Scheduler；正确性全部由 `sys_task_execution` 的原子条件 SQL 承担（`SysTaskExecutionMapper.xml`：`tryClaimExecution` INSERT ... ON CONFLICT（部分唯一索引推断）+ 条件 DO UPDATE ... RETURNING，租约判定/续租/完成全部以数据库 `now()` 为基准），Redis 不参与。
- **attempt 级 fencing**：`attempt_count` 同时是 fencing token——每次抢占原子递增并由 RETURNING 返回本次尝试号；续租与完成写回按「`lease_owner` + `attempt_count`」双条件判定。同实例接管自己的过期任务（owner 不变、attempt 递增）时旧尝试不能续租或覆盖新尝试的结果。
- **租约生命周期**：抢占（PENDING/FAILED 或租约过期才允许，且 `attempt_count < MAX_ATTEMPTS=3`）→ **抢占成功后立即启动后台续租（每 20s，租约 60s）——覆盖执行器排队等待期，排队超过租约期不会被误接管；执行线程出队后再做一次租约校验，丢失则跳过执行** → 条件完成/失败；SUCCESS 后不可再抢占。业务失败写回 FAILED 后由扫描器按「失败后至少一次重试」语义接管重试（同一执行键，attempt+1），超限后收敛终态。执行编排位于调度层 `JobServiceImpl`（DomainService 不承担线程池/调度编排，也不横向注入其他 DomainService）。**计划触发时重读数据库任务行**：已删除/已停用任务跳过执行、新 invokeTarget 即时生效；接管重试的计划时刻由执行键反解（`parseScheduledTime`，手动键为 null），不随尝试漂移。
- **多实例配置对账（设计定案：周期对账 + 触发时重读）**：任务 CRUD 只操作当前实例内存调度表；各实例经 `JobScheduleReconciler`（60s 周期）跨租户**单条批量查询**（`selectAllEnabledJobs`，§8.4.8 禁止按租户循环查询——启动加载同步迁移）重载启用任务并 diff 重调度。对账为**真 diff**——按已调度任务的 cron 快照跳过未变化项，不做每轮全量取消/重建；Trigger 先构造成功再取消旧调度，cron 非法时保留旧调度。**批量加载失败 = 全部状态未知**，本轮不做任何调度变更（含删除判定）——错过的计划触发不产生执行记录，接管无法补偿，临时数据库异常不得被解释成全部停用。配置漂移窗口约为对账间隔 60s + 单轮对账耗时；窗口内旧 cron 可能多触发一次（独立执行键、走完整租约/幂等治理），不引入实时广播（MQ）避免过度设计。
- **故障接管与失败重试**：`TaskLeaseTakeoverScheduler`（每实例 30s 周期，access-service 内保留的系统维护调度任务之一）先收敛超过 MAX_ATTEMPTS 的过期执行为 FAILED，再对可重试执行（RUNNING 租约过期 / FAILED 未超限）经 `JobService.takeoverExpiredExecutions()` 原子接管重试。**任务已删除/已停用或执行键无法解析的候选立即收敛（`abandonExecution` 按候选快照 fencing——status + attempt 匹配且不碰 SUCCESS、RUNNING 候选要求租约仍过期——读取后被其他实例抢占/完成的行不受影响；attempt 拉满后退出重试候选），防止僵尸记录每轮占据接管批次（ORDER BY updated_at LIMIT 20）导致有效重试饥饿**。扫描器自身多实例并发由 PostgreSQL 会话级 advisory lock（`pg_try_advisory_lock`，单连接内加锁/解锁，抢锁失败跳过本轮）协调（设计定案）——任务卡「数据库执行键竞争同一次计划执行」由被接管的任务执行本身承载，advisory lock 仅为扫描效率优化；锁不可用（非 PostgreSQL）时所有实例都扫描，正确性不受影响。
- **invokeTarget 真实执行（ARCH-DEBT-001 关闭）**：`JobInvokeDomainService` 反射调用 `beanName.methodName`。安全边界为 `@JobInvocable` 注解白名单（infrastructure.task，设计定案）——未标注的方法一律拒绝，防止任务配置指向任意 Bean 方法；**唯一受支持签名为单一 `TaskExecutionContext` 参数（设计定案：必须接收上下文——幂等键必有传递通道，无参签名拒绝）**（record：tenantId/jobId/executionKey/attemptCount/scheduledTime），**executionKey 即外部副作用幂等键**（手动键为 `job:{id}:manual:{epochMilli}-{UUID}`，UUID 防同毫秒并发触发碰撞），副作用方按键去重实现 at-least-once 不重复业务结果。业务异常去包装后原样传播。**代理兼容**：白名单注解与签名在 `AopProxyUtils.ultimateTargetClass` 目标类上解析（CGLIB 代理类生成的方法不携带目标方法注解，事务化任务 Bean 不能因此被误判未授权），调用经 `ClassUtils.getMostSpecificMethod` + `BridgeMethodResolver` 换回代理对象上可反射调用的方法，保留 `@Transactional` 等代理语义。
- **异步执行治理（设计定案：专用执行器）**：任务业务执行走 `accessTaskExecutor`（有界、命名前缀 `access-task-`，容量唯一来源 `application.yml access.task.executor.*`），与审计异步 `accessAsyncExecutor` 容量隔离。**拒绝语义：拒绝处理器记告警后必须抛 `RejectedExecutionException`（ThreadPoolTaskExecutor 转 `TaskRejectedException` 通知提交方），提交方停续租并写回 FAILED**——只记日志不抛会使已启动的续租永远续下去、任务永久 RUNNING 无法接管；未超限时由接管扫描按至少一次语义重试。执行线程显式绑定 `RequestContext.task(tenantId)` TASK 可信上下文 + TenantContextHolder，finally 清理，不继承调度/请求线程 ThreadLocal。**续租专用调度器**：`taskLeaseRenewalScheduler`（单线程、`removeOnCancelPolicy`）与共享调度器隔离——续租是正确性路径，共享调度器上的对账/接管扫描会同步做数据库 IO，阻塞超过租约窗口会停摆续租、误触发接管，破坏「最多一个活动执行者」。**声明任何 TaskScheduler Bean 都会使 Boot 的 TaskSchedulingAutoConfiguration 退让（@ConditionalOnMissingBean）**——只声明续租调度器会让全容器只剩一个单线程调度器（隔离失效且 `spring.task.scheduling.pool.size` 不生效），因此显式声明共享 `taskScheduler`（Bean 名保持 `taskScheduler` 供 @Scheduled 按名解析，池大小跟随 `spring.task.scheduling.pool.size`，设 2）；拓扑由 `TaskExecutorConfigTest` 经 ApplicationContextRunner 固化（两 Bean 互异、池大小正确）。
- **收敛删除**：无使用者的 `TenantAwareScheduled` 注解（common）与 `TenantScheduledAspect` 切面（admin/config）随本任务删除——静态任务的租户调度未来经 `sys_task_execution` 统一治理后再引入；按租户循环查询改为跨租户批量后，`TenantIdProvider` 接口（common）与 `AdminTenantIdProvider`（唯一消费者消失）一并删除。内部同步兜底维护任务已随 T-ACCESS-005 删除；gateway 的 `cleanupOrphanedMarkers`（60s）保持每实例本地执行——清理的是本实例内存中的孤立失效标记，属本地缓存治理（T-ACCESS-008），加数据库租约反而错误。
- **测试**：`TaskExecutionLeaseConcurrencyTest`（PostgreSQL Testcontainers，双实例以不同 lease_owner + 并发线程模拟；建表在 `@BeforeAll`——先于 Spring 上下文创建，因 `JobServiceImpl @PostConstruct` 会查 `sys_job`）覆盖并发抢占唯一赢家、续租仅持有者且仅当前尝试号、**同实例接管自己的过期任务被 attempt fencing 挡住**、过期接管 + 旧持有者不可覆盖、SUCCESS 不可重抢占、抢占超限阻断、FAILED 至少一次重试、**僵尸执行收敛（任务删除后 attempt 拉满不再候选）与 abandon 对并发抢占/SUCCESS 行的 fencing**、编排级幂等（同一执行键多触发只执行一次）与接管重试携带同一幂等键；单元测试覆盖拒绝与调度器拓扑（`TaskExecutorConfigTest`：拒绝转 TaskRejectedException、ApplicationContextRunner 验证共享/续租两调度器 Bean 互异且池大小正确）、对账编排（`JobServiceImplTest`：拒绝时停续租写 FAILED / 停用删除跳过 / 对账 diff 不重建 / **cron 变更替换调度** / 停用取消 / **批量加载失败保持现有调度**）、CGLIB 代理白名单解析（`JobInvokeDomainServiceTest`）、执行键构建与反解（`TaskExecutionDomainServiceImplTest`）。

<a id="login-audit-transaction-boundary"></a>
### 登录审计事务边界

2026-10-18 [T-ACCESS-117](../archive/2026-10-18/tasks/T-ACCESS-117.md) 已完成，Q-067 已收敛。租户密码登录由非事务外层编排持有自己的 TransactionTemplate 边界：租户解析、验证码、用户 FOR UPDATE 锁读、验密、状态检查、会话与标记创建保持在同一个登录事务中。事务提交或回滚完成、连接归还后，才同步调用既有 LoginLogDomainService 的 REQUIRES_NEW 审计。登录入口拒绝加入调用方已有事务，防止审计执行时仍占有上层连接。

原判定位置捕获当前请求的不可变审计字段，不在事务结束后重查身份或失败原因；请求内临时数据不包含密码或令牌。成功审计仅在登录事务正常返回时记录；认证拒绝保持原失败原因。若已形成成功记录，但事务完成向调用方抛出异常，改记 status=0、固定原因“登录事务未正常完成”，原异常继续传播。此规则不检测事务管理器内部未抛出的故障，不增加会话补偿机制。

审计写入及独立事务提交失败只告警，不覆盖登录响应或原认证异常。未知租户不构造虚拟 tenant_id。OAuth2 和平台身份的既有日志路径不因此异步化或改变事务语义。用户行锁必须覆盖会话创建，不能只锁读取语句或把 BCrypt 比对移到锁外；不在仍持连接的 finally/事务同步回调里直接写独立审计。

### 8.2 审计事务分级

部署任务定义同步与全任务调度对账由 `JobScheduleReconciler` 统一在启动就绪及每 60 秒执行，先同步定义、再对账调度；两个步骤分别记录失败，定义同步失败不阻断普通任务对账。此编排不增加独立周期扫描器（T-ACCESS-115）。

审计生命周期由 audit 能力包承载：三类租户日志的有界 CSV 导出复用响应脱敏；期限清理复用任务租约，经平台 DomainService 批量登记部署任务，租户域行锁与任务尝试行锁共同保护每批删除。配置默认关闭、启动读取，停用租户暂停；完整契约与部署参数见[API 契约 §16.7](access-service-api-contract.md#contract-section-16-7)。不增加归档存储，平台审计不纳入清理。


互斥证据提交器 QueryAuditCollector 在异步提交之前复制可信请求上下文的 requestId，保留与业务请求的关联。摘要固定段含 User 查询的 subjectUserId；Roles 查询仅标 subject=ROLES，不虚构用户或将被判定用户写成操作者。没有上下文时保留审计服务 UUID 兜底，M2M operator=null、尽力异步与角色对一小时去重语义保持（T-PERM-112）。

- `permission_change_log` 与权限事实变更位于同一事务，日志失败则权限变更回滚。
- `operation_log`、`sys_login_log`、`sys_job_log` 使用独立短事务，写入失败不回滚已成功的主业务，但必须产生错误日志和监控指标。
- 异步日志使用有界线程池；队列满时不得静默丢弃，应降级同步写入或明确告警。
- 缓存失效继续在主事务提交后执行，不与审计事务混合。

**落地实现（T-ACCESS-007）**：

- **module 三值化判定（按事务边界）**：`ACCESS` = 能力写编排（原 application 包 Write 服务形态，现为 user/org/menu 能力包 Write AppService）在单事务内同时写管理事实与权限投影（跨面编排，如用户创建连带权限投影）；`PERMISSION` = 权限面本体写（角色/资源/服务/条件/类型等）；`ADMIN` = 纯管理事实写（字典/配置/任务/通知/文件/机构等）。事件码统一大写 `{业务对象}_{动作}`（如 `USER_PASSWORD_RESET`、`SYSTEM_CONFIG_UPSERT`）。
- **唯一入口**：入口级操作日志统一由 `@OperationLog` AOP 切面记录（必填 `module`/`action`/`targetType`/`targetId`/`summary` 五属性；`targetType` 小写物理表名，批量操作用对应业务表名（如 `abstract_role`）且 `targetId=""`；逻辑对象码例外显式登记——`oauth2_token` 以 JWT（jti）+ Redis 黑名单存储、无物理表，`OAUTH2_TOKEN_REVOKE` 用该码标识；`summary` 必须为合法 SpEL，纯文本用单引号包裹）。**覆盖范围**：权限面 4 个 `*SyncAppServiceImpl`（AbstractRole/AbstractUser/ResourceEntity/UserRole）的 sync/fullSync 共 8 个写入口同样标注——module=PERMISSION（SYNC 边界）、action 大写事件码（如 `ABSTRACT_ROLE_SYNC`）、单条 sync targetId 用业务键（roleExternalId/subjectExternalId/resourceCode）、fullSync 留空、summary 记 `from {sourceService}`。**覆盖不再测试强制（T-ACCESS-025 收敛）**：原「public `@Transactional` 非 readOnly 方法必须标注」的包扫描强制断言与豁免登记机制（`EXEMPT_WRITE_METHODS`）已删除——写方法是否标注由写入口通用清单（project-rules §写入口通用清单）规范指导，存量注解不强制新增；`AppServiceOperationLogCoverageTest` 保留全域**已标注方法契约校验**（module 三值化/action 大写事件码/targetType ∈ 物理表名白名单（与 V1__init_schema.sql 同步）∪ 登记例外/summary 与 targetId 合法 SpEL），不再阻断未标注方法。注解 `@OperationLog`、切面 `OperationLogAspect` 与运行时上下文 `OperationLogRuntimeContext` 均位于 `audit.aop`（审计能力包，T-ACCESS-033 终态；原「注解 infrastructure.aop + 切面 permission.aop 分置」及其域边界论证已随能力包重组消失）。**切面定序**：`OperationLogAspect` 设 `@Order(Ordered.LOWEST_PRECEDENCE - 1)` 位于事务切面（默认 LOWEST_PRECEDENCE）外层——主事务提交成功后才记录，回滚时在外层 finally 记录失败并原样上抛；response_code 取公开信封 code，失败不伪记为成功 200。**operatorName 会话回填**：`AuthServiceImpl` 登录成功写 `operatorName` 到 Sa-Token 会话，切面读取回填；无会话调用（SERVICE/TASK/ANONYMOUS）为 null。**审计口径**：`NoticeAppServiceImpl.markNoticeAsRead`（用户自操作高频低价值已读标记，写 `sys_user_notice` 状态位）不标注 `@OperationLog`，已读事件经 `read_at` 列追踪。原 `@AuditLog` 切面及 `AuditLogController`（`/audit-log/**`，前端零引用）随收敛删除。内部动态日志（diff 快照、冲突通知）仍由 `AuditDomainService` 显式调用。
- **独立短事务**：`operation_log` 经 `AuditDomainService.asyncRecordLog` 异步写入（`@Async` 线程池 + `REQUIRES_NEW`）；`sys_login_log`、`sys_job_log` 经 `LoginLogDomainService`/`JobLogDomainService` 同步写入但 `REQUIRES_NEW`（登录/任务日志同步落库，主流程回滚不影响日志）。**登录日志完整回填**：`recordLoginLog` 收 `LoginLogEntry` record（tenantId/userId/username/loginType/clientId/ipAddress/userAgent/status/failReason）；IP/UA/请求 ID 由 `infrastructure.util.HttpRequestUtils` 从请求上下文集中提取（`X-Forwarded-For` 取首段，对齐 VARCHAR(64)/512 限长；经 Gateway 部署时该值=Gateway 重建单值（remoteAddr），T-GW-008，见 gateway.md §请求头清洗与客户端 IP 重建），`OperationLogAspect` 复用同源消除重复；loginType 大写 `PASSWORD`/`OAUTH2` 对齐 DDL 列注释（SMS 为历史值，短信登录端点已删除；历史 SMS 登录日志仍可查询）。**调用方兜底**：方法体不吞异常——REQUIRES_NEW 异常（含 Spring 代理层 commit 阶段的连接中断/rollback-only）自然传播，由 `AuthAppServiceImpl.safeRecordLoginLog` / `JobAppServiceImpl.executeJob` finally 统一 try-catch 兜底，日志失败仅告警不阻断。
- **参数不入库（T-ACCESS-025 收敛）**：`OperationLogAspect` 默认不再序列化方法参数/请求体——`operation_log` 只保留租户、操作者、动作、目标（targetType/targetId）、结果摘要（summary）、耗时与请求上下文（requestId/ip/requestUrl）；`request_body` 列停用恒 NULL，`OperationLogEntry` 不再承载该字段。操作日志记动作与目标、不记载荷；载荷级审计由 `permission_change_log` 等专用强事务日志承载（同节上方分级口径）。高风险操作摘要复用现有机制：`@OperationLog.summary` SpEL 属性与 `OperationLogRuntimeContext.setSummary()` 运行时覆盖，只记录对象 ID、动作、结果——密码、OAuth2 客户端密钥等凭证即使脱敏也不进入摘要；不新增摘要 Provider、策略接口、白名单注册表或注解属性。原「按调用作用域登记精确敏感字段」机制（`OperationLogRuntimeContext.markSensitiveField`，OAuth2 授权码 `code`、密钥类 `configValue` 场景）随序列化删除一并移除。`SensitiveDataUtils`（infrastructure/util）由 T-ACCESS-085 在审计读取面复用：JSON 敏感键及文本手机号/邮箱脱敏，保留普通用户名/IP和原始记录；原载荷写入冻结边界不撤销。**请求头限长**：`request_id`/`ip_address` 对齐 VARCHAR(64) 截断，`X-Forwarded-For` 取首段（经 Gateway 部署时=Gateway 重建单值，T-GW-008）。**匿名安全写租户解析**：`OperationLogAspect.resolveTenantId` 解析顺序为 ① `OperationLogRuntimeContext.setTenantId`（方法体内显式登记，覆盖匿名认证派生端点——OAuth2 token/refresh/revoke 从授权码/刷新令牌/JWT 载荷解析租户后登记）；② 方法参数 `tenantId`（匿名上下文经方法参数携带租户的写入口；历史示例 lockUser 已随 T-ADMIN-022 临时锁定不落库删除，解析能力保留）；③ `TenantContextHolder`。三者皆空的纯匿名端点该条操作日志跳过并告警（不写 `tenant_id=null` 违反 NOT NULL）。OAuth2 签发/刷新/撤销均经 runtime override 正常落 `@OperationLog`（OAUTH2_TOKEN_ISSUE / _REFRESH / _REVOKE）；登录（成功及失败）由 `sys_login_log`（loginType=OAUTH2）承载，失败尝试在租户可解析时写 status=0、不可解析时跳过并告警。
- **有界线程池降级**：`AsyncConfig` 线程池容量参数唯一来源 `application.yml spring.task.execution.pool`（运维可调，代码不设硬编码容量）；executor 注册为 `@Bean("accessAsyncExecutor")` 由容器管理初始化/销毁生命周期，`getAsyncExecutor()` 返回同一实例。拒绝处理器等价 JDK `CallerRunsPolicy`：线程池已关闭（应用停机）时丢弃不再执行，否则调用者线程同步执行 + 告警日志（不丢失）。监控以错误/告警日志呈现，不引入 Micrometer。

**落地实现（T-ACCESS-014，2026-08-22；强制覆盖断言已随 T-ACCESS-025 删除）**：

- **强制覆盖已收敛（T-ACCESS-025）**：原 admin/application 域与 permission 域同口径的「public `@Transactional` 非 readOnly 写方法必须标注 `@OperationLog`（或登记豁免）」包扫描强制断言（含 `EXEMPT_WRITE_METHODS` 豁免清单与失配校验、类数下限防漂移）已随操作日志收敛删除——存量标注不强制新增，仅保持已标注语义（全域已标注方法契约校验继续生效）。写方法是否标注由写入口通用清单（project-rules §写入口通用清单）规范指导。历史豁免项 `NoticeServiceImpl#markNoticeAsRead` 的口径见上方「审计口径」。
- **无事务方法不强制（按事务边界判定，防双重记录）**：`MenuServiceImpl`/`OrgServiceImpl`/`UserOrgServiceImpl` 的 Controller 直连写方法为委托门面（无 `@Transactional`），审计由事务边界的 `*WriteAppServiceImpl` 承载，门面重复标注会产生双重 `operation_log`；`AuthServiceImpl` login/logout 会话操作由 `sys_login_log` 承载（§8.2 登录日志口径）；`application.query.impl` 三个查询服务全部 `readOnly=true` 无写方法；`OAuth2ServiceImpl`/`JobServiceImpl` 已标注但非事务的方法（token/refresh/revoke、trigger）继续由全域已标注方法契约校验覆盖。实施核验：三包既有写方法已全部标注或按审计口径不标注（`markNoticeAsRead`），无补标、无主代码变更。

<a id="query-evidence-submission"></a>
### 判定证据专属提交目标（已采纳，2026-11-09 交付）

2026-11-01 确认，验证与实施分别由 [T-ACCESS-151](../archive/2026-12-04/tasks/T-ACCESS-151.md)、[T-ACCESS-152](../archive/2026-12-04/tasks/T-ACCESS-152.md) 承接。冲突判定证据采用专属小型有界异步提交通道，线程池饱和或关闭时放弃本次提交并告警、计入既有证据失败指标，绝不在鉴权调用线程同步落库。保留尽力语义，不承诺补偿重试或持久必达；不新增 MQ、独立数据源或可靠消息平台。

普通 `operation_log` 继续采用原有有界池与 CallerRuns；登录/任务日志及同事务权限事实变更审计保持各自可靠性边界。原共享池同步降级规则的适用范围据此收窄，不能再用于判定证据。**T-ACCESS-152 已交付（2026-11-09）**：查询证据经 `asyncRecordQueryEvidence` 专属池提交，饱和/停机拒绝异常同步抛回 `QueryAuditCollector` 承接（角色对去重标记回滚＋失败指标）；容器轨实测饱和拒绝 8ms 返回、调用线程零第二连接获取（对照 CallerRuns 形态见下段），专属池正常/饱和/停机三场景见 [AuditSaturationPgIT](../../access-service/src/test/java/cn/ac/fage/accessmesh/access/audit/AuditSaturationPgIT.java)。

**专属通道设计定稿（T-ACCESS-152，2026-11-09 容量拍板后归档，先于实施）**：

- **用途与边界**：专属池仅承载冲突判定证据提交（`QueryAuditCollector` 根级提交口的 CONFLICT_DETECTED 行，经 `AuditDomainService.asyncRecordQueryEvidence`——与 `asyncRecordLog` 同构的 `@Async("queryEvidenceExecutor") + REQUIRES_NEW` 独立短事务，共享同列截断与 requestId 兜底）。普通 `operation_log`（入口级 `@OperationLog`、网关拒绝审计、规则冲突通知）继续走共享 `accessAsyncExecutor` 与 CallerRuns，可靠性边界不变。
- **生命周期**：独立配置类注册 `@Bean("queryEvidenceExecutor")`，容器统一管理初始化/优雅关闭（对齐 `accessTaskExecutor` 先例，T-ACCESS-009）。
- **饱和/关闭处理**：拒绝即告警并抛 `RejectedExecutionException`（Spring 转 `TaskRejectedException` 同步抛回提交方）——无 CallerRuns，鉴权线程绝不同步落库；提交方（`QueryAuditCollector`）既有 catch 承接：角色对去重标记回滚（窗口内允许重试）＋`evidenceSubmissionFailed` 计数＋ERROR 日志。worker 线程的连接获取等待按 151 拍板①保留尽力而为（等满 connection-timeout 放弃＋告警计失败），不另设独立短超时。
- **容量（2026-11-09 用户拍板，sys_job 池同数值）**：core=2 / max=4 / queue=100，配置键 `access.query-evidence.executor.*`（application.yml 唯一来源，运维可调，代码 `@Value` 带同值默认）。依据：证据为异常状态信号（正常负载≈0）且角色对 1h/JVM 去重；max worker 数＝证据通道最大连接占用（4/10 Hikari 连接，提交线程 0 占用）；queue=100 吸收单次批量 execute 冲突突发，DB 饱和时快速打满放弃是保护行为（尽力语义）。
- **Hikari 显式化（151 拍板随本卡执行）**：application.yml 写出 `maximum-pool-size: 10` / `connection-timeout: 30000`（毫秒；Spring Boot 默认原值显式化＝10 连接/30s 获取超时，运维可见、Nacos 可覆盖。注意该属性绑定 Hikari 毫秒 `long`，非 Duration 类型，`30s` 写法不可绑定），证据通道容量与连接池的容量关系由此显式可见。

**饱和验证结论（T-ACCESS-151，2026-11-04 实测收口）**：共享池现状下真库实测四场景——异步正常路径外层事务连接保留、证据经池线程以 REQUIRES_NEW 第二连接独立提交（外层回滚不吞证据）；CallerRuns 降级时鉴权线程同线程双连接（实测第二连接获取等待 14ms＋双连接持有重叠 ~7ms，鉴权线程被同步落库阻塞时长随池状况增长）；池饱和时第二连接有界等待（实测 27ms 全程在释放前阻塞）、连接释放后即时获得；全饱和下提交等满 connection-timeout 后失败，证据按尽力而为丢失并 ERROR 告警，业务事务完全隔离。实测数据、同型提交路径盘点与生产触达条件见[验证证据](../archive/2026-12-04/tasks/evidence/architecture-boundary-remediation/T-ACCESS-151/verification.md)。随验证拍板两项（2026-11-04）：① T-ACCESS-152 验收句「饱和场景不再造成连接等待/响应阻塞」取**最小口径**——消除的是 CallerRuns 形态的鉴权线程同步落库与同线程双连接占用；专属通道 worker 线程的连接获取等待保留为尽力而为（等满 connection-timeout 后放弃＋告警计失败），不另设独立短超时。② 饱和失败首例叠加的异常翻译再取连接（mybatis 异常翻译器首次解析读 `DatabaseMetaData`，从同一饱和池再取一条连接再等满超时；进程级一次性，生产默认 30s 超时下首个饱和失败总时延可达 ~60s，线程占用同长）登记为**已知边界**，不纳入 T-ACCESS-152 修复范围。生产池形态事实：Hikari 仓库内无显式配置（Spring Boot 默认 10 连接/30s 获取超时），容量显式化随 T-ACCESS-152 容量核对执行。

## 9. API、SDK 与生态切换

- 除 §4.3 明确退役的内部同步管理接口外，保持现有 POST + JSON Body、HTTP 路径、DTO、统一响应体和错误码分段；`/admin/sync-task/*` 不属于兼容范围。
- 错误码按编号段归属：`1xxxx` 承载管理面语义错误（用户档案/组织/菜单/字典/通知/文件/任务/认证等），`2xxxx` 承载权限面语义错误（角色/授权/资源/类型/条件/域/同步投影等）；跨面编排错误按对外入口所属面取码，与两面无关的公共技术失败使用 `9xxxx`（common GlobalErrorCode）。不得为 `access-service` 新增 `4xxxx` 段，也不得重编号既有错误码。**（T-ACCESS-038，2026-09-13 落地）**原 AdminErrorCode / PermissionErrorCode 两枚举已合一为单册 `infrastructure.enums.AccessErrorCode`（合类不合号：编号段原值保留、零重排）；**能力无专属段**——同一能力包可同时承载两段语义的错误（如 user 能力包管理轨 `1xxxx`、同步轨 `2xxxx`），新增码按错误业务语义选段；同名异号碰撞三组（USER_NOT_FOUND/USER_ALREADY_EXISTS/INVALID_PARAM）以 `ADMIN_`/`PERM_` 段前缀消解，编号对与各自调用方语义原样保留（基线映射与分段断言载体=ErrorCodeContractTest）。
- T-ACCESS-042 起 URL 单命名空间：`/api/access/**`（含登录族）单路由 `lb://access-service`，无 StripPrefix（`/admin/**`、`/perm/**` 外部前缀与 auth-routes 直通路由退役）。
- `perm-sdk` 继续作为外部客户端，Feign 目标从 `permission-center` 改为 `access-service`。
- access 内部代码禁止通过 `perm-sdk` 或 Feign 调用自身。
- `serviceCode`、服务配置、资源映射、owner code、缓存失效载荷、日志和指标中原本代表两个旧服务的值立即统一为 `access-service`；不保留历史别名。
- 外部业务服务自己的 `sourceService` 仍使用其已验证服务身份，不统一改成 `access-service`。

**落地实现（T-ACCESS-010，2026-08-22，4 项设计定案）**：

- **Gateway 路由合并（设计定案①）**：T-ACCESS-010 曾将 `/admin/**` 与 `/perm/**` 合并为一条路由（StripPrefix=1）；T-ACCESS-042 起单命名空间 `id=access-service` 路由改为 `Path=/api/access/**` 无 StripPrefix（`metadata.serviceCode=access-service`，auth-routes 直通路由随登录族并入统一路由退役）；`gateway.permission.service-url` 默认值切换为 `lb://access-service`（`GatewayProperties` 与 YAML 同步）。路由契约由 `GatewayApplicationConfigTest` 固化：2 条路由（access-service/example-service，T-ACCESS-042 起 auth-routes 负向断言不得存在）、路由的 Path/serviceCode 与无 StripPrefix、以及旧服务名不得出现在路由 id 或发现目标（负向断言）。
- **perm-sdk（设计定案②③）**：`PermissionFeignClient` 的 `@FeignClient` name 切换为 `access-service`，`@PostMapping` 路径契约由 `PermissionFeignClientContractTest` 封闭清单固化（含 POST + 单一 `@RequestBody` 形态断言，T-ACCESS-081 仅为四运行时查询增加显式凭证头重载），证明切换不产生契约漂移。`SyncTaskFeignClient`（admin-service S5 内部同步调度器定制、Map 请求体、仓库内无使用者）删除；其封装的 sync/full-sync 端点对外部服务继续由服务端保留，外部服务按需经 `PermissionFeignClient` 或自行调用。SDK 当前由 `FeignCredentialInterceptor` 对运行时查询与同步精确端点注入服务凭证，旧共享密钥注入器已随 T-ACCESS-079/080 退役；内部平台互信密钥不分发给业务 SDK。
- **旧名清理（设计定案④全量清理）**：主代码/测试的 Javadoc 与日志文本、Micrometer 指标 description（`gateway.perm.unreachable` 等 3 项）、测试 serviceCode 数据（统一中性值 `example-service`）、前端 mock/src 注释与 `serviceCode` mock 值（注册服务列表两条旧服务记录合并为一条 `access-service`）全部更新；`GatewayApplication` 侧无 `@LoadBalanced RestTemplate` 残留（无使用者的 `RestTemplateConfig` 已删除）。权威 DDL 的表注释中"admin-service 事实源"更新为"access-service admin 域事实源"（2026-09-14 T-ACCESS-041 起表注释为「管理面事实源」）。**保留项**：`LocalProjectionOwner.LEGACY_ADMIN_SOURCE="admin-service"`（安全拒绝列表值，外部 sync 冒充旧来源仍被拒绝，含 `LocalProjectionGuardTest`/`AbstractUserSyncAppServiceTest.shouldRejectInternalSourceService` 负向断言）；`docs/design/access-service-api-contract.md`（契约总册） 等真实文档路径引用（T-ACCESS-012 重基线处理）；归并历史陈述（如 `AccessServiceApplication` Javadoc）。
- **部署单元**：根 Maven 聚合自 T-ACCESS-001 起即不含旧模块，本任务核验无旧启动类/运行配置/源码目录/docker-compose 残留（仓库无容器编排文件，AGENTS.md 基础设施命令示例不涉及服务名）；`common/GlobalErrorCode` 错误码分段注释更新为管理域/权限域措辞，分段值不变（该代码注释沿用旧两域词汇至今——代码注释面不在 T-ACCESS-041 文档口径清扫范围，存量观察登记见 T-ACCESS-041 任务卡）。

## 10. 验收门禁

归并至少通过以下门禁：

- Java 21 全量构建、单元测试和 Spring Context 启动通过，无 Bean 名冲突。
- 空 PostgreSQL 可一次执行最终 DDL，表、索引、约束和种子数据正确。
- 除退役的 `/admin/sync-task/*` 外，原 admin 与 permission HTTP 契约回归通过；退役接口必须无法路由或返回明确的不存在响应，且不得残留 Controller 映射。
- 错误码扫描测试证明既有管理面 `1xxxx`、权限面 `2xxxx` 码值保持兼容，`9xxxx` 只由公共错误定义，合并册内及与公共枚举间无重复码，且不存在新增 `4xxxx` 业务错误码。
- 故障注入证明管理事实、权限投影与强事务审计能够整体回滚。
- 安全测试覆盖租户串扰、伪造请求头、服务身份冒充和同步所有权。
- 两个 `access-service` 实例共享 PostgreSQL/Redis 时，授权失效满足 30 秒上限，普通 L1 能跨节点失效。
- 缓存故障测试覆盖上游授权 L2 接近 10 秒过期时、Gateway 快照回源被注入接近 5 秒的全链路延迟后再回填 15 秒 L1 的边界，证明最坏陈旧窗口仍不超过 30 秒；回源超过 5 秒时必须验证不写缓存并返回 503。
- 陈旧回填并发测试用闩锁制造“旧授权读取开始 → 权限事务提交并失效 → 旧读取完成并尝试回填”，验证回填仅获得从读取起点计算的剩余 TTL，预算耗尽时不写缓存，且批量与重试不能重新获得完整 TTL。
- Gateway 权限回源不可达时固定返回 503；代码与配置中不存在 `open`、`stale-allow` 或可切换的 `gateway.permission.fail-mode`。
- 多实例任务不存在同一执行键的并发执行，故障接管和幂等重试通过。
- 架构测试证明跨域依赖只出现在允许的 application/query 边界。（归并验收门禁历史口径，T-ACCESS-001~012 时代；现行边界规则见 §3 能力包口径，断言重建设计见 capability-structure §8.4。）
- 非归档代码、配置和有效设计中不存在可运行的旧服务、旧数据库或内部同步链路残留。

## 11. 演进方向（非本阶段约束）

完成模块化单体并获得运行数据后，可以按独立任务评估：

- 将重复的领域模型进一步扁平化。（**已立项启用**：两域能力包融合，capability-structure 承接——T-ACCESS-032~041，2026-09-13。）
- URL 路径风格统一（admin 裸路径 vs perm 前缀路径）——已知问题登记 [docs/pending-problems.md](../pending-problems.md) Q-001，后续单独改。
- 在授权读取需要 L1 时引入租户级权限版本屏障。
- 首次正式部署前引入数据库版本管理工具，并以 `access-service.sql` 作为 V1 基线。（**已落地**：Flyway 以 `V1__init_schema.sql` 为基线——T-ACCESS-163。）
- 根据查询与变更热点细化缓存、权限版本和任务分片粒度。
- 时间类型全面改 `OffsetDateTime`/`Instant` 携带时区（97 个 TIMESTAMPTZ 列 + 全部实体/DTO 改型）：T-ACCESS-024 以「`LocalDateTime` 全链路 UTC 墙钟」止血档（§16）闭合正确性风险，改型属改动量与收益不匹配的可选演进，多时区部署需求出现前不启动。

## 12. 主体身份模型（B-lite 终态，T-ACCESS-016 定稿）

> 本章是主体身份的唯一权威（2026-08-23 定稿，T-ORG-001 已落地实施）。§4.2「门禁主体（两套 ID 空间）」描述的 `sys_user.id → abstract_user.id` 转换要求由本章取代：统一后操作者 ID 即主体 ID，不再需要任何运行时转换（原 `OperatorSubjectResolver` 与引擎 `resolveOperatorSubjectId` 已删除清零）；引擎门禁 API 形态归 T-PERM-042（见 permission-center implementation §3.1）。

### 12.1 终态规则

- `abstract_user.id` 是**唯一主体 ID**（"谁"）。本地用户 `sys_user.id = abstract_user.id`（数值一致，同一 Long）；外部同步主体仅有 `abstract_user` 行，业务键 `external_id` 同步链路不变（§4.2）。
- 统一承载主体 ID 的位置（对外形态不变，仍为同一 Long）：Sa-Token 会话 `loginId`、`AccessRequestContext.operatorId` / `OperatorContext`、审计戳记 `createdBy/updatedBy/deletedBy`（含 `operation_log.operator_id`、`sys_login_log.user_id` 等）、`user_role.abstract_user_id`、`perm:effective-roles` 等主体键缓存的标识符。
- `OperatorSubjectResolver` 与 `PermQueryEngine.resolveOperatorSubjectId` 已随 T-ORG-001 **删除**（原约 80 处调用分布于 18 个生产文件，含 Javadoc 全量清零）。统一后引擎门禁的操作者参数就是主体 ID，禁止再出现任何 ID 空间转换层。
- 统一后保留的两个 ID 属不同概念，不视为重复设计：主体 ID（`abstract_user.id`/`sys_user.id`，"谁"）与 `resource_entity.id`（"哪条授权资源记录"）。二者的边界与业务编码语义见 §12.3。
- 缓存框架与 catalog 零修改：主体键缓存（`perm:effective-roles` 等）本以 `abstract_user.id` 为标识符，统一后数值与键格式均不变；不做 evictAll 迁移或兼容键，空库重建 runbook 含清理开发/验收 Redis 实例（T-ORG-001）。

### 12.2 ID 分配机制（abstract_user 唯一 ID 源）

采用 **`abstract_user.id` 作为唯一 ID 生成源**，不新建序列：

- `abstract_user.id` 保持 `BIGSERIAL` 自增不变。
- `sys_user.id` 由 `BIGSERIAL` 改为普通 `BIGINT PRIMARY KEY` 列（去自增，T-ORG-001 已落地权威 DDL），插入时显式赋值；实体侧 `SysUser @Id(keyType=None)` 与 `AbstractUserMapper.insertWithExplicitId` 使显式 id 随 INSERT 落库（Flex `KeyType.Auto` 会忽略已设置的 id）。
- 本地用户创建在同一事务内按**序列预取**闭环执行（`abstract_user.external_id NOT NULL` 且终态要求其等于主体 ID，不能先插行再回填）：
  1. `SELECT nextval(pg_get_serial_sequence('abstract_user','id'))` 预取主体 ID `N`；
  2. 显式 `INSERT abstract_user(id = N, external_id = N.toString(), user_type = LOCAL_USER, ...)`（serial 列显式插值合法，`GENERATED BY DEFAULT` 语义）；
  3. `INSERT sys_user(id = N, ...)`。
- 外部主体仅插 `abstract_user`（自增取号，`external_id` 为外部业务键），与本地用户共用同一生成源，天然不碰撞——"先创建外部主体、再创建本地用户"（T-ORG-001 验收口径）与反向顺序均不会碰撞。
- **取舍说明**：备选方案是"用户主体专用共享序列"（新建独立 sequence，两表均显式 `nextval` 取号，插入顺序自由）。不采用的原因：多一个表外序列对象成为第三个"影子权威"，两表都要改显式取号，而其唯一收益（插入顺序自由）在单库强事务编排层（§4.2 `access.application` 同事务写链）下没有实际调用方需要。预取既有序列的代价——两表插入共用同一次取号——已由 T-ORG-001 在用户创建写链路落实：`LocalProjectionDomainService.createLocalUserSubject`（预取 + `abstract_user(id=N, external_id=N)` + USER 资源投影）先行，`UserWriteAppServiceImpl.createUser` 以同一 N 显式插 `sys_user(id=N)`，`external_id` = 主体 ID 的投影语义不变；投影缺失补建分支维持自增取号（统一后正常链路不可达，2026-08-23 设计定案）。
- 不做在线数据迁移（未上线、空库重建模式）；不引入全局对象 ID 中心、全平台共享序列或 ID 包装类型双轨。

### 12.3 业务编码语义与 `resource_entity.id` 边界

- `resource_entity(USER).code` = 主体 ID 字符串化（`subjectId.toString()`）；`resource_entity(ROLE).code` = roleId 字符串化（`abstract_role.id.toString()`）。二者是实例级授权的业务编码（`resourceCode`），由 USER/ROLE 全写路径同事务投影维护（T-ACCESS-019 已落地 2026-08-23：管理面 user 能力 `UserWriteAppService`（既有）与权限面 `RoleManageAppService`/`UserManageAppService` 的 create/update/move/remove/启停全量经 `LocalProjectionDomainService` 维护投影；ROLE 投影 `parent_id` 镜像角色树且父投影缺失 fail-closed 回滚；`abstract-user/update` 门禁实例级（T-ACCESS-034 USER 轨细码化：name/extra 查 `USER:UPDATE`、enabled 查 `USER:ENABLE`，`deleteUsers` 查 `USER:DELETE`——原 `USER:MANAGE@subjectId` 已退役）。范围口径：外部 `/api/access/**/sync|full-sync` 三入口不产投影、亦无缓存失效登记，为登记遗留——外部主体的 USER 资源按 §4.3 由外部经 resource-entity sync 自行维护，`UserRoleSync` 缓存失效缺口见 T-ACCESS-019 任务卡遗留节）。
- **`resource_entity(TYPE_DEFINITION).code` = 复合业务键 `{typeKey}:{typeCode}`（T-PERM-051，2026-09-05 定案）**：typeCode 仅 `tenant+type_key` 内唯一（种子 user_type 与 resource_type 均有 USER/SERVICE 同名行），裸 code 跨族撞 `uk_resource_entity`，故以复合键消歧；格式构造唯一入口 `BusinessKeyUtil.typeInstanceBusinessKey`（golden 锁）。投影由 type-definition 写路径同事务维护（create 联动 / name 变更同步 / 软删级联投影行与投影行下授权行）+ bootstrap 自愈补种（存量种子行，幂等）两条事实链产出（类型所有权 SYNC+access-service，见 §4.3）；无树形语义（parent 恒 null、status 恒启用）。实例级门禁（list 第二段 / detail / update / remove 批量）全部按该复合键编码轨判定（经 `hasPermissionByCode`/`getDeniedResourceCodes`，投影缺失的键 fail-closed 计入拒绝）；`resource_entity.code` 列宽 256 即为容纳最坏 64+1+64=129 复合键而加宽（2026-09-07 用户定案）。
- **`resource_entity(CONDITION).code` = 条件业务键 code（T-PERM-048，2026-09-11 定案）**：条件 code 在 `uk_permission_condition(tenant_id, code)` 租户内唯一（不像 typeCode 仅 type_key 内唯一），投影 code 直传无需复合键（无拼接不涉 BusinessKeyUtil 构造）；投影 status 镜像条件 enabled（授权侧资源树查询显式 enabledOnly=true 时停用条件自动隐出，过滤由调用方参数决定——契约 §12.1）、parent 恒 null。仅 source=MANAGED 条件投影（INLINE 内联条件不投影）；实例级写门禁 CONDITION:UPDATE/DELETE@{code}（create 维持类型级）经该投影编码轨判定，scope_all 存量授权天然覆盖全部实例零破坏。
- **`resource_entity.id` 边界**：USER/ROLE 等业务对象门禁与跨服务 SDK **不得使用** `resource_entity.id`，统一使用业务 code/externalId；权限面内部及直接管理资源实体的后台接口（资源树、API 映射、资源依赖、权限树等 `resource_entity` 自身的管理链路）允许继续使用，现有 `ApiMappingResp`/`ResourceDependencyResp` 等契约不因此重构（原 `ResourcePermissionTreeResp` 已随 T-PERM-059 删除，2026-09-10）。
- 引擎门禁按业务编码判定的契约（`hasPermissionByCode`/`getDeniedResourceCodes` 等）以 `engine/implementation.md` §3.1 为准。

## 13. 资源类型注册表（T-ACCESS-016 定稿）

> 本章是资源类型命名与 `type_value` 分配的唯一权威（2026-08-23 定稿）。DDL 种子实际重编、双常量合一与全量代码/前端切换归 T-ACCESS-018；本注册表同时是其实施契约。退役码值不复用（T-ACCESS-018 已拍板：旧类型码直接删除，沿用 ErrorCodeContractTest 退役清单模式登记）。

### 13.1 收敛映射定稿

| 旧类型（type_value）          | 终态类型（type_value） | 说明                                       |
| ----------------------------- | ---------------------- | ------------------------------------------ |
| `ADMIN_USER`(16)              | `USER`(6)              | 用户管理门禁并入既有外部用户类型 USER      |
| `ADMIN_ROLE`(18)              | `ROLE`(5)              | 角色管理门禁并入既有角色类型 ROLE          |
| `ADMIN_MENU`(19)              | `MENU`(1)              | 菜单管理门禁并入既有菜单类型 MENU          |
| `ADMIN_CONFIG`(22)            | `SYSTEM_CONFIG`(11)    | 系统配置门禁并入既有类型 SYSTEM_CONFIG     |
| `ADMIN_ORG`(17)               | `ORG`(29，新值)        | 组织/岗位管理门禁收敛为 ORG；退役值 17 不复用，ORG 取当前最大值 28 之后的新值 29 |
| `ADMIN_SYNC_TASK`(28)         | —（删除）              | 内部同步子系统已退役（§4.3），类型与种子一并删除 |

- **不改名**（无重复对象的类型，防止范围扩大）：`ADMIN_DICT`(20)、`ADMIN_DICT_DATA`(21)、`ADMIN_OAUTH2_CLIENT`(23)、`ADMIN_NOTICE`(24)、`ADMIN_FILE`(25)、`ADMIN_JOB`(26)、`ADMIN_ORG_TREE_CONFIG`(27)。
- **退役 type_value 段不复用**：16、17、18、19、22、28 从种子中消失，后续新类型取现用最大值 +1 顺延分配，禁止复用退役值（防新旧语义在同一 `tenant_id + type_key` 内产生隐性撞值）。
- **终态 resource_type 全表**（`tenant_id=1`；权威以 schema 种子为准）：`MENU`(1)、`BUTTON`(2)、`API`(3)、`DATA`(4)、`ROLE`(5)、`USER`(6)、`RESOURCE`(7)、`SERVICE`(8)、`DOMAIN`(9)、`TYPE_DEFINITION`(10)、`SYSTEM_CONFIG`(11)、`OPERATION`(12)、`CONDITION`(13)、`CONFLICT_RULE`(14)、`DEPENDENCY`(15)、`ADMIN_DICT`(20)、`ADMIN_DICT_DATA`(21)、`ADMIN_OAUTH2_CLIENT`(23)、`ADMIN_NOTICE`(24)、`ADMIN_FILE`(25)、`ADMIN_JOB`(26)、`ADMIN_ORG_TREE_CONFIG`(27)、`ORG`(29)、`OPERATION_LOG`(30)（T-PERM-025 审计分离新增）。

### 13.2 user_type 与 role_type

- `user_type`：`USER`(1，外部人员)、`SERVICE`(2，外部服务)、**`LOCAL_USER`(3，原 `ADMIN_USER` 更名，值不变)**。更名后语义为**主体来源**（本地/外部），不再兼任资源类型；`subjectTypeCode` 对外值与 `abstract_user` 投影定位同步更名，无兼容别名——旧名经类型解析失败直接拒绝。§4.3 保留业务键的 subject 侧随之更名 `LOCAL_USER`；resource 侧取消类型级保留、本地投影行改按所有权保护（见 §4.3 终态注记）。
- `role_type` 不变：`ORG`(1)、`POSITION`(2)、`PERSONAL`(3)、`GROUP_ROLE`(5)、`BASIC_ROLE`(6)。`role_type.ORG=1` 与 `resource_type.ORG=29` 属不同 `type_key`，唯一性约束按 `tenant_id + type_key` 判定，不冲突。
- `type_value` 终值分配表以 `access-service/src/main/resources/db/migration/V1__init_schema.sql` 文件头注释为准。

### 13.3 扩展操作归属与 bit 终值

扩展操作码随类型收敛重新归属。`operation_permission` 存在 `(tenant_id, resource_type, binary_bit)` 唯一索引（`uk_operation_permission_typed_bit`）与 `(tenant_id, resource_type, code)` 唯一索引，迁移后同类型内 code 与 bit 均不得与既有操作冲突，因此**不是简单换 `resource_type`**：

| 旧归属（code@bit）                                                                                       | 终态归属                       | 说明                                                         |
| --------------------------------------------------------------------------------------------------------- | ------------------------------ | ------------------------------------------------------------ |
| `ADMIN_USER:ENABLE`@16                                                                                    | `USER:ENABLE`@32               | bit 重分配：USER 下 16 已被 `MANAGE` 占用（bit 唯一索引），32 空闲 |
| `ADMIN_USER:RESET_PASSWORD`@64                                                                            | `USER:RESET_PASSWORD`@64       | bit 不变：USER 下 1/2/4/8/16 被占，64 空闲                    |
| `ADMIN_ROLE:GRANT`@16 / `ADMIN_ROLE:REVOKE`@32                                                            | —（删除，不迁移）              | 零生产消费者（原用于已删除的 `/api/access/user-role/assign|revoke` 门禁）；职责已由 `ROLE:MANAGE` 承担；且 bit 与 `ROLE:MANAGE`@16 / `ROLE:ASSIGN`@32 冲突、`REVOKE` 与既有 `ROLE:REVOKE`@64（撤用户角色，语义不同）code 冲突。`AdminOperationCode.GRANT/REVOKE` 常量随 T-ACCESS-018 删除 |
| `ADMIN_ORG:CREATE_POSITION`@16 / `UPDATE_POSITION`@32 / `DELETE_POSITION`@64 / `ASSIGN_POSITION_USER`@128 / `MANAGE_MEMBER`@256 / `VIEW_POSITION`@512 | `ORG:*` 同名同 bit 迁移 | ORG 为新类型，仅 CRUD 预置 1/2/4/8 占用，16-512 空闲无冲突     |
| `ADMIN_ORG:VIEW` / `ADMIN_USER:VIEW`（与 CRUD 预置 VIEW 完全重复，同 code/bit/mask）                      | 由 CRUD 预置 VIEW 覆盖         | 既有去重语义保持，不单独立行                                  |

`inherit_mask` 语义不变（写类继承 VIEW=2、读类 0）；终态操作码全集与 bit 分配由 T-ACCESS-018 按本表落 DDL 并核对生产消费清单（缺漏补种、无消费者不保留）。

### 13.4 常量合一与关联模型

- 引擎枚举 `ResourceTypeCode`（12 码）与管理门禁 `AdminResourceType`（14 码）**合一为单一常量类**（T-ACCESS-018 实施命名），全量生产代码、前端权限串、安全矩阵按终态类型码切换；无兼容别名双写。
- 对外 API 只使用稳定字符串 `type_code`；内部表继续存 `type_value INT`（api-contract §3.4 原则不变）。
- 业务域分类模型联动：`domain_config` 的 `CLASSIFY` 配置按 `resourceTypeCode` 关联，类型码切换后自然生效；全局域（`global=true`）范围=有 CLASSIFY 声明按声明（T-PERM-046 定案 2026-09-09）、无声明为未被其他域认领的资源类型动态补集，注册表收敛不改变三模式（ALL/GLOBAL_PLUS/DOMAIN_ONLY）过滤逻辑。批量上下文的域过滤经 `DomainClassifyService.preloadCoveredTypeCodes` 一次预载模式覆盖集（含全局域声明/补集与认领集单次装配），循环内 `Set.contains` 复用，三模式判定结果与逐条 `matchesTypeCode` 一致（T-PERM-055）。
- **MENU 资源语义**：`MENU:CREATE/UPDATE/DELETE/VIEW` 仅保护菜单配置后台（`/api/access/menu/**` 管理链路）；普通用户菜单可见性仍按 `sys_menu.resource_type`/`resource_code` 关联业务权限派生（`UserMenuQueryService` v3.5 §4.1 语义，§3 已述），两者不混同。

## 14. 空库 bootstrap 首管理员权限模型（T-ACCESS-016 定稿）

> 本章定稿空库首管理员的权限种子模型（2026-08-23 定稿）。种子执行、幂等实现与 docker-compose 归 T-ACCESS-020；E2E 验收链路归 T-ACCESS-021。

### 14.1 总则（闭环只能靠最小种子，不开任何旁路）

- **双角色双用户模型**：bootstrap 只创建首管理员（绑定一个管理用功能角色）；E2E 目标用户与普通功能角色（BASIC_ROLE）由 E2E 场景内经管理链路创建。
- **禁止**：平台超管旁路、硬编码超级用户、Gateway 临时白名单、API 类型级 `scopeAll` 大包授权。
- 启动闭环由业务权限种子解决：Gateway 按映射中的业务操作要求准入，业务再做目标检查；转授要求操作者持有对应业务权限且 `canGrant=true`。API 登记资源不产生授权（T-ACCESS-062）。
- 管理 API 采用操作准入与业务门禁两层检查。T-ACCESS-059 已将管理路由绑定到业务操作；开放读接口按所属类型 VIEW 绑定并补相应业务种子（如 CONDITION:VIEW）。permission-condition/list 的服务层读取开放语义保持，网关不再依赖 API 实例授权。此口径取代早期禁止补 CONDITION:VIEW 的迁移前边界。
- **授权落库载体**：`role_resource_permission.abstract_role_id NOT NULL`，权限事实只能挂角色，不存在用户直授权；首管理员不引入 PERSONAL 个人角色链路（生命周期机制未实现），全部业务授权统一落**管理用功能角色**。首期首管理员是该角色唯一绑定者，效果等价"仅首管理员持有"。

### 14.2 载体终态

- 启动只由 PlatformBootstrapRunner 初始化独立平台账号（`access.platform.bootstrap.enabled`，默认 false）。所有租户经运营 API 开通：同事务登记租户、调用权威 DDL 的 `initialize_tenant_baseline(tenantId)`、调用 `AccessBootstrapInitializer.initialize(tenantId,password)` 创建固定图并写独立平台审计；不预置租户或 OAuth2 客户端。
- 复用现有领域服务（用户/主体/投影/角色创建与授权绑定链）与 BCrypt；不走带操作者权限校验的管理 AppService、不向通用授权链加入 `bootstrapBypass`——需要无操作者写入的授权环节使用**种子类写入通道**（T-PERM-062 起下沉为 `PermissionGrantPlanDomainService.seedGrants`，跳过委托校验、保留领域校验、幂等 insert-if-absent），调用方限定为 bootstrap 固定图与类型授权根生命周期写路径（createType/createOperation/所有者变更迁移，§14.1「闭环只能靠最小种子」在类型生命周期的推广），不给通用授权服务增加公开的无操作者入口。
- 平台初始账号密码由 `ACCESS_PLATFORM_ADMIN_PASSWORD` 注入，仅空账号表生效。租户首管理员密码随机生成、BCrypt 落库，仅开通成功响应展示一次并强制首次改密。密码不写日志。
- **固定图稳定业务键（三状态幂等的判定依据）**：
  - 首管理员：`username=admin`（目标租户内唯一）；`abstract_user(user_type=LOCAL_USER, external_id=主体 ID)`（§12.2）；`sys_user.id=主体 ID`；`resource_entity(USER).code=主体 ID`（§12.3）。
  - 管理用功能角色：`roleTypeCode=BASIC_ROLE`、`domainCode=null`（全局域）、`externalId=bootstrap-admin`；首管理员经 `user_role` 绑定该角色。
  - **交接后的身份检查（T-ACCESS-106）**：已有固定图按合格的现任保底成员验证，不再将初始 admin 账号、其角色绑定或其默认根组织绑定作为永久身份锚点；允许交接后停用/删除原账号。无合格成员仍拒绝初始化，不重新创建原管理员、不自动补权、不重置接班人密码。其余固定图结构与授权来源检查保留。
  - `resource_entity(SERVICE, code=access-service)`（固定图对象 1）。
  - `service_config(service_code=access-service)`：空库初始化为启用，配置身份纳入固定图检查；统一操作准入。租户管理入口禁止停用或删除该内置登记，名称等其他字段继续按既有规则维护；需要停用整个租户走独立平台租户运营，不新增平台关闭内置服务接口。状态不在重启时覆盖，已有异常状态按部署恢复流程处理。此保护替代原“状态由可信管理面维护”的可停用口径（T-ACCESS-110，2026-10-17 确认）；旧库按退役手册先备份迁移。
  - 管理 API 与目标接口的 API 资源：`resource_entity(API).code = {METHOD}:{外部路径}`（如 `POST:/api/access/role/my-info`、`POST:/api/access/abstract-role/tree`；T-ACCESS-042 起外部路径=服务路径），`code_type=default`；`resource_api_mapping.serviceCode=access-service`、`httpMethod/pathPattern` 与外部路径的方法和路径一致。
  - 幂等三状态的「完整匹配」按上述键定位对象后比对身份、角色、关联与授权；「业务键被占用」= 任一键被非本图数据持有（fail-fast 报告具体冲突）。
- **幂等三状态**：① 固定图完全不存在——单事务创建完整固定图；② 完整存在且身份、角色、关联与授权行齐全——整体 no-op，绝不重置密码；③ 部分存在（含授权行缺失；授权缺行处置例外见下方「收缩通道」条）、关联缺失或固定业务键被其他数据占用——初始化失败并报告具体冲突，不自动修复、不补权、不扩权。**固定图种子来源（T-PERM-106）**：新库授权行标 BOOTSTRAP_SEED，管理 API 不可改删或挂子权限（20074），仅转授出去的 MANUAL 行可正常维护。旧库未标记固定图拒绝初始化，先备份后重建，不自动将 MANUAL 行认作种子。已标记种子的离线属性漂移仍仅 warn、不重种覆盖；墓碑收缩只接受已标记 BOOTSTRAP_SEED 的历史行，离线恢复走部署手册。原管理端可修改固定图属性的范围由本任务取代；保底成员连续性由 T-ACCESS-106 的独立写守卫承担，规则见[租户生命周期](tenant-lifecycle.md#tenant-admin-continuity)，不由种子行只读机制代替。不新增 ownership 字段、种子版本表或通用 bootstrap 框架；唯一约束仅并发兜底（同编码开通由全局唯一索引拒绝重复）。
  - **收缩通道**：缺行 + 同身份键已标记 BOOTSTRAP_SEED 墓碑 → WARN 放行、不补回；无已标记墓碑 → fail-fast。种子不可经授权页撤销，离线维护造成的属性漂移与墓碑按本条判断；误删与故意撤销无法从墓碑区分，恢复按部署手册人工核对。墓碑仅供 bootstrap 诊断，不开放通用查询。新增固定图行无墓碑时仍拒绝初始化，旧开发库先备份再重建；资源重建换 ID 后不复用旧身份墓碑。

- 标准类型、操作与配置种子唯一来源为权威 DDL 内参数化函数；Java 负责其余固定图，无租户自定义模板，不复制其他租户实时数据。docker-compose 默认档仅基建（PostgreSQL/Redis/Nacos），全栈预览经 `--profile app`（T-ACCESS-047）——启动顺序与外部使用者路径见 docs/quickstart.md、部署基线见 docs/ops/deployment.md。

**API 授权退役升级边界（T-ACCESS-062）**：固定图不再生成 API 授权；已初始化库若管理角色仍有有效 API 授权，初始化校验 fail-fast，旧库迁移支持已于 2026-10-03 退出（T-ACCESS-073），须按[当前 schema 重建开发库](access-service-rebuild-runbook.md)；不自动清理授权，不借普通授权页修改受保护行。

### 14.3 固定图组成与 bootstrap 管理 API 清单

> 清单以 `BootstrapGraphDefinition.apiRoutes()` 为唯一权威（T-FE-015 起逐页联调按消费注册扩展：组织与用户页 +20、角色管理页 +4，下表为 T-API-001 原始清单，未随逐页扩展同步补行）。

固定图幂等写入以下对象：

1. `resource_entity(SERVICE, code=access-service)`——当前 DDL 无 SERVICE 类型资源种子、本地投影亦不产出（仅 USER/ROLE/MENU 投影）；`SERVICE:MANAGE_API_MAPPING` 已改类型级（§14.4），该资源保留为固定图种子对象（scopeAll 授权不依赖实例绑定，历史兼容且供未来实例级授权使用）。
2. 管理用功能角色（BASIC_ROLE，业务键固定）。
3. 首管理员主体链：`abstract_user(LOCAL_USER)` + `sys_user`（同主体 ID，§12.2）+ `resource_entity(USER)` 投影。
4. 管理 API 清单内每个接口的 `resource_entity(API)` 资源 + `resource_api_mapping`，映射绑定业务操作，不生成 API 类型授权。
5. 业务门禁最小集授权（§14.4）。
6. 目标接口 `/api/access/role/my-info` 仅预建 API 登记资源，不建映射、不授 API 权限；E2E 真实创建映射并绑定 USER:VIEW，授予目标用户自己的 USER 实例权限验证转授闭环。

**bootstrap 管理 API 清单**（T-ACCESS-042 起外部路径=服务路径，全命名空间 `/api/access/**`；目标 API 与管理 API 的 `resource_entity(API)` 资源均由 bootstrap 内部写入，E2E 外部管理链路只创建目标映射，不授予 `RESOURCE:CREATE`）：

| # | 外部路径（Gateway）                                              | 动作 | 用途                                   |
| - | ---------------------------------------------------------------- | ---- | -------------------------------------- |
| 1 | `POST /api/access/abstract-role/tree`                          | 读   | 授权页角色树（选择目标角色）           |
| 2 | `POST /api/access/type-definition/list`                        | 读   | 授权页类型定义列表（无条件加载）       |
| 3 | `POST /api/access/resource-entity/tree`                        | 读   | 授权页资源树                           |
| 4 | `POST /api/access/operation-permission/list`                   | 读   | 授权页操作列表                         |
| 5 | `POST /api/access/permission-condition/list`                   | 读   | 授权页条件列表（无业务读取门禁，api-contract §5.6：条件规则全租户开放、非敏感；访问控制由 Gateway 的 CONDITION:VIEW 操作准入承担） |
| 6 | `POST /api/access/role-resource-permission/list`               | 读   | 授权页既有授权查询（baseline）         |
| 7 | `POST /api/access/role-resource-permission/sub-perm-allowed-types` | 读 | 授权页子权限类型只读查询               |
| 8 | `POST /api/access/user/create`                                        | 写   | 创建 E2E 目标用户                      |
| 9 | `POST /api/access/abstract-role/create`                        | 写   | 创建 BASIC_ROLE                        |
| 10 | `POST /api/access/resource-api-mapping/create`                | 写   | E2E 真实创建目标 API 映射             |
| 11 | `POST /api/access/role-resource-permission/apply-grant-plan`  | 写   | 授权与回收（removes 段；授权与撤权同接口族，bootstrap 不为回收单列接口） |
| 12 | `POST /api/access/user-role/assign`                           | 写   | 将 BASIC_ROLE 分配给目标用户           |
| T | `POST /api/access/role/my-info`                                       | 目标 | 登录用户自查（无二层管理门禁）；仅预建资源，不授 API 权限，**无映射** |

> 读接口以授权页（`views/perm/grant`）实际加载链路为准逐项核定（role-manage/type-def/resource-operation/permission-condition/permission-grant 五个消费模块）；缺读接口则首管理员能进页面但初始化请求全 403。

### 14.4 业务门禁最小集

管理角色按以下清单授予业务门禁（明确到 resourceType + operation + scopeMode；实施时按写入口门禁全量核对微调——缺漏补种、过授收敛）。

> **权威指针**：条目与计数以 `BootstrapGraphDefinition.businessGrants()`（代码）与 `AccessBootstrapPgIT` 断言为准，本表为设计叙述；代码新增授权时本表同步补行（T-PERM-026/027 曾连续漏同步，2026-08-29 双轨评审收口）。

| 权限                                   | scopeMode          | 资源/说明                                                                                       |
| -------------------------------------- | ------------------ | ------------------------------------------------------------------------------------------------- |
| `USER:CREATE`                          | ALL                | 创建目标用户管理 API 门禁（页面全档见 ORG/USER 段）                                                 |
| `ROLE:CREATE`                          | ALL                | 创建 BASIC_ROLE                                                                                  |
| `ROLE:MANAGE`                          | ALL                | 管理新建角色与为用户分配角色；继承掩码已含 VIEW，角色树 `ROLE:VIEW`、授权列表与 sub-perm 查询的 `ROLE:VIEW@目标角色` 均被覆盖，不重复授 `ROLE:VIEW` |
| `SERVICE:MANAGE_API_MAPPING`           | ALL + `canGrant=true` | 管理任意接入服务的 API 映射（T-API-001 起类型级：新接入服务的首条映射必须由首管理员创建）；canGrant=T-ACCESS-052 最小集四条（解锁 SERVICE 实例委派首授构造） |
| `SERVICE:VIEW` / `SERVICE:SYNC_INTERFACE` | ALL | 服务与接口映射页读写门禁（T-PERM-027 死锁防护=持有解锁首管理员页面读写；不可转授，实例粒度由租户自行收紧） |
| `SERVICE:MANAGE`                       | ALL + `canGrant=true` | 同款死锁防护；canGrant=T-ACCESS-052 最小集四条（service-a 负责人实例委派首授；单持 MANAGE 不能构造 MANAGE_API_MAPPING 转授，见契约 §12.2） |
| `TYPE_DEFINITION:VIEW/CREATE/MANAGE`   | ALL                | 类型定义页读写门禁（VIEW=授权页类型列表；写两档 T-FE-022：create 类型级、update/remove 实例级 MANAGE 由 scopeAll 覆盖） |
| `RESOURCE:VIEW/CREATE/MANAGE`          | ALL                | 资源页读写门禁（VIEW=授权页资源树，门禁补齐见 §14.5；写两档 T-FE-017：update/move/remove 实例级由 scopeAll 覆盖） |
| `OPERATION:VIEW/CREATE/MANAGE`         | ALL                | 操作页读写门禁（T-FE-017 同批；VIEW=授权页操作列表门控） |
| `OPERATION_LOG:VIEW`                   | ALL                | 操作日志查询门禁（T-PERM-025 审计分离：独立权限码取代复用 SYSTEM_CONFIG:VIEW；固定图持否则新码无授予起点） |
| `PERMISSION_CHANGE_LOG:VIEW`           | ALL                | 权限变更日志查询门禁（T-PERM-032 审计分离；排查视图端点族已随 T-PERM-059 删除，2026-09-10） |
| `DOMAIN:VIEW`                          | ALL                | 业务域页读门禁（T-PERM-026：固定图不持则空库上业务域页读路径无授予起点死锁，OPERATION_LOG:VIEW 先例） |
| `CONFLICT_RULE:VIEW/CREATE/UPDATE/DELETE` | ALL             | 冲突规则页读写四档（T-PERM-030：固定图不持则空库上该页读写路径无授予起点死锁；均不可转授） |
| `CONDITION:CREATE/UPDATE/DELETE`      | ALL                | 权限条件页写门禁三档（T-PERM-030 顺带补授；条件读取无门禁故无 VIEW 条目） |
| `DEPENDENCY:VIEW`                     | ALL                | 依赖声明页读取（写档随 T-PERM-071 MANIFEST 独占写入退役） |
| `ORG:VIEW/CREATE/UPDATE/DELETE`        | ALL                | 组织与用户页读写门禁全档（T-FE-015；菜单种子挂 ORG 走派生同样要求先持有） |
| `ORG:MANAGE_MEMBER`                   | ALL + `canGrant=true` | 普通组织成员管理（T-FE-015；canGrant=T-ACCESS-052 最小集四条——部门成员管理员实例委派首授） |
| `ORG:VIEW_POSITION/CREATE_POSITION/UPDATE_POSITION/DELETE_POSITION/ASSIGN_POSITION_USER` | ALL | 岗位族操作位（T-FE-015；成员候选/挂载门禁按目标 orgType 解析，T-ORG-003） |
| `USER:VIEW/UPDATE/DELETE/ENABLE/RESET_PASSWORD` | ALL（VIEW 含 canGrant=true） | 用户页读写全档（T-FE-015；USER:VIEW canGrant=T-ACCESS-052 最小集四条——用户目录门票可转授〔门票+组织可见性裁剪，2026-09-23〕） |
| `SYSTEM_CONFIG:VIEW/MANAGE`           | ALL                | 系统配置页读写门禁（T-FE-015/T-PERM-024；单入口化后唯一消费面=契约 §17.2 族） |
| `ADMIN_NOTICE:VIEW/CREATE/UPDATE/DELETE/PUBLISH` | ALL | 公告管理面五档（T-ADMIN-029：ADMIN_NOTICE 无资源投影，实例级授权不可构造，类型级即终态形态） |
| `ADMIN_FILE:CREATE/VIEW/DELETE` | ALL + `canGrant=true` | 文件全部分类操作与分类委派起点（T-ACCESS-116）；普通用户无默认授权 |
| `ADMIN_JOB:VIEW/TRIGGER/ENABLE`       | ALL                | 定时任务管理面最小运营三档（T-ACCESS-054：T-PERM-073 对账任务按需手动触发/启用周期巡检的正规入口；CREATE/UPDATE/DELETE 无种子，改 cron 走运维通道） |

当前已交付的可转授例外：T-ACCESS-052 最小集四条（`SERVICE:MANAGE`/`SERVICE:MANAGE_API_MAPPING`/`ORG:MANAGE_MEMBER`/`USER:VIEW`，2026-09-23 拍板）；加上 T-ACCESS-116 文件三条（`ADMIN_FILE:CREATE/VIEW/DELETE`，ALL 范围）；API 类型授权已退役，其余业务门禁均不可转授。`resource-api-mapping/list` 全量列表对齐服务目录实例准入：类型级 VIEW 全量，否则持任一 SERVICE 实例 VIEW 进入并按可见服务裁剪，零可见实例 403。T-ACCESS-059 为 Gateway 操作准入补充 `CONDITION:VIEW` 与 `ADMIN_ORG_TREE_CONFIG:VIEW` 类型级种子，不可转授；业务层原有读语义不因此扩大或收紧。

<a id="file-bootstrap-target"></a>
### 14.4.1 标准文件能力固定图

2026-10-18 由 T-ACCESS-116 实施：正常初始化与租户开通增加文件接口准入、文件管理菜单，以及内置管理员 `ADMIN_FILE:CREATE/VIEW/DELETE` 的 ALL 范围可转授授权。默认授权只属于本租户内置管理员角色，不给普通角色、匿名调用或平台运营身份隐式放行。管理员可以管理本租户所有分类、沿已有首传登记链新增分类，并通过既有授权页向普通角色分配较窄的分类与操作。

这是对现行可转授例外的文件能力增补，不撤销 T-ACCESS-052 的既有例外，也不开放其他内置类型的全局转授。固定图来源、种子写保护、租户隔离、现有初始化三状态与管理员连续性保持；业务授权集合与固定图校验使用同一定义，不通过补写某个租户的数据库行提供能力。

菜单固定路径为 `/system/file`、名称“文件管理”、所属系统管理、关联资源类型 ADMIN_FILE，页面交付由 T-FE-078 承接。具体路由要求与字段以[文件契约](access-service-api-contract.md#file-capability-delivery-status)为准。标准初始化后的 Gateway 闭环已覆盖管理员操作、分类转授、跨租户隔离与撤权拒绝。

### 14.5 授权页读接口 VIEW 门禁终态（随 T-PERM-042 补齐 3 项）

以下 3 个读接口现状无业务门禁（仅 `type-definition/list` 有 `TYPE_DEFINITION:VIEW`、`role-resource-permission/list` 有 `ROLE:VIEW@角色`），终态补齐**类型级 VIEW 门禁**，实施随 T-PERM-042 门禁改造落地（同一批 AppService 文件）。`permission-condition/list` 维持无业务读取门禁——api-contract §5.6 既有产品确认（条件规则全租户开放、非敏感、用户自查询权限亦涉及），不在补齐范围，其网关访问控制由 CONDITION:VIEW 操作准入承担（T-ACCESS-059），服务层仍保持既有开放读取语义：

| 接口（服务内路径）                        | 终态门禁（类型级）     |
| ----------------------------------------- | ---------------------- |
| `/api/access/abstract-role/tree`            | `ROLE:VIEW`            |
| `/api/access/resource-entity/tree`          | `RESOURCE:VIEW`        |
| `/api/access/operation-permission/list`     | `OPERATION:VIEW`       |

bootstrap 的 §14.4 最小集（`RESOURCE:VIEW`/`OPERATION:VIEW` scopeAll + `ROLE:MANAGE` 掩码）以本终态为前提闭合。

### 14.6 E2E 目标接口定稿

- 目标接口固定为 `POST /api/access/role/my-info`（登录用户自查，无二层管理门禁）。
- bootstrap 仅预建目标 API 登记资源，不创建映射或 API 授权；E2E 通过真实映射创建与 USER:VIEW 业务授权使目标用户从初始拒绝转为允许。
- E2E 目标用户与普通功能角色由 E2E 场景内经管理链路创建（双角色双用户模型，配合 T-ACCESS-020/T-ACCESS-021）。

### 14.7 实施终态

- 组件位于 `access.bootstrap`，无操作者领域写入由 `grant.service.domain.BootstrapSeedWriter` 承载；ArchUnit 限定调用来源。initializer 保持 `@Transactional` + `@PermissionChange` 并加入开通事务，显式绑定目标租户上下文，所有行使用开通租户。
- Compose 的 PostgreSQL 只提供空库 `access_db`，不执行 DDL：表结构由 access-service 启动时的 Flyway 迁移建成（T-ACCESS-163，见 §5.1）。Redis 同样要求非空密码。example-service 使用独立的 example_db，首次初始化见[业务库说明](../ops/example-database.md)。
- 固定图采用子集匹配：额外授权不冲突，种子身份及 BOOTSTRAP_SEED 来源必须匹配；不重置密码，不覆盖离线漂移，不重建缺行。租户首管理员初始密码随机生成，force_reset_pwd=true。
- 当前图为 120 个 API 登记资源、119 个映射、18 个菜单及 61 行业务门禁授权（以 BootstrapGraphDefinition/AccessBootstrapPgIT 为准）；无 API 类型授权，映射路径统一 `/api/access/**`。管理菜单包含服务凭证、登录日志、同步已应用状态与文件管理。
- 验证使用 PlatformBootstrapTest、PlatformAccountsPgIT、TenantOpeningPgIT、AccessBootstrapPgIT：分别验证平台首次初始化、受审计账号管理、真实租户开通及固定图事务和冲突。具体执行结果在任务附属验证记录。

### 14.8 E2E 验收终态（T-ACCESS-021，2026-08-24）

- **自动化轨**：`BasicRoleGrantVerticalSliceE2EIT`（e2e 独立模块——T-ACCESS-031 自 gateway 测试域迁出；模块整轨随 `mvn test` 执行，`-DskipE2E=true` 日常跳过/收口必跑）——8 步授权主链 + 管理三入口验收：PG/Redis Testcontainers + 双服务子进程（独立 JVM、随机端口、重启=kill+respawn），Gateway 免 Nacos（`spring.cloud.discovery.client.simple.instances` 静态实例直连，路由与回源 WebClient 同源解析），验证码 Redis 读码，fail-closed 503 与步骤⑦合并；⑥的 30 秒窗口自⑤授权响应到达时刻单调起算、以目标状态响应到达时刻判定（与⑧撤权同口径）；放行路径信封级断言（HTTP 200 + code=200 + 目标用户数据结构）。落位与测试域约束见 `docs/design/services/gateway.md` §测试域。
- **页面轨**：授权页 GUI 授予场景经真实浏览器操作验收（compose 真实环境 + 真实 Nacos；变更暂存→apply-grant-plan 保存→0.4s 生效 200），截图与响应证据归档 `docs/archive/2026-08-27/tasks/evidence/t-access-021/`。
- **E2E 修复的四处缺陷**（均为自动化轨/API 轨或页面轨暴露的真实产品缺陷）：① `resource-api-mapping/create` 缺省 matchOrder 显式 null 写库违例（缺省 0 对齐 DDL）；② 用户创建 status 两侧不同源（缺省一次解析同源，DDL 权威语义 1=启用；DTO javadoc 与 admin 契约 create 段表述同步更正）；③ 授权页资源矩阵恒空（前端 capability 门控用了 user-menu 权限串白名单必然排除的 RESOURCE:VIEW/OPERATION:VIEW；改为直接请求、后端类型级 VIEW 门禁为权威）；④ `operation-permission/list` 补齐 api-contract §5.3 `includeGlobalFallback` 后端实现（「专属优先、全局回退」合并；该参数已随全局操作概念退役删除，2026-08-30 T-PERM-049）。

### 保底成员写事务（T-ACCESS-106）

`TenantAdminContinuityDomainService` 复用 SubjectDomainService 原始关系读取与用户能力批量读取，在写前取得租户级 PostgreSQL 事务咨询锁（命名空间 106，租户 ID hash 为第二键；哈希碰撞仅额外串行，不混读数据）。查询显式带 tenantId，锁语句清理 MyBatis 会话缓存；同事务按固定评估时刻比较写前/写后资格，拒绝有合格成员到零成员的变化，内置角色停用/删除同样受限。空库没有内置角色时不制造成员或豁免操作者门禁；已有坏数据不会由本守卫自动修复，初始化继续拒绝无合格成员。

成员连续性使用[共同主体事务锁](redis-transaction-locks.md#subject-lifecycle-lock)，原租户咨询键保持；已有 ABSTRACT_ROLE 树锁的入口先取树锁、再取主体事务锁，并在需要 RESOURCE_ENTITY 时先取得主体锁；锁随事务提交/回滚释放。校验使用持久化事实，不依赖权限结果缓存；登录失败计数和强制改密标记不进入资格判断。成员操作、原生用户状态/删除以及角色写入在同一锁范围内完成，防并发各自基于旧成员集合放行。错误形态及审计见契约 §10.4。

## 15. 文件存储单实例本地盘约束（T-ADMIN-023 登记，2026-08-25）

> 文件模块（`/api/access/file/*`，管理面）物理文件存储在**本地磁盘**（`file.storage.path`，默认 `${user.home}/accessmesh-files`），
> 与 §1.1「支持至少两个 access-service 实例并行运行」目标的关系在此显式登记。

- **已知限制**：多实例部署下本地盘不可共享——元数据（`sys_file`）在共享 PostgreSQL，物理文件在实例本地盘，
  跨实例上传/下载/删除会找不到文件（读失败/清理失败保留孤儿）。多实例部署场景需绑定单实例入口或等待共享存储方案。
- **容器化持久化（T-ACCESS-099，2026-10-14）**：全栈预览 Compose 档固定 `FILE_STORAGE_PATH=/var/lib/accessmesh/files`
  并挂载命名卷 `accessmesh-files`——单实例**容器重建**不再丢失有效文件（此前可写层内容随旧容器消失，PG 元数据与授权仍在但内容不可下载）。
  该修复不改变本节单实例本地盘边界：多实例**共享**存储仍为非目标，卷亦不提供跨实例一致性。
- **档位决策（用户确认，安全最小修复）**：不建对象存储抽象层、不做共享存储/分布式文件锁、不做孤儿文件自动回收调度
  （清理失败仅记 WARN，孤儿可人工清）。
- **安全终态（同任务收口）**：全接口 `ADMIN_FILE` 门禁（upload=CREATE、detail/page/download=VIEW、delete=DELETE）；
  统一路径安全函数（规范化后必须位于存储根内）应用于上传目录/上传目标/下载/删除四条物理路径（`filePath` 源于 DB 仍校验，纵深防御）；
  bizType 格式白名单 `^[A-Za-z0-9_-]{1,32}$`；删除顺序=先同事务软删元数据、提交后 afterCommit 物理清理、失败容忍孤儿。
- **上传失败补偿（T-ACCESS-118）**：落盘前校验元数据长度；对本次 UUID 文件在明确失败或事务明确回滚时尽力清理。正常提交保留，事务结果未知或清理失败时保留并告警；不覆盖原错误，不增加后台回收或跨存储强原子承诺。成功下载头在完整读取文件后设置，避免读失败被识别成附件。
- **演进方向**：多实例/对象存储另立任务，不在本约束内承诺；「文件夹级授权」（bizType 即文件夹实例）已由
  `T-ADMIN-025` 落地（2026-09-06）：全链路 CREATE/VIEW/DELETE 按文件夹实例隔离、page 按可见文件夹过滤，
  实例由 bootstrap 预置 default/avatar/document/image 四文件夹 + 上传惰性登记两条事实链产出
  （ADMIN_FILE 种子声明 SYNC+access-service，管理面资源 CRUD 20055），新文件夹需先有一次上传才可配置
  实例级授权（预登记机制为后续优化点，未设计）。
- 接口契约与错误码（10501-10507）见 `docs/design/access-service-api-contract.md`（契约总册） §17.1。

## 16. 时间语义 UTC 统一（T-ACCESS-024，2026-08-25）

> 语义定约：**`LocalDateTime` 全链路 UTC 墙钟**。TIMESTAMPTZ 存储唯一瞬时，Java 侧墙钟恒按 UTC 解释，
> 读写、生产（`LocalDateTime.now()`）、序列化、调度四点同源 UTC，TIMESTAMPTZ 语义不再随部署环境漂移。

- **TypeHandler 显式换算**：`TimestamptzLocalDateTimeTypeHandler`（`MybatisFlexTypeHandlerConfig` 全局注册）
  写入 `parameter.atOffset(UTC)`、读取 `atZoneSameInstant(UTC).toLocalDateTime()`，经 pgjdbc 原生
  `OffsetDateTime` 双向映射——不经 `java.sql.Timestamp` 中转（规范 §7.4 禁用，且其按 JVM 默认时区换算是
  旧漂移源）。服务器/会话时区不参与语义，连接串无需任何时区参数。
- **JVM 默认时区强制 UTC（设计定案：代码级）**：common `UtcTimezoneEnvironmentPostProcessor` 经
  `META-INF/spring.factories` 注册，环境准备阶段 `TimeZone.setDefault(UTC)`——应用启动、`@SpringBootTest`
  容器轨、E2E 子进程同源生效（测试 JVM 不经 main()，部署级 `-Duser.timezone`/`TZ` 罩不住该场景，是选
  代码级的决定性原因）。部署侧无需任何时区约定；随之统一为 UTC 的行为面：日志时间戳、cron 调度时区
  （§8.1 各实例同时区约定自动闭合）。
- **生产点**：审计字段等 163 处（51 文件，2026-08-25 实测）`LocalDateTime.now()` 依赖强制后的 JVM UTC 产出 UTC 墙钟，与 DB 侧
  `DEFAULT now()`（真 UTC 瞬时）一致；不需要逐点改 `now(ZoneOffset.UTC)`（改动面大且无防回归护栏，未选）。
- **JDBC URL**：`serverTimezone=Asia/Shanghai` 残留已删（MySQL 语义参数，pgjdbc 忽略且误导）——
  access `application.yml` 与 example `bootstrap.yml` 两处。**Nacos 提示**：远端 `access-service.yml`
  若持有旧 URL 覆盖值需同步清理，否则仅误导不改行为（pgjdbc 忽略该参数）。
- **Jackson（设计定案：文档钉死 + 防御一行）**：`LocalDateTime` 序列化 ISO-8601 无偏移字符串
  （`"2026-04-21T10:00:00"`），契约语义=UTC 墙钟，前端展示时区转换按需另行处理；全局 ObjectMapper
  （common `cacheObjectMapper`，经 `@ConditionalOnMissingBean` 同时承担 HTTP 序列化）`setTimeZone(UTC)`
  为对未来 `Date` 等带时区类型的防御性兜底（现状全仓无此类字段，no-op）。
- **既有开发数据卷**：切换前由非 UTC JVM（+8 开发机）写入的行，切换后读取墙钟整体偏 -8h——
  开发期标准处置 `docker compose down -v` 重建（与 T-ACCESS-021 runbook 同款）；无生产数据，不做迁移。
- **验证**：`TimestamptzDualTimezonePgIT`（容器轨道，设计定案：测试内切换默认时区）同一 PG 上
  Asia/Shanghai 与 UTC 两轮经真实 mapper 写读相同 `LocalDateTime`——轮内往返一致、跨轮读一致、
  两轮库内瞬时（绕过 handler 直读 `OffsetDateTime`）相同且等于墙钟按 UTC 解释；单测轨
  `TimestamptzLocalDateTimeTypeHandlerTest`（换算数学）+ `UtcTimezoneEnvironmentPostProcessorTest`
  （幂等/强制）+ `AccessServiceApplicationTest` EPP spring.factories 注册发现断言（宿主时区无关）+ 时区断言（非 UTC 宿主证明实际执行）。

<a id="tree-write-lock"></a>

## 17. 四棵树 parent 写并发与环防护（T-PERM-044 定稿，2026-09-04）

角色（`abstract_role`）/组织（`sys_org`）/菜单（`sys_menu`）/资源实体（`resource_entity`）四棵树的
「查子孙 → 校验不成环 → 改 parent」原为 check-then-act：两个写请求同瞬交叉移动同一子树时双双
通过校验、双双落库形成 parent 环；环落库后子孙/祖先递归 CTE 不收敛挂死连接、内存祖先链遍历
死循环。统一防护分三层：

### 17.1 写窗口根治：树级分布式锁（Redisson，2026-09-04 定案变更）

- **机制**：`TreeWriteLockSupport.lockTreeWrites(tenantId, target)` 取 Redisson 可重入锁
  `RLock`，key = `accessmesh:tree-write-lock:{treeKey}:{tenantId}`（treeKey 1-4 显式编号）。
  有界等待获取（`tryLockAsync(waitTime, -1, unit)`，上限见下「等待上限」）；租约传 -1、不设固定 leaseTime，由 watchdog 自动续期（默认 30s、每 10s 续）——防持锁进程崩溃后
  死锁；**释放挂 `TransactionSynchronization.afterCompletion`**（事务 commit/rollback 后
  同线程回调 unlock），堵死「解锁先于提交」缝隙：unlock 若写在事务方法体内，与 AOP 代理的
  实际提交之间存在空隙，后进锁者校验读不到未提交数据，窗口复现。unlock 失败仅告警，由
  watchdog 停止后的 lease TTL 兜底释放。
- 获取与释放通过 `common.lock.RedisTransactionLocks` 处理；线程中断不取消可能迟到成功的获取结果，详见[公共事务锁中断边界](#transaction-lock-interruption)。树锁等待有界，见下「等待上限」。
- **已知边界（定案接受）**：①watchdog 依赖与 Redis 的连接——网络分区/JVM 长暂停超 30s
  无续期时锁被逐出而事务仍在跑，窗口复现（概率极低）；②Redis 不可用时取锁失败即写入口
  失败（fail-closed；跳锁等于窗口大开，不可选）。正确性依赖 READ_COMMITTED（PG 语句级
  快照，拿到锁后的校验查询可见他人已提交数据）；若改 REPEATABLE_READ 需把锁提到事务外层。
- **等待上限**（T-ACCESS-166，取代 2026-09-06「不加等待保险丝」的定案，依据[重构方案 §11.2](iam-architecture-refactoring-design.md#s11-2-cache-lock)）：取锁经 `tryLockAsync(waitTime, -1, unit)` 有界等待，上限 `accessmesh.lock.wait-timeout`（默认 8s，按每把锁各计）。默认值须低于前端请求超时（10s）并留余量：等满一把锁的请求才能把明确的「请稍后重试」在浏览器超时前送到；调到同值或更长则浏览器先超时，用户看到的只是请求超时提示。同一事务串行取多把树锁的入口不共享预算，最坏累计为上限的 N 倍（组织新建/修改/删除取 3 把，角色全量同步、单角色同步、角色删除、类型定义删除取 2 把）；累计等待或临近上限才取到锁的请求，可能在浏览器超时后仍执行并提交。默认值原定 10~15s，2026-12-05 按 T-ACCESS-166 的 claude 外评 P2-1 经用户确认改为 8s，不引入请求级共享等待预算。等待耗尽抛 `LockBusyException`，事务回滚并由 `LockBusyExceptionHandler` 映射为 HTTP 409 + `11114 LOCK_BUSY`（[契约总册 §2.6](access-service-api-contract.md#contract-section-2-6)）。目的：持锁事务滞留时并发请求不再无限排队耗尽 Servlet 线程与数据库连接。与 §17.2 不配置 statement_timeout 互不影响——后者约束单条 SQL，本项约束取锁排队。故障恢复仍可依靠重启持锁实例或 watchdog 停止后的 lease TTL 释放。锁模型或 full-sync 执行边界变化时复核。原定案来源：[决策登记快照](../archive/2026-09-26/decision-registry-before.md)（原第 41 行）。

- **历史注记**：首个实现为 `pg_advisory_xact_lock`（随事务原子释放），同日按定案变更切换为
  Redisson。advisory 路径经 MyBatis mapper 执行才有效（JdbcTemplate 直连在事务内拿到的连接
  autocommit 不随事务关闭，锁语句结束即释放——实测互斥失效），该结论留作任何未来语句级
  锁方案的坑位登记。
- **树表全部写入口无条件持锁，且锁先于首次实体读取**（外部评审两轮收口：update(entity)
  全列回写含 parent，「不带 parent 的普通编辑」无锁时并发移动会被静默回滚、经两步合法移动+
  回写可闭合成环，故不能按「是否带 parent」条件持锁；锁若晚于实体读取，读取-拿锁-写回窗口内
  完成的合法移动仍会被锁外旧快照覆盖——锁必须覆盖读与写，快照在锁内产生）：角色
  `updateRole`/`moveRole`/`sync`/`full-sync`、组织 `createOrg`/`updateOrg`/`deleteOrg`（组织写路径
  同事务写 sys_org 行与 abstract_role/resource_entity 投影〔组织节点即容器/投影行本体〕，三树各持锁，
  锁序 SYS_ORG→ABSTRACT_ROLE→RESOURCE_ENTITY 固定）、菜单 `createMenu`/`updateMenu`/`deleteMenu`
  （T-ADMIN-031 补 create/delete：读父/深度校验与查子软删同窗口——并发「删父+挂子」交叉通过
  hasChildren/checkParentExists 会落成指向软删父的存活孤儿，Q-048；两方向交错分别收敛为父不存在
  拒绝与父仍有子拒绝）、资源
  `updateResource`/`moveResource`/`removeResource`（2026-09-05 定案补：后代展开与批量软删间的并发 sync 插入会产生悬挂引用）/`createResource`/`batchCreateResources`（T-PERM-052 定案补：与声明变更/删除互斥，锁先于所有权门禁与首次实体读取——堵「门禁读 MANAGED→并发翻转 SYNC/删类型→插入落库」）/资源实体 `sync`/`full-sync`（T-PERM-052 定案后移：类型所有权门禁在取锁后执行，与下述类型操作互斥）、`type-definition/create|update|remove` 涉 resource_type 时（同批定案：声明变更/删除的行数守卫与资源写入口互斥——peek→lock→锁内重读；定案补充 create：管理面门禁对「类型不存在」放行，建类型入口不持锁时在途资源插入可落进并发新建的 SYNC 类型；防「守卫查零行→并发资源插入→声明变更/删除落库」交错）、服务接口同步
  `syncInterfaces`（批量 upsert 资源全列回写）。组织/菜单携带 parent 时按锁内快照重判换父
  （相同即 no-op 跳过校验）。资源实体同步判环先于版本写入（拒绝不推进同步版本，full-sync
  内存图判环 + 已应用边镜像，经 cyclePreChecked 跳过逐项 DB 判环防 N+1）。事务外调用
  fail-fast 拒绝。
- **代价**：持锁事务（如 full-sync 批量单事务）期间并发 move 在锁上排队，至多等待
  `accessmesh.lock.wait-timeout`，超过即以 409 + `11114` 被拒绝、由调用方稍后重试——管理操作低频，
  可接受。主体锁是 PostgreSQL 事务咨询锁，不在有界等待范围内（全量同步期间的排队表现见
  [运维手册 §1.1](../ops/runbook-full-sync.md#11-规模与分批纪律)）。
- **验证**：`TreeCycleHardeningPgIT` 锁互斥用例（持锁事务提交前同键 tryLock false、事务
  afterCompletion 释放后 true）+ 双线程同瞬交叉移动用例（恰好一成一败 10207，2-环不落库）。

### 17.2 递归 CTE 遇环止损：UNION 去重 + 深度上限

环一旦因其他途径落库（如直接改库），查询不得挂死：

- 四棵树全部 12 处 `UNION ALL` 递归 CTE 中的 11 处改 **`UNION` 去重**（OrgVisibilityQueryMapper
  的第 13 处 `selectDescendantOrgIds` 既有 `depth<100` 防护、不在本次改造范围）：重复行不再加入工作表、
  迭代自终止，环上返回全部可达节点（与正常树语义一致）；含分组列的批量查询（`original_id`/
  `root_id`）按组合行去重，分组语义不变。
- **例外**：`SysMenuMapper.selectSubtreeHeight` 的递归列含 depth（每层新行永不重复），UNION 去重
  无法终止——加 `depth < 100` 深度上限（对齐 `OrgVisibilityQueryMapper.selectDescendantOrgIds`
  既有先例；MAX_MENU_DEPTH=5，100 仅环脏数据触顶，返回值确定为 100）。
- 全仓不做 `statement_timeout` 兜底（设计定案：CTE 止损后已知挂死面已消除，全局超时会误杀
  full-sync 等长事务）。

### 17.3 内存递归防环与读路径

- **祖先链上溯**（`OrgDomainServiceImpl`/`MenuDomainServiceImpl.batchGetAncestorIds` 的 while 循环）：
  visited 重访即截断，环上返回已收集的截断链（对齐角色同步 `wouldCreateCycle` 先例）。
- **向下树构建**（`OrgServiceImpl.keepMatching/buildTree`、`MenuServiceImpl.buildTree`）：visited
  重访节点按叶子返回（对齐 `TreeBuilder` 先例）。当前调用图上环成员经 `scopeToSubtree` 裁剪/
  根不可达，本层为纵深防御。
- **验证**：`AncestorChainCycleGuardTest`（单测，mock 环数据锁截断链与 calculateDepth 确定返回）+
  `TreeCycleHardeningPgIT` SQL/内存用例（JDBC 制造四树 2-环后各递归查询返回且结果确定）。

### 17.4 环检测与订正

不提供自动断环自愈（选哪条边断开是业务决策）。环出现时按
`docs/design/access-service-rebuild-runbook.md`「常见问题」的检测 SQL 定位环节点后人工订正
（每树一条同构 SQL，depth 上限 200）；检测 SQL 与 `TreeCycleHardeningPgIT` 用例同源保持不腐烂。

<a id="password-reset-lock"></a>
## 18. 密码重置请求互斥

`PasswordResetLockSupport` 通过公共 `common.lock.RedisTransactionLocks` 使用 Redisson 非等待获取，不指定固定 leaseTime，沿用 watchdog 自动续期。调用方必须在事务与同步回调有效时获取，基础设施统一在 `afterCompletion` 尝试解锁，覆盖提交、回滚及结果未知。解锁失败告警但不改写已确定的数据库结果。业务接口及错误码见[重置并发契约](access-service-api-contract.md#password-reset-concurrency)。

锁键由 `BusinessKeyUtil.passwordResetLockKey` 唯一构造：租户用户按 tenantId/userId，独立平台账号按平台身份域/accountId 隔离。租户内重置与平台首管理员恢复共享同一目标键；平台恢复先解析固定首管理员 ID 并获取 Redis 锁，再获取租户和用户行锁，避免在数据库锁队列中等待后再次重置。平台账号恢复同样先获取目标重置锁再进入平台管理行锁。

这是处理期间的重复操作拒绝，不是持久化凭据代际或分布式强一致承诺。Redis 获取失败则请求失败；网络分区、Redis 数据丢失或 JVM 长暂停造成锁续期丢失时，不能保证重复请求拒绝，数据库行锁仍保护写入串行化。提交后密码交付窗口按契约明确保留，不用延长 TTL 猜测交付完成。适用范围与取舍由 T-ACCESS-119 的 2026-10-18 用户决定确认。

<a id="transaction-lock-interruption"></a>
### 18.1 公共事务锁的中断边界

T-ACCESS-120：密码重置锁与树写锁共同通过异步 Redisson 命令获取锁，在原请求线程以不取消结果的方式等待完成。不能使用会因线程中断取消外层 Future 的同步获取后再注册释放：底层命令仍可能成功并启动 watchdog，原调用方却已退出。

进入获取前已中断的线程直接失败，不发送取锁命令。等待中被中断时保留中断标记，等待该命令结果确定；若实际取得锁，先在原 owner 线程尝试释放并等待结果，再抛出技术异常，不能进入业务写入。未中断且成功时注册 afterCompletion；注册失败立即尝试释放。解锁也等待异步结果完成，不因线程已有中断标记丢弃结果；失败只告警，不覆盖原错误或已确定的事务结果。

“非等待重置”只表示不排队竞争已被占用的锁，仍需等待 Redis 命令结果；树写锁在等待上限内等待前一持有者释放（T-ACCESS-166 起 `accessmesh.lock.wait-timeout`，默认 8s、按每把锁各计，耗尽按[§17.1 等待上限](#tree-write-lock)拒绝），包括获取过程中被中断时等待结果确定的阶段——有界等待下该阶段至多持续到等待上限，上述中断处理不因之改变。此处不添加固定 TTL、后台补偿队列或自动重试，不改变三个重置入口及树写入的键空间、门禁和正常事务释放时机。等待与持锁耗时的观测口径见[等待上限与耗时观测](redis-transaction-locks.md#lock-wait-bound)。


<a id="backend-write-concurrency"></a>
## 19. 后端写入的并发边界

公共 Redis 事务锁、类型锁内新鲜读取、请求字段更新、主体生命周期、字典父子关系与本地代际清理遵循[并发接入设计](redis-transaction-locks.md#write-guards)。不同机制按业务不变量选择；数据库咨询锁、行锁、版本 CAS 与任务租约不会被 Redis helper 替代。当前实施与验证状态见[并发加固计划](../archive/2026-10-18/backend-concurrency-hardening.md)。
