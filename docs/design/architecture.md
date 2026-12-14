---
doc_type: design
title: 微服务架构设计
status: adopted
domain: common
last_reviewed: 2026-12-14（T-ACCESS-182：§6 已确认决策 Q3 的限流表述改为——网关层通用限流未建设，认证入口防爆破限流由 access-service 落地）；此前 2026-12-13（T-ACCESS-181：§1.4 服务间交互矩阵、§2.3 鉴权流程图与 §2.4 缓存策略表的准入快照改为两层——服务路由表按服务共享、用户准入候选按主体缓存，端点 interface-admission-routes / interface-admission-candidates）；此前 2026-12-13（T-ACCESS-180：§4.2 演示模块表、§4.4 Starter 行与 §4.5.1 GatewaySignatureFilter 组件行的身份签名校验改为内部身份凭证公钥验签口径）；此前 2026-12-11（T-ACCESS-177：§3.3.2 组织模型字段表去掉已随 T-ACCESS-170 删除的 path 列，org_type 行对齐权威 DDL 的两值约束，parent_id 行的根节点表述对齐列注释；§3.4 跨面写编排范围去掉菜单资源投影；§6 Q1 决策行改为菜单不做资源投影）；此前 2026-12-06（T-ACCESS-165：字典/通知/文件/定时任务四模块与文件存储、任务调度基础设施行随非 IAM 平台杂项剥离移除）；此前 2026-12-05（T-ACCESS-164：管理面模块表审计行改为平台审计与本地留痕）；此前 2026-11-24（T-ACCESS-156：§4.1 订正 example 无独立业务前端，§1.1 与 §4.3 的内存报表路由族改为过渡定位并链接迁出条件）；此前 2026-11-23（T-PERM-122：§4.5.1 `PermissionFeignClient` 行改为不声明管理面方法，清除存量声明移除说明；§4.2 演示模块表档位按交付事实刷新，报表范围权限、权限条件、权限查询与数据权限改为当前可用；T-PERM-116：§4.4 与 §4.5.1 的 SDK 组件口径对齐凭证通道客户端定位，显式凭证头重载表述补资源同步）；此前 2026-11-09（T-ACCESS-153：§2.2 模块表与鉴权流程图旧「OR 合并+三态判定/allowedApis」快照模型订正为完整路由匹配/唯一要求/四态终态；§7 无外键句补 resource_association 复合外键例外）；此前 2026-10-20
---

# 微服务架构设计

本文档定义项目整体微服务架构、各服务职责、模块划分及服务间交互方式。引擎子系统概念模型见 `engine/overview.md`。

> **归并提示（T-ACCESS-012 全量回写，2026-08-22）**：`admin-service` 与 `permission-center` 已物理归并为模块化单体 `access-service`（唯一部署单元，T-ACCESS-001~012）。本文已按归并后实现回写；access-service 内部模块边界、事务、缓存与安全细节以 [`access-service-architecture.md`](access-service-architecture.md) 为准，对外接口契约以 [`access-service-api-contract.md`](access-service-api-contract.md)（契约总册，T-ACCESS-042 起单命名空间 `/api/access/**`）为准。

---

## 1. 整体架构

### 1.1 服务清单

> T-ACCESS-010（2026-08-22）起归并后拓扑为**当前实施基线**：`admin-service` 与 `permission-center` 已物理归并为 `access-service`（唯一部署单元），详见 `access-service-architecture.md` §2。

