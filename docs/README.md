# AccessMesh 文档索引

## 外部使用者入口

第一次接触本项目的使用者按此顺序阅读（开发者深入设计见下方权威来源与推荐阅读顺序）：

1. 根 [README](../README.md)——产品定位、特性（三档口径）、架构总览
2. [quickstart.md](quickstart.md)——从 clone 到全栈跑起来、登录、体验接口授权闭环
3. [CHANGELOG](../CHANGELOG.md)——版本变更与已知限制
4. [ops/deployment.md](ops/deployment.md)——生产部署基线（拓扑/密钥/TLS/XFF 前提/数据与升级）
5. [design/extension-guide.md](design/extension-guide.md)——业务服务接入与自定义资源类型扩展

## 目录结构

```
docs/
├── README.md                          # 本文档
├── quickstart.md                      # 快速开始（外部使用者路径）
├── design/                            # 设计文档（权威来源）
│   ├── README.md                      # 设计文档索引
│   ├── project-rules.md               # 项目工程规范
│   ├── architecture.md                # 微服务整体架构
│   ├── access-service-architecture.md # access-service 目标架构与归并约束
│   ├── default-org-tree-user-lifecycle.md # 默认组织树与用户生命周期
│   ├── cross-service/                 # 跨服务设计
│   │   └── README.md
│   ├── access-service-api-contract.md # access-service API 契约总册（两册合一，T-ACCESS-040）
│   ├── engine/                        # 引擎子系统设计（T-ACCESS-040 迁位）
│   │   ├── overview.md                # 概念模型
│   │   ├── core-flows.md              # 核心调用链路
│   │   └── implementation.md          # 实现设计
│   ├── access-service-rebuild-runbook.md  # 空库重建 runbook（含统一主体 ID 后 Redis 清理）
│   ├── services/                      # 服务设计
│   │   ├── gateway.md
│   │   └── example-service.md
│   ├── frontend/                      # 前端页面级设计（随 T-FE 任务产出回写）
│   │   └── README.md
│   └── schema/                        # example 演示库 DDL；access-service.sql 仅作索引（权威 DDL 为 Flyway 迁移脚本）
│       ├── access-service.sql
│       └── example-service.sql
├── plans/                             # 执行计划（编排层，任务清单仅引用 ID）
│   ├── README.md
│   └── <plan>.md
├── pending-problems.md                # 待解决问题清单（暂不足以立任务的问题登记与收敛）
├── ops/                               # 运维手册（外部通道操作规程；契约权威仍在 design/）
│   ├── deployment.md                  # 生产部署基线（T-ACCESS-049）
│   └── runbook-full-sync.md           # 外部业务服务 sync/full-sync 运维手册（T-PERM-021 F1.e）
├── tasks/                             # 任务（原子执行单元，看板为唯一权威清单）
│   └── README.md
└── archive/                           # 归档文档（仅追溯，不作为实现依据）
    ├── 2026-12-04/
    ├── 2026-10-04/
    ├── 2026-10-03/
    ├── 2026-10-01/
    ├── 2026-09-26/
    ├── 2026-09-21/
    ├── 2026-09-20/
    ├── 2026-09-19/
    ├── 2026-09-18/
    ├── 2026-09-17/
    ├── 2026-09-16/
    ├── 2026-09-15/
    ├── 2026-09-14/
    ├── 2026-09-12/
    ├── 2026-09-10/
    ├── 2026-09-07/
    ├── 2026-08-27/
    ├── 2026-08-22/
    ├── 2026-08-15/
    ├── 2026-07-26/
    ├── 2026-07-12/
    ├── 2026-06-28/
    ├── 2026-06-21/
    ├── 2026-06-20/
    ├── 2026-06-18/
    ├── 2026-06-17/
    ├── 2026-06-14/
    ├── 2026-06-05/
    ├── 2026-06-03/
    ├── 2026-05-30/
    ├── 2026-05-24/
    └── 2026-04-28/
```

当前规则与有效例外按[定案入口](design/decision-registry.md)定位；定案历史不默认整读。

## 权威来源

