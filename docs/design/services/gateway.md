---
doc_type: design
title: Gateway 服务设计
status: adopted
domain: gateway
last_reviewed: 2026-12-14（T-ACCESS-182：「与权限中心的约定」限流表述改为网关层限流未建设、登录与验证码入口的防爆破限流在 access-service）；此前 2026-12-14（T-ACCESS-181：准入快照拆为服务路由表与用户准入候选两层——路由表按服务共享一份、写入缓存时编译为精确路径表加预编译 PathPattern 列表，匹配输入改为共享 normalizedPath；两层协议 schemaVersion 4 且网关只认 4，与 access-service 整批切换不留兼容期；准入路由的路径模式只接受精确路径或前缀加 /**；InvalidationMarker 按租户×层分片且全程无锁，回源登记随最后一个等待者取消上游，失效标记的清理约定补全为四条（按快照删除、代际发号、两次读取的次序）；本地判定序补 tenantId 回显校验；BrowserSessionFilter 仅在请求携带 Cookie 时切线程；网关与 access-service 同款的按路径放行判定统一读规范化路径；旧合并快照目录、端点与版本 1 至 3 的兼容接收全部下线）；此前 2026-12-13（T-ACCESS-180：前置路径规范化 PathNormalizationFilter、SignatureEnrichFilter 切 Ed25519 内部身份凭证签发并带密钥标识与过期时刻头、HeaderEnrichFilter 注入主体类型头、清洗清单增签名附属头；路径两侧相同的硬约束、身份头名与下游有效期上限改为协议常量、时钟偏差的可接受窗口、`X-User-Name` 不在签名域内、防火墙默认行为作为已接受边界）；此前 2026-12-10（T-ACCESS-176：快照协议提版至 schemaVersion 3、候选带显式条件身份、条件时区由快照单源下发，网关用共享 CEL 运行时本地求值可下发条件与本地判定四态计数，旧版快照 1、2 兼容接收）；此前 2026-12-10（T-ACCESS-175：本地判定序过渡期——带条件候选一律回源、无条件分支判据须同时看 gatewayEvaluable，部署与回滚顺序（不得单独回滚 gateway）；删除 JSON 规则本地求值与 `ConditionEvalUtils`/`GatewayPushableRules`；主动失效补互斥规则变更的 tenantWide 形态）；此前 2026-12-06（T-ACCESS-167：租户门禁改单键读取与按需回源，会话校验凭据代次）；此前 2026-12-06（T-ACCESS-165：公告自服务两端点随通知能力移出匿名白名单）；此前 2026-12-05（T-ACCESS-164：403 拒绝由同步下游审计改为网关本地日志）；此前 2026-11-17
---

# Gateway 服务设计

本文档是 Gateway 服务的精简设计入口。旧版完整设计已归档到 `../../archive/2026-04-28/gateway-design.full.md`，仅用于追溯。

## 职责边界

- 作为系统唯一流量入口，负责路由、Token 校验、白名单、请求上下文注入和接口级鉴权。
- **路由拓扑（T-ACCESS-042 单命名空间，2026-09-15；T-ACCESS-010 的 /admin+/perm 合并路由与 auth-routes 直通路由随之退役）**：`Path=/api/access/**` 单路由指向 `lb://access-service`（`metadata.serviceCode=access-service`，无 StripPrefix——外部路径=服务路径）；`Path=/api/example/**` 指向 `lb://example-service`（同规则）。旧服务发现目标 `lb://admin-service`、`lb://permission-center` 已删除，无别名兼容。外部服务经 service-config 声明接口不得占用 `/api/access` 命名空间（按第二段路由，天然不可达）。
- 不直接读取业务库或权限中心数据库。
- 鉴权采用**操作准入快照模式**（T-ACCESS-059 无迁移期切换，T-ACCESS-181 拆为两层；T-PERM-001 旧 API:ACCESS 快照链已删）：调用权限服务（access-service）`POST /api/access/auth/interface-admission-routes` 拉取该服务的完整启用路由表（同服务所有用户共享一份），`POST /api/access/auth/interface-admission-candidates` 拉取该主体的候选分支投影，两层各自缓存在本地内存判定，不再每请求打 RPC。
- 只处理入口安全和路由职责，不承载业务权限管理页面或授权配置。

## 核心链路

1. 接收客户端请求，先经入口路径处理（Sa-Token 防火墙 + `PathNormalizationFilter` -88，见「路径规范化与内部身份凭证」），再按规范化路径匹配白名单（会话入口族精确清单——T-ACCESS-042 收窄后不整族放行 `/api/access/auth/**`：`/api/access/auth/{captcha,login,logout,userinfo,user-menu}`、`/api/access/auth/oauth2/**`、`/api/access/user/reset-password`（T-GW-009 自助改密通道；原公告自服务两端点 `notice/my-notices`、`notice/read` 已随 T-ACCESS-165 移出白名单）；运行时鉴权端点不放行（`check`、`batch-check`、`query-resources`、`query-scopes`、`interface-admission` 与两层准入快照 `interface-admission-routes`、`interface-admission-candidates`），无 `/actuator/**`——actuator 经独立管理端口提供，T-GW-007）。注意：白名单为 Spring 列表配置——Nacos 远端 `gateway.yml` 携带同键列表时**整体替换**本地清单（非合并）；自建远端配置须与本地清单同步维护，否则已从本地清理的路径会在远端旧清单下继续免鉴权放行（2026-10-06 拍板补提示，与 CORS/管理端口「远端优先+校验器」口径对齐——白名单无启动校验器，靠本提示与部署纪律兜底）。
2. `AuthTokenFilter`（-70）验证租户原生 Sa-Token，读取单令牌会话保存的租户代次、凭据代次与强制改密标记，并从账号会话读取当前凭据代次（任一缺失或令牌凭据代次与账号当前值不一致时直接 401，先于 `updateLastActiveToNow` 校验，杜绝旧令牌触发活跃续期；T-ACCESS-167 / T-ACCESS-168）。独立平台端点按 `PlatformEndpoints` 精确 POST 清单透传，由后端独立平台认证域校验；OAuth2/M2M 继续走各自透传终验链。
3. 清洗客户端伪造的安全 Header（含 IP 转发头，见下节 T-GW-008），再注入可信 `X-Tenant-Id`、`X-Request-Id`、`traceId`、主体标识等上下文，并为用户请求签发内部身份凭证（见「路径规范化与内部身份凭证」）。
4. **租户即时门禁（T-ACCESS-167 / T-ACCESS-168）**：`TenantGateFilter`（-65）在查询权限快照前对共享门禁做单键 `GET`（无 Lua、无正向 L1）。键缺失、格式非法、类型不符（`WRONGTYPE`）或处于预阻断（`BLOCKED`）时经 `TenantGateResolver` 调用 access-service 的 `POST /internal/tenant-gate/resolve` 回源（内部密钥直连、同租户并发请求进程内合并、不缓存结果），不直连数据库。判定顺序：除 `WRONGTYPE` 外的 Redis 读取故障，或回源失败、超时、没有返回可信事实 → 503/11113（非 `WRONGTYPE` 读取故障不回源）；租户停用 → 403/11112；租户代次或凭据代次落后 → 401；强制改密用户不能进入业务链。已透传的会话自助、OAuth2、M2M 入口由后端执行同一门禁；协议权威见[租户生命周期](../tenant-lifecycle.md#redis-gate)。
5. **准入快照鉴权**（T-ACCESS-059；T-ACCESS-181 拆为两层）：分别查服务路由表缓存（`(tenantId, serviceCode)`）与用户准入候选缓存（`(tenantId, subjectTypeCode, userId, serviceCode)`）——两层都可用则本地四态判定；任一层缺失、已过有效期或被失效标记，在同一个 5 秒全链路硬截止内并行回源缺失的层（`interface-admission-routes` / `interface-admission-candidates`），写入缓存后再判定，可用的另一层照常复用。
6. 允许时转发到目标服务；权限拒绝为统一 403，认证和门禁故障分别保留其状态码。拒绝时在网关本地输出一条 `GATEWAY_DENY` WARN 结构化日志（requestId 与 403 响应体同值，另有 tenantId/userId/serviceCode/method/path/reason/clientIp，身份不可解析时为 null；T-ACCESS-164），不再同步调用下游审计接口，拒绝响应不因日志而延迟。

## 认证通道汇总矩阵（T-ACCESS-154，2026-11-17）

> 本表是**导出视图**，只做导航：一行一通道回答「什么请求走哪条链、互斥表现是什么、最终由谁验证」。规则的唯一权威仍是下列各节、[access-service-architecture](../access-service-architecture.md) §6.2 安全策略矩阵与契约总册（§24 服务认证、网页会话契约）及对应测试；通道规则变更时须同步本表。通道维持各自独立（T-ACCESS-154 核查评估：合并通道损失安全语义或兼容承诺，统一认证入口为负收益；Cookie 在网关内部适配为 Bearer 后即走共享下游链）。

| 通道 | 识别条件（网关侧） | 网关动作 | 互斥 / 边界 | 终验归属 |
|---|---|---|---|---|
| 匿名白名单 | 路径命中 `gateway.whitelist.paths` 精确清单（会话入口族 + 自助改密；原公告自服务两端点已随 T-ACCESS-165 移除） | WhitelistFilter（-80）置 skipAuth 直接放行 | 清单外不放行（含 `/actuator/**`，经独立管理端口提供）；整族 `/api/access/auth/**` 不放行，运行时鉴权端点须走会话/权限校验 | 服务层门禁（登录态等按端点各自声明） |
| 浏览器 Cookie | 租户/平台两身份域固定名认证 Cookie + 会话标记 | BrowserSessionFilter（-85）校核来源、同域凭据混用、页面标记与 token-session 绑定，内部适配为 Bearer 走既有链；同步 DAO 读取只在请求携带 Cookie 时切到 boundedElastic | 同身份域 Cookie+Bearer → 拒绝（400，契约网页会话节）；另一身份域 Cookie 共存不构成混用；平台 Cookie 不随租户业务流量下发 example-service | 网关既有认证/门禁/准入链 + access-service 服务端重复校核 |
| Bearer 会话 | `Authorization: Bearer <uuid>`（Sa-Token 租户用户会话） | AuthTokenFilter（-70）读取会话标记（租户代次、凭据代次、强制改密标记）+ TenantGateFilter（-65）门禁单键 GET、按需回源与标记比对 | 与同域 Cookie 互斥（见上）；M2M 半头/缺头凭证回落本链 401 | 网关终验（会话与门禁）+ 快照准入四态判定 |
| OAuth2 委托 | 命中 `gateway.oauth2.passthrough-paths` 且 Authorization 为三段式 Bearer JWT（形态识别，不验签） | OAuth2PassthroughFilter（-79）置 skipAuth，Authorization 原样透传 | uuid 会话令牌、无 Authorization、非 Bearer 形态不透传（回会话链）；不注入身份头与签名 | access-service：验签 + 撤销黑名单 + 客户端启用 + clientIds/scope/audience 路径门禁 |
| M2M 服务凭证 | 完整 `X-Credential-Id`+`X-Credential-Secret` + 精确 M2M 路径清单（单源 `M2mCredentialEndpoints`） | M2mCredentialFilter（-75）置 skipAuth 透传，网关不验密 | 半头/缺头回落会话链 401；完整凭证打管理端点同回落 401（管理端点不被凭证旁路） | access-service 仲裁器验密 + M2M 白名单强制 |
| 平台端点 | `PlatformEndpoints` 精确 POST 清单 | WhitelistFilter（-80）识别并置 skipAuth 透传 | 平台身份不进入租户维护链路（见下文平台边界）；独立于租户会话域 | access-service 平台认证域（platform-operator 独立会话） |
| 登录即可辅助端点 | Bearer 会话链上路径命中 `gateway.permission.authenticated-only-paths` 精确清单（T-ACCESS-175：`/api/access/permission-condition/check-expression`） | AuthTokenFilter（-70）与 TenantGateFilter（-65）照常校验，PermissionFilter（-60）跳过操作准入快照直接转发 | 未登录 401、租户停用 403 不变；不进匿名白名单、不占固定图；清单外路径仍走快照准入 | access-service 服务层（该端点为纯无状态校验，无额外门禁） |

> 通道互斥由过滤器序与 skipAuth 约定承载：请求 ID（-100）→ 头清洗（-90）→ 路径规范化（-88）先于全部通道过滤器；白名单（-80）先于透传类过滤器（-79/-75）；透传类只认自身凭证形态，未命中者回落会话校验链（-70）。Cookie 适配完成后即 Bearer 会话链，不存在双通道并存判定。

## 请求头清洗与客户端 IP 重建（T-GW-008，2026-09-10）

**信任面背景**：外部传入的 `X-Forwarded-For` / `X-Real-IP` 是客户端可伪造的 IP 声明。T-PERM-057 条件评估拉平后，IP 条件（当时为 JSON 规则的 IP 白/黑名单；T-ACCESS-175 起为 CEL 条件里的 `request.ip`）消费面扩大到管理面写门禁，「持合法凭证 + 伪造 XFF」成为现实绕过面。收口定案（2026-09-10，[历史定案原文](../../archive/2026-09-26/decision-registry-before.md)）：**Gateway 清洗 + 重建**，弃可信代理链配置（trusted-proxies，成本与单层 Gateway 主拓扑定位不匹配）。

- **清洗（`HeaderCleanFilter`，order -90）**：`gateway.header.clean` 列表加入 `X-Forwarded-For` / `X-Real-IP`，外部传入一律删除；另扩列 `X-Forwarded-Host/Port/Proto/Prefix` 与 `Forwarded`（RFC 7239）——同属外部可伪造转发声明，当前三服务零消费，配合下条启动护栏防未来任一服务消费转发声明时伪造面复活（注意：清洗对 `forward-headers-strategy=framework` 场景**不生效**——Spring 的 ForwardedHeaderTransformer 在全部过滤器之前消费转发头，须靠护栏拒绝）。匹配按 HTTP 头名大小写不敏感（RFC 7230），小写变体（`x-forwarded-for`）一并清除——变体缝隙曾对整个清洗列表有效（含 clean 列表既有全部内部头）。
- **forward-headers-strategy 启动护栏（`ForwardHeadersStrategyGuard`，codex 外评 P1 处置 2026-09-10）**：`server.forward-headers-strategy=framework` 时 Spring Boot（ReactiveWebServerFactoryAutoConfiguration 条件注册）会启用 ForwardedHeaderTransformer，其在 `HttpWebHandlerAdapter.handle` 首指令（全部 WebFilter 之前）把外部 `X-Forwarded-For` 解析进 `request.getRemoteAddress()` 并删除转发头——清洗来不及参与，`resolveClientIp` 直用 remoteAddr 与 XFF 重建消费的都是伪造 IP（spring-web 6.1.5 + spring-boot 3.2.4 字节码实证）。护栏启动校验：`framework`/`native` 一律拒绝启动（native 在 WebFlux 下无 transformer 不污染，同拒防语义混淆），允许缺省/`none`（Spring Boot 默认）；回归锁钉五分支（缺省/none/NONE 放行，framework/FRAMEWORK/native 拒启）。
- **重建（单一可信来源）**：HeaderCleanFilter 清洗后以 Gateway 自身观测的 `remoteAddr` 重建 `X-Forwarded-For: <remoteAddr>`。Gateway 5 在未启用 trusted-proxies 时还会在出站阶段删除转发头，因此 `ClientIpHeadersFilter` 在框架头过滤链末位再次仅按 socket 对端重建单值 XFF；不读取客户端转发声明，也不启用代理信任。access-service 门禁条件评估（`ConditionEnvironment` 的 `clientIp`，T-ACCESS-175 取代旧 `PermEvalContext`）、失败留痕日志（HttpRequestUtils）消费该值，网关回源在线准入判定与本地 CEL 求值（T-ACCESS-176）直接使用 remoteAddr。remoteAddr 不可得时移除 XFF（下游按自身 remoteAddr 兜底）；其他转发声明保持清除。`GatewayApplicationConfigTest` 驱动实际装配的完整出站头过滤链，覆盖伪造多值头及无对端地址两种形态。
- **网关自身提取客户端 IP 直用 remoteAddr**（`PermissionFilter.resolveClientIp`）：不读任何请求头——即使清洗配置被误删，网关侧传给在线准入与本地 CEL 求值的 `clientIp` 也不采信可伪造头；下游消费重建 XFF（值同为该观测值）。
- **实现约束（存量缺陷修复）**：清洗必须走 `headers(h -> h.remove(...))` 显式删除，**禁止**「构建干净头副本再 `putAll`」——`ServerHttpRequest.Builder#headers` 的 consumer 收到的是原请求头的可写视图，`putAll` 为叠加语义，清洗项不会被移除（归并起旧实现即因此从未真正删除过头，仅靠下游注入 filter 的 set 覆盖兜底；T-GW-008 实测修正并以回归锁钉住）。重建用 `set`（替换）——清洗配置误删时外部任意 XFF 值/多值也被覆盖为单值观测值。
- **部署前提（多层 LB / nginx / CDN 拓扑）**：Gateway 观测到的是**代理出口 IP**，按真实客户端 IP 的黑白名单在此类拓扑下不工作（所有客户端同呈一个代理 IP）。要么接受白名单只配到代理出口段（粒度变粗），要么把 IP 过滤上移到能看见真实客户端 IP 的最外层可信设施（nginx/WAF）；如需 Gateway 层精确采信真实客户端 IP，须重新评估已弃的 trusted-proxies 方向（另立项）。详见 `.claude/rules/security-standards.md` §7 与 `access-service-rebuild-runbook.md`。

<a id="gateway-identity-credential"></a>
## 路径规范化与内部身份凭证（T-ACCESS-180，2026-12-13）

Gateway 向下游注入的用户身份头里，`X-Tenant-Id`、`X-User-Id`、`X-User-Type` 三枚由一份**内部身份凭证**背书：Gateway 用独占的 Ed25519 私钥签发，下游只持公钥验签。`X-User-Name` 不在签名域内：网关会清洗并覆盖客户端自带的同名头，但下游无法凭签名确认它没有被改动。它取自会话、只供展示，仓库内的下游服务都不读取它，不要用于授权判断或审计留痕的身份取值。签发、验签与路径规范化的实现都在 `perm-common`（`RequestPathUtil`、`GatewayIdentitySigner` / `GatewayIdentityVerifier`、`GatewayIdentityCredential`），全仓唯一实现；设计依据见[重构方案 §8.2](../iam-architecture-refactoring-design.md#s8-2-gateway-sign)。

### 前置路径规范化（`PathNormalizationFilter`，order -88）

**入口有两层**。第一层是 Sa-Token 1.46 的防火墙（`SaFirewallCheckFilterForReactor`，WebFilter，先于网关全部 GlobalFilter，未显式配置、按默认规则开启）：按原始路径检查，含 `..` 或 `.` 段、`;`（含 `%3B`）、`//`、`\`、`%2E`、`%2F`、`%5C`、`%25`、控制字符的请求直接以 HTTP 200 + `text/plain`「非法请求：<原始路径>」结束，不进入白名单、会话、门禁、准入，也不转发下游；Host、HTTP 方法、请求头与参数另有同类钩子。防火墙按框架默认生效，仓库不另行配置——这是已接受的边界：这类拒绝的状态码是 200、响应体是纯文本，不进 JSON 信封，按状态码统计的监控看不到它。能穿过这一层的只有无害变体——非保留字符的百分号编码（如 `%63aptcha`）、尾斜杠、查询串。

第二层是 `PathNormalizationFilter`：在请求 ID 生成（-100）与请求头清洗（-90）之后、全部通道过滤器之前，对原始请求路径 `request.getURI().getRawPath()` 调 `RequestPathUtil.normalizedPath`，结果写入 exchange attribute（`PathNormalizationFilter.NORMALIZED_PATH_ATTRIBUTE`）。规则以 `RequestPathUtil` 的 Javadoc 为准，要点：

- 查询串与片段不属路径；按原始 `/` 切段，每段丢弃首个原始 `;` 起的矩阵参数；空段（重复斜杠、尾斜杠）与 `.` 段丢弃。
- 百分号编码归一：只解码非保留字符 `A-Z a-z 0-9 - . _ ~`，其余（含 `%2F`、`%3B`、非 ASCII、空格）不解码并统一输出为大写十六进制转义——`%2F`、`%3B` 不会升格为分隔符。
- 段为 `..`（含解码后为 `..` 的 `%2E%2E`）、路径不以 `/` 开头、转义或编码非法 → **HTTP 400**（信封 message「请求路径非法」，带 requestId；日志 `GATEWAY_REJECT reason=invalid-request-path`，不回显原始路径），后续过滤器都不执行。默认配置下这类请求已被第一层拒绝，本层是防火墙被关闭或规则未覆盖时的第二道拦截。
- 含 `|`、`\`、畸形 `%`、裸非 ASCII 字节的请求在进入过滤器链之前已被 Reactor Netty 拒绝，不属本过滤器。

消费者：`WhitelistFilter`、`OAuth2PassthroughFilter`、`SignatureEnrichFilter`（T-ACCESS-180），以及 `PermissionFilter` 的准入路由匹配、authenticated-only 清单与在线回源传入的路径，`BrowserSessionFilter` 的入口分类，`M2mCredentialFilter` 的端点匹配，`TenantGateFilter` 的强制改密放行（T-ACCESS-181）——网关全部按路径放行的判定都经 `PathNormalizationFilter.normalizedPath(exchange)` 取规范化路径。`/api/access/auth/%63aptcha` 因此与 `/api/access/auth/captcha` 同样命中白名单（按原始路径匹配时前者不命中，匿名请求 401）；已登录请求的编码变体经网关按规范化路径签发、下游收到原始路径后各自规范化，验签一致（E2E `ExampleProtectedApiE2EIT`）。转发之后 access-service 的同款判定——匿名公开路径（`RequestContextInterceptor.isPublicPath`）、平台端点与 M2M 判定、凭证白名单（`ServiceAuthArbiter`）、服务端 `BrowserSessionFilter` 的入口分类——同样改用共享 `normalizedPath`，网关与下游对同一资源的尾斜杠、重复斜杠与非保留字符编码变体结论一致。

### 签发（`HeaderEnrichFilter` order -50、`SignatureEnrichFilter` order -35）

对未置 skipAuth 且解析出租户与用户的请求：`HeaderEnrichFilter` 注入 `X-Tenant-Id`、`X-User-Id`、`X-User-Type`（主体类型码，取自会话）与 `X-User-Name`（取自会话，仅供展示，不在签名域内），`SignatureEnrichFilter` 随后签发凭证并写入三枚签名头（同名头一律覆盖）：

| 头 | 取值 |
|---|---|
| `X-User-Signature` | Ed25519 签名，Base64URL 无填充 |
| `X-Signature-Expires-At` | 过期时刻（秒级 Unix 时间）= 签发时刻 + `gateway.signature.time-to-live` |
| `X-Signature-Key-Id` | 签发私钥的标识（`kid`），下游据此选公钥 |

**签名域**：域前缀 `accessmesh-gateway-identity-v1` 与八个字段依次按「UTF-8 字节长度:字节」成帧拼接——`tenantId | userId | subjectType | targetService | httpMethod | normalizedPath | clientIp | exp`。长度前缀使字段边界不依赖任何分隔符（路径、IP 等取值受请求方影响，用分隔符拼接可以被构造成字段串位）。取值来源：`targetService` = 路由元数据 `serviceCode`（未声明或空白时取 route id），下游的本服务标识配置须与之一致；`httpMethod` = 请求方法；`normalizedPath` = exchange attribute；`clientIp` = Gateway 观测的 socket 对端地址（与 T-GW-008 重建的 `X-Forwarded-For` 同值），对端地址不可得时以空串参与签名；直连下游时 `X-Forwarded-For` 由连接方自报，客户端 IP 一项只约束经 Gateway 的重放。凭据因此只对「同一租户、同一用户、发往同一服务的同一方法同一路径」有效：改写任一字段、挪到别的路径或服务、过期、`kid` 未登记，下游一律拒绝。

**路径两侧必须相同（硬约束）**：凭证绑定的是 Gateway 看到的外部规范化路径，下游按自己读到的请求 URI 重建，两者规范化后不相等就全部拒绝。仓库内的写法是路由不改写路径（不配 `StripPrefix`、`RewritePath`、`SetPath`），下游不配置 `server.servlet.context-path`（确需配置时只能等于路由的外部前缀）。新增路由时带路径改写，该服务的全部已登录请求都会验签失败（access-service 回 HTTP 403，starter 接入方回信封 30003）。网关没有针对路由配置的启动校验，这条约束靠配置评审保证；接入写法见[接入指南 §2.1](../extension-guide.md#21-接入步骤)。

**不签发的情形**：skipAuth（匿名白名单、平台端点、OAuth2 透传、M2M 透传——这些通道不注入身份头，下游对「有身份头无凭证」拒绝）；会话属性缺用户或租户。目标服务取自路由元数据——Spring Cloud Gateway 只在路由命中后才进入过滤器链，不设「无路由」分支。会话属性有用户却缺主体类型码属装配错误，直接抛出，不签一份缺字段的凭证。

**清洗**：`gateway.header.clean` 含上表三枚签名头与四枚身份头——客户端自带的同名头（大小写不敏感）在签发前已删除，下游收到的身份头与签名头只能来自 Gateway。

### 下游验签与配置

- **验签**：access-service（`SignatureVerifier` / `HeaderSignatureInterceptor`）与 perm-client starter（`GatewaySignatureFilter`）只持公钥清单，用本次请求的方法、原始请求 URI、转发 IP 头首段重建签名域后验签。协议与接入方配置见[接入指南 §2.3](../extension-guide.md#23-sdk-接线)，access-service 侧配置见 [access-service-architecture](../access-service-architecture.md)。
- **配置项**：

| 配置键 | 默认值 | 说明 |
|---|---|---|
| `gateway.signature.active-kid` | 无（环境变量 `ACCESSMESH_SIGNATURE_ACTIVE_KID`） | 当前签发私钥的标识，`[A-Za-z0-9._-]{1,64}`；缺失或非法启动失败 |
| `gateway.signature.private-key` | 无（环境变量 `ACCESSMESH_SIGNATURE_PRIVATE_KEY`） | Ed25519 私钥，PKCS#8 DER 的 Base64（容忍 PEM 首尾行与换行）；缺失或不是 Ed25519 启动失败。私钥只配 Gateway，不分发给任何下游 |
| `gateway.signature.time-to-live` | `60s` | 凭据有效期，自签发时刻起算；须至少 1 秒且短于下游的可接受上限——它是协议常量 300 秒（`GatewayIdentityCredential.MAX_TIME_TO_LIVE_SECONDS`），不提供配置（Gateway 启动时校验 `1s <= ttl < 300s`，越界即启动失败）；超过时下游按「有效期超上限」拒绝。时钟：下游与 Gateway 的时钟偏差须落在「下游领先不足一个有效期，且落后不超过有效期上限减有效期」之内（默认即领先不足 60 秒、落后不超过 240 秒）——下游快于 Gateway 达一个有效期，全部凭证按「已过期」拒绝；下游慢于 Gateway 超过有效期上限减有效期，全部凭证按「有效期超上限」拒绝。网关有效期越接近 300 秒上限，能容忍的下游落后越小；全链路保持 NTP 同步 |

身份头名是协议常量：租户、用户、主体类型三枚身份头的头名取 `GatewayIdentityCredential` 常量，网关与下游经由同一组常量读写，不提供配置项（`gateway.header.enrich` 只保留请求 ID 与用户名两个头名）。头名一旦可配，改动配置就会让下游按固定头名读不到身份，全部已登录请求验签失败。

密钥对生成、多 `kid` 轮换与撤销见[部署基线 §11](../../ops/deployment.md#11-密钥轮换)。回归锁：perm-common `RequestPathUtilTest` / `GatewayIdentityVerifierTest`；gateway `PathNormalizationFilterTest` / `SignatureEnrichFilterTest` / `WhitelistFilterTest` / `HeaderEnrichFilterTest` / `HeaderCleanFilterTest` / `GatewayApplicationConfigTest`；下游适配层 `HeaderSignatureInterceptorTest`（access-service）、`GatewaySignatureFilterTest`（starter）；真实链路 E2E `BasicRoleGrantVerticalSliceE2EIT`、`ExampleProtectedApiE2EIT`。

## M2M 凭证放行链（T-PERM-070，2026-09-20）

接入方 per-service 静态凭证（`X-Credential-Id` + `X-Credential-Secret`）经 Gateway 的放行形态（认证协议与状态表权威见 [service-authentication.md](../service-authentication.md) 与契约总册 §24）：

- **`M2mCredentialFilter`（order -75，白名单 -80 之后、会话校验 -70 之前）**：**完整凭证头 + 精确 M2M 路径清单**（单源 `common` 模块 `M2mCredentialEndpoints`——与服务端仲裁器白名单同一份，防双源漂移）命中时置 `skipAuth=true`，跳过用户认证（AuthTokenFilter）与用户权限过滤（PermissionFilter），**仅透传、由 access-service 仲裁器终验**（Gateway 不做凭证验证）。半头/缺头/非 M2M 路径不识别 → 回落 AuthTokenFilter 401；完整凭证头调管理端点同回落（401）——管理端点不被凭证旁路。**禁止把 /api/access/** 整体加入白名单**。
- **`InternalSecretFilter` 按路由目的与凭证头收窄（T-GW-014，取代 T-PERM-070 的「无凭证头时兜底注入」口径）**：仅对**实际路由目的为 access-service**（判据=路由 URI host，与 route id 无关）且无凭证头的请求注入 X-Internal-Secret——携带任一凭证头（X-Credential-Id/X-Credential-Secret）即不注入，凭证请求由服务端按凭证链终验；路由到其他业务下游的用户请求不携带该头（密钥不出平台信任域——此前业务进程可经用户流量持续读到轮换后的新值），路由属性缺失 fail-closed 不注入；Gateway 自身权限客户端（`PermissionClient` 直连带密）与租户门禁回源客户端（`TenantGateResolver`）不经本过滤器。
- 凭证头不加入 `gateway.header.clean` 清洗列表（接入方外部携带即合法通道；X-Internal-Secret 清洗保留防外部伪造密钥）。

## OAuth2 委托令牌透传（T-ACCESS-013，2026-08-22）

`AuthTokenFilter` 只认租户用户 Sa-Token uuid 会话，业务路径上的 OAuth2 JWT 会被 401。为支持 access-service 资源服务器显式开放业务 API：

- 新增 `OAuth2PassthroughFilter`（order -79，白名单 -80 之后、会话校验 -70 之前）：命中 `gateway.oauth2.passthrough-paths`（Ant 通配，**外部路径口径**，默认空 = 无业务路径默认开放）**且 Authorization 为 Bearer 三段式 JWT**（形态识别与下游 JWT 分支同口径，不验签——伪造 JWT 透传后下游验签 401）时设 `skipAuth=true`，跳过会话校验/权限校验/身份头注入/身份头签名，`Authorization` 头原样透传下游（HeaderClean 清单不含 Authorization），由 access-service 开放路径门禁（验签 + 黑名单 + 客户端启用 + scope/audience/clientIds）判定。
- **租户 uuid 会话令牌与无 Authorization 头的请求不启用透传**（评审 P1 修复）：走正常 AuthTokenFilter 会话校验 + PermissionFilter 接口鉴权，租户原生会话认证路径不变——否则透传路径上 uuid 会话会被下游共享 Redis 会话分支接受，绕过 Gateway 接口权限。
- `/api/access/auth/**`（运行时鉴权端点除外）已由白名单精确清单覆盖（userinfo 等端点透传，无需重复配置）。
- **部署约束（T-ACCESS-042 更新）**：无 StripPrefix，Gateway 与 access-service 匹配同一路径（开放路径配置于 `access.oauth2.resource-paths`，双侧天然同形）；`InternalSecretFilter` 注入的 X-Internal-Secret 对开放路径同样携带（合法流量恒经 Gateway；开放路径均在 /api/access 命名空间、路由目的即 access-service，T-GW-014 目的收窄后不受影响）——原「启动防护禁止开放路径位于内部凭证前缀」守卫已随单命名空间退役（双凭证并存不构成机制冲突，见 OAuth2ResourcePathProperties；注意不在 `/api/access/auth/oauth2/**` 下的开放路径会被内部凭证分支遮蔽——运行期 400 缺 X-Tenant-Id，access 侧启动告警提示）。
- 门禁语义权威说明见 `../access-service-architecture.md` §6。


<a id="platform-tenant-boundary"></a>
> **平台运营与租户边界**：平台运营者不代客户管理，平台身份不能进入租户维护用户、组织、角色或业务授权；[首管理员密码重置](../tenant-lifecycle.md#tenant-admin-handoff)为用户明确允许的凭据恢复例外，限定首管理员且必须审计，不扩展为任意用户管理。采用独立于租户的平台身份体系；所有租户均从运营入口开通，租户 1 不因 ID 获得特权或固定编码。规则见[租户生命周期](../tenant-lifecycle.md)与[运营契约](../access-service-api-contract.md#contract-section-26)。租户请求的 `X-Tenant-Id` 始终对应已认证的租户身份；不支持双 Header（`X-Tenant-Id` + `X-Target-Tenant-Id`）切换租户。`TenantManager.ignore()`（见 project-rules.md）仅用于内部测试/迁移场景，非平台运营授权，禁止用于生产跨租户业务访问。原“未来 platform-admin 增量支持代操作”的方向不适用于 Q-063。

## 操作准入快照鉴权（T-ACCESS-059；T-ACCESS-181 拆为两层；旧 API:ACCESS 快照链随无迁移期切换删除）

> 旧链（`interface-snapshot` 拉取 / `InterfaceSnapshotMatcher` / `check-interface` 回退）网关侧消费已删，服务端旧端点已随 T-ACCESS-062 删除；旧 API 授权迁移/配套回滚支持已退出（T-ACCESS-073），当前仅支持当前 schema 新建库。日常发布仍须停止旧节点并清除缓存/在途加载，见[暂停恢复手册](../../ops/runbook-service-mode-switch.md)。协议与判定序权威＝[契约总册 §25](../access-service-api-contract.md#operation-admission-protocol)。

准入快照是**两层独立协议与本地缓存**（T-ACCESS-181，设计依据[重构方案 §10.1](../iam-architecture-refactoring-design.md#s10-1-gateway)）。拆分前每个用户缓存一份「服务全部路由＋本人候选」的合并快照，内存随在线用户数 × 服务路由数膨胀，并逼近单快照 240 KiB 合并载荷瓶颈；拆分后服务路由表按服务共享一份，候选只存用户命中的分支。

### 缓存模型

| 项 | 形态 |
|---|---|
| 缓存载体 | 自身唯一 `CacheService`（L1_ONLY），两个目录：路由表 `gw:interface-admission-routes`、候选 `gw:interface-admission-candidates` |
| 路由表缓存 | key `(tenantId, serviceCode)`——identifier = `serviceCode`，完整键 `{tenantId}:gw:interface-admission-routes:{serviceCode}`，同服务所有用户共享一份。值 `AdmissionRoutesSnapshot`：线格式 `InterfaceAdmissionRoutesResp`（schemaVersion / 时效 / configGeneration / `routes[]` 完整启用路由与要求）＋写入缓存时编译一次的 `AdmissionRouteTable`（精确路径 `HashMap`＋预编译 `PathPattern` 列表），缓存命中后直接用编译结果匹配。容量 4096 |
| 候选缓存 | key `(tenantId, subjectTypeCode, userId, serviceCode)`——identifier = `subjectTypeCode:userId:serviceCode`，完整键 `{tenantId}:gw:interface-admission-candidates:{identifier}`。值 `InterfaceAdmissionCandidatesResp`（schemaVersion / 主体回显 / 时效 / `operationCandidates[]` 候选分支投影 / `conditionTimeZone`），只存候选。容量 50000 |
| 鉴权方式 | 本地内存判定（路由表取全部命中与歧义检测 → 唯一要求 → 候选分支），不按用户权限裁剪规则集 |
| TTL | 两层各 15s 兜底（主靠 Redis pub/sub 主动广播；TTL/容量由 catalog 声明，`accessmesh.cache.catalogs."gw:interface-admission-routes".*` 与 `."gw:interface-admission-candidates".*` 运维覆盖，任一层有效 TTL>15s 启动失败；T-ACCESS-060 边界推导收口：最坏陈旧＝access 事实族 L2≤10s＋构建耗时≤5s（回源截止约束——expiresAt 在构建完成后计算，构建期事实年龄继续增长）＋快照有效期 15s（按服务端 expiresAt 门禁）＝30s 压线达标（0 余量），方程由两侧启动校验器锁定） |
| 命中可用性 | 命中的层还须未被失效标记、且快照自身 `expiresAt` 未到。过期是自然的 miss（缓存 TTL 与服务端 `expiresAt` 起点差＝回源延迟，缓存尾部存在「缓存仍在、快照已过期」窗口）：驱逐该层后回源重载，不写 503 |
| 未命中处理 | 缺失的层在同一个 5 秒全链路硬截止内并行回源（`interface-admission-routes` / `interface-admission-candidates`），写入缓存后再判定，可用的另一层照常复用；回源错误信封（data=null，20070/20071 等）或下发的路由表无法编译 → 503 配置故障，不缓存不伪装用户无权限 |

### 本地判定序（`InterfaceAdmissionMatcher`，四态）

固定顺序：**逐层校验版本／时效／回显 → 完整路由匹配与歧义检测 → 取得唯一要求 → 评该要求的条件分支**（契约 §25.2）：

1. 校验（两层各自做，任一失败 `CONFIG_FAULT`——终端 503，不 stale-allow、不回落旧链）：`schemaVersion` 为已知版本（当前只认 4）、`authorizationStage=OPERATION_ADMISSION`、`expiresAt` 未过期、`tenantId` 与请求租户一致、`serviceCode` 与请求的路由服务一致（两层各自缓存，键串档不得被当成本租户本服务的快照）；候选层另须 `subject` 回显与请求主体一致（同上，不得被当成该用户的候选）、携带有效 `conditionTimeZone`。
2. 路由：对**共享 `normalizedPath` 规范化后的请求路径**查预编译路由表（`perm-common` 的 `AdmissionRouteTable`——与 access-service 在线判定是同一份实现）——精确路径命中与通配命中合并去重取全部命中；无命中 `DENY`（未注册拒绝，ALL 不放行未注册，N15）；命中要求多于一个 → `CONFIG_FAULT`（20070 等价本地检测，N14）。矩阵参数、重复斜杠、尾斜杠与非保留字符编码的写法得到与规范写法相同的命中集合，精确路由不会被 `/reports/export;x=1` 这类写法绕开而落到较弱的通配路由上。路径模式只有两种形态——规范化精确路径，或规范化前缀加尾部 `/**`（`*`、`?`、`{var}` 等写法在保存入口拒绝，契约 §25.1）。
3. 候选分支（该要求的 `operationCandidates[]`，OR 语义）：
   - 候选类别为 `CONTEXT_DEFERRED` → 标记回源，继续遍历（仅上下文子行提供的候选恒不可本地评估，父运行时判定归在线/业务；
     即便其条件身份字段误标成无条件、或带有可下发文本，也不在本地求值）。
   - 严格按显式 `conditionKind` 分流，**不以 `conditionId` 是否为空判定无条件**：
     - `UNCONDITIONAL`（候选类别为 `ALL` / `INSTANCE`）→ `ALLOW`（MAY_ENTER，业务层做最终检查）；候选类别缺失或未知 → 标记回源。
     - `MANAGED` / `INLINE` 带 `conditionExpression` → 用 `perm-common` 共享 CEL 运行时在本地求值：通过 → `ALLOW`；
       未通过（含求值失败——畸形地址、变量未绑定、求值异常，一律按不通过处理）→ 本分支不成立，继续遍历；
       不带文本（引用主体或资源变量，不可下发）→ 标记回源。
     - `CONTEXT_DEFERRED` → 标记回源；`conditionKind` 缺失或未知 → `CONFIG_FAULT`。
4. 遍历结束：无通过分支但有回源标记 → `FALLBACK`（调 `/api/access/auth/interface-admission` 在线判定，context 仅承载 `clientIp`，MAY_ENTER 放行 / DENY 403 / 错误信封 503）；否则 `DENY`（403 正常准入拒绝）。

> **协议版本与条件求值（T-ACCESS-176；T-ACCESS-181 提版）**：两层快照协议为 **`schemaVersion = 4`**（`InterfaceAdmissionRoutesResp.CURRENT_SCHEMA_VERSION` 与 `InterfaceAdmissionCandidatesResp.CURRENT_SCHEMA_VERSION` 同值），每个候选带显式条件身份——`conditionKind`（`UNCONDITIONAL` / `MANAGED` / `INLINE` / `CONTEXT_DEFERRED`）与 `conditionExpression`（仅当表达式只引用 `request.*` 时下发的规范化 CEL 文本；旧 `conditionRules` 字段已随协议删除）；候选快照顶层 `conditionTimeZone` 由 access-service 单源下发部署级条件时区。网关与 access-service 消费同一份 `perm-common` CEL 运行时（编译、规范化、求值与 `cidrMatch`）：`request.ip` 取网关自身观测的 `remoteAddr`（单一可信来源，T-GW-008），`request.date` / `request.time` / `request.hour` / `request.dayOfWeek` 按快照单源下发的 `conditionTimeZone` 由判定时钟换算——网关不另设 `access.condition.timezone`，消除两侧配置漂移；快照缺时区或时区非法立即 `CONFIG_FAULT` 返回 503。条件文本无法编译（传输损坏、超长度或节点数上限）按不可本地评估转回源，不猜结论。回归锁：`InterfaceAdmissionMatcherTest`（含「`conditionId` 为空的内联条件不放行」「缺失/非法条件时区 503」「上下文子行候选恒回源」）与 `PermissionFilterTest.LocalConditionEvaluation`。
>
> **版本与部署顺序（T-ACCESS-181 起不留兼容期）**：网关只认 `schemaVersion = 4`，未知版本立即 `CONFIG_FAULT` 返回 503。拆分前的合并快照协议（版本 1 至 3）随 `interface-admission-snapshot` 端点下线，网关不再兼容接收——网关与 access-service 整批切换，回滚同样整批（见[部署手册](../../ops/deployment.md)）。`PermissionFilter` 提取 `clientIp` 的口径不变（直用 Gateway 自身观测的 `remoteAddr`，单一可信来源，T-GW-008）。

> **候选独立保留（沿 P1-② 语义）**：服务端投影按「type-operation＋条件身份＋候选类别」归并，无条件与各条件分支独立成条——一条分支评估失败不覆盖另一条已成立来源，配合 Matcher OR 语义保证"任一通过分支即 MAY_ENTER"。

### 主动失效（T-PERM-006 / T-ACCESS-008 / T-ACCESS-181）

Gateway 启动后订阅 Redis topic `perm:invalidate`。access-service 写路径在事务提交后发布 `PermInvalidateEvent(tenantId, roleIds, userIds, serviceCodes, tenantWide)` JSON，Gateway 收到后经统一 `CacheService` 协同清理两层本地缓存（T-ACCESS-008 设计定案：用户级精确 + 租户级兜底；T-ACCESS-181 按两层展开）。每个维度都先递增代际／标记（作废在途回源）、再清理缓存条目——失效前启动的旧回源无法在清理后重新写入：

- `tenantWide=true`（`ROLE_MUTEX` 角色互斥规则变更，T-ACCESS-175）：不看集合载荷，该租户两层整体清理——受影响的用户/服务集合不可枚举；纯 `PERM_MUTEX` 规则变更不影响准入快照，不触发 `tenantWide` 广播。
- 仅 `userIds`：候选层按用户精确清理（跟踪索引与在途回源登记枚举该用户在该租户全部服务的候选键，覆盖用户角色关系变化）；路由表与主体无关，不动。
- 仅 `serviceCodes`（服务配置/接口映射变更）：路由表逐服务清理，候选层同样按服务清理——清理该服务下全部用户的候选（跟踪索引与在途回源登记枚举）。新增路由后已有用户的候选缓存若不联动驱逐，会在 TTL 内漏掉新操作而误拒 403（2026-12-12 定案，已回写重构方案 §10.1）。
- 含 `roleIds`，或 `userIds` 与 `serviceCodes` 并存：候选层按租户整体清理——Gateway 无本地反查角色影响用户集合的能力，过度失效方向安全；回源惊群由 per-key in-flight 去重缓解。带 `serviceCodes` 时路由表仍逐服务清理。
- 广播丢失或订阅断线时由快照 TTL（≤15s）兜底（T-ACCESS-060 边界推导裁定：接收侧不实现单独的代次匹配检查，由失效代际 epoch＋TTL 承载；广播丢失时旧代次快照最长存活快照 TTL，属文档化接受面）。
- `serviceCodes` 的上游来源（T-ACCESS-060 收口）：映射增删改/FULL、服务配置保存与模式/启停切换、操作定义/覆盖变更（类型→所需操作→映射服务超集），以及**条件规则/启停/删除**——`PermissionChangeAspect` flush 对 `markConditions` 通道统一按「引用条件的授权类型→该类型所需操作→映射服务」安全超集反查并入广播（N19，管理页条件全覆盖；授权行内联条件随授权变更走 `markRoles`，T-ACCESS-175；不沿旧授权资源=API 资源联接）。

广播契约定义在 `perm-common` 的 `PermInvalidateEvent`，由 access-service 发布端与 Gateway 订阅端共享，避免跨模块事件结构漂移。

### 快照失效标记与回源防护（T-GW-005 / S-006 / T-ACCESS-008 / T-ACCESS-181）

> T-ACCESS-008：stale store、stale-allow 续命、`invalidatedKeys` 的 stale 门禁语义随可切换 fail-mode 一并删除；仍有效能力——**失效代际校验、逐层 per-key 回源去重、订阅重连全量清空**——如下。

**显式失效与代际校验**：`InvalidationMarker` 按 `tenantId` 分片（`ConcurrentHashMap<Long, TenantEpochState>`，全程无锁）：每个租户两层各一个代际（`AtomicLong`），每个键（租户 × 层 × identifier 的 `MarkerKey`）一个标记（键代际＋失效位）。回源开始前取 `LoadToken(keyGeneration, tenantEpoch)`；提交采用「先校验 → 写入 → 再校验」，写入前后 token 都有效才算写入成功，否则丢弃结果并重试一次（重试共享同一截止时刻）或转 fail-closed——禁止旧回源结果复活已撤销权限。单租户的租户级清理只递增本租户本层的代际、丢弃本层的键标记，其他租户与其他层的标记和在途回源不受牵连；清除失效位只清位、不归零键代际（归零会让标记之前取得 token 的在途回源重新成为当前代际）。

**逐层 per-key 回源去重**：路由表与候选各有一个 `InterfaceSnapshotLoadRegistry`——同一层同一 key 的并发请求共享同一次上游加载；任一层未命中只回源该层。最后一个等待者取消（如下游 5 秒截止超时）时立即取消上游并移出登记（T-ACCESS-181 修正：原 `Mono.cache()` 实现在订阅数归零时不向上游传递取消，HTTP 调用会继续跑到自己的超时，晚到的超时告警串到别的请求上，T-ACCESS-177 遗留）；上游失败不重放，等待者收到错误后的重试会发起新的加载。

**跟踪索引**：失效器维护候选层本地跟踪索引（`MarkerKey → userId`，Caffeine），TTL/容量跟随 `gw:interface-admission-candidates` 的有效配置（经 `accessmesh.cache` 覆盖后的最终值），与主缓存同步过期。仅用于用户级/服务级候选失效枚举；索引缺失（毫秒级定时器偏差）的残留条目与广播丢失同等语义——由快照自身 ≤15s TTL 兜底，在 30s 安全预算内（设计定案 2026-08-21：TTL 兜底，不降级租户级清理）。用户级/服务级候选失效的候选键同时包含在途回源登记（首次回源尚未登记索引时撤权，在途回源被代际作废重试）。孤立标记按 60s 周期清理，清理与租户级失效丢弃标记都按「取快照 → 递增该租户该层的代际 → 删除」进行，删除只针对快照里的条目并按「键＋标记值」匹配——递增之后才写入的标记不被删除；连同标记代际取自租户内发号器、取 token 先读层代际后读键代际、校验先读键代际后读层代际，清理与标记交错时「标记之前取得 token」的旧回源不会复活（四条缺一不可，理由见 `InvalidationMarker` 类注释）；递增代际会保守作废清理前的其他 token，仍走相同截止时间内的一次重试或 503，不改变 TTL 与回源预算。

**订阅重连：重连即全量清空**：与 Redis 断线重连后，先递增全部租户两层的代际（在途回源作废重试），再对两个 catalog 分别执行跨租户 `evictAll`（`CacheService.evictAll(catalog)`，不依赖跟踪索引推导租户——索引与主缓存是独立 Caffeine，容量压力下索引会先于主缓存淘汰），后续请求按需回源。pub/sub 无持久化，断线期间事件不可追回，全量清空确保安全；惊群由 per-key in-flight 去重缓解。

### 配置项

| 配置键 | 默认值 | 说明 |
|---|---|---|
| `gateway.permission.snapshot-load-deadline` | `5s` | 快照加载全链路墙钟硬截止（含服务发现/LB、连接、发送、处理、响应读取解码及失效竞争重试；两层并行回源共享同一截止）；同一授权请求内所有尝试共享同一截止，超时不写缓存并固定 fail-closed 503。上限 5s，超限启动失败 |
| `gateway.permission.service-url` | `lb://access-service` | 权限服务地址（T-ACCESS-010：目标由 permission-center 切换） |
| `gateway.permission.interface-admission-path` | `/api/access/auth/interface-admission` | 在线准入判定（回退实时鉴权用，T-ACCESS-059） |
| `gateway.permission.interface-admission-routes-path` | `/api/access/auth/interface-admission-routes` | 服务路由表拉取（本地判定主路径，T-ACCESS-181；同服务所有用户共享一份） |
| `gateway.permission.interface-admission-candidates-path` | `/api/access/auth/interface-admission-candidates` | 用户准入候选拉取（本地判定主路径，T-ACCESS-181） |
| `gateway.permission.tenant-gate-resolve-timeout` | `500ms` | 租户门禁回源总时限（T-ACCESS-167）；超时按 503/11113 拒绝，上限 5 秒，非正值或超限启动失败。回源端点固定为 `/internal/tenant-gate/resolve`（与 access-service 同源常量，不可配置），不在网关路由表内 |
| `gateway.permission.authenticated-only-paths` | `[/api/access/permission-condition/check-expression]` | 仅要求已登录租户会话、免操作准入快照校验的无状态辅助端点清单（T-ACCESS-175）；仍须经 `AuthTokenFilter`、`TenantGateFilter` 与签名链（未登录 401、租户停用拦截），不纳入匿名白名单 |
| `accessmesh.cache.catalogs."[gw:interface-admission-routes]".l1-ttl` | `15s`（catalog 声明） | 路由表缓存 TTL 兜底；有效值 >15s 启动失败（`GatewayCacheBoundaryValidator` 对两层目录各自校验；T-ACCESS-060 边界推导收口：与上游 L2≤10s、回源截止 5s、快照有效期 15s 构成最坏陈旧 30s 压线达标，双侧方程锁） |
| `accessmesh.cache.catalogs."[gw:interface-admission-routes]".l1-maximum-size` | `4096`（catalog 声明） | 本地路由表最大条目（按租户 × 服务计） |
| `accessmesh.cache.catalogs."[gw:interface-admission-candidates]".l1-ttl` | `15s`（catalog 声明） | 候选缓存 TTL 兜底；有效值 >15s 启动失败（同上） |
| `accessmesh.cache.catalogs."[gw:interface-admission-candidates]".l1-maximum-size` | `50000`（catalog 声明） | 本地候选快照最大条目 |

> T-ACCESS-008 已删除配置：`gateway.cache.l1.ttl-seconds` / `max-size`（统一到 catalog + `accessmesh.cache` 覆盖）、`gateway.cache.l1.stale-grace-seconds`（stale-allow 删除）、`gateway.permission.fail-mode`（固定 fail-closed，不可切换）。

> T-ACCESS-047：连接类地址占位符化——`NACOS_SERVER_ADDR`（discovery/config server-addr，默认 `127.0.0.1:8848`；三服务同键）、`REDIS_HOST`/`REDIS_PORT`（有默认）、`DB_HOST`/`DB_PORT`（access-service）；`REDIS_PASSWORD` **必填无默认**（T-ACCESS-086 密钥基线，compose 以 :? 强制，本地须显式 export——2026-10-06 逐任务评审修正旧「默认值=原硬编码」伞下口径）。容器化部署（compose `--profile app`）经环境变量覆盖为服务名；部署形态与密钥清单见 [docs/quickstart.md](../../quickstart.md) 与 [docs/ops/deployment.md](../../ops/deployment.md)。

### 失联兜底模式（T-ACCESS-008 固定 fail-closed）

> T-GW-001/T-GW-002/T-GW-003 历史实现的 `closed`/`open`/`stale-allow` 三模式及 stale store 已于 T-ACCESS-008 删除，权限回源失败**固定 fail-closed**，不可配置、不得绕过授权或使用过期结果。

| 场景 | 行为 |
|---|---|
| access-service 不可达（网络错误、超时、5xx） | 503 `SERVICE_UNAVAILABLE`（fail-closed） |
| 快照加载超过 5 秒全链路硬截止 | 不写缓存 + 503（`reason=deadline_exceeded`） |
| 显式失效（`perm:invalidate` 已到达）后回源失败/在途回源代际失效 | 503（权限主动撤销 > 不可达兜底） |
| 快照匹配 DENY / FALLBACK 且 interface-admission 失败 | 403 / 503 |

**核心原则：权限主动撤销 > 服务不可达兜底；任何不确定性一律拒绝。**

### 监控指标

Gateway 通过 Micrometer 暴露 Prometheus 指标。依赖 `spring-boot-starter-actuator` + `micrometer-registry-prometheus`。

> **Redis 往返与在线回源占比（T-ACCESS-154 核查拍板，2026-11-17）**：不立专项测量任务。观测面已具备——会话类路径（Cookie 适配后与原生 Bearer 同链）每请求约 2~3 次 Redis 往返（会话键校验、token-session 读、门禁单键 GET），OAuth2/M2M 透传网关侧 0 次；快照回源仅未命中时发生（5s 全链路硬截止），占比由 `cache.l1.hits/misses`（catalog=`gw:interface-admission-routes` / `gw:interface-admission-candidates`）、`gateway.perm.unreachable`、`gateway.perm.fallback` 直接观测；准入在线回源的占比看 `gateway.perm.local-decision{decision=FALLBACK}`（T-ACCESS-176：可下发条件已在网关本地求值，只有不可下发的条件分支才回源），需要数据时从管理端口 Prometheus 取，零开发。

**端点暴露（T-GW-007 收口）**：`health/info/prometheus/metrics` 全部仅经**独立管理端口**提供——`management.server.port`（默认 8081，`GATEWAY_MANAGEMENT_PORT` 可覆盖）+ `management.server.address`（默认 127.0.0.1 仅同机可达，`GATEWAY_MANAGEMENT_ADDRESS` 可放开）。注意：端口类变量**不支持空串禁用**——空串经 Binder 绑定为 null（等于未配置），管理端口回退主端口；此时默认 address 仍在会触发 Boot 同端口地址校验启动失败（fail-fast），仅端口与地址同时清空才真正回退为「actuator 主端口匿名可达」。主端口 8080 **不提供任何 `/actuator/**` 端点**（白名单同步移除，主端口 `/actuator/*` 经网关全局异常处理保留 404 状态码返回）；存活/就绪探针与 Prometheus 抓取一律访问管理端口。注意 Nacos 远端 `gateway.yml` 优先级高于本地 application.yml，远端覆盖需保持一致的收敛口径。

#### 计数器

| 指标名 | Tag | 含义 |
|---|---|---|
| `gateway.perm.unreachable` | `source=snapshot` | 快照回源不可达计数 |
| `gateway.perm.unreachable` | `source=interface_admission` | 在线准入回源不可达计数（T-ACCESS-059 起） |
| `gateway.perm.fallback` | `mode=closed, reason=denied` | fail-closed 拒绝次数 |
| `gateway.perm.fallback` | `mode=closed, reason=deadline_exceeded` | 快照加载超 5 秒硬截止次数 |
| `gateway.perm.local-decision` | `decision=ALLOW｜FALLBACK｜DENY｜CONFIG_FAULT` | 网关本地判定四态分布（T-ACCESS-176）：可下发条件本地求值得出的 ALLOW / DENY 不经过在线回源，与 FALLBACK 的占比即本地求值的收益 |

> 所有 `gateway.perm.fallback` counter 统一使用 `{mode, reason}` 标签集。原 `mode=open`/`mode=stale` 系列指标随 fail-mode 删除一并移除。

#### 统一缓存框架指标

快照缓存经统一 `CacheService`（L1_ONLY）自动接入框架指标：`cache.l1.hits` / `cache.l1.misses` / `cache.puts`（回源回填）等，tag `catalog=gw:interface-admission-routes` 或 `gw:interface-admission-candidates`（T-ACCESS-181 两层目录名；旧 `gw:interface-admission-snapshot`、`gw:interface-snapshot` 已退役）；上游 access-service 侧另有 `cache.l2.hits`/`cache.l2.misses`/`cache.l2.errors`/`cache.invalidate.failures` 区分 L1/L2 命中、回源与失效失败。

#### Prometheus 告警规则示例

```yaml
- alert: GatewayPermCenterUnreachable
  expr: increase(gateway_perm_unreachable_total[5m]) > 0
  for: 1m
  labels: { severity: warning }
  annotations:
    summary: "Gateway 检测到 access-service 不可达"

- alert: GatewayPermFallbackClosed
  expr: increase(gateway_perm_fallback_total{mode="closed",reason="denied"}[5m]) > 10
  for: 2m
  labels: { severity: critical }
  annotations:
    summary: "Gateway fail-closed 拒绝过多"

- alert: GatewayPermSnapshotDeadlineExceeded
  expr: increase(gateway_perm_fallback_total{mode="closed",reason="deadline_exceeded"}[5m]) > 0
  for: 2m
  labels: { severity: warning }
  annotations:
    summary: "Gateway 快照加载超过 5 秒全链路截止"
```

## CORS 配置终态（T-GW-007，2026-08-25；T-GW-010 修订 2026-09-23）

- **部署前提**：生产前端经 nginx 反向代理成同源（浏览器请求全部同源；nginx `proxy_set_header Host $host` 保留 Host，Gateway 侧 Spring 同源短路判定放行，不消费白名单——**该短路仅在外层 scheme+端口与网关观测一致时成立**：明文 http + 对外默认端口（80）形态。TLS 终结或对外非默认端口形态下，浏览器 Origin（如 `https://<域名>`）与网关观测 URI（明文 http、Host 不带端口——`X-Forwarded-Proto` 按 T-GW-008 清洗、framework 转发策略被护栏拒启，网关无法感知外层 https）scheme/端口不等，同源短路**不成立**，携带 Origin 的请求全部走白名单——此时必须把对外 Origin 列入 `GATEWAY_CORS_ALLOWED_ORIGINS`，不得置空，见部署基线 §1）。开发 vite 代理对浏览器同源、**对 Gateway 是跨域请求**：`changeOrigin: true` 只改写 Host 为代理目标、不删浏览器 Origin 头，到达 Gateway 的请求按 Origin 白名单校验（F012/T-GW-010 修正原「开发经 vite 代理同为同源」表述——它仅对浏览器视角成立）。CORS 消费场景=开发代理转发 + 直连网关调试 + TLS/非默认端口对外部署。
- 配置面：`spring.cloud.gateway.server.webflux.globalcors.cors-configurations.'[/**]'`（Binder 绑定后 map key 为 `/**`）。
  - `allowed-origin-patterns`：默认四个环回 dev 形态 `http://localhost:8848,http://localhost:8890,http://127.0.0.1:8848,http://127.0.0.1:8890`（T-GW-010 拍板四条全放：8848=前端 dev 默认端口、8890=quickstart 避让 Nacos 的替代端口；localhost 与 127.0.0.1 是两个不同 Origin，按字面各占一条；占位符默认值含逗号由 Binder 切分为列表，绑定锁见 `GatewayApplicationConfigTest`），`GATEWAY_CORS_ALLOWED_ORIGINS` 环境变量/Nacos 可覆盖；**显式置空 = CORS 禁用**（同源部署终态：跨域请求被 CorsProcessor 主动 403 拒绝且无 CORS 头，启动 INFO 声明）。
  - `allow-credentials: true`（保持；token 走 Authorization 头，无 cookie 依赖，未来接 cookie 会话时不受影响）。
- **启动 fail-fast**（`GatewayCorsConfigValidator`，校验最终生效值含 Nacos 覆盖后的值）：`allow-credentials=true` 且 origin 列表（`allowed-origin-patterns` 与兄弟键 `allowed-origins`）含任意 `*` 通配 → 启动失败（任意源携带凭证为安全缺陷，含 Nacos 远端旧值回退场景；exact 键通配若漏到运行期会每请求 500）。缺失/显式空均不放行任意源（fail-closed）。
- **诊断口径**（T-GW-010）：CORS 拒绝=403 且响应体无 JSON 信封（浏览器 Console 报 CORS）；路由错误=404 亦为 JSON 信封（`code=404`、message 为 `No static resource` 类文案、无 `requestId`，行为锁见 `GlobalExceptionHandlerTest`）；业务 401/403=JSON 信封（`code=401/403` 且含 `requestId`）——三者可区分；CORS 403 表明请求**已到达 Gateway**（被 Origin 白名单拒绝），不得归因为「未走 Gateway」。用户侧诊断表见 quickstart「常见问题」。
- 匿名白名单（`gateway.whitelist.paths`，会话入口族精确清单——T-ACCESS-042 收窄：整族 `/api/access/auth/**` 不放行、运行时鉴权端点须走会话/权限校验）：`/api/access/auth/captcha`、`/api/access/auth/login`、`/api/access/auth/logout`、`/api/access/auth/userinfo`、`/api/access/auth/user-menu`、`/api/access/auth/oauth2/**`、`/api/access/user/reset-password`（T-GW-009，2026-09-19 定案⑤：自助改密通道——Gateway 快照条目仅由 API 类型 ACCESS 位派生，forceResetPwd 阻断人群（普通用户）不经白名单放行必 403；服务层门禁不变：Sa-Token 登录校验 + 自身路径豁免 / 非自身 `USER:RESET_PASSWORD` 实例级，T-PERM-067；**access-service `SecurityWebMvcConfig` 密钥豁免清单同源同步纳入**——漏同步时 Gateway 对白名单路径仍无条件注入 X-Internal-Secret 且不注入租户/用户头，`RequestContextInterceptor` 内部凭证分支先于会话分支命中纯服务子分支 → 400「缺 X-Tenant-Id」遮蔽、到不了服务层（T-GW-009 双轨评审 P0；链路锁=SecurityMatrixIT 持密无租户头断言 401）；该端点的 API:ACCESS 位自白名单起对 Gateway 不再生效（skipAuth 先于快照鉴权，授权页对它的授予/收回不影响可达性）——bootstrap 固定图保留其 API 行作回滚面，端点边界=服务层门禁（claude 外评 P3，2026-09-19 用户拍板「保行+标注失效」））；原公告自服务两端点 `notice/my-notices`、`notice/read`（T-ADMIN-029）已随 T-ACCESS-165 移除并出白名单，`GatewayApplicationConfigTest` 保留「不再出现在 yml 与 Java 默认清单」的负向锁；`/actuator/**` 已全部移除（管理端口提供，见「监控指标」段）。

## 与权限中心的约定

- 接口级鉴权契约以 `../access-service-api-contract.md`（契约总册）为准（§25 interface-admission 与两层准入快照 interface-admission-routes / interface-admission-candidates）。
- 请求体大小按网关配置实现（`WebFluxConfig` codec `maxInMemorySize` 10MB）；网关层限流未建设（[架构已确认决策 Q3](../architecture.md)，后续按需集成，网关内无限流代码/依赖；登录与图形验证码入口的防爆破限流在 access-service，T-ACCESS-182）；安全响应头在 TLS 终止层配置、Gateway/服务侧不重复注入（[部署基线 §3](../../ops/deployment.md)）；CORS 见上文「CORS 配置终态」段。

## 测试域与 E2E IT（T-ACCESS-021 建链，T-ACCESS-031 分轨）

- gateway 自有测试 = 单元/上下文测试（`GatewayApplicationConfigTest` 等）+ 容器组（缓存失效订阅等），按 surefire 双 execution 分轨（`-DskipTestcontainers=true` 跳过容器组），与 access-service 同款。
- 跨服务 E2E IT（`BasicRoleGrantVerticalSliceE2EIT`、`ExampleProtectedApiE2EIT`）已迁独立 **e2e 模块**（T-ACCESS-031，reactor 末位）：模块 test 依赖 gateway/access-service/example-service 三服务（配方含 logging 排除与 `spring-webmvc` test 依赖——common 对 webmvc 的既有排除使最近路径去重吞掉该件），IT 以**子进程**（独立 JVM）启动各服务、PG/Redis 走 Testcontainers、重启即 kill+respawn；模块整轨随 `mvn test` 执行，`-DskipE2E=true` 跳过（日常全仓跳过、收口必跑）。gateway 因此解除全部跨服务 test 依赖（轻模块，可与 access-service 在 `mvn -T` 下并行）；`GatewayApplicationConfigTest` 的显式 `web-application-type=reactive` 与依赖树带出自动配置的排除保留为防回归护栏。
- E2E 环境免 Nacos：`spring.cloud.discovery.client.simple.instances` 静态实例直连（路由与权限回源 WebClient 同源解析）；真实 Nacos 链路由 compose 手动 runbook 覆盖。执行细节与证据见任务卡 T-ACCESS-021。

## 实现参考

- 整体架构见 `../architecture.md`。
- 权限中心流程见 `../engine/core-flows.md`。
- 旧版详细过滤器链和配置样例见归档文档。

会话配置的共有键由 `SaTokenConfigParityTest` 对两份 YAML 经 Spring 解析、绑定后的有效值逐键对照。Gateway 单侧显式 `is-read-header=true`；access-service 使用 Sa-Token 同值默认，测试同时锁定默认，暂不重复声明。`jwt-secret-key` 仅 access-service 使用。新增单侧键须在对照测试登记用途，未知键导致失败。未注册接口固定拒绝，不提供 `unregistered-policy` 配置。

## 浏览器 Cookie 适配（T-ACCESS-109）

`BrowserSessionFilter`（order=-85，头清洗之后、白名单之前）按[网页会话契约](../access-service-api-contract.md#browser-session-contract)校核来源、同域凭据混用、页面标记与原生 token-session 的绑定。只有请求携带浏览器认证 Cookie 时才把同步 DAO 读取放到 boundedElastic 执行；不带 Cookie 的 Bearer、M2M、OAuth2 透传与匿名白名单请求在本过滤器内不切线程（`BrowserSessionFilterTest` 以线程断言锁定，T-ACCESS-181）。网页登录/注销仅向实际目的为 access-service 的路由转发原请求，由服务端重复校核。其他 Cookie 业务请求在内部适配为现有 Bearer 头，移除浏览器认证 Cookie 与专用会话头，再走既有认证、租户、权限与签名链；不引入可由客户端伪造的“已校核”标记头。平台 Cookie 不随租户业务流量传给 example-service。

原生 Bearer、OAuth2 和 M2M 路径继续按原协议处理。T1 的冲突判定仅针对当前身份域；来源配置须与 access-service 一致，见[部署基线](../../ops/deployment.md)。
