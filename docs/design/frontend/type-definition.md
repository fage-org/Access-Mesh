---
doc_type: design
title: 6.1 类型定义页 前端设计
status: adopted
domain: frontend
last_reviewed: 2026-12-11（T-ACCESS-177：按 T-ACCESS-169、T-ACCESS-172 落地后的现行实现回写——§1 的 typeKey 分组说明对齐现行表注释、系统预置项按钮口径改为系统预置 `resource_type` 开放编辑；§3.1 响应与 §3.2 表单补结构化系统设置字段；§4.2、§4.3 系统设置改请求顶层字段、编辑态 `extraClear` 真清空、允许子权限类型与所有者变更口径；§4.4 删除、§5 请求形态、§6 文件清单、Step 1.5 组件识别表的跨页复用说明、§7 B1 与 §8 联动预置同步）   # 此前 2026-11-29（T-FE-088：§4.3 所有者角色补清空选择的语义）   # 同日 T-FE-087：§3.2、§4.2、§4.3、§6 改写为系统设置经明确字段修改、扩展属性文本框只放其余键的口径   # 同日 T-PERM-120 核查：§4.3 补类型表单现状与目标口径注记   # 此前 2026-09-24（T-API-004：§4.3 编辑补显式清空三态——descriptionClear 清空/extra 不可清提交前拦截、API 表更新行）2026-09-20   # T-FE-056 收口：「路由可达性」口径清扫为 menus 派生路由门禁（机制与回归锁见 login.md §路由级 UX 门禁）；此前 2026-09-15 # 2026-09-07 T-PERM-019：create 生成码措辞订正；此前 2026-09-03   # 2026-09-03 T-FE-022 联调收口（mock 退役/api 切 Gateway /perm 前缀/浏览器冒烟全过）——写路径三端点 Gateway 注册+TYPE_DEFINITION:CREATE/MANAGE 补授；2026-08-31   # 2026-08-31 T-PERM-037 收口：§7 降级首行「路由不可达」订正（403 兜底 + menus 接线归 T-FE-015）、§4.1 切服务端分页终态化、§8 消费方计数三处→四处；2026-08-29 §8 第 4 项收口（T-PERM-028：resource_type 创建联动预置已实现）；2026-08-28 T-PERM-023 收口：§5/§8/§9 终态化（typeValue 自动分配、typeCode 生成查重、list 服务端过滤分页、isSystem 移除；预置操作位改归属 T-PERM-028）
---

# 6.1 类型定义页 前端设计

> **T-FE-022 联调注记（2026-09-03）**：本页 list 端点先期在册，create/update/remove 三端点随本任务注册 Gateway 清单；TYPE_DEFINITION:CREATE/MANAGE 补入固定图（写路径死锁防护）；api/type-def.ts 已先期为 Gateway 路径（mock 已随 T-FE-018 退役）；浏览器 CRUD+搜索全链路实证（typeValue 自动分配/系统预置不可删/软删）。

> 任务：T-FE-003（Phase 1，mock 驱动）
> 后端契约：`docs/design/access-service-api-contract.md`（契约总册）§13
> 参照范式：2.1 组织与用户页（`docs/archive/2026-06-21/org-user-page-impl-plan.md` §1/§4 表格列表范式）、2.2 角色管理页（`role-manage.md` SSOT/降级/核对清单结构）

## 1. 页面定位

类型定义页管理 `type_definition` 表的**多组枚举字典**：按 `type_key` 分组，每条是 `(typeCode 对外稳定编码, typeValue 内部值, name, isSystem, sortOrder, extra)` 的 code↔value 映射。

- **4 个 typeKey 分组**：`user_type`（用户/主体类型）、`role_type`（角色类型）、`resource_type`（资源类型）、`group_type`（分组类型）。前三个见 schema `V1__init_schema.sql` `type_definition` 表注释；`group_type` 不预置，由租户自定义（服务端对 `typeKey` 不设白名单）。
- **系统预置项（isSystem=true）**：租户初始化自动写入，不可删除（后端亦跳过删除）；其中 `resource_type` 在前端开放编辑按钮以维护描述、排序、纯业务 `extra` 与允许子权限类型（名称、所有权、关联与所有者字段只读/不下发），其余分组隐藏编辑与删除两按钮（业务约束，非权限）。
- **租户自定义项（isSystem=false）**：可 CRUD。
- **无 status 字段**：`type_definition` 表无启停概念（与 `abstract_role` 不同），本页无启停列/启停按钮。
- **typeValue 不让用户填**：服务端在 `tenant+typeKey` 内自动分配（设计意图，对齐 T-PERM-019 D1）。Phase 1 mock 自行 `max+1` 分配；表单不展示 typeValue 字段，列表只读展示以便理解 code↔value。

