---
doc_type: task
id: T-ACCESS-182
title: 认证防爆破滑动窗口限流与登录锁定前置加固（§8.4）
status: done
plan: docs/plans/iam-architecture-refactoring-plan.md
domain: access-service
design_refs:
  - docs/design/iam-architecture-refactoring-design.md#s8-4-tenant-gate
  - docs/design/access-service-api-contract.md#contract-section-6
  - docs/design/access-service-api-contract.md#contract-section-6-4
  - docs/design/access-service-api-contract.md#contract-section-16-2
  - docs/design/access-service-api-contract.md#contract-section-26
  - docs/design/access-service-architecture.md
  - docs/design/tenant-lifecycle.md
  - docs/design/project-rules.md
  - docs/design/frontend/login.md
  - .claude/rules/security-standards.md
  - docs/design/architecture.md
  - docs/design/services/gateway.md
  - docs/design/decision-registry.md
  - docs/ops/deployment.md
depends_on:
  - T-ACCESS-178
acceptance:
  - "落地可复用的 Redis 滑动窗口认证限流组件（基于单 Key 原子 Lua 脚本，兼容云原生托管 Redis / Cluster 且不依赖 `INFO` 或多 Key Lua），支持按 `IP` 与 `账号/客户端` 双维度独立限流与可配置阈值/窗口，触发限流统一返回 HTTP 429 + 业务错误码 `10912`（`AUTH_RATE_LIMITED`）+ `Retry-After` 响应头。"
  - "限流接入租户登录（`/api/access/auth/login`、`browser-login`）、平台登录（`/api/access/platform-auth/login`、`browser-login`）与图形验证码（`/api/access/auth/captcha`、`/api/access/platform-auth/captcha`），并对外暴露清晰的 OAuth2 令牌端点双维度限流入口供 [T-ACCESS-183](T-ACCESS-183.md) 直接接入 `/oauth2/{tenantCode}/token`。"
  - "修正租户登录（`AuthAppServiceImpl`）与平台登录（`PlatformAuthAppServiceImpl`）的临时锁定逻辑：先判锁再执行 BCrypt 验密（阻断对已锁定账号的 BCrypt CPU 耗尽攻击），并将 `LoginFailureStore` 改为触锁（失败次数达到阈值）时刷新完整锁定 TTL（如 30 分钟），防止窗口末尾触锁瞬间解锁。"
  - "限流在 Redis 故障时执行 fail-closed（返回 HTTP 503，不留防爆破空窗）并有测试锁定；前端租户/平台登录页对 HTTP 429 与 503 及 `10003`→`10004` 锁定前置提示完成适配与单测；`AuthLoginLockTest`、平台登录测试、限流单测与容器测试全部通过。"
design_writeback:
  required: true
  status: done
last_updated: 2026-12-14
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
- **锁定顺序变更（显式取代契约 §6 原 2026-10-06「密码后判锁」口径）**：按重构方案 §8.4 已定案规则，校验验证码通过后先检查临时锁定状态，已锁定则直接返回 `USER_LOCKED(10004)` 而不执行 BCrypt 验密；未锁定时维持等成本 dummy BCrypt 防止未知账号计时侧信道；停用检查维持在密码校验通过后。顺序变更带来四处明确对外行为变化（前三处同步回写契约 §6 与 `docs/design/frontend/login.md`）：
  1. 账号被锁定后即使输入错误密码也返回 `10004`——不泄露账号存在性，因为 `LoginFailureStore` 失败计数本身不区分账号是否存在（不存在账号同样计数并触发锁定）；
  2. 账号既被管理员停用又处于临时锁定期时，返回码由 `10003`（停用）变为 `10004`（锁定）；
  3. 锁定期内被前置拦截的错误密码请求不再继续累加失败次数；
  4. 租户编码是否已开通可被试探：已开通租户的任意用户名连续 5 次密码错误后，后续请求返回 `10004`；不存在的租户不计数也不判锁，恒返回 `10005`。租户编码按半公开信息对待（由用户在登录页输入，是租户内全员共知的标识；试探每个编码须通过验证码），契约 §6 的存在性承诺限定为账号，`CHANGELOG.md` 同步注明。
