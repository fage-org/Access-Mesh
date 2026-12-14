---
doc_type: task
id: T-ACCESS-183
title: Spring Authorization Server 多租户协议核心与持久化底座（§8.1-1）
status: proposed
plan: docs/plans/iam-architecture-refactoring-plan.md
domain: access-service
design_refs:
  - docs/design/iam-architecture-refactoring-design.md#s8-1-oauth2
  - docs/design/access-service-api-contract.md#contract-section-6-1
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
  status: pending
last_updated: 2026-12-14
---

## 背景

依据[重构方案 §8.1](../design/iam-architecture-refactoring-design.md#s8-1-oauth2)，现行手写 `OAuth2Controller` 采用非标准 POST+JSON 接口且使用对称密钥 `sa-token.jwt-secret-key`，无法与标准 OAuth2 / OIDC 客户端、JWKS 公钥发现与行业生态工具对接。经核查本地 `spring-boot-dependencies:4.0.8` BOM，Spring Boot 4.0.8 已原生托管 Spring Security `7.0.7` 及其正式 starter 坐标 `org.springframework.boot:spring-boot-starter-security-oauth2-authorization-server`（测试坐标 `spring-boot-starter-security-oauth2-authorization-server-test`），阶段三准入前置已满足。本卡落地 SAS 多租户路径式协议核心、PG 持久化、非对称 JWKS 轮换与令牌生命周期安全语义；浏览器会话桥接、前端 SPA 同意页迁移、资源验签切链与旧手写端点退役由紧邻的 [T-ACCESS-184](T-ACCESS-184.md) 承接。

## 范围

| 位置 | 改动内容 |
|---|---|
| `access-service/pom.xml` | 引入 `spring-boot-starter-security-oauth2-authorization-server`（排除默认 `spring-boot-starter-logging` 维持 Log4j2 单一后端）与对应测试 starter。 |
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

- [ ] 接入 Spring Boot `4.0.8` BOM 原生托管的 `org.springframework.boot:spring-boot-starter-security-oauth2-authorization-server`（Spring Security `7.0.7`）；Spring Security `SecurityFilterChain` 严格限定仅接管 `/oauth2/**` 协议端点，对既有 `/api/access/**`、`/internal/**`、`/actuator/**` 不拦截、不破坏既有 Sa-Token / 服务凭证 / 网关签名拦截器链。
- [ ] 落地按租户独立 Issuer 路径的标准 OAuth2 / OIDC 协议端点：`/oauth2/{tenantCode}/.well-known/openid-configuration`、`/oauth2/{tenantCode}/jwks`、`/oauth2/{tenantCode}/authorize`、`/oauth2/{tenantCode}/token`、`/oauth2/{tenantCode}/revoke`、`/oauth2/{tenantCode}/introspect`、`/oauth2/{tenantCode}/userinfo`；支持 `authorization_code` + PKCE（公开客户端强制 S256）、`client_credentials`、`refresh_token`（验密轮换与撤销）及 OIDC `id_token`，淘汰不安全的 `password` 授权模式。
- [ ] Flyway `V1__init_schema.sql` 补齐零物理外键的 SAS 授权/同意持久化表（`oauth2_authorization`、`oauth2_authorization_consent` 等）并更新 `sys_oauth2_client.grant_types` 列注释（DDL 对该列无取值 CHECK 约束，淘汰 `password` 模式由 `Oauth2ClientAppService` 写校验执行）；自定义 `RegisteredClientRepository` 从请求路径 `{tenantCode}` 解析 `tenantId` 并按 `(tenant_id, client_id)` 映射 `sys_oauth2_client` 全字段，保留并更新 `/api/access/oauth2/client/**` 客户端管理接口；`OAuth2AuthorizationService` 与 `OAuth2AuthorizationConsentService` 持久化到 PostgreSQL（保证多实例一致及授权码/刷新令牌原子单次消费）。
- [ ] JWT 采用 `RS256` 非对称签名与平台级共享多 `kid` 轮换密钥对（私钥经环境变量或 PEM 文件注入，不落库），claims 完整包含 `iss`（含 `{tenantCode}`）、`sub`、`aud`、`exp`、`iat`、`jti`、`scope`、`tid`、`se`（`session_epoch`）、`cv`（`credential_version`）；`client_credentials` 签发 `sub = client_id` + `subject_type = SERVICE` + `tid = tenantId`。
- [ ] 落地访问令牌即时撤销（Redis `jti` 黑名单与 `/revoke`、`/introspect` 联动）、refresh token 链绝对期限（`chain_iat`/`chain_exp` 校验阻止无限续期）、刷新/换票时的租户与用户/客户端活跃态及 `session_epoch`/`credential_version` 校验，并复用 [T-ACCESS-182](T-ACCESS-182.md) 限流器接入 `/oauth2/{tenantCode}/token`（IP + 租户/client_id 双维度）。
- [ ] 在 `docs/design/project-rules.md` 显式登记标准 OAuth2/OIDC 端点（`/oauth2/{tenantCode}/**`）的 RFC 6749 `GET` 与 `application/x-www-form-urlencoded` 为「全 POST+JSON」的协议例外；补齐 RS256 私钥的部署基线配置与测试夹具（`docker-compose.yml`、`.env.example`、`application-test.yml`、`SharedPgItBase.java`、`docs/ops/deployment.md`），并在 `access-service` 容器测试中覆盖 OIDC 发现与 JWKS、跨租户同名 `client_id` 隔离、`authorization_code`+PKCE 与 `id_token`/`userinfo`（本卡通过测试专用 `Authentication` 注入验证协议核心，真实 Sa-Token 浏览器会话桥接由 [T-ACCESS-184](T-ACCESS-184.md) 验收）、`client_credentials`、`refresh_token` 轮换与 `chain_exp` 截断、`/revoke`+`/introspect` 联动、令牌端点限流及既有 `/api/access/**` 零回归。

## 非目标 / 遗留

- 不在本卡删除旧手写 `/api/access/auth/oauth2/*` 端点或修改前端 SPA 同意页路由（由紧邻的 [T-ACCESS-184](T-ACCESS-184.md) 完成切链后统一退役，确保过渡期不破坏既有测试编译）。
- 不引入第三方商业/外部 IdP 联邦（SAML2 / 外部社交登录不在本重构范围）。
