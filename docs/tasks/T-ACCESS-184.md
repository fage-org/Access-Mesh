---
doc_type: task
id: T-ACCESS-184
title: OAuth2 浏览器会话桥接、SPA 同意页迁移、资源验签切链与旧手写端点退役（§8.1-2）
status: proposed
plan: docs/plans/iam-architecture-refactoring-plan.md
domain: cross-service
design_refs:
  - docs/design/iam-architecture-refactoring-design.md#s8-1-oauth2
  - docs/design/access-service-architecture.md
  - docs/design/access-service-rebuild-runbook.md
  - docs/design/access-service-api-contract.md#contract-section-6-1
  - docs/design/access-service-api-contract.md#contract-section-6-2
  - docs/design/access-service-api-contract.md#contract-section-6-3
  - docs/design/access-service-api-contract.md#contract-section-6-5
  - docs/design/services/gateway.md
  - docs/design/browser-session-authentication.md
  - docs/design/project-rules.md
  - docs/design/frontend/login.md
  - docs/ops/deployment.md
  - .claude/rules/security-standards.md
depends_on:
  - T-ACCESS-183
  - T-ACCESS-180
  - T-ACCESS-181
acceptance:
  - "落地 SAS 授权码与同意页的轻量 Spring Security `AuthenticationFilter`，桥接当前租户浏览器 Sa-Token HttpOnly 会话：校验会话租户与路径 `{tenantCode}` 严格一致（跨租户会话直接拒绝），校验用户活跃态、`session_epoch`/`credential_version` 及强制改密标记（`forceResetPwd=true` 拒绝授权并引导完成改密）。"
  - "Gateway 新增 `/oauth2/**` 路由转发至 `access-service` 并加入白名单；租户浏览器认证 Cookie（`__Host-am-tenant` / `am-local-tenant`）由 `SameSite=Strict` 调整为 `SameSite=Lax`（平台 Cookie 保持 `SameSite=Strict` 不变）；改造 `BrowserSessionFilter`、`BrowserSessionPolicy`、`WhitelistFilter` 与 `OAuth2PassthroughFilter`，仅对 `/oauth2/{tenantCode}/authorize`（授权 `GET` 与同意 `POST`）保留并透传租户 Cookie（继续剥离平台 Cookie，并对 `/token`、`/revoke`、`/introspect`、`/jwks`、`/userinfo` 等非交互端点剥离全部认证 Cookie），非 JWT 令牌不绕过网关鉴权；新增只读同意页元数据端点（如 `POST /api/access/auth/oauth2/consent-info`，凭当前租户浏览器会话加 `clientId`/`scopes` 返回 `{tenantCode, clientId, clientName, scopes[]}`），同意页 `POST` 提交采用 SAS 内置 CSRF token + 同源 `Origin` 校验；前端 `nginx.conf` / `vite.config.ts` 同步转发 `/oauth2/**`；前端 SPA 授权同意页路由从 `/#/oauth2/authorize` 迁至 `/#/oauth2/consent`，完成 SAS 重定向参数解析、应用名称/租户读取与同意提交联调。"
  - "`RequestContextInterceptor` 与资源校验链从旧对称 `sa-token.jwt-secret-key` 切换为 SAS `RS256` 公钥/JWKS 验签 + Redis `jti` 黑名单 + **用户活跃态 + 客户端活跃态 + `session_epoch` + `credential_version`** 全量检查 + `client_credentials`（`sub=client_id`、`subject_type=SERVICE`、`tid=tenantId`）服务主体身份参与鉴权；保留并验证 `access.oauth2.resource-paths` 开放路径门禁（scope/audience/clientIds）。"
  - "彻底删除旧手写 `OAuth2Controller`（`/api/access/auth/oauth2/*`）与旧 `OAuth2AppService` 实现，清理 `common`（`BrowserSessionPolicy.LEGACY_PUBLIC`）、`access-service`（`SecurityWebMvcConfig`、`TenantAccessGuard`）、`gateway`（`application.yml` 白名单、`GatewayProperties`、`SaTokenConfigParityTest`）及部署基线/测试夹具（`docker-compose.yml`、`.env.example`、`docs/ops/deployment.md`、`docs/quickstart.md`、`docs/design/access-service-rebuild-runbook.md`、`e2e` 启动类、`SharedPgItBase.java`、`application-test.yml`）中旧路径字面量与 `sa-token.jwt-secret-key` / `JWT_SECRET_KEY` 残留。"
  - "前端五项门禁（`typecheck`/`lint:check`/`test`/`contracts:check`/`build`）与跨服务 OAuth2/OIDC 端到端测试（经 Gateway 走通浏览器登录 → `/oauth2/{tenantCode}/authorize` → SPA `/oauth2/consent` → `/token` → 资源访问 → 改密/停用/撤销即时失效，以及 `client_credentials` 调用）全部通过。"