- **Redis 故障策略与错误码（2026-12-12 定案）**：
  - 触发限流统一返回 HTTP 429 + 业务错误码 `10912`（`AccessErrorCode.AUTH_RATE_LIMITED`，认证段 109xx 未占用编号，接续 `10911`，`10902` 历史空缺不复用）+ `Retry-After` 响应头，不暴露内部限流阈值细节；
  - Redis 不可用时限流器采用 **fail-closed 返回 HTTP 503**（不留防爆破空窗，与登录/验证码本身强依赖 Redis 的可用性口径一致）；两项真实 HTTP 状态码映射同步回写 `docs/design/project-rules.md` §3.3（与普通 `BizException`/`SystemException` HTTP 200 区分）。
- **触锁刷新完整 TTL**：失败计数首次写入设置统计窗口 TTL，当失败次数达到锁定阈值 `LOCK_THRESHOLD` 时重置键 TTL 为完整的 `LOCK_WINDOW_MINUTES`（默认 30 分钟）；锁定期内被前置拦截的请求不无限延长锁定时间。
- **云原生 Redis 兼容**：限流 Lua 严格限制单 Key 操作（不含 `INFO` 与跨槽多 Key），兼容单机、哨兵与 Redis Cluster。
- **限流形态**：每个维度一个 Redis 键（有序集合：成员=窗口内每次放行，分值=放行时刻），单键 Lua 原子完成「剔除窗口外记录 → 判额 → 记录放行」。被拒请求不计入窗口——持续冲击只能得到配额速率，不会把同键的其他调用方越拒越久；键随最后一次放行按窗口长度过期。脚本只用调用方传入的当前毫秒，不读 `INFO`、不依赖服务端时间与随机数。双维度场景按「IP 维度只读预检 → 主体维度 → IP 维度记录放行」判定：IP 预检已超限时直接拒绝、不为主体建键，被主体维度拒绝的请求不占用 IP 配额（同一出口下单个账号的重试冲击不连坐该出口的其他用户），预检与记录之间配额被并发占满时以记录放行那一次的原子结果为准；取不到客户端 IP（无请求上下文）时归并到同一个未知来源窗口。
- **场景、主体与默认配额**（配置键：登录与令牌场景 `access.auth.rate-limit.<场景>.<ip|subject>.<limit|window>`，图形验证码只有 IP 维度、键里不带维度段 `access.auth.rate-limit.captcha.<limit|window>`；未覆盖的叶子取默认值；默认值以 `AuthRateLimitProperties` 为准）：

| 场景 | 主体标识 | IP 维度默认 | 主体维度默认 |
|---|---|---|---|
| 图形验证码（租户与平台端点共用） | — | 600 次 / 60s | — |
| 租户登录 | `tenantCode:username` | 300 次 / 60s | 20 次 / 60s |
| 平台登录 | `username` | 60 次 / 60s | 20 次 / 60s |
| OAuth2 令牌端点（T-ACCESS-183 接入） | `tenantCode:clientId` | 300 次 / 60s | 600 次 / 60s |

  IP 维度放宽、账号维度收紧：IP 维度要容纳企业出口 NAT 之后的全部用户，防爆破的收紧职责主要由失败计数锁定承担。`limit` 取 1～20,000、`window` 取 1 秒～24 小时；窗口上限拦住笔误，配额上限按「每次放行往有序集合写一个元素」的成本定（20,000 次的单键约 2.5 MB，默认值最大 600 次）；键名拼错（含 Nacos 远端残留的未知键）或取值越界时 access-service 启动失败，不留无限流的可运行形态。
