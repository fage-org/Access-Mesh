---
doc_type: design
title: Permission Center 核心流程链路
status: adopted
domain: access-service
last_reviewed: 2026-12-13（T-ACCESS-181：§9 网关接口级鉴权的快照改两层——路由表按服务共享、候选按主体缓存，路径匹配输入改为共享 normalizedPath，步骤表同步；§15 检查点的 Gateway 可接入行同步端点清单与路径规范化口径）；此前 2026-12-11（T-ACCESS-177：§3 场景一与 §8 场景五的域分类/子权限白名单步骤改 biz-domain 与 type-definition 端点，domainCode 条目改两种模式，§5 场景三的同步所有权声明改结构化列——原 domain-config 端点、DOMAIN_ONLY 与 extra 安全键已随 T-ACCESS-169 淘汰）；此前 2026-12-10（T-ACCESS-176：§7 准入候选收集随结果带出编译结果，§9 网关对可下发条件本地 CEL 求值，步骤表与拒绝原因表按现行在线端点口径修正）；此前 2026-12-10（T-ACCESS-175：§5 CONDITION 类型说明与场景四第 3 步改 CEL 表达式、授权项内联条件随行）；此前 2026-12-09（T-ACCESS-173：§7 权限查询引擎改共享内核＋三执行器口径，§13.1 证据输出时机与 §16 一致性要求同步）；此前 2026-12-08（T-ACCESS-172：场景四授权项一行一个操作；§7 共享装载改操作目录闭包、候选查询按覆盖操作 ID 集批量读取）；此前 2026-12-07（T-ACCESS-171：场景四 apply-grant-plan 接入授权版本乐观并发控制——list 响应携带 grantVersion、提交携带 expectedGrantVersion、20082，「无 CAS」口径同步）；此前 2026-12-07（T-ACCESS-170：GROUP_ROLE 类型整体退役）；此前 2026-12-06（T-ACCESS-165：事实链路类型清单去掉 ADMIN_FILE）；此前 2026-12-05（T-ACCESS-164：审计排查场景收窄为判定事实与冲突证据日志）；此前 2026-11-28
---

# Permission Center 核心流程链路

> **迁位注记（2026-09-13，T-ACCESS-040）**：本文档自 `docs/design/permission-center/` 迁至 `docs/design/engine/`（permission-center 目录解散，引擎子系统文档位），内容与章节锚点原样保留；API 契约引用已重挂 [access-service-api-contract.md](../access-service-api-contract.md) 契约总册。

> 本文档把权限管理的核心场景串成接口调用链路，用于确认 API 契约、产品目标和实现方向是否一致。接口契约以 [`access-service-api-contract.md`](../access-service-api-contract.md)（契约总册）为准。文中「permission-center / 权限中心」按**权限面**理解（引擎子系统 + 权限事实能力包）、「admin-service / admin」按**管理面**理解（术语注记见 `overview.md`，T-ACCESS-012 立、T-ACCESS-041 更新）。

## 1. 全局约定

所有场景都遵守以下约定：

| 约定        | 说明                                                                                                                     |
| ----------- | ------------------------------------------------------------------------------------------------------------------------ |
| 租户来源    | 只从可信 `X-Tenant-Id` 读取，请求体不包含 `tenantId`；外部伪造 Header 必须由 Gateway 清洗                                |
| 操作者来源  | 管理类写操作从 Token/SecurityContext 读取操作者                                                                          |
| 接口方式    | 全部 `POST + application/json`                                                                                           |
| 对外标识    | 运行时接口使用 `subjectTypeCode + subjectExternalId`、`resourceTypeCode + resourceCode + codeType`、`operationCode`      |
| 内部明细 ID | 仅用于已返回记录的更新、删除、子权限挂载，如 `permissionId`、`ids`                                                       |
| 响应结构    | `data` 必须是对象，列表使用 `data.items`                                                                                 |
| 事实来源    | `abstract_user`、`abstract_role`、`resource_entity`、`operation_permission`、`role_resource_permission` 等原表是事实来源 |
| 缓存失效    | 权限关系、角色、资源、条件、依赖变更后通过 Redis pub/sub 主动广播失效事件（`PermInvalidateEvent`）+ TTL 兜底；**已删除 `permission_version` 机制**（2026-06-20 审计 S-001/S-018）|

## 2. 总体主链路

```mermaid
flowchart LR
    A["初始化类型和业务域"] --> B["同步用户/服务/资源"]
    B --> C["创建角色与用户-角色关系"]
    C --> D["配置角色-资源-操作权限"]
    D --> E["配置子权限/条件/依赖/冲突规则"]
    E --> F["Gateway 或 SDK 发起鉴权"]
    F --> G["权限中心解析主体、角色、资源、操作和条件"]
    G --> H["返回允许/拒绝、数据范围和命中信息"]
    H --> I["互斥命中输出 CONFLICT_DETECTED 本地 WARN 日志（不落库）"]
```

## 3. 场景一：租户初始化与权限模型准备

目标：为一个租户建立基本类型、业务域、操作权限和域规则。

| 步骤 | 接口                                         | 关键入参                                     | 结果                                   |
| ---- | -------------------------------------------- | -------------------------------------------- | -------------------------------------- |
| 1    | `POST /api/access/type-definition/create`      | `typeKey + typeCode`（typeValue 服务端自动分配） | 建立用户、角色、资源类型               |
| 2    | `POST /api/access/biz-domain/create`           | `code=admin`                                 | 建立业务域                             |
| 3    | `POST /api/access/operation-permission/create` | `resourceTypeCode + operationCode`           | 建立 VIEW/EDIT/ACCESS/DATA_READ 等操作 |
| 4    | `POST /api/access/biz-domain/create` / `update` | `classificationDeclared + resourceTypeCodes` | 声明该业务域归类的资源类型 |
| 5    | `POST /api/access/type-definition/create` / `update` | `subPermChildTypeCodes`（写入 `resource_type_relation` 的 `SUB_PERM_CHILD` 关系） | 定义父资源类型允许挂载的子资源类型 |

关键逻辑：