design_writeback:
  required: true
  status: pending
last_updated: 2026-12-12
---

## 背景

[T-ACCESS-183](T-ACCESS-183.md) 已落地 Spring Authorization Server（SAS）多租户路径式协议核心与持久化底座。本卡完成端到端集成闭环：通过轻量 Spring Security 过滤器将 SAS 授权交互桥接到租户浏览器 Sa-Token HttpOnly 会话，在 Gateway 与前端打通 `/oauth2/**` 代理与 SPA `/oauth2/consent` 同意页迁移，将 `access-service` 资源校验链切到 SAS 非对称公钥与全量状态校验（含 `client_credentials` 的 `SERVICE` 主体与 `se`/`cv` 校验），并彻底退役旧手写 `/api/access/auth/oauth2/*` 与对称 JWT 密钥。

## 范围

| 位置 | 改动内容 |
|---|---|
| `common` | 改造 `BrowserSessionPolicy`（支持 `/oauth2/{tenantCode}/authorize` 租户 Cookie 透传判定，清理 `LEGACY_PUBLIC` 中三条旧 `/api/access/auth/oauth2/*` 路径）。 |
| `access-service`（Cookie 签发 + SAS 桥接 + 资源验签） | 改造 `BrowserAuthController.writeSession` 按 `Realm` 区分 `SameSite`（租户 `Lax`、平台 `Strict`）；新增只读同意页元数据端点（如 `POST /api/access/auth/oauth2/consent-info`，走租户浏览器会话通道，按会话租户 + `clientId`/`scopes` 返回 `{tenantCode, clientId, clientName, scopes[]}`）；实现 `SaTokenBridgeAuthenticationFilter`（仅挂载在 SAS 授权/同意链路，从透传租户 Cookie 验证 Sa-Token HttpOnly 会话，拒绝跨租户与 `forceResetPwd` 会话，未登录时引导至前端登录页携带回跳参数）；改造 `RequestContextInterceptor` 与 `OAuth2JwtSupport` 改用 SAS `RS256` 公钥/JWKS 验签，校验 `iss`（租户一致）、`jti` Redis 黑名单、用户活跃态、客户端活跃态、`session_epoch` 与 `credential_version`；支持 `client_credentials` 令牌以 `subject_type=SERVICE` 服务主体身份绑定上下文并参与权限校验；删除旧 `OAuth2Controller`、`OAuth2AppService`/`OAuth2AppServiceImpl`、旧 `AuthorizeReq`/`TokenReq` 等退役类与 `sa-token.jwt-secret-key`，同步清理 `SecurityWebMvcConfig`（`/api/access/auth/oauth2/**` 改为仅放行新只读端点或交正常会话链）与 `TenantAccessGuard`（`/api/access/auth/oauth2/authorize`）旧路径字面量。 |
| `gateway` | `application.yml` 与 `GatewayProperties` 新增 `/oauth2/**` 路由指向 `lb://access-service` 并加入白名单，移除旧 `/api/access/auth/oauth2/**`；按已定案的 `SameSite=Lax` + 按路径透传方案同步改造 `BrowserSessionFilter`（仅对 `/oauth2/{tenantCode}/authorize` 保留并透传租户 Cookie、剥离平台 Cookie，对 `/token`、`/revoke`、`/introspect`、`/jwks`、`/userinfo` 照旧剥离全部认证 Cookie）；核对 `OAuth2PassthroughFilter` 对 SAS 签发的三段式 JWT 透传边界；清理 `SaTokenConfigParityTest` 中退役的 `jwt-secret-key` 断言。 |
| `frontend` | `src/router/modules/remaining.ts` 将同意页路由从 `/oauth2/authorize` 迁至 `/oauth2/consent`（前端为 hash 路由模式，实际地址为 `/#/oauth2/consent`）；更新 `src/views/oauth-consent/*`、`src/api/oauth-consent.ts`、`src/store/modules/user.ts`、`vite.config.ts`、`nginx.conf`（转发 `/oauth2/**` 至网关）；实测并处理 SAS 跳转至 hash 路由同意页时 `client_id`/`state`/`scope` 查询参数的拼接位置（`location.search` vs hash query），调用 `consent-info` 获取 `tenantCode`/`clientName`/`scopes` 展示并拼接 `/oauth2/{tenantCode}/authorize` 提交地址及 CSRF 携带方式；更新 Vitest 单测。 |
| 部署基线、契约与 E2E | 清理 `docker-compose.yml`、`.env.example`、`docs/ops/deployment.md`、`docs/quickstart.md`、`docs/design/access-service-rebuild-runbook.md`、`e2e` 三个启动类、`SharedPgItBase.java` 与 `application-test.yml` 中的退役 `JWT_SECRET_KEY` / `sa-token.jwt-secret-key`；更新 `docs/design/access-service-architecture.md`、`docs/design/access-service-api-contract.md` §6.1/§6.2/§6.3/§6.5、`docs/design/services/gateway.md` 与 `.claude/rules/security-standards.md`；清理 `SecurityMatrixIT` 与 `e2e` 中旧手写 OAuth2 测试并补齐经 Gateway 的标准 OAuth2/OIDC 端到端验收。 |