- **限流器无法判定的响应**：HTTP 503 + 信封 `code=503`、message「认证服务暂不可用，请稍后重试」——技术性拒绝没有业务码，与同入口 `BrowserSessionFilter` 的 503 同形。
- **被限流拒绝的请求不进入业务处理**：不签发或消费验证码、不推进失败计数、不执行密码比对；租户侧不输出 `LOGIN_FAILED`、平台侧不写失败审计。留痕是限流器的 `AUTH_RATE_LIMITED` / `AUTH_RATE_LIMIT_UNAVAILABLE` WARN，按来源每 JVM 每分钟至多一条（故障与被拒请求对发起方几乎零成本，逐条打日志可被用来刷盘）。
- **租户登录的边界**：限流判定在登录事务之外，被拒请求不占数据库连接；租户门禁检查仍在验密之后，停用租户内的锁定账号在锁定期内返回 `10004`。平台锁定文案维持「账号已锁定」（租户侧文案含锁定时长指引）。

## 验收对照

- [x] 落地可复用的 Redis 滑动窗口认证限流组件（基于单 Key 原子 Lua 脚本，兼容云原生托管 Redis / Cluster 且不依赖 `INFO` 或多 Key Lua），支持按 `IP` 与 `账号/客户端` 双维度独立限流与可配置阈值/窗口，触发限流统一返回 HTTP 429 + 业务错误码 `10912`（`AUTH_RATE_LIMITED`）+ `Retry-After` 响应头。
- [x] 限流接入租户登录（`/api/access/auth/login`、`browser-login`）、平台登录（`/api/access/platform-auth/login`、`browser-login`）与图形验证码（`/api/access/auth/captcha`、`/api/access/platform-auth/captcha`），并对外暴露清晰的 OAuth2 令牌端点双维度限流入口供 [T-ACCESS-183](T-ACCESS-183.md) 直接接入 `/oauth2/{tenantCode}/token`。
- [x] 修正租户登录（`AuthAppServiceImpl`）与平台登录（`PlatformAuthAppServiceImpl`）的临时锁定逻辑：先判锁再执行 BCrypt 验密（阻断对已锁定账号的 BCrypt CPU 耗尽攻击），并将 `LoginFailureStore` 改为触锁（失败次数达到阈值）时刷新完整锁定 TTL（如 30 分钟），防止窗口末尾触锁瞬间解锁。
- [x] 限流在 Redis 故障时执行 fail-closed（返回 HTTP 503，不留防爆破空窗）并有测试锁定；前端租户/平台登录页对 HTTP 429 与 503 及 `10003`→`10004` 锁定前置提示完成适配与单测；`AuthLoginLockTest`、平台登录测试、限流单测与容器测试全部通过。

## 非目标 / 遗留