## 2. 布局结构

PureTableBar 表格列表范式（遵循 `frontend-layout-patterns`），非左右分栏树范式：

```
┌─ type-def-page（main-content）─────────────────────────────┐
│ PureTableBar                                                │
│  ├─ #title：typeKey 下拉 + keyword 输入 + 搜索/重置        │
│  └─ #buttons：新增（v-if=canAdd）                           │
│ pure-table（adaptive 分页表格）                             │
│  列：typeKey(标签) / typeCode / name / typeValue(只读)      │
│      / isSystem(标签) / sortOrder / 操作                    │
│ 分页                                                        │
└─────────────────────────────────────────────────────────────┘
```

- 表格滚动交给 `pure-table` 的 `adaptive` prop，不手动设 overflow。
- 覆写 layout `.main-content` margin：`div.type-def-page.main-content { margin: var(--space-3) }`（特异性 0,2,1 > layout scoped 0,2,0，无需 `!important`）。
- `.table-wrap { flex: 1; min-height: 0; overflow: hidden }` + `:deep(.pure-table)/:deep(.el-table)` 高度填充（复用 MemberTab 范式）。

## 3. 字段定义

### 3.1 类型定义响应（TypeDefResp，对齐后端 TypeDefinitionResp）

| 字段 | 类型 | 说明 |
|---|---|---|
| id | number | 内部主键 |
| tenantId | number? | 租户 ID |
| typeKey | string | 类型分组键（user_type/role_type/resource_type/group_type） |
| typeCode | string | 对外稳定编码（租户+typeKey 内唯一，`uk_type_definition_code`） |
| typeValue | number | 内部存储/计算值（**服务端自动分配，前端只读**） |
| name | string | 显示名称 |
| description | string \| null | 描述（可空） |
| isSystem | boolean | 系统预置不可删改（true）/ 租户自定义（false） |
| sortOrder | number | 排序 |
| extra | string \| null | 纯展示或非安全扩展属性 JSON（可空，如 `{"max_depth":5}`）；系统设置已随 T-ACCESS-169 晋升为下列顶层字段，不再写入 `extra` |
| managedMode | string | 资源维护方：`MANAGED`（IAM 管理，缺省）/ `SYNC`（业务服务同步维护），持久化于 `type_definition.managed_mode` |
| syncSourceService | string \| null | 同步来源服务编码（`managedMode=SYNC` 时非空），持久化于 `type_definition.sync_source_service` |
| associationMode | string | 关系性质：`NONE`（普通资源）/ `EXCLUSIVE`（专属资源）/ `SHARED`（通用资源），持久化于 `type_definition.association_mode` |
| associationParentTypeCodes | string[] | 允许归属或引用的主资源类型编码（逻辑关系表 `resource_type_relation`，`relation_kind='ASSOCIATION_PARENT'`） |
| subPermChildTypeCodes | string[] | 普通子权限白名单的类型编码（`resource_type_relation`，`relation_kind='SUB_PERM_CHILD'`；不支持 `*` 通配） |
| grantOriginRoleId | number \| null | 类型授权根所有者角色 ID |
| ownerRoleTypeCode | string \| null | 所有者角色类型编码（仅 `BASIC_ROLE`） |
| ownerRoleExternalId | string \| null | 所有者角色外部 ID |
| createdAt | string? | 创建时间 |

### 3.2 类型定义表单（TypeDefFormData）

