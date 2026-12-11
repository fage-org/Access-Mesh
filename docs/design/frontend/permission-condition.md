---
doc_type: design
title: 权限条件 前端设计
status: adopted
domain: frontend
last_reviewed: 2026-12-11（T-ACCESS-177：§8 核对清单的分页先例指针标注 domain-config 页已随 T-ACCESS-169 退役）
---

# 3.2 权限条件 前端设计

> 任务：T-FE-009（第 2 批末项，mock 驱动）
> 后端契约：api-contract.md §5.6（含 permission-condition 契约要点，T-PERM-029 收口）
> 后端任务：T-PERM-029（permission-condition/*，Phase 2，已收口 2026-08-30）
> 条件模型切换：T-ACCESS-175（CEL 表达式取代 JSON 规则，2026-12-10）；T-ACCESS-176（CEL 双模式编辑器 `ReCelConditionEditor`：基础表单生成规范 CEL、高级模式表达式输入，2026-12-10）

## 布局结构

单表格扁平 CRUD（非树），范式对齐 type-def / system-config：

```
┌─ permission-condition-page（height:100%，layout 加 .main-content margin）─┐
│ ┌─ table-wrap（flex:1）──────────────────────────────────────────────┐ │
│ │ PureTableBar                                                       │ │
│ │   #title: 搜索栏（keyword + enabled 筛选 + 重置，本地过滤）        │ │
│ │   #buttons: 新增条件（CONDITION:CREATE）                           │ │
│ │   pure-table:                                                      │ │
│ │     编码 | 名称 | 启用 | Gateway评估 | 表达式 | 描述 | 创建时间 | 操作│ │
│ └────────────────────────────────────────────────────────────────────┘ │
└────────────────────────────────────────────────────────────────────────┘
```

- 无分页：后端 list 返回全量 ItemsResp，前端本地过滤（keyword + enabled）。
- 表格滚动：`:deep(.el-table__body-wrapper) { max-height: calc(100vh - var(--table-offset)); }`。
- ~~无权占位~~（**2026-08-08 产品确认移除：条件查看全租户开放，无读取门禁，列表始终可读**；本地过滤 keyword + enabled 保留）。

## 字段定义

### ConditionResp（对齐后端 ConditionResp）

| 字段 | 类型 | 说明 |
|---|---|---|
| id | number | 内部主键（授权链路 conditionId 引用；管理端点定位已切业务键 code，T-PERM-029） |
| tenantId | number | 租户 ID |
| code | string | 条件编码（业务键，uk tenant+code，创建后不可改） |
| name | string | 条件名称 |
| expression | string | CEL 条件表达式（规范化文本；T-ACCESS-175 取代 conditionRules 与 source） |
| enabled | boolean | 是否启用 |
| gatewayEvaluable | boolean | 是否可下发 Gateway 评估（T-ACCESS-175：服务端按表达式引用的变量派生，只读） |
| description | string\|null | 条件描述 |
| createdAt | string | 创建时间 |
| updatedAt | string | 更新时间（T-PERM-029 补齐） |

### CEL 表达式口径（T-ACCESS-175 / T-ACCESS-176）

条件是一行 Google CEL 表达式：结果类型须为 bool，最长 4096 字符（按码点计），AST 节点数有上限。保存前由服务端编译并以规范化文本落库，前端不做语法判定。前端基础模式生成的文本与服务端规范化文本同形（两侧测试共同锁定），所以保存后重新打开能原样解析回表单。

- 可用变量：`request.ip`、`request.date`（`YYYY-MM-DD`）、`request.time`（`HH:mm`）、`request.hour`（0–23）、`request.dayOfWeek`（1–7，周一=1）；`subject.userId`、`subject.typeCode`、`subject.externalId`、`subject.attrs`；`resource.typeCode`、`resource.code`、`resource.attrs`。
- 自定义函数：`cidrMatch(ip, cidrList)`，畸形地址一律不通过。
- 标准宏只开放 `has()`，只作用于 `subject.attrs`、`resource.attrs` 的键（如 `has(subject.attrs.level)`）；取不存在的键按条件不通过，要「属性缺失也满足」写成 `!has(resource.attrs.department) || resource.attrs.department != 'finance'`。完整口径见[契约总册 §15.1](../access-service-api-contract.md#contract-section-15-1)。
- `gatewayEvaluable` 由服务端静态分析得出：表达式仅引用 `request.*` 为 true，引用 `subject.*` 或 `resource.*` 为 false。列表「Gateway 评估」列与编辑表单按它显示「可下发 / 实时鉴权」标签——标签表达的是可下发属性：可下发的条件由网关用同一份共享运行时本地求值（T-ACCESS-176），引用主体或资源变量的条件回源在线判定。
- 变量与函数说明的文案是 `@/utils/cel-condition` 的 `CEL_VARIABLE_HINT`，由编辑器高级模式的「变量与函数说明」弹层展示。

### CEL 双模式编辑器（T-ACCESS-176）

共享组件 `ReCelConditionEditor`（`@/components/ReCelConditionEditor`，授权弹窗内联条件区共用），值是 CEL 表达式文本本身：

- **基础模式**：条件项可视化表单——日期范围（`request.date`，含两端）、时间范围（`request.time`，含开始不含结束；开始晚于结束即跨午夜）、星期（`request.dayOfWeek in [...]`，周一=1）、IP 白名单（`cidrMatch(request.ip, [...])`）与黑名单（`!(cidrMatch(...))`）；条件项之间用同一个逻辑连接（全部满足 `&&` / 任一满足 `||`）。生成文本与服务端规范化文本同形，所以保存后重新打开能原样解析回表单；只有落在基础模型内的写法才解析得回来（且或混用、`request.dayOfWeek <= 5` 这类写法留在高级模式），转回表单会改变语义的文本一律不解析。整点写法 `request.hour >= 9 && request.hour < 18` 等价折算成时间范围。互转逻辑在 `@/utils/cel-basic-rules`。
- **高级模式**：表达式输入框（`maxlength` 4096）加「变量与函数说明」弹层；输入防抖 400ms 调 `check-expression`，校验通过后显示服务端派生的可下发属性（可下发 Gateway 评估 / 引用主体或资源变量，回源实时判定）。
- **模式切换与草稿**：按表达式能否解析决定初始模式（空表达式进基础模式）。切到高级模式不改文本，文本没变时切回来基础表单草稿原样恢复；切回基础模式以当前文本为准，解析不了则提示并留在高级模式。
- **值与完整性分离**：基础模式全部条件项填完时更新表达式、全部删空时给出空串；存在未填完的条件项时不覆写宿主已有表达式（避免切换高级模式或授权弹窗切换焦点时丢掉已填项），通过组件暴露的 `isIncomplete()` 在提交前给出明确提示拦截。

编辑器的模式与草稿规则在 `ReCelConditionEditor/src/model.ts`（单测锁定），SFC 只做模板与宿主接线。旧 JSON 规则结构（`{logic, items[]}`）与编辑器 `ReConditionEditor`、`@/utils/condition-rules` 已随 T-ACCESS-176 删除。

### 表单字段（ConditionFormData）

code / name / enabled（开关）/ description（textarea）/ expression（CEL 双模式编辑器，必填、最长 4096）。`gatewayEvaluable` 不再是表单字段：由服务端派生，编辑态按已存值只读展示。

## 交互流程

### 列表

- onMounted -> loadList（**无读取门禁，2026-08-08 产品确认：条件规则非敏感、全租户开放**）-> 本地过滤展示。
- 搜索：keyword（code/name 模糊）+ enabled（启用/停用）实时过滤，重置清空。

### 新增/编辑（弹窗 ConditionForm）

- code：create 可编辑 / edit 只读（业务键）。
- 条件表达式：`ReCelConditionEditor` 双模式编辑器（见上文）。高级模式输入防抖 400ms 调 `check-expression`，不通过时在输入框下方显示服务端 `reason`，校验中显示「表达式校验中…」，通过后显示可下发属性标签（校验状态由本表单的 `useExpressionCheck` 持有并传给编辑器，见 `@/utils/cel-condition-check`）。
- 提交前校验：表单规则（code/name 必填，expression 必填且不超长，另查编辑器 `isIncomplete()` 拦截基础模式未填完的条件项）加表达式校验。防抖未落地、或编辑态未触发过输入时，提交前同步补一次 `check-expression`。端点不可用（网络异常）时不以前端校验阻断，合法性由后端保存校验（20031）兜底。
- 提交：`{code, name, expression, enabled, description}` -> createCondition / updateCondition（不再携带 `gatewayEvaluable`）。

### 删除

- ElMessageBox 确认 -> removeConditions([row.code]) -> loadList（T-PERM-029：按业务键批量，不存在的 code 静默跳过）。

### 表达式列

- 列表列名「表达式」：`summarizeCelExpression(expression)` 折叠空白，超过 40 字符截断加省略号。
- el-popover hover 展开完整表达式（pre 格式）。

## API 依赖

| 接口 | 方法 | 请求 | 响应 | 权限 |
|---|---|---|---|---|
| /api/access/permission-condition/list | POST | `{}`（T-ACCESS-175：列表只含公共条件模板，旧 `includeInline` 退役） | ItemsResp<ConditionResp> | 无读取门禁（产品确认，全租户开放） |
| /api/access/permission-condition/detail | POST | ConditionDetailReq{conditionCode} | ConditionResp | 无读取门禁；查不到 20006（T-PERM-029） |
| /api/access/permission-condition/check-expression | POST | ConditionCheckReq{expression} | ConditionCheckResp{valid, gatewayEvaluable, normalizedExpression, reason} | 已登录租户会话（Gateway `authenticated-only-paths`，免操作准入；T-ACCESS-175） |
| /api/access/permission-condition/create | POST | ConditionCreateReq | ConditionResp | CONDITION:CREATE |
| /api/access/permission-condition/update | POST | ConditionUpdateReq{code,...} | ConditionResp | CONDITION:UPDATE@{code}（T-PERM-048 升实例级；表达式非法 20031） |
| /api/access/permission-condition/remove | POST | ConditionRemoveReq{codes} | Void | CONDITION:DELETE@{code} 实例级全有或全无（T-PERM-048）+ 引用守卫 20059 |

后端实现：ConditionController + ConditionAppServiceImpl。
表达式编译与求值：`perm-common` 共享 CEL 运行时（`CelConditionRuntime`，access-service 引擎与网关共用）；可下发条件由网关本地求值（T-ACCESS-176）。前端基础模式生成的表达式形态由服务端 `CelConditionRuntimeCompileTest` 与前端 `cel-basic-rules.spec.ts` 两侧共同锁定。

> **联调注记（T-FE-020，2026-09-02）**：本页消费 4 端点（list/create/update/remove）经 Gateway 真实链路收口——list 先在册（授权页消费），create/update/remove +3 端点补注册 bootstrap 清单；detail 本页不消费未注册。逐 DTO 比对零漂移。条件读端点无门禁（产品定案），写三档 CONDITION:CREATE/UPDATE/DELETE 固定图原持（T-PERM-030 预置，本任务零新增）。

## 组件结构

- `index.vue` - 页面壳 + PureTableBar + 弹窗调度。
- `components/ConditionForm.vue` - 条件表单（code/name/enabled/description 加 CEL 双模式编辑器 `ReCelConditionEditor` 与实时校验，T-ACCESS-175 / T-ACCESS-176）；`gatewayEvaluable` 只读展示。
- `utils/hook.ts` - 列表加载 + CRUD + 本地过滤。
- `utils/perms.ts` - 权限码 SSOT。
- `utils/types.ts` - 条件表单类型（ConditionFormData，含 expression）。共享常量与摘要函数在 `@/utils/cel-condition`，实时校验 composable 在 `@/utils/cel-condition-check`，基础表单与表达式互转在 `@/utils/cel-basic-rules`。
- `api/permission-condition.ts` - 类型 + API 函数。
- `mock/permission-condition.ts` - **已随 T-FE-020 退役删除**（路由自 T-FE-041 切真实路径起失配；种子数据经 `_shared/permission-condition-store` 保留——授权页 mock 仍消费，其联调任务 T-FE-018 届时一并处置）。

### 可复用组件识别（T-FE-001 池）

- **CEL 条件编辑器**：本页独立 CRUD。T-FE-024 曾为 JSON 规则抽取共享组件 `ReConditionPicker` + `ReConditionEditor`；`ReConditionPicker` 随授权页 v1+v2 重做删除，T-ACCESS-175 起条件页与授权页都改用 CEL 文本框，`ReConditionEditor` 与 `@/utils/condition-rules` 失去页面引用。T-ACCESS-176 以 CEL 双模式编辑器 `ReCelConditionEditor` 取代：旧组件与旧 JSON 规则模型删除，本页表单与授权弹窗内联条件区共用新编辑器。

## 权限接线

### perms.ts SSOT（CONDITION 资源类型，三档独立非 MANAGE）

| 串 | 门控 | 按钮 |
|---|---|---|
| ~~CONDITION:VIEW~~（2026-08-08 产品确认移除：条件查看全租户开放，无读取门禁） | 路由可达（登录即可） | 列表展示 |
| CONDITION:CREATE | openCreate | 新增条件 |
| CONDITION:UPDATE | openEdit | 编辑 |
| CONDITION:DELETE | onDelete | 删除 |

> 路由可达性效应（T-FE-056 起）为真门禁：条件页菜单纯展示全员下发 ⇒ 登录即可达（门禁集合含本页 path；机制见 `design/frontend/login.md` §路由级 UX 门禁）。

> 与 RESOURCE/OPERATION 的 CREATE+MANAGE 两档不同，CONDITION 后端用独立的 CREATE/UPDATE/DELETE 三档（ConditionAppServiceImpl 对齐 `OperationCode.UPDATE`/`DELETE`，非 MANAGE）。

### 角色矩阵（mock/login.ts，2026-08-08 起 VIEW 列移除）

| 角色 | CREATE | UPDATE | DELETE |
|---|---|---|---|
| admin | ✓ | ✓ | ✓ |
| sec | ✓ | ✓ | ✓ |
| hr | - | - | - |
| auditor | - | - | - |

sec 负责条件定义（与 RESOURCE/OPERATION 同源），拥有 CREATE+UPDATE+DELETE；admin 全权；hr/auditor 无写权限（列表读取全租户开放，不再由 VIEW 列控制）。

## §8 核对清单（原登记 T-PERM-029）——已全数收口（T-PERM-029，2026-08-30）

| # | 项 | 原登记改造 | 收口结论 |
|---|---|---|---|
| 1 | detail 用内部主键 id | 切业务键 code | ✅ 已收口：`ConditionDetailReq{conditionCode}` 接线（DTO 早已定义未用），查不到 20006（原 data=null 宽松语义删除，对齐 resource-entity/detail 收紧定案） |
| 2 | update/remove 用内部主键 | 切业务键 code（批量按 code 列表） | ✅ 已收口：update `{code,...}`（定位键不可改）；remove `{codes:[...]}` 批量，不存在的 code 静默跳过（幂等，对齐 resource-entity/remove）；孤儿方法 deleteCondition（单删）无调用方已删除（T-PERM-034 revokePermissions 先例） |
| 3 | list 无分页无筛选 | 补 ConditionListReq（keyword/enabled/pageNum/pageSize） | **设计定案反转：全量不分页**——条件模板数量有界（租户内几十个量级，非流水表），与 T-PERM-026 domain-config（该页已随 T-ACCESS-169 退役）/ T-PERM-027 service-config「量小不分页」双先例一致；keyword/enabled 过滤由前端本地完成（本页已实现），后端零改动 |
| 4 | list/detail 无 VIEW 校验 | ~~补 CONDITION:VIEW~~ | ❌ 2026-08-08 产品确认取消（读取全租户开放），维持无门禁（见上文） |
| 5 | ConditionResp 缺 updatedAt | 补 updatedAt 字段 | ✅ 已收口：Resp/前端类型/mock 均补齐（entity 列本就存在） |
| 6 | api-contract §5.6 缺字段契约 | 补字段表与请求示例 | ✅ 已收口：§5.6 增 permission-condition 契约要点块（业务键/20006/门禁/gatewayEvaluable 联合校验/幂等语义） |

前端已随 T-PERM-029 同步切业务键（api/hook/index/mock + 授权页契约 spec 两用例订正），Phase 3 联调（T-FE-020）无需再动本页接口层。

## §9 条件双轨制收口（T-PERM-048，2026-09-11）

> **已被 T-ACCESS-175 取代（2026-12-10）**：条件改为单轨——`permission_condition` 只存公共条件模板，授权页内联条件是授权行上的 CEL 表达式（[契约总册 §15.1](../access-service-api-contract.md#contract-section-15-1)）。下文双轨制口径只作历史记录：list 不再有 `includeInline`，`ConditionResp` 没有 `source` 字段，20060 `CONDITION_INLINE_NOT_MANAGEABLE` 已退役（码值不复用）。20059 引用守卫、实例级写门禁与描述清空语义不变。

本页为**管理页条件轨**（source=MANAGED）唯一管理面，双轨制定案（五项见 [历史定案原文](../../archive/2026-09-26/decision-registry-before.md) 同日行）落地口径：

- **数据面零改动**：list 缺省只回 MANAGED（后端过滤），本页搜索/列表/CRUD 全链路无需感知 INLINE——内联条件在本页查不到也不能管理（产品构想原文收口）。
- **门禁变化（后端）**：update/remove 升实例级 CONDITION:UPDATE/DELETE@{code}（scope_all 存量授权零破坏）；删除加引用守卫 20059（被授权引用不可删，message 带冲突 code 清单）；ConditionResp 新增 source 字段（本页恒 MANAGED，不展示列）。
- **错误透传**：20059/20060 后端 message 为中文完整文案，本页 catch 直接 `e.message` 弹错（无额外映射层，既有模式）。

编辑描述沿契约 §2.7：弹窗保留原值；原 description 非 null 且输入清空时发送 `descriptionClear=true`，不同时发送新值；新建空描述不发送 Clear。后端保存与重新查询均返回真实 NULL（T-API-006）。