- 创建 `resource_type` 时可以自动预置 CRUD 或 ACCESS 操作，具体以实现配置为准。
- 对外使用 `typeCode`，内部存储和计算使用 `typeValue`；服务端通过 `type_definition` 缓存完成解析。
- `domainCode` 是管理分区的命名空间标识：管理查询经 `DomainClassifyService` 按 ALL / GLOBAL_PLUS 两种模式分类过滤；查询管线不做按域的对象过滤（仅分类过滤资源类型）；角色/资源实体不内嵌域列，`domainCode` 不参与对象定位。（旧「传域查域+全局」语义废弃）
- `SUB_PERM` 决定哪些资源类型可以作为某类父资源的子权限：允许集 = `ASSOCIATION_PARENT` 关联子类型 ∪ `SUB_PERM_CHILD` 显式白名单，均存 `resource_type_relation` 并经类型定义接口维护（T-ACCESS-169 取代原 `domain_config(SUB_PERM)` 与通配 `*`）。
- 这些配置是后续授权校验的基础，不直接给用户产生权限。

## 4. 场景二：接入服务并同步接口资源

目标：让业务服务把自己的接口注册到权限中心，供 Gateway 鉴权使用。

| 步骤 | 接口                                       | 关键入参                          | 结果               |
| ---- | ------------------------------------------ | --------------------------------- | ------------------ |
| 1    | `POST /api/access/service-config/save`       | `serviceCode + basePath + name`   | 注册或更新服务     |
| 2    | `POST /api/access/service-config/sync-v2`    | `syncMode=FULL + groups[].apis[]`（每条必填 `requiredPermission`） | 全量同步服务接口   |
| 3    | `POST /api/access/service-config/apis`       | `serviceCode`                     | 查看服务接口映射列表 |
| 4    | `POST /api/access/resource-api-mapping/list` | `serviceCode` 或 `resourceId`     | 查看接口映射       |

关键逻辑：

- 首期只支持 FULL 全量同步，本次上报内容就是该 `serviceCode` 的完整事实。
- 权限中心用 `basePath + api.path` 生成 Gateway 原始路径并写入 `resource_api_mapping.path_pattern`。
- 新接口自动创建 API 类型 `resource_entity` 和 `resource_api_mapping`。
- 自动创建的 API 资源必须标记 `ownerServiceCode=serviceCode`、`maintainSource=SERVICE_SYNC`（`resource_entity.sync_key` 列已删除，2026-09-05 T-PERM-052）。
- 上报中缺失的旧映射按 `resource_api_mapping.maintain_source=SERVICE_SYNC` 且属于本服务判定清理（T-ACCESS-058 起按映射自身维护来源，不从绑定资源推断）；登记实体已软删时该类映射一并清理。
- 映射清理后无剩余有效映射引用的 SERVICE_SYNC 自动创建 API 资源可同步软删除；MANUAL/BOOTSTRAP 映射与仍被引用的登记实体不删除。
- Gateway 鉴权使用客户端原始请求路径匹配（T-ACCESS-042 起无 StripPrefix，外部路径=服务路径，注册值即控制器真实路径）。

## 5. 场景三：同步主体、创建角色、分配角色

目标：把外部用户同步为权限主体，并为其分配组织、职位或功能角色。

| 步骤 | 接口                                             | 关键入参                                              | 结果             |
| ---- | ------------------------------------------------ | ----------------------------------------------------- | ---------------- |
| 1    | `POST /api/access/abstract-user/sync`              | `subjectTypeCode + subjectExternalId + name + syncVersion` | 幂等同步用户 |
| 2    | `POST /api/access/abstract-role/create`            | `roleTypeCode + roleExternalId + name + domainCode`   | 创建可授权角色   |
| 3    | `POST /api/access/abstract-role/tree`              | `domainCode/roleTypeCode`                             | 查看角色层级     |
| 4    | `POST /api/access/user-role/assign`                | `subjectTypeCode + subjectExternalId + assignments[]` | 给用户分配角色   |

关键逻辑：

