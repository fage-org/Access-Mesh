# AGENTS.md — AccessMesh 项目上下文

## 项目概述

**AccessMesh** 是基于 Spring Cloud 微服务架构的通用访问控制平台，支持 SaaS 多租户模式。

- **当前阶段**：产品定位已定案（开源通用 IAM，2026-08-28）。实时任务状态、阶段进度与待办以 `docs/tasks/README.md` 为准；**不要根据本文件中的历史任务编号推断当前任务状态**。
- **当前分支**：`feat-permission-center`
- **文档入口**：`docs/README.md`

## 技术栈

| 层面      | 技术                                                                            |
| --------- | ------------------------------------------------------------------------------- |
| 语言      | Java 21                                                                         |
| 框架      | Spring Boot 4 + Spring Cloud                                                    |
| ORM       | MyBatis-Flex                                                                    |
| 数据库    | PostgreSQL（多租户，软删除）                                                    |
| 迁移      | Flyway（唯一 DDL 编辑源 `db/migration/V1__init_schema.sql`，应用启动自动迁移并校验 checksum） |
| 注册/配置 | Nacos                                                                           |
| 缓存      | Caffeine (L1) + Redis (L2)                                                      |
| 消息队列  | RocketMQ（预留未启用；缓存失效经 Redis pub/sub 广播，服务间同步为同库事务/API 调用） |
| 认证      | Sa-Token（原生会话）+ OAuth2/OIDC 标准协议面（Spring Authorization Server，`/oauth2/{tenantCode}/**`） |
| JSON      | Jackson（禁止 FastJSON；DTO 优先 Java 21 Record，Lombok 按需精确使用）       |
| 工具库    | Apache Commons / Guava（**禁止 Hutool 整库**，理由与替代见 project-rules §5.2） |
| 日志      | SLF4J + Log4j2                                                                  |
| 前端      | Vue 3 + Element Plus                                                            |

## 服务架构

```text
Gateway (8080) -> access-service (9100)    能力包单体：管理面（用户/组织/菜单/认证/系统配置等）+ 权限面（权限事实 + 鉴权引擎）
                                            （能力包 + sync + engine + projection + bootstrap + infrastructure，
                                            结构契约见 docs/design/access-service-capability-structure.md）
               -> example-service (9300)   对接演示
```

`admin-service` 与 `permission-center` 已归并为 `access-service`（T-ACCESS-001~010），并于 2026-09-13~09-14 完成能力包融合（T-ACCESS-032~041，原两域叙事由「管理面/权限面 + 能力包」口径取代）。整体架构见 `docs/design/architecture.md`，归并后目标架构见 `docs/design/access-service-architecture.md`。

## 权威来源

