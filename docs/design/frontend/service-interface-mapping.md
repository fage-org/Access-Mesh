---
doc_type: design
title: 5.2 服务与接口映射页 前端设计
status: adopted
domain: frontend
last_reviewed: 2026-12-07（T-ACCESS-170：同步限制说明文案同步）；此前 2026-11-29
---

# 5.2 服务与接口映射页 前端设计

> **T-FE-022 联调注记（2026-09-03）**：api/service-interface.ts 十端点切 Gateway（service-config 6 + api-mapping 4；页面消费 9——detail 与 create 的注册归依：detail 页面不消费不注册、create 先期在册） `/api/access/*`；mock/service-interface.ts 整删；浏览器全链路实证——登记/选中/新增映射/FULL 同步清理边界（服务维护映射清理、手工映射保留）/移除/删除服务。

> 任务：T-FE-007（Phase 1，mock 驱动）
> 后端契约：`docs/design/access-service-api-contract.md`（契约总册）§12.2、§19.8、§12.5
> 对应后端改造：T-PERM-027（Phase 2）

## 1. 页面定位

**内置服务保护与删除后果（T-ACCESS-110/111，2026-10-17 确认）**：`access-service` 的停用选项、删除按钮禁用并说明它承载管理入口；handler 同样拒绝这些操作，后端为最终防线。普通服务删除确认明确提示其全部旧凭证将永久作废，同码重新登记须签发新凭证；仅停用/恢复仍保留凭证。名称和其他字段继续按既有规则维护。

本页面向租户的安全管理员，完成三件边界清晰的事：

1. **登记服务**：维护服务编码、名称、Gateway 基础路径、状态和说明。
2. **同步接口**：把某服务本次完整的接口清单以 `FULL` 模式提交给权限中心；同步只处理该服务自动维护的资源与映射。
3. **维护手工映射**：为已有资源实体补充、调整或移除精确的 HTTP 接口映射。

同步和手工映射不能混为一种操作：FULL 同步是“服务事实源覆盖”，手工映射是“管理员显式配置”。页面在同步弹窗中明确说明 FULL diff 的清理边界，主界面的映射表只承载手工维护入口。

## 2. 布局与视觉方向

页面采用左右布局（与用户管理页一致）：左侧为服务列表面板，右侧聚焦当前选中服务的接口映射，避免上下布局在内容稀疏时出现大片空白。

```
┌─ 服务 [n] ── 登记 ┐┌─ {serviceCode} · {name} · 状态 · 基础路径 ─ 编辑/删除 ┐
│ [搜索]            ││ ─ 接口映射 ─────────────── 同步接口 / 新增映射 ──────┤
│ ▎接入服务  ●     ││ 路径/资源 | 方法 | 状态 | 重置                       │
│   access-svc 3/5 ││ HTTP 方法 | Gateway 路径 | 资源 | 顺序 | 状态 | 操作│
│   example-svc 2/2││ ...                                                  │
│                  ││                                                      │
└──────────────────┘└──────────────────────────────────────────────────────┘
```

- 左侧面板用 `grid-template-columns: minmax(180px, 240px) 1fr` 约束宽度（对齐 CSS 设计系统 §2），标题栏承载「登记」入口与计数，搜索框实时过滤服务项，选中项以 primary 语义高亮，停用项降低不透明度。
- 右侧顶部信息条展示当前服务的编码、名称、状态与基础路径，并承载「编辑服务 / 删除服务」；下方 `PureTableBar` + `pure-table` 承载同步、新增映射入口与三维筛选；未选中服务时提示去左侧选择。
- 色彩全部复用 Element Plus 语义令牌：主文本 `--el-text-color-primary`、工作面 `--el-fill-color-light`、边界 `--el-border-color-lighter`，浅色/深色模式随全局主题自动适配。

## 3. 交互与 mock 行为

### 3.1 服务目录