| 字段 | 校验 | 说明 |
|---|---|---|
| typeKey | 必填 | 新建下拉选 4 分组；编辑只读（稳定分组键，不可改） |
| typeCode | 可空，大写字母/数字/下划线且大写开头（与 T-PERM-066 大写 @Pattern 对齐，2026-09-14 外评处置），最长 64 | 新建可填（留空=服务端按规则自动生成）；编辑只读（对外稳定编码，改它破坏既有引用，与 typeKey 同口径）；update 请求不含 typeCode 字段 |
| name | 必填，2-64 字符 | 显示名称；系统预置项编辑态只读（不可改名），此时只有 description/sortOrder/extra 与允许子权限类型可改 |
| description | 可空 | 描述 |
| isSystem | — | 仅编辑态只读展示；**新建不暴露开关**——前端创建固定 isSystem=false（租户自定义），系统预置走初始化种子（schema:47 语义，见 §8 备注） |
| sortOrder | 必填，0-9999 | 排序号 |
| managedMode | — | 资源维护方 `MANAGED` / `SYNC`；仅 `resource_type` 显示（编辑系统预置项不显示），切回 `MANAGED` 时清空来源服务 |
| syncSourceService | 跨字段校验 | 来源服务编码；`managedMode=SYNC` 时必填 |
| associationMode | — | 关系性质 `NONE` / `EXCLUSIVE` / `SHARED`；切回 `NONE` 时清空允许主类型 |
| associationParentTypeCodes | 跨字段校验 | 允许主类型编码（多选、可手输，上限 200）；`associationMode≠NONE` 时必填。候选为非系统预置、普通资源、业务服务维护的资源类型，专属资源只列与来源服务一致的类型 |
| subPermChildTypeCodes | — | 允许子权限类型编码（多选，上限 200，不支持 `*` 通配）；`resource_type` 显示（含编辑系统预置项） |
| ownerRoleExternalId | — | 所有者角色（候选为启用且有 `externalId` 的 `BASIC_ROLE`，分页拉全）；空=新建走服务端缺省所有者、编辑不变更所有者 |
| extra | 可空 | 纯展示或非安全扩展 JSON，文本框原样显示 `extra`。出现已结构化的安全键（`managedMode`、`syncSourceService`、`associationMode`、`associationParentTypeCodes`、`grantOriginRole`）时提交前拦截并提示改用上方控件（§4.3） |

> **无 typeValue 字段**（已确认决策）：服务端自动分配（D1），表单不收集，列表只读展示。

## 4. 交互流程

### 4.1 列表加载与过滤

- **加载**：进入页面 `getTypeDefList({typeKey?, keyword?, pageNum, pageSize})` → 服务端过滤（keyword 匹配 name/typeCode LIKE，排序 `sort_order, id`）+ 分页，返回 `PageResp`（§8 第 2 条终态，T-PERM-023 已切服务端分页；原 Phase 1「全量拉取 + hook 本地过滤/切片」描述已废弃）。
- **typeKey 下拉过滤 / keyword 搜索**：均作为查询参数下发服务端精确/LIKE 过滤（`onSearch` 重置页码后 `loadTable`）。
- **分页**：`onPageChange` / `onPageSizeChange` 触发 `loadTable` 重拉当前页，`pagination.total` = 服务端返回总数。

### 4.2 新增

- 顶部「新增」按钮（门禁 `TYPE_DEFINITION:CREATE`）→ 表单弹窗。
- 表单：typeKey 下拉（默认取搜索下拉当前值）、typeCode 可填或留空、name、description、sortOrder、extra。**无 typeValue**（服务端自动分配）、**无 isSystem 开关**（前端创建固定 isSystem=false=租户自定义，系统预置走初始化种子，见 §8 备注）。
- 类型分组选 `resource_type` 时，排序号与「扩展属性」之间给出系统设置字段，自上而下：资源维护方（IAM 管理员 / 业务服务）、来源服务（业务服务时显示）、关系性质（普通资源 / 专属资源 / 通用资源）、允许主类型（专属或通用时显示；候选是普通资源且由业务服务维护的资源类型，可手输类型编码）、所有者角色（缺省引导角色 `BASIC_ROLE/bootstrap-admin`）、允许子权限类型（多选，不支持 `*` 通配）。这些字段以请求顶层字段提交，保存口径见 §4.3。
- 提交 → `createTypeDef`（不含 typeValue/isSystem）：基础字段 `typeKey`、`typeCode`（留空不传）、`name`、`description`、`sortOrder`、`extra`（空白传 null）；`resource_type` 另带顶层系统设置字段 `managedMode`、`syncSourceService`（仅 `SYNC`）、`associationMode`、`associationParentTypeCodes`（仅专属或通用）、`subPermChildTypeCodes`，以及选择了所有者角色时成对的 `ownerRoleTypeCode: "BASIC_ROLE"`/`ownerRoleExternalId`；其他分组不带这些字段。服务端分配 `typeValue`（含软删行的 max+1，`resource_type` 跳过退役值）、`typeCode` 留空按 `<TYPEKEY大写>_<typeValue>` 生成、显式提供时查重拒绝 20049（契约 §13.1）→ 成功提示并 `loadTable`。

### 4.3 编辑

