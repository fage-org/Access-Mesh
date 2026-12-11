---
doc_type: design
title: 资源与操作定义 前端设计
status: adopted
domain: frontend
last_reviewed: 2026-12-11（T-ACCESS-177：§2 类型定义表单分工与 §8 联动预置两条按 T-ACCESS-169、T-ACCESS-172 落地后的实现改写）；此前 2026-12-09（T-ACCESS-174：操作模型去位掩码切透——操作定义无位字段、覆盖关系经 operation_implication 蕴含边配置；§1/§3/§4/§5/§6/§8/§9 同步）
---

# 资源与操作定义 前端设计

> 对应任务 T-FE-008（3.1 资源+操作定义页）。后端契约见 `docs/design/access-service-api-contract.md`（契约总册）§12.1。

## 1. 定位

管理两类权限基础元数据：

- **资源实体**（`resource_entity`，树形）：菜单/按钮/接口/数据等受保护对象，支持树形 CRUD + 移动。
- **操作权限**（`operation_permission`，按资源类型维度）：CREATE/VIEW/UPDATE/DELETE 等动作，一行一操作（T-ACCESS-172 去位掩码：无位值/掩码字段）。
- **操作覆盖关系**（`operation_implication`，按资源类型维度）：蕴含边 parent → implied（持有 parent 自动覆盖 implied，沿边传递、同类型内禁环），由本页提供查看与增删交互（T-ACCESS-174 前端接线）。

## 2. 布局结构

资源关系接线（T-FE-080）：保持本页布局，在选中资源信息后展示只读归属、整类引用、关联数量和维护服务。SYNC/EXCLUSIVE 实例隐藏管理编辑入口，通用 MANAGED 实例沿原权限维护；删除提示影响所有引用方，但不删除整类引用和其他实例。详情加载按业务键隔离，资源树刷新后重新获取详情，失败显示错误和重试。

类型定义表单显式提供维护方、来源服务、关系性质、允许主类型四个字段，另含所有者角色与允许子权限类型（T-FE-080、T-FE-087 起；T-ACCESS-169 起这些系统设置是请求与响应的顶层字段，不再写入 `extra`）。与扩展属性文本框的分工见[类型定义页设计](type-definition.md) §4.3：文本框只放纯业务扩展，出现已结构化的安全键时提交前拦截；EXCLUSIVE/SYNC、SHARED/MANAGED 的组合在表单提示并由后端最终校验。未知关系模式在资源页按「不支持的关系声明」展示（`resourceDeclaration`），不降级为普通资源；已使用类型的用途变更仍由服务端守卫决定。

左右两栏 Grid（对齐用户管理/角色管理范式）：

```
┌─ 左侧资源面板 (minmax(240px,300px)) ─┐  ┌─ 右侧详情区 (1fr) ──────────────┐
│ [资源类型下拉 ▼]                     │  │ 资源信息条                        │
│ [搜索]                               │  │ typeCode/name/status/code/path    │
│ [刷新][新增]                         │  │ [新增子资源][编辑][移动][删除]    │
│ ┌─ el-tree ────────────────────────┐ │  ├──────────────────────────────────┤
│ │ ● 系统管理        sys-mgmt       │ │  │ 操作权限（该 resourceType）        │
│ │   ● 组织与用户    user           │ │  │ PureTableBar + pure-table          │
│ │   ● 角色管理      role           │ │  │ [新增操作]  编码/名称/覆盖 │
│ │   ● 资源与操作    res-op         │ │  │ CREATE  创建  -                │
│ └──────────────────────────────────┘ │  │ VIEW    查看  被 UPDATE 覆盖    │
│                                        │  │ 操作覆盖关系（蕴含边增删/列表）     │
└──────────────────────────────────────┘  └──────────────────────────────────┘
```

- **左侧**：资源类型下拉（数据源 `getTypeDefList` 过滤 `typeKey=resource_type`）+ 搜索（名称/编码）+ el-tree（节点：状态点 + 名称 + 编码）+ 刷新/新增按钮。
- **右侧**：选中节点 -> 资源信息条（字段 + 操作按钮）+ 操作权限表（跟 `resourceType` 联动，不跟单实例联动）。
- 未选中节点 -> `el-empty` 提示。

### 联动语义

- `selectedResourceTypeCode` 是全局筛选维度，切换时同时刷新资源树与操作权限表，并清空选中节点。
- 选中树节点只更新右侧资源信息条，不重载操作权限表（操作权限按 `resourceType` 维度，与单个资源实例无关）。

## 3. 字段定义

### 资源实体（ResourceResp）

