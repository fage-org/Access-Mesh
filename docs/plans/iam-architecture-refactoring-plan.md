---
doc_type: plan
title: AccessMesh 通用 IAM 架构重构分阶段计划
status: active
domain: cross-service
design_refs:
  - docs/design/iam-architecture-refactoring-design.md
tasks:
  - T-ACCESS-163
  - T-ACCESS-164
  - T-ACCESS-165
  - T-ACCESS-166
  - T-ACCESS-167
  - T-ACCESS-168
  - T-ACCESS-169
  - T-ACCESS-170
  - T-ACCESS-171
  - T-ACCESS-172
  - T-ACCESS-173
  - T-ACCESS-174
  - T-ACCESS-175
  - T-ACCESS-176
  - T-ACCESS-177
  - T-ACCESS-178
  - T-ACCESS-179
  - T-ACCESS-180
  - T-ACCESS-181
  - T-ACCESS-182
  - T-ACCESS-183
  - T-ACCESS-184
  - T-ACCESS-185
  - T-ACCESS-188
  - T-ACCESS-186
  - T-ACCESS-187
acceptance: "阶段一至阶段五（含子里程碑）按序完成设计落地、存留非设计缺陷复核修复、新一代租户审计与权限排障体系落地、全量回归（含容器与 E2E）通过、受影响权威设计回写且索引一致后归档。"
last_updated: 2026-12-15
---

# AccessMesh 通用 IAM 架构重构分阶段计划

## 目标

按[通用 IAM 架构重构方案](../design/iam-architecture-refactoring-design.md)分五个阶段（含可独立回归的子里程碑）推进 AccessMesh 架构瘦身、数据模型规范化、三执行器引擎与 OAuth2/OIDC 协议标准化、网关/SDK 升级、前端减负及收口清扫，达成「开源通用 IAM」架构基线。

## 非目标

- 本计划已完成阶段一（`T-ACCESS-163` ~ `T-ACCESS-168`）与阶段二（`T-ACCESS-169` ~ `T-ACCESS-179`），已拆出阶段三（`T-ACCESS-180` ~ `T-ACCESS-188`）；阶段四至阶段五任务卡按阶段推进时拆出并回填至 `tasks:[]`。
- 不建设多租户时区体系，不拆分新微服务，不引入外部消息队列，全库不使用物理外键。
- 不承担历史生产库在线迁移兼容（项目尚未上线；首个正式版本发布前允许重写 Flyway `V1`，暂不建设老租户增量升级版本链）。
- 不预先建设轻量同步协议、L2 缓存抖动/single-flight、新租约表或无审计承载期的 `AUDIT_ONLY` 空扩展点。
- 不在本计划正文中展开任务卡细节与逐条缺陷清单；具体原子任务 ID 与明细范围在方案定稿后按阶段从[任务看板](../tasks/README.md)分配并回填至 `tasks:[]`。

## 准入条件

1. [重构目标方案](../design/iam-architecture-refactoring-design.md)已获用户确认定稿（`adopted`，2026-12-04）。
2. 启动阶段一编码前，明确处置 2026-12-03 暂停的三份既有计划与未完成卡（见「既有暂停计划处置」）。
3. 每个阶段或子里程碑启动前，按[定案入口](../design/decision-registry.md)与[工程规范](../design/project-rules.md)核对受影响权威文档与架构测试，拆出该阶段原子任务卡并建立 `depends_on` 依赖链。

## 阶段编排与准出标准

各阶段技术契约与取代声明以[重构目标方案](../design/iam-architecture-refactoring-design.md)对应小节为准，本节仅定义执行顺序、依赖关系、可回归里程碑与准出条件。

