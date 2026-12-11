---
doc_type: design
title: 默认组织树与用户生命周期设计
status: adopted
domain: org-user
last_reviewed: 2026-12-11（T-ACCESS-177：§5.5 类型所有权声明改结构化列口径，条件投影去来源限定，投影维护范围去掉 `sys_menu`）；此前 2026-12-07（T-ACCESS-170：sys_user_org.tree_config_id 落地、org_type 整数两值、single_assoc 按树计数、主组织默认树口径、成员归属快照守卫（默认树与非默认树同款）与菜单去投影；Q-066 随列类型收敛）；此前 2026-12-06（T-ACCESS-165：事实链路类型清单去掉 ADMIN_FILE）；此前 2026-11-30
---

# 默认组织树与用户生命周期设计

> 状态：**v1.0 定稿**（2026-06-10）。本文固化“默认组织树作为用户目录/身份池”的设计，用于约束多组织树场景下用户生命周期、组织成员关系、权限资源建模和同步逻辑。
>
> 关联文档：`architecture.md`、`org-user-permission-contract.md`、`../archive/2026-06-21/api-gap-analysis.md`（已归档，16 个 🔧 接口已实现）、`engine/overview.md`、`access-service/src/main/resources/db/migration/V1__init_schema.sql`（Flyway 迁移脚本，唯一权威 DDL 编辑源；原 admin-service 服务设计已归档至 `../archive/2026-08-22/admin-service.md`）。

---

## 1. 背景

AccessMesh 支持多棵组织树，以适配企业中不同维度的组织结构，例如行政组织、岗位体系、项目团队、区域条线等。

早期考虑过抽象一个独立 `USER_POOL` 资源类型，用于管理可被加入各组织树的用户集合。但当用户规模达到数千到数万人时，独立用户池会带来额外管理界面、授权模型和候选集查询复杂度。

因此本设计采用更贴近现有 admin-service 模型的方案：

> **默认组织树就是租户内用户目录/身份池。**

默认组织树负责用户生命周期；其他组织树只管理“已有用户与本组织节点的关系”。

---

## 2. 核心决策

| 决策 | 说明 |
|------|------|
| 默认组织树承担用户目录语义 | `sys_org_tree_config.is_default=true` 的组织树不是普通展示默认值，而是租户内身份目录树。 |
| 用户生命周期只归默认组织树 | 创建用户、删除用户、禁用/启用、重置密码、账号资料维护属于 `USER` 资源类型权限（T-ACCESS-018 收敛，原 ADMIN_USER），不下放给普通业务组织树管理员。 |
| 非默认组织树只维护成员关系 | 非默认组织树可以添加/移除已有用户与本组织节点的关系，不能创建、禁用、删除真实用户。 |
| 不新增 `USER_POOL` 资源类型 | 用户池概念由默认组织树承载，避免额外资源类型和额外授权面。 |
| 候选用户不是全租户用户 | 给非默认组织增加成员时，候选集来自默认组织树中操作者可见/可管理范围内的用户，而不是所有用户。 |
| 组织成员关系必须投影为权限角色关系 | `sys_user_org` 是权限事实来源之一，变化后必须由 `access.application` 同事务稳定投影为本地 `user_role`。 |

---

## 3. 权限边界

### 3.1 用户生命周期权限

用户生命周期操作使用 `USER` 资源类型：

| 操作 | 权限 | 说明 |
|------|------|------|
| 新建用户 | `USER:CREATE` | 只能创建到默认组织树。 |
| 修改用户资料 | `USER:UPDATE` | 作用于用户身份本身；自我修改可保留业务豁免。 |
| 删除用户 | `USER:DELETE` | 高危生命周期操作，只能由身份目录管理员执行。 |
| 启用/禁用用户 | `USER:ENABLE`（toggle，v1.4 DISABLE 并入） | 高危生命周期操作，不属于普通组织成员管理。 |
| 重置密码 | `USER:RESET_PASSWORD` | 高危账号操作，不属于普通组织成员管理。 |

### 3.2 组织成员关系权限

用户与组织、岗位、团队等节点的关系管理使用 `ORG 成员关系操作（普通组织 MANAGE_MEMBER / 岗位 ASSIGN_POSITION_USER，经 OrgOperationCodeMapper.resolveForUserOrg 分发；原口径 ORG:UPDATE 已随 v1.4 精化）`，作用点是目标组织/岗位实例：