| 字段 | 说明 | 编辑态 |
|---|---|---|
| resourceTypeCode | 资源类型编码（来自 type_definition） | 只读 |
| code | 资源编码（业务键） | 只读 |
| codeType | 编码类型（默认 default，业务键一部分） | 只读 |
| name | 资源名称 | 可编辑 |
| parentId | 父资源 id | 只读（走移动弹窗） |
| status | 状态（1=启用/0=停用） | 可编辑 |
| extra | 扩展属性 JSON | 可编辑 |

### 操作权限（OperationPermissionResp）

| 字段 | 说明 | 编辑态 |
|---|---|---|
| resourceTypeCode | 资源类型编码 | 只读 |
| code | 操作编码（业务键，大写） | 只读 |
| name | 操作名称 | 可编辑（唯一可编辑字段，后端 update 仅收 name） |
| impliedOperationIds | 直接覆盖的操作 ID 集合（蕴含边出边；传递闭包由引擎计算，响应不展开） | 只读（增删走蕴含边接口） |

## 4. 交互流程

### 资源 CRUD

- **新增根资源**：左侧「新增」按钮 -> ResourceForm（mode=create, parentId=null）。
- **新增子资源**：右侧「新增子资源」-> ResourceForm（mode=create, parentNode=selectedNode）。
- **编辑**：右侧「编辑」-> 调 `getResourceDetail` 拉完整数据（树节点不含 extra）-> ResourceForm（mode=edit）。
- **移动**：右侧「移动」-> ResourceMoveForm（popover 树选目标父节点，可设为顶层）。
- **删除**：右侧「删除」-> 确认框 -> 级联删除子孙。
- **父选择器**：popover + el-tree，过滤同类型，编辑态排除自身及子孙（防环）。

### 操作权限 CRUD（T-ACCESS-172 去位掩码后形态）

- **新增操作**：操作权限表「新增操作」打开 OperationForm（mode=create），仅资源类型（只读预填）+ 操作编码 + 名称；无位值分配（一行一操作，位段概念退役）。
- **编辑**：行内按钮；仅名称可更新（code/type 只读），后端 update 只收 name。
- **删除**：行内按钮；操作删除受全引用守卫（20069 OPERATION_REFERENCED——授权行/接口映射/蕴含边/互斥规则/依赖声明任一引用即拒绝）。

### 操作覆盖关系（operation_implication，T-ACCESS-174）

- **列表**：操作权限表下方「操作覆盖关系」面板，按当前选中类型查询蕴含边（覆盖方 / 方向 / 被覆盖方 / 语义 / 创建时间 / 移除操作）；操作表新增「覆盖」列展示该操作的直接出边（蕴含边按覆盖方聚合）。
- **新增**：面板「新增覆盖关系」弹窗——同类型两端操作下拉（互斥排除对方端，禁自环），提示传递语义与禁环；成环 20083 / 重复 20084 / 端点不存在 20005 / 类型不存在 20021 映射专文案。
- **移除**：行内「移除」确认框（提示自动推导将按剩余边重算）；边不存在静默幂等。
- **联动**：蕴含边增删不重编译依赖声明、不重写编译边；后端按类型重算受影响角色 AUTO_DEP——前端在成功提示中说明。切换类型时与资源树/操作表一并刷新（latest-wins 代际，迟到响应不回写）。

## 5. API 依赖

对齐契约总册 `access-service-api-contract.md` §12.1。后端实现：`ResourceController` + `OperationController`。

> **联调注记（T-FE-017，2026-09-02）**：本页消费 9 端点全部经 Gateway 真实链路收口（tree/operation list 先在册，create/update/move/remove/detail 与 operation create/update/remove 共 +8 端点补注册 bootstrap 清单）；operation detail 与 resource list 本页不消费未注册（后续消费页按页注册）。联调逐 DTO 比对零漂移；发现的 maintain_source 落库缺陷（create 未设值致 NOT NULL 500）已在后端修复并加 PgIT 回归锁。

