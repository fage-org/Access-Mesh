---
doc_type: design
title: AccessMesh 通用 IAM 架构重构方案
status: adopted
domain: cross-service
last_reviewed: 2026-12-15（T-ACCESS-183 落地口径回写：§8.1 协议面落地——授权与同意记录均持久化到 PostgreSQL、当前 Spring Authorization Server 版本对协议端点不启用 CSRF 校验〔同意页提交的防伪造由 T-ACCESS-184 自行实现〕、刷新时的客户端认证按 RFC 6749 §6；行为细则归契约 §6.1.6）；此前 2026-12-14（T-ACCESS-182 落地口径回写：§8.4 认证防爆破限流与登录锁定前置——限流器形态、已接入入口、令牌端点场景随 T-ACCESS-183 接入）；此前 2026-12-14（T-ACCESS-181 落地口径回写：§10.1 两层快照落地——端点与 schemaVersion 4 整批切换不留兼容期、路径模式只接受精确路径或前缀加 /**、按租户 × 层分片的失效标记与随等待者取消的回源登记、无锁清理不复活旧回源的约定与映射变更联动清候选的观察项（Q-107）；§8.2 其余按路径放行的匹配改用共享 normalizedPath 已全部落地；§7 落地状态与 §7.2 的候选 DTO 随两层拆分改名、快照协议提版至 4）；此前 2026-12-13（T-ACCESS-180：§8.2 落地口径——线格式、配置键、规范化细则与入口层次〔Sa-Token 防火墙在前、规范化过滤器在后〕；身份头名与下游有效期上限定为协议常量、不提供配置，其余按路径放行的匹配归 T-ACCESS-181，防火墙默认行为作为已接受边界）；此前 2026-12-13（阶段三二次评审定案补录：§8.1 同意页新增只读 POST+JSON 端点凭租户会话获取 `tenantCode`/`clientName`/`scopes`；§10.2 `perm-client-core` 保留并升级两层准入快照方法、`@RequirePermission` 去掉多余 `aop.enabled` 开关仅按 `@ConditionalOnClass` 装配，缺 AspectJ 且存在注解时启动打 WARN）；此前 2026-12-12（阶段三拆卡前定案回写：§8.1 OAuth2 租户 Cookie 随 T-ACCESS-184 调整为 SameSite=Lax 且 Gateway 仅对 `/oauth2/{tenantCode}/authorize` 透传租户 Cookie、JWT 锁定 RS256 与平台级共享多 kid 环境变量/PEM 密钥对；§8.2 网关内部身份签名锁定 Ed25519；§8.4 认证限流锁定 429/10912 与 Redis 故障 fail-closed 503；§10.1 两层缓存服务配置变更联动驱逐服务路由表与该服务下用户候选；§10.2 `perm-registration-spring-boot-starter` 同步迁至 `perm-client-core` 彻底去 OpenFeign）；此前 2026-12-12（T-ACCESS-178：§4.1/§5.1 资源行足迹回收（API 映射行软删与授权行回收）表述统一为共享方法 `recycleResourceFootprint`，去掉三条删除路径各自编排的描述；§5.1 调用约定写明排在资源行软删前后都不改变盘点结果）；此前 2026-12-11（T-ACCESS-177：§11.3 system_config 条目的门禁用途去掉域配置口径）；此前 2026-12-10（T-ACCESS-179 落地回写：§7.1 规范化规则补「规范化文本与原表达式同构」的判定口径——同运算符逻辑链的结合方式不参与比较，其余每个字段都参与）；此前 2026-12-10（T-ACCESS-176 落地回写：§7 落地状态补全——网关准入快照显式条件身份与网关本地 CEL 求值、前端双模式编辑器均已落地，快照协议 schemaVersion=3；§3.4 准入候选携带编译结果；§9.2 双模式编辑标注已落地）；此前 2026-12-10（T-ACCESS-175 落地回写：§3/§5 清理步骤去掉内联条件孤儿回收，§6 预检管线正式拆四个内部组件类，§7 增落地状态——运行时、内联搬行、数据库不变量与互斥即时失效已落地，网关快照显式条件身份与前端双模式编辑器归 T-ACCESS-176）；此前 2026-12-09（新增 §9.3 角色权限只读查看面与「我的权限」自助页设计，承接 Q-101 方案定案：基础角色按 discoverable 开关公开且隐去 CEL 原文、授权页树外独立只读平铺区、我的权限绑定引擎层与三档条件状态；网关 ROLE:VIEW 映射对齐提前并入 T-ACCESS-174）；此前 2026-12-09（§3 落地口径回写：共享内核＋三执行器取代单入口混批执行器、读取来源与评估口径按入口固定、query-scopes 两步同读快照，T-ACCESS-173）；此前 2026-12-08（§6.1 预览请求口径订正：写明外层信封与内层请求的现状，T-ACCESS-174 改内层为预览专用请求记录且不返回 versionStale；同日 §4.1 角色全量缺失校准补集判定与 §4.2 single_assoc 收紧守卫，T-ACCESS-171、T-ACCESS-170；§6.2 预检管线分阶段抽离，T-ACCESS-175）；此前 2026-12-08（§4.1 落地口径：角色同步删除接入统一投影清理与取锁位置、单条 DELETE 有子拒绝，Q-095 角色版；§5.1 波及集取全部树后代与同步通道守卫边界写明，T-ACCESS-171）；此前 2026-12-07（§4.1/§5.1 落地口径：同步删除的取锁位置、授权回收共用授权事实门面方法、被删资源的 API 映射行随行软删、服务删除不清理 sync_metadata，T-ACCESS-171）；此前 2026-12-07（§6.2 落地口径回写：授权计划预检管线拆分与墓碑身份操作维度，T-ACCESS-171）；此前 2026-12-07（§4.1 落地口径回写：同步通道删除外部主体接入统一投影清理，Q-095，T-ACCESS-171）；此前 2026-12-07（§5.1 落地口径回写：统一资源删除入口与调用方、写入顺序、服务删除的依赖足迹清理，T-ACCESS-171）；此前 2026-12-07（§6.1 落地口径回写：授权版本表、list 同快照读取、条件递增先于预校验与全改权入口递增点；§4.1 目标侧授权的版本递增随授权事实门面同事务完成，T-ACCESS-171）；此前 2026-12-07（§4.1 补外部主体删除入口与调用方取锁要求，§4.3 澄清持 RESOURCE_ENTITY 锁后写低序表的前提；§4 落地口径回写：菜单去投影与 SYS_MENU 退出跨库锁序、统一投影清理、sys_user_org/sys_org/角色类型规范化，T-ACCESS-170）；此前 2026-12-06（§8.4 补门禁协议实施口径：巡检只修不一致、凭据代次比对基准与预阻断回源约束）；此前 2026-12-06（§11.3 补自动授权对账任务随任务设施删除的口径）；此前 2026-12-05
---

# AccessMesh 通用 IAM 架构重构方案

## 1. 定位、全局原则与适用边界

本文件为 AccessMesh 面向「开源通用 IAM」定位的整体架构重构目标方案（`status: adopted`，2026-12-04 定稿），对应实施编排见[分阶段计划](../plans/iam-architecture-refactoring-plan.md)。`adopted` 表示已采纳的目标架构，不代表当前代码已交付所述能力；各阶段落地过程中存在目标与现行实现的过渡差异，实际交付完成后须按[文档治理](project-rules.md#decision-governance)逐项回写或取代受影响的权威设计、契约总册、DDL、工程规范与技能文件。

### 1.1 全局原则与明确边界

1. **未上线优先架构洁净**：当前项目无生产存量数据，不背历史兼容包袱；表结构以 Flyway 全新 `V1` 基线重建（首个正式版本发布前允许重写 `V1`），废弃模型与死代码直接清除。
2. **全库零物理外键**：恢复并严格执行 [project-rules.md §13.3](project-rules.md#133-设计原则) 的零物理外键原则，**移除既有 `resource_association` 表的物理外键**，所有新旧表关联均采用逻辑 ID + 公共树写锁/应用层守卫保障同租户身份一致与级联清理。
3. **先结构重构、后清扫实现缺陷**：设计层结构改造先行，与架构重构正交的非设计层局部缺陷在架构重构完成后统一复核清扫。
4. **全链路 UTC + 部署级单一条件时区**：平台应用维持 [project-rules.md §7.4](project-rules.md#74-日期时间类型) 的 JVM 强制 UTC（`UtcTimezoneEnvironmentPostProcessor`）及数据库 UTC 存储，**不建设多租户时区体系**；仅增加一个**部署级单一条件时区配置**（`access.condition.timezone`）用于条件规则中的本地日期/时间/星期换算。
5. **租户审计后置重设计，平台审计完整保留**：移除租户侧三张旧审计表（`operation_log`、`permission_change_log`、`sys_login_log`）、租户审计写侧调用、CSV 导出、审计保留清理任务及网关 403 同步审计调用，待核心架构稳定后再统一重设计新一代租户审计体系与管理员只读权限排障面板（[Q-060](../pending-problems.md#q-060)）；**完整保留 `platform_audit_log` 单表、平台同事务成功审计与平台失败/PENDING 独立切面**（维持 [tenant-lifecycle.md](tenant-lifecycle.md#platform-audit) §43/§110–112）。
6. **保持单仓模块化单体主干**：保留 `gateway` + `access-service` + `perm-sdk` + `example-service` + `common` 拓扑，不拆分新微服务，不引入外部消息队列。

<a id="s1-2-affected-docs"></a>
### 1.2 受影响的现行权威文档、规范与设施（落地时同步回写或取代）

- **DDL 唯一编辑源与测试基建**：`access-service/src/main/resources/db/migration/V1__init_schema.sql` 成为唯一权威 DDL 编辑源；原 [schema/access-service.sql](schema/access-service.sql) 在切换完成后改为指向 Flyway 迁移目录的索引说明（禁止双源手工维护）；同步切换 `ItInfra`、`AccessServiceSchemaPostgresTest`、`docs/ops/*`、`tools/*`、`e2e/*`、`docker-compose.yml`、`.github/workflows/ci.yml`。
- **架构与工程规范**：[project-rules.md](project-rules.md)（§7.4 63 位大数字符串策略调整、§9.4 锁超时异常、§13.3 恢复零物理外键、RFC 6749 非 POST/JSON 协议例外登记）、[access-service-architecture.md](access-service-architecture.md)、[access-service-capability-structure.md](access-service-capability-structure.md)、[permission-center-v3.5-design.md](permission-center-v3.5-design.md)、[decision-registry.md](decision-registry.md)、[AGENTS.md](../../AGENTS.md)、[dto-field-coverage.md](dto-field-coverage.md)。
- **契约与引擎**：[access-service-api-contract.md](access-service-api-contract.md)、[example-service-api-contract.md](example-service-api-contract.md)；[engine/implementation.md](engine/implementation.md) 中单入口查询执行器章节已由 [§3](#module-2-engine) 取代（T-ACCESS-173 落地，该章已按共享内核＋三执行器重写），[engine/overview.md](engine/overview.md) 与 [engine/core-flows.md](engine/core-flows.md) 同步回写三执行器概念与调用链路。
- **专题与前端设计**：[resource-association.md](resource-association.md)、[dependency-auto-grant.md](dependency-auto-grant.md)（非传递/互覆盖条款由 [§2.1](#s2-1-no-bitmask) 取代）、[default-org-tree-user-lifecycle.md](default-org-tree-user-lifecycle.md)、[tenant-lifecycle.md](tenant-lifecycle.md)（`Redis 即时门禁` 一节的单主 `run_id` 门禁由 [§8.4](#s8-4-tenant-gate) 取代）、[service-authentication.md](service-authentication.md)、[redis-transaction-locks.md](redis-transaction-locks.md)、[services/gateway.md](services/gateway.md)、[frontend/README.md](frontend/README.md)、[frontend/permission-grant.md](frontend/permission-grant.md)。
- **公共代码、规则与技能**：`BusinessKeyUtil`（操作位键迁移）、架构测试（`QueryBoundaryArchitectureTest`、`AppServiceOperationLogCoverageTest` 等）、`.claude/rules/permission-coding-standards.md`、`.agents/skills/` 与 `.claude/skills/` 中的 `dual-layer-cache-framework` / `permission-query-pipeline`。

---

## 2. 核心类型、操作模型与业务域（`type` + `domain`）

<a id="module-1-type-domain"></a>

### 2.1 操作模型去位掩码化与传递覆盖语义

<a id="s2-1-no-bitmask"></a>

- **表结构与约束**：
  1. `operation_permission` 移除 `binary_bit` 与 `inherit_mask` 列；保留 `(tenant_id, resource_type, code)` 唯一身份与主键 `id`。
  2. 新增逻辑关系表 `operation_implication(id, tenant_id, resource_type, parent_op_id, implied_op_id, created_at, created_by)`（无物理外键）：
     - 唯一索引 `(tenant_id, resource_type, parent_op_id, implied_op_id)`，`CHECK (parent_op_id <> implied_op_id)`；
     - 写入口（增/删操作蕴含边 API 与操作管理 UI）持 `RESOURCE_ENTITY` 锁串行执行：校验 `parent_op_id` 与 `implied_op_id` 属于同租户、同 `resource_type` 且均有效，并加载该类型全部边做迭代式判环，**禁止有向环（含双向互相覆盖）**。
  3. **种子映射口径**：现有预置操作种子按 `(binary_bit, inherit_mask)` 确定性展开为初始 `operation_implication` 边——所有原 `inherit_mask = 2`（指向 `VIEW`）的写操作（`UPDATE`、`DELETE`、`MANAGE`、`ENABLE`、`RESET_PASSWORD`、`ASSIGN`、`REVOKE`、岗位写操作等）均生成 `(op -> VIEW)` 边；原 `inherit_mask = 0` 的操作（`CREATE`、`VIEW`、`VIEW_POSITION`、`ACCESS`）无初始出边；租户新建自定义操作默认无出边，由管理员在操作管理页显式配置覆盖关系。
- **传递闭包计算与取代声明**：
  - 引擎 `OperationCatalog` 按资源类型加载操作定义与 `operation_implication` 边，在内存中一次性计算传递闭包，提供正向覆盖 `covers(opId) -> Set<Long>` 与反向命中 `covering(targetOpId) -> Set<Long>`（目录内部以 `coveredBy` 记录组件保存该反向映射）。
  - **显式取代声明**：操作覆盖语义调整为「**DAG 传递覆盖、写时禁环**」（如 `MANAGE → UPDATE → VIEW` 时持有 `MANAGE` 自动覆盖 `VIEW`），显式取代 [dependency-auto-grant.md](dependency-auto-grant.md#63-精确去重与互斥) 中非传递与相互覆盖约定，同步更新 `AutoGrantEngineContractPgIT` 对应断言。
- **授权表与删除守卫**：
  - `role_resource_permission` 将 `granted_bits` 替换为 `operation_permission_id BIGINT NOT NULL`；查询 SQL 从 `(granted_bits & mask) != 0` 改为 `operation_permission_id IN (...)`（或 `= ANY(...)`），配联合索引恢复操作维度索引下推；同步迁移 `BusinessKeyUtil`、`OperationPermissionResp`、`RolePermissionItemResp` 等公开 DTO。
  - 删除操作定义前同时校验以下全部引用均为空：`role_resource_permission`（除 `AUTHORITY_ROOT` 种子外）、`resource_api_mapping.required_operation_id`、`operation_implication`（作为 `parent_op_id` 或 `implied_op_id`）、`permission_conflict_rule`（`PERM_MUTEX`）、`permission_dependency_declaration` 与 `resource_dependency`；自定义类型删除操作同事务清理 `AUTHORITY_ROOT` 种子，且**系统类型与自定义类型**删除操作均触发依赖声明重编译与 `AUTO_DEP` 重算。

### 2.2 `type_definition` 强约束字段结构化

<a id="s2-2-type-columns"></a>

- 将原先混存进无 Schema `type_definition.extra` JSONB 的强约束安全元数据升格为正式表列（`extra` 仅保留纯展示或非安全扩展属性）：
  - `managed_mode VARCHAR(16) NOT NULL DEFAULT 'MANAGED'`，`CHECK (managed_mode IN ('MANAGED', 'SYNC'))`
  - `sync_source_service VARCHAR(128)`，`CHECK ((managed_mode = 'SYNC' AND sync_source_service IS NOT NULL) OR (managed_mode = 'MANAGED' AND sync_source_service IS NULL))`
  - `association_mode VARCHAR(16) NOT NULL DEFAULT 'NONE'`，`CHECK (association_mode IN ('NONE', 'EXCLUSIVE', 'SHARED'))`；业务与约束校验：`EXCLUSIVE` 须 `managed_mode = 'SYNC'`，`SHARED` 须 `managed_mode = 'MANAGED'`
  - `grant_origin_role_id BIGINT`（仅自定义 `resource_type` 可选携带，逻辑引用有效 `BASIC_ROLE`，缺省指向租户引导管理员角色）
- **类型引用口径约定**：高频事实表（`operation_permission`、`resource_entity`、`role_resource_permission`、`operation_implication`）沿用 `resource_type INT`（`type_value`）；元数据关系表（`resource_type_relation`、`biz_domain_resource_type`）使用 `type_definition.id` 逻辑关联，均在 `RESOURCE_ENTITY` 锁内由应用层守卫校验同租户存在性与软删除状态。
- 同步迁移前端类型设置页、资源关联工具、API DTO 与 `tools/`/`e2e` 初始化夹具，不再读写旧 `extra` 安全键。

### 2.3 业务域（`biz_domain`）简化

<a id="s2-3-biz-domain"></a>

- 淘汰 `domain_config` 自由 JSON 表（`CLASSIFY` 迁至本节，`SUB_PERM` 迁至 [§5.2](#s5-2-type-relation)）。
- 在 `biz_domain` 表新增 `classification_declared BOOLEAN NOT NULL DEFAULT false`：
  - 用于无歧义区分全局域的两种状态：`classification_declared = true` 且关联表无行 = **显式空集**；`classification_declared = false` = **无声明动态补集**（保持既有全局域语义）。
- 新增逻辑多对多关联表 `biz_domain_resource_type(id, tenant_id, biz_domain_id, resource_type_id, created_at, created_by)`（无物理外键）：
  - 唯一约束 `(tenant_id, biz_domain_id, resource_type_id)`；
  - 支持同一资源类型归属多个业务域；查询按 `biz_domain.id ASC` 确定性排序，消除多域重叠认领结果不稳定问题；
  - 类型码统一全大写标准化；移除 `matchesTypeCode`、`getClassifiedTypeCodes`、`DOMAIN_ONLY` 等零调用代码；运行时鉴权管线继续不感知业务域；同步改造前端业务域管理页。

---

## 3. 权限查询与鉴权引擎（`engine`）

<a id="module-2-engine"></a>

### 3.1 共享内核 + 三执行器拆分

参照 Google Zanzibar 与 AWS Verified Permissions（Cedar）的职责划分，**显式取代** [engine/implementation.md](engine/implementation.md) 中将点查、全量清单与网关准入合装于 `QueryExecutionEngine.execute(QueryRequest)` 的协议壳与混批校验矩阵，重组为「共享内核 + 三个语义专用执行器」（已落地，T-ACCESS-173；落地口径见 [§3.4](#s3-4-engine-landing)）：

```text
               ┌──────────────────────────────────────────────┐
               │             上层：3 个薄编排执行器             │
               ├────────────────┬────────────────┬────────────┤
               │ Decision       │ ScopeAnd       │ Admission  │
               │ Executor       │ ResourceExec   │ Executor   │
               └───────┬────────┴────────┬───────┴─────┬──────┘
                       └─────────────────┼─────────────┘
                                         ▼
        ┌───────────────────────────────────────────────────────┐
        │             共享内核（EngineKernel / RunContext）      │
        ├───────────────────────────────────────────────────────┤
        │ 1. SubjectResolver  : 有效角色解析 + 角色互斥过滤       │
        │ 2. OperationCatalog : 操作定义 + 内存传递闭包（§2.1）   │
        │ 3. FactStore        : 批量查库 + 缓存读写 + 请求内去重  │
        │ 4. PolicyEvaluator  : 固定「先条件、后互斥」求值        │
        │ 5. AssociationFilter: 专属/通用资源关系上下文过滤       │
        │ 6. ExecutionObserver: 单时钟、耗时/规模观测             │
        └───────────────────────────────────────────────────────┘
```

### 3.2 三个执行器边界与出入参契约

1. **`DecisionExecutor`**（服务 `QueryGate`、`auth/check`、`auth/batch-check`）
   - 入口：`check(DecisionRequest)`（单目标与批量目标同入口，保持批量合并 SQL）。
   - 入参：`tenantId`、`subject`（`User` 或内部 `Roles`）、`callerContext`、`List<DecisionTarget>`（每项含 `key`、类型与操作要求、`TypeOnly`/`ByCode`/`ByEntityId`、`inheritAncestors`、可选 `parentContext`、可选 `includeExplain`）。
   - 出参：`DecisionBatchResult(executionId, evaluatedAt, Map<String, DecisionOutcome>)`，含 `allowed`、明确 `DenyReason` 与按需诊断轨迹；类型系统禁止传入清单、准入、跳过评估等非法参数组合。
   - 执行链：`TYPE_GRANT` 命中即短路 → 未命中再查 `INSTANCE` + 祖先闭包 → 绑定父上下文 → 条件与互斥。
2. **`ScopeAndResourceExecutor`**（服务 `auth/query-resources`、`auth/query-scopes`、`getEffectivePermissionCodes`、菜单派生与 `checkCanGrant`）
   - 按语义拆分三个方法：
     - `listAccessibleResources(ResourceListRequest)`：返回经 `OperationCatalog` 传递闭包展开的有效操作集合、资源标识、`scopeAll`、`canGrant` 与可选树展开结果；
     - `queryScopes(ScopeRequest)`：返回父资源判定状态（空角色明确返回 `NO_PERMISSION`）与按范围类型分组的 `ScopeGroup`；**父权限校验与范围授权在同一次请求内强制同源读取**（同走 `ROLE_PERM_SNAPSHOT` 或同走 `FRESH_DB`），消除读源分裂；
     - `listRawFacts(RawFactsRequest)`（内部用）：只读取、不评估——`ReadMode` 必须显式声明（如 `checkCanGrant` 强制 `FRESH_DB`）；不提供「是否评条件/互斥」开关（原稿的该开关未落地，见 [§3.4](#s3-4-engine-landing)）。
3. **`AdmissionExecutor`**（服务在线 `interfaceAdmission` 与网关快照构建）
   - 入口：`checkAdmission(AdmissionCheckRequest)` 与 `collectCandidates(AdmissionCandidatesRequest)`（按去重 `Set<TypeOperation>` 批量收集候选分支）。
   - 语义：配置完整性校验（20071）优先于 `NO_ROLE`；核验父子结构合法性；仅评估或保留可下推 CEL 条件（显式区分无条件、公共条件与内联条件，见 [§7.2](#s7-2-inline-condition)），跳过互斥与资源树闭包。

### 3.3 缓存与读源统一治理

- 所有查询侧缓存统一收口在共享内核，写路径继续经 `@PermissionChange` 按目录失效：
  - `EFFECTIVE_ROLES`、`ROLE_MUTEX_RULE` → `SubjectResolver`
  - `TYPE_VALUE`、`TYPE_CODE` → `TypeResolutionService`（单点查询与引擎查询路径批量解析 `batchResolveTypeValuesCached`/`batchResolveTypeCodesCached` 走缓存；普通 `batchResolveTypeValues`/`batchResolveTypeCodes` 维持 DB 新鲜读以保写锁新鲜度，见 Q-084 与 [§3.4](#s3-4-engine-landing)）
  - `CONDITION_RULES` → `PolicyEvaluator`
  - `ROLE_PERM_SNAPSHOT` → `FactStore`（仅 `ScopeAndResourceExecutor` 按 `ReadMode.CACHED_SNAPSHOT` 消费）
- `DecisionExecutor` 与 `AdmissionExecutor` 授权行直接按 `(roleIds, operationPermissionIds, [resourceIds])` 精确查库；`AssociationFilter` 收口资源关系过滤逻辑。
<a id="s3-4-engine-landing"></a>

### 3.4 落地口径（T-ACCESS-173）

- **包结构**：`engine.kernel` 承载共享内核（`EngineKernel` / `RunContext` 与六个组件）和各执行器共用的词汇类型；`engine.executor` 承载三个执行器及各自的强类型请求/结果；`engine.query` 只保留判定面薄门面 `QueryGate`。装配集中在 `EngineConfiguration`（内核一个 Bean，三个执行器各一个 Bean）。单入口混批执行器及其协议类型、混批校验矩阵整删，退役锁在 `QueryBoundaryArchitectureTest`。
- **读取来源与评估口径在入口上固定**：`DecisionExecutor.check` 的授权行按「角色 × 操作 ID × 资源实体」分类型级与实例两个阶段精确查库（类型级阶段保留即短路，不执行实例阶段），主资源上下文的父权限判定同样取自该次请求的精确查库；`listAccessibleResources` 固定读 `ROLE_PERM_SNAPSHOT` 并完整评估（先条件、后权限互斥）；`listRawFacts` 只读取不评估，`ReadMode` 必须显式给出（唯一调用方 `checkCanGrant` 固定 `FRESH_DB`；本节原稿的「是否评条件/互斥」开关未落地——该调用方要的就是存储形态的原始行，保留开关只会把混批壳的可组合维度带回来）；`queryScopes` 的父权限判定与范围授权读取同一份授权清单，来源由请求的 `ReadMode` 指定。请求里没有可组合的「读哪里、评不评」开关。
- **query-scopes 读取来源（2026-12-09 拍板）**：端点固定传 `ReadMode.CACHED_SNAPSHOT`，父权限判定与范围授权两步读同一份快照。撤权经事务提交后的缓存失效生效；广播丢失时存在最长一个快照 TTL（10s）的窗口，期间 `query-scopes` 仍返回范围而 `auth/check` 已返回拒绝。无角色与主资源权限判定未通过在执行器结果里分为 `NO_ROLE` / `NO_PERMISSION`，线格式上同为整体 `NO_PERMISSION` 加全 `DENIED` 分组；主体有角色但没有任何授权行时按主资源权限判定未通过处理。
- **准入**：操作定义缺失的配置完整性校验（20071）先于 `NO_ROLE`；在线判定 `checkAdmission` 按当前环境评估本行条件，候选收集 `collectCandidates` 只核授权结构与条件规则可用性、完整保留条件身份；两者都不执行权限互斥与资源树闭包。条件求值经内核的 `ConditionEvaluator` 端口（实现为领域条件评估器，T-ACCESS-175 起求值走 `perm-common` 共享 CEL 运行时）；候选收集随结果携带带条件行的编译结果（T-ACCESS-176），供准入快照给出可下发属性并下发规范化文本，执行器不接触条件存储。
- **缓存收口**：`EFFECTIVE_ROLES` / `ROLE_MUTEX_RULE` 由 `SubjectResolver` 消费，`CONDITION_RULES` 由 `PolicyEvaluator` 消费，`ROLE_PERM_SNAPSHOT` 由 `FactStore` 消费；引擎查询路径上的类型码批量解析经 `FactStore` 调用缓存批量入口，能力包内的单点类型解析仍由 `TypeResolutionService` 读写 `TYPE_VALUE` / `TYPE_CODE`。查询侧缓存读取入口（含 `ROLE_PERM_SNAPSHOT`）只允许 `engine.kernel` 调用（架构测试缓存入口锁），查询缓存与请求内去重不再散落在执行器之外。
- **执行框架**：每次调用经 `EngineKernel.execute` 打开一个运行态——结构校验零权限 I/O、固定评估时刻、调用方上下文边界先于任何权限读取、单次预算与观测线——结束时无论成败都输出冲突证据、执行摘要日志与终态指标后释放；运行中的技术故障包装为 `QueryExecutionException`，不伪装成拒绝或半批结果。

---

## 4. 主体、组织、角色与本地投影（`user` + `org` + `role` + `projection`）

<a id="module-3-subject-org-role"></a>

### 4.1 本地投影减法与统一级联清理

1. **取消 `resource_entity(MENU)` 逐行投影**：菜单管理与访问控制统一走类型级 `MENU:*` 门禁（`menu/create|update|delete` 门禁由实例级改为类型级），不再在 `resource_entity` 表维护菜单树镜像。菜单写接口保留 `SYS_MENU` 树写锁，该锁只保护菜单树自身、不与其他树锁同事务出现，因此退出跨库锁序（[§4.3](#s4-3-lock-order)）。
2. **统一投影清理领域服务 `ProjectionCleanupDomainService`**：凡软删 `USER`、`ORG`、`ROLE` 本地投影实体，同事务统一执行：
   - 软删对应 `resource_entity` 投影行；
   - 回收指向该 `resource_entity_id` 的资源行足迹：软删指向它的 API 映射行（所属服务的准入快照配置代次同事务递增）与目标侧授权行及其 `depend_on` 子权限（行上内联条件随行消亡），递增受影响角色 `role_grant_version`；这段序列经统一资源删除入口的共享方法 `ResourceDeletionDomainService.recycleResourceFootprint` 执行（[§5.1](#module-4-resource)，T-ACCESS-178），目标侧授权经授权事实门面软删、递增随门面同事务完成（[§6.1](#s6-1-grant-version)）；
   - 删角色时同事务软删 `user_role` 绑定行与该角色持有的全部 `role_resource_permission` 行；
   - 登记受影响角色、用户与服务的缓存失效。
3. **停用/删除租户用户同步吊销原生会话**：`UserWriteAppServiceImpl` 停用与删除事务提交后立即执行 `StpUtil.logout(userId)`，防止已登录会话在 TTL 内继续访问白名单/自服务接口。

落地口径（T-ACCESS-170）：

- 清理入口为 `ProjectionCleanupDomainService` 的 `cleanupUserProjections` / `cleanupSubjectUserProjections` / `cleanupOrgProjection` / `cleanupRoleProjections`，调用方分别为 `UserWriteAppServiceImpl.deleteUser`（本地租户用户）、`UserManageAppServiceImpl.deleteUsers`（外部主体：主体行与 `user_role` 绑定行由调用方软删，本服务回收目标侧授权并软删 USER 投影行）、`OrgWriteAppServiceImpl.deleteOrg`、`RoleManageAppServiceImpl.deleteRoles`（最终级联删除集），以及外部主体与外部角色的同步删除清理（`AbstractUserSyncAppServiceImpl`、`AbstractRoleSyncAppServiceImpl`，见本条末），事务与锁由调用方声明：回收目标侧授权的调用方先取主体事务锁、再取 `RESOURCE_ENTITY` 锁，两把锁都先于入口内首次读取，与授权写入口（`PermissionGrantAppServiceImpl`）互斥。目标侧回收按固定顺序执行：按投影行 id 定位投影资源行 → 删角色时先同事务软删指向它的 `user_role` 绑定行 → 回收被删角色（组织为容器角色）持有的授权行 → 回收投影行足迹（软删指向投影行的 API 映射行 → 软删授权行及其 `depend_on` 子权限；子权限只能挂在顶层主权限下，展开一层即完整；行上内联条件随行消亡）→ 软删投影行；盘点与软删行数不一致抛 `PERMISSION_NOT_FOUND` 整体回滚。投影行足迹不在本服务编排：资源删除、投影清理与类型删除的 TYPE_DEFINITION 投影级联都调用统一资源删除入口的共享方法 `ResourceDeletionDomainService.recycleResourceFootprint`（[§5.1](#module-4-resource)），由它统一盘点映射行与服务编码、软删映射行、经授权事实门面的 `recycleGrantsOnResources` 回收授权行并返回受影响角色；各路径只把返回的角色与服务编码并入自己的失效登记（T-ACCESS-178，原「投影清理与资源删除各自调用两个回收入口」的编排已由共享方法取代）。缓存失效经 `PermissionChangeContext` 登记，由 `@PermissionChange` 切面在提交后执行。外部同步通道（`AbstractUserSyncAppServiceImpl`：`abstract-user/sync` 的 `DELETE` 与 `abstract-user/full-sync` 的缺失差异校准）不产生本地投影行，删除外部主体时同样经 `cleanupSubjectUserProjections`：主体行与 `user_role` 绑定行由调用方软删，本服务回收目标侧授权并软删 USER 投影行，与经管理入口删除得到同一业务结果。角色同步通道（`AbstractRoleSyncAppServiceImpl`：`abstract-role/sync` 的 `DELETE` 与 `abstract-role/full-sync` 的缺失差异校准）删除角色时同样经 `cleanupRoleProjections`：角色行由调用方软删，本服务回收指向它的 `user_role` 绑定行、角色持有的授权行与 ROLE 投影行上的目标侧授权并软删投影行，清理内容与经管理入口删除角色一致；此前只回收角色持有的授权行，绑定行与投影行残留（Q-095 的角色版，T-ACCESS-171）。单条 `DELETE` 在目标角色仍有有效子角色时按 `CHILDREN_EXIST`（`DEPENDENCY_MISSING`）拒绝、不推进版本——父角色被删而子角色留存会让子角色的 ROLE 投影父链断裂；全量缺失差异校准同样执行补集判定（`descendants(softDeleteIds) − softDeleteIds` 非空时整单按 `DEPENDENCY_MISSING` / `CHILDREN_EXIST` 拒绝，父与子同在缺失集中一起删除时放行）。两个通道的入口都带 `@PermissionChange`，失效登记由统一清理完成。主体同步入口在服务身份与白名单校验之后、入口内首次读取主体事实之前取主体事务锁；只有真正删除时（单条 `DELETE`，或全量缺失差异校准的待删集非空）才取 `RESOURCE_ENTITY` 锁（主体同步在主体事务锁之后，角色同步在 `ABSTRACT_ROLE` 树写锁与主体事务锁之后；都先于清理自身的首个读取与写入）——取锁前的读取由入口已持的锁保护，授权写入口不改主体行、角色行与同步元数据，晚取锁不会读到被授权写入口改写的事实；不删除的同步不与授权写入口互斥（[Q-095](../pending-problems.md#q-095)，T-ACCESS-171；原「只软删 `abstract_user` 行、不经该服务」的口径已由统一清理取代）。
- 会话吊销经 `PermissionChangeContext.markLogoutUsers` 登记，`@PermissionChange` 切面在事务提交后逐个调用 `StpUtil.logout`；事务回滚不登出，单个用户登出失败只告警、不阻断其余用户登出与缓存失效。经 `updateUser` 资料编辑入口把状态改为停用同样登记。

### 4.2 组织与角色模型规范化

1. **`sys_user_org` 增加 `tree_config_id BIGINT NOT NULL`**：
   - `single_assoc` 与 `is_primary` 直接在 `(tenant_id, user_id, tree_config_id)` 维度校验与约束（默认树 `is_primary = true` 唯一部分索引 `uk_user_org_primary (tenant_id, user_id) WHERE is_primary = true AND delete_flag = 0` 兜底，非默认树不写 `is_primary = true`），不再靠展开整棵默认树反查。
   - 落地口径：`tree_config_id` 在关系写入时由 `OrgTreeConfigDomainService.resolveTreeConfigs` 解析为组织所属树配置，列非空且无默认值，游离组织整批拒绝 `ORG_TREE_ROOT_NOT_RESOLVED`；`single_assoc` 按树计数——用户在该树「已有组织归属数 + 本次新增数」超过 1 整批拒绝 `ORG_SINGLE_ASSOC_VIOLATION`，岗位关系不计入；非默认树关系行 `is_primary` 恒为 false，`user-org/set-primary` 的目标组织不属于默认树拒绝 `PRIMARY_MUST_BE_IN_DEFAULT_TREE`；`user-org/assign` 的 `primaryOrgId` 既不在 `orgIds` 也非用户已有关系时拒绝 `USER_ORG_RELATION_NOT_FOUND`。快照一致性由写入口守卫保证：组织不可跨树移动、树根不可重叠、默认树改根先受身份目录归属损失判定约束；改根后被移出范围内存在成员关系（默认树与非默认树同款）、或树配置树下存在成员关系时拒绝 `ORG_TREE_MEMBERS_EXIST`（成员归属快照守卫，[Q-093](../pending-problems.md#q-093) 与 [Q-094](../pending-problems.md#q-094) 收敛）；`org-tree-config/update` 将 `single_assoc` 由 `false` 收紧为 `true` 时，在既有 `SYS_ORG` 锁内检查该树是否已有用户持有超过 1 条非岗位（`org_type <> 2`）组织归属，存在则拒绝 `ORG_SINGLE_ASSOC_VIOLATION`（10106）。
2. **收紧 `sys_org` 表结构**：
   - `sys_org.org_type` 改为强约束 `SMALLINT NOT NULL CHECK (org_type IN (1, 2))`（`1=组织/部门`，`2=岗位`），淘汰混用 `"1"/"2"/"ORG"/"POSITION"` 的等价判定逻辑。
   - 删除全仓零写入的死列 `sys_org.path` 及无效索引 `idx_org_path`。
3. **清理遗留角色类型**：
   - 彻底移除已退役的 `GROUP_ROLE` 枚举、种子、分支与旧行兼容逻辑。
   - 冻结未定稿的 `PERSONAL` 手工创建入口（待未来明确定义生命周期时再另行立项）：`abstract-role/create` 拒绝 `ROLE_TYPE_MISMATCH(20022)`，类型码与类型值两层判定；更新、移动、删除与分配不受影响。

### 4.3 跨存储锁序（沿用现行权威规范）

<a id="s4-3-lock-order"></a>

严格沿用 [redis-transaction-locks.md](redis-transaction-locks.md#subject-lifecycle-lock) 已采纳的业务锁序（`SYS_MENU` 树写锁保留为只保护菜单树自身的单表锁，不再与 `resource_entity` 写同事务，退出该序），**不另起新锁序**：

```text
SYS_ORG → ABSTRACT_ROLE → 主体事务锁（PG 咨询锁） → RESOURCE_ENTITY
```

- 每个写入口仅获取自身所需子集，且必须严格遵守上述相对顺序；
- 凡已持有 `RESOURCE_ENTITY` 锁的入口，禁止反向申请更高序锁；对 `abstract_role`、`sys_org` 等低序表的写入须以取锁阶段已按序持有对应树写锁为前提——先取 `ABSTRACT_ROLE` 再取 `RESOURCE_ENTITY` 的 `deleteRoles` 在持锁期间软删 `abstract_role` 合规，只持 `RESOURCE_ENTITY` 的授权写入口不得更新低序表行（授权乐观锁版本迁入独立表 `role_grant_version`，见 [§6.1](#s6-1-grant-version)）；
- 全部批量 `FOR UPDATE` 查询必须带 `ORDER BY id` 防止同表行锁死锁；
- 修正 `RoleManageAppServiceImpl.deleteRoles`：将 `RESOURCE_ENTITY` 锁的获取位置移动到 `softDeleteRoleResources` 等一切 `resource_entity` 写操作之前（紧随 `ABSTRACT_ROLE` 锁与主体事务锁之后），消除跨系统死锁环。

---

## 5. 资源管理、资源关系、服务集成与自动授权（`resource`）

<a id="module-4-resource"></a>

### 5.1 统一资源删除入口：`ResourceDeletionDomainService`

合并管理面删除、单条外部同步 `DELETE`、全量同步漂移删除与删除 `ServiceConfig` 四条清理路径，统一经 `ResourceDeletionDomainService.deleteResources(tenantId, targetIds, actorId)` 在持有 `RESOURCE_ENTITY` 锁的事务内执行：

```text
待删资源 ID 集合
  ▼
1. 迭代展开全量波及集：子孙节点 ∪ EXCLUSIVE 专属子资源
2. 批量软删 resource_entity 与指向它们的 API 映射行
3. 批量软删 resource_association（主资源侧 + 专属子资源侧）
4. 批量软删关联授权行（MANUAL / AUTO_DEP / BOOTSTRAP_SEED）并级联软删其 depend_on 子权限
5. 收缩依赖声明与编译图，并同事务重算受影响角色的 AUTO_DEP
6. 递增受影响角色的 role_grant_version（同属 RESOURCE_ENTITY 锁域）
7. 统一登记 PermissionChangeContext（受影响角色与服务路由失效）
```

删除 `ServiceConfig` 时同步清理该服务名下的 `service_manifest_sync`、`permission_dependency_declaration`、`resource_dependency` 并触发受影响角色 `AUTO_DEP` 重算。

落地口径（T-ACCESS-171）：

- 入口为 `ResourceDeletionDomainService`：`expandDeletionScope`（只读展开波及集，供管理面先对全集做 SYNC 类型级联守卫）与 `deleteResources`（执行级联并返回实际软删的资源 ID 全集）。子孙查询是递归 CTE，一次取全后代；迭代只沿 EXCLUSIVE 专属子资源的嵌套链前进，不对大子树逐层追问。树子孙不按类型过滤：跨类型父子边被全部写入口拒绝，只能来自绕过写入口的直写，这类后代随根资源一并软删。SYNC 类型级联守卫（20055）只在管理面 `remove` 上判定；同步通道（全量漂移删除、接口同步与服务删除的孤立资源清理）不做该守卫。
- 调用方：管理面 `ResourceManageAppServiceImpl.deleteResources`、单条同步 DELETE 与全量漂移删除（`ResourceEntitySyncAppServiceImpl`）、接口同步 FULL 的孤立资源清理与服务删除的孤立 API 资源清理（`ResourceSyncHandlerImpl`）。主体与类型投影行的资源行软删仍走 `ProjectionCleanupDomainService` 与类型删除路径，不经 `deleteResources`；三者的足迹回收同经本入口的共享方法（见下）。资源行软删的允许位置由架构测试 `ResourceSoftDeleteBoundaryTest` 双向锁定。
- 写入顺序：回收资源行足迹（共享方法，见下一条；服务路由与待软删映射行的盘点在其中先于首个写入）-> 软删资源行 -> 软删关系行 -> 收缩依赖声明与编译图 -> 重算 AUTO_DEP。实际顺序与上图步骤 2/3/4 的书写顺序不同：足迹回收（映射行与授权行）整体前移至资源行与关系行软删之前，两者互不依赖，这样门面的行数守卫才成立，`removeResourceAssociations` 内的关联侧授权回收只兜历史孤儿。
- 资源行足迹回收只有一处实现：`ResourceDeletionDomainService.recycleResourceFootprint(tenantId, resourceIds, deletedAt)`（T-ACCESS-178）——盘点服务路由（失效广播范围）与指向这些资源行的 API 映射行 -> 软删映射行（映射事实服务内同事务递增所属服务的准入快照配置代次，T-ACCESS-059；准入快照与在线判定组装路由只看映射行，映射行留着，被删资源的路由就仍是注册状态）-> 经授权事实门面的 `recycleGrantsOnResources` 软删授权行与 `depend_on` 子权限（门面内盘点先于授权行软删，只读授权表、不受资源行软删影响；行数与盘点不一致抛 `PERMISSION_NOT_FOUND` 整体回滚），返回受影响角色与服务编码。投影清理（[§4.1](#module-3-subject-org-role)）与类型删除的 TYPE_DEFINITION 投影级联同样调用它，不再各自调用映射行软删与授权回收两个入口；架构测试 `ResourceFootprintRecycleBoundaryTest` 经 ArchUnit 字节码扫描逐入口锁定这两个入口的生产调用点只有共享方法本身。调用约定：共享方法不取锁、不登记失效——调用方在已持 `RESOURCE_ENTITY` 锁的事务内、资源行软删之前调用（两处盘点只读映射表与授权表、不依赖资源行有效性，排在资源行软删前后都不改变盘点结果，统一在前是为三条路径同形），并把返回的受影响角色与服务编码并入自己的 `PermissionChangeContext` 登记：资源删除并入 AUTO_DEP 重算结果，类型删除并入类型级授权的持有角色。类型删除保持「先投影级联、后类型级授权行」的顺序，类型级授权行不经过共享方法。
- AUTO_DEP 重算分两轮：先按受影响实体反查角色，再把删除前盘点到的持有角色集合交物化服务重算一轮（[自动授权设计](dependency-auto-grant.md) §7 完整触发面的口径：不能等种子删除后仅按剩余资源授权反查角色）。
- 管理面删除的资源只会是 MANAGED 类型，而依赖声明只接受声明方服务独占的 SYNC 类型资源（`CROSS_OWNER`），所以管理面路径的依赖收缩实际为空操作；入口在全部通道上同形，不另设分支。
- 服务删除经 `deleteServiceDependencies`，在该服务的孤立资源删除之后执行：软删其 `permission_dependency_declaration`、`resource_dependency` 编译边与 `service_manifest_sync` 状态行，并以清理前的编译边端点定位 AUTO_DEP 重算角色。
- 删除 `ServiceConfig` 不清理其 `sync_metadata`：该表是全量同步的所有权登记兼版本屏障（契约 §19），服务删除不删除它同步进来的主体与资源；登记保留后，服务以同一编码重新登记时差异校准与旧版本拒收继续成立。同步已应用状态页（契约 §19.11）因此仍列出已删服务的 scope。
- 授权版本不单独递增：授权行经门面软删、AUTO_DEP 行经物化增删时已在同事务递增（§6.1）。

### 5.2 移除物理外键与合并类型关系表 `resource_type_relation`

<a id="s5-2-type-relation"></a>

- **移除 `resource_association` 既有物理外键**：按零物理外键原则删除 `resource_association` 对 `resource_entity` 与 `type_definition` 的物理外键约束，全部同租户目标存在性校验与软删级联由 `RESOURCE_ENTITY` 锁内领域服务统一保障。
- **结构化类型关系表 `resource_type_relation`**（替代 `type_definition.extra.associationParentTypeCodes` 与 `domain_config(SUB_PERM)`）：
  - **显式取消 `SUB_PERM` 通配 `*`（`ALLOW_ALL`）**：全部父子允许关系必须显式登记，不再支持隐式通配放行。
  - 列：`(id, tenant_id, parent_type_id, child_type_id, relation_kind, created_at, created_by)`（无物理外键）：
    - `relation_kind VARCHAR(32) NOT NULL CHECK (relation_kind IN ('ASSOCIATION_PARENT', 'SUB_PERM_CHILD'))`
    - 唯一约束 `(tenant_id, parent_type_id, child_type_id, relation_kind)`，`CHECK (parent_type_id <> child_type_id)`。
  - **语义与写守卫**：
    - 子类型自身归属/引用模式唯一由 `type_definition.association_mode`（`NONE`/`EXCLUSIVE`/`SHARED`）承载；
    - `ASSOCIATION_PARENT`：登记 `EXCLUSIVE`/`SHARED` 子类型允许归属或引用的主资源类型，写入时严格执行 `ResourceTypeOwnershipGuard` 全部父类型不变量（自定义、父类型 `association_mode = NONE`、`SYNC`、非内部投影、`EXCLUSIVE` 与主类型同来源服务），且运行时自动允许作为该主类型的授权子权限；
    - `SUB_PERM_CHILD`：登记普通子权限白名单，与 `ASSOCIATION_PARENT` 独立维护，修改子权限白名单不会放宽关联父类型约束；租户内同一对 `(parent, child, relation_kind)` 单一规则，不按业务域分叉。

### 5.3 自动授权依赖图升级与语义收敛

<a id="s5-3-dependency"></a>

- **衔接去位掩码（完整保留多目标操作语义）**：
  - `permission_dependency_declaration`：移除 `source_operation_bits`/`required_operation_bits`，改为 `source_operation_id BIGINT`（可空表示任意有效操作触发）与 `required_operation_ids JSONB`（非空正整数 ID 数组，保留单条声明指定多个目标操作的能力），同步更新 `ck_dependency_declaration_state` 检查 `compile_status = 'RESOLVED'` 时 `jsonb_array_length(required_operation_ids) > 0`。
  - `resource_dependency`（编译图展开表）：每条目标操作展开为独立边行，包含 `source_operation_id BIGINT`（可空）与 `required_operation_id BIGINT NOT NULL`；唯一索引更新为 `(tenant_id, resource_entity_id, depends_on_resource_entity_id, COALESCE(source_operation_id, 0), required_operation_id) WHERE delete_flag = 0`，彻底避免同资源对多目标操作唯一键冲突。
  - 两张表均纳入 [§2.1](#s2-1-no-bitmask) 操作删除引用守卫。
- **判环算法升级**：替换逐边全图 BFS 与递归 DFS，改为迭代式增量拓扑序判环（避免大图平方级耗时与长链栈溢出）。
- **边界收敛**：
  - `AUTO_DEP` 明确界定为「跨资源的打包隐含授权」（独立主授权 `depend_on = NULL`），不得混充父上下文数据范围（后者走 `depend_on` + `resource_association`）。
  - 资源停用（`status = 0`）时暂停其作为 `AUTO_DEP` 传播节点（启停触发受影响角色重算），与 `resource_association` 语义拉齐。
  - 维持「仅显式实例 `MANUAL` 作为种子、`scope_all` 与树继承不触发写时物化」的防写放大边界。

---

## 6. 授权管理与转授传递（`grant`）

<a id="module-5-grant"></a>

### 6.1 轻量乐观并发控制（独立版本表，零锁序冲突）

<a id="s6-1-grant-version"></a>

- **保留租户级 `RESOURCE_ENTITY` 排他锁**：`apply-grant-plan` 继续复用现行租户级 `RESOURCE_ENTITY` 锁与 [§4.3](#s4-3-lock-order) 锁序，不拆角色锁、不引入分布式读写锁。
- **独立版本表 `role_grant_version`（绝不在 `RESOURCE_ENTITY` 锁内更新 `abstract_role` 行）**：
  - 表结构：`role_grant_version(tenant_id BIGINT NOT NULL, abstract_role_id BIGINT NOT NULL, grant_version BIGINT NOT NULL DEFAULT 0, updated_at TIMESTAMPTZ NOT NULL DEFAULT now(), PRIMARY KEY (tenant_id, abstract_role_id))`（无物理外键，完全隶属于 `RESOURCE_ENTITY` 锁域）。
  - 授权页读取角色授权时一并返回当前 `grant_version`（无记录视为 `0`），提交 `apply-grant-plan` 时携带 `expectedGrantVersion`；
  - `apply-grant-plan` 在 `RESOURCE_ENTITY` 锁内执行条件递增（首次 UPSERT 或 `WHERE grant_version = #{expectedGrantVersion}`），受影响行数为 0 明确拒绝并发冲突，彻底防止页面静默覆写且不触碰 `abstract_role` 行锁；
  - **全改权入口同步递增**：除 `apply-grant-plan` 外，资源删除级联、外部同步清理、依赖重编译触发的 `AUTO_DEP` 重算、类型/操作级联清理均在同事务内递增受影响角色的 `role_grant_version`。

落地口径（T-ACCESS-171）：

- 表结构按上文落地于 `V1__init_schema.sql`，另加非负检查约束 `ck_role_grant_version_nonnegative`；读写入口为 `RoleGrantVersionDomainService`（`currentVersion` / `incrementIfCurrent` / `incrementAll`），无记录视为 0；授权事实门面按其仅依赖本包 mapper 的契约，软删授权行后直接经 `RoleGrantVersionMapper.incrementBatch` 递增归属角色版本（与 `incrementAll` 同一语句）。
- `role-resource-permission/list` 与 `apply-grant-plan` 的响应为 `RolePermissionItemsResp`（`items` + `grantVersion`）；list 在只读 `REPEATABLE_READ` 事务内读取条目与版本，二者取自同一快照。请求字段 `expectedGrantVersion` 必填且非负，缺失或负值按 DTO 校验拒绝；报文与错误码见[契约总册 §11.2/§11.4](access-service-api-contract.md)。`preview-grant-plan` 当前外层为 `PreviewGrantPlanReq{request, maxItems}`，内层 `request` 复用 `ApplyGrantPlanReq`：`expectedGrantVersion` 随 `@Valid` 级联校验必填且非负，预览不读取、不比对。[T-ACCESS-174](../tasks/T-ACCESS-174.md) 保留外层信封，把内层 `request` 换成预览专用请求记录（不含版本字段），保存请求不变；预览不返回 `versionStale`，旧版本由保存时的 `GRANT_VERSION_CONFLICT(20082)` 拦截。
- 条件递增先于计划预校验（`prevalidateGrantPlan`）：版本不一致拒绝 `GRANT_VERSION_CONFLICT(20082)`，陈旧页面提交不触发任何校验副作用；一致时递增随事务提交，预校验或执行阶段失败则随事务回滚。每次成功提交都递增版本（空计划同样递增），调用方只做相等比较、不假设步长。
- 授权行写入只存在于三个领域服务（计划执行 `PermissionGrantPlanDomainService`、自动授权物化 `AutoGrantMaterializationDomainService`、授权事实门面 `RoleResourcePermissionDomainService`），写入口边界由架构测试 `GrantRowWriteBoundaryTest` 锁定。资源删除级联、类型删除级联、投影清理与关联关系变更引起的授权行软删统一经门面 `softDeleteBatch` 按持有角色批量递增；种子落库（`seedGrants`：bootstrap 固定图与类型授权根）在有行实际写入时递增；`AUTO_DEP` 重算只对授权行真实增删的角色递增，被删角色持有的授权行回收不递增。同一事务内同一角色被多处改动时递增多次。
- 授权页前端的版本持有与冲突处理见[权限授予前端设计](frontend/permission-grant.md) §6.4。

### 6.2 授权管线拆解与墓碑精度

- 将 `PermissionGrantPlanDomainServiceImpl.prepare` 拆分为结构校验、解析装配、规则守卫、委托校验四个职责单一的内部组件。
- `TombstoneIdentity` 补全 `operationPermissionId` 维度，防止单操作墓碑误锁同资源其他合法操作。

落地口径（T-ACCESS-171）：

- 阶段划分（2026-12-08 拍板）：[T-ACCESS-171](../tasks/T-ACCESS-171.md) 先在类内完成步骤分组，将 `prepare` 收敛为编排方法，每个预检阶段对应一个类内步骤方法，按结构校验、解析装配、规则守卫、委托校验四组排列（阶段与组件的对应见[引擎实现](engine/implementation.md)「预检阶段顺序」），不改变阶段顺序与错误码优先级；待 [T-ACCESS-172](../tasks/T-ACCESS-172.md) 移除位掩码及 [T-ACCESS-175](../tasks/T-ACCESS-175.md) 移除内联条件假模板行与预览合成 ID 逻辑、消除大量过渡期耦合后，在 [T-ACCESS-175](../tasks/T-ACCESS-175.md) 正式抽离四个职责单一的独立内部组件类，避免跨越两轮大改造成双倍拆建返工（已落地：`PlanStructureValidator` / `PlanAssembler` / `PlanRuleGuard` / `DelegationVerifier`，2026-12-10）。
- `TombstoneIdentity` 的操作维度在操作位掩码存续期以操作位表达：按身份归并软删种子行的操作位，触达的非种子行操作位与之有交集才判为孪生行；操作位掩码去除后改以 `operation_permission_id` 表达（[T-ACCESS-172](../tasks/T-ACCESS-172.md)）。启动检查仍按身份分组判定，放行与拒启结论不变。

---

## 7. 条件规则与互斥冲突（`rule`）

<a id="module-6-rule"></a>

> **落地状态（2026-12-10，T-ACCESS-175 / T-ACCESS-176 / T-ACCESS-179）**：§7.1 的存储改造、`perm-common` 共享 CEL 运行时（`dev.cel:cel`，含 `cidrMatch`、长度/AST 节点数/正则程序大小上限、编译缓存、规范化与 SHA-256、部署级条件时区换算；规范化同构判定按 §7.1 接受同运算符的冗余分组，T-ACCESS-179）、编译期静态分析与前端双模式编辑；§7.2 的内联条件收归授权行（三列、五项 CHECK、两张唯一索引）、孤儿回收清除与网关准入快照显式条件身份；§7.3 全部——均已落地。候选带显式条件身份，可下发条件由网关用同一份共享运行时本地求值，不可下发条件与上下文子行回源在线判定（[契约总册 §25.2](access-service-api-contract.md#operation-admission-protocol)）。准入快照协议现为 `schemaVersion = 4`（T-ACCESS-181 随两层拆分提版，取代 T-ACCESS-176 的版本 3）：网关只认 4，与 access-service 整批切换、不留兼容期——过渡期的「兼容接收旧版 1、2、先网关后 access-service」口径已随合并快照下线。


### 7.1 Google CEL 条件引擎、存储与静态分层

<a id="s7-1-cel"></a>

- **存储、API 与共享运行时**：
  - `permission_condition` 表将原 JSON 规则列替换为 `expression TEXT NOT NULL`（存规范化后的 CEL 表达式文本，不再保留旧 `{logic, items[]}` JSON）；移除条件写请求（含 `ApplyGrantPlanReq`）中的客户端 `gatewayEvaluable` 入参，该布尔值一律由服务端编译期 AST 静态分析得出。
  - 引入 Google CEL（`dev.cel:cel`）至 `perm-common`（供 `access-service` 与 `gateway` 共享同一编译/求值引擎与纯字节级 `cidrMatch(ip, cidrList)` 自定义函数，畸形 `clientIp` 严格 fail-closed）；网关与服务端均配置表达式最大长度（如 4,096 字符）、最大 AST 节点数限制、正则程序大小限制及编译结果本地缓存，防止表达式复杂度 DoS。
  - **CEL 规范化规则**：保存前经 CEL 解析器校验语法、限制返回类型为 `bool`，并由统一格式化函数对表达式做规范化（去除首尾与多余空白、统一换行与标准字面量形态）后再落库及计算 SHA-256 哈希，确保前后端与网关语义唯一。规范化文本须与原表达式同构：在内存中直接递归比较语法树与对应节点的引用表，不看节点编号，同运算符的 `&&`、`||` 链只看操作数序列（`a && (b && c)` 与 `a && b && c` 是同一个条件），其余每个字段都参与比较，不同构即拒绝保存（T-ACCESS-179）。
- **评估上下文变量与部署级单一条件时区**：
  - 请求环境（网关与服务端共有）：`request.ip`（String）、`request.date`（String `YYYY-MM-DD`）、`request.time`（String `HH:mm`）、`request.hour`（int）、`request.dayOfWeek`（int `1..7`）；日期/时间变量按**部署级单一时区配置**（`access.condition.timezone`，不做多租户时区）由 UTC `Instant` 换算得出。
  - 主体属性（仅服务端）：`subject.userId`、`subject.typeCode`、`subject.externalId`、`subject.attrs`（Map）。
  - 资源属性（仅服务端）：`resource.typeCode`、`resource.code`、`resource.attrs`（Map）。
- **编译期静态变量分析自动判定 `gateway_evaluable`**：
  - 仅引用 `request.*` → 自动置 `gateway_evaluable = true`（可下发 Gateway 本地重评）；
  - 引用任意 `subject.*` 或 `resource.*` → 自动置 `gateway_evaluable = false`（网关标不可本地求值，走回源/业务最终检查）；
  - 语法错误、未声明变量、超复杂度上限或返回类型非 `bool` → 写入直接拒绝（`CONDITION_RULES_INVALID` 20031）；实时校验接口 `permission-condition/check-expression` 对同一原因返回 `valid=false` 加 `reason`，不落库（[契约总册 §15.1](access-service-api-contract.md#contract-section-15-1)）。
- **前端双模式编辑**：基础模式保留可视化表单（日期、时间、星期、IP 白/黑名单）自动生成 CEL；高级模式提供带变量提示的表达式输入框与后端实时语法/下推属性校验接口。落地形态为共享组件 `ReCelConditionEditor`（权限条件页表单与授权弹窗内联条件区共用，T-ACCESS-176）：基础模式的条件项用同一个逻辑（全部满足／任一满足）连接，生成文本与服务端规范化文本同形，保存后能原样解析回表单（互转逻辑在 `@/utils/cel-basic-rules`）；落不进基础模型的表达式留在高级模式按文本编辑；高级模式经 `check-expression` 实时校验并显示服务端派生的可下发属性。旧 JSON 规则编辑器已删除。

### 7.2 内联条件收归授权行与网关快照显式条件身份

<a id="s7-2-inline-condition"></a>

- `permission_condition` 表仅存储可复用的公共条件模板，移除 `source` 列（淘汰 `INLINE` 假模板行、预览期负数合成 ID 及各删除路径的孤儿条件回收代码）。
- `role_resource_permission` 新增三列：`inline_condition TEXT`、`inline_condition_hash CHAR(64)`（规范化 CEL 文本的 SHA-256）、`inline_gateway_evaluable BOOLEAN`：
  - **完整数据库不变量约束**：
    1. 二选一互斥：`CHECK (condition_id IS NULL OR inline_condition IS NULL)`；
    2. 三列同步联动：`CHECK ((inline_condition IS NULL AND inline_condition_hash IS NULL AND inline_gateway_evaluable IS NULL) OR (inline_condition IS NOT NULL AND inline_condition_hash IS NOT NULL AND inline_gateway_evaluable IS NOT NULL))`；
    3. 有条件不可转授：`CHECK ((condition_id IS NULL AND inline_condition IS NULL) OR can_grant = false)`；
    4. 子权限不可带条件：`CHECK (depend_on IS NULL OR (condition_id IS NULL AND inline_condition IS NULL AND can_grant = false))`；
    5. 扩展 `AUTHORITY_ROOT` 约束：同步要求 `condition_id IS NULL AND inline_condition IS NULL`。
  - **两张唯一索引语义**：
    - `uk_role_resource_permission_manual_direct`（`MANUAL` 直接授权）：维持忽略条件列语义（同一角色 + 资源/范围 + 操作 + 父权限至多一条有效 `MANUAL` 行，公共/内联条件为其可变属性）；
    - `uk_role_resource_permission`（含 `AUTO_DEP`）：纳入 `(..., COALESCE(condition_id, 0), COALESCE(inline_condition_hash, ''))`，公共模板按 `condition_id` 去重，内联条件按规范化 `inline_condition_hash` 直传并去重；授权行软删时内联条件随行消亡。
- **网关准入快照显式条件身份（阻断 `conditionId=null` 误放行）**：
  - `InterfaceAdmissionCandidatesResp.OperationCandidateEntry`（两层拆分前为 `InterfaceAdmissionSnapshotResp.OperationCandidateEntry`）增加显式 `conditionKind`（`UNCONDITIONAL` / `MANAGED` / `INLINE` / `CONTEXT_DEFERRED`）与 `conditionExpression`（CEL 文本），快照顶层单源携带部署级条件时区 `conditionTimeZone`（不在线格式冗余下发网关不消费的 `inlineConditionHash`，同要求同类别的不可下发内联条件合并为一条回源占位）；
  - 组装器对 `fact.hasCondition()`（公共条件或内联条件任一非空）均不得输出 `UNCONDITIONAL`；`InterfaceAdmissionMatcher` 严格按 `conditionKind` 分流，**禁止再用 `conditionId == null` 判定无条件放行**；`MANAGED`/`INLINE` 且 `conditionExpression` 为空（`gatewayEvaluable = false`）时一律走 `FALLBACK` 回源；带条件文本的用共享 CEL 运行时在网关本地求值（`request.ip` 取网关观测的客户端地址，时间类变量按快照单源下发的 `conditionTimeZone` 换算，缺失或非法按配置故障 503），本地未通过不构成通过分支。快照协议提版（T-ACCESS-176 落地时为 `schemaVersion = 3`；T-ACCESS-181 随两层拆分提版至 4，网关只认当前版本）。

### 7.3 互斥冲突即时失效

- 涉及 `ROLE_MUTEX` 的规则写入口经 `@PermissionChange` 即时失效 `ROLE_MUTEX_RULE` 缓存并通知网关：规则按租户单键缓存，提交后清该租户键并按租户级广播（`PermInvalidateEvent.tenantWide`，网关整租户清理快照）；纯 `PERM_MUTEX` 变更判定直读库、准入快照不含权限互斥，只登记可见范围清理，不广播网关。
- `PERM_MUTEX` 与 `operation_permission_id` 对齐，按 `resource_type` 作用域精确匹配：两端操作必须均存在且同属一个资源类型（否则 20027），资源类型由服务端按两端操作推导落库（请求显式传入时须一致），判定只对该类型资源上的授权生效（[契约总册 §15.2](access-service-api-contract.md#contract-section-15-2)）。
- `ROLE_MUTEX` 维持强阻断 `BLOCK_BOTH` 行为（可选 `AUDIT_ONLY` 模式待新一代租户审计体系一并设计）。

---

## 8. 认证、OAuth2、多租户与自举（`auth` + `tenant` + `bootstrap`）

<a id="module-7-auth-tenant-bootstrap"></a>

### 8.1 OAuth2 / OIDC 标准化（按租户独立 Issuer 路径）

<a id="s8-1-oauth2"></a>

- **两套认证职责边界**：
  - **Sa-Token + HttpOnly Cookie**：继续承担平台与租户管理台的浏览器双身份会话认证与网关会话校验（保留 [browser-session-authentication.md](browser-session-authentication.md) 隔离模型）。
  - **Spring Authorization Server（SAS）**：承担标准外部 OAuth2 / OIDC 协议层，按租户提供独立 Issuer 路径（对齐 Keycloak Realm 模式，完整保留现行「租户内 `client_id` 唯一、跨租户可同名」模型）：
    - 标准端点：`/oauth2/{tenantCode}/.well-known/openid-configuration`、`/oauth2/{tenantCode}/jwks`、`/oauth2/{tenantCode}/authorize`、`/oauth2/{tenantCode}/token`、`/oauth2/{tenantCode}/revoke`、`/oauth2/{tenantCode}/introspect`、`/oauth2/{tenantCode}/userinfo`；
    - 协议能力：`authorization_code` + PKCE、`client_credentials`、`refresh_token` 验密轮换与撤销、OIDC `id_token`（淘汰不安全的 `password` 授权模式）；
    - RFC 6749 要求的 `GET` 与 `application/x-www-form-urlencoded` 端点显式登记为 [project-rules.md](project-rules.md)「全 POST+JSON」的协议例外。
- **路由、SPA 与桥接集成契约**：
  - **Gateway 与拦截器**：Gateway 新增 `/oauth2/**` 路由转发至 `access-service` 并加入白名单；前端 SPA 授权同意页路由从 `/#/oauth2/authorize` 迁至 `/#/oauth2/consent`（前端为 hash 路由模式），SAS 自定义 `consentPage` 重定向到同意页。
  - **租户上下文与客户端映射**：自定义 `RegisteredClientRepository` 从当前请求路径 `{tenantCode}` 解析 `tenantId` 后按 `(tenant_id, client_id)` 查库；`/api/access/oauth2/client/**` 客户端管理接口保留并维护 `sys_oauth2_client` 全字段到 `RegisteredClient` 的映射。
  - **Sa-Token 桥接、Cookie 通道与 `client_credentials` 主体**：
    - 租户浏览器认证 Cookie（`__Host-am-tenant` / `am-local-tenant`）由 `SameSite=Strict` 调整为 `SameSite=Lax`（平台运营 Cookie `__Host-am-platform` / `am-local-platform` 维持 `SameSite=Strict` 不变；业务 `/api/` 写接口仍由 `POST + Origin + X-AM-Browser-Request + X-AM-Session` 完整防护）；
    - Gateway `BrowserSessionFilter` 仅对 `/oauth2/{tenantCode}/authorize`（授权码 `GET` 入口与同意 `POST` 提交）保留并透传租户认证 Cookie 至 `access-service`（继续剥离平台 Cookie；对 `/token`、`/revoke`、`/introspect`、`/jwks`、`/userinfo` 等非交互端点照旧剥离全部认证 Cookie）；
    - SAS 授权码交互与同意页通过轻量 Spring Security `AuthenticationFilter` 从透传的租户 Cookie 桥接当前租户浏览器 Sa-Token HttpOnly 会话（拒绝跨租户会话及未完成强制改密的会话）；同意页通过只读 POST+JSON 端点（如 `POST /api/access/auth/oauth2/consent-info`）凭当前租户浏览器会话加 `clientId`/`scopes` 获取 `{tenantCode, clientId, clientName, scopes[]}` 用于展示与拼接 `/oauth2/{tenantCode}/authorize` 提交地址；同意页 `POST` 提交经 SAS 内置 CSRF token 配合同源 `Origin` 校验防伪造；
    - `client_credentials` 令牌无终端用户主体，签发 `sub = client_id` + `subject_type = SERVICE` + `tid = tenantId`，对接对应服务主体身份参与鉴权。
  - **SAS 持久化与生命周期安全语义**：
    - `OAuth2AuthorizationService` 与 `OAuth2AuthorizationConsentService` 持久化到 PostgreSQL/Redis（保证多实例一致及授权码/刷新令牌原子单次消费）；
    - JWT 采用 **`RS256`** 非对称签名与**平台级共享多 `kid` 密钥对**（私钥经环境变量或 PEM 文件注入、不落库，按多 `kid` 平滑轮换；各租户靠独立 `iss` 与 `tid` claim 严格隔离，不可跨租户串用），claims 含 `iss`/`sub`/`aud`/`exp`/`iat`/`jti`/`scope`/`tid`/`se`（`session_epoch`）/`cv`（`credential_version`）；
    - 保留**访问令牌即时撤销**（Redis `jti` 黑名单 + `/introspect` 联动）、**refresh token 链绝对期限**（自定义 `chain_iat`/`chain_exp` 校验阻止无限续期）、以及资源校验链对**用户活跃态 + 客户端活跃态 + `session_epoch` + `credential_version`** 的全量检查；
    - 租户 `sys_user` 新增 `credential_version BIGINT NOT NULL DEFAULT 1`（改密/重置密码时递增，替代截取 BCrypt 盐前缀）；原生 Sa-Token 会话同步在 `TenantSessionStamp` 与 `TenantAccessGuard` 增加 `credential_version` 校验。
  - **框架版本前置**：接入前锁定 Spring Boot 4 对应的 Spring Authorization Server 正式兼容版本与依赖坐标。

**落地口径（T-ACCESS-183）**：协议面已按本节落地，端点、令牌声明与各项安全语义的行为细则见[契约 §6.1.6](access-service-api-contract.md#contract-section-6-1-6)，部署配置见[部署基线 §6](../ops/deployment.md#oauth2-protocol-endpoints)。与上文的订正与已确认的口径：

- 授权记录与同意记录都持久化到 PostgreSQL（撤销黑名单在 Redis），多实例一致。
- 当前 Spring Authorization Server 版本（7.0.7）对协议端点整体不启用 CSRF 校验，「同意页 `POST` 提交经 SAS 内置 CSRF token 防伪造」不成立：同意页提交的防伪造（如同源 Origin 校验）由 T-ACCESS-184 自行实现并验收。
- 刷新时的客户端认证按 RFC 6749 §6：机密客户端必须带密钥，公开客户端凭 `client_id` + `refresh_token`（2026-12-15 确认；手写端点「刷新不要求客户端认证」的偏差不带到协议面）。
- 凭据被别的客户端使用时的处置有意不同：授权码被别的客户端拿去兑换即作废（授权码已经泄露）；刷新令牌不属于发起请求的客户端时只拒绝、不作废——换一个客户端身份本来就用不了它，作废只会让一次误用迫使用户重新授权（2026-12-15 确认）。
- `redirect_uri` 或 `code_verifier` 不匹配的兑换被拒但不消费授权码，与手写端点不同：授权码 5 分钟有效、`code_verifier` 不可猜测、令牌端点有限流（2026-12-15 确认）。
- 同意按「客户端 + 用户」记住；撤回同意的入口（已授权应用清单与撤回）并入 T-ACCESS-184，撤回同时作废该客户端为当前用户签发的授权。

### 8.2 网关内部身份签名升级非对称签名

<a id="s8-2-gateway-sign"></a>

- 废弃全网共享的对称 HMAC 密钥 `ACCESSMESH_SIGNATURE_SECRET`。
- Gateway 独占 **`Ed25519`** 私钥签发短时内部身份凭证（支持多 `kid` 公钥平滑轮换，Java 21 原生 JCA 零重型依赖），下游业务服务与 `access-service` 仅配置对应公钥验签。
- 签名载荷覆盖：`tenantId | userId | subjectType | targetService | httpMethod | normalizedPath | clientIp | exp`：
  - **`normalizedPath` 共享规范化函数**：在 `perm-common` 提供唯一路径规范化工具，Gateway 与全部下游服务共用同一实现（统一剥离查询串、剥离路径段矩阵参数 `;...`、折叠重复斜杠、拒绝含 `..` 穿越段、统一尾斜杠与百分号解码归一化规则），杜绝两侧验签误拒或匹配分裂；
  - **`clientIp`**：取网关可信重建后的客户端 IP（缺失时固定为空串占位参与签名）。
- **落地口径（T-ACCESS-180；线格式与配置的权威见 [Gateway 服务设计](services/gateway.md#gateway-identity-credential)）**：
  - 凭证经三枚头下发：`X-User-Signature`（Ed25519 签名，Base64URL 无填充）、`X-Signature-Expires-At`（秒级 Unix 时间）、`X-Signature-Key-Id`（`kid`，`[A-Za-z0-9._-]{1,64}`）。签名域 = 域前缀 `accessmesh-gateway-identity-v1` 与八元组逐字段按「UTF-8 字节长度:字节」成帧拼接，字段边界不依赖分隔符。
  - 配置：Gateway `gateway.signature.{active-kid,private-key,time-to-live}`（有效期默认 60 秒；环境变量 `ACCESSMESH_SIGNATURE_ACTIVE_KID` / `ACCESSMESH_SIGNATURE_PRIVATE_KEY`）；下游 `perm.signature.{public-keys,target-service}`（access-service）与 `perm.client.signature.{public-keys,target-service}`（Starter 接入方），公钥清单取环境变量 `ACCESSMESH_SIGNATURE_PUBLIC_KEYS`。租户、用户、主体类型三枚身份头的头名与下游可接受的有效期上限（300 秒）是协议常量（`perm-common` 的 `GatewayIdentityCredential`），不提供配置——头名可配或上限各处不同，都会让下游验签失败。私钥或公钥未配置时 Gateway 与 access-service 启动失败；Starter 未配公钥时对携带身份头的请求 fail-closed 拒绝。
  - 规范化细则：只解码非保留字符 `A-Z a-z 0-9 - . _ ~`，其余一律输出为大写十六进制转义（`%2F`、`%3B` 不升格为分隔符）；矩阵参数按**原始** `;` 切，`%3B` 视为数据。
  - 入口层次：Gateway 之前另有 Sa-Token 1.46 防火墙（默认开启）先行拒绝含 `..`、`;`、`//` 与编码分隔符的路径（HTTP 200 + 文本「非法请求」）；网关的路径规范化过滤器（HTTP 400）是其后的第二层。T-ACCESS-180 让 `WhitelistFilter`、`OAuth2PassthroughFilter`、`SignatureEnrichFilter` 先消费规范化结果；其余按路径放行的匹配——`PermissionFilter` 的准入路由匹配、浏览器会话入口分类、M2M 凭证通道端点、强制改密期放行（网关），匿名公开路径判定、平台端点与 M2M 判定、凭证白名单、浏览器会话入口分类（access-service）——已随 T-ACCESS-181 统一改用共享 `normalizedPath`（承接 [Q-104](../pending-problems.md#q-104)、[Q-105](../pending-problems.md#q-105)）。防火墙按框架默认生效并作为已接受的边界，不另行配置。

### 8.3 Flyway 基线与新租户标准初始化

<a id="s8-3-flyway-template"></a>

- 引入 **Flyway** 管理 PostgreSQL DDL，以 `access-service/src/main/resources/db/migration/V1__init_schema.sql` 作为唯一权威 DDL 编辑源（首个正式版本发布前允许重写 `V1`，发布后严禁改写已发布迁移文件）；容器测试 `ItInfra` 与 `AccessServiceSchemaPostgresTest` 统一切换为 Flyway 初始化。
- 新租户初始化保留「标准基线 SQL 函数 + 参数化固定图可重入初始化」；因项目尚未上线且无存量老租户，**本轮不提前建设 `sys_tenant.baseline_version` 与老租户增量升级状态机**，待首个正式版本发布前确有存量租户滚动升级需求时再行立项。

### 8.4 租户门禁云原生化与认证限流

<a id="s8-4-tenant-gate"></a>

- **去掉租户门禁对 `INFO` 与单主非集群的硬依赖（显式取代声明）**：
  - **显式取代** [tenant-lifecycle.md](tenant-lifecycle.md#redis-gate) `Redis 即时门禁` 一节中原基于 `INFO`/`run_id` 的单主进程绑定防线（已回写），原生兼容单机、哨兵、Redis Cluster 及禁用 `INFO` 命令的公有云托管 Redis。
  - **代次列拆分（消除停用/恢复同代次覆盖漏洞）**：`sys_tenant` 保留 `session_epoch`（继续仅在停用 `1→0` 时递增，维持既有会话失效语义），另新增 `gate_revision BIGINT NOT NULL DEFAULT 1`（**每次启停状态变更 `1→0` 与 `0→1` 均递增**）。
  - Redis 按单租户单 Key 存储 `access:tenant-gate:{tenantId} -> "{status}|{session_epoch}|{gate_revision}"`，带短 TTL（15~30s）。
  - **读路径与回源协议**：
    - 正常流量执行单 Key 普通 `GET`（零 Lua、零 `INFO`）；
    - Gateway 不直连 PG：遇 Key 缺失或 `BLOCKED` 时，调用 `access-service` 受控内部端点 `/internal/tenant-gate/resolve`（走内部服务认证、短超时如 500ms、单租户进程内合并并发请求），由 `access-service` 查 PG 并按 `gate_revision` 条件回填 Redis；回源超时或失败一律 fail-closed 返回 503，绝不误放行；
    - 写路径在 PG 事务内更新状态并递增 `gate_revision`（停用时同步递增 `session_epoch`），随后用不含 `INFO` 的单 Key Lua 按 **`new_gate_revision > current_gate_revision`**（严格大于）条件写入；
    - `TenantGateRepairScheduler` 维持纯 `@Scheduled` + PG `FOR UPDATE SKIP LOCKED`，**只修不一致**：巡检只把「记录存在但落后于数据库」的租户交修复流程，修复在行锁内从 PG 重读最新 `status`/`session_epoch`/`gate_revision` 后按单 Key 条件写入；键缺失是短过期时间下的常态，由读路径按需回源，巡检不重建也不续期（2026-12-06 用户确认，取代原「续期前核对一致再写入」口径；消除多 Key `READ_BATCH` Lua）。
  - **防旧快照复活替代边界**：① 部署基线要求承载门禁与会话的 Redis 实例关闭旧 RDB 快照自动恢复（或故障恢复放流量前清空门禁与会话键）；② 原生会话（`TenantSessionStamp`/`TenantAccessGuard`）核对 `session_epoch` 与 `credential_version`，OAuth2 令牌在阶段三嵌入并核对该两项、此前旧链按密码盐前缀指纹核对密码代际；③ 接受极端主从异步复制丢失最近停用写操作时最多一个短 TTL（15~30s）收敛窗口。
  - **实施口径（T-ACCESS-167 / T-ACCESS-168 阶段一评审加固落地，2026-12-06 用户确认）**：
     - 全部密码修改/重置路径（含非强制自助改密、强制首次改密、管理员重置及平台重置首管理员密码）统一递增 `credential_version`、同步账号镜像并登出该账号全部原生会话（前端改密页已自动退出跳转登录页）；`AuthTokenFilter` 在刷新 `last-active` 前完成会话与 `credential_version` 核对，旧凭据令牌直接 401 且不续期。
     - 令牌会话保存签发时的租户代次、凭据代次与强制改密标记；账号会话镜像数据库当前凭据代次，由登录与改密在用户行锁内写入。网关与 access-service 读取已加载的账号会话完成比对，不增加 Redis 往返。
     - 状态变更在租户行锁内先写预阻断记录（`BLOCKED`，带行内读到的代次），提交后按严格大于条件发布；若写入 `BLOCKED` 后数据库事务回滚，立即在回滚路径触发 `TenantGateRepairAppService` 修复该租户键，不再等待下轮定时巡检。
     - 读路径回源不持行锁，回填受同一条件约束，同代次预阻断只由持行锁的修复替换；`access-service` 的 `TenantGateResolver` 与 Gateway 两侧均对同租户并发回源做进程内请求合并；Gateway 的 `TenantGateFilter` 遇 Redis `WRONGTYPE` 与 `access-service` 统一按 `UNAVAILABLE` 触发受控回源，其余读取故障维持 503。
     - `/internal/tenant-gate/resolve` 不在网关路由表内，只接受内部密钥的纯服务调用；网关回源超时默认 500ms（上限 5 秒）。
     - 部署基线见[部署说明](../ops/deployment.md)：承载门禁与会话的 Redis 不得自动加载旧快照后直接对外服务。
- **认证防爆破限流**：为登录、图形验证码、OAuth2 令牌端点补充 Redis 滑动窗口限流（IP + 账号/客户端双维度；触发限流返回 HTTP 429 + 业务错误码 `10912 AUTH_RATE_LIMITED` + `Retry-After`；Redis 不可用时 fail-closed 返回 HTTP 503），并同步修正登录锁定校验前置（先判锁再执行 BCrypt 验密，触锁刷新完整锁定 TTL）。
  - **实施口径（T-ACCESS-182）**：可复用限流器 `AuthRateLimiter.check(scene, clientIp, subject)`——每个维度一个 Redis 键，单键 Lua 原子完成「剔除窗口外记录 → 判额 → 记录放行」，被拒请求不计入窗口、键随最后一次放行按窗口长度过期，兼容单机、哨兵、Redis Cluster 与禁用 `INFO` 的托管 Redis。已接入租户登录（含 `browser-login`）、平台登录（含 `browser-login`）与租户/平台图形验证码；OAuth2 令牌端点场景（IP + 租户编码与客户端标识）的配额已登记、由 T-ACCESS-183 随 `/oauth2/{tenantCode}/token` 接入，现行 `/auth/oauth2/token` 与 `/auth/oauth2/refresh` 不限流。登录顺序为限流 → 验证码 → 临时锁定 → 加载账号并验密 → 停用检查，触锁刷新完整锁定 TTL。行为契约见[契约总册 §6](access-service-api-contract.md#contract-section-6)，配置键与默认值见[部署基线](../ops/deployment.md#auth-rate-limit)。

---

## 9. 菜单派生与前端管理台（`menu` + `frontend`）

<a id="module-8-menu-frontend"></a>

### 9.1 声明式菜单可见规则

<a id="s9-1-menu-rules"></a>

- 淘汰 `sys_menu` 单对 `(resource_type, resource_code)` + `∃ op` 过宽派生规则，升级为声明式可见规则列 `visibility_rules JSONB`（结构化对象数组）：
  - 元素形态：`{"resourceType": "ORG", "resourceCode": null, "requiredOps": ["VIEW"]}`（`requiredOps` 默认 `["VIEW"]`，多条规则取 OR，空数组表示登录可见公共页）；
  - 解决融合页多资源、有写无读进页 403、以及菜单 API 与自举类型级菜单口径不一致问题。

### 9.2 授权页逻辑回迁后端与前端瘦身

<a id="s9-2-frontend-grant"></a>

- **有效权限与来源链收归后端**：增强 `preview-grant-plan` 接口，统一返回草稿提交后的最终有效操作集合（含操作 DAG 传递闭包、资源树继承与 `AUTO_DEP` 推导）及来源链，并**保留现有 `maxItems`/`truncated` 响应预算保护**防止超大载荷；前端彻底删除 `source-chain.ts` 及全部 `BigInt` 位运算复刻代码。
- **前端组件与交互重构**：拆解 `GrantDialog.vue` 为独立职责子组件；用标准 `AbortController` 替代 `hook.ts` 手工序号锁；草稿写 `sessionStorage` 改为防抖写入（`debounce 300ms`）；条件编辑提供 CEL 基础表单 + 高级表达式双模式（已随 T-ACCESS-176 落地，见 §7.1；本条其余项仍归阶段四）；清理独立文件管理页与旧租户审计页面（保留平台审计页面）。

### 9.3 角色权限只读查看面与「我的权限」自助页

<a id="s9-3-role-and-self-perm-view"></a>

将「角色权限只读查看」与「授权编辑器」职责解耦，在不破坏资源目录隔离与管理接口防探测口径的前提下，补齐局部管理员完整查看、普通用户角色目录只读浏览与个人权限自助查询视图（承接 [Q-101](../pending-problems.md#q-101)，阶段四任务验收完成后再于问题清单收敛；与阶段五 [Q-060](../pending-problems.md#q-060) 管理员排障与审计时间线边界清晰；角色授权读/分档端点的网关 `ROLE:VIEW` 映射对齐已提前在里程碑 2B `T-ACCESS-174` 落地）：

- **授权页树外权限只读展示（Q-101 子项①）**：
  - `resource-entity/tree` 维持按查看者自身 `RESOURCE:VIEW` 裁剪，不放宽资源目录边界；不向树形矩阵硬插节点（避免暴露不可见祖先或产生孤行）。
  - 在授权矩阵下方增设独立的只读平铺区（如「超出你管理范围的授权（N 条）」，按资源类型分组），完整展示被查看角色持有但不在查看者资源树内的资源名称、编码、生效操作与来源，杜绝审批人或局部管理员静默漏看。落地时在[契约总册 §12.1](access-service-api-contract.md#contract-section-12-1)（`T-ACCESS-052` 资源目录裁剪）旁登记为明确例外（角色授权展示与资源目录属两条独立查询路径）。
- **基础角色只读目录与权限查看（Q-101 子项②，按角色开关控制）**：
  - 既有管理端点 `abstract-role/list|tree|detail` 维持 `ROLE:VIEW` 门禁与无权防探测返回口径不变。
  - 在 `abstract_role` 新增布尔列 `discoverable BOOLEAN NOT NULL DEFAULT FALSE`（默认关闭，管理员在角色管理页可对 `BASIC_ROLE` 显式勾选「允许租户成员浏览」）。
  - 新增独立的自包含只读接口族（基础角色只读目录与单角色权限摘要），面向租户内所有已登录用户**仅开放已启用且 `discoverable = true` 的基础角色（`BASIC_ROLE`）**，不含 `ORG`、`POSITION`、`PERSONAL` 等其他角色类型；不要求调用方持有 `ROLE:VIEW`、`TYPE_DEFINITION:VIEW`、`RESOURCE:VIEW` 或 `OPERATION:VIEW`。
  - 单次返回角色摘要与按资源类型分组的权限清单：**条件仅展示条件名称/可读说明（或带条件标识），不返回 CEL 表达式原文**（防止暴露 `request.ip` 内网网段与 `subject.attrs` 策略阈值）；因只开放管理员显式勾选公开的基础角色且仅作只读识别（不授予任何资源访问权），资源名称与编码完整展示，便于申请人准确确认角色权限范围。
  - 前端经 [§9.1](#s9-1-menu-rules) 声明式菜单 `visibility_rules: []` 提供面向已登录用户的角色权限只读目录页。
- **「我的权限」个人自助查看页（独立页面、独立任务，共享只读权限清单组件）**：
  - 新增独立自助只读接口（例如 `/api/access/self/permissions`；**不复用也不改造 `/api/access/role/my-info`**——后者为跨服务垂直切片 E2E 专用的 bootstrap 无映射目标接口，二者底层共享同一套角色解析逻辑）。
  - 身份严格取当前登录会话主体（不接受任意 `userId` 入参，无跨用户越权或探测面）。
  - **计算口径严格绑定引擎层**（禁止应用层自行拼表汇总）：复用共享内核 `SubjectResolver`（统一覆盖 `BASIC_ROLE`、`ORG`、`POSITION`、`PERSONAL` 全部有效角色并执行 `ROLE_MUTEX` 双删）、`FactStore`、`OperationCatalog`（传递覆盖闭包展开）与 `PolicyEvaluator`；以有效角色下的授权事实为全集，在引擎层保留条件未满足条目并逐条标注 `PERM_MUTEX` 命中与**三档条件状态**：① 当前环境已满足（仅引用 `request.*`/`subject.*` 且求值通过）；② 当前环境不满足（如非工作时间或非允许 IP）；③ 需在具体资源访问时判定（引用 `resource.*` 变量或缺乏具体资源上下文）。排除内部 `API` 资源。
  - 整类全量授权（`*:*:*` / `scopeAll`）仅展示「全部 <类型> 资源」，不逐个展开租户下全部资源实例；接口提供与预览同款的 `maxItems`/`truncated` 响应预算保护。
  - 严格遵守 [engine/implementation.md §3.5](engine/implementation.md#permission-diagnostics-status) 的 `TRACE` 访问边界，不透出 `DecisionExplain` 诊断轨迹与权限变更历史时间线（归阶段五 [Q-060](../pending-problems.md#q-060)）；子权限在清单中的呈现形态以阶段四拆卡前确定 [Q-100](../pending-problems.md#q-100) 口径为前置。
- **契约登记落章指引**：阶段四拆卡落地时，在 [access-service-api-contract.md](access-service-api-contract.md) 中分别登记基础角色只读目录（§10/§11 对应节）、个人自助权限查询（独立自助端点节）与授权页树外展示例外（§12.1）。

---

## 10. 外部同步、Gateway 网关、SDK 与示例（`sync` + `gateway` + `perm-sdk` + `example-service`）

<a id="module-9-sync-gateway-sdk"></a>

### 10.1 Gateway 两层独立缓存与响应式化

<a id="s10-1-gateway"></a>

1. **快照拆分为两层独立本地缓存**：
   - **服务路由表缓存**：Key = `(tenantId, serviceCode)`，同服务所有用户共享 1 份；精确路径存 `HashMap` 实现 O(1) 查找，通配路径预编译为 Spring `PathPattern` 列表（配合 [§8.2](#s8-2-gateway-sign) 共享 `normalizedPath` 规范化函数，消除矩阵参数 `;` 绕过与歧义漏检），彻底消除 O(U × R) 内存膨胀与 240 KiB 单快照硬帽风险；保留配置代次构建自一致校验。
   - **用户准入候选缓存**：Key = `(tenantId, subjectType, userId, serviceCode)`，仅存该用户命中的 `(type, op)` 候选与显式条件身份/可下推 CEL 表达式（见 [§7.2](#s7-2-inline-condition)）。
   - **两层协同失效（2026-12-12 定案）**：服务配置或接口映射变更触发失效广播时，网关同步驱逐该 `(tenantId, serviceCode)` 的服务路由表缓存及该服务下全部用户的候选缓存（防止新增路由后旧候选缓存漏新操作造成 15s 误拒，并维持契约 §25.2「网关不消费 `configGeneration`」既有拍板）；角色/授权/互斥变更只动候选层、不驱逐服务路由表缓存：网关无法枚举角色影响到的用户，带角色维度的广播按租户整体清理候选层，仅带用户维度的按用户精确清理。映射变更联动清候选的规模边界登记为 [Q-107](../pending-problems.md#q-107)。
2. **全链响应式化与租户分片失效**：
   - `BrowserSessionFilter` 仅在请求携带浏览器 Cookie 时按需切异步线程（或直接改响应式 Redis 读取 Sa-Token），Bearer / M2M / OAuth2 / 匿名流量全程留在 Netty EventLoop。
   - `InvalidationMarker` 改为按 `tenantId` 分片（`ConcurrentHashMap<Long, TenantEpochState>` + 无锁 `AtomicLong`），消除全局 `synchronized` 锁与跨租户清空失效标记窗口。
   - 移除 403 同步调用下游写审计接口的阻塞逻辑（改为网关本地结构化日志）。
   - 快照时效字段沿用仓库统一的 `LocalDateTime`（时间语义全链路 UTC），网关按进程时钟比较有效期。
3. **落地口径（T-ACCESS-181；线格式与协议的权威见[契约总册 §25.2](access-service-api-contract.md#operation-admission-protocol)，网关实现的权威见 [Gateway 服务设计](services/gateway.md)）**：
   - 两层协议为 `interface-admission-routes`（请求体只有 `serviceCode`）与 `interface-admission-candidates`（请求体沿原三字段），取代 `interface-admission-snapshot`，合并快照 DTO 删除。两层 `schemaVersion = 4` 且网关只认 4——版本号沿准入快照协议的编号序列续排，1 至 3 是拆分前的合并快照，不复用。未上线不留兼容期：网关与 access-service 整批切换，回滚同样整批。
   - 路由模式语法：准入路由的 `pathPattern` 只接受规范化精确路径，或规范化路径前缀加尾部 `/**`；`*`、`?`、`{}` 等其他写法在保存入口拒绝（手工新增/修改、`sync-v2` 与 bootstrap 共用 `ApiMappingWriteDomainServiceImpl.saveAll`）。网关本地匹配与 access-service 在线判定消费 `perm-common` 同一份编译结果（精确路径 `HashMap` + 预编译 `PathPattern` 列表，`AdmissionRouteTable`）。
   - `InvalidationMarker` 按 `tenantId` × 层分片；回源登记随最后一个等待者取消上游；`BrowserSessionFilter` 仅携带浏览器 Cookie 时切线程。
   - 无锁的清理与租户级失效不复活旧回源，靠四条约定一起成立（标记代际取自租户内发号器、取 token 先读层代际后读键代际、校验先读键代际后读层代际、按「取快照 → 递增代际 → 删除」丢弃标记），规范落点见[公共锁规范](redis-transaction-locks.md)「Gateway 清理代际」，理由见 `InvalidationMarker` 类注释。
   - `configGeneration` 只随路由表快照输出，接收侧不消费（沿既有拍板）；候选快照构建期同样做代次自一致校验。

### 10.2 SDK 解耦与示例补齐

<a id="s10-2-sdk"></a>

- **抽离零框架依赖的 `perm-client-core`**：
  - 内置统一响应拆包、类型化异常、JDK `HttpClient` / Spring `RestClient` / `WebClient` 传输适配、非对称网关凭证验签过滤（显式高优先级 + 共享 `normalizedPath`）、可选 `@RequirePermission` AOP 注解鉴权，保留并升级两层准入快照读取方法，同时补齐 `service-config/sync-v2` 与主体/角色/成员同步接口；
  - `perm-client-spring-boot-starter` 退化为薄自动装配层（`@RequirePermission` AOP 切面仅按 `@ConditionalOnClass(ProceedingJoinPoint.class)` 条件装配、不设多余开关且不向宿主传递 AspectJ；缺 AspectJ 时若检测到宿主 Bean 方法标注 `@RequirePermission` 则启动输出明确 `WARN` 提示），`perm-registration-spring-boot-starter` 同步迁至 `perm-client-core` 传输，彻底解除全仓对 OpenFeign 与 Servlet 栈的强绑定。
- **示例服务补齐**：`example-service` 补充常规 ORM/Mapper CRUD + `@RequirePermission` 注解鉴权最小接入范例（维持单一强顺序同步协议，不额外建设第二套轻量同步协议）。

---

## 11. 审计边界、平台杂项与公共基础设施（`audit` + `platform` + `common` + `infrastructure`）

<a id="module-10-audit-platform-common"></a>

### 11.1 租户审计移除与平台审计完整保留

<a id="s11-1-audit-boundary"></a>

- **移除租户侧旧审计设施**：删除 `operation_log`、`permission_change_log`、`sys_login_log` 三张表、租户侧 `AuditDomainService.recordChangeLog`/`asyncRecordLog` 全部调用点、CSV 导出、审计保留清理任务及网关 403 同步审计调用；过渡期在核心高危写入口（改密/重置密码、授权计划保存、角色分配/批量分配/批量撤销、用户删除/启停）输出单行 `IAM_AUDIT` `INFO` 结构化日志；新一代租户审计体系、可选 `ROLE_MUTEX` `AUDIT_ONLY` 告警模式与管理员只读权限排障面板（[Q-060](../pending-problems.md#q-060)）在核心架构重构完成后另行设计。
- **完整保留平台审计**：保留 `platform_audit_log` 单表、平台运营同事务成功审计、**平台专用失败/PENDING 独立切面**（仅移除 `@OperationLog` 切面的租户分支，保留平台异常回滚与 `TenantGateUnavailableException` 的 `FAILURE`/`PENDING` 落库）及平台运营审计查询界面，完整维持 [tenant-lifecycle.md](tenant-lifecycle.md#platform-audit) 契约。

### 11.2 缓存瘦身与 Redis 锁超时保护

<a id="s11-2-cache-lock"></a>

- **删除 `L1_L2` 复合存储层**：彻底删除 `CombinedL1L2Store` 与 `RedissonCacheInvalidationBroadcaster`，全平台收敛为 `access-service(L2_ONLY)` + `gateway(L1_ONLY)`（保持 `L2_ONLY` 简洁实现，不预先引入 TTL 抖动与进程内 single-flight）。
- **Redis 事务锁与主体锁共享有界等待契约**：
  - `RedisTransactionLocks.lock` 改为基于 `tryLockAsync(waitTime, -1, ...)` 的有界等待，同一事务内串行获取的所有树写锁与 PostgreSQL 主体咨询锁（`SubjectDomainServiceImpl.lockUserWrites`，经 `SET LOCAL lock_timeout` 约束并在取锁后恢复原值，SQLState `55P03` 转译为 `LockBusyException`）**共享同一份事务级总等待预算** `accessmesh.lock.wait-timeout`（默认 8 秒，可配置，须低于前端请求超时 10 秒并留余量，口径见[公共锁规范](redis-transaction-locks.md#lock-wait-bound)）；
  - 预算耗尽抛出专用非受检异常 `LockBusyException`（`common.lock` 定义），触发 Spring `@Transactional` 完整回滚，由 `access-service` 全局异常处理器统一映射为并发繁忙业务错误码（`11114 LOCK_BUSY`）与 HTTP 409 友好提示，保留 `tryLock` 立即返回 `false` 的语义；同步覆盖 `TreeWriteLockSupport` 与 `SubjectDomainServiceImpl.lockUserWrites`；
  - 在 `SubjectDomainServiceImpl.lockUserWrites` 与 `TreeWriteLockSupport.lockTreeWrites` 补充锁等待耗时（`waitMs`）与事务结束时持锁耗时（`holdMs`）结构化日志（同事务同锁去重记录；超可配置阈值 `accessmesh.lock.observe.warn-wait-ms`/`warn-hold-ms` 输出 WARN，否则 DEBUG，日志失败不影响事务结果）。

### 11.3 非 IAM 平台杂项剥离

<a id="s11-3-platform-trim"></a>

- 从 IAM 主干彻底移除以下非核心后台模板模块及其表、种子、固定图、路由、白名单、测试与前端页面：
  - `dict`（字典类型/数据）；
  - `notice`（站内公告，含 Gateway 白名单与 `SecurityWebMvcConfig` 排除路径）；
  - `file`（单实例本地磁盘文件及前端独立文件管理页）；
  - `job` 与 `TaskLease`（动态 `sys_job`/`sys_job_log` 调度器、对账器、接管器及 `sys_task_execution` 租约表；`TenantGateRepairScheduler` 维持现有纯 `@Scheduled` + PostgreSQL `FOR UPDATE SKIP LOCKED`，不新建轻量租约表）；
  - `system_config`（零运行期消费方的 `system_config` 表、7 条预置种子行、`platform` CRUD、`/api/access/system-config/*` 端点、错误码 `20047`/`20064` 与前端系统配置页；保留 `ResourceTypeCode.SYSTEM_CONFIG` 及其 `VIEW`/`MANAGE` 操作与自举授权，供业务域写门禁继续使用（域配置已随 T-ACCESS-169 淘汰）；2026-12-06 阶段一评审用户确认，T-ACCESS-168 落地）。
  - 自动授权对账任务（`AutoGrantReconcileJob`、`AutoGrantReconcileDomainService` 与 bootstrap 的 `sys_job` 种子）：唯一触发通道是上述任务设施，随之一并删除且不新建替代入口；对账只做只读差异发现、无写副作用，完整事实的按需核查仍走 explain 与声明诊断（[dependency-auto-grant.md §13](dependency-auto-grant.md#reconciliation)；2026-12-06 用户确认，T-ACCESS-165）。