## 当前口径

- **`/oauth2/**` 浏览器凭证与 CSRF 通道（2026-12-12 定案，已回写 §8.1 与 `browser-session-authentication.md`）**：
  1. 租户认证 Cookie（`__Host-am-tenant` / `am-local-tenant`）由 `SameSite=Strict` 调整为 `SameSite=Lax`，允许第三方应用跨站顶层 `GET` 跳转到 `/oauth2/{tenantCode}/authorize` 时携带租户会话；平台认证 Cookie（`__Host-am-platform` / `am-local-platform`）保持 `SameSite=Strict` 不变；业务 `/api/` 写接口维持 `POST + Origin + X-AM-Browser-Request + X-AM-Session` 完整防伪造防线；
  2. Gateway `BrowserSessionFilter` 仅在 `/oauth2/{tenantCode}/authorize` 路径保留并透传租户认证 Cookie 给 `access-service`（继续剥离平台 Cookie），对 `/token`、`/revoke`、`/introspect`、`/jwks`、`/userinfo` 等非交互端点照旧剥离全部认证 Cookie；
  3. 同意页数据与 `tenantCode` 来源（2026-12-13 定案）：新增只读 POST+JSON 端点（如 `POST /api/access/auth/oauth2/consent-info`，走现有租户浏览器 Cookie 会话与 `POST + Origin + X-AM-Browser-Request + X-AM-Session` 通道），服务端凭当前登录会话的租户 ID 加请求参数 `clientId`/`scopes` 返回 `{tenantCode, clientId, clientName, scopes[]}`，不维护额外服务端临时上下文，避免跨租户同名 `client_id` 串扰；同意页 `POST /oauth2/{tenantCode}/authorize` 提交由 SAS 内置 CSRF token 配合同源 `Origin` 校验防伪造。
- **Hash 路由与同意页参数拼接**：前端 `VITE_ROUTER_HISTORY="hash"`，同意页实际地址为 `/#/oauth2/consent`，不与服务端 `/oauth2/{tenantCode}/**` 路径冲突；开工时须实测 SAS 重定向到 `/#/oauth2/consent` 时 `UriComponentsBuilder` 拼接 `client_id`/`state`/`scope` 的位置（位于 `#` 前 `location.search` 还是 hash query），并在前端同意页按实测位置读取。
- **浏览器会话桥接安全边界**：仅接受租户域 HttpOnly 会话（拒绝平台运营会话混入租户 OAuth2 授权）；会话 `tenantId` 必须与路径 `{tenantCode}` 解析的租户一致；`forceResetPwd=true` 的会话在桥接层拦截，不允许完成第三方授权。
- **全量实时校验**：资源服务器校验 OAuth2 访问令牌时除验签与 `exp`/`iss`/`aud`/`scope` 外，必须同时核对 Redis `jti` 黑名单、客户端启用状态、`sys_tenant.session_epoch`（`se`）；用户委托令牌另核对用户启用状态与 `sys_user.credential_version`（`cv`），改密、重置密码、停用用户或停用租户后旧访问令牌即时失效。
- **RFC 6749 协议例外**：仅标准 OAuth2/OIDC 协议端点（`/oauth2/{tenantCode}/**`）豁免「全 POST+JSON」与统一信封 `R<T>`，业务管理接口（含 `/api/access/oauth2/client/**`）继续严格执行 POST+JSON 与 `R<T>`。

