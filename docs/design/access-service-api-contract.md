---
doc_type: design
title: access-service API 契约总册
status: adopted
domain: cross-service
supersedes:
  - docs/design/permission-center/api-contract.md
  - docs/design/services/admin-service-api-contract.md
last_reviewed: 2026-12-15（T-ACCESS-183：§6.1.6 补授权码按登录会话绑定的代次盖章、ID 令牌撤销、userinfo 到期即拒、发现文档范围列全、限流主体长度上限与授权记录表的 hash 索引，§16.2 补到期拒绝原因；新增 §6.1.6 标准 OAuth2/OIDC 协议端点 `/oauth2/{tenantCode}/**`——端点清单、入口判定、客户端认证（机密客户端刷新必须带密钥、公开客户端凭 client_id + refresh_token、撤销凭 client_id + token）、授权请求校验、同意记忆、授权码重放与被别的客户端兑换时作废、令牌声明、刷新轮换与链绝对期限、撤销/自省/userinfo 语义、限流与错误形态；§6.1.3 注明「刷新不要求客户端认证」的偏差只属于手写端点；§6.3 增授权类型写校验；§16.2 增协议面日志标记）；此前 2026-12-14（T-ACCESS-182：§6 登录校验顺序改为先判锁再验密，登记认证入口防爆破限流——超限 HTTP 429 + 10912 + Retry-After、限流器无法判定 HTTP 503；§6.4 / §6.5 入口说明补限流与校验顺序；§16.2 增限流拒绝与故障日志标记；§20.3 索引补 10912；§26.1 / §26.3 平台入口限流与判锁口径）；此前 2026-12-14（T-ACCESS-181：§25 章定位补两层协议与路径模式；§25.2 准入快照协议拆为两层——`interface-admission-routes` 与 `interface-admission-candidates` 取代 `interface-admission-snapshot`，合并快照 DTO 删除，schemaVersion 提版至 4 且只认 4、不留兼容期整批切换；§25.1 与 §12.2 映射路径模式限定为精确路径或前缀加 /**，其余写法（含只改为停用的行）保存入口 20071 拒绝；§25.2 本地判定序补两层 tenantId 回显校验；§24.1 凭证白名单与 §18.4 同步；§25.4 两层失效面、§25.5 共享路由表匹配、§25.6 词表与快照容量的计量口径；§24.1 白名单匹配按共享 normalizedPath 的两侧同口径）；此前 2026-12-11（T-ACCESS-177：类型所有权声明与条件实例投影的旧口径清理——`extra.managedMode` 改结构化列、去 source=MANAGED 限定；§12.1 前端位掩码过渡句改终态；§1.2 管理配置 API 的资源列举、§15.2 分页定先例与 §18.5/§18.6 去掉域配置与菜单资源投影口径——主操作与范围操作之间没有名称映射，范围格按类型×操作匹配；§5 与 §19.1/§21.2 的类型所有权声明登记结构化列；§19.1、§19.4、§19.5 的本地投影写入方去掉菜单资源投影口径）；此前 2026-12-10（T-ACCESS-179：§15.1 写明规范化文本与原表达式的等价判定——同运算符的冗余分组与平铺写法是同一个条件）；此前 2026-12-10（T-ACCESS-176：§25 准入快照协议提版至 schemaVersion=3——候选带显式条件身份 conditionKind / conditionExpression、去 conditionRules，顶层单源携带 conditionTimeZone；网关按 conditionKind 分流，可下发条件用共享 CEL 运行时本地求值、其余回源，旧版快照 1、2 兼容接收；§25.8 验收分配补 176）；此前 2026-12-10（T-ACCESS-175：条件切 CEL——§15.1 条件模板改 expression、去客户端 gatewayEvaluable 与 INLINE 双轨制、新增 check-expression 表达式实时校验端点；§11.4 内联条件随授权行（三列、无孤儿回收）与 20031；§11.4.1 ConditionRef 改 INLINE 哈希身份（PREVIEW_INLINE 与负数合成 ID 退役）；§12.3.1 explain 目标新增 inlineConditionHash；§15.2 PERM_MUTEX 资源类型作用域与互斥规则即时失效；§25.2/§25.3 快照过渡期形态（带条件候选一律 gatewayEvaluable=false、部署顺序先网关后服务）；§20.3 索引 20060 退役）；此前 2026-12-09（T-ACCESS-174：§11.4.1 预览请求解耦为 GrantPlanPreviewRequest（无版本字段）+ 分档门禁（空 plan 放行 ROLE:VIEW）+ 生效集合段（effective/effectiveTotal/effectiveTruncated），§11.1 端点清单同步）；此前 2026-12-09（T-ACCESS-173：§15 运行时共同判定语义的消费点、§16.2 冲突证据输出点、§25.2 响应来源与 §25.3/§25.4 准入候选及读取来源表述改共享内核与执行器口径）；此前 2026-12-08（T-ACCESS-172：操作模型去位掩码——§11 授权条目以 operationPermissionId 取代 grantedBits，§12.1 操作定义模型/蕴含边增删查接口/操作删除全引用守卫/传递覆盖语义，§12.3 编译边与依赖响应改操作 ID，§19.10 声明落库形态，§25.4 准入目录核查收窄，§20.3 索引 20069 更名 OPERATION_REFERENCED 并新增 20083/20084）；此前 2026-12-08（T-ACCESS-171：外部角色同步删除接入统一投影清理与 DELETE 有子拒绝、类型删除共持 RESOURCE_ENTITY 锁、资源删除波及集与同步通道守卫边界；§12.1/§13/§19 导言/§19.4 同步）；此前 2026-12-07（T-ACCESS-171：统一资源删除入口软删被删资源的 API 映射行并递增准入快照配置代次、`service-config/remove` 不清理 `sync_metadata`；§12.1/§25.2 同步）；此前 2026-12-07（T-ACCESS-171：20075 墓碑孪生判定带操作维度）；此前 2026-12-07（T-ACCESS-171：外部主体同步删除接入统一投影清理；§19.4 同步）；此前 2026-12-07（T-ACCESS-171：统一资源删除入口——各通道删除同一资源得到同一业务结果、服务删除清理依赖发布足迹；§12.1/§12.2/§19.1/§19.8 同步）；此前 2026-12-07（T-ACCESS-171：授权版本乐观并发控制——list 与 apply-grant-plan 响应携带 grantVersion、请求必填 expectedGrantVersion、新增 20082 GRANT_VERSION_CONFLICT；§11.1/§11.2/§11.4/§11.4.1/§22.1 同步）；此前 2026-12-07（T-ACCESS-170：abstract-user/remove 同事务回收目标侧授权；菜单去投影与写接口门禁改类型级、成员关系 tree_config_id/single_assoc/主组织口径、GROUP_ROLE 退役与 PERSONAL 创建冻结、用户停用删除吊销会话）；此前 2026-12-07（T-ACCESS-169：类型强约束列、resource_type_relation、biz_domain_resource_type 与去物理外键，含停用来源非所有权更新放行、biz-domain update 成对校验与 type extraClear 允许清空定案）；此前 2026-12-06（T-ACCESS-167：原生会话凭据代次契约、门禁回源内部端点 §26.4 与访问状态语义）；此前 2026-12-06（T-ACCESS-165：字典/公告/文件/定时任务四族契约随能力移除，事实链路类型与操作码清单同步）；此前 2026-12-06（T-ACCESS-164 评审订正：OAUTH2_FAILED 补门禁拒绝触发与原因文本单行化口径）；此前 2026-12-05
---

# access-service API 契约总册

<a id="contract-navigation"></a>
## 使用者导航

数值错误码从 [索引](#error-code-index) 定位；角色/组织页面动作与有效权限码聚合见 [组织与用户权限契约](org-user-permission-contract.md#permission-code-contract)。字段同步覆盖见 [DTO 对账](dto-field-coverage.md)。

原未成册的 auth 登录族与四个零散入口的读取位置如下。本表只提供导航，完整形状补册仍按 Q-062 延后（原第五族 login-log 已随租户旧审计移除，T-ACCESS-164；原 dict / notice / job 三族已随非 IAM 平台杂项剥离移除，T-ACCESS-165，见 [§17.3](#contract-section-17-3)）。

**补册启动边界（2026-10-17 用户确认 J1）**：继续暂缓 Q-062 的完整接口形状补册，保留“接口稳定后再补”的条件。现有正式契约及已实施功能的局部字段/错误码说明继续同步维护。登录日志、审计导出与审计保留清理任务（部署方管理任务）的契约已随 T-ACCESS-164 整体移除（[重构方案 §11.1](iam-architecture-refactoring-design.md#s11-1-audit-boundary)），字典、通知公告、文件与定时任务四族的契约已随 T-ACCESS-165 整体移除（[重构方案 §11.3](iam-architecture-refactoring-design.md#s11-3-platform-trim)），不代表剩余缺口已解决。

| 入口 | 读哪里 |
|---|---|
| auth 登录族（captcha/login/logout/userinfo/user-menu） | [§6.4](#contract-section-6-4)、[AdminAuthController](../../access-service/src/main/java/cn/ac/fage/accessmesh/access/auth/controller/AdminAuthController.java)、[auth DTO](../../access-service/src/main/java/cn/ac/fage/accessmesh/access/auth/dto) |
| user/detail、user/user-menus | [AdminUserController](../../access-service/src/main/java/cn/ac/fage/accessmesh/access/user/controller/AdminUserController.java)、[user DTO](../../access-service/src/main/java/cn/ac/fage/accessmesh/access/user/dto) |
| org/detail | [OrgController](../../access-service/src/main/java/cn/ac/fage/accessmesh/access/org/controller/OrgController.java)、[org DTO](../../access-service/src/main/java/cn/ac/fage/accessmesh/access/org/dto) |
| role/my-info | [AdminRoleController](../../access-service/src/main/java/cn/ac/fage/accessmesh/access/role/controller/AdminRoleController.java)、[角色查询](../../access-service/src/main/java/cn/ac/fage/accessmesh/access/role/service/UserRoleQueryAppService.java) |



> 本总册由 T-ACCESS-040（2026-09-13）将两份契约深合一而来：**管理面家族（裸路径族）**（原《Admin Service 对前端 API 契约》，T-ACCESS-040 原称「管理域家族」，控制器裸路径 `/user`、`/org` 等，前端经网关 `/admin/api/**` 访问）与 **perm 家族**（原《Permission Center 外部 API 契约》，`/api/access/**` 命名空间）同册分列，按能力分章（第 6~18 章 = auth/user/org/menu/role/grant/resource/type/domain/rule/audit/platform + engine 引擎子系统，第 19 章 sync 同步通道）。两 URL 风格并存曾登记 docs/pending-problems.md Q-001——已于 T-ACCESS-042（2026-09-15）统一为单命名空间 `/api/access/**`（本行前半保留合并来源的历史描述，裸路径/`/admin`、`/perm` 网关前缀均为退役形态）。章节锚点映射与合并源对照见文末「附录 C 合并源对照」。
>
> **归并定位（T-ACCESS-012，2026-08-22；T-ACCESS-041 更新，2026-09-14）**：原独立服务 `permission-center` 与 `admin-service` 已归并为 access-service，两服务的「permission 域 / admin 域」称谓又已随能力包融合（T-ACCESS-033）退役——文中「admin / admin 域」按**管理面**理解（管理能力包，T-ACCESS-042 起随单命名空间以 `/api/access/**` 对外——原裸路径族经 Gateway `/admin/api/**` 的形态已退役）、「permission-center / permission 域」按**权限面**理解（引擎子系统 + 权限事实能力包，`/api/access/**`）；不再存在跨服务同步链路。access-service 内部包结构已随 T-ACCESS-033 重构为能力包（本文提及的旧包名按能力包口径理解，`access.application` 写编排已解散入 user/org/menu 能力）。
>
> **全局注记（2026-06-20 审计 S-001 + T-PERM-018 收尾）**：`permissionVersion` 字段已随 T-PERM-018（缓存下沉）从所有响应体移除——令牌「唯一真正作用是 INTERFACE_SNAPSHOT 缓存 key」已核实，permission-center 侧该 L2 缓存已删，令牌随之失效，连带 304/notModified 死代码一并清除。历史段落保留的字段描述仅作演进记录，以代码为准。
>
> **scopeMode 协议定义（2026-06-27 T-PERM-011，T-PERM-013 落地完成）**：对外协议字段统一使用 `scopeMode`，不再暴露旧 boolean 范围字段。`auth/query-scopes.scopeGroups[]` 使用四态 `DENIED / INSTANCE / ALL / EMPTY`；授权请求、授权配置响应、接口快照项和 `query-resources` 等权限事实列表项只使用 `INSTANCE / ALL`。授权请求侧 `INSTANCE` 表示具体实例范围且必须传 `resourceCode/codeType`，`ALL` 表示资源类型 + 操作下全量范围且不传 `resourceCode/codeType`。授权写入口（apply-grant-plan 的 `key.scopeMode`）DTO 类型与查询侧共享四态枚举，但写入口仅接受 `INSTANCE/ALL`——`DENIED/EMPTY` 提交按参数校验拒绝（20027 `VALIDATION_FAILED`，`ScopeModeSupport.validateGrantScopeMode` 值域校验）。数据库内部仍保留 `role_resource_permission.scope_all` 作为存储字段，由服务端完成协议层映射（`ScopeModeSupport`）。旧 `scopeAll` boolean 字段不再出现在任何外部响应中。
>
> **关联文档（迁移自原 admin 册头部）**：`project-rules.md`（强约束：报文/接口/异常/错误码段）、`engine/` 三档与本文档（原 permission-center 设计内档，T-ACCESS-040 迁位）、`default-org-tree-user-lifecycle.md`（默认组织树身份目录边界）、`org-user-permission-contract.md` v1.4（页面门禁与岗位=特殊组织决策；实书 v1.4 定稿，v1.2 为历史引用残留——2026-10-06 逐任务评审修正）、`access-service/src/main/resources/db/migration/V1__init_schema.sql`（字段事实，唯一权威 DDL 编辑源；`schema/access-service.sql` 仅为索引）、`../archive/2026-08-22/admin-service.md`（原 admin-service 服务设计，已 superseded）。
>
> **覆盖面说明（T-ACCESS-040 登记）**：本册承载原两册的全部成册契约。access-service 另有四组管理面端点族未在原两册成册（`/api/access/auth` 登录族、`/api/access/dict/*`、`/api/access/notice/*`、`/api/access/job/*`），其中 dict / notice / job 三族已随非 IAM 平台杂项剥离移除（T-ACCESS-165，退役登记见 §17.3），仅登录族维持以代码与 HttpApiPathSnapshotTest 为准（§6.4），读取入口见册首导航；原第五族 `/api/access/login-log/page` 已随租户旧审计移除（T-ACCESS-164）。第六组 `/config/*` 已随 T-ACCESS-037 退役（2026-09-13，僵尸端点删除，见 §17.3 注记）。另有四个零散端点未单独成册（`/api/access/user/detail`、`/api/access/user/user-menus`、`/api/access/org/detail`、`/api/access/role/my-info`——仅存在于门禁表或快照，T-ACCESS-040 评审登记）

> **自动授权交付边界**：资源 sync/full-sync 与可选 manifest 独立提供（§19）。管理依赖写入口、autoGrant 字段及 20048 已退役；071 的编译与资源发布组件已实现，其余生命周期/SDK 及 072～073 的物化、解释以任务卡为准，不能把已编译依赖等同于已交付自动授权。设计见[简化方案](dependency-auto-grant.md)。

<a id="contract-section-1"></a>
## 1. 设计目标与接口分层
<a id="contract-section-1-1"></a>
### 1.1 设计目标（perm 家族）

- **统一命名空间**：所有稳定对外接口统一使用 `/api/access/{resource}/{action}`。
- **保持通用性**：运行时和外部接入接口使用稳定业务键，避免外部系统必须感知权限中心内部主键。
- **保持强约束**：所有接口 `POST + application/json`，禁止 URL Path 参数和 Query 参数。
- **保留扩展空间**：响应 `data` 必须是对象，列表也用 `{ "items": [...] }` 包装。
- **安全多租户**：租户、操作者、调用来源优先来自 Header/Token/SecurityContext，不信任请求体里的同名字段。
- **SDK 友好**：DTO 进入独立 `permission-center-api` 或 `perm-common` 契约模块，不复用服务端内部 `Req/Resp`。
- **多形态接入**：对外交付目标分为 Spring Boot starter、普通 Java client SDK 和其他语言 HTTP 接入文档三层，稳定 API 契约必须同时服务这三类调用方。

<a id="contract-section-1-2"></a>
### 1.2 接口分层（perm 家族）

外部查询与权限视图不开放引擎 TRACE，也不透传请求中的 trace；生产适配固定关闭该诊断输出。内部测试可显式启用 TRACE；未来新增真实诊断入口须先明确身份来源和诊断授权（T-PERM-102，2026-10-04 确认；引擎实现 §3.5）。

| 分层                    | 路径前缀                     | 调用方                              | 特点                                 |
| ----------------------- | ---------------------------- | ----------------------------------- | ------------------------------------ |
| 管理配置 API            | `/api/access/*`                | 管理端、access-service 管理面、接入系统后台 | 资源、角色、授权、条件、业务域、日志 |
| 运行时鉴权/权限查询 API | `/api/access/auth/*`           | Gateway、业务服务 SDK               | 高 QPS、可缓存、强稳定               |
| 服务接入 API            | `/api/access/service-config/*` | 接入服务、SDK Starter、管理端       | 服务注册、接口同步、接口资源树       |

> 不再定义 `/internal/perm/*` 主契约；本项目未上线，后续实现直接以 `/api/access/*` 为准。


> **管理面家族路径分层（T-ACCESS-042 单命名空间更新）**：管理面家族控制器统一挂载 `/api/access/<资源>`（如 `/api/access/user`、`/api/access/org`、`/api/access/auth`、`/api/access/oauth2/client`；原裸资源根映射退役），外部路径=服务路径——Gateway 以 `Path=/api/access/**` 单路由转发、无 StripPrefix；本册各能力章内两家族端点分节列出（管理面/权限面为文档组织口径，非 URL 前缀差异）。

<a id="contract-section-2"></a>
## 2. 通用协议

DTO 字段同步的已锁集合与未锁边界见 [DTO 字段对账覆盖](dto-field-coverage.md)。RolePermissionItemResp（15 字段）及列表信封由 perm-common 单源提供给服务端与 SDK；前端模型和文档字段表经 CI 比较。
<a id="contract-section-2-1"></a>
### 2.1 Header

| Header           | 必填          | 说明                                                              |
| ---------------- | ------------- | ----------------------------------------------------------------- |
| `Authorization`  | 管理 API 必填 | `Bearer <token>`                                                  |
| `X-Tenant-Id`    | 必填          | 当前租户 ID，由 Gateway 或可信服务注入；请求体不再保留 `tenantId` |
| `X-Request-Id`   | 可选          | 未传时由 Gateway 生成（access-service 直连由拦截器兜底生成 UUID）；全链路单 ID，兼作链路追踪 ID——响应 `traceId`/日志 MDC `traceId` 为同一值（T-PERM-021 F1.d 定案） |
| `X-Service-Code` | 内部/SDK 必填 | 调用方服务编码，用于内部来源校验                                  |
| `X-Api-Version`  | 可选          | 契约版本，默认 `2026-04-26`                                       |

可信边界：

- 外部客户端传入的 `X-Tenant-Id/X-User-Id/X-Service-Code` 必须由 Gateway 清洗，不允许原样透传。
- Gateway 从 Token claim 解析租户和主体后重新注入标准 Header。
- 服务间调用由调用方凭证绑定可信服务身份（`SyncAuthVerifier` 从上下文比对）；access-service 需校验服务身份与 Header 一致性。

<a id="contract-section-2-2"></a>
### 2.2 统一响应

```json
{
  "code": 200,
  "message": "success",
  "data": {},
  "requestId": "uuid",
  "traceId": "trace-id"
}
```

失败时 `data=null`，错误码使用 permission-center 段 `20001-29999`。

<a id="contract-section-2-3"></a>
### 2.3 分页结构

请求：

```json
{
  "pageNum": 1,
  "pageSize": 20,
  "sort": "createdAt,desc"
}
```

响应：

```json
{
  "items": [],
  "total": 0,
  "pageNum": 1,
  "pageSize": 20,
  "hasNext": false
}
```

报表示例 `/api/example/report/list` 同步使用 pageNum/pageSize 与公共 PageResp（破坏性变更：旧 page/size 参数与响应字段退役，无别名兼容）。

所有分页端点最大 `pageSize=200`，超限返回 HTTP 400，禁止静默截断。显式 `pageSize`/`pageNum` 小于等于 0 同样返回 HTTP 400（2026-10-06 拍板：分页下界统一——省略字段（null）才走缺省 20/1，显式非法值拒绝而非静默归一，消除 PageUtil 族与 @Min(1) 族两套语义）。完整枚举按下面的循环读取；不能以某一页少于 200 条之外的猜测代替 `hasNext`。full-sync 的完整 items 不适用分页限制，也不能拆页提交。

```typescript
const items = [];
for (let pageNum = 1; ; pageNum++) {
  const { data } = await list({ pageNum, pageSize: 200 });
  items.push(...data.items);
  if (!data.hasNext) break;
}
```

JSON 字符串字段（type extra、service/mapping/role/resource extra 等）在保存前必须是完整单根 JSON，UTF-8 长度不超过 64 KiB；尾随第二根值与超限统一 HTTP 200 + `code=20044`。从数据库读回的 JSON 字段只做语法校验，不套用外部字段长度限制。

<a id="contract-section-2-4"></a>
### 2.4 标准标识字段

对象引用要解决的问题是：同一个权限对象在不同系统里可能有多套标识。例如用户在业务系统里是 `externalId`，资源在权限中心里有内部 `id`，操作又常用 `code` 表示。若每个字段都包装成 `{id, code, externalId, type}`，灵活性很高，但请求体复杂，且容易出现多字段指向不同对象的问题。

本契约取消通用 `Ref` 对象，改为按对象类型使用固定扁平字段。每个接口只使用一套明确定位方式。

| 对象      | 标准入参字段                                                    | 说明                                                                     |
| --------- | --------------------------------------------------------------- | ------------------------------------------------------------------------ |
| 租户      | `X-Tenant-Id`                                                   | 只放 Header，不放 Body                                                   |
| 用户/主体 | `subjectTypeCode` + `subjectExternalId`                         | `subjectTypeCode` 对应 `type_definition(type_key='user_type').type_code` |
| 角色      | `domainCode` + `roleTypeCode` + `roleExternalId`                | 对外接口使用外部角色标识；可被外部调用分配/授权的角色必须有 `externalId` |
| 业务域    | `domainCode`                                                    | 可空；为空表示全局域                                                     |

> **跨字段校验（assign/revoke，2026-06-15 M2 落地）**：`domainCode` 可空仅对**功能角色**（BASIC_ROLE / PERSONAL）成立——为空表示全局域。对 `roleTypeCode ∈ {ORG, POSITION}` 的组织/岗位角色，`domainCode` **必填**（标识所属业务域）。服务端 `UserManageAppServiceImpl.assignRole/assignRolesBatch/revokeRolesBatch` 通过 Feature flag `permission.assign.strict-domain-check`（默认 `true`）强制：`strict-domain-check=true` 时违反上述约束抛 `BizException`；`false` 时仅兜底为空串放行（上线灰度用；该兜底仅对服务层直调路径有意义——HTTP 面 `domainCode` 空串自 T-PERM-104 起在 Bean Validation 层 400）。「为空」= 显式 `null`——空串自 T-PERM-104 起在 Bean Validation 层 400 拒绝（标识码格式锁与空串语义见 §10.4）。

| 资源      | `domainCode` + `resourceTypeCode` + `resourceCode` + `codeType` | `codeType` 默认 `default`                                                |
| 操作      | `operationCode`                                                 | 在 `resourceTypeCode` 范围内解析（操作定义按类型隔离，全局操作已退役）；入参大写（@Pattern，见下方 T-PERM-066 注记） |
| 条件      | `conditionCode`                                                 | 可空                                                                     |
| 明细记录  | `id` 或 `ids`                                                   | 仅用于更新/删除权限关系、日志详情等权限中心已返回的记录                  |

原则：

- 运行时鉴权接口不要求调用方传内部 `id`。
- 管理端列表、创建、详情响应可以返回内部 `id`，用于后续 `update/remove`。
- 同一接口不同时接受 `id/code/externalId` 多套定位方式，避免歧义。
- 所有请求体禁止出现 `tenantId`；服务端统一从 `X-Tenant-Id` 和安全上下文读取租户。
- 对外 API 使用稳定字符串 `typeCode`；数据库实体继续保存 `type_value INT`，由服务端通过缓存解析，避免外部系统依赖内部数字枚举。
- **实例授权业务编码语义（T-ACCESS-016 定稿）**：`resource_entity(USER).code = subjectId`（主体 ID 字符串化）、`resource_entity(ROLE).code = roleId`（`abstract_role.id` 字符串化）；业务对象门禁与跨服务 SDK 统一使用业务 `resourceCode`，不得使用 `resource_entity.id`——权限面内部及直接管理资源实体的后台接口（资源树、API 映射、资源依赖、权限树等）允许继续使用，现有 `ApiMappingResp`/`ResourceDependencyResp` 等契约不因此重构（原 `ResourcePermissionTreeResp` 已随 T-PERM-059 删除，2026-09-10）。引擎内部 Java API 契约见 engine/implementation.md §3.1（`hasPermissionByCode`/`getDeniedResourceCodes` 对外，`getDeniedEntityIds`/`hasPermissionByEntityId` 仅引擎内部或已完成解析的调用方）。
- `type_value` 在同一 `tenant_id + type_key` 内全局唯一，不随 `domainCode/biz_domain_id` 重复；`type_code` 仍可按业务域和全局分别定义。
- `domainCode` 用于**管理查询的域过滤与同步命名空间**：管理查询经 `DomainClassifyService.preloadCoveredTypeCodes` 按 **ALL / GLOBAL_PLUS** 两种模式一次预载覆盖集（由 `biz_domain.classification_declared` + `biz_domain_resource_type` 逻辑关系表驱动，原 `domain_config(CLASSIFY)`、`DOMAIN_ONLY` 与零调用的 `matchesTypeCode`/`getClassifiedTypeCodes` 已随 T-ACCESS-169 移除）；多域重叠反查（`findDomainIdsByTypeCodes`）按 `biz_domain.id ASC` 确定性排序，类型码全大写标准化；**查询管线不做按域的对象过滤，仅按域分类过滤资源类型**（`queryResources`/`queryScopes` 经 `DomainClassifyService(GLOBAL_PLUS)` 分类过滤，非按 domainCode 定位对象）；角色/资源实体不内嵌域列，`domainCode` 不参与角色/资源定位（仅域存在性校验，见 §11.2/§10.4）。**不存在"传域查域+全局，不传只查全局"的旧命名空间语义**。
- Gateway 必须清洗外部伪造的 `X-Tenant-Id/X-User-Id/X-Service-Code`，再基于 Token 或可信服务身份重新注入；permission-center 不信任客户端原始 Header。

<a id="contract-section-2-5"></a>
### 2.5 入参约束集中注记（批量上限与 Req 单源 T-PERM-065 / 码值大写 T-PERM-066）

**operationCode/resourceTypeCode 族入参大写（T-PERM-066，2026-09-14 定案 raw 严格化）**：operationCode 族字段（`operationCode`/`operationCodes`/`parentOperationCodes`/`sourceOperationCodes`/`requiredOperationCodes`/`scopeOperationCodes` 等）与同链路的 `resourceTypeCode` 族字段（含 `resourceTypeCodes`/`scopeResourceTypeCodes` 复数形）统一 `@Pattern("^[A-Z][A-Z0-9_]*$")`——小写/混合大小写/含首尾空格一律 **400（90001，Bean Validation 层）**，不进解析链路。覆盖：`auth/check`、`auth/batch-check`（含 item 与请求级 parent 链）、`auth/query-scopes`（parent/scope 四列表）、`auth/query-resources`、`user-effective-permission-codes`、`role-resource-permission/apply-grant-plan`（`recordKey` 主键与 `children` 嵌套级联）、`integration/permission-manifest/full-sync`（source/target 类型码及源/目标操作码列表）、`operation-permission` create/update/detail/remove（`code`）、`type-definition` create（`typeCode`，可选——null 与空串放行走留空生成分支（`^$` 显式放行，grok 外评 P2 处置），非空值须大写）。**定义侧同款锁死**：小写操作码/类型码定义自本批不可再建（未部署零存量迁移；服务端自动生成的 typeCode 恒大写）。授权域旧 `toUpperCase/trim` 归一已随本批退役——两域统一 raw 裸拼，小写不再存在「授权面（apply-grant-plan 经归一）静默成功、查询面 20005 fail-closed 拒绝」的双语义。守卫：`OperationCodeCaseValidationTest` 行为锁（旧实现无注解必红）+ `PermCommonReqContractTest` 注解签名快照。边界（不锁面）：`roleTypeCode`/`subjectTypeCode`/`domainCode` 的 **user-role 三写入口**（assign/revoke 条目与 batch-assign 请求级字段）已随 T-PERM-104 加同款 `@Pattern`（见 §10.4 标识码格式锁），**其余面**与 `typeKey` 不在本锁范围（两域一致 raw，值域口径另议）；**仅含 `resourceTypeCode` 的纯查询/资源实体 CRUD 面不加锁**（`operation-permission/list`、`resource-entity` list/tree/detail/create/update/key 族、`resource-dependency/check` 等——两域一致 raw，非授权/查询不对称面）。`/api/access/org/tree` 的 `operationCode`（VIEW/CREATE 白名单 10008）维持既有严格口径。SDK 消费方（perm-common 单源）随注解同批生效——客户端启用 bean validation 时构造期即拒绝。

**批量上限 1000（SDK 公开契约，2026-09-12 登记）**：进入权限引擎批量入口的列表型字段一律 `@Size(max = 1000)`（超限 400，Bean Validation 层拒绝，不进引擎）。覆盖：`user-role/assign` 的 `items`、`user-role/revoke` 的 `items`、`resource-entity/batch-create` 的 `items`（**仅封规模**——嵌套项不级联校验，畸形项走服务端宽容收集逐条跳过、部分成功语义为有意设计，2026-09-12 用户拍板维持）、perm 家族 `IdsReq.ids` 批量端点族（abstract-role/remove、abstract-user/remove、biz-domain/remove、conflict-rule/remove、resource-api-mapping/remove、service-config/remove、type-definition/remove；原 domain-config/remove 已随 T-ACCESS-169 退役）、`auth/batch-check` 的 `items`、`AuthCheckReq/BatchAuthCheckReq` 的 `parentOperationCodes`。SDK 消费方（perm-common）与服务端同限值（`BatchEntrySizeValidationTest` 行为锁 + `PermCommonReqContractTest` 注解签名快照双守卫）。管理面家族中不进引擎闭包的批删端点**不设此限**（2026-09-12 用户拍板不换绑；原举例 `/api/access/dict/type/delete` 已随 T-ACCESS-165 移除）。`integration/permission-manifest/full-sync` 的 `dependencies`/`requires` 清单同**不设此限**（2026-09-21 拍板豁免登记：发布通道天然大批量、非引擎批量入口——清单完整性是协议语义〔含完整空清单〕，规模由源侧快照完整性与部署侧报文限制约束，4,370 目标项清单为已验证设计预期；与资源 full-sync `items` 同族）。

**Req 单源（DTO 双轨收敛）**：原 access-service `permission/dto/req` 与 perm-common `dto/req` 双轨维护的同名 Req 已收敛——服务端 Controller/AppService 与 SDK 消费方统一消费 perm-common 类型（`AuthCheckReq`、`BatchAuthCheckReq`、~~`CheckInterfaceReq`~~（已随 T-ACCESS-062 legacy 协议退役删除）、`IdReq`、`IdsReq`、`OperationListReq`、`ResourceBatchCreateReq`、`ResourceCreateReq`、`ResourceKeyReq`、`ResourceKeysReq`、`ResourceUpdateReq`、`RoleCreateReq`、`RoleDetailReq`、`RoleListReq`、`UserAssignRoleReq`、`UserRoleBatchRevokeReq`、`UserRoleListReq`），access-service 侧副本删除。T-PERM-122 起 SDK 只承载凭证通道方法（[服务认证 §3.6](service-authentication.md#sdk-client-scope)），本清单中仍经 `PermissionFeignClient` 消费的只有 `AuthCheckReq`、`BatchAuthCheckReq`，其余为服务端 Controller/AppService 使用的管理面请求类型，留在 perm-common。SDK 侧 T-PERM-028 同批漏改三处同步修复为服务端业务键定稿形态：`ResourceUpdateReq`（update，原 id 定位）、`PermissionFeignClient.getRole`（原 `IdReq`→`RoleDetailReq`）、`deleteResources`（原 `IdsReq`→`ResourceKeysReq`）——原形态发至服务端均必 400，三处所在的 SDK 方法声明已随 T-PERM-122 移除；`UserAssignRoleReq.items`/`UserRoleBatchRevokeReq.items`/`IdsReq.ids`/`ResourceBatchCreateReq.items` 补齐 `@Size(max=1000)`（原 SDK 契约缺失，外部服务按 SDK 构造超限请求会被服务端拒——现在 DTO 侧同限值，构造期即感知）。`UserAssignRoleReq`/`UserRoleBatchRevokeReq`/`ResourceBatchCreateReq` 的 `items` 另带元素级 `@NotNull`（null 元素 400，不级联嵌套字段——不触碰 batch-create 宽容收集拍板语义）。管理面家族同名 `IdsReq`/`UserRoleListReq`（后者与 perm-common 同名异义：`userId` 内部 ID 查询）保持独立，不参与单源。check 族响应 DTO 仍双副本（`CheckFamilyWireShapeTest` 同形守卫），Resp 面收敛未盘点、另定。

<a id="contract-section-2-6"></a>
### 2.6 管理面家族通用约束

引用 `project-rules.md`:

- **§1.1 统一响应壳**: 所有接口返回 `R<T> { code, message, data, requestId, traceId }`. `code=200` 为成功, 失败时 `data=null`. `requestId/traceId` 由 `RResponseAdvice` 在序列化前回填（`X-Request-Id` 由网关生成/透传；`traceId` 与 `requestId` 同值——单 ID 收敛，T-PERM-021 F1.d 删除原 `X-Trace-Id` 头偏好路径）, 业务侧不写入.
- **§2.3 分页**: 入参 `{ pageNum, pageSize, sort? }`, `pageNum>=1`, `1<=pageSize<=200`, `sort` 形如 `"createdAt,desc"`. 出参分页对象统一为 `PageResp<T> { items: T[], total, pageNum, pageSize, hasNext }`（承载类 perm-common `perm.common.dto.resp.PageResp`，两家族与 SDK 单一来源）. 非分页列表也必须用 `{ items: [...] }` 包装, 禁止顶层数组.
- **§2.1 HTTP 方法**: 所有接口 `POST + application/json + @RequestBody DTO`. 禁止 `@GetMapping/@PutMapping/@DeleteMapping/@PatchMapping`, 禁止 `@RequestParam` (除文件上传/下载), 禁止路径参数. 业务 ID 必须放 JSON Body.
- **§2.2 路径**: T-ACCESS-042 起 URL 单命名空间——全部端点（管理面与权限面）统一挂载 `/api/access/<资源>/<动作>`, 外部路径=服务路径（Gateway `Path=/api/access/**` 单路由, 无 StripPrefix）. 本契约文档中所有路径即请求方实际使用的路径.
- **请求体禁止 `tenantId`**: 服务端统一从 `X-Tenant-Id` Header 与 SecurityContext 读取. 前端经网关后无需感知.
- **§1.2 业务错误码**: access-service 管理面（裸路径族）业务错误使用 `10001-19999` 段; 系统公共错误 (参数校验/系统异常) 使用 `90001-99999` 段, 由 `common` 模块统一定义.
- **事务锁并发繁忙（T-ACCESS-166；T-ACCESS-168 共享等待预算加固）**: 四棵树（组织/角色/菜单/资源实体）写入口、资源/类型/接口同步写入口与租户主体写锁共用事务级共享总等待预算 `accessmesh.lock.wait-timeout`（默认 8s，同一事务内多把树锁与主体锁共享一份等待预算，仅扣减取锁实际等待耗时）。预算耗尽仍未取得时本事务已回滚、未写入任何数据，返回 **HTTP 409** + `11114 LOCK_BUSY` 信封，调用方稍后重试即可；锁竞争是可重试的并发冲突，不落 5xx，也不计入服务错误率。Redis 取锁或数据库非超时类技术失败不返回本码（仍为 500 + `99999`）；密码重置的非等待锁冲突维持 HTTP 200 + `10015`（见[重置并发边界](#password-reset-concurrency)）。等待上限的取值依据与锁耗时观测见[服务架构 §17.1](access-service-architecture.md#tree-write-lock)。
- **§3.2 异常**: 业务拒绝 (资源不存在/状态冲突/默认树边界违规等) 抛 `BizException`; 安全拒绝 (操作者身份缺失/权限不足/越权) 抛 `SecurityException`; 技术故障 (DB/RPC/序列化) 抛 `SystemException`. **禁止**用 `SecurityException` 表达"资源不存在"或"参数非法".

<a id="contract-section-2-7"></a>
### 2.7 可编辑字段显式清空协议（T-API-004，U006 拍板 2026-09-24）

**扩展字段协议（T-API-005 定案，[T-API-006](../archive/2026-10-04/tasks/T-API-006.md) 实施）**：condition.description 采用 descriptionClear（原 system-config.description 随 T-ACCESS-168 移除），遵循本节 null 不更新、空白拒绝、值与 Clear 冲突拒绝、显式 NULL 持久化。role/resource.extra 的空白宽松边界退出，清空只走既有 extraClear；DTO 校验与显式 NULL 持久化统一执行。

菜单字段仅增加 iconClear，按相同冲突/空白规则真实置 NULL；path 与 resourceType/resourceCode 不提供清空通道，保留当前更新语义，不将菜单路由置空或把资源关联隐式解绑（T-API-005，2026-10-04 确认）。

可选字段更新统一「三态」：**未传/null=不修改**（保持原值）；**非空值=设置**；**`xxxClear=true`=清空为 NULL**（JSON null 无法区分「未传」与「清空」，显式布尔标志是唯一清空通道）。统一规则：

- **冲突拒绝（全端点）**：新值与 `xxxClear=true` 同传 → Bean Validation 400（90001）。取代 role/resource 旧「Clear 优先于 extra」的静默丢值口径（同批对齐，既有单用形态消费者不回退）。
- **空串拒绝**：空白拒绝覆盖**全部入口（新建+更新）**的可选字段——范围=六字段+perm 轨 extra（phone/email/type description+extra/service basePath+description+extra/mapping extra/abstract-user extra），及 T-API-006 扩展的 condition `description`（原 system-config `description` 随 T-ACCESS-168 移除）、menu `icon`、oauth2-client `clientSecret/clientName/grantTypes/redirectUris/scopes/audiences` 与 role/resource `extra`——传空串或纯空白 → 400——杜绝空串入库与唯一索引空串撞车（`uk_user_phone` 部分索引含空串行）；清空唯一通道=`xxxClear`；新建入口可选字段缺省传 null（2026-10-04 拍板 A：create 面同批补齐空白拒绝，前端新建表单留空提交 null；`ResourceBatchCreateReq` 嵌套项沿 T-PERM-065 宽容收集拍板不级联校验，唯一例外）。
- **false/缺省无清空作用**：仅 `true` 触发清空。
- **落库语义**：清空经 MyBatis-Flex `UpdateEntity` 显式 NULL 列写入（`update(entity)` 默认忽略 null 列——T-PERM-028 起先例）。
- **覆盖面**：user `phoneClear`/`emailClear`（§7.4）、abstract-user `extraClear`（§7.8）、type `descriptionClear`/`extraClear`（§13.1——T-ACCESS-169 起原安全键已晋升为结构化列与 `resource_type_relation`，`type_definition.extra` 仅存业务扩展，支持 `extraClear=true` 真实清空为 NULL；与 `extra` 同传拒绝 20044）、service `basePathClear`/`descriptionClear`/`extraClear`（§12.2——创建分支携带任一 true 拒绝 20044〔PERM_INVALID_PARAM〕；extraClear 语义=撤销 syncTypes 同步白名单，该服务同步通道全拒 fail-closed）、api-mapping `extraClear`（§12.2）、role `extraClear`（§10.3）、resource `extraClear`（§12.1）。
- role/resource 的 `extraClear` 同时执行冲突与空白拒绝。
- 前端表单统一公式：**原值非 null 且表单清空 → `xxxClear=true`**（role/resource 页既有公式推广）。


| 后续字段族 | 清空通道/限制 | 清空后果 |
|---|---|---|
| condition.description | descriptionClear；null 不更新、空白/值与 Clear 冲突拒绝 | 真实 NULL（原 system-config.description 已随 T-ACCESS-168 移除） |
| menu.icon | iconClear，同一协议 | 不显示图标 |
| menu.path、resourceType/resourceCode | 不提供 Clear，保持既有更新语义 | 不置空路由、不隐式转为纯展示菜单 |
| OAuth2 redirectUris | redirectUrisClear | 新 authorize 无合法回调而拒绝；不因此撤销既有授权码/令牌 |
| OAuth2 scopes | scopesClear | 新 authorize 不接受非空 scope；既有码/刷新记录的 scope 不被隐式重写 |
| OAuth2 audiences | audiencesClear | 此后签发令牌不含 aud，不能通过要求 audience 的业务路径；既有令牌不改写 |
| OAuth2 grantTypes、clientName、clientSecret | 不提供 Clear；更新值拒绝空白，null 不更新 | 停用客户端使用 status=0，不用清空必需字段代替；创建 grantTypes/clientName 必填，clientSecret 按客户端类型校验 |
| role/resource.extra | 沿 extraClear，新增空白拒绝 | 清空唯一通道为 extraClear；不推广空串清空 |

上述协议由 T-API-006 实施；条件与系统配置已有前端编辑表单同步发送 Clear，菜单/OAuth2 客户端尚无管理页，本次不新增页面。T-ADMIN-035 的租户/用户有效性检查独立实施，不能用配置清空替代撤权。

<a id="contract-section-3"></a>
## 3. 动词规范
<a id="contract-section-3-1"></a>
### 3.1 动词表
| Action   | 语义                                             |
| -------- | ------------------------------------------------ |
| `list`   | 分页或非分页列表，响应必须包装 `{items,...}`     |
| `tree`   | 树结构查询                                       |
| `detail` | 单条详情                                         |
| `create` | 创建                                             |
| `update` | 局部更新                                         |
| `save`   | 幂等创建或更新                                   |
| `remove` | 批量软删除，请求体统一 `{ "ids": [...] }`        |
| `assign` | 分配用户角色关系                                 |
| `revoke` | 回收用户角色或权限关系                           |
| `grant`  | 权限授权，偏业务语义                             |
| `sync`   | 外部系统幂等同步；全量语义必须在具体资源契约中限定范围 |
| `check`  | 判定                                             |
| `query`  | 运行时权限事实查询，返回可访问资源或范围权限集合 |
| `detect` | 检测但不落库                                     |

<a id="contract-section-3-2"></a>
### 3.2 `remove` 与 `{ "ids": [...] }`

- 动词 `remove` 的请求体统一为 `{ "ids": [ ... ] }`，元素为**权限中心表主键**（`BIGINT`），用于删除已在 `list` / `detail` 响应中暴露过的配置行。
- **适用范围**：`biz-domain/remove`、`service-config/remove`、`resource-api-mapping/remove`、`type-definition/remove` 以及其它已声明支持批量的 `remove` 接口（原 `domain-config/remove` 已随 T-ACCESS-169 退役）。
- **与业务键的关系**：`ids` 中的主键**不**用于「首次定位外部主体/角色」；主体与角色在其它接口中仍使用 `subjectTypeCode + subjectExternalId`、`domainCode + roleTypeCode + roleExternalId` 等稳定键。调用方应先通过列表或详情拿到待删行的 `id`，再调用 `remove`。

<a id="contract-section-4"></a>
## 4. 管理面门禁规范

admin 门禁通过 `AdminPermissionValidator` 本地调用 `QueryGate`（判定面门面，T-PERM-089 起）完成，不再 Feign 自调用。接口形态:

```java
void checkTypeLevel(String resourceTypeCode, String operationCode);
void checkInstanceLevel(String resourceTypeCode, String resourceCode, String operationCode);
void checkBatchInstanceLevel(String resourceTypeCode, List<String> resourceCodes, String operationCode);
boolean hasTypeLevel(String resourceTypeCode, String operationCode);
```

> **终态口径（T-ACCESS-016 定稿，2026-08-23；T-ADMIN-021 增补 `hasTypeLevel`）**：前三个抛出式门禁是 `SecurityException` 的出口（引擎纯查询，见 engine/implementation.md §3.1）——`checkInstanceLevel` 内部走 `engine.hasPermissionByCode`、`checkBatchInstanceLevel` 内部走 `engine.getDeniedResourceCodes`（实施 T-PERM-042）；`hasTypeLevel` 为**非抛出判定**（T-ADMIN-021，供「部分裁剪」类调用方）：仅引擎成功响应且明确拒绝返回 false，引擎技术故障抛 `SystemException(99999)`（非 SecurityException 的第二出口，fail-closed 不静默降级），见 §8.1 岗位裁剪段；操作者主体缺失自 T-ACCESS-052 起与 `checkAndThrow` 同一定性抛 `SecurityException`(403)（可感知拒绝，非技术故障）。业务对象门禁统一**业务编码语义**：`resourceCode` 为业务 ID 字符串（`/api/access/user/**` 的 userId、`/api/access/org/**` 的 orgId；统一主体 ID 后 `resource_entity(USER).code = sys_user.id = abstract_user.id`，数值与语义一致），不得使用 `resource_entity.id`。下表及各章节资源类型串已按收敛映射切换为 `USER/ORG/ROLE`（access-service-architecture §13 资源类型注册表；常量类已合一为 `ResourceTypeCode`，原 `AdminResourceType` 随 T-ACCESS-018 删除）。

资源类型常量（`ResourceTypeCode`，T-ACCESS-018 合一后单一常量源，原 AdminResourceType 已删除）:

| 常量 | 值 | 说明 |
|------|------|------|
| `ResourceTypeCode.USER` | `USER` | 被管理的用户实例 (resource_entity, code=sys_user.id；原 ADMIN_USER 并入，T-ACCESS-018) |
| `ResourceTypeCode.ORG` | `ORG` | 被管理的组织/岗位实例 (resource_entity, code=sys_org.id；原 ADMIN_ORG 并入) |
| `ResourceTypeCode.ROLE` | `ROLE` | 被管理的角色实例（原 ADMIN_ROLE 并入；管理轨唯一消费方 /role/list 已退役〔T-FE-058〕，ROLE 常量面由 §10.3 abstract-role 族承载） |

操作码常量（`OperationCode`，`engine.constant` 单一常量源，T-ACCESS-034 合一——原 `AdminOperationCode` 与 `OperationCodeConstants` 两册已删除；按资源类型分节，共享码按值命名）：`CREATE / VIEW / UPDATE / DELETE / MANAGE / SYNC / ENABLE`（跨类型共享；ENABLE 原为 USER 启停与 ADMIN_JOB 任务启停共用值面，ADMIN_JOB 已随 T-ACCESS-165 移除）+ `RESET_PASSWORD`（USER）+ `ASSIGN / REVOKE`（ROLE）+ `ACCESS`（API）+ `MANAGE_API_MAPPING / SYNC_INTERFACE`（SERVICE）+ ORG 六码（`MANAGE_MEMBER / CREATE_POSITION / VIEW_POSITION / UPDATE_POSITION / DELETE_POSITION / ASSIGN_POSITION_USER`）+ 平台一码（`TOGGLE`）。统一常量面 = 注册表镜像：DDL 种子在册即收录（含零代码引用的 ROLE:ASSIGN/REVOKE，取代 T-PERM-019 D3 只镜像代码引用面口径）。历史注：DISABLE 已并入 ENABLE（v1.4）、ADMIN_ROLE:GRANT/REVOKE 已删除（T-ACCESS-018）、PUBLISH/TRIGGER 已随通知公告与定时任务能力删除（T-ACCESS-165）。

本契约接口的门禁映射表:

| 接口 | 资源类型 | 资源粒度 | 操作码 | 备注 |
|------|----------|----------|--------|------|
| `/api/access/user/page` | `USER` | 类型级 | `VIEW` | 默认树身份目录范围内列表 |
| `/api/access/user/member-candidates` | `ORG` | 实例级 (目标 orgId) | `MANAGE_MEMBER` / `ASSIGN_POSITION_USER`（按目标 orgType 解析，T-ORG-003） | 与 user-org/assign 同权的成员动作码——先验证目标组织存在再按类型判权；候选用户范围由默认树可见性二次裁剪 |
| `/api/access/user/create` | `USER` | 类型级 | `CREATE` | 若入参带 orgId，普通组织需 `ORG:MANAGE_MEMBER@orgId`，岗位需 `ORG:ASSIGN_POSITION_USER@orgId` |
| `/api/access/user/update` | `USER` | 实例级 (userId) | `UPDATE` | 档案字段自我豁免保留（T-PERM-067 Q-002 收窄）；`status` 变更不豁免（自身 status=0 硬拒 `CANNOT_DISABLE_SELF`、status=1 须 `USER:ENABLE`） |
| `/api/access/user/delete` | `USER` | 实例级批量 (ids) | `DELETE` | 默认树身份目录边界 |
| `/api/access/user/enable` | `USER` | 实例级批量 (ids) | `ENABLE` | 启停共用一码（toggle），按入参 `status` 设置实体字段 |
| `/api/access/user/reset-password` | `USER` | 实例级 (userId) | `RESET_PASSWORD` | 默认树身份目录边界 |
| `/api/access/user/detail` | `USER` | 实例级 (userId) | `VIEW` | 类型级 VIEW 门禁 + 默认树可见范围裁剪（P1-2：复用 `validateUsersInDefaultTreeScope`，与 `/api/access/user/page` 同等约束，防止知道 ID 即可读列表不可见用户；无组织关系用户拒绝）|
| `/api/access/org/tree` | `ORG` | 类型级 或 实例准入 | `VIEW` 或 `CREATE` | 入参 `operationCode` 决定语义: `VIEW`=可视范围（T-ACCESS-052：组织轨无类型级 VIEW 时持任一可见组织即可进入，树按可见子集+祖先导航链裁剪；岗位节点可见性维持 ORG:VIEW 批量判定口径——Q-034 边界）; `CREATE`=新增用户时可选挂载点 (限默认树，维持类型级) |
| `/api/access/org/page` | `ORG` | 类型级 或 实例准入 | `VIEW` | T-ACCESS-052：orgType=1 组织轨无类型级 VIEW 时按可见组织交集过滤下推（先过滤再分页/计数）；orgType=2 岗位分页维持类型级（Q-034 边界同树口径） |
| `/api/access/org/users` | `ORG` | 实例级 (orgId) | `VIEW` | 门禁=类型级 USER:VIEW（「看成员=看用户」D3=A）；T-ACCESS-052 补目标组织可见性校验：目标 orgId 不在操作者可见组织集合 → `ORG_NOT_FOUND`(10101)，防持门票者经任意 orgId 探测成员名单 |
| `/api/access/org/create` | `ORG` | 子级=父组织实例级 / 顶级=类型级 | 子级 `UPDATE`（按父 orgType 解析）/ 顶级 `CREATE`（按新节点 orgType，岗位顶级被拓扑校验拒绝——Q-033 校准） | |
| `/api/access/org/update` | `ORG` | 实例级 (orgId) | `UPDATE`/`UPDATE_POSITION`（按目标 orgType 解析，Q-033） | 改 `parentOrgId` 等价于"移动", 同时需新父级同族 `UPDATE` |
| `/api/access/org/delete` | `ORG` | 实例级 (orgId) | `DELETE`/`DELETE_POSITION`（按目标 orgType 解析，Q-033） | |
| `/api/access/user-org/list` | `USER` | 实例级 (userId) | `VIEW` | 读用户成员关系视图 |
| `/api/access/user-org/assign` | `ORG` | 实例级批量 (orgIds) | `MANAGE_MEMBER` / `ASSIGN_POSITION_USER`（按各 orgType 分组解析，T-ORG-003 校准） | 关系级追加; 默认树关系受身份目录边界二次校验 |
| `/api/access/user-org/remove` | `ORG` | 实例级 (orgId) | `MANAGE_MEMBER` / `ASSIGN_POSITION_USER`（按 orgType 解析，T-ORG-003 校准） | 非默认树仅删关系并回收对应 user_role; 默认树移除改按 `USER:UPDATE@userId` 身份目录高危处理 |
| `/api/access/user-org/set-primary` | `ORG` | 实例级 (orgId) | `MANAGE_MEMBER` / `ASSIGN_POSITION_USER`（按 orgType 解析，T-ORG-003 校准） | 首期仅允许默认组织树主归属 |
| `/api/access/user-role/view` | `USER` | 实例级 (userId) | `VIEW` | admin 代理直查（T-ACCESS-042 由 list 改名 view——与权限轨持有角色 `/list` 统一命名空间后区分双轨）; 不再额外要求 `ROLE:MANAGE` |

> **默认树身份目录边界二次校验**: `/api/access/user/create`、`/api/access/user/delete`、`/api/access/user/enable`、`/api/access/user/reset-password`、`/api/access/user-org/set-primary` 在通过 `AdminPermissionValidator` 后, AppService 内部还要二次确认目标用户的默认树关系存在 (通过 `sys_user_org` 推导), 且操作者在默认树该子树下具备可见性. 不满足时抛 `BizException(ErrorCode.NOT_IN_DEFAULT_TREE_SCOPE)`. 这一层不能用 `SecurityException` 表达.

<a id="contract-section-5"></a>
## 5. 管理面写入口的本地投影

> **目标架构（T-ACCESS-005，2026-08-15，迁移自原 admin 册头部）**：管理域各写接口的投影动作已改为同事务本地权限投影。HTTP 路径、DTO 与错误码继续有效。access 内部不再写 `sys_sync_task`、不再 Feign 自调用。

用户、组织及成员关系写入由 user/org 能力写编排层（原 access.application，T-ACCESS-033 解散入能力包）编排，在同一 PostgreSQL 事务内维护管理事实与本地权限投影（租户侧变更日志已随 T-ACCESS-164 移除）；菜单写入只维护 `sys_menu`，不做资源投影（T-ACCESS-170）。不再写 `sys_sync_task`，不再 Feign 自调用。见 [`access-service-architecture.md`](access-service-architecture.md) §4。

投影定位（稳定外部键，独立主键；`owner_service_code=access-service`；不写 `sync_metadata`）：

| 管理事实 | 投影 | 外部键 |
|----------|------|--------|
| `sys_user` | `abstract_user(LOCAL_USER)` + `resource_entity(USER)` | `external_id` / `code` = `sys_user.id.toString()` |
| `sys_org` | `abstract_role(ORG\|POSITION)` + `resource_entity(ORG)` | `external_id` / `code` = `sys_org.id.toString()` |
| `sys_user_org` | `user_role` | 主体 `LOCAL_USER` + 角色 `ORG/POSITION` |

> **终态口径（T-ACCESS-016 定稿，2026-08-23）**：① 主体 ID 统一后 `sys_user.id = abstract_user.id`（唯一 ID 源，access-service-architecture §12），`external_id`/`code` 的数值与语义不变（同一 Long 的字符串化）；② 类型码随 §13 注册表收敛：`abstract_user(ADMIN_USER)`→`abstract_user(LOCAL_USER)`（user_type 更名）、`resource_entity(ADMIN_USER/ADMIN_ORG/ADMIN_MENU)`→`resource_entity(USER/ORG/MENU)`；③ 保留业务键终态（§8.7 终态注记）：subject 侧 `ADMIN_USER`→`LOCAL_USER`（无兼容别名）；resource 侧取消类型级保留，本地投影行改按所有权保护（外部 sync UPSERT/DISABLE/DELETE 任一 mutation 分支前置 `owner=access-service` 即 20045、新建撞 code 由唯一索引兜底；USER/MENU 保持公共类型可被外部同步自身资源）——**该 resource 侧口径已被 T-PERM-052 类型级所有权取代（2026-09-05；T-ADMIN-025 增 ADMIN_FILE，该类型已随 T-ACCESS-165 移除）：事实链路类型种子声明 SYNC+access-service，外部同步一律拒绝、管理面 20055 只读，行级 owner 防线删除，见下方「保护」段**。类型串替换已随 T-ACCESS-018 落地（本契约全量切换）；USER/ROLE 投影全写路径补齐已随 T-ACCESS-019 落地（2026-08-23，permission 域 abstract-user/abstract-role 管理入口同事务投影，外部 sync 入口遗留登记）。

保护：权限管理入口与外部 `/api/access/**/sync|full-sync` 拒绝改写本地投影——保留业务键 `LOCAL_USER` / `ORG|POSITION` / `SYS_USER_ORG`（subject 侧原 `ADMIN_USER` 已更名）与内部 `sourceService` 拒绝为 `BizException(20045)`；resource 侧为类型级所有权（T-PERM-052，2026-09-05；T-PERM-051 增 TYPE_DEFINITION：事实链路六类型 USER/ORG/MENU/ROLE/TYPE_DEFINITION/CONDITION （T-PERM-048 增 CONDITION——公共条件模板的实例投影；原 ADMIN_FILE 已随 T-ACCESS-165 移除）种子声明 `managedMode=SYNC + syncSourceService=access-service`，外部同步入口拒绝、管理面资源 CRUD 20055 只读，原保留清单与行级 owner 防线已收编删除；T-PERM-069 增 API 同款种子声明——唯一事实入口=service-config/sync-v2 接口声明通道+bootstrap 固定图，管理面资源 CRUD 20055；SERVICE 维持 MANAGED，详见 §13/§12/§19.1/§19.8）。

本契约接口的投影动作：

| 接口 | 主事务 | 投影 |
|------|--------|------|
| `/api/access/user/create` | INSERT `sys_user` (+ 可选 `sys_user_org`) | `upsertAdminUser`；若带 orgId：`bindUserOrg` |
| `/api/access/user/update` | UPDATE `sys_user` | `upsertAdminUser` |
| `/api/access/user/delete` | 软删 `sys_user`，级联清理 `sys_user_org` | 批量 `unbindUserOrg`；`ProjectionCleanupDomainService.cleanupUserProjections`（主体、`user_role` 绑定、USER 投影行与指向它的目标侧授权同事务清理）；提交后 `StpUtil.logout` |
| `/api/access/user/enable` | UPDATE `sys_user.status` | 启用/停用同步 USER 投影状态（批量形态）；停用提交后 `StpUtil.logout` |
| `/api/access/user/reset-password` | UPDATE `sys_user.password` | 无（密码不进入权限投影） |
| `/api/access/org/create` | INSERT `sys_org` | `upsertAdminOrg` |
| `/api/access/org/update` | UPDATE `sys_org` | `upsertAdminOrg` |
| `/api/access/org/delete` | 软删 `sys_org`，级联清理 `sys_user_org` | 批量 `unbindUserOrg`；`ProjectionCleanupDomainService.cleanupOrgProjection`（容器角色、ORG 投影行与授权同事务清理） |
| `/api/access/user-org/assign` | INSERT `sys_user_org`（带 `tree_config_id`） | 新增关系批量 `bindUserOrg`；默认树内切换主标记 |
| `/api/access/user-org/remove` | DELETE `sys_user_org` | `unbindUserOrg` |
| `/api/access/user-org/set-primary` | UPDATE `sys_user_org.is_primary`（仅默认树内） | 无（`is_primary` 不映射 `user_role` 拓扑） |

> 功能角色（BASIC_ROLE/PERSONAL）的分配/回收走 `/api/access/user-role/*`（perm 家族），管理面 `/api/access/user-role/*` 仅保留 `/api/access/user-role/view` 读聚合（T-ACCESS-042 由 list 改名，与权限轨持有角色 `/list` 区分双轨）。组织/岗位角色只能由组织与成员关系写入投影产生，`createRoleForOrg` 与针对保留角色类型的菜单授权一律拒绝。

<a id="contract-section-6"></a>
## 6. auth 能力（登录会话与 OAuth2）

> OAuth2 端点此前仅存在于归档设计（`docs/archive/2026-04-28/admin-service-design.full.md` §1.5-1.6），本章按当前实现登记为活跃契约（T-ACCESS-013 补记）。授权链路语义（JWT 载荷、audience、开放路径门禁）以 `access-service-architecture.md` §6 为权威。

**租户登录收紧（T-ACCESS-083）**：密码登录的用户不存在/密码错误统一 code=10005、message="账号或密码错误"；失败计数与锁定阈值不因用户是否存在而分叉。**先判锁再验密（T-ACCESS-182，取代原 2026-10-06「停用与锁定提示只在密码正确后披露」口径）**：验证码通过后先检查临时锁定，已锁定直接返回 10004，不加载用户、不执行密码比对；停用（10003）提示仍只在**密码正确后**披露（停用检查先于密码校验会按错误码差异枚举用户名存在性）。计数键不区分账号是否存在，锁定期内无论密码对错一律 10004，不新增账号存在性泄露通道（租户编码是否已开通不在此承诺内：已开通租户连续失败达到阈值后返回 10004，不存在的租户不计数也不判锁、恒返回 10005；租户编码按半公开信息对待）；被前置拦截的请求不再推进失败计数；账号既停用又锁定时，锁定期内返回 10004。失败次数达到锁定阈值时计数键的过期时间重置为完整的锁定窗口（时长与阈值以 `LoginFailureStore` 常量为准），不再出现「窗口末尾触锁、片刻即解锁」；锁定期内的拦截不延长锁定。租户 `/auth/login`、`/auth/browser-login` 与平台 `platform-auth/login`、`platform-auth/browser-login` 同序。图形验证码失败不推进临时失败计数、仅记录失败日志（2026-10-06 拍板修正：计数键无 IP 维度，验证码失败计数使免验证码请求可零成本定向锁定任意已知账号——验证码一次性消费，攻击者无需获取验证码即可推动计数；推翻 T-ACCESS-083「验证码失败也计数」口径），技术性 Redis 故障不冒充验证码错误。短信登录端点已删除，无兼容入口；将来恢复短信能力须同时交付签发、限流与失败锁定。

**未知账号等成本比对（T-PERM-110）**：账号不存在或无密码哈希的登录分支对预生成 dummy 哈希执行一次与真实验密同档（strength 10）的 BCrypt 比对后仍按 10005 拒绝——消除未知账号（~0.5ms）与错误密码（~60-80ms）的响应时间差异对账号存在性的泄露；错误码、失败计数与失败留痕行为不变（留痕为 `LOGIN_FAILED` 日志，T-ACCESS-164）。租户 `/auth/login` 与平台 `/platform/login` 同口径。

**认证入口防爆破限流（T-ACCESS-182）**：租户登录（`/auth/login`、`/auth/browser-login`）、平台登录（`/platform-auth/login`、`/platform-auth/browser-login`）与图形验证码（`/auth/captcha`、`/platform-auth/captcha`）先经 Redis 滑动窗口限流，再进入各自的业务处理（验证码签发与消费、账号加载、密码比对）。每个维度一个键，窗口内至多放行配置的次数；被拒请求不计入窗口，键随最后一次放行按窗口长度过期。

| 场景 | 维度 | 主体标识 | 配置键（`limit` / `window`） |
|---|---|---|---|
| 图形验证码（租户与平台端点共用） | 客户端 IP | — | `access.auth.rate-limit.captcha` |
| 租户登录 | 客户端 IP | — | `access.auth.rate-limit.tenant-login.ip` |
| 租户登录 | 租户 + 用户名 | `{tenantCode}:{username}` | `access.auth.rate-limit.tenant-login.subject` |
| 平台登录 | 客户端 IP | — | `access.auth.rate-limit.platform-login.ip` |
| 平台登录 | 平台账号名 | `{username}` | `access.auth.rate-limit.platform-login.subject` |
| OAuth2 令牌端点 | 客户端 IP | — | `access.auth.rate-limit.oauth2-token.ip` |
| OAuth2 令牌端点 | 租户 + 客户端标识 | `{tenantCode}:{clientId}` | `access.auth.rate-limit.oauth2-token.subject` |

每个键下的 `limit`（窗口内放行次数）与 `window`（窗口长度）分别可覆盖，未覆盖的叶子取默认值（默认值与取值约束见[部署基线](../ops/deployment.md#auth-rate-limit)）；客户端 IP 取网关重建的可信地址。响应形态：

- **超限**：HTTP 429 + `Retry-After`（秒；距窗口内最早一次放行滑出窗口的剩余时间，不小于 1）+ 信封 `code=10912`（`AUTH_RATE_LIMITED`，固定文案）。响应不披露阈值与命中的维度（`Retry-After` 只给出建议等待的秒数，取值上限即窗口长度）。双维度场景按「IP 维度只读预检 → 主体维度 → IP 维度记录放行」判定：IP 预检已超限时直接拒绝，不为主体建键；被主体维度拒绝的请求不占用 IP 配额——同一出口（企业 NAT）下单个账号的重试冲击不连坐该出口的其他用户；预检与记录之间配额被并发占满时，以记录放行那一次的原子结果为准。
- **限流器无法判定**（Redis 不可用、脚本结果缺失或非法）：HTTP 503 + 信封 `code=503`、message「认证服务暂不可用，请稍后重试」——fail-closed，不放行。
- 被这两种响应拒绝的请求不进入业务处理：不签发或消费验证码、不推进失败计数，也不写 `LOGIN_FAILED` 与平台失败审计；留痕是限流器的 `AUTH_RATE_LIMITED` / `AUTH_RATE_LIMIT_UNAVAILABLE` 日志（[§16.2](#contract-section-16-2)）。两项状态码经 Gateway 原样透传，登录页按[登录页设计](frontend/login.md)给出专门提示。

OAuth2 令牌端点场景的配额与限流器入口已就绪，但当前没有端点调用：`/oauth2/{tenantCode}/token` 由 [T-ACCESS-183](../tasks/T-ACCESS-183.md) 实现时接入；现行 `/auth/oauth2/token`、`/auth/oauth2/refresh` 不限流。

<a id="contract-section-6-1"></a>
### 6.1 授权端点（/auth/oauth2/*）

**密码代际（T-ACCESS-082）**：授权码与刷新记录携带 BCrypt 算法/成本/随机盐前缀指纹（前 29 字符，不暴露完整密码哈希）、链首次签发时间和固定到期时间，访问 JWT 对应 `pwd_generation`/`chain_iat`/`chain_exp`（Unix 秒）。授权码兑换、刷新轮换、每次 JWT 资源请求均与当前用户密码指纹比对并检查绝对期限；任何改密后旧凭据失效，缺字段的旧凭据一律拒绝。授权码/刷新被拒分别使用既有 `OAUTH2_CODE_INVALID`/`OAUTH2_TOKEN_INVALID`，JWT 入口返回 HTTP 401。发布时存量旧链全部中断，用户须重新授权。

所有端点 POST + JSON Body；统一响应壳 `R<T>`。

**委托边界（T-ADMIN-034 定案；[T-ADMIN-035](../archive/2026-10-04/tasks/T-ADMIN-035.md) 实施；T-ACCESS-097 租户内唯一改造）**：客户端只获取本租户用户的委托。`client_id` **租户内唯一**（`(tenant_id, client_id)` 复合唯一索引，跨租户可同名）：authorize 按会话租户带租户解析；匿名 token/refresh 先按 clientId 取跨租户启用候选列表做存在性判定，**预读（只读不删）授权码/刷新令牌记录取租户**后从候选列表选行——选不出（码/令牌租户下无该 clientId 启用行）拒绝且凭据不消费；token 端点 secret 与 grant 校验在凭据消费之前（secret 错误不烧码），消费后仍执行 client binding/redirect/PKCE 等校验（失败同既有一次性口径消费凭据）。JWT 资源请求按验签载荷 `tenant_id` claim 带租户解析客户端行。authorize、token、refresh 以及每次 JWT 资源请求都确认用户属于同一租户、未删除且 status=1；JWT 校验客户端与载荷租户一致（选行保证），不采用正向用户状态缓存，禁用/删除后下一请求拒绝。既有客户端有效性、黑名单、scope/audience、码与刷新令牌一次性消费保持，不增加令牌扫描或撤销广播。

当前差异：无——上述检查已由 T-ADMIN-035 全量实施（authorize/token/refresh 及每次 JWT 资源请求）。开放路径扩展前须确认新路径同样纳入上述检查，不能沿用「仅 userinfo」推断新路径的安全边界。

<a id="contract-section-6-1-0"></a>
#### 6.1.0 用户授权确认页与预览

应用打开管理台 `/oauth2/authorize`，query 使用 OAuth 标准名称：`client_id`、`response_type=code`、`redirect_uri`、`scope`、`state`、`code_challenge`、`code_challenge_method`。未登录先复用租户登录；首次改密后重新登录，再续接本地授权页；续接参数只接受该本地路径，不作为任意跳转器。

页面先调用 `POST /api/access/auth/oauth2/authorize-preview`，请求体与 AuthorizeReq 相同。服务端复用 authorize 的客户端、租户、用户状态、回调、scope 和 PKCE 校验，返回 `{clientId, clientName, redirectUri, scopes: string[], state}`；预览不签码、不启动刷新链期限。只有用户点击同意才调用 authorize，然后将 code/state 送到核验后的回调；拒绝不调用签码入口，回调携带 `error=access_denied` 与原 state。没有记住同意、历史授权管理或逐 scope 勾选。授权确认页在 query 变化（如同一页面切换 `client_id`）时立即作废旧预览与旧请求并按新 query 重新核验换取新 preview——签码只认当前已核验请求，迟到响应按代际丢弃（T-PERM-110：同页切换 query 不再给旧应用签 code）。

<a id="contract-section-6-1-1"></a>
#### 6.1.1 `POST /api/access/auth/oauth2/authorize`（需租户原生会话）

> **签发串行化（2026-10-06 拍板：行锁串行化延伸，同 /auth/login 形态）**：authorize 为事务方法，签发关键段用户读取走行锁（`lockValidById`，FOR UPDATE 持续到提交）并在锁窗内复核会话存活——与 resetPassword 的 UPDATE 行锁互斥，关闭「在途 authorize 经已吊销会话签出携带新指纹的授权码（旧凭据链最长活 refreshTokenTtl）」并发窗口；交错两侧其一必见对方已提交结果。preview 不签码，沿用普通读取。

**OAuth2 回调匹配边界（2026-10-06 用户选择 A，T-ACCESS-084）**：注册根路径不再授权该域任意子路径；非根路径保留既有完整路径段前缀规则（如 /oauth 可匹配 /oauth/callback，不匹配 /oauth-evil），scheme/authority 仍须相同，查询参数维持既有处理。此为本产品当前兼容边界，不能表述为 RFC 8252 的精确 URI 匹配规则；本次不扩为所有 URI 的精确匹配。

租户用户为客户端发起授权，生成一次性授权码（Redis `oauth2:code:<uuid>`，TTL 300s，Lua GET+DEL 原子消费；码记录绑定 clientId/用户/租户/redirectUri/PKCE/scope——兑换时比对 clientId/redirectUri/PKCE（见 §6.1.2），用户/租户/scope 取自码记录签发，scope 已在 authorize 侧按客户端注册范围校验）。

请求（`AuthorizeReq`）：`clientId`* / `responseType`*（固定 `code`）/ `redirectUri`* / `state` / `scope`（空格分隔，⊆ 客户端注册 scopes，否则 `OAUTH2_SCOPE_INVALID`；**客户端注册 scopes 为空时拒绝非空 scope 请求**——空注册不解释为无限制；空 scope 请求放行，签发的无 scope 令牌因业务路径 requiredScopes 强制非空而仅可访问 userinfo 豁免端点）/ `codeChallenge` / `codeChallengeMethod`（PUBLIC 必须显式 S256，challenge 为 43 位 base64url；CONFIDENTIAL 保持可选 S256/plain）。

响应（`AuthorizeResp`）：`code` / `state`。

<a id="contract-section-6-1-2"></a>
#### 6.1.2 `POST /api/access/auth/oauth2/token`（匿名）

授权码兑换访问令牌。仅支持 `grant_type=authorization_code`。

**客户端关联校验（T-ADMIN-028/F002）**：授权码只能由签发时（authorize 写入 Redis 记录）的客户端兑换——客户端身份（CONFIDENTIAL=`clientId`+`clientSecret`，PUBLIC=`clientId`+S256 PKCE 证明）与授权码记录的 `clientId` 不匹配即拒绝 `OAUTH2_CODE_INVALID`（redirect/PKCE 校验与 authorize 侧 redirect/scope 校验、资源端 audience 门禁均不能替代该关联，同租户与跨租户客户端交叉兑换同拒）；关联校验失败同其余校验失败一样消费授权码（Lua GET+DEL 一次性语义不变），失败尝试输出一条 `OAUTH2_FAILED` WARN 日志（[§16.2](#contract-section-16-2)；租户取授权码登记租户，reason 携带签发方 clientId——日志自证码归属）。

**校验顺序与错误码优先级（T-ACCESS-097 方案 A 固有口径）**：授权码预读/租户选行先于 client_secret 与 grant_type 校验——「码无效 + secret 也错误」的交叉情形返回 `OAUTH2_CODE_INVALID`（码无效优先披露，租户内唯一前为 `OAUTH2_CLIENT_INVALID`，两序错误码在该交叉情形互换属既定取舍非缺陷；码本身为 122 bit 随机值，无从枚举探测）。

请求（`TokenReq`）：`grantType`* / `clientId`* / `clientSecret`（CONFIDENTIAL 必填，PUBLIC 不需要）/ `code`* / `redirectUri`* / `codeVerifier`（PUBLIC 必填，43–128 位 RFC 7636 unreserved 字符）/ `refreshToken`（本端点不消费，刷新使用 §6.1.3）。PUBLIC 不接受缺少 challenge 或 plain 的码降级；验证器错误仍一次性消费授权码。S256 定义参见 [RFC 7636 §4](https://www.rfc-editor.org/rfc/rfc7636.html#section-4)。

响应（`TokenResp`）：`accessToken`（JWT）/ `tokenType`（`Bearer`）/ `expiresIn`（客户端 `accessTokenTtl` 与链剩余时间的较小值）/ `refreshToken` / `scope`。

**JWT 载荷**（`OAuth2JwtSupport`（Nimbus JOSE + JWT） HS256，loginType=`oauth2`，密钥 `sa-token.jwt-secret-key`）：`loginId`（userId）/ `client_id` / `tenant_id`（字符串，无租户 `"0"`）/ `scope`（空格分隔委托范围）/ `jti` / `aud`（**T-ACCESS-013**：客户端注册 `audiences` 非空时写入 List，未配置不写）/ `eff` / `device=oauth2`。

<a id="contract-section-6-1-3"></a>
#### 6.1.3 `POST /api/access/auth/oauth2/refresh`（匿名）

刷新令牌轮换（Lua 原子取删旧 refresh token，一次性使用；签发新 access + refresh token，scope/clientId 透传）。刷新令牌绑定签发客户端：`clientId` 与刷新令牌记录不匹配拒绝 `OAUTH2_TOKEN_INVALID`（一次性消费语义同授权码）。

请求（`RefreshTokenReq`）：`clientId`* / `refreshToken`*。响应同 `TokenResp`。

**已知偏差（RFC 6749 §6，2026-10-06 拍板登记为长期取舍）**：刷新不要求客户端认证——CONFIDENTIAL 客户端凭 `refreshToken` 单因子即可轮换整链（PUBLIC 本无 secret、S256 PKCE 模型不受影响）。泄露的刷新令牌单独可续命访问，且轮换语义下攻击者先刷会使合法端旧令牌失效；缓解边界=链受密码代际（重置密码即整链失效）与绝对期限约束，无无限续命。不立项补 secret 认证。本偏差只属于这里的手写端点：标准协议端点（[§6.1.6](#contract-section-6-1-6)）的机密客户端刷新必须带密钥。

**链时间容忍窗**：链签发时间允许未来偏移 `access.oauth2.clock-skew-tolerance-seconds`（默认 3 秒、配 0 关闭，2026-10-06 拍板）——多实例节点间 NTP 级时钟漂移下，稍早签发的链在慢时钟节点仍可兑换；过期判定不放宽。

<a id="contract-section-6-1-4"></a>
#### 6.1.4 `POST /api/access/auth/oauth2/revoke`（匿名）

撤销访问令牌：先验签（非法令牌不写 Redis，防黑名单键 DoS），`jti` 写入 `oauth2:blacklist:<jti>`，TTL=令牌剩余有效期。黑名单对全部开放路径生效。

请求（`RevokeTokenReq`）：`accessToken`*。响应：`R<Void>`。

<a id="contract-section-6-1-5"></a>
#### 6.1.5 `POST /api/access/auth/oauth2/userinfo`（需 OAuth2 JWT，默认开放路径）

资源服务器端点（默认开放路径，audience 豁免）。请求体空；`Authorization: Bearer <OAuth2 JWT>`。

响应（`OAuth2UserInfoResp`）：`sub`（userId 字符串）/ `username` / `name` / `phone` / `email`。

<a id="contract-section-6-1-6"></a>
#### 6.1.6 标准 OAuth2/OIDC 协议端点 `/oauth2/{tenantCode}/**`（T-ACCESS-183）

由 Spring Authorization Server 承载的标准协议面：不经统一响应体，不进业务错误码与 §20 错误码索引；错误响应是 RFC 6749 §5.2 的 `{"error", "error_description"}`，协议响应一律带 `Cache-Control: no-store`（协议例外的范围与边界见[工程规范 §2.1](project-rules.md)）。状态无法判定（门禁、撤销黑名单或存储读不到可信结果、等锁超时）在全部协议端点上一律应答 HTTP 503 + `temporarily_unavailable`。本节只落协议核心：经 Gateway 的 `/oauth2/**` 路由、浏览器会话桥接与资源方验签切换由 T-ACCESS-184 承接，在此之前外部不可达，§6.1.1～§6.1.5 的手写端点继续服务。

**端点**：每个租户一个 Issuer，等于 access-service 的 `access.oauth2.server.issuer.public-base-url`（环境变量 `ACCESS_OAUTH2_PUBLIC_BASE_URL`）加 `/oauth2/{tenantCode}`；端点全部相对该路径。

| 端点 | 方法 | 调用方身份 |
|---|---|---|
| `.well-known/openid-configuration` | GET | 匿名 |
| `jwks` | GET | 匿名 |
| `authorize` | GET（查询串）；POST（表单，提交同意） | 租户浏览器会话 |
| `token` | POST 表单 | 客户端认证（见下） |
| `revoke` | POST 表单 | 客户端认证（公开客户端凭表单 `client_id`） |
| `introspect` | POST 表单 | 机密客户端认证 |
| `userinfo` | GET / POST | Bearer 访问令牌 |

- **入口判定**：`{tenantCode}` 须是小写字母开头的租户编码且对应启用中的租户。路径形态不合法、端点不在上表、租户不存在或已停用，一律 HTTP 404 + `invalid_request`（文案 `Unknown tenant or OAuth2 endpoint`），不区分租户是否开通；按租户编码查租户、或核对租户状态时读不到可信结果，一律 HTTP 503 + `temporarily_unavailable`，不放行。框架自带而本服务不提供的端点（RFC 8414 元数据、OIDC 注销、动态注册、PAR、设备授权）同样 404。
- **发现文档**只列实际提供的能力：授权类型 `authorization_code` / `client_credentials` / `refresh_token`，响应类型 `code`，PKCE 方式 `S256`，ID 令牌签名 `RS256`，令牌端点与撤销端点的认证方式 `client_secret_basic` / `client_secret_post` / `none`，自省端点的认证方式 `client_secret_basic` / `client_secret_post`；`scopes_supported` 列协议层支持的标准范围 `openid` / `profile` / `email` / `phone`（userinfo 据它们返回声明），客户端能申请的范围仍以各自登记的为准。
- **客户端认证**（`token`、`revoke`、`introspect`）：机密客户端用 HTTP Basic 或表单 `client_id` + `client_secret`，密钥与存储的 BCrypt 哈希比对，失败是 HTTP 401 + `invalid_client`。公开客户端没有密钥：授权码兑换以表单 `client_id` + `code_verifier` 表明身份，刷新以表单 `client_id` + `refresh_token`，撤销以表单 `client_id` + `token`；自省只对机密客户端开放，公开客户端自省回 HTTP 401——公开客户端的身份只在 `token` 与 `revoke` 两个端点上成立，在自省请求上带出 `grant_type=refresh_token` 或自己的 PKCE 证明同样回 401。**机密客户端刷新必须带密钥**——只报 `client_id` 的刷新请求按 `invalid_client` 拒绝（HTTP 401）；§6.1.3 登记的「刷新不要求客户端认证」只属于手写端点，协议面按 RFC 6749 §6（2026-12-15 确认）。客户端只能操作自己的凭据：别人的授权码或刷新令牌回 `invalid_grant`（400），撤销别人的令牌回 `invalid_client`（400）；拿别人的授权码来兑换时这枚授权码一并作废（见「授权码」）；刷新令牌不属于发起请求的客户端时只拒绝、不作废这条授权——换一个客户端身份本来就用不了它，作废只会让一次误用迫使用户重新授权（2026-12-15 确认）。公开客户端行里登记的 `client_credentials` 不映射，按未登记此授权处理。
- **授权请求**（`authorize`）：未登录回 HTTP 401。已登录但请求不合法时按 RFC 6749 §4.1.2.1 重定向回客户端并带 `error` 与原 `state`：`redirect_uri` 须与登记值完全一致（回环地址的主机允许任意端口）且不能带片段；申请的 `scope` 须是客户端登记范围的子集（空 scope 放行）；带 `code_challenge` 时方式必须是 `S256`，公开客户端必须带挑战；客户端未登记 `authorization_code` 回 `unauthorized_client`。授权端点只认浏览器会话，持有访问令牌不能替用户发起新的授权。
- **同意**：客户端登记了 `authorization_code` 即需要同意。只申请 `openid` 不询问；其余情形重定向到同意页（`access.oauth2.server.consent-page`，留空用框架内置页），带 `client_id`、`scope`、`state`。用户提交同意后按「客户端 + 用户」记住已同意的范围，之后的请求不超出已同意范围时直接签发授权码，超出时再次询问（2026-12-15 确认）。同一 `state` 的提交按授权记录行锁串行：并发提交（如同意页双击）只有一条签出授权码，其余回 `invalid_request`（HTTP 400）。用户撤回同意的入口随 T-ACCESS-184 的同意页迁移提供。
- **授权码**：5 分钟有效、只能兑换一次。已兑换的授权码再次出现时回 `invalid_grant`，并作废它签出的访问令牌与刷新令牌（RFC 6749 §4.1.2，2026-12-15 确认）；被别的客户端拿去兑换时同样回 `invalid_grant` 并作废，原客户端随后也兑换不了。`redirect_uri` 或 `code_verifier` 不匹配的兑换被拒，但授权码不作废，仍可用正确的参数兑换——与 §6.1.2 手写端点「校验失败同样消费授权码」不同（授权码 5 分钟有效，`code_verifier` 不可猜测，令牌端点另有限流；2026-12-15 确认）。授权码流程签发访问令牌、刷新令牌与 ID 令牌（申请了 `openid` 时）；`client_credentials` 只签发访问令牌。授权码按签发它那次请求的登录会话上绑定的 `se` 与 `cv` 盖章，不取数据库当前值：会话校验通过之后、授权码落库之前用户改了密码或租户重置了会话代次，这枚授权码及其签出的令牌在兑换与刷新时因代次对不上被拒；签发时用户已不活跃（停用或处于强制改密状态）的不盖章，兑换时按缺少事实拒绝。
- **访问令牌**（RS256 JWT，`kid` 指向当前签名密钥）：标准声明 `iss`（租户 Issuer）、`sub`、`exp`、`iat`、`nbf`、`jti`；`aud` 取客户端登记的受众列表，未登记时不写；`scope` 是空格分隔的字符串，没有授权范围时不写。扩展声明：`client_id`、`tid`（租户 ID）、`subject_type`（`USER` / `SERVICE`）、`se`、`cv`（用户委托令牌取授权码签发时登录会话上绑定的租户会话代次与用户凭据代次；服务令牌的 `se` 取请求时的租户代次、`cv` 恒为 `0`）。用户委托令牌另有 `chain_iat` / `chain_exp`（委托链起止，Unix 秒）。`client_credentials` 令牌的 `sub` 是 `client_id`，没有委托链声明，有效期等于客户端 `accessTokenTtl`。
- **ID 令牌**（RS256，30 分钟有效）：`iss`、`sub`、`aud`（`[client_id]`）、`exp`、`iat`、`jti`、`azp`、`nonce`（授权请求带了时），另加 `tid`；不带 `sid` 与 `auth_time`（协议面不跟踪 Servlet 会话）。
- **刷新**：`grant_type=refresh_token` 每次签发新的访问令牌与刷新令牌，旧刷新令牌与旧访问令牌立即作废（旧访问令牌的 `jti` 进撤销黑名单）；可带 `scope` 申请缩小范围（框架默认行为）。刷新令牌是不透明随机值。委托链的绝对期限在首次授权时按客户端当时的 `refreshTokenTtl` 固定（`chain_exp`），刷新不延长，访问令牌与刷新令牌的有效期都不超过它，到期后必须重新授权。刷新与兑换前核对当前状态：授权记录缺少租户事实、链已过期、租户停用或会话代次变化、用户停用、处于强制改密状态或凭据代次变化，回 `invalid_grant` 并删除这条授权记录；状态无法判定（门禁、撤销黑名单或存储读不到可信结果）回 `temporarily_unavailable`。签发时委托链的到期时刻已经过去，同样回 `invalid_grant`，不签出到期时间不晚于签发时间的令牌。
- **并发**：同一授权记录的兑换、刷新与撤销先锁行再读写、按行串行，授权码与刷新令牌因此只能被消费一次；等锁上限 10 秒，超时回 `temporarily_unavailable`。本服务对授权记录的写入都落在这把行锁的事务里，锁外没有写入口：兑换、刷新被拒之后的善后（作废签出的令牌、删除失效的链），以及刷新轮换之后把被换下的访问令牌写进撤销黑名单，都随判定或轮换的同一事务提交。黑名单写不进时整次刷新回滚并回 `temporarily_unavailable`，旧刷新令牌照常可用。
- **撤销**（RFC 7009）：只撤销属于发起请求的客户端的令牌。撤销访问令牌：授权记录里标记失效，`jti` 进撤销黑名单；撤销刷新令牌：整条授权失效，访问令牌与刷新令牌一并作废。撤销 ID 令牌：授权记录里标记失效，访问令牌与刷新令牌不受影响。令牌不属于该客户端回 `invalid_client`（400，RFC 7009 §2.1）；未知令牌照常回 200，不披露令牌是否存在；授权记录或黑名单写不进时回 `temporarily_unavailable`，不按撤销成功应答。
- **自省**（RFC 7662）：访问令牌与刷新令牌都可自省，供资源方校验接入的令牌。仍有效时回 `active=true` 及声明（`sub`、`client_id`、`scope`、`iss`、`aud`、`exp`、`iat`、`jti`，访问令牌另带 `token_type` 与 `tid` / `se` / `cv` / `subject_type` 等扩展声明）；已撤销、已过链期限、用户/租户/客户端状态变化或未知的令牌只回 `{"active": false}`；状态无法判定时回 `temporarily_unavailable`。自省不限定令牌归属：同租户任一已认证的机密客户端都可以自省。
- **userinfo**（OIDC Core §5.4 的范围约定）：`sub` 恒返回（用户 ID）；`name` 与 `preferred_username` 需要 `profile`，`email` 需要 `email`，`phone_number` 需要 `phone`，用户资料里为空的字段不出现（2026-12-15 确认）。令牌的范围里没有 `openid` 回 403 `insufficient_scope`；令牌无效（验签失败、已到期、已撤销、状态变化、`iss` 不是当前租户）回 401 `invalid_token`（到期按 `exp` 本身判定，不留时钟偏移窗口），不披露具体原因；核对状态、读取授权记录或用户资料时读不到可信结果（门禁、黑名单或存储故障）一律回 HTTP 503 + `temporarily_unavailable`，响应不带内部异常消息。`client_credentials` 的服务令牌没有对应的 ID 令牌，调用回 401 `invalid_token`。
- **签名密钥与租户隔离**：全平台共用一组 RS256 密钥，全部密钥的公钥进入每个租户的 `jwks`，只有当前密钥（`ACCESS_OAUTH2_SIGNING_ACTIVE_KID`）签发；生成与轮换见[部署基线 §6](../ops/deployment.md#oauth2-protocol-endpoints)。各租户靠 `iss` 与 `tid` 隔离：`iss` 不是当前路径租户的令牌，在本租户端点上一律按无效处理。
- **限流**：`token` 端点按 IP 与「租户编码 + 客户端标识」两个维度限流（场景 `oauth2-token`，配额见[部署基线 §6](../ops/deployment.md#auth-rate-limit)），判定先于客户端认证。超限回 HTTP 429 + `Retry-After`，限流器无法判定回 HTTP 503，响应体都是 `temporarily_unavailable` 的协议错误 JSON。Basic 认证头里的客户端标识按客户端认证的同一规则解码（先 Base64、再按表单编码）：同一客户端换一种百分号写法不另开主体桶；超过列宽（128 个字符）的客户端标识归入一个固定的超长桶，限流键的长度不随输入增长。
- **持久化**：授权记录与同意记录保存在 PostgreSQL（`oauth2_authorization`、`oauth2_authorization_consent`），撤销黑名单在 Redis；过期授权记录由定时任务删除（见部署基线）。存 JWT 的 `access_token_value` 与 `oidc_id_token_value` 两列是 hash 索引（只做等值查找；B-tree 索引项约 2700 字节封顶，范围与受众登记得多的客户端用 4096 位密钥签名时访问令牌会超过它），其余凭据列保持 B-tree。协议面不创建、不使用 Servlet 会话。

<a id="contract-section-6-2"></a>
### 6.2 资源服务器开放路径门禁（T-ACCESS-013）

OAuth2 委托令牌访问业务 API 由显式配置的路径白名单 + 三重门禁控制（**默认拒绝**）：

- 配置：`access.oauth2.resource-paths`（application.yml；默认仅 `/api/access/auth/oauth2/userinfo`；Ant 通配允许；显式配置为全量替换；启动防护禁止覆盖 `/api/access/auth/**` 会话端点（原「内部凭证空间重叠」防护已随 T-ACCESS-042 单命名空间退役，见架构 §6.1），且**业务开放路径必须声明 requiredScopes 与 audience**——缺失启动失败，防配置遗漏静默放行）。
- 每条规则：`path` + `requiredScopes`（令牌 scope 子集校验，独立映射模型——不接入权限判定面）+ `audience`（业务路径强制；userinfo 豁免）+ `clientIds`（可选客户端限定，条目为结构化身份 `tenantId:clientId` 如 `1:trusted-app`——T-ACCESS-097 外评 P2 拍板：client_id 租户内唯一后限定对象是身份不是名字，按已解析客户端行精确比较，他租户同名客户端不通过；条目格式启动 fail-fast 校验）。
- 恒定校验（无需配置）：验签 + 必填 claim（loginId/jti/client_id）+ 撤销黑名单 + 客户端启用动态校验（禁用立即失效 → 401）。门禁不满足 → 403。
- 委托调用绑定 `USER` 上下文（原 `delegatedClientId` 字段在租户审计移除后零消费，已随 T-ACCESS-168 删除）。
- Gateway 侧配套 `gateway.oauth2.passthrough-paths`（外部路径口径，默认空；**仅对 Bearer 三段式 JWT 启用透传**，平台 uuid 会话仍走 Gateway 正常鉴权）透传 Authorization；双侧路径口径差异与部署约束见架构文档 §6。

<a id="contract-section-6-3"></a>
### 6.3 OAuth2 客户端管理（/oauth2/client/*）

创建请求新增 `clientType`（`CONFIDENTIAL` 缺省 / `PUBLIC`），PUBLIC 必须省略 clientSecret，CONFIDENTIAL 仍必须提供密钥并以 BCrypt 存储。类型创建后不可切换；PUBLIC 更新不接受 secret，响应增加 clientType 且始终不返回 secret。DDL 的 client_type/secret CHECK 保证类型与密钥形态一致，旧库按部署规程备份后重建，不自动迁移。

创建必须提供 grantTypes：持久层该列为 NOT NULL，缺省从未能成功保存；入口现明确返回参数校验 400。

**授权类型写校验（T-ACCESS-183）**：创建、以及更新时 `grantTypes` 非 null，拒绝三类取值并返回参数校验 400（`ADMIN_INVALID_PARAM`）——清单为空；含已淘汰的 `password` 或其它不支持的类型；`PUBLIC` 客户端登记 `client_credentials`（公开客户端在令牌端点上无法证明身份）。支持的类型是 `authorization_code`、`client_credentials`、`refresh_token`。存量行不在读路径上改写：不受支持的类型在协议层不映射，全部类型都不可映射的客户端按不存在处理。`authorization_code` 须配回调地址的搭配不在写入时强制。

公开客户端示例：`{clientId:"spa", clientType:"PUBLIC", clientName:"应用", grantTypes:"authorization_code,refresh_token", redirectUris:"https://app.example/callback", scopes:"profile", accessTokenTtl:3600, refreshTokenTtl:604800}`。发起页使用 S256 challenge，换 token 不带 secret，再通过 `/auth/oauth2/refresh` 轮换刷新令牌；整链绝对期限仍按首次授权时的 refreshTokenTtl 冻结，不随轮换延长。


**刷新链期限（T-ACCESS-082，2026-10-06 用户选择 A）**：首次授权以该客户端 `refreshTokenTtl` 固定整条委托链的绝对到期时间。兑换与刷新均只分配剩余时间，访问 JWT 的 TTL 不超过链剩余时间；客户端后续调大 TTL 不延长既有链。到期后须重新授权，不增加全局独立期限配置。

门禁：`ResourceTypeCode.ADMIN_OAUTH2_CLIENT`（类型级 CREATE / 实例级 UPDATE/DELETE）。

| 端点 | 请求 | 响应 | 备注 |
|------|------|------|------|
| `POST /api/access/oauth2/client/create` | `Oauth2ClientCreateReq` | `R<Long>`（新客户端 id） | clientId 租户内唯一（T-ACCESS-097：同租户重复 `CLIENT_ID_EXISTS`，跨租户可同名互不冲突、不泄露占用）；secret BCrypt 存储 |
| `POST /api/access/oauth2/client/update` | `Oauth2ClientUpdateReq` | `R<Void>` | null 不更新；可空三字段沿 §2.7 Clear；secret 更新重新 BCrypt |
| `POST /api/access/oauth2/client/delete` | `IdsReq` | `R<Void>` | 批量软删除 |
| `POST /api/access/oauth2/client/detail` | `IdReq` | `R<Oauth2ClientResp>` | 不返回 clientSecret |
| `POST /api/access/oauth2/client/page` | `Oauth2ClientPageReq` | `R<PageResp<Oauth2ClientResp>>` | 按名称/状态过滤 |

`Oauth2ClientCreateReq`：`clientId`* / `clientType`（CONFIDENTIAL 默认或 PUBLIC）/ `clientSecret`（CONFIDENTIAL 必填、PUBLIC 不传）/ `clientName`* / `grantTypes`*（逗号分隔）/ `redirectUris`（逗号分隔）/ `scopes`（逗号分隔）/ **`audiences`**（逗号分隔资源服务器标识，T-ACCESS-013；配置后签发写入 aud claim）/ `accessTokenTtl`（60-86400）/ `refreshTokenTtl`（60-604800）/ `status`。

`Oauth2ClientResp`：上表字段 + `id` / `tenantId` / `createdAt` / `updatedAt`（不含 clientSecret）。

**密钥写入上限（T-ACCESS-113，2026-10-17 确认）**：CONFIDENTIAL 创建或更新 clientSecret 时，UTF-8 编码长度不得超过 72 字节，超限明确拒绝且不得持久化；字符数不是字节数。不改变现有凭据验密规则或自动轮换旧凭据，只有哈希无法识别历史明文是否超长，曾使用超长值的接入方需主动轮换。PUBLIC 继续禁止携带密钥，更新时省略/null 仍表示不改。实施与验收见任务看板。

新租户不预建 OAuth2 客户端；由租户管理员独立注册。普通管理台登录不依赖客户端记录。

<a id="contract-section-6-4"></a>
### 6.4 租户登录端点族

登录失败留痕见 [§16.2](#contract-section-16-2)：各业务失败点即时输出 `LOGIN_FAILED` 本地 WARN 日志，日志输出不占数据库连接、不改变认证结果；未经业务失败点的提交阶段拒绝由外层补记后原异常继续传播。验密到会话创建的用户行锁边界见[登录审计事务边界](access-service-architecture.md#login-audit-transaction-boundary)（原 T-ACCESS-117 的「事务结束后同步独立写登录日志」已随登录日志表移除，T-ACCESS-164）。Bearer 与浏览器登录共用此编排，线格式不变。

验证码替代通道继续暂缓，当前无法读图用户的限制与重启边界见[登录页设计](frontend/login.md#captcha-accessibility-status)（2026-10-17 确认，Q-068）。

入口限流与校验顺序（T-ACCESS-182，详见[§6](#contract-section-6)）：`captcha` 与两个登录端点先限流——超限 HTTP 429 + `10912` + `Retry-After`，限流器无法判定 HTTP 503，被拒请求不进入业务处理。登录的校验顺序为租户解析 → 验证码 → 临时锁定 → 加载用户并验密 → 租户门禁 → 停用检查 → 签发会话。

| POST 路径 | 请求 | 响应 data |
|---|---|---|
| `/api/access/auth/captcha` | `{}` | `{captchaId,image}` |
| `/api/access/auth/login` | `{tenantCode,username,password,captchaId,captchaCode,clientId?}` | `{accessToken,refreshToken:null,expiresIn,tokenType,userId,username,tenantId,forceResetPwd}` |
| `/api/access/auth/logout` | `{}` + Bearer | null |
| `/api/access/auth/userinfo` | `{}` + Bearer | 既有用户信息响应 |
| `/api/access/auth/user-menu` | `{}` + Bearer | `{menus,roles,permissions}` |

`/api/access/auth/user-menu` 的读取失败语义（[T-ADMIN-038](../archive/2026-12-04/tasks/T-ADMIN-038.md)）：角色、权限码、有效资源访问、类型与资源解析、组织关系任一读取失败时请求失败（按全局异常处理返回，不新增字段与错误码），不返回空角色、空权限码或只含纯展示菜单的成功响应；前端按加载失败处理并提供重试（[登录设计](frontend/login.md#session-permissions)）。同一聚合服务支撑的 `/api/access/user/user-menus` 与 `/api/access/role/my-info` 同口径。

`tenantCode` 必填，严格匹配 `[a-z][a-z0-9-]{0,63}`，通过注册表解析内部租户 ID；停止接受旧 `tenantId` 登录协议。`clientId` 可选，仅作为登录失败留痕日志的来源标签，不校验 OAuth2 注册、不赋予访问权。登录成功要求用户密码正确、用户启用、未临时锁定、租户共享门禁启用且代次匹配。不存在的租户不构造虚拟 tenant_id（失败日志记 `tenantId=null`）。

租户原生 token 的单令牌会话同时保存租户代次、凭据代次和强制改密标记，账号会话镜像数据库当前凭据代次（T-ACCESS-167）。原生请求要求令牌的凭据代次等于账号当前值：改密或密码重置之后仍持旧标记的 token 按会话失效处理。会话与门禁不再绑定 Redis 进程，Redis 重启不再使原生 token 整体失效；旧快照复活会话的防线是部署基线（见[租户生命周期](tenant-lifecycle.md#redis-gate)）。正常原生请求仍只通过 Redis 获取门禁事实，仅门禁记录缺失、无法识别或处于预阻断时回源数据库。

首次改密由后端强制：带强制标记的原生会话只可访问 userinfo、user-menu、logout 与自身 reset-password；非自身重置仍拒绝。强制改密新密码不得等于当前密码。全部密码修改/重置路径（强制改密、普通自助改密、管理员重置、平台重置首管理员）完成后统一撤销该账号全部原生会话，必须重新登录（2026-12-06 阶段一评审用户确认）。尚未改密用户不能签发或使用 OAuth2 委托凭据。

OAuth2 授权码、刷新记录携带签发时租户代次；JWT 使用字符串 `tenant_epoch` claim。兑换、刷新及资源请求同时验证启用状态和代次，缺字段或停用前的旧代次拒绝，恢复后不复活；服务凭证只检查租户启用状态及自身有效性。

<a id="contract-section-7"></a>
<a id="browser-session-contract"></a>
<a id="contract-section-6-5"></a>
### 6.5 网页 HttpOnly 会话（T-ACCESS-109）

原 `/api/access/auth/login` 与 `/api/access/platform-auth/login` 继续返回 Bearer 令牌，供工具和既有调用方使用。自带网页改用下列专用入口；全部 POST + JSON，响应沿用 R 信封。

两个网页登录入口与 Bearer 入口共用同一限流场景、配额与校验顺序（[§6](#contract-section-6)，T-ACCESS-182），HTTP 429 / 503 同样适用。

| 路径 | 请求 DTO | 响应 data |
|---|---|---|
| `/api/access/auth/browser-login` | 复用 `LoginReq`：tenantCode、username、password、captchaId、captchaCode、可选 clientId | `BrowserLoginResp`：sessionId（字符串）、expiresIn（秒）、userId、username、tenantId、forceResetPwd |
| `/api/access/platform-auth/browser-login` | 复用 `PlatformLoginReq`：username、password、captchaId、captchaCode | `PlatformBrowserLoginResp`：sessionId、expiresIn、account（原 PlatformAccountResp） |
| `/api/access/auth/browser-logout` | `{}`（EmptyReq） | null |
| `/api/access/platform-auth/browser-logout` | `{}`（EmptyReq） | null |

网页登录不返回 accessToken/refreshToken。认证值只在 HttpOnly Cookie 中：生产分别为 `__Host-am-tenant` / `__Host-am-platform`，Secure、Path=/、不设置 Domain；回环 HTTP 使用 `am-local-tenant` / `am-local-platform`。现行实现两类 Cookie 均为 `SameSite=Strict`；按 2026-12-12 阶段三 OAuth2 授权码定案（随 `T-ACCESS-184` 落地，见[浏览器会话设计](browser-session-authentication.md)），平台 Cookie 维持 `SameSite=Strict`，租户 Cookie 调整为 `SameSite=Lax` 以支持第三方应用跨站顶层 `GET` 跳转至 `/oauth2/{tenantCode}/authorize`。期限取原生会话的 expiresIn，不改变服务端绝对/闲置过期及密码、租户门禁。

网页请求显式携带 `X-AM-Browser-Request: 1`；Cookie 业务请求与注销还携带登录响应的 `X-AM-Session: <sessionId>`。sessionId 为与原生 token-session 绑定的不可预测上下文/CSRF 标记，单独不能认证或注销。登录、Cookie 认证与注销均校核受信 Origin（缺失时严格校核 Referer），允许列表由两服务同值的 `accessmesh.browser-session.allowed-origins` / `ACCESS_BROWSER_ALLOWED_ORIGINS` 提供；来源不可信、缺失或格式错误为 HTTP 403。只支持已有同源部署，本地 HTTP 仅限回环主机。

同身份域 Cookie 与显式 Bearer 混用返回 HTTP 400；另一个身份域的 Cookie 不构成混用。Cookie/标记缺失或不匹配返回 HTTP 409、code=90002，不能回退为另一身份。正常凭据校核后继续既有认证、权限及门禁，不因进入 Cookie 通道改变业务授权。标准 OAuth2 令牌、原生 Bearer 登录及服务凭证通道保持各自认证协议。

注销仅作用于通过 Cookie 与标记共同校核的原会话；不接受账号 ID 或普通标记单独授权注销。注销响应不写 Set-Cookie，避免迟到响应删除新登录。前端立即清除旧页面和可读活动会话，失败提示“服务器尚未确认退出”；不后台补注销、不保存独立注销凭据，未成功注销的旧会话按原期限结束。残留 Cookie 不能使已清除活动元数据的新版网页恢复旧身份。完整隔离与升级规则见[浏览器会话设计](browser-session-authentication.md)。

## 7. user 能力（用户管理）

**orgType 迁移（T-API-011，破坏性变更）**：用户分页、用户详情以及用户组织列表的 OrgBrief.orgType 统一返回 JSON 数字（组织 1、岗位 2），不再返回字符串 `"1"`/`"2"`。组织族原有数字线格式不变。消费者应将 String 类型改 Integer/number 并移除字符串比较；可缺失组织仍保留 null。普通列表默认页大小统一 20，完整枚举每批上限 200，按 hasNext 继续取数。前端领域常量统一入口 `frontend/src/constants/access.ts`，测试夹具与展示说明允许保留字面值。
<a id="contract-section-7-1"></a>
### 7.1 `POST /api/access/user/page` 🔧

**目的**: 默认组织树身份目录视角下的用户分页查询. 用于「组织与用户」页左侧选中组织或岗位后的用户列表.

**请求 DTO**: `UserPageReq` (`record`)

| 字段 | 类型 | 必填 | 说明 |
|------|------|------|------|
| `pageNum` | `Integer` | 否 | 默认 1, 最小 1 |
| `pageSize` | `Integer` | 否 | 默认 20, 范围 1-200 |
| `sort` | `String` | 否 | 形如 `"createdAt,desc"` |
| `username` | `String` | 否 | 模糊匹配 (默认树范围内) |
| `name` | `String` | 否 | 模糊匹配 |
| `phone` | `String` | 否 | 模糊匹配 |
| `email` | `String` | 否 | 模糊匹配 |
| `status` | `Integer` | 否 | 1=启用, 0=停用（与 DDL `sys_user.status` 一致） |
| `orgId` | `Long` | 否 | 选中组织/岗位 ID; 不传时返回操作者在默认树内可见的全部用户; 传时仅返回直接挂在该组织 (含子树, 视实现决策) 的成员 |

**响应 DTO**: `PageResp<UserPageItemResp>`, `items[]` 字段:

`UserPageItemResp`:

| 字段 | 类型 | 说明 |
|------|------|------|
| `id` | `Long` | sys_user.id |
| `username` | `String` | 登录账号 |
| `name` | `String` | 显示名 |
| `phone` | `String` | |
| `email` | `String` | |
| `status` | `Integer` | 1=启用, 0=停用（与 DDL `sys_user.status` 一致） |
| `orgs` | `List<OrgBrief>` | 用户所属组织简表 |
| `createdAt` | `LocalDateTime` | |

`UserPageItemResp.OrgBrief`:

| 字段 | 类型 | 说明 |
|------|------|------|
| `orgId` | `Long` | sys_org.id |
| `orgName` | `String` | |
| `orgType` | `Integer` | 数字线格式（D14 拍板统一 Integer，2026-10-06 与 §8.7 及迁移注记互恰；旧「String 字典编码/Phase 2 决策」口径已取代） |
| `isPrimary` | `boolean` | 是否主组织 |

**门禁**: `USER:VIEW` 类型级 + 默认树可见范围裁剪 (操作者只能看到默认树中其有 `ORG:VIEW` 的子树成员).

**同步动作**: 无 (只读)

**错误码段**: 10001-10099 (用户查询)

**当前差距 (来自 api-gap-analysis，已归档 `docs/archive/2026-06-21/`)**: 需要明确语义为"默认组织树身份目录查询"; 区别于添加组织成员时的候选用户查询 (后者改用 §7.2 `/api/access/user/member-candidates`). 该差距已由 admin-service 实现收口。

**验收要点**:
- 操作者无 `USER:VIEW` 时返回空列表 + `code=200` (不抛 SecurityException).
- 操作者在默认树中无任一可见组织时返回空列表.
- `orgId` 落在非默认树时返回 `BizException(ErrorCode.ORG_NOT_IN_DEFAULT_TREE)`; 该接口语义只服务身份目录视图.

<a id="contract-section-7-2"></a>
### 7.2 `POST /api/access/user/member-candidates` 🔧

**目的**: 给非默认组织/岗位添加成员时, 查询候选用户. 候选范围 = 默认组织树中操作者可见 ∩ 排除目标组织已有成员.

**请求 DTO**: `MemberCandidatesReq` (`record`, 新增)

| 字段 | 类型 | 必填 | 说明 |
|------|------|------|------|
| `targetOrgId` | `Long` | 是 | 目标组织/岗位 ID (用户即将被加入的组织, 通常属于非默认树) |
| `pageNum` | `Integer` | 否 | 默认 1 |
| `pageSize` | `Integer` | 否 | 默认 20, 范围 1-200 |
| `keyword` | `String` | 否 | 关键字 (按 username/name/phone/email 模糊匹配) |

**响应 DTO**: `PageResp<MemberCandidateItemResp>`

`MemberCandidateItemResp`:

| 字段 | 类型 | 说明 |
|------|------|------|
| `id` | `Long` | sys_user.id |
| `username` | `String` | |
| `name` | `String` | |
| `avatar` | `String` | 可选 |
| `primaryOrgName` | `String` | 默认树主归属组织名, 便于识别 |
| `alreadyAssigned` | `Boolean` | 固定 false (服务端已过滤; 字段保留用于一致性) |

**门禁**: 与 `user-org/assign` 同权的成员动作码（T-ORG-003，F005 修复）——先验证目标组织存在（`ORG_NOT_FOUND`），再按目标 orgType 经 `OrgOperationCodeMapper.resolveForUserOrg` 解析：普通组织 `ORG:MANAGE_MEMBER@targetOrgId`、岗位 `ORG:ASSIGN_POSITION_USER@targetOrgId`（实例级）。不再要求 `ORG:UPDATE`（成员动作权与组织结构编辑权解耦，v1.4 口径）。

**同步动作**: 无 (只读)

**错误码段**: 10100-10119

**当前差距**: 无——后端独立接口已实现（`POST /api/access/user/member-candidates`，语义为默认树身份目录候选查询）；前端 api 函数已新增并接入岗位挂人选择器（T-FE-015 收口 2026-08-31，`getMemberCandidates`——`alreadyAssigned` 后端恒 false，占用过滤由调用方本地完成）.

**验收要点**:
- 候选集**严格**来自默认树中操作者具备 `ORG:VIEW` 的组织范围内的用户; 不暴露全租户用户.
- 必须排除目标组织已通过 `sys_user_org` 直接关联的用户.
- `targetOrgId` 不存在或已删除时抛 `BizException`（存在性校验先于门禁判权，T-ORG-003——不存在/他租户目标返回 `ORG_NOT_FOUND(10101)`，与"存在但无成员动作权"的 403 可区分，与 set-primary/remove 既有同序形态一致）.

<a id="contract-section-7-3"></a>
### 7.3 `POST /api/access/user/create` 🔧

带 orgId 的一步挂载使用目标组织/岗位的成员管理操作（MANAGE_MEMBER / ASSIGN_POSITION_USER），并保留 USER:CREATE；不再额外要求组织编辑 UPDATE。默认树范围、事务和投影约束保持（T-ORG-005，2026-10-04 确认）。

**目的**: 在默认组织树身份目录中新建用户; 可选一步完成组织挂载. 系统生成随机初始密码, 仅本次响应返回.

管理台新增用户表单必须明确选择默认树普通组织，再携带 orgId 一步创建并挂载；未选组织不发送创建请求，避免成功后用户落在身份目录外。API orgId 可选的边界保持。

**请求 DTO**: `UserCreateReq` (现有)

字符串长度上限按 `sys_user` 列宽校验：username 64、name 128、phone 32、email 128；超长返回 HTTP 400 / 90001（T-ADMIN-033）。

| 字段 | 类型 | 必填 | 说明 |
|------|------|------|------|
| `username` | `String` | 是 | 登录账号, 租户内唯一；最长 64 字符 |
| `name` | `String` | 是 | 显示名；最长 128 字符 |
| `phone` | `String` | 否 | 最长 32 字符 |
| `email` | `String` | 否 | 最长 128 字符 |
| `status` | `Integer` | 否 | 默认 1 (启用)；1=启用, 0=停用（T-ACCESS-021 修正：原文「0=正常,1=禁用」与 DDL/启停接口语义矛盾）；仅接纳 0/1，其它值抛 `BizException(INVALID_PARAM)`（T-ADMIN-022 收口：create 为 status 写入口，与 update/enable 同口径） |
| `orgId` | `Long` | 否 | 创建时一步完成挂载; **必须**属于默认组织树, 否则抛 `BizException(ORG_NOT_IN_DEFAULT_TREE)` |
| `primaryOrg` | `Boolean` | 否 | 仅当 `orgId` 非空时生效, 默认 true |

**响应 DTO**: `UserCreateResp`

| 字段 | 类型 | 说明 |
|------|------|------|
| `id` | `Long` | 新用户 ID |
| `initialPassword` | `String` | 系统生成的随机初始密码明文, **仅本次返回** |

**门禁**: `USER:CREATE` 类型级；若带 orgId，按目标类型检查 `ORG:MANAGE_MEMBER` / `ORG:ASSIGN_POSITION_USER` 实例级权限。

**投影动作**:
1. 主事务: INSERT `sys_user` (+ 可选 INSERT `sys_user_org`)
2. `LocalProjectionDomainService.upsertAdminUser`
3. 若带 `orgId`: `bindUserOrg`
4. 缓存失效仅在提交后发生

**错误码段**: 10120-10149

**当前差距**: 默认树校验与初始密码返回已由实现覆盖；内部 ID 不再回填前端。

**验收要点**:
- `username` 在租户内重复时抛 `BizException(USERNAME_DUPLICATED)`.
- `orgId` 非默认树时抛 `BizException(ORG_NOT_IN_DEFAULT_TREE)`.
- `initialPassword` 必须非空且强度满足策略 (8-32 位, 可配置).
- 管理事实与投影必须同事务；任一失败整体回滚.

<a id="contract-section-7-4"></a>
### 7.4 `POST /api/access/user/update` ✅

**目的**: 更新用户基本资料. 状态字段可写但建议改用 `/api/access/user/enable` 启停一体；状态改为停用时与该接口停用同款，事务提交后吊销该用户的原生会话（T-ACCESS-170）.

**请求 DTO**: `UserUpdateReq`

name、phone、email 长度上限分别为 128、32、128；null 保留原值，清空协议及已有空白约束不变，超长返回 HTTP 400 / 90001（T-ADMIN-033）。

| 字段 | 类型 | 必填 | 说明 |
|------|------|------|------|
| `id` | `Long` | 是 | sys_user.id |
| `name` | `String` | 否 | 最长 128 字符 |
| `phone` | `String` | 否 | 空白拒绝 400（90001）——清空唯一通道 `phoneClear`（T-API-004）；最长 32 字符 |
| `email` | `String` | 否 | 空白拒绝 400（90001）——清空唯一通道 `emailClear`（T-API-004）；最长 128 字符 |
| `status` | `Integer` | 否 | 1=启用, 0=停用；仅接纳 0/1，其它值抛 `BizException(INVALID_PARAM)`（T-ADMIN-022 语义收口，与 DDL `sys_user.status` 单一口径） |
| `phoneClear` | `Boolean` | 否 | true=清空 phone 为 NULL（真实落库，`uk_user_phone` 部分唯一索引排除 NULL，多用户同清不冲突）；与 `phone` 同传 400 拒绝；false/缺省无清空作用（T-API-004/U006 拍板） |
| `emailClear` | `Boolean` | 否 | true=清空 email 为 NULL；与 `email` 同传 400 拒绝；false/缺省无清空作用 |

**响应**: `R<Void>`

**门禁**: `USER:UPDATE@id` (实例级，仅非自身——档案字段自我豁免保留，T-PERM-067 Q-002 收窄)；`status` 变更无论自身与否均查 `USER:ENABLE@id`（启停分权——T-ACCESS-034 外评处置补齐，对齐 perm 轨 §7.8 字段分档与 `/api/access/user/enable` 门禁，防仅持 UPDATE 旁路启停；T-PERM-067 起自身 `status=0` 对齐 `/api/access/user/enable` 硬拒 `CANNOT_DISABLE_SELF`——此前自身全免旁路该硬禁，自身 `status=1` 须持 `USER:ENABLE`).

**投影动作**: 同事务 `upsertAdminUser`（名称/状态变化一并投影）。

**错误码段**: 10150-10169

**验收要点**: 投影与管理事实同事务提交；回滚不发布缓存失效。

<a id="contract-section-7-5"></a>
### 7.5 `POST /api/access/user/delete` 🔧

**目的**: 批量软删除用户. 高危身份目录操作, 仅默认组织树管理员可执行.

**请求 DTO**: `IdsReq`

| 字段 | 类型 | 必填 | 说明 |
|------|------|------|------|
| `ids` | `List<Long>` | 是 | sys_user.id 列表 |

**响应**: `R<Void>`

**门禁**: `USER:DELETE` 实例级批量 (`checkBatchInstanceLevel(USER, ids, DELETE)`) + 默认树边界二次校验 (操作者必须在每个目标用户的默认树主归属子树下具备可见性——ORG:VIEW 裁剪口径, 同 §7.2 候选范围机制, T-ORG-003 校准).

**投影动作** (整批):
1. 主事务: 软删 `sys_user`, 级联软删 `sys_user_org`
2. 批量 `unbindUserOrg`
3. `ProjectionCleanupDomainService.cleanupUserProjections`: 同事务回收指向 USER 投影行的目标侧授权行及其 `depend_on` 子权限, 软删 `abstract_user`、`user_role` 绑定与 USER 投影行, 登记受影响角色/服务失效 (T-ACCESS-170)
4. 事务提交后逐个 `StpUtil.logout(userId)` 吊销原生会话; 事务回滚不登出, 单个登出失败只告警 (T-ACCESS-170)

**错误码段**: 10170-10189

**当前差距**: 默认树边界校验由 `UserWriteAppService` 执行。

**验收要点**:
- 批量中任一用户不在操作者默认树可管范围抛 `BizException(NOT_IN_DEFAULT_TREE_SCOPE)`, 整批回滚.
- 软删后 `username` 在租户内可被新用户复用 (业务策略, 与现状一致).
- 不允许删除当前操作者本人 → `BizException(CANNOT_DELETE_SELF)`.

<a id="contract-section-7-6"></a>
### 7.6 `POST /api/access/user/enable` 🔧

**目的**: 批量启用/停用用户 (启停一体, 管理员手工启停). `status=1` 启用, `status=0` 停用. 高危生命周期操作.

> 设计决策: 启停**不**拆为 `/api/access/user/enable` + `/api/access/user/disable` 双接口, 沿用现有 `UserUpdateStatusReq(ids, status)` 形态; 在 AppService 内部按 `status` 动态选择门禁操作码 (`ENABLE` vs `DISABLE`).
>
> **status 语义单一口径（T-ADMIN-022）**: `sys_user.status` 仅 0(停用)/1(启用)；登录失败临时锁定不落库（Redis 失败计数键剩余 TTL 即锁定时长，键过期自动恢复），历史 `status=2` 已删除。

**请求 DTO**: `UserUpdateStatusReq`

| 字段 | 类型 | 必填 | 说明 |
|------|------|------|------|
| `ids` | `List<Long>` | 是 | 用户 ID 列表 |
| `status` | `Integer` | 是 | 1=启用, 0=停用 |

**响应**: `R<Void>`

**门禁**:
- `status=1`: `USER:ENABLE` 实例级批量
- `status=0`: `USER:ENABLE（toggle）` 实例级批量
- 加默认树边界二次校验 (与 §7.5 同).

**投影动作** (整批):
1. 主事务: UPDATE `sys_user.status`
2. 启用/停用同步 USER 投影状态（批量形态）
3. 停用: 事务提交后逐个 `StpUtil.logout(userId)` 吊销原生会话 (T-ACCESS-170)

**错误码段**: 10190-10209

**当前差距**: 门禁码按 status 派发与默认树二次校验由 `UserWriteAppService` 执行。

**验收要点**:
- 不允许停用操作者本人 → `BizException(CANNOT_DISABLE_SELF)`.
- 非默认树成员管理员调用此接口必须被门禁拦截 (因其无 `USER:ENABLE`（启停共用一码，v1.4 DISABLE 已并入）).

<a id="contract-section-7-7"></a>
### 7.7 `POST /api/access/user/reset-password` 🔧

**密码校验接受边界**：强制改密页拒绝纯空白密码；后端共享 DTO 暂不补 `@NotBlank`，因为管理端可选 newPassword 通道存在独立语义。该选择不代表服务端已拒纯空白；改变共享 DTO 必须先核实两类消费者，不能把前端规则扩大成后端既有契约。[来源](../archive/2026-09-26/decision-registry-before.md)（原第 126 行）。

**目的**: 管理员重置用户密码. 不传 `newPassword` 时由系统生成随机密码, 明文仅本次返回. 高危生命周期操作.

**请求 DTO**: `ResetPasswordReq`

| 字段 | 类型 | 必填 | 说明 |
|------|------|------|------|
| `userId` | `Long` | 是 | |
| `newPassword` | `String` | 否 | 长度 8-32 且 UTF-8 字节 ≤72（T-PERM-110）; 不传则系统生成 |

**响应 DTO**: `ResetPasswordResp`

| 字段 | 类型 | 说明 |
|------|------|------|
| `newPassword` | `String` | 生效的密码明文, **仅本次返回** |

**门禁**: `USER:RESET_PASSWORD@userId` 实例级 + 默认树边界二次校验（均仅非自身；自身路径为自助改密通道免门禁——T-PERM-067 Q-002 定位保留，旧密码验证另立任务）.

**Gateway 放行（T-GW-009，2026-09-19 定案⑤）**: 本端点在 Gateway 匿名白名单会话入口族内（精确清单见 `services/gateway.md` 匿名白名单行）——Gateway 不做接口级鉴权。背景：Gateway 快照条目仅由 API 类型 ACCESS 位派生、实例授权只种子给管理用功能角色（绑首管理员），forceResetPwd 阻断人群（普通用户）不经白名单放行经 Gateway 必 403。服务层门禁不变：Sa-Token 登录校验（`StpUtil.getLoginIdAsLong`，未登录拒绝）+ 自身路径豁免 / 非自身 `USER:RESET_PASSWORD` 实例级（T-PERM-067 语义零改动）。前端强制改密闭环（T-FE-046）的前置.

**重置密码复杂度（T-ACCESS-083）**：管理员重置与自助改密共用同一服务入口，密码须 8–32 位且至少包含一个英文字母及一个数字；复杂度不足返回 HTTP 200 + `10010 PASSWORD_TOO_WEAK`。原 DTO 长度校验保留（不合法长度 HTTP 400），管理员省略 newPassword 时的随机密码生成通道保留；本条不修改旧密码登录验证或强制所有历史密码立即重设。

**密码 UTF-8 字节上限（T-PERM-110）**：BCrypt 仅参与前 72 字节，字符数规则通过的全角密码（24 汉字+字母+数字 = 74 字节）尾部差异会被静默忽略。全部密码写入口（本端点、平台 `/platform/change-password`、平台首装 `ACCESS_PLATFORM_ADMIN_PASSWORD`）统一先拒超限输入：HTTP 200 + `10013 PASSWORD_TOO_LONG`（先于 10010 判定）；离线恢复工具 `tools/ops/PasswordHash.java` 同步该边界。历史超限密码不回溯——登录验证两侧同样截断比对，仍可正常登录。

**会话吊销与凭据代次（T-ACCESS-082；T-ACCESS-167 / T-ACCESS-168 统一口径）**：每次成功的密码写入（含非自身重置、强制首次改密与普通自助改密）均在同一写事务内把 `sys_user.credential_version` 加一，同步账号会话里镜像的当前凭据代次，并调用 `StpUtil.logout(userId)` 登出该账号全部租户原生会话；Redis 写入失败则数据库事务回滚，不返回成功。强制首次改密必须使用不同密码。OAuth2 旧链仍因密码代际变化而失效。Redis 会话操作与数据库并非分布式事务：若后续数据库提交失败，已登出的会话不恢复，用户重新登录即可。

<a id="password-reset-concurrency"></a>
**重置并发边界（T-ACCESS-119，2026-10-18 确认）**：通过身份及原有权限门禁后，重置入口对目标账号获取 Redis 非等待锁；锁已被其他请求持有时返回 HTTP 200 + `10015 PASSWORD_RESET_IN_PROGRESS`，不修改密码、不吊销会话。锁先于可能阻塞的目标行锁获取，持有至事务提交或回滚。租户内本端点与平台 `tenant/reset-admin-password` 对同一租户用户共用锁；`platform-account/reset-password` 使用独立平台账号命名空间。Redis 取锁异常不得跳锁继续写，仍按技术异常处理，不伪装成重置冲突。原有数据库行锁和会话吊销语义保持。

**密码交付限制**：事务完成后允许再次重置；后一次成功重置会使前次密码失效，包括前次响应仍在网络传输的情况。响应不保证交付时仍为最新密码，不引入领取确认、冷却窗口或自动重试。前端保留同页面防重入，冲突显示服务端原因，密码展示说明再次重置会使该密码失效。Redis 故障/锁续期边界见[服务架构](access-service-architecture.md#password-reset-lock)。

取锁等待中的线程中断按技术失败处理，不返回 10015；不会取消并遗失可能成功的获取结果，迟到取得的锁先尝试释放并等待结果，再失败退出，业务写入不继续。该实现边界见[公共事务锁中断处理](access-service-architecture.md#transaction-lock-interruption)（T-ACCESS-120）。

<a id="admin-force-logout-status"></a>
**独立强制下线交付边界（2026-10-17 用户确认 K1）**：继续暂缓管理员“不修改密码、单独终结目标用户登录”的入口（Q-068）。现有非自身重置密码的全部租户原生会话吊销与 OAuth2 密码代际失效保持；本次不新增会话列表、指定设备或全设备强制下线接口。将来启动时，须先明确会话范围、OAuth2 凭据处置及操作者权限。

**登录串行化（2026-10-06 拍板：行锁串行化）**：`/auth/login` 由外层编排包裹独立登录事务（T-ACCESS-117），用户读取走行锁（`selectByUsernameForUpdate`，FOR UPDATE 持续到提交），与本端点的 UPDATE 行锁互斥——重置与在途登录交错时其一必然看到对方已提交结果：重置先提交则旧密码按新哈希校验失败，登录先提交则后续重置按既有吊销规则处理该次已签发的会话。关闭批次评审发现（2026-10-06，codex）的「在途旧密码登录在重置吊销后建立新会话」窗口；互斥语义由 `UserLoginRowLockPgIT` 在真实 PG 锁定。锁持有期间占用数据库连接，该读法仅用于登录关键段。

**同步动作**: 密码不进入权限投影。 重置成功后 `sys_user.force_reset_pwd` 置位口径（T-PERM-067 外评 claude P3 处置，2026-09-14）：非自身重置（密码经管理员之手）置 `true`——DDL 语义「管理员重置后须改密」（T-ADMIN-022，前端强制改密阻断据此闭环——T-FE-046 起登录后由路由守卫阻断至改密页，登录页 warning 口径已退役）；自身自助改密置 `false`——用户亲手完成改密（密码经响应当即已知），与归档设计「修改个人密码成功后置 false」口径回归（此前一律置 true 且全仓无清除通道，自助改密后「初始密码」提示永久失真）.

**错误码段**: 10210-10229

**当前差距**: 无——`newPassword` 可选 + `ResetPasswordResp` 返回 + 非自我修改时默认树边界二次校验（`validateUsersInDefaultTreeScope`）均已实现.

**验收要点**:
- 操作者本人重置自己密码**复用本接口**（自助改密通道，T-PERM-067 Q-002 定位：自身路径免门禁；旧句「走另外的『修改密码』接口」所指接口从未实现，已证伪删除）.
- 自定义 `newPassword` 不满足策略时抛 `BizException(PASSWORD_TOO_WEAK)`.


<a id="contract-section-7-8"></a>
### 7.8 perm 家族主体端点（/api/access/abstract-user/*）

本地可登录账号应经 `/api/access/user/create` 创建（包含凭据、初始密码和本地主体投影）；下列 abstract-user/create 面向权限主体登记，不产生租户可登录账号，不应作为管理台新增用户入口（指引句归属 §7.8——2026-10-06 逐任务评审排版修正，段落随标题归位）。

| 接口                                              | 说明                     |
| ------------------------------------------------- | ------------------------ |
| `POST /api/access/abstract-user/list`               | 查询主体列表             |
| `POST /api/access/abstract-user/detail`             | 查询主体详情             |
| `POST /api/access/abstract-user/create`             | 创建权限主体（不创建本地登录账号）     |
| `POST /api/access/abstract-user/sync`               | 幂等同步外部主体         |
| `POST /api/access/abstract-user/full-sync`          | 按 scope 全量校准外部主体 |
| `POST /api/access/abstract-user/update`             | 更新主体                 |
| `POST /api/access/abstract-user/remove`             | 删除主体，支持批量       |

> 主体 `sync`/`full-sync` 为外部事实源同步通道端点，契约详见 §19.4（主体、角色、用户角色同步接口）；`detail`/`list`/`create`/`update`/`remove` 为管理端点（DTO 名 `AbstractUser*`，T-ACCESS-033 裁决 1 改名消歧，JSON 契约零变化）。

**管理端点门禁（T-ACCESS-034 USER 轨细粒度化，唯一权限语义变更）**：

| 接口 | 门禁 | 口径 |
|---|---|---|
| `abstract-user/create` | `USER:CREATE` 类型级 | 保留主体类型守卫（LOCAL_USER 等保留键拒绝） |
| `abstract-user/update` | **字段分档实例级**（`resource_entity(USER).code = subjectId`）：name/extra 变更查 `USER:UPDATE`、`enabled != null` 查 `USER:ENABLE` | 组合字段须同时通过全部涉及的操作码（防 UPDATE 绕过启停分权）；自身档案字段豁免保留、`enabled` 变更不豁免（自身也须持 `USER:ENABLE`——T-PERM-067 Q-002 收窄；生产面操作者==目标必被 LOCAL_USER 投影守卫先拒，该分支为死分支语义统一）；空 patch（仅 userId 无任何业务字段）经 Bean Validation 拒绝 **90001**（HTTP 400，`@AssertTrue` 至少一个业务字段——堵无门禁落点的无条件写副作用；extraClear=true 是合法业务载荷计入，T-API-004）；extra 补 `extraClear` 显式清空（T-API-004，§2.7 统一协议——空白拒绝 400、与 extra 同传拒绝、true 经 UpdateEntity 真实落 NULL） |
| `abstract-user/remove` | `USER:DELETE` 实例级批量（getDeniedResourceCodes，任一拒绝整批拒绝） | 全量目标走门禁（含操作者自身——T-PERM-067 删除 nonSelfUserIds 静默剔除特例，对齐 admin 轨 CANNOT_DELETE_SELF 硬禁口径）；LOCAL_USER 目标拒绝（投影守卫，生产面批量含自身必被先拒）；软删主体行与 `user_role` 绑定后，经 `ProjectionCleanupDomainService.cleanupSubjectUserProjections` 同事务回收指向被删主体 USER 投影行的目标侧授权行及其 `depend_on` 子权限（行上内联条件随行消亡），再软删投影行（T-ACCESS-170；此前只软删投影行、授权行残留）；取锁顺序为主体事务锁 → RESOURCE_ENTITY，均先于入口内首次读取 |

> USER:MANAGE 操作已退役（DDL 种子删除）。bootstrap 固定图 USER 段本无 MANAGE 操作——旧实现下空库首管理员经 update/remove 恒拒（死锁），换绑后**由拒转放行是预期行为变化**（FirstAdminUserTrackPgIT 正向锁）。粗细统一仅 USER 一处；ROLE/RESOURCE 等类型的 MANAGE 惯例维持。

<a id="contract-section-8"></a>
## 8. org 能力（组织与用户-组织关系）
<a id="contract-section-8-1"></a>
### 8.1 `POST /api/access/org/tree` ✅

**父级名称（T-ACCESS-065 子项③，2026-10-04 确认）**：OrgResp 增加 `parentOrgName`，树、分页和详情统一携带当前允许展示的父级名称；缺省表示无父或不可展示。批量响应使用批量组装，不依赖前端当前树过滤；前端根据 parentOrgId 区分真正根节点与不可见父级，不能把缺父名显示成「根组织」。本字段不扩大组织可见范围。

**目的**: 返回组织层级树（按树配置子树裁剪，顶层为配置根单根）. 入参 `operationCode` 控制语义: `VIEW`=可视范围, `CREATE`=作为新增用户挂载点 (限默认树). `includePositions=true` 返回组织+岗位一体树（T-ADMIN-021，2026-09-03 全字段落地）.

**请求 DTO**: `OrgQuery`（T-ADMIN-021 起全字段落地，含原债务① `operationCode`/`treeConfigId`）

| 字段 | 类型 | 必填 | 说明 |
|------|------|------|------|
| `operationCode` | `String` | 否 | `VIEW` 或 `CREATE`; 不传时按 `VIEW` 处理；非法值 → `INVALID_PARAM`(10008)。门禁按 `OrgOperationCodeMapper.resolve(orgType, operationCode)` 组合分发（orgType=1+CREATE → `ORG:CREATE`；orgType=2+VIEW → `ORG:VIEW_POSITION`）。**`includePositions=true` 时仅支持 `VIEW`（P2-1：CREATE + 混合树 → 10008——岗位裁剪固定检查 VIEW_POSITION，CREATE 混合树会形成 CREATE+VIEW_POSITION 混合门禁；CREATE 场景保持 `orgType=1` 单类型树，不需要岗位节点）；`CREATE` 与 `treeConfigId` 同传 → 10008（CREATE 限默认树，T-ADMIN-021 用户决策）** |
| `treeConfigId` | `Long` | 否 | 组织树配置 ID；不传 = **默认树（is_default）子树**（契约字面，T-ADMIN-021 用户决策——多树租户下其他树必须显式传 id 才可见；无默认配置 → `ORG_TREE_CONFIG_NOT_FOUND`(11001) fail-closed，对齐 resolver 禁止静默 fallback 口径）；显式传 → 该配置 `root_org_id` 为根的子树（不存在 → 11001；根组织已删 → `ORG_TREE_ROOT_NOT_RESOLVED`(11002)）；`CREATE` 时禁止传 |
| `orgName` | `String` | 否 | 模糊匹配（树剪枝语义：保留自身或后代命中的节点及其祖先链，与前端树过滤一致；T-ADMIN-021 修正原死参数——实现先前忽略本字段） |
| `orgType` | `Integer` | 条件必填 | 1=组织, 2=岗位（**值域白名单：非 1/2 → `INVALID_PARAM`(10008)**）；**`includePositions != true` 时必填**（缺失 → `ORG_TYPE_REQUIRED`，保留现有业务码；后端 `treeOrgs` 按 orgType 分发 `VIEW/VIEW_POSITION` 门禁，放开空值会在单一门禁下返回全部类型，P1-2）；**`includePositions=true` 时忽略本字段（一体树语义，岗位裁剪由 hasTypeLevel 独立门控）**。注：orgType 过滤为**节点级内存过滤**（根不豁免）——orgType=2 无 parentOrgId 时**恒为空树**（根组织被类型过滤剔除），岗位树形态统一走 `includePositions` 混合树（已知边界，非缺陷） |
| `includePositions` | `Boolean` | 否 | **T-ADMIN-021 已实现（2026-08-01 评审 P1-6）**；默认 `false` 行为与现状完全一致；`true` 时返回组织+岗位一体树：岗位（orgType=2）作为所属组织（orgType=1）的**子节点**挂入同一树（岗位自身无下级），**忽略 `orgType` 单类型过滤** |
| `status` | `Integer` | 否 | 节点级内存过滤（根不豁免）：根不匹配 status 时顶层即空，配合 `parentOrgId` 透视可取匹配节点 |
| `parentOrgId` | `Long` | 否 | 用于在配置子树内再取该节点子树（不在子树范围内 → 空结果，过滤语义不报错；T-ADMIN-021 修正原死参数）; 一般不与 `treeConfigId` 同时使用 |

**响应（P1-3 定稿，T-ADMIN-021 已落地）**: `R<ItemsResp<OrgResp>>`，`data.items[]`（复用 perm-common 泛型 `ItemsResp{ items: List<OrgResp> }`，与 `/api/access/user-role/view` 同款——T-ADMIN-021 用户决策，原定稿命名的 `OrgItemsResp` 类不再新建，线格式不变）；**唯一形状，不再返回裸数组**（历史直返 List 已废弃）

`OrgResp`:

| 字段 | 类型 | 说明 |
|------|------|------|
| `id` | `Long` | |
| `orgType` | `Integer` | 1=组织, 2=岗位 |
| `orgName` | `String` | |
| `parentOrgId` | `Long` | null=顶级 |
| `parentOrgName` | `String` | 父组织名称（无父或父级不可见时为 null） |
| `code` | `String` | |
| `status` | `Integer` | 0/1 |
| `sort` | `Integer` | |
| `createdAt` | `LocalDateTime` | |
| `updatedAt` | `LocalDateTime` | |
| `children` | `List<OrgResp>` | 树形 |

（phone/email 行删除：sys_org 无联系方式字段，OrgResp 早已不含——T-ADMIN-021 核对修正）

**门禁**: 类型级，`OrgOperationCodeMapper.resolve(orgType, operationCode)` 组合分发（单一事实源）；`includePositions=true` 时组织轨固定 `ORG:VIEW`，岗位轨独立门控（见下）.

**岗位节点裁剪（T-ADMIN-021 已实现）**: `includePositions=true` 时，岗位节点（orgType=2）按调用者岗位权限**后端裁剪**——调用者仅具备 `ORG:VIEW`（无 `ORG:VIEW_POSITION`）时响应不包含任何岗位节点；裁剪判定用非抛出入口 `AdminPermissionValidator.hasTypeLevel(ORG, VIEW_POSITION)`（**仅引擎成功响应且明确拒绝返回 false；本地权限引擎**技术故障**抛 `SystemException`(99999) 向上（技术故障不复用 SecurityException——全局映射 403 与故障语义矛盾）；操作者**主体缺失**抛 `SecurityException`(403)（T-ACCESS-052 与 checkAndThrow 同一定性，可感知拒绝非故障），统一响应业务码标识故障，不得静默降级为裁剪后的树**，P2-1；不复用 SecurityException——全局映射 403 与故障语义矛盾）。前端隐藏不作为安全边界。

**同步动作**: 无.

**当前差距**: 无——T-ADMIN-021（2026-09-03）销账：① `OrgQuery` 补齐 `operationCode`/`treeConfigId`（含 CREATE 冲突拒绝与非法值 fail-closed）+ orgType 值域白名单；② 响应 `{items:[...]}` 包装落地（`ItemsResp<OrgResp>`）；③ `orgName`/`parentOrgId` 原死参数修正为真实过滤；④ OrgResp 表格 phone/email 陈旧行删除；⑤ 根存在性守卫（11002）基于未过滤全量——仅根真缺失/软删时触发，orgType/status 为节点级内存过滤（设计定案：过滤即过滤，根不豁免）。回归锁定以 `OrgTreeIncludePositionsPgIT`（否定性裁剪/故障 99999/兼容/多树/参数拒绝/过滤语义守卫/裁剪旁路锁）与 `AdminPermissionValidatorImplHasTypeLevelTest` 断言为准，另有 `HttpApiPathSnapshotTest` 快照同步。

<a id="contract-section-8-2"></a>
### 8.2 `POST /api/access/org/page` ✅

**目的**: 平铺分页查询组织/岗位列表. 岗位 Tab 通过 `orgType=2` + `orgId=选中组织` 实现子树筛选.

**请求 DTO**: `OrgPageReq` (现有)

| 字段 | 类型 | 必填 | 说明 |
|------|------|------|------|
| `pageNum` | `Integer` | 否 | 默认 1 |
| `pageSize` | `Integer` | 否 | 默认 20 |
| `sort` | `String` | 否 | |
| `orgName` | `String` | 否 | 模糊匹配 |
| `orgType` | `Integer` | 是 | 1=组织, 2=岗位; 缺失报 `ORG_TYPE_REQUIRED` |
| `status` | `Integer` | 否 | |
| `parentOrgId` | `Long` | 否 | 直接父级 |
| `orgId` | `Long` | 否 | 子树根; 传入时返回该组织及其全部子孙 (岗位 Tab 用) |

**响应**: `PageResp<OrgResp>` (children 字段为空数组, 平铺语义)

**门禁**: 按 `orgType` 分发——`ORG:VIEW`(组织) / `ORG:VIEW_POSITION`(岗位).

<a id="contract-section-8-3"></a>
### 8.3 `POST /api/access/org/users` ✅

**目的**: 查询组织/岗位下通过 `sys_user_org` 关联的用户列表. 岗位卡片展开用.

**请求 DTO**: `IdReq` (公共 record)

| 字段 | 类型 | 必填 | 说明 |
|------|------|------|------|
| `id` | `Long` | 是 | 组织/岗位 ID |

> 前端 mock 实际传 `{ orgId }`, 与后端 `IdReq.id` 不一致. **决策**: 以 `IdReq.id` 为准, 前端在 Phase 2 调整 mock 字段名为 `id`. 列入 Phase 2 前端调整项.

**响应**: `R<ItemsResp<OrgUserItemResp>>`（`{ items: [...] }` 包装已收编，T-ADMIN-027）

`OrgUserItemResp`:

| 字段 | 类型 | 说明 |
|------|------|------|
| `userId` | `Long` | |
| `username` | `String` | |
| `name` | `String` | |
| `avatar` | `String` | 可选 |
| `isPrimary` | `Boolean` | 是否主组织 |

**门禁**: `ORG:VIEW@id`.

<a id="contract-section-8-4"></a>
### 8.4 `POST /api/access/org/create` 🔧

**目的**: 创建组织或岗位 (`orgType=1` 组织, `orgType=2` 岗位).

**请求 DTO**: `OrgCreateReq`

orgName 最长 128、code 最长 64；orgName 必填且非空白，超长返回 HTTP 400 / 90001（T-ADMIN-033）。

| 字段 | 类型 | 必填 | 说明 |
|------|------|------|------|
| `orgType` | `Integer` | 是 | 1=组织, 2=岗位 |
| `orgName` | `String` | 是 | 最长 128 字符 |
| `parentOrgId` | `Long` | 否 | null=顶级; 顶级仅允许在默认树根 (业务策略) |
| `code` | `String` | 否 | 租户内唯一 (有值时)；最长 64 字符 |
| `status` | `Integer` | 否 | 默认 1 (1=启用, 0=停用, 对齐 DDL) |
| `sort` | `Integer` | 否 | |

> 评审 P2（2026-08-15）：组织 `phone`/`email` 字段已从契约/请求 DTO/响应模型删除——`sys_org` 实体与表不含联系方式字段（声明必须生效）。

**响应**: `R<Long>` (新组织 ID)

**门禁**:
- 顶级 (`parentOrgId=null`): `ORG:CREATE` 类型级
- 子级: `ORG:UPDATE@parentOrgId` 实例级 (在父级下添加子节点等价于"修改父级结构")
- 操作码分支（Q-033 校准，`OrgOperationCodeMapper` 实现口径）：**子级（唯一可达的岗位创建路径）判父组织 `UPDATE`**（父必为普通组织，`UPDATE@parentOrgId`）；顶级判新节点类型 `CREATE`（岗位顶级创建被拓扑校验 400 拒绝，`CREATE_POSITION` 仅在该恒拒分支解析——给它配权对建岗位无效，建岗位实际需 `ORG:UPDATE@父组织`）

**投影动作**:
1. 主事务: INSERT `sys_org`
2. `upsertAdminOrg`（`roleTypeCode=ORG` 或 `POSITION` 视 `orgType`）

**错误码段**: 10300-10329

**当前差距**: 组织写入已由 `OrgWriteAppService` 同事务投影。

**验收要点**:
- `code` 重复抛 `BizException(ORG_CODE_DUPLICATED)`.
- `parentOrgId` 不存在或已删除抛 `BizException(PARENT_ORG_NOT_FOUND)`.
- 跨树 `parentOrgId` 抛 `BizException(CROSS_TREE_PARENT_FORBIDDEN)`.

<a id="contract-section-8-5"></a>
### 8.5 `POST /api/access/org/update` 🔧

**目的**: 更新组织属性. 改 `parentOrgId` 等价于"移动子树".

**请求 DTO**: `OrgUpdateReq`

orgName 最长 128、code 最长 64；orgName=null 保持不更新，空串或纯空白拒绝 HTTP 400 / 90001，超长同码拒绝（T-ADMIN-033）。存量空名不由新校验自动清理：当前无部署环境，开发脏库沿用重建流程，不新增订正 SQL（2026-10-04 确认）；保留脏库时前端空名 fallback 仍可能显示「根组织」。

| 字段 | 类型 | 必填 | 说明 |
|------|------|------|------|
| `id` | `Long` | 是 | |
| `orgName` | `String` | 否 | 最长 128 字符 |
| `parentOrgId` | `Long` | 否 | 改动等价于移动 |
| `code` | `String` | 否 | 最长 64 字符 |
| `status` | `Integer` | 否 | |
| `sort` | `Integer` | 否 | |

**响应**: `R<Void>`

**门禁**: `ORG:UPDATE@id` 实例级. 若 `parentOrgId` 变化, 还需 `ORG:UPDATE@新parentOrgId`. 操作码按目标 `orgType` 解析（Q-033 校准）：岗位目标实际判定 `UPDATE_POSITION`.

**投影动作**:
1. 主事务: UPDATE `sys_org`
2. `upsertAdminOrg`
3. 若 `parentOrgId` 变化：由组织投影更新父子关系；成员 `user_role` 的 relationKey 随本地投影维护，不再拆外部 envelope。

**错误码段**: 10330-10359

**验收要点**:
- 不允许把组织移到自己的子树下 (`BizException(CIRCULAR_PARENT)`).
- 不允许跨树移动 (`BizException(CROSS_TREE_MOVE_FORBIDDEN)`).

<a id="contract-section-8-6"></a>
### 8.6 `POST /api/access/org/delete` 🔧

**目的**: 软删除组织 (单条). 子组织非空时拒绝.

**请求 DTO**: `IdReq`

| 字段 | 类型 | 必填 | 说明 |
|------|------|------|------|
| `id` | `Long` | 是 | sys_org.id |

**响应**: `R<Void>`

**门禁**: `ORG:DELETE@id` 实例级. 操作码按目标 `orgType` 解析（Q-033 校准）：岗位目标实际判定 `DELETE_POSITION`.

**投影动作**:
1. 主事务: 软删 `sys_org` (delete_flag=1), 级联软删 `sys_user_org`
2. 批量 `unbindUserOrg`
3. `ProjectionCleanupDomainService.cleanupOrgProjection`: 容器角色 (ORG/POSITION) 持有的授权行、指向 ORG 投影行的目标侧授权同事务回收, 再软删角色行与投影行, 登记失效 (T-ACCESS-170)

**错误码段**: 10360-10389

**验收要点**:
- 存在未删除子组织 → `BizException(ORG_HAS_CHILDREN)`.
- 默认树根节点不允许删除（无子节点同样拒绝；旧登记名 CANNOT_DELETE_DEFAULT_ROOT 已随 T-ORG-002 实现为 `ORG_DEFAULT_ROOT_DELETE_FORBIDDEN` 11017）.
- 默认树内叶子删除将使任一成员失去默认树最后归属 → 整体拒绝 `BizException(USER_LOSE_DEFAULT_TREE_HOME)` 11013，message 含受影响人数并提示先迁移成员（T-ORG-002 U001 拍板；与 `user-org/remove` 同码=直接移除与级联删除同一业务结果）.
- 非默认树组织不适用身份目录语义，不做归属检查（守卫语义详见 default-org-tree-user-lifecycle §7.0）.

<a id="contract-section-8-7"></a>
### 8.7 `POST /api/access/user-org/list` ✅

**目的**: 查询用户所属组织列表 (含主组织标记).

**请求 DTO**: `IdReq` (`{ id: userId }`)

**响应**: `R<ItemsResp<UserPageItemResp.OrgBrief>>`（`{ items: [...] }` 包装已收编，T-ADMIN-027）

| 字段 | 类型 | 说明 |
|------|------|------|
| `orgId` | `Long` | |
| `orgName` | `String` | |
| `orgType` | `Integer` | 数字线格式（D14 拍板统一 Integer，与 UserResp/迁移注记同口径） |
| `isPrimary` | `boolean` | |

**门禁**: `USER:VIEW@userId`.

<a id="contract-section-8-8"></a>
### 8.8 `POST /api/access/user-org/assign` 🔧

**目的**: 给用户**追加**组织关系 (关系级精确变更, 禁止跨树 wipe). 可选同时设置主组织.

**请求 DTO**: `UserOrgAssignReq`

| 字段 | 类型 | 必填 | 说明 |
|------|------|------|------|
| `userId` | `Long` | 是 | |
| `orgIds` | `List<Long>` | 是 | 待追加的组织 ID 列表 (允许已存在的关系幂等忽略) |
| `primaryOrgId` | `Long` | 否 | 主组织; 必须落在 `orgIds` 内或用户已有关系内 (否则 11015); 仅当其所属树为默认组织树时生效, 非默认树不写主标记 |

**响应**: `R<Void>`

**门禁**: 对 `orgIds` 按目标 orgType 分组解析成员动作码（T-ORG-003 校准，`OrgOperationCodeMapper.resolveForUserOrg`）——普通组织 `ORG:MANAGE_MEMBER@orgId`、岗位 `ORG:ASSIGN_POSITION_USER@orgId`（`checkBatchInstanceLevel` 分组批量校验）。

**写入语义** (关键决策):
- **追加**已存在的关系幂等忽略, 不删除用户在其他组织树的关系.
- **禁止**"先 wipe 再 batch insert"模式; 必须按 `(userId, orgId)` 对增量比较.
- 关系行写入 `tree_config_id` (组织所属树配置, 关系写入时解析; 任一 `orgId` 为游离组织时整批拒绝 **11002** `ORG_TREE_ROOT_NOT_RESOLVED`, T-ACCESS-170).
- **单关联校验 (T-ACCESS-170)**: 请求命中的 `single_assoc=true` 的树内, 用户"已有组织归属数 + 本次新增组织归属数"不得超过 1, 超出整批拒绝 **10106** `ORG_SINGLE_ASSOC_VIOLATION`; 岗位关系不计入, 也不触发校验.
- 如果 `primaryOrgId` 非空: 仅当其所属树为默认组织树时将其设为主 (同树旧主先清除), 非默认树不写主标记, **不**清除用户在其他树的 `is_primary` 标记 (见 §8.10).

**投影动作**:
- 每个**新增**关系 → `bindUserOrg`
- 已存在关系 → 不重复投影

**错误码段**: 10400-10429

**当前差距**: 关系级追加由 `UserOrgWriteAppService` 执行；不再拆外部 sync envelope。

**验收要点**:
- `userId` 在默认树有归属时方可追加非默认树关系; 未在默认树时抛 `BizException(USER_NOT_IN_DEFAULT_TREE)`.
- 候选 `orgIds` 中含已删除组织 → `BizException(ORG_NOT_FOUND)`.
- 任一 `orgId` 操作者无对应成员动作码（普通组织 `MANAGE_MEMBER`/岗位 `ASSIGN_POSITION_USER`）→ `SecurityException`, 整批回滚.

<a id="contract-section-8-9"></a>
### 8.9 `POST /api/access/user-org/remove` 🔧

**目的**: 移除单条 user-org 关系. 默认树关系按身份目录高危处理.

**请求 DTO**: `UserOrgRemoveReq`

| 字段 | 类型 | 必填 | 说明 |
|------|------|------|------|
| `userId` | `Long` | 是 | |
| `orgId` | `Long` | 是 | |

**响应**: `R<Void>`

**门禁**:
- 非默认树关系: 按目标 orgType 解析成员动作码（普通组织 `ORG:MANAGE_MEMBER@orgId`、岗位 `ORG:ASSIGN_POSITION_USER@orgId`，T-ORG-003 校准）
- 默认树关系: `USER:UPDATE@userId` (按身份目录边界, 等同"移动用户默认归属")
- 默认树归属按组织所属树配置与默认配置比对 (不展开默认树, T-ACCESS-170); 组织游离时按非默认树分支处理

**投影动作**:
- DELETE `sys_user_org` (单条) → `unbindUserOrg`

**错误码段**: 10430-10459

**当前差距**: 无——默认树/非默认树门禁分支已实现（非默认树关系按 orgType 解析成员动作码（`MANAGE_MEMBER`/`ASSIGN_POSITION_USER`，T-ORG-003 校准）、默认树关系 `USER:UPDATE@userId`，默认树关系归 0 时拒绝）.

**验收要点**:
- 移除后用户默认树关系归 0 时抛 `BizException(USER_LOSE_DEFAULT_TREE_HOME)` — 默认树主归属不可被普通组织成员管理员意外清除.
- 非成员请求（请求用户不在该组织现成员集合中）幂等放行：0 行删除、不抛 11013——守卫统一按「该组织现成员」候选集判定（T-ORG-002 换绑共享守卫；原实现对该输入误拒 11013 已修正，PgIT `nonMemberRemovalIsIdempotentNoop` 锁定）.
- 被移除关系若是该树内 `is_primary`, 必须同时把同树另一关系提升为主 (业务策略: 选 sort 最小的; 若该树仅此一条则按上一条规则拒绝).

<a id="contract-section-8-10"></a>
### 8.10 `POST /api/access/user-org/set-primary` 🔧

**目的**: 设置用户主组织. 首期**仅允许**默认组织树主归属.

**请求 DTO**: `UserOrgSetPrimaryReq`

| 字段 | 类型 | 必填 | 说明 |
|------|------|------|------|
| `userId` | `Long` | 是 | |
| `orgId` | `Long` | 是 | 目标主组织 ID, **必须**位于默认组织树 |

**响应**: `R<Void>`

**门禁**: 按目标 orgType 解析成员动作码（普通组织 `ORG:MANAGE_MEMBER@orgId`、岗位 `ORG:ASSIGN_POSITION_USER@orgId`，T-ORG-003 校准）+ 默认树边界校验.

**写入语义**:
- 仅在默认树内将 `(userId, orgId)` 的 `is_primary=true`, 同时把该用户在默认树的其他关系置 `is_primary=false`.
- **禁止**清除其他组织树的 `is_primary` 标记 (即便是历史脏数据, 也由专门 `is_primary` 修复迁移负责, 不通过本接口).

**投影动作**: 无（`is_primary` 是 admin 内自管字段，不映射 `user_role` 拓扑）。

**错误码段**: 10460-10479

**当前差距**: 无——已实现仅默认组织树内主归属（默认树配置解析 + 树内切换主标记，不影响其他组织树的 `is_primary`）.

**验收要点**:
- 无默认树配置或默认树根组织失联 (无默认树语义) → `BizException(ORG_TREE_CONFIG_NOT_FOUND)` (11001).
- `orgId` 不在默认树 → `BizException(PRIMARY_MUST_BE_IN_DEFAULT_TREE)` (11014).
- 用户与 `orgId` 不存在关联 → `BizException(USER_ORG_RELATION_NOT_FOUND)` (11015).
- 切换主组织先清同树旧主再置新主; 每个用户在默认树内至多一个主归属由部分唯一索引 `uk_user_org_primary` 兜底.


> `/api/access/org-tree-config/*` 六端点（page/create/update/detail/delete/set-default）为组织树配置管理面，原两册未展开登记契约（登记项见附录 A 注记），以代码与 `HttpApiPathSnapshotTest` 快照为准。写入口守卫（T-ORG-002，2026-09-21）：`set-default` 旧默认树存在用户归属时拒绝、`update` 改默认配置 `rootOrgId` 将使用户失去身份目录归属时拒绝（安全扩围放行）、`delete` 默认配置行无条件拒绝——三入口共用 `ORG_TREE_CONFIG_DEFAULT_PROTECTED` 11018（message 细分场景与人数；`update`/`set-default` 目标根不存在报 `ORG_NOT_FOUND`）；语义详见 default-org-tree-user-lifecycle §7.0。成员归属快照守卫（T-ACCESS-170）：`update` 改配置 `rootOrgId` 使组织移出该树（旧根子树 − 新根子树）且被移出范围上存在成员关系时拒绝（安全扩围放行；默认配置改根在 11018 归属损失判定通过之后判定），`delete` 树下存在成员关系的非默认配置拒绝——共用 `ORG_TREE_MEMBERS_EXIST` 11019（message 含受影响人数）。

<a id="contract-section-9"></a>
## 9. menu 能力（菜单管理）
<a id="contract-section-9-1"></a>
### 9.1 总述与 bootstrap 菜单种子
> 菜单表仅承载 UI 路由元数据与关联资源 link，不承载权限语义（`sys_menu` 权威 DDL 见 `access-service/src/main/resources/db/migration/V1__init_schema.sql`；设计语义见 `permission-center-v3.5-design.md` §2.1/§4.1）。按钮级权限由 OperationPermission（L1）承担，不再挂菜单。前端登录菜单聚合走 `/api/access/auth/user-menu`（v3.5 §5 单 RPC 契约），与本节管理接口分离。前端菜单管理页尚未开发（views/system 无 menu 页面），本节契约为先行定稿，无现存消费方破坏面。
>
> **bootstrap 菜单种子（T-FE-015，2026-08-31 设计定案）**：空库 bootstrap 固定图幂等种子 14 行菜单——welcome 首页（纯展示）+「系统管理」DIR + 12 业务页 MENU（按页面主资源类型挂接、类型级 `resource_code=null` 走 scopeAll 或该类型任一直接实例授权派生（T-ACCESS-052 实例准入——有限管理员持实例授权即见目录入口）；权限条件页读取全租户开放故挂纯展示；原权限排查页已随 T-PERM-059 删除，2026-09-10）。path 与前端静态路由一一对齐（侧栏点击按 path 跳静态路由）；检测断言以 path 集合为期望键（结构键严格，displayName/icon/sortOrder 容忍菜单管理页改动）。同批种子默认组织树（根组织稳定业务键 `root` + 默认树配置 + 首管理员挂根组织）——`/api/access/user/page` 与 `/api/access/user/member-candidates` 为默认树身份目录视图，无默认树配置则恒空。固定图定义升级后既有库须重建（runbook 常见问题表）。

<a id="contract-section-9-2"></a>
### 9.2 `POST /api/access/menu/create` 🔧

**请求 DTO**: `MenuCreateReq`

| 字段 | 类型 | 必填 | 说明 |
|------|------|------|------|
| `menuType` | `String` | 是 | 枚举 `DIR/MENU/EXTERNAL/IFRAME/HIDDEN`（v3.5 五值，BUTTON 已移除） |
| `displayName` | `String` | 是 | 最长 128 |
| `parentId` | `Long` | 否 | null/0 表示顶级 |
| `path` | `String` | 否 | 最长 256；EXTERNAL/IFRAME 为外链 URL；租户内唯一（10205） |
| `icon` | `String` | 否 | 最长 64 |
| `sortOrder` | `Integer` | 否 | 默认 0，升序 |
| `status` | `Integer` | 否 | `1=ENABLED`（默认）/`0=DISABLED`，对齐 DDL |
| `resourceType` | `String` | 否 | 与 `resourceCode` 成对（同填或同空，校验失败 90001） |
| `resourceCode` | `String` | 否 | 关联资源实例；租户内同一资源仅可挂一个菜单（10206） |
| `sourceService` | `String` | 否 | 业务服务标识，缺省 `access-service`（管理端创建） |

**响应**: `R<Long>`（新菜单 ID）。

**错误**: `10201` 菜单不存在（含正数 `parentId` 指向的父菜单不存在）/ `10203` 深度超限 / `10205` 路径已存在 / `10206` 资源关联已被占用 / `10207` 父菜单为自身或后代 / `90001` 成对校验失败。

**门禁**: `MENU:CREATE`（类型级）。

<a id="contract-section-9-3"></a>
### 9.3 `POST /api/access/menu/update` 🔧

**请求 DTO**: `MenuUpdateReq`：同 `MenuCreateReq` 全部字段均可选（null 跳过保留原值）+ 必填 `id`；`sourceService` 不可更新（创建期追溯标识）。另有 `iconClear`，按 §2.7 显式清空图标；path/资源关联不支持 Clear。

**响应**: `R<Void>`。

**错误**: `10201` 菜单不存在（含目标 `parentId` 不存在）/ `10203` 深度超限（换父按整棵子树）/ `10205` / `10206`（排除自身的冲突预查 + 唯一索引兜底）/ `10207` 父菜单为自身或后代（防环）。

**门禁**: `MENU:UPDATE`（类型级；T-ACCESS-170 起菜单不再投影 `resource_entity(MENU)`，无实例可授权）。

<a id="contract-section-9-4"></a>
### 9.4 `POST /api/access/menu/delete` 🔧

**请求 DTO**: `IdReq`（`id`）。

**响应**: `R<Void>`。软删（`delete_flag=id`）；软删后部分唯一索引释放（path/资源可复用）。

**错误**: `10201` 不存在 / `10204` 存在子菜单。

**门禁**: `MENU:DELETE`（类型级，T-ACCESS-170）。

<a id="contract-section-9-5"></a>
### 9.5 `POST /api/access/menu/detail` 🔧

**请求 DTO**: `IdReq`。**响应**: `R<MenuResp>`。**错误**: `10201`。

<a id="contract-section-9-6"></a>
### 9.6 `POST /api/access/menu/tree` 与写链路语义 🔧

**请求**: 无参。**响应**: `R<ItemsResp<MenuResp>>`（全量菜单树，管理界面用；用户可见性过滤走 `/api/access/auth/user-menu`；T-ADMIN-027 收编 `{ items }` 包装）。

`MenuResp` 字段：`id / menuType(String) / displayName / parentId / path / icon / sortOrder / status(1=ENABLED) / resourceType / resourceCode / sourceService / createdAt / updatedAt / children`。

**写链路语义**（create/update/delete 同一事务）：

- 可选字符串字段（`path/icon/resourceType/resourceCode/sourceService`）收到空白字符串时**服务端规范化为 null**（空串写库会命中部分唯一索引并被读链路误判为业务菜单；update 时空白等同未提供，跳过保留原值）——设计定案 2026-08-22
- `status` 仅允许 `0/1`（DTO `@Min(0) @Max(1)` 校验，违规 90001）
- 菜单不做 `resource_entity(MENU)` 投影（T-ACCESS-170）：DIR/MENU/EXTERNAL/IFRAME/HIDDEN 一律不产生资源行，管理与访问控制统一走类型级 `MENU:*` 门禁；`MENU` 资源类型保留，仅承载类型级授权
- 菜单可见性由 v3.5 §4.1 派生公式在 `/api/access/auth/user-menu` 读链路决定（业务菜单 = `resource_type` 非空走资源访问事实：`resource_code` 非空按实例匹配、为空的类型页目录菜单在该类型有任一直接实例授权时可见——T-ACCESS-052 实例准入，有限管理员持实例授权即见目录入口；纯展示 `resource_type` 为空全员可见），不消费投影
- 菜单层级最多 5 级（根=第 1 层）：`calculateDepth` 返回父节点自身深度，新节点深度 = 父深度 + 1；**换父按整棵子树校验**（新根深度 + 子树高度 - 1 ≤ 5，即最深节点不超上限；顶级目标父深度按 0 计，防止把不存在的父层多算一层）
- 父菜单校验：正数 `parentId` 必须为同租户有效菜单（否则 `10201`，无外键兜底防孤儿节点）；换父时目标父不能是被移动菜单自身或其后代（否则 `10207`，防 parent 链成环——环会导致祖先链遍历与递归 CTE 不收敛）
- 并发语义（T-ADMIN-031，Q-048）：`create`/`update`/`delete` 三写入口持 SYS_MENU 树写锁串行且锁先于门禁与首次树读取（[§17.1 树写锁](access-service-architecture.md#tree-write-lock)；该锁只保护菜单树自身，菜单写事务不申请其他树锁，T-ACCESS-170）——并发「删父 + 挂子」不再产生指向软删父的存活孤儿：挂子后进锁见父已删拒 `10201`，删父后进锁见子仍存拒 `10204`
- `MENU_PERM_CODE_EXISTS(10202)` 已退役（perm_code 列移除），由 `MENU_PATH_EXISTS(10205)` / `MENU_RESOURCE_EXISTS(10206)` 承接

<a id="contract-section-10"></a>
## 10. role 能力（角色管理）
<a id="contract-section-10-1"></a>
### 10.1 管理面用户-角色读聚合（/user-role/view）
> **核心决策（T-ACCESS-006 修订，T-ADMIN-024 删除收口）**: 合并后角色管理由权限面直接提供（`/api/access/user-role/*`），管理面不再维护角色代理。`/api/access/user-role/view` 保留为读接口（T-ACCESS-042 子路径由 list 改名 view——统一命名空间后与权限轨持有角色 `/list`（§10.4，业务键入参；SDK 方法已随 T-PERM-122 移除）撞路径，管理轨改名对应 USER:VIEW 门禁语义；经 `role.service` 的 `UserRoleQueryAppService`（T-ACCESS-033 迁移改名） 聚合，POSITION 补所属组织名）；原 `/api/access/user-role/assign`、`/api/access/user-role/revoke` 写代理已删除（无存量调用方，不留兼容层，无映射 404），角色分配/回收走 `/api/access/user-role/assign|revoke`（门禁 `ROLE:MANAGE` 由权限面 enforce）。注：已删端点在 access-service 无任何 Handler 映射（注册表证据见 HttpApiPathSnapshotTest 负向断言与 RetiredRoleApiContractTest）；运行时观察值按入口区分——匿名直连管理面路径族先被 RequestContextInterceptor 拒为 401（不泄露路径存在性），通过拦截后无映射即 404，经 Gateway 的未注册路径先被接口快照按未注册接口固定拒绝规则拦为 403（fail-closed）。
> 接口使用业务键 `(roleTypeCode, roleExternalId)` 标识角色。`/user-role/view` 返回组织、岗位与功能角色全集（ORG/POSITION 只在此展示，其分配走 `/user-org/*`）；`user-role/assign|revoke` 拒绝保留类型。各角色类型在各入口的支持面见 §10.6。

<a id="contract-section-10-1-1"></a>
#### 10.1.1 `POST /api/access/user-role/view` 🔧

**目的**: 查询用户已分配的角色列表 (含组织/岗位/功能角色全集, 由 admin 代理拼接).

**请求 DTO**: `UserRoleListReq` (新增)

| 字段 | 类型 | 必填 | 说明 |
|------|------|------|------|
| `userId` | `Long` | 是 | sys_user.id |

**响应**: `R<{ items: UserRoleItemResp[] }>`

`UserRoleItemResp`:

| 字段 | 类型 | 说明 |
|------|------|------|
| `roleTypeCode` | `String` | `ORG` / `POSITION` / `PERSONAL` / `BASIC_ROLE` |
| `roleExternalId` | `String` | 角色业务键（`/api/access/user-role/*` 消费） |
| `roleName` | `String` | 角色名 |
| `roleTypeLabel` | `String` | 显示名 (代理层映射) |
| `targetType` | `String` | (前端展示用, 同 `roleTypeCode`) |
| `relationId` | `Long` | 关系标识，可为 null；POSITION 关系表示所属组织 abstract_role.id，功能角色也允许非空关系。前端必须原样保留，并在撤回所选关系时传回；不得根据角色类型推断为 null |
| `relationExternalId` | `String` | POSITION 角色对应的所属组织业务键（= sys_org.id 字符串，permission-center 返回）; admin 据此解析组织名（P2-1：替代用 relationId 错查 sys_org）|
| `relationOrgName` | `String` | POSITION 角色对应的所属组织名 (代理层用 relationExternalId 查 sys_org 补) |
| `validFrom` | `LocalDateTime` | |
| `validTo` | `LocalDateTime` | |

**门禁**: `USER:VIEW@userId` (admin-service 层); permission-center 层不再额外要求 (本接口为读).

**代理动作（T-ACCESS-006 修订）**: `UserRoleQueryAppService`（`role.service`）经专用 QueryMapper 读取 `user_role ⨝ abstract_role`（有效期窗口过滤），再批量查 `sys_org` 补 `relationOrgName`。返回业务键 `(roleTypeCode, roleExternalId)` 替代 roleId。

**错误码段**: 10500-10519

**当前差距**: 接口已由本地代理实现。

**验收要点**:
- `userId` 不存在 → `BizException(USER_NOT_FOUND)`.
- 前端通过 `(roleTypeCode, roleExternalId)` 业务键回传 assign/revoke，不再使用 roleId.

<a id="contract-section-10-2"></a>
### 10.2 角色候选查询（/role/list）——已退役（T-FE-058，2026-09-23）

**该端点已删除（无映射 404，不留兼容层）**。原语义：查询功能角色候选（默认 `BASIC_ROLE / GROUP_ROLE / PERSONAL`，`R<ItemsResp<RoleListItemResp>>`，门禁类型级 `ROLE:VIEW`）。退役动因（F008）：服务端写死 `LIMIT 0,200 OFFSET 0` 且无 keyword/分页——第 201 个功能角色静默不可选；「仅类型级门禁」与角色管理页实例准入口径（T-PERM-022+T-ACCESS-052）分叉。

**迁移落点**：功能角色候选消费方（用户详情面板「分配功能角色」选择器）迁 `POST /api/access/abstract-role/list`（§10.3：`roleTypeCodes=[BASIC_ROLE,PERSONAL]`——T-PERM-097 外评处置收窄，原三类型候选含 GROUP_ROLE，绑定面收紧后为恒失败选项；`keyword` + 分页）——门禁随端点对齐实例准入口径（类型级 `ROLE:VIEW` 全量，否则可见子集裁剪、零可见 403），取代 T-ACCESS-052 范围拍板中「`/role/list` 维持类型级门禁」半边（`resource-api-mapping/list` 半边维持原登记——**该半边已被 T-ACCESS-055 翻案为实例准入**，见 §12.2 门禁句）；分配动作仍受 `user-role/assign` 门禁约束，候选可见≠可分配。存量库 bootstrap 固定图该 API 行移除后资源行/映射/授权惰性残留（订正语句见 rebuild-runbook 常见问题表）。

<a id="contract-section-10-3"></a>
### 10.3 perm 家族角色端点（/api/access/abstract-role/*）

PERSONAL 的更新/移动/删除、授权与用户详情角色分配入口可用，手工创建入口冻结（`create` 拒绝 20022，T-ACCESS-170），外部同步的写入入口（角色同步、成员关系同步）对 PERSONAL 拒绝（§10.6）；管理台角色页只提供 BASIC_ROLE 维护，本次不扩 PERSONAL 页面。

| 接口                                              | 说明                     |
| ------------------------------------------------- | ------------------------ |
| `POST /api/access/abstract-role/list`               | 查询角色列表             |
| `POST /api/access/abstract-role/tree`               | 查询角色树               |
| `POST /api/access/abstract-role/detail`             | 查询角色详情             |
| `POST /api/access/abstract-role/create`             | 创建角色                 |
| `POST /api/access/abstract-role/sync`               | 幂等同步外部角色         |
| `POST /api/access/abstract-role/full-sync`          | 按 scope 全量校准外部角色 |
| `POST /api/access/abstract-role/update`             | 更新角色                 |
| `POST /api/access/abstract-role/move`               | 移动角色树节点           |
| `POST /api/access/abstract-role/remove`             | 删除角色，支持批量       |

> T-PERM-043 退役：`/api/access/abstract-role/extra-roles/list|add|remove` 三接口已删除（分组角色额外基本角色专用入口）。写入口 `add` 自实现起写 `user_role.abstract_user_id=null` 违反 NOT NULL 从未成功，`list` 无数据生产者恒空；前端/SDK 无生产调用方，不做兼容层。角色包含关系待未来按 `role_inclusion` 单事实源另行立项。`create` 对 `PERSONAL` 显式拒绝（复用 `ROLE_TYPE_MISMATCH(20022)`，见 §10.5）。

#### `POST /api/access/abstract-role/list`

请求体：

```json
{
  "domainCode": null,
  "roleTypeCode": "BASIC_ROLE",
  "roleTypeCodes": ["BASIC_ROLE", "PERSONAL"],
  "keyword": null,
  "pageNum": 1,
  "pageSize": 200,
  "sort": null
}
```

规则：

- `roleTypeCode` 保留单类型过滤兼容；`roleTypeCodes` 用于多类型过滤。
- 两者同时传入时按并集去重后过滤；任一显式类型编码无法解析时返回空分页。
- 不传 `roleTypeCode/roleTypeCodes` 时不按角色类型过滤。

<a id="batch-delete-result"></a>
**角色与资源批删结果（T-ACCESS-104）**：`abstract-role/remove` 与 `resource-entity/remove` 分别返回 `R<BatchDeleteResp<Long>>`、`R<BatchDeleteResp<ResourceKeyReq>>`，字段为 `deleted`（实际删除的请求目标）、`denied`（无权跳过的请求目标）、`notFound`（不存在或已删除的请求目标）。列表按请求首次出现顺序去重，资源键 codeType 归一为 default 或去首尾空白后的值；全部不存在仍成功返回 notFound 明细。存在有效目标且全部无权时抛 SecurityException（HTTP 403 / code 403）。

混合请求仍删除有权部分。结果以最终级联删除集核实请求目标；未请求的级联子孙不逐项扩入响应，原级联、来源所有权与类型所有者守卫保持。前端显示实际删除/无权跳过/不存在数量，零删除不显示“删除成功”。

**角色管理契约要点**（T-PERM-022 收口，2026-08-28）：

- `detail`：业务键二元组定位 `{roleTypeCode, roleExternalId}`（tenantId 走上下文，不含 domainCode；原 `IdReq{id}` 内部主键废弃）。依据唯一索引 `uk_abstract_role_external (tenant_id, role_type, external_id)`（`external_id` 非空部分索引——`externalId` 为空的角色不可经本接口定位，管理端新建表单已强制必填）；未命中返回 `data=null`（未知 roleTypeCode 与 list 空分页同口径，不抛错）。
- `move`：目标父须与移动角色**同角色类型**（同类型内嵌套合法，跨类型嵌套拒绝 **20022** `ROLE_TYPE_MISMATCH`）；目标父为移动角色**自身或其子孙**拒绝 **20050** `ROLE_PARENT_INVALID`（新增错误码，perm 段顺延——parent 链成环后祖先/子孙递归 CTE 不收敛、环节点从树构建中静默消失；对齐管理面 `ORG_PARENT_CYCLE`/`MENU_PARENT_INVALID` 先例）。`parentId=null`（移到顶层）不受两者限制。跨类型装配无 API 通道。并发语义（T-PERM-044 收口）：校验前先取 (abstract_role, 租户) 树级分布式锁（Redisson，事务提交/回滚后经 afterCompletion 释放），同树 parent 写路径（含 sync/full-sync）串行化，交叉移动的后进锁者校验时可见先提交的 parent——环无法落库；环脏数据下递归 CTE/祖先链遍历亦有防环止损（architecture §17）。
- `list`/`detail` 读门禁（T-PERM-022 补齐 + T-ACCESS-052 实例准入）：`tree`/`list`/`count` 类型级 `ROLE:VIEW` 通过全量；否则持任一角色实例 VIEW（ROLE 业务码=roleId，含操作覆盖）者进入并按可见角色裁剪（树保留可见节点∪祖先导航链，list/count 可见集合下推，先过滤再分页/计数）；零可见角色 403（`list` 信息量不低于 `tree`，不设门禁会使 tree 门禁事实可绕）。`detail` 门禁改实例级（ROLE 业务码=roleId；无权与不存在同返回 null——查询语义防探测，与 list 空分页口径一致）。
- `update` 补 `extraClear` 显式清空标志（T-FE-016 联调收口，对齐 §12 resource-entity 同款口径）：boolean 可选，`true`=清空 `extra` 为 null（JSON null 无法区分「未传」与「清空」）；其余字段 null=不更新维持。前端编辑表单按「原 extra 非空且表单清空」判定传 `true`（resource-operation 同构公式）。**T-API-004（U006 拍板）起 `extra` 与 `extraClear` 同传 400 拒绝**——取代旧「true 优先于 extra」的静默丢值口径（全端点冲突拒绝统一协议，§2.7 清空协议注记）。
- `sync`/`full-sync` 的 parent 同款环路判定（评审收口补齐）：parent 为目标角色自身或其子孙时拒绝（单条 nonRetryable、批量该项 failed + `ROLE_PARENT_INVALID`）；只读版本预判先行——旧版本无条件按 STALE 钝化（§19.5 成功 no-op，含携带非法父边的旧事件），新版本才进入父解析/判环，判环拒绝不推进版本（上游修正后同版本重试不被判 STALE；预判与写入间的并发交错由 applyVersion 原子判定兜底）。full-sync 为**写入前逐项判定**：当前生效图 = 库内既有关系 + 本事务已应用项的边，内存图严格镜像写入语义（未携带父字段的更新不清图内旧边）——STALE 项不落边、天然保持旧边（含同批次多边共同成环、批内/库内混合、STALE+APPLIED 混合的组合均覆盖），仅拒绝真正闭合环的项、指向环的前缀安全项放行。同批重复 `businessKey` 的后续项写入前拒绝（`DUPLICATE_BUSINESS_KEY`，对齐 user-role/full-sync 先例）。item 省略 `parentRoleTypeCode` 时缺省 = `scope.roleTypeCode`（§19.7 既有规则，父解析/判环/写入均按缺省类型）；显式传入其他类型时该项写入前拒绝（`NON_RETRYABLE` + `PARENT_TYPE_MISMATCH`，不推进版本，对齐资源同步 T-PERM-068，见 §10.6）。
- `remove` 级联覆盖 BASIC_ROLE 子孙（容器类型 ORG 之外）；级联根有权即整棵子树可删、不对子孙做独立权限过滤（项目规则「父级有权限子级即有权限」，2026-08-28 设计定案——统一引擎判定面继承落地登记 T-PERM-057，终态设计已并入 engine/implementation.md §3；原 T-PERM-045 已取消并入 057）。**类型所有者引用守卫（T-PERM-099，T-ACCESS-169 切结构化列）**：最终删除集（直接目标∪级联子孙）内任一角色被有效 `resource_type` 的 `type_definition.grant_origin_role_id` 显式引用，或命中未设值类型的缺省所有者 `BASIC_ROLE/bootstrap-admin` 时，整批拒绝 **20073** `ROLE_GRANT_ORIGIN_CONFLICT`（message 携带命中角色与引用类型）——删除所有者会随授权回收清掉 AUTHORITY_ROOT 种子（§13.1 恢复路径与边界），守卫前置于任何软删/回收写。被删角色的 ROLE 投影行、指向它的 `user_role` 绑定行、其持有的授权行与指向投影行的目标侧授权由 `ProjectionCleanupDomainService` 在同一事务清理，`RESOURCE_ENTITY` 锁先于一切 `resource_entity` 写与授权引用读取（T-ACCESS-170）。

<a id="contract-section-10-4"></a>
### 10.4 user-role 管理与同步端点（/api/access/user-role/*）

**租户保底管理员（T-ACCESS-106）**：资格及成员管理权限见[租户生命周期](tenant-lifecycle.md#tenant-admin-continuity)。用户角色 assign/batch-assign/revoke、原生账号 update/enable/remove、内置角色 update/remove 共同保护永久保底成员；会使最后一名合格成员失效的操作返回 `10014 TENANT_LAST_ADMIN`，数据库修改整体回滚。原有自身停用/删除拒绝及操作者权限检查继续生效，不以保底身份绕过 QueryGate。初始化直绑的 `relationId=null` 口径保留；带关联来源的绑定可按原契约存在，但不替代保底直绑。

抽象角色 sync 的停用/删除（含 UPSERT status=0）触达内置角色时返回 `NON_RETRYABLE`、reason 前缀 `TENANT_LAST_ADMIN`，先于版本消费；full-sync 同类 item 逐项拒绝且不消费版本，缺失删除集合包含内置角色时沿用全量校准拒绝语义：不执行校准删除，不标 DELETED，已成功应用项按既有契约提交。外部主体/成员同步不能修改 LOCAL_USER，继续沿用保留类型拒绝。

管理员新增、改期与撤回的成员变更审计（原同事务聚合的 `USER_ROLE_CHANGE` 明细）已随 T-ACCESS-164 移除，随新一代租户审计在阶段五恢复设计（[Q-060](../pending-problems.md#q-060)）；门禁、有效期与保底成员连续性口径不变。


**重指派语义（T-ADMIN-030，2026-10-02）**：`assign` 与 `batch-assign` 按同租户的用户、角色和 `relationId` 定位未删除绑定，装载包含已过期及尚未生效的行。相同关系且 `validFrom`、`validTo` 都相同则幂等跳过；`relationId=null` 的有效期变化更新原行；不同关系新增，保留其他关系的旧行；非空相同关系的有效期变化整批拒绝 `VALIDATION_FAILED(20027)`，提示先撤销再分配，不覆盖旧行或放宽唯一约束。`assign` 使用请求中的有效期，`batch-assign` 的目标有效期固定为 `null/null`（无限期），因此 null 关系的有限期绑定会改为无限期。先撤销再分配仍可恢复。sync/full-sync 多重集语义不在本次变更范围。

`relationId` 三个写入口（assign 条目 / batch-assign / batch-revoke 条目）均为 `@Positive`：0 与 null 在 `uk_user_role（COALESCE(relation_id,0)）`同槽位而内存键区分，0 会形成 null 侧分配/撤销全部冲突或查不到的持粘行，HTTP 层 400 拒绝（T-ADMIN-030 外评处置，2026-10-02 拍板）。`assign` 条目倒置区间（`validFrom > validTo`）整批拒绝 20027——改写既有有效绑定为永不生效窗口等同静默失权（同日拍板）。

**标识码格式锁（T-PERM-104，2026-10-03 拍板 C 双管齐下，Q-057 碰撞收口）**：三个写入口的 `subjectTypeCode` / `roleTypeCode` / `domainCode` 一律 `@Pattern("^[A-Z][A-Z0-9_]*$")`（与建域/建类型入口同款），畸形值 HTTP 层 400。背景：分配/撤销链路曾以 `roleTypeCode:domainCode` 拼串分组后 `split(":")` 反解、`roleTypeCode:domainCode:roleExternalId` 拼串回读——`domainCode` 含 `:` 时分组反解静默改写解析参数（域不存在检查被滑移参数绕过）、回读键可与其他条目构造滑移撞键（如 `(BASIC_ROLE,"FIN","admin:x")` 与 `(BASIC_ROLE,"FIN:admin","x")` 同键），后者静默取到前者解析的角色，授权/撤销结果与请求不符且无报错、操作日志按请求原文记录事后不可审计。修复双层：入口 @Pattern 挡畸形值（清晰 400 指向格式）；服务层分组/回读键改 record 元组键逐字段比对（`split` 反解删除，`BusinessKeyUtil.subjectKey/roleKey/roleTypeDomainKey` 三键退役），畸形值即使漏过校验也按不存在域/类型显式报「角色不存在/用户不存在」而非错配。**`domainCode` 空串语义变化**：空串从「视为 null（全局域）」改为 400 拒绝——全局域语义须显式传 `null`（T-API-004 空串拒先例）。`subjectExternalId` / `roleExternalId` 保持自由文本（建入口无格式约束；中段锁定后尾段无滑移面）。注解经 perm-common 单源契约同步 SDK 消费方（`PermCommonReqContractTest` 注解签名快照守卫）。

更新沿用 `ROLE:MANAGE` 门禁与本地投影保护（投影行无论关系是否为空统一 `LOCAL_PROJECTION_IMMUTABLE(20045)`，先于 20027 改期拒绝）；仅修改有效期、更新人及更新时间，保留行 ID、创建审计字段和关系。更新在入口事务内先落库，互斥守卫据 DB 新鲜读检查更新后的持有窗口与本批新增，其他关系提供的窗口继续参与；互斥冲突仍为 `20062`，本批更新与新增一同回滚。装载与更新之间目标行被并发软删/改所有权/改关系时更新行数不齐，整批回滚并返回 `USER_ROLE_CONCURRENT_CONFLICT(20072)`（并发冲突语义，客户端重新装载后重试，对齐 20058 先例）。真实变更登记受影响用户，经 `@PermissionChange` 提交后失效；完全相同的重试不写入、不刷新审计时间。

**持有窗口边界**：互斥候选剔除 validFrom > validTo 的倒置区间（与运行时永不生效一致，存量倒置行仍由读取侧剔除兜底）；写入侧 `assign` 入口已补 validFrom <= validTo 跨字段校验（T-ADMIN-030 外评处置，2026-10-02 用户确认，倒置区间 20027 整批拒绝）。[来源](../archive/2026-09-26/decision-registry-before.md)（原第 164 行）。

| 接口                                                   | 说明                                           |
| ------------------------------------------------------ | ---------------------------------------------- |
| `POST /api/access/user-role/list`                        | 查询用户角色关系                               |
| `POST /api/access/user-role/sync`                        | 幂等同步组织/岗位用户角色关系                   |
| `POST /api/access/user-role/full-sync`                   | 按 scope 全量校准组织/岗位用户角色关系           |
| `POST /api/access/user-role/assign`                      | 批量分配角色；**角色互斥守卫（T-PERM-063；候选口径 T-PERM-075 U002 扩展 2026-09-22）**：事务内校验「未过期原始持有候选（含未来 valid_from 窗口、含禁用角色持有与禁用新增目标，闭区间口径 null=无限期）∪ 本批未过期新增」，命中 ROLE_MUTEX 对整批原子拒绝 **20062**（message 列出冲突用户与角色对），规则 DB 直查即时生效；已过期新增行永不生效不计入 |
| `POST /api/access/user-role/revoke`                      | 批量回收角色关系（回收不产生互斥，无守卫）                               |
| `POST /api/access/user-role/batch-assign`                | 按角色视角批量分配多个用户；同款互斥守卫 **20062**（批内任一用户命中即整批拒绝） |

#### `user-role/list` 与 `user-role/revoke` 契约
**`POST /api/access/user-role/list`** — 按主体业务键查询该用户的角色关系：

```json
{
  "subjectTypeCode": "USER",
  "subjectExternalId": "u-10001"
}
```

可选扩展筛选字段（如 `domainCode`）由实现与前端约定；请求体**不得**使用权限中心内部 `abstract_user.id`。

**`POST /api/access/user-role/revoke`** — 批量回收，请求体示例：

```json
{
  "items": [
    {
      "subjectTypeCode": "USER",
      "subjectExternalId": "u-10001",
      "domainCode": "admin",
      "roleTypeCode": "BASIC_ROLE",
      "roleExternalId": "role_admin",
      "relationId": null
    }
  ]
}
```

- 每条 `item` **必须**包含 `domainCode`，用于在「租户 + 域 + 全局」命名空间内唯一定位角色，避免跨业务域同名角色歧义。
- `relationId` 与表 `user_role.relation_id` 一致（如 POSITION 等类型需要时填写，否则 `null`）。`relationId` 是关联组织角色的 `abstract_role.id`（permission-center 内部主键），**外部不应据此反查业务实体**。
- `UserRolesResp.RoleSummary` 另含 `relationExternalId`（关联组织角色业务键 = sys_org.id 字符串，P2-1 增），供 admin 层解析组织名，避免用内部主键 `relationId` 错查 `sys_org`。permission-center `getUserRoles` 批量解析关联组织角色 externalId 填充。

<a id="contract-section-10-5"></a>
### 10.5 abstract-role/tree 与预置类型写入口约束

角色与资源的树响应采用过滤结果构树：父节点不在返回集合时，其可见子支成为展示根，节点真实 parentId 保留，不补回已过滤节点。该展示规则不改变权限过滤和数据库父子关系；组织树 §8.1 的既有范围/根过滤语义保持（T-ACCESS-065 子项①，2026-10-04 确认）。

**`POST /api/access/abstract-role/tree`**：

```json
{
  "domainCode": "admin",
  "enabledOnly": false
}
```

- `domainCode` 可省略或显式 `null`：返回**全部**角色树（P1-1 修正：`abstract_role` 已移除 `biz_domain_id`，不按域过滤；原"仅返回全局域角色树（biz_domain_id 为空）"为旧模型残留文字）。
- `domainCode` 有值：仅校验域存在性（域不存在→空树），并按域分类规则判断当前域是否覆盖角色管理资源类型（`RoleManageAppServiceImpl.getRoleTree` 域覆盖短路分支，`DomainQueryMode.GLOBAL_PLUS`）；**不按域过滤角色**（角色树本身返回全量）。
- `enabledOnly`（可选，默认 false，T-PERM-022）：false/null 返回**全部有效角色**（`delete_flag=0`，含禁用——status 仅作展示字段，禁用角色在树中可见、可再启用）；true 仅返回启用角色（SQL 只过滤非启用节点，保留的子支按 §10.5 提升为展示根）。消费方口径：角色管理页不传（需见禁用角色），授权页主体树传 true（T-PERM-022 设计定案：前端入参后端过滤）。

**预置类型写入口约束**：

- `extra-roles/list|add|remove` 三接口已删除（原分组角色额外基本角色专用入口，无生产调用方，不做兼容层）；角色包含关系如需恢复，按 `role_inclusion` 单事实源另行立项。
- 分组角色类型 `GROUP_ROLE` 已整体退役（T-ACCESS-170）：枚举、`role_type` 种子与各入口的拒绝/兼容分支全部删除，`role_type` 值 5 不复用。请求传入该类型码时按未知类型码处理——`create` 返回 `TYPE_CODE_NOT_FOUND(20021)`，`list` 过滤返回空分页，同步通道按服务-类型白名单与类型解析的既有错误拒绝。
- `create`：`PERSONAL` 拒绝 `ROLE_TYPE_MISMATCH(20022)`（手工创建入口冻结，T-ACCESS-170；类型码与类型值两层判定）；`ORG`/`POSITION` 等保留类型拒绝 `20045`；自定义类型值不可创建（400）。`BASIC_ROLE` 走通用创建路径。
- `sync`/`full-sync`：预置类型 `BASIC_ROLE`、`PERSONAL` 在入口拒绝（20022），先于服务-类型白名单（T-PERM-124，见 §10.6）。
- `user-role/assign|batch-assign`：保留类型 `ORG`/`POSITION` 拒绝 `20045`；`PERSONAL` 与自定义类型可分配。
- `user-role/sync`/`full-sync`（成员关系通道）：BIND 目标 `PERSONAL` 拒绝（20022，single=请求级、full-sync=scope 级，先于服务-类型白名单，白名单声明亦不生效；与角色面 sync 同口径）。
- `update`/`move`/`remove` 不按 `PERSONAL` 类型拒绝，已存在的行可维护；本地投影角色（ORG/POSITION）经通用入口的改删仍按 §5 的本地投影保护拒绝。`remove` 的级联清理由 `ProjectionCleanupDomainService` 在同一事务承接（见 §10.3 角色管理契约要点）。

<a id="contract-section-10-6"></a>
### 10.6 角色类型支持矩阵

预置角色类型与自定义类型（`type-definition` 中 `type_key=role_type`、`is_system=false`）在各入口的支持面如下。带任务号的为目标口径，实施前以当前实现为准。

| 类型 | 管理台角色页 | `abstract-role` 创建、更新 | `abstract-role` 同步 | `user-role` 分配 | `user-role` 同步 | 读取 | 存量行清理 |
|---|---|---|---|---|---|---|---|
| `BASIC_ROLE` | 增改删 | 可 | 拒 `20022` | 可 | 须声明 | 可 | — |
| `PERSONAL` | 不展示 | 创建拒 `20022`、更新可 | 拒 `20022` | 用户详情与接口均可 | 拒 `20022` | 可 | — |
| 自定义类型 | 不展示 | 创建不可（400）、更新可 | 须声明 | 接口可，用户详情候选不含 | 须声明 | 可 | — |
| `ORG`、`POSITION` | 不展示 | 拒 `20045` | 拒 `20045` | 拒 `20045`（经组织成员关系写入） | 拒 `20045` | 可 | 随组织变更 |

- 管理台角色页的「新增角色」与表单类型选项只有 `BASIC_ROLE`。`ORG`、`POSITION` 由能力写编排层随组织事实同事务维护（本地投影，`owner_service_code=access-service`），通用接口对投影行的更新、移动、删除按 §5 的本地投影保护拒绝。
- 角色同步（`abstract-role/sync|full-sync`，T-PERM-124）只接受自定义类型：预置类型在入口拒绝（`ROLE_TYPE_MISMATCH(20022)`），先于服务-类型白名单，白名单（§19.9）声明 `BASIC_ROLE` 或 `PERSONAL` 不生效；同步自定义类型仍须在白名单声明。外部服务因此不能按业务键改写同名已有角色行。
- 成员关系同步（`user-role/sync|full-sync`，T-PERM-124）：`BASIC_ROLE` 是普通功能角色，白名单声明后可绑定；`PERSONAL` 拒绝（`20022`，先于白名单）。
- `PERSONAL` 当前没有生命周期：创建主体不自动创建个人角色，没有每用户一个的约束，授权页没有个人入口。原[个人角色计划](../archive/2026-12-04/personal-role-lifecycle-plan.md)（T-ACCESS-162）已于 2026-12-04 取消归档；手工创建入口已按[重构方案 §4.2](iam-architecture-refactoring-design.md#module-3-subject-org-role)冻结（T-ACCESS-170：`abstract-role/create` 拒绝 20022），待未来明确定义生命周期时另行立项。
- 自定义类型的角色只能经角色同步创建。`abstract-role/create` 在领域层按预置枚举校验类型值（`RoleType.fromValue`），自定义类型值不在枚举内，请求以 HTTP 400「参数错误」返回，角色不落库；已存在的行可经 `update`、`move`、`remove` 维护。
- 角色同步的父角色类型须与角色自身类型一致（同管理接口 `create`、`move` 的规则）：`parentRoleTypeCode` 可省略或传同类型；传其他类型时逐条返回 `NON_RETRYABLE`、full-sync 该项记 `failed`，原因均为 `PARENT_TYPE_MISMATCH`，位于只读版本预判之后、不推进同步版本（与资源同步 §19.1、§19.2 同款）。跨类型父边会让外部角色挂到管理台角色之下，管理面删除父角色时按 `parent_id` 级联软删全部子孙并回收其授权。
- 同步入口与管理接口（`create`、`update`、`assign`、`batch-assign`）的拒绝提示说明文字已按本表订正，不使用「首期」「仅 BASIC_ROLE」这类与接口实际支持面不符的说法。

<a id="contract-section-11"></a>
## 11. grant 能力（授权关系）

**初始化种子只读与转授边界（T-PERM-106）**：`grantSource=BOOTSTRAP_SEED` 的固定图行与类型授权根同属只读来源，apply-grant-plan 的 updates/removes/挂子权限返回 `20074 BOOTSTRAP_SEED_READONLY`；保护跟行来源走，不按角色名称特判。新库直接打标；旧库未标记且无种子墓碑的真旧库拒启并要求备份后重建，不自动补标。「种子墓碑+同键 MANUAL 孪生」并存态（离线撤销后重授）WARN 放行不补回，孪生行由写守卫 **20075** `BOOTSTRAP_TOMBSTONE_TWIN_READONLY` 置为只读（撤/改/挂子权限拒绝，与 20074 同为全形态写路径守卫——不依赖 bootstrap 开关，2026-10-06 bootstrap 校验方案 A 拍板；T-ACCESS-171 起孪生判定带操作维度：只有操作命中墓碑身份上被撤销操作的行才只读，同一资源上其他操作的授权行不受牵连）。转授给其他角色产生的普通 MANUAL 行仍可编辑/撤回。

可转授最小集仍为 SERVICE:MANAGE、SERVICE:MANAGE_API_MAPPING、ORG:MANAGE_MEMBER、USER:VIEW 四条。每次转授既须持有覆盖目标的可转授权限，也须对目标角色持有 ROLE:MANAGE；不存在“只凭可转授标志即可给任意角色授权”的旁路。当前不衰减 canGrant、不限制链深，满足上述前提的受让者可继续转授。成员管理保留 ROLE:MANAGE 门禁，保底成员连续性见 §10.4（T-ACCESS-106）；不额外要求操作者是永久保底成员，审批机制仍未交付。默认组织树目录边界只约束相应用户/组织管理入口，不替代全局转授检查或保底成员守卫。

<a id="contract-section-11-1"></a>
### 11.1 授权关系端点清单（/api/access/role-resource-permission/*）

| 接口                                                   | 说明                                           |
| ------------------------------------------------------ | ---------------------------------------------- |
| `POST /api/access/role-resource-permission/list`         | 查询角色权限配置（§11.2）                                       |
| `POST /api/access/role-resource-permission/apply-grant-plan` | **授权页面唯一写入口**（§11.4）：记录级 creates/updates/removes + 单事务原子 + 受影响行数断言 + 授权版本乐观并发控制（T-ACCESS-171；无幂等表） |
| `POST /api/access/role-resource-permission/preview-grant-plan` | **授撤影响预览 + 生效集合**（§11.4.1）：空 plan 纯读形态放行 ROLE:VIEW（授权矩阵生效视图），非空 plan 门禁 ROLE:MANAGE 与保存同源；返回授撤影响三组 + 草稿应用后生效操作集合与来源链（T-ACCESS-174 预览请求解耦为 GrantPlanPreviewRequest，无版本字段） |
| `POST /api/access/role-resource-permission/sub-perm-allowed-types` | **授权页只读契约（v3.1，已随 T-PERM-034 落地 2026-08-30）**：按父资源类型返回 SUB_PERM 允许的子资源类型（§11.5） |
| `POST /api/access/role-resource-permission/save` ~~已删除~~ | 旧批量授予（已随 T-PERM-034 删除，2026-08-27 端点退役收口，无映射 404；管理面存量调用经核实为零） |
| `POST /api/access/role-resource-permission/revoke` ~~已删除~~ | 旧批量撤销（同上删除；删除语义由 apply-grant-plan.removes 覆盖） |
| `POST /api/access/role-resource-permission/children` ~~已删除~~ | 旧子权限查询（同上删除；查询由 list includeChildren 覆盖） |
| `POST /api/access/role-resource-permission/add-child` ~~已删除~~ | 旧子权限新增（同上删除；新增由 creates + parentPermissionId 覆盖） |
| `POST /api/access/role-resource-permission/update-child` ~~已移除~~ | 编辑子权限（同上移除；updates 覆盖）                           |
| `POST /api/access/role-resource-permission/children-save` ~~已移除~~ | 批量子权限提交（同上移除；plan 三段覆盖）                      |
| `POST /api/access/role-resource-permission/rebuild` ~~已移除~~ | 主权限原子重建（同上移除；removes+creates 同事务覆盖）         |
| `POST /api/access/role-resource-permission/remove-child` ~~已删除~~ | 旧子权限删除（已随 T-PERM-034 删除，无映射 404；删除由 removes 覆盖） |

<a id="contract-section-11-2"></a>
### 11.2 角色权限配置查询（list）
> **写入入口（2026-08-27 端点退役收口）**：授权页面的全部写操作统一走 §11.4 `apply-grant-plan`（记录级 creates/updates/removes + 单事务原子 + 受影响行数断言；**已砍 grant_revision 列 / 幂等表 / 20037/20039 / clientRequestId / @Idempotent；并发覆写防护自 T-ACCESS-171 起以独立版本表 + `expectedGrantVersion` 条件递增落地，见 §11.4**）。旧写入口 `save`/`revoke`/`children`/`add-child`/`remove-child` **已从 Controller 删除（无映射 404，无存量调用方，不留兼容层）**；`update-child`/`children-save`/`rebuild` 从未实现。以下 §11.2/§11.3 规则已并入 §11.4 统一预检。

#### 查询角色权限配置

`POST /api/access/role-resource-permission/list`

请求：

```json
{
  "domainCode": "admin",
  "roleTypeCode": "BASIC_ROLE",
  "roleExternalId": "role_admin",
  "resourceTypeCode": "ORG",
  "includeChildren": false
}
```

- `domainCode` 可选：非空时仅校验域存在性（域不存在 → 解析失败返回空列表）；**不按域过滤**——`abstract_role` 无域列（`biz_domain_id` 已移除），角色按 `roleTypeCode + roleExternalId` 唯一解析（`uk_abstract_role_external`）。授权页可恒传 null。（修正 2026-08-01  review P1-1：原"为空时只定位全局角色"为旧模型残留文字）
- **`resourceTypeCode`（可选；已落地 T-PERM-040，单类型矩阵上下文定稿）**：按资源类型过滤主权限（`depend_on IS NULL` 且 `resource_type` 匹配当前类型）——过滤下沉专用 Mapper 查询（`selectValidMainByRoleIdAndResourceType`，避免 N+1），子权限按 `depend_on` 批量挂父取回（`selectValidByRoleIdAndDependIds`，双重约束在 SQL 层满足）。**授权矩阵调用时必填**（矩阵一次只呈现一个类型，见 frontend/permission-grant.md §2.2）；null/缺省/空白串 = 不过滤（空白串视同缺省；兼容既有调用方，如管理面菜单授权按角色取全量）；**指定但类型不存在 = 空列表**（fail-closed 不回退全量，2026-08-31 定案）。
- `includeChildren`（可选，默认 `true` 兼容现行为）：
  - `false`：只返回该类型主权限（`depend_on IS NULL` + 上述类型过滤），子权限不进列表（辅助查询用）；
  - `true`：返回**该类型主权限及其全部子权限**——子权限按 `depend_on` 挂在其父主权限下返回，**子权限自身可能属于其他资源类型，不能按子记录自身 `resource_type` 过滤**（如父为 `ORG` 权限、子为 `BUTTON`/`DATA` 权限是合法配置）；**子权限集合双重约束：`depend_on` ∈ 主权限集合 且 `abstract_role_id` = 目标角色**（跨类型返回不引入其他角色或其他主权限下的记录）；`resourceTypeCode=null` 时按现状返回全量主权限 + 全部子权限。

响应 `data` 为 `RolePermissionItemsResp`：`items[]` 每项为 `RolePermissionItemResp`（15 字段；`grantSource`/`operationPermissionId`/`createdAt`/`childCount` 与 `includeChildren` 已实现；T-ACCESS-172 起 `operationPermissionId` 取代 `grantedBits`；T-ACCESS-175 增 `inlineCondition`）。`grantVersion` 是信封级字段而非条目字段：目标角色的当前授权版本（非负整数；尚未发生过授权变更的角色为 0），授权页保存时作为 §11.4 的 `expectedGrantVersion` 原样回传（T-ACCESS-171）：

| 字段 | 类型 | 口径 |
|---|---|---|
| id | number | 记录 id（持久化行键，含 grant_source 区分） |
| resourceTypeCode | string | 资源类型码 |
| resourceCode | string\|null | 资源实例码（scopeMode=ALL 时为 null） |
| codeType | string\|null | 资源码类型（scopeMode=ALL 时为 null） |
| resourceName | string\|null | 资源名（展示用；scopeMode=ALL 时为 null，对齐 §18.5 示例） |
| operationCode | string | 操作码；一条授权行只对应一个操作定义 |
| canGrant | boolean | 是否可再授予 |
| conditionCode | string\|null | 公共条件码；无条件或绑定了内联条件时为 null（T-ACCESS-175：与 `inlineCondition` 二选一） |
| scopeMode | string | INSTANCE / ALL |
| dependOn | number\|null | 父权限 id；主权限为 null |
| grantSource | string | MANUAL（手动授权）/ AUTO_DEP（依赖自动补全）/ AUTHORITY_ROOT（授权根种子，只读）/ BOOTSTRAP_SEED（平台初始化种子，只读，20074/20075 守卫）；INHERITED 为查询时克隆、不落库不返回（2026-10-06 逐任务评审补齐值域） |
| operationPermissionId | number | 授予的操作 ID（`operation_permission.id`），一条授权行一个操作；T-ACCESS-172 取代 `grantedBits` 位图 |
| createdAt | string | 创建时间，ISO-8601 无时区（如 `2026-04-20T10:30:00`） |
| childCount | number | 直接子权限数量 |
| inlineCondition | string\|null | 内联条件表达式（规范化 CEL 文本，随授权行返回，T-ACCESS-175）；与 `conditionCode` 二选一，无条件时为 null |

- 门禁：目标抽象角色 ROLE:VIEW（`PermissionGrantAppServiceImpl.listPermissions` 入口校验，失败返回空列表）；角色解析失败或无 VIEW 时返回 `{items: [], grantVersion: 0}`，不回显版本。
- **同一快照**：`items` 与 `grantVersion` 在同一只读一致快照（REPEATABLE READ）内读取——两条语句各取各的快照时会拼出「旧条目 + 新版本」的响应，授权页据此回传版本即静默覆写他人刚保存的授权；`resourceTypeCode` 只过滤 `items`，不影响版本值。
- **版本递增入口（T-ACCESS-171）**：apply-grant-plan 每次成功提交、资源删除与类型删除级联、投影清理、关联关系变更引起的授权行软删（经授权事实门面）、种子行落库（bootstrap 固定图、类型授权根）以及自动授权重算（AUTO_DEP 行真实增删的角色）都在同一事务内递增受影响角色的版本。同一事务内同一角色有多处变更时递增多次，调用方只做相等比较、不假设步长；只重算不改动授权行的入口不递增。


<a id="contract-section-11-3"></a>
### 11.3 子权限/范围权限（语义，单入口收敛）

子权限通过 `role_resource_permission.depend_on` 表达。`depend_on` 指向一条主权限记录的 `id`，表示当前授权依赖该主权限存在。典型场景：角色拥有"销售报表 DATA_READ"主权限，主权限下挂"上海数据 DATA_READ"和"杭州数据 DATA_READ"作为范围权限。

**单入口收敛（2026-08-02，2026-08-27 端点退役收口）**：授权页面不再调用子权限独立接口，创建/编辑/删除全部通过 §11.4 `apply-grant-plan` 的记录级 plan 表达。`add-child`/`remove-child` 等旧端点**已删除（无映射 404）**；`update-child`/`children-save` 从未实现：

- 新增子权限 = `creates[]` 项带 `parentPermissionId`（**属性系统不变量：`conditionCode` 必须为 null、`canGrant` 必须为 false，违反 -> 20043，2026-08-08 定案**）
- 编辑子权限 = **不支持**（子权限不承载条件/再授予，`updates[]` 目标为子权限 -> 20043；见 §11.4 校验规则）
- 删除子权限 = `removes[]`（子权限 id）
- 删除主权限 = `removes[]`（主权限 id，**级联软删其全部子权限——预期行为**）；跨键替换（范围/资源/操作变化）= removes 旧 + creates 新（同事务原子），**子权限不迁移**（产品语义），新主权限的子权限在 creates 中显式配置

语义规则：

- 子权限继承父权限的 `abstract_role_id`，调用方不需要再次传角色。
- 子权限的 `depend_on = parentPermissionId`，只支持一层，不允许子权限继续挂子权限。
- 子权限资源类型必须命中 `resource_type_relation` 中父类型对应的允许子类型集合（`ASSOCIATION_PARENT` 关联子类型自动允许 ∪ `SUB_PERM_CHILD` 显式白名单，T-ACCESS-169 取代原 `domain_config(config_type='SUB_PERM')` 并彻底取消通配 `*` / `ALLOW_ALL`，不按业务域分叉）。**fail-closed**：父类型未配置任何允许子类型或子类型不在并集内 → 统一拒绝（**20011** `SUB_PERMISSION_TYPE_NOT_ALLOWED`）。该规则由 `PermissionGrantPlanDomainService.prevalidate` 强制；旧 `add-child` 已删除（2026-08-27 端点退役，无映射 404），不作为授权页面入口亦无从调用。**授权页面的类型选择过滤走只读契约 `sub-perm-allowed-types`（§11.5，判定口径与本条同源，仅输出 `ALLOW_LIST` / `ALLOW_NONE`）**。
- `scopeMode=ALL` 表示该授权覆盖 `resourceTypeCode` 下全部资源；此时请求不传 `resourceCode/codeType`，运行时响应也通过 `scopeMode=ALL` 明确表达全量范围。
- 删除主权限时，系统必须级联软删 `depend_on` 指向该主权限的所有子权限。
- 子权限写入、删除后通过 Redis pub/sub 广播 `PermInvalidateEvent` 失效父角色缓存（afterCommit）。
- 运行时不要通过 `auth/check` 承载范围集合：`auth/check` 只做主权限布尔判定；业务需要范围权限集合时调用 `POST /api/access/auth/query-scopes`。

<a id="grant-contract"></a>

<a id="contract-section-11-4"></a>
### 11.4 聚合授权提交 apply-grant-plan（T-PERM-034 已落地 2026-08-30，收敛为唯一写入口，收窄）

**API 授权退役（T-ACCESS-062）**：API 类型仅用于接口登记，不支持任何来源的独立授权。授权计划的预览与保存拒绝 API 主行、子行及对遗留 API 行的修改/删除；返回现有业务参数错误 `20044`，message 为「API 类型仅用于接口登记，不支持授权」。不新增专用旧客户端错误或兼容入口。系统种子通道同样不得生产 API 授权；旧库迁移支持已按 §25.1 退出，遗留行不经普通授权页绕过只读规则，旧库采用当前 schema 重建。


> **自动授权预览已随 T-PERM-073 落地（2026-09-21，见 §11.4.1；2026-09-20 M5 采纳）**：按[自动授权设计 §12](dependency-auto-grant.md#admin-ui)，预览仅供参考，保存以事务内最新事实重新校验与计算；自动授撤影响与预览不同不构成拒绝保存或再次确认的条件，不新增强制预览凭证或版本匹配。保存成功后刷新实际权限与来源，预览/刷新失败不能冒充零影响或提交结果。现役提交校验与回滚规则保持。

> **自动授权物化已随 T-PERM-072 落地（2026-09-21）：AUTO_DEP 行由物化器同事务 diff 落库、按角色完整重算收缩（此前 2026-09-20 采纳设计）**：按[自动授权设计 §6.3](dependency-auto-grant.md#materializer)，AUTO_DEP 保留推导出的各操作与条件事实，仅按同角色的资源/操作/条件身份精确去重（内联条件以规范化哈希为身份，派生行复制种子的内联表达式、哈希与可下发位，T-ACCESS-175），不按操作覆盖、条件支配或 MANUAL/类型级覆盖省略自动行。VIEW/UPDATE 即使存在覆盖关系也分别保留，运行时依各入口既有互斥评估集合处理，不以删行规避冲突。此为已生效的自动结果规则，MANUAL 唯一性和现役提交契约不变。

**（2026-08-02）收窄**：砍 expectedRevision CAS + grant_revision 列 + 幂等表 grant_plan_idempotency + 20037/20039 + hash canonical + replayed/currentRevision（Stripe 式重幂等对低频内部管理页错配）；单事务原子 + 受影响行数断言；clientRequestId/@Idempotent/幂等表全删（幂等中间件实现取消（未登记看板））；schema 文件删除，本节为唯一权威契约（补结构约束）。

**授权版本乐观并发控制（T-ACCESS-171，[重构方案 §6.1](iam-architecture-refactoring-design.md#s6-1-grant-version)）**：上段砍掉的 expectedRevision CAS / grant_revision 列 / 20037 已由独立版本表 `role_grant_version` + 请求必填 `expectedGrantVersion` + 条件递增 + **20082** 取代（旧「无 CAS」口径不再适用）；幂等表 grant_plan_idempotency / hash canonical / replayed/currentRevision / 20039 / clientRequestId / @Idempotent 仍不采用。

`POST /api/access/role-resource-permission/apply-grant-plan`

**请求**（统一响应壳见 §2.2）：

```json
{
  "domainCode": null,
  "roleTypeCode": "BASIC_ROLE",
  "roleExternalId": "role_admin",
  "expectedGrantVersion": 0,
  "plan": {
    "creates": [
      {
        "key": { "resourceTypeCode": "DATA", "resourceCode": "data:report:sales", "codeType": "default", "operationCode": "DATA_READ", "scopeMode": "INSTANCE", "conditionCode": null, "canGrant": false },
        "children": [
          { "resourceTypeCode": "DATA", "resourceCode": "data:city:shanghai", "codeType": "default", "operationCode": "DATA_READ", "scopeMode": "INSTANCE", "canGrant": false, "conditionCode": null }
        ]
      },
      { "key": { "resourceTypeCode": "DATA", "resourceCode": "data:city:beijing", "codeType": "default", "operationCode": "DATA_READ", "scopeMode": "INSTANCE", "canGrant": false, "conditionCode": null }, "parentPermissionId": 200 }
    ],
    "updates": [
      { "id": 100, "canGrant": false, "conditionCode": "office-hours" }
    ],
    "removes": [201, 202]
  }
}
```

**结构约束（补，原 schema 固化项回归本节）**：

- 请求体封闭对象（固定字段集，无额外字段）；`domainCode` 可选（非空仅校验域存在性，不按域过滤）；`roleTypeCode`/`roleExternalId`/`plan` 必填；`expectedGrantVersion` 必填且为非负整数（取自 list 响应的 `grantVersion`；缺省或负值按 DTO 校验拒绝，90001）。
- `plan.creates[]`：`key`（recordKey）+ 可选 `parentPermissionId`（挂父，仅引用提交前已存在父）+ 可选 `children`（仅主权限可用，一次性建树）。
- `recordKey` 跨字段约束（**仅结构约束，属性不变量见 §11.4 校验规则**）：`operationCode` 必填且只能定位一个有效操作定义；`scopeMode=INSTANCE` -> `resourceCode`/`codeType` 必填（minLength 1）；`scopeMode=ALL` -> `resourceCode`/`codeType` 为 null。**条件绑定二选一（T-PERM-048）**：`conditionCode`（引用轨，值域=公共条件模板）与 `inlineCondition`（内联轨，`{expression}` CEL 表达式）同记录同时出现拒绝（VALIDATION_FAILED）；内联表达式须通过 CEL 编译（结果类型 bool、长度 ≤4096 字符、AST 节点数不超上限、仅引用已声明变量），否则 **20031**。**属性约束按主/子记录分类（见 §11.4）**：主权限 `conditionCode != null 或 inlineCondition != null` -> `canGrant=false`（🔧 T-PERM-041，20041）且公共条件必须启用（20042；内联条件随授权行无启停，天然满足）；子权限 `conditionCode`/`inlineCondition` 必须 null、`canGrant` 必须 false（20043），子权限 update 一律 20043。
- `plan.updates[]`：`id` 必填 + `canGrant`（三态：null=不改/true/false）+ `conditionCode`（三态：缺省或 null=不改/`""`=清除/非空=覆盖；**仅精确空串表示清除，全空白串按非空处理——条件码不存在则 20006，不静默清除**；值域=公共条件模板）+ `inlineCondition`（**T-PERM-048 内联轨；T-ACCESS-175 起为 `{expression}` 单字段 CEL 表达式**：非空=该记录最终条件为该内联表达式——规范化文本与其 SHA-256 哈希直接写在授权行上（不落 `permission_condition`），同事务清空公共条件引用；缺省/null=不改；与 `conditionCode` 非空互斥（`""` 精确空串 + inlineCondition 组合=换绑为内联，允许）；表达式编译不过 -> **20031**，不受 20042 约束）；与 `removes` 互斥（同 id 不得同时出现在两段）。
- **内联条件随授权行同生共死（T-ACCESS-175，取代 T-PERM-048 的 INLINE 模板行）**：`creates[].key.inlineCondition` / `updates[].inlineCondition` 携带的表达式经编译与规范化后写入授权行三列——`inline_condition`（规范化文本）、`inline_condition_hash`（其 SHA-256，64 位小写十六进制）、`inline_gateway_evaluable`（由服务端 AST 静态分析得出：仅引用 `request.*` 为 true，引用 `subject.*`/`resource.*` 为 false；客户端不可写）；`removes` 删除授权行、updates 改绑公共条件或清除条件时，内联条件随同一行写入或软删生效，**不存在独立的条件行，也就没有孤儿回收**；计划失败整体回滚——取消/失败零残留。门禁随授权入口 ROLE:MANAGE 携带（定案②：不单独要求 CONDITION 写权限——内联条件是授权记录属性，操作者本可选任意管理页条件挂授权，自造一条边际风险≈0）。
- `plan.removes[]`：integer 数组（记录 id）。
- `permissionItem`（响应 items）：`operationPermissionId` 授予的操作 ID（number；T-ACCESS-172 取代 `grantedBits` 位图）；`createdAt` local-date-time 无时区（如 `2026-04-20T10:30:00`，ISO-8601 无时区，非 RFC 3339）。

**语义**：请求携带角色 MANUAL 权限的**全部写意图**--`creates`（新建记录：主权限可带 children 一次性建树；子权限用 `parentPermissionId` 挂父）+ `updates`（直接修改现有记录的 canGrant/conditionCode/inlineCondition，不涉及资源/操作/范围）+ `removes`（删除记录：主权限级联删子、子权限单条删），后端**单事务执行 -> 任一失败整体回滚**。同一角色 + 资源/范围 + 操作 + 父权限最多一条 MANUAL 直接授权，`conditionCode/inlineCondition/canGrant` 是该记录的可变属性，不构成新分支。单事务原子执行，前端不再编排跨请求顺序。

**响应**：统一壳 `{ code: 200, message: "success", data: { "items": [...], "grantVersion": 3 }, requestId, traceId }`（完整持久化结果 + 保存后的授权版本，结构同 list 响应 data；不含 revision/currentRevision/replayed）。

**校验规则**（经 `prevalidateGrantPlan` 唯一预检入口执行，AppService 禁止自行拼门禁）：

- 目标抽象角色 `ROLE:MANAGE`（hasPermission 返回 boolean，必须显式判断 false 抛 SecurityException，先于一切分支）。
- **creates/updates 共用不变量（🔧 T-PERM-041，仅主权限；已落地 2026-08-30）**：
  - **条件不可转授（仅主权限）**：**主权限**（`creates[].key` 与 updates 目标为主权限）`conditionCode != null` 或 `inlineCondition != null` 时 `canGrant` 必须为 `false`——覆盖 `creates[].key` 及 updates 应用三态变更后的**最终状态**（判定与 update 是否同时携带 conditionCode/canGrant **无关**：只改 conditionCode 覆盖到当前 canGrant=true 的记录、或只改 canGrant=true 使已有条件的记录变为可转授，均按最终状态判定）；**子权限不适用本不变量**（子权限 create 非 null/false -> 20043，见下）；违反 -> **20041** `CONDITIONAL_PERMISSION_CANNOT_DELEGATE`（新错误码）。
  - **条件启用状态（🔧 2026-08-08 产品确认，新增 20042；已落地 2026-08-30）**：主权限 `conditionCode` **新写入或变更**时必须 `enabled=true`——creates 主权限与 updates 中 conditionCode 变化均适用（与 20041 同样按最终状态判定）；停用条件不得新建绑定或改绑（违反 -> **20042** `CONDITION_DISABLED`）；存量绑定（update 未变更 conditionCode）允许保留并回显标注——**"未变更"按解析后条件 id 比对（2026-08-30 设计定案）：update 重写与当前绑定同一条件（同 id）视同存量保留豁免 20042，清除（`""`）与缺省（`null`）不触发**；与前端选择器/复制同规则（新选限启用，源条件停用时复制入口禁用）；**子权限不承载条件，不受 20042 约束**（子权限带条件 -> 20043）。
**错误优先级（消除 20041/20043 重叠）**：**先按主/子记录分类**——① 子权限 create 的 `conditionCode`/`canGrant` 非 null/false 一律 **20043**（不再评估 20041/20042）；② 子权限 update 一律 **20043**；③ 20041/20042 仅评估主权限；④ 主权限同时违反多个不变量时按 **20041 → 20042 → 20033 → 其他** 顺序返回首个命中。
- **creates**：
  - **单直接授权唯一性**：主权限及子权限均按 `(role, resource/范围, operation, parentPermission)` 唯一；同键已存在 MANUAL 记录 -> **20033** `DIRECT_PERMISSION_CONFLICT`（conditionCode/canGrant 不参与身份；查重基于本请求 removes 软删生效后状态，合法"先删后同键重加"不误判；三种非 MANUAL 来源 AUTO_DEP/AUTHORITY_ROOT/BOOTSTRAP_SEED 均并列允许，2026-10-06 逐任务评审修正措辞）。主权限（`parentPermissionId` 缺省）可带 children 一次性建树；`canGrant` 缺省 false。
  - 子权限（`parentPermissionId` 非空）：父不存在 -> **20009**；父非主权限 -> **20010**；不得再带 children；**属性系统不变量（定案）**：`conditionCode`/`inlineCondition` 必须为 null/空、`canGrant` 必须为 false（与主权限无关，子权限不承载条件/再授予），违反 -> **20043** `SUB_PERMISSION_ATTRIBUTE_NOT_ALLOWED`；历史异常记录（已存在带条件/可再授予的子权限）只兼容读取与删除，不允许继续属性编辑。
  - **operationCode 适用性校验（已落地 T-PERM-040；T-PERM-125 起不区分其他类型）**：逐项校验必填的 `operationCode` 是否适用于 `recordKey.resourceTypeCode`——判定基于**有效（未停用）操作定义**，只读取计划涉及类型的定义：该类型存在同码专属定义时校验通过（全局操作概念已退役，无回退轨）；该类型下没有同码定义 -> **20005** OPERATION_NOT_FOUND，不区分操作码是否存在于其他资源类型（原 20008 `RESOURCE_TYPE_OPERATION_MISMATCH` 已退役，码值不复用）。MANUAL 新授权一条记录只对应一个操作（`operationCode` 必填）。**覆盖全部新记录形态**：`creates[].key`（主权限）、`creates[].children[]` 嵌套子权限、`parentPermissionId` 挂已有父记录的 create——不允许通过子权限形态绕过。
  - **条件不可转授 -> 20041**：见上方 **creates/updates 共用不变量**（2026-08-06 评审移置，此处不再重复）。
  - 逐项 `checkCanGrant`（资源/范围/操作结构键；操作者可转授记录按 T-PERM-041 必为无条件，因此 conditionCode 不参与授权传递身份）；不满足 -> **20040** `GRANT_CANNOT_DELEGATE`；SUB_PERM 约束（fail-closed，父域 resource_type 直查，§11.3）；`scopeMode`/资源兼容。
- **updates**：目标 id 必须存在且属于目标角色 -> 否则 **20036**；AUTO_DEP -> **20034**；AUTHORITY_ROOT -> **20061**（T-PERM-062：授权根种子行只读，随类型生命周期维护）；BOOTSTRAP_SEED -> **20074**（T-PERM-106：平台初始化种子行只读，与 §11 领头段及 §20.3 索引同口径，2026-10-06 逐任务评审补录）；墓碑孪生行（固定图身份存在 BOOTSTRAP_SEED 墓碑、行的操作命中其被撤销操作，且行为非种子来源）-> **20075**（bootstrap 校验方案 A 写守卫，2026-10-06 拍板；T-ACCESS-171 起带操作维度）；**目标为子权限（depend_on 非空）-> 20043**（子权限属性为系统不变量，不承载条件/再授予，仅可删除）；与 removes 互斥；**条件不可转授按最终状态判定（creates/updates 共用不变量，违反 -> 20041，见上）**；`canGrant`、`conditionCode` 或 `inlineCondition` 有变更 -> `canGrantPermission`；三者直接更新原记录，不创建新记录；**实际影响行数 ≠ 预期 -> 20036 整体回滚**；update 至少改 canGrant/conditionCode/inlineCondition，拒绝重复 ID 与 update/remove 交叉 ID。
- **removes**：主权限 id -> 级联删子（预期行为）；子权限 id -> 单条删；id 不存在/已软删/非目标角色 -> **20036**；AUTO_DEP -> **20034**；AUTHORITY_ROOT -> **20061**；**实际影响行数 ≠ 预期（并发删除/修改）-> 20036 整体回滚**。
- **无幂等中间件（定案）**：**砍 clientRequestId / @Idempotent / 幂等表**（幂等中间件实现取消（未登记看板））；前端 saving 期间按钮 disabled 防重复点击，超时提示刷新确认；后端靠单事务原子 + uk 约束 + 受影响行数断言保证不重复/不部分成功。执行顺序：① 认证 + ROLE:MANAGE 门禁（hasPermission 显式判断 false 抛 SecurityException）-> ② 取 RESOURCE_ENTITY 树写锁，锁内复核角色有效性并按 `expectedGrantVersion` 条件递增授权版本（不一致 -> **20082** 整批回滚，计划一行不落）-> ③ prevalidateGrantPlan -> ④ 单事务执行 + 受影响行数断言。
- **授权版本条件递增（T-ACCESS-171）**：版本存于独立表 `role_grant_version`，无记录视为 0（首次提交先以 0 写入版本行再条件递增）；递增在 RESOURCE_ENTITY 锁内执行，不读写 `abstract_role` 行。先于 prevalidate——陈旧授权页的提交不触发任何校验副作用（如自动授权重算）；prevalidate 或执行阶段失败时递增随事务回滚，版本不变。每次成功提交递增版本；同一事务内自动授权重算改动该角色 AUTO_DEP 行时再递增一次，响应返回最终版本。
- **砍（2026-08-02 起；其中 expectedRevision CAS / grant_revision 列 / 20037 已由上方授权版本乐观并发控制取代）**：`expectedRevision` CAS / `grant_revision` 列 / 20037 `VERSION_CONFLICT` / 20039 `IDEMPOTENCY_OPERATOR_MISMATCH` / 幂等表 `grant_plan_idempotency` / hash canonical / replayed/currentRevision / 20037 重试 machinery / clientRequestId / @Idempotent 中间件（幂等中间件实现取消（未登记看板））。
- 一次 `PermInvalidateEvent`（afterCommit）。

**错误码枚举（apply-grant-plan 链路，精简）**：20001 ROLE_NOT_FOUND / 20003 ROLE_DISABLED / 20004 RESOURCE_NOT_FOUND / 20005 OPERATION_NOT_FOUND / 20006 CONDITION_NOT_FOUND / **20031 CONDITION_RULES_INVALID（内联条件表达式编译不过：语法错误、未声明变量、超长/超 AST 节点上限/正则程序超限、非 bool；T-ACCESS-175）** / 20007 RESOURCE_TYPE_NOT_FOUND / 20009 PARENT_PERMISSION_NOT_FOUND / 20010 PARENT_PERMISSION_NOT_TOP_LEVEL / 20011 SUB_PERMISSION_RESOURCE_TYPE_NOT_ALLOWED / 20012 RESOURCE_CODE_REQUIRED（INSTANCE 缺 resourceCode 服务端兜底）/ **20033 DIRECT_PERMISSION_CONFLICT（同角色+资源/范围+操作+父权限的 MANUAL 直接授权已存在）** / 20034 AUTO_DEP_READONLY / 20036 PERMISSION_NOT_FOUND / 20040 GRANT_CANNOT_DELEGATE / **20041 CONDITIONAL_PERMISSION_CANNOT_DELEGATE（条件权限不可转授）** / **20042 CONDITION_DISABLED（🔧 2026-08-08 产品确认：新写入/变更的主权限 conditionCode 必须为启用状态）** / **20043 SUB_PERMISSION_ATTRIBUTE_NOT_ALLOWED（🔧 2026-08-08 定案：子权限不承载条件/再授予——create 非 null/false 或 update 目标为子权限均拒绝，系统不变量）** / **20061 AUTHORITY_ROOT_READONLY（T-PERM-062：授权根种子行只读——updates/removes/向其挂子权限拒绝，随类型生命周期维护，见 §13）** / **20074 BOOTSTRAP_SEED_READONLY（T-PERM-106：平台初始化种子行只读，不可修改或删除；2026-10-06 逐任务评审补录）** / **20075 BOOTSTRAP_TOMBSTONE_TWIN_READONLY（固定图墓碑身份孪生行只读，判定带操作维度；bootstrap 校验方案 A 写守卫，2026-10-06 拍板；T-ACCESS-171）** / **20082 GRANT_VERSION_CONFLICT（授权版本冲突：他人已先提交，本次计划一行未落；重新读取后按新版本提交，T-ACCESS-171）**；**砍 20037/20039**；20013/20014/20035 随旧子权限接口移除；20038 随同键重建语义废弃；20008 随操作定义按类型读取退役（T-PERM-125）。

> **操作定义按类型读取**（T-PERM-119 定向，2026-11-26 用户确认；[T-PERM-125](../archive/2026-12-04/tasks/T-PERM-125.md) 实施）：本接口的预检、`role-resource-permission/list` 与保存后的响应组装、§12.3.1 来源解释的目标解析都只读取相关资源类型的操作定义，不再装载全租户操作定义；预检的类型集合覆盖新建项、被更新行、被删除行与级联子权限。按 20008 区分「操作码存在于其他类型」的调用方此后统一收到 20005。

> **20040 reason 细分（T-PERM-062，2026-09-12）**：拒绝 message 形如 `Cannot delegate <key>; reason=<REASON>`；委托失败（NO_PERMISSION/NO_GRANT_RIGHT）且目标为自定义 resource_type（is_system=false）在租户内零条可转授覆盖行时，reason 为 **TYPE_GRANT_ORIGIN_MISSING**（类型未初始化/种子被直改库清除——前端据此引导到类型定义页确认所有者角色；种子行经产品链路不可销毁，该 reason 正常运维不应出现）。内置类型零可转授行是转授链收窄的设计状态，reason 维持 NO_PERMISSION/NO_GRANT_RIGHT。

<a id="contract-section-11-4-1"></a>
#### 11.4.1 授撤影响预览与生效集合（073 落地 2026-09-21；T-ACCESS-174 请求解耦 + 生效集合段）

`POST /api/access/role-resource-permission/preview-grant-plan`，管理入口，服务凭证不开放；固定图网关准入绑定 `ROLE:VIEW`（与 `list`、`sub-perm-allowed-types` 读/分档入口一致；`apply-grant-plan` 维持 `ROLE:MANAGE`；管理员所持 `ROLE:MANAGE` 经操作蕴含边覆盖放行，非空草稿预览在服务层强制 `ROLE:MANAGE` 守卫）。

**请求（T-ACCESS-174 预览/保存解耦 + 单类型过滤与分段开关）**：`{request: GrantPlanPreviewRequest, maxItems?: int, effectiveResourceTypeCode?: string, includeImpact?: boolean, includeEffective?: boolean}`。内层 `GrantPlanPreviewRequest = {domainCode?, roleTypeCode, roleExternalId, plan}`——与保存请求 `ApplyGrantPlanReq` 同源但**不含 `expectedGrantVersion`**（预览只读、不做版本漂移提示、不返回 `versionStale`；旧版本由保存时的 20082 拦截）；`plan` 结构与校验复用保存请求（三个列表可全空）。外层可选 `maxItems`（1..2000，缺省 500）；可选 `effectiveResourceTypeCode` 将生效集合投影与子孙展开收窄到单个资源类型（避免跨类型共享预算互相截断，缺省/空白=全类型，未知类型 fail-closed 返回空集）；可选 `includeImpact` / `includeEffective`（缺省均 true，分别控制是否计算授撤影响段与生效集合段——矩阵刷新传 `{effectiveResourceTypeCode, includeImpact: false, includeEffective: true}` 跳过影响 diff 两次额外推导，影响抽屉传 `{includeImpact: true, includeEffective: false}` 跳过子孙展开）。**门禁分档（2026-12-09 拍板）**：`plan` 三个列表全空 = 纯读形态（授权矩阵生效视图），放行 **ROLE:VIEW**；任一列表非空保持 **ROLE:MANAGE** 与保存同源（角色启用、授权委托/形状校验经 prepare 纯准备）。预览无数据库写入。

**响应 `R<GrantPlanPreviewResp>`**：`advisory=true`、`viewedAt`、`added`、`removed`、`retained`、`removedTotal`、`addedTotal`、`retainedTotal`、`totalCount`、`truncated`、`driftDetected`（授撤影响组，语义不变）＋ 生效集合段 `effective`、`effectiveTotal`、`effectiveTruncated`（T-ACCESS-174）：

- **授撤影响组**（AUTO_DEP 推导维度）：每个事实包含资源业务键、operationCode、conditionRef 与来源种子引用；retained 指受本计划影响但仍有其他显式来源支持的自动事实。conditionRef 为 NONE / EXISTING（conditionId/可见描述）/ INLINE（内联条件规范化哈希 `inlineConditionHash`；该哈希由本计划条目首次引入时带 requestItemRef），不将新条件预先落库。totalCount 为完整计算的影响事实数量，maxItems 只截断展示，truncated=true 时不能宣称明细完整。
- **生效集合段**（草稿应用后的最终有效操作集合）：`effective[]` 为单元格数组，每项 `EffectiveElement = {target: ResourceKey, scopeAll: boolean, operationCode: string|null, sources: EffectiveSource[]}`。构成 = 后置显式主行（存留 + 更新后 + 计划新建；子权限不进生效集）与 afterDesired AUTO_DEP 推导事实，各自经「操作蕴含闭包（`OperationCatalog` 前向覆盖集，同类型传递）× 资源树继承（有效子孙展开，与引擎展示面同口径；ALL 行不展开树）」投影到（目标资源 × 操作）单元格。**计算单一权威**：闭包/继承/推导全部由后端依据最新事实计算，前端不复刻任何传递覆盖推导（授权矩阵消费本段渲染，树级/操作继承开关为前端查看态过滤）。`scopeAll=true` 为该类型 ALL 虚拟行（resourceCode/codeType 为 null）。
- `EffectiveSource = {seed: SeedRef, grantSource, inheritedFrom: ResourceKey|null, viaOperationCode: string|null, conditionRef, canGrant, createdAt: string|null, childCount: int}`——两段标注：`inheritedFrom` 为资源继承段（目标行自身或 ALL 行时 null）、`viaOperationCode` 为操作覆盖段（本列直接授予时 null）；`seed` 为来源行引用（现有行 permissionId / 计划新建 requestItemRef / AUTO_DEP 未物化事实两者皆空）；计划新建 `createdAt` 恒 null。**预算保护**：`effective` 同受 maxItems 截断（前端矩阵调用建议传 2000），`effectiveTotal` 为完整单元格数，`effectiveTruncated=true` 时矩阵视图不完整、不能宣称全量。

事实元素统一为 `{fact: FactKey, seeds: SeedRef[]}`，嵌套形状如下（字段必须返回，nullable 字段明确为 null）：

- `ResourceKey = {resourceTypeCode: string|null, resourceCode: string|null, codeType: string|null}`，codeType 已归一为非空默认值（防御面资源已软删时字段为 null）。
- `ConditionRef = {kind: "NONE"|"EXISTING"|"INLINE", conditionId: long|null, conditionCode: string|null, inlineConditionHash: string|null, requestItemRef: string|null}`（conditionCode 为 EXISTING 的可见描述，防御路径可空；inlineConditionHash 为内联条件规范化文本的 SHA-256，64 位小写十六进制）。NONE 后四项均 null；EXISTING 仅 conditionId 与可见描述非空；INLINE 仅 inlineConditionHash 非空，另在「该哈希由本计划条目首次引入」时带 requestItemRef（如 `creates[0]`、`updates[1]`；creates 先于 updates，同哈希取首个），已落库的内联条件 requestItemRef 为 null。**同一规范化表达式（哈希相同）即同一条件身份**：不同条目写出的同一表达式合并为一个 INLINE 身份（T-ACCESS-175，与 AUTO_DEP 按哈希去重同口径；取代旧「同表达式不同条目不得合并」与 PREVIEW_INLINE 合成身份）。
- `FactKey = {resource: ResourceKey, operationCode: string|null, conditionRef: ConditionRef}`（渲染上下文缺操作定义时 operationCode 为 null）。
- `SeedRef = {permissionId: long|null, requestItemRef: string|null}`，现有显式来源返回 permissionId，新建预览来源返回请求条目位置，严格二选一（生效集合段的 AUTO_DEP 未物化来源为双空例外）。seeds 按身份排序，不返回完整路径组合。

影响组三组均按 ResourceKey 各字段、operationCode、ConditionRef(kind/id/hash/itemRef) 的元组顺序排列（字符串按 Unicode 码点、ID 按数值）；展示预算全局按 removed、added、retained 顺序取前 maxItems 项。生效集合按 typeCode → scopeAll（实例在前 ALL 在后）→ resourceCode → codeType → operationCode 元组序排列，来源按 SeedRef 身份序。

基于当前种子得到 beforeDesired、计划假想状态得到 afterDesired，并与实际 AUTO_DEP 标识已有漂移；不把 actual 缺行当“原来没权限”，也不伪称预览已修复漂移。空 plan 纯读形态下影响组恒空、生效集合为当前状态视图（driftDetected 时按 desired 投影而非滞留 actual 行）。预览失败按正常异常信封返回，前端显示“无法预览”；不返回伪造零影响。保存继续独立接受 ApplyGrantPlanReq，无预览 token/hash 字段（`expectedGrantVersion` 是授权页基线的授权版本，不是预览凭证）。

> **落地状态（T-PERM-073，2026-09-21；T-ACCESS-174 增强 2026-12-09）**：`PermissionGrantPlanDomainService` 拆纯准备 `prepare`（与保存同源校验；T-ACCESS-175 起内部由结构校验、解析装配、规则守卫、委托校验四个组件顺序执行，阶段顺序与错误码优先级不变）+ 保存阶段落库，预览经 `AutoGrantInsightDomainService`（prepare + 三次共享推导 before/after/affectedOld，retained=受影响但仍有其他显式来源支持，根来源经直接前驱 DAG 拓扑传播，不枚举完整路径）；AppService `@Transactional(readOnly=true, isolation=REPEATABLE_READ)` 单次一致视图，不取写锁、不写任何数据。T-ACCESS-174：内层请求解耦为 `GrantPlanPreviewRequest`（空 plan 绕过 20002 空计划拒绝，分档门禁 VIEW/MANAGE）；生效集合段由后置显式主行 + afterDesired 经蕴含闭包与子孙展开投影（`computeEffective`，操作目录按生效面涉及类型请求内新鲜装载；子孙分批防 IN 参数上限）。回归锁 `AutoGrantInsightPgIT`（真实 PG：retained/removed/added+INLINE 哈希身份/只读零写入/门禁/停用角色/漂移 + T-ACCESS-174 生效集合闭包/继承/AUTO_DEP 投影/ALL 行/计划新建来源/分档门禁）。前端：授权页矩阵改消费生效集合段（before/after 集合差推导三态标记），`source-chain.ts` 与全部 BigInt 位运算复刻删除；“预览影响”手动按钮 + 抽屉（M5 边界说明四要素；2026-09-21 用户定案）保留，保存独立不依赖预览。

<a id="contract-section-11-5"></a>
### 11.5 子权限类型只读查询（sub-perm-allowed-types，T-ACCESS-169 收口修订）

`POST /api/access/role-resource-permission/sub-perm-allowed-types`

授权弹窗子权限配置器专用**只读**契约：按**父资源类型**返回该父类型允许挂载的子资源类型，判定口径与 §11.3/§11.4 写侧白名单校验完全同源。自 T-ACCESS-169 起淘汰 `domain_config(SUB_PERM)` 与通配 `*`（`ALLOW_ALL`），改由 `resource_type_relation`（`ASSOCIATION_PARENT` ∪ `SUB_PERM_CHILD`）驱动，**不再按业务域分叉**。本接口只做配置查询，不触发权限缓存失效。

请求：

```json
{
  "domainCode": null,
  "roleTypeCode": "BASIC_ROLE",
  "roleExternalId": "role_admin",
  "parentResourceTypeCode": "MENU"
}
```

- `domainCode`（可选，授权页恒传 null，同 §11.2 list 的 domainCode 口径）、`roleTypeCode`、`roleExternalId`：**目标角色业务键，门禁定位用**（`resolveRoleId` 解析失败 -> 20001，见下方门禁）。
- `parentResourceTypeCode` 必填；资源类型不存在 -> **20007** `RESOURCE_TYPE_NOT_FOUND`。
- 可选 `parentResourceCode` / `parentCodeType`：提供主资源编码时叠加 §12.6 资源关系过滤（未引用的 SHARED 类型及不允许该主类型的关联类型剔除）。

响应 `data`：

| 字段 | 类型 | 口径 |
|---|---|---|
| parentResourceTypeCode | string | 回显请求父资源类型 |
| mode | string | `ALLOW_LIST` / `ALLOW_NONE`（T-ACCESS-169 取消通配 `ALLOW_ALL`） |
| reason | string\|null | `ALLOW_NONE` 时细分原因：`PARENT_NOT_CONFIGURED`（该父类型未配置任何 `ASSOCIATION_PARENT`/`SUB_PERM_CHILD` 子类型）/ `ASSOCIATION_NOT_AVAILABLE`（叠加主资源关系过滤后无可用子类型）；`ALLOW_LIST` 时为 null |
| allowedChildResourceTypeCodes | string[] | `ALLOW_LIST` 时返回允许的子资源类型集合（`ASSOCIATION_PARENT` ∪ `SUB_PERM_CHILD` 去重有序大写类型码）；`ALLOW_NONE` 时为空数组 |

`mode` 判定（与 `PermissionGrantPlanDomainServiceImpl.assertSubPermissionAllowed` 写校验**同一策略解析函数**，前端据 `mode` 过滤选择器，**不得前端硬编码允许集**）：

1. 按 `tenantId + parentTypeId` 从 `resource_type_relation` 批量查询全部 `ASSOCIATION_PARENT` 与 `SUB_PERM_CHILD` 子类型，反解为有效 `resource_type` 的全大写 `typeCode` 有序去重集合。
2. 集合非空 -> **`ALLOW_LIST`**；集合为空 -> **`ALLOW_NONE / PARENT_NOT_CONFIGURED`**。
3. 携带 `parentResourceCode` 时再按 §12.6 资源关系过滤；过滤后为空 -> **`ALLOW_NONE / ASSOCIATION_NOT_AVAILABLE`**。
- **大小写口径**：类型码在入库和比对时统一全大写标准化；响应返回规范大写 `typeCode`。
- **实现约束**：读写链路必须复用同一个策略解析函数（`PermissionGrantPlanDomainService.resolveSubPermissionPolicy`），保证"后端允许集 == 前端过滤集"。

- 门禁：`resolveRoleId(domainCode, roleTypeCode, roleExternalId)` 解析**失败 -> 20001** `ROLE_NOT_FOUND`；`hasPermission(ROLE, roleId, VIEW)` 为 false 时**抛 `SecurityException` 走统一访问拒绝**（与 §11.4 写入口同模式）。
- 错误码：不新增；`parentResourceTypeCode` 无效 -> 20007，角色定位失败 -> 20001，无 ROLE:VIEW -> 统一访问拒绝（全局异常处理）。

**实现绑定**：SUB_PERM 解析的唯一公开入口为 `PermissionGrantPlanDomainService.resolveSubPermissionPolicy(tenantId, parentResourceTypeCode)`，返回不可变策略对象 `SubPermissionPolicy { mode, reason, allowedTypeCodes, allows(childTypeCode) }`；Controller → `PermissionGrantAppService` → `planDomainService.resolveSubPermissionPolicy`；`prevalidate` 内部复用同一解析器（`policy.allows`）。**禁止在 AppService/Controller 另行编写 SUB_PERM 判断**，读写必须同源。

<a id="contract-section-12"></a>
## 12. resource 能力（资源实体、操作、服务接入与接口映射、资源依赖）
<a id="resource-directory"></a>
<a id="contract-section-12-1"></a>
### 12.1 资源与操作（resource-entity + operation-permission）

资源树的过滤后展示根规则与 §10.5 相同。资源树增加可选 `enabledOnly`：缺省/false 返回全部状态，true 仅返回启用资源。管理页缺省显示全部并沿用停用标识；授权、接口映射、依赖选择器显式请求 true，保持只选启用资源。资源列表继续显示全部状态（T-ACCESS-065 子项②，2026-10-04 确认）。

资源目录可见集合维持门票加裁剪，不按本次请求类型收窄；IN 规模按 heavy 用例与实际负载观测。三处树裁剪保留互引同步而不强行泛型化；改一处时核对其余实现，不把接受既有形态当作新增副本许可。[来源](../archive/2026-09-26/decision-registry-before.md)（原第 175 行；role/list 与 mapping/list 的旧类型级限制已被后续任务取代）。
| 接口                                          | 说明               |
| --------------------------------------------- | ------------------ |
| `POST /api/access/operation-permission/list`    | 查询操作权限       |
| `POST /api/access/operation-permission/detail`  | 查询操作详情       |
| `POST /api/access/operation-permission/create`  | 创建操作           |
| `POST /api/access/operation-permission/update`  | 更新操作           |
| `POST /api/access/operation-permission/remove`  | 删除操作，支持批量 |
| `POST /api/access/operation-permission/implication/list`   | 查询操作蕴含边     |
| `POST /api/access/operation-permission/implication/add`    | 新增操作蕴含边     |
| `POST /api/access/operation-permission/implication/remove` | 移除操作蕴含边     |
| `POST /api/access/resource-entity/tree`         | 查询资源树         |
| `POST /api/access/resource-entity/list`         | 查询资源列表       |
| `POST /api/access/resource-entity/detail`       | 查询资源详情       |
| `POST /api/access/resource-entity/create`       | 创建资源           |
| `POST /api/access/resource-entity/batch-create` | 批量创建资源       |
| `POST /api/access/resource-entity/update`       | 更新资源           |
| `POST /api/access/resource-entity/move`         | 移动资源树节点     |
| `POST /api/access/resource-entity/remove`       | 删除资源，支持批量 |
| `POST /api/access/resource-entity/sync`         | 资源实体专用幂等同步 |
| `POST /api/access/resource-entity/full-sync`    | 按 scope 全量校准资源 |

资源批删响应与全拒语义见[角色与资源批删结果](#batch-delete-result)。

**资源删除级联（统一资源删除入口，T-ACCESS-171）**：`resource-entity/remove`、`resource-entity/sync` 的 `DELETE`、`resource-entity/full-sync` 的缺失差异校准、`service-config/sync-v2` 的孤立资源清理与 `service-config/remove` 的孤立 API 资源清理经同一入口执行，任一通道删除同一资源得到同一业务结果：

- 波及集 = 子孙节点 ∪ EXCLUSIVE 专属子资源（迭代展开）；管理面 `remove` 的 SYNC 类型级联守卫（20055）对展开后的全集判定；单条同步 `DELETE` 保留 §19.1 的有子拒绝（`CHILDREN_EXIST`），到达入口的目标没有有效树后代。树子孙不按类型过滤：跨类型父子边只能来自绕过写入口的直写，这类后代随根资源一并软删；SYNC 类型级联守卫只在管理面 `remove` 上判定，同步通道（全量漂移删除、接口同步与服务删除的孤立资源清理）不做该守卫。
- 软删资源行与 `resource_association`；回收指向被删资源的全部授权行（MANUAL / AUTO_DEP / 种子）及其 `depend_on` 子权限（行上内联条件随行软删）。
- 指向被删资源的 API 映射行随行软删，所属服务的准入快照配置代次同事务递增（路由集变化，§25.2）；被删资源的路由此后按未注册路由拒绝。
- 收缩依赖声明与编译图，同事务重算受影响角色的 AUTO_DEP；受影响角色的授权版本同事务递增（§11.2）。
- 同步通道的元数据目标失效（`sync_metadata.target_id`）覆盖整个波及集。

**业务键定位（T-PERM-028 定稿）**：`resource-entity` 的 `detail/update/move/remove` 与 `operation-permission` 的 `detail/update/remove` 以业务键定位，不再接受内部 id（schema `uk_resource_entity` / `uk_operation_permission_typed` + `ck_operation_permission_resource_type_required` 非空 CHECK 共同保证唯一（原 `uk_operation_permission_global` 已随全局操作退役删除，T-PERM-049）；混合形态——detail/update 键字段平铺、move 嵌套、remove items 数组）：

```json
// resource-entity/detail（ResourceKeyReq 平铺）
{ "resourceTypeCode": "MENU", "code": "sys-mgmt", "codeType": "default" }
// resource-entity/update（ResourceUpdateReq：键平铺 + 可编辑字段；code 为业务键不可更新）
{ "resourceTypeCode": "MENU", "code": "sys-mgmt", "codeType": "default",
  "name": "系统管理", "path": null, "status": 1,
  "extra": "{\"k\":1}", "extraClear": false }
// resource-entity/move（ResourceMoveReq 嵌套；parent null=移动到顶层）
{ "resource": { "resourceTypeCode": "MENU", "code": "sys-mgmt", "codeType": "default" },
  "parent": null }
// resource-entity/remove（ResourceKeysReq）
{ "items": [ { "resourceTypeCode": "MENU", "code": "sys-mgmt", "codeType": "default" } ] }
// operation-permission/detail|update（OperationKeyReq / OperationUpdateReq：resourceTypeCode 必填）
{ "resourceTypeCode": "USER", "code": "VIEW" }
// operation-permission/remove（OperationKeysReq）
{ "items": [ { "resourceTypeCode": "USER", "code": "VIEW" }, { "resourceTypeCode": "ROLE", "code": "MANAGE" } ] }
```

| 规则 | 口径 |
|---|---|
| codeType | 可选，null/空白归一为 `default`（DDL 默认值）、去首尾空白（T-PERM-100 及其外评收口：写入与寻址全链同源——`TypeResolution` 资源解析（授权 INSTANCE 解析、依赖只读 API §12.3、菜单、管理面与 sync 父解析）、判定面引擎 ByCode 装载（check/batch-check/queryScopes）、依赖 manifest 声明装载（§19.10），统一按此口径归一） |
| 业务键查不到 | detail 抛 20004/20005；update/move 同（原 `data:null` 宽松形态已删除） |
| extraClear | boolean 可选；true=清空 extra 为 null（JSON null 无法区分「未传」与「清空」）；与 extra 同传 400 拒绝（T-API-004/U006 拍板，取代旧「优先于 extra」口径，§2.7） |
| move 校验 | 跨资源类型 / 目标父为自身或子孙 → 20053 RESOURCE_PARENT_INVALID（一类码两因，message 区分） |
| create/batch-create 父校验（T-PERM-068，2026-09-17 Q-007 定案②） | 与 move 同口径：业务键父 `parentResourceTypeCode` ≠ 自身类型 → 20053（拒绝/宽容收集跳过）；单条 create 裸 `parentId` 补父存在性（20004）与类型校验（20053），batch-create 裸 `parentId` 存在性既有、补类型比对；父业务键半传（只传 code 无 typeCode）仍按「无父造根」处理（与 sync 缺省回填语义有意不同——管理面交互式 API，半传视为前端缺陷更安全） |
| create/batch-create 查重身份（T-PERM-076，2026-09-22 实施定案） | 查重/重复身份=完整业务键（tenant+resourceTypeCode+code+归一 codeType，同 DDL `uk_resource_entity`）：同 code 跨资源类型、同类型跨 codeType 均可分别创建；batch-create 对**存量与本批已接受项**按完整键判重——命中项宽容收集逐项跳过（部分成功，不因重复项整批 SQL 失败），批内同完整键首项胜出；畸形项（code/name 空白）同样逐项跳过（items 不级联 Bean Validation 的既定拍板下由服务端收集，不再以 NOT NULL 违例连坐整批）；成功项响应 `id` 经完整键回查校准（insertBatch 不回填自增主键，回查先例=投影轨）；单条 create 语义不变（唯一索引兜底），并发插入按既有契约由唯一索引拒绝 |
| remove 未命中键 | 静默跳过（对齐原 ids 批删语义），级联软删子孙 |
| SYNC 类型只读（T-PERM-052；API 入列 T-PERM-069；T-ACCESS-169 切结构化列） | 目标类型声明 `type_definition.managed_mode=SYNC` 时 create/batch-create/update/move/remove 一律拒绝 **20055** `RESOURCE_EXTERNALLY_MAINTAINED`——message 按声明来源分两支：**内部来源**（`syncSourceService=access-service`，事实链路六类型 USER/ORG/MENU/ROLE/TYPE_DEFINITION/CONDITION + API，T-PERM-069 起）为「资源由系统事实链路维护（用户/组织/菜单/角色/类型定义/条件管理、服务接口同步 service-config/sync-v2——末项仅 API 适用），资源管理面只读: resourceTypeCode=X」；**外部来源**为「资源由外部来源维护，请到来源系统操作: resourceTypeCode=X, syncSourceService=Y」；**remove 的级联守卫覆盖删除全集（含展开的后代）**——入口虽已收紧同类型父边（T-PERM-068），DB 直写脏数据仍可能构成 MANAGED 根下含 SYNC 类型后代的跨类型子树，命中即整批拒绝不软删；读路径（tree/list/detail）不受限 |

> **resource 面 sortOrder 字段退役（T-ACCESS-036，2026-09-13）**：`resource_entity.sort_order` 全仓零读取方（列表分页 `ORDER BY id`、资源树不按该列排序），列与实体字段、SDK 双册 `ResourceCreateReq/ResourceUpdateReq/ResourceResp`、服务端 `ResourceResp/ResourceTreeResp`、`ResourceEntitySyncReq` 与 full-sync item、`ResourceTreeResp.ResourceTreeNode` 及全部写入点（管理面 create/batch-create/update、资源同步通道、service-config/sync 资源落库）一次性退役；前端提交与表单链路同批清理。仍携带 `sortOrder` 的旧载荷在反序列化层被拒（全局 ObjectMapper 严格模式，未知字段 → 400/90001 信封，与 T-PERM-053 operationCode 退役同机制）；`ResourceSortOrderRetiredTest` 锁定四 DTO 面行为。role/menu/org/type_definition 的 `sortOrder` 不在退役范围（各自在用）。

**读门禁（T-PERM-028 补齐 + T-ACCESS-052 实例准入）**：`resource-entity/tree`/`list`/`count` 类型级 `RESOURCE:VIEW` 通过全量；否则持任一 RESOURCE 实例 VIEW（含操作覆盖）者进入并按可见实例裁剪——树保留可见节点∪祖先导航链，list/count 将可见实体集合下推 SQL（先过滤再分页/计数，total 同口径）；零可见实例 403（fail-closed）。`resource-entity/detail` 门禁改实例级（先按业务键定位再判 RESOURCE:VIEW@实体，类型级 scopeAll 覆盖实例判定）。`operation-permission/detail` 补 `OPERATION:VIEW`（与既有 tree/list 门禁同口径；bootstrap §14.4 最小集已持有，不阻断首管理员）。

**resource_type 创建联动预置（T-PERM-028 实现定案；T-ACCESS-172 改为操作 ID 模型）**：`type-definition/create` 在 `typeKey=resource_type` 时同事务预置 CRUD 四操作 `CREATE/VIEW/UPDATE/DELETE` 及其蕴含边 `UPDATE → VIEW`、`DELETE → VIEW`（DDL CROSS JOIN 预置组模板同款；覆盖关系经蕴含边表达，操作不再占位）；非 resource_type 类型不预置。

**操作定义模型（T-ACCESS-172 去位掩码）**：操作身份是主键 `id`，`operation-permission/create` 请求仅 `resourceTypeCode/code/name`；code/资源类型码大写以及同类型同码唯一索引拒绝面保留。新建操作默认无覆盖出边（预置 CRUD 的 `UPDATE/DELETE → VIEW` 除外），由管理员经蕴含边接口显式配置；授权行、接口映射、蕴含边与依赖图均以操作 ID 引用操作。原 `binaryBit`/`inheritMask` 字段已退役：仍携带它们的请求在反序列化层被拒（全局 ObjectMapper 严格模式，未知字段 → 400/90001 信封）。

> **已退役（2026-12-08，T-ACCESS-172）**：T-PERM-077「操作创建掩码缺省归一」与 T-PERM-098「操作独占位写入边界」随位掩码模型退役——操作不再有位值与继承掩码，覆盖关系经 `operation_implication` 蕴含边表达并由写入口禁环（见下文「操作蕴含边接口」）；原「存量异常操作位按 §25.4 配置故障处理」口径一并失效，准入的目录核查收窄为映射引用完整性（§25.4）。

**操作生命周期与授权根联动（T-PERM-062，2026-09-12 grok 外评存量升级用户定案「补联动」）**：`operation-permission/remove` 对被删自定义类型操作同事务级联清理该操作的授权根种子行（生命周期通道回收，与 apply-grant-plan 20061 只读边界不冲突——同 T-PERM-050 类型删除级联先例；is_system 类型无种子不联动）。`operation-permission/update` 只更新名称——操作身份是 id，不存在位变更，原位变更迁移授权根随位掩码退役（T-ACCESS-172）。两入口与类型生命周期写路径共持 RESOURCE_ENTITY 树写锁并锁内重读（update 锁内重读类型与操作行——「删类型→同码重建」交错下锁前解析值指向已级联清理的死号）。

**操作删除全引用守卫（T-PERM-072 操作生命周期守卫，T-ACCESS-172 扩为全引用面）**：`operation-permission/remove` 批量删除时，全部引用面在首个写入之前校验，任一候选操作存在下列有效引用即整批拒绝 **20069** `OPERATION_REFERENCED`、零副作用：① MANUAL/AUTO_DEP/BOOTSTRAP_SEED 授权行（`role_resource_permission.operation_permission_id`；AUTHORITY_ROOT 基座行不算用户引用——仍按上文 T-PERM-062 同事务级联处理，已删角色持有的滞留行不计）；② 有效接口映射的 `required_operation_id`（含停用映射与类型删除间接路径，T-ACCESS-058）；③ `operation_implication` 蕴含边（任一端）；④ `PERM_MUTEX` 互斥规则引用；⑤ 依赖声明（触发操作或目标操作；降级为 REJECTED 的声明没有解析后的操作 ID，按声明原文的操作码匹配）与已编译 `resource_dependency` 边。处置=先撤销授权、改绑或删除映射、删除蕴含边或互斥规则；依赖来源须由所属服务经 manifest 重发收缩，无其他来源的 AUTO_DEP 随物化重算同事务回收。守卫通过后，操作删除对系统类型与自定义类型同样触发依赖声明重编译与受影响角色 AUTO_DEP 同事务完整重算；角色删除级联回收全部有效授权行（MANUAL+AUTO_DEP+AUTHORITY_ROOT，行上内联条件随行消亡）——全部删除通道一致（管理面 deleteRoles、组织/岗位删除经容器角色级联、abstract-role/sync DELETE 与 full-sync 漂移删除；物化器对已删角色不再推导并按 desired 恒空回收其 AUTO_DEP 行）。

**类型授权根生命周期（T-PERM-062，2026-09-12 定案——新类型首笔授权自举）**：全新自定义类型在租户内初始可转授行为 0，apply-grant-plan 委托校验（checkCanGrant 严格无旁路，§14.1 红线维持）下无人能完成首笔授权——通过类型生命周期产生受保护的首授基座（API 类型授权已退役，不参与此机制）：

- **创建即建基座**：`type-definition/create`（typeKey=resource_type）同事务向所有者角色写 CRUD 四操作的 `AUTHORITY_ROOT` 首授行（`grant_source=AUTHORITY_ROOT`；scopeAll + canGrant + 无条件 + 无实例 + 单操作 ID，形状由 DDL CHECK `ck_role_resource_permission_authority_root` 焊死）；所有者指针持久化于结构化列 `type_definition.grant_origin_role_id`（合法输入通道为顶层成对字段 `ownerRoleTypeCode/ownerRoleExternalId`，`roleTypeCode` 仅接受 `BASIC_ROLE`，缺省 `BASIC_ROLE/bootstrap-admin`）——`extra` 禁止再携带 `grantOriginRole` 等旧安全键（携带一律拒绝 **20044**）。
- **追加操作补种**：`operation-permission/create` 目标为自定义 resource_type 时同事务向同一所有者补种该操作的首授行（不钩则死锁转移到第五个操作）；`is_system` 类型不钩（内置类型转授链收窄是既有产品选择，T-PERM-027 口径维持）。
- **所有者变更迁移（用户定案：变更=转移而非叠加，T-ACCESS-169 迁至顶层字段）**：`type-definition/update` 携带成对顶层字段 `ownerRoleTypeCode/ownerRoleExternalId` 指向新所有者 → 新所有者先解析（不存在 20001/停用 20003 整单回滚），更新 `type_definition.grant_origin_role_id` 后同事务「先清后种」重整化——软删该类型全部 AUTHORITY_ROOT 行（含已删角色/误配旧 owner 残留，杜绝误配 owner 的一次性永久扩权——AUTHORITY_ROOT 经授权页不可改删，只补不迁则旧 owner 无产品内移除通道），再向新所有者补齐该类型全部有效操作的首授行；markRoles 覆盖旧 owners 与新 owner。未携带所有者字段 = 保留现值（指针无「清除」语义，所有权无空态）；仅传半边拒绝 **20044**；同值重提交 = 幂等无迁移；仅自定义 resource_type 允许迁移（其他 typeKey / is_system 类型 20044）。
- **种子行只读**：AUTHORITY_ROOT 行经 apply-grant-plan updates/removes（含向其挂子权限）一律拒绝 **20061** `AUTHORITY_ROOT_READONLY`（对齐 AUTO_DEP 只读 20034 先例）；类型删除级联清理是类型生命周期的回收路径（T-PERM-050 级联覆盖全部 grant_source）；角色删除级联是第二回收路径（拍板 A，仅删所有者角色时触及授权根行，[历史定案原文](../archive/2026-09-26/decision-registry-before.md) 2026-09-21）。
- **写入通道**：bootstrap 直写通道下沉为 `PermissionGrantPlanDomainService.seedGrants`（跳过 prevalidate/verifyDelegation、保留 validateSingleManualGrants + validateGrantAttributes 两条领域校验、幂等 insert-if-absent），bootstrap 固定图与类型授权根共用——「在委托不变量之外建立引导」而非开洞；checkCanGrant 与通用授权链零改动。
- **20040 reason 细分**：委托失败（NO_PERMISSION/NO_GRANT_RIGHT）且目标为**自定义 resource_type**（is_system=false）在租户内零条可转授覆盖行（canGrant=true + 无条件 + 范围匹配 + 蕴含边传递覆盖，任意角色）时，message reason 改判 `TYPE_GRANT_ORIGIN_MISSING`（区分「类型未初始化」与「操作者持有面不够」；内置类型零可转授行是转授链收窄的设计状态，reason 维持原值——用户定案 2026-09-12）。
- **恢复路径**：所有者角色被删除致授权根失能时，经 `type-definition/update` 重指所有者即恢复（迁移语义自动清理已删角色残留行并补齐新 owner）——产品内闭环，无需 reseed API（2026-09-12 实施期定案，取代立项时「不采 reseed」的纯结构防护口径：恢复面收敛进 update 单入口）。

**请求（类型查询参数）**：

```json
{
  "resourceTypeCode": "ORG"
}
```

| 参数 | 类型 | 口径 |
|---|---|---|
| resourceTypeCode | string\|null | 可选；null/缺省 = 不过滤，返回全量操作定义；空白串视同缺省（不过滤）；指定类型 = 仅该类型操作定义；**指定但类型不存在 = 空列表**（fail-closed 不回退全量，T-PERM-040 收口 2026-08-31，与 role-resource-permission/list 同口径）。原 domainCode 参数已删除（死参数：从未实现过滤、契约未登记语义、零调用方，2026-08-31 设计定案） |

> **已知不一致（2026-09-02 T-FE-018 需求对齐会登记，待办收口、暂不实施）**：`resource-entity/tree` 传 `resourceTypeCode` 但类型不存在时，类型解析失败视同未传 → 返回全类型全量资源树（**fail-open**），与本节 operation-permission/list 及 §11.2 role-resource-permission/list 的「未知类型 = 空列表 fail-closed」（2026-08-31 定案）口径不一致。授权页类型候选恒来自 type-definition 有效值，无页面触达路径（T-FE-018 联调不修，后端零改动纪律）；后续收口时对齐为空列表 fail-closed。注：tree 的 `domainCode` 是活参数（DomainClassifyService GLOBAL_PLUS 分类过滤），与 operation-permission/list 已删除的 domainCode 死参数无关。

> **全局操作概念退役（2026-08-30 设计定案，T-PERM-049）**：`operation_permission.resource_type` 由 DDL CHECK 强制非空——每个资源类型的操作定义完全独立，操作定义按类型隔离（唯一索引 `uk_operation_permission_typed` 保证同类型同码不异行）。原 `includeGlobalFallback` 合并参数、`resourceTypeCode 可空=全局操作` 键轨与「专属优先、全局回退」合并语义随概念一并退役（存量种子无全局行，无迁移成本；退役动机：当时授权行只存 `resource_type + granted_bits` 不存操作 ID，全局位与专属位同值时授权身份不可区分——同位异码互相越权；T-ACCESS-172 起授权行直接存 `operation_permission_id`，该不可区分性在存储层已不存在，全局操作概念不因此恢复）。

> **调用方门禁**：接口鉴权维持现状（`OPERATION:VIEW` 等既有接线），矩阵页消费方仍以既有页面门禁控制可见性。

- **操作覆盖语义（T-ACCESS-172）**：覆盖关系沿同类型 `operation_implication` 蕴含边传递——持有闭包内任一操作即覆盖目标操作（如 `MANAGE → UPDATE → VIEW`，则持 MANAGE 覆盖 VIEW 与 UPDATE）；边与闭包不跨类型，禁止混用其他类型的同码定义。判定面与展示面共用同一闭包口径（服务端按类型在请求内装载 `OperationCatalog` 计算，不缓存）；响应每项含 `resourceTypeCode` 与直接出边 `impliedOperationIds`，传递闭包不在响应中展开。

`operation-permission/list` 响应 `data.items[]`，每项为 `OperationPermissionResp`（**字段精确对齐 DTO**，P1-4 修正；T-ACCESS-172 起 `binaryBit`/`inheritMask` 由 `impliedOperationIds` 取代）：

| 字段 | 类型 | 口径 |
|---|---|---|
| id | number | 操作 id |
| tenantId | number | 租户 id |
| resourceTypeCode | string | 操作定义所属资源类型（全局操作概念已退役，恒非空） |
| resourceTypeName | string\|null | 资源类型名称 |
| code | string | 操作编码（**注意：字段名是 `code` 而非 `operationCode`**，T-FE-036 mock/前端类型按 `code` 建模） |
| name | string | 操作名称（**不是 `operationName`**） |
| impliedOperationIds | number[] | 本操作直接覆盖的操作 ID 集合（蕴含边出边，无出边为空数组）；传递闭包由服务端按蕴含边计算、响应不展开（T-ACCESS-172 取代 `binaryBit`/`inheritMask`） |
| createdAt | string | 创建时间 |
| updatedAt | string | 更新时间 |

操作线格式（`impliedOperationIds` 数组、update 请求仅业务键与名称、携带退役位字段的创建/更新请求在反序列化层被拒）由 `OperationPermissionWireFormatTest` 锁定，预置 CRUD 蕴含边由 `ResourceOperationKeyPgIT` 等容器用例锁定。前端不做位掩码建模（T-ACCESS-174）：操作定义页按 `impliedOperationIds` 展示直接出边并经蕴含边接口增删，授权页的来源链与生效集合由 `preview-grant-plan` 生效集合段下发（§11.4.1、[授权页前端设计](frontend/permission-grant.md)）。

**操作蕴含边接口（T-ACCESS-172）**：覆盖关系存于 `operation_implication(tenant_id, resource_type, parent_op_id, implied_op_id)`——parent 覆盖 implied，两端为同租户、同 resource_type 的有效操作；库内 `CHECK (parent_op_id <> implied_op_id)` 与唯一索引 `(tenant_id, resource_type, parent_op_id, implied_op_id)` 兜底，边为物理删除。

- `implication/add`：请求 `{resourceTypeCode, parentOperationCode, impliedOperationCode}`（三字段必填，大写编码规则同操作定义），响应 `OperationImplicationResp`：`id/resourceTypeCode/parentOperationId/parentOperationCode/impliedOperationId/impliedOperationCode/createdAt`。与操作定义写路径共持 RESOURCE_ENTITY 树写锁，锁内解析两端后校验：类型不存在 20021 `TYPE_CODE_NOT_FOUND`（与操作定义读接口同口径）、任一端操作不存在 20005；**自环、双向互相覆盖与任何会闭合有向环的边 → 20083 `OPERATION_IMPLICATION_CYCLE`**；同向边已存在 → **20084 `OPERATION_IMPLICATION_DUPLICATE`**；传递可达的冗余边（如已有 A→B→C 再加 A→C）允许。判环在该类型全部现有边上追加候选边后做迭代可达性检查（不递归）。
- `implication/remove`：请求同 add；边不存在时静默返回（幂等；覆盖关系未变，不触发 AUTO_DEP 重算与缓存失效），两端同码的自环请求同按边不存在处理。
- `implication/list`：请求 `{resourceTypeCode?}`，过滤口径同 operation-permission/list（缺省/空白=全量，指定但类型不存在=空列表），响应 `ItemsResp<OperationImplicationResp>`。
- 门禁：list 为 `OPERATION:VIEW`，add/remove 为 `OPERATION:MANAGE`。
- 写入副作用：边变更即覆盖关系变化（不影响依赖声明的编译结果与编译边集合，不重编译声明、不置 `service_manifest_sync.is_dirty`）——同事务按该类型定位编译图源端点并重算受影响角色 AUTO_DEP（AUTO_DEP 行有增删的角色递增授权版本，§11.2），同时登记相关服务编码与组织可见范围缓存失效，使判定面、可见范围与网关准入快照的候选集合随覆盖关系刷新；提交后立即生效（`OperationPermissionFreshnessPgIT`）。


> operation_permission 全链归 type 能力包（capability-structure §8.0 裁决 2），但其对外契约与 resource-entity 业务键体系强耦合、在原册即同节成文，本节按原册保持完整（语义零变化优先，T-ACCESS-040 迁移裁决）；type-definition 契约见 §13。

<a id="contract-section-12-2"></a>
### 12.2 服务与接口映射（service-config / resource-api-mapping）

**内置管理登记保护（T-ACCESS-110，2026-10-17 确认）**：`serviceCode=access-service` 禁止经租户管理 API 停用或删除，返回业务参数错误 `20044`，包含该登记的批量删除整体拒绝。名称、描述等其他字段按原规则维护，普通服务启停删除不受影响。页面同步禁止危险操作并说明原因；整体停用租户走独立平台运营。保护不覆盖离线部署维护，也不在重启时自动改写存量状态。

| 接口                                         | 说明                              |
| -------------------------------------------- | --------------------------------- |
| `POST /api/access/service-config/list`         | 查询接入服务                      |
| `POST /api/access/service-config/detail`       | 查询服务详情                      |
| `POST /api/access/service-config/save`         | 幂等保存服务（serviceCode 形状 `^[A-Za-z0-9][A-Za-z0-9._-]*$` ≤128，与凭证签发侧同宽——T-PERM-070 外评闭合） |
| `POST /api/access/service-config/remove`       | 删除服务，支持批量                |
| `POST /api/access/service-config/sync-v2`      | 新版接口与业务操作 FULL 声明，详见 §25.1 |
| `POST /api/access/service-config/apis`         | 查询服务接口映射列表（扁平）      |
| `POST /api/access/resource-api-mapping/list`   | 查询接口映射                      |
| `POST /api/access/resource-api-mapping/create` | 创建接口映射                      |
| `POST /api/access/resource-api-mapping/update` | 更新接口映射                      |
| `POST /api/access/resource-api-mapping/remove` | 删除接口映射，支持批量            |

**service-config / resource-api-mapping 契约要点（T-PERM-027 收口，2026-08-29）**：

- `list` 维持 `{}` 全量返回（设计定案：服务登记数量有界——租户内微服务个数，页面左栏目录面板本地过滤，无分页参数与分页响应）；门禁 SERVICE:VIEW 类型级（T-ACCESS-052 实例准入：类型级通过全量返回；否则持任一 SERVICE 实例 VIEW〔含操作覆盖，如 MANAGE 覆盖 VIEW〕者进入且结果按可见实例裁剪——service-a 负责人只见 a 不泄露 b；零可见实例仍 403，fail-closed）。
- `save` 幂等（`{serviceCode, name, basePath?, description?, status?, extra?, basePathClear?, descriptionClear?, extraClear?}`，按 `uk_service_config(tenant_id, service_code)` 定位，null 字段不更新）；`extra.syncTypes` 结构校验见 §19.9。`ServiceConfigResp` 含 `updatedAt`（保存与 FULL 同步回写 basePath 时刷新；`lastSyncedAt` 不设——无现成列且聚合推导语义模糊，登记不做）。**T-API-004（§2.7 统一协议）**：三字段补显式清空——`basePathClear`/`descriptionClear`/`extraClear` true 经 UpdateEntity 真实落 NULL（与新值同传 400、空白 400）；创建分支（config 不存在新建）携带任一 true 拒绝 **20044** `PERM_INVALID_PARAM`（新建无既有值可清，字段省略即为空）；`extraClear` 语义=撤销 `extra.syncTypes` 同步白名单声明——该服务 user/role 同步通道全拒（SECURITY_DENIED，fail-closed，重新提交 extra 即恢复）。
- `resource-api-mapping/update` 补 `extraClear`（T-API-004，§2.7 统一协议）：true 经 UpdateEntity 真实落 NULL；与 `extra` 同传 400、extra 空白 400；false/缺省无清空作用。
- `remove` 级联清理（设计定案）：同事务软删该服务**全部** API 映射（含 MANUAL 维护来源——服务已删则其路由不再存在，映射即死路径）+ 该服务 SERVICE_SYNC 自动维护的孤立 API 资源（FULL diff 同清理边界，§19.8；被其他服务跨服务手工映射引用的资源保留），事务提交后广播 Gateway 本地快照失效（受影响 serviceCodes）；整批失败整批不变更。孤立 API 资源的删除经统一资源删除入口级联（授权行、关系行与依赖收缩随行生效，见 §12.1 资源删除级联）；该服务名下的依赖发布足迹——`permission_dependency_declaration` 声明、`resource_dependency` 编译边与 `service_manifest_sync` 发布状态行——同事务清理并重算受影响角色的 AUTO_DEP（T-ACCESS-171）。该服务的 `sync_metadata` 不随服务删除清理：它是全量同步的所有权登记兼版本屏障（§19），服务删除不删除它同步进来的主体与资源，服务以同一编码重新登记后差异校准照常成立；§19.11 的同步已应用状态因此仍列出已删服务的 scope。
- `sync-v2` 仅接受 `syncMode=FULL`（§25.1）：DTO 校验层 `@Pattern("FULL")` 拒绝其他值（`MethodArgumentNotValidException` → HTTP 400，body `code=90001` 参数校验失败），增量策略已删除。管理员门禁 SERVICE:SYNC_INTERFACE 实例级（serviceCode）；服务凭证按 §24 校验租户与服务归属。旧 `/sync` 已退役。
- `apis` 与 `resource-api-mapping/list` 返回的 `ApiMappingResp` 含关联资源业务字段 `resourceCode/resourceName/resourceTypeCode`（批量补全；资源已软删时为 null，前端回退展示内部 `resourceEntityId`），另返回映射自身 maintainSource 及 requiredPermission（§25.1）——`apis` 实现委托 `list`（同层复用，门禁与补全单点）。`list` 门禁（T-ACCESS-055 实例准入）：请求带 `serviceCode` 按该服务实例 VIEW 校验；不带（管理全量列表）类型级 VIEW 通过即全量，类型级不过时持任一 SERVICE 实例 VIEW（含操作覆盖，如 MANAGE 覆盖 VIEW）者可进入、结果按可见服务裁剪（拒绝服务的映射不出现在结果中；可见性锚点=服务目录全集，可见服务无映射时返回空列表而非 403），零可见实例 403 fail-closed（`listServiceConfigs` 同款口径；翻 T-ACCESS-052 收口「resource-api-mapping/list 半边维持原登记」案）。
- `resource-api-mapping/create`/`update` 仍以内部 `resourceId` 绑定资源（§12.5 单条响应，§12 定案不随业务键切换）；登记实体固定从 API 资源树选择（数据源 `resource-entity/tree`），业务准入类型与操作独立选择；requiredPermission 与维护来源语义见 §25.1。
- 手工、同步、bootstrap 共用保存校验：非本租户有效 API 登记实体、缺失或损坏的业务操作、API 类型操作要求（2026-09-28 拍板整类收窄——API 授权退役后恒无候选，读侧对存量脏数据同报 20071）、映射 `pathPattern` 不是受支持的形态（规范化精确路径，或规范化前缀加尾部 `/**`，T-ACCESS-181，见 §25.1；请求里的每一行都校验，只改为停用的行同样拒绝）均按 **20071 ADMISSION_CONFIG_FAULT** 拒绝。更新省略 requiredPermission 仅保留并重新校验原操作引用；不得推测 VIEW。运行时启用映射缺失或损坏操作引用同样报配置故障（网关 503），不是普通无权限或公共路由。准入 MAY_ENTER 后仍由业务检查实际目标，映射绑定不产生 API 授权或资源依赖（T-PERM-054 收口，详见 §25）。
- 权限门禁：读 SERVICE:VIEW（list/detail/apis、mapping list；list 为 T-ACCESS-052 实例准入见上，detail 本即实例级）；写 save/remove = SERVICE:MANAGE、sync = SERVICE:SYNC_INTERFACE、映射 create/update/remove = SERVICE:MANAGE_API_MAPPING（批量 remove 按映射行 serviceCode 批量校验）。SERVICE:VIEW/MANAGE/SYNC_INTERFACE 已补入空库 bootstrap 固定图（死锁防护=持有解锁首管理员页面读写，MANAGE_API_MAPPING 与 DOMAIN:VIEW 先例）；转授口径（T-ACCESS-052，2026-09-23 拍板「最小集四条」）：SERVICE:MANAGE 与 SERVICE:MANAGE_API_MAPPING 两条类型级 scopeAll 行 **canGrant=true**（能力分立——SERVICE:MANAGE 行可转授构造 SERVICE:实例 的 VIEW 与 MANAGE（MANAGE 经蕴含边覆盖 VIEW）；SERVICE:MANAGE_API_MAPPING 行转授构造其自身；**单持 MANAGE 行不能构造 MANAGE_API_MAPPING 授权**（两操作间无蕴含边，需持 MANAGE_API_MAPPING 可转授行——首管理员两条都持故全能构造，service-a 负责人场景首授解锁））；VIEW/SYNC_INTERFACE 维持不可转授。存量已初始化库不自动重种（canGrant 属可变属性，bootstrap 漂移仅 warn 放行），订正语句登记 rebuild-runbook。

<a id="contract-section-12-3"></a>
### 12.3 资源依赖只读查询（/api/access/resource-dependency/*）

管理写路由 create/update/remove/batch-sync 已移除，管理台只读；所属服务使用 §19.10 manifest 发布声明。关闭路由不等于已迁移旧数据；旧库保全迁移支持已按自动授权设计 §10.1 退出，当前只支持当前 schema 新建库。

| 接口 | 请求 | 返回 |
| --- | --- | --- |
| `POST /api/access/resource-dependency/list` | `{resourceEntityId?: long}` | `ItemsResp<ResourceDependencyResp>` |
| `POST /api/access/resource-dependency/graph` | 同 list | 同 list，扁平边列表，由前端建图 |
| `POST /api/access/resource-dependency/check` | 源/目标资源业务键（typeCode、code、可选 codeType） | `DependencyCycleCheckResp` |
| `POST /api/access/resource-dependency/explain` | 角色业务键 + 可选 target 事实（§12.3.1） | `AutoGrantExplainResp` |
| `POST /api/access/resource-dependency/declaration-status` | `{sourceService?: string}` | `DependencyDeclarationStatusResp`（T-PERM-073） |

所有读入口执行 DEPENDENCY:VIEW 类型级门禁。list 保持全量不分页，关键词过滤由前端完成；graph 不含角色来源解释，角色解释见 §12.3.1。check 缺失资源返回既有 RESOURCE_NOT_FOUND，自依赖返回 hasCycle=true。

**declaration-status（T-PERM-073，2026-09-21 已落地）**：依赖声明只读诊断面——`manifestSyncs[]`（tenant+service 单行：`sourceService/publicationGeneration/revision/syncStatus(SUCCESS|PARTIAL|FAILED)/isDirty/lastSyncedAt`）+ `declarations[]`（声明行：`id/sourceService/declarationKey/compileStatus(RESOLVED|REJECTED)/rejectReason(RESOURCE_MISSING|TYPE_MISSING|OPERATION_INVALID|CROSS_OWNER|SELF_DEPENDENCY|CYCLE)/description` 与声明载荷业务键回显 `source*/target*` + `sourceOperationCode`（null=任意触发）/`requiredOperationCodes/updatedAt`）。声明载荷损坏（DB 直写/历史脏数据）时业务键字段防御性降级 null，诊断行仍可见状态与拒绝原因。REJECTED 行保留用于诊断，由所属服务重新发布恢复。`manifestSyncs[].publicationGeneration` 按十进制字符串序列化，前端保持 string 原样显示，避免超过 2^53 时精度丢失。

ResourceDependencyResp 提供 id、tenantId、源/目标实体 ID 与业务编码/类型/名称、sourceOperationId、sourceOperationCode、requiredOperationId、requiredOperationCode、description、ownerServiceCode、maintainSource、createdAt/updatedAt。编译图按目标操作展开为独立边行，一行对应「源操作 → 一个目标操作」；sourceOperationId 为 null 表示任意有效操作触发（此时 sourceOperationCode 为 null；T-ACCESS-172：操作以 ID 表达，取代原位串，操作码由后端批量反查一并回传，操作已失效时降级为 null）。聚合边 description 取诊断声明的描述，不代表全部来源。autoGrant 已从后端实体、响应、新 schema 与前端移除；历史开关仅随原表保全，不再决定新编译图是否生效。旧错误码 20048 退役且不复用。

<a id="contract-section-12-3-1"></a>
#### 12.3.1 角色自动授权来源解释（073 已落地 2026-09-21）

`POST /api/access/resource-dependency/explain`，管理入口，服务凭证不开放；固定图登记，服务端校验 DEPENDENCY:VIEW 类型级权限。输入 roleTypeCode、roleExternalId、可选 domainCode；可选 target（resourceTypeCode、resourceCode、codeType、operationCode、conditionId、inlineConditionHash，其中无条件须明确 conditionId=null；带内联条件的目标以 `inlineConditionHash`（授权行内联条件规范化哈希，64 位小写十六进制）定位，与 conditionId 二选一、同给拒绝 20027；哈希只校验形态不校验是否被引用，未知哈希的闭包即目标自身）；maxDepth 1..50 缺省 20，maxNodes 1..2000 缺省 500，maxEdges 1..10000 缺省 1000。

响应 `R<AutoGrantExplainResp>`：viewedAt、nodes、edges、totalNodeCount、totalEdgeCount、truncated、driftDetected。节点以完整逻辑事实键标识，包含资源/操作/条件、explicitSeed、desired、actualPermissionIds；边包含 fromNodeKey、toNodeKey、实际触发操作与声明引用。AUTO_DEP 缺失时 actualPermissionIds 为空而 desired=true；孤立存量 AUTO_DEP 以 desired=false 标识，不伪造来源。逻辑节点不能依赖 AUTO_DEP 主键。

`nodes[]` 元素为 `{nodeKey: string, fact: FactKey, explicitSeed: boolean, seedRefs: SeedRef[], desired: boolean, actualPermissionIds: long[]}`；FactKey/SeedRef 沿 §11.4.1（INLINE 身份的 requestItemRef 恒为 null）。nodeKey 是本次完整结果按 FactKey 元组排序分配的展示 ID（如 n1），仅在本响应内引用；节点身份始终来自 fact，不跨请求按 n1 合并。`edges[]` 为 `{fromNodeKey: string, toNodeKey: string, triggerOperationCode: string, declarationRefs: [{declarationId: long, declarationKey: string, sourceService: string}]}`（triggerOperationCode 防御路径可空），引用数组排序去重。

有 target 时从目标反向遍历直接来源；无 target 时遍历全集为推导图与未被 desired 支持的 actual AUTO_DEP 节点的并集，参与推导的种子（命中依赖边的显式根，2026-09-21 用户定案 B——未参与推导的显式授权不进解释视图，防孤点淹没推导链；完整授权清单走授权页 list）及孤立 actual 节点共同作为展示起点，按逻辑键排序后广度优先输出至 maxDepth/maxNodes；target 模式下选定目标事实保底入选输出节点——截断只挤祖先，不把查询目标本身挤出输出（2026-09-21 贴回外评定案，设计 §11 同批）。孤立 actual 节点也计入总数与预算，desired=false 且没有来源边，不伪造支持关系；只返回两个端点都已输出的边，再按起点/终点逻辑键排序取前 maxEdges 条，超限省略边也必须置 truncated。totalNodeCount/totalEdgeCount 是选定目标子图（无 target 为推导图与孤立 actual 节点的并集）的完整数量，不是已输出数量。有效但无授权/依赖关系的目标仍回显入口解析的完整 FactKey；前端候选必须携带资源码类型，不能把 BIZ 目标改查 default。desired=false 且 actualPermissionIds 为空时显示中性「未生成自动权限」，仅非空 actual 才显示「无来源存量」。actualPermissionIds 仅列对应 AUTO_DEP 行；显式 MANUAL 来源另由 seedRefs 表示。空数组表示无实际自动行，不能用 null 表示读取失败。

单次只读一致视图生成共享 DAG，源事实权限不表示用户当前必然 allowed。达到输出限额时显式截断，不能影响完整推导；界面选择节点按直接边逐段展开来源，不持久化或枚举所有完整路径。不存在跨请求冻结承诺；读取失败、角色不存在与权限不足沿正常错误信封处理。

> **落地状态（T-PERM-073，2026-09-21）**：端点已按上文实现（`AutoGrantInsightDomainService` 共享推导 + 反向闭包/BFS 深度限额 + nodeKey 按输出节点 FactKey 元组排序分配；声明引用按编译键匹配 RESOLVED 声明并按目标事实操作过滤（同编译键多声明的目标操作并集，引用只挂声明了该操作的原始声明）、触发判定与推导核心同口径含蕴含边传递覆盖）。target 解析错误码与写入口同口径：类型 20007 / 资源 20004 / 操作码在目标类型下没有同码定义 20005（只读取目标类型的操作定义，不区分是否存在于其他类型，T-PERM-125）/ 条件 20006 / 条件 ID 与内联哈希同给 20027（T-ACCESS-175）；角色业务键解析失败 20001 明确抛出（不以空结果掩盖）。driftDetected 按全角色 desired/actual 比对（漂移是角色级属性，不随 target 收窄）。AppService `@Transactional(readOnly=true, isolation=REPEATABLE_READ)`。前端（2026-09-21 用户定案：explain 入口仅依赖页查看器）：角色业务键输入 + 可选目标收窄 + 节点/边表展示，点选节点沿直接边本地展开；截断/漂移/读取失败显式提示，不以「无来源」掩盖。回归锁 `AutoGrantInsightPgIT`（全集 DAG/声明引用/target 闭包/截断 totals/target 截断保底/漂移与孤立 actual/门禁/目标解析错误）。

<a id="contract-section-12-4"></a>
### 12.4 旧依赖批量同步退役

`POST /api/access/resource-dependency/batch-sync` 不再注册 Controller 路由；替代通道为 §19.10 独立 MANIFEST FULL。旧维护来源和请求 DTO 不作为新发布输入，旧依赖仅按设计 §10.1 保全，不自动代服务发布。

<a id="contract-section-12-5"></a>
### 12.5 resource-api-mapping 单条响应约定

- `create`、`update` 成功后响应 `data` 为**单条**映射对象（与列表项结构一致），至少包含映射主键 `id` 及 `serviceCode`、`httpMethod`、`pathPattern` 等关键字段，便于调用方无需再发 `list` 即可确认结果。
- T-PERM-027：`ApiMappingResp`（`list`/`service-config/apis`/`create`/`update` 共用）另含关联资源业务字段 `resourceCode/resourceName/resourceTypeCode`（资源已软删时为 null），以及映射自身 maintainSource、requiredPermission（§25.1）。

<a id="resource-association-contract"></a>
### 12.6 专属归属与通用整类引用

本节由 T-ACCESS-145 定稿，T-ACCESS-146～150、T-FE-080 已实现并完成联合验收。范围包括类型声明、sync/full-sync 的关系与来源身份、持久化、生命周期、候选/只读接口、SDK、授权守卫与运行时消费，以及原页面和 example 接入。验收见[任务看板](../tasks/README.md)，完整语义见[资源关系设计](resource-association.md)。

- 专属类型的实例由指定业务服务维护，必须唯一归属某个主资源；通用类型的实例由 IAM 管理，业务服务维护主资源对整个通用类型的引用，不能提交实例子集。整类引用不授予权限，管理员仍可只授权其中部分实例。
- 候选及保存按 `resource_type_relation` 合并判定（`ASSOCIATION_PARENT` 自动允许作为该主类型的授权子权限，与 `SUB_PERM_CHILD` 显式白名单取并集）；专属候选按当前主资源归属限定，通用候选来自已引用类型的全部有效实例。未声明关系能力的类型保持原行为。引用维护不授予业务服务修改 MANAGED 实例的资格。
- 需要计算子权限的 query-scopes 与带父上下文 check/batchCheck 完整收集有效主授权来源；父 ALL 不遮蔽具体主授权下的子项。普通不计算子权限的布尔检查保留快速路径，条件及互斥不放宽。
- 通用 ALL 在有效整类引用下保留全范围含义，不能改成目录实例所表达范围的并集。专属 ALL 只覆盖当前主资源的有效专属实例；“选择当前全部”保存具体实例集合，不等价于 ALL。无父上下文的原直接检查和类型级授权根不虚构主资源。
- 解除整类引用时，清理明确依附当前主资源实例主授权、属于该通用类型的子授权；保留父 ALL 共享子项及 DIRECT/类型 ALL。解绑期间保留来源也不能在该主资源中贡献；重绑后它们可恢复，已删子授权须重新授予。
- 删除通用实例沿现有权限门禁进行，清理该实例授权，不删除整类引用或其他实例；同名重建为新身份。停用实例保留其授权但停止实例贡献，不缩窄独立类型 ALL。删除仍被整类引用的通用类型须拒绝，先解除引用。
- 关系模式及允许主类型声明在曾有实例、关系或用户业务授权（含软删除历史）时不可变更；AUTHORITY_ROOT 不计入业务授权。名称等普通字段仍可更新，不提供在线用途转换。

**类型声明（T-ACCESS-169 结构化升级）**：通过 `type-definition/create|update` 请求体顶层强类型字段 `associationMode` 与 `associationParentTypeCodes` 声明（分别持久化至 `type_definition.association_mode` 与逻辑关系表 `resource_type_relation(relation_kind='ASSOCIATION_PARENT')`；禁止再写入 `type_definition.extra`，携带旧键拒绝 20044）。模式为 `NONE`（缺省、维持原行为）、`EXCLUSIVE`（专属实例）或 `SHARED`（通用整类引用）；后两者要求非空、去重的允许主资源类型编码列表（全大写标准化，上限 200）。只允许自定义 `resource_type` 声明，非法模式、空列表、未知主类型及递归声明拒绝，不能降级为 NONE。EXCLUSIVE 必须为 SYNC，SHARED 必须为 MANAGED；主类型须为 NONE 且由合法业务服务 SYNC 维护，专属类型与主类型来源须一致。允许主类型声明不得包含自身或另一个关联类型。系统内置类型保持原声明，不隐式启用。模式及允许主类型变更守卫覆盖当前和历史实例、作为主/子目标的关系及非 AUTHORITY_ROOT 业务授权，不因授权或所属角色已删除而解锁；树锁内以数据库事实核验。

**发布复用现有资源 sync/full-sync**：不新增独立关系写端点或第二套版本账本。在 `ResourceEntitySyncReq` 和 FULL item 上增加：

| 字段 | 形状 | 语义 |
|---|---|---|
| `associationOwner` | 可选对象 `{resourceTypeCode, code, codeType, sourceEntityId}` | EXCLUSIVE 新建必填；其中 sourceEntityId 为预期主资源的不可复用来源身份；更新可省略并保留，提供时必须仍为同一有效主资源身份，不允许迁移归属；其他模式不得提供。与同类型树父 `parentResource*` 分离 |
| `referencedTypeCodes` | 可选字符串数组，最多 200 个唯一类型编码 | 仅合法主资源提供，完整替换该主资源的 SHARED 类型引用；省略/null 保持已有引用，空数组解除全部引用；只接受类型编码，不接受实例键或自由关系对象 |

业务键按现役规则归一。可信租户及服务身份仍取认证上下文，并与 `sourceService` 核验；持 RESOURCE_ENTITY 树锁后重新校验类型维护资格、目标类型及主资源。同一次发布中资源和关系原子提交，引用请求不能创建或修改 SHARED 实例。主资源/目标类型不存在时返回 `DEPENDENCY_MISSING`，不写资源、关系或消费该项版本；主资源暂时停用不阻止业务维护关系，但运行时不能贡献。

例：报表发布在原 UPSERT 载荷上添加 `"referencedTypeCodes":["DEMO_DATA_SCOPE"]`，既有 `sourceEntityId` 携带本地报表身份；字段发布添加 `"associationOwner":{"resourceTypeCode":"DEMO_REPORT","code":"sales-report","codeType":"default","sourceEntityId":"10"}`。同步摘要包含规范化关系字段，类型数组排序去重后参与摘要；相同版本且不同关系内容按现有版本冲突拒绝，严格重放不重复解绑清理或广播。FULL 继续现役逐项业务结果与技术异常整事务回滚协议，每项先完整验证再写；被请求显式包含但失败的项不作缺失项清理，缺失资源删除同时走关系生命周期。FULL 只覆盖原调用服务及 scope，不清理其他来源、SHARED 实例或其他主资源引用。FULL items 沿现役完整快照协议，不套用分页 200 上限；新增引用数组上限是单主资源预算。

**来源身份与删建（2026-10-21 用户确认）**：参与专属归属或通用引用的业务资源发布须携带非空、至多 256 字符的不可复用 `sourceEntityId`，由 IAM 持久化。主资源允许同业务编码删除重建，但新实例必须使用新的来源身份；当前有效实例的来源身份不可原地修改，同业务键的历史来源身份不可复用。专属归属请求的预期主来源身份必须与当前主资源匹配；旧报表身份 10 的字段事件不能绑定到同码新报表身份 20。身份核验先于版本重放确认，重复消息不能凭旧摘要获得“当前已发布”确认。级联删除须同步终止受影响专属资源的发布身份，旧版本/旧代次不能复活已删除实例。未声明且未参与关系的普通类型保留原同步契约，不强制所有旧调用方提交来源身份。拒绝类别为 `NON_RETRYABLE / RESOURCE_ASSOCIATION_IDENTITY_CONFLICT`；主资源尚未发布来源身份属于 `DEPENDENCY_MISSING / ASSOCIATION_OWNER_NOT_READY`。

**管理只读接线**：复用 `resource-entity` Controller/AppService，增加以下 POST + JSON 入口；写仍走上述业务同步。

| 入口 | 请求与响应 | 门禁与结果 |
|---|---|---|
| `/api/access/resource-entity/association-candidates` | 请求 `parentResource: ResourceKeyReq`、`resourceTypeCode`、`pageNum/pageSize`；响应 `PageResp<ResourceResp>` | 复用资源目录门票及可见集合，按唯一 SUB_PERM 策略、主资源有效性与关系过滤，过滤先于分页及 total；pageSize 默认 20、最大 200，超限 400。客户端逐页加载，不能将首屏当全量 |
| `/api/access/resource-entity/association-detail` | 请求 `ResourceKeyReq`；响应 `{associationMode, associationOwner, referencedTypeCodes, exclusiveResourceCount, referencingResourceCount, sourceService}`；owner 为 `{resourceTypeCode, code, codeType, name, status}`，引用编码有序去重 | 与资源 detail 相同实例 VIEW 门禁；只读展示归属、整类引用及来源。referencingResourceCount 为通用类型被引用次数，实例不保留独立引用子集；专属 owner 来自实际关系 |

关联类型候选无归属实例时返回空页；SHARED 未引用时返回业务错误 20080，与已引用但目录为空区分；主资源缺失为 20004、类型缺失为 20007、SUB_PERM 不允许为 20011、无目录权限或当前候选全被可见性裁剪时为 403；技术读取故障仍为技术异常，不包装成空页。NONE 类型在显式主上下文候选请求下只应用原 SUB_PERM 和目录规则。父范围为 ALL 的配置继续沿原类型候选入口；写侧按声明的允许主类型检查，运行时对实际主资源应用关系，不枚举并固化所有主资源关系。

`sub-perm-allowed-types` 增加可选 `parentResourceCode` / `parentCodeType`：提供主资源编码时，类型候选同时剔除未引用的 SHARED 类型及不允许该主类型的关联类型；EXCLUSIVE 类型即使当前没有实例仍可提供，支持首次配置。省略主资源编码时按父 ALL 的类型上下文，只做声明适用性过滤，不要求当前已有引用实例。SUB_PERM 的解析仍唯一复用原策略入口；过滤后无允许类型返回 `ALLOW_NONE / ASSOCIATION_NOT_AVAILABLE`，不把缺关系误报配置损坏。资源树节点补 `associationMode` / `associationOwner`（同上 owner 形状）；enabledOnly=true 时专属实例还须有有效且启用的归属主资源。

SDK 单源请求为 perm-common 的 `ResourceEntitySyncReq`、`ResourceEntitySyncItem`、`ResourceEntitySyncScope`、`ResourceEntityFullSyncReq`、`SyncVersionRef` 和 `ResourceAssociationOwnerReq`。`PermissionFeignClient.syncResource/fullSyncResources` 同时提供配置凭证与显式凭证头重载；候选和详情是用户管理面入口，不在 SDK 支持范围（[服务认证 §3.6](service-authentication.md#sdk-client-scope)）。原注册 starter 的 ResourcePreparation 闭包可复用这些调用，不从依赖 manifest 推导归属或引用。

**关系错误分类**（保留现有错误码，新增资源关系段）：

| 码 | 名称 | 适用 |
|---|---|---|
| 20080 | RESOURCE_ASSOCIATION_REQUIRED | 管理候选或授权保存缺少合法归属/通用类型引用，或目标不属于当前主资源 |
| 20081 | RESOURCE_ASSOCIATION_CONFLICT | 专属改归属、类型关系声明被现有使用锁定、删除仍被引用的类型、跨归属树边 |
| 20044 | PERM_INVALID_PARAM | 关系声明/请求形状或模式组合不合法；Bean Validation 形状错误仍按现有 HTTP 400 信封 |

sync 复用结果壳和 retryClass，不把结果拒绝改成 HTTP 成功即已应用：缺主资源为 `DEPENDENCY_MISSING / ASSOCIATION_OWNER_NOT_FOUND`，缺引用类型为 `DEPENDENCY_MISSING / ASSOCIATION_TYPE_NOT_FOUND`；不合法归属/声明/引用为 `NON_RETRYABLE / RESOURCE_ASSOCIATION_INVALID`；维护来源不符继续 `SECURITY_DENIED / RESOURCE_TYPE_OWNERSHIP_DENIED`。数据库/RPC 等故障不得包装成业务缺失。服务认证及 SDK 继续沿 §19/§24，不增加客户端自报租户或可信来源字段。

**运行时输出**：关系适用性在共享引擎读流程中批量装载，具体实例及树闭包不得跨关系边界；运行时原始授权事实保留实际来源，不伪造新的授权记录。有主上下文时，EXCLUSIVE 的有效范围由当前主资源有效专属实例限定；query-scopes 将其实际范围输出 INSTANCE 或 EMPTY，不能向消费者输出无限范围 ALL。SHARED 在有效整类引用下保留原 INSTANCE/ALL 语义。无合法关系或对象停用导致没有适用授权来源时输出 DENIED；有合法覆盖但条件/互斥过滤清空时为 EMPTY；专属 ALL 合法但当前有效实例集合为空时为 EMPTY。check/batchCheck 中目标不在关系内返回 `RESOURCE_NOT_IN_PARENT_CONTEXT`，主资源或目标停用同样不能被类型 ALL 短路放行。NONE 类型、无父上下文直接检查及授权根的原行为不扩围；权限不足与配置损坏、技术故障继续区分。

专属范围展开计入引擎输出规模与耗时观测计数（T-PERM-115 起 `maxOutputEntries`/deadline 退役为观测线，超阈仅 WARN 不再拒绝）；`outputReadLimit` 探测上限已移除，专属范围按真实范围全量读，不截断为貌似完整的授权范围。新读取首期批量直查数据库，不建立关系缓存；角色授权回收、状态变化及准入快照影响沿现有 afterCommit 失效和 TTL 预算，不承诺跨服务即时撤权。

**消费者适用边界**：手工 `depend_on` 子授权保存验证实际主资源关系；父 ALL 下子项按允许主类型验证，实际关系延后有主资源上下文的运行时检查。DIRECT（含自动依赖物化出的直接事实）和 AUTHORITY_ROOT 没有可虚构的主资源，创建时沿原授权/来源规则，不强行绑定某张报表；它们在带主上下文消费时仍受关系限制。自动依赖不能创建归属/引用，资源删除引起的依赖收缩和角色重算沿既有领域入口执行。操作准入只核结构并要求最终检查，普通视图保留真实授权及其来源，不把当前不可贡献的配置伪装成已删除。树判定与展示展开在 EXCLUSIVE 类型上限于同一归属，SHARED 只在整个类型已引用时进入该主上下文；无关联语义的查询不增加关系表扫描。

**清理事务与失效**：解绑按发布预校验批量装载待删子授权，实际接受发布后才执行删除；版本拒绝不执行清理。本能力适用资源删除时同时清理其具体实例授权及依附子项，并按受影响角色重算自动授权；新增清理限定关联类型或已登记关系来源身份的资源，未声明能力的普通 NONE 同步资源保持原生命周期。关系与授权清理同事务完成（授权行上的内联条件随行消亡，T-ACCESS-175 起无独立条件回收），`markRoles` 沿提交后失效。清理的变更审计（原 `RESOURCE_ASSOCIATION_GRANT_CLEANUP` 事件）已随 T-ACCESS-164 移除；保留的共享来源不在清理范围内。

<a id="contract-section-13"></a>
## 13. type 能力（类型定义与操作权限）
<a id="type-lifecycle"></a>

<a id="contract-section-13-1"></a>
### 13.1 type-definition（/api/access/type-definition/*）

| 接口                                    | 说明                 |
| --------------------------------------- | -------------------- |
| `POST /api/access/type-definition/list`   | 查询类型定义         |
| `POST /api/access/type-definition/detail` | 查询类型详情         |
| `POST /api/access/type-definition/create` | 创建类型             |
| `POST /api/access/type-definition/update` | 更新类型             |
| `POST /api/access/type-definition/remove` | 删除类型，支持批量   |

**类型投影删除与授权写入互斥**：类型删除对全部类型键都与授权写入共持 RESOURCE_ENTITY 锁——TYPE_DEFINITION 投影级联软删授权行并递增角色授权版本，隶属该锁域；含 role_type 时按 ABSTRACT_ROLE → RESOURCE_ENTITY 的顺序取锁，取锁后重读类型行。原「纯 user_type/role_type 删除尚未共持该锁、可能留下 fail-closed 悬挂授权」的剩余交错边界随 T-ACCESS-171 关闭（原口径见[历史定案原文](../archive/2026-09-26/decision-registry-before.md)原第 83 行）。

**type-definition 契约要点（T-PERM-023 收口，T-ACCESS-169 结构化升级）**：

- `create`：`{typeKey, typeCode?, name, description?, sortOrder?, extra?, managedMode?, syncSourceService?, associationMode?, associationParentTypeCodes?, subPermChildTypeCodes?, ownerRoleTypeCode?, ownerRoleExternalId?}`——`typeValue` 由服务端在 tenant+typeKey 内自动分配（全量行含软删行 max+1，软删不复用；`typeKey=resource_type` 另跳过[§13](#contract-section-13) 登记的退役 type_value）；`typeCode` 留空按 `<TYPEKEY大写>_<typeValue>` 生成，显式提供时查重（重复 20049）；`isSystem` 固定 false。`managedMode`/`syncSourceService`/`associationMode`/`associationParentTypeCodes`/`subPermChildTypeCodes`/`ownerRole*` 仅 `typeKey=resource_type` 消费（非 `resource_type` 携带拒绝 **20044**）。`ownerRole*` 必须成对提供、缺省 `BASIC_ROLE/bootstrap-admin`、`roleTypeCode` 仅 `BASIC_ROLE`（容器角色拒绝 **20044**），解析后写入 `type_definition.grant_origin_role_id`；角色不存在（**20001**）/停用（**20003**）整单回滚。`subPermChildTypeCodes` 写入 `resource_type_relation(relation_kind='SUB_PERM_CHILD')`，禁止包含通配符 `*`、自身类型或不存在的资源类型（均拒绝 **20044**）。`extra` 仅存纯业务扩展 JSON，携带已晋升旧安全键（`managedMode`/`syncSourceService`/`associationMode`/`associationParentTypeCodes`/`grantOriginRole`）一律 fail-closed 拒绝 **20044**。
- `update`：`{typeId, name?, description?, descriptionClear?, sortOrder?, extra?, extraClear?, managedMode?, syncSourceService?, associationMode?, associationParentTypeCodes?, subPermChildTypeCodes?, ownerRoleTypeCode?, ownerRoleExternalId?}`——`descriptionClear=true` 与 `extraClear=true` 经 `UpdateEntity` 真实落 NULL（各自与对应值同传拒绝 400/20044，空白拒绝 400）；未传的强类型字段沿用当前值；`managedMode` 切回 `MANAGED` 时自动清空 `syncSourceService`，`associationMode` 切回 `NONE` 时自动清空 `associationParentTypeCodes`；`subPermChildTypeCodes` 传空数组 `[]` 清空该类型的普通子权限白名单。仅自定义 `resource_type` 允许携带成对 `ownerRoleTypeCode`/`ownerRoleExternalId` 迁移 `grant_origin_role_id`（同事务先清后种重整化 `AUTHORITY_ROOT`）。
- `detail`/`list` 响应 `TypeDefinitionResp` 顶层返回强类型字段：`managedMode`、`syncSourceService`、`associationMode`、`associationParentTypeCodes`、`subPermChildTypeCodes`、`grantOriginRoleId`、`ownerRoleTypeCode`、`ownerRoleExternalId` 及纯业务 `extra`。`list` 分页/排序/门禁规则不变（类型级 `TYPE_DEFINITION:VIEW` 或任一实例级 VIEW）。

**resource_type 类型所有权声明（T-PERM-052 定案，T-ACCESS-169 迁至表列）**：所有权声明持久化于 `type_definition.managed_mode`（`MANAGED` 缺省 / `SYNC`）与 `type_definition.sync_source_service`（`CHECK` 约束保证 `MANAGED` 必 NULL、`SYNC` 必非空）。新建或将 `(managedMode, syncSourceService)` 变更为外部 `SYNC` 来源时，`syncSourceService` 须为已注册启用服务（`access-service` 仅 `is_system=true` 系统预置七类 USER/ORG/MENU/ROLE/TYPE_DEFINITION/CONDITION/API 种子声明；`API` 钉死 `SYNC+access-service`；其余保留内部来源拒绝 20044）；`update` 若未改变 `(managedMode, syncSourceService)` 有效值，即使原来源服务当前已停用，仍允许编辑名称、描述、扩展属性、子权限白名单与所有者角色（停用服务拦截同步写入由同步入口单独负责）。规则：SYNC 类型归来源服务独占同步（§19.1），管理面 CRUD 只读（20055）；系统预置类型所有权声明不可变更（20056）；自定义类型存在有效资源行时不可变更所有权声明（20056）或关联模式（20081）。`remove`：类型下存在有效资源行/用户行/角色行拒绝 **20056**，仍被关联引用拒绝 **20081**；删除自定义 `resource_type` 同事务级联软删操作定义、类型授权行与 `TYPE_DEFINITION` 投影行，并物理删除其在 `resource_type_relation`（主/子两端）与 `biz_domain_resource_type` 的逻辑关系行，提交后失效 `TYPE_VALUE`/`TYPE_CODE` 缓存与受影响角色快照。

**类型所有者与角色删除（T-PERM-099，T-ACCESS-169 切结构化列）**：`abstract-role/remove`（§10.3）按 `type_definition.grant_origin_role_id`（含未显式设值类型对应的缺省所有者 `BASIC_ROLE/bootstrap-admin`）检查引用——若最终删除集（含级联子孙）命中任意有效 `resource_type` 的所有者角色，整批拒绝 **20073** `ROLE_GRANT_ORIGIN_CONFLICT`。恢复/迁移路径：先经 `type-definition/update` 携带新 `ownerRoleTypeCode`/`ownerRoleExternalId` 迁移所有者并重建 `AUTHORITY_ROOT`，再删除原角色。

<a id="contract-section-13-2"></a>
### 13.2 operation-permission（/api/access/operation-permission/*）

| 接口                                          | 说明               |
| --------------------------------------------- | ------------------ |
| `POST /api/access/operation-permission/list`    | 查询操作权限       |
| `POST /api/access/operation-permission/detail`  | 查询操作详情       |
| `POST /api/access/operation-permission/create`  | 创建操作           |
| `POST /api/access/operation-permission/update`  | 更新操作           |
| `POST /api/access/operation-permission/remove`  | 删除操作，支持批量 |

> 操作权限端点的业务键定位、类型查询参数、响应字段与授权根联动契约与 resource-entity 同节成文，见 §12.1（原册 §12 整节迁移，语义零变化）。

<a id="contract-section-14"></a>
## 14. domain 能力（业务域）
<a id="domain-classify"></a>

<a id="contract-section-14-1"></a>
### 14.1 biz-domain（/api/access/biz-domain/*）

| 接口                                    | 说明                 |
| --------------------------------------- | -------------------- |
| `POST /api/access/biz-domain/list`        | 查询业务域           |
| `POST /api/access/biz-domain/detail`      | 查询业务域详情       |
| `POST /api/access/biz-domain/create`      | 创建业务域           |
| `POST /api/access/biz-domain/update`      | 更新业务域           |
| `POST /api/access/biz-domain/remove`      | 删除业务域，支持批量 |

**biz-domain 契约要点（T-PERM-026 收口，T-ACCESS-169 合并域分类）**：

- `detail`/`update` 按业务键 `code` 定位：`detail` 请求 `{domainCode}`，未知编码返回 `data=null`；`update` 请求 `{domainCode, name?, description?, classificationDeclared?, resourceTypeCodes?}`——`code` 不可改，未传 `classificationDeclared`/`resourceTypeCodes` 保持现有归类不变；未命中 **20017** `DOMAIN_NOT_FOUND`。
- `create`：`{code, name, description?, global?, classificationDeclared?, resourceTypeCodes?}`——编码重复 **20052** `DOMAIN_CODE_DUPLICATE`；`global=true` 每租户唯一（冲突 **20057** `DOMAIN_GLOBAL_EXISTS`）且创建后不可变。
- **结构化域分类（T-ACCESS-169 取代原 `domain_config(CLASSIFY)`）**：
  - `classificationDeclared`（布尔，持久化于 `biz_domain.classification_declared`）与 `resourceTypeCodes`（大写资源类型编码数组，上限 200，持久化于逻辑关系表 `biz_domain_resource_type`）表达该域归类声明。
  - `classificationDeclared=false` 与非空 `resourceTypeCodes` 互斥（拒绝 **20044**）；`update` 时 `classificationDeclared=true` 必须伴随非 null 的 `resourceTypeCodes`（省略拒绝 **20044**，清空须显式传 `[]`；`create` 允许省略并建为空声明）；`resourceTypeCodes` 含空白、通配符 `*`、非法字符、重复项或超 200 项拒绝 **20044**，含不存在资源类型拒绝 **20007** `RESOURCE_TYPE_NOT_FOUND`；显式传入 `resourceTypeCodes`（含空数组 `[]`）且未设 `classificationDeclared=false` 时自动置 `classificationDeclared=true`。
  - 全局域双态语义：`classificationDeclared=false` 时动态补集（全部有效资源类型减去所有非全局域认领类型）；`classificationDeclared=true` 时按 `biz_domain_resource_type` 显式清单收窄（空清单即全局域零类型）。
  - 同一资源类型允许归属多个业务域；反查单域归属（`DomainClassifyService.findDomainIdsByTypeCodes`）按 `biz_domain.id ASC` 确定性排序，未命中非全局域则兜底全局域。
- `list`：`{keyword?, pageNum?, pageSize?}` → 分页结构（§2.3），排序 `code, id`。门禁 `DOMAIN:VIEW`。
- `remove` 删除保护（**20051** `DOMAIN_DELETE_CONFLICT`）：全局域（`global=true`）不可删；域下仍存在 `biz_domain_resource_type` 映射行时拒删（需先经 `update` 清空归类）；整批校验失败整批不变更。
- `BizDomainResp` 返回 `{id, tenantId, code, name, description, global, classificationDeclared, resourceTypeCodes, createdAt}`。
- 权限门禁：读（list/detail）`DOMAIN:VIEW`；写（create/update/remove）`SYSTEM_CONFIG:MANAGE`。

<a id="contract-section-14-2"></a>
### 14.2 domain-config（已随 T-ACCESS-169 退役）

`domain_config` 表及 `/api/access/domain-config/{list,detail,save,remove}` 四个端点已随 T-ACCESS-169 移除，错误码 `20018`（`DOMAIN_CONFIG_NOT_FOUND`）与 `20058`（`DOMAIN_CONFIG_CONCURRENT_CONFLICT`）退役且不复用：

- 原 `CLASSIFY` 归类配置迁至 §14.1 `biz-domain`（`biz_domain.classification_declared` + `biz_domain_resource_type`）。
- 原 `SUB_PERM` 子权限白名单迁至 §13.1 `type-definition`（`subPermChildTypeCodes`）与逻辑关系表 `resource_type_relation(relation_kind='SUB_PERM_CHILD')`，并取消 `*` 通配（`ALLOW_ALL`），只读消费见 §11.5。

<a id="contract-section-15"></a>
## 15. rule 能力（权限条件与冲突规则）
<a id="condition-lifecycle"></a>

<a id="contract-section-15-1"></a>
### 15.1 permission-condition（/api/access/permission-condition/*）

| 接口                                            | 说明                   |
| ----------------------------------------------- | ---------------------- |
| `POST /api/access/permission-condition/list`      | 查询权限条件（**无读取门禁，2026-08-08 产品确认：条件规则全租户开放、非敏感**） |
| `POST /api/access/permission-condition/detail`    | 查询条件详情（**同上：无读取门禁**；业务键 code 定位，查不到 20006） |
| `POST /api/access/permission-condition/check-expression` | 表达式实时校验（T-ACCESS-175：与写入口同一套 CEL 编译规则，不落库） |
| `POST /api/access/permission-condition/create`    | 创建条件               |
| `POST /api/access/permission-condition/update`    | 更新条件（业务键 code 定位） |
| `POST /api/access/permission-condition/remove`    | 按条件编码批量删除     |

**permission-condition 契约要点（T-PERM-029 收口，2026-08-30）**：

- **业务键**：管理端点 `detail`/`update`/`remove` 一律以 `code` 定位（`uk_permission_condition(tenant_id, code) WHERE delete_flag=0`，从内部主键 id/conditionId 切换；管理端点请求体不再使用内部 id——id 仅见于 Resp、授权链路 `role_resource_permission.condition_id` 引用及原 explain 排查明细——该端点已随 T-PERM-059 删除，2026-09-10）。`detail` 请求 `{conditionCode}`（ConditionDetailReq）；`update` 请求 `{code, name?, expression?, enabled?, description?, descriptionClear?}`（code 为定位键不可改，null 字段不更新，name≤128/description≤512 列宽校验）；`remove` 请求 `{codes:[...]}`（ConditionRemoveReq，元素 1-64 字符非空白，批量软删）。
- **detail 收紧**：查不到抛 **20006** `CONDITION_NOT_FOUND`（原 `data:null` 宽松语义删除，对齐 resource-entity/detail 收紧定案与授权链路 apply-grant-plan 未知 conditionCode 同码）。
- **list 全量不分页**（设计定案）：返回全量 `ItemsResp<ConditionResp>`——条件模板数量有界（租户内几十个量级，非流水表），与 service-config「量小不分页」同款；keyword/enabled 过滤由前端本地完成（前端设计文档 §8 🔧3 登记的 ConditionListReq 分页方案据此反转）。list 请求体为空对象 `{}`（ConditionListReq 无字段；旧 `includeInline` 随 INLINE 模板行退役，T-ACCESS-175）——列表只含公共条件模板，授权页内联条件随授权行读取（`RolePermissionItemResp.inlineCondition`）。
- **ConditionResp**：`{id, tenantId, code, name, expression, enabled, gatewayEvaluable, description, createdAt, updatedAt}`——`updatedAt` 为 T-PERM-029 补齐；`expression` 为规范化后的 CEL 表达式文本（T-ACCESS-175 取代 `conditionRules` 与 `source`），create/update 返回本次最终接受的规范化文本。**CEL 表达式口径**：结果类型 bool；长度 ≤4096 字符（按码点计）、AST 节点数与正则程序指令数不超上限；可引用变量 `request.ip`（string）/`request.date`（`YYYY-MM-DD`）/`request.time`（`HH:mm`）/`request.hour`（int）/`request.dayOfWeek`（int 1..7，周一=1）——评估时刻按部署级单一条件时区 `access.condition.timezone` 换算（缺省 UTC，不做多租户时区）；`subject.userId`/`subject.typeCode`/`subject.externalId`/`subject.attrs`（取 IAM 用户）；`resource.typeCode`/`resource.code`/`resource.attrs`（取被访问资源与检查请求给出的资源属性）；自定义函数 `cidrMatch(ip, cidrList)` 做字节级网段匹配，畸形地址一律不通过。标准宏只开放 `has()`，且只作用于 `subject.attrs`、`resource.attrs` 的键（如 `has(subject.attrs.level)`；`has(request.ip)`、`has(resource.code)` 这类对非映射变量的引用按无效表达式拒绝），其余标准宏（`exists`、`all`、`map`、`filter`）未开放，引用即按无效表达式拒绝；对 `subject.attrs`、`resource.attrs` 取不存在的键会求值出错，按条件不通过处理（属性缺失即条件不满足；需要「属性缺失也满足」时写成 `!has(resource.attrs.department) || resource.attrs.department != 'finance'`——`has` 在键存在时为 true、缺键为 false）；不支持 bytes 字面量。
- **条件单轨（T-ACCESS-175，取代 T-PERM-048 双轨制）**：`permission_condition` 只存可复用的**公共条件模板**（仅权限条件页 CRUD，授权页以 `conditionCode` 引用；有 resource_entity(CONDITION) 实例投影，code=条件 code、status 镜像 enabled，可被实例级授权）；授权页内联条件不再是条件行，而是授权行上的表达式（§11.4 inlineCondition），随授权行同生共死、不可被 `conditionCode` 显式引用；系统派生 AUTO_DEP 复制种子的内联表达式（[自动授权设计 §6.4](dependency-auto-grant.md#64-diff撤销与条件回收)）。旧管理面防线 20060 `CONDITION_INLINE_NOT_MANAGEABLE` 随 INLINE 模板行退役，码值不复用。
- **权限门禁（T-PERM-048 定案④升级实例级）**：读（list/detail）无门禁（2026-08-08 产品确认：条件规则全租户开放、非敏感）；写 create = CONDITION:CREATE **类型级**（scope_all）维持；update/remove 升**实例级** CONDITION:UPDATE@{code} / DELETE@{code}（经 resource_entity(CONDITION).code=条件 code 投影解析，业务编码轨同款——原参照系 USER:MANAGE 已随 T-ACCESS-034 退役，门禁细码化为 UPDATE/DELETE；投影行缺失 fail-closed）——bootstrap 固定图与存量授权全为 scope_all 三档，类型级（scopeAll）判定天然覆盖全部实例，升级**零破坏**（实例级授权此前配不进，不存在会被降权的存量行）。remove 实例级全有或全无（getDeniedResourceCodes 批量，任一 code 拒绝整批不变更）。CONDITION 的 CREATE/UPDATE/DELETE 三档独立，非 MANAGE 聚合（与 RESOURCE/OPERATION 的 CREATE+MANAGE 两档不同）。
- **删除引用守卫（T-PERM-048 定案③，20059 `CONDITION_REFERENCED_BY_GRANTS`）**：remove 时两类引用任一命中**整批拒绝**（message 携带冲突 code 清单，T-PERM-056 删除保护先例）——① `role_resource_permission.condition_id` 挂靠引用（挂该条件的授权行评估 fail-close，静默删除会让授权「静默失效」）；② 投影行下实例授权引用（CONDITION:UPDATE/DELETE@code 等实例级授权行悬空防护）。零引用才放行；放行删除时条件行+投影行同事务软删。弃 TYPE_DEFINITION 级联软删方案（授权资产被删条件连带消失比要求显式解绑更危险）。
- **条件删除的有效接受边界**：公共条件模板删除的零引用检查与授权预检仍可能交错，形成引用已软删条件的新授权，评估 fail-closed；暂不为该毫秒级窗口新增逐条件 FOR UPDATE。仅适用于这项已接受交错，不豁免越权或范围外新影响。条件生命周期/共同锁边界变化时须以实际代码核实是否解除；自动授权设计的目标矩阵不等于全部条件入口已交付。[来源](../archive/2026-09-26/decision-registry-before.md)（原第 81 行）。

- **表达式校验与可下发属性（T-ACCESS-175，取代 T-PERM-017 的 JSON 白名单联合校验）**：create/update 对 `expression` 做 CEL 编译——语法错误、引用未声明变量、超过长度、AST 节点数或正则程序指令数上限、返回类型非 bool 一律拒绝 20031 `CONDITION_RULES_INVALID`（message「条件表达式无效」）；通过后以规范化文本落库（规范化去掉多余空白与括号、统一引号与字面量形态；同运算符的冗余分组与平铺写法是同一个条件——`a && (b && c)` 落库为 `a && b && c`、哈希相同；规范化文本须与原表达式同构，不同构即拒绝，T-ACCESS-179），`gatewayEvaluable` 由服务端编译期 AST 静态分析自动置位（仅引用 `request.*` → true；引用任意 `subject.*`/`resource.*` → false），**请求不再接受该字段**。update/delete 后经 `@PermissionChange` 反查受影响 serviceCodes 广播 Gateway 接口快照失效（不变）。
- **表达式实时校验 `POST /api/access/permission-condition/check-expression`**（T-ACCESS-175）：请求 `{expression}`（ConditionCheckReq），响应 `{valid, gatewayEvaluable, normalizedExpression, reason}`（ConditionCheckResp）——与写入口同一套编译规则但不落库：通过时 `valid=true` 并返回规范化文本与可下发属性；不通过时 `valid=false`、`reason` 为失败原因（表达式为空时 reason 为「表达式不能为空」），另两字段为 null。**网关准入定位**：纯无状态只读辅助端点，归入 Gateway `gateway.permission.authenticated-only-paths`（须已登录租户会话且通过租户门禁，免操作准入快照校验，不进匿名白名单、不占固定图 `CONDITION:VIEW` 路由），确保仅有 `ROLE:MANAGE` 而无 `CONDITION:VIEW` 的授权管理员在授权弹窗编辑内联条件时也可正常实时校验；服务层无额外门禁。
- **remove 幂等语义**：请求中不存在或已删除的 code 静默跳过、重复 code 去重（幽灵键幂等语义与 resource-entity/remove 一致；拒绝语义为实例级全有或全无——无 CONDITION:DELETE 授权整批拒绝（T-PERM-048 升实例级），被引用时守卫 20059 整批拒绝，resource-entity 为实例级删有权部分）；remove 响应 Void 无行数，调用方以事后查询核对。
- **create 重复 code**：无预查友好码，由 uk 兜底拒绝（系统错误通道），与 resource/type-def create 同款。

<a id="contract-section-15-2"></a>
### 15.2 conflict-rule（/api/access/conflict-rule/*）

| 接口                                            | 说明                   |
| ----------------------------------------------- | ---------------------- |
| `POST /api/access/conflict-rule/list`             | 查询冲突规则           |
| `POST /api/access/conflict-rule/detail`           | 查询冲突规则详情       |
| `POST /api/access/conflict-rule/create`           | 创建冲突规则           |
| `POST /api/access/conflict-rule/update`           | 更新冲突规则           |
| `POST /api/access/conflict-rule/remove`           | 删除冲突规则，支持批量 |
| `POST /api/access/conflict-rule/detect`           | 冲突检测               |

**conflict-rule 契约要点（T-PERM-030 收口，2026-08-30）**：

- **定位键维持内部主键 id**（评估定案）：冲突规则无业务键——`type + 对象对 + resourceTypeValue` 为复合语义身份，无单列 code 可切（与 resource/operation/condition 不同）；`detail` 请求 `{id}`（IdReq）、`update` 请求 `{id, conflictType, ...}`、`remove` 请求 `{ids:[...]}`（IdsReq）。Resp 含 id/tenantId 透出（前端名称映射按 id 关联 role/operation 列表建立）。
- **detail 收紧**：查不到抛 **20020** `CONFLICT_RULE_NOT_FOUND`（原 `data:null` 宽松语义删除，对齐 resource-entity/condition 两先例；update 侧既有同码，先解析后门禁——未知 id 优先 20020 且零副作用）。
- **list 全量不分页**：`{}` 返回全量 `ItemsResp<ConflictRuleResp>`（量小非流水表，与 condition 页同一「量小不分页」定案）；类型/关键词过滤由前端本地完成。
- **门禁四档类型级**（2026-08-30 口径，经决策）：读 list/detail/detect = CONFLICT_RULE:VIEW、写 create/update/remove = CONFLICT_RULE:CREATE/UPDATE/DELETE，全部类型级（scope_all）——CONFLICT_RULE 无 resource_entity 实例投影，实例级授权无从配置，原「编码轨传内部 id」的实例级声称系 ID 空间错位已废弃（原与 CONDITION 同口径收窄；CONDITION 已随 T-PERM-048 落地实例投影与实例级写门禁，CONFLICT_RULE 维持类型级——投影如需另立任务）。remove 类型级全有或全无，幽灵 id 静默跳过（幂等，对齐 resource-entity/condition remove）。
- **update 全量覆盖语义**（PUT）：`conflictType` 必填，按类型字段集全量覆盖、对侧字段强制 null（UpdateEntity 显式写列）；PERM_MUTEX 下 `resourceTypeValue` 由服务端根据两端操作所属资源类型推导写入非空值；对象对写库前规范化 first&lt;second（对齐 uk_conflict_rule_perm/role 唯一索引）；审计 updatedBy/updatedAt 随写。等价规则（同类型+同对象对双向+同推导后 rtv）拒绝 **20032** `CONFLICT_RULE_DUPLICATE`（业务层预查 + DB 唯一约束兜底）。
- **PERM_MUTEX 资源类型作用域（T-ACCESS-175）**：操作定义归属唯一资源类型，create/update 时两端操作必须均存在且同属一个资源类型，否则 **20027** VALIDATION_FAILED；若请求显式传 `resourceTypeValue`，须与两端操作所属类型一致，否则 20027；请求省略 `resourceTypeValue` 时由服务端按两端操作所属类型自动推导并用于去重与落库（消除同操作对分别以 null 与类型值落两条等价规则的重复漏洞）。判定时规则仅对该资源类型上的授权生效（兼作对历史/直插 `resource_type_value IS NULL` 行的全局兜底）；维持 `BLOCK_BOTH`（可选 `AUDIT_ONLY` 待新一代租户审计体系一并设计，不在本卡）。
- **detect**（T-PERM-063 扩展双形态二选一）：**操作权限对**（`firstOperationPermissionId` + `secondOperationPermissionId`，PERM_MUTEX 场景——双向匹配（规则 (A,B) 对请求 (A,B)/(B,A) 均命中）；`resourceTypeValue` 可空过滤，`resource_type_value IS NULL` 的全局规则始终参与（schema「NULL=所有」语义，SQL 层保证））；**角色对**（`firstAbstractRoleId` + `secondAbstractRoleId`，ROLE_MUTEX 场景——立规前预检：回传持有窗口重叠（未过期原始持有候选，含禁用/未来持有）的用户清单，两端相同拒绝 VALIDATION_FAILED）。形态完整性 fail-closed：任一对字段出现即要求配对字段同现（半传拒绝），且两对恰现其一——违反拒绝 VALIDATION_FAILED。响应 `{conflictDetected, matchedRules[], conflictedUserIds[]}`——角色对形态 `conflictDetected` 以 `conflictedUserIds` 非空判定（非空 = create/update 该规则将被 20063 存量守卫拒绝），操作权限对形态 `conflictedUserIds` 恒空列表、`conflictDetected` 以 matchedRules 非空判定；纯查询无副作用。
- **角色互斥三面守卫（T-PERM-063 落地，2026-09-12 三项用户拍板见 [历史定案原文](../archive/2026-09-26/decision-registry-before.md) 同日行）**：①**授予守卫**——`user-role/assign`、`batch-assign` 事务内校验「未过期原始持有候选」（T-PERM-075 U002 两项拍板 2026-09-22：未过期原始行 ∪ 本批未过期新增含禁用目标，闭区间口径 null=无限期、未来 valid_from 窗口同入、已过期不计；写守卫看原始候选不经运行时过滤），命中互斥对整批原子拒绝 **20062** `ROLE_MUTEX_ASSIGN_CONFLICT`；规则 DB 直查（不经 ROLE_MUTEX_RULE 缓存），新建规则即刻生效；并发双开两笔授予与「禁用角色绑定 vs 启用」竞态窗口接受（运行时双删兜底 fail-closed；角色启用动作不查存量互斥——启用保持全局性）。①′**sync 通道面守卫（T-PERM-064 补全）**——`user-role/sync`、`full-sync` 的 BIND 分支同款校验，冲突 item 按通道语义返回 `NON_RETRYABLE` + `reason=ROLE_MUTEX_CONFLICT`（见 §19.4）；规则面并拒绝 ORG/POSITION 角色对（VALIDATION_FAILED——结构角色由本地投影通道维护，规则面拒绝后投影通道结构性造不出违规；角色行缺失维持惰性规则语义）。②**存量守卫**——create/update 的 ROLE_MUTEX 分支写入前检查存量双持（T-PERM-075 口径扩展：收敛到未过期原始持有候选——禁用/未来持有同计，消除「绑定时拒、立规时放」双通道不一致；候选经 `findUserIdsByEffectiveRoles` 按直接绑定反查），非空拒绝 **20063** `ROLE_MUTEX_EXISTING_HOLDERS`（message 含用户 id 清单截断上限 20；同对重写幂等——系统干净时自然放行）；PERM_MUTEX 分支与 remove 不适用。③**运行时共同判定语义（T-PERM-075，2026-09-22；T-ACCESS-173 起由共享内核承载）**——check/batch-check/validate/scope/getDenied*/菜单权限串/接口快照全部消费共享内核主体解析给出的互斥过滤后角色集（`User` 主体＝有效角色解析＋角色互斥纯计算，三个执行器同源；双删=两端同场同时失效，取代「快照专有过滤」形态）；双删命中输出 `CONFLICT_DETECTED` WARN 日志（T-ACCESS-164 起不再落库，格式与去重口径见 [§16.2](#contract-section-16-2)；对齐 PERM_MUTEX 先例；每「租户×用户×规则对」每 JVM 1 小时至多一条，Caffeine 有界去重，多实例独立记账；仅输出期异常回滚去重标记，判定线程同步输出、不占数据库连接）；规则变更经 `@PermissionChange` 即时失效：仅涉及 `ROLE_MUTEX` 的 create/update（含类型切换）/remove 登记 `markConflictRules`，提交后清除 `ROLE_MUTEX_RULE` 租户级单键并按租户级广播（`PermInvalidateEvent.tenantWide=true`，网关整租户清理快照；T-ACCESS-175）；纯 `PERM_MUTEX` 变更（判定直读 DB 且准入不执行权限互斥）仅登记 `markVisibility` 清理 `ORG_VISIBILITY`，不触发网关全量风暴。广播丢失时仍由 10s TTL 兜底收敛（空规则集也缓存防穿透），EFFECTIVE_ROLES 缓存维持过滤前语义。
- **ConflictRuleResp**：`{id, tenantId, conflictType, firstOperationPermissionId, secondOperationPermissionId, resourceTypeValue, firstAbstractRoleId, secondAbstractRoleId, description, createdAt, updatedAt}`——`updatedAt` 为本次补齐（entity 列本就存在）；description ≤512 列宽校验（create/update）。
- **bootstrap 固定图**：CONFLICT_RULE:VIEW/CREATE/UPDATE/DELETE 四条类型级不可转授随本批补入（空库无授予起点死锁防护，同 DOMAIN/SERVICE 先例）；顺带补 CONDITION:CREATE/UPDATE/DELETE 三条（T-PERM-029 遗漏的同款缺口；服务层读取无门禁，CONDITION:VIEW 的固定图授予后由 T-ACCESS-059 为 condition/list 网关准入补入；`check-expression` 走 Gateway `authenticated-only-paths`，不占固定图路由）。

<a id="contract-section-16"></a>
## 16. audit 能力（平台审计与留痕日志）

**租户旧审计已整体移除（T-ACCESS-164，2026-12-05）**：租户侧三张旧审计表 `operation_log`、`permission_change_log`、`sys_login_log` 及其全部端点（`/api/access/log/operation/*`、`/api/access/log/change/*`、`/api/access/login-log/*`）、CSV 导出、保留清理任务、网关拒绝审计端点 `POST /api/access/internal-audit/gateway-denial` 均已删除，由 `HttpApiPathSnapshotTest` 的退役路径负向锁约束；资源类型 `OPERATION_LOG`/`PERMISSION_CHANGE_LOG` 及其查看权限码同步退役。依据见[重构方案 §11.1](iam-architecture-refactoring-design.md#s11-1-audit-boundary)；新一代租户审计在阶段五独立设计（[Q-060](../pending-problems.md#q-060)），本节不预设其形态。

<a id="contract-section-16-1"></a>
### 16.1 平台审计（保留）

平台运营写操作的审计契约不变，见 [§26.3](#contract-section-26) 与[租户生命周期·平台审计](tenant-lifecycle.md#platform-audit)：业务变更与 `platform_audit_log` 同事务提交，审计写失败则业务回滚；进入管理编排的失败尝试由平台专用切面在主事务结束后补记，明确失败记 FAILURE，门禁结果未确认记 PENDING，审计不可用不覆盖原拒绝原因。

`@OperationLog` 自 T-ACCESS-164 起只标注三个平台写入口（`TenantAppServiceImpl`、`PlatformAccountAppServiceImpl`、`PlatformAuthAppServiceImpl`）：action 为大写事件码，targetType 取 `sys_tenant` 或 `platform_account`，租户侧方法不得标注。该边界由 `AppServiceOperationLogCoverageTest` 双向锁定——平台写入口的公开方法要么标注、要么登记为非写方法（登录/读/登出）且登记项无死条目；base 包内其他主代码类零标注。

<a id="contract-section-16-2"></a>
### 16.2 失败尝试与冲突证据的本地 WARN 日志

原落租户审计表的失败尝试改为服务本地结构化 WARN 日志。它们是排障线索而非审计记录：不提供查询或导出接口，不承诺留存期限（由部署方的日志采集与轮转策略决定）。日志按尽力而为输出：`CONFLICT_DETECTED` 的输出点（引擎证据收集器——T-ACCESS-173 起判定链路上的角色互斥命中也经它输出，与 PERM 规则冲突同一证据行格式）隔离日志后端异常；`LOGIN_FAILED`、`OAUTH2_FAILED`、`GATEWAY_DENY` 与认证限流的 `AUTH_RATE_LIMITED` / `AUTH_RATE_LIMIT_UNAVAILABLE` 的输出调用，协议面的 `OAUTH2_ACCESS_TOKEN_REJECTED` / `OAUTH2_TENANT_GATE_UNAVAILABLE` / `OAUTH2_STATE_UNAVAILABLE` / `OAUTH2_ROW_LOCK_TIMEOUT`，以及平台审计切面在审计写入失败后的告警，不做异常隔离，依赖日志框架默认吞掉 appender 自身的异常（三个服务的 `log4j2-spring.xml` 均为未设置 `ignoreExceptions` 的 Console appender）。把 appender 配置为抛异常时，这几处的日志故障会随当次业务请求返回。

| 标记 | 输出位置 | 触发 | 字段 |
|---|---|---|---|
| `LOGIN_FAILED` | access-service | 租户密码登录被拒：验证码错误、用户不存在或密码错误、租户不可用或状态已变化、用户已停用、账号临时锁定；登录事务未正常完成时原因记 `登录事务未正常完成(<异常简单类名>)` | `tenantId, clientId, username, reason, clientIp, userAgent`；提交阶段的失败发生在登录事务入口之外，以 `tenantCode` 替代 `tenantId` |
| `OAUTH2_FAILED` | access-service | OAuth2 令牌兑换/刷新被拒：client 未知或停用、secret 不匹配、授权码或刷新令牌无效/不匹配、redirect 或 PKCE 校验失败、凭据一次性消费后的租户门禁拒绝（原因记 `tenant gate rejected (<异常类名>)`：租户停用、会话代次失效或门禁不可用）等 | `tenantId, clientId, reason, clientIp, userAgent` |
| `OAUTH2_FAILED`（协议面，T-ACCESS-183） | access-service | [§6.1.6](#contract-section-6-1-6) 协议端点上授权码兑换或刷新被拒（`invalid_grant`）：授权码重放（`authorization code replayed`）、授权码被别的客户端拿去兑换（`authorization code used by another client`）、委托链已过绝对期限（`delegation chain expired`）、租户门禁拒绝（`tenant gate rejected`）、用户停用（`user inactive`）、凭据代次变化（`credential changed`）、授权记录缺少租户事实（`authorization without tenant facts`）。框架自身的校验失败（密钥不匹配、授权码或刷新令牌未知等）不经本服务输出 | `registeredClientId, reason, clientIp, userAgent`；`registeredClientId` 是客户端行主键 |
| `OAUTH2_ACCESS_TOKEN_REJECTED` | access-service | 协议 userinfo 端点拒绝了验签通过的访问令牌，对外统一回 `invalid_token`、不区分原因：已到期（`access token expired`）、已撤销（`access token revoked`）、缺少租户声明、租户与路径不符（`tenant mismatch`）、链已过期（`chain expired`）、客户端停用（`client inactive`），以及同上的门禁/用户/凭据原因 | `jti, reason, clientIp` |
| `OAUTH2_TENANT_GATE_UNAVAILABLE` | access-service | 协议入口按租户编码查租户或核对租户状态失败，请求按 503 拒绝 | `tenantId, reason`（异常类名）`, clientIp`；查租户这一步就失败时租户 ID 未知，记 `tenantCode` |
| `OAUTH2_STATE_UNAVAILABLE` | access-service | 协议端点核对状态或读写存储失败（门禁、撤销黑名单、授权记录读不到或写不进），按 HTTP 503 + `temporarily_unavailable` 拒绝：兑换、刷新、自省、撤销各自输出，userinfo 由协议入口过滤器或端点包装输出（HTTP 503） | `endpoint, grant, reason`（异常类名）`, clientIp`；`endpoint` 是端点名，`grant` 只在令牌端点的兑换与刷新上出现（授权类型） |
| `OAUTH2_ROW_LOCK_TIMEOUT` | access-service | 协议端点的兑换、刷新、撤销或同意提交等待授权记录行锁超过 10 秒，按 HTTP 503 + `temporarily_unavailable` 拒绝 | `credentialType, clientIp` |
| `OAUTH2_AUTHORIZATION_CLEANED`（INFO） | access-service | 定时任务删除了过期的授权记录行 | `deleted`（删除行数，为 0 时不输出） |
| `CONFLICT_DETECTED` | access-service | 查询引擎运行时互斥命中（PERM 规则冲突证据、角色互斥双删） | 证据行：`tenantId`、判定阶段、判定主体（`subjectUserId=<id>` 或 `subject=ROLES`）、规则对与受影响项摘要（角色互斥与 PERM 规则冲突同一证据行格式） |
| `GATEWAY_DENY` | gateway | 准入拒绝返回 403 | `requestId, tenantId, userId, serviceCode, method, path, reason, clientIp` |
| `AUTH_RATE_LIMITED` | access-service | 认证入口限流拒绝（HTTP 429）：租户登录、平台登录、图形验证码、标准协议令牌端点（场景 `oauth2-token`，主体为「租户编码:客户端标识」） | `scene, dimension, identity, retryAfterSeconds`；按「场景 × 维度 × 标识」每 JVM 每分钟至多一条 |
| `AUTH_RATE_LIMIT_UNAVAILABLE` | access-service | 认证入口限流器无法判定、请求按 fail-closed 拒绝（HTTP 503） | `scene, cause`；按场景每 JVM 每分钟至多一条，不含堆栈 |

口径：

- 登录与令牌端点的**成功不输出**。日志不含密码、验证码、令牌、授权码或客户端 secret；`username` 与 `clientId` 压成单行并截断到 128 字符，`OAUTH2_FAILED` 的 `reason` 含签发方 clientId 时同样压成单行（截断到 256 字符）；`tenantId` 只取已登记的可信上下文——未知租户、未知 clientId 的尝试记 `null`，不按 clientId 反查租户。OAuth2 的 `tenantId` 在授权码或刷新令牌预读后即为对应租户，更早的失败为 `null`。
- 认证入口被限流拒绝（HTTP 429 / 503）的请求没有到达业务失败点，不输出 `LOGIN_FAILED`，也不写平台失败审计；留痕是上表两个限流标记，其 `identity` 同样压成单行并截断到 128 字符。两者的限频去重在 JVM 内记账（多实例各自计数），能看到哪个场景、哪个来源在被冲击，不保证逐请求一行。
- `CONFLICT_DETECTED` 每条证据一行，摘要沿用原审计行文案并截断到 512 字符。角色对按「租户×用户×角色对」每 JVM 1 小时至多一条（Caffeine 有界去重，多实例独立记账），PERM 规则证据不去重；输出失败回滚该条去重标记（窗口内允许重试），日志后端自身故障吞掉，不覆盖主查询结果。
- `GATEWAY_DENY` 的 `requestId` 与 403 响应体同值；网关不再同步调用下游写审计接口，拒绝响应不因日志而延迟。身份不可解析时 `tenantId`/`userId` 为 `null`。
- 检索方式：按标记前缀过滤日志（如 `LOGIN_FAILED tenantId=1 `、`GATEWAY_DENY requestId=`）；需要长期留存的部署方把这些行纳入日志采集。

<a id="contract-section-17"></a>
## 17. platform 能力（系统配置）
<a id="contract-section-17-1"></a>
### 17.1 文件管理（/file）——已随 T-ACCESS-165 移除

<a id="file-capability-delivery-status"></a>
<a id="contract-section-17-1-1"></a>
<a id="contract-section-17-1-2"></a>
<a id="contract-section-17-1-3"></a>
<a id="contract-section-17-1-4"></a>
<a id="contract-section-17-1-5"></a>
<a id="contract-section-17-1-6"></a>

> **已移除（2026-12-06，T-ACCESS-165，[重构方案 §11.3](iam-architecture-refactoring-design.md#s11-3-platform-trim)）**：文件管理能力——`/api/access/file/{upload,detail,page,download,delete}` 端点、`ADMIN_FILE` 资源类型（`resource_type=25`）与文件夹实例投影、`sys_file` 表、本地盘存储配置 `file.storage.path`、前端文件管理页——作为非 IAM 平台杂项整体删除。本节仅保留原章节锚点作历史定位，不再作为实现依据。退役负向锁：全部路径登记 `HttpApiPathSnapshotTest.RETIRED_PATHS`，错误码 10501~10507 入 `ErrorCodeContractTest` 退役登记（码值不复用），`sys_file` 表与 `ADMIN_FILE` 类型码入 `AccessServiceSchemaPostgresTest` 退役断言。

<a id="contract-section-17-2"></a>
### 17.2 system-config（/api/access/system-config/*，已移除）

> **已移除（2026-12-06，T-ACCESS-168 阶段一评审收敛，[重构方案 §11.3](iam-architecture-refactoring-design.md#s11-3-platform-trim)）**：`/api/access/system-config/{list,detail,save}` 端点、`system_config` 表及其 7 条未消费预置种子行、`platform` CRUD 代码、前端系统配置页整体删除。本节仅保留原章节锚点作历史定位，不再作为实现依据。`ResourceTypeCode.SYSTEM_CONFIG`（`type_value=11`）及其 `VIEW`/`MANAGE` 操作与自举授权继续保留，供业务域与域配置写入口作权限门禁。退役负向锁：三路径登记 `HttpApiPathSnapshotTest.RETIRED_PATHS`，错误码 `20047 CONFIG_KEY_NAMESPACE_INVALID`、`20064 CONFIG_KEY_SYSTEM_IMMUTABLE` 入 `ErrorCodeContractTest` 退役登记（码值不复用），`system_config` 表入 `AccessServiceSchemaPostgresTest` 退役断言。

<a id="notice-contract"></a>
<a id="contract-section-17-3"></a>
### 17.3 退役端点族登记（dict / notice / job）

> **dict / notice / job 三族已移除（2026-12-06，T-ACCESS-165，[重构方案 §11.3](iam-architecture-refactoring-design.md#s11-3-platform-trim)）**：字典（`/api/access/dict/type/*`、`/api/access/dict/data/*`，`sys_dict_type`/`sys_dict_data`）、通知公告（`/api/access/notice/*`，`sys_notice`/`sys_user_notice`，`ADMIN_NOTICE` 与 PUBLISH 操作码；Gateway 匿名白名单原放行的 `notice/my-notices`、`notice/read` 同步撤销）与定时任务（`/api/access/job/*`，`sys_job`/`sys_job_log`/`sys_task_execution`，`ADMIN_JOB` 与 TRIGGER 操作码）随非 IAM 平台杂项剥离整体删除，原「未成册、以代码与快照为准」的口径作废，T-ADMIN-029/032/033 与 T-ACCESS-054 的局部说明一并失效（[历史定案来源](../archive/2026-09-26/decision-registry-before.md)）；`notice-contract` 锚点保留作历史定位。负向锁：三族全部路径登记 `HttpApiPathSnapshotTest.RETIRED_PATHS`，错误码 10301~10303、10401~10402、10601~10602 入 `ErrorCodeContractTest` 退役登记（码值不复用），表与类型码入 `AccessServiceSchemaPostgresTest` 退役断言。自动授权对账任务入口随之删除，口径见[自动授权设计 §13](dependency-auto-grant.md#reconciliation)。
>
> **`/config/*` 退役（T-ACCESS-037，2026-09-13）**：原 admin `/config`（page/detail/update/delete，ConfigController + ConfigAppService + ConfigUpdateReq/ConfigResp + SystemConfigMapper 五个 admin 侧方法与 XML 语句 + 错误码 10701/10702）整链删除——消费面核实（2026-09-13）前端/e2e/gateway/example-service 主代码零引用，僵尸端点。system_config 管理**单入口**收敛到 §17.2 `/api/access/system-config`（前端唯一消费方）。负向锁 = `HttpApiPathSnapshotTest` 快照（`/config/*` 四路径出快照，控制器扫描双向比对）+ `RETIRED_PATHS` 登记四条（`retiredPaths_haveNoControllerMappings` 断言零映射，capability-structure §8.4 指令兑现）；错误码 10701/10702 入 `ErrorCodeContractTest` RETIRED_ADMIN_NAMES（码值不复用）。SYSTEM_CONFIG 操作码不删（VIEW/MANAGE 为 perm 入口门禁与 bootstrap 固定图在用；UPDATE/DELETE 为 DDL CRUD 预置种子 CROSS JOIN 产物，随端点消亡转为未消费预置位，034 的 USER:MANAGE 类清理不涉此类预置码）。

<a id="contract-section-18"></a>
## 18. engine 运行时鉴权与权限查询（/api/access/auth/*）
<a id="contract-section-18-1"></a>
### 18.1 端点清单与 SDK 入口

| 接口                                      | 说明                                                   |
| ----------------------------------------- | ------------------------------------------------------ |
| `POST /api/access/auth/check`               | 单次资源权限判定                                       |
| `POST /api/access/auth/batch-check`         | 批量资源权限判定                                       |
| `POST /api/access/auth/query-resources`     | 查询主体在指定资源类型和操作下可访问或可管理的资源集合 |
| `POST /api/access/auth/query-scopes`        | 查询主体在某个主资源上下文内可用的范围资源权限集合     |

> **context 保留键口径（2026-09-27 T-PERM-090 外评处置，用户拍板）**：`context` 顶层仅
> `clientIp` 为文档化契约键（Gateway 重建、提取为受信评估 IP）；`evaluatedAt`/`timestamp`
> 为服务器环境保留键，顶层出现即结构拒绝（400 `VALIDATION_FAILED`，评估时刻由服务端时钟
> 决定，不接受客户端覆盖）。示例已按此口径修订（曾展示 `timestamp` 键的旧示例与实现冲突）。

> **SDK 入口清单（T-API-002 收口 2026-09-06；T-API-003 check 族改写 2026-09-10）**：`check` / `batch-check` / `query-resources` / `query-scopes` 四件套已全部进入 perm-sdk `PermissionFeignClient`（Query* DTO 迁入 perm-common，接入方不再手写 HTTP + 自造 DTO 副本）；Gateway 消费 §25 新准入协议，旧检查与快照端点已退役。**内部数据库 id 字段族口径分族**：check/batch-check结果记录全量回传（`matchedRoleIds`/`matchedPermissionIds`，T-API-003 推翻 T-API-002 的 check 族裁剪——统一引擎消费方模型「调用方根据结果记录判定」需要记录在场，详见 §18.2/§18.3 注记）；Query\* 响应族（query-resources/query-scopes）六字段裁剪维持 T-API-002 终态（详见 §18.5/§18.6 各节注记）。

> **执行容量（T-PERM-093）**：已通过结构校验的请求仍受服务端 [EngineLimits](engine/implementation.md#implementation-query-observation-plan) 约束；保留边界超限（调用方上下文输入边界、准入快照边界 §25.6）按技术失败返回 HTTP 500 + `99999 SYSTEM_ERROR`，不冒充 `NO_PERMISSION`，不返回半批/部分 FACTS。外部 batch 的 1000 项输入上限、结构错误 400 及既有 reason 词表保持各自语义；服务端限额不作为客户端可覆盖字段。内部计算规模与引擎时限预算已随 T-PERM-115（2026-11-02）退役为 WARN 观测（超阈不再拒绝、执行结果与无预算基线一致），观测摘要与分类见[查询观测边界](access-service-architecture.md#query-observation-boundary)。

<a id="contract-section-18-2"></a>
### 18.2 单次鉴权 check

`POST /api/access/auth/check`

```json
{
  "subjectTypeCode": "USER",
  "subjectExternalId": "u-10001",
  "resourceTypeCode": "MENU",
  "resourceCode": "sys:user",
  "operationCode": "VIEW",
  "domainCode": "admin",
  "codeType": "default",
  "inheritMode": "NONE",
  "parentResourceTypeCode": "REPORT",
  "parentResourceCode": "report:sales",
  "parentCodeType": "default",
  "parentOperationCodes": ["VIEW"],
  "context": {
    "clientIp": "127.0.0.1"
  }
}
```

响应：

```json
{
  "allowed": true,
  "reason": null,
  "matchedRoleIds": [20, 31],
  "matchedPermissionIds": [401],
  "conditionEvaluated": false
}
```

**拒绝解释（T-PERM-107，2026-10-06 用户定案）**：check 与 batch-check 每项都带 `conditionEvaluated`，表示本次有效候选是否有条件参与，允许/拒绝同源判断。旧 `CONDITION_NOT_MET_OR_CONFLICT` 已拆为 `CONDITION_NOT_MET`（条件过滤）和 `PERMISSION_CONFLICT`（本项相关阶段实际命中过权限互斥且最终拒绝）；两者同时发生优先互斥。纯条件失败示例 `reason=CONDITION_NOT_MET, conditionEvaluated=true`；纯无条件互斥为 `PERMISSION_CONFLICT,false`；有条件参与的互斥为 `PERMISSION_CONFLICT,true`。其余 reason 保持 `USER_NOT_FOUND/NO_ROLE/NO_PERMISSION/DEPENDENT_NOT_IN_PARENT_CONTEXT`；允许 reason=null。调用方须更新旧 reason 的分类分支；缺少新词表时仍按 allowed=false 拒绝，不得把未知原因当放行。未开放外部 TRACE。

> **`inheritMode` 参数语义接通（T-PERM-057，2026-09-09 落地）**：`NONE`/缺省 = 判定面继承关（目标精确判定）；`PARENT`/`BOTH` = 判定面继承开——判定目标扩为 {目标}∪同类型祖先链（授父资源该操作时子目标判定通过，闭包止步同类型、软删祖先截断）。该参数从「对单点判定结论无效」接通为目标闭包真实语义（判定面继承默认值矩阵见 engine/implementation.md §3.4）。
> **结果记录全量回传（T-API-003，2026-09-09 定案推翻 T-API-002 的 check 族裁剪，2026-09-10 落地）**：`matchedRoleIds` / `matchedPermissionIds`（role / role_resource_permission 内部行 id）恢复回传——统一引擎消费方模型「调用方根据结果记录判定」需要记录在场。拒绝时为空列表（与允许时非空记录区分）。人类可读的来源解释通道（原册 §6.8 `permission-view/explain`）已随排查端点族删除（T-PERM-059，2026-09-10），重做设计另立任务。Query\* 响应族（§18.5/§18.6）的字段裁剪不在推翻范围，维持 T-API-002 终态。
> **主资源上下文与 depend_on 单点闭合（T-PERM-058，2026-09-10 落地）**：查询目标为子权限（depend_on）实例时，可选传入 `parentResourceTypeCode` / `parentResourceCode` / `parentCodeType` / `parentOperationCodes`（与 §18.6 query-scopes 父入参同名对齐；type 与 code 必须成对提供，半传 400；**给出父上下文时 `parentOperationCodes` 一并必填且非空**——缺省/空集按 400 拒绝，勿依赖静默回退：引擎对空操作集不发父判定查询、父判定必不命中）——引擎对父资源做 INSTANCE 判定（含条件/互斥评估，惰性执行：仅当目标命中集确含子行才触发），子行要求其 `depend_on` ∈ 父命中权限集才计入。**不传时子权限行一律不参与判定（fail-closed）**，拒绝原因为 `DEPENDENT_NOT_IN_PARENT_CONTEXT`（与「无任何授权」的 `NO_PERMISSION` 区分；**类型级门禁面（resourceCode=null）为 `NO_PERMISSION`**——该面无 DEPENDENT 分支，SDK 按 reason 分支时勿漏判）——子权限的授权语义是「只在父权限命中的主资源上下文内生效」（§18.6 DEPENDENT 公式），无上下文即无法证明父命中。`batch-check` 的同名四字段为**请求级**（与 query-scopes 对齐：批量项共享同一主资源上下文，如报表A上下文内的广东/杭州/上海多目标）。引擎内部便捷入口（`hasPermissionByCode` / `hasPermissionByEntityId` / `getDenied*`，管理面写门禁矩阵）无主资源上下文概念，同口径 fail-closed；类型级门禁（`resourceCode=null`）只认主授权——scopeAll 子权限行（写侧可造形态）不放行类型级门禁（读侧排除，DB 直写脏数据同受防护）。
> **批量评估口径**：`batch-check` = 多个独立 DECISION item 一次 `execute`（item key=输入下标，语义与单条逐 item 等价——等价差分回归锁钉死；实现设计见 engine/implementation.md §3.10），请求形态、1000 上限与 matched 字段族保持；T-PERM-107 将 reason 拆分并为批量项增加 conditionEvaluated（见上方拒绝解释）。**评估时刻（a2 定案）**：整批共用请求级单一评估时刻——服务端在批量入口统一钉住一个 `evaluatedAt`（全部 item 评估、父判定递归、条件评估共用），时间类条件（DATE_RANGE/TIME_RANGE）的观测粒度为**批**而非 item：跨时间边界的大批量不再出现「前一半放行、后一半拒绝」的批内漂移。READ COMMITTED 下批量化同时把「逐 item 各语句各看各的」变为「批内一次装载同源」——与 a2 同向的行为变化，随定案接受。互斥审计按 item 独立成行（ConflictEvidence：execution＋item＋stage＋ruleRef 聚合的单行单规则结构化摘要，T-PERM-088/092 终态；旧 (组, ruleId) 去重聚合携 hitItemCount 的形态随旧执行体退场）。

<a id="contract-section-18-3"></a>
### 18.3 旧接口检查协议已退役

`POST /api/access/auth/check-interface` 已删除（T-ACCESS-062），不保留兼容入口或专用 DTO。网关在线检查使用 §25 的 `interface-admission`。

<a id="contract-section-18-4"></a>
### 18.4 旧接口快照协议已退役

`POST /api/access/auth/interface-snapshot`、旧快照 DTO 与 SnapshotAssembler 已删除（T-ACCESS-062）。网关使用 §25 的两层准入快照（`interface-admission-routes` / `interface-admission-candidates`）；新旧快照不共用命名空间。全节点停流替换时清除旧进程缓存、负缓存和在途加载，发布与缓存处置见 [服务暂停恢复手册](../ops/runbook-service-mode-switch.md)。

<a id="contract-section-18-5"></a>
### 18.5 通用资源权限查询 query-resources

> **原登记失效（2026-08-30 全局操作概念退役，T-PERM-049）**：曾登记的「判定轨合并全局操作位 vs 展示投影轨仅取类型专属」分歧随概念退役自动消解——两侧现均为类型专属操作，无投影轨缺口。

`POST /api/access/auth/query-resources`

用于业务服务查询某个主体在指定资源类型和操作下的有效权限集合。典型场景包括管理面查询用户能管理哪些组织、哪些角色。前提是这些业务对象已经作为 `resource_entity` 同步或创建到权限中心。

请求：

```json
{
  "subjectTypeCode": "LOCAL_USER",
  "subjectExternalId": "10001",
  "domainCode": "admin",
  "resourceTypeCodes": ["ORG"],
  "operationCodes": ["UPDATE"],
  "codeType": "default",
  "includeInherited": true,
  "includeChildren": false,
  "context": {
    "clientIp": "127.0.0.1"
  }
}
```

响应：

```json
{
  "items": [
    {
      "resourceTypeCode": "ORG",
      "resourceCode": "100",
      "resourceName": "研发中心",
      "codeType": "default",
      "operations": ["UPDATE"],
      "scopeMode": "INSTANCE",
      "canGrant": true,
      "grantSources": ["MANUAL"]
    },
    {
      "resourceTypeCode": "ORG",
      "resourceCode": null,
      "resourceName": null,
      "codeType": null,
      "operations": ["UPDATE"],
      "scopeMode": "ALL",
      "canGrant": false,
      "grantSources": ["MANUAL"]
    }
  ],
  "cacheTtlSeconds": 60
}
```

> **DTO 公共化与内部 id 裁剪（T-API-002 收口，2026-09-06）**：`QueryResourcesReq/Resp` 已迁入 perm-common（SDK `PermissionFeignClient.queryResources` 直连）；条目的 `matchedRoleIds` / `matchedPermissionIds`（role / role_resource_permission 内部行 id）已裁剪（engine/core-flows.md §15 口径），线格式字段快照由 SDK 契约测试钉死。
> **子权限行不进清单面（T-PERM-058，2026-09-10 落地）**：depend_on 子权限行不出现在 `items[]`——其授权只在 §18.6 query-scopes 主资源上下文内生效/可见，独立 INSTANCE 条目呈现会误导调用方（子行实例 ≠ 独立可访问）。Gateway 接口快照（§18.4）同口径：API 类型子权限行不下发（接口鉴权无主资源上下文概念）。

管理面查询示例：

| 查询目标   | 建模方式                                                                           | 查询参数                                                                  |
| ---------- | ---------------------------------------------------------------------------------- | ------------------------------------------------------------------------- |
| 可管理组织 | 组织同步为管理资源，例如 `resourceTypeCode=ORG`、`resourceCode={sys_org.id}` | `resourceTypeCodes=["ORG"]`、`operationCodes=["UPDATE"]` 或其他管理操作 |
| 可管理用户 | 用户同步为管理资源，例如 `resourceTypeCode=USER`、`resourceCode={sys_user.id}` | `resourceTypeCodes=["USER"]`、`operationCodes=["UPDATE","DELETE","ENABLE","RESET_PASSWORD"]` |
| 可管理角色 | 角色同步为资源，例如 `resourceTypeCode=ROLE`、`resourceCode=role:{roleExternalId}` | `resourceTypeCodes=["ROLE"]`、`operationCodes=["MANAGE"]` 或 `["ASSIGN"]` |
| 可见菜单   | 菜单同步为资源，例如 `resourceTypeCode=MENU`、`resourceCode=menu:{menuCode}`       | `resourceTypeCodes=["MENU"]`、`operationCodes=["VIEW"]`（树由调用方基于平面列表自建） |

规则：

- 查询接口只返回权限事实和资源业务键，不查询管理面的组织、角色、菜单业务表。
- 调用方拿到 `resourceCode` 后，由业务服务映射成本服务内的组织树、角色列表或菜单树。
- AccessMesh 管理端中，`USER`/`ORG` 的 `resourceCode` 固定使用管理面本地主键字符串（T-ACCESS-018 收敛后类型码），避免与组织编码、用户名等可变业务字段混用。
- AccessMesh 管理端中，USER/ORG 的 resourceCode 固定使用管理面本地主键字符串。所有接口均支持业务键参数，权限面内部通过 TypeResolutionService 解析为内部 ID。调用方不应存储权限面的内部主键 ID。
- `scopeMode=ALL` 的条目表示该 `resourceTypeCode` 下全量资源权限，此时 `resourceCode`、`resourceName`、`codeType` 均为 null；不展开全量范围为逐条资源实例。实例级条目（`scopeMode=INSTANCE`）按 `resourceCode + codeType` 精确表示。
- 多个角色命中同一资源时，按 `resourceTypeCode + resourceCode + codeType + scopeMode` 去重，并合并 `operations`、`grantSources`。
- 条件、冲突规则、停用状态、角色继承、资源继承必须与 `auth/check` 使用同一套计算逻辑。
- `treeMode` 树模式响应已从契约移除（2026-08-27 决策，无真实消费方）：接口固定返回平面列表，树形展示由调用方基于平面列表自建；资源父子关系可经 `includeChildren` 展开获取。如未来需要服务端树响应，登记于 v3.5.1-evolution 演进方向重新评估。
- 该接口面向运行时 SDK 查询（原「解释授权来源用 permission-view/*」的指引已随排查端点族删除失效，T-PERM-059，2026-09-10）。

<a id="contract-section-18-6"></a>
### 18.6 范围权限运行时查询 query-scopes

`POST /api/access/auth/query-scopes`

用于业务服务查询某个主资源上下文内的有效范围权限。典型场景是 example-service 查询用户能查看或编辑销售报表中的哪些部门、城市、门店、数据集。范围权限由两类权限取并集：直接范围权限 `DIRECT` 和依赖当前主权限的子权限 `DEPENDENT`。

请求：

```json
{
  "subjectTypeCode": "USER",
  "subjectExternalId": "u-10001",
  "domainCode": "example",
  "parentResourceTypeCode": "REPORT",
  "parentResourceCode": "report:sales",
  "parentCodeType": "default",
  "parentOperationCodes": ["DATA_READ", "DATA_EDIT"],
  "scopeResourceTypeCodes": ["DATA"],
  "scopeOperationCodes": ["DATA_READ", "DATA_EDIT"],
  "scopeCodeType": "default",
  "context": {
    "clientIp": "127.0.0.1"
  }
}
```

响应（T-PERM-009 分类模型，按 `(resourceTypeCode, operationCode)` 分组）：

```json
{
  "reason": null,
  "matchedParentOperations": ["DATA_READ", "DATA_EDIT"],
  "scopeGroups": [
    {
      "resourceTypeCode": "DATA",
      "operationCode": "DATA_READ",
      "scopeMode": "ALL",
      "items": []
    },
    {
      "resourceTypeCode": "DATA",
      "operationCode": "DATA_EDIT",
      "scopeMode": "INSTANCE",
      "items": [
        { "resourceCode": "data:dept:A", "codeType": "default", "resourceName": "A部门数据" },
        { "resourceCode": "data:dept:B", "codeType": "default", "resourceName": "B部门数据" }
      ]
    },
    {
      "resourceTypeCode": "DATA",
      "operationCode": "DATA_EXPORT",
      "scopeMode": "DENIED",
      "items": []
    }
  ],
  "cacheTtlSeconds": 60
}
```

`scopeMode` 四态语义（枚举定义于 perm-common `cn.ac.fage.accessmesh.perm.common.enums.ScopeMode`）：

| scopeMode | 含义 | 业务方行为 |
|---|---|---|
| `DENIED` | 无操作权限（合并原 `allowed=false`） | 拒绝/403，不发 SQL |
| `INSTANCE` | 有权限 + 具体实例授权 | `items[]` 非空，按 `resourceCode` 加 IN 过滤 |
| `ALL` | 有权限 + 全量授权 | `items[]` 为空，不加范围过滤 |
| `EMPTY` | 有权限但条件/互斥过滤后无数据 | 返回空结果，不发 SQL |

规则：

- 权限中心先按 `parentResourceTypeCode + parentResourceCode + parentCodeType + parentOperationCodes[]` 执行主权限判定。
- 主权限全部不通过时，`reason="NO_PERMISSION"`，所有 `scopeGroups` 格置 `scopeMode=DENIED`，不返回范围实例。
- 主体/主资源未解析时 `reason` 填 `USER_NOT_FOUND` / `OBJECT_KEY_NOT_FOUND`，`scopeGroups` 为空。
- `DIRECT` 范围权限来自当前主体有效角色下 `depend_on IS NULL` 的范围资源授权。
- `DEPENDENT` 范围权限来自依赖已通过主权限的子权限授权（服务端内部按 `depend_on ∈ 已通过主权限行集合` 过滤），只在当前主资源上下文内生效；该集合不进线格式（T-API-002 裁剪，见下）。
- **读取来源与一致性窗口（T-ACCESS-173，2026-12-09 拍板）**：主权限判定与范围授权两步在同一次请求内强制读取同一份 `ROLE_PERM_SNAPSHOT` 缓存快照（消除读源分裂）。撤权经 `@PermissionChange` 事务提交后失效广播生效；广播丢失时存在最长一个快照 TTL（10s）的陈旧窗口——期间 `query-scopes` 仍可能返回范围，而详情/写操作的 `auth/check`（精确查库）已返回拒绝。
- 有效范围权限计算公式为 `effectiveScopes = DIRECT ∪ DEPENDENT`。
- **分类键为 `(resourceTypeCode, operationCode)`**：每个请求的 `scopeResourceTypeCodes × scopeOperationCodes` 笛卡尔积对应一个 `scopeGroup`，各格独立判定 `scopeMode`。
- 单格判定优先级：无覆盖该操作的权限 → `DENIED`；有权限但条件/互斥过滤后为空 → `EMPTY`；过滤后含全量范围条目 → `ALL`（`items` 为空，ALL 优先于 INSTANCE）；仅具体实例 → `INSTANCE`（`items` 去重列出有效实例）。
- 范围操作必须被至少一个已通过的主操作激活。推荐在 example-service 中使用同名业务数据动作，例如 `report:sales + DATA_READ -> dept + DATA_READ`、`report:sales + DATA_EDIT -> dept + DATA_EDIT`；这只是推荐范例，不作为所有接入系统的强制标准。
- 主操作与范围操作之间**没有名称映射配置**：每个范围格只按 `(resourceTypeCode, operationCode)` 匹配主体经主资源上下文过滤后保留的授权行（`DIRECT` 行直接计入，`DEPENDENT` 行须其 `depend_on` 指向已通过的主权限行），与主操作是否同名无关——同名只是上面范例的推荐写法。回归锚：`QuerySemanticsBaselinePgIT` 的范围四态用例（主操作为 VIEW 时，范围操作 UPDATE 仍由其直接授权行给出 INSTANCE）、`ScopeAndResourceExecutorTest`（依赖行只绑定到已通过的父授权行）。
- `scopeMode=ALL` 表示该格 `resourceTypeCode + operationCode` 下全量范围权限，实现不应展开返回全部实例明细。
- 权限中心只返回范围权限事实，不生成 SQL、不解释业务字段；业务服务自行按 `scopeMode` 决定是否发 SQL 及如何把 `items[].resourceCode` 映射为查询条件。
- **管理端排查复用（T-PERM-033 设计定案，2026-08-29）**：权限排查页 Tab2 复用本接口，但本接口**维持运行时语义、不加排查门禁**（业务服务按主体查询不要求调用者持排查码；未来业务方合法的非自查查询不应被拒）。排查页仅靠页面级 UI 门（`USER:VIEW` 或 `ROLE:VIEW` 任一）控制入口；API 层为租户内只读暴露面，按演进需要再评估收紧。**排查页复用注记（历史）**：原权限排查页 Tab2 复用本接口的形态已随页面整体删除（T-PERM-059，2026-09-10；此前 2026-09-06 曾暂停待重做）；本接口维持运行时语义不变。
- **DTO 公共化与内部 id 裁剪（T-API-002 收口，2026-09-06）**：`QueryScopesReq/Resp` 已迁入 perm-common（SDK `PermissionFeignClient.queryScopes` 直连）；`parentPermissionIds` 与 `scopeGroups[]` 的 `matchedRoleIds` / `matchedPermissionIds` / `dependOnPermissionIds`（均为 role / role_resource_permission 内部行 id）已裁剪（engine/core-flows.md §15 口径），线格式字段快照由 SDK 契约测试钉死。
- 已删除字段：`allowed`（合并进 `scopeMode`）、`mergeMode`（分类模型下每格独立，不再需要 UNION 标记）、顶层 `items[]`/`ScopeEntry`（改为 `scopeGroups[].items[]`）、`parentPermissionIds`、`scopeGroups[]` 的 `matchedRoleIds`/`matchedPermissionIds`/`dependOnPermissionIds`（T-API-002）。`permissionVersion` 字段已于 T-PERM-018（缓存下沉）移除。

> **编号注记**：原册 §6.8「权限排查视图与近期变更」与 原册 §6.10.5 已随 T-PERM-059 删除（2026-09-10）——diff_snapshot 轻量规范曾迁至 §16（已随租户旧审计移除，T-ACCESS-164），编号空洞保留防历史锚点断链。

<a id="contract-section-19"></a>
## 19. sync 同步通道（/api/access/**/sync 与 full-sync）
**同步接入纪律（T-PERM-108）**：FULL items 完整快照豁免维持；同 scope 不允许拆片 FULL，规模验证、独立 scope 分批、单次条目数上限与执行期间的排队见 [同步手册 §1.1](../ops/runbook-full-sync.md#11-规模与分批纪律)。主体与角色的同步 `DELETE`（及 full-sync 缺失清理）经统一投影清理：成员关系行随被删主体或角色同事务软删，角色自身持有的授权不因单个用户离职而删除；仍存在的主体的成员关系由所属来源的 UNBIND/full-sync 校准，详见 [§1.2](../ops/runbook-full-sync.md#12-离职与删除后的校准)。所有权门禁保持统一拒绝词表，具体状态不外泄；请求级错误与 SyncResult 的排障顺序见 [§4.1 拒绝码语义表](../ops/runbook-full-sync.md#41-类型所有权与身份拒绝定位)。

<a id="contract-section-19-1"></a>
### 19.1 资源实体专用同步 resource-entity/sync

> **资源发布顺序（T-PERM-071）**：混用资源 FULL 的 scope 中，增量与 FULL 共同携带源侧分配的 `publicationGeneration`，平台提供双向旧请求防护；尚未切换的纯增量 scope 可省略该字段。字段、响应与一次性切换规则见 §19.2.1。

> **自动授权生命周期已随 T-PERM-071/072 落地（2026-09-21 收口）**：显式撤权、资源 DELETE/FULL 缺失删除、依赖声明变更按各自规则重算。资源启停（DISABLE 或 UPSERT/FULL 的 status 停用、恢复）的传播口径于 2026-12-08 由 T-ACCESS-172 修订：停用资源暂停作为自动授权传播节点——源、目标或中间资源停用后，穿过它的推导事实同事务回收，恢复后按当前种子与图重建（取代 2026-09-20「停用、恢复不改变自动授权传播」口径）。此决定不改变资源自身的运行时鉴权或来源服务启停门禁，详见[自动授权设计 §7](dependency-auto-grant.md#triggers)。

`POST /api/access/resource-entity/sync`

用于外部事实源把业务对象幂等同步为 permission-center 的 `resource_entity`。该接口只处理资源实体，不是跨实体万能 replay 入口；不接受 `entityType + operationType + payload` 形式。

> 服务间认证：sync/full-sync 接口必须由已验证服务身份调用——凭证通过后绑定 `X-Service-Code`，`SyncAuthVerifier` 从上下文比对（见 `access-service-architecture.md` §18.3 安全策略矩阵）。`sourceService` 必须等于已验证服务身份，不匹配返回 `SECURITY_DENIED`；仅信任请求体 `sourceService` 而不校验服务身份的行为已被禁止。

请求：

```json
{
  "operation": "UPSERT",
  "resourceTypeCode": "HR_ORG",
  "resourceCode": "2001",
  "codeType": "default",
  "name": "研发部",
  "parentResourceTypeCode": "HR_ORG",
  "parentResourceCode": "1000",
  "path": null,
  "status": 1,
  "extra": {
    "region": "CN"
  },
  "sourceService": "hr-service",
  "sourceEntityType": "hr_org",
  "sourceEntityId": "2001",
  "publicationGeneration": "42",
  "syncVersion": {
    "occurredAt": "2026-06-12T10:00:00.123",
    "sequenceNo": 1024
  }
}
```

规则：

- `operation` 首期固定为 `UPSERT`、`DISABLE` 或 `DELETE`；`UPSERT` 表示不存在则创建、存在则更新，`DISABLE` 表示幂等停用，`DELETE` 表示幂等软删除，不存在也视为成功。
- 幂等业务键为 `businessKey=resourceTypeCode={resourceTypeCode}&resourceCode={resourceCode}&codeType={codeType}`，其中 `codeType` 默认 `default`；`tenantId/sourceService/entityKind` 由独立字段承载。`codeType` 与管理面 §12.1 同源归一（T-PERM-100）：null/空白回退 `default`、去首尾空白——同步携带 `" BIZ "` 落库为 `BIZ`，业务键、发布指纹与寻址均按归一后形态，带空白与干净形态视为同一资源。
- `syncVersion` 使用事件时间 + 序号；同一幂等键下旧版本请求必须返回成功但不覆盖新状态。permission-center 必须通过 `sync_metadata.last_sync_occurred_at + last_sync_sequence_no` 做原子比较更新，禁止只在内存中判断版本。
- 父资源定位与同类型门禁（T-PERM-068，2026-09-17 Q-007 定案①③ + 2026-09-18 外评处置两项拍板）：父字段组**仅 UPSERT 生效**（DISABLE/DELETE 忽略父字段——删/停不被父资源存否绑架，对齐角色域 OP_UPSERT 守卫先例）；UPSERT 下以 `parentResourceCode` 非空为激活条件——为空则解挂（已存在行显式清 parent 列落库，UpdateEntity 先例）；`parentResourceTypeCode` 缺省回填 item 自身 `resourceTypeCode`（只传 code 不传 typeCode 也按同类型解析挂父，对齐角色域 full-sync 先例）；显式传入的 `parentResourceTypeCode` 必须等于自身类型，跨类型拒绝 `retryClass=NON_RETRYABLE`、reason=`PARENT_TYPE_MISMATCH`（码比对足够：code↔value 双射），先于父解析与版本写入。父资源不存在时返回 `retryClass=DEPENDENCY_MISSING`，调用方可按短退避重发（T-PERM-044 评审对齐角色先例：父解析与判环先于版本写入——依赖缺失与环路拒绝均不推进同步版本，短退避同版本重发不会被 STALE 挡）。
- DELETE 有子拒绝（2026-09-18 用户拍板）：单条 DELETE 目标存在有效后代（含脏数据跨类型子，保守阻塞防误删）→ `retryClass=DEPENDENCY_MISSING`、reason=`CHILDREN_EXIST`，先于版本写入不推进——先删子资源后同版本重发父即自愈（乱序删除窗口短退避自愈，子永不悬挂）；后代全删/目标不存在照常幂等软删。full-sync 差异校准维持 scope 全量口径：缺失项整体交统一资源删除入口删除——波及集含子孙节点与 EXCLUSIVE 专属子资源，指向被删资源的授权行同事务回收（§12.1 资源删除级联；原「逐行软删、不查子」口径自 T-ACCESS-171 起由统一入口取代）。
- 父资源环路防护（T-PERM-044 评审补齐，与 moveResource 同款）：目标父为资源自身或其子孙时拒绝 `retryClass=NON_RETRYABLE`、reason=`RESOURCE_PARENT_INVALID`；full-sync 按内存图逐项判定（当前生效图 = 库内关系 + 本事务已应用项的边），仅拒绝真正闭合环的项，指向环的前缀安全项放行。
- 调用方必须通过可信 Header 提供服务身份；permission-center 必须校验认证服务身份与 `sourceService`（不匹配返回 `SECURITY_DENIED`/`SOURCE_SERVICE_MISMATCH`），禁止任意服务同步任意资源类型。
- **类型级所有权门禁（T-PERM-052，2026-09-05 定案，取代原 syncTypes.resourceTypeCodes 白名单维度）**：目标 `resourceTypeCode` 必须在类型定义上声明 `managedMode=SYNC` 且 `syncSourceService` 等于调用服务身份（所有权声明持久化于 `type_definition.managed_mode`/`sync_source_service` 列，经类型定义接口顶层字段写入，§13.1），且调用服务在 service_config 注册、未软删、`status=1` 启用（评审批次补强：服务停用/注销即四个同步通道一起断，与主体/角色/user_role 白名单语义一致）——任一不满足返回 `SECURITY_DENIED`/`RESOURCE_TYPE_OWNERSHIP_DENIED`（类型不存在一并 fail-closed 拒绝，真实原因仅记服务端日志）。每个资源类型单一所有权：MANAGED（缺省，管理面维护）/ SYNC（声明来源独占同步，管理面只读）；事实链路六类型 USER/ORG/MENU/ROLE/TYPE_DEFINITION/CONDITION 由种子声明 SYNC+access-service（内部来源，见 §13；原 ADMIN_FILE 为 T-ADMIN-025 增补、已随 T-ACCESS-165 移除；TYPE_DEFINITION 为 T-PERM-051 增补——类型定义实例投影由写路径同事务维护+bootstrap 自愈补种产出；CONDITION 为 T-PERM-048 增补——公共条件模板的实例投影由条件写路径同事务维护+bootstrap 自愈补种产出；API 为 T-PERM-069 增补同款声明——唯一事实入口=service-config/sync-v2 接口声明通道+bootstrap 固定图，本接口对其来源不匹配拒绝不变、管理面 20055，SERVICE 维持 MANAGED）。外部服务接入先经 `type-definition/create` 建自有类型（如 `HR_ORG`、`BI_MENU`）并声明来源，再调用本接口同步。
- 外部业务服务同步自有资源类型时调用本接口（`resourceTypeCode` 须经类型级所有权门禁，见上条；T-ACCESS-018 的「公共类型外部同步合法」口径已随 T-PERM-052 类型级所有权定案收紧——外部服务同步自身用户/菜单须建自有类型，公共 `USER`/`MENU` 类型不再对同步开放）；事实链路六类型 `USER/ORG/MENU/ROLE/TYPE_DEFINITION/CONDITION` 由种子声明 `SYNC + syncSourceService=access-service`（内部来源，2026-09-05 内部来源统一；原 ADMIN_FILE 为 T-ADMIN-025 增补、已随 T-ACCESS-165 移除；TYPE_DEFINITION 为 T-PERM-051 增补、CONDITION 为 T-PERM-048 增补——管理页条件投影）——本接口对该六类型一律入口拒绝（来源不匹配，较旧口径「不撞投影行即放行」更严），其资源行由 user/org 能力写编排（原 access.application；菜单不做资源投影，T-ACCESS-170，MENU 种子声明仅保留类型级保护）与角色/主体管理入口（T-ACCESS-019）经 LocalProjectionDomainService 同事务独占维护（TYPE_DEFINITION 实例投影走写路径同事务维护 + bootstrap 自愈补种两条事实链，T-PERM-051）；原类型保留清单与行级投影防线（rejectIfLocalResource 20045）已收编删除，管理面 `create|batch-create|update|move|remove` 对 SYNC 类型（含六类型；API 同为种子声明 SYNC+access-service——T-PERM-069，事实入口 service-config 接口声明通道+bootstrap，管理面 20055 只读）统一 20055 只读（见 §12）。
- 外部业务服务的全量校准同步走 `resource-entity/full-sync`，不是逐条调用本接口。
- `sortOrder` 已随 resource 面字段退役删除（T-ACCESS-036）：本接口与 full-sync item 的旧载荷仍携带该字段 → 400（严格 mapper 未知字段拒绝，见 §12.1 退役注记）。

<a id="contract-section-19-2"></a>
### 19.2 资源实体分领域全量校准 resource-entity/full-sync

> **完整空清单**：明确 `items=[]` 表示完整空 scope，通过身份、类型所有权与发布代次校验后，仅清理该同步范围的事实。缺失/null items 返回 HTTP 400；读取失败或分页未完成不得作为空快照提交。依赖贡献已随资源删除同事务收缩；自动授权回收由 072 交付，当前资源同步组件不表示物化回收已完成。

> **范围发布顺序**：`publicationGeneration` 必填，平台在事实写入与缺失删除前按 scope 原子拒旧；重试沿用原代次与完整快照。此代次独立于逐项 `syncVersion`，由源侧绑定一致快照，不能由 SDK 临时取当前时间生成。详见 §19.2.1 与[设计 §4.4](dependency-auto-grant.md#integration)。

`POST /api/access/resource-entity/full-sync`

请求体必须携带强制 scope，permission-center 只在该 scope 对应的同步来源范围内做差异校准，禁止默认按租户全量清理。

```json
{
  "scope": {
    "sourceService": "hr-service",
    "resourceTypeCode": "HR_ORG"
  },
  "publicationGeneration": "43",
  "items": [
    {
      "resourceCode": "2001",
      "codeType": "default",
      "name": "研发部",
      "parentResourceTypeCode": "HR_ORG",
      "parentResourceCode": "1000",
      "parentCodeType": "default",
      "status": 1,
      "extra": {
        "region": "CN"
      },
      "sourceEntityType": "hr_org",
      "sourceEntityId": "2001",
      "syncVersion": {
        "occurredAt": "2026-06-12T10:00:00.123",
        "sequenceNo": 1024
      }
    }
  ]
}
```

规则：

- 单请求表示 `scope.sourceService` 字段与 `scopeKey=resourceTypeCode={resourceTypeCode}` 共同限定范围内的完整事实；`sourceService` 独立承载，不拼入 `scopeKey`。
- full-sync item 的父资源定位与单条 sync 同口径（T-PERM-068）：父字段组以 `parentResourceCode` 非空为激活条件；`parentResourceTypeCode` 缺省回填 scope 中的 `resourceTypeCode`、`parentCodeType` 缺省 `default`（本句「默认同类型」自 T-PERM-068 起为真实实现语义——此前实现半传静默解挂与原文不符，已修）；item `codeType` 与 `parentCodeType` 均按 §19.1 同款归一（null/空白→`default`、去首尾空白，T-PERM-100）；显式 `parentResourceTypeCode` 异于 scope 类型 → 该 item `NON_RETRYABLE`/`PARENT_TYPE_MISMATCH`、不推进同步版本，同批其余项正常应用。实现解析父节点使用 `生效类型 + parentResourceCode + parentCodeType`。
- permission-center 以 `sync_metadata(entityKind=RESOURCE_ENTITY, sourceService, scopeKey)` 作为 full-sync ownership 范围；请求中存在则 upsert 并更新 metadata，请求中缺失的 metadata 对应事实按删除语义软删除。`resource_entity.owner_service_code/maintain_source` 不作为本接口的清理依据（`sync_key` 列已删除，2026-09-05）。
- `resource-entity/full-sync` 与既有 `service-config/sync-v2` 是两条独立 ownership 通道。本接口只清理命中 `sync_metadata` scope 的同步事实，绝不按 `resourceTypeCode` 扫描删除资源，也不删除 `service-config/sync-v2`、`MANUAL` 或其他维护来源创建的事实。
- 全量接口仍必须执行 source 身份校验、类型级所有权门禁（scope.resourceTypeCode 同 §19.1 单条口径）和旧版本 no-op 规则。
- 组织资源等有树依赖的数据应按足够小的 scope 调用，避免单请求过大。

<a id="contract-section-19-2-1"></a>
#### 19.2.1 资源发布顺序字段与响应

资源 sync/full-sync 已实现本节协议；完整处理顺序见[自动授权设计 §4.4.1](dependency-auto-grant.md#integration)。071 的 SDK、生命周期与迁移交付状态以任务卡为准。

| 位置 | 字段 | 约束 |
|---|---|---|
| resource-entity/sync 顶层 | publicationGeneration | 可选十进制字符串，取值 1..9223372036854775807，无前导零/符号/小数；该 scope 切入顺序协议后必填 |
| resource-entity/full-sync 顶层 | publicationGeneration | 必填，同上；由源侧绑定完整快照，不可由 SDK 当前时间生成 |
| full-sync 顶层 | items | 必填非 null 数组，允许完整空数组；同一业务键重复项整请求拒绝 |
| 每个资源 item / sync 顶层 | syncVersion | 维持 occurredAt + sequenceNo；与发布代次共同验证，不能代替范围顺序 |

正常返回 SyncResultResp，沿用既有 retryClass，不新增数字业务错误码。旧发布代次使用 STALE_VERSION（accepted=true、applied=false、stale=true；reason=PUBLICATION_GENERATION_STALE）；缺代次、范围非法、同代次内容冲突分别 NON_RETRYABLE + PUBLICATION_GENERATION_REQUIRED / PUBLICATION_GENERATION_INVALID / PUBLICATION_GENERATION_CONFLICT。FULL item 逐键版本与快照矛盾使用 NON_RETRYABLE + SYNC_VERSION_CONFLICT，进入既有部分失败统计。请求级反序列化/校验异常仍走统一错误信封。

资源单条同业务键、同代次、同完整指纹已成功时返回 `STALE_VERSION/PUBLICATION_UNCHANGED`（accepted=true、applied=false、stale=true），明确表示已确认的原请求重试；真正旧请求仍为 PUBLICATION_GENERATION_STALE，两者不能混作资源前置成功。

FULL 缺失/null/空白 `publicationGeneration`、缺失/null `items` 在 HTTP DTO 校验阶段返回 400；已切换 scope 的增量省略代次则返回上述 `PUBLICATION_GENERATION_REQUIRED`。规范化后重复业务键整请求返回 `NON_RETRYABLE/DUPLICATE_BUSINESS_KEY`。旧 FULL 的明细全部计入 staleCount，不计 failedCount，且 deactivatedCount=0。

纯增量旧协议仅适用于未切换 scope。切换后不得无代次降级；同一来源按租户、资源类型独立切换。FULL 重试须保持原代次与完整请求，后来已成功的更新使旧 FULL 重试失效时，应由源侧重新采集发布，不能仅改数字重放旧清单。

<a id="contract-section-19-3"></a>
### 19.3 同步接口通用响应与错误分类

**事务与版本消费（T-PERM-074）**：依赖缺失、成员关系归属冲突、角色互斥及资源 DISABLE 目标缺失的失败项不消费 `syncVersion`，补齐依赖或修正阻碍后可重发原版本；已成功应用的相同/旧版本按 STALE 返回。版本比较、事实修改与账本状态回填在同一入口事务内完成，技术异常一并回滚。full-sync 已进入逐项阶段且以 ItemResult 返回的业务拒绝逐项记录，成功项与 scope 缺失清理共同提交；入口预检拒绝不进入处理，抛出的异常（含本地投影不可变等业务异常与技术异常）整个请求回滚，不提交部分成功。该逐项版本规则不提供 FULL 快照顺序保护，发布代次仍由 071 承接。

历史上失败但已消费的版本不因本次修复自动恢复；只能按运维手册核实具体业务键、失败版本、最后成功事实后定点修复，禁止全表清账或凭空提高版本。

所有 sync/full-sync 接口成功时仍使用统一响应壳。同步语义结果放在 `data` 中：

```json
{
  "accepted": true,
  "applied": true,
  "stale": false,
  "retryClass": null,
  "reason": null
}
```

正常返回 `SyncResultResp` 的 sync/full-sync 结果由 Controller 以 `code=200` 信封包裹（含返回结果形式的 `SECURITY_DENIED` 与条目级失败），须进一步读取 `data.accepted`、`data.stale`、`retryClass` 和 FULL 明细。请求级异常不属于该结果协议：参数校验失败、保留键/本地投影不可变（20045）及技术异常走统一异常信封，先检查 HTTP 状态与信封 code，不得无条件读取 data 或视为成功。已进入事务后抛异常会整体回滚。以下为正常返回的同步业务拒绝：

```json
{
  "accepted": false,
  "applied": false,
  "stale": false,
  "retryClass": "DEPENDENCY_MISSING",
  "reason": "PARENT_RESOURCE_NOT_FOUND"
}
```

`retryClass` 固定枚举：`RETRYABLE`、`DEPENDENCY_MISSING`、`NON_RETRYABLE`、`SECURITY_DENIED`、`STALE_VERSION`。`STALE_VERSION` 是唯一 `accepted=true` 的失败分类（`accepted=true, applied=false, stale=true`，reason=`SYNC_VERSION_STALE`）——表示请求已接受但未覆盖旧版本。调用方判定失败以 `accepted=false || stale=true` 为准，勿依赖信封 code。

<a id="resource-incremental-replay"></a>
资源纯增量同步的严格重放确认（T-ACCESS-139）：同租户、来源、资源业务键，已提交版本与请求版本相等，且规范化事件摘要相等时，返回 `accepted=true, applied=false, stale=false, retryClass=null, reason=SYNC_VERSION_REPLAYED`。这是已应用事件的确认，不再次修改资源或广播权限变更。同版本但摘要不同返回 `NON_RETRYABLE / SYNC_VERSION_CONFLICT`；更旧版本仍返回 STALE。摘要与目标事实在同一事务提交，包含操作、规范化业务键、可写内容、来源身份和按 PG 精度归一的 syncVersion；复用资源发布规范化规则，JSON 对象键顺序不影响摘要。

该确认先经过现役来源身份、类型所有权与服务状态门禁，受资源共同事务锁保护。历史元数据缺少摘要时不猜测已应用，等版本仍返回 STALE。当前范围已切入 publicationGeneration 协议时，仍先按原协议拒绝缺代次请求；FULL 与带代次增量的响应和仲裁规则不变。此次能力按空库权威 schema 交付，不隐式改动现有部署数据库。

旧版本 no-op 必须返回成功响应壳，调度器据 `stale=true` 直接把任务置为 `SUCCESS`，不得重试：

上句是既有同步调度对过期事件的终止口径，不代表当前请求载荷已经应用或业务资源已就绪。example 的资源发布状态必须使用[严格重放确认](#resource-incremental-replay)，不把该终止口径当作 PUBLISHED 依据；其真正旧事件终止为受控失败，不能覆盖更新源版本的状态。

```json
{
  "accepted": true,
  "applied": false,
  "stale": true,
  "retryClass": "STALE_VERSION",
  "reason": "SYNC_VERSION_STALE"
}
```

> full-sync 接口顶层字段同 sync；批量明细可选放入 `data.detail`，结构详见 §19.6。**禁止**为 full-sync 引入独立顶层响应类型（如已删除的 `FullSyncResultResp`）。

<a id="contract-section-19-4"></a>
### 19.4 主体、角色、用户角色同步接口

外部业务服务的主体/角色/成员关系同步使用专用 sync/full-sync 接口，不通过 `resource-entity/sync`，也不复用角色授权管理接口表达同步语义。请求中的 `subjectTypeCode`/`roleTypeCode`/`sourceType` 均为调用方自有类型，禁止使用 AccessMesh 内部保留键（`LOCAL_USER`/`ORG|POSITION`/`SYS_USER_ORG`，20045 拒绝；subject 侧原 `ADMIN_USER` 已随 T-ACCESS-016 更名 `LOCAL_USER`，旧名经类型解析失败直接拒绝）——内部管理事实由 user/org 能力写编排同事务维护本地投影（菜单不做资源投影，T-ACCESS-170），不经过 sync 链路。角色类型在各入口的支持面见 §10.6：`abstract-role` 同步只接受自定义类型，预置类型在入口拒绝（`ROLE_TYPE_MISMATCH(20022)`，先于服务-类型白名单）；成员关系同步对 `BASIC_ROLE` 须声明后放行，对 `PERSONAL` 拒绝（T-PERM-124）。

| 接口 | 用途 | scopeKey / businessKey |
|------|------|------------|
| `POST /api/access/abstract-user/sync` | 主体 UPSERT/DISABLE/DELETE | businessKey：`subjectTypeCode={subjectTypeCode}&subjectExternalId={subjectExternalId}` |
| `POST /api/access/abstract-user/full-sync` | 全量主体校准 | scopeKey：`subjectTypeCode={subjectTypeCode}` |
| `POST /api/access/abstract-role/sync` | 角色 UPSERT/DISABLE/DELETE | businessKey：`roleTypeCode={roleTypeCode}&roleExternalId={roleExternalId}` |
| `POST /api/access/abstract-role/full-sync` | 全量角色校准 | scopeKey：`roleTypeCode={roleTypeCode}&treeRootExternalId={treeRootExternalId}` |
| `POST /api/access/user-role/sync` | 成员关系 BIND/UNBIND | businessKey：`subjectTypeCode={subjectTypeCode}&subjectExternalId={subjectExternalId}&roleTypeCode={roleTypeCode}&roleExternalId={roleExternalId}&relationKey={relationKey}` |
| `POST /api/access/user-role/full-sync` | 全量成员关系校准 | scopeKey：`sourceType={sourceType}&roleTypeCode={roleTypeCode}&treeRootExternalId={treeRootExternalId}` |

约束：

- 成员关系 sync/full-sync 仅接受调用方自有 `sourceType` 与 `roleTypeCode` 组合（服务身份 + 类型白名单校验）；`SYS_USER_ORG`/`ORG`/`POSITION` 为 AccessMesh 内部保留键，20045 拒绝。目标角色类型 `BASIC_ROLE` 须声明后放行，`PERSONAL` 拒绝（`ROLE_TYPE_MISMATCH(20022)`，先于白名单；T-PERM-124，见 §10.6）。功能角色分配走正式用户角色管理接口和 `ROLE:MANAGE` 门禁。原分组角色类型 `GROUP_ROLE` 已随 T-ACCESS-170 退役，传入时按未知类型码由白名单与类型解析拒绝（§10.5）。
- `relationKey` 为成员关系的关联角色业务键。写入 `businessKey` 时必须按 §19.7 编码。permission-center 按调用方声明的角色类型 + 外部 ID 解析关联 `abstract_role.id`，写入 `user_role.relation_id`。`relation_id` 表示关联角色 ID，不对外暴露为 API 入参。
- 单次 sync 接口的 `operation` 使用混合严格语义：禁用为 `DISABLE`，删除为 `DELETE`，成员移除为 `UNBIND`。
- **外部主体删除的统一清理（T-ACCESS-171）**：`abstract-user/sync` 的 `DELETE` 与 `abstract-user/full-sync` 的缺失差异校准删除外部主体时，与经管理入口删除外部主体同一业务结果——主体行与 `user_role` 绑定行软删，指向该主体 USER 投影行的目标侧授权行（含 `depend_on` 子权限；行上内联条件随行消亡）回收，USER 投影行软删，同一事务内完成；受影响角色与用户登记失效。删除时在主体事务锁之后取 `RESOURCE_ENTITY` 锁，与授权写入口互斥；不删除的同步不取这把锁。同一 `external_id` 删除后再次同步会新建主体行（新 id），已回收的授权不转移到新主体行。
- **外部角色删除的统一清理（T-ACCESS-171）**：`abstract-role/sync` 的 `DELETE` 与 `abstract-role/full-sync` 的缺失差异校准删除外部角色时，清理内容与经管理入口删除角色一致——角色行软删后，指向它的 `user_role` 绑定行、它持有的授权行与指向其 ROLE 投影行的目标侧授权行（含 `depend_on` 子权限；行上内联条件随行消亡）回收，ROLE 投影行软删，同一事务内完成；受影响角色与用户登记失效。删除时在 `ABSTRACT_ROLE` 树写锁与主体事务锁之后取 `RESOURCE_ENTITY` 锁，与授权写入口互斥；不删除的同步不取这把锁。同一 `roleExternalId` 删除后再次同步会新建角色行（新 id），已回收的授权与绑定不转移到新角色行。
- **角色同步删除有子拒绝（T-ACCESS-171）**：`abstract-role/sync` 的 `DELETE` 目标仍有有效子角色时返回 `DEPENDENCY_MISSING`、reason=`CHILDREN_EXIST`，先于版本写入不推进——先删子角色或先把子角色迁走，再按同版本重发父即自愈（与资源通道 §19.1 的有子拒绝同款）。父角色被删而子角色留存会让子角色的 ROLE 投影父链断裂：管理面再编辑该子角色报 20046 `LOCAL_PROJECTION_DEPENDENCY_MISSING`，把它移到其他父角色或根下即恢复。`abstract-role/full-sync` 的缺失差异校准同样执行补集判定：当 `descendants(softDeleteIds) − softDeleteIds` 非空（例如清单自相矛盾漏了父角色却保留了引用它的子角色，或跨 scope 仍有有效子角色）时，整单按 `DEPENDENCY_MISSING`、reason=`CHILDREN_EXIST` 拒绝，已应用 items 随事务提交、缺失校准不执行（零 `markStatus(DELETED)`、零软删）；父角色与全部子角色同在缺失集中一起删除时放行。
- **角色删除类型所有者引用守卫（T-PERM-099 拍板扩面，2026-10-03）**：`abstract-role/sync` 的 `DELETE` 目标、`abstract-role/full-sync` 差异校准漂移删除集命中类型所有者引用（判定同 §10.3/§13.1：显式指针或无指针缺省 `BASIC_ROLE/bootstrap-admin`）时拒绝——单条 `DELETE` 抛 **20073**（先于版本推进，拒绝不消耗同步版本，对齐环路判定先例）；full-sync 校准**整单 `NON_RETRYABLE`**（对齐 Unknown roleTypeCode 整单拒绝通道，已应用 items 随事务正常提交、校准未执行）——校准改两段式（先收集后守卫），拒绝时零 `markStatus`/零软删，不产生「元数据标 DELETED 但角色未删」漂移；上游迁移所有者（`type-definition/update`，§13.1 恢复路径）后重新发起。T-PERM-124 后角色同步只处理自定义类型，而类型所有者只能是 BASIC_ROLE，同步路径上的这份守卫保留为纵深防御，不再有能触发它的请求。
- full-sync 接口均为单请求全量校准接口，必须携带强制 scope，只在 scope 内补齐缺失并清理多余同步事实。
- 所有 sync/full-sync 接口的调度分类以 §19.3 为准；错误响应返回 `RETRYABLE`、`DEPENDENCY_MISSING`、`NON_RETRYABLE`、`SECURITY_DENIED`，旧版本 no-op 使用成功响应并返回 `STALE_VERSION`。

主体同步请求：

```json
{
  "operation": "UPSERT",
  "subjectTypeCode": "EMP",
  "subjectExternalId": "10001",
  "name": "张三",
  "enabled": true,
  "extra": {
    "employeeNo": "zhangsan"
  },
  "sourceService": "hr-service",
  "sourceEntityType": "hr_employee",
  "sourceEntityId": "10001",
  "syncVersion": {
    "occurredAt": "2026-06-12T10:00:00.123",
    "sequenceNo": 1024
  }
}
```

主体全量校准请求：

```json
{
  "scope": {
    "sourceService": "hr-service",
    "subjectTypeCode": "EMP"
  },
  "items": [
    {
      "subjectExternalId": "10001",
      "name": "张三",
      "enabled": true,
      "extra": {
        "employeeNo": "zhangsan"
      },
      "sourceEntityType": "hr_employee",
      "sourceEntityId": "10001",
      "syncVersion": {
        "occurredAt": "2026-06-12T10:00:00.123",
        "sequenceNo": 1024
      }
    }
  ]
}
```

角色同步请求：

```json
{
  "operation": "UPSERT",
  "roleTypeCode": "TEAM_ROLE",
  "roleExternalId": "2001",
  "name": "研发部",
  "parentRoleTypeCode": "TEAM_ROLE",
  "parentRoleExternalId": "1000",
  "treeRootExternalId": "1",
  "status": 1,
  "sortOrder": 10,
  "extra": {
    "teamCode": "RND"
  },
  "sourceService": "hr-service",
  "sourceEntityType": "hr_team",
  "sourceEntityId": "2001",
  "syncVersion": {
    "occurredAt": "2026-06-12T10:00:00.123",
    "sequenceNo": 1024
  }
}
```

角色全量校准请求：

```json
{
  "scope": {
    "sourceService": "hr-service",
    "roleTypeCode": "TEAM_ROLE",
    "treeRootExternalId": "1"
  },
  "items": [
    {
      "roleExternalId": "2001",
      "name": "研发部",
      "parentRoleExternalId": "1000",
      "status": 1,
      "sortOrder": 10,
      "extra": {
        "teamCode": "RND"
      },
      "sourceEntityType": "hr_team",
      "sourceEntityId": "2001",
      "syncVersion": {
        "occurredAt": "2026-06-12T10:00:00.123",
        "sequenceNo": 1024
      }
    }
  ]
}
```

用户角色同步请求：

```json
{
  "operation": "BIND",
  "sourceType": "HR_MEMBER",
  "subjectTypeCode": "EMP",
  "subjectExternalId": "10001",
  "roleTypeCode": "TEAM_ROLE",
  "roleExternalId": "3001",
  "relationKey": "TEAM_ROLE:2001",
  "validFrom": null,
  "validTo": null,
  "sourceService": "hr-service",
  "sourceEntityType": "hr_member",
  "sourceEntityId": "10001:3001",
  "syncVersion": {
    "occurredAt": "2026-06-12T10:00:00.123",
    "sequenceNo": 1024
  }
}
```

用户角色全量校准请求：

```json
{
  "scope": {
    "sourceService": "hr-service",
    "sourceType": "HR_MEMBER",
    "roleTypeCode": "TEAM_ROLE",
    "treeRootExternalId": "1"
  },
  "items": [
    {
      "subjectTypeCode": "EMP",
      "subjectExternalId": "10001",
      "roleTypeCode": "TEAM_ROLE",
      "roleExternalId": "3001",
      "relationKey": "TEAM_ROLE:2001",
      "validFrom": null,
      "validTo": null,
      "sourceEntityType": "hr_member",
      "sourceEntityId": "10001:3001",
      "syncVersion": {
        "occurredAt": "2026-06-12T10:00:00.123",
        "sequenceNo": 1024
      }
    }
  ]
}
```

> `items[].roleTypeCode` 为必填字段，且必须与 `scope.roleTypeCode` 严格相等；不一致时该 item 返回 `NON_RETRYABLE`（`reason=ROLE_TYPE_CODE_MISMATCH_WITH_SCOPE`），不进入 `markStatus` 路径。调用方必须按 binding 对应的角色类型拆分为多个 envelope，每个 envelope 内 item.roleTypeCode 与 scope.roleTypeCode 对齐。

> **角色互斥守卫（T-PERM-064；候选口径 T-PERM-075 U002 扩展 2026-09-22）**：BIND 的改写后窗口未过期时（含未来 valid_from 窗口；已过期不触发），「未过期原始持有候选（含禁用持有与禁用组子树）∪ 批内已 apply ∪ 本目标（含禁用目标）」命中 ROLE_MUTEX 对 → 该 item 返回 `NON_RETRYABLE`（`reason=ROLE_MUTEX_CONFLICT`）零写库——走通道逐条错误信封而非管理面 20062 整批语义；改写后未过期即检查（旧「幂等改期不触发」随窗口重叠判定消解——纯幂等重放因持有侧无冲突天然通过）。**full-sync 同批同用户多 BIND 经请求级批内累积判定**（原始持有批内一次预载 + appliedThisBatch 补偿，grok 外评 P1 修复沿承）——同批互斥两端第二条即拒，不依赖缓存可见性。UNBIND 不适用。

非资源实体 full-sync 规则：

- `abstract-user/full-sync` 对比 `sync_metadata(entityKind=ABSTRACT_USER, sourceService, scopeKey)`；请求缺失的在册主体经统一清理删除（与单条 `DELETE` 同一业务结果，见 §19.4 约束）。
- `abstract-role/full-sync` 对比 `sync_metadata(entityKind=ABSTRACT_ROLE, sourceService, scopeKey)`；请求缺失的在册角色经统一清理删除（清理内容与单条 `DELETE` 一致，见 §19.4 约束）；item 的父角色默认与 scope 中的 `roleTypeCode` 同类型，显式传 `parentRoleTypeCode` 时必须等于它（跨类型父边按 `PARENT_TYPE_MISMATCH` 逐项拒绝，见 §10.6）。
- `user-role/full-sync` 对比 `sync_metadata(entityKind=USER_ROLE, sourceService, scopeKey)`；请求缺失的旧关系按 `UNBOUND` 处理，不删除正式功能角色分配。items 允许空清单=按 scope 全量解绑校准（2026-10-06 逐任务评审 P2：`@NotEmpty`→`@NotNull` 对齐资源通道先例——最后一名成员删除后的 FULL 校准路径此前被挡死为必 400）。
- 所有 full-sync 接口只清理命中 `sync_metadata` 的同步事实，不扫描删除人工维护或正式管理 API 创建的事实；删除目标仍只取命中的同步事实，外部主体被删时其 `user_role` 绑定、USER 投影行与目标侧授权，外部角色被删时指向它的 `user_role` 绑定、它持有的授权、ROLE 投影行与目标侧授权，分别作为该主体、该角色的级联一并回收（T-ACCESS-171）。

<a id="contract-section-19-5"></a>
### 19.5 服务间认证（sync/full-sync 专用）

外部业务服务通过服务身份凭证建立 SERVICE 上下文后调用 sync/full-sync 接口（无前端会话与 Gateway 鉴权）。访问控制语义见 `access-service-architecture.md` §18.3 安全策略矩阵：

| 入口 | 调用方要求 | 关键约束 | 实现 |
|---|---|---|---|
| `/api/access/**/sync`、`/full-sync` | 已验证服务身份 | `sourceService` 必须等于已验证服务身份（凭证行派生，`SyncAuthVerifier` 从可信上下文比对；自报 `X-Service-Code` 不参与判定） | SERVICE 上下文；不匹配 → SECURITY_DENIED |

- 服务身份由 `access-service` 统一校验（认证链从服务凭证行派生 tenantId/serviceCode；自报 `X-Service-Code`/`X-Tenant-Id` 头一律忽略，内部密钥路径携带非空白自报服务头直接 403），调用方**不得**自行声明或伪造服务身份。
- 内部同步子系统（`sys_sync_task` 调度、`SyncTaskFeignClient`/`FeignInternalSyncInterceptor`、`X-Internal-Secret` 调度链路）已随 T-ACCESS-005 删除；管理事实由 user/org 能力写编排同事务维护本地投影（菜单不做资源投影，T-ACCESS-170），不再经 sync 接口进入。
- 仅当配置了服务凭证时服务身份校验才生效；未配置的部署不会启动失败，但对应接口按矩阵 fail-closed。

<a id="contract-section-19-6"></a>
### 19.6 FullSyncDetail 结构

full-sync 接口在顶层成功响应壳的基础上，额外在 `data.detail` 中返回批量明细。结构如下：

```json
{
  "accepted": true,
  "applied": true,
  "stale": false,
  "retryClass": null,
  "reason": null,
  "detail": {
    "appliedCount": 3,
    "staleCount": 0,
    "failedCount": 0,
    "deactivatedCount": 1,
    "itemResults": [
      { "businessKey": "subjectTypeCode=USER&subjectExternalId=u1", "applied": true,  "stale": false, "retryClass": null, "reason": null },
      { "businessKey": "subjectTypeCode=USER&subjectExternalId=u2", "applied": false, "stale": false, "retryClass": "DEPENDENCY_MISSING", "reason": "PARENT_NOT_FOUND" }
    ]
  }
}
```

字段：

| 字段 | 类型 | 说明 |
| ---- | ---- | ---- |
| `appliedCount` | int | 成功 apply 的 item 数量 |
| `staleCount` | int | 因 syncVersion 较旧而被钝化的 item 数量 |
| `failedCount` | int | 因依赖/参数/权限失败的 item 数量 |
| `deactivatedCount` | int | scope 内未出现而被自动 DELETE/UNBIND 的业务键数量 |
| `itemResults[]` | array | 每个 item 的明细结果 |

`itemResults[]` 元素：

| 字段 | 类型 | 说明 |
| ---- | ---- | ---- |
| `businessKey` | string | 业务键（按 §19.7 编码） |
| `applied` | boolean | 是否成功落库 |
| `stale` | boolean | 是否因版本较旧被钝化 |
| `retryClass` | string\|null | 失败/钝化分类（与 §19.3 同枚举） |
| `reason` | string\|null | 可读原因 |

顶层字段联动规则：

- 全部成功：`accepted=true, applied=true, retryClass=null`，`detail.failedCount=0`。
- 部分失败：`accepted=true, applied=false, retryClass=RETRYABLE, reason=FULL_SYNC_PARTIAL_FAILURE`，明细在 `detail.itemResults` 中按 item 给出原因。
- 全局拒绝（身份/scope 不合法）：`accepted=false, applied=false, retryClass∈{SECURITY_DENIED,NON_RETRYABLE}`，并在 `detail.failedCount` 中记拒绝条数。

> sync 接口固定 `data.detail = null`，调度器据顶层 retryClass/applied/stale 判定 outcome；full-sync 不引入额外顶层 DTO。

<a id="contract-section-19-7"></a>
### 19.7 业务键与 scopeKey 规范

所有同步任务、`sync_metadata` 和 full-sync 差异校准必须使用同一套规范化 key，禁止各模块自行拼接 `:`、`;` 等自由格式。

通用规则：

- `businessKey` 和 `scopeKey` 均使用 `key=value&key=value` 的有序参数串。
- 参数名使用 camelCase，顺序由本节样例固定；缺省字段不得省略，除非样例未包含该字段。
- 参数值使用 URL percent-encoding；因此 `relationKey=ORG:2001` 必须写为 `relationKey=ORG%3A2001`。
- `RESOURCE_ENTITY` 的 `codeType` 参数值先按 §12.1 归一（null/空白→`default`、去首尾空白）再进入 `businessKey` 拼接与发布指纹（T-PERM-100）——幂等键不感知首尾空白差异，同资源带空白与干净形态为同一键。
- key 字符串不包含 `tenantId`、`sourceService`、`entityKind`，这些维度由表字段或请求 scope 单独承载。
- `sync_metadata.sync_key` 使用 `sourceService|entityKind|businessKey`，仅用于来源内稳定定位，不参与对外 API 契约。
- 关系库中必须同时保存 key 原文和 SHA-256 lowercase hex。原文用于排查，唯一约束与高频查询使用 hash 字段，避免长外部 ID 导致索引超长。

`businessKey` 固定格式：

| entityKind | businessKey |
| ---------- | ----------- |
| `ABSTRACT_USER` | `subjectTypeCode={subjectTypeCode}&subjectExternalId={subjectExternalId}` |
| `ABSTRACT_ROLE` | `roleTypeCode={roleTypeCode}&roleExternalId={roleExternalId}` |
| `RESOURCE_ENTITY` | `resourceTypeCode={resourceTypeCode}&resourceCode={resourceCode}&codeType={codeType}` |
| `USER_ROLE` | `subjectTypeCode={subjectTypeCode}&subjectExternalId={subjectExternalId}&roleTypeCode={roleTypeCode}&roleExternalId={roleExternalId}&relationKey={relationKey}` |

`scopeKey` 固定格式：

| full-sync 接口 | scopeKey |
| -------------- | -------- |
| `abstract-user/full-sync` | `subjectTypeCode={subjectTypeCode}` |
| `abstract-role/full-sync` | `roleTypeCode={roleTypeCode}&treeRootExternalId={treeRootExternalId}` |
| `resource-entity/full-sync` | `resourceTypeCode={resourceTypeCode}` |
| `user-role/full-sync` | `sourceType={sourceType}&roleTypeCode={roleTypeCode}&treeRootExternalId={treeRootExternalId}` |

`targetStatus` 固定映射：

| entityKind | operation | targetStatus |
| ---------- | --------- | ------------ |
| `ABSTRACT_USER` / `ABSTRACT_ROLE` / `RESOURCE_ENTITY` | `UPSERT` | `ACTIVE` |
| `ABSTRACT_USER` / `ABSTRACT_ROLE` / `RESOURCE_ENTITY` | `DISABLE` | `DISABLED` |
| `ABSTRACT_USER` / `ABSTRACT_ROLE` / `RESOURCE_ENTITY` | `DELETE` | `DELETED` |
| `USER_ROLE` | `BIND` | `ACTIVE` |
| `USER_ROLE` | `UNBIND` | `UNBOUND` |

<a id="contract-section-19-8"></a>
### 19.8 服务接口全量同步

接口登记统一使用 `POST /api/access/service-config/sync-v2`，请求和身份规则见 §25.1。旧 `/sync` 与其 DTO 已删除，不保留兼容通道。

同步仍按服务维护 API 登记资源及映射，`ownerServiceCode=serviceCode`、`maintainSource=SERVICE_SYNC`；API 类型由平台内部维护，管理面直接修改资源实体仍拒绝 20055。FULL 仅回收该服务自己维护且本次缺失的事实，不接管其他来源映射；回收的孤立资源经统一资源删除入口级联，其授权行、关系行与依赖收缩随行生效（§12.1 资源删除级联）。同步只发布接口元数据和业务操作要求，不生成 API 授权。

<a id="contract-section-19-9"></a>
### 19.9 同步类型白名单配置（service-config/save 的 extra.syncTypes）

外部 sync/full-sync 只能写入本服务声明的类型命名空间（服务-类型白名单，fail-closed）。白名单存放于 `service-config/save` 的 `extra` 字段：

```json
{
  "syncTypes": {
    "subjectTypeCodes": ["EMP"],
    "roleTypeCodes": ["TEAM_ROLE"],
    "sourceTypes": ["HR_MEMBER"]
  }
}
```

语义（与 `SyncTypeGuard` 实现一致）：

- **三个分类均可选**；某分类缺失或为空数组 = 该分类无任何权限（对应链路同步全部 `SECURITY_DENIED`）。
- **资源维度已退役（T-PERM-052，2026-09-05 定案；T-ACCESS-169 切结构化列）**：原 `resourceTypeCodes` 字段删除——resource-entity 同步通道改由**类型级所有权声明**判定（`type_definition` 结构化列 `managed_mode=SYNC` + `sync_source_service`，见 §13.1/§19.1），服务侧不再声明资源类型；保存含 `resourceTypeCodes` 字段直接拒绝（防旧结构配置误导）。
- **三条链路的最小映射**：主体同步校验 `subjectTypeCode`；角色同步校验 `roleTypeCode`；用户角色同步校验写入事实使用的 `subjectTypeCode` + `roleTypeCode` + `sourceType`（`relationKey` 角色类型为引用，不要求声明）；资源同步走类型级所有权门禁（不经本白名单）。
- **预置类型（T-PERM-124）**：`abstract-role` 同步只接受自定义 `role_type`，声明 `BASIC_ROLE`、`PERSONAL` 不生效（入口 `ROLE_TYPE_MISMATCH(20022)`，先于白名单判定）；成员关系同步声明 `BASIC_ROLE` 后可绑定，声明 `PERSONAL` 不生效。见 §10.6。
- **服务状态**：`status != 1`（禁用）/未注册/已软删时该服务全部 sync/full-sync 拒绝——subject/role/user_role 三通道由本白名单校验，resource-entity 通道由类型所有权门禁校验（来源服务注册+启用，§19.1；评审批次补强后两轨语义一致）。
- **校验顺序**：使用经过认证的服务身份（凭证行派生的 serviceCode）查询配置，不信任请求体；未通过统一返回 `SECURITY_DENIED`（`SERVICE_TYPE_NOT_ALLOWED`），内部日志记录真实原因，不向调用方返回白名单明细。
- **保留键纵深**：即使白名单错误声明 `LOCAL_USER`/`ORG`/`POSITION`/`SYS_USER_ORG` 等 AccessMesh 保留键，入口仍以 20045 拒绝。
- **结构校验**：`service-config/save` 保存时校验 `syncTypes` 必须为对象、内部仅允许 subjectTypeCodes/roleTypeCodes/sourceTypes 三个字段（未知字段拒绝，含已退役的 `resourceTypeCodes`）、各分类（如存在）必须为非空白字符串数组；结构非法保存失败（20044）。缺失配置在运行时按无权限处理（fail-closed），不视为允许全部。
- **管理台维护入口（T-FE-087，前端行为，保存规则不变）**：服务表单以「可同步的类型」三个输入项维护 `syncTypes`，结构合法的值不出现在「扩展属性」文本框，文本框里出现结构合法的 `syncTypes` 时提交前拦截；输入项的值与其他扩展键在提交时合并回 `extra`。
- **上线准备（fail-closed 发布顺序）**：先为各同步服务通过 `service-config/save` 补齐 `syncTypes` 声明（并确认 `status=1`），再部署严格校验代码；未声明类型的存量服务在严格校验上线后同步全部拒绝，属预期行为。

<a id="contract-section-19-10"></a>
### 19.10 独立依赖 manifest（071 已交付）

> HTTP 入口、声明编译与发布状态事务已实现并经真实凭证验证；资源/定义变更 dirty 联动已实现（旧库保全迁移已按自动授权设计 §10.1 退出支持）；可选 SDK 已提供独立发布与显式资源前置；071 已于 2026-09-21 收口交付，072 角色物化已同日落地（AUTO_DEP 行同事务 diff 落库并随资源/声明/操作/角色生命周期收缩）。

`POST /api/access/integration/permission-manifest/full-sync`，仅服务身份入口，按 070 精确 M2M 白名单；tenant 与 service 从已认证上下文取得，不接受 body 中的 serviceCode。来源服务须注册、启用；资源/操作存在性及类型所有权由服务端校验。

```json
{
  "schemaVersion": 1,
  "publicationGeneration": "42",
  "revision": "release-42",
  "dependencies": [
    {
      "declarationKey": "monthly-template",
      "source": {"resourceTypeCode": "REPORT", "resourceCode": "sales-monthly", "codeType": "default"},
      "sourceOperationCodes": ["VIEW"],
      "requires": [
        {
          "target": {"resourceTypeCode": "REPORT", "resourceCode": "sales-template", "codeType": "default"},
          "operationCodes": ["VIEW"]
        }
      ],
      "description": "月报查看依赖模板查看"
    }
  ]
}
```

schemaVersion 必须为整数 1；publicationGeneration 为 §19.2.1 同款正整数字符串，与资源发布代次独立。revision 必填非空、最长 128 字符，仅标识来源版本，不能替代排序。dependencies 必填非 null，空数组表示该服务完整空声明；declarationKey 必填、最长 128 字符，在请求中唯一且跨发布稳定。source/target 复用 ResourceKey；类型/操作码按现役严格大写规则，codeType 缺省 default、去首尾空白（§12.1 同源归一，T-PERM-100 外评收口——目标去重、声明身份与双指纹均按归一后资源键计算，带空白与干净形态为同一声明）、宽度与资源契约一致。sourceOperationCodes 缺失/null/空数组统一为任意操作；非空必须恰有一个非空操作码。requires 必填非空，同一声明内 target 业务键唯一；operationCodes 必填非空、排序去重。description 可空、最长 512 字符。

形状错误、重复 declarationKey/target、非法 schemaVersion 或代次在声明写入前整请求拒绝。有效请求按 declarationKey + target 业务键展开为编译项，同一组可有 RESOLVED 与 REJECTED 目标，拒绝项保留诊断且不产生边；source 不合法时该组全部目标拒绝。声明存储的逻辑唯一键是 tenant + 服务身份 + declarationKey + target 业务键；新 FULL 删除本服务缺失项，不能通过清空其他来源的编译贡献达成替换。声明落库为 `source_operation_id`（null=任意操作触发）+ `required_operation_ids`（操作 ID 数组，`compile_status='RESOLVED'` 时非空）；编译图 `resource_dependency` 按每个目标操作展开独立边行（`source_operation_id` 可空 + `required_operation_id`），同资源对多目标操作不冲突；两表均纳入 §12.1 操作删除全引用守卫（T-ACCESS-172）。

返回现有 `R<SyncResultResp>` 与 FullSyncDetail。itemResults 的 businessKey 采用 SyncKeyCodecUtil 规范：`declarationKey=...&targetResourceTypeCode=...&targetResourceCode=...&targetCodeType=...`，各值 percent-encoded；统计按展开后的目标项计，deactivatedCount 为缺失而删除的声明目标项数量。item applied 表示该声明成功 RESOLVED，REJECTED 返回依赖缺失/非重试分类和具体原因（RESOURCE_MISSING / TYPE_MISSING / OPERATION_INVALID / CROSS_OWNER / SELF_DEPENDENCY / CYCLE）；同语义 hash 重发的 unchanged 项返回 `applied=false / stale=true / reason=MANIFEST_UNCHANGED`（该批图已确认的幂等语义，与资源侧 PUBLICATION_UNCHANGED 同族，可继续不重试）。上层部分失败仍为 FULL_SYNC_PARTIAL_FAILURE，不能只看 HTTP 200。旧代次与同代次请求冲突沿 §19.2.1。

同代次比较完整规范化请求 hash（含 revision、description，排除代次）；语义 hash 仅基于 declarationKey、source/触发操作与目标/操作集合，不含 description/revision。语义 hash 可用于避免重复编译，完整 hash 用于不可变重试，二者不可互相代替。较新代次同图仍保存 revision/description；原代次原请求仅在该代次仍是当前已接受代次（未被更新发布覆盖）时可重判 PARTIAL/dirty——已被更晚成功代次覆盖后旧代次重放按 §19.2.1 拒旧，不再触发重判。环路检查以本次替换后保留的图为基础，先保留未变化的已解析贡献，再按声明完整规范键顺序尝试变化项，后到成环项 REJECTED。

<a id="contract-section-19-10-1"></a>
#### 19.10.1 可选 registration SDK

注册 publisher 优先复用宿主 `ObjectMapper`，无宿主对象时仅创建局部默认对象，不注册全局 mapper、不要求引入 Web 或 Jackson 自动配置模块；两种路径都保持清单未知字段及尾随内容的严格拒绝（T-API-014）。

`perm-registration-spring-boot-starter` 默认不装配，配置 `perm.registration.enabled=true` 后提供 PermissionRegistrationPublisher。复用 `perm.credential-id/credential-secret` 与显式 true/false 的 `perm.allow-insecure`，不另建密钥；默认单租户静态发布另用 `perm.tenant-id`、`perm.service-code`。多租户逐调用传 RegistrationTarget，自带完整凭证，既有拦截器不覆盖它。

- `capture(generation, revision, PermissionManifestProvider)` 只读取一次依赖并固定输入；generation 来自来源提交顺序。`publish(target, snapshot)` 独立发送 manifest；重试传原 snapshot，不重读 Provider。
- `prepareAndPublish(target, snapshot, ResourcePreparation)` 复用调用方显式资源输入/同步程序。前置任一业务失败、部分失败或 PUBLICATION_GENERATION_STALE 停止清单发布并保留诊断；同键同代次同内容的 PUBLICATION_UNCHANGED 可继续。资源成功、依赖失败不回滚资源；两步不是分布式事务。
- 本地校验形状、重复键、重复目标、自依赖与清单内环；资源/操作存在、所有权与联合图仍由平台终验。HTTP/信封错误抛错；正常 SyncResultResp 返回完整业务结果，不能只看 HTTP 200。
- 静态启动发布仅在设置 `perm.registration.manifest-location` 时执行；JSON 与请求 DTO 同构且自身绑定代次。全流严格解析，缺文件、坏 JSON/尾随内容、缺字段或发布未完整成功均失败，不将异常当空清单。无文件位置时不在启动时发送。
- TenantRegistrationProvider 返回逐租户的目标与完整清单，先 capture 再逐项发布；SDK 不持共享可变租户状态。无后台重试、队列或平台生成代次。

[example-service 示例](../../example-service/examples/permission-manifest.md)提供静态文件与动态调用说明；可选 profile 为 permission-manifest，默认不发布且不改变 Gateway 鉴权。

<a id="contract-section-19-11"></a>
### 19.11 同步已应用状态（/api/access/sync-status/list）

面向管理用户的 POST 查询，门禁 DEPENDENCY:VIEW 类型级；不在 M2M 凭证白名单。请求 SyncStatusListReq：sourceService 可选精确过滤（空白归缺省），pageNum/pageSize 缺省 1/20，上限 200。响应 R<PageResp<SyncStatusResp>>。

每行按 entityKind/sourceService/scopeKey 聚合：trackedItems 为当前有效元数据记录数（不是活跃资源总数）；maxGeneration/lastFullGeneration 为十进制字符串，可空；lastFullStatus 为资源发布的最近 FULL 记录状态 SUCCESS/PARTIAL，可空；updatedAt 为记录最近更新时间（UTC）。资源发布状态与元数据范围作完整连接，因此空资源 FULL 即使没有对象元数据也可见。列表与计数均先按租户过滤，无跨租户聚合。

它不表示最近一次尝试成败。异常、拒绝、回滚不更新该读模型；空的非资源 FULL 也可能没有范围记录。租户侧操作日志已随 T-ACCESS-164 移除，同步失败不再有可按 requestId 检索的审计记录，调用方应保留调用响应（含 requestId）。界面不显示“最近失败=无”。

<a id="contract-section-20"></a>
## 20. 错误码与错误原因
<a id="contract-section-20-1"></a>
### 20.1 数值错误码分段与来源
| 子段 | 含义 |
|------|------|
| 10001-10099 | 用户相关错误 |
| 10101-10199 | 组织相关错误（10111 已随端点删除退役，码值不复用） |
| 10201-10299 | 菜单相关错误（10202 已退役，码值不复用） |
| 10301-10399 | 字典相关错误（已随 T-ACCESS-165 退役，码值不复用；当前无在用码） |
| 10401-10499 | 通知相关错误（已随 T-ACCESS-165 退役，码值不复用；当前无在用码） |
| 10501-10599 | 文件相关错误（已随 T-ACCESS-165 退役，码值不复用；当前无在用码） |
| 10601-10699 | 定时任务相关错误（已随 T-ACCESS-164/165 退役，码值不复用；当前无在用码） |
| 10701-10799 | 系统配置相关错误（10701/10702 已随入口删除退役，码值不复用） |
| 10801-10899 | OAuth2 客户端相关错误 |
| 10901-10999 | 认证/外部服务相关错误 |
| 11001-11099 | 组织树配置相关错误 |
| 11101-11199 | 平台运营与租户生命周期错误；11114 事务锁等待超时（跨管理面/权限面通用的并发拒绝） |
| 11201-11299 | 审计日志交付相关错误（11201 已随 T-ACCESS-164 退役，码值不复用；当前无在用码） |
| 20001-29999 | 权限域（角色/授权/资源/类型/条件/域/同步投影等）错误；20070-20079 操作准入协议 OPERATION_ADMISSION（契约总册 §25，T-ACCESS-056） |

分段与单册 `AccessErrorCode` 类注释权威一致（T-ACCESS-038 合一后唯一权威；2026-10-06 逐任务评审修正旧表与枚举错位——本节是 §20.3 数值索引 57/140 行的分段落点，旧表虚构子段已删）。历史退役码以 ErrorCodeContractTest 退役登记为准。

具体码值由单册 `AccessErrorCode` 落地（T-ACCESS-038 合一，原两域枚举已删）; 90001-99999 段 (参数校验/系统异常) 由 `common` 模块统一定义.

<a id="contract-section-20-2"></a>
### 20.2 perm 家族错误原因建议（reason 词表）

> 权威词表与精确语义见 [§18.2](#contract-section-18-2)（拒绝解释）；本表为接入方日志分类/告警分组建议速查，新增 reason 以权威面为准（2026-10-06 拍板补表头注，防两表再脱档）。

| reason                  | 说明                                     |
| ----------------------- | ---------------------------------------- |
| `USER_NOT_FOUND`        | 主体不存在                               |
| `USER_DISABLED`         | 主体停用                                 |
| `ROLE_DISABLED`         | 命中角色停用                             |
| `RESOURCE_DISABLED`     | 资源停用                                 |
| `SERVICE_DISABLED`      | 服务停用                                 |
| `NO_ROLE`               | 无有效角色                               |
| `NO_PERMISSION`         | 无授权                                   |
| `DEPENDENT_NOT_IN_PARENT_CONTEXT` | 子权限判定缺少父资源上下文（权威语义见 §18.2；不传父上下文时子权限行一律不参与判定） |
| `NO_CANDIDATE`          | 准入无覆盖候选（OPERATION_ADMISSION，§25.6；与 DECISION 的 NO_PERMISSION 区分——准入是候选资格判定非实例判定） |
| `CONDITION_NOT_MET`     | 条件不满足                               |
| `PERMISSION_CONFLICT`   | 权限互斥导致拒绝（T-PERM-107 自 `CONDITION_NOT_MET_OR_CONFLICT` 拆分，权威语义见 §18.2；2026-10-06 逐任务评审补录） |
| `CONFLICT_DETECTED`     | 权限互斥导致失效                         |
| `API_NOT_REGISTERED`    | 接口未注册                               |
| `OBJECT_KEY_NOT_FOUND`  | 标准业务键无法定位对象                   |
| `OBJECT_KEY_DUPLICATED` | 标准业务键命中多个对象，需修正数据唯一性 |

<a id="error-code-index"></a>
<a id="contract-section-20-3"></a>
### 20.3 数值错误码索引

按所有当前公开业务错误枚举码定义建立索引；章节链接指向正文已有说明。尚未成册的族只导航到分段说明和源码枚举，不新增接口形状承诺。HTTP 状态与业务码的关系见 §2.6 和接入指南失败形态表。代码定义、索引项与章节锚点由 ErrorCodeIndexTest 对账。

<!-- error-code-index:start -->
| 码 | 符号 | 现有章节 | 定义 |
|---|---|---|---|
| `10001` | ADMIN_USER_NOT_FOUND | [§2.6](#contract-section-2-6)、[§7.1](#contract-section-7-1)、[§10.4](#contract-section-10-4)、[§18.2](#contract-section-18-2)、[§18.5](#contract-section-18-5)、[§18.6](#contract-section-18-6)、[§19.4](#contract-section-19-4)、[§21.2](#contract-section-21-2)、[§22.2](#contract-section-22-2)、[§25.2](#contract-section-25-2) | [源码](../../access-service/src/main/java/cn/ac/fage/accessmesh/access/infrastructure/enums/AccessErrorCode.java) |
| `10002` | ADMIN_USER_ALREADY_EXISTS | [§20.1](#contract-section-20-1) | [源码](../../access-service/src/main/java/cn/ac/fage/accessmesh/access/infrastructure/enums/AccessErrorCode.java) |
| `10003` | USER_DISABLED | [§20.1](#contract-section-20-1) | [源码](../../access-service/src/main/java/cn/ac/fage/accessmesh/access/infrastructure/enums/AccessErrorCode.java) |
| `10004` | USER_LOCKED | [§20.1](#contract-section-20-1) | [源码](../../access-service/src/main/java/cn/ac/fage/accessmesh/access/infrastructure/enums/AccessErrorCode.java) |
| `10005` | PASSWORD_INCORRECT | [§6](#contract-section-6) | [源码](../../access-service/src/main/java/cn/ac/fage/accessmesh/access/infrastructure/enums/AccessErrorCode.java) |
| `10006` | PHONE_ALREADY_EXISTS | [§20.1](#contract-section-20-1) | [源码](../../access-service/src/main/java/cn/ac/fage/accessmesh/access/infrastructure/enums/AccessErrorCode.java) |
| `10007` | CANNOT_DELETE_SELF | [§20.1](#contract-section-20-1) | [源码](../../access-service/src/main/java/cn/ac/fage/accessmesh/access/infrastructure/enums/AccessErrorCode.java) |
| `10008` | ADMIN_INVALID_PARAM | [§2.5](#contract-section-2-5)、[§8.1](#contract-section-8-1) | [源码](../../access-service/src/main/java/cn/ac/fage/accessmesh/access/infrastructure/enums/AccessErrorCode.java) |
| `10009` | CANNOT_DISABLE_SELF | [§20.1](#contract-section-20-1) | [源码](../../access-service/src/main/java/cn/ac/fage/accessmesh/access/infrastructure/enums/AccessErrorCode.java) |
| `10014` | TENANT_LAST_ADMIN | [§10.4](#contract-section-10-4) | [源码](../../access-service/src/main/java/cn/ac/fage/accessmesh/access/infrastructure/enums/AccessErrorCode.java) |
| `10015` | PASSWORD_RESET_IN_PROGRESS | [重置并发边界](#password-reset-concurrency) | [源码](../../access-service/src/main/java/cn/ac/fage/accessmesh/access/infrastructure/enums/AccessErrorCode.java) |
| `10010` | PASSWORD_TOO_WEAK | [§7.7](#contract-section-7-7) | [源码](../../access-service/src/main/java/cn/ac/fage/accessmesh/access/infrastructure/enums/AccessErrorCode.java) |
| `10101` | ORG_NOT_FOUND | [§4](#contract-section-4)、[§7.2](#contract-section-7-2) | [源码](../../access-service/src/main/java/cn/ac/fage/accessmesh/access/infrastructure/enums/AccessErrorCode.java) |
| `10102` | ORG_CODE_EXISTS | [§20.1](#contract-section-20-1) | [源码](../../access-service/src/main/java/cn/ac/fage/accessmesh/access/infrastructure/enums/AccessErrorCode.java) |
| `10103` | ORG_HAS_CHILDREN | [§20.1](#contract-section-20-1) | [源码](../../access-service/src/main/java/cn/ac/fage/accessmesh/access/infrastructure/enums/AccessErrorCode.java) |
| `10104` | ORG_LEVEL_EXCEEDED | [§20.1](#contract-section-20-1) | [源码](../../access-service/src/main/java/cn/ac/fage/accessmesh/access/infrastructure/enums/AccessErrorCode.java) |
| `10105` | ORG_CROSS_TREE_MOVE | [§20.1](#contract-section-20-1) | [源码](../../access-service/src/main/java/cn/ac/fage/accessmesh/access/infrastructure/enums/AccessErrorCode.java) |
| `10106` | ORG_SINGLE_ASSOC_VIOLATION | [§20.1](#contract-section-20-1) | [源码](../../access-service/src/main/java/cn/ac/fage/accessmesh/access/infrastructure/enums/AccessErrorCode.java) |
| `10107` | ORG_TYPE_REQUIRED | [§20.1](#contract-section-20-1) | [源码](../../access-service/src/main/java/cn/ac/fage/accessmesh/access/infrastructure/enums/AccessErrorCode.java) |
| `10108` | ORG_PARENT_CYCLE | [§20.1](#contract-section-20-1) | [源码](../../access-service/src/main/java/cn/ac/fage/accessmesh/access/infrastructure/enums/AccessErrorCode.java) |
| `10109` | ORG_MOVE_TOP_LEVEL_FORBIDDEN | [§20.1](#contract-section-20-1) | [源码](../../access-service/src/main/java/cn/ac/fage/accessmesh/access/infrastructure/enums/AccessErrorCode.java) |
| `10110` | ORG_POSITION_TOPOLOGY_INVALID | [§20.1](#contract-section-20-1) | [源码](../../access-service/src/main/java/cn/ac/fage/accessmesh/access/infrastructure/enums/AccessErrorCode.java) |
| `10201` | MENU_NOT_FOUND | [§9.2](#contract-section-9-2)、[§9.3](#contract-section-9-3)、[§9.4](#contract-section-9-4)、[§9.5](#contract-section-9-5)、[§9.6](#contract-section-9-6) | [源码](../../access-service/src/main/java/cn/ac/fage/accessmesh/access/infrastructure/enums/AccessErrorCode.java) |
| `10203` | MENU_DEPTH_EXCEEDED | [§9.2](#contract-section-9-2)、[§9.3](#contract-section-9-3) | [源码](../../access-service/src/main/java/cn/ac/fage/accessmesh/access/infrastructure/enums/AccessErrorCode.java) |
| `10204` | MENU_HAS_CHILDREN | [§9.4](#contract-section-9-4)、[§9.6](#contract-section-9-6) | [源码](../../access-service/src/main/java/cn/ac/fage/accessmesh/access/infrastructure/enums/AccessErrorCode.java) |
| `10205` | MENU_PATH_EXISTS | [§9.2](#contract-section-9-2)、[§9.3](#contract-section-9-3)、[§9.6](#contract-section-9-6) | [源码](../../access-service/src/main/java/cn/ac/fage/accessmesh/access/infrastructure/enums/AccessErrorCode.java) |
| `10206` | MENU_RESOURCE_EXISTS | [§9.2](#contract-section-9-2)、[§9.3](#contract-section-9-3)、[§9.6](#contract-section-9-6) | [源码](../../access-service/src/main/java/cn/ac/fage/accessmesh/access/infrastructure/enums/AccessErrorCode.java) |
| `10207` | MENU_PARENT_INVALID | [§9.2](#contract-section-9-2)、[§9.3](#contract-section-9-3)、[§9.6](#contract-section-9-6) | [源码](../../access-service/src/main/java/cn/ac/fage/accessmesh/access/infrastructure/enums/AccessErrorCode.java) |
| `10801` | CLIENT_ID_EXISTS | [§20.1](#contract-section-20-1) | [源码](../../access-service/src/main/java/cn/ac/fage/accessmesh/access/infrastructure/enums/AccessErrorCode.java) |
| `10802` | CLIENT_NOT_FOUND | [§20.1](#contract-section-20-1) | [源码](../../access-service/src/main/java/cn/ac/fage/accessmesh/access/infrastructure/enums/AccessErrorCode.java) |
| `10900` | EXTERNAL_SERVICE_ERROR | [§20.1](#contract-section-20-1) | [源码](../../access-service/src/main/java/cn/ac/fage/accessmesh/access/infrastructure/enums/AccessErrorCode.java) |
| `10901` | CAPTCHA_INCORRECT | [§20.1](#contract-section-20-1) | [源码](../../access-service/src/main/java/cn/ac/fage/accessmesh/access/infrastructure/enums/AccessErrorCode.java) |
| `10903` | OAUTH2_CLIENT_INVALID | [§20.1](#contract-section-20-1) | [源码](../../access-service/src/main/java/cn/ac/fage/accessmesh/access/infrastructure/enums/AccessErrorCode.java) |
| `10904` | OAUTH2_REDIRECT_MISMATCH | [§20.1](#contract-section-20-1) | [源码](../../access-service/src/main/java/cn/ac/fage/accessmesh/access/infrastructure/enums/AccessErrorCode.java) |
| `10905` | OAUTH2_CODE_INVALID | [§20.1](#contract-section-20-1) | [源码](../../access-service/src/main/java/cn/ac/fage/accessmesh/access/infrastructure/enums/AccessErrorCode.java) |
| `10906` | OAUTH2_GRANT_TYPE_NOT_SUPPORTED | [§20.1](#contract-section-20-1) | [源码](../../access-service/src/main/java/cn/ac/fage/accessmesh/access/infrastructure/enums/AccessErrorCode.java) |
| `10907` | OAUTH2_CODE_VERIFIER_MISMATCH | [§20.1](#contract-section-20-1) | [源码](../../access-service/src/main/java/cn/ac/fage/accessmesh/access/infrastructure/enums/AccessErrorCode.java) |
| `10908` | OAUTH2_TOKEN_INVALID | [§20.1](#contract-section-20-1) | [源码](../../access-service/src/main/java/cn/ac/fage/accessmesh/access/infrastructure/enums/AccessErrorCode.java) |
| `10909` | OAUTH2_SCOPE_INVALID | [§20.1](#contract-section-20-1) | [源码](../../access-service/src/main/java/cn/ac/fage/accessmesh/access/infrastructure/enums/AccessErrorCode.java) |
| `10910` | OAUTH2_MISSING_CLIENT | [§20.1](#contract-section-20-1) | [源码](../../access-service/src/main/java/cn/ac/fage/accessmesh/access/infrastructure/enums/AccessErrorCode.java) |
| `10911` | OAUTH2_RESPONSE_TYPE_INVALID | [§20.1](#contract-section-20-1) | [源码](../../access-service/src/main/java/cn/ac/fage/accessmesh/access/infrastructure/enums/AccessErrorCode.java) |
| `10912` | AUTH_RATE_LIMITED | [§6](#contract-section-6)、[§6.4](#contract-section-6-4)、[§6.5](#contract-section-6-5)、[§16.2](#contract-section-16-2)、[§26](#contract-section-26) | [源码](../../access-service/src/main/java/cn/ac/fage/accessmesh/access/infrastructure/enums/AccessErrorCode.java) |
| `11001` | ORG_TREE_CONFIG_NOT_FOUND | [§8.1](#contract-section-8-1) | [源码](../../access-service/src/main/java/cn/ac/fage/accessmesh/access/infrastructure/enums/AccessErrorCode.java) |
| `11002` | ORG_TREE_ROOT_NOT_RESOLVED | [§8.1](#contract-section-8-1) | [源码](../../access-service/src/main/java/cn/ac/fage/accessmesh/access/infrastructure/enums/AccessErrorCode.java) |
| `11003` | ORG_TREE_ROOT_OVERLAP | [§20.1](#contract-section-20-1) | [源码](../../access-service/src/main/java/cn/ac/fage/accessmesh/access/infrastructure/enums/AccessErrorCode.java) |
| `11011` | ORG_NOT_IN_DEFAULT_TREE | [§20.1](#contract-section-20-1) | [源码](../../access-service/src/main/java/cn/ac/fage/accessmesh/access/infrastructure/enums/AccessErrorCode.java) |
| `11012` | USER_NOT_IN_DEFAULT_TREE_SCOPE | [§20.1](#contract-section-20-1) | [源码](../../access-service/src/main/java/cn/ac/fage/accessmesh/access/infrastructure/enums/AccessErrorCode.java) |
| `11013` | USER_LOSE_DEFAULT_TREE_HOME | [§8.6](#contract-section-8-6)、[§8.9](#contract-section-8-9) | [源码](../../access-service/src/main/java/cn/ac/fage/accessmesh/access/infrastructure/enums/AccessErrorCode.java) |
| `11014` | PRIMARY_MUST_BE_IN_DEFAULT_TREE | [§20.1](#contract-section-20-1) | [源码](../../access-service/src/main/java/cn/ac/fage/accessmesh/access/infrastructure/enums/AccessErrorCode.java) |
| `11015` | USER_ORG_RELATION_NOT_FOUND | [§20.1](#contract-section-20-1) | [源码](../../access-service/src/main/java/cn/ac/fage/accessmesh/access/infrastructure/enums/AccessErrorCode.java) |
| `11016` | USER_NOT_IN_OPERATOR_VISIBLE_SCOPE | [§20.1](#contract-section-20-1) | [源码](../../access-service/src/main/java/cn/ac/fage/accessmesh/access/infrastructure/enums/AccessErrorCode.java) |
| `11017` | ORG_DEFAULT_ROOT_DELETE_FORBIDDEN | [§8.6](#contract-section-8-6) | [源码](../../access-service/src/main/java/cn/ac/fage/accessmesh/access/infrastructure/enums/AccessErrorCode.java) |
| `11018` | ORG_TREE_CONFIG_DEFAULT_PROTECTED | [§8.10](#contract-section-8-10) | [源码](../../access-service/src/main/java/cn/ac/fage/accessmesh/access/infrastructure/enums/AccessErrorCode.java) |
| `11019` | ORG_TREE_MEMBERS_EXIST | [§8.10](#contract-section-8-10) | [源码](../../access-service/src/main/java/cn/ac/fage/accessmesh/access/infrastructure/enums/AccessErrorCode.java) |
| `20001` | ROLE_NOT_FOUND | [§2.2](#contract-section-2-2)、[§11.4](#contract-section-11-4)、[§11.5](#contract-section-11-5)、[§12.1](#contract-section-12-1)、[§12.3.1](#contract-section-12-3-1)、[§13.1](#contract-section-13-1)、[§22.1](#contract-section-22-1) | [源码](../../access-service/src/main/java/cn/ac/fage/accessmesh/access/infrastructure/enums/AccessErrorCode.java) |
| `20002` | GRANT_REQUEST_EMPTY | [§20.1](#contract-section-20-1) | [源码](../../access-service/src/main/java/cn/ac/fage/accessmesh/access/infrastructure/enums/AccessErrorCode.java) |
| `20003` | ROLE_DISABLED | [§11.4](#contract-section-11-4)、[§12.1](#contract-section-12-1)、[§13.1](#contract-section-13-1) | [源码](../../access-service/src/main/java/cn/ac/fage/accessmesh/access/infrastructure/enums/AccessErrorCode.java) |
| `20004` | RESOURCE_NOT_FOUND | [§11.4](#contract-section-11-4)、[§12.1](#contract-section-12-1)、[§12.3.1](#contract-section-12-3-1) | [源码](../../access-service/src/main/java/cn/ac/fage/accessmesh/access/infrastructure/enums/AccessErrorCode.java) |
| `20005` | OPERATION_NOT_FOUND | [§2.5](#contract-section-2-5)、[§11.4](#contract-section-11-4)、[§12.1](#contract-section-12-1)、[§12.3.1](#contract-section-12-3-1) | [源码](../../access-service/src/main/java/cn/ac/fage/accessmesh/access/infrastructure/enums/AccessErrorCode.java) |
| `20006` | CONDITION_NOT_FOUND | [§11.4](#contract-section-11-4)、[§12.3.1](#contract-section-12-3-1)、[§15.1](#contract-section-15-1) | [源码](../../access-service/src/main/java/cn/ac/fage/accessmesh/access/infrastructure/enums/AccessErrorCode.java) |
| `20007` | RESOURCE_TYPE_NOT_FOUND | [§11.4](#contract-section-11-4)、[§11.5](#contract-section-11-5)、[§12.3.1](#contract-section-12-3-1)、[§22.1](#contract-section-22-1) | [源码](../../access-service/src/main/java/cn/ac/fage/accessmesh/access/infrastructure/enums/AccessErrorCode.java) |
| `20009` | PARENT_PERMISSION_NOT_FOUND | [§11.4](#contract-section-11-4) | [源码](../../access-service/src/main/java/cn/ac/fage/accessmesh/access/infrastructure/enums/AccessErrorCode.java) |
| `20010` | PARENT_PERMISSION_NOT_TOP_LEVEL | [§11.4](#contract-section-11-4) | [源码](../../access-service/src/main/java/cn/ac/fage/accessmesh/access/infrastructure/enums/AccessErrorCode.java) |
| `20011` | SUB_PERMISSION_RESOURCE_TYPE_NOT_ALLOWED | [§11.3](#contract-section-11-3)、[§11.4](#contract-section-11-4) | [源码](../../access-service/src/main/java/cn/ac/fage/accessmesh/access/infrastructure/enums/AccessErrorCode.java) |
| `20012` | RESOURCE_CODE_REQUIRED | [§11.4](#contract-section-11-4) | [源码](../../access-service/src/main/java/cn/ac/fage/accessmesh/access/infrastructure/enums/AccessErrorCode.java) |
| `20013` | CHILD_PERMISSION_NOT_FOUND | [§11.4](#contract-section-11-4) | [源码](../../access-service/src/main/java/cn/ac/fage/accessmesh/access/infrastructure/enums/AccessErrorCode.java) |
| `20014` | PERMISSION_NOT_CHILD | [§11.4](#contract-section-11-4) | [源码](../../access-service/src/main/java/cn/ac/fage/accessmesh/access/infrastructure/enums/AccessErrorCode.java) |
| `20015` | PERM_USER_NOT_FOUND | [§20.1](#contract-section-20-1) | [源码](../../access-service/src/main/java/cn/ac/fage/accessmesh/access/infrastructure/enums/AccessErrorCode.java) |
| `20016` | PERM_USER_ALREADY_EXISTS | [§20.1](#contract-section-20-1) | [源码](../../access-service/src/main/java/cn/ac/fage/accessmesh/access/infrastructure/enums/AccessErrorCode.java) |
| `20017` | DOMAIN_NOT_FOUND | [§14.1](#contract-section-14-1) | [源码](../../access-service/src/main/java/cn/ac/fage/accessmesh/access/infrastructure/enums/AccessErrorCode.java) |
| `20019` | DEPENDENCY_NOT_FOUND | [§20.1](#contract-section-20-1) | [源码](../../access-service/src/main/java/cn/ac/fage/accessmesh/access/infrastructure/enums/AccessErrorCode.java) |
| `20020` | CONFLICT_RULE_NOT_FOUND | [§15.2](#contract-section-15-2) | [源码](../../access-service/src/main/java/cn/ac/fage/accessmesh/access/infrastructure/enums/AccessErrorCode.java) |
| `20021` | TYPE_CODE_NOT_FOUND | [§20.1](#contract-section-20-1) | [源码](../../access-service/src/main/java/cn/ac/fage/accessmesh/access/infrastructure/enums/AccessErrorCode.java) |
| `20022` | ROLE_TYPE_MISMATCH | [§10.3](#contract-section-10-3)、[§10.4](#contract-section-10-4)、[§10.5](#contract-section-10-5)、[§19.4](#contract-section-19-4)、[§19.9](#contract-section-19-9) | [源码](../../access-service/src/main/java/cn/ac/fage/accessmesh/access/infrastructure/enums/AccessErrorCode.java) |
| `20023` | REQUEST_ITEMS_EMPTY | [§20.1](#contract-section-20-1) | [源码](../../access-service/src/main/java/cn/ac/fage/accessmesh/access/infrastructure/enums/AccessErrorCode.java) |
| `20024` | SYNC_RESOURCE_NOT_FOUND | [§20.1](#contract-section-20-1) | [源码](../../access-service/src/main/java/cn/ac/fage/accessmesh/access/infrastructure/enums/AccessErrorCode.java) |
| `20025` | RESOURCE_STATE_CONFLICT | [§20.1](#contract-section-20-1) | [源码](../../access-service/src/main/java/cn/ac/fage/accessmesh/access/infrastructure/enums/AccessErrorCode.java) |
| `20026` | SYSTEM_INIT_FAILED | [§20.1](#contract-section-20-1) | [源码](../../access-service/src/main/java/cn/ac/fage/accessmesh/access/infrastructure/enums/AccessErrorCode.java) |
| `20027` | VALIDATION_FAILED | [§10.4](#contract-section-10-4) | [源码](../../access-service/src/main/java/cn/ac/fage/accessmesh/access/infrastructure/enums/AccessErrorCode.java) |
| `20028` | TYPE_DEFINITION_NOT_FOUND | [§20.1](#contract-section-20-1) | [源码](../../access-service/src/main/java/cn/ac/fage/accessmesh/access/infrastructure/enums/AccessErrorCode.java) |
| `20029` | USER_ROLE_RELATION_NOT_FOUND | [§20.1](#contract-section-20-1) | [源码](../../access-service/src/main/java/cn/ac/fage/accessmesh/access/infrastructure/enums/AccessErrorCode.java) |
| `20030` | SYNC_TARGET_STATUS_INVALID | [§20.1](#contract-section-20-1) | [源码](../../access-service/src/main/java/cn/ac/fage/accessmesh/access/infrastructure/enums/AccessErrorCode.java) |
| `20031` | CONDITION_RULES_INVALID | [§11.4](#contract-section-11-4)、[§15.1](#contract-section-15-1) | [源码](../../access-service/src/main/java/cn/ac/fage/accessmesh/access/infrastructure/enums/AccessErrorCode.java) |
| `20032` | CONFLICT_RULE_DUPLICATE | [§15.2](#contract-section-15-2) | [源码](../../access-service/src/main/java/cn/ac/fage/accessmesh/access/infrastructure/enums/AccessErrorCode.java) |
| `20033` | DIRECT_PERMISSION_CONFLICT | [§11.4](#contract-section-11-4) | [源码](../../access-service/src/main/java/cn/ac/fage/accessmesh/access/infrastructure/enums/AccessErrorCode.java) |
| `20034` | AUTO_DEP_READONLY | [§11.4](#contract-section-11-4)、[§12.1](#contract-section-12-1) | [源码](../../access-service/src/main/java/cn/ac/fage/accessmesh/access/infrastructure/enums/AccessErrorCode.java) |
| `20036` | PERMISSION_NOT_FOUND | [§11.4](#contract-section-11-4) | [源码](../../access-service/src/main/java/cn/ac/fage/accessmesh/access/infrastructure/enums/AccessErrorCode.java) |
| `20040` | GRANT_CANNOT_DELEGATE | [§11.4](#contract-section-11-4)、[§12.1](#contract-section-12-1)、[§13.1](#contract-section-13-1) | [源码](../../access-service/src/main/java/cn/ac/fage/accessmesh/access/infrastructure/enums/AccessErrorCode.java) |
| `20041` | CONDITIONAL_PERMISSION_CANNOT_DELEGATE | [§11.4](#contract-section-11-4) | [源码](../../access-service/src/main/java/cn/ac/fage/accessmesh/access/infrastructure/enums/AccessErrorCode.java) |
| `20042` | CONDITION_DISABLED | [§11.4](#contract-section-11-4)、[§22.1](#contract-section-22-1) | [源码](../../access-service/src/main/java/cn/ac/fage/accessmesh/access/infrastructure/enums/AccessErrorCode.java) |
| `20043` | SUB_PERMISSION_ATTRIBUTE_NOT_ALLOWED | [§11.3](#contract-section-11-3)、[§11.4](#contract-section-11-4)、[§22.1](#contract-section-22-1) | [源码](../../access-service/src/main/java/cn/ac/fage/accessmesh/access/infrastructure/enums/AccessErrorCode.java) |
| `20044` | PERM_INVALID_PARAM | [§2.3](#contract-section-2-3)、[§2.7](#contract-section-2-7)、[§11.4](#contract-section-11-4)、[§12.1](#contract-section-12-1)、[§12.2](#contract-section-12-2)、[§13.1](#contract-section-13-1)、[§19.9](#contract-section-19-9)、[§24.2](#contract-section-24-2) | [源码](../../access-service/src/main/java/cn/ac/fage/accessmesh/access/infrastructure/enums/AccessErrorCode.java) |
| `20045` | LOCAL_PROJECTION_IMMUTABLE | [§5](#contract-section-5)、[§10.4](#contract-section-10-4)、[§19.1](#contract-section-19-1)、[§19.3](#contract-section-19-3)、[§19.4](#contract-section-19-4)、[§19.9](#contract-section-19-9)、[§21.2](#contract-section-21-2) | [源码](../../access-service/src/main/java/cn/ac/fage/accessmesh/access/infrastructure/enums/AccessErrorCode.java) |
| `20046` | LOCAL_PROJECTION_DEPENDENCY_MISSING | [§20.1](#contract-section-20-1) | [源码](../../access-service/src/main/java/cn/ac/fage/accessmesh/access/infrastructure/enums/AccessErrorCode.java) |
| `20049` | TYPE_DEFINITION_CODE_DUPLICATE | [§13.1](#contract-section-13-1) | [源码](../../access-service/src/main/java/cn/ac/fage/accessmesh/access/infrastructure/enums/AccessErrorCode.java) |
| `20050` | ROLE_PARENT_INVALID | [§10.3](#contract-section-10-3) | [源码](../../access-service/src/main/java/cn/ac/fage/accessmesh/access/infrastructure/enums/AccessErrorCode.java) |
| `20051` | DOMAIN_DELETE_CONFLICT | [§14.1](#contract-section-14-1) | [源码](../../access-service/src/main/java/cn/ac/fage/accessmesh/access/infrastructure/enums/AccessErrorCode.java) |
| `20052` | DOMAIN_CODE_DUPLICATE | [§14.1](#contract-section-14-1) | [源码](../../access-service/src/main/java/cn/ac/fage/accessmesh/access/infrastructure/enums/AccessErrorCode.java) |
| `20053` | RESOURCE_PARENT_INVALID | [§12.1](#contract-section-12-1) | [源码](../../access-service/src/main/java/cn/ac/fage/accessmesh/access/infrastructure/enums/AccessErrorCode.java) |
| `20054` | DEPENDENCY_DUPLICATE | [§20.1](#contract-section-20-1) | [源码](../../access-service/src/main/java/cn/ac/fage/accessmesh/access/infrastructure/enums/AccessErrorCode.java) |
| `20055` | RESOURCE_EXTERNALLY_MAINTAINED | [§5](#contract-section-5)、[§12.1](#contract-section-12-1)、[§13.1](#contract-section-13-1)、[§17.1.6](#contract-section-17-1-6)、[§19.1](#contract-section-19-1)、[§19.8](#contract-section-19-8)、[§21.2](#contract-section-21-2)、[§24.2](#contract-section-24-2) | [源码](../../access-service/src/main/java/cn/ac/fage/accessmesh/access/infrastructure/enums/AccessErrorCode.java) |
| `20056` | TYPE_OWNERSHIP_CHANGE_CONFLICT | [§13.1](#contract-section-13-1)、[§21.2](#contract-section-21-2) | [源码](../../access-service/src/main/java/cn/ac/fage/accessmesh/access/infrastructure/enums/AccessErrorCode.java) |
| `20057` | DOMAIN_GLOBAL_EXISTS | [§14.1](#contract-section-14-1) | [源码](../../access-service/src/main/java/cn/ac/fage/accessmesh/access/infrastructure/enums/AccessErrorCode.java) |
| `20059` | CONDITION_REFERENCED_BY_GRANTS | [§15.1](#contract-section-15-1) | [源码](../../access-service/src/main/java/cn/ac/fage/accessmesh/access/infrastructure/enums/AccessErrorCode.java) |
| `20061` | AUTHORITY_ROOT_READONLY | [§11.4](#contract-section-11-4)、[§12.1](#contract-section-12-1)、[§13.1](#contract-section-13-1) | [源码](../../access-service/src/main/java/cn/ac/fage/accessmesh/access/infrastructure/enums/AccessErrorCode.java) |
| `20062` | ROLE_MUTEX_ASSIGN_CONFLICT | [§10.4](#contract-section-10-4)、[§15.2](#contract-section-15-2)、[§19.4](#contract-section-19-4) | [源码](../../access-service/src/main/java/cn/ac/fage/accessmesh/access/infrastructure/enums/AccessErrorCode.java) |
| `20063` | ROLE_MUTEX_EXISTING_HOLDERS | [§15.2](#contract-section-15-2) | [源码](../../access-service/src/main/java/cn/ac/fage/accessmesh/access/infrastructure/enums/AccessErrorCode.java) |
| `20065` | SERVICE_CREDENTIAL_INVALID | [§24.1](#contract-section-24-1)、[§24.2](#contract-section-24-2) | [源码](../../access-service/src/main/java/cn/ac/fage/accessmesh/access/infrastructure/enums/AccessErrorCode.java) |
| `20066` | SERVICE_CREDENTIAL_EXPIRED | [§24.1](#contract-section-24-1)、[§24.2](#contract-section-24-2) | [源码](../../access-service/src/main/java/cn/ac/fage/accessmesh/access/infrastructure/enums/AccessErrorCode.java) |
| `20067` | SERVICE_CREDENTIAL_DISABLED | [§24.1](#contract-section-24-1)、[§24.2](#contract-section-24-2) | [源码](../../access-service/src/main/java/cn/ac/fage/accessmesh/access/infrastructure/enums/AccessErrorCode.java) |
| `20068` | SERVICE_CREDENTIAL_SERVICE_INACTIVE | [§24.1](#contract-section-24-1)、[§24.2](#contract-section-24-2) | [源码](../../access-service/src/main/java/cn/ac/fage/accessmesh/access/infrastructure/enums/AccessErrorCode.java) |
| `20069` | OPERATION_REFERENCED | [§12.1](#contract-section-12-1) | [源码](../../access-service/src/main/java/cn/ac/fage/accessmesh/access/infrastructure/enums/AccessErrorCode.java) |
| `20070` | ADMISSION_REQUIREMENT_AMBIGUOUS | [§25](#contract-section-25)、[§25.2](#contract-section-25-2)、[§25.4](#contract-section-25-4)、[§25.5](#contract-section-25-5)、[§25.6](#contract-section-25-6) | [源码](../../access-service/src/main/java/cn/ac/fage/accessmesh/access/infrastructure/enums/AccessErrorCode.java) |
| `20071` | ADMISSION_CONFIG_FAULT | [§12.2](#contract-section-12-2)、[§25](#contract-section-25)、[§25.2](#contract-section-25-2)、[§25.4](#contract-section-25-4)、[§25.5](#contract-section-25-5)、[§25.6](#contract-section-25-6) | [源码](../../access-service/src/main/java/cn/ac/fage/accessmesh/access/infrastructure/enums/AccessErrorCode.java) |
| `20072` | USER_ROLE_CONCURRENT_CONFLICT | [§10.4](#contract-section-10-4) | [源码](../../access-service/src/main/java/cn/ac/fage/accessmesh/access/infrastructure/enums/AccessErrorCode.java) |
| `20073` | ROLE_GRANT_ORIGIN_CONFLICT | [§10.3](#contract-section-10-3)、[§13.1](#contract-section-13-1)、[§19.4](#contract-section-19-4) | [源码](../../access-service/src/main/java/cn/ac/fage/accessmesh/access/infrastructure/enums/AccessErrorCode.java) |
| `20074` | BOOTSTRAP_SEED_READONLY | [§11](#contract-section-11) | [源码](../../access-service/src/main/java/cn/ac/fage/accessmesh/access/infrastructure/enums/AccessErrorCode.java) |
| `20075` | BOOTSTRAP_TOMBSTONE_TWIN_READONLY | [§11](#contract-section-11) | [源码](../../access-service/src/main/java/cn/ac/fage/accessmesh/access/infrastructure/enums/AccessErrorCode.java) |
| `20080` | RESOURCE_ASSOCIATION_REQUIRED | [§12.6](#resource-association-contract) | [源码](../../access-service/src/main/java/cn/ac/fage/accessmesh/access/infrastructure/enums/AccessErrorCode.java) |
| `20081` | RESOURCE_ASSOCIATION_CONFLICT | [§12.6](#resource-association-contract) | [源码](../../access-service/src/main/java/cn/ac/fage/accessmesh/access/infrastructure/enums/AccessErrorCode.java) |
| `20082` | GRANT_VERSION_CONFLICT | [§11.4](#contract-section-11-4) | [源码](../../access-service/src/main/java/cn/ac/fage/accessmesh/access/infrastructure/enums/AccessErrorCode.java) |
| `20083` | OPERATION_IMPLICATION_CYCLE | [§12.1](#contract-section-12-1) | [源码](../../access-service/src/main/java/cn/ac/fage/accessmesh/access/infrastructure/enums/AccessErrorCode.java) |
| `20084` | OPERATION_IMPLICATION_DUPLICATE | [§12.1](#contract-section-12-1) | [源码](../../access-service/src/main/java/cn/ac/fage/accessmesh/access/infrastructure/enums/AccessErrorCode.java) |
| `30001` | DEMO_PARAM_INVALID | [§20.1](#contract-section-20-1) | [源码](../../example-service/src/main/java/cn/ac/fage/accessmesh/example/enums/ExampleErrorCode.java) |
| `30002` | DEMO_IDENTITY_HEADER_MISSING | [§20.1](#contract-section-20-1) | [源码](../../example-service/src/main/java/cn/ac/fage/accessmesh/example/enums/ExampleErrorCode.java) |
| `30003` | SIGNATURE_INVALID | [§20.1](#contract-section-20-1) | [源码](../../perm-sdk/perm-client-spring-boot-starter/src/main/java/cn/ac/fage/accessmesh/perm/client/enums/PermClientErrorCode.java) |
| `30004` | PERMISSION_DENIED | [§25.7](#contract-section-25-7) | [源码](../../example-service/src/main/java/cn/ac/fage/accessmesh/example/enums/ExampleErrorCode.java) |
| `30005` | PERM_CHECK_UNAVAILABLE | [§25.7](#contract-section-25-7) | [源码](../../example-service/src/main/java/cn/ac/fage/accessmesh/example/enums/ExampleErrorCode.java) |
| `90001` | VALIDATION_FAILED | [§2.5](#contract-section-2-5)、[§2.6](#contract-section-2-6)、[§2.7](#contract-section-2-7)、[§7.3](#contract-section-7-3)、[§7.4](#contract-section-7-4)、[§7.8](#contract-section-7-8)、[§8.4](#contract-section-8-4)、[§8.5](#contract-section-8-5)、[§9.2](#contract-section-9-2)、[§9.6](#contract-section-9-6)、[§12.1](#contract-section-12-1)、[§12.2](#contract-section-12-2)、[§17.3](#contract-section-17-3)、[§21.2](#contract-section-21-2)、[§24.2](#contract-section-24-2) | [源码](../../common/src/main/java/cn/ac/fage/accessmesh/common/enums/GlobalErrorCode.java) |
| `90002` | BROWSER_SESSION_CHANGED | [§6.5](#contract-section-6-5) | [源码](../../common/src/main/java/cn/ac/fage/accessmesh/common/enums/GlobalErrorCode.java) |
| `99999` | SYSTEM_ERROR | [§2.6](#contract-section-2-6)、[§4](#contract-section-4)、[§8.1](#contract-section-8-1)、[§18.1](#contract-section-18-1)、[§21.2](#contract-section-21-2)、[§25.6](#contract-section-25-6) | [源码](../../common/src/main/java/cn/ac/fage/accessmesh/common/enums/GlobalErrorCode.java) |
| `11101` | `PLATFORM_ACCOUNT_NOT_FOUND` | 平台账号不存在 | [平台与租户生命周期](#contract-section-26) |
| `11102` | `PLATFORM_ACCOUNT_EXISTS` | 平台账号已存在 | [平台与租户生命周期](#contract-section-26) |
| `11103` | `PLATFORM_LAST_ADMIN` | 不能停用最后一个启用平台管理员 | [平台与租户生命周期](#contract-section-26) |
| `11104` | `PLATFORM_PASSWORD_RESET_REQUIRED` | 请先修改平台账号初始密码 | [平台与租户生命周期](#contract-section-26) |
| `11110` | `TENANT_NOT_FOUND` | 租户不存在 | [平台与租户生命周期](#contract-section-26) |
| `11111` | `TENANT_CODE_EXISTS` | 租户编码已存在且不可复用 | [平台与租户生命周期](#contract-section-26) |
| `11112` | `TENANT_DISABLED` | 租户已停用 | [平台与租户生命周期](#contract-section-26) |
| `11113` | `TENANT_GATE_NOT_READY` | 租户状态尚未就绪，请稍后重试 | [平台与租户生命周期](#contract-section-26) |
| `11114` | `LOCK_BUSY` | 数据正在被其他请求处理，请稍后重试 | [§2.6](#contract-section-2-6) |
| `10011` | `PASSWORD_UNCHANGED` | 强制改密时新密码不能与当前密码相同 | [平台与租户生命周期](#contract-section-26) |
| `10012` | `PASSWORD_RESET_REQUIRED` | 请先修改自己的初始密码 | [平台与租户生命周期](#contract-section-26) |
| `10013` | `PASSWORD_TOO_LONG` | 密码UTF-8字节长度不能超过72（约24个汉字），请缩短 | [§7.7](#contract-section-7-7) |
| `30101` | `DEMO_OBJECT_UNAVAILABLE` | [错误码分段](#contract-section-20-1)；[example 业务契约](example-service-api-contract.md#business-errors) | ExampleErrorCode |
| `30102` | `DEMO_POLICY_INVALID` | [错误码分段](#contract-section-20-1)；[example 业务契约](example-service-api-contract.md#business-errors) | ExampleErrorCode |
| `30103` | `DEMO_VERSION_CONFLICT` | [错误码分段](#contract-section-20-1)；[example 业务契约](example-service-api-contract.md#business-errors) | ExampleErrorCode |
| `30108` | `DEMO_RESOURCE_NOT_READY` | [错误码分段](#contract-section-20-1)；[example 业务契约](example-service-api-contract.md#business-errors) | ExampleErrorCode |
| `30106` | `DEMO_LIMIT_EXCEEDED` | [错误码分段](#contract-section-20-1)；[example 业务契约](example-service-api-contract.md#business-errors) | ExampleErrorCode |
| `30104` | `DEMO_IMPORT_CONFLICT` | [错误码分段](#contract-section-20-1)；[example 业务契约](example-service-api-contract.md#business-errors) | ExampleErrorCode |
| `30105` | `DEMO_CSV_INVALID` | [错误码分段](#contract-section-20-1)；[example 业务契约](example-service-api-contract.md#business-errors) | ExampleErrorCode |
| `30107` | `DEMO_RESULT_UNAVAILABLE` | [错误码分段](#contract-section-20-1)；[example 业务契约](example-service-api-contract.md#business-errors) | ExampleErrorCode |
| `30109` | `DEMO_TRIGGER_CONFLICT` | [错误码分段](#contract-section-20-1)；[example 业务契约](example-service-api-contract.md#business-errors) | ExampleErrorCode |
<!-- error-code-index:end -->

退役码 10111 不复用；历史说明保留于 §20.1。SDK 验签的 30003 已由 PermClientErrorCode 单源定义，保持原 HTTP 200 + 业务码行为。

<a id="contract-section-21"></a>
## 21. 验收标准
<a id="contract-section-21-1"></a>
### 21.1 perm 家族验收标准
- 当 Gateway 使用默认配置回调权限中心时，系统应调用 `POST /api/access/auth/interface-admission` 并得到稳定响应。
- 当外部系统只知道用户 `subjectTypeCode + subjectExternalId`、资源 `resourceTypeCode + resourceCode`、操作 `operationCode` 时，系统应能完成鉴权判定。
- 当管理端查询任何列表接口时，响应 `data` 应始终是对象，且列表数据位于 `data.items`。
- 当调用批量删除接口时，系统应接受 `{ "ids": [...] }` 并执行软删除，不暴露 RESTful Path 参数。
- 当同一路径映射存在于多个租户时，接口级鉴权应只在 `X-Tenant-Id` 对应租户内匹配。
- 当 SDK 调用权限中心时，Feign 返回类型应与服务端 Controller 响应 DTO 完全一致。
- 管理与权限业务接口请求体不得包含 tenantId，租户来自已验证身份上下文；登录作为建立会话的入口独立接受 tenantId（§6.4），不把客户端自报 Header 当作可信租户。
- 当管理面查询用户能管理哪些组织、角色、菜单时，应通过 `POST /api/access/auth/query-resources` 返回资源业务键集合。
- 当 example-service 查询报表范围权限时，应通过 `POST /api/access/auth/query-scopes` 返回同一主资源下的直接范围权限和子权限并集。

<a id="contract-section-21-2"></a>
### 21.2 管理面家族验收标准
后端实现本契约接口（原历史计数「19 个」不维护, 现状以 `HttpApiPathSnapshotTest` 快照为准; Phase 2 已于 2026-08-31 完成）后, 必须满足:

1. **字段对齐**: 前端 `frontend/src/api/user-manage.ts` 中所有类型与本契约 record 字段名/类型一一对齐, 不允许不一致.
2. **门禁**: 所有写操作经 `AdminPermissionValidator` 本地调用 `QueryGate`; 实现不短路判断 (除档案字段自我豁免与自助改密通道——T-PERM-067 Q-002 收窄口径: 启停/删除不豁免).
3. **本地投影**: 所有写操作 (除 /user/reset-password, /user-org/set-primary) 在主事务内维护对应权限投影。
4. **错误码段**: 管理面家族业务错误使用 10001-19999 段, 系统错误使用 90001-99999 段; 单册 `AccessErrorCode` 不重复定义系统段.
5. **响应壳统一**: 所有接口返回 `R<T>`, 列表不直接返回数组 (由 `RResponseAdvice` 强制); ~~现有违反此规则的接口 (例如 `/api/access/org/tree` 直接返回 `List<OrgResp>`)~~ 已清零（`/api/access/org/tree` 已由 T-ADMIN-021 切 `R<ItemsResp<OrgResp>>`；台账见附录 B）.
6. **异常映射**: 业务拒绝抛 `BizException`; 安全拒绝抛 `SecurityException`; 技术故障抛 `SystemException`. 不允许用 `SecurityException` 表达"资源不存在".
7. **默认树身份目录边界**: `/api/access/user/create` (带 orgId), `/api/access/user/delete`, `/api/access/user/enable`, `/api/access/user/reset-password`, `/api/access/user-org/set-primary` 必须在 AppService 内做默认树边界二次校验, 失败抛 `BizException`.
8. **投影所有权**: subject/role/user_role 侧保留业务键（`LOCAL_USER`/`ORG|POSITION`/`SYS_USER_ORG`）不得被外部 sync/full-sync 写入，失败抛 `BizException(20045)`；resource 侧为类型级所有权（T-PERM-052，2026-09-05；T-PERM-051 增 TYPE_DEFINITION）：事实链路六类型 USER/ORG/MENU/ROLE/TYPE_DEFINITION/CONDITION （T-PERM-048 增 CONDITION——公共条件模板的实例投影；原 ADMIN_FILE 已随 T-ACCESS-165 移除）种子声明 SYNC+access-service——外部同步被类型所有权门禁以 `RESOURCE_TYPE_OWNERSHIP_DENIED`（同步拒绝响应）拒绝、管理面资源 CRUD 拒绝 20055、所有权声明变更/类型删除冲突拒绝 20056，原行级 `owner=access-service` 检查已收编删除；API 为 T-PERM-069 增补同款种子声明（唯一事实入口=service-config/sync-v2 接口声明通道+bootstrap 固定图，管理面 20055；SERVICE 维持 MANAGED）。外部增量/全量同步仍使用 `sync_metadata` 做版本乱序保护。

<a id="contract-section-22"></a>
## 22. 已确认决策（设计沉淀）
<a id="contract-section-22-1"></a>
### 22.1 perm 家族已确认决策
1. **租户来源**：只使用 `X-Tenant-Id` 和安全上下文，请求体不保留 `tenantId`。
2. **对象定位**：取消通用 `Ref` 对象，使用固定扁平字段和标准业务键。
3. **授权入口**：授权页面写链路收敛为**唯一写入口 `POST /api/access/role-resource-permission/apply-grant-plan`**（2026-08-02 单入口收敛：单事务原子 + 受影响行数断言 + 授权版本乐观并发控制（T-ACCESS-171，§11.4），无幂等表/clientRequestId）。`save/revoke/children/add-child/remove-child` **已删除（2026-08-27 端点退役，Controller 无映射 404，不留兼容层；删除/新增/查询语义分别由 apply-grant-plan 的 removes/creates 与 list includeChildren 覆盖）**；`update-child/children-save/rebuild` 从未实现。
4. **接口同步**：首期仅支持 FULL 全量同步。
5. **兼容策略**：项目未上线，不考虑旧接口兼容，直接按新契约实现。
6. **运行时查询**：SDK 除布尔鉴权外，需要提供通用资源查询和范围权限查询；查询结果返回权限事实，不返回业务服务私有数据。
7. **范围权限**：`query-scopes = DIRECT 直接范围权限 ∪ DEPENDENT 子权限范围权限`，并支持 `parentOperationCodes[]` 与 `scopeOperationCodes[]` 多操作查询。
8. **全量范围**：`role_resource_permission` 保留内部 `scope_all` 字段；对外协议使用 `scopeMode=ALL` 显式表示某资源类型下的全量范围权限；空 `items=[]` 不表示全量。
9. **类型模型**：对外 API 使用 `subjectTypeCode/resourceTypeCode/roleTypeCode`，内部存储继续使用 `type_value INT`，通过 `type_definition` 缓存解析；`type_value` 在同一 `tenant_id + type_key` 内全局唯一。
10. **业务域模型（T-ACCESS-169 简化）**：角色、资源等实体**不内嵌 `bizDomainId` 列**，域分类由 `biz_domain.classification_declared` 与逻辑关系表 `biz_domain_resource_type` 驱动（原 `domain_config(CLASSIFY)`、`DOMAIN_ONLY` 与零调用的 `matchesTypeCode`/`getClassifiedTypeCodes` 已移除），管理查询经 `DomainClassifyService.preloadCoveredTypeCodes` 按 **ALL / GLOBAL_PLUS** 两种模式一次预载覆盖集（多域重叠反查 `findDomainIdsByTypeCodes` 按 `biz_domain.id ASC` 确定性排序，见 §2.4/§14.1）；**查询管线不做按域的对象过滤，仅按域分类过滤资源类型**（`queryResources`/`queryScopes` 经 `DomainClassifyService(GLOBAL_PLUS)` 分类过滤）；对外管理接口的 `domainCode` 参数仅做域存在性校验与同步命名空间，不参与角色/资源定位（见 §11.2/§10.4，abstract_role/resource_entity 均无域列）。
11. **接口映射**：同一路径允许多条映射，映射必填所引用的业务操作（T-ACCESS-059 起无操作引用的映射为配置故障）；经完整路由匹配与要求去重后**要求必须唯一**——无命中＝未注册拒绝（DENY），命中多条不同业务操作要求＝配置故障（20070，网关侧 503）；准入按唯一要求的候选分支 OR 评估（任一分支通过＝MAY_ENTER，非最终许可，业务侧仍做最终检查），判定序与四态以 [§25](#operation-admission-protocol) 为准（T-ACCESS-153 订正：旧「任一映射资源权限通过即允许」的多要求 OR 语义已废弃）。
12. **委托授权**：`canGrant=true` 表示可把同一条权限授权给他人，但不得扩大资源、操作或范围；被授权对象候选范围由业务服务控制。
13. **资源依赖方向**：`resource_dependency.resource_entity_id` 是源资源/被授权资源，`depends_on_resource_entity_id` 是被源资源依赖、需要自动补全的目标资源。
14. **同步所有权**：服务接口同步按映射自身 `maintain_source=SERVICE_SYNC` 与 `serviceCode` 限定 FULL diff 删除范围（T-ACCESS-058 起不从资源来源推断；映射行 `extra.syncKey` 已停写）；资源依赖同步通过 `ownerServiceCode + maintainSource + syncKey`（`resource_dependency.sync_key`，非 `resource_entity.sync_key`——后者已删除）。
15. **变更摘要枚举（已退役）**：`diff_snapshot.eventType` 与 `items[].changeType` 的固定枚举约束随租户旧审计移除（T-ACCESS-164；原 `recent-changes.impactLevel` 枚举已于 2026-09-10 随端点删除，T-PERM-059），编号保留防历史锚点断链。
16. **子权限类型只读契约（v3.1，D5；T-ACCESS-169 取消通配）**：授权页面子权限配置器通过 `POST /api/access/role-resource-permission/sub-perm-allowed-types`（§11.5）按父资源类型获取允许的子资源类型并过滤选择器；请求携带目标角色业务键（domainCode/roleTypeCode/roleExternalId），门禁使用与 §11.2 list **相同的 ROLE:VIEW 权限资源与操作码，但失败响应不同**（list 失败返回空列表，本接口角色定位失败 20001、无 VIEW 抛 SecurityException 走统一访问拒绝）；`mode` 判定仅保留 `ALLOW_LIST / ALLOW_NONE`（`reason` 为 `PARENT_NOT_CONFIGURED` / `ASSOCIATION_NOT_AVAILABLE`；原 `ALLOW_ALL` 与 `"*"` 通配已随 T-ACCESS-169 移除），读写复用同一策略解析函数 `resolveSubPermissionPolicy`（合并 `resource_type_relation` 的 `ASSOCIATION_PARENT` 与 `SUB_PERM_CHILD`，大小写全大写归一）；前端不硬编码允许集；不新增错误码（复用 20007/20001）。
17. **子权限属性系统不变量（2026-08-08 定案）**：子权限不承载条件与再授予是**系统不变量而非 UI 限制**——两种子权限 create 形态（`creates[].children[]` 与 `parentPermissionId` 挂父）的 `conditionCode` 必须为 null、`canGrant` 必须为 false（违反 -> **20043**）；`updates[]` 目标为子权限一律拒绝（20043，仅可删除）；历史异常记录只兼容读取与删除，不允许继续属性编辑；20042 不再描述 child create（子权限带条件 -> 20043 而非 20042）。
18. **引擎显式资源 API 与实例门禁业务编码（T-ACCESS-016 定稿，2026-08-23）**：引擎便捷 API 拆分为 `hasPermissionByCode(...)`/`getDeniedResourceCodes(...)`（对外，业务编码语义）与 `getDeniedEntityIds(...)`/`hasPermissionByEntityId(...)`（仅引擎内部或已完成解析的调用方）；泛型 `<ID>`、`Object resourceId`、`toLongId()` 运行时猜测全部删除，抛异常便捷方法从引擎移除（引擎纯查询不抛 `SecurityException`，异常由调用方显式抛出：管理面能力 AppService 经 `AdminPermissionValidator` 门面、权限面 AppService if-throw）。`resource_entity(USER).code = subjectId`、`resource_entity(ROLE).code = roleId` 业务编码定稿（§2.4）；资源类型收敛映射、`type_value` 终值与扩展操作 bit 终值以 access-service-architecture §13 资源类型注册表为准（实施 T-PERM-042/T-ACCESS-018）。

<a id="contract-section-22-2"></a>
### 22.2 管理面家族已确认决策
| # | 决策 | 理由 |
|---|------|------|
| 1 | `/api/access/user-role/view` 读接口保留管理面聚合（跨面只读；T-ACCESS-042 由 list 改名，权限轨 `/list` 为持有角色查询，业务键入参，SDK 方法已随 T-PERM-122 移除）；`/api/access/user-role/assign`/`revoke` 已删除（T-ADMIN-024，无映射 404），角色管理由权限面 `/api/access/abstract-role`、`/api/access/user-role/*` 直接提供 | 原代理方案避免业务键暴露（api-gap-analysis §4 A 方案，已归档）；T-ACCESS-006 起单服务内不再需要写代理，读聚合保留供前端组合查询 |
| 2 | `/api/access/user/create` 一次性返回 `initialPassword` (明文) | 仅本次返回, 由前端弹窗展示给操作者; 后续无法再获取 |
| 3 | `/api/access/user/enable` 启停一体 (`status=0/1`), 不拆 `/api/access/user/disable` | 前端 mock 已采用此形态; AppService 内部按 status 派发 ENABLE/DISABLE 门禁码 |
| 4 | `/api/access/user-org/assign` 关系级追加, 禁止 wipe 模式 | 防止跨树意外清除 (default-org-tree §3.2); 已存在关系幂等忽略 |
| 5 | `/api/access/user-org/set-primary` 首期只允许默认树主归属 | 不能全局清除其他组织树主标记 (api-gap-analysis §3，已归档) |
| 6 | 岗位 = 特殊组织 (`orgType=2`), 走 `/api/access/org/*` + `/api/access/user-org/*` | org-user-permission-contract.md v1.4 决策; `/api/access/user-role/*` 仅服务功能角色 |
| 7 | 候选用户来自默认树可见范围, 新增 `/api/access/user/member-candidates` 接口与 `/api/access/user/page` 解耦 | api-gap-analysis §2（已归档）; 默认树 = 用户目录/身份池, 不暴露全租户用户 |
| 8 | 写操作必须在同一事务内维护管理事实与本地权限投影 | access-service-architecture §4；任一步失败整体回滚；缓存失效仅提交后发生 |
| 9 | 功能角色分配/回收由 `/api/access/user-role/assign|revoke` 提供，仅处理功能角色 | ORG/POSITION 由组织与成员关系投影产生；外部 sync 的 SYS_USER_ORG 来源一律拒绝（原 admin 代理端点已删除） |
| 10 | 管理面不存储权限面内部 ID | 跨面统一用业务键; 业务键格式严格按 本册 §19.7 |
| 11 | `IdReq` 入参字段名为 `id` 而非 `orgId/userId` | 复用公共 record; 前端在 Phase 2 调整 mock 字段 (例如 `/api/access/org/users` 入参 `{ id }`) |
| 12 | 列表响应统一用 `{ items: [...] }` 包装, 即便是非分页列表 | project-rules.md §1.3 强约束; 现有违反此规则的接口列入 Phase 2 修正项 (`/api/access/role/list` 已收编; `/api/access/user-org/list`、`/api/access/org/users` 已由 T-ADMIN-027 收编; **`/api/access/org/tree` 已由 T-ADMIN-021 消化, P1-3**) |
| 13 | `/api/access/user/update` 自我修改业务豁免 | 在 AppService 调用门禁前判断 `operatorId == id`; T-PERM-067 Q-002 收窄后豁免仅限档案字段（name/phone/email），`status` 变更不豁免（自禁硬拒/自启用须持码）; 不放在门禁层 |
| 14 | 错误码段 admin-service 子分配 | 用户域 10001-10299 / 组织域 10300-10499 / 关系域 10400-10499 / 10500 用户-角色代理段（历史分配，无活跃错误码；10111 已退役且码值不复用）+ 10501-10599 文件模块（附录 B，T-ADMIN-023 起；已随 T-ACCESS-165 退役） / 其他保留 10600-19999 |

<a id="contract-section-23"></a>
## 23. 实施建议
1. 直接以 `/api/access/*` 重新实现 permission-center Controller，不保留旧路径兼容。
2. Gateway 使用 `/api/access/auth/interface-admission` 及对应准入快照协议。
3. SDK Feign 改为依赖稳定契约 DTO，返回类型与服务端保持一致。
4. 所有 Request DTO 移除 `tenantId` 字段，服务端从 Header/SecurityContext 获取租户和操作者。
5. 首期 `service-config/sync-v2` 仅实现 FULL 全量同步。
6. `auth/query-resources` 和 `auth/query-scopes` 必须复用 `auth/check` 的角色解析、条件评估、冲突处理、租户过滤和缓存失效逻辑。

<a id="contract-section-24"></a>
## 24. 服务凭证与 M2M 服务认证（T-PERM-070）

> 设计权威：[service-authentication.md](service-authentication.md)（adopted 2026-09-19）；本章为契约登记面。定位：per-service M2M 身份认证是多通道共用的平台能力（资源同步通道、manifest 依赖声明通道〔T-PERM-071〕），替代「全局共享密钥 + 自报头」的现行信任模型（外部旧纯服务通道已关闭，平台内部互信保持，见服务认证 §3.5）。

<a id="contract-section-24-1"></a>
### 24.1 认证协议

**凭证头**：`X-Credential-Id` + `X-Credential-Secret`（TLS 传输；不做请求签名，secret 泄露后可重构其权限范围内的查询与同步请求，轮换边界见服务认证 §3.2）。

**仲裁状态表**（access-service order=1 `ServiceAuthArbiter`，替换原 InternalApiSecretInterceptor 单策略位）：

| 形态 | 判定 | 结果 |
|------|------|------|
| 完整凭证头（自报头/密钥头并存时**一律不采信**） | 验证成功 + 命中 M2M 白名单 | 绑定 SERVICE 上下文（tenantId/serviceCode **由凭证行派生**，忽略 X-Service-Code/X-Tenant-Id/X-User-Id） |
| 完整凭证头 | 验证失败（20065/20066/20067/20068）或白名单外（统一 20065） | **403，禁止降级回落旧密钥** |
| 半头（恰一个凭证头） | 形态即拒 | 403（20065，不落库不比对） |
| 无凭证头 + X-Internal-Secret 有效 | 平台内部互信 | 签名用户态保持；无用户的同步端点或携带自报服务编码均拒绝；无自报服务的平台内部查询保留 |
| 无凭证头 + 密钥无效/缺失 | — | 403（既有行为） |

**验证顺序**（泄露面最小化）：行定位 → SHA-256 secret 摘要恒定时间比对（失败一律 20065）→ 状态/过期细分（20067/20066）→ 服务注册+启用（20068）——**三态细分仅对持有正确 secret 的请求者暴露**（credential_id 高熵不可枚举）。凭证与服务状态逐请求读取，不缓存认证成功结果。

**存储与切换（T-ACCESS-114）**：服务端随机生成的完整 secret 按 UTF-8 计算 SHA-256，唯一存储格式为 `sha256-v1$` 加 64 字符小写十六进制摘要；secret 不归一、不截断，数据库摘要不能作为请求凭证。旧 BCrypt、未知版本及损坏摘要均按 20065 拒绝；没有兼容或自动迁移，当前无正式部署，旧凭证直接重新签发。用户密码与 OAuth2 客户端密钥不受此改造影响。[算法与安全边界](service-authentication.md#service-credential-digest)、[开发环境换发步骤](../ops/deployment.md#service-credential-digest-upgrade)。

**服务端凭证端点白名单**（单源 `common` 模块 `M2mCredentialEndpoints`，Gateway M2M 放行与服务端强制消费同一份）：

| method + 精确路径 | 说明 |
|---|---|
| `POST /api/access/resource-entity/sync` | 资源实体幂等同步（§19.1） |
| `POST /api/access/resource-entity/full-sync` | 资源实体全量校准（§19.2） |
| `POST /api/access/integration/permission-manifest/full-sync` | 依赖声明 FULL 同步（T-PERM-071 端点，随本卡预留登记） |
| `POST /api/access/service-config/sync-v2` | 接口与业务准入操作 FULL 声明；凭证仅能同步自身服务，另保留管理员门禁（T-ACCESS-058） |
| `POST /api/access/auth/interface-admission`、`interface-admission-routes`、`interface-admission-candidates` | 凭证只查询自身服务的准入（在线判定与两层快照）；Gateway 内部互信保留 |
| `POST /api/access/auth/check`、`batch-check`、`query-resources`、`query-scopes` | 查询凭证租户内任意主体/资源，不开放管理写能力 |
| `POST /api/access/abstract-user/sync`、`full-sync` | 主体同步，保留类型白名单与保留键守卫 |
| `POST /api/access/abstract-role/sync`、`full-sync` | 角色同步，只接受自定义角色类型（`BASIC_ROLE`、`PERSONAL` 入口 20022 拒绝，`ORG`、`POSITION` 20045 拒绝），须在类型白名单声明 |
| `POST /api/access/user-role/sync`、`full-sync` | 绑定同步，保留主体/角色/来源类型守卫；`BASIC_ROLE` 须在类型白名单声明后可绑定，`PERSONAL` 入口 20022 拒绝 |

白名单外凭证请求一律 403（不依赖 Gateway，SDK 直连同款受限——防凭证能力半径扩大到管理端点）。两处限定：①仲裁器豁免的会话入口族（§7.7 清单）上凭证头不参与仲裁（无 SERVICE 绑定，回落用户链 401/匿名/会话语义）；②经 Gateway 的半头/白名单外请求不置 skipAuth、回落 AuthTokenFilter **401**（服务端 403 仅发生在仲裁器已注册且完整凭证头的路径上）。白名单匹配的路径两侧都取共享 `normalizedPath` 对原始请求 URI 的结果（网关 `M2mCredentialFilter` 与服务端仲裁器同款，T-ACCESS-181）：同一端点的尾斜杠、重复斜杠与非保留字符编码变体在两侧结论一致。现役同步族与运行时查询均已接入；外部调用不再使用共享密钥，部署轮换步骤见服务认证 §3.5。

<a id="contract-section-24-2"></a>
### 24.2 管理端点（`/api/access/service-credential/*`）

<a id="service-credential-retirement"></a>
**服务删除与凭证退役（T-ACCESS-111，2026-10-17 确认）**：删除服务登记时，在同一事务内批量软删除该租户、该 serviceCode 的全部未删除凭证（包括停用和过期凭证）。同码重新登记必须签发新凭证，旧凭证不可恢复或重新启用。签发与服务删除使用共同数据库锁串行化，防止并发漏收；原有服务停用/恢复仍保留凭证。实施与验收见任务看板。

门禁挂 service-config 管理面同族：写操作 `SERVICE:MANAGE`、list `SERVICE:VIEW`（bootstrap 固定图已有授权，零新增；四端点已入固定图 API 清单）。

| 端点 | 请求 | 响应 / 语义 |
|------|------|------------|
| `POST /create` | `{serviceCode, expiresAt?}`——serviceCode 须为已注册且启用（status=1）的服务（未注册/停用拒绝 20044「未注册或已停用」防死凭证）；expiresAt 须未来时间 | `{id, credentialId, secret, serviceCode, status, expiresAt}`——**明文 secret 仅本响应回显一次**（服务端只存带版本的 SHA-256 摘要，任何通道不可回查）；credentialId=`sc-`+22 字符 base64url（16 字节熵）、secret=`sk-`+43 字符 base64url（32 字节熵）；同服务多凭证并存（轮换窗口），**不设数量上限**（2026-09-20 拍板） |
| `POST /update` | `{id, status?, expiresAt?}`——三态语义 null=不修改，至少一项（空 patch 90001）；status 值域 0/1（停用即轮换收尾/吊销，立即生效并记 rotated_at）；expiresAt 仅改期，「清除过期时间」不提供（永不过期=签发时不设） | 更新后行视图（无 secret 面） |
| `POST /remove` | `{id}` | 软删立即失效 |
| `POST /list` | `{serviceCode?}`（可选过滤，含停用/过期行——轮换状态可见；凭证量低频管理面不分页） | `{items: [...]}`（无 secretHash） |

**错误码**（perm 段顺延，2026-09-20 拍板三码细分 + 服务停用码）：

| 码 | 枚举 | 说明 |
|----|------|------|
| 20065 | `SERVICE_CREDENTIAL_INVALID` | 凭证定位失败 / secret 错误 / 半头 / 白名单外路径（仲裁器对白名单外的完整凭证头统一落本码，T-ACCESS-053 实测确认）（认证层 403 body 携带） |
| 20066 | `SERVICE_CREDENTIAL_EXPIRED` | 已过期（处置=签发新凭证轮换） |
| 20067 | `SERVICE_CREDENTIAL_DISABLED` | 已停用（轮换收尾或管理员吊销） |
| 20068 | `SERVICE_CREDENTIAL_SERVICE_INACTIVE` | 凭证绑定的服务未注册或已停用（对齐 20055 门禁的服务注册段——服务停用即同步通道一起断） |

**历史删除的升级前提（T-ACCESS-111，2026-10-17 确认）**：自动凭证回收仅保证新版执行的服务删除。旧版本已删除服务却留下的凭证不在新建登记时自动清理，也不在启动时扫描；同码重建前须由维护人员人工删除遗留凭证。未清理时，旧凭证可能随同码重建恢复有效，此边界不能表述为已被新版删除链自动修复。执行步骤见[部署手册密钥轮换](../ops/deployment.md#11-密钥轮换)。

<a id="contract-section-24-3"></a>
### 24.3 两类接入形态与 SDK 配置

SDK 的运行时查询方法与资源 sync/full-sync 方法保留单 DTO 入口，并提供 `(req, credentialId, credentialSecret)` 重载；只有这两组方法允许追加这两个认证头，JSON DTO 与服务端契约不变。共享实例必须依据可信租户选取对应凭证，不能修改全局拦截器凭证或按用户请求体选租户。示例配置见服务认证 §3.5。

SDK 支持范围：`PermissionFeignClient` 只承载凭证通道方法（四运行时查询、资源 sync/full-sync、接口准入两端点），保持单一接口；管理面端点不在 SDK 支持范围，接口不声明管理方法。完整口径见[服务认证 §3.6](service-authentication.md#sdk-client-scope)。

- **经 Gateway**：`M2mCredentialFilter`（-75，白名单后用户认证前）完整凭证头+M2M 路径 → skipAuth 语义（仅透传、服务端仲裁器终验）；`InternalSecretFilter` 收窄为「无凭证头且路由目的为 access-service 才注入」（T-GW-014）；半头/缺头回落 AuthTokenFilter 401。**禁止把 /api/access/** 整体加入白名单**。
- **SDK 直连**：`perm-common` 的 `FeignCredentialInterceptor`（client 与 registration〔071〕两 starter 共用），配置键：
  - `perm.credential-id` + `perm.credential-secret`：成对必填（半配 fail-fast）；已显式声明凭证头的请求不覆盖；
  - `perm.allow-insecure`：**启动声明式 TLS 信任域护栏**（2026-09-20 拍板；外评处置收紧为二值白名单）——配置凭证必须显式声明且值域仅 `true`/`false`（大小写不敏感，非法值如拼写错拒启并提示合法值；true=单信任域明文 hop 可接受；false=跨边界期望 TLS；缺省拒启）。护栏为纯声明（服务发现形态下静态地址校验无落点，true/false 无运行时行为差异——值校验仅防声明拼写错静默通过），Gateway→access-service 内网 hop 不校验（同部署单元信任域）。
- **上线序**（已被取代的历史阶段一安排）：「服务端先行向后兼容」两步上线序随 2026-10-04 同批硬切定案（T-ACCESS-079/080）退役——服务端、Gateway、SDK 与示例**同批切换**，旧「共享密钥+自报服务头」纯服务通道关闭、不留兼容开关（当前无部署环境，无存量调用方迁移窗口）。

<a id="operation-admission-protocol"></a>

<a id="contract-section-25"></a>
## 25. 操作准入协议 OPERATION_ADMISSION（interface-admission 族，T-ACCESS-056 落账）

**固定候选首次接入验证（T-ACCESS-133，2026-10-18）**：普通用户只授 EXAMPLE/report-1 VIEW 时，hello 经 Gateway 允许，report-2 进入业务层后以 200/30004 拒绝；撤销后 Gateway 真 403、重授恢复。接口 FULL 声明、显式转发路由及 Nacos 实例分别核对，不生成 API 授权。操作步骤见 [example 首次接入](../../example-service/examples/first-access.md)，[验收证据](../archive/2026-10-18/tasks/evidence/candidate-deployment/T-ACCESS-133/verification.md)明确代理执行身份及测量边界；不替代本章其他路由资格与全量回归要求。

> **章定位**：版本化新协议的契约登记面（沿 §24 服务凭证章先例的协议落账形态；**T-ACCESS-057~061 已全部落地（2026-09-28 收口），本章为该协议唯一权威落点**，设计稿 [r2-unified-query-and-admission.md](r2-unified-query-and-admission.md#operation-admission) §7/§8 的实施期权威已终结——落账时点原文「设计定稿后、实现任务前、端点未实现」仅存档义）。方向定案链：2026-09-09「API 不单独授权、接口权限由操作权限关联派生」→ 2026-09-25 R2 方案 A 设计定案（[历史定案原文](../archive/2026-09-26/decision-registry-before.md) 同日行，含 configGeneration 限定语义拍板）。协议口径（T-ACCESS-056，2026-09-27 确认）：①错误码随本卡进 `AccessErrorCode` 枚举（契约先行；20071 的引擎配置故障与接口信封映射由 T-ACCESS-057 实现）；②配置故障两族占数值码 20070/20071、准入拒绝走响应 reason 词表；③「技术错误 503」=网关→终端层语义（access-service 端点错误维持现行 HTTP 200 + body 数值码信封）；④端点命名 interface-admission 族；⑤快照条件候选带显式条件身份，只引用 `request.*` 的条件下发规范化文本、由网关用共享 CEL 运行时本地求值，其余条件分支回源（§25.2；T-ACCESS-176 落地）；⑥准入快照拆为服务路由表与用户准入候选两层独立协议，路由匹配用与在线判定同一份 `AdmissionRouteTable`、输入为共享 `normalizedPath` 的结果，准入路由的路径模式只有精确路径与前缀加 `/**` 两种形态（§25.2、§25.1、§25.5；T-ACCESS-181 落地，快照协议 `schemaVersion = 4`，网关只认 4）。实现归属：准入阶段=T-ACCESS-057、映射模型/schema=T-ACCESS-058、端点/快照/SDK/网关=T-ACCESS-059、失效与 TTL=T-ACCESS-060、逐服务切换=T-ACCESS-061、legacy 协议退役=T-ACCESS-062、两层快照与路径匹配=T-ACCESS-181。

<a id="contract-section-25-1"></a>
### 25.1 模式与两层判定（方案 A）

> **旧库支持边界（2026-10-03，T-ACCESS-073）**：已明确退出 062 API 授权旧库迁移及配套回滚支持，当前仅支持按权威 schema 重建库。旧 API 授权仍须触发既有拒启保护，不自动删权或放行。历史脚本和手册仅作[追溯](../archive/2026-10-03/README.md#retired-migrations)，当前处置入口为[空库重建](access-service-rebuild-runbook.md)。不对现有部署数据执行重建。

全部服务统一使用业务操作准入。T-ACCESS-062 删除 `service_config.api_auth_mode`、服务配置请求/响应 `apiAuthMode`、模式枚举及前端选择入口；协议响应的 `mode="OPERATION_ADMISSION"` 仍是协议常量，不是可配置开关。API 登记目录保留，API 独立授权与旧在线/快照协议退役。旧库不再提供保留数据迁移；当前新库不生成 API 授权，残留旧授权仍按既有保护拒启，不借普通授权页清理。

OPERATION_ADMISSION 模式下接口检查为两层判定，**不生成第二份 API 授权**：

```text
用户只有 REPORT_A / VIEW
   请求 GET /reports/REPORT_B
     网关：已注册路由要求 REPORT:VIEW → 存在覆盖 VIEW 的候选授权，MAY_ENTER
     业务：本次实际目标 REPORT_B / VIEW → 完整实例鉴权 DENY，不读取／返回 B 数据
```

B 请求到达业务服务是方案 A 的预期，并不表示 B 获得权限。角色只授业务资源；API 保留注册目录及接口元数据，新模式不要求再授 API:ACCESS，不把业务权限物化为一批 API AUTO_DEP。菜单、平面 permissions 字符串、API 操作准入和实例最终鉴权分别使用各自定义，不能相互替代。

**对外 DTO 形态**：路由的准入要求使用 `requiredPermission`：

```json
{ "resourceTypeCode": "REPORT", "operationCode": "VIEW" }
```

- 只表达类型与操作，不要求 REPORT_A/B 实例；服务端内部解析为操作 ID（`resource_api_mapping.required_operation_id`，随 T-ACCESS-058 落地），避免两份类型真值。
- `resourceTypeCode`/`operationCode` 大写裸值（§2 通用协议 raw 严格口径，`@Pattern("^[A-Z][A-Z0-9_]*$")`）。
- **API:ACCESS 不得再作为 requiredPermission**；菜单的配置管理操作与菜单关联业务操作不能混用（接口→业务资源类型 REPORT→VIEW，不是「菜单 A→该菜单任意权限」）。

**映射管理与同步写入（T-ACCESS-058）**：

- `service-config/save` 不接受鉴权模式字段；服务启停变化同事务递增 `config_generation`。客户端请求头和同步清单均不能切换鉴权行为。
- 映射 create/update 增加 `requiredPermission`；更新省略时保留已有要求，改绑时提交完整类型与操作。保存时必须有有效要求。无要求不是公共接口。
- 映射列表及 create/update 响应返回 `requiredPermission` 和映射自身的 `maintainSource`（MANUAL/SERVICE_SYNC/BOOTSTRAP）；不再从登记资源推断映射维护来源。类型取自操作定义，不重复持久化。
- 新增 `POST /api/access/service-config/sync-v2`，顶层仍为 `{serviceCode, basePath?, syncMode:"FULL", groups:[{groupCode, groupName, apis:[]}]}`；ApiItem 仍有 `name/httpMethod/path/resourceCode/description?`，新增必填 `requiredPermission`。独立 DTO 与端点表达声明协议，旧 `/sync` 已退役。整批任一必要引用无效则回滚，成功响应沿用同步新增/更新/删除计数。
- 凭证调用的 tenantId/serviceCode 来自可信认证链，body.serviceCode 必须一致；管理员调用仍校验该服务的 SERVICE:SYNC_INTERFACE。服务须已登记且启用，旧共享密钥的纯服务身份不开放新端点。
- 手工、同步、bootstrap 共用映射保存校验，映射只能引用同租户 API 登记实体。FULL 只清该服务 SERVICE_SYNC 映射；仍被保留映射引用的登记实体保留。同一路由被其他维护来源占有时拒绝，不静默接管。
- 映射的 `pathPattern` 只接受两种形态（T-ACCESS-181）：规范化精确路径（如 `/api/example/report/list`），或规范化路径前缀加尾部 `/**`（如 `/api/example/report/**`，含单独的 `/**`）。「规范化」指与共享 `normalizedPath` 对自身求值的结果相等——`*`、`?`、`{var}`、`;`、空格、重复斜杠、尾斜杠与小写十六进制转义的写法都不满足：它们要么永远命中不了规范化后的请求路径，要么在两种匹配引擎之间含义不同。手工新增/修改、`sync-v2` 与 bootstrap 共用保存入口 `ApiMappingWriteDomainServiceImpl.saveAll`，校验单点生效；请求里的每一行都校验，库里已有不合规写法的映射只改为停用同样被拒，须在同一次请求里改掉路径或删除该行；存量不符合的映射须在升级前订正，否则该服务的路由表快照构建整份失败（20071，网关对终端 503），自查语句见[部署基线](../ops/deployment.md#admission-snapshot-two-layers)。
- 存量来源保守回填 MANUAL，后续 T-ACCESS-061 盘点订正。bootstrap 同事务登记 access-service 配置并纳入固定图身份检查；不生成 API 授权。当前支持范围采用新 schema，不再通过旧库迁移脚本补齐配置缺口。

<a id="contract-section-25-2"></a>
### 25.2 端点契约 interface-admission / interface-admission-routes / interface-admission-candidates

| 端点 | 用途 |
|------|------|
| `POST /api/access/auth/interface-admission` | 在线操作准入判定（网关回源／灰度强制在线用） |
| `POST /api/access/auth/interface-admission-routes` | 按服务拉取准入路由表快照（网关本地判定用；与主体无关，同服务所有用户共享一份） |
| `POST /api/access/auth/interface-admission-candidates` | 按服务＋主体拉取准入候选快照（网关本地判定用） |

准入快照自 T-ACCESS-181 起是**两层独立协议**，取代按用户合装「服务全部路由＋该主体候选」的 `interface-admission-snapshot`（合并快照 DTO `InterfaceAdmissionSnapshotReq` / `InterfaceAdmissionSnapshotResp` 随端点删除，不留兼容期）。拆分前网关为每个用户缓存一份含服务全部路由的快照，内存随在线用户数 × 服务路由数膨胀，并逼近单快照载荷上限；拆分后路由表按 `(tenantId, serviceCode)` 共享、候选按 `(tenantId, subjectTypeCode, userId, serviceCode)` 缓存，快照载荷上限对两层分别计量。

三端点为 M2M 调用，SDK `PermissionClient` 调用新协议；**身份形态（T-ACCESS-059 落地，2026-09-28；T-ACCESS-181 两层端点同款）：per-service 凭证 + 网关内部密钥并存——三端点入 `M2mCredentialEndpoints` 凭证白名单（Q-040 收敛方向：运行时查询族首批凭证化端点），凭证调用按 sync-v2 先例约束 `serviceCode=凭证所属服务`（服务端校验）；网关沿用 X-Internal-Secret 平台信任域形态（service-authentication §3.2），旧密钥 + 自报 X-Service-Code 的纯服务调用拒绝 403（sync-v2 先例，不扩大旧密钥面）**。新模式失败**不回落**旧 API:ACCESS 路径；**网关消费形态（T-ACCESS-059）：PermissionFilter 直接切新链（准入快照 + 本地四态判定 + interface-admission 回源），网关侧旧链消费（interface-snapshot 拉取/旧 matcher/check-interface 调用）删除，服务端旧端点已随 T-ACCESS-062 删除；回退须匹配代码、schema 与授权备份**。三端点随 T-ACCESS-059 / T-ACCESS-181 已实现（`PermissionAdmissionAppService`）。

**interface-admission 请求**（沿 check-interface 形态）：

```json
{
  "subjectTypeCode": "USER",
  "subjectExternalId": "u-10001",
  "serviceCode": "example-service",
  "httpMethod": "POST",
  "path": "/api/example/report/list",
  "context": { "clientIp": "127.0.0.1" }
}
```

**响应**（准入执行器结果 `AdmissionCheckResult` 对外投影，`finalCheckRequired` 恒 `true`——准入永不表示最终许可）：

```json
{
  "decision": "MAY_ENTER",
  "reason": null,
  "requiredPermission": { "resourceTypeCode": "REPORT", "operationCode": "VIEW" },
  "finalCheckRequired": true
}
```

- `decision = MAY_ENTER | DENY`；DENY 时 `reason` 见 §25.6。
- 租户与调用方服务身份取自可信认证链（M2M 凭证行派生 / Header），**不接受请求体自报**；被检查主体由可信调用方（Gateway／SDK 服务身份）在请求体以 `subjectTypeCode + subjectExternalId` 断言，服务端在该租户范围内解析（§2.4 主体入参口径，与 §18.3 同形）。
- 路由匹配命中配置故障（§25.5）时端点按错误返回（20070/20071），不返回伪装的 DENY。
- `path` 的匹配与网关本地判定是同一份实现（`perm-common` 的 `AdmissionRouteTable`）：先经共享 `normalizedPath` 规范化，再取全部命中（§25.5）；无法规范化的路径没有可匹配的路由，按无注册拒绝（网关入口已拒绝这类路径，此处兜底直连调用）。路由表按请求方法取该服务的全部启用映射编译，其中任一映射的路径模式不是受支持的形态（§25.1）时，这次判定同样按 20071 返回，不猜测该写法的意图。

**interface-admission-routes 请求**（租户取 Header／可信链）：

```json
{
  "serviceCode": "example-service"
}
```

**interface-admission-routes 响应**（`InterfaceAdmissionRoutesResp`）：

```json
{
  "schemaVersion": 4,
  "tenantId": 1,
  "serviceCode": "example-service",
  "generatedAt": "2026-12-13T02:00:00",
  "expiresAt": "2026-12-13T02:00:15",
  "configGeneration": 42,
  "routes": [
    { "httpMethod": "POST", "pathPattern": "/api/example/report/list",
      "requiredPermission": { "resourceTypeCode": "REPORT", "operationCode": "VIEW" } },
    { "httpMethod": "GET", "pathPattern": "/api/example/report/**",
      "requiredPermission": { "resourceTypeCode": "REPORT", "operationCode": "VIEW" } }
  ],
  "authorizationStage": "OPERATION_ADMISSION"
}
```

**interface-admission-candidates 请求**（与拆分前的快照请求同形，租户取 Header／可信链）：

```json
{
  "subjectTypeCode": "USER",
  "subjectExternalId": "u-10001",
  "serviceCode": "example-service"
}
```

**interface-admission-candidates 响应**（`InterfaceAdmissionCandidatesResp`）：

```json
{
  "schemaVersion": 4,
  "tenantId": 1,
  "subject": { "subjectTypeCode": "USER", "subjectExternalId": "u-10001" },
  "serviceCode": "example-service",
  "generatedAt": "2026-12-13T02:00:00",
  "expiresAt": "2026-12-13T02:00:15",
  "operationCandidates": [
    { "resourceTypeCode": "REPORT", "operationCode": "VIEW",
      "conditionId": null, "gatewayEvaluable": true, "candidateKind": "ALL",
      "conditionKind": "UNCONDITIONAL", "conditionExpression": null },
    { "resourceTypeCode": "REPORT", "operationCode": "VIEW",
      "conditionId": 5, "gatewayEvaluable": true, "candidateKind": "INSTANCE",
      "conditionKind": "MANAGED",
      "conditionExpression": "cidrMatch(request.ip, [\"10.0.0.0/8\"])" },
    { "resourceTypeCode": "REPORT", "operationCode": "VIEW",
      "conditionId": 6, "gatewayEvaluable": false, "candidateKind": "INSTANCE",
      "conditionKind": "MANAGED", "conditionExpression": null },
    { "resourceTypeCode": "REPORT", "operationCode": "VIEW",
      "conditionId": null, "gatewayEvaluable": true, "candidateKind": "INSTANCE",
      "conditionKind": "INLINE",
      "conditionExpression": "request.hour >= 9 && request.hour < 18" },
    { "resourceTypeCode": "REPORT", "operationCode": "VIEW",
      "conditionId": null, "gatewayEvaluable": false, "candidateKind": "CONTEXT_DEFERRED",
      "conditionKind": "CONTEXT_DEFERRED", "conditionExpression": null }
  ],
  "authorizationStage": "OPERATION_ADMISSION",
  "finalCheckRequired": true,
  "conditionTimeZone": "UTC"
}
```

- `routes[]` 携带该服务**完整启用路由**与各自要求；不按用户权限裁剪规则（§25.5 完整配置优先）。`pathPattern` 只有两种形态（§25.1）：规范化精确路径，或规范化路径前缀加尾部 `/**`——构建时任一启用路由的模式不是这两种形态，整份路由表按 20071 失败，不发布带死路由的部分快照。候选快照不校验路径模式：网关没有可用路由表时对该服务的请求恒为 503，候选快照不会被单独使用。
- `operationCandidates[]` 为最终准入投影（原始 GrantFact 不去重合并）：**每个元素承载一个条件身份＋一个具体 `candidateKind`（`ALL`/`INSTANCE`/`CONTEXT_DEFERRED` 三选一）**，同一 type-operation 的不同条件身份或候选类别分列多个元素（归并键：type-operation＋条件身份＋候选类别；条件身份对公共条件按 `conditionId`、对内联条件按可下发的规范化 `conditionExpression` 去重，不可下发的内联条件在同要求同类别下合并为单条回源分支，无条件与上下文子行不细分）。**条件身份字段（T-ACCESS-176）**：`conditionKind` 四选一——`UNCONDITIONAL`（无条件主授权，`conditionId` / `conditionExpression` 均为 null）、`MANAGED`（引用公共条件，带 `conditionId`）、`INLINE`（授权行内联条件，`conditionId` 为 null）、`CONTEXT_DEFERRED`（仅上下文子行提供的候选，其余条件字段均为 null）。服务端对任一公共条件或内联条件都不会输出 `UNCONDITIONAL`：标志声称带条件而两列为空、条件缺失或停用、表达式不可编译的行仍按带条件分支输出（`gatewayEvaluable=false` 且不带文本，交回源按不可用分支处理）。`gatewayEvaluable`＝该条件分支能否在网关本地求值（表达式只引用 `request.*`）；为 true 时 `conditionExpression` 给出规范化 CEL 文本，为 false 时为 null（引用主体或资源变量的条件只有服务端能求值，文本不下发）。**部署级条件时区单源下发**：顶层 `conditionTimeZone`（IANA 时区 ID，取自 access-service 的 `access.condition.timezone`）随候选快照下发，网关无需重复配置独立时区，缺失或非法按配置故障处理。**快照协议版本 `schemaVersion = 4`**（`InterfaceAdmissionRoutesResp.CURRENT_SCHEMA_VERSION` 与 `InterfaceAdmissionCandidatesResp.CURRENT_SCHEMA_VERSION` 同值；旧 `conditionRules` 字段已随协议删除）：两层消息同版本，网关只认 4，其余版本（含拆分前合并快照的 1 至 3）`CONFIG_FAULT`。**不留兼容期：网关与 access-service 整批切换，回滚同样整批**（T-ACCESS-181 定案，取代 T-ACCESS-176 过渡期「先网关后 access-service」的部署顺序）。
- `configGeneration`＝构建期自一致校验（2026-09-25 拍板限定语义）：构建前后代次比对、变更即废弃重建；接收侧（网关）不消费代次（**T-ACCESS-060 边界推导裁定，2026-09-28 用户拍板**：接收侧由「失效代际 epoch 作废在途＋快照 TTL 兜底」承载，不实现单独的代次匹配检查——此为对 2026-09-25 拍板「接收侧匹配检查」字样的边界推导修订；广播丢失时旧代次快照最长存活快照 TTL 15s，属「不承诺跨节点强一致」的文档化接受面）；不承诺跨节点授权版本强一致。该字段只随路由表快照输出；候选快照按服务路由的要求集合投影，构建期同样做代次自一致校验（代次变化即废弃重建），不重复携带。**载体（T-ACCESS-059 拍板，2026-09-28）：`service_config.config_generation` 计数列（BIGINT NOT NULL DEFAULT 0），该服务映射写路径（共用保存入口/删除/FULL 清理，以及统一资源删除入口对已删资源映射行的软删，T-ACCESS-171）与服务启停同事务 +1；快照构建以独立语句+`flushCache="true"` 复读代次（强制落库——仅独立语句不避开 MyBatis 会话一级缓存对同语句二次调用的命中，2026-09-28 外评核实修正），有限重试后仍不稳定按技术故障失败关闭。服务配置保存不整实体回写该列（UpdateEntity 显式列，防并发递增后倒退）。**
- 快照不携带用于绕过业务最终检查的「实例已授权」证明；客户端传入 `finalCheckRequired=false` 不能改变服务配置。**候选投影与快照响应 DTO 已随 T-ACCESS-059 落地（T-ACCESS-176 提版至 schemaVersion=3，T-ACCESS-181 拆为 `InterfaceAdmissionRoutesResp` 与 `InterfaceAdmissionCandidatesResp` 两层并提版至 schemaVersion=4）；路由表快照的 routes 携带该服务完整启用路由（access-service 自身管理端点同样接入，各端点要求=服务层 QueryGate 门禁同码——开放读端点按所属类型 VIEW 绑定；`auth/query-scopes` M2M 种子映射移出固定图停用）。**
- **服务未登记或停用（status=0）→ 成功返回空快照**：路由表 `routes=[]`（代次取当前列值、未登记为 0），候选 `operationCandidates=[]`——该服务无参与授权的路由，网关本地无命中按无注册匹配拒绝（DENY→403），与在线端点 `API_NOT_REGISTERED` 语义对称（2026-09-28 外评拍板：停用是例行管理操作，抛 20071 会使网关对该服务全量 503 重试风暴；20071 保留给引用损坏等配置故障——T-ACCESS-062 模式字段退役后无 LEGACY 形态）。主体未知（候选请求的 `subjectExternalId` 解析不到用户）时候选同样为空列表。
- `generatedAt` / `expiresAt` 是 `LocalDateTime`，线格式沿用仓库统一约定（ISO-8601、不带偏移，可带小数秒，如 `2026-12-13T02:00:15`、`2026-12-13T02:00:15.123456`）；时间语义全链路 UTC，网关按进程时钟比较时效。
- 两层快照各自受快照容量边界约束（§25.6）：路由条数上限 `maxSnapshotRoutes` 与载荷字节上限 `maxSnapshotBytes` 都对两层快照分别计量——两层的构建都按该服务的启用路由条数检查条数上限，越限同样是技术故障。

**网关本地判定序**（固定顺序）：逐层校验版本／时效／回显 → 完整路由匹配与歧义检测 → 取得唯一要求 → 评该要求的条件分支。校验对两层各自做：`schemaVersion` 已知（只认 4）、`authorizationStage=OPERATION_ADMISSION`、`expiresAt` 未过期、`tenantId` 与请求租户一致、`serviceCode` 与请求一致（两层各自缓存，回显校验防止键串档被当成本租户本服务的快照），候选层另须 `subject` 回显与请求主体一致并携带有效 `conditionTimeZone`；路由匹配对共享 `normalizedPath` 规范化后的请求路径查与在线判定同一份路由表实现。存在无条件分支，或可下发条件在网关本地求值通过，即 ALLOW；有需远端求值的候选则 FALLBACK 回源在线判定；其余拒绝。**条件分支按 `conditionKind` 分流（T-ACCESS-176），网关不以 `conditionId` 是否为空判定无条件**：`MANAGED` / `INLINE` 带 `conditionExpression` 的，用与 access-service 同一份 `perm-common` CEL 运行时在网关本地求值（`request.ip` 取网关观测的客户端地址，时间类变量按快照顶层单源下发的 `conditionTimeZone` 换算）；本地未通过（含求值失败，一律按不通过）不构成通过分支、也不回源；不带文本（不可下发）的回源；`conditionKind` 缺失或未知、或候选快照 `conditionTimeZone` 缺失或非法为配置故障。带条件的候选不得成为无条件分支；CONTEXT_DEFERRED 分支恒不可本地评估（父运行时判定归在线/业务）。本地与在线是同一份运行时、同一组变量来源，结论一致；回源只发生在网关没有求值所需上下文（主体、资源属性）、条件文本无法编译或候选是上下文子行时。本地四态（ALLOW／FALLBACK／DENY／CONFIG_FAULT）由 `InterfaceAdmissionMatcher` 实现：CONFIG_FAULT（路由歧义/未知 schema/时效、回显或条件时区校验失败）对终端 503，不伪装用户无权限。新快照缺失、远端不可用、未知 schema 不得自动 OR 旧权限或 stale-allow，按现行失败关闭路径返回技术错误（§25.6）。

<a id="contract-section-25-3"></a>
### 25.3 准入候选与子行规则

操作准入是「**存在候选资格**」，不是「存在已完整允许的实例」。给定有效角色集合 S 与要求 o=(类型,操作)，候选授权满足：同租户、属于 S、资源类型一致、授予的操作覆盖 o、授权及引用结构按既有生命周期规则有效。

- 候选来源：ALL、任意实例上的原授权（准入无目标定位，不做闭包展开），或**结构有效的上下文子行**；不展开所有后代，不枚举每个实例做最终检查。
- `PERM_MUTEX` 固定延后（本用途不做跨实例或同实例的最终冲突判定）——同实例真互斥时准入可 MAY_ENTER、由业务拒绝；结果与证据日志不得将「未检查」写成「通过」。
- `depend_on` 只核结构：批量确认父行同租户、同角色、存在、未按现有规则失效、为合法主行且无嵌套非法结构。**只证明结构，不评父条件、不猜父操作、不伪造父 matchedPermissionIds**。候选标 `CONTEXT_DEFERRED`，业务必须传真实父上下文。
- 来源语义：MANUAL／AUTO_DEP／AUTHORITY_ROOT 等来源按真实覆盖参与，无来源特权；不同条件／角色／来源的授权保持独立，存在一条无条件来源不能被另一条失败条件覆盖（OR 分支独立保留）。
- 条件为 CEL 表达式（T-ACCESS-175）：可下发的条件（只引用 `request.*`）由网关用同一份共享运行时本地求值，其余由服务端在线评估（T-ACCESS-176）；`gatewayEvaluable=false` 表示需要远端评估，不表示通过；条件缺失／停用／表达式非法是不可用分支，不能变成无条件。
- 准入候选收集（`AdmissionExecutor.collectCandidates`，网关快照构建）批量核公共条件的可用状态（内联条件随授权行，不读条件表），已知坏条件行从候选中排除并记录诊断；有效规则保留条件身份与编译结果（供快照给出可下发属性并下发规范化文本），不按当前 IP／时间筛除。不评估的原始行读取（`listRawFacts`）保持既有口径（T-ACCESS-057，2026-09-27 确认）。
- 准入的冲突证据日志沿现有冲突事件范围，仅给实际产生的证据标注 `OPERATION_ADMISSION`（`CONFLICT_DETECTED` 日志的 `authorizationStage` 字段），不新增逐次成功／拒绝日志；结果/TRACE 不将未执行的 PERM_MUTEX 记为通过（T-ACCESS-057，2026-09-27 确认）。
- 在相同事实版本、操作定义、时刻和可信环境下，最终同操作的合法访问不会仅因「没有类型级授权、不同实例冲突、网关没有父运行时上下文」被准入提前拒绝（时间边界和并发授撤另测，非跨进程一致性承诺）。

<a id="contract-section-25-4"></a>
### 25.4 读取来源与新快照安全边界

新 OPERATION_ADMISSION 的操作要求与覆盖定义**固定用新鲜数据库类型目录**（在线判定与快照构建同一算法、同一来源）：解析 required operation 及其覆盖操作（按蕴含边闭包，§12.1 操作覆盖语义）不从清单评估结果或旧网关快照推导（定案时的对照目录——L1 60 分钟／L2 120 分钟操作目录缓存——已随 T-PERM-113 退役，普通判定自此同口径新鲜库读）。事实中的授权／角色／条件仍按各自既有来源与失效边界（读取来源按执行器入口固定，见[引擎实现 §3](engine/implementation.md#permission-query)）。

准入配置错误优先于 NO_ROLE：空角色集仍核查要求及新鲜操作目录，要求有效才返回 NO_ROLE。目录检查限于当前要求：启用映射缺操作引用、引用的操作不存在或编码为空、所属类型不可解析、引用为 API 类型操作时报 20071；与当前要求无关的操作缺失（绕过写入口守卫的存量脏数据）不牵连该要求（T-ACCESS-172 起操作以 ID 引用，不再有位值/掩码形状可损坏）。普通鉴权保持既有主体短路（T-ACCESS-057，2026-09-27 确认）。

**写侧约束与存量异常（T-PERM-098；T-ACCESS-172 去位掩码后收窄）**：操作以 ID 引用，单比特准入已随位掩码退役，准入的目录核查收窄为映射引用完整性——检查面与 20071 触发条件见上段。在线调用阻断当前要求；构建路由表或候选快照时任一启用路由要求触发此故障即整份构建失败，不发布部分快照。故障信封不缓存，网关回源失败按既有 503 语义处理。未登记/停用服务的空快照和未知主体不构建候选的既有边界保持不变。

新准入把业务操作覆盖转换为快照候选，依赖关系已变——**不能沿用旧快照约 30 秒的配置安全结论**。**T-ACCESS-060 边界重推导（2026-09-28，按新准入实际依赖面实核；同日外评修正算式：`generatedAt/expiresAt` 在构建完成后才计算，事实读取→`generatedAt` 之间的构建耗时使事实年龄继续增长，须计入）**：快照构建读源＝事实族（EFFECTIVE_ROLES／ROLE_PERM_SNAPSHOT／TYPE_VALUE／TYPE_CODE／CONDITION_RULES／ROLE_MUTEX_RULE，经引擎 L2_ONLY 目录，启动校验锁有效 TTL≤10s）＋操作定义（新鲜库读，T-ACCESS-057）＋路由映射与服务配置含代次复读（新鲜库读；T-ACCESS-175 起装配器不再直读条件原文，只少不多）；最坏陈旧＝事实族 L2 陈旧(≤10s)＋构建耗时(≤5s，有效快照受网关回源截止 5s 约束——超时构建被网关放弃，不产出可用快照)＋快照有效期(SNAPSHOT_TTL 15s，网关按服务端 expiresAt 门禁命中、L1 TTL 15s 仅作丢失广播兜底)≤**30s＝30s 目标压线达标（0 余量——任一常量调大即越界）**。方程由 `PermCacheBoundaryValidator`（上游 L2＋快照有效期≤30s，调大任一常量启动失败；该方程锁住 25s 基线，构建耗时 5s 由网关侧方程承载）与网关 `GatewayCacheBoundaryValidator`（L1≤15s＋回源截止≤5s）双层锁定。即便采用新鲜操作定义，广播＋TTL 仍不是零延迟强一致。专用短 TTL／版本化业务操作缓存为备选（须重做安全边界证明，非默认）。

失效面（§8.5 矩阵，T-ACCESS-060 收口）：授撤/角色归属/AUTO_DEP 经 markRoles/markUsers 广播（网关只动候选层：含角色维度的广播按租户清、仅用户维度的按用户精确清；路由表与主体无关、不动）；**条件同 ID 改规则/启停/删除经 `markConditions` 通道由 `PermissionChangeAspect` flush 统一反查——「引用条件的授权类型→该类型所需操作→映射服务」安全超集（不沿旧授权资源=API 资源联接；管理页全自动覆盖，N19；内联条件随授权行，经 markRoles 覆盖，T-ACCESS-175）**；**涉及 `ROLE_MUTEX` 的规则 create/update/remove 经 `markConflictRules` 即时失效 `ROLE_MUTEX_RULE` 并按租户级广播（`tenantWide`，网关整租户两层清理；T-ACCESS-175）；纯 `PERM_MUTEX` 变更仅登记可见范围清理、不广播网关**；操作定义/覆盖变更按「类型→所需操作→映射服务」超集广播（T-ACCESS-058 形态）；映射写路径与服务启停同事务代次 +1 并广播 serviceCodes（网关清理该服务的路由表，并联动清理该服务下全部用户的候选——新增路由后旧候选缓存会漏掉新操作而误拒，T-ACCESS-181）。错误信封（20070/20071）不缓存——部署错位窗口内每请求回源 503 即哨兵（2026-09-28 拍板：不加错误负缓存；空路由快照是唯一可缓存负形态）；「临时强制在线」灰度开关不落地（无现实需求触发，N23 以既有机制演练验收）。

<a id="contract-section-25-5"></a>
### 25.5 路由匹配与歧义规则

匹配 `service＋method＋规范化路径` 时（路径先经共享 `normalizedPath` 规范化，查 `perm-common` 的 `AdmissionRouteTable`——网关本地判定与在线判定是同一份实现），**从该服务完整的已启用路由集取全部命中**（完整配置优先，不能按用户权限挑较弱规则）：

| 匹配情况 | 行为 |
|---|---|
| 无注册匹配 | 拒绝；不能因用户有 ALL 而放行未注册路径（reason=`API_NOT_REGISTERED` 同 §18.3 语义） |
| 多匹配但业务要求相同 | 去重为一个要求，记录实际路由来源 |
| 多匹配要求不同 | **20070 `ADMISSION_REQUIREMENT_AMBIGUOUS` 配置故障阻断**（设计 token `AMBIGUOUS_REQUIREMENT`）：不隐式 OR／AND，不把 matchOrder 偷改为安全优先级 |
| 引用损坏／未知新协议 | **20071 `ADMISSION_CONFIG_FAULT` 配置故障阻断**（required_operation_id 悬空、操作定义缺失、路径模式不是精确路径或前缀加 /**、schemaVersion 未知等；网关→终端 503，不伪装普通用户无权限） |
| 要求明确但无准入资格 | 正常准入拒绝（decision=DENY + reason，§25.6）；网关对终端沿现行 403 协议 |

例：`/reports/** → VIEW` 与 `/reports/export → EXPORT` 同时匹配时，不能因为用户只有 VIEW 就从快照中漏掉 EXPORT 规则从而只看到较弱要求。已确定的公共／认证白名单维持独立；**没有 requiredPermission 绝不自动等于公共路由**。复合多权限最终 AND／OR 留在业务实现，本轮不建设通用接口策略语言。

写侧守卫（随 T-ACCESS-058 落地）：保存映射时校验登记 API、服务维护权、租户、业务操作有效性（操作必须属于选定类型）；操作引用被使用时删除须有明确守卫，先改绑／删除映射再删操作；软删、同步缺失、类型删除等间接路径经同一引用处置；**异常死引用阻断（20071），不能回退 VIEW 或任意操作**；操作覆盖改变即使 ID 不变也必须重算准入投影并失效。

<a id="contract-section-25-6"></a>
### 25.6 错误码与 reason 词表

| 载体 | 值 | 语义与出现面 |
|---|---|---|
| 数值码 20070 | `ADMISSION_REQUIREMENT_AMBIGUOUS` | 多条启用路由对同一路径要求不同——配置故障阻断；在线端点错误返回本码，网关本地检测对终端 503 |
| 数值码 20071 | `ADMISSION_CONFIG_FAULT` | 路由引用损坏／操作要求未知或损坏／映射路径模式不是受支持的形态／未知 schema——配置故障阻断；同上 503 语义，不猜默认操作 |
| reason（DENY） | `NO_ROLE`（准入） | 主体无有效角色 |
| reason（DENY） | `NO_CANDIDATE` | 无覆盖候选（新增词表 token，§20.2） |
| reason（DENY） | `CONDITION_NOT_MET` | 有候选但条件均不通过；准入不能报告已计算实例冲突 |
| 网关→终端 | 403 信封 | 准入拒绝（正常判定结果，沿现行网关 403 协议） |
| 网关→终端 | 503 | 配置故障／快照不可用且回源失败（fail-closed 技术错误，沿现行失联兜底形态；不伪装用户无权限） |

两层响应语义（T-ACCESS-056，2026-09-27 确认）：「技术错误 503」定义为**网关→终端层**；access-service 在线端点的错误（20070/20071）维持现行统一信封（HTTP 200 + body 数值码），网关按「响应非成功即 fail-closed」消费，不依赖 HTTP 状态码分流。两码已落 `AccessErrorCode`（20070/20071，Javadoc 指向本章）；20071 由 T-ACCESS-057 的准入操作核查抛出并经接口层映射，路由歧义与协议检查随 T-ACCESS-058/059 接线。

快照容量越限属于技术故障：access-service 返回 HTTP 500 + `99999 SYSTEM_ERROR`，网关按既有失败关闭链路处理；不映射为普通准入 DENY，也不裁剪 routes/candidates 后返回成功。限额及计量口径见 [EngineLimits 实施清单](engine/implementation.md#implementation-query-observation-plan)（快照容量边界 `maxSnapshotRoutes`/`maxSnapshotBytes` 为保留边界持续硬拒绝——T-ACCESS-181 起对两层快照分别计量：路由条数上限在两层的构建里都按服务启用路由条数检查，载荷字节上限两层各自计量；快照装配内部的旧执行预算项已随 T-PERM-115 退役为观测，见[查询观测边界](access-service-architecture.md#query-observation-boundary)）。

<a id="contract-section-25-7"></a>
### 25.7 服务迁移门槛

<a id="completed-export-ownership"></a>
**已完成导出产物（T-ACCESS-112，2026-10-17 确认）**：报表示例在提交及后台执行时检查源报表 EXPORT；成功生成的产物归原提交者领取。之后源报表 EXPORT 被撤销，不撤回已生成产物的领取资格。`export/status` 继续经过接口准入和可信身份校验，严格核对任务 tenantId 与 userId；他人或他租户与不存在同响应。不在领取时重新检查源报表 EXPORT，不因源权限撤回删除产物。此例外仅覆盖已生成产物，不允许执行前沿用提交时许可，也不允许其他业务读取跳过最终检查；任务本身的存活范围不因本规则延长。

服务接入操作准入的**资格 =「最终检查的代码位置＋反向拒绝测试」**，不是一个 `businessChecked=true` 配置：没有逐路由证明（业务服务内实际目标完整鉴权代码位置明确、且存在「无权限时确实拒绝」的反向测试）的服务不启用接入。

业务入口最终检查口径（逐路由落地，example-service 先行，T-ACCESS-061）：

| 业务入口 | 完整检查 |
|---|---|
| 查看／预览／下载／导出／签发链接 | 实际资源＋对应操作，允许后才返回数据或可访问地址；已完成导出产物按本节限定的独立领取规则处理 |
| 独立批量 | 每个目标一个 DECISION 项；全拒还是返回允许子集由业务明确决定，**不能任一允许放行整批** |
| 列表／搜索 | 权限范围或完整批量结果落实到返回数据；过滤／分页／total 同口径 |
| CREATE | 最终 TYPE_LEVEL；实例准入不能授予类型创建权 |
| 上下文子权限 | 提供真实父资源、父操作和环境，业务引擎验证父授权记录绑定；无父／错父拒绝 |
| 异步作业 | 明确提交与实际执行／取数的鉴权时点；不沿用提交许可跳过执行检查。成功产物的领取按本节独立归属边界处理 |
| 直连／内部调用 | 同样验证可信身份并执行最终检查；不能依赖「只能从网关进入」的假设替代业务门禁 |

主体／租户取自可信认证链，实际操作对象从业务请求及业务解析得到；不能检查 A 却按另一参数读取 B。继承模式与产品约定显式对齐：**菜单后代可见不能推导默认 SELF 的 check 已打开祖先**。权限服务自身的认证／内部调用链保持独立，不因新准入而递归调用自己的准入端点。服务上线/更新采用服务级暂停恢复（暂停入口→确认逐路由最终检查→发布或更新映射→全节点确认并清旧缓存→恢复；见服务暂停恢复手册）。旧模式字段与旧库迁移程序均已退出，不再执行“切模式”操作。

**T-ACCESS-061 落地记录（2026-09-28，example-service 先行）**：

- **参考路由族**（`ReportController`，示例资源族=EXAMPLE 报表）：`/api/example/report/view`（实际资源+对应操作）、`/batch-view`（独立批量逐项 DECISION，任一允许不放行整批）、`/list`（`query-resources` 范围过滤+分页 total 同口径）、`/create`（TYPE_LEVEL，resourceCode=null——实例准入不授予类型创建权）、`/sub-view`（depend_on 子权限真实父上下文，引擎验证父授权绑定）、`/export/submit`+`/export/status`（异步作业提交与执行时点各自鉴权——执行时点重查同一目标，提交后撤权→作业终态 DENIED）；既有 `/api/example/demo/hello` 的最终检查定位=身份头存在性（无资源目标的问候接口）。逐路由反向拒绝测试=`ReportControllerTest`，HTTP 层反例=`ReportControllerValidationTest`（迁移资格载体，用例以测试类为准）。example 内的参考路由族为过渡保留，迁出安排见[服务设计](services/example-service.md#report-probe-transition)；上表的最终检查口径不随载体变化。
- **检查客户端形态（用户拍板 2026-09-28）**：业务服务消费 `perm-client-spring-boot-starter`（Feign）调 `auth/check`/`auth/batch-check`/`auth/query-resources`；服务认证=per-service 凭证（固定配置经 SDK 拦截器注入，显式重载按本次参数发头），租户由凭证派生；example 共享多租户部署，按网关验签租户选择 `example.permission.tenant-credentials` 中的独立凭证，并通过 SDK 显式请求头重载发送；无映射立即拒绝，不回落固定凭证；主体恒取自可信认证链（已验签 `X-User-Id`），请求 DTO 不携带主体/租户字段。e2e 子进程拓扑注意：access/gateway 子进程须 `--perm.client.enabled=false`（e2e 共享类路径经 example→starter 传染，非消费进程显式关闭）。
- **业务最终拒绝响应形态**：example 域信封 30004（HTTP 200，与网关准入 403 形成层次区分——同一请求两层可区分）；鉴权服务不可用=fail-closed 30005（信封非 200/data=null/传输异常一律拒绝，不 stale-allow）。
- **runbook 与演练**：`docs/ops/runbook-service-mode-switch.md`（接入资格核对、暂停恢复与运行库盘点）；演练证据=`ExampleBusinessFinalCheckE2EIT` 的服务暂停/恢复用例（暂停→空快照 403→恢复并更新配置代次→30 秒内放行，恢复以库为准）。

<a id="contract-section-25-8"></a>
### 25.8 验收用例分配（N01~N30，设计 §10.3）

方案 A 补充矩阵 N01~N30 的验收面归属（与各卡 acceptance 一致，权威=设计 §10.3 归属列与各任务卡）：

| 卡 | 用例 |
|---|---|
| T-ACCESS-057 | N02/N03/N06~N10/N13/N20（准入阶段）；N04/N05 准入半边（PERM_MUTEX 短路边界）；N12 本地×在线一致性移交 059 |
| T-ACCESS-058 | N16/N17/N18 |
| T-ACCESS-059 | N11/N12/N14/N15/N21/N22/N28 |
| T-ACCESS-060 | N19/N21/N23 |
| T-ACCESS-061 | N01/N04/N05/N24/N25/N26/N27（业务半边实测） |
| T-ACCESS-062 | N29/N30 |
| T-ACCESS-176 | N11/N12 的条件分支半边（可下发条件网关本地 CEL 求值、不可下发条件回源、`conditionId` 为空的内联条件不放行；跨服务证据=`ExampleProtectedApiE2EIT` 的条件求值步骤，以网关本地判定四态计数为观测面） |

<a id="contract-section-26"></a>
## 26. 平台运营与租户生命周期

设计权威：[租户生命周期](tenant-lifecycle.md)。以下全为 POST + JSON，响应统一 `R<T>`，所有 ID 为内部正整数。平台认证域独立于租户原生、OAuth2、服务凭证与内部互信；除平台验证码、登录、登出外，必须携带平台 Bearer 令牌。平台运营不代客户维护业务数据；唯一凭据恢复例外是可审计地重置最初租户首管理员密码。

### 26.1 平台认证与账号

| 路径（均以 `/api/access/` 开头） | 请求 | 响应 data |
|---|---|---|
| `platform-auth/captcha` | `{}` | `{captchaId,image}` |
| `platform-auth/login` | `{username,password,captchaId,captchaCode}` | `{accessToken,expiresIn,account:PlatformAccountResp}` |
| `platform-auth/me` | `{}` | `PlatformAccountResp` |
| `platform-auth/logout` | `{}` | null |
| `platform-auth/change-password` | `{oldPassword,newPassword}` | null；旧会话失效 |
| `platform-account/page` | `{pageNum?,pageSize?}` | `PageResp<PlatformAccountResp>` |
| `platform-account/create` | `{username,name}` | `{account,initialPassword}` |
| `platform-account/update` | `{id,name}` | null |
| `platform-account/update-status` | `{id,status:0或1}` | null |
| `platform-account/reset-password` | `{id}` | `{password}` |

`PlatformAccountResp={id,username,name,status,forceResetPwd,createdAt,updatedAt}`。账号名最多 64 字符，名称最多 128 字符。新账号及重置密码使用随机初始密码，仅本次响应返回，强制改密；强制标记账号仅可访问自身认证／改密端点。新密码 8–32 位且含字母、数字，UTF-8 字节长度不超过 72（超限 `10013 PASSWORD_TOO_LONG`，T-PERM-110），强制改密还要求与当前密码不同。停用、重置和自助改密使旧平台令牌代次失效；最后一个启用的平台管理员不能被停用；保护只按数据库启用状态计数，临时登录失败锁定不计入。重置在数据库与审计提交后解除该账号临时登录失败锁定。

平台验证码与登录入口先经限流，登录先判锁再验密（[§6](#contract-section-6)，T-ACCESS-182）：超限 HTTP 429 + `10912` + `Retry-After`，限流器无法判定 HTTP 503，被拒请求不消费验证码、不写平台失败审计。校验顺序为验证码 → 临时锁定 → 加载账号并验密 → 停用检查：锁定期内无论密码对错返回 `10004`，不加载账号、不比对密码，也不再推进失败计数；停用（`10003`）仍只在密码正确后披露。失败次数达到锁定阈值时，计数键的过期时间重置为完整的锁定窗口。

平台账号重置的并发拒绝与交付边界见[重置并发契约](#password-reset-concurrency)。

### 26.2 租户运营

| 路径（均以 `/api/access/` 开头） | 请求 | 响应 data |
|---|---|---|
| `tenant/page` | `{pageNum?,pageSize?,keyword?}` | `PageResp<TenantResp>` |
| `tenant/detail` | `{id}` | `TenantResp` |
| `tenant/create` | `{code,name}` | `{tenant:TenantResp,adminUsername,initialPassword}` |
| `tenant/update` | `{id,name}` | null |
| `tenant/update-status` | `{id,status:0或1}` | `TenantResp` |
| `tenant/reset-admin-password` | `{id}`（租户 ID） | `{username,password,userStatus}`（原始管理员当前账号状态） |

`TenantResp={id,code,name,status,adminUserId,accessState,createdAt,updatedAt}`；`accessState` 为 `ENABLED / DISABLED / UNAVAILABLE`：运行时记录与数据库事实一致时为前两者；Redis 不可读、记录处于预阻断或与数据库状态／代次不一致时显示未就绪；键缺失或记录无法识别时给出数据库状态（读路径按需回源）。编码不可修改、不可复用，无租户删除端点。首租户与其他租户一样自由指定编码。开通使用统一模板，在同一事务内创建注册表、标准种子、管理员与权限图、审计；成功后返回一次密码。开通响应丢失时先查询编码，再重置凭据恢复交付，不能盲目认为数据库未提交。

首管理员重置与租户内重置共用目标用户的[非等待锁](#password-reset-concurrency)。首管理员重置只改密码并强制改密、撤销其会话、解除临时登录失败锁定；不恢复状态或角色，原账号已删除则拒绝。停用成功后阻断新请求／任务，恢复要求用户重新登录。Redis 发布失败返回 503（`11113`），此时数据库可能已提交；Redis 中残留行锁内写入的预阻断记录，访问状态显示未就绪，读路径按数据库已提交事实判定，巡检随后用已提交事实替换该记录。刷新详情核对登记状态与访问状态。

### 26.3 平台审计与错误

`platform-audit/page` 请求 `{pageNum?,pageSize?,targetTenantId?}`，返回 `PageResp<PlatformAuditResp>`；响应字段为 `{id,operatorId,operatorName,targetTenantId,targetType,targetId,action,outcome,summary,requestId,ipAddress,createdAt}`。平台审计独立存储，成功关键数据库写入与审计同事务。进入管理编排的失败尝试在主事务结束后经平台专用切面独立记录（`@OperationLog` 自 T-ACCESS-164 起只标注三个平台写入口，租户侧操作日志已移除）；门禁结果未确认记 PENDING，明确失败记 FAILURE，审计不可用不覆盖原拒绝原因。密码、哈希、密钥与完整请求体不入日志。

分页默认 20，最大 200，沿用 `{items,total,pageNum,pageSize,hasNext}`。业务错误仍使用统一信封；认证失败 HTTP 401，强制改密和租户停用 HTTP 403，门禁未知或故障 HTTP 503；平台验证码与登录入口限流超限 HTTP 429（`10912` + `Retry-After`）、限流器无法判定 HTTP 503（[§6](#contract-section-6)）。

| code | 含义 |
|---|---|
| 10011 | 强制改密的新密码与当前密码相同 |
| 10012 | 租户用户必须先完成首次改密 |
| 10013 | 新密码 UTF-8 字节长度超过 72 上限 |
| 11101 / 11102 | 平台账号不存在 / 用户名已存在 |
| 11103 | 不得停用最后一个启用平台管理员 |
| 11104 | 平台账号必须先完成首次改密 |
| 11110 / 11111 | 租户不存在 / 编码已存在且不可复用 |
| 11112 | 租户已停用 |
| 11113 | 租户门禁未就绪或不可用 |
| 11114 | 数据正在被其他请求处理：事务锁等待超时（HTTP 409，见 §2.6 事务锁并发繁忙） |
| 10912 | 认证入口限流：平台验证码或登录超限（HTTP 429 + `Retry-After`，见 §6） |

<a id="contract-section-26-4"></a>
### 26.4 租户门禁回源（内部端点）

| 路径 | 请求 | 响应 data |
|---|---|---|
| `/internal/tenant-gate/resolve` | `{tenantId}` | `{tenantId,status,sessionEpoch,gateRevision}` |

供 Gateway 在门禁记录缺失、无法识别或处于预阻断时回源（T-ACCESS-167）：读取数据库已提交的租户状态、会话代次与门禁代次（`status` 为 `ENABLED` 或 `DISABLED`），并按门禁代次条件回填 Redis。本端点不在 `/api/access` 命名空间下、不进入网关路由表，不经平台认证，只接受携带内部密钥的纯服务调用：无密钥、密钥错误或附带未签名用户身份头均 HTTP 403；请求上下文按匿名绑定，不建立用户或服务身份。租户不存在或已删除时返回业务信封 `11110`，调用方按门禁未就绪处理。协议与故障语义见[租户生命周期](tenant-lifecycle.md#redis-gate)。

## 附录 A. 接口与前端 API 一一对照表（管理面家族）
| 后端接口 | 前端 `user-manage.ts` 函数 | 状态 |
|----------|-----------------------------|------|
| `POST /api/access/user/page` | `getUserPage` | 🔧 |
| `POST /api/access/user/member-candidates` | `getMemberCandidates`（T-FE-015 已接入） | 🔧 |
| `POST /api/access/user/create` | `createUser` | 🔧 |
| `POST /api/access/user/update` | `updateUser` | ✅ |
| `POST /api/access/user/delete` | `deleteUser` | 🔧 |
| `POST /api/access/user/enable` | `enableUsers` | 🔧 |
| `POST /api/access/user/reset-password` | `resetUserPassword` | 🔧 |
| `POST /api/access/org/tree` | `getOrgTree` | ✅ |
| `POST /api/access/org/page` | `getOrgPage` | ✅ |
| `POST /api/access/org/users` | `getOrgUsers` | ✅ |
| `POST /api/access/org/create` | `createOrg` | 🔧 |
| `POST /api/access/org/update` | `updateOrg` | 🔧 |
| `POST /api/access/org/delete` | `deleteOrg` | 🔧 |
| `POST /api/access/user-org/list` | `getUserOrgs` | ✅ |
| `POST /api/access/user-org/assign` | `assignUserOrgs` | 🔧 |
| `POST /api/access/user-org/remove` | `removeUserOrg` | 🔧 |
| `POST /api/access/user-org/set-primary` | `setPrimaryOrg` | 🔧 |
| `POST /api/access/user-role/view` | `getUserRoles` | 🔧 |

合计: 18 项接口 (13 🔧 + 5 ✅)。原 `/api/access/user-role/assign`、`/api/access/user-role/revoke` 两行已随 T-ADMIN-024 端点删除移除（前端 `assignRole`/`revokeRole` 已随 T-FE-015 联调 2026-08-31 切换至 `/api/access/user-role/assign|revoke` items[] 契约）；`/api/access/role/list` 行已随 T-FE-058 端点退役移除（前端 `getRoleList` 删除，用户详情面板角色候选迁 `role-manage.ts` 的 `/abstract-role/list`）；api-gap-analysis.md "已核对接口汇总" 2026-06-21 归档至 `docs/archive/2026-06-21/`（其时点 16 个 🔧 已由 admin-service 实现，当前实数 13）. 另：后端 `OrgTreeConfigController` 存在 `/api/access/org-tree-config/{page,create,update,detail,delete,set-default}` 六端点（前端仅消费 `page`，已随 T-FE-015 注册 Gateway），本契约未展开登记——待树配置管理 UI 立项时补 §8.x 契约段（登记项，T-FE-015 联调发现）.

## 附录 B. 已对齐接口汇总（管理面家族，✅ 5 项）
| # | 接口 | 来源 record | 备注 |
|---|------|-------------|------|
| 1 | `POST /api/access/org/tree` | `OrgQuery` | **已对齐（T-ADMIN-021 全字段落地：operationCode + treeConfigId + includePositions + 响应 `{ items }` 包装）** |
| 2 | `POST /api/access/org/page` | `OrgPageReq` | 含 `orgId` 子树筛选; 已对齐 |
| 3 | `POST /api/access/org/users` | `IdReq` | 前端 mock 入参字段名为 `orgId`, 待 Phase 2 调整为 `id`; 响应已收编 `{ items }` 包装 (T-ADMIN-027) |
| 4 | `POST /api/access/user/update` | `UserUpdateReq` | 已对齐 |
| 5 | `POST /api/access/user-org/list` | `IdReq` | 已对齐; `{ items }` 包装已收编 (T-ADMIN-027) |

## 附录 C. 合并源对照（T-ACCESS-040）

| 总册章节 | 原《Permission Center 外部 API 契约》 | 原《Admin Service 对前端 API 契约》 |
| --- | --- | --- |
| §1 设计目标与接口分层 | §1 / §2 | 头部定位注记 |
| §2 通用协议 | §3（3.1~3.5） | §1（→2.6） |
| §3 动词规范 | §4 + §6.10.1 | — |
| §4 门禁规范 / §5 本地投影 | — | §2 / §3 |
| §6 auth | — | §8 |
| §7 user | §5.2（abstract-user 行） | §4.1 |
| §8 org | — | §4.2 + §4.3 |
| §9 menu | — | §4.6 |
| §10 role | §5.2（abstract-role）+ §5.5（user-role 行）+ §6.10.2 + §6.10.3 | §4.4 + §4.5 |
| §11 grant | §5.5 + §6.4 + §6.5 + §6.5.1 + §6.5.2 | — |
| §12 resource | §5.3 + §5.4 + §5.6（dependency）+ §6.9 + §6.10.4 | — |
| §13 type | §5.1（type-definition）+ §5.3（operation 行） | — |
| §14 domain | §5.1（biz-domain）+ §5.6（domain-config） | — |
| §15 rule | §5.6（condition + conflict） | — |
| §16 audit | §5.8 + §6.10.6 | 租户旧审计章节已随 T-ACCESS-164 改写为平台审计与本地日志留痕 |
| §17 platform | §5.8（system-config） | §4.7 |
| §18 engine | §5.7 + §6.1 + §6.2 + §6.2.1 + §6.6 + §6.7 | — |
| §19 sync | §6.2.2~§6.2.2.6 + §6.3 + §6.3.1 | — |
| §20~§23 + 附录 A/B | §7~§10 / §9 | 附录 B / §5~§7 / 附录 A |

> 正文中的「原册 §X.Y」字样指旧两册的历史章节锚点（合并源文件保留原位可解析，frontmatter 已标 superseded）。
