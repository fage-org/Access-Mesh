---
doc_type: task
id: T-ACCESS-183
title: Spring Authorization Server 多租户协议核心与持久化底座（§8.1-1）
status: review
plan: docs/plans/iam-architecture-refactoring-plan.md
domain: access-service
design_refs:
  - docs/design/iam-architecture-refactoring-design.md#s8-1-oauth2
  - docs/design/access-service-api-contract.md#contract-section-6-1
  - docs/design/access-service-api-contract.md#contract-section-6-1-6
  - docs/design/access-service-architecture.md
  - docs/design/project-rules.md
  - docs/ops/deployment.md
depends_on:
  - T-ACCESS-182
acceptance:
  - "接入 Spring Boot `4.0.8` BOM 原生托管的 `org.springframework.boot:spring-boot-starter-security-oauth2-authorization-server`（Spring Security `7.0.7`）；Spring Security `SecurityFilterChain` 严格限定仅接管 `/oauth2/**` 协议端点，对既有 `/api/access/**`、`/internal/**`、`/actuator/**` 不拦截、不破坏既有 Sa-Token / 服务凭证 / 网关签名拦截器链。"
  - "落地按租户独立 Issuer 路径的标准 OAuth2 / OIDC 协议端点：`/oauth2/{tenantCode}/.well-known/openid-configuration`、`/oauth2/{tenantCode}/jwks`、`/oauth2/{tenantCode}/authorize`、`/oauth2/{tenantCode}/token`、`/oauth2/{tenantCode}/revoke`、`/oauth2/{tenantCode}/introspect`、`/oauth2/{tenantCode}/userinfo`；支持 `authorization_code` + PKCE（公开客户端强制 S256）、`client_credentials`、`refresh_token`（验密轮换与撤销）及 OIDC `id_token`，淘汰不安全的 `password` 授权模式。"
  - "Flyway `V1__init_schema.sql` 补齐零物理外键的 SAS 授权/同意持久化表（`oauth2_authorization`、`oauth2_authorization_consent` 等）并更新 `sys_oauth2_client.grant_types` 列注释（DDL 对该列无取值 CHECK 约束，淘汰 `password` 模式由 `Oauth2ClientAppService` 写校验执行）；自定义 `RegisteredClientRepository` 从请求路径 `{tenantCode}` 解析 `tenantId` 并按 `(tenant_id, client_id)` 映射 `sys_oauth2_client` 全字段，保留并更新 `/api/access/oauth2/client/**` 客户端管理接口；`OAuth2AuthorizationService` 与 `OAuth2AuthorizationConsentService` 持久化到 PostgreSQL（保证多实例一致及授权码/刷新令牌原子单次消费）。"
  - "JWT 采用 `RS256` 非对称签名与平台级共享多 `kid` 轮换密钥对（私钥经环境变量或 PEM 文件注入，不落库），claims 完整包含 `iss`（含 `{tenantCode}`）、`sub`、`aud`、`exp`、`iat`、`jti`、`scope`、`tid`、`se`（`session_epoch`）、`cv`（`credential_version`）；`client_credentials` 签发 `sub = client_id` + `subject_type = SERVICE` + `tid = tenantId`。"
  - "落地访问令牌即时撤销（Redis `jti` 黑名单与 `/revoke`、`/introspect` 联动）、refresh token 链绝对期限（`chain_iat`/`chain_exp` 校验阻止无限续期）、刷新/换票时的租户与用户/客户端活跃态及 `session_epoch`/`credential_version` 校验，并复用 [T-ACCESS-182](T-ACCESS-182.md) 限流器接入 `/oauth2/{tenantCode}/token`（IP + 租户/client_id 双维度）。"
  - "在 `docs/design/project-rules.md` 显式登记标准 OAuth2/OIDC 端点（`/oauth2/{tenantCode}/**`）的 RFC 6749 `GET` 与 `application/x-www-form-urlencoded` 为「全 POST+JSON」的协议例外；补齐 RS256 私钥的部署基线配置与测试夹具（`docker-compose.yml`、`.env.example`、`application-test.yml`、`SharedPgItBase.java`、`docs/ops/deployment.md`），并在 `access-service` 容器测试中覆盖 OIDC 发现与 JWKS、跨租户同名 `client_id` 隔离、`authorization_code`+PKCE 与 `id_token`/`userinfo`（本卡通过测试专用 `Authentication` 注入验证协议核心，真实 Sa-Token 浏览器会话桥接由 [T-ACCESS-184](T-ACCESS-184.md) 验收）、`client_credentials`、`refresh_token` 轮换与 `chain_exp` 截断、`/revoke`+`/introspect` 联动、令牌端点限流及既有 `/api/access/**` 零回归。"
design_writeback:
  required: true
  status: done
last_updated: 2026-12-15
---

## 背景

