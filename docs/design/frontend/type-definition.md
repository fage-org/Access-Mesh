---
doc_type: design
title: 6.1 类型定义页 前端设计
status: adopted
domain: frontend
last_reviewed: 2026-11-29（T-FE-088：§4.3 所有者角色补清空选择的语义）   # 同日 T-FE-087：§3.2、§4.2、§4.3、§6 改写为系统设置经明确字段修改、扩展属性文本框只放其余键的口径   # 同日 T-PERM-120 核查：§4.3 补类型表单现状与目标口径注记   # 此前 2026-09-24（T-API-004：§4.3 编辑补显式清空三态——descriptionClear 清空/extra 不可清提交前拦截、API 表更新行）2026-09-20   # T-FE-056 收口：「路由可达性」口径清扫为 menus 派生路由门禁（机制与回归锁见 login.md §路由级 UX 门禁）；此前 2026-09-15 # 2026-09-07 T-PERM-019：create 生成码措辞订正；此前 2026-09-03   # 2026-09-03 T-FE-022 联调收口（mock 退役/api 切 Gateway /perm 前缀/浏览器冒烟全过）——写路径三端点 Gateway 注册+TYPE_DEFINITION:CREATE/MANAGE 补授；2026-08-31   # 2026-08-31 T-PERM-037 收口：§7 降级首行「路由不可达」订正（403 兜底 + menus 接线归 T-FE-015）、§4.1 切服务端分页终态化、§8 消费方计数三处→四处；2026-08-29 §8 第 4 项收口（T-PERM-028：resource_type 创建联动预置已实现）；2026-08-28 T-PERM-023 收口：§5/§8/§9 终态化（typeValue 自动分配、typeCode 生成查重、list 服务端过滤分页、isSystem 移除；预置操作位改归属 T-PERM-028）
---

# 6.1 类型定义页 前端设计

> **T-FE-022 联调注记（2026-09-03）**：本页 list 端点先期在册，create/update/remove 三端点随本任务注册 Gateway 清单；TYPE_DEFINITION:CREATE/MANAGE 补入固定图（写路径死锁防护）；api/type-def.ts 已先期为 Gateway 路径（mock 已随 T-FE-018 退役）；浏览器 CRUD+搜索全链路实证（typeValue 自动分配/系统预置不可删/软删）。

> 任务：T-FE-003（Phase 1，mock 驱动）
> 后端契约：`docs/design/access-service-api-contract.md`（契约总册）§13
> 参照范式：2.1 组织与用户页（`docs/archive/2026-06-21/org-user-page-impl-plan.md` §1/§4 表格列表范式）、2.2 角色管理页（`role-manage.md` SSOT/降级/核对清单结构）

## 1. 页面定位

类型定义页管理 `type_definition` 表的**多组枚举字典**：按 `type_key` 分组，每条是 `(typeCode 对外稳定编码, typeValue 内部值, name, isSystem, sortOrder, extra)` 的 code↔value 映射。

- **4 个 typeKey 分组**：`user_type`（用户/主体类型）、`role_type`（角色类型）、`resource_type`（资源类型）、`group_type`（分组类型）。对齐 schema `V1__init_schema.sql` `type_definition` 表注释。
- **系统预置项（isSystem=true）**：租户初始化自动写入，**不可删改**（schema:47 注释）——前端隐藏编辑/删除按钮（业务约束，非权限），后端亦跳过删除。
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
| extra | string \| null | 扩展属性 JSON（可空，如 `{"max_depth":5}`） |
| createdAt | string? | 创建时间 |

### 3.2 类型定义表单（TypeDefFormData）