| 接口 | 用途 | 核对 |
|---|---|---|
| `POST /api/access/resource-entity/tree` | 资源树（按 resourceTypeCode 过滤） | ✅ |
| `POST /api/access/resource-entity/detail` | 资源详情（编辑态拉 extra） | ✅ 业务键（T-PERM-028） |
| `POST /api/access/resource-entity/create` | 创建资源 | ✅ |
| `POST /api/access/resource-entity/update` | 更新资源 | ✅ 业务键 + extraClear（T-PERM-028） |
| `POST /api/access/resource-entity/move` | 移动资源 | ✅ 业务键对 {resource, parent\|null}（T-PERM-028） |
| `POST /api/access/resource-entity/remove` | 删除资源（批量） | ✅ {items:[业务键]}（T-PERM-028） |
| `POST /api/access/resource-entity/list` | 资源列表（分页） | ✅（本页不消费；已补 RESOURCE:VIEW 门禁） |
| `POST /api/access/resource-entity/batch-create` | 批量创建 | ✅（本页不消费） |
| `POST /api/access/operation-permission/list` | 操作权限列表 | ✅（无分页，前端本地处理） |
| `POST /api/access/operation-permission/detail` | 操作详情 | ✅ 业务键（resourceTypeCode 必填；全局操作概念已退役，T-PERM-028） |
| `POST /api/access/operation-permission/create` | 创建操作 | ✅ 无位字段（T-ACCESS-172 去位掩码） |
| `POST /api/access/operation-permission/update` | 更新操作 | ✅ 业务键；仅名称可更新（T-ACCESS-172） |
| `POST /api/access/operation-permission/remove` | 删除操作（批量） | ✅ {items:[业务键]}；全引用守卫 20069（T-ACCESS-172） |
| `POST /api/access/operation-permission/implication/list` | 蕴含边列表（类型过滤，缺省全量） | ✅ T-ACCESS-174 前端接线 |
| `POST /api/access/operation-permission/implication/add` | 新增蕴含边 | ✅ 成环 20083 / 重复 20084（T-ACCESS-172 落地） |
| `POST /api/access/operation-permission/implication/remove` | 移除蕴含边 | ✅ 幂等（边不存在静默） |

## 6. 组件结构

```
views/system/resource-operation/
├── index.vue                     # 左右布局
├── utils/
│   ├── hook.ts                   # 状态 + CRUD（useResourceOperation）
│   ├── perms.ts                  # 权限 SSOT
│   └── types.ts                  # 表单类型/常量
└── components/
    ├── ResourceForm.vue          # 资源新增/编辑（含父选择器 popover）
    ├── OperationForm.vue         # 操作新增/编辑（无位字段；覆盖关系引导至蕴含边面板）
    └── ResourceMoveForm.vue      # 移动资源（目标父选择器）
```

### 可复用组件识别（T-FE-001 组件池）

- **资源树选择器**：本页 ResourceForm/ResourceMoveForm 的父选择器（popover + el-tree）与角色管理父角色选择器范式一致。T-FE-013（权限查询）/ T-FE-014（权限授予）推进时确认是否抽取为 `ReResourceTreeSelect`。

## 7. 权限接线

对齐后端 `ResourceManageAppService` / `OperationAppService` 的 `hasPermission` 校验。

| 权限码 | 资源类型 | 门控范围 |
|---|---|---|
| `RESOURCE:VIEW` | RESOURCE | 路由可达 + 资源树可见 |
| `RESOURCE:CREATE` | RESOURCE | 新增根资源 / 新增子资源 |
| `RESOURCE:MANAGE` | RESOURCE | 编辑 / 移动 / 删除（后端统一 MANAGE） |
| `OPERATION:VIEW` | OPERATION | 路由可达 + 操作权限表可见 |
| `OPERATION:CREATE` | OPERATION | 新增操作 |
| `OPERATION:MANAGE` | OPERATION | 编辑 / 删除操作（后端统一 MANAGE） |

> 路由可达性效应（T-FE-056 起）为真门禁：无 VIEW ⇒ 菜单不可见 + 路由被拦 403 全屏页（menus 派生路由门禁，与菜单可见性同源不分叉；门禁首载失败 fail-open 时由后端 403 兜底），见 `design/frontend/login.md` §路由级 UX 门禁。


### mock 角色矩阵

- **admin**：全清单（RESOURCE + OPERATION 所有）。
- **sec**（安全管理员）：RESOURCE/OPERATION 的 CREATE + MANAGE + VIEW（权限定义职责）。
- **hr/auditor**：VIEW_PERMS（RESOURCE:VIEW + OPERATION:VIEW，只读）。

> 固定图口径（T-FE-017）：bootstrap 固定图持 RESOURCE/OPERATION 各 VIEW+CREATE+MANAGE 六条 scopeAll（VIEW 原有，CREATE/MANAGE 四条为 T-FE-017 补齐死锁防护）。

## 8. API 核对清单（登记 T-PERM-028）

### 🔧 需改造（Phase 2 后端）——六项已全数收口（T-PERM-028，2026-08-29）