依据[重构方案 §8.1](../design/iam-architecture-refactoring-design.md#s8-1-oauth2)，现行手写 `OAuth2Controller` 采用非标准 POST+JSON 接口且使用对称密钥 `sa-token.jwt-secret-key`，无法与标准 OAuth2 / OIDC 客户端、JWKS 公钥发现与行业生态工具对接。经核查本地 `spring-boot-dependencies:4.0.8` BOM，Spring Boot 4.0.8 已原生托管 Spring Security `7.0.7` 及其正式 starter 坐标 `org.springframework.boot:spring-boot-starter-security-oauth2-authorization-server`（测试坐标 `spring-boot-starter-security-oauth2-authorization-server-test`），阶段三准入前置已满足。本卡落地 SAS 多租户路径式协议核心、PG 持久化、非对称 JWKS 轮换与令牌生命周期安全语义；浏览器会话桥接、前端 SPA 同意页迁移、资源验签切链与旧手写端点退役由紧邻的 [T-ACCESS-184](T-ACCESS-184.md) 承接。

## 范围

| 位置 | 改动内容 |
|---|---|
| `access-service/pom.xml` | 引入 `spring-boot-starter-security-oauth2-authorization-server`（排除默认 `spring-boot-starter-logging` 维持 Log4j2 单一后端）。 |
| `access-service/src/main/resources/db/migration/V1__init_schema.sql` | 新增零物理外键的 `oauth2_authorization`、`oauth2_authorization_consent` 持久化表及必要索引；更新 `sys_oauth2_client.grant_types` 列注释（去掉 `password` 授权模式）；同步 `AccessServiceSchemaPostgresTest`。 |
| `access-service`（`auth.oauth2` / SAS 配置） | 配置隔离的 SAS `SecurityFilterChain`（仅匹配 `/oauth2/**`，其余路径放行给既有 MVC 拦截器链）；启用 `AuthorizationServerSettings.multipleIssuersAllowed(true)` 支持 `/oauth2/{tenantCode}/**` 路径式 Issuer；实现 `TenantPathContextFilter`（解析并校验 `{tenantCode}` 对应有效租户）、自定义 `RegisteredClientRepository`（映射 `sys_oauth2_client` 全字段）、PG 持久化 `OAuth2AuthorizationService` 与 `OAuth2AuthorizationConsentService`、`RS256` 平台级共享 `JWKSource`（经环境变量/PEM 文件支持多 `kid` 轮换）、`OAuth2TokenCustomizer`（写入 `tid`/`se`/`cv`/`aud`/`subject_type`）、refresh 链 `chain_iat`/`chain_exp` 绝对期限守卫、Redis `jti` 撤销黑名单与 `/revoke` + `/introspect` 联动、以及 `/oauth2/{tenantCode}/token` 双维度限流（复用 [T-ACCESS-182](T-ACCESS-182.md)）。 |
| `access-service`（`Oauth2ClientAppService`） | 保留 `/api/access/oauth2/client/**` 客户端管理接口，在创建/更新校验中拒绝已淘汰的 `password` 授权模式，保持「租户内 `client_id` 唯一、跨租户可同名」与 `PUBLIC` 客户端强制 PKCE 约束。 |
| 部署基线、规范与测试夹具 | 新增 RS256 签名私钥的环境变量 / PEM 文件配置至 `docker-compose.yml`、`.env.example`、`application-test.yml`、`SharedPgItBase.java` 及 `docs/ops/deployment.md`；在 `docs/design/project-rules.md` 首次登记 `/oauth2/{tenantCode}/**` 的 RFC 6749 `GET` 与 `application/x-www-form-urlencoded` 协议例外。 |
| `access-service` 测试 | 新增 SAS 协议与持久化容器测试（PG + Redis），验证标准 OIDC 发现、JWKS `kid` 轮换、多租户同名客户端隔离、`authorization_code`+PKCE、`client_credentials`、`refresh_token` 原子单次消费与 `chain_exp` 绝对期限、撤销与自省联动、令牌端点限流，以及既有安全矩阵 `SecurityMatrixIT` 零回归。 |

## 当前口径

- **依赖坐标锁定**：使用 Spring Boot `4.0.8` BOM 托管的 `org.springframework.boot:spring-boot-starter-security-oauth2-authorization-server`（Spring Security `7.0.7`），不手写独立 SAS 版本号。
- **SecurityFilterChain 隔离红线**：Spring Security 仅作用于 `/oauth2/**` 路径；严禁让 Spring Security 默认表单登录、HTTP Basic、CSRF 或认证拦截吞噬 `/api/access/**`、`/internal/**` 与 `/actuator/**`。
- **租户路径式 Issuer**：所有标准端点带 `{tenantCode}` 路径前缀，JWT `iss` 严格包含对应租户路径（例如 `<issuerBaseUrl>/oauth2/{tenantCode}`），跨租户同名 `client_id` 彼此完全隔离；停用或不存在的租户在协议入口即被拒绝。
- **凭据代际复用阶段一成果**：租户 `sys_user.credential_version` 列已随 T-ACCESS-167 落地并由改密/重置路径递增，本卡直接读取 `sys_user.credential_version` 与 `sys_tenant.session_epoch` 写入 JWT `cv`/`se` claims 并在换票/刷新/自省时核对，不重复建列。
- **客户端密钥编码器兼容**：现行 `sys_oauth2_client.client_secret` 由 `cn.dev33.satoken.secure.BCrypt.hashpw` 生成，存储的是不带 `{bcrypt}` 前缀的裸 BCrypt 哈希（`$2a$...`），而 Spring Security 默认 `DelegatingPasswordEncoder` 要求前缀。SAS 客户端认证须显式配置兼容裸 BCrypt 的 `PasswordEncoder`（如 `BCryptPasswordEncoder` 或将默认匹配器设为 `BCryptPasswordEncoder` 的 `DelegatingPasswordEncoder`）。
- **多 Issuer 路径拼接与经网关 Host/Issuer 首步验证**：`multipleIssuersAllowed(true)` 下 SAS 端点地址为「Issuer 路径 + 端点相对路径」，且 `iss` 与重定向地址默认取自当前请求 URL（不得配置静态 `issuer`）。因网关禁用 `server.forward-headers-strategy=framework`（`ForwardHeadersStrategyGuard`），开工首步须先做最小集成验证：① 确认 `/oauth2/{tenantCode}/token`、`/authorize`、`/.well-known/openid-configuration` 的精确端点配置写法；② 确认经 Gateway 转发至 `access-service` 后公开 Host/Scheme 与 `iss` 的解析方案（例如 `access.oauth2.public-base-url` 显式配置或 `preserve-host` 策略），避免 `iss` 落成内网 `access-service:9100`。
- **授权码测试边界**：本卡禁用 Spring Security 默认表单登录，且 Sa-Token 浏览器会话桥接在 [T-ACCESS-184](T-ACCESS-184.md) 落地；本卡容器测试中 `authorization_code`+PKCE、`id_token`、`userinfo` 统一通过测试专用 `Authentication` 注入验证协议核心、PG 持久化与令牌声明，真实浏览器会话桥接流转在 [T-ACCESS-184](T-ACCESS-184.md) 端到端验收。
- **OIDC 签名密钥方案（2026-12-12 定案）**：锁定 **`RS256`** 算法 + **平台级共享多 `kid` 密钥对** + **环境变量 / PEM 文件注入**（不落库，无需建设数据库主密钥信封加密体系，对齐 `.claude/rules/security-standards.md` §1）；各租户的 JWT `iss`（`/oauth2/{tenantCode}`）与 `tid` claim 严格隔离，跨租户令牌不可串用。
- **全库零物理外键**：新增的 `oauth2_authorization` 与 `oauth2_authorization_consent` 表严禁创建物理外键约束，遵循 `AccessServiceSchemaPostgresTest` 零外键断言。
- **令牌端点的限流响应须在过滤器链内写出**：`/oauth2/{tenantCode}/token` 由 Spring Authorization Server 的过滤器处理、不经过 Spring MVC，[T-ACCESS-182](T-ACCESS-182.md) 的 `AuthRateLimitExceptionHandler`（`@RestControllerAdvice`）拦不到 `AuthRateLimitedException` / `AuthRateLimitUnavailableException`；本卡须在过滤器链内显式捕获并写出 HTTP 429 + `Retry-After`（秒）与 HTTP 503，响应体采用 RFC 6749 错误 JSON 还是统一 `R` 信封在本卡明确后写入契约。

## 验收对照

- [x] 接入 Spring Boot `4.0.8` BOM 原生托管的 `org.springframework.boot:spring-boot-starter-security-oauth2-authorization-server`（Spring Security `7.0.7`）；Spring Security `SecurityFilterChain` 严格限定仅接管 `/oauth2/**` 协议端点，对既有 `/api/access/**`、`/internal/**`、`/actuator/**` 不拦截、不破坏既有 Sa-Token / 服务凭证 / 网关签名拦截器链。
- [x] 落地按租户独立 Issuer 路径的标准 OAuth2 / OIDC 协议端点：`/oauth2/{tenantCode}/.well-known/openid-configuration`、`/oauth2/{tenantCode}/jwks`、`/oauth2/{tenantCode}/authorize`、`/oauth2/{tenantCode}/token`、`/oauth2/{tenantCode}/revoke`、`/oauth2/{tenantCode}/introspect`、`/oauth2/{tenantCode}/userinfo`；支持 `authorization_code` + PKCE（公开客户端强制 S256）、`client_credentials`、`refresh_token`（验密轮换与撤销）及 OIDC `id_token`，淘汰不安全的 `password` 授权模式。
- [x] Flyway `V1__init_schema.sql` 补齐零物理外键的 SAS 授权/同意持久化表（`oauth2_authorization`、`oauth2_authorization_consent` 等）并更新 `sys_oauth2_client.grant_types` 列注释（DDL 对该列无取值 CHECK 约束，淘汰 `password` 模式由 `Oauth2ClientAppService` 写校验执行）；自定义 `RegisteredClientRepository` 从请求路径 `{tenantCode}` 解析 `tenantId` 并按 `(tenant_id, client_id)` 映射 `sys_oauth2_client` 全字段，保留并更新 `/api/access/oauth2/client/**` 客户端管理接口；`OAuth2AuthorizationService` 与 `OAuth2AuthorizationConsentService` 持久化到 PostgreSQL（保证多实例一致及授权码/刷新令牌原子单次消费）。
- [x] JWT 采用 `RS256` 非对称签名与平台级共享多 `kid` 轮换密钥对（私钥经环境变量或 PEM 文件注入，不落库），claims 完整包含 `iss`（含 `{tenantCode}`）、`sub`、`aud`、`exp`、`iat`、`jti`、`scope`、`tid`、`se`（`session_epoch`）、`cv`（`credential_version`）；`client_credentials` 签发 `sub = client_id` + `subject_type = SERVICE` + `tid = tenantId`。
- [x] 落地访问令牌即时撤销（Redis `jti` 黑名单与 `/revoke`、`/introspect` 联动）、refresh token 链绝对期限（`chain_iat`/`chain_exp` 校验阻止无限续期）、刷新/换票时的租户与用户/客户端活跃态及 `session_epoch`/`credential_version` 校验，并复用 [T-ACCESS-182](T-ACCESS-182.md) 限流器接入 `/oauth2/{tenantCode}/token`（IP + 租户/client_id 双维度）。
- [x] 在 `docs/design/project-rules.md` 显式登记标准 OAuth2/OIDC 端点（`/oauth2/{tenantCode}/**`）的 RFC 6749 `GET` 与 `application/x-www-form-urlencoded` 为「全 POST+JSON」的协议例外；补齐 RS256 私钥的部署基线配置与测试夹具（`docker-compose.yml`、`.env.example`、`application-test.yml`、`SharedPgItBase.java`、`docs/ops/deployment.md`），并在 `access-service` 容器测试中覆盖 OIDC 发现与 JWKS、跨租户同名 `client_id` 隔离、`authorization_code`+PKCE 与 `id_token`/`userinfo`（本卡通过测试专用 `Authentication` 注入验证协议核心，真实 Sa-Token 浏览器会话桥接由 [T-ACCESS-184](T-ACCESS-184.md) 验收）、`client_credentials`、`refresh_token` 轮换与 `chain_exp` 截断、`/revoke`+`/introspect` 联动、令牌端点限流及既有 `/api/access/**` 零回归。

## 非目标 / 遗留

- 不在本卡删除旧手写 `/api/access/auth/oauth2/*` 端点或修改前端 SPA 同意页路由（由紧邻的 [T-ACCESS-184](T-ACCESS-184.md) 完成切链后统一退役，确保过渡期不破坏既有测试编译）。
- 不引入第三方商业/外部 IdP 联邦（SAML2 / 外部社交登录不在本重构范围）。
- 不在本卡打通经 Gateway 的 `/oauth2/**` 路由、浏览器会话桥接与 SPA 同意页，也不把业务 API 的资源校验切到 RS256：协议面在那之前外部不可达，业务 API 不接受协议面签发的令牌（由 [T-ACCESS-184](T-ACCESS-184.md) 承接）。
- 协议端点不做 CSRF 校验（Spring Authorization Server 对协议端点整体关闭）：同意页提交的防伪造由 [T-ACCESS-184](T-ACCESS-184.md) 自行实现并验收，该卡的相应表述已订正。
- 不提供撤回同意的入口（已转入 [T-ACCESS-184](T-ACCESS-184.md)，见 [Q-108](../pending-problems.md#q-108)）。
- 不做同意页的自定义页面：`access.oauth2.server.consent-page` 留空时用框架内置页，SPA 同意页随 [T-ACCESS-184](T-ACCESS-184.md) 迁移。
- 授权记录的过期清理不分批，`created_at` 上没有索引：正常规模下一次清理只有几十毫秒，大量堆积时是一个大事务（见 [Q-109](../pending-problems.md#q-109)）。

## 完成记录

- **协议面与入口**：`auth.oauth2` 包承载标准协议面。Spring Security 过滤链只匹配 `/oauth2/**`（`TenantAuthorizationServerConfiguration`），`/api/access/**`、`/internal/**` 与 `/actuator/**` 不经过它，既有 Sa-Token、服务凭证与网关签名拦截器链不变。`TenantPathContextFilter` 是协议入口：请求路径须恰为 `/oauth2/{tenantCode}/{端点}`，端点不在清单内、路径不带租户段或带杂散前缀、租户查不到或已停用，一律 HTTP 404 且应答相同；按租户编码查租户、或核对租户状态时读不到可信结果都是 HTTP 503，不放行。通过后绑定租户上下文（`TenantRequestContext`），并把 Issuer 改写为 `access.oauth2.server.issuer.public-base-url` 加 `/oauth2/{tenantCode}`（`AuthorizationServerSettings.multipleIssuersAllowed(true)`）。发现文档（`TenantDiscoveryFilter`）只宣告实际提供的能力，`scopes_supported` 列协议层支持的标准范围 `openid` / `profile` / `email` / `phone`（客户端能申请的仍以各自登记的为准）。协议面不创建、不使用 Servlet 会话：`TenantAuthorizationServerConfigurer` 在过滤链构建后把授权端点的会话策略换成空实现，授权请求、同意提交、兑换与 userinfo 都不产生会话。框架默认注册而本服务不提供的授权（设备码、令牌交换）以及 `password` 等未启用的授权类型，由 `UnsupportedGrantAuthenticationProvider` 回 `unsupported_grant_type`。
- **客户端与持久化**：`TenantRegisteredClientRepository` 从租户上下文取 `tenantId`，按 `(tenant_id, client_id)` 把 `sys_oauth2_client` 映射成 `RegisteredClient`（授权类型、范围、回调地址、访问令牌与刷新令牌有效期、受众），跨租户同名 `client_id` 互不可见。`ClientSecretPasswordEncoder` 兼容库里不带 `{bcrypt}` 前缀的裸 BCrypt 哈希。授权记录与同意记录持久化到 `oauth2_authorization`、`oauth2_authorization_consent`（零物理外键；行映射换成允许 `Long` 的 Jackson 白名单），租户、用户、授权码签发时登录会话上绑定的 `se` 与 `cv`、委托链起止作为授权记录属性保存——代次取会话绑定的值而不取数据库当前值，签发时用户已不活跃的不盖章：会话校验通过之后、授权码落库之前用户改了密码或租户重置了会话代次，旧会话签出的授权码在兑换时必然被拒（桥接契约见 `TenantAuthenticationBridge.TenantSession`，真实桥接由 [T-ACCESS-184](T-ACCESS-184.md) 实现）。存 JWT 的 `access_token_value` 与 `oidc_id_token_value` 两列是 hash 索引（B-tree 索引项约 2700 字节封顶，长令牌写不进去；这两列只做等值查找），其余凭据列保持 B-tree。授权码与刷新令牌的单次消费靠授权记录行锁（`AuthorizationRowLock`：`SELECT … FOR UPDATE`，事务超时即等锁上限 10 秒，超时回 `temporarily_unavailable`；`JdbcTemplate` 建在 MyBatis-Flex 的数据源上，与框架的保存共用事务连接）。本服务对授权记录的写入都落在这把行锁的事务里，`AuthorizationRowLock` 不提供锁外的写入口。同意提交（`TenantConsentAuthenticationProvider`）同样按 `state` 锁住等待同意的授权记录：同一个 `state` 的并发提交只有一条签出授权码，其余由框架按 `invalid_request` 拒绝——不锁的话两次提交都读到「还没有同意记录」，随后一条因主键冲突失败，或两枚授权码整行回写互相覆盖、先返回的那一枚兑换不了。`OAuth2AuthorizationCleanup` 每小时删除已经没有任何有效凭据的授权记录行。
- **签名与令牌**：RS256、平台级共享多 `kid` 密钥，私钥经环境变量或 `file:<路径>` 指向的 PEM 文件注入、不落库。`OAuth2SigningKeys` 接受 PKCS#8 DER 的 Base64、PKCS#1 DER 的 Base64、PEM 文本与 `file:` 四种形态；`OAuth2ServerProperties` 校验对外地址、`kid` 形态、私钥长度不短于 2048 位、当前 `kid` 在清单内、同意页地址是绝对地址或以单个 `/` 开头的路径，启动时校验，报错只指出清单里的第几项与原因。全部密钥的公钥进入每个租户的 `jwks`，只有当前 `kid` 签发。`TenantTokenCustomizer` 写入扩展声明 `client_id`、`tid`、`subject_type`、`se`、`cv`，用户委托令牌另有 `chain_iat` / `chain_exp`；`aud` 取客户端登记的受众。`DelegationChainRefreshTokenGenerator` 让刷新令牌每次轮换，委托链的绝对期限在首次授权时按客户端当时的 `refreshTokenTtl` 固定，访问令牌与刷新令牌的有效期都不超过它；签发时链的到期时刻已经过去的回 `invalid_grant`，不签出到期时间不晚于签发时间的令牌。`client_credentials` 令牌 `sub=client_id`、`subject_type=SERVICE`、`cv=0`，没有委托链声明，不签发刷新令牌。
- **状态核对与拒绝路径**：`OAuth2AuthorizationStateValidator` 在授权码兑换、刷新、自省与 userinfo 上核对租户启用与会话代次、用户启用与凭据代次、委托链期限、撤销黑名单、签发客户端启用。`TenantGrantAuthenticationProvider` 包装框架的授权码与刷新两个提供器：授权码已被兑换过、或被别的客户端拿来兑换时，作废这条授权（授权码、访问令牌与刷新令牌；访问令牌的 `jti` 进撤销黑名单）并回 `invalid_grant`；事实不再成立时回 `invalid_grant` 并删除授权记录；刷新成功后作废被换下的访问令牌。善后写入与判定、黑名单写入与轮换各自在行锁的同一事务里完成，提交之后才抛出拒绝：框架保存授权记录是整行回写，判定之后再开事务去写会把两次事务之间并发刷新刚提交的结果覆盖回旧值；黑名单写不进时整次刷新回滚，旧刷新令牌照常可用。撤销（`TenantTokenRevocationAuthenticationProvider`）先核归属再写：撤销访问令牌在授权记录里标记失效并进黑名单，撤销刷新令牌使整条授权失效，撤销 ID 令牌在授权记录里标记失效（访问令牌与刷新令牌不受影响），未知令牌照常回 200，令牌不属于发起请求的客户端回 `invalid_client`。自省（`TenantTokenIntrospectionAuthenticationProvider`）在框架判为有效之后再核当前状态，不限定令牌归属。userinfo 经 `TenantAwareJwtDecoder` 按 `kid` 验签、按到期时间本身拒绝已到期的令牌（验签解码器默认容忍 60 秒时钟偏移，到期判定不沿用）、核对 `iss` 与状态，再由 `TenantOidcUserInfoMapper` 按 OIDC 范围返回声明。框架的 userinfo 端点过滤器会把提供器抛出的任何非协议异常包成 `invalid_request` 并把异常消息写进 `error_description`，所以端点上的提供器外面再包一层 `TenantUserInfoAuthenticationProvider`（存储读不到可信结果时翻成 `temporarily_unavailable`）；`TenantUserInfoErrorHandler` 沿用框架对该端点的状态码约定（`invalid_token` 401、`insufficient_scope` 403、其它 400，`invalid_request` 不带描述），503 由外层的 `TenantProtocolErrorHandler` 应答且不带异常消息。以上各处遇到门禁、撤销黑名单、授权记录读不到或写不进、等锁超时，一律回 HTTP 503 + `temporarily_unavailable`，不按「没发现问题」应答：协议入口与 userinfo 由入口过滤器写出，令牌、自省、撤销与授权端点由 `TenantProtocolErrorHandler` 把端点过滤器固定的 400（授权端点上是 500）改成 503。
- **客户端认证**：机密客户端用 HTTP Basic 或表单 `client_id` + `client_secret`，刷新必须带密钥。公开客户端的授权码兑换由框架核验 PKCE（强制 S256）；`TenantPublicClientAuthenticationConverter` 与 `TenantPublicClientAuthenticationProvider` 让公开客户端凭表单 `client_id` 刷新与撤销，只放行登记为公开客户端的 `client_id`，刷新另要求登记了 `refresh_token` 授权。自省只对机密客户端开放：公开客户端的身份只在令牌端点与撤销端点上成立。框架自带的 PKCE 转换器不区分端点，装配时把它从客户端认证链里摘出来，只在令牌端点上由本服务的转换器调用——否则公开客户端在自省请求上带 `grant_type=refresh_token` 或自己的 PKCE 证明就能完成客户端认证。
- **限流**：`TokenEndpointRateLimitFilter` 在客户端认证之前调用 [T-ACCESS-182](T-ACCESS-182.md) 的限流器（场景 `oauth2-token`），按来源 IP 与 `{tenantCode}:{clientId}` 两个维度判定（Basic 认证头里的客户端标识按客户端认证的同一规则解码，同一客户端换一种百分号写法不另开主体桶；超过列宽的客户端标识归入一个固定的超长桶，限流键的长度不随输入增长）；超限是 HTTP 429 + `Retry-After`，限流器无法判定是 HTTP 503，响应体都是 `temporarily_unavailable` 的协议错误 JSON，被拒请求不执行客户端密钥比对。
- **客户端管理**：`Oauth2ClientAppService` 的创建与更新经 `OAuth2GrantTypes` 校验 `grantTypes`——为空、含不支持的类型（`password` 在内）、`PUBLIC` 客户端登记 `client_credentials`，一律参数校验 400。存量行不改写：不支持的类型在协议层不生效，`PUBLIC` 行里登记的 `client_credentials` 不映射。
- **测试夹具**：测试默认值放在 `application-test.yml`（test profile）——对外地址与一把固定的 RSA-2048 测试密钥，容器测试类经 `SharedPgItBase` 取得；`SharedPgItBase` 本身没有改动。不走 test profile 的独立上下文测试类各自显式提供同一组值（`it.OAuth2TestSigningKeys`，与 yml 字面值同源并由单测锁定）；e2e 的启动类用 `E2eOAuth2SigningKeys` 在运行期生成密钥并经环境变量注入 access-service 子进程。
- **e2e 夹具随新依赖的两处适配**：e2e 用共享测试类路径拉起三个服务的子进程，本卡给 access-service 引入的 Spring Security 与 Spring Authorization Server 依赖因此进入全部子进程。类路径涨到三万多个字符后，access-service 子进程的命令行越过 Windows 命令行长度上限（`CreateProcess error=206`）——`E2eProcessSupport` 把 `-cp` 写进 JDK 启动器的参数文件（`@argfile`：路径改正斜杠、用绝对路径引用）。gateway 与 example-service 的生产类路径上没有这些依赖，共享类路径让默认安全链接管了它们的端点（example-service 的匿名就绪探针回 401）——两个子进程排除带入的 Spring Security 自动配置，清单集中在 `E2eProcessSupport.LEAKED_SECURITY_AUTO_CONFIGURATIONS`，`E2eProcessSupportTest` 核对它与两个 jar 的 `AutoConfiguration.imports` 一致（不多不少）。
- **与卡面验收的差异**：
  - 令牌端点限流的响应体用 RFC 6749 的协议错误 JSON，不用统一信封 `R<T>`（协议端点整体不走统一响应体；卡面留给本卡明确）。
  - `client_credentials` 只对机密客户端发放；卡面没有区分客户端类型。
  - 回调地址规则（与登记值完全一致、回环地址允许任意端口、不能带片段）在授权请求时由框架校验，客户端写入口不校验。
  - 兑换被拒是否消费授权码，与手写端点不同：`redirect_uri` 或 `code_verifier` 不匹配的兑换被拒但授权码不作废，仍可用正确的参数兑换；授权码被别的客户端拿去兑换时，授权码连同已签令牌一起作废。
  - 刷新令牌不属于发起请求的客户端时只拒绝、不作废这条授权（沿用框架行为；授权码被别的客户端兑换才作废）。
  - 带分号、编码斜杠、反斜杠或编码百分号的畸形 URL 在进入 Spring Security 过滤链之前就被既有的 Sa-Token 防火墙拒绝（HTTP 200 + text/plain「非法请求：…」，不是协议错误 JSON）；既有非协议路径上的同类请求由同一个过滤器以同样的方式应答。
  - 授权端点在本卡没有会话桥接实现：`TenantAuthenticationBridge` 没有实现类时授权端点对所有人都是未认证（HTTP 401）。容器用例用测试专用的请求头桥接（`OAuth2ProtocolPgIT.HeaderAuthenticationBridge`）注入用户，验证的是协议核心、持久化与令牌声明。
  - Spring Authorization Server 7.0.7 对协议端点整体不启用 CSRF 校验，同意页提交的防伪造由 T-ACCESS-184 自行实现；[重构方案 §8.1](../design/iam-architecture-refactoring-design.md#s8-1-oauth2)、[浏览器会话认证](../design/browser-session-authentication.md) 与 [T-ACCESS-184](T-ACCESS-184.md) 卡里「经 SAS 内置 CSRF token」的表述已订正。
- **文档与规则**：工程规范 §2.1（`/oauth2/{tenantCode}/**` 的 RFC 6749 `GET` 与表单请求登记为「全 POST+JSON」的协议例外：范围、形态、接受的影响、不放宽的部分与复核触发）与 §5.2；安全标准 §1 / §3 / §5；`AGENTS.md`；契约总册 §6.1.6（新章：端点、入口判定、发现文档、客户端认证、授权请求、同意、授权码、令牌声明、刷新、并发、撤销、自省、userinfo、签名密钥、限流、持久化）、§6.1.3（「刷新不要求客户端认证」的偏差只属于手写端点）、§6.3（授权类型写校验）与 §16.2（协议面日志标记）；服务架构 §6、服务认证 §1、重构方案 §8.1 的落地口径、定案入口、部署基线 §2 / §6 / §7 / §11（配置键、启动前置、密钥生成与轮换、授权记录清理、日志、密钥轮换表）与 `CHANGELOG.md`；快速上手与库重建 runbook 的启动必填项补协议端点的对外地址与签名密钥，`accessmesh-patterns` 技能补协议例外的指针。
- **回归锁的先红后绿**：
  - `OAuth2ProtocolPgIT` 的 `protocolSurfaceNeverCreatesServletSession`、`authorizationCodeAndRefreshTokenAreSingleUseUnderConcurrency` 与 `concurrentExchangesDoNotStarveTheConnectionPool` 在授权端点仍建立 Servlet 会话、行锁未与框架事务共用连接的实现下失败。
  - `TenantAuthorizationServerConfigurerTest.sessionTrackingIsNeutralizedAfterTheChainIsBuilt` 在会话策略尚未中和的过滤链下失败。
  - `OAuth2ServerPropertiesTest.signingRequiresActiveKidWithinNonEmptyKeys` 在不校验「当前 `kid` 须在清单内」的旧实现下失败；`signingOrdersActiveKeyFirstAndValidatesEntries` 在报错不指出是哪一项、哪个 `kid` 不合法的旧实现下失败。
  - `OAuth2ProtocolPgIT.publicClientRefreshesByClientId` 在公开客户端刷新尚未接线时失败（HTTP 401）。
  - `TenantPublicClientAuthenticationConverterTest.revocationWithoutCredentialsBecomesPublicClientAuthentication` 在按整段端点设置比对撤销路径的实现下失败（设置值带 `/oauth2` 前缀，转换结果为 null）。
  - `OAuth2ProtocolPgIT.foreignClientExchangeRevokesTheCodeWhileFailedAttemptsKeepIt` 在善后只作废访问令牌与刷新令牌的实现下失败（原客户端随后仍能兑换）。
  - 存储故障翻译成 `temporarily_unavailable` 的用例在存储异常原样上抛的实现下失败：`TenantGrantAuthenticationProviderTest` 的 `storageFailureInsideTheExchangeIsTemporarilyUnavailable` / `blacklistFailureRollsBackTheRotation` / `settlementFailureIsTemporarilyUnavailable`，`TenantTokenRevocationAuthenticationProviderTest` 的 `recordFailureIsTemporarilyUnavailable` / `blacklistFailureIsTemporarilyUnavailable`，`TenantTokenIntrospectionAuthenticationProviderTest` 的 `unavailableStateIsTemporarilyUnavailable`，`TenantPathContextFilterTest` 的 `storageFailureDownstreamIsAnsweredAsUnavailable`。
  - 对授权记录的锁外写入：`TenantGrantAuthenticationProviderTest` 按事务管理器上的提交、回滚与写入的先后顺序断言（`replayedCodeRevokesIssuedTokens` / `staleAuthorizationsAreRejectedAndRemoved` / `refreshSupersedesThePreviousAccessToken` / `blacklistFailureRollsBackTheRotation` / `settlementFailureIsTemporarilyUnavailable`），在善后写入或黑名单写入落在判定事务提交之后的实现下失败；`OAuth2ProtocolPgIT` 的 `replayInterleavedWithRefreshLeavesNoLiveToken`（用例占住行锁，让授权码重放排在刷新之前等锁：重放的判定与善后之间提交的刷新，其结果被整行回写覆盖、签出的访问令牌没有进黑名单）与 `blacklistFailureRollsBackTheRefreshRotation`（黑名单写失败后旧刷新令牌已被消费）同样在该实现下失败。
  - `OAuth2ProtocolPgIT.publicClientCannotAuthenticateAtTheIntrospectionEndpoint` 在公开客户端凭 `grant_type=refresh_token` 或 PKCE 证明即可在自省端点完成客户端认证的实现下失败（HTTP 200，带出别人的令牌声明）。
  - `TokenEndpointRateLimitFilterTest`（与框架的 Basic 转换器对同一请求解出同一个客户端标识）与 `OAuth2ProtocolPgIT.tokenEndpointIsRateLimitedPerSubjectAndPerIp` 的百分号编码变体，在主体标识不解码的实现下失败（另开一个主体桶）。
  - `TenantPathContextFilterTest.tenantLookupFailureIsAnsweredAsUnavailable` 在租户查找位于故障翻译之外的实现下失败（异常上抛）。
  - `OAuth2ProtocolPgIT.storageFailureWhileLoadingUserInfoIsAnsweredAsUnavailable` 在 userinfo 组装声明时的存储异常被框架端点过滤器包成 `invalid_request` 的实现下失败（HTTP 400）；`TenantUserInfoEndpointFailureTest` 用真实的框架端点过滤器固定「不包装会带出异常消息」这一前提与包装后的应答。
  - 同一个 `state` 的同意提交：`TenantConsentAuthenticationProviderTest`（开事务、按 `state` 锁行、执行框架的同意提供器、提交的先后顺序）与 `OAuth2ProtocolPgIT.concurrentConsentSubmitsForTheSameStateProduceOneCode`（用例占住等待同意的授权记录，两次提交都排进行锁队列之后才放手）在同意提交不锁行的实现下失败——两次提交不排队，各自写入。
  - 状态无法判定应答 503：`OAuth2ProtocolPgIT` 的 `rowLockWaitIsBounded`、`blacklistFailureRollsBackTheRefreshRotation` 与 `storageFailureIsAnsweredAsUnavailableOnIntrospectionAndRevocation` 在令牌、自省、撤销端点沿用框架固定状态码（400）的实现下失败；`TenantProtocolErrorHandlerTest` 锁定其余协议错误仍是框架的 400 应答。
  - `TenantAwareJwtDecoderTest.expiredAccessTokenIsRejectedBeforeAnyStateCheck` 在解码器沿用验签解码器 60 秒时钟偏移容忍的实现下失败（到期 30 秒、1 秒的令牌照样进入状态核对）。
  - `OAuth2ProtocolPgIT.consentLockWaitIsAnsweredAsUnavailable` 在授权端点不经 `TenantProtocolErrorHandler` 的实现下失败（HTTP 500）。
  - `TokenEndpointRateLimitFilterTest.oversizedClientIdIsFoldedIntoOneFixedIdentity` 在 `client_id` 原样进限流键的实现下失败（主体标识随输入长到 129 个字符）。
  - `TenantTokenCustomizerTest.expiredChainIsRefusedInsteadOfSigningAnAlreadyExpiredToken` 与 `DelegationChainRefreshTokenGeneratorTest.expiredChainIsRefusedInsteadOfFailingOnTheTokenAssertion` 在签发时不复查链到期的实现下失败（后者落在令牌构造器的断言 `expiresAt must be after issuedAt`）。
  - `OAuth2SigningKeysTest.derLengthIsEncodedMinimally` 在长度按 `BigInteger.toByteArray()` 取字节的实现下失败（内容长 128 时前缀成了 `82 00 80`）；`OAuth2ServerPropertiesTest.consentPageRejectsProtocolRelativePaths` 在以 `/` 开头即放行的实现下失败。
  - `OAuth2ProtocolPgIT.authorizationCodeIsStampedWithTheSessionsOwnCredentialVersion` 与 `authorizationCodeIsStampedWithTheSessionsOwnEpoch` 在授权码按数据库当前代次盖章的实现下失败（会话代次落后的授权码兑换成功）。
  - `OAuth2ProtocolPgIT.revokingTheIdTokenSucceeds` 在撤销查找不含 ID 令牌列的实现下失败（`invalid_client`）；`discoveryAndJwksAreServedPerTenant` 的 `scopes_supported` 断言在只列 `openid` 的实现下失败。
  - `OAuth2ProtocolPgIT.oversizedTokenValuesAreStored` 在两列为 B-tree 索引的表结构下失败（`index row size 3536 exceeds btree version 4 maximum 2704`）；`AccessServiceSchemaPostgresTest` 锁定两列为 hash 索引、其余凭据列保持 B-tree。
  - `TenantAuthorizationEndpointAuthenticationFilterTest` 锁定桥接结果与会话绑定的代次登记到本次请求，未登录与未认证的桥接结果不登记。
  - `Oauth2ClientAppServiceImplTest.grantTypesAreValidatedOnlyWhenRewritten` 的存量兼容分支此前读取桩没有指向带已淘汰取值的行，断言空转；已补上读取桩。这是测试夹具的修正，没有先失败的运行（生产代码的校验本来就正确）。
  - 架构扫描 `GrantRowWriteBoundaryTest` 与 `ResourceSoftDeleteBoundaryTest` 在按正则剥离注释的旧实现下对协议面源码栈溢出（全仓单测轨报错），换成 `architecture.fixture.JavaSourceText` 后通过。
  - e2e 垂直切片在类路径仍走命令行时拉不起 access-service 子进程（`CreateProcess error=206`）；类路径改走参数文件后，gateway 与 example-service 尚未排除带入的 Spring Security 时 `ExampleProtectedApiE2EIT` 因 example-service 就绪探针回 401 失败；排除之后整套 e2e 通过。`E2eProcessSupportTest.leakedSecurityAutoConfigurationsAreAllExcludedAndNothingStaleIsListed` 锁定排除清单与 jar 内清单一致。
- **未实测项**：
  - 没有经 Gateway 访问协议端点的用例：路由由 T-ACCESS-184 接入。依据是过滤链与端点行为由直连 access-service 的 MockMvc 容器用例固定，既有 `/api/access/**` 行为由 `SecurityMatrixIT` 与 e2e 的垂直切片守住。
  - 多实例部署下的行锁与过期清理没有验证：行锁是 PostgreSQL 行级锁，按代码阅读多实例同样按行串行；清理任务各实例各自执行，删到同一行时后者删不到任何东西（代码阅读）。
  - Redis 与数据库故障路径没有在容器里真实停掉 Redis 或数据库：单测用替身对象抛出的存储异常驱动 `temporarily_unavailable` 的翻译；容器用例 `blacklistFailureRollsBackTheRefreshRotation` 与 `storageFailureWhileLoadingUserInfoIsAnsweredAsUnavailable` 在真实事务与过滤器链里用侦测对象让一次黑名单写入、一次读用户失败，验证回滚与应答；`storageFailureIsAnsweredAsUnavailableOnIntrospectionAndRevocation` 同样用侦测对象让自省读黑名单、撤销写黑名单各失败一次。
  - 密钥轮换的线上操作与 `file:<路径>` 形态的挂载没有实测：依据是 `OAuth2SigningKeysTest` 对四种形态的解析用例与多密钥用例（`activeKeySignsAndEveryListedKeyVerifies`：由 `kid` 指定签发密钥，清单里每把密钥签过的令牌都能凭同一份 JWKS 验签），以及按租户发布 JWKS 的容器用例 `OAuth2ProtocolPgIT.discoveryAndJwksAreServedPerTenant`；轮换步骤见部署基线。
  - 真实浏览器里的授权码流程（登录、同意页交互、跨站 Cookie 透传）没有验证：同意页用框架内置页，容器用例直接提交同意表单；桥接与同意页由 T-ACCESS-184 端到端验收。
  - 改密与授权请求的真实交错没有端到端验证：依据是容器用例让桥接结果携带落后于数据库的凭据代次或租户代次（模拟「桥接通过之后数据库代次已变」），验证签出的授权码兑换被拒；真实会话桥接随 T-ACCESS-184。
  - 超过 B-tree 索引项上限的真实令牌没有签发过：依据是对授权记录表直插超长值成功的容器用例与表结构用例；客户端把范围与受众登记满并用 4096 位密钥签名的组合是按列宽估算的，未实测。
- **回归证据**：
  2026-12-15 `mvn clean test -T 1C -Dtest.useLocalInfra=true -De2e.forkCount=1`（收口形态，含 e2e 与 heavy；两个参数分别指向常驻测试容器与 E2E 串行，都不是跳过开关）——surefire 报告合计 4160 项，0 失败、0 错误、0 跳过，12 个 reactor 模块全部 SUCCESS，用时 17:40 min (Wall Clock)；日志汇总行与各模块 `TEST-*.xml` 的 testcase 条目逐模块对账一致。access-service 单元轨 2340 项、容器轨 690 项（`OAuth2ProtocolPgIT` 31 项、`SecurityMatrixIT` 18 项、`InterfaceAdmissionHeavyPgIT` 2 项均已执行）；e2e 模块 50 项全部实跑（三条垂直切片 `ExampleProtectedApiE2EIT` 14 项、`BasicRoleGrantVerticalSliceE2EIT` 13 项、`ExampleBusinessFinalCheckE2EIT` 19 项，其余 4 项为 `E2eProcessSupportTest`）。回归起止前后对本批改动文件的 SHA-256 指纹一致。