| 字段 | 校验 | 说明 |
|---|---|---|
| typeKey | 必填 | 新建下拉选 4 分组；编辑只读（稳定分组键，不可改） |
| typeCode | 可空，大写字母/数字/下划线且大写开头（与 T-PERM-066 大写 @Pattern 对齐，2026-09-14 外评处置），最长 64 | 新建可填（留空=服务端按规则自动生成）；编辑只读（对外稳定编码，改它破坏既有引用，与 typeKey 同口径）；update 请求不含 typeCode 字段 |
| name | 必填，2-64 字符 | 显示名称；系统预置项编辑态只读（不可改名），仅 description/sortOrder/extra 可改 |
| description | 可空 | 描述 |
| isSystem | — | 仅编辑态只读展示；**新建不暴露开关**——前端创建固定 isSystem=false（租户自定义），系统预置走初始化种子（schema:47 语义，见 §8 备注） |
| sortOrder | 必填，0-9999 | 排序号 |
| extra | 可空 | 自定义资源类型的系统设置（资源维护方、来源服务、关系性质、允许主类型、所有者角色）经各自的明确字段修改，值合法时不出现在「扩展属性」文本框；文本框只放其余键与值不合法的系统设置。提交时两段合并为一个 JSON 字符串，接口格式不变（§4.3） |

> **无 typeValue 字段**（已确认决策）：服务端自动分配（D1），表单不收集，列表只读展示。

## 4. 交互流程

### 4.1 列表加载与过滤

- **加载**：进入页面 `getTypeDefList({typeKey?, keyword?, pageNum, pageSize})` → 服务端过滤（keyword 匹配 name/typeCode LIKE，排序 `sort_order, id`）+ 分页，返回 `PageResp`（§8 第 2 条终态，T-PERM-023 已切服务端分页；原 Phase 1「全量拉取 + hook 本地过滤/切片」描述已废弃）。
- **typeKey 下拉过滤 / keyword 搜索**：均作为查询参数下发服务端精确/LIKE 过滤（`onSearch` 重置页码后 `loadTable`）。
- **分页**：`onPageChange` / `onPageSizeChange` 触发 `loadTable` 重拉当前页，`pagination.total` = 服务端返回总数。

### 4.2 新增

- 顶部「新增」按钮（门禁 `TYPE_DEFINITION:CREATE`）→ 表单弹窗。
- 表单：typeKey 下拉（默认取搜索下拉当前值）、typeCode 可填或留空、name、description、sortOrder、extra。**无 typeValue**（服务端自动分配）、**无 isSystem 开关**（前端创建固定 isSystem=false=租户自定义，系统预置走初始化种子，见 §8 备注）。
- 类型分组选 `resource_type` 时，排序号与「扩展属性」之间给出系统设置字段，自上而下：资源维护方（IAM 管理员 / 业务服务）、来源服务（业务服务时显示）、关系性质（普通资源 / 专属资源 / 通用资源）、允许主类型（专属或通用时显示；候选是普通资源且由业务服务维护的资源类型，可手输类型编码）、所有者角色（T-PERM-062，缺省引导角色）。这些字段的保存口径见 §4.3。
- 提交 → `createTypeDef`（不含 typeValue/isSystem）→ mock 校验 typeKey+typeCode 唯一（排除已软删行，违反返回 409）、自动分配 typeValue（含已软删行的 max+1，软删不复用 D1）+ typeCode（若留空按 `${typeKey}_${name}` 规则生成）→ 成功 `loadTable`。

### 4.3 编辑

- 操作列「编辑」按钮（`v-if="canEdit && !isSystemPreset(row)"`，门禁 `TYPE_DEFINITION:MANAGE`）→ 表单弹窗。
- 编辑态：typeKey/typeCode 只读（稳定），name（系统预置项只读，自定义项可改）、description/sortOrder/extra 可改。
- 提交 → `updateTypeDef`（仅可改字段，不含 typeKey/typeCode/typeValue）→ mock 对系统预置项拒绝改名（返回 403）→ 成功 `loadTable`。
- **显式清空三态（T-API-004，U006 拍板 2026-09-24）**：description 清空走 `descriptionClear: true`（公式=原值非 null 且表单清空，role/resource 页 extraClear 同构）；**extra 不支持清空**——原 extra 非空且表单清空时提交前拦截提示（「类型扩展属性不支持清空（含服务端管理键）；如需移除业务键请编辑 JSON 后提交」，warning 不发请求），后端对 `extraClear` 任何非 null 值 20044 拒绝（managedMode/syncSourceService/grantOriginRole 无清除语义）。