| 主题                 | 权威文档                                                                                                                             |
| -------------------- | ------------------------------------------------------------------------------------------------------------------------------------ |
| 项目工程规范         | [design/project-rules.md](design/project-rules.md)                                                                                   |
| 后端并发与 Redis 事务锁 | [工程规范 §9.4](design/project-rules.md#backend-concurrency)、[公共锁规范](design/redis-transaction-locks.md) |
| 待解决问题清单       | [pending-problems.md](pending-problems.md)（暂不足以立任务的问题登记；可执行即转任务，机制见 design-plan-task-lifecycle skill §2.5） |
| 产品定位与能力叙事口径 | [design/README.md](design/README.md) §产品定位与能力叙事三档口径（开源通用 IAM，2026-08-28 定案）                                 |
| 微服务整体架构       | [design/architecture.md](design/architecture.md)                                                                                     |
| access-service 目标架构 | [design/access-service-architecture.md](design/access-service-architecture.md)（归并拓扑、事务、数据、缓存与安全的权威约束） |
| 空库重建 runbook      | [design/access-service-rebuild-runbook.md](design/access-service-rebuild-runbook.md)（DDL 重建 + 种子 + Redis 清理 + 主体链验证） |
| access-service API 契约总册 | [design/access-service-api-contract.md](design/access-service-api-contract.md)（T-ACCESS-040 两册合一：管理面家族（裸路径族）+ perm 家族同册分列、按能力分章） |
| 引擎子系统概念模型     | [design/engine/overview.md](design/engine/overview.md)                                                                              |
| 引擎子系统核心调用链路 | [design/engine/core-flows.md](design/engine/core-flows.md)                                                                          |
| 引擎子系统实现设计     | [design/engine/implementation.md](design/engine/implementation.md)                                                                  |
| 默认组织树与用户生命周期 | [design/default-org-tree-user-lifecycle.md](design/default-org-tree-user-lifecycle.md)                                                |
| PostgreSQL 表结构    | [V1__init_schema.sql](../access-service/src/main/resources/db/migration/V1__init_schema.sql)（Flyway 迁移脚本，唯一权威 DDL 编辑源）                                                 |

自动授权已按[简化方案](design/dependency-auto-grant.md)交付，资源与依赖独立接入；真实业务 SQL 消费验证已由 [T-PERM-036](archive/2026-10-20/tasks/T-PERM-036.md) 完成。

## 执行计划

[AccessMesh 通用 IAM 架构重构分阶段计划](plans/iam-architecture-refactoring-plan.md)状态 active（2026-12-04 定稿；阶段一 `T-ACCESS-163` ~ `T-ACCESS-168` 与阶段二 `T-ACCESS-169` ~ `T-ACCESS-179` 已完成并验收通过，阶段三 `T-ACCESS-180` ~ `T-ACCESS-188` 已启动，`T-ACCESS-180` 已完成，阶段四至五待拆卡），配套[重构目标方案](design/iam-architecture-refactoring-design.md)（adopted）。

原 2026-12-03 暂停的三份计划（[架构边界修复与维护复杂度收敛](archive/2026-12-04/architecture-boundary-remediation-plan.md)、[example 内存报表路由族证据迁出](archive/2026-12-04/example-report-probe-migration-plan.md)、[个人角色随用户创建的生命周期](archive/2026-12-04/personal-role-lifecycle-plan.md)）已于 2026-12-04 统一归档至[归档批次](archive/2026-12-04/README.md)；28 张已完成卡保持 `done` 历史交付事实，其余暂停卡已取消（其中 `T-PERM-127` 纯锁耗时日志并入 `T-ACCESS-166`，`T-ACCESS-161` 过渡路由族清理并入重构计划阶段三）。

[专属资源归属与通用资源引用](archive/2026-10-22/resource-association-plan.md)已完成并归档，后端、原管理页面及 example 联合验收通过；现行规则见[资源关系设计](design/resource-association.md)，证据见[联合验收](archive/2026-10-22/tasks/evidence/T-ACCESS-150/verification.md)。

[example 持久化权限演示计划](archive/2026-10-20/example-permission-demo-plan.md)已完成归档，覆盖真实 SQL 行列权限、CSV、快照、内部任务和同一用户联合验收；[使用指南](../example-service/examples/permission-demo.md)提供可执行脚本与请求样例。[候选独立部署与首次接入验收](archive/2026-10-18/candidate-deployment-acceptance-plan.md)的冻结版本与历史边界保持。

[登录审计事务边界收敛](archive/2026-10-18/login-audit-transaction-plan.md)已完成归档，Q-067 已收敛。

[顶栏裁剪与标准文件能力补齐](archive/2026-10-18/standard-capability-completion-plan.md)已完成归档，Q-071/Q-078 已收敛；当前待办与暂缓状态见[任务看板](tasks/README.md)。 后续 [T-ACCESS-118](archive/2026-10-18/tasks/T-ACCESS-118.md) 外评核实与修复也已完成归档。

[最近变更核实修复与状态校准](archive/2026-10-18/recent-change-review-remediation.md)已完成归档。当前待办以[任务看板顶部入口](tasks/README.md#当前待办入口)为准；T-PERM-036 已完成；其他暂缓事项保持。

独立任务 [T-ACCESS-114](archive/2026-10-18/tasks/T-ACCESS-114.md) 已完成归档；实时任务状态见[任务看板](tasks/README.md)。

已完成并归档[权限生命周期边界收口](archive/2026-10-17/permission-lifecycle-boundaries-plan.md)，[验收记录](archive/2026-10-17/tasks/evidence/lifecycle-boundaries/verification.md)保留测试与当前边界。

已完成并归档[租户开通与独立平台运营](archive/2026-10-08/tenant-lifecycle-plan.md)。已完成并归档：[问题清单转出](archive/2026-10-04/pending-problems-clearance-plan.md)、[测试证据精简与维护成本优化](archive/2026-10-04/testing-simplification-plan.md)。清单定案后续独立实施亦已[完成归档](archive/2026-10-04/tasks/evidence/checklist-followup/final-audit.md)；实时状态见[任务看板](tasks/README.md)。

| 主题 | 文档 |
|------|------|
| ~~前端会话生命周期与交互一致性修复~~ | （已归档 2026-09-20）T-GW-009 + T-FE-045~056 十三任务全 done（P1 阻断试用五卡 + P2 一致性清理七卡 + Gateway 白名单前置）；归档批次三项待办同日执行通过（全量回归 1726 项 0 失败含 E2E 实跑、T-FE-046 端到端验收六项判据全过、T-GW-009 Nacos 复核无覆盖风险），见 [archive/2026-09-20/](archive/2026-09-20/)；定案见 [历史定案原文](archive/2026-09-26/decision-registry-before.md) 2026-09-19/09-20 各行 |
| ~~Q-009 跨能力 mapper 直读收敛~~ | （已归档 2026-09-15）T-ACCESS-043~046 四批全 done——冻结白名单 19 类 30 边全量收敛至零、断言退役为零容忍绝对禁断（负向自证改测试源集夹具），见 [archive/2026-09-15/](archive/2026-09-15/)；结构契约 [design/access-service-capability-structure.md](design/access-service-capability-structure.md) §8.4（冻结表转历史基线注记，adopted） |
| ~~access-service 能力包融合~~ | （已归档 2026-09-14）T-ACCESS-032~041 十任务全 done（能力包终态 + 平行设施归零 + 概念单点收口 + 契约/规则口径收尾），三通道外评处置后用户确认定稿，见 [archive/2026-09-14/](archive/2026-09-14/)；结构契约 [design/access-service-capability-structure.md](design/access-service-capability-structure.md)（adopted） |
| ~~前端 Phase 2 核心功能补齐 + 后端接口改造~~ | （已归档 2026-09-14）逐页后端 T-PERM-022~034/037/040/041 与前端 T-FE-036/038~040、组织树 T-ADMIN-021 全 done；T-PERM-036 脱出后维持暂缓；自动授权由 T-PERM-071～073 按简化设计承接，见 [archive/2026-09-14/](archive/2026-09-14/) |
| ~~codex 项目级设计体检处置批次~~ | （已归档 2026-09-14）T-PERM-052/053、T-API-002、T-ACCESS-029 全 done；暂缓卡 T-PERM-054 脱出挂任务看板（等方案定案），见 [archive/2026-09-14/](archive/2026-09-14/) |
| ~~access-service 归并计划~~ | （已归档 2026-08-22）T-ACCESS-001~012 全部 done，见 [archive/2026-08-22/](archive/2026-08-22/) |
| ~~access-service 归并后续强化~~ | （已归档 2026-08-27）T-ACCESS-013~015 全 done，CI 准入前置由 T-ACCESS-017 关闭，见 [archive/2026-08-27/](archive/2026-08-27/) |
| ~~产品垂直切片与试点加固~~ | （已归档 2026-08-27）18 项任务全 done（里程碑 A E2E 八步全绿 + 里程碑 B 加固与收口），见 [archive/2026-08-27/](archive/2026-08-27/) |
| ~~项目诊断与完善计划~~ | （已归档 2026-08-27）诊断与四阶段拆分使命完成（Phase 2-4 由独立 plan 承载），完成度口径截至 2026-06；痛点 #3/#4 暂缓决策溯源仍被 T-PERM-035/036 引用，见 [archive/2026-08-27/](archive/2026-08-27/) |
| ~~组织与用户融合页实现计划~~ | （已归档 2026-06-21）P0/P1/P2 三阶段全 100%，见 [archive/2026-06-21/](archive/2026-06-21/)；权威契约以 [design/org-user-permission-contract.md](design/org-user-permission-contract.md) v1.2 + [design/access-service-api-contract.md](design/access-service-api-contract.md)（原 admin 册 v1.0 已并入总册）为准 |
| ~~API 核对清单~~ | （已归档 2026-06-21）16 个 🔧 接口已实现，见 [archive/2026-06-21/](archive/2026-06-21/)；契约权威以 [design/access-service-api-contract.md](design/access-service-api-contract.md)（原 admin 册 v1.0 已并入总册）为准 |

## 推荐阅读顺序

1. 先读 [design/project-rules.md](design/project-rules.md)，确认接口、分层、DTO、异常、数据库等通用约束。
2. 再读 [design/architecture.md](design/architecture.md) 理解当前仓库基线；新增后端与服务归并读取 [design/access-service-architecture.md](design/access-service-architecture.md)，并以其目标约束为准。
3. 开发权限能力前，先读契约总册 [design/access-service-api-contract.md](design/access-service-api-contract.md)，再按顺序读 [design/engine/overview.md](design/engine/overview.md)、[design/engine/core-flows.md](design/engine/core-flows.md)、[design/engine/implementation.md](design/engine/implementation.md)。了解重构历史可读 [archive/2026-05-30/service-layer-review.md](archive/2026-05-30/service-layer-review.md)。
4. 开发具体服务时，读取 [design/services/](design/services/) 下对应服务设计；涉及组织与用户页 admin 接口契约时，读取契约总册对应用户/组织能力章（§7/§8）。
5. 涉及组织与用户、多组织树、用户生命周期和成员关系时，先读 [design/default-org-tree-user-lifecycle.md](design/default-org-tree-user-lifecycle.md)。
6. 原 admin→permission 异步同步设计已被取代；实现归并读取 [design/access-service-architecture.md](design/access-service-architecture.md) §4，历史追溯才读取 [archive/2026-08-15/admin-permission-sync.md](archive/2026-08-15/admin-permission-sync.md)。
7. 跟进仍在推进的任务时，读取 [plans/README.md](plans/README.md)。
8. 涉及表字段、索引、约束时，以 [V1__init_schema.sql](../access-service/src/main/resources/db/migration/V1__init_schema.sql)（Flyway 迁移脚本，唯一权威）为准；[design/schema/access-service.sql](design/schema/access-service.sql) 仅为索引。

## 文档治理规范

### 权威文档与归档文档

| 类型 | 目录 | 用途 |
|------|------|------|
| **权威文档** | `docs/design/` | 当前有效的设计、规范、API 契约，是实现的唯一依据 |
| **执行计划** | `docs/plans/` | 编排层：目标/非目标/准入/归档 + 任务清单引用；不作为契约来源 |
| **任务** | `docs/tasks/` | 原子执行单元；看板为唯一权威任务清单；任务 done 前须回写其 design_refs |
| **运维手册** | `docs/ops/` | 操作规程（runbook）；非权威契约——接口语义以 `docs/design/` 契约为准，手册只做运维视角汇编（T-PERM-021 F1.e 起） |
| **归档文档** | `docs/archive/` | 历史追溯，不作为实现依据；可能包含旧接口、旧字段或已废弃设计 |

如归档内容与权威文档冲突，以本页"权威来源"列出的文档为准。

### 归档时机

| 归档场景 | 示例 |
|----------|------|
| **阶段性任务完成** | Phase 重构完成、模块核对完成，过程文档归档 |
| **设计文档已合并** | 设计过程中的中间文档合并到权威文档后归档 |
| **过渡文档** | 重构前的旧版长文档、讨论清单、分析报告 |
| **执行计划完成或被替代** | `docs/plans/` 中计划完成后归档，并把稳定结论沉淀到 `docs/design/` |

### 删除 vs 归档

| 操作 | 适用场景 | 说明 |
|------|----------|------|
| **归档** | 阶段性完成的过程文档、已合并的设计过程、有历史追溯价值的分析报告 | 保留历史追溯，存入 `archive/YYYY-MM-DD/` |
| **删除** | 不规范命名的临时文件、功能已完全废弃且无历史价值的文件 | 不归档，直接删除 |

### 归档规范

- 归档目录命名：`docs/archive/YYYY-MM-DD/`（归档夹内部按日期目录区分，同日多批次共存）
- 每个归档批次必须包含 `README.md`，说明归档原因和内容定位
- 任务卡归档（2026-09-12 定案）：随计划归档的卡与终态单卡（done/cancelled 且无活跃计划归属）住日期目录下 `tasks/` 子目录；`docs/tasks/` 只留未终态卡与活跃计划附属卡。规范见 `.claude/skills/design-plan-task-lifecycle/SKILL.md` §6.5
- 归档后需更新本页"归档记录"表

## 归档记录

最近完成：[example 持久化权限演示](archive/2026-10-20/example-permission-demo-plan.md)，[最终验收](archive/2026-10-20/tasks/evidence/example-permission-demo/T-ACCESS-142.md)包含联合主线、可执行 JAR 和标准完整回归。

| 归档批次              | 说明                                                                                                   | 入口                                                         |
| --------------------- | ------------------------------------------------------------------------------------------------------ | ------------------------------------------------------------ |
| `archive/2026-12-04/` | 三份暂停既有计划（架构边界修复、example 内存报表路由族迁出、个人角色生命周期）、39 张任务卡及 3 个证据目录统一归档；由通用 IAM 架构重构分阶段计划接续推进。 | [归档入口](archive/2026-12-04/README.md) |
| `archive/2026-10-20/` | example 持久化权限演示计划、任务及验收证据归档。 | [归档入口](archive/2026-10-20/README.md) |
| `archive/2026-10-18/` | 候选部署/接入/恢复验收与完整回归收口，以及当日服务凭证等任务归档。 | [归档入口](archive/2026-10-18/README.md) |
| `archive/2026-10-17/` | 场景审查修复计划完成：任务卡、完整回归及真实 CI 安全验收证据归档；批准风险例外仍由现行安全规范约束。 同日独立任务 T-ACCESS-106（租户保底管理员连续性与成员变更审计）及审计日志生命周期计划完成归档；同日 T-FE-071/072 租户与独立平台跨标签会话同步归档。 | [归档入口](archive/2026-10-17/README.md) |
| `archive/2026-09-26/` | T-ACCESS-064 当前规范归位与定案入口轻量化；原登记两册、压缩前原文及迁移验证冻结，T-ACCESS-063 历史任务随批归档。 | [归档入口](archive/2026-09-26/README.md) |
| `archive/2026-09-21/` | T-PERM-079 单卡归档（done）：自动授权批次风格与可读性清理——七项验收全落地（doSyncOneInternal 参数组 record/状态字面量常量化/服务启用判据单源/SqlBatches 分批样板收敛/var 定调=登记允许/次要项清理/ResourcePublicationHeavyPgIT 拆档+skipHeavyIT 开关），两项用户拍板与 claude 外评处置（P3×2 直修）见 [历史定案原文](archive/2026-09-26/decision-registry-before.md) 2026-09-21 各行。 | [archive/2026-09-21/README.md](archive/2026-09-21/README.md) |
| `archive/2026-09-20/` | 同日包含前端会话一致性归档，以及 IAM 全面评审证据、自动授权历史设计/评估与原定案追溯。frontend-session-consistency-plan 归档：前端会话生命周期与交互一致性修复——T-GW-009 + T-FE-045~056 十三任务全 done（登出真注销/强制改密闭环/删除确认/会话权限热刷新/登录半成功语义/递归 bug/composable 化/拖拽与禁用确认/守卫卫生/token 过期短路/入口文案/menus 派生路由门禁/Gateway 白名单前置），九张独立卡随迁 `tasks/`（其余为纯看板行）；归档批次三项待办同日执行通过——全量回归 `mvn test -T 1C` 1726 项 0 失败（E2E 实跑）+ T-FE-046 端到端验收六项判据全过（真实非管理员用户经 Gateway 阻断→改密→放行，纯空白密码拦截用例一并执行）+ T-GW-009 Nacos 复核（gateway.yml 不存在、无远端覆盖）。定案见 [历史定案原文](archive/2026-09-26/decision-registry-before.md) 2026-09-19/09-20 各行。 | [archive/2026-09-20/README.md](archive/2026-09-20/README.md) |
| `archive/2026-09-19/` | T-PERM-035 单卡归档（cancelled）：自动授权旧口径（resolveAutoGrants/autoGrantForInsert）被定稿设计取代——dependency-auto-grant.md + service-authentication.md 双稿 adopted（用户确认定稿），实现承接 T-PERM-070~073，§11 E4 暂缓随定稿解除。原定案与拆分依据见 [原定案追溯](archive/2026-09-20/auto-grant-prior-decisions.md)，历史取代证据见 [历史定案原文](archive/2026-09-26/decision-registry-before.md) 的简化方案采纳条目。 | [archive/2026-09-19/README.md](archive/2026-09-19/README.md) |
| `archive/2026-09-18/` | 两批次：批次一 T-PERM-069（Q-008 转出，API 类型内部来源收紧——种子声明 SYNC+access-service、管理面资源 CRUD 20055；含同日 claude/grok 外评处置）；批次二 T-ACCESS-051（Q-013 转出，TaskExecutionLeaseConcurrencyTest 两裸 sleep(1200) 改 5s 有界轮询；双轨评审上报三处同族裸 sleep 登记 Q-014）。定案与处置见 [历史定案原文](archive/2026-09-26/decision-registry-before.md) 2026-09-18 行。 | [archive/2026-09-18/README.md](archive/2026-09-18/README.md) |
| `archive/2026-09-17/` | T-PERM-068 单卡归档（Q-007 转出任务）：跨类型父子边收紧——sync/管理面同类型父边门禁 + 父字段缺省同类型回填，10 回归锁旧实现下实证失败；收口全量含 E2E 1716 项 0 失败；收口时序抖动观察登记 Q-013。定案见 [历史定案原文](archive/2026-09-26/decision-registry-before.md) 2026-09-17 两行。 | [archive/2026-09-17/README.md](archive/2026-09-17/README.md) |
| `archive/2026-09-16/` | release-preview-plan 首个发布预览（v0.1.0）归档：T-ACCESS-047~050 四任务全 done（全栈 compose `--profile app` / Q-006 修复 / 发布文档全套 quickstart+deployment+CHANGELOG+LICENSE / 空环境冒烟 22/22 + 开发模式走查 + 本地 tag v0.1.0）+ T-ACCESS-042 终态卡单卡归档，五卡随迁 `tasks/`。定案见 [历史定案原文](archive/2026-09-26/decision-registry-before.md) 2026-09-16 三行；部署入口 [quickstart](quickstart.md) / [ops/deployment.md](ops/deployment.md)。 | [archive/2026-09-16/README.md](archive/2026-09-16/README.md) |
| `archive/2026-09-15/` | Q-009 跨能力 mapper 直读收敛归档：capability-mapper-convergence-plan（T-ACCESS-043~046 四批全 done——冻结白名单 19 类 30 边全量收敛至零、断言退役为零容忍绝对禁断、负向自证改测试源集夹具）+ 四任务卡随迁 `tasks/`。同日 T-ACCESS-042（Q-001 URL 单命名空间）单卡收口暂留 tasks/ 待下批单卡归档。 | [archive/2026-09-15/README.md](archive/2026-09-15/README.md) |
| `archive/2026-09-12/` | 任务/计划归档制落地批次：94 张终态任务卡按所属计划归档日期补迁至各日期目录 `tasks/` 子目录（06-28/07-12/07-26/08-22/08-27/09-07/09-12）；permission-query-unification-plan 物理归档（status 已 archived，四任务全 done）；侧挂归档 `plans/archive/2026-07/`（两取消计划）与 `plans/archive/2026-06/`（v3.0~v3.3 设计史）并入统一归档目录 `archive/2026-07-26/`、`archive/2026-06-18/`。同日追加批次：frontend-phase4-plan（五任务全 done 归档，5 卡随迁）+ permission-grant-record-level-editing-proposal（决策记录，T-FE-040 已实施）+ 无归属终态单卡 T-PERM-062 + design-review-def-followup-plan（D/E/F 工作单三任务全 done，末卡 T-PERM-021 收口含 requestId 单 ID 收敛/审计两列 NOT NULL/ops runbook 建立，3 卡随迁）。 | [archive/2026-09-12/README.md](archive/2026-09-12/README.md) |
| `archive/2026-09-10/` | 权限排查页设计（`design/frontend/permission-query.md`）归档——页面与 permission-view 8 端点随 T-PERM-059 删除重设计（2026-09-10 三项定案见 [历史定案原文](archive/2026-09-26/decision-registry-before.md)），重做新形态另立任务。 | [archive/2026-09-10/README.md](archive/2026-09-10/README.md) |
| `archive/2026-09-07/` | 计划治理收尾归档批次：product-positioning-landing-plan（T-ACCESS-027/028 全 done，2026-08-28 completed）+ frontend-phase3-plan（T-FE-015~022/037 九任务全 done 2026-09-04；归档门禁「统一全页导航/F5/直达 URL 冒烟」2026-09-07 执行通过 21/21，Edge headless）。门禁执行记录见批次 README。 | [archive/2026-09-07/README.md](archive/2026-09-07/README.md) |
| `archive/2026-08-27/` | product-vertical-slice 计划收口归档（T-ACCESS-026）：产品垂直切片与试点加固计划（18 项全 done，里程碑 A+B 达成）+ access-post-merge-plan（T-ACCESS-013~015 全 done，CI 准入前置关闭）+ improvement-plan 项目级路线图归档（诊断与四阶段拆分使命完成，完成度口径截至 2026-06，痛点 #3/#4 暂缓溯源仍有效）。外部 Docker 验证证据与 CI 口径见任务卡 T-ACCESS-026。权威入口：`design/access-service-architecture.md` | [archive/2026-08-27/README.md](archive/2026-08-27/README.md) |
| `archive/2026-08-22/` | access-service 归并收口归档（T-ACCESS-012）：四份旧 DDL、原 admin-service 服务设计（superseded）、归并主计划（T-ACCESS-001~012 全部完成）。权威入口：`design/access-service-architecture.md` + `access-service/src/main/resources/db/migration/V1__init_schema.sql` + `design/access-service-api-contract.md`（契约总册） |
| `archive/2026-08-15/` | 跨服务异步同步设计 `admin-permission-sync.md` 归档——被 access-service 单库强事务目标架构（`design/access-service-architecture.md` §4）取代，仅历史追溯。 |
| `archive/2026-07-26/` | 权限授予页 v1/v2 交互设计四份归档（permission-grant + state-model/interaction/error-flow；页面 2026-07-26 因交互不满意整体删除重做，v3 见 `design/frontend/permission-grant.md`）；2026-09-12 侧挂 `plans/archive/2026-07/` 两取消计划（ux-refactor/v2）与 11 张任务卡并入本目录 `tasks/`。 | [archive/2026-07-26/README.md](archive/2026-07-26/README.md) |
| `archive/2026-07-12/` | 前端 Phase 1 归档：13 页 T-FE 任务（T-FE-001~014）全 done，API 核对清单产出（🔧❌ 登记 T-PERM-022~034 归 Phase 2），组件池确认（派生 T-FE-024 归 Phase 4），设计回写完成（13 份全 adopted）。build/lint/typecheck + mvn test 均通过。 | [archive/2026-07-12/README.md](archive/2026-07-12/README.md) |
| `archive/2026-06-28/` | 工作单 A/B/C 归档：权限缓存失效改造（T-PERM-001~008·017·018）、scopeMode 协议迁移（T-PERM-009~015）、Gateway 失联兜底（T-GW-001~006）均已完成。稳定结论已沉淀至 v3.5-design §7.2 / api-contract scopeMode / gateway.md 失联兜底模式与快照失效标记。 | [archive/2026-06-28/README.md](archive/2026-06-28/README.md) |
| `archive/2026-06-21/` | API 核对清单 + 「组织与用户」融合页实现计划归档：16 个 🔧 接口经代码核实已由 admin-service 实现，与 org-user-page P1=100% 一致；org-user-page P0/P1/P2 三阶段全 100%，联动验收（T-ADMIN-001~019）已完成。权威契约以 `design/org-user-permission-contract.md` v1.2 + `design/access-service-api-contract.md`（原 admin 契约册已并入总册）为准。 | [archive/2026-06-21/README.md](archive/2026-06-21/README.md) |
| `archive/2026-06-20/` | 用户角色代理修复归档（M1-M13+S1-S3 主线 + P1-1/P1-2/P2-1/P2-2 补充批次，均验收 + 设计回写完成）。当时结论沉淀至 admin-api-contract / org-user-permission-contract / api-contract / admin-permission-sync；同步设计现仅供历史追溯。 | [archive/2026-06-20/README.md](archive/2026-06-20/README.md) |
| `archive/2026-06-18/` | v3.0~v3.3 权限中心设计演进历史快照（双轨 AND + sys_menu.operations 元数据化等），已被 v3.5 取代。原侧挂 `plans/archive/2026-06/`，2026-09-12 并入统一归档目录。 | [archive/2026-06-18/README.md](archive/2026-06-18/README.md) |
| `archive/2026-06-17/` | AccessMesh 设计评审记录（2026-06-17）。评审结论已沉淀至 `design/`，工作单 A-C 派生为 P0 计划，D/E/F 暂缓；D1-D10 文档数字勘误待 F-1.a 自动化根治。 | [archive/2026-06-17/README.md](archive/2026-06-17/README.md) |
| `archive/2026-06-14/` | 同步模块重构执行计划归档；当时的稳定设计沉淀到 `design/cross-service/admin-permission-sync.md`，该设计已于 2026-08-10 被 access-service 单库强事务目标架构取代。 | [archive/2026-06-14/README.md](archive/2026-06-14/README.md) |
| `archive/2026-06-05/` | 编码与创作风格分析报告。可操作知识已合并到项目规范（项目规范§17、权限中心规范§19、文档治理规范），报告仅作历史追溯。 | [archive/2026-06-05/README.md](archive/2026-06-05/README.md) |
| `archive/2026-06-03/` | 模块与接口逐轮核对及问题诊断。记录 Round 1 到 Round 7 的现状核对、目标模型、问题诊断表与建议实施顺序。 | [archive/2026-06-03/README.md](archive/2026-06-03/README.md) |
| `archive/2026-05-30/` | 前端集成方案、Service 层重构审查、权限中心重构影响分析等阶段性文档。                                   | [archive/2026-05-30/README.md](archive/2026-05-30/README.md) |
| `archive/2026-05-24/` | PermQueryEngine 设计与重构阶段归档。                                                                   | [archive/2026-05-24/README.md](archive/2026-05-24/README.md) |
| `archive/2026-04-28/` | 文档重整前的旧版长文档和讨论清单。                                                                     | [archive/2026-04-28/README.md](archive/2026-04-28/README.md) |

旧库迁移资产历史追溯：[2026-10-03 支持退出归档](archive/2026-10-03/README.md#retired-migrations)。当前支持范围以所属设计为准，归档脚本不是现役执行入口。

使用者视角修复计划已于 2026-10-06 完成，24 项任务与验收证据见 [归档批次](archive/2026-10-06/README.md)；现行规则已回写本索引指向的契约、架构及部署文档。