- 首次加载并行请求服务列表和全部映射列表：后者仅用于计算每张服务卡片的“有效 / 总接口数”，避免逐服务请求。
- 选中服务的明细统一调用 `service-config/apis`；按编码、名称、基础路径在前端快速过滤服务卡片。
- 新建、编辑走 `service-config/save` 幂等保存；编辑态锁定 `serviceCode`，因为它是服务稳定业务键。
- **可同步的类型（T-FE-087，2026-11-29）**：服务表单以三个输入项维护 `extra.syncTypes`（契约 §19.9）。主体类型、角色类型是多选，候选来自类型定义的 `user_type`、`role_type` 分组，并允许手输类型编码；来源类型是调用方自有类型，只手输编码。打开表单时结构合法的 `syncTypes` 交给输入项，不出现在「扩展属性」文本框；提交时合并回 `extra`，接口格式与显式清空标志的判定不变。结构不合法的 `syncTypes` 留在文本框，输入项填了值就在提交时覆盖它。
  - 没有修改的分类原样回写（不 trim、不排序）；修改后清空的分类删除对应的键；三个分类都清空且文本框为空时提交的 `extra` 为空，显式清空标志按现有公式发出，语义仍是撤销同步白名单。
  - 文本框改不了 `syncTypes`：文本框里出现结构合法的 `syncTypes`（手输或粘贴）时提交前拦截并提示改用上方的输入项，不发请求。文本框的提示文字改为「可选 JSON，其他扩展设置」，不再引导整段覆盖。
  - 输入项下方固定说明契约 §19.9 的限制：角色同步只接受自定义角色类型，预置角色类型（BASIC_ROLE/PERSONAL）声明不生效；成员关系同步声明 `BASIC_ROLE` 后可绑定。前端不拦截这些值。候选加载失败时仍可手输，不阻止保存。
- 删除先二次确认，再提交 `{ids:[serviceConfigId]}`；后端级联清理已随 T-PERM-027 落地（见 §7.2）：同事务软删该服务全部映射与 SERVICE_SYNC 孤立资源，并广播 Gateway 快照失效。

### 3.2 FULL 接口同步

- 「同步接口」只在拥有 `SERVICE:SYNC_INTERFACE` 时展示。
- 弹窗固定 `syncMode: "FULL"`，基础路径可调整，分组 JSON 在前端校验 `groups[] → apis[]` 的必要字段。
- 每条 API 要求 `name/httpMethod/path/resourceCode`，`path` 必须以 `/` 开头。表单统一提交 `sync-v2`，每项必须有 `requiredPermission={resourceTypeCode, operationCode}`，不允许 API:ACCESS。旧接口登记协议、服务鉴权模式选择及旧 ApiItem 顶层 operationCode 均已退役。
- 显示映射自身的 `MANUAL/SERVICE_SYNC/BOOTSTRAP` 来源：FULL 只清当前服务的 SERVICE_SYNC 映射；保留映射仍引用的 API 登记实体不回收。成功消息展示新增、更新、清理数量。

### 3.3 手工 API 映射

- 映射表显示 HTTP 方法、Gateway 路径、资源业务编码（`resourceCode`，T-PERM-027 已补；资源已删时回退 `#资源实体ID`）、匹配顺序、状态和更新时间，支持路径/资源、方法、状态三维过滤（资源过滤同时匹配 resourceCode 与实体 ID）。
- 新增和编辑用独立表单：路径以 `/` 开头，顺序为非负整数，`extra` 若填写必须为合法 JSON。
- 映射 create/update 以 `resourceId` 内部主键提交（api-contract §5.4 定案不随业务键切换）；登记实体固定从 API 资源树选择，业务资源类型与准入操作使用独立下拉；编辑态登记实体只读，操作要求可改绑。列表展示准入要求与映射自身的维护来源。类型/操作切换遵守最新请求生效与清空旧选择规则。
- 创建、编辑、移除仅在拥有 `SERVICE:MANAGE_API_MAPPING` 时展示；无写权限时表格保留只读状态，不发送写请求。

## 4. 数据与 API 依赖

| 操作 | 接口 | 请求 | 响应 | 核对 |
|---|---|---|---|---|
| 服务列表 | `POST /api/access/service-config/list` | `{}` | `ItemsResp<ServiceConfigResp>` | ✅（T-PERM-027 收口：维持全量返回设计定案，见 §7.1；T-ACCESS-052：实例准入裁剪） |