- **系统设置与扩展属性分别保存（T-FE-087，2026-11-29）**：自定义资源类型的系统设置是 `extra` 里由服务端解释的五个键——资源维护方 `managedMode`、来源服务 `syncSourceService`、关系性质 `associationMode`、允许主类型 `associationParentTypeCodes`、所有者角色 `grantOriginRole`。打开表单时，值合法的系统设置交给各自的明确字段，其余键与值不合法的系统设置留在「扩展属性」文本框；提交时合并为一个 JSON 字符串，接口格式不变，保存后重新打开的显示与提交一致。
  - 值合法性按服务端保存规则只看单个键的结构（契约 §13.1、§12.6）。来源服务是否注册、主类型是否存在、所有者角色是否启用仍由保存时的服务端拒绝。跨键的组合（专属资源必须由业务服务维护、通用资源必须由 IAM 维护、业务服务维护须填写来源服务、声明关系性质须选择允许主类型）沿用表单提示，提交前拦截。
  - 文本框改不了系统设置。文本框里出现值合法的系统设置（手输或粘贴）时提交前拦截并提示改用对应字段，不发请求，键留在文本框直到删除。例如把 `{"max_depth":3,"managedMode":"MANAGED"}` 粘进文本框，提示「扩展属性里不能填写系统设置：资源维护方」。
  - 值不合法的系统设置留在文本框，不隐藏，文本框下方给出提示；用上方的字段设置一个值会覆盖它，在文本框删掉它则清除它。可以修正的范围以更新接口能保存的形态为限：类型下已有有效资源行时，不合法的维护方声明只能改为 IAM 维护；存量关联声明不合法时服务端拒绝保存。
  - 其余键只做文本切分，不解析后重新序列化：超出安全整数范围的数字、`1.230` 这类数字写法在保存时保持原样。原扩展属性是 `{}` 时文本框显示 `{}`，保存不触发「不支持清空」的守卫。
  - 关系性质从专属或通用改回普通资源时删除 `associationParentTypeCodes` 键。此前表单写入空数组，服务端对普通资源携带允许主类型拒绝，改回普通后无法保存。
  - 所有者角色：新建沿请求字段 `ownerRoleTypeCode`、`ownerRoleExternalId` 提交；编辑态把选择器的值合并进明确字段一侧的 `grantOriginRole`，与 T-PERM-062 一致。清空选择表示不变更所有者（T-FE-088）：有原指针时回写原指针；没有原指针时不保留 `grantOriginRole` 键，服务端保留现值。此前没有原指针时直接返回，选择角色时写入的指针留在表单里并随保存提交，服务端据此把授权根迁移到这个已被清空的角色。存量指针结构不合法时留在文本框，选择器显示为空，重新选择即覆盖。
  - `user_type`、`role_type`、`group_type` 的类型没有系统设置，文本框不变。新建态切换类型分组时，离开资源类型把系统设置并回文本框，回到资源类型时重新分离。

### 4.4 删除

- 操作列「删除」按钮（`v-if="canDelete && !isSystemPreset(row)"`，门禁 `TYPE_DEFINITION:MANAGE`）→ `ElMessageBox.confirm` 二次确认 → `removeTypeDefs([id])` → mock 软删（置 deleted=true，对齐 schema delete_flag），isSystem=true 跳过（返回提示）→ 成功 `loadTable`。
- 系统预置项两按钮均隐藏（业务约束，非权限）。
- **软删不复用 typeValue**：已删行保留在数据中，nextTypeValue 仍计入其 typeValue，新建不会复用已删除的最高值（D1）。

## 5. API 依赖（链接后端契约章节）