- 不在本卡引入图形验证码的无障碍/行为式替代通道（见 [Q-068](../pending-problems.md#q-068)）。
- 不在本卡实现 SAS OAuth2 `/oauth2/{tenantCode}/token` 端点本体（端点由 [T-ACCESS-183](T-ACCESS-183.md) 实现并直接接入本卡提供的限流器）。
- 不建设网关层全局业务 API 限流（仅覆盖认证防爆破面）。
- 不给现行手写 OAuth2 端点 `/auth/oauth2/token`、`/auth/oauth2/refresh` 接入限流：两端点随 [T-ACCESS-184](T-ACCESS-184.md) 退役，令牌端点限流随 [T-ACCESS-183](T-ACCESS-183.md) 的新端点接入。

## 完成记录

- **限流组件**：`AuthRateLimiter`（`auth.security`，入口方法 `check(scene, clientIp, subject)`）按场景编排 IP 与主体两个维度的滑动窗口配额，`Scene` 枚举含图形验证码、租户登录、平台登录与 OAuth2 令牌端点；`AuthRateLimitProperties`（record `@ConfigurationProperties`，`ignoreUnknownFields = false`）承载配额并在构造时补默认值与校验，由 `AuthRateLimitConfiguration` 注册。超限抛 `AuthRateLimitedException`（带建议重试秒数），无法判定（Redis 异常、脚本结果缺失或非法）抛 `AuthRateLimitUnavailableException`；两者由 `infrastructure` 的 `AuthRateLimitExceptionHandler`（`@Order(0)`，先于 common 兜底）映射为 HTTP 429 + `Retry-After` + `10912` 与 HTTP 503。入口方法要求实参与场景的维度一致：有主体维度的场景漏传主体或传空白、没有主体维度的场景误传主体，都在任何 Redis 调用之前抛 `IllegalStateException`。配额与窗口限定取值范围（见「场景、主体与默认配额」），越界时绑定失败并点名配置键，不留给运行期。错误码 `AccessErrorCode.AUTH_RATE_LIMITED(10912)` 入契约 §20.3 索引。
- **入口接线**：租户登录与 `browser-login` 在登录事务之外先按「IP + `tenantCode:username`」限流，平台登录与 `browser-login` 在验证码消费之前按「IP + `username`」限流，租户与平台图形验证码端点共用按 IP 的验证码场景（服务层的入口方法 `AuthAppServiceImpl#login`、`PlatformAuthAppServiceImpl#login`、`AuthAppServiceImpl#generateCaptcha` 第一步都是限流判定）。OAuth2 令牌端点场景登记了配额与入口方法，当前没有调用方，由 [T-ACCESS-183](T-ACCESS-183.md) 接入。与卡面原验收的差异：令牌端点在过滤器链内处理、不经过 Spring MVC，`AuthRateLimitExceptionHandler` 拦不到限流异常——本卡交付的是会抛出限流异常的入口方法，该端点的 HTTP 429 / 503 响应由接入方在过滤器链内写出（注意事项已写入 [T-ACCESS-183](T-ACCESS-183.md) 卡）。
- **登录锁定前置**：租户与平台登录的校验顺序统一为验证码 → 临时锁定 → 加载账号并验密 → 停用检查——已锁定账号不加载、不执行 BCrypt（含等成本 dummy 比对），密码对错一律 `10004`，也不再推进失败计数；未锁定时「用户不存在与密码错误同码同计数」与「停用只在密码正确后披露」不变。`LoginFailureStore` 的计数脚本在首次失败与达到阈值时都写入完整锁定窗口的过期时间。
- **前端**：`api/_envelope.ts` 新增 `authEntryErrorMessage`——HTTP 429 或业务码 `10912` 给出带 `Retry-After` 等待秒数的限流提示（读不到该头时省略秒数），HTTP 503 给出不可用提示，其余沿 `toErrorMessage`；租户登录页与平台登录页的登录、验证码入口都接到这条文案出口，不再透出 axios 默认错误串。登录被限流拒绝（HTTP 429，或限流器不可用的 HTTP 503 + 信封码 `503`）时后端没有消费验证码，页面保留当前验证码不重拉（`isRateLimitRejection` 判定；其余 503 与网络错误照常刷新）；验证码拉取失败时清空旧图片、回到可点击的占位。页面接线由 `api/auth-entry-error.spec.ts` 按脚本语法树断言（调用落在失败处理分支、处理的是该分支 catch 到的 error、文案作为 `message()` 的实参；登录失败分支按限流拒绝对验证码刷新分流；验证码拉取失败分支清空旧图片），注释或未消费返回值的同形文本不算接上。
- **文档与规则**：工程规范 §3.3（两项真实状态码映射，及服务专用处理器不在表内的注记）、契约总册 §6（先判锁再验密取代原「密码正确后披露」口径、存在性承诺限定为账号、限流形态与响应）、§6.4 / §6.5、§16.2（两个限流日志标记）、§20.3、§26.1 / §26.3、`.claude/rules/security-standards.md` §4、登录页设计、access-service 服务架构的登录审计事务边界、总体架构 Q3、重构方案 §8.4、Gateway 服务设计、定案入口、部署基线（配置键、默认配额、取值范围、代理拓扑下的 IP 维度、`Retry-After` 的跨域可读性）与 `CHANGELOG.md`。`docs/design/tenant-lifecycle.md` 的锁定相关表述核对后仍然成立，未改。
- **回归锁的先红后绿**：`AuthLoginLockTest` 与 `PlatformLoginLockTest` 的判锁顺序用例在「先验密后判锁」的旧实现下失败（锁定期错误密码返回 10005、用户被加载、计数被推进）；`LoginFailureStorePgIT` 的 `reachingThresholdAtTheWindowEndRefreshesTheFullLockWindow`（租户、平台两条通道）与 `LoginLockTemporaryPgIT` 的 `reachingThresholdRefreshesTheFullLockWindow` 在只在首次失败设过期时间的旧计数脚本下失败（锁随统计窗口剩余时间解除）；`AuthRateLimitExceptionHandlerTest` 在摘除 `AuthRateLimitExceptionHandler` 时两种拒绝都被 common 兜底吞成 500。`AuthRateLimiterTest` 的两条主体实参守卫用例在漏传主体静默只判 IP、守卫晚于 IP 维度脚本调用的旧实现下失败（旧实现先访问 Redis，得到的是不可用异常而不是接线错误）；`AuthRateLimitPropertiesTest` 的两条上限用例（配额 20,001、窗口 86401 秒）在没有上限的旧实现下失败（照常启动），上限端点用例锁住恰好 20,000 次与 24 小时可绑定。`AuthRateLimitPgIT` 的 `tenantLoginKeepsTheIpQuotaForOtherAccounts_whenOneAccountIsExhausted` 在「IP 先记录、被主体拒绝也占 IP 配额」的旧顺序下失败（IP 窗口记成 3 而不是 2）；`AuthRateLimiterTest` 的空白主体用例在只拦 null 的旧守卫下失败；`AuthLoginLockTest` 的先判锁用例以 BCrypt 静态替身直接断言零调用。前端的 `isRateLimitRejection` 用例、`10912` 真实形态用例与两个页面的分流接线断言，在无条件刷新验证码、`10912` 只认 axios 错误形态的旧实现下失败。
- **前端检查**：`pnpm typecheck`、`pnpm lint:check`、`pnpm contracts:check` 与 vitest 全量通过（2026-12-14，62 个测试文件 754 项，含 `api/auth-entry-error.spec.ts`）。
- **未实测项**：
  - 没有在 Redis Cluster 或托管 Redis 上运行。兼容性依据是脚本只操作单个 `KEYS[1]`、不含 `INFO`、时间由调用方传入（`AuthRateLimitPgIT` 在单节点容器 Redis 上执行），不是集群环境下的结果。
  - 多实例时钟漂移对窗口的影响没有验证：各实例按本地时钟给放行记录计时，漂移会让跨实例的窗口边界偏移同样的时长。
  - 经 Gateway 的 429 / 503 与 `Retry-After` 透传没有端到端用例：依据是过滤器链不改写上游响应的状态码与响应头（代码阅读），HTTP 形态由直连 access-service 的 `AuthRateLimitEntryTest` 与 `AuthRateLimitPgIT` 固定。
  - 登录页对限流与不可用提示的展示没有做浏览器冒烟：依据是 `api/auth-entry-error.spec.ts` 的纯函数用例与两个页面的接线断言。
- **回归证据**：
  2026-12-14 `mvn clean test -T 1C -Dtest.useLocalInfra=true -De2e.forkCount=1`（收口形态，含 e2e 与 heavy；两个参数分别指向常驻测试容器与 E2E 串行，都不是跳过开关）——surefire 报告合计 4007 项，0 失败、0 错误、0 跳过，12 个 reactor 模块全部 SUCCESS，用时 15:04 min (Wall Clock)；日志汇总行与各模块 `TEST-*.xml` 的 testcase 条目逐模块对账一致。access-service 单元轨 2221 项、容器轨 658 项（`AuthRateLimitPgIT` 5 项、`LoginFailureStorePgIT` 10 项、`LoginLockTemporaryPgIT` 5 项、`InterfaceAdmissionHeavyPgIT` 2 项均已执行）；e2e 模块 48 项全部实跑（三条垂直切片 `ExampleProtectedApiE2EIT` 14 项、`BasicRoleGrantVerticalSliceE2EIT` 13 项、`ExampleBusinessFinalCheckE2EIT` 19 项，其余 2 项为 `E2eProcessSupportTest`）。回归起止前后对本批改动文件的 SHA-256 指纹一致。