| 主题               | 权威文档                                   |
| ------------------ | ------------------------------------------ |
| 文档入口与阅读顺序 | `docs/README.md`                           |
| 工程规范           | `docs/design/project-rules.md`             |
| 后端并发与 Redis 事务锁 | [工程规范 §9.4](docs/design/project-rules.md#backend-concurrency)、[公共锁规范](docs/design/redis-transaction-locks.md) |
| 定案导航与治理 | `docs/design/decision-registry.md`（按任务范围定位当前规范与例外；写入、修订、评审及增量切换协议见 `project-rules.md` 文档治理） |
| 整体架构           | `docs/design/architecture.md`              |
| 归并后目标架构     | `docs/design/access-service-architecture.md` |
| access-service API 契约总册 | `docs/design/access-service-api-contract.md`（单命名空间 `/api/access/**`、按能力分章；T-ACCESS-040 两册合一、T-ACCESS-042 URL 统一——外部路径=服务路径，无 Gateway StripPrefix；标准 OAuth2/OIDC 协议端点 `/oauth2/{tenantCode}/**` 见 §6.1.6，T-ACCESS-183） |
| 引擎子系统概念模型 | `docs/design/engine/overview.md` |
| 引擎子系统核心流程 | `docs/design/engine/core-flows.md` |
| 引擎子系统实现设计 | `docs/design/engine/implementation.md` |
| 专属资源归属与通用资源引用 | `docs/design/resource-association.md`（契约登记面=契约总册 §12.6，表结构=schema 唯一权威） |
| 公共服务认证模块（per-service credential，M2M 服务身份） | `docs/design/service-authentication.md`（契约登记面=契约总册 §24） |
| 服务设计           | `docs/design/services/*.md`                  |
| 表结构             | `access-service/src/main/resources/db/migration/V1__init_schema.sql`（Flyway 迁移脚本=唯一权威 DDL 编辑源，应用启动自动迁移；`docs/design/schema/access-service.sql` 仅为索引；旧 admin/perm DDL 已归档 `docs/archive/2026-08-22/schema/`） |

`docs/archive/` 只用于历史追溯，不作为实现依据。

## 核心编码规范（高频硬约束）

完整规范见 `docs/design/project-rules.md`：

- 所有业务 API **POST + JSON Request DTO**：禁 GET/PUT/DELETE、`@RequestParam`（文件上传除外）与 RESTful 路径参数；标准 OAuth2/OIDC 协议端点 `/oauth2/{tenantCode}/**` 是协议例外（仅 `/oauth2/**`：GET + 表单 + RFC 错误 JSON），范围与边界见 project-rules §2.1。
- Controller -> Service -> DomainService -> Mapper，禁止跳层；新逻辑先查 DomainService 可复用方法（§8.4）。
- 循环内禁止单条数据库查询，必须批量（禁 N+1，§8.4.8）。
- 后端并发写入先读[工程规范 §9.4](docs/design/project-rules.md#backend-concurrency)；Redis 事务互斥必须复用 `RedisTransactionLocks` / 既有业务门面，锁序、读取及适用边界见[公共锁规范](docs/design/redis-transaction-locks.md)。
- DTO 优先 Java 21 Record；禁止 `@Data`/`@Value` 等隐式生成过多逻辑的 Lombok 注解。
- 日期统一 `java.time.LocalDateTime`（禁 `java.util.Date`），时间语义全链路 UTC（TypeHandler 显式换算，§7.4）。
- 权限校验必须走 `QueryGate`（T-PERM-089 起判定面唯一门面；check/batchCheck 在适配层调判定执行器 `DecisionExecutor`——引擎=共享内核 `engine.kernel`＋三执行器 `engine.executor`，T-ACCESS-173），禁止绕过引擎直查 `rolePermMapper`；旧 `PermQueryEngine` 与四旧 DTO 已删除（T-PERM-092）、单入口混批执行器 `QueryExecutionEngine` 已删除（T-ACCESS-173），X04 退役锁=架构测试断言主源码不得再现。
- 后端业务键构造/解析唯一入口 `perm-common` 的 `BusinessKeyUtil`（格式 golden 锁），禁止裸拼；sync API 契约键（percent-encoded）仍走 `SyncKeyCodecUtil`。

统一响应体、错误码分段、路径格式、Lombok 细则、同层横向调用边界、实体类约束等以 `project-rules.md` 为准。

## 权限面规范定位

按任务范围阅读[定案入口](docs/design/decision-registry.md)及相关章节；不能以旧任务完成或历史修复记录直接撤回当前问题。

- API 字段/错误码/门禁：契约总册对应能力章；schema 为表结构唯一权威。
- 查询、互斥、继承和范围：`engine/`（R2 统一引擎已收口：观测落地与上线门槛见引擎实现 §3.11；旧 `r2-unified-query-and-admission.md` 已转 superseded 随 2026-10-01 归档，仅历史追溯）。
- 类型所有权、授权根、条件与删除生命周期：契约总册 §12/13/15；内部事实投影：服务架构 §4/12。
- 自动授权推导、完整写入口与锁序：`dependency-auto-grant.md`；旧 AUTO_DEP 不作种子，来源由 explain 推导，不保留单来源字段。
- 组织默认树/成员/岗位：`default-org-tree-user-lifecycle.md`；业务域分类：引擎实现 §2.7 与契约 §14，查询管线不感知业务域。

## 项目级 Skills（自动加载）

项目技能维护于 `.claude/skills/` 与 `.agents/skills/` 双副本（改一份须同步全部）；正文以 skill 文件为唯一权威，此处仅留指针，详细触发条件与规范见各 SKILL.md：

| 技能                          | 定位                                                                                                        |
| ----------------------------- | ----------------------------------------------------------------------------------------------------------- |
| `dual-layer-cache-framework`  | 统一缓存框架规范：涉及 CacheService/缓存目录/L1_ONLY 与 L2_ONLY 存储/TTL/evictAfterCommit 等缓存代码时读 skill（access-service 目录一律 L2_ONLY、gateway L1_ONLY，T-ACCESS-166） |
| `permission-query-pipeline`   | 权限查询引擎规范：涉及 QueryGate/三执行器（DecisionExecutor/ScopeAndResourceExecutor/AdmissionExecutor）/共享内核/权限校验/批量检查/OperationCode 时读 skill；禁止绕过引擎直查 rolePermMapper（旧 PermQueryEngine 与四旧 DTO 已删 T-PERM-092、单入口混批执行器壳已删 T-ACCESS-173，退役锁在架构测试） |
| `accessmesh-patterns`         | 仓库级开发模式速查：分层边界/API 路径/DTO 命名/审计字段/N+1/禁止依赖/提交规范                                  |
| `access-mesh-testing`         | 新增/修改/精简测试：先复用已有证据、选择可信层；删除与跨层替代按需加载精简检查表，硬约束仍以 testing-standards 为准 |
| `dual-track-local-review`     | 任务本地双轨评审与收口 checklist（收口默认动作；不自动串联外部评审）                                           |
| `external-review`             | 外部 AI 评审执行规范：claude/grok/codex 三通道、全程禁止子代理（仅用户显式触发）                              |
| `design-plan-task-lifecycle`  | 设计/计划/任务三层文档生命周期治理；待解决问题清单 `docs/pending-problems.md` 登记与收敛                        |
| `grill`                       | 访谈式计划压力测试（当前仅 .claude 侧；ZCode 用户级另有 grill-me/grilling）                                  |

## 项目级 Rules（按场景先读）

规则文件维护于 `.claude/rules/`（**单副本**，无 .agents 镜像）。Claude Code 侧自动加载；**其余环境（ZCode/Codex 等）不会自动注入——凡命中下表场景，必须先读对应 rule 文件并遵守**（2026-09-06 定案：决策提问协议曾因未挂本表而在非 Claude Code 环境失效）。正文以 rule 文件为唯一权威，此处仅留指针：

| 规则                                 | 定位                                                                                                     |
| ------------------------------------ | -------------------------------------------------------------------------------------------------------- |
| `decision-question-protocol`         | 决策提问协议：任何要求用户决策/表态的提问（AskUserQuestion 选项、评审存疑上报、修法选择、定案讨论）必须举例——场景+数据示例+实际后果（含「现在为什么没出事」）；事实性最小修正直接修并汇报，不过度提问 |
| `permission-coding-standards`      | 权限面编码规范：access-service 权限面（engine 引擎子系统 + role/grant/resource/type/domain/rule/sync 权限事实能力包 + user/org 主体与投影轨 + projection 门面）代码改动必读（分层/QueryGate 判定面门面/命名/事务边界/批量加载/平台审计标注边界/域分类/类型解析） |
| `security-standards`                 | 安全标准：全部后端服务与 API 端点（密钥管理/HTTPS/CSRF/限流/安全头/依赖扫描）                                |
| `testing-standards`                  | 测试标准：全部测试代码（TDD/覆盖率/独立性/mock/命名/边界用例/行为测试/测试数据工厂；§10 项目级轨道归属——容器测试用 ItInfra、跨服务 E2E 只进 e2e 模块、时序用例禁裸 sleep 余量） |
| `frontend-coding-standards`          | 前端编码规范（pure-admin-thin）：pnpm 强制等工程约束                                                        |
| `frontend-layout-patterns`           | 前端布局规范（pure-admin-thin）：动手写 CSS 前先确认实际 DOM 结构，布局模式与陷阱                            |
| `css-design-system`                  | 前端样式 CSS 设计系统：禁魔法数字、CSS 变量化等                                                             |
| `docs-governance`                    | 文档治理加载入口：权威在 `docs/design/project-rules.md` §文档治理，rule 文件不重复正文                        |

## Agent 工作协议

开始修改前：

1. 识别本次任务涉及的模块与场景。
2. 按上方 Rules / Skills 表加载命中的规则。
3. 读取对应设计文档（见权威来源表），而不是扫描全部 docs。
4. 修改前搜索现有实现，优先复用 DomainService。
5. 完成后执行对应测试与本地评审。

## 常用命令（开发阶段预估）

```bash
# 全量构建（含 install，确保 SNAPSHOT 依赖刷新到本地仓库）
mvn clean install -DskipTests

# 仅编译（不刷新本地仓库，依赖方可能拿到旧 SNAPSHOT）
mvn clean compile

# 运行测试
mvn test

# 分级快速测试统一入口（推荐：按 git 变更自动选测 / 极速单测 / 常规容器 / 完整全量）
powershell -File tools/test-fast.ps1 -Mode affected
powershell -File tools/test-fast.ps1 -Mode unit
powershell -File tools/test-fast.ps1 -Mode standard -UseLocalInfra -Forks 3
powershell -File tools/test-fast.ps1 -Mode full -UseLocalInfra

# 全量回归（收口形态，T-ACCESS-031）：模块并行 -T 1C + E2E 轨必跑（默认 e2e.forkCount=3 并行；
# CI 2 核 runner 传 -De2e.forkCount=1）
mvn test -T 1C

# 全量回归（日常形态，T-ACCESS-031）：再跳过 e2e 模块（三条跨服务验收垂直切片）与
# 容器重组用例（T-PERM-079 拆档：超大规模清理用例挂 testcontainers-heavy 标签）
mvn test -T 1C -DskipE2E=true -DskipHeavyIT=true

# 仅单测轨道（跳过 access-service/example-service 容器组与 e2e，日常快速反馈；T-ACCESS-030）
mvn test -T 1C -DskipTestcontainers=true -DskipE2E=true

# 本地启动（需先启动 Nacos + Redis + PostgreSQL）
mvn spring-boot:run -pl <module>

# Docker Compose 启动基础设施（默认档：仅 PG/Redis/Nacos；前置 cp .env.example .env——
# 密钥占位 :? 强制，缺 .env 时 compose 插值直接报错，T-ACCESS-086 密钥基线）
docker compose -f docker-compose.yml up -d nacos redis postgresql

# 全栈预览档（T-ACCESS-047：前端+三服务镜像化；前置 mvn package -DskipTests + cp .env.example .env）
docker compose -f docker-compose.yml --profile app up -d --build
```

> **⚠️ 测试运行纪律（T-ACCESS-030 / T-ACCESS-031）**：
> - 日常反馈优先用 `tools/test-fast.ps1 -Mode affected`（按改动自动定轨，DDL 变更自动强制跑 Flyway/Schema PG 验收）或 `-Mode unit`；常规容器验证用 `-Mode standard`（`-DskipE2E=true -DskipHeavyIT=true`）；**完整全量（含 `heavy` 与 `e2e`）仅在重大改动、跨服务链路修改或 PR/发布前跑**（远端 CI `testcontainers` job 也会在 PR/手动触发时完整兜底）。
> - 本地高速模式：可通过 `tools/test-fast.ps1 -InfraAction up` 启动独立端口（`55432`/`56379`）的测试专用常驻 PG/Redis 容器，并加 `-UseLocalInfra`（底层传 `-Dtest.useLocalInfra=true`）跳过 Testcontainers 的 Docker 探测，消除 Windows 并发 fork 偶发 Docker 探测抖动导致的静默 Skipped，可安全将 `-Forks` 提到 `3..4`。默认关闭，不影响标准 `mvn test` 与 CI。
> - `access-service` 标准无 Mock 容器测试已提供 `SharedPgItBase` 共享上下文通道（同 fork 复用 1 个 Spring 上下文，类间由 `SharedPgItResetListener` 执行 `TRUNCATE ... RESTART IDENTITY CASCADE` + `initialize_tenant_baseline(1)` + Redis `FLUSHDB` 恢复初态）；需 `@MockitoBean`/`@MockitoSpyBean` 或特殊配置的类继续保持独立 `ItInfra.register(...)`。
> - 全量分两形态（T-ACCESS-031）：日常 `-T 1C -DskipE2E=true -DskipHeavyIT=true`（跳过 e2e 模块与容器 heavy 组），收口 `-T 1C`（E2E 与 heavy 必跑；本地默认 `e2e.forkCount=3` 并行、CI 传 `-De2e.forkCount=1`）——E2E 是产品验收资产（T-ACCESS-021 垂直切片），heavy 是超大规模参数上限验证（T-PERM-079 拆档），**收口不得带 -DskipE2E / -DskipHeavyIT**；ci.yml 单测 job 现行两开关（skipTestcontainers/skipE2E）不变。
> - e2e 模块（reactor 末位）依赖三服务 artifact，**必须随 reactor 构建**（根构建或 `-pl e2e -am`）——单独 `-pl e2e` 会从本地仓库解析三服务的 repackaged boot jar，类路径为 BOOT-INF 布局必失败。
> - 全量回归前先停本机 9100 dev 服务（`DualInstanceContainerTest` 占真实端口，冲突即假失败）；mvn 运行期间**禁止改动源码**（并发编译快照污染会制造大面积假失败）。
> - 全量输出**整文件落盘**再解析（管道 `grep | tail` 会截断聚合统计）；失败先**隔离复跑**定性（按测试规范核实；历史抖动不豁免新回归），再决定是否重跑全量。
> - 容器组基建已单例化（`ItInfra`：**每 fork JVM 一份**单例 PG/Redis + 按类建库 + 按类 Redis 逻辑库索引 + fork 级 2 进程并行——sa-token 的 SaManager 是 JVM 级静态单例，同 JVM 线程级类并发下邻类上下文关闭会把静态 dao 指向已 shutdown 的 Redisson，故并行必须走进程隔离；本机开 `~/.testcontainers.properties` 的 `testcontainers.reuse.enable=true` 后各 fork 按配置哈希复用同一对容器，无该文件的环境（如 CI）每 fork 各起一对）；类库/索引由会话首启自动清理，无需手工维护。
> - `-T 1C` 模块并行下负载抬升曾击穿两个固定 sleep 余量的时序用例（TaskLease 同实例接管、Gateway 失效代际竞态），均已改确定性机制（轮询至可抢占 / CompletableFuture 提交闸门）；新增并发/时序用例**禁用裸 sleep 余量**表达时序。

> **⚠️ SNAPSHOT 依赖陷阱**：本项目使用多模块 SNAPSHOT 依赖（如 `perm-common` → `perm-client-spring-boot-starter`；接口级鉴权由 Gateway 承担；example-service 自 T-ACCESS-061〔2026-09-28 拍板〕消费 perm-client SDK starter 承载 §8.6 业务最终检查调用〔服务凭证通道，共享示例按可信租户选择独立凭证〕，e2e 里 access/gateway 子进程须 `--perm.client.enabled=false` 防测试类路径传染，example-service 子进程须 `--spring.flyway.enabled=false`（e2e 为建 access 库引入的 Flyway 同理会经共享类路径传染，T-ACCESS-163）；可选 registration starter 只发布依赖，默认关闭）。
> `mvn compile` 不会将上游模块 install 到本地仓库，依赖方编译时可能拿到**上次 install 的旧版本**。
> 全量构建的统一入口（含上游刷新与验证步骤）见 [工程验证基线](docs/ops/engineering-baseline.md)（`tools/build.ps1`）。
> 当上游模块（`perm-sdk/*`、`common`）有 API 变更时，**必须**执行 `mvn install -pl <上游模块> -DskipTests` 或全量 `mvn clean install -DskipTests` 后再编译下游模块。

## 文档治理

文档分层职责 / 写入口清单 / 关键词扫描 / 测试适用性覆盖见 `docs/design/project-rules.md` §文档治理（仓库级权威）。phase plan/README 任务行只保留标题/状态/直接依赖/链接，详细范围写进任务卡。
