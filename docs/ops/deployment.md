---
doc_type: ops
title: 生产部署基线
status: adopted
domain: cross-service
last_reviewed: 2026-12-15（T-ACCESS-183：§2 增标准 OAuth2/OIDC 协议面的 RS256 签名密钥与对外地址；§6 新增「标准 OAuth2/OIDC 协议端点」——升级影响、启动前置、密钥生成与轮换、授权记录表清理，认证入口限流的 oauth2-token 场景改为已接入；§7 增协议面日志；§11 密钥轮换补协议面签名密钥，轮换共三次重启）；此前 2026-12-14（T-ACCESS-182：§6 新增认证入口防爆破限流——配置键、默认配额、启动校验与代理拓扑下的 IP 维度说明；§7 增限流拒绝与故障日志）；此前 2026-12-14（T-ACCESS-181：§6 准入快照两层切换——协议 schemaVersion 4 且只认 4、整批切换整批回滚，取代「先网关后 access-service」的过渡顺序；新增升级前存量映射路径模式自查；缓存覆盖键改为两层目录名）；此前 2026-12-13（T-ACCESS-180：§2 与 §11 的用户身份签名密钥改为 Gateway 独占私钥 + 下游多 kid 公钥清单，轮换改为不停入口的四步；§6 网关内部身份凭证协议切换——不支持新旧版本混跑，整批切换、整批回滚）；此前 2026-12-10（T-ACCESS-176：§6 准入快照协议提版至 schemaVersion 3 后的升级与回滚口径、条件时区由 access-service 经快照单源下发给 gateway；§7 本地判定四态计数）；此前 2026-12-10（T-ACCESS-175：§6 条件切 CEL 的升级与回滚顺序、部署级条件时区）；此前 2026-12-08（T-ACCESS-172：§10 墓碑恢复核对项「操作位」改操作 ID）；此前 2026-12-06（T-ACCESS-167：租户门禁与原生会话的 Redis 持久化恢复基线、升级影响与收敛窗口）；此前 2026-12-06（非 IAM 平台杂项移除：文件卷、任务执行器与调度器基线行随功能退役）；此前 2026-12-05（登录留痕不再占连接的容量说明）；此前 2026-10-18
---

# 生产部署基线（Deployment Baseline）

> 仓库内 `docker compose --profile app` 是**本地预览形态**（端口回环绑定、数据库与 Redis 密码必填）。本文档定义生产或预发环境的部署基线；内部安全规范见 `.claude/rules/security-standards.md`。

## 1. 拓扑

```text
客户端 → TLS 终止（LB/nginx） → 前端静态资源（nginx 同源反代 /api） → Gateway(8080)
                                                            ├→ access-service(9100) → PostgreSQL + Redis
                                                            └→ example-service(9300)（按需）
Nacos(8848)：服务注册/配置（三服务共同依赖）
```

- 前端与 API **同源**是既定形态：前端 axios 全相对路径 `/api/**`，由 nginx `location /api/` 反代 Gateway（仓库形态见 `frontend/nginx.conf`）；明文 http 且对外端口与网关观测一致的同源形态下 CORS 应显式禁用（`GATEWAY_CORS_ALLOWED_ORIGINS=` 置空），不是配置跨域白名单。
- **TLS 终结 / 对外非默认端口形态下 CORS 同源短路不成立，不得置空**（T-GW-010 claude 外评 P2，2026-09-23）：浏览器 Origin（如 `https://<域名>`）与网关观测 URI（明文 http；`X-Forwarded-Proto` 按 T-GW-008 清洗、framework 转发策略被启动护栏拒绝，网关无法感知外层 https）scheme/端口不等，携带 Origin 的请求全部走白名单——置空（禁用）会使全部非 GET 请求 403、登录不可用；**必须把对外 Origin（如 `https://<域名>`）列入 `GATEWAY_CORS_ALLOWED_ORIGINS`**。
- 仓库实测过的接入形态（T-GW-010，2026-09-23）：开发 vite 代理（`localhost`/`127.0.0.1` × 8848/8890 四个 Origin 经 Gateway 白名单放行）与 compose 全栈档 nginx 同源反代（`http://127.0.0.1/` 登录链路）；**TLS 终结、外部非默认端口（非 80/443 对外域名）未在仓库环境实测**，生产部署时按本基线自行验证 Origin/转发头行为。
- API 外部路径 = 服务路径（单命名空间 `/api/access/**`、`/api/example/**`，Gateway 无 StripPrefix）——LB/nginx 反代**不得改写路径**。
- 信任边界：业务服务（如 example-service）应**仅 Gateway 可达**（网络隔离是根本保障，身份签名校验是纵深防御）。

同机独立候选部署不能仅指定另一个 Compose project name：仓库编排包含固定容器名与宿主端口（原文件卷已随 T-ACCESS-165 移除）。使用覆盖配置时须检查合并后的全部资源和服务发现地址，避免列表合并保留原端口；数据库、Redis 与 Nacos 均使用新资源。回环非默认端口的正式包实测、脱敏配置及复现命令见 [T-ACCESS-131](../archive/2026-10-18/tasks/evidence/candidate-deployment/verification.md)。此记录仅覆盖实际预览拓扑，不替代前述 TLS 终结和多代理部署验证。

**应用重启/重建顺序**：当前前端 nginx 的 `proxy_pass http://gateway:8080` 在启动时解析容器地址。并行重启应用可能改变 Gateway IP，前端仍访问旧 IP，即使全部容器健康也会返回 502。维护时先暂停前端入口，完成 access-service/Gateway/example-service 重启或重建并确认依赖就绪，再启动或重建前端，使 nginx 重新解析地址。Gateway 容器地址变动后也须刷新前端。最后从真实前端入口请求 `/api/access/auth/captcha` 并验证 HTTP/信封，再正常登录；静态首页和管理端健康不能替代该检查。[T-ACCESS-134](../archive/2026-10-18/tasks/evidence/candidate-deployment/T-ACCESS-134/verification.md)保留失败响应、顺序修正及重验结果；本次未改变 nginx 的解析机制。

## 2. 密钥与敏感配置（强制）

| 密钥 | 作用 | 约束 |
|------|------|------|
| `JWT_SECRET_KEY` | Sa-Token JWT 签名 | ≥32 字符；缺失 access-service 启动失败 |
| `ACCESSMESH_SIGNATURE_ACTIVE_KID` + `ACCESSMESH_SIGNATURE_PRIVATE_KEY` | Gateway 签发内部身份凭证的 Ed25519 密钥标识与私钥 | **仅 Gateway**；缺失或非法时 Gateway 启动失败。私钥不分发给任何下游 |
| `ACCESSMESH_SIGNATURE_PUBLIC_KEYS` | 下游验签的公钥清单（`kid=<公钥>` 逗号分隔） | Gateway 的全部下游（access-service、example-service 及其他身份头校验方）配同一份；须含与 Gateway 当前私钥配对的条目——缺失时 access-service 启动失败、其他下游对携带身份头的请求一律拒绝（信封 30003）；不成对时经 Gateway 的用户请求全部被拒。生成命令见 `.env.example` |
| `ACCESS_OAUTH2_PUBLIC_BASE_URL` | 标准 OAuth2/OIDC 协议面的对外地址：各租户 Issuer = 该地址 + `/oauth2/{tenantCode}` | access-service；形态限定 `http(s)://主机[:端口]`，不带路径、查询串或片段；缺失或不合法时启动失败 |
| `ACCESS_OAUTH2_SIGNING_ACTIVE_KID` + `ACCESS_OAUTH2_SIGNING_KEYS` | access-service 签发访问令牌与 ID 令牌的 RS256 密钥（`kid=<私钥>` 逗号分隔清单，与当前签发用的 kid） | **仅 access-service**，私钥不分发给任何其他服务，资源方经各租户的 `/oauth2/{tenantCode}/jwks` 取公钥；缺失、解析不出或 kid 不在清单内时启动失败。生成与轮换见 §6「标准 OAuth2/OIDC 协议端点」 |
| `PERM_INTERNAL_SECRET` | Gateway→access-service 内部密钥 | 与 access-service 同值 |
| `ACCESS_PLATFORM_ADMIN_PASSWORD` | 平台初始管理员密码 | 仅空账号表创建；重启不覆盖。租户从运营界面开通 |

