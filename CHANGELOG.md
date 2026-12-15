# Changelog

本文件记录 AccessMesh 的对外版本变更（[Keep a Changelog](https://keepachangelog.com/zh-CN/1.1.0/) 体；版本语义遵循 SemVer）。内部开发历史与任务口径以 [docs/README.md](docs/README.md) 归档记录为权威，不在此回溯补写。

## [Unreleased]

### Added

- **标准 OAuth2/OIDC 协议端点（T-ACCESS-183）**：access-service 新增按租户路径区分的标准协议端点 `/oauth2/{tenantCode}/**`（OIDC 发现文档、JWKS、`authorize`、`token`、`revoke`、`introspect`、`userinfo`），由 Spring Authorization Server 承载，支持 `authorization_code` + PKCE、`client_credentials` 与 `refresh_token`，访问令牌与 ID 令牌改为 RS256 签名（平台共享多 `kid` 密钥，私钥经环境变量或 PEM 文件注入、不落库）。授权与同意记录保存在 PostgreSQL，刷新令牌轮换且整条链有绝对期限，授权码重放或被别的客户端拿去兑换会作废授权码与已签令牌，撤销走 Redis 黑名单并与自省联动，`token` 端点接入防爆破限流。机密客户端刷新必须带密钥，公开客户端凭 `client_id` + `refresh_token` 刷新、凭 `client_id` + `token` 撤销；userinfo 的资料按 OIDC 范围分档返回。同一 `state` 的同意提交按授权记录行锁串行；客户端可以撤销自己的 ID 令牌；userinfo 对已到期的访问令牌一律拒绝；存储读不到可信结果（含等锁超时）时全部协议端点统一回 HTTP 503。本版只落协议核心：网关路由、浏览器会话桥接与资源方验签切换随 T-ACCESS-184 接入，既有 `/api/access/auth/oauth2/*` 端点不变。

- **条件表达式实时校验端点（T-ACCESS-175）**：新增 `POST /api/access/permission-condition/check-expression`（请求 `{expression}`，响应 `{valid, gatewayEvaluable, normalizedExpression, reason}`），与写入口同一套 CEL 编译规则但不落库，供条件页与授权页内联条件输入时实时校验；在 Gateway 归入 `gateway.permission.authenticated-only-paths`（须已登录且过租户门禁，免操作准入快照校验，不进匿名白名单）。

- **CEL 条件双模式编辑器（T-ACCESS-176）**：管理台条件页表单与授权弹窗的内联条件区改用共享编辑器 `ReCelConditionEditor`。基础模式按条件项填表——日期范围、时间范围（开始晚于结束即跨午夜）、星期、IP 白名单与黑名单，条件项之间选「全部满足」或「任一满足」——自动生成规范 CEL，生成的表达式与服务端规范化文本同形，保存后重新打开能原样解析回表单；高级模式直接输入表达式，带变量与函数说明，输入时实时校验并显示是否可下发网关。基础模式存在未填完的条件项时不覆写已有表达式，提交前由编辑器完整性校验拦截并提示。

- **网关本地判定计数（T-ACCESS-176）**：Gateway 新增指标 `gateway.perm.local-decision{decision=ALLOW|FALLBACK|DENY|CONFIG_FAULT}`（管理端口 `/actuator/metrics/gateway.perm.local-decision`），用于观察准入判定落在网关本地与回源在线判定的分布；`CONFIG_FAULT` 增长表示路由歧义、未知协议版本或快照时效校验失败。

- **操作覆盖关系配置界面（T-ACCESS-174）**：管理台资源与操作定义页新增「操作覆盖关系」面板，按资源类型查看、新增与移除操作覆盖边，调用 T-ACCESS-172 的 `operation-permission/implication/{list,add,remove}`（成环 20083、重复边 20084 给出专用提示）；操作表新增「覆盖」列展示该操作的直接覆盖关系。

- **操作蕴含边接口（T-ACCESS-172）**：新增 `POST /api/access/operation-permission/implication/{list,add,remove}`——操作覆盖关系改由同类型 `operation_implication` 有向无环图表达（写时禁环：成环/自环/互相覆盖 20083、重复边 20084）；资源类型创建时随 CRUD 预置 `UPDATE/DELETE → VIEW` 蕴含边，自定义操作默认无出边、由管理员显式配置。

- **example 有界快照与本人定时任务（T-ACCESS-141/143/142）**：UTC 分钟 cron、手动键重放、执行时行列权限重查、稳定字段引用、三次有界技术重试、attempt 防旧结果覆盖和重启恢复。CSV 结果最多 1,000 行/1 MiB，保存 7 天，按本人归属领取；后台不携带用户 IP。提供完整联合 API 场景、导出脚本及可执行 JAR 验收。

- **example 普通用户行列验收（T-PERM-036）**：真实授权、导入与 SQL 链路验证行列四态、撤权重授、盲写与混合回滚、跨报表字段身份、动态地区配置和同编号/请求号的双租户隔离。

- **example 持久化 CSV 导入（T-ACCESS-138）**：有界整批校验、字段编辑权与行 ALL 检查，按原文件摘要/来源报表/操作者绑定 UUID 请求号。重复提交不重复入库，撤销保留请求号与字段身份，跨块错误整体回滚；重启后批次与记录保留。

- **example 动态 SQL 行列权限（T-ACCESS-140）**：新增策略版本配置、授权字段目录、列表/详情/批量查看和备注修改。查询在 SQL 中落实行范围与列投影，隐藏字段不能用于筛选排序；批量修改原子回滚，策略/目录/范围版本竞争拒绝旧请求。支持配置扩展地区范围、SQL 参数及时间预算。

- **example 元数据与可靠资源发布（T-ACCESS-139）**：新增报表、字段、范围元数据及发布管理 API；字段身份不复用，类型按用途隔离。冻结事件同事务保存并有界重试；资源纯增量同步支持严格重放确认。提供保留旧探针路由的完整声明和可重复接入脚本。


- **独立平台运营与租户生命周期**：平台账号独立认证、同权账号管理与审计；通过统一事务模板开通租户，随机初始密码一次交付，支持名称维护、停用／恢复及受审计的首管理员凭据恢复。平台不代客户管理内部业务。

- **OAuth2 公开客户端与授权确认**：客户端可登记 PUBLIC，强制 S256 PKCE 且不使用 secret；新增最小同意/拒绝页，复用平台登录及服务端预览核验。CONFIDENTIAL 保持密钥校验；回调根路径不再匹配任意路径，非根路径段前缀规则保留。
- **管理台日常入口**：新增服务凭证签发/停用/删除/有效期管理、同步已应用状态页面；首页展示真实会话信息，授权草稿按账号/租户/角色/资源类型暂存，重新登录后提示恢复而不自动提交。同步页面明确不代表最近一次尝试成功，失败取证依赖调用响应与本地日志。
- **工程验证入口**：前端 lint/typecheck/Vitest/已登记 DTO 字段对账进入 CI；增加实际耗时记录与 `tools/build.ps1` 上游 install 构建入口，错误码索引由测试对照枚举。

- **权限引擎可观测性与独立管理端口（T-PERM-094）**：access-service 引入 actuator+Prometheus 端点（同 Gateway 形态）：health/info/prometheus/metrics 仅经独立管理端口提供（默认 `9101` 回环绑定，`ACCESS_MANAGEMENT_PORT`/`ACCESS_MANAGEMENT_ADDRESS` 覆盖；主端口 9100 无任何 `/actuator/**`）。新增引擎指标 `access.query.stage`（选择×阶段×终态计数——scopeAll/无角色短路率观测载体）、`access.query.execution`（执行终态 Timer 含直方图 P50/P95/P99；`BUDGET_EXCEEDED` 单列容量信号，与技术故障分开告警）；指标口径与监控承载分配见 [engine/implementation §3.11](docs/design/engine/implementation.md)。compose `app` profile 的 access-service 补管理端口健康检查。

- **权限查询容量保护与候选加速（T-PERM-093）**：大批量稀疏候选按实测门槛选择索引，可通过服务端开关回退扫描；新增可配置的结构预算和协作式执行期限，超限返回整体技术失败，不截断事实或准入快照。默认限额与调整说明见 [R2 设计 §5.5](docs/design/r2-unified-query-and-admission.md#55-sql候选算法与预算)。

- **公告撤回端点与受众生命周期（T-ADMIN-029）**：新增 `POST /api/access/notice/revoke`（已发布 1→已撤回 2；撤回后受众不可读不可标已读、已读记录保留——重新发布已读延续）；新增错误码 **10402** `NOTICE_STATUS_CONFLICT`（严格状态机：对已发布重复发布、对草稿/已撤回撤回均拒绝，不做幂等 no-op）。`my-notices`/`read` 进 Gateway 白名单（普通用户自服务，服务层登录态+可见性校验；管理面七端点进 bootstrap 固定图+`ADMIN_NOTICE` 五档类型级授权——此前公告全族 8 端点因固定图零注册被网关 fail-closed 403，行为验证只能以门禁拒绝冒充）。公告能力已随 T-ACCESS-165 整体移除。
- **自动授权物化与共享推导（T-PERM-072）**：`apply-grant-plan` / manifest 发布 / 资源 DELETE 与 FULL 缺失删除 / 操作位与继承掩码变更 / 类型删除与所有权变更 / 角色删除六类写入口同事务触发按角色完整重算——MANUAL 实例主授权种子沿编译图逻辑闭包推导 AUTO_DEP 行（`grant_source=AUTO_DEP`、单 canonical 操作位、条件变体直传含 NULL 并存、完整事实键精确去重），desired 与 actual diff 落库，无来源自动行同事务回收（共享来源单源保留、末源回收；中间事实继续传播；独立 MANUAL 不受物化删除）；资源停用/恢复不改变传播（该传播口径后由 T-ACCESS-172 修订，见下方同日条目）。新增错误码 **20069** `OPERATION_REFERENCED_BY_GRANTS`（操作位变更/删除存在有效 MANUAL/AUTO_DEP 引用时整批拒绝，AUTHORITY_ROOT 基座不算用户引用）。角色删除级联回收全部有效授权行与 INLINE 条件孤儿（授权根随角色消亡，边界修订见 [历史定案原文](docs/archive/2026-09-26/decision-registry-before.md) 2026-09-21 行）。
- **独立依赖 manifest 发布通道与可选 SDK（T-PERM-071）**：新增 M2M 端点 `POST /api/access/integration/permission-manifest/full-sync`（服务凭证认证，所属服务发布依赖声明清单，逐项 RESOLVED/REJECTED 诊断）；SDK 新增 `perm-registration-spring-boot-starter`（静态 JSON 启动发布/动态 Provider 固定快照/显式资源前置与两步协调，默认关闭）；资源与清单发布引入发布源递增代次（平台按 scope 原子拒旧、同代次同指纹重试放行）。

### Changed

- **OAuth2 客户端授权类型写校验（T-ACCESS-183）**：创建或更新客户端时，`grantTypes` 为空、含已淘汰的 `password` 或其它不支持的类型、`PUBLIC` 客户端登记 `client_credentials`，一律返回参数校验 400。存量客户端行不改写：不受支持的类型在标准协议层不生效。

- **准入快照拆为两层、协议提版至 `schemaVersion = 4`（T-ACCESS-181，破坏性）**：合并快照端点 `interface-admission-snapshot` 由两个端点取代——`POST /api/access/auth/interface-admission-routes`（服务路由表，请求 `{serviceCode}`，与主体无关）与 `POST /api/access/auth/interface-admission-candidates`（用户准入候选，请求沿原三字段）。Gateway 的服务路由表按 `(tenantId, serviceCode)` 缓存一份、同服务所有用户共享，候选按 `(tenantId, subjectTypeCode, userId, serviceCode)` 缓存，不再为每个用户复制一份服务全部路由；路由表在写入缓存时编译为精确路径表加预编译 `PathPattern` 列表（`perm-common` 的 `AdmissionRouteTable`），Gateway 本地判定与 access-service 在线判定用同一份实现，匹配前先经共享 `normalizedPath` 规范化——带矩阵参数、重复或尾斜杠、非保留字符编码变体的请求得到与规范写法相同的命中集合，精确路由不再被 `;` 参数绕开而落到较弱的通配路由。**新旧版本不兼容，不支持混跑**：网关只认版本 4，升级与回滚都把 gateway 与 access-service 作为一批整批切换（取代 T-ACCESS-175 / T-ACCESS-176 条目里「先 gateway 后 access-service」的顺序与对版本 1、2、3 的兼容接收；见 [部署基线 §6](docs/ops/deployment.md#admission-snapshot-two-layers)）。同批变化：① 准入路由的 `pathPattern` 只接受「规范化精确路径」与「规范化前缀加尾部 `/**`」，其余写法（`*`、`?`、`{var}`、矩阵参数、重复或尾斜杠、非保留字符或小写十六进制的转义等）在保存入口拒绝（20071，手工新增/修改、`sync-v2` 与 bootstrap 同一生效点；请求里的每一行都校验，库里已有不合规写法的映射只改为停用同样被拒）；存量不符合的映射升级后会让该服务的路由表快照整份构建失败（网关对终端 503），升级前须按部署基线自查；② 网关缓存目录由 `gw:interface-admission-snapshot` 变为 `gw:interface-admission-routes`（15s / 4096 条）与 `gw:interface-admission-candidates`（15s / 50000 条），`accessmesh.cache.catalogs` 的覆盖键随目录名变化；③ 网关按路径放行的其余判定（`BrowserSessionFilter` 入口分类、`M2mCredentialFilter` 端点匹配、`TenantGateFilter` 强制改密放行、`PermissionFilter` 的 authenticated-only 清单与在线回源传参）与 access-service 的同款判定（匿名公开路径、平台端点与 M2M 判定、凭证白名单、浏览器会话入口分类）统一改读共享 `normalizedPath` 的结果；④ 失效协同按两层展开——仅含 `userIds` 的广播只清候选，仅含 `serviceCodes` 的广播清该服务路由表并联动清该服务下全部用户的候选；失效标记按租户 × 层分片（去掉全局锁，单租户清理不再波及其他租户）；回源登记随最后一个等待者取消上游；`BrowserSessionFilter` 只在请求携带浏览器 Cookie 时切换线程；⑤ 网关本地判定核对两层快照的 `tenantId` 回显，与请求租户不符按配置故障处理（503）。SDK `PermissionFeignClient` 的 `interfaceAdmissionSnapshot` 方法由 `interfaceAdmissionRoutes` / `interfaceAdmissionCandidates` 取代。

- **网关内部身份签名升级为 Ed25519 非对称凭证与共享路径规范化（T-ACCESS-180，破坏性）**：废弃全网共享对称 HMAC 密钥 `ACCESSMESH_SIGNATURE_SECRET` 与时间戳头 `X-Signature-Timestamp`，改为 Gateway 独占 `Ed25519` 私钥（`ACCESSMESH_SIGNATURE_ACTIVE_KID` / `ACCESSMESH_SIGNATURE_PRIVATE_KEY`）签发短时凭证（`X-User-Signature` / `X-Signature-Expires-At` / `X-Signature-Key-Id`），`access-service` 与接入 `perm-client-spring-boot-starter` 的业务服务仅配置多 `kid` 公钥清单（`ACCESSMESH_SIGNATURE_PUBLIC_KEYS`）及本服务标识（`target-service`）验签。签名域覆盖 `tenantId | userId | subjectType | targetService | httpMethod | normalizedPath | clientIp | exp`（长度前缀成帧），新增注入主体类型头 `X-User-Type`；Gateway 新增前置 `PathNormalizationFilter`（order `-88`）统一剥离矩阵参数、折叠斜杠、拒绝 `..` 穿越段并供白名单、OAuth2 透传与签名消费，下游以同一 `RequestPathUtil.normalizedPath` 重建验签，且要求路由不得改写路径。**新旧版本不兼容，不支持混跑**：需停止入口流量后整批升级或整批回滚，后续密钥轮换支持多 `kid` 不停入口四步轮换（见 [部署基线 §6/§11](docs/ops/deployment.md)）。

- **准入快照协议提版至 `schemaVersion = 3`，网关本地求值可下发条件（T-ACCESS-176，破坏性）**：`interface-admission-snapshot` 的每个候选带显式条件身份——`conditionKind`（`UNCONDITIONAL` / `MANAGED` / `INLINE` / `CONTEXT_DEFERRED`）与 `conditionExpression`（表达式只引用 `request.*` 时下发的规范化 CEL 文本）；`conditionRules` 字段随协议删除；顶层单源携带 `conditionTimeZone`（由 `access-service` 下发部署级条件时区，网关不另设独立时区配置，缺失或非法按配置故障 503）。Gateway 用与 access-service 同一份共享 CEL 运行时在本地求值带文本的条件：通过即放行，未通过或求值失败按该分支不成立（不回源）；不带文本的条件分支与上下文子行回源在线判定；`conditionKind` 缺失或未知按配置故障 503。Gateway 不再以 `conditionId` 是否为空判定无条件（授权行内联条件的 `conditionId` 也为空）。**升级顺序仍为先 gateway 后 access-service，回滚顺序相反**：新版网关兼容接收 1、2、3，旧版快照按过渡口径处理（带条件分支一律回源在线判定）；旧版网关遇到 3 立刻 `CONFIG_FAULT` 503。时间类变量（`request.date` / `request.time` / `request.hour` / `request.dayOfWeek`）按快照单源下发的 `conditionTimeZone` 换算，两侧天然同源、无配置漂移风险。**本条的升级顺序与版本兼容口径已随 T-ACCESS-181 取代**：准入快照现为两层、`schemaVersion = 4`，整批切换，不再兼容接收 1、2、3（见上方 T-ACCESS-181 条目）。
- **条件切 Google CEL（T-ACCESS-175，破坏性）**：权限条件由 JSON 规则（`{logic, items[]}`）改为 CEL 表达式。`permission_condition` 只存公共条件模板，`ConditionResp` 以 `expression` 取代 `conditionRules` 与 `source`，条件写请求不再接受 `gatewayEvaluable`（服务端按表达式引用的变量派生：仅引用 `request.*` 可下发网关，引用 `subject.*` 或 `resource.*` 不可）；表达式须返回 bool、最长 4096 字符，语法错误、引用未声明变量、超复杂度或类型不符返回 20031 `CONDITION_RULES_INVALID`（消息改「条件表达式无效」），20060 退役且码值不复用；条件列表请求体为空对象（`includeInline` 退役）。授权页内联条件改为授权行上的表达式：`apply-grant-plan` 的 `inlineCondition` 由 `{name, conditionRules, gatewayEvaluable}` 改为 `{expression}`，随授权行保存与消亡，`RolePermissionItemResp` 新增 `inlineCondition`；预览与来源解释的条件身份 `ConditionRef.kind` 以 `INLINE` 取代 `PREVIEW_INLINE` 并携带规范化表达式哈希 `inlineConditionHash`（同一表达式即同一身份），来源解释目标可用 `inlineConditionHash` 定位内联条件变体。可用变量：`request.ip`、`request.date`、`request.time`、`request.hour`、`request.dayOfWeek`（按部署级条件时区 `access.condition.timezone` 换算，缺省 UTC）、`subject.*`、`resource.*`，自定义函数 `cidrMatch(ip, cidrList)`，标准宏只开放 `has()`（`subject.attrs`、`resource.attrs` 的键）。**升级顺序为先 gateway 后 access-service，回滚顺序相反**：准入快照协议随条件切 CEL 提版（当时为 `schemaVersion = 2`，现已随 T-ACCESS-181 为两层 `schemaVersion = 4`，网关本地求值见下方 T-ACCESS-176 条目；旧版网关遇到新版本立刻 `CONFIG_FAULT` 503 阻断，关闭版本偏斜静默放行风险）。`V1` 迁移脚本为重写形态，存量开发库须按重建手册重建。
- **权限互斥规则按资源类型作用域（T-ACCESS-175）**：`PERM_MUTEX` 规则的两端操作必须均存在且同属一个资源类型（否则 20027），请求留空 `resourceTypeValue` 时由服务端按两端操作自动推导并落库，判定仅对该类型资源上的授权生效。涉及 `ROLE_MUTEX` 的规则变更改为即时失效 `ROLE_MUTEX_RULE` 缓存并通知网关整租户清理，纯 `PERM_MUTEX` 变更仅清 `ORG_VISIBILITY` 不触发网关风暴。

- **授权预览请求解耦与生效集合后端化（T-ACCESS-174，破坏性）**：`POST /api/access/role-resource-permission/preview-grant-plan` 的内层 `request` 由保存请求形态改为预览专用的 `GrantPlanPreviewRequest`（`domainCode`、`roleTypeCode`、`roleExternalId`、`plan`），不再包含 `expectedGrantVersion`，预览不返回版本漂移提示；直接调用该接口的集成方须去掉内层的 `expectedGrantVersion`，保存接口 `apply-grant-plan` 的请求不变。响应新增生效集合段 `effective`、`effectiveTotal`、`effectiveTruncated`：按服务端最新事实计算草稿应用后角色的最终有效操作（操作覆盖闭包、资源树继承与自动授权推导），每个单元格带结构化来源（资源继承段 `inheritedFrom`、操作覆盖段 `viaOperationCode`、条件身份与来源行引用），同受 `maxItems` 展示预算截断。外层请求新增可选的 `effectiveResourceTypeCode`、`includeImpact`、`includeEffective`（单类型过滤与分段开关，缺省时计算全部内容）。`plan` 的创建、更新、删除列表全空时为纯读形态。管理台授权页的生效视图与来源链改为消费该段，前端不再自行推导操作覆盖与资源继承。

- **授权页读端点的网关准入改为 `ROLE:VIEW`（T-ACCESS-174）**：`role-resource-permission/list`、`role-resource-permission/sub-perm-allowed-types` 与 `role-resource-permission/preview-grant-plan` 经 Gateway 的准入要求由 `ROLE:MANAGE` 改为 `ROLE:VIEW`，与服务层门禁一致；此前仅持 `ROLE:VIEW` 的用户被网关挡在这些读请求之外。非空草稿的预览仍在服务层要求 `ROLE:MANAGE`，写入口 `apply-grant-plan` 的网关映射不变。启动引导只补缺失的映射行、不改已有行：在此之前初始化的库须按重建手册重建或手工更新这些映射，否则仍按 `ROLE:MANAGE` 生效且不报错。

- **操作模型去位掩码（T-ACCESS-172）**：`operation_permission` 移除 `binary_bit`/`inherit_mask`，操作以 ID 为身份，覆盖沿蕴含边传递；`role_resource_permission` 以 `operation_permission_id` 取代 `granted_bits`（一行一个操作）；`OperationPermissionResp` 以 `impliedOperationIds` 取代两个位字段，`RolePermissionItemResp` 以 `operationPermissionId` 取代 `grantedBits`，携带旧字段的请求按未知字段拒绝。操作删除的引用守卫扩到授权行、接口映射、蕴含边、互斥规则与依赖声明/编译图（20069），系统类型与自定义类型同口径；错误码 20069 更名为 `OPERATION_REFERENCED`，原「操作位与继承掩码变更」重算触发面由蕴含边增删取代（移除不存在的边不触发重算与失效）。依赖声明与编译图改以操作 ID 表达（每个目标操作一条边），判环改迭代式增量拓扑序；资源停用暂停其作为自动授权传播节点，经同步通道（DISABLE / UPSERT / FULL）启停时同事务重算受影响角色；管理面 `resource-entity/update` 的启停不触发（管理面资源不在依赖图内）。T-PERM-077「操作创建掩码缺省归一」与 T-PERM-098「操作独占位写入约束与自动填写」随位掩码模型退役。前端来源链与操作覆盖页已随 T-ACCESS-174 切换（见上方条目）。

- **example-service 业务库前置**：服务接入独立 PostgreSQL 业务库，启动需配置 `EXAMPLE_DB_*` 并先完成空库初始化；新增 `tools/init-example-db.ps1`，不自动清库或迁移旧表。既有 hello/report 路由仍为内存探针，新动态行列权限 API 按演示计划继续交付。

- **服务凭证验密**：高熵随机服务 secret 改用带版本的 SHA-256 摘要，消除逐请求 BCrypt 计算；凭证停用、过期和服务状态仍逐请求检查。旧 BCrypt 服务凭证不再接受，开发环境须重新签发并更新消费方配置，不提供兼容或自动转换。用户登录、OAuth2 密钥及 SDK 请求协议保持；[切换说明](docs/ops/deployment.md#service-credential-digest-upgrade)。

- **权限生命周期边界**：功能角色按所选关系精确撤回；租户管理入口禁止停用或删除内置 `access-service`。新版删除业务服务时同事务永久回收全部旧凭证，签发与删除由数据库行锁串行化；旧版本删除留下的凭证仍须维护人员在同码重建前人工清理。
- **OAuth2 密钥输入**：新增和更新 clientSecret 拒绝超过 72 个 UTF-8 字节的值，保留存量凭据验密规则；曾使用超长密钥的接入方须主动轮换。
- **导出领取契约明确**：报表示例的已完成产物允许原提交者继续领取，不因源报表后续 EXPORT 撤权而拒领；接口准入、可信身份和租户/用户归属校验继续生效，提交与执行时仍检查权限。

- **租户登录与初始化切换**：普通登录使用不可变 `tenantCode`，不依赖 OAuth2 客户端；首次部署仅初始化平台账号，所有租户从运营界面开通。旧会话需重新登录，首次改密后同样重新登录。租户停用以共享 Redis 门禁立即阻断新请求／任务，恢复后旧用户令牌不复活；Redis 重启不再单独使租户原生会话失效，防止被撤销会话从旧快照恢复改为部署基线；部署配置改用 `ACCESS_PLATFORM_BOOTSTRAP_ENABLED` / `ACCESS_PLATFORM_ADMIN_PASSWORD`，不提供旧登录参数兼容或在线库迁移。

- **分页与线格式（破坏性变更）**：平台与报表示例分页上限统一 200，超限 HTTP 400，响应带 hasNext；示例改用 pageNum/pageSize（默认 1/20）与公共 PageResp，移除 page/size。user 响应内 orgType 从字符串改为 Integer，调用方同步升级；full-sync 完整快照不受分页限制。
- **失败审计与脱敏**：平台操作失败审计记录公开信封 code，业务异常/权限拒绝不再看成成功；Gateway 权限拒绝自 T-ACCESS-164 起改为网关本地 `GATEWAY_DENY` 日志（原经有界内部写入进入租户操作日志、按 requestId 查询的通道已移除，三类租户日志的读取脱敏随之移除）；平台审计写入失败不改变业务结果。
- **SDK 接线与模块清理**：Servlet 身份头验签由 perm-client starter 提供，配置迁至 perm.client.signature；无服务发现环境可指定 Feign URL。删除空 perm-gateway starter、零调用旧模型与 EDIT 常量（使用 UPDATE），M2M 端点清单与授权项 DTO 单源复用。
- **数据边界**：Flex 生成 SQL 启用 tenant_id，缺上下文拒绝，启动固定图显式豁免；手写 XML 继续显式租户过滤。外部 JSON 字段严格单根且最大 64 KiB UTF-8，审计内部快照只做严格 JSON 校验。
- **升级要求**：OAuth2 类型列/密钥约束及新增菜单/API 固定图要求旧开发库先备份再重建；不提供自动种子补标或在线数据迁移。PERSONAL 后端与分配入口可用，角色维护页仍仅 BASIC_ROLE。

- **认证入口收紧（T-ACCESS-083）**：用户不存在和密码错误统一 10005；验证码错误不纳入失败计数（2026-10-06 拍板回退，仅留失败日志）；重置密码须包含字母与数字，复杂度不足为 10010。短信登录端点、DTO 与白名单通道移除，历史日志保留。

- **管理员固定图种子锁定（T-PERM-106）**：BOOTSTRAP_SEED 行不可经授权 API 改删或挂子权限（20074），普通转授 MANUAL 行仍可维护；旧库不自动补标，须先备份后重建。成员移除、停用及最后管理员保护仍按既定延后边界。

- **权限拒绝解释（T-PERM-107，reason 词表变更）**：`CONDITION_NOT_MET_OR_CONFLICT` 拆为 `CONDITION_NOT_MET` / `PERMISSION_CONFLICT`，实际互斥命中优先；check 的拒绝项正确返回条件参与事实，batch-check 每项新增 `conditionEvaluated`。调用方需同步更新 reason 分类，不改变 allowed 判定，不开放 TRACE。

- **密码重置与 OAuth2 代际（T-ACCESS-082，安全收紧）**：管理员重置吊销目标全部平台会话；任何改密后旧授权码、刷新链和 access JWT 拒绝。首次授权以客户端 refresh TTL 固定整链期限，刷新不延长，access TTL 不超链期限；种子 refresh TTL 收至 7 天。存量缺代际字段的 OAuth2 凭据拒绝，部署须全量切换签发节点并重新授权。

- **存疑批次拍板实施（2026-10-06 第二批）**：登录停用（10003）与临时锁定（10004）提示移至密码校验之后——错误密码一律 10005，关闭按错误码差异枚举用户名的通道（正确密码路径停用提示仍优先于锁定；锁定期错误密码照常推进计数）；分页显式 `pageNum`/`pageSize` ≤0 返回 400（省略才走缺省 1/20，与 @Min(1) 族两套下界语义统一）；OAuth2 链签发时间容忍窗 `access.oauth2.clock-skew-tolerance-seconds`（默认 3 秒、配 0 关闭，过期判定不放宽）；CONFIDENTIAL 刷新不要求 client_secret 登记为 RFC 6749 §6 已知偏差（长期取舍，缓解=密码代际+绝对期限）；role 侧同步拒绝 reason 与 user 侧同措辞（不再误导设置已被忽略的 X-Service-Code 头）；岗位 orgType 判定收敛 `OrgOperationCodeMapper.isPositionOrgType` 单一入口；授权弹窗固定图种子授权显示「已勾选+禁用」（不经弹窗新建同键手动行）；组织树配置选择器按 hasNext 循环拉全（不再固定首页 100 条静默截断）；删除用户域「批量创建用户」零调用死链与授权草稿 savedAt 只写不读字段。

- **部署凭据与运维基线（T-ACCESS-086）**：Compose 两档均要求非空 `DB_PASSWORD`/`REDIS_PASSWORD`，移除 PG trust 与 Redis 公开默认值；旧 PG 数据卷须按部署手册单独收紧认证。Nacos 数据持久化、服务自动重启及依赖健康检查接通；新增备份恢复、离线忘密恢复、授权墓碑与密钥轮换规程。

- **角色重指派（T-ADMIN-030）**：`user-role/assign` 与 `batch-assign` 可更新 `relationId=null` 的既有绑定有效期，修复过期绑定重新分配成功但仍失效的问题；批量分配以无限期为目标。不同关系新增，完全相同的绑定重试幂等跳过；非空相同关系改期返回 `20027`，须先撤销再分配。互斥冲突时整批回滚。外评处置补齐（claude 通道，用户 2026-10-02 拍板）：三写入口 `relationId` 加 `@Positive`（0 与 null 同 UK 槽位，0 会形成 null 侧分配/撤销全部冲突或查不到的持粘行——HTTP 层 400 拒绝）；`assign` 倒置区间（validFrom>validTo）整批 20027 拒绝（改写既有有效绑定为永不生效窗口=静默失权，原「写入侧无校验」已知边界收敛）；装载与更新间并发变更由 20027 改报新码 **20072** `USER_ROLE_CONCURRENT_CONFLICT`（并发冲突请重试语义，对齐 20058 先例）；本地投影行改期统一 `20045`（原非空关系场景误报 20027）；退役零调用旧二元键 `userRoleRelationKey`；`batchUpdateWindows` 的 `updated_at` 改整批标量入参。

- **接口映射全量列表实例准入（T-ACCESS-055）**：`resource-api-mapping/list` 不带 `serviceCode` 的管理全量列表门禁从「类型级 `SERVICE:VIEW` 不过即 403」放宽为「类型级通过全量返回；否则持任一 SERVICE 实例 VIEW（含继承覆盖，如 MANAGE 继承 VIEW 位）者进入，结果按可见服务裁剪；零可见实例仍 403」——服务负责人等有限管理员此前被挡在映射查询整页外（T-ACCESS-052 收口时登记的遗留半边，本卡浏览器验收发现其页面级影响后翻案做实）。服务与接口映射页左栏取数同步改为服务目录与映射计数独立收果（`Promise.allSettled`）：映射全量 403 时计数降级 0、服务目录独立渲染（此前 `Promise.all` 单路 403 连坐清空左栏）。契约总册 org CRUD 三端点门禁行/正文同批补「按目标 orgType 解析精化码（CREATE_POSITION/UPDATE_POSITION/DELETE_POSITION）」注记（Q-033 文档漂移收敛）。
- **定时任务管理面可达性与门禁补齐（T-ACCESS-054）**：job 族 8 端点进 bootstrap 固定图 apiRoutes——此前未注册路径经 Gateway 对所有人 403（快照只由 enabled 映射装配），对账任务的「按需手动触发/启用周期巡检」（T-PERM-073）无正规入口；`detail`/`page`/`log/page` 补 `ADMIN_JOB:VIEW` 类型级门禁（此前零门禁——服务直连/内部密钥通道下任意登录用户可翻任务名/cron/状态与执行摘要，invokeTarget/message 经响应 DTO 掩码不外泄，门禁为纵深防御）；bootstrap 固定图补 ADMIN_JOB 最小运营三档类型级授权（VIEW/TRIGGER/ENABLE，不可转授），CREATE/UPDATE/DELETE 维持无种子=服务层 403 收窄形态；`update`/`toggle` 改先门禁后存在（无权限统一 403，不泄露 id 存在性差异）、`toggle` 请求体补 @NotNull+@Valid（此前 job 族唯一无校验请求体，id null 会 500）。存量已初始化库重启将因缺行 fail-fast 拒启（API 资源 98→106，固定图加行不自动补权），处置=按 rebuild-runbook 重建库。任务底座（sys_job 调度/租约接管/幂等执行键）经盘点保留：唯一 `@JobInvocable` 消费者为自动授权对账任务（T-PERM-073）+两系统维护调度器。定时任务能力已随 T-ACCESS-165 整体移除。
- **删除 ORG_VISIBILITY_LEGACY evict-only 缓存别名（T-ACCESS-054）**：T-ACCESS-039 缓存目录改名（`admin:org-visibility`→`access:org-visibility`）滚动发布过渡期的兼容层（权限变更 flush 第二次 evictAll 清旧命名空间残留键）随过渡窗口关闭整体删除——用户确认无改名前构建的实例仍在运行；未知覆盖键启动 WARN 保留（旧 Nacos 残留覆盖仍会被暴露）。

- **可编辑字段显式清空协议贯通（T-API-004）**：用户 `phone`/`email`、类型 `description`、服务 `basePath`/`description`/`extra`、接口映射 `extra`、perm 轨主体 `extra` 七端点补 `xxxClear` 显式清空标志（true=清空为 NULL，经 UpdateEntity 强制写列真实落库；统一协议见契约总册 §2.7）。此前这些字段表单清空后提交 null 被后端「null=不修改」跳过——返回 200 但值原样保留（F009 静默失败）；协议化后清空唯一通道=`xxxClear`，目标字段空串/纯空白一律 400（杜绝空串入库与 `uk_user_phone` 部分唯一索引空串撞车）。**破坏性收紧（U006 拍板 2026-09-24）**：①新值与 `xxxClear=true` 同传全端点 400 拒绝——`role/update` 与 `resource-entity/update` 既有 `extraClear` 的旧「Clear 优先于 extra（新值静默丢弃）」口径同批退役（前端表单公式从不同传真值+true，正常单用形态零变化）；②类型 `extraClear` 任何非 null 值拒绝 20044（type extra 含服务端管理键 managedMode/syncSourceService/grantOriginRole，不支持整体清空）；③服务 `save` 创建分支（服务不存在新建）携带任一清空标志拒绝 20044（新建字段省略即为空）；service `extraClear` 语义=撤销 `syncTypes` 同步白名单（该服务同步通道全拒，fail-closed、重新提交 extra 即恢复）。
- **公告受众改 typed IDs + JSONB 数组（T-ADMIN-029，破坏性）**：`notice/create|update|detail` 的 `targetUserIds` 由逗号分隔字符串改为 `targetType`（`ALL`/`USER`，缺省 `ALL`）+ `targetUserIds: number[]`（落库 JSONB 数字数组）——旧逗号串此前直接写 JSONB 列，多用户公告创建必然 SQL 失败（`"1,2,3"` 非法 JSON）。受众语义明确化：`ALL` 带 IDs 拒（10008）、`USER` 空列表拒（10008）、目标用户不存在/跨租户拒（10001）、`ORG` 值域拒绝（90001，预留未实现）；`my-notices` 按受众过滤（`ALL` 全员 / `USER` 数组含该用户，此前不按目标过滤——定向公告全员可见）；`read` 标已读前置可见性校验（草稿/撤回/非受众统一 10401，不泄露存在性）。消费者盘点=零真实消费（前端通知面板为模板 mock），无兼容层。
- **首次接入主线补「撤销/恢复」环节与两套服务身份导引（T-ACCESS-053）**：quickstart 体验闭环由「403→授权→200」扩为「403→授权→200→撤销→403」（撤销=授权页删除授权行，与授权受同一 30 秒网关快照窗口约束，重授即恢复）；扩展指南 §2 新增六环节接入主线一览、第 6 步撤销与恢复、两套服务身份对照表（per-service 凭证=M2M 白名单三端点〔`resource-entity/sync`/`full-sync`/`permission-manifest/full-sync`，租户由凭证行派生〕；旧内部密钥=运行时权限查询 `auth/check` 族+同步族过渡期——**两套并存为拍板口径**，覆盖面统一登记问题清单后续解决）与接口/业务权限双层模型小节（`API:ACCESS` 过网关与业务操作自查独立判定、互不派生）；E2E `ExampleProtectedApiE2EIT` 补第⑧步撤销→403→重授→200 回归锁；契约 §24 补注白名单外完整凭证头信封细分码 20065（SDK 直连形态；经 Gateway 回落用户认证 401）。
- **Gateway CORS 默认白名单扩为四个环回 dev 形态（T-GW-010）**：开发模式经 vite 代理（`changeOrigin` 只改写 Host、浏览器 Origin 保留到达 Gateway）转发请求时，quickstart 推荐的 Nacos 避让端口 8890 与 `127.0.0.1` 打开形态此前被默认白名单（仅 `http://localhost:8848`）以 403 空体拒绝——现默认放行 `localhost`/`127.0.0.1` × 8848/8890（自定义端口/域名仍需 `GATEWAY_CORS_ALLOWED_ORIGINS`，**设值=整体替换默认四条**）；同源部署显式置空禁用口径不变（TLS 终结/对外非默认端口形态除外——该形态同源短路不成立、不能置空，见部署基线 §1）。quickstart 常见问题表修正「CORS 403=未走 Gateway」错误归因，改为可区分三态诊断（CORS 拒绝=403 无 JSON 信封、路由 404=JSON 信封 `code=404` 无 `requestId`、业务 401/403=JSON 信封含 `requestId`）。
- **管理目录实例准入与类型页菜单实例可见（T-ACCESS-052）**：`service-config/list`、`resource-entity/tree|list|count`、`abstract-role/tree`、`abstract-role/list|count`（及 `org/tree`、`org/page` 组织轨）读门禁从「类型级 VIEW 才能进入」放宽为「类型级通过全量返回；否则持该类型任一实例 VIEW（含继承覆盖，如 MANAGE 继承 VIEW 位）者进入，结果按可见实例裁剪（树=可见节点∪祖先导航链）；零可见实例仍 403」——有限管理员（如 service-a 负责人持 `SERVICE:a` 实例授权）此前被类型级门禁挡在目录外或被迫拿全类型授权（D001）。`resource-entity/detail`（不存在=20004、无权=403，与写路径同形）与 `abstract-role/detail`（无权与不存在同返回 null，查询语义防探测）门禁改实例级。类型级权限探测入口 `hasTypeLevel` 对操作者主体缺失（sys_user 存在而权限投影缺失）从 500(99999) 收敛为 403 明确拒绝（与 checkAndThrow 同一定性）。菜单派生：`resource_code` 为空的类型页目录菜单在该类型有任一直接实例授权时可见（入口准入）；`org/users` 补目标组织可见性校验（不可见 orgId → `ORG_NOT_FOUND`，防持 `USER:VIEW` 门票者经任意 orgId 探测成员名单）。配套：bootstrap 固定图 `SERVICE:MANAGE`/`SERVICE:MANAGE_API_MAPPING`/`ORG:MANAGE_MEMBER`/`USER:VIEW` 四条 canGrant=true（内置类型实例委派首授解锁——首管理员可经授权页构造限定角色；存量库订正语句见 rebuild-runbook）。
- **资源同步父边收紧为同类型（T-PERM-068，破坏性收紧）**：`resource-entity/sync`/`full-sync` 显式异类型 `parentResourceTypeCode` 由放行改为 item 级拒绝（`NON_RETRYABLE`/`PARENT_TYPE_MISMATCH`）；`parentResourceTypeCode` 缺省回填 item/scope 自身类型（只传 `parentResourceCode` 也按同类型解析挂父——原实现半传被静默解挂）；父字段组仅 UPSERT 生效（DISABLE/DELETE 忽略父字段）；单条 DELETE 存在有效子资源时拒绝（`DEPENDENCY_MISSING`/`CHILDREN_EXIST`，先删子再重发自愈）。管理面 `resource-entity/create`/`batch-create` 对齐 move：跨类型父 20053、裸 `parentId` 补存在性（20004）与类型校验。
- **资源 full-sync 引入发布代次（T-PERM-071，破坏性收紧）**：`resource-entity/full-sync` 必填 `publicationGeneration`（发布源确定、按 scope 原子拒旧——旧代次零副作用拒绝，不得以当前时间或 git revision 冒充；重试沿用原代次与完整快照）；完整空清单 `items=[]` 通过身份/所有权/代次校验后仅清本同步范围；纯增量 scope 维持现役协议。
- **菜单聚合读取失败改为请求失败（T-ADMIN-038）**：`/api/access/auth/user-menu`、`/api/access/user/user-menus`、`/api/access/role/my-info` 在角色、权限码、有效资源访问、类型与资源解析、组织关系读取失败时返回 HTTP 500、`code=99999`「系统异常」，不再返回空角色、空权限码或只含纯展示菜单的成功响应。管理台前端沿用既有的「菜单加载失败」提示与重试，无需升级；直接调用这些端点的工具应把该响应当作读取故障重试，不得把空集合当作无权限。不新增字段与错误码。
- **角色同步只接受自定义角色类型（T-PERM-124，破坏性收紧）**：`abstract-role/sync`/`full-sync` 的 `roleTypeCode` 为预置类型（`BASIC_ROLE`、`PERSONAL`；`GROUP_ROLE`、`ORG`、`POSITION` 此前已拒绝）时在入口拒绝（`ROLE_TYPE_MISMATCH(20022)`），先于服务-类型白名单——`syncTypes.roleTypeCodes` 里声明预置类型不再生效，外部服务因此不能按业务键改写同名已有角色行（含管理台创建的功能角色）。成员关系同步（`user-role/sync`/`full-sync`）对 `BASIC_ROLE` 目标维持「白名单声明后可绑定」，对 `PERSONAL` 目标拒绝（20022）。接入方同步角色须使用自有 role_type；各类型支持面见契约总册 §10.6。
- **角色同步父边收紧为同类型（T-PERM-124，破坏性收紧）**：`abstract-role/sync`/`full-sync` 显式异类型 `parentRoleTypeCode` 由放行改为 `NON_RETRYABLE`/`PARENT_TYPE_MISMATCH`（逐条为请求级结果、full-sync 该项记 `failed`），位于只读版本预判之后、不推进同步版本，与资源同步 T-PERM-068 同款；外部角色不再能挂到管理台功能角色或其他类型的节点之下，管理面删除父角色不会级联到外部角色。同批补齐：`user-role/full-sync` 的 scope 角色类型为保留键（`ORG`、`POSITION`）时在 scope 层拒绝（20045，与逐条同步同口径，空清单同样拦住）。
- **租户门禁云原生化与原生会话凭据代次（T-ACCESS-167，破坏性）**：租户门禁协议移除 `INFO`/`run_id` 进程绑定与多 Key `READ_BATCH` Lua，改为每租户单键 `access:tenant-gate:{tenantId}`（值 `{status}|{session_epoch}|{gate_revision}`，带短过期时间）：读路径为普通单键 `GET`，记录缺失、无法识别或处于预阻断时回源数据库（access-service 进程内；Gateway 经内部端点 `POST /internal/tenant-gate/resolve` 回源，超时默认 500ms，失败返回 503/11113；Gateway 读到类型不符的键按读取故障处理，同样返回 503/11113），写路径按 `gate_revision` 严格大于的条件发布，巡检只修复存在但落后于数据库的记录。原生 Sa-Token 会话新增凭据代次校验：自助改密、管理员重置与平台重置首管理员密码递增 `sys_user.credential_version`，签发在先的令牌失效（401）；自助改密保留当前设备会话，该账号其它设备上的会话失效。会话与门禁不再绑定 Redis 进程，Redis 重启不再使原生会话整体失效；部署侧须禁止承载门禁与会话的 Redis 自动加载旧快照后对外服务（[部署说明](docs/ops/deployment.md)）。升级须按权威 DDL 备份/重建（新增 `sys_tenant.gate_revision`、`sys_user.credential_version`），已有租户原生会话须重新登录。
- **停用与删除用户即时吊销会话（T-ACCESS-170）**：`POST /api/access/user/enable`（status=0）、`POST /api/access/user/delete`，以及经 `POST /api/access/user/update` 把状态改为停用，在事务提交后立即登出该用户的全部原生 Sa-Token 会话（此前已登录会话在 TTL 内继续有效）。事务回滚不登出；单个用户登出失败只记日志，不影响其余用户登出与缓存失效。

- **用户删除与授权写入互斥、外部主体删除回收目标侧授权（T-ACCESS-170，破坏性）**：`POST /api/access/user/delete` 与 `POST /api/access/abstract-user/remove` 回收目标侧授权时与授权写入口同取 `RESOURCE_ENTITY` 树写锁（在主体事务锁之后取得），并发授权/撤回不再与删除交错。`abstract-user/remove` 此前只软删主体行、`user_role` 绑定与 USER 投影行，指向被删主体的授权行残留；现在同事务回收这些授权行及其 `depend_on` 子权限（按引用归零回收内联条件）后再软删投影行。

- **`sync_metadata` 批量作废语句改写**：`invalidateResourceTargets` 与 `markResourcesDeleted` 由 `IN (...)` 改为 `UPDATE ... FROM (VALUES ...)`，过滤条件、返回值（匹配行数）与哈希列处理不变；重复值、未命中值与跨租户/实体类型/scope 隔离由 `SyncMetadataMapperPgIT` 锁定。

- **成员关系按组织树维度校验（T-ACCESS-170，破坏性）**：`sys_user_org` 新增非空列 `tree_config_id`（关系写入时解析组织所属树配置；游离组织拒绝 11002 `ORG_TREE_ROOT_NOT_RESOLVED`）。`user-org/assign` 在请求命中的 `single_assoc=true` 的树内按「已有组织归属数 + 本次新增数 > 1」整批拒绝 10106 `ORG_SINGLE_ASSOC_VIOLATION`（岗位关系不计入）。主组织仅默认组织树生效：`assign` 的 `primaryOrgId` 既不在 `orgIds` 也非用户已有关系时拒绝 11015，非默认树关系不写主标记；`user-org/set-primary` 无默认树时返回 11001、目标组织不在默认树返回 11014。升级须按权威 DDL 重建数据库。

- **组织树成员归属快照守卫（T-ACCESS-170，破坏性）**：`POST /api/access/org-tree-config/update` 修改配置的根、使组织移出该树（旧根子树 − 新根子树），且被移出范围上存在成员关系时返回 11019 `ORG_TREE_MEMBERS_EXIST`（安全扩围不受影响；默认配置改根先过 11018 归属损失判定）；`POST /api/access/org-tree-config/delete` 删除树下存在成员关系的非默认配置同样返回 11019。此前这些操作会留下指向原树的成员关系行：改根后该树内再追加成员被单关联校验误拒；默认树收窄后的残留行会让 `user-org/assign` 把主组织置到默认树之外；删除配置后同一批组织另建新树时，旧关系行不计入新树，单关联可被绕过。

- **菜单管理门禁改为类型级（T-ACCESS-170，破坏性）**：`menu/update`、`menu/delete` 的门禁由实例级 `MENU:UPDATE/DELETE`（按 `sys_menu.id`）改为类型级——菜单不再投影 `resource_entity(MENU)`，不存在可授权的菜单实例；仅持有实例级菜单授权的调用方改为 403，须改授类型级 `MENU:*`。菜单写接口保留 `SYS_MENU` 树写锁，只保护菜单树自身。

- **PERSONAL 手工创建冻结（T-ACCESS-170，破坏性）**：`abstract-role/create` 的 `roleTypeCode=PERSONAL` 返回 `ROLE_TYPE_MISMATCH(20022)`（此前可创建）；更新、移动、删除与分配不变。

- **授权提交按版本条件递增（T-ACCESS-171，破坏性）**：`POST /api/access/role-resource-permission/apply-grant-plan` 请求必填 `expectedGrantVersion`（非负整数，缺失或负值按参数校验拒绝 90001），取自 `role-resource-permission/list` 响应新增的 `grantVersion`——尚未发生过授权变更的角色传 0；服务端在锁内按该版本条件递增，版本不一致返回新错误码 **20082** `GRANT_VERSION_CONFLICT`（整批拒绝、计划一行不落）。此前两名管理员先后保存同一角色的授权时，后保存者会静默覆写先保存者的修改。list 与 apply-grant-plan 的响应改为 `{ items, grantVersion }`，条目与版本取自同一快照；直接调用这两个接口的集成方须先读 list 再提交。资源删除、类型删除、投影清理、关联关系变更、种子落库与自动授权重算引起的授权变化同样递增版本。管理台授权页遇到冲突自动加载最新授权并保留未保存变更，核对后重新保存。升级须按权威 DDL 重建数据库（新增 `role_grant_version` 表）。类型定义删除（含纯 user_type/role_type）与授权保存互斥，此前两路并发可能留下指向已删类型投影的悬挂授权。

- **资源删除级联统一（T-ACCESS-171）**：`resource-entity/remove`、`resource-entity/sync` 的 `DELETE`、`resource-entity/full-sync` 的缺失差异校准、`service-config/sync-v2` 的孤立资源清理与 `service-config/remove` 的孤立 API 资源清理经同一入口执行。此前同步删除与接口同步清理只软删资源行，指向已删资源的授权行（含 `depend_on` 子权限）残留；现在同事务回收，并回收引用归零的内联条件。全量同步的缺失项按整个波及集删除（含子孙节点与 EXCLUSIVE 专属子资源），不再逐行软删。删除服务时同步清理该服务名下的依赖声明、编译图与 manifest 发布状态行并重算受影响角色的自动授权，此前这些行在服务删除后残留。指向被删资源的 API 映射行随行软删并递增所属服务的准入快照配置代次，此前映射行残留，被删资源的路由仍是注册状态。受影响角色的授权版本随之递增，授权页按旧版本提交会收到 20082。

- **同步通道删除外部主体与外部角色接入统一清理（T-ACCESS-171，Q-095）**：`abstract-user/sync` 的 `DELETE` 与 `abstract-user/full-sync` 的缺失差异校准删除外部主体时，此前只软删 `abstract_user` 行，`user_role` 绑定、经管理入口建立的 USER 投影行与指向它的授权行残留；现在与经管理入口删除同一业务结果：绑定行软删，指向 USER 投影行的授权行（含 `depend_on` 子权限与内联条件）回收，USER 投影行软删，同一事务内完成。`abstract-role/sync` 的 `DELETE` 与 `abstract-role/full-sync` 的缺失差异校准删除外部角色时，此前只回收角色持有的授权行，`user_role` 绑定、经管理入口建立的 ROLE 投影行与指向它的授权行残留；现在同样同事务清理。删除时在主体事务锁之后取 `RESOURCE_ENTITY` 锁（角色同步另持 `ABSTRACT_ROLE` 树写锁），与授权写入口互斥；不删除的同步不与授权写入口互斥。角色同步的单条 `DELETE` 在目标角色仍有子角色时拒绝（`DEPENDENCY_MISSING`/`CHILDREN_EXIST`，先删子角色或先把子角色迁走，再按同一版本重发即自愈）——此前父角色被删而子角色留存，子角色在管理面再编辑会报 20046。

### Removed

- **合并准入快照端点与 DTO（T-ACCESS-181，破坏性）**：移除 `POST /api/access/auth/interface-admission-snapshot` 与 `InterfaceAdmissionSnapshotReq` / `InterfaceAdmissionSnapshotResp`（由两层快照端点与 `InterfaceAdmissionRoutesReq` / `InterfaceAdmissionRoutesResp` / `InterfaceAdmissionCandidatesReq` / `InterfaceAdmissionCandidatesResp` 取代），同时移除网关缓存目录 `gw:interface-admission-snapshot`、配置键 `gateway.permission.interface-admission-snapshot-path`、网关对准入快照协议版本 1 至 3 的兼容接收，以及准入路由匹配使用的 `AntPathMatcher`（白名单、OAuth2 透传与 authenticated-only 清单的配置式匹配仍用 `AntPathMatcher`，匹配对象是规范化后的路径）。直接调用旧端点或依赖旧 DTO、旧 Feign 方法的接入方须改用两层端点；升级前须按部署基线自查存量映射的路径模式。
- **旧 JSON 条件解释器（T-ACCESS-175，破坏性）**：移除 `ConditionEvalUtils`、`GatewayPushableRules`、`ConditionSource`（INLINE 假模板行）、预览期负数合成条件 ID 与各删除路径的孤儿条件回收；前端 `ReConditionEditor` 与 `@/utils/condition-rules` 在本条落地时暂留，已随 T-ACCESS-176 删除（见上方「CEL 条件双模式编辑器」条目）。
- **错误码 20008 退役，授权链操作定义按类型读取（T-PERM-125，破坏性）**：`role-resource-permission/apply-grant-plan` 的预检与保存后的响应组装、`role-resource-permission/list`、`resource-dependency/explain` 的目标解析只读取相关资源类型的操作定义，不再装载全租户操作定义。`operationCode` 在目标资源类型下没有同码定义时统一返回 `OPERATION_NOT_FOUND(20005)`，不再用 `RESOURCE_TYPE_OPERATION_MISMATCH(20008)` 区分「操作码存在于其他类型」；该错误码常量删除，码值不复用。按 20008 分支处理的调用方（脚本、集成方）须改按 20005 处理；管理台前端已同步删除该常量与提示。其余校验顺序与错误码不变。
- **GROUP_ROLE 运行时展开退役（T-PERM-123，破坏性）**：解析有效角色与互斥写守卫的原始持有候选时，不再展开 `user_role` 中 `target_type='GROUP_ROLE'` 的存量绑定行，该形态行被忽略、不产生任何权限；互斥候选与角色变更的缓存失效反查同样只按直接绑定查用户。依赖「经分组角色继承组内角色权限」的存量数据会失去这部分权限且无报错——没有在用的环境存在此类数据，不提供数据订正。`GROUP_ROLE` 的类型码、类型种子、各入口的拒绝（创建、更新、同步、绑定）以及存量行的读取与清理通道（`move`、`remove`、`user-role/revoke`）保留；管理接口与同步接口对 GROUP_ROLE 的拒绝提示改为与实际支持面一致的说法。
- **SDK 客户端移除管理面方法声明（T-PERM-122，破坏性）**：perm-client starter 的 `PermissionFeignClient` 只保留服务凭证通道方法——运行时查询（check、batch-check、query-resources、query-scopes）、资源同步（resource-entity 的 sync、full-sync）与接口准入（interface-admission、interface-admission-snapshot），含既有显式凭证头重载；用户删除、角色增查、用户角色查/分配/撤销、资源增改删、操作列表、有效权限码、资源关系候选与详情的方法声明移除。这些声明此前在任何受支持配置下调用均返回 403（拦截器不向白名单外路径注入凭证，服务端拒绝无凭证直连），移除不改变运行行为。编译期引用这些方法的接入方须改为经 Gateway 携带用户身份按契约调用，或经管理台操作；服务端端点不变。perm-common 中随之失去引用方的 `UserRolesResp` 与仓库内零引用的 `IdWithTenantReq` 同批移除（服务端使用自己的同名类或本无消费方，不受影响），其余协议 DTO 保留。
- **功能角色候选端点 `/api/access/role/list` 退役（T-FE-058，破坏性）**：该端点服务端写死 `LIMIT 0,200` 且无 keyword/分页（第 201 个功能角色静默不可选），门禁仅类型级 `ROLE:VIEW`（与角色管理页实例准入口径分叉）——功能角色候选唯一消费方（用户详情「分配角色」选择器）迁 `POST /api/access/abstract-role/list`（`roleTypeCodes=[BASIC_ROLE,GROUP_ROLE,PERSONAL]`+keyword+分页；门禁随端点对齐实例准入），旧端点全链移除（无兼容层，POST 404；bootstrap 固定图行同批移除）。存量库资源行/映射/授权惰性残留的订正语句见 `docs/design/access-service-rebuild-runbook.md` 常见问题表。
- **资源依赖管理写入口退役（T-PERM-071，破坏性）**：`resource-dependency/create|update|remove|batch-sync` 四端点、`ResourceDependencyResp.autoGrant` 字段、`DEPENDENCY:SYNC` 操作码与 bootstrap 固定图授权档、错误码 20048 全链移除——依赖声明唯一写入来源为所属服务 MANIFEST 发布；管理台只读（list/graph/check）。旧表保全迁移已于 2026-10-03 退出支持；原交付见 `docs/archive/2026-10-03/ops/runbook-auto-grant-migration.md`，当前按权威 schema 新建库。
- **网关白名单死路由清理（T-GW-011，2026-10-06 补记）**：移除指向已删除端点的两条免鉴权白名单路径与 superseded 册死配置键描述；Nacos 远端 `gateway.yml` 携带同键列表会整体替换本地白名单（Spring 列表语义），自建远端配置须与本地清单同步维护——已补运维提示，与 CORS/管理端口「远端优先」口径对齐。
- **租户旧审计整体移除（T-ACCESS-164，破坏性）**：移除租户操作日志、权限变更日志、登录日志三张表及其查询/导出端点、CSV 导出、审计保留清理任务（部署方管理任务只读守卫 `10603`、导出超限 `11201` 两个错误码退役且码值不复用）与网关拒绝审计端点；管理台三个日志页面下线，权限码 `OPERATION_LOG:VIEW`、`PERMISSION_CHANGE_LOG:VIEW` 退役。登录失败、OAuth2 令牌兑换/刷新失败、引擎互斥命中与网关准入 403 拒绝改为各服务本地结构化 WARN 日志（`LOGIN_FAILED`/`OAUTH2_FAILED`/`CONFLICT_DETECTED`/`GATEWAY_DENY`），不提供查询界面，留存依赖日志采集；平台审计不受影响。升级须按权威 DDL 备份/重建（[部署说明](docs/ops/deployment.md)），旧审计表数据不迁移。
- **非 IAM 平台杂项整体移除（T-ACCESS-165，破坏性）**：移除字典（`/api/access/dict/*`）、通知公告（`/api/access/notice/*`）、文件管理（`/api/access/file/*`）与定时任务（`/api/access/job/*`）四类后台模板能力——含 `sys_dict_type`、`sys_dict_data`、`sys_notice`、`sys_user_notice`、`sys_file`、`sys_job`、`sys_job_log`、`sys_task_execution` 八张表，资源类型 `ADMIN_DICT`/`ADMIN_DICT_DATA`/`ADMIN_NOTICE`/`ADMIN_FILE`/`ADMIN_JOB`，操作码 `PUBLISH`/`TRIGGER`，bootstrap 固定图对应的路由、菜单与默认授权，以及文件、字典、公告、任务四段的 14 个错误码（码值不复用）。管理面新建资源类型时，自动分配跳过退役 type_value（30、31 不再分给新类型，全新租户第一个新建类型为 32）。管理台文件管理页下线，Gateway 匿名白名单撤销公告自服务两端点；自动授权对账任务连同任务设施一并删除（来源解释与声明诊断保留）。系统参数配置（`system_config`）与纯 `@Scheduled` 的租户门禁修复扫描不受影响。部署侧须清理 `FILE_STORAGE_PATH`、`spring.servlet.multipart.*`、`access.task.executor.*` 等退役配置键，Compose 不再挂载文件卷；升级须按权威 DDL 备份/重建（[部署说明](docs/ops/deployment.md)），被移除表的数据与本地盘文件不迁移。
- **菜单资源投影与分组角色类型整体移除（T-ACCESS-170，破坏性）**：菜单写入与 bootstrap 固定图不再产生 `resource_entity(MENU)` 行（`MENU` 资源类型保留，仅承载类型级门禁与授权）；`GROUP_ROLE` 的 `RoleType` 枚举、`role_type` 种子（值 5 不复用）与各入口的拒绝/兼容分支全部删除，传入该类型码按未知类型码处理（`abstract-role/create` 返回 `TYPE_CODE_NOT_FOUND(20021)`，同步通道按白名单与类型解析拒绝）；`sys_org.path` 死列与 `idx_org_path` 索引删除；`sys_org.org_type` 收紧为 `SMALLINT NOT NULL CHECK (org_type IN (1, 2))`，`"ORG"`/`"POSITION"` 标签形态的兼容解析随之删除。升级须按权威 DDL 重建数据库。

### Security

- **认证入口防爆破限流（T-ACCESS-182）**：租户登录、平台登录与图形验证码入口先经 Redis 滑动窗口限流（IP 与账号双维度，配额与窗口可配置）。超限返回 HTTP 429 + 业务码 `10912` + `Retry-After`，不披露阈值；Redis 不可用等无法判定的情况返回 HTTP 503，不放行。登录页对这两种响应有专门提示。标准 OAuth2/OIDC 协议面的 `token` 端点（T-ACCESS-183）同样接入该限流：超限回 HTTP 429 + `Retry-After`，响应体是 RFC 6749 错误 JSON。

- **登录先判锁再验密（T-ACCESS-182）**：账号处于临时锁定期时直接返回 `10004`，不再执行密码比对，也不再累计失败次数——锁定期内输错密码看到的也是锁定提示；账号既被停用又处于锁定期时返回 `10004`（此前是 `10003`）。失败次数达到锁定阈值时，锁定时长重置为完整的 30 分钟，不再出现窗口末尾触锁、几分钟就解锁。由此可区分租户编码是否已开通（已开通的租户在连续失败后出现锁定提示，不存在的租户始终提示账号或密码错误）；租户编码按半公开信息对待。

- **依赖安全与框架迁移（T-ACCESS-105）**：后端采用 Boot 4.0.8 / Cloud 2025.1.3 / Alibaba 2025.1.0.0，自有 JSON 迁移 Jackson 3，OAuth2 JWT 底层切换 Nimbus 并移除 Hutool，保留既有接口及认证语义；Redisson 4 使用 Spring Data 4.0 适配器。前端升级 Vitest 5，开发环境停止支持 Node 20。安全扫描固定工具版本并保存原始报告，精确误报排除与 braces 开发依赖、Docker 测试依赖的限定风险例外分别登记，不宣称漏洞清零；范围与撤回条件见 `.claude/rules/security-standards.md`。

- **验证码失败不再计入账号失败锁（恢复既有语义）**：验证码缺参/错误仅留痕（`LOGIN_FAILED` 日志）——失败计数键无 IP 维度，原「验证码失败也计数」使免验证码请求可零成本定向锁定任意已知账号（验证码一次性消费，攻击者无需获取验证码即可推动计数锁 30 分钟并可续锁）；推翻 T-ACCESS-083 收紧口径（2026-10-06 拍板）。
- **bootstrap 固定图防护升级（方案 A，2026-10-06 拍板）**：新增写路径守卫 **20074 BOOTSTRAP_SEED_READONLY**（既有）/ **20075 BOOTSTRAP_TOMBSTONE_TWIN_READONLY**（新）——种子行与墓碑孪生行的撤/改/挂子权限全形态全实例拒绝（不依赖 bootstrap 开关）；启动检查谓词分流——真旧库（未标记且无种子墓碑）维持拒启，「墓碑+同键 MANUAL 孪生」并存态 WARN 放行不补回（修掉「撤了重授比撤了不重授更严」自相矛盾）。
- **OAuth2 客户端管理权限起点补齐（全档，ADMIN_NOTICE 先例）**：固定图新增 oauth2/client 五路由行与 ADMIN_OAUTH2_CLIENT 四档类型级授权（VIEW/CREATE/UPDATE/DELETE）——原默认部署下 PUBLIC 客户端注册不可达（Gateway 未映射 403 + QueryGate 无授权起点恒拒），T-ACCESS-084 交付的公开客户端流程端到端打通；存量库重启 fail-fast 按既有口径备份重建。

### Fixed

- **同运算符右侧分组的 CEL 条件可以保存（T-ACCESS-179）**：共享 CEL 运行时的规范化同构校验此前把 `a && (b && c)`、`a || (b || c)` 这类同运算符右侧分组的合法表达式判为「与原表达式不一致」而拒绝（保存返回 20031，实时校验返回 `valid=false`）；现在同运算符的 `&&`、`||` 链按操作数序列比较，这类写法保存为平铺形式（`a && b && c`），与直接这样写的条件是同一身份。其余结构差异照旧拒绝（如双重否定 `!(!(x))`，去掉多余的一层即可通过）。

- **墓碑孪生行写守卫按操作维度判定（T-ACCESS-171）**：管理角色上，固定图种子被离线撤销后，同一资源上其他操作的手工授权行此前会被当成孪生行置为只读（撤/改/挂子权限返回 20075）；现在只有操作位命中墓碑被撤销操作位的行才只读。

- **后台冻结字段分类**：已删除/停用的字段引用标记 FAILED，仍有效但授权撤回的引用标记 DENIED；在线未知与无权选择继续统一拒绝。

- **干净检出的前端生产构建（T-ACCESS-131）**：将公开构建默认值 `frontend/.env` 纳入版本管理，避免默认环境文件被根忽略规则排除后，生产页面因缺少路由模式停在加载状态；部署密钥和本地环境覆盖继续忽略。

- **登录审计连接占用（T-ACCESS-117）**：登录事务边界不再被独立审计借连接嵌套等待；保留登录与重置密码的行锁保护。登录日志表已随 T-ACCESS-164 移除，失败留痕改为本地 WARN 日志（事务未正常完成时原因固定为「登录事务未正常完成」）；生产连接池配置和登录协议保持。

- **场景审查修复**：资源类型选择器继续加载后续页；新增用户必须选择默认树普通组织；自动授权边界在编辑与保存区可见；外链菜单按实际 path 导航。
- **文件与诊断契约**：文件元数据移除无效 fileUrl，鉴权 POST 下载支持 UTF-8 文件名；来源解释保留有效空目标与 codeType，发布代次以字符串保持精度；互斥冲突证据带判定主体。
- **删除与示例安全**：角色和资源全拒删除明确失败，混合批量返回实际结果；子报表最终检查前核对业务真实父归属。

- **逐任务评审修复批（2026-10-06）**：
  - `updateUser`/`resetPassword` 收敛为触达列 patch 写（UpdateEntity）——整实体回写会把非锁读快照的凭据列（password/force_reset_pwd）一并写回，交错下静默恢复旧密码哈希、旧 OAuth2 凭据复活；对称消除档案列陈旧值覆盖。
  - OAuth2 authorize 签发关键段行锁串行化+锁窗内会话复核（同 login 拍板延伸）——关闭「在途授权经已吊销会话签出携带新指纹的授权码（旧凭据链最长活 refreshTokenTtl）」窗口。
  - `redirect_uri` 点段逃逸拒绝（`/../`、`/%2e%2e/` 解码后点段一律拒绝，归一不变式）——原前缀匹配放行后前端导航归一即投递出注册前缀。
  - 条件更新轨对 DB 载入旧规则豁免 64KiB 输入限额（jsonb 读回必然重排膨胀，实测 44KiB 入 66KiB 出——近限条件仅改名/停用不再被拒）；前端 config/条件提交前 parse→stringify 紧凑化（拍板「服务端豁免+前端紧凑化」）。
  - `user-role/full-sync` items 允许空清单（`@NotEmpty`→`@NotNull`，对齐资源通道先例）——最后一名成员删除后的 FULL 校准路径不再必 400。
  - 成员搜索 phone/email 改模糊匹配（对齐契约与 keyword 同口径，原 XML 等值使部分输入静默空结果）。
  - 授权草稿两处：确认放弃即清内存变更（关闭「旧主体×新类型」错分区重建窗口）；恢复草稿重定基到当前基线行（展示与提交载荷恢复一致，消除 20041 整批拒绝且再编辑不可修复的死局）。
  - `UserLoginRowLockPgIT` 时序断言改确定性编排（原终态断言依赖未受控锁授予顺序，合法时序下假失败；该测试此前从未真实跑绿）。
  - `OrgTreeConfigAppServiceImpl` 分页缺省参数改兜底访问器（原 canonical 裸拆箱，缺省提交 NPE→500，全仓唯一残留点）。
  - 权限拒绝解释 `conditionEvaluated` allow 侧基准为 raw（T-PERM-107 变更点，本次补区分性回归锁——混合 allow（raw 含条件事实、retained 已过滤）报 true；此前测试 mock 同放两集合不构成锁）。
- **P3 清扫批**：SMS 退役现在时残留 9 处、SDK 镜像/perm-client 依赖旧口径、`RFC 8252` 归因残留、契约 orgType String 残留与「Phase 2 决策」旧原文、domain-config 旧 400 口径、§20.1 分段表对齐枚举权威、§11.4 补 20074/20075、grantSource 值域四处、v1.2→v1.4 引用、Redis 弱默认注释×4、AGENTS 基建档 .env 前置与工程基线指针、ci.yml frontend job 注记、Q-065 计数对齐、复评轮次词×2、capability sync 清单计数、runbook 权威范围/过程语/回链、deployment 备份与恢复容器内临时文件唯一化+恢复验证显式指向恢复库、判别表三处（认证仲裁细分码/30003 归因/M2M 401 回落）、30003 避让指引、is-log 权威值锚定、SDK 验签 fail-closed 与 type update trailing 回归锁、authorize-preview 入启动防护清单与安全矩阵。

- **操作独占位写入约束与自动填写（T-PERM-098）**：操作创建及更新显式传入的 `binaryBit` 必须为 `1…2^62` 正数单比特，非法值写前返回 20044，避免直接 API 向内置类型写入碰撞位后破坏准入快照；inheritMask 负数语义保留，存量相关坏位仍报 20071。前端新增自动填写同类型最小空闲单比特，补齐高位字符串、范围及重复占位校验，位用尽阻止新增。

- **协议 DTO 派生校验 getter 泄露线格式致 SDK 请求全量 400（T-API-004 claude 外评 P2）**：record 上的 `@AssertTrue` is-getter（如 `isExtraConflictFree()`）被 Jackson 识别为序列化属性（`"extraConflictFree":true` 随请求带出），而服务端全局 mapper 为 `cacheObjectMapper` 裸 `ObjectMapper`（严格模式，未知字段天然 400）——**Java SDK 接入方**经 `PermissionFeignClient` 序列化请求 DTO 调 `resource-entity/update`（及存量的 `auth/check`、`auth/batch-check`）会被未知字段拒绝恒 400，端点对 Java 客户端 100% 不可用（前端手写 JSON 与仓内测试不经 Jackson 序列化 DTO，故全绿掩盖）。修复：全部派生校验 getter 加 `@JsonIgnore`（九张 DTO：本批七张 + 存量同根 `AuthCheckReq`/`BatchAuthCheckReq`——T-PERM-058 引入的同款 is-getter，用户拍板同批修；`OperationPermission.getEffectiveBits` 先例），并加通用不变量锁「线格式键集==record 组件集 + 严格 mapper 往返成功」（九张 DTO 反射全覆盖）。附带修正：空白拒绝正则补 `(?U)`（Java `\s` 默认仅 ASCII，全角空格 U+3000/NBSP 此前可绕过）；`service-config/save` 创建分支拒清空标志的判定保持在门禁后（预判上移会构成服务存在性 oracle——无 MANAGE 者凭 20044/403 差异探测 serviceCode 是否已登记，对齐 T-ADMIN-029「先门禁后存在性」先例）。

- **公告状态机对齐 DDL（T-ADMIN-029）**：`notice/create` 创建即置 `status=1`（=已发布）而 `publish` 置 `status=2`（=已撤回）——DDL 权威 0=草稿/1=已发布/2=已撤回，实际行为完全颠倒：草稿创建即对全员可见、发布动作反而把公告从可见面撤下。修复后创建=草稿（对接收者不可见）、发布=已发布（仅目标受众可见）、撤回=不可读不可标已读、撤回后重新发布已读状态延续。同批：公告删除级联清理已读记录（Controller javadoc 历来声称「会同时处理用户已读记录」但实现从未清理）；`detail`/`page` 补 `ADMIN_NOTICE:VIEW` 门禁（此前任何登录用户可读任意公告含草稿）；`update` 受众 `USER→ALL` 切换时 `target_ids` 真置空（UpdateEntity 显式列集，此前忽略 null 列残留旧受众数组）。
- **成员候选与分配门禁统一（T-ORG-003）**：`user/member-candidates` 门禁由固定 `ORG:UPDATE@targetOrgId` 改为与 `user-org/assign` 同权——先验证目标组织存在（`ORG_NOT_FOUND`），再按目标 orgType 解析成员动作码（普通组织 `ORG:MANAGE_MEMBER`、岗位 `ORG:ASSIGN_POSITION_USER`）。仅持成员动作权（无 `ORG:UPDATE`）的有限管理员此前在选择器一步即 403（首管理员全码掩盖，F005）；可见范围裁剪与已绑定排除不变，仍不得编辑组织结构。契约总册门禁表与 §7.2/§8.8/§8.9/§8.10 旧 `ORG:UPDATE` 句同批校准。
- 资源同步「解挂」不落库：全不传父字段的 UPSERT 更新已存在行时旧父边残留（`applied=true` 且版本已推进、同版本重发被 STALE 挡）——改为 UpdateEntity 显式清 parent 列（grok 外评 P2）。
- `docs/ops/runbook-full-sync.md` 同步步骤与重试决策表对齐上述语义（此前仍指导为异类型父显式传 `parentResourceTypeCode`）。
- compose `GATEWAY_CORS_ALLOWED_ORIGINS` 透传改 `-` 形态——显式置空（=禁用 CORS）此前被 `:-` 默认值吞掉，文档承诺的关闭路径到不了容器（claude 外评 P3）。
- 发布文档修正：quickstart 授权闭环补「持角色用户/令牌来源」获取路径与密钥分发范围表述；deployment.md §4 真实 IP 边界改准确口径（Gateway IP 条件只消费直连对端地址，多层代理下真实 IP 不可用——codex sol 外评 P2）；nginx.conf 注释对齐实际 hash 路由；registry/pending-problems 归档连带锚点回写；rebuild-runbook JWT 密钥口径随 fail-fast 更新。
- **OAuth2 授权码客户端关联校验（T-ADMIN-028）**：授权码只能由签发时的客户端凭自身 `clientId`+`clientSecret` 兑换——他客户端（同租户/跨租户）凭合法凭据交叉兑换拒绝 `OAUTH2_CODE_INVALID`（10905）并消费授权码；redirect/PKCE 等校验不能替代该绑定。失败尝试留痕（`OAUTH2_FAILED` 日志；原落 `sys_login_log`，该表已随 T-ACCESS-164 移除）。
- **资源批量创建查重身份补全（T-PERM-076）**：batch-create 查重从仅按 `tenant+code` 收敛为完整业务键（tenant+resourceType+code+归一 codeType，同 DDL 唯一键）——同 code 跨资源类型/同类型跨 codeType 的合法创建不再被误拒；批内同完整键重复首项胜出、逐项跳过（部分成功），不再整批撞唯一索引 SQL 失败；畸形项（code/name 空白）宽容收集跳过，不再以 NOT NULL 违例连坐整批；全批资源类型码缺失不再整批 NPE 500（落既有逐项跳过分支）；成功响应 `id` 经完整键回查校准（此前批量创建返回的 id 恒为 null）。
- **操作创建掩码缺省归一（T-PERM-077）**：`operation-permission/create` 省略 `inheritMask` 不再以 NOT NULL 违例 500——服务端在唯一创建入口归一缺省为 0（与显式 0 等价，响应回读归一值）；掩码值不做符号校验（掩码看位不看正负，2026-09-22 定案），既有拒绝面（`binaryBit` 必填、code/类型码大写、同类型同码/同位唯一索引）不变。
- **岗位停用后可发现与恢复（T-FE-057）**：组织与用户页「岗位管理」列表不再固定只查启用项——默认显示全部状态并新增状态筛选（启用/禁用，服务端参数），被禁用的岗位带红色「禁用」标注保留在管理列表中，可经编辑弹窗重新启用（此前禁用后岗位从列表消失、无任何 UI 恢复入口，仅可直连 API 改回）。禁用岗位上的成员挂载/移除等写操作维持可用（运行时权限由后端事实链剪枝，恢复后自动生效）；用于分配的岗位候选（授权页主体树）仍仅显示启用项。
- **列表与候选选择器分页闭合（T-FE-058）**：三处固定第一页/硬上限截断消除——①岗位管理列表改用 `/org/page` 既有 `orgName` 服务端模糊搜索+分页（此前固定第一页 100 条+本地过滤，第 101 个岗位不可见不可编辑）；②岗位「添加成员」弹窗改用 `/user/member-candidates` 既有 keyword+分页远程搜索（此前固定第一页 100 条本地过滤，第 101 个可见用户选不到；已选用户跨搜索词/翻页保留）；③用户详情「分配角色」选择器迁 `/abstract-role/list` 远程搜索+分页（第 201 个功能角色可达可分配，见 Removed 节）。另：新增岗位弹窗上级组织恢复预选当前组织（此前恒默认根组织、须手选否则提交被拒）；岗位卡片「位置」列父组织路径恢复显示（orgTree 未接线恒显示「-」）；岗位成员展开加载失败显示错误占位+重试（此前误显「暂无成员」空态）。
- **类型表单与服务表单的系统设置移出扩展属性（T-FE-087）**：自定义资源类型的资源维护方、来源服务、关系性质、允许主类型、所有者角色只经各自的字段修改，值合法时不出现在「扩展属性」文本框，文本框里出现这些键时提交前拦截；服务表单以「可同步的类型」三个输入项维护 `syncTypes`（此前只有一个 JSON 文本框，按提示文字填写会覆盖已有的同步白名单，该服务的同步随后全部被拒）。修复关系性质从专属或通用改回普通资源后保存被拒（表单写入了空的允许主类型数组）。扩展属性里的其余键保存时逐字保留；接口与错误码不变。
- **清空类型所有者后的指针残留（T-FE-088）**：编辑没有所有者指针的自定义资源类型时，选择一个所有者角色再清空，此前指针仍随保存提交，服务端把类型的授权根迁移到这个已被清空的角色，而选择器显示为空。现在清空选择表示不变更所有者：有原指针时回写原指针，没有原指针时不提交指针。后端不变。
- **类型所有权声明变更冲突的提示文本（T-PERM-126）**：`type-definition/update` 返回 `TYPE_OWNERSHIP_CHANGE_CONFLICT`（20056）时，提示不再拼接声明的记录默认文本（`Ownership[managedMode=SYNC, syncSourceService=…] -> Ownership[…]`），改为可读描述，例如「类型所有权声明不可变更（类型下存在有效资源行）: DEMO_FIELD，业务服务维护（example-service）→ IAM 管理员维护」。错误码与拒绝条件不变。保存与读取两侧的声明结构规则合并为一份实现，保存侧的拒绝原因、顺序与错误码不变。

## [0.1.0] - 2026-09-16

首个预览版（preview）：核心产品链路第一次以「一条命令全栈跑起来」的形态对外可验证。

### 新增（能力概览）

- **权限引擎**：资源-操作-角色三位一体 RBAC，条件权限（时间/IP/内联与管理页双轨）、范围权限（scopeMode 四态）、角色互斥（授权时校验 + sync 通道逐条守卫）、资源依赖自动补全、类型授权根（AUTHORITY_ROOT 首授种子）、资源类型级所有权门禁（MANAGED/SYNC）。
- **统一查询引擎**：`PermQueryEngine` 单入口（check/batch-check/query-resources/query-scopes），判定面继承 + 目标模式三态；网关级鉴权（接口快照本地匹配 + 30 秒撤权边界，fail-closed）。
- **管理面**：12 能力包单体 access-service——组织与用户（默认树 + 生命周期）、角色、资源与操作定义、类型定义、权限授予（记录级聚焦编辑）、权限条件、冲突规则、业务域分类（CLASSIFY + 全局域动态补集）、服务与接口映射、系统配置、操作日志、菜单、字典、文件（文件夹级授权）。
- **认证**：Sa-Token 会话（Bearer 头、Cookie 通道双端关闭）+ OAuth2（授权码 + PKCE / 刷新令牌）。
- **多租户底座**：tenant_id 行级隔离（租户上下文 + TenantFactory）；空库幂等 bootstrap（首管理员 + 固定图最小授权）。
- **SDK**：perm-client（Feign 远程查询）、perm-gateway（Gateway 鉴权插件）；示例服务 example-service（单受保护接口，经 Gateway 鉴权 + 身份回显）。
- **部署编排**：`docker compose --profile app` 全栈一键预览（前端 nginx 同源反代 + 三服务镜像）；统一 URL 命名空间 `/api/access/**`（外部路径=服务路径）。
- **文档**：快速开始、生产部署基线、API 契约总册、引擎三册、扩展指南（业务服务接入 / 自定义资源类型）。

### 已知限制（preview 边界）

- 单租户试运行：租户开通/运营能力未交付（固定租户 1）。
- 角色生命周期：功能角色仅 BASIC_ROLE（PERSONAL/GROUP_ROLE 未交付；GROUP_ROLE 写入口已删除）。
- 动态数据权限（scopeMode → SQL 端到端）与自动授权暂缓（写入口预留禁用态，等需求重申）。
- 无数据库迁移框架：DDL 变更 = 销毁重建（`docker compose down -v`），不适用于有存量数据的环境。
- bootstrap 与文件存储均为单实例约束；多实例横向扩展未验证。
- 发布物仅源码形态（无制品仓库/镜像分发）；CI 为最小两 job（单测 + Testcontainers 全量），无发布流水线。

[Unreleased]: https://github.com/fage-org/Access-Mesh/compare/v0.1.0...HEAD
[0.1.0]: https://github.com/fage-org/Access-Mesh/releases/tag/v0.1.0