| 服务                          | 技术栈                         | 数据库                 | 端口(建议) | 说明                                                                   |
| ----------------------------- | ------------------------------ | ---------------------- | ---------- | ---------------------------------------------------------------------- |
| gateway                       | Spring Cloud Gateway (WebFlux) | 无（纯网关）           | 8080       | 流量入口：路由转发、Token 校验、接口鉴权                               |
| access-service（访问控制服务）| Spring Boot 4 (WebMVC)         | PostgreSQL（access_db，public schema） | 9100 | 用户、组织、菜单、认证、平台审计/系统配置（管理面）+ 通用权限管理与鉴权引擎（权限面）；能力包模块化单体（13 能力包 + sync/engine/projection/bootstrap/infrastructure，T-ACCESS-033），默认组织树是用户目录；组织既是业务树也是角色容器 |
| example-service（演示服务）   | Spring Boot 4 (WebMVC)         | PostgreSQL / MyBatis-Flex（独立 example_db） | 9300       | 持久化权限接入示例：动态 SQL 行列、CSV、快照与内部任务；单受保护接口 `POST /api/example/demo/hello`（身份回显，3xxxx 错误码段）与过渡保留的内存报表路由族（迁出后删除，见 [services/example-service.md](services/example-service.md#report-probe-transition)）；接口级鉴权（第一层）由 Gateway 承担（规范 §2.4）；业务最终检查（第二层，T-ACCESS-061 拍板）经 perm-client SDK starter 调 auth/check 族端点（服务凭证通道）；可选 registration 只发布依赖，默认关闭 |

### 1.2 基础设施

| 组件     | 选型                               | 说明                                 |
| -------- | ---------------------------------- | ------------------------------------ |
| 注册中心 | Nacos                              | 服务发现 + 配置管理一体              |
| 配置中心 | Nacos                              | 与注册中心复用                       |
| 消息队列 | RocketMQ                           | 预留给未来异步事件；当前无内部同步链路（归并后同库同事务），缓存失效经 Redis pub/sub 广播，不经过 RocketMQ |
| 缓存     | Redis                              | L2 缓存、Sa-Token 会话存储、分布式锁 |
| 任务调度 | Spring Scheduler                   | 轻量 `@Scheduled`（access-service 仅剩租户门禁修复扫描；动态任务设施与本地盘文件模块已随 T-ACCESS-165 移除） |
| 认证框架 | Sa-Token + OAuth2                  | 多种授权模式并存                     |
| 链路追踪 | X-Request-Id 头链（单 ID）          | 请求关联：Gateway 生成/透传 X-Request-Id，traceId 为其响应字段别名（T-PERM-021 F1.d 单 ID 收敛，原 X-Trace-Id 头偏好删除）；完整分布式 tracing 未接线（otel 桥依赖已引、头链路未消费，演进登记见 project-rules §4.3） |
| 前端框架 | Vue 3 + Element Plus               | IAM 管理端；example 使用 API/脚本              |

### 1.3 架构拓扑图

> T-ACCESS-010（2026-08-22）归并为单部署单元；T-ACCESS-042（2026-09-15）起 URL 单命名空间：Gateway 是用户流量唯一入口，`/api/access/**`（含登录族）单路由到 `lb://access-service`，无 StripPrefix（`/admin/**`、`/perm/**` 外部前缀退役）。

```
                          ┌──────────────────┐
                          │   前端应用 (SPA)  │
                          └────────┬─────────┘
                                   │ HTTP
                          ┌────────▼─────────┐
                          │     Gateway      │
                          │  (Spring Cloud)  │
                          │                  │
                          │ · Token 校验     │
                          │ · 接口鉴权       │
                          │ · 路由转发       │
                          └──┬────────────┬──┘
                             │            │
                ┌────────────┘            └────────────┐
                │                                      │
       ┌────────▼─────────────────┐          ┌────────▼────────┐
       │      access-service      │          │  example-service│
       │  （模块化单体，9100）    │          │    （9300）     │
       │ 管理面：                 │          │                 │
       │ · 用户/组织/菜单         │          │ · 对接演示      │
       │ · 认证/OAuth2            │          │ · 权限展示      │
       │ · 平台审计               │          │                 │
       │ · 系统配置               │          │                 │
       │ 权限面：                 │          │                 │
       │ · 权限管理/鉴权引擎      │          │                 │
       └───────────┬──────────────┘          └────────┬────────┘
                   │                                  │
                   ▼                                  ▼
              PostgreSQL                         PostgreSQL
              (access_db)                       (example_db)
```

### 1.4 服务间交互矩阵

> T-ACCESS-010（2026-08-22）起为归并后交互；admin 与 permission 之间的内部同步/通知调用已随 T-ACCESS-005 删除（同进程能力写编排层（原 access.application，T-ACCESS-033 解散入 user/org/menu 能力）同事务本地投影替代）。

| 调用方          | 被调方        | 协议           | 场景                                                                                         |
| --------------- | ------------- | -------------- | -------------------------------------------------------------------------------------------- |
| gateway         | access-service | HTTP (转发)    | `/api/access/**` 单路由（外部路径=服务路径，无 StripPrefix；登录/管理/权限接口统一转发） |
| gateway         | access-service | HTTP (负载均衡 WebClient) | 操作准入鉴权（T-ACCESS-059；T-ACCESS-181 两层快照）：`POST /api/access/auth/interface-admission-routes` 拉取服务路由表、`POST /api/access/auth/interface-admission-candidates` 拉取用户准入候选，本地四态判定；无通过分支回退 `interface-admission` 在线判定 |
| gateway         | example-service | HTTP (转发)   | 演示服务接口转发                                                                             |
| 管理员/运维（经 Gateway） | access-service | HTTP（管理面，运维期） | 接口资源注册：管理员经 `POST /api/access/service-config/sync-v2`（FULL 接口声明，每条接口必填业务操作要求）一步创建 API 资源与映射（T-API-001 E2E 钉死；原 resource-entity/sync 直连通道已随 T-PERM-052 类型级所有权退役——API 类型种子声明 SYNC+access-service（T-PERM-069），外部同步入口来源不匹配一律拒绝、资源管理面手工 CRUD 20055，本通道与 bootstrap 固定图即 API 资源唯一事实入口；旧 service-config/sync 已随 T-ACCESS-062 删除）。example-service 运行期对 access-service 的调用仅业务最终检查（T-ACCESS-061：§8.6 两层判定第二层，经 perm-client SDK 服务凭证通道调 auth/check 族端点；接口级准入仍由 Gateway 承担） |

### 1.5 管理端前后端交互原则

- 管理端前端统一通过 Gateway 访问 access-service（`/api/access/**` 单命名空间路由，T-ACCESS-042），由 access-service 作为前端唯一后端聚合入口；前端不直接调用后端服务。
- 认证链采用“最小登录返回 + 后续聚合拉取”模型：自带网页调用浏览器专用登录入口，由 HttpOnly Cookie 承载凭据，JSON 仅返回会话标记和必要元数据；租户页面随后调用 `/api/access/auth/userinfo` 与 `/api/access/auth/user-menu` 获取用户上下文、菜单、角色和权限结果。原 `/api/access/auth/login` 保留给 Bearer 工具调用，两类通道的边界见[浏览器认证设计](browser-session-authentication.md)。
- 业务路由、菜单和按钮权限的真实来源是后端聚合结果。其中菜单和路由由 access-service 管理面聚合下发，按钮权限由稳定 `permissions` 权限码表达。
- 前端本地 mock 可以保留并改造，用于基础前端验证、联调兜底和组件级演示，但不作为长期生产契约或路由权限事实源。
- 管理端前端最终只保留一套权限呈现模型；模板式 `auths`、`meta.roles` 等逻辑仅允许作为过渡兼容，不再作为新增设计的基准。

### 1.6 主体、业务域与接入层原则

- access-service 管理面的默认组织树是租户内用户目录/身份池，负责用户生命周期；非默认组织树只维护“已有用户与组织节点的关系”。完整规则见 `default-org-tree-user-lifecycle.md`。
- 组织既是业务树，也是角色容器。组织结构由管理面主维护；与组织相关的角色、用户角色事实最终落在权限面（同进程同库，能力写编排层同事务写入）。
- `user-org` 变更需要稳定映射到 `user-role`。组织默认角色、岗位映射角色等规则由能力写编排层（原 access.application）编排，权限面保存最终权限事实。
- 权限模型内必须区分四类事实：`abstract_user` 表示访问主体，`resource_entity(USER)` 表示被管理用户资源，`resource_entity(ORG)` 表示被管理组织资源（T-ACCESS-018 类型收敛后），`abstract_role(ORG/POSITION)` 表示组织/岗位角色容器。管理面不存储这些事实的内部 ID，所有跨面操作使用业务键。
- 业务域只承担角色、权限分类和后台管理视角隔离职责，不承担数据权限载体、运行时鉴权主链或资源归属重构职责。
- 对外交付分层建设：核心主线稳定后，example-service 作为真实接入示例补齐；SDK 交付目标分为 Spring Boot starter、普通 Java client SDK 和其他语言对接文档三层。

---

### 1.7 隔离部署验证边界

正式交付使用服务 fat JAR 与前端镜像；干净检出的前端由受版本管理的 frontend/.env 提供公开构建默认值，不依赖开发者本地忽略文件。敏感部署配置仍放在根 .env 或受保护的外部配置中，不写入 VITE 变量。

同机独立验收必须隔离容器名、宿主端口、网络、所有数据卷及服务发现；现有 Compose 固定容器名与宿主端口意味着仅更换 project name 不充分（原文件卷名已随 T-ACCESS-165 随文件能力移除）。T-ACCESS-131 已验证回环 HTTP、非默认端口的 nginx → Gateway → access-service 正式部署、平台初始化、登录页渲染与平台认证 HTTP 链路，见[候选部署证据](../archive/2026-10-18/tasks/evidence/candidate-deployment/verification.md)。该证据不扩展为生产 HTTPS、多代理、租户业务接入或恢复能力已验收。

同版本重启与恢复范围另由 [T-ACCESS-134](../archive/2026-10-18/tasks/evidence/candidate-deployment/T-ACCESS-134/verification.md)验证：相同镜像重启/重建应用后持久化事实保持，停写后成套备份数据库与文件，恢复到独立 PG/Redis/Nacos/文件卷并核对实际 JDBC 目标；正常新登录后允许、拒绝和下载哈希通过（文件卷与下载部分为当时版本范围，自 T-ACCESS-165 起不再适用）。前端须在后端地址稳定后启动以刷新 nginx 上游解析。该冻结候选的 example 报表探针为内存数据，不承诺重启持久化；不据此扩展为跨版本升级、生产容量或自动灾备能力。

T-ACCESS-135 已核对冻结源码、JAR/镜像/前端静态文件与部署配置，完成包含 E2E/heavy 的后端全量回归、前端质量门禁及源/恢复栈最终组合冒烟。[候选验收结论](../archive/2026-10-18/tasks/evidence/candidate-deployment/verification.md)只证明实际本机回环预览和同版本恢复范围，不改变上述生产部署与持久化边界，也不代表已经发布。

## 2. Gateway 网关服务

### 2.1 职责边界

- **路由转发**：按配置规则将请求转发到后端服务
- **Token 校验**：解析 Sa-Token 令牌，提取租户和主体信息，清洗外部伪造 Header 后注入标准请求头
- **接口鉴权**：快照模式对接 access-service（T-PERM-001），本地内存匹配判定接口权限，未覆盖场景回退实时鉴权
- **白名单管理**：公开/自服务入口与 OAuth2 族按 [Gateway 设计](services/gateway.md) 的精确配置跳过网关鉴权；是否需要会话或 JWT 仍由下游入口判定。运行时鉴权/查询端点不因位于 auth 路径而豁免；健康检查经独立管理端口提供（T-GW-007）。
- **请求头增强**：向下游注入 X-Tenant-Id、X-User-Id、X-Request-Id 等标准头

### 2.2 模块划分

| #   | 模块             | 说明                                                                                           |
| --- | ---------------- | ---------------------------------------------------------------------------------------------- |
| 1   | 路由配置         | 基于 Nacos 动态路由配置，支持按服务名/路径匹配转发                                             |
| 2   | Token 校验过滤器 | 全局 GatewayFilter，Sa-Token 解析令牌，校验有效性和登录状态                                    |
| 3   | 接口鉴权过滤器   | 快照模式本地四态判定（完整路由匹配→唯一要求→候选分支 OR 评估），条件不可本地评估时回源 access-service 在线准入；快照 L1 ≤15s，回源失败固定 fail-closed |
| 4   | 白名单管理       | 可配置的公开接口列表（Nacos 配置动态刷新），匹配的请求跳过鉴权                                 |
| 5   | 请求头增强       | 注入标准请求头（X-Tenant-Id、X-User-Id、X-Request-Id），清洗外部伪造头                         |
| 6   | 异常处理         | 统一 JSON 错误响应格式，鉴权失败/服务不可用等不同错误码                                        |

### 2.3 鉴权流程（快照模式，与引擎 core-flows 场景六对齐）

```
请求到达 Gateway
    │
    ├─ 匹配白名单？ → 是 → 跳过鉴权，直接转发
    │
    ├─ 解析 Token → 失败 → 返回 401
    │
    ├─ 提取 X-Tenant-Id、主体标识、serviceCode
    │
    ├─ 查本地两层准入快照缓存（路由表 tenantId + serviceCode；候选 tenantId + subjectTypeCode + userId + serviceCode）
    │   ├─ 两层都命中 → 本地四态判定（规范化路径 → 完整路由匹配 → 唯一要求 → 候选分支 OR）
    │   │        ├─ 无条件主授权候选 → 放行（MAY_ENTER，业务侧仍做最终检查）
    │   │        ├─ 条件候选且规则已内联 → 本地评估，通过则放行
    │   │        ├─ 条件不可评估/CONTEXT_DEFERRED → 标记 FALLBACK，回源在线准入
    │   │        └─ 未注册路由 → DENY；命中多条不同要求 → CONFIG_FAULT（503）
    │   └─ 任一层未命中 → 在 5 秒全链路硬截止内并行回源缺失的层
    │              POST /api/access/auth/interface-admission-routes（服务路由表）
    │              POST /api/access/auth/interface-admission-candidates（用户准入候选）（access-service，T-ACCESS-181）
    │
    ├─ FALLBACK：POST /api/access/auth/interface-admission（access-service 在线准入判定）
    │
    └─ 回源失败/超截止/配置故障 → 固定 fail-closed 503；未注册/准入拒绝 → 403
```

> 快照缓存 TTL ≤15s，access-service 写路径在事务提交后经 Redis pub/sub（`perm:invalidate`）主动失效；权限主动撤销优先于不可达兜底，任何不确定性一律拒绝（fail-closed，不可配置）。完整规则见 [`services/gateway.md`](services/gateway.md)。

### 2.4 缓存策略

| 层级 | 存储 | Key 模式 | TTL | 失效方式 |
| ---- | -------- | -------------------------------------- | --- | -------------------- |
| 准入路由表 L1 | Caffeine（统一 CacheService，L1_ONLY，catalog `gw:interface-admission-routes`） | `{tenantId}:gw:interface-admission-routes:{serviceCode}` | ≤15s | Redis pub/sub `perm:invalidate` 主动失效（服务配置/接口映射变更的 `serviceCodes` 广播逐服务清理，并联动清理该服务下全部用户的候选）+ TTL 兜底（T-ACCESS-181；边界推导同候选层） |
| 准入候选 L1 | Caffeine（统一 CacheService，L1_ONLY，catalog `gw:interface-admission-candidates`） | `{tenantId}:gw:interface-admission-candidates:{subjectTypeCode,userId,serviceCode}` | ≤15s | Redis pub/sub `perm:invalidate` 主动失效 + TTL 兜底（T-ACCESS-059；T-ACCESS-060 边界推导收口：最坏陈旧＝事实族 L2≤10s＋构建耗时≤5s（回源截止约束）＋快照有效期 15s＝30s 压线达标，方程入两侧启动校验；条件变更经「授权类型→所需操作→映射服务」超集反查广播） |
| L2 | 无 | — | — | 快照缓存不落 L2；Sa-Token 会话与失效订阅仍使用 Redis |

> 一次授权请求触发的整个快照加载流程共享不超过 5 秒的墙钟硬截止，超时不写缓存并固定 fail-closed。串行授权安全预算 ≤30s = access-service 授权 L2（≤10s）+ 回源全链路截止（≤5s）+ Gateway 快照 L1（≤15s），详见 [`access-service-architecture.md`](access-service-architecture.md) §7.2。

### 2.5 Sa-Token 集成要点

- 使用 `sa-token-reactor-spring-boot4-starter`（WebFlux 版本）
- Token 存储对接 Redis（`sa-token-redis-jackson`）
- Gateway 只做 Token 解析和校验，**不做登录签发**
- 登录、自服务及 OAuth2 入口按 Gateway 精确白名单透传到 access-service；不将 `/api/access/auth/**` 整族放行，运行时查询仍受服务认证约束。

---

## 3. access-service 管理面

> access-service 是模块化单体（详见 [`access-service-architecture.md`](access-service-architecture.md)），本节概述其管理面职责（权限面与引擎子系统见 engine 三册与 access-service-architecture；原「admin 域」称谓已随 T-ACCESS-041 能力包口径退役）；对外接口契约见 [`access-service-api-contract.md`](access-service-api-contract.md)（契约总册）。表结构权威 DDL 为 Flyway 迁移脚本 [V1__init_schema.sql](../../access-service/src/main/resources/db/migration/V1__init_schema.sql)（[`schema/access-service.sql`](schema/access-service.sql) 仅为索引）。

### 3.1 职责边界

- **认证中心**：Sa-Token OAuth2 授权码模式签发（授权码+PKCE / 刷新令牌）
- **用户管理**：完整用户生命周期（CRUD、密码、头像、启停），是用户数据的事实源
- **组织管理**：统一组织模型（部门/岗位/团队同表，按组织类型区分），支持多棵组织树和一人多岗
- **菜单管理**：菜单树维护，前端路由配置
- **角色管理**：角色与授权由权限面直接提供（`/api/access/abstract-role` 等），管理端不重复建设
- **审计**：平台运营操作审计（`platform_audit_log`）；租户侧操作日志已随 T-ACCESS-164 移除
- **系统设置**：系统级配置参数管理

### 3.2 模块划分

| #   | 模块        | 预估接口数 | 数据库表                     | 说明                                                            |
| --- | ----------- | ---------- | ---------------------------- | --------------------------------------------------------------- |
| 1   | 认证 (auth) | ~6         | -（Sa-Token）                | 登录/登出/刷新/OAuth2授权端点；Token 存 Redis                   |
| 2   | 用户管理    | ~8         | sys_user                     | 含密码、手机、邮箱等业务字段；CRUD + 启停 + 重置密码 + 个人中心 |
| 3   | 组织管理    | ~8         | sys_org, sys_user_org        | 统一组织表(type区分)，树形结构；用户-组织多对多关联             |
| 4   | 菜单管理    | ~6         | sys_menu                     | 菜单树CRUD + 权限标识配置                                       |
| 5   | 角色管理    | ~4         | -（权限面表）               | 功能角色列表经 role 能力只读查询（UserRoleQueryAppService，原 application.query）；角色/授权管理直接使用权限面接口，旧 admin 侧代理端点已删除（T-ADMIN-024，无映射 404） |
| 6   | 审计    | ~3         | platform_audit_log           | 平台审计：平台运营写操作的同事务成功审计与失败/PENDING 切面；租户旧审计三表已随 T-ACCESS-164 移除，失败尝试与网关拒绝改本地 WARN 日志 |

**接口总数不在此维护**（2026-08 口径：文档不携带活计数，实际路径/DTO 清单以 `HttpApiPathSnapshotTest` 快照为唯一载体；管理面 sys_* 表以权威 DDL 为准；sys_config/sys_audit_log 曾并入合并表 system_config/operation_log，sys_sync_task 已随 T-ACCESS-005 退役，operation_log 与另两张租户审计表已随 T-ACCESS-164 退役，字典/公告/文件/定时任务四族的表已随 T-ACCESS-165 退役，零消费的 `system_config` 表已随 T-ACCESS-168 退役）

### 3.3 核心模型设计概要

#### 3.3.1 用户模型 (sys_user)

与权限面 `abstract_user` 的关系：

- `sys_user` 是 **管理面事实源**，存完整业务信息（账号、密码哈希、姓名、手机、邮箱、头像等）。
- 用户生命周期由默认组织树承载。创建用户时必须绑定默认组织树中的组织节点；禁用、删除、重置密码等高危账号操作不属于非默认组织树成员管理。
- 用户创建/更新/删除时，由能力写编排层（原 access.application）在**同一 PostgreSQL 事务**内写入/更新权限面本地投影（`abstract_user` + `resource_entity(USER)`），无跨服务同步链路（T-ACCESS-005）。
- 若需要 `USER:{userId}` 实例级管理权限，用户投影同时维护 `resource_entity(resourceTypeCode=USER, resourceCode=sys_user.id)`，使用业务键 `resourceTypeCode=USER + resourceCode=sys_user.id` 定位。
- 投影字段映射：`sys_user.id → external_id`，`sys_user.username → name`，`sys_user.status → enabled`

关键字段（概要）：

| 字段      | 类型         | 说明                                     |
| --------- | ------------ | ---------------------------------------- |
| id        | BIGSERIAL    | 主键                                     |
| tenant_id | BIGINT       | 租户ID                                   |
| username  | VARCHAR(64)  | 登录账号，租户内唯一                     |
| password  | VARCHAR(256) | 密码哈希（BCrypt）                       |
| name      | VARCHAR(128) | 用户姓名                                 |
| phone     | VARCHAR(32)  | 手机号                                   |
| email     | VARCHAR(128) | 邮箱                                     |
| avatar    | VARCHAR(512) | 头像URL                                  |
| gender    | SMALLINT     | 性别                                     |
| status    | SMALLINT     | 状态（0=停用/1=启用）                    |
| 审计字段  | -            | created_by, updated_by, deleted_by, etc. |

#### 3.3.2 组织模型 (sys_org)

核心设计：**部门/岗位/团队同表，org_type 区分，支持多棵独立组织树**

`sys_org_tree_config.is_default=true` 的组织树是租户内身份目录树，不只是 UI 默认展示树。非默认组织树用于业务维度成员关系管理，不能创建、禁用或删除真实用户。

| 字段       | 类型         | 说明                                        |
| ---------- | ------------ | ------------------------------------------- |
| id         | BIGSERIAL    | 主键                                        |
| tenant_id  | BIGINT       | 租户ID                                      |
| parent_id  | BIGINT       | 父节点ID，管理面创建与初始化以0表示根节点（列可空） |
| org_type   | SMALLINT     | 组织类型：1=组织 / 2=岗位（两值强约束）       |
| code       | VARCHAR(64)  | 组织编码                                    |
| name       | VARCHAR(128) | 组织名称                                    |
| level      | INT          | 层级深度                                    |
| sort_order | INT          | 排序                                        |
| leader_id  | BIGINT       | 负责人（关联 sys_user.id）                  |
| status     | SMALLINT     | 状态（0=停用/1=启用）                       |

**用户-组织关联 (sys_user_org)**：多对多，一人可在多个部门/岗位。默认组织树下的关系表达用户身份目录归属；非默认组织树下的关系表达业务组织成员关系。

| 字段       | 类型      | 说明                                 |
| ---------- | --------- | ------------------------------------ |
| id         | BIGSERIAL | 主键                                 |
| tenant_id  | BIGINT    | 租户ID                               |
| user_id    | BIGINT    | 用户ID                               |
| org_id     | BIGINT    | 组织ID                               |
| is_primary | BOOLEAN   | 是否主组织；首期仅表示默认组织树下的主归属 |

#### 3.3.3 菜单模型 (sys_menu)

> **schema 迁移（2026-06-20 审计 S-002=B）**：sys_menu 表结构按 v3.5 §2.1 最终态迁移 — `menu_type` 改 5 值枚举(DIR/MENU/EXTERNAL/IFRAME/HIDDEN)，删除 `BUTTON` 类型与 `visible`/`is_external`/`is_frame`/`is_cache`/`perm_code`/`primary_operation`/`operations`/`default_preset` 字段，新增 `source_service`/`resource_type`/`resource_code` 关联业务资源 link。详见 v3.5 §2.1 + §4.1 菜单可见性派生公式。原 BUTTON 行（按钮权限）不再由 sys_menu 承载，归 v3.5.1+ 评估。

sys_menu 的权威 DDL 见 [V1__init_schema.sql](../../access-service/src/main/resources/db/migration/V1__init_schema.sql)（sys_menu 节）。本节仅列语义要点，不复制 DDL（避免与权威 schema 双源漂移）：

| 字段            | 语义                                    |
| --------------- | --------------------------------------- |
| id              | 主键                                    |
| tenant_id       | 租户ID                                  |
| parent_id       | 父菜单ID，NULL=根                       |
| display_name    | 菜单名称                                |
| path            | 路由路径                                |
| icon            | 图标                                    |
| sort_order      | 排序                                    |
| menu_type       | 类型：DIR/MENU/EXTERNAL/IFRAME/HIDDEN   |
| status          | 状态：ENABLED/DISABLED                  |
| resource_type   | 关联业务资源类型（不参与鉴权决策）      |
| resource_code   | 关联业务资源实例（不参与鉴权决策）      |
| source_service  | 业务服务标识（链路追溯）                |
| delete_flag     | 软删标记                                |
| created_at      | 创建时间                                |
| updated_at      | 更新时间                                |

唯一索引：`uk_sys_menu_tenant_resource (tenant_id, resource_type, resource_code)`、`uk_sys_menu_tenant_path (tenant_id, path)`。

> **已废弃字段**（迁移期物理删除）：`perm_code` / `operations` / `primary_operation` / `default_preset` / `visible` / `is_external` / `is_frame` / `is_cache` / `component`（前端组件路径归前端路由配置，不在 sys_menu） / `extra`（JSONB 扩展，按需迁移） / `service_code`（被 `source_service` 替代）。

### 3.4 与权限面的关系（同事务本地投影）

管理面管理事实（`sys_user`/`sys_org`/`sys_menu`）与权限面权限事实（`abstract_user`/`abstract_role`/`resource_entity`/`user_role`）位于同一进程、同一数据库（`access_db.public`）。其中 `sys_user`/`sys_org` 的跨面写操作由能力写编排层（原 access.application）在同一 PostgreSQL 事务内编排：更新管理事实的同事务写入对应权限投影，任一步失败整体回滚（`sys_menu` 不做资源投影，T-ACCESS-170）。原跨服务 API 同步、消息通知与补偿链路（内部同步子系统）已随 T-ACCESS-005 退役。

- **用户投影（双事实，不可混淆）**：
  - `abstract_user` 用于主体解析，业务键为 `subjectTypeCode=LOCAL_USER + externalId=sys_user.id`（原 ADMIN_USER 更名，T-ACCESS-016）；
  - `resource_entity(USER)` 用于实例级用户管理权限，业务键为 `resourceTypeCode=USER + resourceCode=sys_user.id`。只维护 `abstract_user` 时用户可参与鉴权，但 `USER:{userId}` 的更新/删除/启停等实例级权限无法稳定解析。
- **组织投影（双事实）**：`resource_entity(ORG)`（组织作为可管理资源，支撑 `ORG:{orgId}` 实例级校验与 `auth/query-resources`）+ `abstract_role(ORG/POSITION)`（普通组织→`role_type=ORG`，岗位→`role_type=POSITION`，组织/岗位作为角色容器）。用户关联组织时，能力写编排层同事务写入对应 `user_role`；组织树层级由权限面自动维护，编排层只传当前节点和父节点业务键。
- **菜单**：sys_menu 仅承载 UI 路由元数据 + 关联资源 link（`resource_type`/`resource_code`），不承载权限语义；菜单可见性由 v3.5 §4.1 派生公式（`∃ op`）计算，前端经 `/api/access/auth/user-menu` 单 RPC 获取 `menus[] + permissions[]`，动态注册 Vue Router 路由。
- **投影所有权**：本地投影统一标记 `owner_service_code='access-service'`，只能经 `LocalProjectionDomainService` 写入；权限管理 API 不得直接修改本地投影，外部 sync 不得冒充本地来源（`sourceService=access-service/admin-service` 被拒绝）。

权威细节见 [`access-service-architecture.md`](access-service-architecture.md) §3/§4、[`access-service-api-contract.md`](access-service-api-contract.md) §5、[`default-org-tree-user-lifecycle.md`](default-org-tree-user-lifecycle.md)。

---

## 4. Example 演示服务

### 4.1 职责

作为独立微服务，演示第三方业务系统如何对接 access-service 权限能力实现权限管控，是开发者的**接入参考实现**。不含独立业务前端：角色、授权与类型在管理台配置，example 经 POST API 与脚本操作。

### 4.2 演示模块（三档口径标注，交付事实见 [services/example-service.md](services/example-service.md)）

| 模块               | 说明                                                                                          | 档位       |
| ------------------ | --------------------------------------------------------------------------------------------- | ---------- |
| 服务注册与接口同步 | 接口声明经 `/api/access/service-config/sync-v2`（FULL，每条接口必填业务操作要求）注册 API 资源与映射（管理员经 Gateway 运维期操作；原 resource-entity/sync 通道已随 T-PERM-052 类型级所有权退役） | 当前可用   |
| 接口权限演示       | 单受保护接口 `POST /api/example/demo/hello` 经 Gateway 操作准入 + 业务最终检查 + 身份回显 + 内部身份凭证验签演示 | 当前可用   |
| 菜单/按钮权限演示  | 前端动态菜单与按钮级权限控制                                                                  | 已规划     |
| 报表范围权限演示   | `query-scopes`、`DIRECT ∪ DEPENDENT`、`scopeMode=ALL`                                        | 当前可用   |
| 权限条件演示       | 时间范围/IP 白名单条件评估效果                                                                | 当前可用   |
| 权限查询演示       | `auth/check`、`auth/query-resources`、`auth/query-scopes`                                   | 当前可用   |
| 数据权限演示       | 查询附加数据权限过滤条件（依赖动态数据权限端到端链路） | 当前可用   |
| SDK 注解式封装     | Starter 接口注册/鉴权注解/数据权限拦截器（perm-client 现为 Feign 远程查询 SDK，扫描/注解未实现） | 仅演进方向 |

### 4.3 数据库

example-service 使用独立 example_db/example_app，按 [schema/example-service.sql](schema/example-service.sql) 保存报表/字段、策略、记录与导入、资源发布、任务和有界结果；不读取 IAM 内部表。旧 BI DDL 已被当前演示 schema 替换，初始化及备份范围见[业务库说明](../ops/example-database.md)。内存报表路由族为过渡保留独有接线证据，迁出后删除（见[过渡定位](services/example-service.md#report-probe-transition)）；hello 与内存报表数据都不与持久业务族混用。

### 4.4 SDK / Starter 规划

封装为独立 Maven 模块组（perm-sdk），2 个 Starter + 1 个公共模块：

```
perm-sdk/
├── perm-common/                          # SDK 公共契约 DTO 与模型（AuthCheck*/Query* Req/Resp、ItemsResp/PageResp 等；旧 PermContext/PermCheckReq/PermCheckResp 已删除）
├── perm-client-spring-boot-starter/      # 业务服务引用
└── perm-registration-spring-boot-starter/ # 可选依赖发布
```

| Starter                          | 功能                                                                                                                       |
| -------------------------------- | -------------------------------------------------------------------------------------------------------------------------- |
| perm-common | 共享请求/响应 DTO、操作码、条件求值、失效事件与 SDK 工具；不保留旧 PermContext/PermCheckReq/PermCheckResp |
| perm-client-spring-boot-starter | Feign 查询/同步客户端 + Servlet Gateway 内部身份凭证验签；默认启用，M2M 方法/路径精确清单与 common 同源；不承载管理面方法（[服务认证 §3.6](service-authentication.md#sdk-client-scope)） |
| perm-registration-spring-boot-starter | 可选依赖发布，默认关闭；不承担 Gateway 准入 |

> 数据权限参考实现（@DataPermission 注解、JSqlParser SQL 改写、请求级数据范围缓存——原规划的 perm-data starter）：**演进方向，未提供模块**（2026-06-20 审计 S-011 登记仅空装配类；2026-08-28 移除空模块，将来实现时重新立项）。

### 4.5 核心 API 清单

#### 4.5.1 perm-client-spring-boot-starter

| 组件                           | 说明                                                                                                  |
| ------------------------------ | ----------------------------------------------------------------------------------------------------- |
| `PermissionFeignClient`        | `@FeignClient(name="access-service")`：服务凭证通道客户端，承载运行时查询、资源同步与接口准入方法（api-contract 契约）；不声明管理面方法（T-PERM-122），见 [服务认证 §3.6](service-authentication.md#sdk-client-scope) |
| `FeignCredentialInterceptor` | 对运行时查询与同步的 M2M 精确清单注入 `X-Credential-Id/Secret`；运行时查询与资源 sync/full-sync 另有显式凭证头重载，共享实例按可信租户选取；SDK 不再分发内部共享密钥，服务身份由凭证绑定租户/服务；当前契约见 [服务认证](service-authentication.md) §3 与契约 §24。 |
| `GatewaySignatureFilter` | Servlet 验签过滤器（自动装配注册）：用 Gateway 公钥验证内部身份凭证（Ed25519，签名域含目标服务、HTTP 方法、规范化路径与客户端 IP），凭证缺失、过期、密钥标识未登记或与本次请求不符时直写 `30003` 信封（不经 ResponseBodyAdvice，无 requestId——extension-guide §2.5 对应行）；未配公钥 fail-closed。协议见 [Gateway 服务设计](services/gateway.md#gateway-identity-credential)。T-API-007 自 example 收编（2026-10-06 逐任务评审补录组件行） |

#### 4.5.2 Gateway 与 SDK 的分工

Gateway 自身维护操作准入与条件本地评估，空壳 perm-gateway starter 已删除。perm-client 的 Servlet 自动配置为下游提供 GatewaySignatureFilter，验签后仍须实际对象最终检查；配置与字段见 [接入指南 §2.3](extension-guide.md#23-sdk-接线)、失败形态判别见 [§2.5](extension-guide.md#25-失败形态判别)。注册发布能力由可选 registration starter 提供，不成为资源同步的强制依赖。

---

~~## 5. 服务间事件（RocketMQ Topic 规划）~~

> 已移除。服务间同步改为仅 API 调用，不再使用 RocketMQ 传递用户同步和权限变更通知。

~~| Topic | 生产者 | 消费者 | 消息内容 |~~
~~| ------------------------ | ----------------- | ------------------------------- | ---------------------------- |~~
~~| USER_SYNC | admin-service | permission-center | 用户创建/更新/删除事件 |~~
~~| PERMISSION_CHANGE_NOTIFY | permission-center | admin-service / example-service | 权限变更通知（角色、资源等） |~~

---

## 6. 已确认决策汇总

| #   | 事项              | 决策                                                                 |
| --- | ----------------- | -------------------------------------------------------------------- |
| Q1  | 菜单数据归属      | sys_menu 由 access-service 管理面维护（UI 路由元数据 + 关联资源 link）；菜单不做 resource_entity 投影，访问控制走类型级 MENU:* 门禁（T-ACCESS-170） |
| Q2  | 组织-权限面映射   | 组织以 `resource_entity(ORG)` + `abstract_role(ORG/POSITION)` 双事实投影，由能力写编排层（原 access.application）同事务维护，均使用业务键定位 |
| Q3  | 限流方案 | 网关层通用限流未建设，后续按需集成；登录与图形验证码入口的防爆破限流由 access-service 落地（T-ACCESS-182，[契约 §6](access-service-api-contract.md#contract-section-6)） |
| Q4  | 任务调度          | Spring Scheduler（轻量）；access-service 动态任务设施已随 T-ACCESS-165 移除，example 的演示定时任务属演示业务 |
| Q5  | 前端技术栈        | Vue 3 + Element Plus                                                 |
| Q6  | 前端菜单路由      | 动态路由：登录后拉取用户有权菜单，动态注册 Vue Router 路由           |

---

## 7. 设计约定（与项目规范一致）

- **无数据库外键**：所有关联默认为逻辑 ID（唯一例外：`resource_association` 以 `(tenant_id, id)` 复合外键校验同租户身份，见 [V1__init_schema.sql](../../access-service/src/main/resources/db/migration/V1__init_schema.sql)）
- **多租户**：所有表带 `tenant_id`
- **软删除**：`delete_flag`（0=未删除，删除时填本行id）
- **审计字段**：`created_by`、`updated_by`、`deleted_by`、`created_at`、`updated_at`、`deleted_at`
- **所有接口 POST + JSON Body**
- **通用响应结构**：`{ "code": 200, "message": "success", "data": {} }`
- **分页规范**：与项目规范一致，分页入参使用 `pageNum/pageSize/sort`，分页响应使用 `items/total/pageNum/pageSize/hasNext`
- **限制使用 Lombok**：仅允许精确导入 `@Getter` / `@Setter`，`@Builder` 可用于复杂构造或测试数据装配；禁止 `@Data`、`@Value`、`@EqualsAndHashCode` 等隐式生成过多逻辑的注解；不可变 DTO 优先使用 Java 21 Record