- 全部经环境变量或 Nacos 加密配置注入，**禁止**写入代码/仓库/明文 compose 文件（模板 `.env.example` 只是占位，`.env` 已被 git 忽略）。
- `DB_PASSWORD`/`REDIS_PASSWORD` 在仅基建与全栈两档均必填且非空，Compose 插值校验缺失即拒绝启动；本机直接启动 Java 服务同样须注入。PG 初始化显式使用 `--auth-host=scram-sha-256`（含容器内 TCP 回环连接），Redis 不再提供公开默认值。旧 PG 数据卷不会因新增 `POSTGRES_PASSWORD` 自动修改账号密码或 `pg_hba.conf`：先备份，在维护窗口设置数据库密码并将 host 规则改为 `scram-sha-256`、重载验证；可重建环境按 §8 新建。不得用改 `.env` 冒充存量认证已收紧。
- `.env` 经 Compose 转为容器环境变量，具备 Docker 管理权限者可通过 `docker inspect` 读取明文；限制 Docker 权限与 `.env` 文件权限，不把 `docker compose config` 原文上传。需要避免环境变量暴露时，以只读 secret 文件挂载，并用 Spring Boot 原生 `configtree:/run/secrets/` 导入属性文件（例如 `spring.datasource.password`、`spring.data.redis.password`）；同时移除对应环境覆盖项。PG 官方镜像支持 `POSTGRES_PASSWORD_FILE`，Redis 可挂载受限 `redis.conf`。仓库默认仍为环境注入，未实现统一 `_FILE` 转换器。
- `NACOS_SERVER_ADDR` 在 Compose 三服务同源消费，默认 `nacos:8848`；外部 Nacos 可直接覆盖。内置 Nacos 的 `/home/nacos/data` 挂持久卷。容器使用 `restart: unless-stopped`，依赖按健康检查放行。

### 服务凭证接入与内部密钥轮换

外部业务查询/同步统一使用服务凭证，SDK 不再注入内部密钥。先启动 access-service 与 Gateway，管理员注册服务并调用 `/api/access/service-credential/create` 签发；把返回的 credentialId/secret 配到业务服务的 `PERM_CREDENTIAL_ID`/`PERM_CREDENTIAL_SECRET`，同时显式设置 `PERM_ALLOW_INSECURE`。example 使用 `example.permission.tenant-credentials` 映射与 `example.permission.allow-insecure`，通过 Nacos 或 Spring Boot 的 `SPRING_APPLICATION_JSON` 注入（Compose 从 `.env` 的 `EXAMPLE_PERMISSION_CONFIG_JSON` 传入）。每个映射项必须对应该租户真实签发的凭证；无映射的请求拒绝，不回落 SDK 固定凭证。配置更新后重启服务生效，本次不引入热刷新或自动轮换机制。

本批确认无仓外旧调用方（2026-10-04），端点/SDK/示例同批切换。部署验收依次确认：有效凭证查询/同步成功、伪造租户头不改变身份、旧共享密钥加自报服务头拒绝、业务服务不再持有内部密钥。随后生成新的平台内部密钥，只更新 Gateway/access-service 等内部消费者并协调重启，再检查用户访问及 Gateway 准入链路、确认旧密钥失效。T-GW-014 起 Gateway 仅向路由目的为 access-service 的请求注入该头——业务服务不再经用户流量收到内部密钥，密钥轮换只需 Gateway/access-service 等内部消费者协调，无需与业务服务联动。不要把签发服务凭证等同于已完成内部密钥轮换；仓库测试不代表真实环境已执行轮换。

## 3. TLS 与安全头（强制）

- 所有对外入口（前端、Gateway）**仅 HTTPS**：TLS 在最外层 LB/nginx 终止；HTTP→HTTPS 重定向；HSTS 开启。
- 自带网页登录使用 HttpOnly Cookie，并同时校核 Origin/Referer 和会话绑定的 CSRF 标记；原生工具登录仍返回 Bearer。TLS 不替代 CSRF 防护。
- gateway 与 access-service 同值配置 `ACCESS_BROWSER_ALLOWED_ORIGINS=https://<对外域名>`（或 `accessmesh.browser-session.allowed-origins`），多个 Origin 用逗号分隔；必须是纯 Origin，不带路径，不允许通配符。TLS 终止层不改变这一公开 Origin，不能由未信任的转发头推断。默认仅含本地回环开发/预览地址，生产不配置实际域名会拒绝网页登录。Cookie 在 HTTPS 下具有 Secure，HTTP 仅允许回环预览并使用独立名称。
- 安全响应头（X-Content-Type-Options、X-Frame-Options、CSP 等）在 TLS 终止层配置；Gateway/服务侧不重复注入。

## 4. X-Forwarded-For 与多层代理（部署前提）

- Gateway 会**清洗**外部传入的 `X-Forwarded-For`/`X-Real-IP`，并以自身观测的 **remoteAddr（直连对端 socket 地址）** 重建 XFF 下发下游（单值可信来源）；IP 条件权限（白名单/黑名单/快照本地重评）同样只消费该直连地址——**不读任何 XFF 头**。
- **多层 LB/CDN 部署的真实 IP 边界**：Gateway 恒观测到代理出口 IP——外层代理即使正确重建 XFF，也会被 Gateway 清洗丢弃，**真实客户端 IP 条件在此形态下不可用**。可行处置（对齐 security-standards §7）：① IP 白/黑名单按代理出口网段粗约配置；② 真实 IP 精细管控上移至最外层 WAF/LB；③ 未来需要网关级真实 IP 时另立 trusted-proxies 机制（现无）。外层伪造 XFF 不构成越权风险（Gateway 无条件清洗）。
- Gateway 管理端口（8081）默认仅绑定回环；Prometheus 抓取需经 `GATEWAY_MANAGEMENT_ADDRESS` 显式放开并配网络访问控制。
- access-service 管理端口（9101）同款形态（T-PERM-094）：默认仅绑定回环，主端口 9100 无任何 `/actuator/**`；远程抓取经 `ACCESS_MANAGEMENT_ADDRESS` 显式放开并配网络访问控制。

## 5. 时间语义

- 全链路 UTC 墙钟：JVM 时区由 common 启动强制 UTC（代码级，无需部署侧 `-Duser.timezone`/`TZ` 约定）；PG 使用 TIMESTAMPTZ；API 返回 ISO-8601 无偏移字符串（语义=UTC）。详见 [归并后目标架构 §16](../design/access-service-architecture.md)。

## 6. 数据与升级

条件切 CEL（T-ACCESS-175）之后，准入快照协议又经 T-ACCESS-176 提版、T-ACCESS-181 拆为两层并提版至 `schemaVersion = 4`。**gateway 与 access-service 不支持新旧版本混跑：整批切换、整批回滚**（T-ACCESS-181 起不留兼容期，取代 T-ACCESS-176 过渡期「先网关后 access-service」的顺序），见下文「准入快照两层切换」。本次 `V1__init_schema.sql` 是重写形态（条件列改写、授权行增列与约束），回滚 access-service 须连同升级前的备份一起恢复：旧版对上已迁移的库会因 checksum 不一致启动 fail-fast（见下文备份与重建条目）。准入快照协议现为**两层快照、`schemaVersion = 4`**（`InterfaceAdmissionRoutesResp` / `InterfaceAdmissionCandidatesResp` 的 `CURRENT_SCHEMA_VERSION`，网关只认 4）：新版 gateway 不再兼容接收拆分前合并快照的版本 1 至 3，旧版 gateway 调用的合并快照端点 `interface-admission-snapshot` 也已删除；任一侧单独升级或单独回滚，需鉴权的请求都会按 `CONFIG_FAULT` 返回 503 fail-closed，不会把带条件的授权当无条件放行。**部署级条件时区单源配置**：`access.condition.timezone`（环境变量 `ACCESS_CONDITION_TIMEZONE`，缺省 UTC，非法时区名启动失败）只在 `access-service` 配置，经准入候选快照顶层 `conditionTimeZone` 单源下发给 gateway 本地求值，消除两侧配置漂移。

