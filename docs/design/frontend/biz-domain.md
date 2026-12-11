---
doc_type: design
title: 5.1 业务域页 前端设计
status: adopted
domain: frontend
last_reviewed: 2026-12-11（T-ACCESS-177：按 T-ACCESS-169 落地后的现行实现重写——原「业务域主表 + 域配置子表」主从设计随 `domain_config` 表与 `domain-config` 四端点退役，本页为单表，域分类声明随业务域表单维护）
---

# 5.1 业务域页 前端设计

> 任务：T-FE-006（Phase 1，mock 驱动）；后端收口：T-PERM-026（2026-08-29）；域分类结构化：T-ACCESS-169（后端与页面同批）
> 后端契约：`docs/design/access-service-api-contract.md`（契约总册）§14.1（biz-domain；§14.2 domain-config 已退役）
> 路由：`/system/biz-domain`（`router/modules/system.ts`，`showLink: false`——T-FE-041 导航收敛后不在菜单展示，路由保留）

> **T-FE-021 联调注记（2026-09-02）**：本页端点 mock→真实收口——api 文件路径由裸 `/api/perm/*` 切 Gateway `/perm/api/perm/*` 前缀（Gateway 当时仅路由 /admin/**、/perm/**，裸路径必 404，conflict-rule 页先例；该路径形态已于 T-ACCESS-042 统一为 `/api/access/**`，本注记保留联调时点原貌）；mock/biz-domain.ts 与共享注册表整删；bootstrap 固定图 Gateway 端点补入、业务门禁零新增；DTO 比对零漂移。

## 1. 页面定位

业务域页维护 `biz_domain` 表（`/api/access/biz-domain/*`）：业务域本身 CRUD（create / detail / list / update / remove 批量软删），并在同一表单里维护域分类声明。业务域是权限系统的顶层管理分区（如 HR 域、订单域、全局域），**仅用于将资源类型分组展示，不参与鉴权判定**；页面顶部说明条同时提示：授权子权限白名单不在此配置，前往「类型定义」页按资源类型设置。

域分类的结构化模型（T-ACCESS-169，取代原 `domain_config` 的 `CLASSIFY` 自由 JSON 配置与主从两表布局）：

- **`classificationDeclared`**（持久化于 `biz_domain.classification_declared`）：该域是否显式声明分类范围。
- **`resourceTypeCodes`**（大写资源类型编码数组，持久化于逻辑关系表 `biz_domain_resource_type`）：显式声明时归入该域的资源类型；同一资源类型允许归属多个业务域。

全局域（`biz_domain.global`，每租户仅一个）的范围由这两个字段表达双态：`classificationDeclared=false` 为**动态补集**（自动承接未被任何普通域归类的全部资源类型）；`classificationDeclared=true` 为按显式清单收窄，空清单即**显式空集**。

关键特性：

- **单表布局**：PureTableBar 表格范式（keyword 搜索 + 分页），无子表、无 JSON 配置编辑。
- **BizDomain 有独立 create/update/remove**（非 save upsert）：hook 区分 create/edit + handleDelete。
- **域分类随表单提交**：`classificationDeclared` 与 `resourceTypeCodes` 直接随 `biz-domain/create`/`update` 提交；`update` 未传的分类字段保持现有归类不变（后端语义）。
- **全局域不可删、创建后不可变**：`BizDomainResp.global`——前端「全局」tag 标识并禁用删除按钮预判，后端 remove 删除保护兜底（20051）；`global` 开关只在创建表单出现（T-PERM-046）。
- **biz-domain list 服务端过滤+分页**（T-PERM-026 收口）：`{keyword, pageNum, pageSize}` → `PageResp`（keyword LIKE code/name/description、ORDER BY code,id、均不传=字典全量上限 200）。

## 2. 布局结构

```
┌─ biz-domain-page（main-content）──────────────────────────────┐
│ el-alert（业务域分类说明，不可关闭）                            │
├─ PureTableBar「业务域」────────────────────────────────────────┤
│  ├─ #title：keyword 输入 + 搜索/重置                             │
│  ├─ #buttons：新增业务域（v-if=canManage）                       │
│  pure-table（adaptive 分页表格）                                 │
│   列：code(等宽 + 全局 tag) / name / 资源类型分类(slot)           │
│       / description / createdAt / 操作(编辑/删除)               │
│  分页                                                            │
└─────────────────────────────────────────────────────────────────┘
```

- 表格滚动交给 `pure-table` 的 `adaptive` prop；页面容器 `.biz-domain-page` 为 flex column，表格区 `flex: 1`。
- 覆写 layout `.main-content` margin：`div.biz-domain-page.main-content { margin: var(--space-3) }`（特异性 0,2,1 > layout scoped 0,2,0，无需 `!important`）。

「资源类型分类」列按行数据分四态展示：

| 行数据 | 展示 |
|---|---|
| 全局域且 `classificationDeclared=false` | `动态补集（未显式声明）`（info tag） |
| 全局域、`classificationDeclared=true` 且 `resourceTypeCodes` 为空 | `显式空集`（warning tag） |
| `resourceTypeCodes` 非空 | 每个类型一个等宽 tag |
| 其余（普通域未归类） | 灰字「未关联类型」 |

## 3. 字段定义

### 3.1 业务域响应（BizDomainResp，对齐后端 BizDomainResp）

| 字段 | 类型 | 说明 |
|---|---|---|
| id | number | 内部主键 |
| tenantId | number? | 租户 ID（从 X-Tenant-Id Header 取，不在请求体） |
| code | string | 业务域编码（租户内唯一，`uk_biz_domain`，如 HR / ORDER / GLOBAL） |
| name | string | 业务域名称 |
| description | string \| null | 描述（可空） |
| global | boolean | 是否全局域（每租户仅一个；前端标识 + 禁删预判） |
| classificationDeclared | boolean | 是否已显式声明分类范围（全局域 true 且 resourceTypeCodes 为空 = 显式空集；false = 动态补集） |
| resourceTypeCodes | string[] | 已关联的资源类型编码列表 |
| createdAt | string? | 创建时间 |

### 3.2 业务域表单（BizDomainFormData）

| 字段 | 校验 | 说明 |
|---|---|---|
| code | 必填，大写字母开头+大写字母/数字/下划线，最长 64 | 新建可填；编辑只读（唯一键，改它等于新建新域） |
| name | 必填，最长 128 | 域名称 |
| description | 可空 | 描述 |
| global | — | 是否全局域；仅 create 态展示开关并提交，编辑态不展示、不提交（创建后不可变） |
| classificationDeclared | — | 是否显式声明分类范围；仅全局域表单展示「显式声明」开关 |
| resourceTypeCodes | — | 关联的资源类型编码列表；普通域恒展示，全局域仅在开启显式声明后展示 |

### 3.3 资源类型候选

关联资源类型下拉的候选是 `type_definition` 中 `typeKey=resource_type` 的全部类型，经 `loadAllTypeDefs`（`@/api/type-def-options`）按 `hasNext` 续页取全（后端单页有上限，只取首页会截断候选）；选项 label 为 `name（typeCode）`、value 为 `typeCode`。候选加载失败按空候选处理，不阻断表单其余字段。

## 4. 交互流程

### 4.1 列表加载与过滤

- **加载**（T-PERM-026 收口：服务端过滤+分页）：`getBizDomainList({keyword, pageNum, pageSize})` → 后端返回 `PageResp`（keyword LIKE code/name/description、ORDER BY code,id），前端只消费。
- **keyword 搜索**：`onSearch` 重置页码后重拉；`onReset` 清空重拉。
- **分页**：`onPageChange` / `onPageSizeChange` 透传服务端，`pagination.total` = 响应 total。

### 4.2 新增业务域

- 顶部「新增业务域」按钮（`v-if="canManage"`）→ `openBizDomainForm('create')`。
- 弹窗打开前预查租户是否已有全局域（`checkGlobalDomainExists` 拉字典全量判断）：已存在时「全局域」开关禁用并提示「该租户已存在全局域（每租户仅一个），本次将创建普通域」（预判失败由后端 20057 兜底，查询失败按不存在处理不阻断）。
- 异步预查使用模块级打开序列号，仅最后一次打开请求生效；不采用先打开弹窗再异步填充，避免预查晚到覆盖用户随后打开的其他弹窗。[来源](../../archive/2026-09-26/decision-registry-before.md)（原第 61 行）。
- 提交 → `createBizDomain({code, name, description, global, classificationDeclared, resourceTypeCodes})` → 后端查重（重复 20052，uk_biz_domain 兜底；global=true 且已存在全局域拒绝 20057，uk_biz_domain_global 兜底）→ 成功 `loadTable`。

### 4.3 编辑业务域

- 操作列「编辑」按钮（`v-if="canManage"`）→ `openBizDomainForm('edit', row)`。
- 编辑态：code 只读（唯一键稳定），name/description/分类可改；不展示 `global` 开关。
- 提交 → `updateBizDomain({domainCode, name, description, classificationDeclared, resourceTypeCodes})`（T-PERM-026 切业务键 code）；分类字段总是携带表单当前值，清空归类须显式传 `[]`。若编辑的是全局域的声明开关，保存后表格分类列按新状态重绘。未知编码后端拒绝 20017。

### 4.4 分类声明的表单联动

- 关闭「全局域」开关（改回普通域）时：`classificationDeclared` 按已选类型是否非空重算。
- 关闭「显式声明」开关时：清空 `resourceTypeCodes`（`classificationDeclared=false` 与非空类型列表互斥，后端拒绝 20044）。
- 提交时的分类字段由 hook 归一：
  - 全局域：`classificationDeclared` 取表单开关值；开启时携带已选类型（可为空，即显式空集），关闭时 `resourceTypeCodes=[]`。
  - 普通域：`classificationDeclared = 已选类型非空`，类型列表原样携带。
- 回归锁：`utils/hook.spec.ts`（普通域按已选类型自动置声明、全局域关闭声明时清空类型、全局域开启声明且未选类型时提交显式空集）。

### 4.5 删除业务域

- 操作列「删除」按钮（`v-if="canManage"`；`row.global=true` 的行禁用按钮预判）→ `handleDeleteBizDomain([id])` 内前置 `ElMessageBox.confirm` 二次确认（对齐 role/type-def 范式，业务域为持久配置类资源）→ 确认后 `removeBizDomain([id])` 批量软删。
- **删除保护（后端 20051 兜底）**：全局域不可删；域下仍存在 `biz_domain_resource_type` 映射行时整批拒绝（需先经编辑清空归类），确认文案已注明。

## 5. API 依赖（链接后端契约章节）

端点路径即前端实际请求路径（T-ACCESS-042 起外部路径=服务路径，无 Gateway 前缀/StripPrefix）。

| 操作 | 接口 | 请求 | 响应 | 核对 |
|---|---|---|---|---|
| 域列表 | `POST /api/access/biz-domain/list` | `{keyword?,pageNum?,pageSize?}` | `PageResp<BizDomainResp>` | ✅ |
| 域详情 | `POST /api/access/biz-domain/detail` | `{domainCode}` | `BizDomainResp`（未命中 data=null） | ✅ |
| 域创建 | `POST /api/access/biz-domain/create` | `{code,name,description?,global?,classificationDeclared?,resourceTypeCodes?}` | `BizDomainResp` | ✅（重复 20052；全局域冲突 20057） |
| 域更新 | `POST /api/access/biz-domain/update` | `{domainCode,name?,description?,classificationDeclared?,resourceTypeCodes?}` | `BizDomainResp` | ✅（未知编码 20017；分类互斥 20044） |
| 域删除 | `POST /api/access/biz-domain/remove` | `{ids}` (IdsReq) | `void`（批量软删） | ✅（删除保护 20051） |
| 类型候选 | `POST /api/access/type-definition/list` | `{typeKey: resource_type, pageNum, pageSize}` | `PageResp<TypeDefinitionResp>` | ✅（表单下拉数据源，续页取全） |

## 6. 组件结构

```
views/system/biz-domain/
├── index.vue                  # 主页面（说明条 + 表格 + 权限门控 + 表单弹窗编排）
├── components/
│   └── BizDomainForm.vue      # 业务域表单弹窗（create/edit 共用；含全局域开关与分类声明控件）
└── utils/
    ├── hook.ts                # useBizDomain（表格 CRUD + 分类字段归一 + 删除确认 + 全局域预查）
    ├── hook.spec.ts           # 分类字段归一的回归锁
    ├── perms.ts               # BIZ_DOMAIN_PERMS（SSOT，DOMAIN:VIEW + SYSTEM_CONFIG:MANAGE）
    └── types.ts               # 表单类型 + 工厂
```

> Phase 1 时期的 mock（biz-domain、domain-config 与两个共享注册表）已随 T-FE-021 联调切真实接口整删，注册表范式随之退役；域配置表单 `DomainConfigForm.vue` 与配置类型选项常量已随 T-ACCESS-169 删除。

组件池：本页当前没有待抽取候选——原登记的「JSON 编辑校验」与「主从布局 hook」两项均随域配置子表退役。

## 7. 权限接线（hasPerms → 按钮 → 降级）

`BIZ_DOMAIN_PERMS`（`views/system/biz-domain/utils/perms.ts`，SSOT）涉及**两个资源类型**：

| perm 串 | 操作码 | 资源类型 | 控制按钮 |
|---|---|---|---|
| `DOMAIN:VIEW` | VIEW | DOMAIN（独立） | biz-domain 列表/详情可见（后端 list/detail 校验） |
| `SYSTEM_CONFIG:MANAGE` | MANAGE | SYSTEM_CONFIG（复用） | biz-domain 新增/编辑/删除，含分类声明与关联资源类型维护（本页 canManage） |

> **门禁映射**（对齐后端）：
> - biz-domain list/detail → `DOMAIN:VIEW`（后端 listBizDomains/getBizDomain，ResourceTypeCode.DOMAIN）
> - biz-domain create/update/remove → `SYSTEM_CONFIG:MANAGE`（后端 createBizDomain/updateBizDomain/deleteBizDomainsByIds，分类声明随写入口、不另设门禁）
>
> **DOMAIN:VIEW 接入收口（T-PERM-026）**：原 🔧「DOMAIN 权限种子缺失」经核实**不成立**——权威 DDL CRUD 预置组已覆盖 DOMAIN VIEW 操作（同 T-PERM-024 SYSTEM_CONFIG 误报先例）。真正缺口是空库 bootstrap 固定图未持 DOMAIN:VIEW（checkCanGrant 要求操作者先持有才能转授，无授予起点死锁）——已补入 businessGrants（`AccessBootstrapPgIT` 锁定）。前端 DOMAIN_VIEW 常量与 login 矩阵预置保持既有实现。

### 降级策略

> **路由可达性与按钮门禁现状（项目共性，非本页独有）**：
> - **路由可达性（T-FE-056 更新，2026-09-20）**：路由级可达性由 **menus 派生路由门禁**判定（`router/gate.ts`：门禁集合 = 后端 menus 树 path 集 ∪ 公共路由白名单 ∪ 显式动作路由映射；守卫拦截落全屏 `/access-denied`，状态机 failed fail-open 时由后端 403 兜底）——机制详见 `design/frontend/login.md` §路由级 UX 门禁。本页路由 `showLink: false`，正常入口不在菜单。
> - **按钮门禁**：本页按钮 `canManage = hasPerms(BIZ_DOMAIN_PERMS.DOMAIN_MANAGE)`，`hasPerms`（`utils/auth.ts`）读取**登录态 `permissions`**（`/api/access/auth/user-menu` 下发的 perm 串数组），**不是 `meta.auths`**。
> - **`meta.auths` 的真实用途**：仅作为路由元信息清单（派生自 `BIZ_DOMAIN_PERM_LIST`），供 `hasAuth` 使用；本页按钮未用 `hasAuth`。

- 无 `DOMAIN:VIEW` → 路由被门禁拦 403（menus 派生门禁，T-FE-056；fail-open 兜底形态为后端 403）；该兜底形态下进入页面后 `loadTable` 调 `/list` 由后端 DOMAIN:VIEW 校验拒绝（403），前端 `message` 报错。
- 无 `SYSTEM_CONFIG:MANAGE` → 隐藏「新增业务域」「编辑」「删除」按钮（`v-if="canManage"`），操作列显示「—」。

> 路由级拦截落地记录：菜单可见性 v3.5 §4.1 ∃op 派生方案后端已实现（`/api/access/auth/user-menu` 双轨下发按权限过滤后的 menus 树），前端接线归入 T-FE-015；不改 `filterNoPermissionTree` 按 `meta.auths` 过滤（与后端派生方案重复，且 auths 为前端静态声明可绕过）。**追注（2026-09-20，T-FE-056）**：路由级拦截已落地——「路由可达、后端 403 兜底」口径演进为「menus 派生路由门禁拦 403 + 后端 403 双层兜底」。

### mock 角色矩阵（`mock/login.ts`）

| 账号 | 业务域权限 |
|---|---|
| admin | 全权（DOMAIN:VIEW + SYSTEM_CONFIG:MANAGE） |
| sec（安全管理员） | 全权（DOMAIN:VIEW + 配置管理同源 SYSTEM_CONFIG:MANAGE） |
| hr（组织人事管理员） | 只读（DOMAIN:VIEW） |
| auditor（审计员） | 只读（DOMAIN:VIEW） |

## 8. API 核对清单（T-PERM-026 已收口，2026-08-29）

以下为收口终态（原文划线保留核对轨迹）。

### 已收口

1. ~~**DOMAIN 权限种子缺失**~~（已收口反转，2026-08-29）：DDL CRUD 预置组已覆盖 DOMAIN VIEW 操作（误报，同 T-PERM-024 SYSTEM_CONFIG 先例）；真实缺口为 bootstrap 固定图未持 DOMAIN:VIEW（无授予起点死锁），已补入 businessGrants（见 §7）。

2. ~~**BizDomainResp 缺 global 字段**~~（已收口，2026-08-29）：Resp 补 global 字段；前端「全局」tag 标识 + 禁用删除按钮预判；后端 remove 删除保护兜底（确认文案「先清归类再删域」）。

3. ~~**biz-domain detail/update 用内部主键**~~（已收口，2026-08-29）：detail 接 `BizDomainDetailReq{domainCode}`（未命中 data=null，role detail 先例）、update 接 `{domainCode, name?, description?}`（description 空串=显式清空）；前端与 mock 同步切业务键。

4. ~~**biz-domain list 无分页**~~（已收口，2026-08-29）：list 接 `BizDomainListReq{keyword?, pageNum?, pageSize?}` 返回 `PageResp`（system-config 当时范式）；前端 hook 切服务端过滤分页。

5. ~~**`BizDomainMapper` 列名误写**~~（已收口，2026-08-29）：`selectByCode/selectByCodes` XML 列名误写 `domain_code`（DDL 列为 `code`），真库报 42703——单测 mock mapper 掩盖；现由 `BizDomainClassificationPgIT`「resolveDomainId/selectByCodes 在真实 PG 走通」锁定。

6. ~~**域分类为自由 JSON、与业务域分两张表维护**~~（已随 T-ACCESS-169 收口）：`CLASSIFY` 归类迁为 `biz-domain` 的 `classificationDeclared` 与 `resourceTypeCodes`，页面由主从两表改单表；回归锁 `BizDomainClassificationPgIT`（create 归类、update 保护/替换/清空、有映射拒删、多域重叠确定性归属、全局域显式声明不兜底）。

### 满足

- biz-domain 各端点请求/响应结构与前端类型对齐（T-FE-021 真实接口联调比对）。
- detail/update/remove 按业务键 code 定位，无需内部主键。

### 备注

- **全局域语义**：每租户仅一个全局域（`uk_biz_domain_global`），范围按 `classificationDeclared` 双态（见 §1）。创建入口=create 表单「全局域」开关（已存在时禁用+提示），展示 + 禁删不变。
- **业务域不承担鉴权职责**：域分类只影响管理查询按资源类型的过滤（后端 `DomainClassifyService`，ALL / GLOBAL_PLUS 两种模式），运行时鉴权管线不感知业务域。

## 9. 已知限制与收口状态

- ~~biz-domain list 前端本地过滤+分页~~ → 已切服务端过滤+分页（2026-08-29）。
- ~~mock 保留 `deleted` 内部字段、`domainCode` mock 冗余字段~~ → 已随 T-FE-021 mock 整删失效；`global` 随 Resp 收口下发为后端终态。
- ~~mock 共享注册表~~ → 已随 T-FE-021 整删退役；运行时一致性语义回归后端。
- ~~全局域不可删靠 mock 校验~~ → Resp 返回 global 后前端预判禁用删除按钮 + 后端 remove 删除保护（20051）双层兜底。
- **删除二次确认**：业务域删除在 hook `handleDeleteBizDomain` 内前置 `ElMessageBox.confirm`（对齐 role/type-def 范式，持久配置类资源防误删）。
- **全局域创建入口**（T-PERM-046，2026-09-09 已收口）：create 加 global 可选入口（默认 false；20057 全局域已存在，预查+uk_biz_domain_global 兜底；创建后不可变）；全局域范围语义同批定案——显式声明为真实有效操作，声明为空即全局域零类型。
- **分类字段互斥由后端兜底**：`classificationDeclared=false` 不得伴随非空 `resourceTypeCodes`、`update` 置声明必须显式携带 `resourceTypeCodes`（含 `[]`），违例 20044；前端按 §4.4 归一后再提交。
