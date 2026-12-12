---
doc_type: task
id: T-ACCESS-182
title: 认证防爆破滑动窗口限流与登录锁定前置加固（§8.4）
status: proposed
plan: docs/plans/iam-architecture-refactoring-plan.md
domain: access-service
design_refs:
  - docs/design/iam-architecture-refactoring-design.md#s8-4-tenant-gate
  - docs/design/access-service-api-contract.md#contract-section-6
  - docs/design/access-service-api-contract.md#contract-section-6-4
  - docs/design/access-service-architecture.md
  - docs/design/tenant-lifecycle.md
  - docs/design/project-rules.md
  - docs/design/frontend/login.md
  - .claude/rules/security-standards.md
depends_on:
  - T-ACCESS-178
acceptance:
  - "落地可复用的 Redis 滑动窗口认证限流组件（基于单 Key 原子 Lua 脚本，兼容云原生托管 Redis / Cluster 且不依赖 `INFO` 或多 Key Lua），支持按 `IP` 与 `账号/客户端` 双维度独立限流与可配置阈值/窗口，触发限流统一返回 HTTP 429 + 业务错误码 `10912`（`AUTH_RATE_LIMITED`）+ `Retry-After` 响应头。"
  - "限流接入租户登录（`/api/access/auth/login`、`browser-login`）、平台登录（`/api/access/platform-auth/login`、`browser-login`）与图形验证码（`/api/access/auth/captcha`、`/api/access/platform-auth/captcha`），并对外暴露清晰的 OAuth2 令牌端点双维度限流入口供 [T-ACCESS-183](T-ACCESS-183.md) 直接接入 `/oauth2/{tenantCode}/token`。"
  - "修正租户登录（`AuthAppServiceImpl`）与平台登录（`PlatformAuthAppServiceImpl`）的临时锁定逻辑：先判锁再执行 BCrypt 验密（阻断对已锁定账号的 BCrypt CPU 耗尽攻击），并将 `LoginFailureStore` 改为触锁（失败次数达到阈值）时刷新完整锁定 TTL（如 30 分钟），防止窗口末尾触锁瞬间解锁。"
  - "限流在 Redis 故障时执行 fail-closed（返回 HTTP 503，不留防爆破空窗）并有测试锁定；前端租户/平台登录页对 HTTP 429 与 503 及 `10003`→`10004` 锁定前置提示完成适配与单测；`AuthLoginLockTest`、平台登录测试、限流单测与容器测试全部通过。"
design_writeback:
  required: true
  status: pending
last_updated: 2026-12-12
---

## 背景