- 操作列「编辑」按钮（`v-if="canEdit && (!isSystemPreset(row) || row.typeKey === 'resource_type')"`，门禁 `TYPE_DEFINITION:MANAGE`）→ 表单弹窗。
- 编辑态：typeKey/typeCode 只读（稳定），name（系统预置项只读，自定义项可改）、description/sortOrder/extra 可改；自定义资源类型另可改资源维护方、来源服务、关系性质、允许主类型与所有者角色，`resource_type`（含系统预置项）可改允许子权限类型。
- 提交 → `updateTypeDef`（不含 typeKey/typeCode/typeValue）。系统预置项不带 `name` 与资源维护方、关系性质、允许主类型、所有者字段 → 成功提示并 `loadTable`。
- **显式清空**（description 自 T-API-004，extra 自 T-ACCESS-169）：description 清空走 `descriptionClear: true`（公式=原值非 null 且表单清空）；原 `extra` 非空而文本框清空时走 `extraClear: true`，服务端真实落 NULL。T-API-004 时「extra 不支持清空、服务端对 `extraClear` 拒绝 20044」的口径已随 T-ACCESS-169 结构化升级取消——安全键移出 `extra` 后不再有不可清除的指针。

- **系统设置走顶层字段（T-ACCESS-169 结构化升级）**：自定义资源类型的系统设置是请求与响应的顶层字段——资源维护方 `managedMode`、来源服务 `syncSourceService`、关系性质 `associationMode`、允许主类型 `associationParentTypeCodes`、普通子权限白名单 `subPermChildTypeCodes`、所有者角色 `ownerRoleTypeCode`/`ownerRoleExternalId`，服务端持久化于 `type_definition` 结构化列与逻辑关系表 `resource_type_relation`；`extra` 只存纯业务扩展。T-FE-087 时「系统设置从 `extra` 分离到明确字段、提交时合并回 `extra`」的形态已随该升级取代。
  - 打开表单时直接取行的顶层字段回填（`resourceDeclaration(row)`），「扩展属性」文本框原样显示 `extra`，不做切分或重新序列化。
  - 跨键组合沿用表单提示，提交前拦截（`declarationError`）：专属资源必须选择业务服务维护、通用资源必须选择 IAM 管理、业务服务维护须填写来源服务、声明关系性质须选择允许主类型。
  - 文本框不能填写系统设置：出现已结构化的安全键（手输或粘贴）时提交前拦截并提示「扩展属性不能填写已结构化的安全字段：…，请改用上方表单控件设置」，不发请求（`findForbiddenTypeExtraKeys`）；服务端对携带旧安全键的 `extra` 同样拒绝 20044。
  - 允许主类型候选为非系统预置、关系性质为普通资源、业务服务维护的资源类型；关系性质为专属时只列与来源服务一致的类型。候选加载失败时提示可手输类型编码，保存由服务端核验。
  - 允许子权限类型在 `resource_type` 下独立维护：专属/通用关联的子类型自动允许作为对应主类型的子权限，此处只列普通子权限白名单，不按业务域分叉；编辑时传空数组即清空白名单。
  - 所有者角色：新建选择了角色时带成对的 `ownerRoleTypeCode: "BASIC_ROLE"`/`ownerRoleExternalId`，不选则由服务端取缺省所有者；编辑态只在选择了与原值不同的角色时携带这一对字段（同事务迁移授权根：旧所有者行清理、新所有者补齐全部操作首授行），清空选择表示不变更所有者（T-FE-088）。
  - `user_type`、`role_type`、`group_type` 没有系统设置，这些字段不下发（非 `resource_type` 携带会被服务端拒绝 20044）。

### 4.4 删除

- 操作列「删除」按钮（`v-if="canDelete && !isSystemPreset(row)"`，门禁 `TYPE_DEFINITION:MANAGE`）→ `ElMessageBox.confirm` 二次确认 → `removeTypeDefs([id])` → 服务端软删（`delete_flag`），系统预置项被服务端过滤不删除；类型下仍有有效资源行/用户行/角色行（20056）或仍被关联引用（20081）时拒绝 → 成功提示并 `loadTable`。
- 系统预置项删除按钮一律隐藏；编辑按钮仅对系统预置 `resource_type` 开放，其余分组两按钮均隐藏（业务约束，非权限）。
- **软删不复用 typeValue**：已删行保留在数据中，nextTypeValue 仍计入其 typeValue，新建不会复用已删除的最高值（D1）。

## 5. API 依赖（链接后端契约章节）