| 操作 | 权限 | 说明 |
|------|------|------|
| 给非默认组织增加成员 | `ORG 成员关系操作（普通组织 MANAGE_MEMBER / 岗位 ASSIGN_POSITION_USER，经 OrgOperationCodeMapper.resolveForUserOrg 分发；原口径 ORG:UPDATE 已随 v1.4 精化）` | 添加已有用户与目标组织的关系。 |
| 从非默认组织移除成员 | `ORG 成员关系操作（普通组织 MANAGE_MEMBER / 岗位 ASSIGN_POSITION_USER，经 OrgOperationCodeMapper.resolveForUserOrg 分发；原口径 ORG:UPDATE 已随 v1.4 精化）` | 只删除关系，不删除用户身份。 |
| 给岗位挂载/移除用户 | `ORG 成员关系操作（普通组织 MANAGE_MEMBER / 岗位 ASSIGN_POSITION_USER，经 OrgOperationCodeMapper.resolveForUserOrg 分发；原口径 ORG:UPDATE 已随 v1.4 精化）` | 岗位是特殊组织，仍走组织成员关系。 |

默认组织树上的成员变更具有身份目录含义，不能与非默认组织树采用同一套普通关系操作语义。移动用户默认归属、解除默认树关系、切换主组织等操作必须按用户生命周期/身份目录规则单独校验。

### 3.3 功能角色权限