依据[重构方案 §8.4](../design/iam-architecture-refactoring-design.md#s8-4-tenant-gate)，当前认证入口缺少对登录、图形验证码与 OAuth2 令牌端点的防爆破滑动窗口限流；同时，`AuthAppServiceImpl` 与 `PlatformAuthAppServiceImpl` 在密码校验（BCrypt 高开销计算）之后才检查 `LoginFailureStore` 锁定状态，且 `LoginFailureStore` 的 Lua 脚本仅在首次失败（`n == 1`）时设置过期时间，导致账号在窗口末尾（如第 29 分钟）达到锁定阈值时仅锁定 1 分钟即自动解锁，且攻击者可对已锁定账号持续触发 BCrypt 验密消耗 CPU。本卡统一补齐认证限流底座并加固登录锁定逻辑，同时为阶段三 SAS 令牌端点提供同源限流能力。

## 范围

| 位置 | 改动内容 |
|---|---|
| `access-service`（`auth.security` + `infrastructure`） | 新增 Redis 滑动窗口限流组件（原子单 Key Lua，支持 ZSET/滑动窗口计数器并带 TTL 自清理；客户端 IP 取经网关清洗重建后的可信地址）、限流属性配置（可按场景配置 IP 维度与账号/客户端维度窗口与配额）及 HTTP 429 异常映射（含 `Retry-After` 头与明确错误码）。 |
| `access-service`（`auth.service`） | 将滑动窗口限流接入租户登录（含 `browser-login`）、平台登录（含 `browser-login`）及租户/平台图形验证码端点；修正 `LoginFailureStore` Lua 脚本，触锁（`n >= LOCK_THRESHOLD`）时刷新完整 `LOCK_WINDOW_MINUTES` 锁定 TTL；将 `AuthAppServiceImpl` 与 `PlatformAuthAppServiceImpl` 的锁定检查前移至 BCrypt 验密之前（不破坏「账号不存在与密码错误同码同计时」的未锁定分支防护）。 |
| `frontend` | 核对并适配租户登录页与平台登录页对 HTTP 429（展示限流提示与重试引导，避免透出原始 Axios 错误）与 HTTP 503（认证限流依赖不可用提示）的页面层错误处理（`frontend/src/utils/http/index.ts` 将 503/429 交由页面层处理），同步 `docs/design/frontend/login.md` 中 `10003`/`10004` 锁定前置说明并补 Vitest 单测。 |
| 测试与契约 | 更新 `AuthLoginLockTest` 与平台登录相关测试，补齐滑动窗口边界、IP+账号双维度隔离、触锁刷新完整 TTL、已锁定账号短路跳过 BCrypt 与 429/503 响应契约测试；回写 `docs/design/project-rules.md` §3.3（登记限流专用异常 HTTP 429 与限流基础设施不可用 HTTP 503 映射，不走业务异常 HTTP 200）、契约总册 §6 / §6.4 / §26、错误码表与 `.claude/rules/security-standards.md` §4。 |

## 当前口径

- **双维度滑动窗口**：登录限流同时校验「IP 维度」与「租户+用户名（平台为用户名）维度」，验证码限流校验「IP 维度」，OAuth2 令牌端点限流（由 [T-ACCESS-183](T-ACCESS-183.md) 接入）校验「IP 维度 + 租户+client_id 维度」；任一维度超限即拒绝（HTTP 429 + 固定错误码 + `Retry-After`），不推进业务处理与 BCrypt 计算。
- **锁定顺序变更（显式取代契约 §6 原 2026-10-06「密码后判锁」口径）**：按重构方案 §8.4 已定案规则，校验验证码通过后先检查临时锁定状态，已锁定则直接返回 `USER_LOCKED(10004)` 而不执行 BCrypt 验密；未锁定时维持等成本 dummy BCrypt 防止未知账号计时侧信道；停用检查维持在密码校验通过后。顺序变更带来三处明确对外行为变化（同步回写契约 §6 与 `docs/design/frontend/login.md`）：
  1. 账号被锁定后即使输入错误密码也返回 `10004`——不泄露账号存在性，因为 `LoginFailureStore` 失败计数本身不区分账号是否存在（不存在账号同样计数并触发锁定）；
  2. 账号既被管理员停用又处于临时锁定期时，返回码由 `10003`（停用）变为 `10004`（锁定）；
  3. 锁定期内被前置拦截的错误密码请求不再继续累加失败次数。
- **Redis 故障策略与错误码（2026-12-12 定案）**：
  - 触发限流统一返回 HTTP 429 + 业务错误码 `10912`（`AccessErrorCode.AUTH_RATE_LIMITED`，认证段 109xx 未占用编号，接续 `10911`，`10902` 历史空缺不复用）+ `Retry-After` 响应头，不暴露内部限流阈值细节；
  - Redis 不可用时限流器采用 **fail-closed 返回 HTTP 503**（不留防爆破空窗，与登录/验证码本身强依赖 Redis 的可用性口径一致）；两项真实 HTTP 状态码映射同步回写 `docs/design/project-rules.md` §3.3（与普通 `BizException`/`SystemException` HTTP 200 区分）。
- **触锁刷新完整 TTL**：失败计数首次写入设置统计窗口 TTL，当失败次数达到锁定阈值 `LOCK_THRESHOLD` 时重置键 TTL 为完整的 `LOCK_WINDOW_MINUTES`（默认 30 分钟）；锁定期内被前置拦截的请求不无限延长锁定时间。
- **云原生 Redis 兼容**：限流 Lua 严格限制单 Key 操作（不含 `INFO` 与跨槽多 Key），兼容单机、哨兵与 Redis Cluster。

## 验收对照

- [ ] 落地可复用的 Redis 滑动窗口认证限流组件（基于单 Key 原子 Lua 脚本，兼容云原生托管 Redis / Cluster 且不依赖 `INFO` 或多 Key Lua），支持按 `IP` 与 `账号/客户端` 双维度独立限流与可配置阈值/窗口，触发限流统一返回 HTTP 429 + 业务错误码 `10912`（`AUTH_RATE_LIMITED`）+ `Retry-After` 响应头。
- [ ] 限流接入租户登录（`/api/access/auth/login`、`browser-login`）、平台登录（`/api/access/platform-auth/login`、`browser-login`）与图形验证码（`/api/access/auth/captcha`、`/api/access/platform-auth/captcha`），并对外暴露清晰的 OAuth2 令牌端点双维度限流入口供 [T-ACCESS-183](T-ACCESS-183.md) 直接接入 `/oauth2/{tenantCode}/token`。
- [ ] 修正租户登录（`AuthAppServiceImpl`）与平台登录（`PlatformAuthAppServiceImpl`）的临时锁定逻辑：先判锁再执行 BCrypt 验密（阻断对已锁定账号的 BCrypt CPU 耗尽攻击），并将 `LoginFailureStore` 改为触锁（失败次数达到阈值）时刷新完整锁定 TTL（如 30 分钟），防止窗口末尾触锁瞬间解锁。
- [ ] 限流在 Redis 故障时执行 fail-closed（返回 HTTP 503，不留防爆破空窗）并有测试锁定；前端租户/平台登录页对 HTTP 429 与 503 及 `10003`→`10004` 锁定前置提示完成适配与单测；`AuthLoginLockTest`、平台登录测试、限流单测与容器测试全部通过。

## 非目标 / 遗留

- 不在本卡引入图形验证码的无障碍/行为式替代通道（见 [Q-068](../pending-problems.md#q-068)）。
- 不在本卡实现 SAS OAuth2 `/oauth2/{tenantCode}/token` 端点本体（端点由 [T-ACCESS-183](T-ACCESS-183.md) 实现并直接接入本卡提供的限流器）。
- 不建设网关层全局业务 API 限流（仅覆盖认证防爆破面）。