| 操作 | 接口 | 请求 | 响应 | 核对 |
|---|---|---|---|---|
| 列表 | `POST /api/access/type-definition/list` | `{typeKey?,keyword?,pageNum?,pageSize?}` | `PageResp<TypeDefResp>`（服务端过滤+分页，ORDER BY sortOrder,id） | ✅（T-PERM-023 收口） |
| 详情 | `POST /api/access/type-definition/detail` | `{id}` (IdReq) | `TypeDefResp` | ✅ |
| 创建 | `POST /api/access/type-definition/create` | `{typeKey,typeCode?,name,description?,sortOrder?,extra?,managedMode?,syncSourceService?,associationMode?,associationParentTypeCodes?,subPermChildTypeCodes?,ownerRoleTypeCode?,ownerRoleExternalId?}`（系统设置字段页面只在 `resource_type` 下发） | `TypeDefResp` | ✅（T-PERM-023 收口；T-ACCESS-169 结构化升级） |
| 更新 | `POST /api/access/type-definition/update` | `{typeId,name?,description?,descriptionClear?,sortOrder?,extra?,extraClear?,managedMode?,syncSourceService?,associationMode?,associationParentTypeCodes?,subPermChildTypeCodes?,ownerRoleTypeCode?,ownerRoleExternalId?}`（`descriptionClear`/`extraClear` 显式清空，与对应值同传拒绝） | `TypeDefResp` | ✅ |
| 删除 | `POST /api/access/type-definition/remove` | `{ids:[]}` | `Void` | ✅ |

## 6. 组件结构

```
views/system/type-def/
├── index.vue                  # 主页面（PureTableBar 表格 + 权限门控）
├── components/
│   └── TypeForm.vue           # 类型表单弹窗（新建/编辑）
└── utils/
    ├── hook.ts                # useTypeDef（分页表格加载 + CRUD；create/update 请求体在此组装）
    ├── hook.spec.ts           # 请求体组装与清空协议用例
    ├── perms.ts               # TYPE_DEF_PERMS（SSOT）
    └── types.ts               # TypeDefFormData + TYPE_KEY 常量 + isSystemPreset
```

系统设置的声明读取与安全键识别在 `@/utils/resource-association.ts`（`resourceDeclaration`、`findForbiddenTypeExtraKeys`）；`@/utils/extra-system-settings.ts` 现只服务服务表单的 `syncTypes`。

### Step 1.5 组件识别（登记 T-FE-001 组件池）

| 候选 | 本页使用场景 | 跨页复用 | 确认状态 |
|---|---|---|---|
| 分页表格 hook（tableData/pagination/loadTable/CRUD） | 本页表格 | 6.2 系统配置（原 7.1 操作日志 / 7.2 变更日志页已随 T-ACCESS-164 删除） | ⏳ 待确认（T-FE-004/005/012 推进时，模式一致则派生 ReTableHook） |
| typeKey 下拉选择器 | 本页过滤 | 业务域页的资源类型归类选择 / 资源类型筛选 | ⏳ 待确认（T-FE-006 推进时） |

> 当前不提前抽取，待 2+ 页确认模式一致后由 T-FE-001 派生子任务。

## 7. 权限接线（hasPerms → 按钮 → 降级）

`TYPE_DEF_PERMS`（`views/system/type-def/utils/perms.ts`，SSOT）：

| perm 串 | 操作码 | 锚点 | 控制按钮 |
|---|---|---|---|
| `TYPE_DEFINITION:VIEW` | VIEW | TYPE_DEFINITION | 路由可达 + 列表可见 |
| `TYPE_DEFINITION:CREATE` | CREATE | TYPE_DEFINITION | 新增 |
| `TYPE_DEFINITION:MANAGE` | MANAGE | TYPE_DEFINITION | 编辑 / 删除（update/remove 统一口径） |

> **B1 口径**：后端 `TypeDefinitionAppServiceImpl` 的 `updateType`/`deleteTypesByIds` 均以 `TYPE_DEFINITION:MANAGE` 做门禁，无独立 UPDATE/DELETE 操作码。前端 EDIT/DELETE 统一映射到 `TYPE_DEFINITION:MANAGE`（与角色管理页 ROLE:MANAGE 同口径）。`TYPE_DEF_PERM_LIST` 用 `Set` 去重（EDIT/DELETE 同值），确保路由 `meta.auths` 无冗余。

### 降级策略