### 阶段一：减负与基础设施打底
- **设计锚点**：[§11.1 租户审计移除与平台审计保留](../design/iam-architecture-refactoring-design.md#s11-1-audit-boundary)、[§11.2 缓存瘦身与锁超时](../design/iam-architecture-refactoring-design.md#s11-2-cache-lock)、[§11.3 非 IAM 平台杂项剥离](../design/iam-architecture-refactoring-design.md#s11-3-platform-trim)、[§8.3 Flyway 基线](../design/iam-architecture-refactoring-design.md#s8-3-flyway-template)、[§8.4 租户门禁云原生化](../design/iam-architecture-refactoring-design.md#s8-4-tenant-gate)
- **编排范围**：
  - 清理租户侧三张旧审计表及全部租户写侧调用点、CSV 导出、清理任务与旧租户审计前端页，**保留 `platform_audit_log` 与平台失败/PENDING 专用切面**；
  - 移除 `dict`/`notice`/`file`/`job`/`TaskLease`，同步清理 `AccessBootstrapInitializer`/`BootstrapGraphDefinition` 固定图类型与种子、Gateway 白名单、`SecurityWebMvcConfig` 排除路径、前端独立文件管理页及对应测试/E2E；
  - 删除 `CombinedL1L2Store` 与 RTopic 广播器；落地 `RedisTransactionLocks.lock` 有界等待、`LockBusyException` 统一映射及主体锁/树锁等待与持锁耗时观测日志（承接原已取消 `T-PERM-127` 纯日志需求）；
  - 落地租户门禁云原生化（`gate_revision` + 严格 `>` Lua + PG 核对刷新 + Gateway 受控内部回源 + 原生会话 `credential_version`）；
  - 建立 Flyway 唯一 DDL 编辑源 `V1__init_schema.sql`，将 `ItInfra` 与 `AccessServiceSchemaPostgresTest` 切换至 Flyway（首个正式版前允许随阶段二重写 `V1`）。
- **直接依赖**：无（首阶段）。
- **阶段准出**：清理模块零残留且无对已删表/路由的引用；Flyway 空库启动、容器基建 `ItInfra`、平台成功/失败审计与无 `INFO` 租户门禁验证全通过。

### 阶段二：核心数据模型、领域层与查询引擎垂直重塑

拆分为三个**前后端与网关端到端可独立构建并回归**的子里程碑：

#### 里程碑 2A：类型/域结构化、去物理外键、组织投影减法、统一删除与授权乐观锁
- **设计锚点**：[§2.2 类型列结构化](../design/iam-architecture-refactoring-design.md#s2-2-type-columns)、[§2.3 业务域简化](../design/iam-architecture-refactoring-design.md#s2-3-biz-domain)、[§4 主体/组织/角色与锁序](../design/iam-architecture-refactoring-design.md#module-3-subject-org-role)、[§5.1 统一资源删除](../design/iam-architecture-refactoring-design.md#module-4-resource)、[§5.2 去物理外键与类型关系表](../design/iam-architecture-refactoring-design.md#s5-2-type-relation)、[§6 独立版本表与管线拆解](../design/iam-architecture-refactoring-design.md#s6-1-grant-version)
- **编排说明**：后端数据模型与服务改造同批联动前端类型设置页、业务域页、资源关联工具、角色授权版本字段以及 `tools/`/`e2e` 夹具迁移；同步移除 `resource_association` 既有物理外键并修正 `deleteRoles` 获取 `RESOURCE_ENTITY` 锁时机。
- **直接依赖**：阶段一完成。
- **准出**：全库零物理外键；`domain_config`、`sys_org.path`、`GROUP_ROLE`、菜单资源投影清除；`resource_type_relation`（含 `relation_kind`、无 `*` 通配）、`biz_domain_resource_type` + `classification_declared`、`role_grant_version`（全改权入口递增）、`ProjectionCleanupDomainService`、`ResourceDeletionDomainService` 及前端/夹具联调与并发测试通过。

#### 里程碑 2B：去位掩码 + 三执行器引擎重写 + `preview-grant-plan` 与前端操作 ID 端到端切透
- **设计锚点**：[§2.1 去位掩码与传递覆盖](../design/iam-architecture-refactoring-design.md#s2-1-no-bitmask)、[§3 三执行器引擎](../design/iam-architecture-refactoring-design.md#module-2-engine)、[§5.3 依赖图多目标操作 ID 与迭代判环](../design/iam-architecture-refactoring-design.md#s5-3-dependency)、[§9.2 后端有效操作与来源链预览](../design/iam-architecture-refactoring-design.md#s9-2-frontend-grant)
- **编排说明**：同批完成去位掩码（含种子边映射、`operation_implication` 读写 API/UI 与并发判环）、`permission_dependency_declaration`/`resource_dependency` 操作 ID 化与删除守卫、共享内核 + 三执行器引擎重写、`BusinessKeyUtil`/SDK DTO 切换、`preview-grant-plan` 有效操作/来源链后端增强（保留预算保护），以及前端直接删除 `source-chain.ts` 与全部 `BigInt` 位运算，实现零二次返工。
- **直接依赖**：里程碑 2A 完成。
- **准出**：全仓（含 `access-service`、`gateway`、`perm-sdk`、`example-service`、`frontend`）无 `binaryBit`/`grantedBits`/`inheritMask` 残留；三执行器接管全部调用方，前后端授权、操作覆盖配置与跨服务测试全部通过。

#### 里程碑 2C：Google CEL 条件引擎、授权行内联条件与网关快照条件协议升级
- **设计锚点**：[§7.1 Google CEL 与部署级条件时区](../design/iam-architecture-refactoring-design.md#s7-1-cel)、[§7.2 授权行内联条件与快照显式条件身份](../design/iam-architecture-refactoring-design.md#s7-2-inline-condition)、[§7.3 互斥即时失效](../design/iam-architecture-refactoring-design.md#module-6-rule)
- **编排说明**：同批落地 `perm-common` 共享 CEL 运行时与规范化函数、`permission_condition.expression` 与服务端 AST 自动判定 `gateway_evaluable`、授权行 `inline_condition` 五项数据库约束与 `AUTO_DEP` 唯一索引、Gateway 侧 CEL 求值器与快照显式 `conditionKind` 协议（阻断 `conditionId=null` 误放行）、前端最小 CEL 双模式编辑器及互斥规则 `@PermissionChange` 即时失效；移除旧 JSON 解释器。
- **直接依赖**：里程碑 2B 完成。
- **准出**：旧 JSON 条件解释器与 `permission_condition.source`/孤儿回收清除；后端、Gateway 与前端 CEL 公共/内联条件全链可运行可回归；Flyway `V1` 核心表结构定型。

### 阶段三：安全协议标准化、网关两层快照与 SDK 解耦
- **设计锚点**：[§8.1 OAuth2/OIDC 与租户独立 Issuer](../design/iam-architecture-refactoring-design.md#s8-1-oauth2)、[§8.2 网关非对称签名与共享路径规范化](../design/iam-architecture-refactoring-design.md#s8-2-gateway-sign)、[§8.4 认证限流](../design/iam-architecture-refactoring-design.md#s8-4-tenant-gate)、[§10.1 Gateway 两层快照与响应式化](../design/iam-architecture-refactoring-design.md#s10-1-gateway)、[§10.2 SDK 解耦与示例](../design/iam-architecture-refactoring-design.md#s10-2-sdk)
- **准入前置**：锁定 Spring Boot 4 对应的 Spring Authorization Server 正式兼容版本与依赖坐标（已核实：`spring-boot-dependencies:4.0.8` BOM 原生托管 `org.springframework.boot:spring-boot-starter-security-oauth2-authorization-server` 与 `Spring Security 7.0.7`）。
- **编排范围**：落地租户路径式 SAS（`/oauth2/{tenantCode}/**` + SPA `/oauth2/consent` + Sa-Token 桥接 + `client_credentials` 主体 + 持久化/撤销/`chain_exp`/活跃态与 `session_epoch`/`credential_version` 校验）；落地非对称网关内部签名（共享 `normalizedPath`）与认证限流；落地 Gateway 共享路由表（`HashMap` + `PathPattern`）+ 单用户候选两层缓存、响应式化与租户分片 `InvalidationMarker`；抽离零 Feign 的 `perm-client-core`，补充常规 CRUD + `@RequirePermission` 示例，并一并完成 `example-service` 过渡内存报表路由族（`/api/example/report/**`）独有 SDK/E2E 证据迁出与清理（承接已归档 `example-report-probe-migration-plan`）。
- **直接依赖**：里程碑 2C 完成。
- **阶段准出**：标准 OAuth2/OIDC 端点与 JWKS、非对称网关凭证、两层快照匹配（含矩阵参数 `;` 负测）及跨服务垂直切片 E2E 全部通过。

### 阶段四：菜单可见规则与前端管理台深化重构
- **设计锚点**：[§9.1 声明式菜单可见规则](../design/iam-architecture-refactoring-design.md#s9-1-menu-rules)、[§9.2 授权页组件拆解](../design/iam-architecture-refactoring-design.md#s9-2-frontend-grant)、[§9.3 角色权限只读查看面与「我的权限」自助页](../design/iam-architecture-refactoring-design.md#s9-3-role-and-self-perm-view)
- **编排范围**：
  - 落地 `sys_menu.visibility_rules`；拆解 `GrantDialog.vue`、`AbortController` 替代手工序号锁、草稿防抖写入及 CEL 高级编辑交互完善；
  - 授权页矩阵下方增设树外权限独立只读平铺区（并在契约总册 §12.1 登记例外）；为 `abstract_role` 新增 `discoverable` 布尔列（默认关闭）并落地独立基础角色只读目录接口与页面（仅开放已启用且公开的 `BASIC_ROLE`，条件隐去 CEL 原文，承接 [Q-101](../pending-problems.md#q-101)）；
  - 以独立任务落地「我的权限」独立自助接口（不动 `/api/access/role/my-info`）与页面（计算绑定引擎层、含 `PERSONAL` 角色与 `PERM_MUTEX`、三档条件状态、`scopeAll` 不展开实例、带 `maxItems`/`truncated` 预算、排除 `API` 资源且不透出 `TRACE` 与历史时间线；拆卡前确定 [Q-100](../pending-problems.md#q-100) 子权限呈现口径）。
- **直接依赖**：阶段三完成。
- **阶段准出**：前端构建、Vitest 单测及关键管理路径与角色只读目录、「我的权限」自助查看端到端联调冒烟通过。

### 阶段五：存留非设计缺陷清扫 + 新一代租户审计与权限排障重设计
- **设计锚点**：[§11.1 租户审计后置边界](../design/iam-architecture-refactoring-design.md#s11-1-audit-boundary)
- **编排范围**：
  1. 针对架构重构后仍存留的非设计层安全、门禁、同步、CTE 与前端缺陷逐项拆卡核实、修复并补齐回归锁（详细缺陷条目拆入本阶段任务卡，不堆叠于本计划正文）；
  2. 独立设计并落地新一代租户审计体系、`ROLE_MUTEX` 可选 `AUDIT_ONLY` 告警模式及管理员只读权限排障面板（[Q-060](../pending-problems.md#q-060)）。
- **直接依赖**：阶段四完成。
- **阶段准出**：全量回归 `mvn test -T 1C`（含容器 heavy 组与 E2E）及前端全量验证通过；[重构目标方案 §1.2](../design/iam-architecture-refactoring-design.md#s1-2-affected-docs) 所列全部权威文档、契约、规范与技能回写完毕。

## 既有暂停计划处置

2026-12-04 经用户逐项确认，2026-12-03 起暂停的三份既有计划及全部 39 张附属任务卡、3 个附属证据目录已统一归档至 [2026-12-04 归档批次](../archive/2026-12-04/README.md)：

- [架构边界修复与维护复杂度收敛](../archive/2026-12-04/architecture-boundary-remediation-plan.md)：28 张已完成卡保持 `done` 历史事实，剩余三张暂停卡 `T-PERM-127`/`T-PERM-128`/`T-ACCESS-159` 标 `cancelled`；其中 `T-PERM-127` 纯「锁等待与持锁耗时观测日志」并入阶段一 [T-ACCESS-166](../tasks/T-ACCESS-166.md)。
- [example 内存报表路由族证据迁出](../archive/2026-12-04/example-report-probe-migration-plan.md)：`T-ACCESS-161` 标 `cancelled` 归档，过渡内存报表路由族清理及独有证据迁出并入本计划阶段三（§10.2）。
- [个人角色随用户创建的生命周期](../archive/2026-12-04/personal-role-lifecycle-plan.md)：`T-ACCESS-162` 标 `cancelled` 归档，`PERSONAL` 手工创建入口已按重构方案 §4.2 冻结（T-ACCESS-170）。

## 任务清单

唯一权威任务清单与状态见[任务看板](../tasks/README.md)。阶段一（`T-ACCESS-163` ~ `T-ACCESS-168`）与阶段二（`T-ACCESS-169` ~ `T-ACCESS-179`，里程碑 2A/2B/2C、联合验收与删除路径回收序列合并）已全部完成；阶段三（`T-ACCESS-180` ~ `T-ACCESS-188`）已启动（`T-ACCESS-180` ~ `T-ACCESS-182` 已完成）；阶段四至阶段五按阶段准入拆卡回填。

| ID | 标题 | 状态 | 直接依赖 |
|---|---|---|---|
| [T-ACCESS-163](../tasks/T-ACCESS-163.md) | Flyway 唯一 DDL 基线与测试基建切换 | ✅ | — |
| [T-ACCESS-164](../tasks/T-ACCESS-164.md) | 移除租户旧审计并保留平台审计与失败切面 | ✅ | T-ACCESS-163 |
| [T-ACCESS-165](../tasks/T-ACCESS-165.md) | 剥离非 IAM 平台杂项（dict/notice/file/job/TaskLease） | ✅ | T-ACCESS-163 |
| [T-ACCESS-166](../tasks/T-ACCESS-166.md) | 缓存瘦身（移除 L1_L2/RTopic）与 Redis 事务锁有界等待及耗时观测 | ✅ | — |
| [T-ACCESS-167](../tasks/T-ACCESS-167.md) | 租户门禁云原生化与原生会话 credential_version | ✅ | T-ACCESS-163、T-ACCESS-165 |
| [T-ACCESS-168](../tasks/T-ACCESS-168.md) | 阶段一联合回归验收与基线文档回写 | ✅ | T-ACCESS-163、T-ACCESS-164、T-ACCESS-165、T-ACCESS-166、T-ACCESS-167 |
| [T-ACCESS-169](../tasks/T-ACCESS-169.md) | 类型强约束列结构化、去物理外键、类型关系表与业务域简化（2A-1） | ✅ | T-ACCESS-168 |
| [T-ACCESS-170](../tasks/T-ACCESS-170.md) | 主体/组织/角色规范化、取消菜单投影与统一投影清理（2A-2） | ✅ | T-ACCESS-168 |
| [T-ACCESS-171](../tasks/T-ACCESS-171.md) | 统一资源删除、授权乐观锁独立版本表与授权管线拆解（2A-3，含 2A 端到端回归） | ✅ | T-ACCESS-169、T-ACCESS-170 |
| [T-ACCESS-172](../tasks/T-ACCESS-172.md) | 操作模型去位掩码、操作蕴含 DAG 与依赖图操作 ID 化（2B-1） | ✅ | T-ACCESS-171 |
| [T-ACCESS-173](../tasks/T-ACCESS-173.md) | 共享内核与三执行器权限查询引擎重写（2B-2） | ✅ | T-ACCESS-172 |
| [T-ACCESS-174](../tasks/T-ACCESS-174.md) | preview-grant-plan 有效操作/来源链后端增强与前端操作 ID 端到端切透（2B-3，含 2B 端到端回归） | ✅ | T-ACCESS-173 |
| [T-ACCESS-175](../tasks/T-ACCESS-175.md) | Google CEL 共享运行时、授权行内联条件与互斥规则即时失效（2C-1） | ✅ | T-ACCESS-174 |
| [T-ACCESS-176](../tasks/T-ACCESS-176.md) | Gateway CEL 求值与快照显式条件身份协议及前端 CEL 编辑器（2C-2，含 2C 端到端回归） | ✅ | T-ACCESS-175 |
| [T-ACCESS-177](../tasks/T-ACCESS-177.md) | 阶段二联合回归验收、零残留核查与权威基线回写 | ✅ | T-ACCESS-169、T-ACCESS-170、T-ACCESS-171、T-ACCESS-172、T-ACCESS-173、T-ACCESS-174、T-ACCESS-175、T-ACCESS-176、T-ACCESS-179 |
| [T-ACCESS-178](../tasks/T-ACCESS-178.md) | 删除路径回收序列合并（资源删除、投影清理与类型删除） | ✅ | T-ACCESS-171、T-ACCESS-177 |
| [T-ACCESS-179](../tasks/T-ACCESS-179.md) | CEL 条件规范化同构校验接受同运算符右侧分组（Q-103） | ✅ | T-ACCESS-175 |
| [T-ACCESS-180](../tasks/T-ACCESS-180.md) | 共享路径规范化与网关非对称内部身份签名（§8.2） | ✅ | T-ACCESS-178 |
| [T-ACCESS-181](../tasks/T-ACCESS-181.md) | Gateway 两层准入缓存、PathPattern 路由匹配与全链响应式化（§10.1） | ✅ | T-ACCESS-180 |
| [T-ACCESS-182](../tasks/T-ACCESS-182.md) | 认证防爆破滑动窗口限流与登录锁定前置加固（§8.4） | ✅ | T-ACCESS-178 |
| [T-ACCESS-183](../tasks/T-ACCESS-183.md) | Spring Authorization Server 多租户协议核心与持久化底座（§8.1-1） | 👀 | T-ACCESS-182 |
| [T-ACCESS-184](../tasks/T-ACCESS-184.md) | OAuth2 浏览器会话桥接、SPA 同意页迁移、资源验签切链与旧手写端点退役（§8.1-2） | ⚙️ | T-ACCESS-183、T-ACCESS-180、T-ACCESS-181 |
| [T-ACCESS-185](../tasks/T-ACCESS-185.md) | 抽离零框架依赖的 perm-client-core 与薄自动装配 starter（§10.2-1） | ⚙️ | T-ACCESS-180、T-ACCESS-181 |
| [T-ACCESS-188](../tasks/T-ACCESS-188.md) | @RequirePermission 注解契约定稿与条件装配 AOP 切面（§10.2-1b） | ⚙️ | T-ACCESS-185 |
| [T-ACCESS-186](../tasks/T-ACCESS-186.md) | example-service 接入新 SDK、CRUD/@RequirePermission 范例与内存报表路由族清理（§10.2-2，承接 T-ACCESS-161） | ⚙️ | T-ACCESS-188、T-ACCESS-181 |
| [T-ACCESS-187](../tasks/T-ACCESS-187.md) | 阶段三联合回归验收、零残留核查与权威基线回写 | ⚙️ | T-ACCESS-180、T-ACCESS-181、T-ACCESS-182、T-ACCESS-183、T-ACCESS-184、T-ACCESS-185、T-ACCESS-188、T-ACCESS-186 |

## 归档条件

1. 阶段一至阶段五拆出的全部任务均为 `done` 或 `cancelled`，无悬挂依赖。
2. [重构目标方案](../design/iam-architecture-refactoring-design.md)所涉及的全部现行权威设计、契约总册、工程规范、DDL 与技能文件完成回写或状态切换。
3. 全量回归与端到端验收证据落盘，四处索引（`docs/README.md`、`docs/design/README.md`、`docs/plans/README.md`、`docs/tasks/README.md`）一致后，随全部任务卡一并归档至 `docs/archive/<日期>/`。

## 当前进度

- **当前状态**：`active`（阶段一 `T-ACCESS-163` ~ `T-ACCESS-168` 与阶段二 `T-ACCESS-169` ~ `T-ACCESS-179` 已完成并验收通过；阶段三 `T-ACCESS-180` ~ `T-ACCESS-188` 已拆卡，`T-ACCESS-180` ~ `T-ACCESS-182` 已完成）。
- **下一步**：[T-ACCESS-183](../tasks/T-ACCESS-183.md)（Spring Authorization Server 多租户协议核心）已实现、待评审，转 done 后启动 [T-ACCESS-184](../tasks/T-ACCESS-184.md)（OAuth2 浏览器会话桥接与旧手写端点退役）；[T-ACCESS-185](../tasks/T-ACCESS-185.md)（抽离零框架依赖的 `perm-client-core`）的直接依赖已齐备，可立即启动；之后按 `depends_on` 链依次推进 SDK 解耦（T-ACCESS-185、T-ACCESS-188）与 `example-service` 改造（T-ACCESS-186），最后经 [T-ACCESS-187](../tasks/T-ACCESS-187.md) 联合验收。