1. ~~**资源实体业务键切换**~~ **已收口（T-PERM-028）**：`detail/update/move/remove` 已切业务键 `(resourceTypeCode, code, codeType)`（codeType 缺省归一 default）；update 的 code 可更新字段已删（业务键不可变），extraClear 显式清空 extra，move 补跨类型/防环 20053（原内部 id 实现缺两项校验）。
2. ~~**操作权限业务键切换**~~ **已收口（T-PERM-028）**：`detail/update/remove` 已切业务键 `(resourceTypeCode, code)`（原 resourceTypeCode 可空=全局操作轨已随全局操作概念退役删除，2026-08-30，resourceTypeCode 必填）。
3. ~~**VIEW 门禁种子缺失**~~ **已收口（T-PERM-028）**：核实结论——tree 与 operation list 门禁 T-PERM-042 已补；真正缺的 `resource-entity/list`、`resource-entity/detail`、`operation-permission/detail` 三处已补类型级 VIEW（2026-08-29 用户决策全补）；种子由 DDL CRUD 预置组覆盖（2026-08-28 核实，半句不成立）。
4. **resource-entity list 分页**：后端 `ResourceListReq` 有分页参数，本页以树为主不消费，保留契约对齐。
5. ~~**bigint 字段 63 位精度**~~ **已随 T-ACCESS-172 去位掩码退役（原收口 T-PERM-028）**：响应 DTO 加 `@JsonSerialize(ToStringSerializer.class)`（全项目 bigint 序列化策略首例），请求侧 Long 组件由 Jackson 宽容接受十进制字符串；前端线格式全切 string，显示/运算/排序全 BigInt 无损。表单内部保留 el-input-number 数值控件、提交转字符串（2026-08-29 用户决策：安全整数内输入精确，保留增减按钮体验）；高位精度保护（2026-08-30）：编辑态位字段脏检查（未变更不重提交）+ 超精度高位值（超过安全整数上限）只读字符串精确展示，杜绝 Number 往返静默改写存储位值。
6. ~~**resource_type 创建联动预置 operation_permission**~~ **已收口（T-PERM-028，2026-08-29 用户决策实现）**：`type-definition/create` 在 typeKey=resource_type 时同事务预置 CRUD 四操作行（一行一操作，无位值——T-ACCESS-172 去位掩码前为 `CREATE(1,0)/VIEW(2,0)/UPDATE(4,2)/DELETE(8,2)` 四个操作位）与向所有者角色写入的 `AUTHORITY_ROOT` 首授行（契约 §12.1）。

### ✅ 满足

- `tree` 返回 `ItemsResp<ResourceTreeResp>`，每个 `item.root` 为一棵树根，森林语义。
- `create`（resource/operation）字段对齐 DTO，业务键唯一性校验（真实 uk 约束；mock 校验随路由段退役）。
- `move` 防环（自身/子孙）+ 跨类型拦截（真实 20053）。
- `remove` 级联软删子孙（resource，真实递归 CTE）。
- `operation-permission list` 无分页，前端本地过滤，量小可接受。
- 分页失败一致性（T-FE-081）：公共分页列表（`usePagedList`）同上下文最新请求失败时 page/size 恢复到与保留数据一致的成功身份、迟到失败不回滚（约束正文见工程规范 rule#list-context）；本页以树与本地过滤为主、不消费公共分页，不受该面影响。

> mock 终态（T-FE-017，2026-09-02；2026-09-14 T-FE-044 更新）：`mock/resource-operation.ts` 的 11 个 fake-server 路由（旧 `/api/access/**`，自 T-FE-041 失配）已删除；原保留的数据导出（resources/operations/presetOperationsForType/InternalResource）已随三个消费页联调全部退役——type-def/permission-grant 随各自 Phase 3 联调任务退役，resource-dependency 页 T-FE-044 收官时 `mock/_shared/resource-fixtures.ts` 整删，mock 目录仅剩 login.ts（开关门控）与 asyncRoutes.ts（模板参考）。

## 9. 验收记录

- [x] 左右网格布局（左资源树 + 右资源信息条 + 操作权限表），对齐用户管理页范式与 CSS 设计系统。
- [x] 资源类型下拉数据源复用 `getTypeDefList` 过滤 `resource_type`。
- [x] 资源树 CRUD + 移动（弹窗选目标父节点，防环 + 跨类型拦截）。
- [x] 操作权限 CRUD，binaryBit 2 的幂次校验 + 同类型内唯一性。（位字段已随 T-ACCESS-172 退役；现行校验=编码大写规则 + 业务键唯一）
- [x] 操作覆盖关系面板：蕴含边查看/新增/移除 + 操作表覆盖列出边 + 错误码文案映射（T-ACCESS-174）。
- [x] hasPerms 门控 `RESOURCE:VIEW/CREATE/MANAGE` + `OPERATION:VIEW/CREATE/MANAGE`，admin/sec 全权、hr/auditor 只读。
- [x] 资源树与操作权限表绑定选中资源类型上下文（T-FE-059，2026-09-23）：切类型取数发起即清空、失败不回填，权限/类型置空短路同步清空并作废在途请求且重置选中节点；资源编辑/删除/移动与操作权限编辑/删除按 `resourceTypeCode` 与当前选中核对，不一致拒绝且不发货。
- [x] API 核对清单产出，🔧 项登记 T-PERM-028。