## 验收对照

- [ ] 落地 SAS 授权码与同意页的轻量 Spring Security `AuthenticationFilter`，桥接当前租户浏览器 Sa-Token HttpOnly 会话：校验会话租户与路径 `{tenantCode}` 严格一致（跨租户会话直接拒绝），校验用户活跃态、`session_epoch`/`credential_version` 及强制改密标记（`forceResetPwd=true` 拒绝授权并引导完成改密）。
- [ ] Gateway 新增 `/oauth2/**` 路由转发至 `access-service` 并加入白名单；租户浏览器认证 Cookie（`__Host-am-tenant` / `am-local-tenant`）由 `SameSite=Strict` 调整为 `SameSite=Lax`（平台 Cookie 保持 `SameSite=Strict` 不变）；改造 `BrowserSessionFilter`、`BrowserSessionPolicy`、`WhitelistFilter` 与 `OAuth2PassthroughFilter`，仅对 `/oauth2/{tenantCode}/authorize`（授权 `GET` 与同意 `POST`）保留并透传租户 Cookie（继续剥离平台 Cookie，并对 `/token`、`/revoke`、`/introspect`、`/jwks`、`/userinfo` 等非交互端点剥离全部认证 Cookie），非 JWT 令牌不绕过网关鉴权；新增只读同意页元数据端点（如 `POST /api/access/auth/oauth2/consent-info`，凭当前租户浏览器会话加 `clientId`/`scopes` 返回 `{tenantCode, clientId, clientName, scopes[]}`），同意页 `POST` 提交采用 SAS 内置 CSRF token + 同源 `Origin` 校验；前端 `nginx.conf` / `vite.config.ts` 同步转发 `/oauth2/**`；前端 SPA 授权同意页路由从 `/#/oauth2/authorize` 迁至 `/#/oauth2/consent`，完成 SAS 重定向参数解析、应用名称/租户读取与同意提交联调。
- [ ] `RequestContextInterceptor` 与资源校验链从旧对称 `sa-token.jwt-secret-key` 切换为 SAS `RS256` 公钥/JWKS 验签 + Redis `jti` 黑名单 + **用户活跃态 + 客户端活跃态 + `session_epoch` + `credential_version`** 全量检查 + `client_credentials`（`sub=client_id`、`subject_type=SERVICE`、`tid=tenantId`）服务主体身份参与鉴权；保留并验证 `access.oauth2.resource-paths` 开放路径门禁（scope/audience/clientIds）。
- [ ] 彻底删除旧手写 `OAuth2Controller`（`/api/access/auth/oauth2/*`）与旧 `OAuth2AppService` 实现，清理 `common`（`BrowserSessionPolicy.LEGACY_PUBLIC`）、`access-service`（`SecurityWebMvcConfig`、`TenantAccessGuard`）、`gateway`（`application.yml` 白名单、`GatewayProperties`、`SaTokenConfigParityTest`）及部署基线/测试夹具（`docker-compose.yml`、`.env.example`、`docs/ops/deployment.md`、`docs/quickstart.md`、`docs/design/access-service-rebuild-runbook.md`、`e2e` 启动类、`SharedPgItBase.java`、`application-test.yml`）中旧路径字面量与 `sa-token.jwt-secret-key` / `JWT_SECRET_KEY` 残留。
- [ ] 前端五项门禁（`typecheck`/`lint:check`/`test`/`contracts:check`/`build`）与跨服务 OAuth2/OIDC 端到端测试（经 Gateway 走通浏览器登录 → `/oauth2/{tenantCode}/authorize` → SPA `/oauth2/consent` → `/token` → 资源访问 → 改密/停用/撤销即时失效，以及 `client_credentials` 调用）全部通过。

## 非目标 / 遗留

- 不在本卡改写其他前端管理台页面（菜单可见规则、`GrantDialog.vue` 拆解与「我的权限」页面归阶段四）。
- 不在本卡为前端管理台自身登录切换 OAuth2 授权码模式（管理台浏览器会话继续保持 Sa-Token + HttpOnly Cookie 双身份隔离）。