- 无 `TYPE_DEFINITION:VIEW` → 菜单不可见、路由被门禁拦 403（menus 派生路由门禁，T-FE-056；fail-open 兜底形态下进入页面后由后端 VIEW 校验拒绝 403）；菜单级可见性为 v3.5 §4.1 ∃op 派生（T-FE-015 接线，T-PERM-037 收口定案 2026-08-31），路由门禁与之同源不分叉。
- 无 `TYPE_DEFINITION:CREATE` → 隐藏「新增」按钮。
- 无 `TYPE_DEFINITION:MANAGE` → 隐藏编辑/删除按钮。
- `isSystem=true` 系统预置项 → 无论权限如何，均不展示编辑/删除按钮（业务约束，非权限）。

### mock 角色矩阵（`mock/login.ts`）

| 账号 | 类型定义权限 |
|---|---|
| admin | 全权（VIEW/CREATE/MANAGE） |
| sec（安全管理员） | 全权（TYPE_ADD/TYPE_EDIT/TYPE_DELETE） |
| hr（组织人事管理员） | 只读（VIEW） |
| auditor（审计员） | 只读（VIEW） |

## 8. API 核对清单（T-PERM-023，2026-08-28 收口）

Phase 1 登记的 🔧 项处置终态：

1. ✅ **typeValue 自动分配（收敛 T-PERM-019 D1）**：服务端在 tenant+typeKey 内按全量行（含软删行）max+1 分配，软删不复用（resource_type 另跳过退役值）；`TypeCreateReq` 已移除 `typeValue` 字段。
2. ✅ **list 服务端过滤+分页**：`TypeListReq` = `{typeKey?, keyword?, pageNum?, pageSize?}`（移除从未生效的 `domainCode`），返回 `PageResp`（keyword 匹配 name/typeCode LIKE——大小写敏感，对齐全仓关键字过滤先例；ORDER BY sortOrder,id）；分页参数均不传 = 字典全量（上限 200，先例 `/system-config/list`——原先例 `/api/access/role/list` 已随 T-FE-058 退役，供授权页/冲突规则/资源操作下拉数据源消费——四处消费均传 `typeKey` 服务端过滤（授权页/冲突规则/资源操作/服务接口映射 MappingForm，T-PERM-037 核对订正））；本页 hook 已切服务端分页。
3. ✅ **create 接收 typeCode**：可选，留空服务端按 `<TYPEKEY大写>_<typeValue>` 生成（如 `RESOURCE_TYPE_12`）；显式提供时 tenant+typeKey 内查重，重复拒绝 20049。
4. ✅ **resource_type 创建联动预置 operation_permission**：已随 T-PERM-028 落地——createType 在 typeKey=resource_type 时同事务预置 CRUD 四操作行（一行一操作，无位值；T-ACCESS-172 前为带位值的操作位）与 UPDATE、DELETE 到 VIEW 的种子蕴含边，并向所有者角色写入 `AUTHORITY_ROOT` 首授行（契约 §12.1）。
5. ✅ **create 移除 isSystem**：服务端固定 `isSystem=false`，系统预置仅走租户初始化种子，不可由 API 创建。

### ✅ 满足

- detail/update/remove 满足前端需求，请求/响应结构与实现一致。
- list/create 已随 T-PERM-023 收口（见上）。

### 备注

- **isSystem 业务约束非权限**：系统预置项（`isSystem=true`）不可删改是 schema 层业务约束，前端隐藏编辑/删除按钮，后端 `update` 拒改名 / `remove` 跳过删除。无需独立操作码。
- **isSystem 不可由前端创建**：系统预置项只走租户初始化种子；`TypeCreateReq` 已无该字段（T-PERM-023 收口）。
- **稳定编码设计**：typeKey/typeCode/typeValue 在 update 中均不可改（`TypeDefUpdateReq` 不含这些字段）——对外稳定编码改动会破坏既有引用，与角色管理页 externalId 只读同口径。

## 9. 已知限制

- ~~list 为前端本地过滤+分页~~ 已随 T-PERM-023 切服务端过滤+分页（2026-08-28）。
- ~~typeValue 自动分配为 mock 层 max+1~~ 已由后端 allocator 实现（含软删行 max+1，软删不复用，2026-08-28）。
- 删除为软删：已删行不出现在列表/detail，但 typeValue 仍占位（服务端分配语义，前端无需感知）。
- §8 第 4 项（resource_type 联动预置 operation_permission）已随 T-PERM-028 落地（前端页面不消费该联动，仅类型定义创建时后端同事务写入）。