| 操作 | 接口 | 请求 | 响应 | 核对 |
|---|---|---|---|---|
| 列表 | `POST /api/access/type-definition/list` | `{typeKey?,keyword?,pageNum?,pageSize?}` | `PageResp<TypeDefResp>`（服务端过滤+分页，ORDER BY sortOrder,id） | ✅（T-PERM-023 收口） |
| 详情 | `POST /api/access/type-definition/detail` | `{id}` (IdReq) | `TypeDefResp` | ✅ |
| 创建 | `POST /api/access/type-definition/create` | `{typeKey,typeCode?,name,description?,sortOrder?,extra?}` | `TypeDefResp` | ✅（T-PERM-023 收口） |
| 更新 | `POST /api/access/type-definition/update` | `{typeId,name?,description?,descriptionClear?,sortOrder?,extra?}`（T-API-004：descriptionClear 显式清空；extraClear 不支持——后端 20044） | `TypeDefResp` | ✅ |
| 删除 | `POST /api/access/type-definition/remove` | `{ids:[]}` | `Void` | ✅ |

## 6. 组件结构

```
views/system/type-def/
├── index.vue                  # 主页面（PureTableBar 表格 + 权限门控）
├── components/
│   └── TypeForm.vue           # 类型表单弹窗（新建/编辑）
└── utils/
    ├── hook.ts                # useTypeDef（分页表格加载 + CRUD）
    ├── perms.ts               # TYPE_DEF_PERMS（SSOT）
    ├── types.ts               # TypeDefFormData + TYPE_KEY 常量 + isSystemPreset
    └── system-settings.ts     # 系统设置的值合法性（按服务端保存规则）与所有者指针解析；分离、合并、识别用 @/utils/extra-system-settings
```

### Step 1.5 组件识别（登记 T-FE-001 组件池）

| 候选 | 本页使用场景 | 跨页复用 | 确认状态 |
|---|---|---|---|
| 分页表格 hook（tableData/pagination/loadTable/CRUD） | 本页表格 | 6.2 系统配置（原 7.1 操作日志 / 7.2 变更日志页已随 T-ACCESS-164 删除） | ⏳ 待确认（T-FE-004/005/012 推进时，模式一致则派生 ReTableHook） |
| typeKey 下拉选择器 | 本页过滤 | 5.1 业务域 CLASSIFY 类型归属 / 资源类型筛选 | ⏳ 待确认（T-FE-006 推进时） |

> 当前不提前抽取，待 2+ 页确认模式一致后由 T-FE-001 派生子任务。

## 7. 权限接线（hasPerms → 按钮 → 降级）

`TYPE_DEF_PERMS`（`views/system/type-def/utils/perms.ts`，SSOT）：

| perm 串 | 操作码 | 锚点 | 控制按钮 |
|---|---|---|---|
| `TYPE_DEFINITION:VIEW` | VIEW | TYPE_DEFINITION | 路由可达 + 列表可见 |
| `TYPE_DEFINITION:CREATE` | CREATE | TYPE_DEFINITION | 新增 |
| `TYPE_DEFINITION:MANAGE` | MANAGE | TYPE_DEFINITION | 编辑 / 删除（update/remove 统一口径） |

> **B1 口径**：后端 `TypeDefinitionAppServiceImpl` 的 updateType(:161)/deleteTypesByIds(:209) 均以 `TYPE_DEFINITION:MANAGE` 做门禁，无独立 UPDATE/DELETE 操作码。前端 EDIT/DELETE 统一映射到 `TYPE_DEFINITION:MANAGE`（与角色管理页 ROLE:MANAGE 同口径）。`TYPE_DEF_PERM_LIST` 用 `Set` 去重（EDIT/DELETE 同值），确保路由 `meta.auths` 无冗余。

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
4. ✅ **resource_type 创建联动预置 operation_permission**：已随 T-PERM-028 落地（2026-08-29 用户决策实现）——createType 在 typeKey=resource_type 时同事务预置 CRUD 四操作位 CREATE(1,0)/VIEW(2,0)/UPDATE(4,2)/DELETE(8,2)，DDL 预置组模板同款。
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