> **左栏取数（T-ACCESS-055）**：服务目录与映射计数两路请求独立收果（`Promise.allSettled`）——映射全量 list 403（零可见实例，与 service-config/list 同源门禁——实例准入后该降级分支仅并发改权/瞬时故障可观测）时计数降级 0、服务目录独立渲染；服务目录自身失败才走列表加载失败态。旧 `Promise.all` 单路 403 连坐清空左栏形态已退役。
| 服务详情 | `POST /api/access/service-config/detail` | `{serviceCode}` | `ServiceConfigResp` | ✅ |
| 服务保存 | `POST /api/access/service-config/save` | `serviceCode/name/basePath/...` | `ServiceConfigResp` | ✅（Resp 含 updatedAt，§7.7；T-API-004：编辑态 basePath/description/extra 清空走 `basePathClear`/`descriptionClear`/`extraClear`〔公式=原值非 null 且表单清空〕，创建分支携带拒绝——统一协议契约 §2.7） |
| 服务删除 | `POST /api/access/service-config/remove` | `{ids}` | `void` | ✅（T-PERM-027 级联清理落地，§7.2） |
| 服务接口清单 | `POST /api/access/service-config/apis` | `{serviceCode}` | `ItemsResp<ApiMappingResp>` | ✅（T-PERM-027 补资源业务字段，§7.3） |
| 新版完整同步 | `POST /api/access/service-config/sync-v2` | `ServiceConfigSyncV2Req(FULL)` | `ServiceConfigSyncResp` | 业务操作要求落库；来源冲突及无效引用整批回滚 |
| 映射列表（计数） | `POST /api/access/resource-api-mapping/list` | `{resourceId?,serviceCode?}` | `ItemsResp<ApiMappingResp>` | ✅（T-PERM-027 补 SERVICE:VIEW 门禁+服务维裁剪，§7.5；T-ACCESS-055：不带 serviceCode 的全量列表改实例准入——类型级不过时持任一 SERVICE 实例 VIEW 进入+结果按可见服务裁剪） |
| 新增映射 | `POST /api/access/resource-api-mapping/create` | `resourceId/serviceCode/method/path/...` | `ApiMappingResp` | ✅（§6.10.4；资源键 T-PERM-028 联动，§7.6） |
| 更新映射 | `POST /api/access/resource-api-mapping/update` | `resourceId/mappingId/...` | `ApiMappingResp` | ✅（§6.10.4；同上；T-API-004：extra 清空走 `extraClear`〔公式=原 extra 非空且表单清空〕） |
| 移除映射 | `POST /api/access/resource-api-mapping/remove` | `{ids}` | `void` | ✅ |

服务配置不提供鉴权模式选择，统一业务操作准入；接口同步只使用 sync-v2，每条接口须声明业务资源类型与操作。接入前仍须具备逐路由最终鉴权与反向拒绝测试。所有接口由 `src/api/service-interface.ts` 解包统一 `R<T>` 信封；请求体不传 `tenantId`。

## 5. 组件与权限接线

```
views/system/service-interface/
├── index.vue                    # 服务工作区、筛选、对话框与页面级降级
├── components/
│   ├── ServiceForm.vue           # 服务登记/编辑（save）
│   ├── SyncForm.vue              # 固定 FULL 的接口清单校验与提交
│   └── MappingForm.vue           # 手工映射 create/update
└── utils/
    ├── hook.ts                   # useServiceInterface（目录、明细、CRUD、同步）
    ├── perms.ts                  # SERVICE_INTERFACE_PERMS（SSOT）
    ├── types.ts                  # 表单模型、HTTP 方法、JSON/同步清单校验
    └── sync-types.ts             # syncTypes 的结构合法性与三个输入项的回写；分离、合并、识别用 @/utils/extra-system-settings
```

| 权限串 | 服务端门禁 | 前端控制 |
|---|---|---|
| `SERVICE:VIEW` | 服务 list/detail/apis；映射 list（T-ACCESS-055 起全量列表实例准入） | 页面加载；类型级+实例均无权限时显示空态，不触发加载 |
| `SERVICE:MANAGE` | 服务 save/remove | 登记、编辑、删除服务 |
| `SERVICE:SYNC_INTERFACE` | `service-config/sync-v2` 的管理员通道 | FULL 同步入口 |
| `SERVICE:MANAGE_API_MAPPING` | 映射 create/update/remove | 新增、编辑、移除映射 |

`router/modules/system.ts` 的 `meta.auths` 从 `SERVICE_INTERFACE_PERM_LIST` 派生；`mock/login.ts` 反向复用同一 SSOT：admin 与 sec 全权，hr 与 auditor 只读。

## 6. Step 1.5 组件识别

| 候选组件 | 使用场景 | 结论 |
|---|---|---|
| JSON 清单编辑器 | 本页 FULL 同步、后续资源/依赖批量同步 | ⏳ 暂不抽取；待 T-FE-011 确认第二个同形态页面后，由 T-FE-001 立项 |
| 资源实体选择器 | 本页手工映射、T-FE-008 资源管理、T-FE-014 授权 | ⏳ 需先完成 T-FE-008 的资源树契约，当前以 resource ID 输入降级 |
| 服务选择器 | 当前页固定左侧工作区 | ❌ 不抽取；与其他页面的服务选择形态尚未确认一致 |

