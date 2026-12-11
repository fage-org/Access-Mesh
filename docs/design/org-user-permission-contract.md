---
doc_type: design
title: 「组织与用户」融合页 · 权限契约
status: adopted
domain: org-user
last_reviewed: 2026-12-11（T-ACCESS-177：§1 调用链路的管理事实与投影写入方去掉菜单资源投影）；此前 2026-12-08（T-ACCESS-172：可用操作权限展开口径改蕴含边传递闭包）；此前 2026-12-06（T-ACCESS-165：资源类型历史记录补注管理类型移除）；此前 2026-12-05（T-ACCESS-164：写门禁实证句去掉已移除的变更日志）；此前 2026-10-18
---

# 「组织与用户」融合页 · 权限契约

<a id="permission-code-contract"></a>
统一报文、数值错误码和能力接口入口见 [API 契约总册](access-service-api-contract.md#contract-navigation)。本册补充页面门禁矩阵与有效权限码聚合语义。

> 状态：**v1.4 定稿**（2026-06-14 双轨并行 + 命名空间统一：sys_menu 不再承载可用操作权限，前后端共用 `资源类型:操作码` 词法；VIEW 类细化到资源类型；启用/禁用合并 toggle 语义；普通组织成员关系拆出 `MANAGE_MEMBER`）。本文是「组织管理 + 用户管理」融合页（菜单名：**组织与用户**）的权限设计基线。
> 操作码以 `OperationCode`（engine.constant 唯一常量源，T-ACCESS-034 两册合一后；GRANT/REVOKE 为已删除的历史码）为准；前端 perm 串自 v1.4 起改用乙层格式 `资源类型:操作码`（如 `ORG:CREATE_POSITION`）。
>
> 关联文档：`docs/design/default-org-tree-user-lifecycle.md`（多组织树与用户生命周期总契约）、`docs/archive/2026-08-27/improvement-plan.md`（页面地图，已合并 2.1 用户管理 + 3.1 组织架构 → 组织与用户；路线图已归档，仅作历史追溯）。原 `docs/plans/api-gap-analysis.md`（接口核对清单）16 个 🔧 接口已实现，2026-06-21 归档至 `docs/archive/2026-06-21/`。

---

## 1. 背景与范围

将原计划的两页融合为一页：

- 左：**可管理组织树**（节点增删改 + 移动；过滤 `orgType=1` 仅显示普通组织）
- 右：**2 个 Tab** —— **成员管理 / 岗位管理**；顶部固定**组织信息卡片**（替代原"组织信息"Tab）；子组织通过左侧树展开查看（不再设 Tab）
- 行点击：用户详情面板（组织归属 + 所属岗位(只读) + 功能角色分配）

融合动机：两页骨架（组织树 + 用户/成员表）重合度约 70%，且组织/用户/成员/岗位同属一个业务域（组织人事/主体）。

### 核心抽象（核对后确立）

- **默认组织树 = 用户目录/身份池**：`sys_org_tree_config.is_default=true` 的组织树负责用户生命周期。创建用户、禁用/启用、删除、重置密码等账号级操作只属于 `USER` 资源类型（T-ACCESS-018 收敛，原 ADMIN_USER）；非默认组织树不能创建或删除真实用户，只能添加/移除已有用户与本组织节点的关系。
- **岗位 = 特殊组织**：admin-service 按 `SysOrg.orgType` 区分组织，岗位是挂在组织树下的特殊节点（`orgType=2`），与普通组织共享同一棵树但不混入左侧组织树展示；页面单列岗位 Tab 以平铺表管理。经 `/api/access/org/*` 管理、由 org/menu 能力写编排（原 access.application，T-ACCESS-033 解散入能力包）同一事务维护本地投影（`abstract_role(ORG/POSITION)` + `resource_entity(ORG)`，业务键定位；岗位必须作为普通组织的直接子节点且自身无下级）。故岗位的增删改与"分配用户"全部归**组织管理**（`ORG`），不是独立角色面。
- **成员 = 组织成员关系**：用户与组织（含岗位）的归属是 `user-org` 关系，归"**组织成员管理**"，门禁锚定**组织实例**。
- **功能角色 = 真正的角色**：用户详情面板里分配的 BASIC_ROLE 等功能角色，才走 `ROLE` 资源类型与 `user-role` 关系。

### 调用链路

```
融合页（前端 hasPerms 门控）
   │  POST /api/access/org/* /user/* /user-org/* /user-role/*
   ▼
access-service（甲层后端门禁）
   │  AdminPermissionValidator.check{Type|Instance|BatchInstance}Level(
   │      ResourceTypeCode, [resourceCode], OperationCode)
   │  └─ 本地 QueryGate/查询引擎（同库同进程，不再经 Feign /checkAuth）
   ▼
permission-center 域（被管理的权限模型，同库）
   按 资源类型 × 操作码 判定；
   管理事实与投影由 user/org 能力写编排（原 access.application；菜单不做资源投影，T-ACCESS-170）同一事务维护：
   用户 → abstract_user + USER resource_entity（业务键，不回填内部 ID）；
   组织/岗位 → ORG resource_entity + abstract_role(ORG/POSITION)（业务键，不回填内部 ID）
```

> 实证：`AdminPermissionValidatorImpl` 调用本地判定面门面 `QueryGate`（同库，T-ACCESS-005 起不再经 Feign；T-PERM-089 起入口=QueryGate）；各 `*WriteAppService` 在写操作前调用 `permissionValidator.check*Level(...)`，并在同一事务内维护投影（租户侧变更日志已随 T-ACCESS-164 移除）。

### 两层「权限」定义（全文沿用）

| 层 | 含义 | 本页落点 |
|----|------|----------|
| **甲层** | 操作本页所需的权限 | 前端按钮门控（`hasPerms`）+ `AdminPermissionValidator`（`ResourceTypeCode × OperationCode`，本地 `QueryGate` 鉴权） |
| **乙层** | AccessMesh 被管理的权限模型本身 | permission-center 注册的资源类型（`ORG/USER/ROLE` 等，T-ACCESS-018 收敛后单一常量源 ResourceTypeCode）、操作码、业务域、角色定义；组织/岗位同步为内部角色 |

### v1.4「双轨并行」下发机制（命名空间统一）

v1.4 起前后端**共用同一套权限词法**（乙层 `资源类型:操作码`，如 `ORG:CREATE_POSITION`），可用操作权限**不再经 sys_menu 中转**：

> **轨道 1 鉴权语义已被 v3.5 菜单零权限化取代（2026-06-20 审计 C-1）**：v3.5（[permission-center-v3.5-design.md](permission-center-v3.5-design.md) §0.2 + §2.4 + §4.1）已**删除 ADMIN_MENU 资源类型**，菜单可见性不再走 `MENU:VIEW` 鉴权，改为 `∃ op` 派生公式（用户对 menu 关联的 resource_type/resource_code 有任意 op 即可见）。以下轨道 1 描述保留作历史追溯，**菜单可见性权威以 v3.5 §4.1 为准**。轨道 2（可用操作权限下发 perm 串）不受影响，仍有效。

| 轨道 | 数据来源 | 用途 | 接口 |
|------|---------|------|------|
| **轨道 1：菜单可见性** | `sys_menu` 的 DIR/MENU 行（不含 BUTTON） → permission-center `resource_entity(ADMIN_MENU)` → `MENU:VIEW` 鉴权 | 决定哪些路由可达 | `/api/access/auth/user-menu` 返回 `menus` 树（已按 VIEW 过滤） |
| **轨道 2：可用操作权限** | permission-center 真实资源类型上的有效操作码（`ORG/USER/ROLE/...`） | 决定页面内按钮是否显示 | `/api/access/auth/user-menu` 返回 `permissions` 数组（perm 串 = `资源类型:操作码`） |

可用操作权限下发的是**最终可用操作码**，不是数据库中显式授予的单个操作码。access-service 按 `operation_implication` 蕴含边传递闭包展开；例如仅显式授予 `USER:UPDATE` 且 UPDATE 覆盖 VIEW 时，下发结果必须同时包含 `USER:UPDATE` 和 `USER:VIEW`，前端不得自行复制操作覆盖规则。

**收益**：① 单系统配权 —— 管理员只在权限中心一处配权；② 命名空间统一 —— 前端 `hasPerms("ORG:CREATE")` 与后端 `engine.hasPermissionByCode(ORG, ..., CREATE)` 同源，无翻译层；③ 重命名安全 —— 前端常量直接引用乙层操作码，重命名乙层时编译期可见；④ sys_menu 不再有 BUTTON 行，菜单管理简化。

**实现（T-ACCESS-006 修订）**：`UserMenuQueryAppService`（`menu.service`，T-ACCESS-033 迁移改名）经 `PermissionViewAppService` 查询用户在 `EFFECTIVE_PERMISSION_CODE_RESOURCE_TYPES` 白名单（即所有需要下发 perm 串的真实资源类型）上的最终可用操作权限，拼成 `resourceType:opCode` 返回（引擎封装在权限面内）；菜单可见性按 v3.5 §4.1 派生公式落地（评审 P1-1 修复）：`deriveVisibleMenuIds` 经 `PermissionViewAppService.getEffectiveResourceAccess`（scopeAll 类型 + 资源实例 ID 集合）与 `TypeResolutionService.batchResolveResourceIds` 匹配业务菜单，纯展示/DIR 全员可见，DIR 剪枝、HIDDEN 不进 menus[]（详见 access-service-architecture §3）。

---

## 2. 核心结论：融合不会让乙层变乱

后端按 **资源类型 × 操作码** 授权（admin-service Controller 无字符串权限码，全部走 Service 层 `permissionValidator.check*Level` → 权限中心），**不按页面授权**。因此：

> 融合的是 **UI 聚合**，不是授权边界。每个动作仍各自按其资源类型（`ORG` / `USER` / `ROLE`）独立校验，乙层模型不因融合而改变。

**乙层会乱，当且仅当踩到以下两个反模式之一：**

| 反模式 | 后果 |
|--------|------|
| 造**页面形状**的资源类型（如造页面形状的组合类型）门控整页 | 与细粒度 `ORG:* / USER:*` 形成两套重叠词汇，授权语义说不清 |
| 把**配权/定义类操作**（给角色/岗位配菜单与资源权限、定义独立角色与字典）搬上本页 | 页面同时成为「被授权对象」与「授权定义工具」，跨进权限-定义域 |

这两件事**不做**，融合就不会让乙层乱。

---

## 3. 「融合反而更清晰」的机制

1. **以业务域为授权单元**：组织 + 岗位 + 用户 + 成员同属「组织人事/主体」业务域（对应 `DomainClassifyService`）。融合把该域显形成一块完整 UI。
2. **以资源类型为权限形状**：权限只按 `ORG`（含岗位）/ `USER` / `ROLE` 造，不造页面资源类型。
3. **页面只是该域的投影**：于是可定义一个**与页面无关、可复用**的角色「组织人事管理员」=授予该域这组资源类型的 perms；页面将来再拆再合，该角色定义一行不动。

> 对照不融合：两页**照样**需要同样的细粒度授权，但易诱导出 `user-page` / `org-page` 两个页面形状权限，把同一业务域**碎片化**。
>
> 一句话：**乱的不是「混合」，是「按页面造权限」；融合逼你按域思考，反而堵住碎片化。**

---

## 4. 权限矩阵

> 列：UI 动作 → 乙层 `资源类型:操作`（= admin-service 实际门禁，括注端点）→ 甲层前端 perm 码 → 无权降级。
> 关系动作的资源归属已钉死，见第 5 节备注 ¹²³⁴。
> 「查看」类读接口在 Service 层**无 engine 门禁**，由菜单可见性（v3.5 派生公式：用户对 menu 关联资源有任意 op 即见，见 §1 轨道 1 取代声明）+ 域过滤承担——故乙层列标注「读，无服务级门禁」。

### A. 组织树（顶部组织信息卡片 + 左树展开子组织）—— `ORG`（orgType≠岗位）

| UI 动作 | 资源:操作（乙层 / 端点） | 前端 perm 码（甲层） | 无权降级 |
|---|---|---|---|
| 查看组织树 | `ORG:VIEW`（v1.4 由独立操作码控制；菜单可见性经 v3.5 派生公式关联 `ORG` 资源，不再有 `MENU:VIEW` 双轨） | `ORG:VIEW` | 页面入口最小权；无则不可进 |
| 新增根/子组织 | `ORG:CREATE`（`/api/access/org/create`） | `ORG:CREATE` | 隐藏「+新增组织」 |
| 编辑组织 | `ORG:UPDATE`（`/api/access/org/update`） | `ORG:UPDATE` | 树只读，编辑按钮隐藏 |
| 删除组织 | `ORG:DELETE`（`/api/access/org/delete`） | `ORG:DELETE` | 隐藏删除 |
| 移动节点（改 parent） | `ORG:UPDATE` ¹（`/api/access/org/update` 改 `parentOrgId`） | `ORG:UPDATE` | 禁用拖拽；允许时仅 inner（成为子节点），不支持 before/after 同级排序 |
| 启用/禁用组织 | `ORG:UPDATE` ¹（`/api/access/org/update` 改 `status`） | `ORG:UPDATE` | 隐藏状态切换 |

### B. 成员（Tab：成员管理）—— 默认树用户目录 `USER` + 组织成员关系 `ORG`

| UI 动作 | 资源:操作（乙层 / 端点） | 前端 perm 码 | 无权降级 |
|---|---|---|---|
| 查看默认树用户目录 | `USER:VIEW`（`/api/access/user/page`，仅默认组织树语义） | `USER:VIEW` | 成员 Tab 空/隐藏 |
| 查看组织成员列表 | `USER:VIEW`（`/api/access/org/users` 或成员列表接口） | `USER:VIEW` | 成员 Tab 空/隐藏 |
| 创建用户（只能归默认组织树） | `USER:CREATE`（`/api/access/user/create`，`orgId` 必须属于默认组织树） | `USER:CREATE` | 隐藏「+创建用户」 |
| 添加已有用户到当前组织 | **`ORG:MANAGE_MEMBER`** ²（目标组织实例；候选集来自默认树可见范围） | `ORG:MANAGE_MEMBER` | 隐藏「添加成员」 |
| 编辑用户 | `USER:UPDATE`（`/api/access/user/update`，改己豁免；T-API-004 起 phone/email 清空走 `phoneClear`/`emailClear` 显式标志、空白 400、与新值同传 400——统一协议见契约总册 §2.7） | `USER:UPDATE` | 隐藏「修改」 |
| 删除用户 | `USER:DELETE`（`/api/access/user/delete`，批量实例级） | `USER:DELETE` | 隐藏「删除」 |
| 启用/禁用 | `USER:ENABLE`（`/api/access/user/enable`，批量实例级；v1.4 起合并 toggle 语义，启用与禁用共用同一操作码） | `USER:ENABLE` | 隐藏状态切换 |
| 重置密码 | `USER:RESET_PASSWORD`（`/api/access/user/reset-password`，改己豁免） | `USER:RESET_PASSWORD` | 隐藏「重置密码」 |
| 移除成员 | **`ORG:MANAGE_MEMBER`** ²（非默认树只移除关系；默认树移除属于身份目录高危操作） | `ORG:MANAGE_MEMBER` | 成员增删只读 |
| 设主组织 | **`ORG:MANAGE_MEMBER`** ²（默认组织树内的目录操作；首期仅允许默认树；不能影响其他组织树关系） | `ORG:MANAGE_MEMBER` | 主组织只读 |

### C. 功能角色分配（行点击→详情面板）—— 真正的角色 `ROLE`

**多关系撤回（T-FE-073，2026-10-17 确认）**：保留同用户同角色的独立关系。列表按角色类型、角色业务键和 relationId 区分记录；撤回只作用于所选记录，其他关系继续保留。只要还存在有效关系，用户仍可能持有该角色；提示不得将撤回一条关系表述为该角色全部来源失效。撤回请求返回成功后，前端重新读取当前有效关系；目标仍存在则保留并提示未移除，目标消失仅提示“不在当前有效列表中”，不据此宣称本次撤回成功，因为关系自然到期也会从读面消失。读回失败提示结果未确认（T-FE-076，2026-10-18 确认）。后端批量跳过无权项的语义不变。字段定义见契约总册 §10.1.1/§10.4。

| UI 动作 | 资源:操作（乙层 / 端点） | 前端 perm 码 | 无权降级 |
|---|---|---|---|
| 查看用户角色 | `USER:VIEW`（`/api/access/user-role/view`） | `USER:VIEW` | 角色区不显示 |
| 分配/回收功能角色 | **`ROLE:MANAGE`** ³（目标角色实例；T-ACCESS-006 起由权限面 `/api/access/user-role/assign|revoke` 直接提供，admin 侧原 `/api/access/user-role/assign|revoke` 写代理已删除（T-ADMIN-024，无映射 404）；`/api/access/user-role/view` 保留经 `role.service` 聚合） | `ROLE:MANAGE` | 角色区只读 |

<a id="position-actions"></a>
### D. 岗位（Tab：岗位管理）—— 岗位 = 特殊组织 `ORG`（按 `orgType=2` 区分）⚠️ 配权贴近红线

岗位停用后仍可发现并恢复，但该行授权入口禁用并给出 tooltip；不改变授予页主体树仅加载启用主体的过滤。该范围外的角色页/组织卡入口与草稿确认问题继续按 Q-037 处理。[来源](../archive/2026-09-26/decision-registry-before.md)（原第 173 行）。

| UI 动作 | 资源:操作（乙层 / 端点） | 前端 perm 码 | 无权降级 |
|---|---|---|---|
| 查看岗位 | `ORG:VIEW_POSITION`（按 `orgType=2` 过滤；`/api/access/org/page`；v1.4 起从 `ORG:VIEW` 拆出，与组织树查看解耦） | `ORG:VIEW_POSITION` | 岗位 Tab 隐藏 |
| 新增 / 编辑 / 删除岗位 | `ORG:CREATE_POSITION` / `UPDATE_POSITION` / `DELETE_POSITION` ⁴（特殊组织，经 `/api/access/org/*`，按 `orgType=2` 走精化操作码；同步 permission-center） | `ORG:CREATE_POSITION` / `ORG:UPDATE_POSITION` / `ORG:DELETE_POSITION` | 隐藏增删改 |
| 分配 / 移除用户到岗位 | **`ORG:ASSIGN_POSITION_USER`** ²（组织成员管理的岗位精化；作用在**岗位组织实例**；`/api/access/user-org/*`） | `ORG:ASSIGN_POSITION_USER` | 岗位区只读 |
| ~~配置岗位权限（授予菜单/资源权限）~~ | `ROLE:MANAGE/REVOKE`（原 `/api/access/role/grant-menu`、`/api/access/role/revoke-menu` 端点已删除，T-ADMIN-024，无映射 404） | — | **❌ 红线：不在本页**（详见 §6.3） |

---

## 5. 关系动作归属契约（钉死，避免二义）

创建用户并一步挂载组织也属于成员关系动作：USER:CREATE 保持，orgId 指向普通组织时检查 ORG:MANAGE_MEMBER，指向岗位时检查 ORG:ASSIGN_POSITION_USER；不再以 ORG:UPDATE 代替成员管理权限（T-ORG-005，2026-10-04 确认）。岗位候选可见性沿 T-ACCESS-055 已确认的 ORG:VIEW 裁剪边界，不在此项精化；候选动作仍由各入口门禁兜底。

| 备注 | 规则（核对后定稿） |
|------|------|
| ¹ | **改类操作在本页甲层用粒度操作码**：admin-service 对组织（含岗位）的编辑、移动、改状态统一用 `UPDATE`（无独立 ORG ENABLE，状态改由 `/api/access/org/update` 承载），用户启用用 `ENABLE`。`OperationCode` 虽含 `UPDATE`，但权限面内部角色管理把改/删折叠为 `MANAGE`——该折叠是乙层底层细节，不在本页甲层暴露 |
| ² | **成员增删 / 岗位用户 = 组织成员管理（实例级，作用在目标组织/岗位实例上）**。语义是"管理选中组织/岗位的成员"，门禁锚定 **ORG 实例**，不归 `USER`。**普通组织（orgType=1）** → `ORG:MANAGE_MEMBER`（v1.4 起从 `UPDATE` 拆出独立操作码，与组织树结构修改解耦，便于"HR 只管成员、不动结构"细粒度配权）；**岗位**（orgType=2） → `ORG:ASSIGN_POSITION_USER`（精化操作码，与组织成员增删进一步解耦，便于"岗位用户运营"独立配权）。但默认组织树是用户目录：默认树新增/移除/设主组织具有身份目录含义，必须按 `docs/design/default-org-tree-user-lifecycle.md` 的高危规则处理；非默认树只能添加/移除已有用户关系，禁止删除用户身份或清理该用户其他组织树关系。`UserOrgAppServiceImpl` 通过 `OrgOperationCodeMapper.resolveForUserOrg(orgType, UPDATE)` 声明式分发：普通组织走 `MANAGE_MEMBER`，岗位走 `ASSIGN_POSITION_USER`。 |
| ³ | **功能角色分配（C 区，BASIC_ROLE 等）= `ROLE:MANAGE`（目标角色实例）**——须有权管理该角色，才能授予他人（AccessMesh 敏感面，宁严勿松）。权限面 `UserManageAppServiceImpl.assignRole/revokeRolesBatch` 已用 `getDeniedResourceCodes(..., ROLE, 目标角色, MANAGE)` 强制；**T-ACCESS-006 起分配/回收直接由权限面 `/api/access/user-role/assign|revoke` 提供**（admin 侧原 `/api/access/user-role/assign|revoke` 写代理已删除，T-ADMIN-024，无映射 404），且**不得**复用 `ROLE:MANAGE/REVOKE`（那是配权语义，属红线） |
| ⁴ | **岗位作为特殊组织**：岗位实例的 CRUD 属组织管理（`ORG:*`，经 `/api/access/org/*`，本页允许），与"配置岗位权限"（红线）严格分离。岗位是挂在组织树下的 `orgType=2` 节点，页面单列 Tab 平铺展示，不混入左侧组织树；由 org 能力写编排同一事务维护本地投影（内部对应 `RoleType.POSITION`）。**乙层操作码精化**：为支持"组织管理员 ≠ 岗位管理员"的细粒度配权，岗位 CRUD 与岗位用户挂载使用独立操作码（`CREATE_POSITION` / `UPDATE_POSITION` / `DELETE_POSITION` / `ASSIGN_POSITION_USER`），资源类型仍为 `ORG`（不新增独立岗位资源类型以避免锚点分裂、user-org 关系双写）；与 `RESET_PASSWORD` 之于 `UPDATE`、`SYNC_INTERFACE` 之于 `SYNC` 同构。orgType 字段不可变，禁止经 `/api/access/org/update` 在普通组织/岗位间互转。**声明式映射**：`OrgAppServiceImpl` / `UserOrgAppServiceImpl` 不再手写 if-else 分发 orgType → 操作码，而是通过 `OrgOperationCodeMapper`（单一事实源）统一解析：`resolve(orgType, baseOp)` 用于组织 CRUD（`OrgAppServiceImpl`），`resolveForUserOrg(orgType, UPDATE)` 用于成员关系（`UserOrgAppServiceImpl`，岗位走 `ASSIGN_POSITION_USER`）。新增 orgType 子类型只需扩展映射表，不需逐个 ServiceImpl 检查。|

---

## 6. 四条军规（保证乙层不乱）

1. **只造资源类型形状的权限，绝不造页面形状的资源类型。** 菜单可见性 = 由 `ORG/USER` 的可见读 **派生**，不单独设组合资源类型。
2. **关系动作钉死归属**（普通组织成员 = `ORG:MANAGE_MEMBER`；岗位用户挂载 = `ORG:ASSIGN_POSITION_USER`；默认树主组织 = 身份目录操作；功能角色分配 = `ROLE:MANAGE`），写进第 4/5 节当契约，永不二义。
3. **守红线**：本页做「组织结构（含岗位作为特殊组织）+ 用户身份 + 成员/角色**关系**」，**不出现"配权 / 独立角色定义"类操作**。
   - **允许**：岗位实例 CRUD（`ORG:*`，岗位 Tab）—— 它是组织管理，不是角色定义。
   - **禁止**在本页暴露：配菜单与资源权限类操作（`ROLE:MANAGE/REVOKE`，原 `/api/access/role/grant-menu`、`/api/access/role/revoke-menu` 端点已删除，T-ADMIN-024，无映射 404）；独立功能角色定义（`ROLE:CREATE`，原 `/api/access/role/create` 端点已删除，T-ADMIN-024，无映射 404）；以及 orgType 字典 / 资源 / 操作 / 条件等定义。
   - 这些属「配权与定义」面，归权限中心管理页；本页仅消费"已存在的组织/岗位/角色 → 分配给用户"。
4. **默认组织树是身份目录边界**：非默认组织树只添加/移除已有用户关系，不创建、禁用、删除、重置真实用户；添加成员候选集来自默认树可见范围，不能默认暴露全租户用户。

---

## 7. 业务域委派示例（清晰性的回报）

因第 4 节门禁全为资源类型形状、同属一个业务域，可一键委派整页能力：

```
角色：组织人事管理员（与页面无关、可复用）
  授予（组织人事业务域内）：
    ORG:         VIEW, CREATE, UPDATE, DELETE, MANAGE_MEMBER,      # 普通组织（orgType=1）查看/增删改 + 成员关系（原 ADMIN_ORG，T-ACCESS-018 收敛）
                 VIEW_POSITION, CREATE_POSITION, UPDATE_POSITION, # 岗位（orgType=2）查看/增删改、移动、改状态
                 DELETE_POSITION, ASSIGN_POSITION_USER            # 岗位用户挂载/卸载/设主
    USER:        VIEW, CREATE, UPDATE, DELETE, ENABLE, RESET_PASSWORD     # 用户身份本身（v1.4 ENABLE 含禁用 toggle；原 ADMIN_USER）
    ROLE:        MANAGE（仅对目标功能角色）                  # C 区"分配功能角色给用户"，不含角色定义
  不授予：
    ROLE:        CREATE / MANAGE                             # 独立角色定义、给组织/岗位/角色配权 —— 红线之外（原 ADMIN_ROLE，GRANT/REVOKE 已删除）
    RESOURCE / OPERATION / CONDITION 定义       # 红线之外
```

只读委派（如审计岗）：仅授予各资源类型的可见读 / `VIEW` → 页面自动进入全只读降级态。

---

## 8. 核对结论（定稿依据）

> 草案 4 项「待核对」已逐项坐实，源码佐证如下；矩阵据此回填，「待核对」标记清除。
> 其中成员/岗位归属按设计意图（岗位=特殊组织、成员归组织管理）定稿；当前后端门禁已与备注 ² 对齐，未落地项列入「剩余实现项」。

1. **操作码** ✅
   （以下为 2026-06-20 定稿核对时的历史记录——当时两套常量类并存，T-ACCESS-034 已合一为 engine.constant `OperationCode` 唯一常量源。）当时 permission 侧 `engine.constant/OperationCodeConstants.java`（T-ACCESS-033 迁移后包位） 含 `CREATE/VIEW/MANAGE/UPDATE/DELETE/ASSIGN/REVOKE/SYNC/MANAGE_API_MAPPING/SYNC_INTERFACE`——**`UPDATE` 存在**（注释为"某些场景下是 MANAGE 别名"）。但 `RoleManageAppServiceImpl` 实测：角色 `create→CREATE`，`update/delete/move→MANAGE`。本页甲层门禁实际取自当时 admin-service `AdminOperationCode.java`：`CREATE/UPDATE/DELETE/VIEW/ENABLE/DISABLE/RESET_PASSWORD/GRANT/REVOKE/PUBLISH/TRIGGER/TOGGLE`——**粒度齐全、无 MANAGE**。→ 矩阵改类操作用 `UPDATE/DELETE/ENABLE/DISABLE`，备注 ¹ 据此定稿（现行常量面见契约总册 §4：GRANT/REVOKE 已删除、DISABLE 已并入 ENABLE）。

2. **资源类型** ✅
   `access/permission/enums/ResourceTypeCode.java` 终态 23 码（含 `ORG`/`MENU`/`DATA`/`BUTTON` 与 ADMIN_DICT 等 7 个保留名，T-ACCESS-018 扩位后）——资源类型不含 POSITION（POSITION 是 role_type）。`enums/RoleType.java` 表明 `ORG(1)`、`POSITION(2)` 是角色类型（同步落地形态）。T-ACCESS-018 常量合一后甲层资源类型统一取自 `access/permission/enums/ResourceTypeCode.java`（原 admin `AdminResourceType` 已删除，五组 ADMIN_* 管理类型并入 USER/ORG/ROLE/MENU/SYSTEM_CONFIG）→ 矩阵乙层列用 `ORG/USER/ROLE`。其中 ADMIN_DICT 等原保留名已于 2026-12-06 随 T-ACCESS-165 连同字典/公告/文件/定时任务能力移除，现行类型清单以[契约总册 §13](access-service-api-contract.md#contract-section-13) 与 `ResourceTypeCode` 为准。

3. **岗位边界** ✅（按"岗位=特殊组织"定稿）
   admin-service 已按 `SysOrg.orgType` 区分组织，岗位是挂在组织树下的 `orgType=2` 节点，经 `/api/access/org/*` 管理，由 org 能力写编排同一事务维护本地投影（ORG/POSITION 角色）。故：
   - **岗位实例 CRUD + 分配用户（本页允许）**：组织管理面 `ORG:*`、组织成员管理 `ORG:MANAGE_MEMBER`/`ORG:ASSIGN_POSITION_USER`。
   - **配置岗位/角色权限（红线）**：admin 侧原 `/api/access/role/grant-menu`、`/api/access/role/revoke-menu`、`/api/access/role/create` 端点已删除（T-ADMIN-024，无映射 404），配权统一走权限面 `/api/access/role-resource-permission/*` 与 `/api/access/abstract-role/*`（`ROLE:MANAGE/REVOKE/CREATE` 语义由权限面 enforce）。
   → 红线收窄为"配权与独立角色定义"，岗位的组织管理本身在本页内；矩阵 D 区据此定稿。

4. **前端 perm 码约定** ✅ ~~v1.4 已统一为乙层格式，下文为历史记录~~
   全仓 `hasPerms` 仅见样例页 `views/permission/button/perms.vue`（`permission:btn:add/edit/delete`）与指令 `directives/perms`。v1.4 起 perm 码统一为乙层格式 **`资源类型:操作码`**（如 `ORG:CREATE`），前后端共用同一命名空间，`sys_menu` 不再承载可用操作权限。本页 perm 码 SSOT 见 `frontend/src/views/system/user/utils/perms.ts`。

### 剩余实现项（不阻塞契约定稿，落 Phase 2）

- **【默认树身份目录】** `sys_org_tree_config.is_default=true` 的树作为用户目录，用户创建只能绑定默认树；非默认树添加成员只能从默认树可见候选集中选择已有用户。
- **【本地投影闭环（T-ACCESS-005 已落地）】** 能力写编排层（原 access.application）同一事务维护本地投影：用户 → `abstract_user` + `resource_entity(USER)`；组织/岗位 → `resource_entity(ORG)` + `abstract_role(ORG/POSITION)`；`user-org` 变更 → `user_role`。投影使用业务键定位（不写 sync_metadata，owner=access-service），admin-service 不存储权限中心内部 ID。
- **【ORG_ROLE 旧口径清理（T-ACCESS-006 已随代理删除完成）】** 原 admin-service `RoleProxyServiceImpl` 中 4 处硬编码 `ORG_ROLE` 已随代理类删除（T-ACCESS-006）；组织角色类型映射现由 `UserRoleQueryAppServiceImpl`（`ORG`/`POSITION`，T-ACCESS-033 迁移改名）与 `OrgOperationCodeMapper` 统一承载，`ORG_ROLE` 口径在代理层不再存在。
- **【跨树关系修正】** `/api/access/user-org/assign` 禁止删除用户所有组织关系；必须改为关系级追加或显式树内替换。`set-primary` 首期只作用默认树。
- **【功能角色分配（T-ACCESS-006 已落地）】**：分配/回收由权限面 `/api/access/user-role/assign|revoke` 直接提供（门禁 `ROLE:MANAGE` 备注 ³）；admin 侧原 `/api/access/user-role/assign|revoke` 写代理已删除（T-ADMIN-024，无映射 404），`/api/access/user-role/view` 保留经 `role.service` 的 `UserRoleQueryAppService`（T-ACCESS-033 迁移改名）聚合。
- **【岗位接线】**：岗位 Tab 经 `/api/access/org/*`（按 `orgType=2` 过滤）管理；用户↔岗位经 `/api/access/user-org/*`。前端 mock 若把岗位归 `/api/access/user-role/*`（roleTypeCode=POSITION），须按本契约校正为组织成员关系。
- **【其他】** 菜单/按钮配置补齐本页 perm 码（§8.4）。

---

## 9. 变更记录

| 日期 | 版本 | 说明 |
|------|------|------|
| 2026-06-06 | v0.1 (DRAFT) | 初稿：核心原则 + 权限矩阵 + 三条军规 + 待核对清单 |
| 2026-06-06 | v1.0 (定稿) | 完成第 8 节 4 项核对（源码佐证）：链路修正为 融合页→admin-service→permission-center；乙层资源类型改用 `ADMIN_ORG/ADMIN_USER/ADMIN_ROLE`，改类操作用粒度 `UPDATE/DELETE/ENABLE`；前端 perm 码确认 `system:模块:动作`。清除全部「待核对」标记 |
| 2026-06-06 | **v1.1 (定稿)** | 按设计意图修正归属：① **成员/主组织/岗位用户**统一归"组织成员管理" = `ORG:UPDATE`（目标组织实例）；② **岗位 = 特殊组织**（`ADMIN_ORG`，按 orgType / POSITION 树），其 CRUD + 分配用户走 `/api/access/org/*`、`/api/access/user-org/*` 组织管理面并同步 permission-center，红线收窄为"配权（`ROLE:MANAGE/REVOKE`）+ 独立角色定义"；C 区重命名为"功能角色分配"以与岗位区分 |
| 2026-06-09 | v1.1 (勘误) | §1 页面结构描述与实现计划对齐：4 Tab（组织信息/成员/岗位/子组织）→ 2 Tab（成员管理/岗位管理）+ 顶部组织信息卡片；左树过滤 `orgType=1` 仅显示普通组织；用户详情面板增加「所属岗位(只读)」 |
| 2026-06-09 | v1.1 (实现对齐) | `UserOrgServiceImpl` 已按契约改为 `ORG:UPDATE`（目标组织/岗位实例）门禁，移除 `USER:UPDATE` 与改己豁免语义。 |
| 2026-06-10 | **v1.2 (定稿)** | 固化默认组织树身份目录设计：默认树负责用户生命周期；非默认树只管理已有用户关系；补充 `abstract_user` / `ADMIN_USER resource_entity`、`ADMIN_ORG resource_entity` / `ORG/POSITION abstract_role`、`user-org -> user_role` 同步闭环要求。 |
| 2026-06-14 | **v1.3 (操作码精化)** | 岗位 CRUD 与岗位用户挂载从共用 `ORG:CREATE/UPDATE/DELETE` 拆出独立操作码 `CREATE_POSITION` / `UPDATE_POSITION` / `DELETE_POSITION` / `ASSIGN_POSITION_USER`；资源类型仍为 `ADMIN_ORG`（避免锚点分裂、user-org 关系双写）；落实"组织管理员 ≠ 岗位管理员"细粒度配权。`OrgServiceImpl` / `UserOrgServiceImpl` 按 `sys_org.orgType` 分发操作码；`OrgUpdateReq` 不含 orgType 字段，普通组织/岗位间 orgType 不可变。前端 `utils/perms.ts` 已注释乙层映射对应关系。 |
| 2026-09-23 | **v1.6 (T-ACCESS-052 组织面实例准入)** | ① `org/tree` 组织轨（orgType=1 与 includePositions 混合树）无类型级 `ORG:VIEW` 时持任一可见组织即可进入，树内容裁剪到可见子集∪祖先导航链（祖先仅骨架，写操作逐对象校验兜底）；岗位轨维持 `VIEW_POSITION` 类型级裁剪（岗位节点可见性沿 `filterVisibleOrgIds` 的 ORG:VIEW 批量判定口径——Q-034 精化另行拍板）；`operationCode=CREATE` 挂载点树维持类型级。② `org/page` orgType=1 同款实例准入（可见组织交集下推，先过滤再分页/计数）；orgType=2 岗位分页维持类型级。③ `org/users` 补目标组织可见性校验：目标 orgId 不在操作者可见组织集合 → `ORG_NOT_FOUND`(10101)（门禁维持类型级 USER:VIEW 门票，「门票+裁剪」拍板 2026-09-23）。④ 首授配套：bootstrap 固定图 `ORG:MANAGE_MEMBER`/`USER:VIEW` 两条 canGrant=true（存量库订正语句登记 runbook）。 |
| 2026-08-23 | **v1.5 (类型收敛跟随)** | T-ACCESS-018 资源类型收敛：本契约权限矩阵与各章节类型串全量切换 `ADMIN_ORG/ADMIN_USER/ADMIN_ROLE/ADMIN_MENU`→`ORG/USER/ROLE/MENU`（常量类合一为 `ResourceTypeCode`，`AdminResourceType` 删除；`ADMIN_ROLE:GRANT/REVOKE` 零消费者删除，配权红线统一 `ROLE:MANAGE`；用户页挂载门禁 `ORG:UPDATE`→`ORG:MANAGE_MEMBER`/`ORG:ASSIGN_POSITION_USER` 对齐 OrgOperationCodeMapper 现行映射）。历史行类型串保留原词。 |
| 2026-06-14 | **v1.4 (双轨并行 + 命名空间统一)** | 解决 v1.3 仍存在的"前端 perm 串经 sys_menu 中转 → 后端从 MENU:VIEW 反查"5 层断链问题。① **菜单可见性 / 权限码下发双轨并行**：sys_menu 不再承载 BUTTON 行（仅 DIR/MENU），页面内操作权限直接由 permission-center 真实资源类型上的有效操作码下发。② **命名空间统一**：前端 perm 串改为乙层格式 `资源类型:操作码`（大写，如 `ORG:CREATE_POSITION`），与 `engine.hasPermission(ADMIN_ORG, CREATE_POSITION)` 同源、无翻译层、重命名编译期可见。③ **下发入口**：登录后调 `/api/access/auth/user-menu` 同时返回 `menus`（菜单树）+ `permissions`（perm 串数组），写入 Pinia + localStorage。④ **操作码细化**：VIEW 类细化到资源类型（新增 `ORG:VIEW`、`USER:VIEW`、`ORG:VIEW_POSITION`），原本 service 层无门禁的读接口现由独立 VIEW 操作码门控；普通组织成员关系从 `UPDATE` 拆出 `ORG:MANAGE_MEMBER`（HR 只管成员、不动结构）；启用/禁用合并为单 `ENABLE` toggle 语义（删除独立 DISABLE 操作码）。⑤ **代码改动**：`AuthServiceImpl.getUserPermissions` / `RoleProxyServiceImpl.fetchUserPermissions` 重写为查 `EFFECTIVE_PERMISSION_CODE_RESOURCE_TYPES` 白名单拼 `资源类型:操作码`；`SyncTaskBuilder.menuUpsert/menuDisable/menuDelete` 在 BUTTON 行短路返回 null；新增 `OrgOperationCodeMapper` 声明式分发 orgType → 操作码；`docs/design/schema/seed-admin-operations.sql` 同步新增 ORG:VIEW/MANAGE_MEMBER/VIEW_POSITION 与 USER:VIEW、删除 *:DISABLE 行。 |
| 2026-06-14 | **v1.4 (有效权限码聚合接口 + effective 展开)** | 在 v1.4 双轨并行的下发链路上，确立 **管理面 vs 可用操作权限面双视角语义**，并新建专用聚合接口杜绝分页截断风险：① **新增 `/api/access/permission-view/effective-permission-codes`**：不分页、扁平 `资源类型:操作码` 字符串列表，**自动展开 `inherit_mask` 继承的有效操作码**（如显式授予 `USER:UPDATE` 时，下发同时含 `USER:UPDATE` + `USER:VIEW`），与后端 `engine.hasPermission` 的 `effectiveBits` 覆盖判定语义对齐。`PermQueryEngine` 在 `forUserView` 管线下默认产出 `EffectiveOperationEntry` 投影；`PermViewAssembler` 透传投影、过滤优先按 effective 权限判断；`/effective-permission-codes` 直接消费投影。② **`/effective-permissions` 保持显式语义**：管理员视图按"显式授予"展示 `operationCodes`，**不展开继承操作** —— 这是有意的双视角设计（管理面记录授权行为，可用操作权限面记录最终可用能力），不是 bug。③ **接口分离**：admin-service `AuthServiceImpl.getUserPermissions` / `RoleProxyServiceImpl.fetchUserPermissions` 切换到 `/effective-permission-codes`，删除 `pageNum=1, pageSize=500` 硬编码 —— 大权限用户不再被分页截断。④ **schema 词法统一**：`READ` → `VIEW`（仅注释/文档调整，无 DB 行迁移；`READ` 行从未在代码中插入），`docs/design/schema/permission-center.sql` 新增唯一索引 `uk_operation_permission_typed_bit (tenant_id, resource_type, binary_bit)` 阻止"同位多 code"；`OperationPermissionMapper.xml` 加 `ORDER BY id` 防御 Postgres 物理顺序变化。 |