- 用户同步以 `subjectTypeCode + subjectExternalId` 幂等定位。调用方全程使用业务键引用主体和资源，权限面内部解析为内部 ID，调用方无需回填或存储内部 ID。
- 在 AccessMesh 管理端场景中，`sys_user` 的本地投影由能力写编排层（原 access.application）同一事务维护：`abstract_user(subjectTypeCode=LOCAL_USER, subjectExternalId=sys_user.id)` + `resource_entity(resourceTypeCode=USER, resourceCode=sys_user.id)`，两类事实均使用业务键定位，不再走 sync API。
- 对外可调用的角色建议必须有 `roleExternalId`，后续授权和分配可以不用内部角色 ID。
- 在 AccessMesh 管理端场景中，组织既是业务树也是角色容器。能力写编排层（原 access.application）同一事务维护本地投影：`sys_org` → `resource_entity(ORG)` + `abstract_role(ORG/POSITION)`（父角色按父节点实际 orgType 解析，业务键定位，不回填内部 ID）；`sys_user_org` 成员关系同事务写入 `user_role`（POSITION 成员 `relation_id` 指向所属组织角色）。`user-role/assign` 仅用于功能角色等正式用户角色管理操作。
- 管理端（能力写编排层，原 access.application）不再有同步任务：投影与缓存失效登记在同一事务内完成，删除用户即级联软删其全部 `user_role`（含功能角色），投影依赖缺失整体回滚（fail-closed）。外部业务服务仍通过 `/api/access/**/sync|full-sync` 维护自有类型投影（保留业务键：subject `LOCAL_USER`（原 ADMIN_USER 更名）/role `ORG|POSITION`/`SYS_USER_ORG` 20045 拒绝；角色同步只接受自定义 role_type——预置 `BASIC_ROLE`、`PERSONAL` 在入口 20022 拒绝、先于服务-类型白名单，成员关系同步对 `BASIC_ROLE` 须声明后放行、对 `PERSONAL` 拒绝（T-PERM-124）；resource 侧为**类型级所有权**（T-PERM-052 定案，2026-09-05，取代 T-ACCESS-018 的行级口径：类型声明 `managedMode=SYNC`+`syncSourceService` 来源服务独占同步（所有权声明存 `type_definition.managed_mode`/`sync_source_service` 列）、MANAGED 类型管理面维护；事实链路六类型 USER/ORG/MENU/ROLE/TYPE_DEFINITION/CONDITION （T-PERM-048 增 CONDITION——公共条件模板的投影；授权页内联条件随授权行，T-ACCESS-175）种子声明 SYNC+access-service 内部来源（T-PERM-051 增 TYPE_DEFINITION；原 ADMIN_FILE 已随 T-ACCESS-165 移除），原保留清单与行级投影防线已收编删除）。`role_resource_permission` 属于权限面授权事实，不进入管理端写入。
- 外部 sync 的预期业务拒绝先于版本写入；成员依赖、归属或互斥拒绝后可用同版本重试。full-sync 返回 ItemResult 的业务失败逐项记录、成功项和缺失清理同事务提交；入口预检拒绝不进入处理，抛出的业务或技术异常整批回滚。正式错误与恢复边界见[契约总册 §19.3](../access-service-api-contract.md#193-同步接口通用响应与错误分类)。
- 角色类型支持面：预置类型在各入口的支持面见[契约总册 §10.6](../access-service-api-contract.md#contract-section-10-6)；分组角色类型 `GROUP_ROLE` 已整体退役（T-ACCESS-170），有效角色解析与原始持有候选只计直接持有行。
- `POSITION` 类型分配时可带组织关系字段，用于表达职位在某组织下的上下文。
- 分配或回收用户角色后，失效该用户有效角色缓存。

## 6. 场景四：配置基础角色权限

目标：为角色配置资源和操作权限，这是最核心的权限事实写入链路。**授权页面写链路收敛为唯一写入口 `apply-grant-plan`（2026-08-02 单入口收敛，2026-08-27 端点退役收口）**——所有页面写操作（新增/编辑/删除主权限与子权限、跨键替换）统一在一次 plan 中表达；`save/revoke/children/add-child/remove-child` **已从 Controller 删除（无映射 404，无存量调用方）**，`update-child/children-save/rebuild` 从未实现。

| 步骤 | 接口                                           | 关键入参                                                         | 结果                             |
| ---- | ---------------------------------------------- | ---------------------------------------------------------------- | -------------------------------- |
| 1    | `POST /api/access/resource-entity/create`        | `resourceTypeCode + resourceCode + codeType + name`              | 创建菜单、按钮、API、DATA 等资源 |
| 2    | `POST /api/access/operation-permission/list`     | `resourceTypeCode`                                              | 选择当前类型操作定义（按类型隔离，全局操作已退役） |
| 3    | `POST /api/access/permission-condition/create`   | `code + name + expression`（CEL 表达式）                        | 可选，创建复用的公共条件模板      |
| 4    | `POST /api/access/role-resource-permission/list` | `domainCode + roleTypeCode + roleExternalId + resourceTypeCode + includeChildren` | 读取当前类型权限（含跨类型子权限按 depend_on 挂父）与授权版本 `grantVersion` |
| 5    | `POST /api/access/role-resource-permission/apply-grant-plan` | `roleTypeCode + roleExternalId + expectedGrantVersion + plan{creates/updates/removes}` | 授权版本一致则单事务提交全部写意图（不一致 20082）             |
| 6    | `POST /api/access/role-resource-permission/list` | `domainCode + roleTypeCode + roleExternalId + resourceTypeCode`  | 验证角色权限（提交后刷新验证**继续沿用当前 MatrixContext 的单个 `resourceTypeCode`**，与第 4 步同口径） |

关键逻辑（`apply-grant-plan`，详见总册 §11.3/§11.4）：

- **单事务**：`creates`（新建记录：主权限可带 children 一次性建树；子权限用 `parentPermissionId` 挂父）+ `updates`（现有**主权限** canGrant/conditionCode/inlineCondition 微变更；**目标为子权限的 update 一律拒绝 -> 20043**，复审）+ `removes`（删除记录：主权限级联删子、子权限单条删）在**同一事务**内执行，任一失败整体回滚，无部分成功。
- **跨键替换**（范围/资源/操作变化）= removes 旧 + creates 新（同事务原子）；**子权限不迁移**，随旧主权限级联删除（预期行为），新主权限子权限在 creates 中显式配置。
- **授权版本乐观并发控制（T-ACCESS-171）**：原「无 CAS/无乐观锁」口径已由独立版本表 `role_grant_version` 取代——list 响应携带角色当前 `grantVersion`，提交携带 `expectedGrantVersion`，后端在 `RESOURCE_ENTITY` 锁内复核角色有效性后按该版本条件递增，不一致 -> **20082** 整批拒绝（计划一行不落），一致才进入统一预检与执行；仍不使用 `grant_revision` 列与 20037。后端靠授权版本条件递增 + 单事务原子 + uk 约束 + 受影响行数断言保证一致性。
- **统一预检**：所有规则（记录存在及角色/父归属、段间互斥、AUTO_DEP 只读 20034、canGrant 授权传递、SUB_PERM fail-closed 20011（父域解析走记录自身 resource_type）、MANUAL 单直接授权唯一性 20033、scopeMode/资源兼容、**主权限条件不变量 20041/20042（复审：仅主权限）**、**子权限属性系统不变量 20043（两种 create 形态非 null/false 拒绝、update 目标为子权限拒绝；优先级先于 20041/20042，见总册 §11.4）**、**内联条件表达式的 CEL 编译（不过即 20031，T-ACCESS-175）**）经 `prevalidateGrantPlan` 唯一预检入口执行。
- **受影响行数断言**：updates/removes 实际影响行数 ≠ 预期（并发删除/修改）-> 20036 整体回滚；plan 至少含一项变更，update 至少改 canGrant/conditionCode，拒绝重复 ID 与 update/remove 交叉 ID。
- **无幂等表/无 clientRequestId**（收窄；并发覆写防护见上方授权版本乐观并发控制）：前端 saving 期间按钮 disabled 防重复点击；授权版本冲突（20082）时自动重拉基线与版本并保留变更清单，提示核对后重新保存；超时提示刷新确认；后端靠授权版本条件递增 + 单事务原子 + uk 约束 + 受影响行数断言。
- 授权项用 `domainCode + resourceTypeCode + resourceCode + codeType + operationCode + scopeMode` 定位资源和操作；`operationCode` 必填并按类型专属定义校验适用性（全局操作已退役；操作定义只读取计划涉及的资源类型），该类型下没有同码定义 -> **20005**（不区分操作码是否存在于其他类型，T-PERM-125）；MANUAL 新授权一行只写一个操作。同一角色 + 资源/范围 + 操作 + 父权限最多一条 MANUAL 直接授权，`conditionCode/canGrant` 作为该记录的可变属性直接更新，重复 create -> **20033**（conditionCode/canGrant 不参与身份）。**属性不变量按主/子记录分类**：**主权限**条件不可转授（`conditionCode != null` -> `canGrant=false`，creates 主权限 + updates 结果态，违反 -> **20041**）且条件启用状态合规（**20042**，仅新写入/变更时校验——update 同 id 重写=存量保留豁免，见总册 §11.4）；**子权限**不承载条件/再授予（create 的 `conditionCode` 必须 null、`canGrant` 必须 false，违反 -> **20043**；update 目标为子权限一律 **20043**）。条件可选，create 填写 `conditionCode` 时必须存在且启用，update 变更到的新条件必须启用（同 id 重写豁免）。
- 写入后通过 Redis pub/sub 广播 `PermInvalidateEvent` 失效相关缓存（afterCommit）。（**已删除 `permission_version` 递增**，2026-06-20 审计 S-001/S-018；收窄：apply-grant-plan 单事务原子 + 受影响行数断言，无幂等表）。T-ACCESS-171 的 `role_grant_version` 是授权页乐观并发控制用的版本（只做相等比较），不参与缓存失效——递增不广播，缓存失效只经本事件

## 7. 权限查询引擎（共享内核与三执行器）

所有权限查询和校验统一经「共享内核 + 三个语义专用执行器」执行（T-ACCESS-173，[重构方案 §3](../iam-architecture-refactoring-design.md#module-2-engine)；判定面薄门面 `QueryGate` 承接业务层单点/批量入口，T-PERM-089）。读取来源与是否评估在入口上焊死，请求里没有可组合的「读哪里、评不评」开关：

| 入口 | 回答的问题 | 调用方 |
| --- | --- | --- |
| `DecisionExecutor.check` | 主体能否对目标做操作 | `QueryGate`、`auth/check`、`auth/batch-check` |
| `ScopeAndResourceExecutor.listAccessibleResources` | 主体持有哪些授权（读快照、完整评估、展示展开） | `auth/query-resources`、`effective-permission-codes`、菜单派生 |
| `ScopeAndResourceExecutor.queryScopes` | 在主资源上下文下能操作到什么范围 | `auth/query-scopes` |
| `ScopeAndResourceExecutor.listRawFacts` | 主体的原始授权行（不评估；读取来源必须显式给出） | 转授校验 `checkCanGrant`（`FRESH_DB`） |
| `AdmissionExecutor.checkAdmission` / `collectCandidates` | 主体能否进入某个操作 / 各准入要求的候选分支 | `auth/interface-admission`、网关快照构建 |

```
EngineKernel.execute（每次调用一个运行态）
    │
    ├─ 结构校验（零权限 I/O）与调用方上下文边界
    ├─ 主体解析 ──► User：有效角色（EFFECTIVE_ROLES）＋角色互斥双删（ROLE_MUTEX_RULE，T-PERM-075）/ Roles 直供
    ├─ 执行体
    │     判定（DecisionExecutor）
    │       ├─ TYPE_GRANT：只消费整类授权（scopeAll，1 SQL）
    │       │     类型级目标到此为止；实例目标在整类授权已通过时短路
    │       └─ INSTANCE：实例目标下推；判定面继承取祖先闭包 CTE
    │             每阶段：depend_on 父绑定（先于评估）→ 条件评估 → PERM_MUTEX 共同候选集合语义
    │     清单/范围（ScopeAndResourceExecutor）
    │       ├─ 装载整份授权事实（ROLE_PERM_SNAPSHOT 或数据库直查）
    │       ├─ 范围查询：用同一份清单判定主资源父权限（不通过整体拒绝、不收集范围）
    │       └─ depend_on 父绑定 → 关系适用性过滤 → 条件评估 → 权限互斥 → 展示投影 / 四态分组
    │     准入（AdmissionExecutor）
    │       ├─ 新鲜完整操作目录核查要求（配置故障优先于 NO_ROLE）＋覆盖当前要求的操作 ID 集
    │       ├─ ALL/实例候选合批读＋子行父结构批量核查（不评父条件）
    │       └─ 在线评本行条件、可存在性短路；候选收集只核条件可用状态并完整保留条件身份、随结果带出编译结果
    │          PERM_MUTEX 延后业务；可进入恒要求最终检查
    └─ 收尾 ──► 冲突证据 CONFLICT_DETECTED 本地 WARN 日志（不落库）→ 观测摘要 → 终态指标
```

**评估口径**：管理面写门禁条件评估拉平为评估（门面自动装配当前请求 clientIp，`ConditionEnvironment` 请求/主体/资源三维条件上下文，T-ACCESS-175 取代旧 `PermEvalContext`）；条目互斥（PERM_MUTEX）在判定、清单、范围三条路径上都按共同候选集合判定；**角色互斥（ROLE_MUTEX）在共享内核的主体解析阶段进全部查询入口**（User 主体内部等价解析，T-PERM-075）——判定/菜单权限串/接口快照消费互斥过滤后角色集，双删命中记 ConflictEvidence（T-PERM-063/088）；授权时校验沿 T-PERM-063 落地：`user-role/assign`、`batch-assign`、sync/full-sync BIND 写路径守卫（候选=未过期原始持有候选，U002 口径）20062/ROLE_MUTEX_CONFLICT + 规则 create/update 存量守卫 20063（详见 implementation §2.4，[历史定案原文](../../archive/2026-09-26/decision-registry-before.md) 2026-09-22 行）。

**内部 `scopeAll` 作为一等权限维度，对外统一映射为 `scopeMode`**：

- `PermViewAssembler`：按 `resourceType` 分组输出全量范围视图项，对外使用 `scopeMode=ALL`，例如 `DATA_EDIT + DEPT + scopeMode=ALL` 表示可编辑全部部门范围。

**两语义拆分**（T-PERM-057，Q1 定案）：

- **判定面继承（目标闭包）**：作用在查询前扩大目标集——查目标 X 时把 X∪同类型祖先链入查询（`DecisionTarget.inheritAncestors`；`selectSelfAndAncestorClosureBatch` 递归 CTE，止步同类型、软删截断、UNION 防环）。改变 allowed/denied。默认值矩阵：管理面写门禁/读过滤面**开**；/auth-check **关** + `inheritMode` 参数显式开（PARENT/BOTH——契约参数从「对单点判定结论无效」接通为闭包真实语义）；网关快照天然关；清单面不适用。`QueryGate.getDenied*` 逐目标独立判定后回映射输入键（条目挂祖先不误判 DENIED）。
- **展示面展开（展示行派生）**：作用在查询后为保留事实派生展示行（`PresentationEntry`，对外 `grantSource=INHERITED`）——不新增授权、不改变判定，只改变返回集合内容。`ResourceListRequest.expansion`（清单面 `includeInherited`/`includeChildren` 契约字段映射 CHILDREN/PARENTS/BOTH/NONE）；上溯/下溯均目标下推批量 CTE，不走全量图。scopeAll 条目（`resourceEntityId=null`）不参与展开。

**内部 AppService 使用 `PermResultUtils`** 将判定结果纯转换为对外响应（不经中间结果对象，设计 §9.1）：

- `PermResultUtils.toAuthCheckResp(DecisionOutcome)` — `check` 响应（`batch-check` = 多个独立目标一次判定请求，目标键=输入下标对齐，T-PERM-089）
- 拒绝抛出语义在调用方：AppService 显式 `if (!allowed) throw new SecurityException(...)`／管理轨经 `AdminPermissionValidator`（引擎与门面纯查询）

## 8. 场景五：配置子权限和数据范围

目标：在主权限下挂数据范围或其他附属权限，用 `depend_on` 表达主从关系。

| 步骤 | 接口                                                | 关键入参                                     | 结果                                       |
| ---- | --------------------------------------------------- | -------------------------------------------- | ------------------------------------------ |
| 1    | `POST /api/access/type-definition/update`（或 `create` 时携带） | `subPermChildTypeCodes`                        | 定义父资源类型允许挂载的子资源类型         |
| 2    | `POST /api/access/resource-entity/create`             | `resourceTypeCode=DATA + resourceCode`       | 创建数据范围资源                           |
| 3    | `POST /api/access/role-resource-permission/apply-grant-plan` | `plan.creates` 主权限带 `children` 嵌套（子权限写在父权限 children 内，一次性建树） | 写入主权限 + 子权限，`depend_on=父权限 id` |
| 4    | `POST /api/access/role-resource-permission/list`      | `includeChildren=true`                       | 查询主权限下子权限（同一 list 接口）       |
| 5    | `POST /api/access/auth/query-scopes`                  | 主资源业务键、主操作、范围资源类型和范围操作 | 运行时查询范围权限                         |

关键逻辑：

- **新父子树唯一通道 = `creates` 主权限带 `children` 嵌套**；`parentPermissionId` 仅引用提交前已存在的父记录（协议无临时关联键， P1-7）。
- 子权限继承父权限的角色，不需要再次传 `roleTypeCode + roleExternalId`。
- 删除主权限时级联软删子权限。
- 权限中心只返回数据范围事实，不生成业务 SQL，不解释业务字段。
- `auth/check` 适合只判断主权限是否允许；业务需要拿范围权限集合时，使用 `auth/query-scopes`。
- 内部 `scope_all=true` / 对外 `scopeMode=ALL` 表示该授权覆盖某个资源类型下全部范围资源，不需要创建 `data:all` 这类特殊资源。

## 9. 场景六：Gateway 接口级鉴权

目标：Gateway 在请求进入业务服务前完成操作准入判定（T-ACCESS-059 无迁移期切换；旧 API:ACCESS 快照链已删）。**准入快照为主链路**：Gateway 分别拉取两层快照（T-ACCESS-181）——服务路由表 `interface-admission-routes` 按 `(tenantId, serviceCode)` 共享一份，用户准入候选 `interface-admission-candidates` 按 `(tenantId, subjectTypeCode, userId, serviceCode)` 缓存（契约总册 §25）——后本地四态判定（两层各 ≤15s L1，Redis pub/sub 主动失效）：ALLOW 放行业务层做最终检查——无条件分支，或可下发条件（只引用 `request.*`，随快照带规范化文本）由网关用共享 CEL 运行时本地求值通过（T-ACCESS-176）；不可下发的条件分支与上下文子行 FALLBACK 回源 `interface-admission` 在线判定；DENY 403；配置故障（路由歧义/未知 schema 或条件身份/时效失败）503。网关只按候选的显式 `conditionKind` 分流，不以 `conditionId` 是否为空判定无条件。MAY_ENTER 仅表示存在候选资格，业务必须以实际目标做完整实例鉴权（方案 A 两层判定）。

| 步骤 | 执行方                   | 动作                                                                                                                                                |
| ---- | ------------------------ | --------------------------------------------------------------------------------------------------------------------------------------------------- |
| 1    | Gateway                  | 解析 Token 得到主体与租户，清洗外部伪造 Header，提取 `serviceCode + httpMethod`，经共享 `normalizedPath` 求规范化路径                                                         |
| 2    | Gateway                  | 分别查路由表缓存 `(tenantId, serviceCode)` 与候选缓存 `(tenantId, subjectTypeCode, userId, serviceCode)`；任一层未命中在同一个 5 秒截止内并行回源缺失的层后再判定       |
| 3    | Gateway                  | 逐层校验快照（协议版本、时效、服务编码，候选层另核主体回显与条件时区），对规范化路径从预编译路由表取全部匹配并收敛为唯一操作要求；路由歧义或配置故障返回 503                                |
| 4    | Gateway                  | 评该要求的候选分支：无条件分支，或可下发条件本地求值通过 → 允许（ALLOW）；有不可本地评估的分支 → 回源（FALLBACK）；都不成立 → 403（DENY）           |
| 5    | 权限面（access-service） | 回源时处理 `POST /api/access/auth/interface-admission` 在线判定：核查路由要求，收集候选，按当前请求上下文评估本行条件（延后业务互斥与父上下文判定） |
| 6    | 权限面（access-service） | 返回 `decision`（`MAY_ENTER` / `DENY`）、`reason`、`requiredPermission` 与 `finalCheckRequired`（恒 `true`）                                        |
| 7    | Gateway                  | 允许则转发业务服务（业务层对实际目标做最终检查），拒绝返回 403；在线端点返回错误信封或不可用时返回 503                                              |

拒绝原因（在线端点 `decision=DENY` 时携带）：

| reason               | 典型含义                                                                                |
| -------------------- | --------------------------------------------------------------------------------------- |
| `API_NOT_REGISTERED` | 服务未登记或已停用，或路径在该服务的启用路由里没有注册匹配；持有 ALL 也不放行未注册路径 |
| `USER_NOT_FOUND`     | 主体外部标识解析不到用户                                                                |
| `NO_ROLE`            | 主体没有有效角色（角色互斥过滤后为空同此）                                              |
| `NO_CANDIDATE`       | 没有覆盖该操作要求的候选授权                                                            |
| `CONDITION_NOT_MET`  | 有候选，但条件在当前请求上下文下都不通过                                                |

准入不执行 PERM 权限互斥，也不报告实例冲突；角色互斥在主体解析阶段过滤，命中时另行输出 `CONFLICT_DETECTED` WARN 日志（T-PERM-063），不作为本端点的 `reason`。

**Gateway 操作准入**：使用完整路由与业务操作要求做 ADMISSION_CANDIDATES 存在性判定，准入通过后业务仍须检查实际目标；协议见契约总册 §25。旧 API:ACCESS 在线/快照协议已退役。

> **注意（历史注记）**：原 `getEffectivePermissions` 的权限门禁从 `SYSTEM_CONFIG.VIEW` 改为按 targetType 对应的资源类型 VIEW 权限判定（T-PERM-033 定案；端点已随 T-PERM-059 删除，2026-09-10，门禁先例由 check 族与审计端点延续）。

## 10. 场景七：业务服务 SDK 鉴权与权限查询

目标：业务服务既能判断单个动作是否允许，也能查询用户可操作资源集合和数据范围。SDK 运行时接口入参不依赖权限中心内部数据库 ID，也不依赖管理端解释端点（原 `permission-view/*` 已随 T-PERM-059 删除，2026-09-10）；响应面按统一引擎消费方模型分族——check 族（check/batch-check）回传结果记录（matchedRoleIds/matchedPermissionIds，T-API-003 推翻 T-API-002 的 check 族裁剪），Query\* 响应族不泄漏内部 id（T-API-002 终态维持）。

| 能力           | 接口                                  | 典型场景                                                     | 结果                          |
| -------------- | ------------------------------------- | ------------------------------------------------------------ | ----------------------------- |
| 布尔鉴权       | `POST /api/access/auth/check`           | 打开报表前判断是否有 `VIEW` 权限                             | `allowed/reason`              |
| 批量鉴权       | `POST /api/access/auth/batch-check`     | 列表页按钮批量置灰                                           | 每个检查项的 `allowed/reason` |
| 可操作资源查询 | `POST /api/access/auth/query-resources` | 管理面查询可管理组织、角色、菜单                             | 资源业务键集合和命中操作      |
| 范围权限查询   | `POST /api/access/auth/query-scopes`    | example-service 查询报表可读、可编辑的城市、部门、门店等范围 | 范围权限集合                  |

### 10.1 管理面查询可管理对象

管理面可被权限控制的组织、角色、菜单资源由能力写编排层（原 access.application）在管理事实写入的同一事务内维护为本地权限投影（ORG/USER/MENU 资源与 ORG/POSITION 角色，T-ACCESS-018 收敛后类型码），运行时查询直接命中本地引擎。

| 查询目标           | 资源建模                                                      | 运行时查询                                                                                     |
| ------------------ | ------------------------------------------------------------- | ---------------------------------------------------------------------------------------------- |
| 用户能管理哪些组织 | `resourceTypeCode=ORG`、`resourceCode={sys_org.id}`         | `query-resources` 传 `resourceTypeCodes=["ORG"]`、`operationCodes=["UPDATE"]` 或其他管理操作 |
| 用户能管理哪些用户 | `resourceTypeCode=USER`、`resourceCode={sys_user.id}`       | `query-resources` 传 `resourceTypeCodes=["USER"]`、`operationCodes=["UPDATE","DELETE","ENABLE","RESET_PASSWORD"]` |
| 用户能管理哪些角色 | `resourceTypeCode=ROLE`、`resourceCode=role:{roleExternalId}` | `query-resources` 传 `resourceTypeCodes=["ROLE"]`、`operationCodes=["MANAGE"]` 或 `["ASSIGN"]` |
| 用户能看到哪些菜单 | `resourceTypeCode=MENU`、`resourceCode=menu:{menuCode}`       | `query-resources` 传 `resourceTypeCodes=["MENU"]`、`operationCodes=["VIEW"]`（树由调用方自建） |

调用链路：

1. 管理面入口从登录态取 `subjectTypeCode + subjectExternalId` 和 `X-Tenant-Id`。
2. 同进程调用权限面 `POST /api/access/auth/query-resources` 语义（本地 AppService/engine 直调，非跨服务 HTTP），传资源类型、操作码、业务域和上下文。
3. 权限面（引擎）解析用户有效角色、角色继承、资源继承、条件、冲突规则。
4. 权限面返回命中的 `resourceCode`、`operations`、`grantSources`（内部 id 字段族已随 T-API-002 裁剪，2026-09-06）。
5. 管理面用 `resourceCode` 回查本服务组织、角色、菜单表，过滤列表或组装树。

关键逻辑：

- 权限面不直接查询管理面业务表（引擎零直读 sys_*），只返回权限事实。
- 如果角色本身也是被管理对象，就必须把角色建模成 `resource_entity`；`abstract_role` 只表示授权主体，不等同于“可被管理的角色资源”。
- 菜单树展示基于 `query-resources` 平面列表由调用方自建（`treeMode` 树模式响应已于 2026-08-27 从契约移除，无真实消费方；最终排序、隐藏字段、路由元信息仍由管理面控制）。

### 10.2 example-service 查询报表范围权限

example-service 需要把报表建模为主资源，把城市、部门、门店、数据集等建模为范围资源。直接范围权限和依赖当前报表主权限的子权限会在运行时取并集。

| 步骤 | 动作             | 说明                                                                                |
| ---- | ---------------- | ----------------------------------------------------------------------------------- |
| 1    | 同步报表资源     | 例如 `resourceTypeCode=REPORT`、`resourceCode=report:sales`                         |
| 2    | 同步范围资源     | 例如 `resourceTypeCode=DATA`、`resourceCode=data:dept:A`                            |
| 3    | 配置直接范围权限 | 例如 A 部门主管角色拥有 `data:dept:A + DATA_READ`                                   |
| 4    | 配置报表主权限   | 推荐示例为 `report:sales + DATA_READ`、`report:sales + DATA_EDIT`                   |
| 5    | 配置子权限       | 在销售报表主权限下额外挂 `data:dept:B + DATA_READ`                                  |
| 6    | 运行时查询       | 调用 `POST /api/access/auth/query-scopes`，可同时传 `DATA_READ` 和 `DATA_EDIT`        |
| 7    | 业务过滤         | example-service 按 `scopeGroups[]` 分支处理：`scopeMode=INSTANCE` 时把返回的 `items[].resourceCode` 转换为查询条件，`scopeMode=ALL` 时不加范围过滤 |

运行时规则：

- 权限面（引擎）先判断用户是否拥有主资源操作，例如 `report:sales + DATA_READ` 或 `report:sales + DATA_EDIT`。
- 主权限全部不通过时，顶层 `reason="NO_PERMISSION"`，请求笛卡尔积对应的 `scopeGroups[]` 均返回 `scopeMode=DENIED`；响应不再包含旧 `allowed` 字段。
- 直接范围权限 `DIRECT` 与当前主权限下的子权限 `DEPENDENT` 按并集返回。
- 多个主操作和多个范围操作可以一次查询；范围操作必须被一个已通过的主操作激活。
- 主资源上的 `DATA_READ/DATA_EDIT` 是推荐范例，用于 example-service 表达报表承载数据的读写；其他业务系统可以定义自己的主操作和范围操作映射。
- 子权限也要参与条件计算和冲突处理，未满足条件的子权限不进入结果。
- 调用方必须按 `scopeGroups[].scopeMode` 分支处理，不得用 `items=[]` 推断语义：`ALL` / `DENIED` / `EMPTY` 都可能为空，只有 `INSTANCE` 使用 `items[]` 承载具体范围实例。
- 全量范围必须通过对外 `scopeMode=ALL` 显式表达，例如 `DATA_EDIT + DEPT + scopeMode=ALL` 表示可编辑全部部门范围；内部存储仍对应 `role_resource_permission.scope_all=true`。
- 权限中心不生成 SQL；example-service 自行把 `data:city:shanghai`、`data:dept:finance` 等资源键映射为查询条件。

### 10.3 运行时查询边界

- `auth/check` 和 `auth/batch-check` 解决“能不能做”。
- `auth/query-resources` 解决“能操作哪些资源对象”。
- `auth/query-scopes` 解决“允许访问主资源后，能操作哪些范围资源”。
- 管理端解释/排查端点族（原 `permission-view/*`）已删除（T-PERM-059，2026-09-10 删除重设计定案），新形态另立任务；审计双日志面已随 T-ACCESS-164 移除，当前无管理端排查读面。

## 11. 场景八：接口变更后的全量同步和权限影响

目标：服务发布后接口新增、删除或路径变化，权限中心跟随更新。

| 步骤 | 接口                                 | 关键入参                       | 结果                   |
| ---- | ------------------------------------ | ------------------------------ | ---------------------- |
| 1    | `POST /api/access/service-config/sync-v2` | 新的 FULL 接口列表（每条必填业务操作要求） | 权限中心计算 diff      |
| 2    | 自动处理                             | 新接口创建 API 资源和映射      | 可被授权（API 登记不产生授权，准入按业务操作要求评估） |
| 3    | 自动处理                             | 删除接口软删映射和自动创建资源 | Gateway 不再匹配旧接口 |
| 4    | 自动处理                             | 影响 API mapping / API 资源的 serviceCode | 广播 `PermInvalidateEvent.serviceCodes`，Gateway 清本地快照 |
| 5    | `POST /api/access/service-config/apis` | `serviceCode`                  | 验证最新接口映射列表     |

关键逻辑：

- 同步入口不做增量模式，减少接入方心智负担。
- 自动删除只应处理同一 `ownerServiceCode + maintainSource=SERVICE_SYNC` 范围内由接口同步创建的 API 资源，避免误删人工维护资源。
- 路径变更应视为旧接口删除和新接口新增。

## 12. 场景九：资源依赖自动补全

目标：授予同服务资源实例的显式权限时，自动补齐声明的目标权限，并在来源撤销时按剩余来源重算回收。

> **已规划、未交付**：采用[简化设计](../dependency-auto-grant.md)。070 服务认证与 078 协议校准已完成；071 编译/发布组件已落地、旧管理写入口与 autoGrant 已退役；072 角色物化已落地（AUTO_DEP 行经六入口同事务 diff 落库，运行时仍消费普通授权行、不遍历依赖图）。解释由 073 实施。

| 步骤 | 动作 | 结果 |
|---|---|---|
| 1 | 接入方独立调用资源 sync 或按类型 full-sync | 登记资源；无需依赖能力 |
| 2 | 有依赖需求时独立发布 manifest | 校验、编译为依赖图；SDK 协调可选 |
| 3 | 管理员通过 apply-grant-plan 授/撤显式权限 | 同事务完整重算受影响角色 AUTO_DEP 并 diff |
| 4 | 授权页查看自动结果与来源 | 按需共享推导解释，区分应有结果与实际落库 |
| 5 | 资源/依赖/定义变更 | 平台内部触发收缩/重算，提交后按既有权限变更机制失效缓存 |

resource_dependency.resource_entity_id 是源，depends_on_resource_entity_id 是目标。自动权限可独立使用，不替代 depend_on 父上下文模型，也不包含 API 操作派生。类型级/父继承不作种子，条件与操作规范化按设计 M2 收敛。

不按单来源字段单边清理（grantDepId 列已随 T-PERM-105 退役），不建逐完整路径 support。共享来源最后一个撤销才删除自动结果，独立 MANUAL 保留；正常撤销由主事务保证，不等待后台对账。

## 13. 场景十：冲突证据与排查

目标：为管理端、测试和运维提供判定事实与冲突证据的排查线索。权限写操作的审计追溯能力已随租户旧审计移除，归阶段五重做。

> 原「权限视图和审计排查」中的权限排查端点族（permission-view 七端点 effective-permissions/resource-tree/resource-users/role-permissions/explain/recent-changes + effective-roles）已整体删除（T-PERM-059，2026-09-10 删除重设计定案，新形态另立任务）；审计双日志面（操作日志、权限变更日志）已随 T-ACCESS-164 整体移除（[重构方案 §11.1](../iam-architecture-refactoring-design.md#s11-1-audit-boundary)）。

### 13.1 冲突证据的本地日志

引擎运行时互斥命中不落库：`QueryAuditCollector` 在每次执行结束时（`ExecutionObserver`）一次受控输出 `CONFLICT_DETECTED` WARN 日志，每条证据一行；角色对按「租户×用户×角色对」每 JVM 1 小时至多一条，PERM 规则证据不去重；输出失败回滚该条去重标记，任何输出期异常不覆盖主查询结果。格式与字段见[契约总册 §16.2](../access-service-api-contract.md#contract-section-16-2)。

### 13.2 排查链路（判定事实）

典型问题：用户反馈"我突然没有某个报表权限"或"我突然多了某个权限"——当前可做的只有经 check 族（/auth/check 结果记录全量回传，matchedPermissionIds 可定位授权行）确认判定事实与命中的授权行记录；定位是哪次变更引入需要变更时间线读面，归阶段五重做（[Q-060](../../pending-problems.md#q-060)）。

| 步骤 | 接口                             | 作用                                     |
| ---- | -------------------------------- | ---------------------------------------- |
| 1    | `POST /api/access/auth/check`      | 确认当前判定事实与命中的授权行记录       |

关键边界：

- 同一权限可能同时来自多个角色。如果角色 A 删除了某权限，但角色 B 仍授予同一权限，用户当前仍拥有该权限；重做的变更读面应表达为"可能影响"，不能写成"用户已失去权限"。
- 变更读面不承诺返回用户有效权限的精确历史 diff；按受影响用户及其当前/历史关联角色匹配是可选方向，首期以"排查线索完整"为目标，不做历史快照回放。

## 14. 场景十一：回收、删除和级联

目标：确保删除和回收不会留下可生效的悬挂权限。

| 场景                    | 接口                                                   | 级联或失效                              |
| ----------------------- | ------------------------------------------------------ | --------------------------------------- |
| 回收用户角色            | `POST /api/access/user-role/revoke`                      | 失效用户有效角色缓存                    |
| 回收角色权限            | `POST /api/access/role-resource-permission/apply-grant-plan`（plan.removes） | 级联软删子权限，失效角色权限快照与相关用户缓存 |
| 删除子权限              | `POST /api/access/role-resource-permission/apply-grant-plan`（plan.removes 填子权限 id） | 子权限单条删（removes 不区分主/子意图） |
| 删除资源                | `POST /api/access/resource-entity/remove`                | 软删资源、接口映射、角色权限、依赖关系；登记受影响角色和服务编码 |
| 删除角色                | `POST /api/access/abstract-role/remove`                  | 软删用户角色关系和角色权限，直清角色权限快照并失效用户缓存 |
| 删除用户                | `POST /api/access/abstract-user/remove`                  | 软删用户角色关系和个人角色权限          |
| 停用用户/角色/资源/服务 | 对应 update 接口                                       | 运行时鉴权直接拒绝或不参与计算          |

关键逻辑：

- 删除统一是软删除。
- 删除父权限必须级联删除 `depend_on` 指向它的子权限。
- 回收和删除不再写审计日志（租户侧审计已随 T-ACCESS-164 移除）。
- 任何影响鉴权结果的变更都必须触发缓存失效。

## 15. 是否满足目标的检查点

| 目标           | 检查方式                                                                                              |
| -------------- | ----------------------------------------------------------------------------------------------------- |
| 通用权限服务   | 外部系统只使用稳定业务键即可完成主体同步、授权和鉴权                                                  |
| 接口规范统一   | 全部接口走 `/api/access/*`，无 RESTful Path 参数，无 body `tenantId`                                    |
| SaaS 多租户    | 所有查询和写入都强制带 `X-Tenant-Id`，接口映射也按租户过滤                                            |
| Gateway 可接入 | `interface-admission` 与两层快照 `interface-admission-routes`/`interface-admission-candidates` 使用 serviceCode、method、path（在线端点收到原始 path 后经共享 `normalizedPath` 规范化再匹配；T-ACCESS-059 / T-ACCESS-181）；旧接口检查协议已退役 |
| SDK 可接入     | `auth/check`、`auth/batch-check`、`auth/query-resources`、`auth/query-scopes` 入参全部走业务键、不要求内部数据库 ID；响应面 check 族按 T-API-003（2026-09-09 定案推翻 T-API-002 check 族裁剪）回传结果记录（matchedRoleIds/matchedPermissionIds），Query\* 响应族不泄漏内部 id（T-API-002 终态维持）   |
| 管理端可解释   | 暂不满足：权限视图（T-PERM-059）与操作日志、变更日志（T-ACCESS-164）已删除，当前仅 `auth/check` 确认判定事实，重做归阶段五（Q-060）                                                  |
| 数据权限可表达 | `depend_on` 子权限和直接范围权限共同表达主资源上下文内的有效范围，运行时通过 `auth/query-scopes` 查询 |
| 接口同步简单   | 首期只有 FULL 同步，接入服务不需要维护增量事件                                                        |
| 缓存一致性     | 权限变更、依赖变更、角色关系变更都能通过 `PermissionChangeContext` 登记影响范围，并在事务提交后触发精确缓存失效和 Redis 广播 |

## 16. 仍需实现时重点校验

- `abstract_role.external_id` 唯一约束为 `uk_abstract_role_external (tenant_id, role_type, external_id)`（**无业务域列**，schema L147）；解析 `roleTypeCode + roleExternalId` 定位角色，**不携带 domainCode 过滤**（domainCode 仅域存在性校验， P2-2 同步修正）。
- `type_definition.type_value` 必须在同一 `tenant_id + type_key` 内全局唯一，不能按业务域重复分配相同值。
- `operationCode` 在解析时必须结合 `resourceTypeCode`，避免不同资源类型下同名操作产生歧义。
- `resourceCode` 必须结合 `resourceTypeCode + codeType` 解析，避免多编码歧义（`domainCode` 不参与资源解析， P2-2 同步）。
- `auth/query-resources` 和 `auth/query-scopes` 必须与 `auth/check` 共用同一共享内核与阶段算法（主体解析、条件、互斥、父绑定、关系过滤），避免查询结果和布尔鉴权结果不一致。
- `role_resource_permission.scope_all` 必须显式参与查询结果，不能用空结果或特殊资源编码隐式表示全量范围。
- `canManage=true` 只允许授权同一条权限，不能扩大资源、操作或范围；可授权对象候选范围由业务服务控制。
- 所有 Request DTO 必须移除 `tenantId`。
- 所有列表响应必须包装成 `data.items`，不能直接返回数组。

### example 行列消费验收

query-scopes 的真实业务 SQL 消费由 example 的固定字段目录、策略版本和行列执行器完成；引擎仍只返回权限事实，不负责拼业务 SQL。普通用户、四态、跨报表字段身份和多租户链路的验证见 [T-PERM-036](../../archive/2026-10-20/tasks/T-PERM-036.md)，不新增第二套查询或授权算法。