用户详情中分配 BASIC_ROLE、PERSONAL 等功能角色，仍使用 `ROLE:MANAGE`。这类操作不归 `ORG` 或 `USER` 资源类型；各角色类型在各入口的支持面见[契约总册 §10.6](access-service-api-contract.md#contract-section-10-6)。

---

## 4. 数据模型语义

### 4.1 admin-service

| 表 | 语义 |
|----|------|
| `sys_user` | 用户身份事实源。用户创建、启停、删除均以该表为准。 |
| `sys_org` | 多组织树节点事实源。一个组织节点同时可能是可管理资源和角色容器。 |
| `sys_org_tree_config` | 组织树配置。`is_default=true` 的树承担身份目录语义。 |
| `sys_user_org` | 用户与组织节点关系。默认树关系表达用户目录归属；非默认树关系表达业务组织成员关系。 |

`sys_user_org.tree_config_id`（T-ACCESS-170，`BIGINT NOT NULL`、无默认值）在关系写入时由 `OrgTreeConfigDomainService.resolveTreeConfigs` 解析为 `org_id` 所属的树配置；游离组织（不存在或不落在任何已配置树下）在解析阶段整批拒绝 `ORG_TREE_ROOT_NOT_RESOLVED`，不写任何默认值。`single_assoc` 与 `is_primary` 按 `(tenant_id, user_id, tree_config_id)` 维度校验（§6、§7），不再展开默认树反查。树根仍须互不重叠（§7.1）。快照与组织实际所属树的一致性由写入口守卫保证（§7.0）：组织不可跨树移动、树根不可重叠、默认树改根先受身份目录归属损失判定约束；改根后被移出范围内存在成员关系（默认树与非默认树同款）、或树配置树下存在成员关系时拒绝（成员归属快照守卫，11019）。

`sys_org.org_type`（T-ACCESS-170）：列为 `SMALLINT NOT NULL CHECK (org_type IN (1, 2))`，`1` 为组织、`2` 为岗位；实体与接口线格式同为 Integer（T-API-011），写入点只有开通初始化的根组织与管理接口，编辑不能改类型。原按用途分列的字符串兼容规则（标签 `ORG`/`POSITION` 归一、读面降级为无类型、父节点准入白名单，Q-066）随列类型收敛一并删除：

- 岗位判定唯一入口 `OrgOperationCodeMapper.isPositionOrg`（决定操作码分派、角色投影类型与父节点准入）：`2` 为岗位，其余取值不是岗位；岗位下挂节点、以岗位为父节点拒绝。
- 开通校验：默认树根组织必须为 `1`。
- 按类型筛选：组织树与分页按整数精确匹配。
- 死列 `sys_org.path` 与索引 `idx_org_path` 已删除。

### 4.2 permission-center

同一个 admin 侧对象可能在 permission-center 中落成不同类型的事实：

| admin-service 对象 | permission-center 事实 | 用途 |
|--------------------|------------------------|------|
| `sys_user` | `abstract_user(subjectTypeCode=LOCAL_USER, subjectExternalId=sys_user.id)`（原 ADMIN_USER 更名） | 作为权限主体参与鉴权。 |
| `sys_user` | `resource_entity(resourceTypeCode=USER, resourceCode=sys_user.id)` | 作为被管理资源支持实例级用户管理权限。 |
| `sys_org` | `resource_entity(resourceTypeCode=ORG, resourceCode=sys_org.id)` | 作为可管理组织资源支持组织实例权限。 |
| `sys_org` | `abstract_role(roleTypeCode=ORG/POSITION, roleExternalId=sys_org.id)` | 作为组织/岗位角色容器参与授权主链。 |
| `sys_user_org` | `user_role(abstract_user -> abstract_role)` | 把组织成员关系落成权限计算事实。 |

关键区分：

- `abstract_user` 是”谁在访问系统”。
- `resource_entity(USER)` 是”哪个用户对象被管理”。
- `resource_entity(ORG)` 是”哪个组织对象被管理”。
- `abstract_role(ORG/POSITION)` 是”组织/岗位成员关系带来的角色”。

这些概念不能混用。

**admin-service 不存储 permission-center 的任何内部主键 ID。** 所有跨服务操作统一使用业务键定位：`abstract_user` 用 `subjectTypeCode + subjectExternalId`，`resource_entity` 用 `resourceTypeCode + resourceCode`，`abstract_role` 用 `roleTypeCode + roleExternalId`。permission-center 内部通过 `TypeResolutionService` 解析业务键到内部 ID，已有 L1 Cache → L2 Redis → DB 三级缓存。

---

## 5. 投影契约

### 5.1 用户投影

用户投影必须覆盖两个事实，由 `access.application` 在写入 `sys_user` 的同一事务内维护（本地投影，业务键定位，不回填内部 ID）：

1. `sys_user -> abstract_user(subjectTypeCode=LOCAL_USER, subjectExternalId=sys_user.id)`
   - `enabled` 跟随 `sys_user.status`（仅 0=停用/1=启用，管理员手工启停；登录失败临时锁定不落库、不触发投影禁用——Redis 失败计数键剩余 TTL 即锁定时长，键过期自动恢复，T-ADMIN-022）

2. `sys_user -> resource_entity(resourceTypeCode=USER, resourceCode=sys_user.id)`
   - `codeType = default`
   - `name = sys_user.name`

后续所有操作（user_role 写入、权限校验、缓存失效）均通过业务键引用，由本地权限引擎解析。

### 5.2 组织投影

组织投影必须同时覆盖两条线，由 `access.application` 在写入 `sys_org` 的同一事务内维护（本地投影，业务键定位，不回填内部 ID）：

1. 组织作为可管理资源：`resource_entity(resourceTypeCode=ORG, resourceCode=sys_org.id)`
   - `codeType = default`
   - 父节点通过 `resourceTypeCode=ORG + resourceCode=父sys_org.id` 定位，permission-center 内部解析 parentId
   - `extra` 建议包含 `orgType`、`treeConfigId`、`rootOrgId`、`isDefaultTree`、`level`、`leaderId`（历史设计建议，投影实现从未写 resource_entity(ORG).extra——orgType 语义由 sys_org.org_type 承载，T-ACCESS-035 实核注记）

2. 组织作为角色容器：
   - 普通组织 → `abstract_role(roleTypeCode=ORG, roleExternalId=sys_org.id)`
   - 岗位 → `abstract_role(roleTypeCode=POSITION, roleExternalId=sys_org.id)`
   - 父节点通过 `roleTypeCode + roleExternalId` 定位

实现上不再需要在 `sys_org` 表分别存储资源 ID 和角色 ID。

### 5.3 成员关系投影

`sys_user_org` 变更后由 `access.application` 在同一事务内投影为本地 `user_role`：

- 新增关系：通过业务键定位 `abstract_user` 和 `abstract_role`，写入 `user_role`。
- 删除关系：回收对应 `user_role`（投影缺失 fail-closed 整体回滚）。
- 岗位成员 relation 指向所属组织角色（POSITION 绑定/解绑须传入所属组织上下文）。
- 分配/回收后必须失效用户有效角色缓存（事务提交后经 `@PermissionChange` 广播）。

组织/岗位成员关系由 `access.application` 在同一事务内投影为 `user_role`（`LocalProjectionDomainService.bindUserOrg/unbindUserOrg`）。外部 sync 不得再提交 `sourceType=SYS_USER_ORG`。功能角色分配（BASIC_ROLE/PERSONAL）走正式用户角色管理接口和 `ROLE:MANAGE` 门禁。

非默认组织树的成员关系变更不得触发用户禁用、删除或 `abstract_user` 删除。

### 5.4 同事务本地投影

`sys_user`、`sys_org`、`sys_user_org` 的写入与对应权限投影在同一 PostgreSQL 事务内完成，不再写 `sys_sync_task`，也不再 Feign 自调用；`sys_menu` 不做资源投影（T-ACCESS-170）。见 [`access-service-architecture.md`](access-service-architecture.md) §4。

| 管理事实 | 投影动作 |
|----------|----------|
| `sys_user` | `upsertAdminUser` 及批量形态；删除时经 `ProjectionCleanupDomainService.cleanupUserProjections` 级联清理主体、绑定、USER 投影行与目标侧授权 |
| `sys_org` | `upsertAdminOrg`；删除时经 `ProjectionCleanupDomainService.cleanupOrgProjection` 级联清理容器角色、ORG 投影行与授权 |
| `sys_user_org` | `bindUserOrg` / `unbindUserOrg`（含批量形态） |

本地投影 `owner_service_code=access-service`，不写 `sync_metadata`。外部业务服务仍使用 `/api/access/**/sync` 与 `sync_metadata`。`role_resource_permission` 属于权限面授权事实，不由管理事实投影产生。

### 5.5 全量校准同步（仅外部业务服务）

> T-ACCESS-005（2026-08-15）整改：内部同步子系统（`sys_sync_task`、Feign、调度重试）已删除，
> access-service 对 `sys_user`/`sys_org`/`sys_user_org` 的写入由能力写编排层
> 在同一事务内直接维护本地权限投影（见 §5.4；`sys_menu` 不做资源投影，T-ACCESS-170），**不再需要也不应发起 full-sync 校准**。
> 本节的 full-sync 语义仅适用于仍通过 `/api/access/**/sync` + `sync_metadata` 同步的外部业务服务。

全量同步用于修复外部业务服务单次同步漏发、重试耗尽、权限中心数据误删或多余同步事实残留，不替代单次同步。全量同步采用 permission-center 分领域校准接口：外部业务服务按强制 scope 上报该范围内完整事实，permission-center 在同一 source/scope 下对比自身同步事实，补齐缺失并清理多余数据。全量校准可以生成或执行 `UPSERT/BIND/DISABLE/DELETE/UNBIND`。

全量校准采用单请求全量接口，不做 begin/upload/commit 批次协议；因此 scope 必须足够小且明确，禁止默认按全租户清理。建议 scope：

| 领域 | 接口 | scope 示例 |
|------|------|------------|
| 主体 | `POST /api/access/abstract-user/full-sync` | `subjectTypeCode={subjectTypeCode}` |
| 角色 | `POST /api/access/abstract-role/full-sync` | `roleTypeCode={roleTypeCode}&treeRootExternalId={treeRootExternalId}` |
| 用户角色关系 | `POST /api/access/user-role/full-sync` | `sourceType={sourceType}&roleTypeCode={roleTypeCode}&treeRootExternalId={treeRootExternalId}` |
| 资源实体 | `POST /api/access/resource-entity/full-sync` | `resourceTypeCode={resourceTypeCode}` |

外部业务服务发起全量校准时必须按依赖顺序编排（**类型必须为外部业务服务自有类型**）：

1. `abstract_user/full-sync`：同步有效用户主体（`subjectTypeCode` 为外部服务自有用户类型）。
2. `resource-entity/full-sync(resourceTypeCode=<外部资源类型>)`：同步外部资源实体。
3. `abstract-role/full-sync(roleTypeCode=<外部角色类型>&treeRootExternalId={treeRootExternalId})`：同步外部角色容器。
4. `user-role/full-sync(sourceType=<外部 sourceType>&roleTypeCode={roleTypeCode}&treeRootExternalId={treeRootExternalId})`：同步外部成员关系。
5. 其他资源按资源类型调用 `resource-entity/full-sync`。

> **评审 P2（2026-08-15）**：禁止使用 `LOCAL_USER`（subject 保留键，原 ADMIN_USER 更名）/`ORG`/`POSITION`/`SYS_USER_ORG` 等 access-service 本地投影保留键（resource 侧为类型级所有权——T-PERM-052 定案 2026-09-05：类型声明 `managedMode=SYNC`+`syncSourceService` 独占同步（所有权声明存 `type_definition.managed_mode`/`sync_source_service` 列），事实链路六类型 USER/ORG/MENU/ROLE/TYPE_DEFINITION/CONDITION （T-PERM-048 增 CONDITION——公共条件模板的实例投影）由种子声明 SYNC+access-service（T-PERM-051 增 TYPE_DEFINITION；原 ADMIN_FILE 已随 T-ACCESS-165 移除），原行级 owner 检查已收编删除）——外部 sync/full-sync 携带保留键会被以 20045（`LOCAL_PROJECTION_IMMUTABLE`）拒绝（subject/role/user_role 通道）或类型所有权门禁以 `RESOURCE_TYPE_OWNERSHIP_DENIED` 拒绝（resource 同步通道，同步拒绝响应而非 20055——20055 是管理面资源 CRUD 的拒绝码）；access-service 对 `sys_user`/`sys_org`/`sys_user_org` 的投影由能力写编排层同事务维护（§5.4；`sys_menu` 不做资源投影，T-ACCESS-170），不参与任何 full-sync。

外部业务服务的单次删除/禁用仍必须生成对应 `DISABLE/DELETE/UNBIND` envelope；全量校准是最终一致性兜底，不是跳过单次同步的理由。

`businessKey` 与 `scopeKey` 编码格式统一以 `access-service-api-contract.md` §19.7 为准；本文档只描述领域顺序，不维护另一套拼接规则。

---

## 6. API 语义

| 场景 | 契约 |
|------|------|
| 用户目录列表 | 查询默认组织树下用户，并按操作者在默认树中的可见/可管理范围过滤。 |
| 组织成员列表 | 查询目标组织已有成员，权限锚定目标组织。 |
| 添加成员候选集 | 从默认组织树中查询候选用户，并排除目标组织已有成员。不得默认暴露全租户用户。 |
| 创建用户 | 只能创建到默认组织树；`orgId` 必须属于默认组织树。 |
| 非默认树添加成员 | 只能建立用户与目标组织关系，不得删除该用户其他树关系。 |
| 非默认树移除成员 | 只能删除目标关系，不得删除用户身份。 |
| 设置主组织 | 仅默认组织树内生效：`user-org/set-primary` 的目标组织不属于默认树时拒绝（11014 `PRIMARY_MUST_BE_IN_DEFAULT_TREE`）；`user-org/assign` 携带 `primaryOrgId` 时仅当其所属树为默认树才写主标记，非默认树关系行 `is_primary` 恒为 false（按 `tree_config_id` 判定，T-ACCESS-170）。 |

`/api/access/user-org/assign` 不得再采用“先删除用户所有组织关系再插入新关系”的全局替换语义。允许的实现方式只有两类：

1. 纯追加/幂等添加目标关系。
2. 在明确传入树上下文后，仅替换该树内关系。

---

<a id="default-tree"></a>

## 7. 默认组织树治理

默认组织树必须满足以下约束：

- 每个租户最多一棵默认组织树；业务上应保证存在且只有一棵身份目录树。
- 默认组织树根节点不能与其他组织树根节点形成祖先/后代重叠。
- 已存在用户时，切换默认组织树属于高危迁移动作，不应作为普通配置开关。
- 删除默认组织树或默认树节点时，必须先处理其下用户身份归属，不允许造成有效用户无默认树归属。
- `single_assoc=true` 的树内，用户的「已有组织归属数 + 本次新增数」不得超过 1，超出整批拒绝（10106 `ORG_SINGLE_ASSOC_VIOLATION`）；按 `sys_user_org.tree_config_id` 分树计数，岗位关系不计入，岗位树可多归属（T-ACCESS-170）。
- 改根使组织移出树（默认树或非默认树）时，被移出范围上不得留有成员关系（§7.0 成员归属快照守卫）。

### 7.0 写入口守卫落地（T-ORG-002，2026-09-21；U001 拍板=拒绝并提示人数）

上列约束中「切换默认树高危」「删除默认树/节点先处理归属」两条已由写入口守卫强制（F001 修复——组织删除曾绕过成员最后归属保护）：

| 入口 | 守卫 | 错误码 |
|---|---|---|
| `org/delete`（默认根） | 无条件拒绝，无子节点同样拒绝（删根摧毁身份目录且 tenant 1 固定图重启失败） | 11017 `ORG_DEFAULT_ROOT_DELETE_FORBIDDEN` |
| `org/delete`（默认树内叶子） | 任一成员失去默认树最后归属则整体拒绝，message 含受影响人数 | 11013 `USER_LOSE_DEFAULT_TREE_HOME` |
| `user-org/remove`（默认树内） | 最后归属拒绝——与组织删除同码即同一业务结果（级联删除与直接移除一致） | 11013 `USER_LOSE_DEFAULT_TREE_HOME` |
| `org-tree-config/set-default` | 旧默认树存在任一用户归属时拒绝；空租户（无归属）可切换 | 11018 `ORG_TREE_CONFIG_DEFAULT_PROTECTED` |
| `org-tree-config/update`（默认配置改 rootOrgId） | 复用同款归属判定，将使任一用户失去归属则拒绝；安全扩围（新根子树 ⊇ 旧子树）放行 | 11018 `ORG_TREE_CONFIG_DEFAULT_PROTECTED` |
| `org-tree-config/update`（默认配置改 rootOrgId） | 成员归属快照守卫：归属损失判定通过后，被移出默认树的组织范围（旧根子树 − 新根子树）上存在任一成员关系则同样拒绝，message 含受影响人数；安全扩围放行 | 11019 `ORG_TREE_MEMBERS_EXIST` |
| `org-tree-config/delete` | 默认配置行无条件拒绝（身份目录结构性存在；无默认配置的租户放行） | 11018 `ORG_TREE_CONFIG_DEFAULT_PROTECTED` |
| `org-tree-config/update`（非默认配置改 rootOrgId） | 成员归属快照守卫：被移出树的组织范围（旧根子树 − 新根子树）上存在任一成员关系则拒绝，message 含受影响人数；成员全部留在保留范围与安全扩围放行 | 11019 `ORG_TREE_MEMBERS_EXIST` |
| `org-tree-config/update`（`single_assoc: false -> true`） | 单关联收紧守卫：在既有 SYS_ORG 锁内检查该树配置下是否存在持有超过 1 条非岗位（`org_type <> 2`）组织归属的用户，存在则拒绝，message 含受影响人数 | 10106 `ORG_SINGLE_ASSOC_VIOLATION` |
| `org-tree-config/delete`（非默认配置） | 成员归属快照守卫：树范围（根 + 全部后代）上存在任一成员关系则拒绝，提示先移除成员关系（未来若需支持非默认树一键解散，可提供显式「清理成员后删除树配置」的单独运维入口，不放宽默认删除拒绝） | 11019 `ORG_TREE_MEMBERS_EXIST` |

共享判定收敛于 `OrgTreeConfigDomainService.findUsersLosingDefaultHome(old, new)`（批量两查、无逐用户 SQL）；锁覆盖=守卫族全部参与方：`org/delete` 守卫在三树锁内、树配置三守卫入口挂 SYS_ORG 树锁（锁内重读配置，防并发写窗口快照过期）、成员关系两写入口（`user-org/assign`/`remove`）在门禁后挂 SYS_ORG 树锁（成员写不持锁时，并发 deleteOrg/setDefault 的守卫读与成员写交错可双放行致归属归 0——同锁串行后窗口闭合）。tenant 1 固定图根业务键漂移由 bootstrap 重启检测兜底（与菜单根 code 漂移同口径），写入口不重复拦截。树根重叠由 §7.1 的创建/改根共享守卫独立检查（T-ORG-004）；创建配置同样持 SYS_ORG 锁，默认身份目录守卫保持原范围。事故态（守卫上线前的存量/直改库）诊断与定点恢复见 [runbook-default-tree-recovery](../ops/runbook-default-tree-recovery.md)。

成员归属快照守卫（T-ACCESS-170）针对 `sys_user_org.tree_config_id` 的另一类失配：组织移出树后，留在原处的关系行仍指向原树。判定收敛于 `OrgTreeConfigDomainService.findUsersInRemovedRange(roots, retained)`（树范围一次批量 CTE，成员关系分批加载），只看被移出范围上是否存在关系行，不看用户是否在保留范围内另有归属。改根收窄后留有关系行时，用户再被追加到该树新根下的组织会被单关联校验按快照误拒；树配置删除后同一批组织另建新树时，旧关系行不计入新树，单关联被绕过。上述入口与归属损失判定同持 SYS_ORG 树锁。默认树改根在归属损失判定之后同受本守卫约束：`single_assoc=false` 的默认树收窄时，同时挂在保留范围与移出范围上的用户不失去归属，但移出范围上的关系行会留下指向默认树的快照，`user-org/assign` 会据此把主组织置到默认树之外，故同样拒绝（[Q-094](../pending-problems.md#q-094) 收敛）。

`set-primary` 与 assign/remove 共用默认树解析和同一树写锁；目标不存在与无权分别按 10101/403 返回，不为隐藏存在性改写已采纳顺序。set-default 在有成员归属时拒绝，update 的安全扩围按本节既有规则放行；默认归属约束采用宁严勿松的取舍。[来源](../archive/2026-09-26/decision-registry-before.md)（原第 161 行）及[历史决定](../archive/2026-09-26/decision-registry-history.md)（原第 36 行）。

### 7.1 组织树归属解析约定

**树根互斥（T-ORG-004，2026-10-04 确认）**：create 与 update 改根在既有 SYS_ORG 事务锁内共用领域守卫，候选根必须存在且与租户其他有效配置的根互不相同、互非祖先/后代，冲突返回 `11003 ORG_TREE_ROOT_OVERLAP`。更新时排除配置自身；默认与非默认树同规，T-ORG-002 归属保护同时成立。组织结构移动已由跨树移动拒绝和同一树写锁保护。当前无部署环境，开发脏库走既有重建流程，不新增存量迁移或多根择一兜底；新守卫不声称清理了历史/直写重叠数据。

user-org / user_role 同步链路上的 `treeRootExternalId` 必须由统一 resolver 解析得出：

- 任意 `orgId` 必须能沿 `SysOrg` 父链反查到唯一一个 `SysOrgTreeConfig.rootOrgId`，命中条件为：
  - 该 org 自身 `id ∈ rootOrgId 集合`；或
  - 该 org 的某个祖先 `id ∈ rootOrgId 集合`。
- 不能反查命中的 org 视为**游离 org**，禁止参与 user-org / user_role 同步，必须以业务异常 `ORG_TREE_ROOT_NOT_RESOLVED` 中断。
- 增量（`UserOrgWriteAppServiceImpl.assignUserToOrgs`）与外部业务服务的全量同步必须使用同一套解析入口：
  - 增量（成员关系写入，T-ACCESS-170）：`OrgTreeConfigDomainService.resolveTreeConfigs(tenantId, orgIds)` —— **批量解析**，返回 orgId → 树配置，同时是 `sys_user_org.tree_config_id` 的唯一来源；
  - 组织移动的跨树校验：`OrgTreeConfigDomainService.resolveTreeRootExternalId(tenantId, orgId)` —— 单条解析；
  - 全量：`OrgTreeConfigDomainService.resolveTreeRootExternalIds(tenantId, orgIds)` —— **批量解析**：一次加载租户全部 `SysOrgTreeConfig` 与全部相关 `SysOrg` 祖先链，内存内匹配，避免循环单条调用导致的 N+1。
- **批量 resolver 语义**：任一 `orgId` 不命中（org 不存在、游离、或租户无任何 tree config）即抛 `BizException(ORG_TREE_ROOT_NOT_RESOLVED)`，message 含全部缺失项以便排障；**禁止部分返回**，**禁止 fallback `"1"`**。空入参 → 返回空 Map，不调任何 mapper。
- 全量校准要求租户至少存在一棵默认组织树（`SysOrgTreeConfig.is_default=true` 且 `rootOrgId` 非空）；缺失即抛 `FULL_SYNC_NO_DEFAULT_TREE`，禁止 fallback。
- 全量同步的 `ORG_ROLE` / `USER_ROLE` 阶段按 **`(treeRootExternalId, roleTypeCode)` 二维分桶**发 envelope：`treeRoot` 由批量 resolver 解析每个 binding/org 的实际归属得出，**不再**依赖 `trees.get(0).getRootOrgId()` 隐式单树假设。
- 解析阶段不限 `is_default`：user-org 关系适用于任何已配置树（默认 + 非默认），均通过业务键 `treeRootExternalId = String.valueOf(rootOrgId)` 与 permission-center scopeKey 对账。
- **禁止任何形式的 `treeRootExternalId` 默认值**（如硬编码 `"1"`），无论增量、全量、或 fallback 路径。

---

## 8. 实现影响清单

| 优先级 | 影响项 |
|--------|--------|
| P0 | 修正 `user-org/assign` 的跨树全量删除语义，避免破坏默认组织树归属。 |
| P0 | 补齐 permission-center 鉴权与写入接口的业务键重载，使 admin-service 无需存储内部 ID。 |
| P0 | 补齐 permission-center 创建接口的父节点业务键解析能力：`resource_entity` 和 `abstract_role` 创建时接受父节点业务键（`resourceTypeCode+resourceCode` / `roleTypeCode+roleExternalId`），内部解析为 parentId。 |
| P0 | 补齐 `sys_user` 同步时同时创建 `resource_entity(USER)`，使用业务键定位。 |
| P0 | 补齐 `sys_org -> resource_entity(ORG)` 与 `sys_org -> abstract_role(ORG/POSITION)` 双同步，均使用业务键定位。 |
| P0 | 删除 `sys_user.perm_user_id`、`sys_org.perm_role_id` 字段及所有引用，改为业务键调用。 |
| ~~P0~~ | ~~清理 `RoleProxyServiceImpl` 中 `ORG_ROLE` 旧口径~~ — **已完成（T-ACCESS-006）**：`RoleProxyServiceImpl` 已删除，admin 侧 `/api/access/role/*` 写端点已删除（T-ADMIN-024，无映射 404），组织/岗位角色由 `access.application` 组织写入事务统一维护 `abstract_role(ORG/POSITION)`；`ORG`→组织角色、`POSITION`→岗位角色映射由 `UserRoleQueryServiceImpl`/`OrgOperationCodeMapper` 承载。 |
| P0 | 补齐 `sys_user_org -> user_role` 同步和缓存失效。 |
| P1 | 拆分用户目录、组织成员列表、添加成员候选集的查询语义。 |
| ~~P1~~ | ~~默认组织树切换、删除、根节点配置增加保护规则。~~ — **已完成（T-ORG-002，2026-09-21）**：§7.0 六入口守卫落地。 |
| P1 | 内部同步任务模型已由 T-ACCESS-005 退役；管理事实与权限投影同事务维护。外部业务服务仍走 `/api/access/**/sync|full-sync`。 |
| P2 | 前端文案和按钮从”新增用户”区分为”创建用户”和”添加已有用户”。 |

---

## 9. 禁止事项

- 禁止新增页面形状资源类型（历史上提过的 `ADMIN_ORG_USER` 即属此类）。
- 禁止把非默认组织树管理员授予用户禁用、删除、重置密码等生命周期能力。
- 禁止在 admin-service 存储 permission-center 的内部主键 ID（`abstract_user.id`、`resource_entity.id`、`abstract_role.id` 等）。所有跨服务引用使用业务键。
- 禁止在 `user-org` 非默认树操作中删除用户所有组织关系。
- 禁止让添加成员候选集默认包含租户内所有用户。
- 禁止在 user-org / user_role 同步链路上 fallback `treeRootExternalId="1"` 或其他静默默认值；缺失或解析失败必须以业务异常中断。


<a id="member-write-concurrency"></a>
## 成员写入的并发边界

assign/remove 使用 SYS_ORG 锁内读取的岗位 parent 构造 relation；批量分配保持批量读取。主体删除与成员新增还共用[主体事务锁](redis-transaction-locks.md#subject-lifecycle-lock)，避免删除清理后补入孤儿关系。锁序与同步覆盖以该设计为准，默认树归属、保底管理员与岗位权限的既有业务判定不变。