浏览器 HttpOnly 切换（T-ACCESS-109）：协调部署 gateway、access-service 和前端，避免新页面访问旧认证入口实现。新版网页清除旧版脚本可读认证存储，租户与平台分别重新登录一次；没有自动会话迁移，也不批量吊销工具的 Bearer 会话。原登录接口保留。尚未加载新版的旧标签页不会仅因发布而在服务器端强制下线，仍受原过期与门禁约束。同一浏览器已建立新 Cookie 后，旧页面的 Bearer 请求会因 T1 混用规则被拒绝，应刷新到新版；这不等于批量吊销旧 Bearer 令牌。

- 唯一权威 DDL 编辑源：Flyway 迁移脚本 `access-service/src/main/resources/db/migration/V1__init_schema.sql`（T-ACCESS-163；`docs/design/schema/access-service.sql` 仅为索引）。access-service 启动时自动迁移并校验 checksum：空库一次建成全部结构；非空但无 `flyway_schema_history` 的库（切换前手工执行 DDL 的旧库）或 checksum 不一致（重写 V1）一律启动 fail-fast，**不要开启 `spring.flyway.baseline-on-migrate` 收编**——可重建环境先按 §8 备份、演练恢复，再按 [重建手册](../design/access-service-rebuild-runbook.md) 单独重建业务库。bootstrap 固定图加行同样可能令旧库 fail-fast。备份用于恢复旧版本，不能把旧全库 dump 灌入新 DDL 当作升级。持有不可丢数据的环境须停在升级前，不自动执行销毁。避免 `docker compose down -v` 连带删除 Redis/Nacos 卷。
- 空库首启顺序：空 PostgreSQL（容器不挂载 initdb 脚本）→ access-service（启动时 Flyway 建表；bootstrap 建首管理员与固定图）→ gateway → 注册服务/签发凭证 → 配置业务服务并启动。
- 数据库账号权限（T-ACCESS-163 起的前置）：建表由应用启动时的 Flyway 执行，access-service 的运行账号不能只有对既有表的 DML 权限——首次启动与后续迁移需要目标 schema（默认 `public`）上的 `CREATE` 权限，`flyway_schema_history` 也建在该 schema。PostgreSQL 16 的 `public` schema 归数据库属主，属主账号天然具备；独立最小权限账号须显式 `GRANT CREATE ON SCHEMA public`。迁移脚本不含 `CREATE EXTENSION`、`CREATE SCHEMA`、`GRANT`，无需超级用户。权限不足时启动报 `permission denied for schema public`，处置见[重建手册](../design/access-service-rebuild-runbook.md)常见问题表。
- access-service 无文件存储：原 ADMIN_FILE 本地盘文件模块、`FILE_STORAGE_PATH` 与命名卷 `accessmesh-files` 已随 T-ACCESS-165 移除，Compose 全栈预览档不再挂载文件卷（[重构方案 §11.3](../design/iam-architecture-refactoring-design.md#s11-3-platform-trim)）。
- Redis 持久化与恢复基线（T-ACCESS-167）：承载租户门禁与 Sa-Token 会话的 Redis 不再绑定进程标识，协议不依赖 `INFO`、RDB 或单主部署，单机、哨兵、Redis Cluster 与托管 Redis 均可运行。但旧快照会把已撤销的会话原样带回——改密或重置密码前签发的令牌连同其凭据代次标记一起恢复，协议层无法识别。因此禁止让实例自动加载旧 RDB/AOF 快照后直接对外服务；故障恢复或切换实例时先阻断流量，清空门禁键 `access:tenant-gate:*` 与会话数据（或整个平台专用逻辑库）再放流量，用户重新登录。门禁记录带短过期时间（`access.tenant.gate.ttl`，默认 20 秒，限定 15～30 秒），缺失时由读路径按数据库事实回填，不需要恢复。仓库 Compose 的本地预览 Redis 仍为默认 RDB 加数据卷，只用于本机开发。

### 标准文件能力（T-ACCESS-116 / T-FE-078，已随 T-ACCESS-165 移除）

> 文件管理能力（`/api/access/file/*` 准入路由、`/system/file` 菜单、`ADMIN_FILE` 分类授权、本地盘文件卷）已整体删除；本节原有的文件卷成套备份、钉名卷一次性迁移、上传验收与下载协议说明随之作废。曾上传过文件的旧环境，其文件卷内容不属于平台数据，重建前由环境负责人自行决定是否留档。
- Gateway 与 access-service 使用现有 `sa-token-redis-jackson` 时，正式运行包必须包含其 optional Java Time 依赖 `jackson-datatype-jsr310`（Jackson 2，版本由统一 BOM 管理）。Boot 4 的 Jackson 3 不能提供这个类。两个服务已显式补齐 runtime 依赖；发布前须启动正式 JAR 验证，不能只凭测试类路径启动成功判断打包完整。不更换现有会话序列化器或迁移 Redis 数据。

### 固定图种子来源切换（T-PERM-106）

新库固定图授权来源为 BOOTSTRAP_SEED。旧库的 MANUAL 种子与运营授权无法可靠追溯区分，不自动补标。防护形态（2026-10-06 bootstrap 校验方案 A 拍板）：①**写路径全形态守卫**——种子行撤/改/挂子权限拒 **20074**、固定图墓碑身份的孪生行撤/改/挂子权限拒 **20075**（不依赖 bootstrap 开关，任意实例生效）；②**启动检查**（随 bootstrap 开关装配）——未标记且无种子墓碑的真旧库维持拒启；「种子墓碑+同键 MANUAL 孪生」并存态 WARN 放行不补回（孪生行已由 20075 置为只读）。真旧库按 §8 备份并验证旧版本可恢复，再按重建手册新建库；这是既定开发期重建路径，不是保数据迁移方案。转授出的普通 MANUAL 行不因来源收紧而锁定。

### OAuth2 凭据代际切换（T-ACCESS-082）

本版授权码、刷新记录及访问 JWT 新增密码代际和链期限，存量缺字段的凭据拒绝，不提供兼容回退。使用维护窗口停止旧 access-service 全部实例，再启动新实例，避免混跑旧签发节点；第三方应用须让用户重新登录授权。种子客户端 refresh TTL 与 DDL 默认值改为 604800 秒，存量客户端配置需通过客户端管理入口核对，本版不自动修改已有客户端行。此处不要求重建 sys_user，也不把用户 updated_at 作为凭据失效依据。

### 租户门禁云原生化与原生会话凭据代次（T-ACCESS-167）

- 迁移脚本新增 `sys_tenant.gate_revision` 与 `sys_user.credential_version`（均非空、默认 1、只接受正数），重写 V1 后存量库 checksum 不一致，按本节首条重建，不提供原地迁移。
- 升级后已有的租户原生会话失效：旧令牌会话缺少凭据代次标记，按会话失效处理（HTTP 401），用户重新登录。旧协议的门禁键（`{tenantId}:access:tenant-gate:state`）与现行键名不同，新协议不读取它们，不影响访问判定，也不需要为此清 Redis；旧键没有过期时间，要清理时用 `SCAN` 匹配 `*:access:tenant-gate:state`（Cluster 逐节点执行）。
- 自助改密保留当前设备的会话，该账号在其它设备上的会话失效；管理员重置密码与强制改密登出该账号全部会话。
- 配置：access-service `access.tenant.gate.ttl`（默认 20 秒，限定 15～30 秒，超限启动失败）；Gateway `gateway.permission.tenant-gate-resolve-timeout`（默认 500ms，上限 5 秒，超时按 503/11113 拒绝）；回源端点固定为 `/internal/tenant-gate/resolve`（不在网关路由表内）。

### 网关内部身份凭证协议切换（T-ACCESS-180）

本版把 Gateway 发给下游的用户身份签名，从「全网共享一把对称密钥的签名 + 时间戳头」换成短时凭证：Gateway 用独占的 Ed25519 私钥签发，下游只持公钥验签，并新增主体类型头 `X-User-Type` 与密钥标识、过期时刻两枚头。**新旧版本不兼容，不支持混跑。**旧版 access-service 必须收到时间戳头，新网关不再发送；新版 access-service 与新版 starter 必须收到 `X-User-Type` 和两枚新头并按 Ed25519 验签，旧网关不发这些头、也仍用旧算法；旧版 starter 按旧算法复算，对新头必然失败。混跑期间经网关的已登录请求全部被拒（access-service 回 HTTP 403，业务服务回信封 30003）。

- 升级与回滚：用维护窗口停止入口流量，把 gateway、access-service 与全部接入 perm-client starter 的业务服务（如 example-service）作为一批切换，全部运行新版后再放流量；回滚同样整批、在同一窗口内完成。§6 开头的升级顺序说明只适用于条件切 CEL（T-ACCESS-175），不得套用到本切换。
- 切换前备好新配置。Gateway：`ACCESSMESH_SIGNATURE_PRIVATE_KEY`（私钥）与 `ACCESSMESH_SIGNATURE_ACTIVE_KID`（标识）。每个下游：`ACCESSMESH_SIGNATURE_PUBLIC_KEYS`（含该标识对应公钥的清单）；接入 starter 的业务服务另配本服务标识 `perm.client.signature.target-service`，取值与 Gateway 路由元数据 `serviceCode` 一致（access-service 已有默认值）。新版 Gateway 缺私钥或标识、新版 access-service 缺公钥清单都启动失败；starter 未配公钥清单时能启动，但携带身份头的请求全部被拒，启动日志有 ERROR。
- 旧版网关签名用的共享密钥，新版不再读取。回滚到旧版时它仍然必需，回滚前确认旧配置还在。
- 本切换不改表结构，不改会话内容，也不需要清理 Redis：凭证由 Gateway 按请求现签、下游只凭公钥验签，用户不需要重新登录。
- 自有业务服务的部署方：SDK starter 须随本批一起升级，不能停留在旧版。

<a id="admission-snapshot-two-layers"></a>
### 准入快照两层切换（T-ACCESS-181）

本版把网关的准入快照从「每个用户一份、内含服务全部路由与本人候选」拆成两层：服务路由表按 `(tenantId, serviceCode)` 共享一份，用户准入候选按 `(tenantId, subjectTypeCode, userId, serviceCode)` 缓存。端点由 `interface-admission-snapshot` 变为 `interface-admission-routes` 与 `interface-admission-candidates`，协议 `schemaVersion = 4`。**新旧版本不兼容，不支持混跑。**旧版网关仍调用已删除的端点，新版网关不认旧版快照；两种错位都让经网关、需要操作准入的请求返回 503 fail-closed（匿名白名单与登录入口不受影响）。

- 升级与回滚：用维护窗口停止入口流量，把 gateway 与 access-service 作为一批切换，全部运行新版后再放流量；回滚同样整批、在同一窗口内完成。经网关访问的业务服务不需要随本批升级，但升级后它们的服务路由表必须能构建成功（见下一条）。
- 升级前自查存量映射的路径模式：准入路由的 `pathPattern` 只接受「规范化精确路径」与「规范化前缀加尾部 `/**`」两种形态。保存入口已拒绝其余写法，但存量里若有空串、`*`、`?`、`{id}`、矩阵参数、重复斜杠、尾斜杠、小写或非保留字符转义的映射，升级后该服务的路由表快照整份构建失败（20071），网关对该服务全部请求 503。切换前在业务库执行[暂停恢复手册 §三](runbook-service-mode-switch.md#runtime-inventory)的查询⑦：启用中的行必须为空，其余行在重新启用前订正（改成精确路径，或前缀加 `/**`）。保存入口对请求里的每一行都校验：这些行只改为停用同样被 20071 拒绝，须在同一次请求里改掉路径，或删除该行。
- 配置：缓存目录的运维覆盖键随目录名变化——原 `accessmesh.cache.catalogs."[gw:interface-admission-snapshot]".*` 作废，改为 `."[gw:interface-admission-routes]".*`（默认 15s / 4096 条）与 `."[gw:interface-admission-candidates]".*`（默认 15s / 50000 条）；Nacos 远端若留着旧键不会报错，只是不再生效。拉取端点的两个路径键为 `gateway.permission.interface-admission-routes-path` 与 `interface-admission-candidates-path`（默认即服务路径，一般无需配置）。
- 本切换不改表结构，不改会话内容，不需要清理 Redis：网关的两层快照只在网关进程内存里，全节点替换会连同旧目录一起丢弃。用户不需要重新登录。

<a id="auth-rate-limit"></a>
### 认证入口防爆破限流（T-ACCESS-182）

本版起租户登录、平台登录与图形验证码入口按滑动窗口限流：超限返回 HTTP 429，限流器无法判定时返回 HTTP 503（不放行）。不涉及表结构、会话或协议切换，不需要清理 Redis，用户不需要重新登录；升级后立即生效。

- 前提：限流状态存在承载会话的同一 Redis。Redis 不可用时这些入口全部返回 503——登录本就依赖 Redis，这里只是不留「限流读不到就放行」的分支。
- 配置（access-service）：登录与令牌场景 `access.auth.rate-limit.<场景>.<ip|subject>.<limit|window>`；图形验证码只有 IP 一个维度，键里没有维度段——`access.auth.rate-limit.captcha.<limit|window>`。`limit` 是窗口内放行次数，`window` 是窗口长度；未覆盖的叶子取默认值，只覆盖一个叶子不会删掉其他维度或场景。被拒请求不计入窗口。

| 场景 | 维度 | 默认 `limit` | 默认 `window` |
|---|---|---|---|
| `captcha`（租户与平台验证码端点共用） | IP（键里不带维度段） | 600 | 60s |
| `tenant-login` | `ip` | 300 | 60s |
| `tenant-login` | `subject`（租户编码 + 用户名） | 20 | 60s |
| `platform-login` | `ip` | 60 | 60s |
| `platform-login` | `subject`（平台账号名） | 20 | 60s |
| `oauth2-token` | `ip` | 300 | 60s |
| `oauth2-token` | `subject`（租户编码 + 客户端标识） | 600 | 60s |

默认值以 `AuthRateLimitProperties` 为准。`oauth2-token` 场景自 T-ACCESS-183 起由标准协议端点 `/oauth2/{tenantCode}/token` 接入（见下文「标准 OAuth2/OIDC 协议端点」）。

- 取值约束：`limit` 取 1～20,000、`window` 取 1 秒～24 小时（窗口上限拦住笔误；配额上限按「每次放行写一个有序集合元素」的成本定，20,000 次的单键约 2.5 MB），须带单位书写（`60s`、`10m`；裸数字按毫秒绑定，`60` 即 60ms，低于下限同样启动失败）；键名必须精确——`access.auth.rate-limit` 下出现未知键（包括 Nacos 远端残留）或取值越界时 access-service 启动失败。
- 提示里的等待秒数：429 响应带 `Retry-After`。同源部署（前端容器 nginx 反代到 Gateway）下浏览器能读到，页面提示带等待秒数（「登录尝试过于频繁，请在 N 秒后重试」）；跨域部署时须在网关 CORS 配置里把该头暴露给浏览器，否则读不到，页面退回不带秒数的「登录尝试过于频繁，请稍后重试」，限流本身不受影响。
- IP 维度按网关观测到的对端地址计数（见 §4）。客户端经同一层代理或出口 NAT 进入时共用一个 IP 配额：按出口规模调大 IP 维度的配额（验证码是 `access.auth.rate-limit.captcha.limit`，其余场景是 `<场景>.ip.limit`），账号维度的配额保持收紧。
- 排查：超限输出 `AUTH_RATE_LIMITED`、限流器无法判定输出 `AUTH_RATE_LIMIT_UNAVAILABLE`（§7）。限流键 `access:auth-rate:*` 随窗口自动过期，不需要清理；要立即解除限流可按该前缀 `SCAN` 删除（Cluster 逐节点执行）。

<a id="oauth2-protocol-endpoints"></a>
### 标准 OAuth2/OIDC 协议端点（T-ACCESS-183）

本版 access-service 新增按租户路径区分的标准 OAuth2/OIDC 协议端点（`/oauth2/{tenantCode}` 下的 `authorize`、`token`、`revoke`、`introspect`、`userinfo`、`jwks` 与 `.well-known/openid-configuration`），访问令牌与 ID 令牌由 RS256 签名。**本版只落协议核心**：经 Gateway 的 `/oauth2/**` 路由、浏览器会话桥接与资源方验签切换由 T-ACCESS-184 承接；既有 `/api/access/auth/oauth2/*` 端点、`JWT_SECRET_KEY` 与存量客户端不变。端点语义见 [API 契约 §6.1](../design/access-service-api-contract.md#contract-section-6-1)。

- 升级影响：迁移脚本重写（新增授权记录表 `oauth2_authorization` 与同意记录表 `oauth2_authorization_consent`），存量库 checksum 不一致，按本节首条备份后重建，不提供原地迁移；两张表里只有本版之后产生的数据。不改会话内容，不需要清理 Redis，用户不需要重新登录。
- 启动前置（缺失或取值不合法时 access-service 启动失败）：
  - `ACCESS_OAUTH2_PUBLIC_BASE_URL`：浏览器与客户端访问网关的对外地址，如 `https://iam.example.com`，形态限定 `http(s)://主机[:端口]`，不带路径、查询串或片段。各租户的 Issuer 是它加 `/oauth2/{tenantCode}`，写进令牌的 `iss` 与发现文档。经 Gateway 转发后 access-service 看到的是内网地址，对外地址不能从请求推导，所以必须配置。
  - `ACCESS_OAUTH2_SIGNING_KEYS`：RS256 私钥清单，`kid=<私钥>`，逗号分隔多把。私钥材料四种形态等价——PKCS#8 DER 的 Base64（单行）、PKCS#1 DER 的 Base64、PEM 文本、`file:<路径>`（指向 PEM 文件，可配合只读挂载）。密钥短于 2048 位、解析不出或清单项格式不对都启动失败；报错只指出第几项与原因，不回显私钥材料。
  - `ACCESS_OAUTH2_SIGNING_ACTIVE_KID`：当前签发用的 `kid`，必须在清单内。清单里全部密钥的公钥都进入各租户的 JWKS，轮换期间新旧密钥签发的令牌都能验签。
  - 可选 `ACCESS_OAUTH2_CONSENT_PAGE`：授权需要用户同意时协议面重定向到的页面，绝对地址或以 `/` 开头的路径；留空用框架内置同意页。
- 生成密钥（第二条命令输出一行 Base64，拼进 `ACCESS_OAUTH2_SIGNING_KEYS`）：

  ```bash
  openssl genpkey -algorithm RSA -pkeyopt rsa_keygen_bits:2048 -out oauth2-signing.pem
  openssl pkcs8 -topk8 -nocrypt -in oauth2-signing.pem -outform DER | base64 | tr -d '\n'; echo
  ```

- 密钥轮换（不停入口，三次重启）：私钥只在启动时读取，改配置后必须重启；多实例须全部实例同一份配置、同一批重启。① 把新密钥以新 `kid` 追加进清单，旧密钥保留，重启——JWKS 同时含新旧公钥；② 把 `ACCESS_OAUTH2_SIGNING_ACTIVE_KID` 改成新 `kid`，重启——此后签发的令牌用新密钥；③ 等旧密钥签发的令牌全部过期（最长为客户端 `accessTokenTtl` 上限 24 小时）后，从清单移除旧密钥，重启。提前移除旧密钥会让它签发、尚未过期的访问令牌与 ID 令牌全部验签失败；刷新令牌不是 JWT，不受影响。
- 私钥只配在 access-service。私钥泄露时按上面的步骤直接撤下泄露的密钥（清单里换成新密钥并切换 kid），该密钥签发、尚未过期的令牌随即全部验签失败；全平台共用一组密钥，泄露影响全部租户。
- 多实例：授权记录与同意记录在 PostgreSQL，撤销黑名单与限流状态在承载会话的同一 Redis，协议面没有本地状态。同一授权记录的兑换、刷新、撤销与同意提交按行串行执行，等锁上限 10 秒，超时按 HTTP 503 + `temporarily_unavailable` 拒绝并输出 `OAUTH2_ROW_LOCK_TIMEOUT`；持续出现说明数据库里有事务长时间占着这些行。
- 授权记录表的清理：每次授权请求落一行（包括等待用户同意而没有完成的请求），清理任务每小时删除创建满一小时、且各凭据都未签发或已过期满一小时的行，启动 10 分钟后首次执行，不需要手工维护；删除行数大于 0 时输出 `OAUTH2_AUTHORIZATION_CLEANED`。备份范围包含这两张表。
- 限流：`/oauth2/{tenantCode}/token` 使用上文认证入口限流的 `oauth2-token` 场景；超限返回 HTTP 429 加 `Retry-After`，限流器无法判定返回 HTTP 503。协议端点不经过统一响应体，响应体是 RFC 6749 错误 JSON。

## 7. 监控与告警

- Gateway 暴露 health/info/prometheus/metrics（管理端口）；告警规则示例见 [gateway 设计 §监控](../design/services/gateway.md)。
- access-service 同样暴露 health/info/prometheus/metrics（管理端口 9101）；引擎查询指标 `access.query.stage`（阶段终态计数，scopeAll/无角色短路率）、`access.query.execution`（执行终态+P50/P95/P99，`BUDGET_EXCEEDED` 单列容量信号——仅保留边界〔上下文/准入快照〕超限，内部计算预算已退役为执行摘要日志〔单条 DEBUG/WARN〕，T-PERM-115）——指标口径见 [engine/implementation §3.11](../design/engine/implementation.md)。
- example-service 健康检查仅在回环管理端口 9301 的 `/actuator/health`，主端口 9300 不暴露 actuator；Compose 不映射管理端口。
- example-service 持久化基础使用独立 example_db/example_app；启动、备份范围与首次初始化见[业务库说明](example-database.md)。旧候选验收不包含这个新增库。
- 三服务日志为 stdout JSON，由容器日志驱动/集中采集负责轮转与保留；仓库不承诺本地日志文件。生产配置轮转容量与保留期，避免 Docker 默认 json-file 无限增长。
- 权限快照链路有 30 秒撤权安全边界（授权 L2 ≤10s + 回源截止 5s + Gateway L1 ≤15s）；缓存失效失败有 `cache.invalidate.failures` 指标兜底观察点。准入判定的本地／回源分布看 Gateway 的 `gateway.perm.local-decision{decision=ALLOW|FALLBACK|DENY|CONFIG_FAULT}`（T-ACCESS-176）：可下发条件已在网关本地求值，`FALLBACK` 占比对应引用主体或资源变量的条件分支与上下文子行；`CONFIG_FAULT` 增长表示路由歧义、未知协议版本或快照时效校验失败。
- 租户门禁收敛窗口：门禁记录带过期时间（`access.tenant.gate.ttl`，默认 20 秒），主从异步复制丢失最近一次停用写入时旧状态最多存活一个过期时间。Gateway 回源超时 `gateway.permission.tenant-gate-resolve-timeout` 默认 500ms，超时或回源失败按 503/11113 拒绝；access-service 的 `Tenant gate repair unavailable` 与 Gateway 的 `Tenant gate resolve failed` WARN 日志是回源与修复失败的排查入口。
- 认证入口限流：access-service 的 `AUTH_RATE_LIMITED`（限流拒绝，HTTP 429；字段 `scene, dimension, identity, retryAfterSeconds`）与 `AUTH_RATE_LIMIT_UNAVAILABLE`（限流器无法判定、请求按 503 拒绝；字段 `scene, cause`）WARN 日志，按来源每实例每分钟至多一条。前者持续出现说明有来源在冲击登录或验证码入口，后者出现说明 Redis 不可用、认证入口整体 503。字段口径见[API 契约 §16.2](../design/access-service-api-contract.md#contract-section-16-2)。
- 标准 OAuth2/OIDC 协议端点（T-ACCESS-183）：access-service 的 `OAUTH2_FAILED`（授权码兑换或刷新被拒）、`OAUTH2_ACCESS_TOKEN_REJECTED`（userinfo 上访问令牌被拒的真实原因，对外统一回 `invalid_token`）、`OAUTH2_TENANT_GATE_UNAVAILABLE`（协议入口查租户或核对租户状态失败，请求按 503 拒绝）、`OAUTH2_STATE_UNAVAILABLE`（协议端点核对状态或读写存储失败，按 HTTP 503 + `temporarily_unavailable` 拒绝）与 `OAUTH2_ROW_LOCK_TIMEOUT`（等授权记录行锁超过 10 秒）WARN 日志；清理任务删除行数大于 0 时输出 `OAUTH2_AUTHORIZATION_CLEANED` INFO 日志。字段口径见 [API 契约 §16.2](../design/access-service-api-contract.md#contract-section-16-2)。

### 拒绝尝试取证（T-ACCESS-164）

租户侧操作日志与登录日志已移除，拒绝尝试改为服务本地 WARN 日志，按日志采集链路检索：access-service 的 `LOGIN_FAILED`（租户登录失败）、`OAUTH2_FAILED`（令牌兑换/刷新失败）、`CONFLICT_DETECTED`（引擎互斥命中）与 Gateway 的 `GATEWAY_DENY`（准入拒绝 403）。`GATEWAY_DENY` 的 requestId 与 403 响应体同值，服务层失败以调用响应中的 requestId 关联日志；字段与口径见[API 契约 §16.2](../design/access-service-api-contract.md#contract-section-16-2)。

这些日志不落库、没有查询或导出界面，留存期限取决于 §7 的日志轮转配置；早于可信身份建立的认证失败 `tenantId` 为 null，未检索到记录不等于从未尝试。bootstrap 本身保持启动日志取证（无登录操作者），恢复操作由运维变更记录承载。

## 8. PostgreSQL 备份与恢复

以下命令为 Linux/Bash 运维示例，在仓库根目录执行。备份包含用户、授权与凭据哈希，目录须仅运维账号可读；离机副本加密保存。数据库备份之外，另行备份 Nacos 配置与密钥（access-service 已无文件存储：原 ADMIN_FILE 持久目录与命名卷 `accessmesh-files` 已随 T-ACCESS-165 移除）。Redis 恢复时清空本平台专用逻辑库，重新登录；不要恢复旧会话、授权缓存和令牌（门禁记录带过期时间，缺失时按数据库事实回填，不需要恢复）。

### 8.1 定时备份

```bash
set -euo pipefail
umask 077
mkdir -p backups
backup_file="backups/access-db-$(date -u +%Y%m%dT%H%M%SZ).dump"
# 容器内临时文件名并入主机侧唯一时间戳+容器 shell PID：定时与人工备份共用固定路径交错时，
# 后写者截断同名文件会使先写者的拷贝得到部分文件且 sha256 与其自身自洽（无法靠校验和识别）
# ——2026-10-06 逐任务评审修正
tmp_dump="/tmp/access-db-$(basename "$backup_file")-$$.dump"
docker compose exec -T postgresql sh -ec "PGPASSWORD=\"\$POSTGRES_PASSWORD\" pg_dump -h 127.0.0.1 -U \"\$POSTGRES_USER\" -d access_db -Fc -f '$tmp_dump'"
docker compose cp "postgresql:$tmp_dump" "$backup_file"
docker compose exec -T postgresql rm "$tmp_dump"
sha256sum "$backup_file" > "$backup_file.sha256"
```

将上述片段保存到运维目录脚本，开头先 `cd /绝对路径/Access-Mesh`；单实例调度示例 `0 2 * * * /bin/bash /运维目录/backup-accessmesh.sh >> /受限目录/backup.log 2>&1`（每天 02:00，按调度主机时区）。失败必须告警；保留期与异地频率按实际 RPO/RTO 配置，不只检查文件存在，定期执行恢复演练。

### 8.2 恢复演练与灾难恢复

先使用独立库 `access_restore`，不能覆盖运行库。停用该库所有应用写入；恢复期间使用与备份匹配的应用版本和密钥。

```bash
sha256sum -c "$backup_file.sha256"
# 容器内临时文件名并入备份文件名+shell PID（与备份段同款唯一化：交错恢复/备份共用固定
# 路径会产出校验和自洽的部分文件——2026-10-06 逐任务评审修正）
tmp_restore="/tmp/access-restore-$(basename "$backup_file")-$$.dump"
docker compose cp "$backup_file" "postgresql:$tmp_restore"
docker compose exec -T postgresql sh -ec 'PGPASSWORD="$POSTGRES_PASSWORD" createdb -h 127.0.0.1 -U "$POSTGRES_USER" access_restore'
docker compose exec -T postgresql sh -ec "PGPASSWORD=\"\$POSTGRES_PASSWORD\" pg_restore -h 127.0.0.1 -U \"\$POSTGRES_USER\" --exit-on-error --single-transaction --no-owner -d access_restore '$tmp_restore'"
docker compose exec -T postgresql sh -ec 'PGPASSWORD="$POSTGRES_PASSWORD" psql -h 127.0.0.1 -U "$POSTGRES_USER" -d access_restore -v ON_ERROR_STOP=1 -c "SELECT count(*) FROM sys_user; SELECT count(*) FROM role_resource_permission WHERE delete_flag=0;"'
docker compose exec -T postgresql rm "$tmp_restore"
```

核对备份时记录的用户/有效授权数量、关键租户与业务行，随后用隔离的 Redis 与旧版本应用连接**恢复库**验证登录、授权允许和拒绝各一条。注意：`application.yml` 的 JDBC URL 库名硬编码 `access_db`（仅 HOST/PORT 为占位符），起验证实例必须显式覆盖库名，否则应用会静默连回运行库、三查通过即产出「备份已验证」假结论（2026-10-06 逐任务评审修正）——验证实例以 `SPRING_DATASOURCE_URL=jdbc:postgresql://postgresql:5432/access_restore` 环境变量覆盖（compose `run`/临时服务定义注入，勿改动运行实例）。灾难恢复时只有环境负责人确认目标后才切换数据源；清空平台专用 Redis DB、启动一台 access-service 验证，再启动其余实例与 Gateway。独立库创建失败（同名存在）须先调查，不自动 DROP。

### 8.3 同版本独立恢复的实测边界

T-ACCESS-134 已使用固定候选应用，在停止全部应用写入后成套备份 PostgreSQL 与文件卷，并恢复到另一套独立 PG/Redis/Nacos/文件卷及网络。恢复端显式配置 `SPRING_DATASOURCE_URL=jdbc:postgresql://postgresql:5432/access_restore`；除配置核对，还用 `pg_stat_activity` 将 JDBC 会话的库名、客户端地址与恢复应用容器对应，防止误连源库。完整命令、备份摘要与耗时见[验收记录](../archive/2026-10-18/tasks/evidence/candidate-deployment/T-ACCESS-134/verification.md)。该演练时点的版本尚含文件能力：本节涉及的文件卷与文件下载步骤自 T-ACCESS-165 起不再适用（文件模块已移除），数据库部分不变。

复用仓库 Compose 创建恢复 PostgreSQL 时，先创建专用空恢复库（仓库 Compose 的 PostgreSQL 不挂载 initdb 脚本，空卷首启只有空库），再用 `pg_restore --exit-on-error --single-transaction --no-owner` 恢复完整 dump；不在已灌 schema 的库上叠加全库恢复，也不自动删除同名库。恢复完成前不得让任何 access-service 实例连入恢复库：应用启动时的 Flyway 会在空库自动建表，随后的全库恢复即因对象已存在而失败。同版本 dump 自带 `flyway_schema_history`，恢复后应用启动照常校验通过。应用启动前比较备份与恢复端全部表数据及序列，文件目录核对哈希；启动后以新登录重验允许、拒绝及文件下载（其中文件目录与文件下载两步自 T-ACCESS-165 起不适用）。数据库备份、匹配镜像版本和密钥配置须一起保管（演练时另含文件卷，自 T-ACCESS-165 起不存在）；Windows 本地备份目录本次使用当前用户/SYSTEM 专用 ACL，未制作离机副本。

恢复 Redis 使用全新专用卷，不复制源会话或授权缓存；旧源会话被拒绝后，再通过正常验证码和密码登录。源 Nacos 没有配置项，本次保留其冷备份但恢复端使用全新注册中心重新注册服务；这不等同于验证非空 Nacos 配置恢复。example-service 的运行期业务报表在内存中，重启不会保留；数据库中的身份、授权、服务登记和文件元数据及持久文件内容属于本次已验证范围。该演练为同版本匹配数据恢复，不证明跨版本升级、生产容量、RPO/RTO 或自动灾备切换。

## 9. 平台与租户管理员恢复

平台账号初始化、恢复、租户开通、门禁故障和备份恢复规则见[租户运营手册](tenant-operations.md)。环境变量只在平台账号表为空时创建初始账号，不能通过修改环境变量重启接管已存在账号。

租户首管理员凭据可由平台运营界面受审计重置，但不恢复状态和角色，已删除则拒绝。客户内部管理员仍按租户内流程管理用户；所有管理员失联或授权墓碑异常需部署方维护窗口核对，不能假定存在固定租户 1。

生成 BCrypt 哈希可使用已有交互工具（明文不放命令参数）。以下 JAR 版本与根 pom 的 `sa-token.version` 一致；先完成当前版本依赖解析，不依赖历史 Maven 缓存：

```bash
java --class-path "$HOME/.m2/repository/cn/dev33/sa-token-core/1.46.0/sa-token-core-1.46.0.jar" tools/ops/PasswordHash.java
```

工具校验与服务写入口同口径（T-PERM-110）：密码须 8–32 位、含字母和数字，且 UTF-8 字节长度不超过 72（约 24 个汉字）——BCrypt 只参与前 72 字节，超限密码尾部差异会被静默忽略，先拒后哈希。

## 10. 授权墓碑恢复

误删固定图授权时，先按 §8 备份、停应用写入，再人工核对 `role_resource_permission` 的租户、角色、资源类型/实例、操作 ID 和墓碑 ID。这只是恢复已存在的同身份授权，不为新版本固定图补行，也不改变其他授权属性。

```sql
\prompt '租户 ID: ' recovery_tenant_id
\prompt '墓碑行 ID: ' recovery_grant_id
BEGIN;
SELECT * FROM role_resource_permission
 WHERE tenant_id=:'recovery_tenant_id'::bigint AND id=:'recovery_grant_id'::bigint
   AND delete_flag=id FOR UPDATE;
UPDATE role_resource_permission
   SET delete_flag=0, deleted_at=NULL, deleted_by=NULL, updated_at=now()
 WHERE tenant_id=:'recovery_tenant_id'::bigint AND id=:'recovery_grant_id'::bigint
   AND delete_flag=id;
-- 必须 UPDATE 1；若相同有效授权已存在，唯一约束报错，ROLLBACK 后人工核对，禁止删新行绕过。
COMMIT;
```

直改库不会广播缓存失效。恢复后按 §9 清理平台专用 Redis、重启全部服务，再检查恢复权限允许、无关权限仍拒绝；SQL 操作及验证结果留运维审计。种子行锁定只限制管理 API，不代替离线灾难恢复。

## 11. 密钥轮换

<a id="service-credential-digest-upgrade"></a>
**服务凭证 SHA-256 切换（T-ACCESS-114）**：当前无正式部署，不保留 BCrypt 验密兼容。旧开发凭证在新版统一拒绝 403/20065，不能通过启用旧记录或修改过期时间恢复；没有自动转换或查询内迁移。字段宽度和表结构未变，仅摘要格式改变。

开发环境先暂停业务接入方调用，将全部 access-service 实例协调切换到新版；使用原有管理员登录及服务凭证管理入口重新签发，更新 SDK 配置和 example-service 的各租户 `example.permission.tenant-credentials`（Compose 为 `EXAMPLE_PERMISSION_CONFIG_JSON`），按现有方式重启消费方。核验新凭证经原查询协议成功、旧凭证 20065，再删除旧凭证记录。不得将数据库摘要填作 secret，也不把旧 BCrypt 串再哈希当作转换；新版凭证不能在旧版服务端验密，不做新旧实例混合运行。无需为本次算法切换清空业务库、Redis 或用户会话；若叠加其他 schema/固定图变更，仍按其独立升级规则执行。

**服务删除与历史凭证（T-ACCESS-111）**：新版删除服务登记会同事务永久软删除其全部旧凭证；服务停用/恢复仍保留凭证。升级不会扫描或自动清理旧版本删除留下的孤立凭证，也不会在同码新建登记时补清。若要重用旧 serviceCode，先在该租户的服务凭证管理页选择“全部服务”（已删除服务不在筛选候选中），按列表里的服务编码核对并删除全部遗留凭证（包含停用/过期项），确认列表无旧凭证后再登记服务、签发和分发新凭证；“停用”可重新启用，不能代替此处的“删除”。不能从页面处理时，部署方在维护窗口按 tenant_id、service_code 核准目标并执行受审计的软删除，禁止跨租户清理。未先清理则旧钥匙可能随同码登记复活，这是明确保留的人工升级前提。

`JWT_SECRET_KEY`（手写 OAuth2 端点的 HS256 密钥）不支持多签名键并行验证，使用维护窗口协调切换，禁止部分实例长期混用新旧值。网关内部身份凭证的密钥与标准协议端点的 RS256 签名密钥都支持多 `kid` 并存，不需要停入口：后者见 §6「标准 OAuth2/OIDC 协议端点」，前者按下表轮换。轮换的前提是 Gateway 与全部下游都已运行在现行凭证协议上；从旧协议版本升级到本版不是轮换，按 §6「网关内部身份凭证协议切换」整批切换，多 `kid` 并存解决不了新旧版本混跑。

| 密钥 | 执行与影响 | 验收 |
|---|---|---|
| `JWT_SECRET_KEY` | 停入口与 access-service；注入新的至少 32 字符随机密钥到全部 access-service，清理平台专用 Redis 后重启。清理会使平台会话、授权码、刷新链同时失效；仅换 JWT 键不能撤销 Redis 中的旧刷新令牌 | 旧 JWT/刷新令牌拒绝，新登录授权成功 |
| `ACCESS_OAUTH2_SIGNING_*`（标准协议端点的 RS256 签名密钥） | 不停入口，三次重启：新密钥以新 `kid` 追加进清单并重启 → 把当前 `kid` 切到新密钥并重启 → 旧密钥签发的令牌全部过期后把它移出清单并重启。私钥只在启动时读取，多实例须全部实例同一份配置、同一步同时重启；提前移除旧密钥的后果见 §6「标准 OAuth2/OIDC 协议端点」 | 新旧 `kid` 签发的令牌都能验签；移出旧密钥后旧密钥签发的访问令牌与 ID 令牌验签失败，刷新令牌不受影响 |
| `ACCESSMESH_SIGNATURE_*`（网关内部身份凭证密钥对） | 轮换私钥：① 生成新密钥对与新 `kid`；② 把新公钥**追加**到全部下游的 `ACCESSMESH_SIGNATURE_PUBLIC_KEYS`（新旧条目并存），逐个重启下游；③ 把 Gateway 的 `ACCESSMESH_SIGNATURE_ACTIVE_KID` / `ACCESSMESH_SIGNATURE_PRIVATE_KEY` 切到新密钥并重启 Gateway；④ 确认流量正常后从下游清单删除旧条目并重启下游——旧私钥签发的凭证随即失效（凭证有效期默认 60 秒，轮换期间用户会话不受影响）。私钥泄露时同样四步立即连续执行、不等「确认流量正常」：旧 `kid` 从下游清单删除并重启下游之后，泄露的私钥签出的凭据才失效，此前仍被接受。要让它更早失效，可把②改成「旧公钥直接换成新公钥」并重启下游，再做③——代价是两步之间经 Gateway 的用户请求全部被拒 | 新密钥签发的请求成功；撤销旧 `kid` 后旧凭证被下游拒绝（信封 30003 / HTTP 403） |
| `PERM_INTERNAL_SECRET` | 仅在内部消费者与 access-service 协调切换，步骤见 §2；不分发给业务服务 | Gateway 查询成功、旧内部密钥拒绝 |
| 服务凭证 secret | 在所属租户签发新凭证，替换各消费方并验证，再停用旧凭证；泄露时先立即停旧再恢复服务 | 新凭证成功、旧凭证拒绝，跨租户和不在白名单端点拒绝 |

`X-Credential-Secret` 是可重放的 bearer secret。泄露者在凭证停用/过期前可重新构造该服务有权调用的查询与同步请求，并非只能无害重放同一份 full-sync。TLS、日志不记请求头、限制网络与 Docker 管理权限是部署前提；`allow-insecure=true` 仅声明接受单信任域内明文风险，不提供防重放能力。

## OAuth2 公开客户端版本升级

本版本 sys_oauth2_client 增加 client_type，client_secret 改为可空并增加类型/密钥 CHECK；固定图也包含本计划新增的 API 与菜单。旧开发库按前文备份规程保留数据后重建，不尝试只补一列绕过固定图校验。机密客户端缺省 CONFIDENTIAL，现有密钥方式保持；新 PUBLIC 客户端不配置 secret，必须使用 S256 PKCE。

回调规则按已确定的兼容口径仅收紧根路径：注册 `/` 不再放行 `/任意路径`，非根路径段前缀仍保留。依赖根路径放行的客户端须登记实际 callback 或非根前缀。本次不改为全 URI 精确匹配。

## 12. 容量与菜单读取基线

登录失败留痕自 T-ACCESS-164 起为本地 WARN 日志（`LOGIN_FAILED`，口径见[登录审计事务边界](../design/access-service-architecture.md#login-audit-transaction-boundary)），不占数据库连接；原 T-ACCESS-117 消除的「登录与其审计同时占用连接」等待环随登录日志表移除不复存在。此变化不替代部署容量规划，不调整现有池大小或宣称高并发请求永不等待。

以下为当前配置/库默认值，不是吞吐量承诺；调大线程数不能替代数据库连接预算。多实例总连接数需要按实例数乘以各池上限计算，并留出运维与数据库自身余量。

OAuth2 链签发时间容忍窗 `access.oauth2.clock-skew-tolerance-seconds`（默认 3 秒、配 0 关闭）：多实例部署仍要求节点 NTP 同步（秒级偏差内），容忍窗只吸收残余漂移（慢时钟节点不拒稍早签发的链），不放宽过期判定（2026-10-06 拍板）。

| 资源 | 当前基线 | 调整入口与关注点 |
|---|---|---|
| access-service HikariCP | 未覆盖 HikariCP 默认最大 10 连接 | `spring.datasource.hikari.maximum-pool-size/minimum-idle/connection-timeout`；结合 PG max_connections、事务时长和等待指标设置。上限须 ≥2：应用启动时 Flyway 同时持有主连接与迁移连接，上限为 1 的实例启动失败（T-ACCESS-163） |
| 共享调度器 | Boot 默认（1 线程） | `spring.task.scheduling.pool.size`；当前仅承载租户门禁修复扫描（`TenantGateRepairScheduler`），原业务作业执行器 `access.task.executor.*` 与租约续租调度器已随 T-ACCESS-165 移除 |

`user-menu` 每次读取租户菜单，再按当前用户权限派生；目前不增加完整用户菜单结果缓存。菜单数量有界、该接口主要在登录/能力刷新时调用，尚无实测瓶颈；整结果缓存还需覆盖菜单编辑、角色变更、条件时间/IP、用户与租户切换的失效面，不能仅把“每次查询”当作引入缓存的依据。引擎事实缓存仍走现有 CacheCatalogEntry。若以后实测菜单目录读取成为热点，先评估租户菜单元数据目录的 L1+L2（提案，不启用），权限派生仍实时，禁止缓存授权结果替代 QueryGate 判定。

## 相关文档

- [快速开始](../quickstart.md) / [rebuild runbook](../design/access-service-rebuild-runbook.md)（开发/验收环境重建）
- [Gateway 设计](../design/services/gateway.md) / [架构设计](../design/architecture.md)


## 租户旧审计移除后的升级说明

租户操作日志、权限变更日志与登录日志三张表及其查询/导出端点、CSV 导出、保留清理任务已随 T-ACCESS-164 移除，契约与留痕口径见[API 契约 §16](../design/access-service-api-contract.md#contract-section-16)。以下部署参数随功能退役，部署配置或 Nacos 中的同名键应删除（保留也不影响启动）：审计导出容量 `access.audit.export.*`、保留策略 `access.audit.retention.*`、判定证据提交池 `access.query-evidence.executor.*`、审计异步执行器 `spring.task.execution.pool.*`（任务执行器 `access.task.executor.*` 其后已随 T-ACCESS-165 退役，见下节）。平台审计 `platform_audit_log` 不受影响，永久保留。

升级须按当前权威 DDL（Flyway 迁移脚本）备份/重建，不提供原地迁移脚本；旧库中的三张审计表及其历史数据不迁移，需要留存的先导出备份。代码与测试的实施不会直接改写既有业务数据；但 access-service 启动会对所连数据库执行或校验 Flyway 迁移——空库自动建表，旧库或 checksum 不一致 fail-fast（见 §6）。

## 非 IAM 平台杂项移除后的升级说明

字典、通知公告、文件管理与定时任务四类能力及其表（`sys_dict_type`、`sys_dict_data`、`sys_notice`、`sys_user_notice`、`sys_file`、`sys_job`、`sys_job_log`、`sys_task_execution`）已随 T-ACCESS-165 移除，契约见[API 契约 §17.3](../design/access-service-api-contract.md#contract-section-17-3)。以下部署参数随功能退役，部署配置、Compose 环境变量或 Nacos 中的同名键应删除（保留也不影响启动）：文件存储 `FILE_STORAGE_PATH` / `file.storage.path`、上传请求上限 `spring.servlet.multipart.*`、任务执行器 `access.task.executor.*`、调度线程 `spring.task.scheduling.pool.size`。Compose 全栈预览档不再声明命名卷 `accessmesh-files`，备份范围相应缩小（见 §8）。

升级须按当前权威 DDL（Flyway 迁移脚本）备份/重建，不提供原地迁移脚本：V1 重写后旧库 checksum 不一致即 fail-fast（见 §6）；旧库中上述表的数据与本地盘文件内容不迁移，需要留存的先导出备份。系统参数配置 `system_config` 保留，仅原文件上传内置配置（`admin.FILE_UPLOAD_MAX_SIZE`、`admin.FILE_ALLOWED_TYPES`）随文件能力不再种子化。