## 7. API 核对清单（T-PERM-027 已收口，2026-08-29）

Phase 1 不修改后端；以下项目登记到 T-PERM-027 并已随其收口（原文划线保留核对轨迹）。

1. ~~**服务列表缺少分页与筛选**~~（已收口为设计定案，2026-08-29）：`list` 维持 `{}` 全量返回——服务登记数量有界（租户内微服务个数），左栏目录面板无分页 UI、本地过滤已可用，补无人消费的分页参数属死契约面；契约口径见 api-contract §5.4。
2. ~~**服务删除未级联处理映射**~~（已收口，2026-08-29）：`deleteServiceConfigsByIds` 同事务级联软删该服务全部映射（含 MANUAL）+ 该服务 SERVICE_SYNC 自动维护的孤立 API 资源（FULL diff 同清理边界；被其他服务跨服务手工映射引用的资源保留），并 `markServiceCodes` 广播 Gateway 快照失效；Controller 注释与实现一致。ServiceConfigCascadePgIT 真库锁定。
3. ~~**`service-config/apis` 并非资源树**~~（已收口，2026-08-29）：维持扁平 `ApiMappingResp`（页面形态即扁平映射表，无树形诉求），但补齐 `resourceCode/resourceName/resourceTypeCode` 资源业务字段（批量补全，资源已删为 null，前端回退展示 `#实体ID`）；maintainSource 为映射自身来源，资源删除不清空该展示值（T-ACCESS-058）；映射表「资源实体」列升级为「资源」列展示业务编码。
4. ~~**同步模式设计与 DTO 漂移**~~（已收口，2026-08-29）：`ServiceConfigSyncV2Req.syncMode` 校验层 `@Pattern("FULL")` 拒绝其他值（HTTP 400，body `code=90001` 参数校验失败），零调用的 `IncrementalSyncStrategy` 删除；后端与权威契约 §6.3、前端与 mock 三方一致。
5. ~~**映射列表缺少权限校验**~~（已收口，2026-08-29）：`listApiMappings` 补 SERVICE:VIEW 门禁——带 `serviceCode` 按该服务实例校验，不带按类型级校验并对结果做服务维裁剪（`getDeniedResourceCodes` 批量判权，拒绝服务的映射不外泄）；`service-config/apis` 委托同一实现（门禁与补全单点）。
6. ~~**手工映射使用内部资源 ID**~~ **已收口（T-PERM-028，2026-08-29 用户决策实现）**：create/update 仍以 `resourceId` 内部主键提交（api-contract §5.4 定案）；前端登记实体固定从 API 资源树选择，业务准入类型与操作独立选择（T-ACCESS-058），选中取节点内部 id 提交，编辑态只读展示行内资源业务字段（`resourceCode·resourceName`）。
7. ~~**同步状态不可追溯**~~（已收口，2026-08-29）：`ServiceConfigResp` 补 `updatedAt`（列已有，保存与 FULL 同步回写 basePath 时刷新），服务信息条展示「更新于」；`lastSyncedAt` 不设——无现成列且按映射 MAX(updated_at) 聚合推导语义模糊（行更新≠最近一次成功同步），登记不做。

## 8. 验收记录

- [x] 路由、服务库存、服务登记/编辑/删除、接口同步、手工映射和三维筛选均以 mock 数据可交互。
- [x] FULL 同步的清理边界在界面、表单校验和 mock 行为三处保持一致。
- [x] `hasPerms` 按 SERVICE 四类权限做按钮门控与只读降级。
- [x] API 封装、mock 响应与 `R<T>` 信封一致；create/update 映射直接消费单条响应。
- [x] 布局采用左右两栏（左服务列表 + 右接口映射），对齐用户管理页范式与 CSS 设计系统，移除装饰性标题与工作区外壳，保持全站视觉一致。
- [x] 接口映射明细绑定选中服务上下文（T-FE-059，2026-09-23）：切服务取数发起即清空旧服务行、失败不回填；编辑/删除按行 `serviceCode`、新增弹窗按打开时服务快照与提交时选中核对，不一致拒绝且不发货。
- [x] 已完成 `pnpm typecheck`。
