---
doc_type: design
title: 权限中心 — 核心功能实现设计
status: adopted
domain: access-service
last_reviewed: 2026-12-13（T-ACCESS-181：§3.8 接口表的准入快照拆为路由表与候选两层端点并补路径模式校验，§3.9 缓存边界目录名同步，§5.1 缓存 Key 汇总的网关条目改两层目录，§5.3 网关准入流程改两层快照与共享路由表匹配）；此前 2026-12-13（T-ACCESS-180：§8.1 业务键出界清单的签名载荷指向 perm-common GatewayIdentityCredential）；此前 2026-12-11（T-ACCESS-177：§1.2 包结构标注 DomainConfig 三类已随 T-ACCESS-169 删除；§4.2 预检阶段顺序的墓碑孪生判定改现行操作维度表述）；此前 2026-12-10（T-ACCESS-176：§3.1/§3.3/§3.5 候选收集随结果携带带条件行的编译结果，§3.8/§5.3 准入快照候选带显式条件身份并可下发规范化文本、网关用共享 CEL 运行时本地求值）；此前 2026-12-10（T-ACCESS-175：§2.5 条件领域服务改 CEL 编译与求值（内联轨生命周期随内联搬行退役），§3.5 条件上下文、`cidrMatch` 与 `has()` 属性存在性口径，§4.1 预检管线正式拆四个内部组件类并去掉内联回收阶段，§5.2 失效触发面补互斥规则即时失效与内联条件随行）；此前 2026-12-09（T-ACCESS-173：§3 全节改写为共享内核＋三执行器，§1.1/§2.1/§2.4/§2.10/§5/§7/§17 的引擎入口与消费点同步）；此前 2026-12-08（T-ACCESS-172：§1.2 目录树去掉 OperationPermissionUtils，§3.3/§3.5/§3.6 准入目录核查与候选 SQL 改操作 ID 集，§4.1 按操作 ID 反查操作码，§5.2 失效触发面补蕴含边增删，§6.3 内部对象改 RolePermEntry/OperationCatalog，§8.1 业务键范围去位掩码形态）；此前 2026-12-08（T-ACCESS-171：§5.2 失效触发面补外部主体与外部角色的同步删除通道）；此前 2026-12-07（T-ACCESS-171：预检管线拆分为类内步骤方法、墓碑孪生判定带操作维度；预检阶段顺序同步）；此前 2026-12-07（T-ACCESS-171：§4.1/§4.2 apply-grant-plan 接入授权版本乐观并发控制——接口表、入参/出参示意、执行链路与「无 CAS」口径同步）；此前 2026-12-07（T-ACCESS-170：GROUP_ROLE 类型退役，§5.2 补本地投影软删失效与会话吊销）；此前 2026-12-07（T-ACCESS-169：§2.7 域分类与 §4.3 子权限白名单已切至 biz_domain_resource_type 与 resource_type_relation，§1 包树清理等大篇幅回写登记交 T-ACCESS-177）；此前 2026-12-06（T-ACCESS-164 评审订正：证据输出去掉已不成立的「非阻塞」措辞）；此前 2026-12-05（T-ACCESS-164：审计领域与证据提交退役、预检读取范围收窄同步）；此前 2026-11-28
---

# 权限中心 — 核心功能实现设计

> **迁位注记（2026-09-13，T-ACCESS-040）**：本文档自 `docs/design/permission-center/` 迁至 `docs/design/engine/`（permission-center 目录解散，引擎子系统文档位），内容与章节锚点原样保留；API 契约引用已重挂 [access-service-api-contract.md](../access-service-api-contract.md) 契约总册。

> 本文档是 `overview.md` 的**实现层补充**，聚焦于鉴权查询和权限授权管理两大核心模块的执行链路设计。
> 本文档不定义对外 API 路径、请求体、响应体或错误原因；这些内容以 [`access-service-api-contract.md`](../access-service-api-contract.md)（契约总册）为准。
> 阅读本文档前请先阅读 `overview.md` 了解业务概念；表结构以 Flyway 迁移脚本 `access-service/src/main/resources/db/migration/V1__init_schema.sql` 为准（唯一权威 DDL 编辑源；文中「permission-center」按权限面理解（引擎子系统 + 权限事实能力包），见 overview.md 术语注记（T-ACCESS-041 更新））。

---

## 目录

1. [整体分层与类清单](#1-整体分层与类清单)
2. [公共 Domain Service 设计](#2-公共-domain-service-设计)
3. [鉴权查询模块（共享内核与三执行器）](#3-鉴权查询模块共享内核与三执行器)
4. [权限授权管理模块](#4-权限授权管理模块)
5. [缓存设计](#5-缓存设计)
6. [DTO 与内部模型边界](#6-dto-与内部模型边界)

---

## 1. 整体分层与类清单

### 1.1 分层架构

```
Controller ──► AppService（调度层） ──► DomainService（领域层） ──► Mapper（数据访问）
                                         ├── QueryGate / 三执行器＋共享内核（统一鉴权引擎）
                                         └── AOP（@OperationLog：平台写入口的失败/PENDING 审计切面）
```

### 1.2 包结构

```
cn.ac.fage.accessmesh.permission
├── aop
├── cache                             ← CacheService 缓存目录
├── config                            ← 配置类
├── constant                          ← 常量（OperationCode 等）
├── controller (21)
│   ├── AbstractRoleSyncController
│   ├── AbstractUserSyncController
│   ├── AuthController
│   ├── BizDomainController
│   ├── ConditionController
│   ├── ConflictRuleController
│   ├── DomainConfigController（已随 T-ACCESS-169 删除）
│   ├── OperationController
│   ├── PermissionGrantController
│   ├── PermissionViewController
│   ├── ResourceApiMappingController
│   ├── ResourceController
│   ├── ResourceDependencyController
│   ├── ResourceEntitySyncController
│   ├── RoleController
│   ├── ServiceConfigController
│   ├── SystemConfigController
│   ├── TypeDefinitionController
│   ├── UserController
│   ├── UserRoleController
│   └── UserRoleSyncController
├── service
│   ├── impl (21 AppService 实现；GroupRoleAppServiceImpl 随 T-PERM-043 写入口删除)
│   │   ├── AbstractRoleSyncAppServiceImpl
│   │   ├── AbstractUserSyncAppServiceImpl
│   │   ├── BizDomainAppServiceImpl
│   │   ├── ConditionAppServiceImpl
│   │   ├── ConflictRuleAppServiceImpl
│   │   ├── DependencyAppServiceImpl
│   │   ├── DomainConfigAppServiceImpl（已随 T-ACCESS-169 删除）
│   │   ├── OperationAppServiceImpl
│   │   ├── PermissionCheckAppServiceImpl
│   │   ├── PermissionGrantAppServiceImpl
│   │   ├── PermissionQueryAppServiceImpl
│   │   ├── PermissionViewAppServiceImpl
│   │   ├── ResourceEntitySyncAppServiceImpl
│   │   ├── ResourceManageAppServiceImpl
│   │   ├── RoleManageAppServiceImpl
│   │   ├── ServiceConfigAppServiceImpl
│   │   ├── ServiceSyncAppServiceImpl
│   │   ├── SystemConfigAppServiceImpl
│   │   ├── TypeDefinitionAppServiceImpl
│   │   ├── UserManageAppServiceImpl
│   │   └── UserRoleSyncAppServiceImpl
│   └── domain（领域服务接口 + 实现，另含同步策略、守卫与批量评估器；个数不在此维护）
│       ├── DomainClassifyService / *Impl
│       ├── MappingSyncHandler / *Impl
│       ├── PermissionConditionDomainService / *Impl
│       ├── PermissionConflictDomainService / *Impl
│       ├── PermissionGrantDomainService / *Impl
│       ├── ResourceEntityDomainService / *Impl
│       ├── ResourceSyncHandler / *Impl
│       ├── SubjectDomainService / *Impl              ← 角色解析+用户查询合并
│       ├── SyncMetadataDomainService / *Impl
│       ├── TypeResolutionService / *Impl
├── mapper (16)
│   ├── AbstractRoleMapper
│   ├── AbstractUserMapper
│   ├── BizDomainMapper
│   ├── DomainConfigMapper（已随 T-ACCESS-169 删除）
│   ├── OperationPermissionMapper
│   ├── PermissionConditionMapper
│   ├── PermissionConflictRuleMapper
│   ├── ResourceApiMappingMapper
│   ├── ResourceDependencyMapper
│   ├── ResourceEntityMapper
│   ├── RoleResourcePermissionMapper
│   ├── ServiceConfigMapper
│   ├── SyncMetadataMapper
│   ├── SystemConfigMapper
│   ├── TypeDefinitionMapper
│   └── UserRoleMapper
├── entity / dto / vo / enums / util（关键类型示例）
│   ├── CelConditionRuntime / CelConditionVariables / CidrMatch（perm-common `cel` 包，T-ACCESS-175）
│   ├── JsonValidationUtils
│   ├── OperatorContext / OperatorUtil
│   ├── PageUtil
│   ├── PermissionConstants
│   ├── PermViewFilter / PermViewResult
│   ├── PermResultUtils
│   ├── PermViewAssembler（登录权限串管线专用，T-PERM-059 后排查视图面已删）
│   ├── RolePermEntryMapper                         ← 在 util 包（非 domain）
│   ├── SecurityEventType / SecurityLogUtil / SecurityUtils
│   ├── InterfaceAdmissionSnapshotAssembler
│   ├── StringUtils
│   └── TreeBuilder
└── config
```

---

## 2. 公共 Domain Service 设计

以下 Domain Service 被多个 AppService 复用，是分层规范中公共逻辑复用的关键。

---

### 2.1 `SubjectDomainService` — 主体领域（角色解析 + 用户查询合并）

合并了旧 `AbstractUserDomainService`、`AbstractRoleDomainService` 和 `UserRoleDomainService`。

有效角色解析与原始持有候选只计直接持有行（`user_role.target_type` 恒为 `ROLE`；分组角色运行时展开与存量组绑定行跳过逻辑已随 GROUP_ROLE 类型退役删除，T-ACCESS-170）；绑定有效期窗口仍由原始持有侧保留，缓存和基础角色有效性过滤保持原入口职责。

```java
public interface SubjectDomainService {

    // 用户查询
    AbstractUser selectValidUserById(Long tenantId, Long userId);

    // 角色查询/写入（其余 createRole、softDeleteRoleBatch 等方法省略）
    AbstractRole selectValidRoleById(Long tenantId, Long roleId);

    // 用户有效角色解析（运行时唯一消费方=共享内核 SubjectResolver；原零调用 batchResolveEffectiveRoles 已随 T-ACCESS-173 删除；写守卫用 batchResolveRawHoldings）
    Set<Long> resolveEffectiveRoles(Long tenantId, Long userId);

    // 缓存失效
    void invalidateRoleCacheBatch(Long tenantId, Set<Long> userIds);
    void invalidateRoleCacheByRoles(Long tenantId, Set<Long> roleIds);
}
```

---

### 2.2 ~~`PermissionVersionDomainService`~~ — 权限令牌机制（**已整体删除 2026-06-20 T-PERM-018**）

> **已整体删除（T-PERM-018 缓存下沉，2026-06-20）**：`permission_version` 表与 `PermissionVersionController` / `PermissionVersionAppService(Impl)` / `PermissionVersionMapper` / `PermissionVersion` 实体 / `PermissionVersionQueryReq` / `PermissionVersionResp` / `PermissionVersionDomainServiceImplTest` 已物理删除（design-review §A'-3 + v3.5 §9.2，T-PERM-003）。占位接口 `PermissionVersionDomainService(Impl)` 与 `buildPermissionVersionKey` / `buildInterfacePermissionVersion`、各 DTO 的 `permissionVersion` / `notModified` 字段、INTERFACE_SNAPSHOT(L2) 缓存一并彻底移除（T-PERM-018）。
>
> **令牌为何彻底删除**：核实确认令牌「唯一真正作用是 INTERFACE_SNAPSHOT 缓存 key」（`serviceCode|permissionVersion`）。占位令牌只含 roleIds 指纹，不反映角色内权限内容变更 → 撤权后最长 TTL 仍命中陈旧快照。缓存下沉方案（T-PERM-018）移除该 L2 缓存 + 激活 engine `ROLE_PERM_SNAPSHOT` 读缓存（per-role 精确失效）+ 扩展 `PermInvalidateEvent` serviceCodes，正确性不再依赖令牌；令牌随之失效，连带 304/notModified 死代码清除。

> 4 处原 `permissionVersionDomainService.increment(...)` 调用、`PermissionGrantDomainServiceImpl` 未用注入、`buildInterfacePermissionVersion`（`PermissionQueryAppServiceImpl`）均已删除。缓存失效改由 Redis pub/sub 主动广播 `PermInvalidateEvent` + TTL 兜底（Gateway 订阅侧 T-PERM-006）。

---

### 2.3 审计领域（原 `AuditDomainService`，已随 T-ACCESS-164 移除）

原 `AuditDomainService`（变更日志同事务聚合、入口操作日志与判定证据异步提交）及其全部调用点已随租户旧审计移除（[重构方案 §11.1](../iam-architecture-refactoring-design.md#s11-1-audit-boundary)）。引擎侧的冲突证据改为 `QueryAuditCollector` 在判定线程内输出 `CONFLICT_DETECTED` WARN 日志（§3.5），不再有审计领域服务、异步提交池与 `REQUIRES_NEW` 独立事务；平台审计由独立的 `PlatformAuditDomainService` 承担，不属于引擎。

---
### 2.4 `PermissionConflictDomainService` — 冲突规则

```java
public interface PermissionConflictDomainService {
    // 角色互斥 S/H-D 纯计算（T-PERM-083 / T-PERM-075，取代 2026-09-09「角色互斥不归引擎」）：
    // 有效角色中两端同场的角色对一次算全、端点并集一次删净（顺序无关，不做图连通传递删除）。
    // 运行时唯一消费方=共享内核 SubjectResolver（T-ACCESS-173）：User 主体解析时叠加，命中对由
    // 内核记入本次执行证据并在结束时输出 CONFLICT_DETECTED WARN 日志（角色对每「租户×用户×角色对」
    // 每 JVM 1 小时至多一条）。EFFECTIVE_ROLES 缓存维持「过滤前集合」（互斥判定时叠加，规则变更
    // 沿 10s TTL 收敛）；写守卫不得使用（写时看原始持有候选 SubjectDomainService.batchResolveRawHoldings）
    RoleMutexComputation computeRoleMutex(Long tenantId, Set<Long> effectiveRoleIds);
    // filterRoleMutex / resolveJudgementRoleIds 已随 T-ACCESS-173（Q-099）删除，判定链路角色互斥统一经共享内核 SubjectResolver + QueryAuditCollector
    // T-PERM-061 批量判定：请求级互斥评估器（静态数据共享 + 计算通知解耦，见 §3.10；
    // PERM_MUTEX 剔除语义唯一入口——单条通知支线 filterPermMutex/computePermMutex 已随 T-PERM-092 裁剪删除）
    BatchPermMutexEvaluator openBatchMutexEvaluator(Long tenantId);
    // T-PERM-063 授予前校验：规则 DB 直查（不经 ROLE_MUTEX_RULE 缓存，新规则即刻生效），
    // 调用方组装「原始持有候选 ∪ 本批未过期新增」（含未来窗口与禁用，T-PERM-075 U002 口径），
    // 命中互斥对整批原子拒绝 20062
    List<RoleMutexAssignConflict> findAssignMutexConflicts(
        Long tenantId, Map<Long, Set<SubjectDomainService.RawHolding>> holdingsByUser);
    // claude 外评 P3-1：预载规则重载（full-sync 批内一次预载，消逐 item 直查的锁内放大）
    // + 规则预载读取；倒置窗口（from>to）运行时恒假=空窗，不参与重叠（P3-2）
    List<RoleMutexAssignConflict> findAssignMutexConflicts(Long tenantId,
        Map<Long, Set<SubjectDomainService.RawHolding>> holdingsByUser,
        List<PermissionConflictRule> preloadedRules);
    List<PermissionConflictRule> loadRoleMutexRulesFresh(Long tenantId);
    // T-PERM-063 存量守卫 + T-PERM-075 口径扩展：原始持有候选同时含两角色的用户
    //（未过期含未来窗口、含禁用持有与禁用组子树——与全部写守卫同口径）
    List<Long> findUsersHoldingBothRoles(Long tenantId, Long firstRoleId, Long secondRoleId);
}
```

角色互斥守卫与判定（T-PERM-063 2026-09-12 落地；T-PERM-064 补全 sync 通道；T-PERM-075 2026-09-22 候选口径统一）：①**授予守卫**——`user-role/assign`、`batch-assign` 与 `UserRoleSyncAppServiceImpl.applyItemSync` BIND 分支（sync/full-sync 共用单点）事务内校验，命中互斥对分别整批原子拒绝 **20062** / item 级 `NON_RETRYABLE` + `ROLE_MUTEX_CONFLICT`（full-sync 同批同用户多 BIND 经请求级批内累积判定）。候选口径（T-PERM-075 U002 两项拍板，[历史定案原文](../../archive/2026-09-26/decision-registry-before.md) 2026-09-22 行）：**未过期原始持有候选**（`batchResolveRawHoldings`：valid_to >= now OR null，未来 valid_from 窗口同入、闭区间口径 null=无限期、首尾相接同刻算重叠；不缓存 DB 新鲜读）∪ 本批未过期新增（含禁用目标）；已过期行永不生效不计；sync 改写后未过期即检查（旧「幂等改期不触发」随窗口重叠判定消解——纯幂等重放因持有侧无冲突天然通过）；full-sync 批内一次预载消 N+1（批内写入由 appliedThisBatch 补偿）。规则面 create/update 拒绝 ORG/POSITION 角色对（结构角色对由本地投影通道维护，规则面拒绝即闭合投影通道）；②**存量守卫**——`conflict-rule/create`、`update` 的 ROLE_MUTEX 分支写入前检查存量双持（原始持有候选口径，禁用/未来持有同计——消除「绑定时拒、立规时放」双通道不一致），非空拒绝 **20063**（message 含用户 id 清单截断 20），候选经 `findUserIdsByEffectiveRoles` 按直接绑定反查，PERM_MUTEX 分支与 remove 不适用；③**运行时统一判定**——全部查询入口的主体解析在共享内核 `SubjectResolver` 完成（`resolveEffectiveRoles`＋`computeRoleMutex`，T-ACCESS-173）：User 主体得到互斥过滤后角色集，双删命中对由内核记入证据并在执行结束输出 CONFLICT_DETECTED 日志；空规则集也回填缓存防判定路径打 DB）。并发双开两笔授予的窄竞态窗口与「禁用角色绑定 vs 启用」竞态窗口接受（运行时双删兜底 fail-closed，无安全回退；角色启用动作不查存量互斥——U002-2 拍板，启用保持全局性）。

成员 sync/full-sync 在依赖与关系预加载前取得租户 ABSTRACT_ROLE 写锁，复用树锁的 afterCompletion 释放协议。版本只读预判、依赖/归属/互斥预检、原子版本比较和关系写入都处于该窗口；预期拒绝不写版本，版本后的技术失败通过入口事务回滚。full-sync 复用批量结果，已确认缺失的主体/角色/关系不回退逐项查询。该锁防止同步入口间旧预加载结果覆盖新事实，不改变管理面与同步面之间已接受的角色互斥竞态边界。

---

### 2.5 `PermissionConditionDomainService` — CEL 条件编译与求值（T-ACCESS-175）

```java
public interface PermissionConditionDomainService {
    // CEL 编译：校验（长度/AST 节点数/正则程序指令数/返回类型/未声明变量）→ 规范化 → SHA-256 哈希 → 静态变量分析得出可下发属性；
    // 管理页条件、授权行内联条件与实时校验接口共用同一入口，编译不过抛 20031
    CompiledCelCondition compileExpression(String expression);
    // T-PERM-061 批量判定：请求级条件评估器（公共条件四态快照 fail-close + 增量装载 + 内联条件随行求值，见 §3.5）
    BatchConditionEvaluator openBatchEvaluator(Long tenantId);
    List<PermissionCondition> selectValidConditionsByIds(Long tenantId, Set<Long> ids);
    List<PermissionCondition> selectValidConditionsByCodes(Long tenantId, Set<String> codes);
    // 已删除：原 explain 排查明细 evaluateDetailed（T-PERM-059）；T-PERM-048 的 assertConditionRulesValid /
    // createInlineCondition / editInlineCondition / recycleOrphanInlineConditions（T-ACCESS-175，内联条件搬上授权行）
}
```

条件单轨（T-ACCESS-175，取代 T-PERM-048 双轨制）：条件是 CEL 表达式（结果类型 bool）。公共条件模板存 `permission_condition.expression`（规范化文本；`source` 列与 INLINE 模板行退役），管理面仍走 ConditionAppService CRUD——update/remove 实例级门禁 CONDITION:UPDATE/DELETE@{code} 经 resource_entity(CONDITION) 投影解析、删除引用守卫 20059，写路径同事务维护 CONDITION 实例投影（`LocalProjectionDomainService.upsertConditionResource`，status 镜像 enabled）与 bootstrap 自愈补种（`backfillConditionProjections`）。授权页内联条件不落条件表，随授权行存 `role_resource_permission.inline_condition`（规范化文本）、`inline_condition_hash`（SHA-256）与 `inline_gateway_evaluable` 三列：由 apply-grant-plan 的预检编译后写进行（§4.1），授权行删除、换绑公共条件或清除条件时随行消亡——没有独立的条件行，也就没有孤儿回收。编译入口唯一 `compileExpression`（管理页条件、授权行内联条件、实时校验接口 `permission-condition/check-expression` 三处共用）：长度（默认 4096 码点）、AST 节点数上限、正则程序指令数上限（常量正则编译期拒绝，动态正则求值期不通过）、返回类型 bool、仅引用已声明变量任一不满足即 20031；通过后以规范化文本落库，`gateway_evaluable` 由编译期静态变量分析得出（仅引用 `request.*` 为 true，引用 `subject.*`/`resource.*` 为 false），客户端不可写。共享运行时在 perm-common `cel` 包（`CelConditionRuntime`/`CelConditionVariables`/`CidrMatch`），行为由 `CelConditionRuntimeCompileTest`/`CelConditionRuntimeEvaluateTest`/`CelConditionVariablesTest`/`CidrMatchTest` 锁定。

---

### 2.6 `TypeResolutionService` — 类型解析

```java
public interface TypeResolutionService {
    Map<String, Integer> batchResolveTypeValues(Long tenantId, String typeKey, Set<String> codes);
    Map<Integer, String> batchResolveTypeCodes(Long tenantId, String typeKey, Set<Integer> values);
    Map<String, Long> batchResolveOperationIds(Long tenantId, String resourceTypeCode, Set<String> opCodes);
    Map<ResourceResolveKey, Long> batchResolveResourceIds(Long tenantId, List<ResourceResolveRequest> requests);
}
```

---

<a id="domain-classify"></a>

### 2.7 `DomainClassifyService` — 域分类

```java
public interface DomainClassifyService {
    Set<String> preloadCoveredTypeCodes(Long tenantId, DomainQueryMode mode, String domainCode);
    Map<String, Long> findDomainIdsByTypeCodes(Long tenantId, Set<String> typeCodes);
}
```

> T-ACCESS-169 淘汰 `domain_config`、`DOMAIN_ONLY` 与零调用的 `matchesTypeCode`/`getClassifiedTypeCodes`，改由 `biz_domain.classification_declared` + `biz_domain_resource_type` 逻辑关系表驱动；`preloadCoveredTypeCodes` 一次预载覆盖集供批量过滤复用，`findDomainIdsByTypeCodes` 在多域重叠时按 `biz_domain.id ASC` 确定性排序，类型码全大写标准化。

---

### 2.8 `PermissionGrantDomainService` — 权限授权领域

```java
public interface PermissionGrantDomainService {
    boolean canGrantPermission(Long tenantId, Long operatorId, String resourceTypeCode,
                               String resourceCode, String codeType, String operationCode,
                               boolean scopeAll, String domainCode);

    // 结果键 = 入参 GrantCheckKey 元组本身（T-PERM-096，见 §8.4）
    Map<GrantCheckKey, GrantCheckResult> checkCanGrant(Long tenantId, Long operatorId,
                                                        Set<GrantCheckKey> permissions, String domainCode);

    record GrantCheckKey(String resourceTypeCode, String resourceCode,
                         String codeType, String operationCode, boolean scopeAll) {}

    record GrantCheckResult(boolean canGrant, String reason) {}
}
```

---

### 2.9 `ResourceEntityDomainService` — 资源实体领域

资源层级操作、树形展开等。

---

### 2.10 ~~`ResolveContext`~~ — 类型预解析上下文（**已删除 2026-09-27 T-PERM-092**：旧执行体附属类，随旧引擎整删；新引擎的解析记忆在 `engine.kernel.FactStore` 的请求内记忆（`RunContext`）内）

---

<a id="permission-query"></a>

## 3. 鉴权查询模块（共享内核与三执行器）

> **现行形态（T-ACCESS-173）**：[重构方案 §3](../iam-architecture-refactoring-design.md#module-2-engine) 的
> 「共享内核 + 三个语义专用执行器」已落地，显式取代原单入口混批执行器：`engine.kernel` 承载共享内核
> 与共用词汇，`engine.executor` 承载三个执行器及各自的强类型请求/结果，`engine.query` 只保留判定面
> 薄门面 `QueryGate`（T-PERM-089）。旧 `PermQueryEngine` 与四旧 DTO、`TargetMode`、`ResolveContext`
> （T-PERM-092）以及混批协议壳（`QueryExecutionEngine`/`QueryRequest`/`QueryItem`/`OutputSpec` 等）均已
> 删除，X04 退役锁=`QueryBoundaryArchitectureTest` 断言主源码不得再现。
> 保留的旧语义锚：角色互斥在主体解析阶段统一过滤（T-PERM-075）；条件上下文为单层 `ConditionEnvironment`（原多层对象 `PermEvalContext` 随 T-ACCESS-175 删除）；判定面闭包止步同类型（跨类型父边写通道已拦，语义保留作 DB 直写脏数据防线，
> T-PERM-068）。OAuth2 委托用户链路维持不接入权限判定面（2026-08-22 用户决策，见 §3.9）。

### 3.1 入口：判定面门面与三个执行器

**业务层唯一门面 `QueryGate`**（T-PERM-089；方法形状沿旧四入口，X03 等价迁移）——显式资源语义，
`code` 与 `entityId` 两轨不得混用：

```java
// —— 对外：业务编码语义（USER/ROLE 等业务对象门禁与跨服务 SDK 统一使用）——

// 单目标鉴权（boolean；code 传 null/空白 = 类型级校验）
boolean ok = queryGate.hasPermissionByCode(tenantId, subjectId,
    ResourceTypeCode.ROLE, roleId.toString(), OperationCode.MANAGE);

// 批量获取被拒绝的业务编码集合（纯查询，不抛异常；异常由调用方显式抛出）
Set<String> denied = queryGate.getDeniedResourceCodes(tenantId, subjectId,
    ResourceTypeCode.ROLE, roleCodes, OperationCode.MANAGE);

// —— 内部 / 已完成解析的调用方：resource_entity.id 语义 ——
// （仅限直接管理资源实体的后台链路：资源树、API 映射、资源依赖、权限树等）

boolean okEntity = queryGate.hasPermissionByEntityId(tenantId, subjectId,
    ResourceTypeCode.RESOURCE, resourceEntityId, OperationCode.MANAGE);

Set<Long> deniedEntityIds = queryGate.getDeniedEntityIds(tenantId, subjectId,
    ResourceTypeCode.RESOURCE, resourceEntityIds, OperationCode.DELETE);
```

**门面评估口径**：实例目标先判类型级授权、再判实例授权（整类授权覆盖任意实例）；判定面继承开
（授父覆盖子）；clientIp 从当前请求自动装配（无请求上下文时不绑定 `request.ip`，引用它的表达式 fail-closed）。抛异常语义在
调用方（管理轨 AppService 经引擎门面 `AdminPermissionValidator` 抛出、权限轨 AppService if-throw）；
主体参数即主体 ID（T-ORG-001）；未知类型/未知操作/未解析到投影实体的编码 fail-closed 拒绝；空白码
直接拒绝且不拖垮同批其他目标。**架构约束**：门面仅依赖执行器、引擎共享词汇与基础设施工具，禁止
注入权限 Mapper、解析角色或调用条件/互斥服务（`QueryBoundaryArchitectureTest` 锁定）。

**三个执行器**（`engine.executor` 包；各一个 Spring Bean，装配见 `EngineConfiguration`）。读取来源与
是否评估在入口上焊死——请求里没有「读哪里、评不评」的开关，非法组合在类型层不存在：

| 执行器 | 入口 | 回答的问题 | 读取与评估口径 |
| --- | --- | --- | --- |
| `DecisionExecutor` | `check(DecisionRequest)` | 主体能否对目标做操作 | 授权行按「角色 × 覆盖操作 ID 集 × [资源实体]」精确查库；条件与权限互斥都评估 |
| `ScopeAndResourceExecutor` | `listAccessibleResources(ResourceListRequest)` | 主体持有哪些授权（展示清单） | 固定读 `ROLE_PERM_SNAPSHOT`；完整评估后给出保留事实与展示投影 |
| | `queryScopes(ScopeRequest)` | 在某主资源上下文下能操作到什么范围 | 父权限判定与范围授权读同一份数据（`readMode`）；完整评估；四态分组 |
| | `listRawFacts(RawFactsRequest)` | 主体有哪些存储形态的授权行 | `readMode` 必须显式给出；不评估、不改写 |
| `AdmissionExecutor` | `checkAdmission(AdmissionCheckRequest)` | 主体能否进入某个操作（在线） | 候选直查库；只评估本行条件；不执行权限互斥、不做资源树闭包 |
| | `collectCandidates(AdmissionCandidatesRequest)` | 各准入要求的候选分支（网关快照） | 候选直查库；只核条件可用状态，完整保留条件身份，并随结果携带带条件行的编译结果（供快照给出可下发属性与文本） |

**消费面**：check/batchCheck（`PermissionCheckAppServiceImpl` → `DecisionExecutor`）；query-resources、
有效权限码与菜单派生（`PermissionQueryAppServiceImpl`/`PermissionViewAppServiceImpl` →
`listAccessibleResources`）；query-scopes（`PermissionQueryAppServiceImpl` → `queryScopes`，端点固定传
`ReadMode.CACHED_SNAPSHOT`）；转授校验（`PermissionGrantDomainServiceImpl.checkCanGrant` →
`listRawFacts`，固定 `ReadMode.FRESH_DB`）；在线准入（`PermissionAdmissionAppServiceImpl` →
`checkAdmission`）；网关快照（`PermissionAdmissionAppServiceImpl`/`InterfaceAdmissionSnapshotAssembler`
→ `collectCandidates`）。`inheritMode` 线格式解析收编于适配层私有 `inheritClosureOf`（T-PERM-092）。

### 3.2 请求与结果模型（engine.kernel / engine.executor 包）

| 类别 | 类 | 说明 |
| --- | --- | --- |
| 主体 | `Subject` / `User` / `Roles` | 封闭变体；`User` 内部经主体解析得到互斥过滤后角色集（T-PERM-075），空 `Roles` 不回退 `User`（C04） |
| 目标 | `TypeOperation` / `TargetClause` / `DecisionTarget` / `ResourceRef` / `TypeOnly` / `ByCode` / `ByEntityId` | 一个 `DecisionTarget` 是一组子句构成的共同候选集合；要么全为类型级子句，要么全定位实例，不得混用 |
| 父要求 | `ParentRequirement` | depend_on 主资源上下文：主资源定位与父操作码集 |
| 读取与展示 | `ReadMode`（CACHED_SNAPSHOT / FRESH_DB）/ `PresentationExpansion`（NONE/PARENTS/CHILDREN/BOTH） | 读快照或直查数据库由调用方按用途给出；展示展开只影响展示面 |
| 调用方上下文 | `CallerContext` / `CallerContext.fromCallerMap` | SDK context Map 的受信解析（clientIp 键提取；顶层 evaluatedAt/timestamp 结构拒绝 400） |
| 请求 | `DecisionRequest` / `ResourceListRequest` / `ScopeRequest` / `RawFactsRequest` / `AdmissionCheckRequest` / `AdmissionCandidatesRequest` | 每种用途一个强类型请求；结构错误在构造/入口校验时以 `QueryValidationException` 拒绝（零权限 I/O）；不同目标可携带不同主资源上下文（关联资源的请求内记忆按主资源上下文隔离，同值父要求只判定一次）；`RawFactsRequest` 与 `AdmissionCandidatesRequest` 不评估当前环境，不携带 `CallerContext` |
| 结果 | `DecisionBatchResult` / `DecisionOutcome` / `DecisionExplain`；`ResourceListResult`；`ScopeResult` / `ScopeGroup`；`RawFactsResult`；`AdmissionCheckResult` / `AdmissionCandidatesResult` | 每种请求对应一种结果，不互相冒充；`QueryContractModelsTest` 锁定非判定结果不暴露授权布尔 |
| 共用事实 | `GrantFact` / `StageFacts` / `PresentationEntry` / `EffectiveOperationEntry` / `Descriptions` / `CollectionStatus` / `DenyReason` | raw/retained 分阶段事实、展示投影与描述块 |
| 内核 | `EngineKernel` / `RunContext` / `SubjectResolver` / `OperationCatalog` / `OperationDefinition` / `FactStore` / `PolicyEvaluator` / `ConditionEvaluator` / `AssociationFilter` / `DecisionCore` / `CandidateSelector` / `ExecutionObserver` / `EngineLimits` | 运行态生命周期、六大组件与阶段算法 |
| 故障/证据/观测 | `QueryExecutionException` / `QueryValidationException` / `AdmissionConfigurationException` / `QueryBudgetExceededException` / `ConflictEvidence` / `QueryAuditCollector` / `QueryEngineMetrics` / `MicrometerQueryEngineMetrics` | 结构错误、技术故障与准入配置故障分型；每次执行结束一次受控证据输出与终态指标 |

`RolePermEntry`（`engine.vo`）为 `ROLE_PERM_SNAPSHOT` 缓存载荷的**边界例外保留对象**
（`List<RolePermEntry>`，`RolePermEntryMapper.toEntry` 构造，禁止裸 new）；共享内核 `FactStore` 在读取边界
转换，授权事实只以 `GrantFact` 进入评估。

### 3.3 执行管线（共享内核 + 分阶段）

操作准入在解析要求时使用新鲜完整目录校验，再按蕴含边闭包取覆盖该要求的操作 ID 集
（`OperationCatalog.covering`；T-ACCESS-172 取代位掩码 coveringMask，T-PERM-098 的单比特写侧约束随位掩码
退役）。要求对应的操作缺失或映射引用损坏时抛 `AdmissionConfigurationException`，接口映射 20071；一个
服务快照批量候选构建中的任一要求失败即整份失败，不投影部分结果。与当前要求无关的操作缺失不阻断，
详细边界见 [契约 §12/§25.4](../access-service-api-contract.md#operation-admission-protocol)。

```
EngineKernel.execute（三个执行器共用）
    │
    ├─ 结构校验（零权限 I/O）：tenantId / subject / User.userId / Roles.roleIds / context
    ├─ RunContext：固定评估时刻、本次执行独立的预算累计器与请求内记忆
    ├─ 调用方上下文边界（深度/节点数/字符数，超限拒绝——先于任何权限读取）
    ├─ 主体解析（SubjectResolver）
    │     User → resolveEffectiveRoles（EFFECTIVE_ROLES）＋ computeRoleMutex（ROLE_MUTEX_RULE）双删，
    │     命中对记入本次证据；Roles 原样采用，不解析用户、不做角色互斥
    ├─ 执行体（见下）
    └─ 收尾（ExecutionObserver）：冲突证据一次受控输出 → 观测摘要 → 终态指标 → 释放运行态
       运行中的其他技术故障统一包装 QueryExecutionException（不当作拒绝、空清单或半批结果返回）

DecisionExecutor.check（判定）
    ├─ 无角色 → 全部目标 NO_ROLE（零权限 I/O）
    ├─ 操作解析：目标操作 → 资源类型 ＋ 能命中它的授权操作 ID 集（covering）
    ├─ 关系核验（带主上下文且类型声明关联）：目标不存在、跨归属或类型不配对的子句
    │     不进入任何判定阶段（拒绝原因 RESOURCE_NOT_IN_PARENT_CONTEXT）
    ├─ TYPE_GRANT：按「类型 × 覆盖操作 ID 集」一次装载整类授权行 → 按目标还原候选
    │     → 关系适用性过滤 → depend_on 父绑定 → 条件评估 → 权限互斥
    │     类型级目标到此为止；实例目标在类型级有保留事实即短路（跳过 INSTANCE）
    ├─ INSTANCE：ByCode 解析实体 → 继承目标取祖先闭包（相关类型按关联边界）
    │     → 按「类型 × 覆盖操作 ID 集 × 实体」一次装载 → 按子句配对还原候选
    │     → 关系适用性过滤 → depend_on 父绑定 → 条件评估 → 权限互斥
    └─ 逐目标出结果：任一阶段有保留事实即允许；拒绝原因见 §3.6

ScopeAndResourceExecutor（清单 / 范围 / 原始行）
    ├─ listAccessibleResources：整份授权清单（快照）→ 条件评估 → 权限互斥
    │     → 展示投影与有效操作投影 → 描述块
    ├─ queryScopes：整份授权清单（readMode）→ 用同一份清单判主资源父权限（不通过整体拒绝、不收集范围）
    │     → depend_on 父绑定 → 关系适用性过滤 → 条件评估 → 权限互斥 → 四态分组
    └─ listRawFacts：整份授权清单（readMode）原样返回，只留存储损坏诊断

AdmissionExecutor（准入）
    ├─ checkAdmission / collectCandidates 共用：要求解析（配置故障优先于 NO_ROLE）
    │     → ALL/实例原行一次装载 → 子行批量核父结构（无效行告警剔除）
    ├─ checkAdmission：按当前环境评估本行条件，存在通过的候选即可进入
    └─ collectCandidates：只核公共条件可用状态，候选按条件身份完整保留并带出编译结果（授权行 ID → 编译结果）
```

**共享装载不变量**：同请求内全部目标的类型/操作解析、整类与实例 SQL、闭包 CTE、条件装载全部请求级
合并（N 增大 mapper 调用次数不变——`BatchAuthCheckPgIT` ②计数锁）；空目标集守卫——可解析实体并集为
空（纯类型级批/全幽灵 code）不调闭包 CTE 与实例 SQL（空 foreach `IN ()`=500 / `<if>` 空集无界装载）；
分块 SQL 在互斥计算前合并实际行（>500 子句的目标集按 SqlBatches 分块后汇总，`ExecutorPgIT` 锁）。
无角色短路不打开条件与互斥求值器，不产生任何规则读取；清单/范围/原始行三条读取都先做「角色集为空
即不查授权」的守卫。

<a id="association-parent-sources"></a>
**资源关系的父来源收集（2026-10-21 用户确认，T-ACCESS-148 已实现）**：需要计算子权限的范围查询与带父上下文 check/batchCheck，完整收集当前父上下文中满足条件及互斥规则的主授权；父类型 ALL 命中不再遮蔽具体主资源授权下面的子权限。该范围取代原 P05 的父实例短路边界；普通不计算子权限的布尔检查保持既有快速路径。绑定集仍来自真实有效主授权 ID，不用子行反推父授权已通过。共同求值、条件及互斥不另建算法；完整关系语义见[资源关系设计](../resource-association.md#authorization)。

带主上下文且类型声明为 EXCLUSIVE/SHARED 时，读取部件批量读取当前类型声明、主资源、归属与整类引用；这些目录事实只在本次执行内记忆。相关目标在 TYPE_GRANT 之前核验，避免 ALL 短路放过幽灵、停用或跨归属对象；每个 OR 子句保留操作与目标配对。阶段候选在条件/互斥求值之前过滤关系适用性，范围查询同源处理 DIRECT 与 DEPENDENT。范围投影保留真实授权事实，EXCLUSIVE ALL 的有效对象另外作为不可变描述输出，在既有输出预算内查询并投影 INSTANCE/EMPTY；SHARED ALL 保持原含义。NONE、无主上下文和准入阶段保留各自语义；准入不虚构业务主资源，最终关系校验仍在业务请求中进行。

### 3.4 判定面继承（目标闭包）与展示面展开（两语义拆分）

**判定面继承**（`DecisionTarget.inheritAncestors`）：作用在**查询前**扩大目标集——查目标 X 时把
X∪同类型祖先链作为查询目标集（改变 allowed/denied）。

- **闭包实现**：`ResourceEntityMapper.selectSelfAndAncestorClosureBatch` 递归 CTE 上溯（UNION 组合
  去重防环，T-PERM-044 先例；`delete_flag=0` 软删截断；`resource_type` 同类型过滤**止步同类型**）。
  不走全量图（管理 API 每调用 1-3 门禁，逐次加载全租户资源不可接受）。
- **关联上下文闭包**：EXCLUSIVE/SHARED 使用批量关系闭包，判定上溯在停用、软删、异类型节点处停止；
  EXCLUSIVE 还在不同主资源归属处停止。带主上下文与不带主上下文的目标不共享过滤后的闭包结果。
- **默认值矩阵**（Q12 口径延续）：管理面写门禁（QueryGate 两轨）**开**；读过滤面（组织可见/菜单
  可见/日志过滤）**开**；`/api/access/auth/check`、batch-check **关** + `inheritMode` 参数显式开
  （PARENT/BOTH）；网关快照天然关（API 扁平无树）；清单/视图面不适用（无目标集）。
- **批量拒绝回映射**：`QueryGate.getDenied*` 逐目标独立判定后回映射输入键（T-PERM-095 起逐目标
  语义——独立目标各自 PERM_MUTEX，不再跨目标合并评估）；条目挂祖先实体经闭包命中映射回请求目标
  （条目挂祖先、请求目标不在条目实体集不得误判 DENIED，`TargetModeClosurePgIT` 锁）。
- **deleteRoles 等价性**：级联根的门禁判定按闭包评估；任一子孙祖先链必含级联根（「级联根有权=
  整棵可删」为闭包语义的自然结果）。
- **读过滤面落位**：组织可见性走 `getDeniedResourceCodes` 批量轨自动获得闭包；菜单可见性
  （`getEffectiveResourceAccess`）取清单的 CHILD 展示行（`listAccessibleResources` 以
  `PresentationExpansion.CHILDREN` 调用，展开行引用同一授权）并入可达实例集。

**展示面展开**（`ResourceListRequest.expansion`，CHILDREN/PARENTS/BOTH/NONE）：作用在**查询后**
为保留事实派生展示行（`PresentationEntry`，`Derivation.PARENT/CHILD`；对外 `grantSource=INHERITED`）
——不新增授权、不改变条件与父绑定，只改变返回集合内容。展开行的展示实体按资源树下溯/上溯批量 CTE
取得，不走全量图；软删节点截断（不带主上下文的展开不看启停状态，带主上下文的判定闭包另在停用
节点停止，见本节判定面继承）。scopeAll 条目
（`resourceEntityId=null`）不参与展开。query-resources 的树扩展（原 `expandResourceScope` AppService
重复实现）已收编本轨道（includeChildren/includeInherited → CHILDREN/PARENTS/BOTH/NONE，判定与展示分离）。

### 3.5 条件评估、互斥与审计证据

**TRACE 访问边界（T-PERM-102，2026-10-04 确认）**：外部查询不开放 TRACE；生产适配层不请求诊断轨迹（`DecisionTarget.includeExplain=false`），外部 DTO 不透传 trace。引擎内部的显式诊断规格供可信内部代码与测试验证真实执行阶段，不增加无调用方的身份/诊断授权机制。未来新增对外或运维诊断入口，必须先定义身份来源和诊断授权后再启用 TRACE；当前没有此入口，不宣称已有诊断门禁。

<a id="permission-diagnostics-status"></a>
**管理诊断交付状态（Q-060，2026-10-17 用户明确暂缓）**：当前权限诊断入口与授权变更时间线暂不启动，继续保留问题跟踪；后续须由用户明确重启并确定交付范围及诊断授权。既有运行时查询、解释字段与上述 TRACE 边界保持不变；暂缓不代表该能力已交付或问题已关闭。

- **读取与评估口径（入口上焊死）**：清单（`listAccessibleResources`）与范围（`queryScopes`）完整评估；
  判定（`DecisionExecutor`）逐阶段评估；原始行读取（`listRawFacts`）不评估、不互斥，保留存储形态
  （转授写校验面看原始授权行）；准入候选收集（`collectCandidates`）只核条件可用状态并保留条件身份，
  由网关用真实请求上下文重评（T-PERM-017 C3 语义）；带条件行的编译结果随候选结果带出（`PolicyEvaluator`
  经条件会话取 `compiledRule` / `compiledInline`，执行器不接触条件存储），装配器据此给快照候选标显式条件身份：
  只引用 `request.*` 的条件下发规范化文本、由网关本地求值，其余带条件分支回源在线判定（T-ACCESS-176）。
- **条目互斥（PERM_MUTEX）**：按共同候选集合判定——一个目标的子句集内两端同场按共同集合拒绝
  （D02）、同目标挂两端必须拒绝（D03）、独立目标各自判定（D01，T-PERM-095）、条件先摘互斥一端后
  不产生虚假冲突（D04——条件→互斥固定序）。
- **角色互斥（ROLE_MUTEX）进主体解析**（T-PERM-075）：`User` 主体经共享内核 `SubjectResolver` 解析
  （`resolveEffectiveRoles`＋`computeRoleMutex` 双删叠加，三个执行器同源）；写守卫看原始持有窗口经
  `SubjectDomainService.batchResolveRawHoldings`，不经此入口；授权时校验沿 T-PERM-063 落地（§2.4 守卫族）。
- **条件上下文**：`CallerContext`（调用方层：clientIp 受信提取 + attributes）＋ `RunContext` 单时钟
  （请求级唯一 evaluatedAt）→ `ConditionEnvironment`（clientIp/evaluatedAt/attributes/userId/被访问资源）由条件求值器绑定 CEL 变量：`request.*` 的日期时间按部署级条件时区 `access.condition.timezone` 自请求级 evaluatedAt 换算（不回退本机时钟）；`subject.*` 仅在表达式引用时读取主体画像（`SubjectProfileSource` 读 IAM 用户表，一次执行至多一次）；`resource.typeCode/code` 取被访问资源（清单/范围查询取授权行自身资源），业务 attributes 绑定到 `resource.attrs`；评估记忆按（规范化表达式, 被访问资源）区分。
- **IP 网段匹配 `cidrMatch(ip, cidrList)`（T-ACCESS-175 自 T-PERM-109 的 CIDR 参数口径平移）**：`CidrMatch` 纯字节级实现，
  校验与匹配共用同一套字面量解析器，全程无 `InetAddress.getByName`；客户端 IP 畸形或名单含任一非法网段即抛错，
  判定器按求值失败处理——白名单 `cidrMatch(...)` 与黑名单 `!cidrMatch(...)` 同为 fail-closed（返回 false 会在取反后放行）。
  先全量校验再匹配，合法项命中不得短路遮蔽后面的非法项；IPv4-mapped 与 IPv4 跨族归一后比较，合法 /0 与单地址用途保持。
  行为由 `CidrMatchTest` 逐项锁定。
- **属性存在性 `has()`（T-ACCESS-175）**：运行时只开放 `has` 标准宏，且只作用于 `subject.attrs`、`resource.attrs` 的键
  （`has(request.ip)`、`has(resource.code)` 这类对非映射变量的引用按无效表达式拒绝）；`exists`/`all`/`map`/`filter`
  展开为对列表的遍历，不开放。`has` 展开为存在性测试，键存在为 true、缺键为 false；直接取不存在的键会求值出错
  并按不通过处理，所以「属性缺失也满足」须写成
  `!has(resource.attrs.department) || resource.attrs.department != 'finance'`。行为由 `CelConditionRuntimeCompileTest`、
  `CelConditionRuntimeEvaluateTest` 锁定。
- **审计证据（T-PERM-088）**：`ConflictEvidence` 按 execution＋item＋stage＋ruleRef 聚合，
  `ExecutionObserver` 在每次执行结束时一次受控输出（`QueryAuditCollector`：幂等闸、输出/聚合期异常
  不覆盖主异常、A04 标 EXECUTION_ERROR_AFTER_CONFIRMED_STAGE）；单行单规则结构化摘要（截断到 512
  字符）；角色对证据沿旧 1h 去重、PERM 规则不去重。T-ACCESS-164 起证据不再落库，改为判定线程内
  同步输出的 `CONFLICT_DETECTED` WARN 日志，无异步池与独立事务；输出失败回滚该条去重标记。证据通道的
  退役范围见[服务架构·判定证据提交目标](../access-service-architecture.md#query-evidence-submission)。

**操作准入（T-ACCESS-057）**：准入固定跳过 PERM_MUTEX，父行只核同租户、同角色、未软删和单层主行结构；不评父条件、不执行父目标检查。`GrantFact.admissionCandidateKind()` 区分 ALL、INSTANCE 与 CONTEXT_DEFERRED，父运行时判断延后业务。在线与候选收集共用新鲜操作目录和候选查询，不读清单结果。准入 FACTS 批量核公共条件四态（内联条件随授权行，不读条件表），坏条件排除并记诊断，不按当前环境筛除有效规则。在线成功可逻辑短路，拒绝必须穷尽；候选收集对每个要求完整收集。条件求值走共享 CEL 运行时；读取故障整体抛技术异常。协议与审计范围见[契约总册 §25.3](../access-service-api-contract.md#operation-admission-protocol)。

### 3.6 结果模型与外部响应转换

- **`DecisionOutcome`**（判定结果）：`allowed` ＋ `reason` 词表
  （NO_ROLE/NO_PERMISSION/CONDITION_NOT_MET/PERMISSION_CONFLICT/DEPENDENT_NOT_IN_PARENT_CONTEXT/RESOURCE_NOT_IN_PARENT_CONTEXT
  ——外部响应 reason 字符串与枚举 name 1:1）＋ matchedRoleIds/matchedPermissionIds/conditionEvaluated
  ＋ 按需诊断轨迹（`DecisionExplain`：主体解析、实际执行阶段的 raw/retained 事实与互斥命中、父判定摘要；
  只解释本次实际执行，不重评条件、不补跑被跳过的阶段）。拒绝原因取自阶段事实：有候选且实际命中
  权限互斥为 PERMISSION_CONFLICT，否则为 CONDITION_NOT_MET；无候选时依次为关系适用性排除
  （RESOURCE_NOT_IN_PARENT_CONTEXT）、父绑定排除（DEPENDENT_NOT_IN_PARENT_CONTEXT）、NO_PERMISSION。
- **`ResourceListResult`**（可访问资源清单）：`status`（NO_ROLE/NO_MATCH/FILTERED_EMPTY/PRESENT）＋
  保留事实 `retained` ＋ 展示投影 `presentation` ＋ 有效操作投影 `effectiveOperations` ＋ 描述块与
  清单涉及的类型码。
- **`ScopeResult`**（数据范围）：`status`（NO_ROLE/NO_PERMISSION/GRANTED）＋ 主资源上实际通过的父操作
  ＋ 绑定后评估前的候选事实与评估后保留事实 ＋ 描述块（含 EXCLUSIVE 类型的专属范围）＋ 每个范围
  要求一组的四态分组（区分 DENIED（无授权覆盖）与 EMPTY（有覆盖但评估后清空）的事实源）。
- **`RawFactsResult`**：主体的原始授权行（未评估），`status` 区分无角色与有角色无授权行。
- **`AdmissionCheckResult`**：可进入或不可进入的原因（NO_ROLE/NO_CANDIDATE/CONDITION_NOT_MET），
  不含「最终许可」布尔——可进入只表示存在候选，业务仍须对具体资源做最终判定。要求对应的操作未知
  或映射引用损坏抛 `AdmissionConfigurationException`（与当前要求无关的操作缺失不阻断，范围见契约
  §25.4），接口层映射 HTTP 200＋20071；准入配置错误优先于 NO_ROLE，普通查询主体短路不变。
- **`GrantFact`**：保留/原始授权事实（permissionId/roleId/resourceEntityId/operationPermissionId/conditionId/
  scopeAll/grantSource）；视图装配按源授权行主键关联投影行
  （GrantFact.permissionId ↔ EffectiveOperationEntry.sourcePermissionId）。
- **`PermResultUtils`**：判定结果→既有外部响应的**纯转换**（toAuthCheckResp；
  不经中间结果对象，设计 §9.1；toCheckInterfaceResp 已随 T-ACCESS-062 旧协议退役删除）。需要 matched id 集合的内部场景直接消费引擎结果。

**check 族拒绝解释（T-PERM-107）**

最终判定复用判定单元的阶段事实与 mutexHits：有有效候选且最终拒绝时，实际命中过权限互斥返回 PERMISSION_CONFLICT，否则返回 CONDITION_NOT_MET；混合阶段的条件失败与互斥命中同时出现时，互斥优先（2026-10-06 用户定案）。NO_ROLE、NO_PERMISSION、DEPENDENT_NOT_IN_PARENT_CONTEXT 的既有优先级和主体解析保持。check/batch-check 不请求诊断轨迹；允许和拒绝的 conditionEvaluated 均从绑定后原始候选中是否存在挂条件事实同源派生，不以最终保留集合或 reason 是否拒绝代替。外部仅返回布尔事实，不暴露原始候选或内部规则证据，批量每项与单点语义一致。

### 3.7 内部 scopeAll 与对外 scopeMode 映射

`scopeAll` 是 `RolePermEntry` / `role_resource_permission.scope_all` 的内部一等维度，判定按阶段
单独消费；对外协议统一由装配器映射为 `scopeMode`。

| 装配器              | 映射方式 |
| ------------------- | -------- |
| `PermViewAssembler` | 按 `resourceType` 分组输出全量范围视图项，对外使用 `scopeMode=ALL` |

query-scopes 四态分组（T-PERM-009 契约维持）：分组在 `ScopeAndResourceExecutor` 内完成——评估前无授权
覆盖该范围操作 DENIED、有覆盖但条件/互斥评估后清空 EMPTY、保留事实含整类授权 ALL（EXCLUSIVE 类型
收窄为当前主资源的有效对象：有对象 INSTANCE、无对象 EMPTY）、仅实例 INSTANCE（depend_on 过滤、
关系适用性与评估都在执行器内；requirements=类型×操作全组合）。AppService 只留线格式平移。

### 3.8 对外接口

| 接口         | 路径                                     | 引擎消费形态 |
| ------------ | ---------------------------------------- | ------------- |
| 单次鉴权     | `POST /api/access/auth/check`              | 适配层构造单目标 `DecisionRequest`（无编码目标→类型级目标；有编码→实例目标；inheritMode 显式开闭包） |
| 批量鉴权     | `POST /api/access/auth/batch-check`        | 多个独立目标一次 `DecisionRequest`（目标键=输入下标，原序/重复项对齐；见 §3.10） |
| 资源权限查询 | `POST /api/access/auth/query-resources`    | `listAccessibleResources`；树扩展=展示展开 |
| 范围权限查询 | `POST /api/access/auth/query-scopes`       | `queryScopes`（`ReadMode.CACHED_SNAPSHOT`）；四态分组由执行器给出 |
| 操作准入在线判定 | `POST /api/access/auth/interface-admission` | `checkAdmission`（请求路径经共享 `normalizedPath` 规范化后按 `AdmissionRouteTable` 取全部命中/歧义 20070/悬空 20071→唯一要求；T-ACCESS-059 / T-ACCESS-181） |
| 操作准入路由表快照 | `POST /api/access/auth/interface-admission-routes` | 读取该服务完整启用路由并解析要求（悬空 20071）；`InterfaceAdmissionSnapshotAssembler.compileRouteTable` 校验路径模式并编译为精确路径表＋预编译 `PathPattern`（不是精确路径或前缀加 /** 的模式整份 20071）；configGeneration 构建期自一致校验（T-ACCESS-059 / T-ACCESS-181） |
| 操作准入候选快照 | `POST /api/access/auth/interface-admission-candidates` | 全部去重要求一次 `collectCandidates`；`InterfaceAdmissionSnapshotAssembler` 投影候选分支（T-ACCESS-176：每个候选带显式条件身份 `conditionKind` / `conditionExpression`，只引用 `request.*` 的条件下发规范化文本，顶层单源携带 `conditionTimeZone`）；构建期同样做 configGeneration 自一致校验（候选按服务路由的要求集合投影；T-ACCESS-181） |
| 权限串/菜单派生 | `POST /api/access/permission-view/effective-permission-codes`（及 `user-menu` 内部派生） | `listAccessibleResources`（保留事实＋展示投影＋有效操作投影＋描述块） |
| 转授校验     | `PermissionGrantDomainService.checkCanGrant` | `listRawFacts`（`ReadMode.FRESH_DB`，写校验面新鲜度；操作定义装载留领域侧） |

### 3.9 边界声明与回归面

- **旧执行体退役（T-PERM-092 / T-ACCESS-173）**：旧 `PermQueryEngine`/四旧 DTO/`TargetMode`/`ResolveContext`
  与混批协议壳均删除，X04 退役锁=`QueryBoundaryArchitectureTest`（主源码再现即红）；`QueryGate` 薄门面
  约束同测试锁定（仅依赖执行器与引擎共享词汇，禁止注入权限 Mapper/解析角色/条件互斥服务）。回退口径
  （R2 定案）：索引问题回退到**同一核心**的扫描；投影问题只回退投影；代码级故障退到最小正确性修复
  基线（本地 tag `r2-baseline-correctness`，T-PERM-083+095）；禁用安全检查不是回退方案。
- **查询侧缓存入口（T-ACCESS-173）**：引擎查询路径上六类缓存的读取全部经共享内核——`EFFECTIVE_ROLES` 与
  `ROLE_MUTEX_RULE` 经 `SubjectResolver`，`TYPE_VALUE`/`TYPE_CODE` 的批量解析经 `FactStore`，`CONDITION_RULES`
  经 `PolicyEvaluator`，`ROLE_PERM_SNAPSHOT` 仅 `FactStore` 按 `ReadMode.CACHED_SNAPSHOT` 消费；对应的批量
  入口方法只允许 `engine.kernel` 调用（`QueryBoundaryArchitectureTest` 锁定，内核之外直接调用即绕开
  共享内核）。能力包内的单点类型解析（`resolveTypeValue`/`resolveTypeCode`）不在该锁内，沿用既有缓存读写。判定与准入的授权行直接查库、不经快照。
- **缓存边界**：ROLE_PERM_SNAPSHOT（=List\<RolePermEntry\>，L2_ONLY）/
  EFFECTIVE_ROLES / 网关快照键与失效不因引擎切换改变（目录代码随 T-ACCESS-059 切换、T-ACCESS-181 拆为两层：
  gw:interface-admission-routes 与 gw:interface-admission-candidates，schema 隔离 N22）；已删除的旧 DTO 与混批协议类型全仓零序列化点，
  缓存载荷无需兼容动作；ORG_VISIBILITY 由 PermissionChangeAspect 租户级
  evictAll 覆盖；操作定义不进缓存（OPERATION_PERMISSIONS_BY_TYPE 操作目录缓存已随 T-PERM-113
  退役，普通判定与准入同走请求内新鲜目录——判定/互斥/展示共用一次装载，写路径无缓存失效）。
- **OAuth2 委托链路显式排除**（2026-08-22 用户决策维持）：OAuth2 资源服务器链路
  （access.oauth2.resource-paths 显式开放路径 + delegatedClientId 独立映射，T-ACCESS-013）不接入
  权限判定面——重构不得误接入。
- **回归面**：`QuerySemanticsBaselinePgIT`（六族消费面 golden，固定事实集 R2BaselineFixture）＋
  `MutexSemanticsCharacterizationPgIT`（PQ-01/06 反例锚终态）＋ `TargetModeClosurePgIT`（三态互不
  串义/闭包/软删截断/inheritMode 接通/depend_on 上下文——T-PERM-092 起服务面驱动）＋
  `BatchAuthCheckPgIT`（批量化①-⑪）＋ `AuthorizationChangeInvalidationPgIT`/`AutoGrantEngineContractPgIT`
  （失效链/自动授权契约，T-PERM-092 起服务面驱动）＋ `ExecutorPgIT`/`FactStorePgIT`/`QueryBudgetPgIT`
  （引擎核心验收）＋ 执行器、内核与 `QueryGate` 单测族＋ 架构测试（mapper 边界/薄门面/退役锁/缓存入口锁）。
- **遗留衔接**：[T-PERM-036](../../archive/2026-10-20/tasks/T-PERM-036.md) 已获整计划执行授权并完成 scopeMode 到真实业务 SQL 的定向链路验收，当前完整回归状态见任务卡；不恢复旧执行器。

### 3.10 批量判定（batchCheck 一次请求多目标）

`batch-check` 语义=多个独立目标一次 `DecisionRequest` 批量表达（禁循环 N 次公开调用；
T-PERM-089 起，替代旧 queryBatch A+ 形态——wire 契约零变化：请求/响应 JSON、1000 上限、reason
词表、matched 字段族不变）。`PermissionCheckAppServiceImpl.batchCheck` 只做参数组装与结果拆分
（目标键=输入下标，原序/重复项天然对齐）。

- **请求级单一评估时刻（a2 定案延续）**：`RunContext` 单时钟钉住全链（全部目标评估、父判定、
  条件评估共用同一 evaluatedAt）——时间类条件观测粒度为**批**而非目标，跨时间边界的大批量不出现
  「前一半放行、后一半拒绝」的批内漂移（`BatchAuthCheckPgIT` ⑦时间窗锁）。
- **请求级父上下文**：同值 `ParentRequirement` 可挂多个目标，按值只判定一次；父类型/父编码空白
  归一为无父（父判定必不命中语义等价）。
- **共享装载**：类型/操作解析、整类/实例 SQL、条件装载全部请求级合并（②计数锁：N=10/100 下
  mapper 调用次数不变）；公共条件规则按请求内增量装载（同 conditionId 跨阶段至多回源一次，⑪锁；
  仅 OK 入正缓存、失败态 fail-close，⑨锁）；内联条件取授权行上的表达式编译求值，评估记忆按（表达式, 被访问资源）区分（T-ACCESS-175）。
- **逐目标互斥语义**：各目标候选集合独立评估（⑤真锁）；冲突证据按目标独立成行
  （⑧锁：两目标同规则冲突=两条 CONFLICT_DETECTED 证据日志行，单行单规则结构化摘要）。
- **reason 双轨**：类型级目标原因（整类授权条件清空→CONDITION_NOT_MET，实际权限互斥命中且最终拒绝→PERMISSION_CONFLICT /
  NO_PERMISSION）；实例目标优先级（PERMISSION_CONFLICT ＞ CONDITION_NOT_MET ＞ RESOURCE_NOT_IN_PARENT_CONTEXT ＞
  DEPENDENT_NOT_IN_PARENT_CONTEXT ＞ NO_PERMISSION）；整类授权评估通过即放行（幽灵 code 同放行，
  短路优先）；NO_ROLE/USER_NOT_FOUND 整批前置；拒绝项 matched 字段族恒空列表。
- **空目标集守卫**：纯类型级批/全幽灵 code 不下推实例 SQL 与闭包 CTE（1000 项上限形态禁
  500，④锁）。
- **等价差分**：check()×N vs batchCheck 逐目标对拍 allowed/reason/matched（按集合比较，①锁）。

### 3.11 观测落地与上线门槛（T-PERM-094，2026-10-01）

**已采纳目标与当前实现差异**：普通操作目录、查询计算预算转日志、判定证据提交的目标分别见[目录一致性](../access-service-architecture.md#operation-catalog-consistency)、[查询观测边界](../access-service-architecture.md#query-observation-boundary)、[证据提交](../access-service-architecture.md#query-evidence-submission)。其中普通操作目录统一已随 T-PERM-113、查询计算预算转日志已随 T-PERM-115（均 2026-11-02）、判定证据专属提交曾随 T-ACCESS-152（2026-11-09）实施，后随 T-ACCESS-164 与证据落库一并退役（证据改为本地 WARN 日志）。具体退役与保留边界按所链主题及其任务验收执行。

- **指标面（Micrometer 绑定已落地）**：`MicrometerQueryEngineMetrics`（engine.kernel 包）把
  `QueryEngineMetrics` 端口接入 MeterRegistry——`access.query.stage`（Counter，selection/stage/outcome；
  整类授权短路率与无角色短路率观测载体）、`access.query.execution`（Timer，outcome，直方图开启，
  P50/P95/P99；`BUDGET_EXCEEDED` 单列容量信号与其余技术故障分开告警）。打点失败由 `GuardedQueryEngineMetrics` 防御包装吞掉（warn 不放大为查询故障；
  观测器在构造时统一接入，`EngineConfiguration` 装配路径同覆盖——T-PERM-094）。
  端口低基数锁（枚举+布尔+long 时长标量白名单）=`QueryAuditAndTraceTest` 结构锁；超限细分观测锁同册。
- **监控口径承载分配（§10.5 五类面的落位）**：阶段终态/执行终态与时长=引擎指标（上；证据提交失败指标已随 T-ACCESS-164 退役）；
  回源失败、fail-closed 兜底与准入技术故障=网关既有指标（`gateway.perm.unreachable/fallback` 族）；
  阶段级延迟拆分与定义缺失分布不新增指标（2026-10-01 拍板「计数+执行时长+超限细分」档），由
  执行时长＋阶段短路率计数与拒绝 reason 日志承载；「准入成功而业务拒绝」为预期分层行为，
  不配置为系统错误告警。
- **暴露面**：actuator+prometheus 经独立管理端口（`ACCESS_MANAGEMENT_PORT:9101`，默认回环
  `ACCESS_MANAGEMENT_ADDRESS:127.0.0.1`），主端口 9100 无任何 `/actuator/**`（沿 gateway T-GW-007
  先例；e2e/并行环境以 `--management.server.port=0` 随机化）。
- **性能实测基线**：T-PERM-093 本机测量登记为上线门槛的实测证据（1000 项稀疏热缓存 P50 扫描
  47.1ms/选择性索引 30.8ms、N=1 约 5.0ms、5 万授权+1 万项容量样本通过），不承诺生产 SLA 数字
  （2026-10-01 拍板「实测基线登记」）；结构硬门槛（不逐类型查询/无规则不装载/不静默截断等）
  随全量回归复测。
- **灰度差异归类**：与旧执行的已知差异按五类归类（PQ-01/06 预期修复、FACTS 完整性/新空角色契约、
  同源首次读取复用、方案 A 新准入语义、意外回归=0 容忍），逐条明细与证据指针见
  [T-PERM-094 任务卡](../../archive/2026-10-01/tasks/T-PERM-094.md)；X03 微差基线锚=`QuerySemanticsBaselinePgIT`。
- **回退目标**（见 §3.9）：索引问题回退同一核心扫描；投影问题只回退投影；代码级故障退
  `r2-baseline-correctness` tag（T-PERM-083+095）。

<a id="implementation-query-observation-plan"></a>
**查询观测实施清单（T-PERM-114 定稿 2026-11-02，[T-PERM-115](../../archive/2026-12-04/tasks/T-PERM-115.md) 同日实施完毕；目标与拍板见[服务架构·查询观测边界](../access-service-architecture.md#query-observation-boundary)；消费点随 T-ACCESS-173 迁入共享内核）**：

- **退役字段→观测线**（移除拒绝、保留计数；`accessmesh.query.limits` 键名/默认值不变，0=不告警）：
  - `maxItems`：`Budget.input`（items=本次请求的目标或要求个数；selections=其子句数与共享父要求的
    父操作数之和，同值父要求按值只计一次）只观测。
  - `maxGrantRows`：`Budget.grants`——`FactStore` 的清单读取（快照命中与回源装载）与判定/准入的精确查库装载。
  - `maxClosureEntries`：`Budget.closures`——`FactStore` 的祖先/后代闭包与 `AssociationFilter` 的关联上下文闭包。
  - `maxCandidatePairs`：`Budget.candidates`——判定阶段候选选择后、清单/范围/原始行装载后、准入逐要求选择后。
  - `maxOutputEntries`：`Budget.outputs`——展示投影逐行、有效操作投影逐行、描述块规模、EXCLUSIVE 专属范围行数；
    **输出读取上限与 SQL LIMIT 整体移除（真实范围全量读）**；`add` 内 `Long.MAX_VALUE` 溢出防御保留现抛出形态（理论不可达）。
  - `maxAuditEvidence`：`Budget.evidence`（互斥命中规则）只观测；证据自 T-ACCESS-164 起为进程内 WARN 日志，无提交饱和策略。
  - `deadline`：`Budget.checkpoint()`——内核入口（主体解析后、执行体后）与执行器/阶段算法的循环内，只观测；`Budget.started` 计时保留供摘要耗时。
- **保留字段**（零改动）：`maxContextDepth/Nodes/Characters`（`Budget.inputContext` 上下文遍历，内核入口先于任何权限读取）、`maxSnapshotRoutes/Bytes`（`EngineLimits.snapshotRoutes/Bytes` + `InterfaceAdmissionSnapshotAssembler.checkPayloadSize`）——继续抛 `QueryBudgetExceededException`（对外 500+99999）。
- **异常/指标**：`QueryEngineMetrics.ExecutionOutcome.BUDGET_EXCEEDED` 语义收窄为仅保留边界超限（接口与 Micrometer Javadoc 同步订正）；`QueryBudgetExceededException` 仅保留边界抛出，退役字段超阈不再是失败终态。
- **观测摘要**：`ExecutionObserver` 在每次执行结束时（冲突证据日志输出之后、`metrics.executionCompleted` 同点）输出结构化单行：`executionId`、`tenantId`、`items`、`selections`、`grantRows`、`closureEntries`、`candidatePairs`、`outputEntries`、`evidence`、`elapsedMillis`、`outcome`；任一观测线触发→同次仅一条 WARN（含触发字段清单）替代 DEBUG；成功与失败执行各一条；日志/计数失败不得改变查询结果（Guarded 防御形态）。
- **测试去向**：`EngineLimitsTest` 观测断言（context 深度/负数配置保留）；阶段算法用例的超限失败断言改观测或移除；`QueryAuditAndTraceTest` BUDGET_EXCEEDED 分类用例收窄为保留边界形态；`InterfaceAdmissionSnapshotLimitsTest`/`InterfaceAdmissionHeavyPgIT` 保留不动；摘要日志字段/单条 WARN/失败摘要单测在同册。
- **契约随实施订正**：§18.1 执行容量（预算超限→上下文边界+观测说明，锚点由 superseded 册改指本清单）、§12.6 专属范围预算句（计数/超阈不再拒绝）、§25.6 快照容量段锚点同批改指现行册。

---

## 4. 权限授权管理模块


### 4.1 接口定义（收窄重写）

授权页面写链路收敛为 **list + apply-grant-plan** 两个端点（另加只读契约 `sub-perm-allowed-types`，契约 §11.5）。`save/revoke/children/add-child/remove-child` **已随 T-PERM-034 端点退役删除（2026-08-27 端点退役收口：仓库内外无存量调用方、项目未上线，不留兼容层，Controller 无映射 404；SDK 面 perm-common RoleGrantReq/BatchRevokeReq 与 perm-client PermissionFeignClient.batchGrant/batchRevoke 同步移除）**；`update-child/children-save/rebuild` 不实现。角色权限写入的唯一约束并发兜底优先按 PostgreSQL SQLState `23505` 分类，约束名消息仅作驱动包装兼容兜底。

**SUB_PERM 共享策略对象（T-ACCESS-169 切换至 `resource_type_relation`）**：不可变策略对象 `SubPermissionPolicy { mode, reason, allowedTypeCodes, allows(childTypeCode) }`，**唯一公开解析入口 `PermissionGrantPlanDomainService.resolveSubPermissionPolicy(tenantId, parentResourceTypeCode)`**——读接口（`sub-perm-allowed-types`）由 AppService 映射其结果直接序列化；写链路 `prevalidate` 内部复用同一解析器（`policy.allows(childTypeCode)`），**禁止在 AppService/Controller 另行编写 SUB_PERM 判断（读写同源）**；自 T-ACCESS-169 起由 `resource_type_relation`（`ASSOCIATION_PARENT` ∪ `SUB_PERM_CHILD`）驱动，取消通配 `*`（`ALLOW_ALL`），仅保留 `ALLOW_LIST` / `ALLOW_NONE` 且不按业务域分叉。**校验顺序**：先按主/子记录分类（子权限 create 非 null/false -> 20043、子权限 update -> 20043），主权限再评估 20041（条件不可转授）→ 20042（条件启用状态）→ 20033 → 其他。

> **落地状态（T-PERM-034 收口，2026-08-30）**：策略对象/端点/校验顺序均已实现（判定优先级 0-6 单测全分支覆盖）；20043 预检先于 20041（update 目标为子权限与两种 create 形态均拒），并补齐「向 AUTO_DEP 父挂子权限 → 20034」遗漏不变量；diff_snapshot 写侧聚合曾按总册旧 §16.4 规范落地（已随 T-ACCESS-164 移除）；`GoldenFixturePgIT`（真库引擎级比对）落地并顺带修复引擎缺口——`resolveBitMasks` 此前不计全局操作位（授权侧允许的全局位运行时被忽略），已改为按类型合并「专属优先、全局回退」（`selectGlobal` mapper + OPERATION_PERMISSIONS_BY_TYPE 缓存合并，与写链路 mergeGlobalFallback 同源）；当时实现还保证：多类型查询的目标位按该类型合并结果中**同码实际生效定义**取值（同码专属取代全局后，全局定义的 binaryBit 属于另一位空间——uk_operation_permission_typed_bit 按 tenant+resource_type 隔离位值，沿用会双向出错），冷缓存回源改批量口径（getBatch 收集 miss 类型 → 1 次全局 + 1 次批量专属 IN → putBatch 分组回填）。**全局操作概念整体退役（2026-08-30 设计定案，T-PERM-049）**：上述全局位合并与同码覆盖目标位解析逻辑随概念一并简化——`resolveBitMasks` 回归纯类型专属位（冷缓存批量口径保留），`resolveOperationId`/`batchResolveOperationIds` 删除全局回退，`OperationResolutionDomainService`（mergeGlobalFallback）与 `selectGlobal*` mapper 删除，DDL 补 `ck_operation_permission_resource_type_required` CHECK 在数据层焊死（授权行只存 resource_type+granted_bits，全局位与专属位同值时授权身份不可区分——外部复审 P1 越权结论的根治）。**去位掩码（T-ACCESS-172，2026-12-08）**：上述按类型位值解析（`resolveBitMasks`、按类型合并位空间）与「授权行只存 resource_type+granted_bits」的存储前提整体退役——授权行直接存 `operation_permission_id`，判定面按操作 ID 与蕴含边闭包装载候选（§3.3）；本段仅保留为 T-PERM-034 的落地记录。

| 接口         | 路径                                                             | 说明                                             |
| ------------ | ---------------------------------------------------------------- | ------------------------------------------------ |
| 查询角色权限 | `POST /api/access/role-resource-permission/list`                   | 查询角色已有权限列表（含子权限展开）与授权版本 `grantVersion`（同一快照）             |
| 聚合授权提交 | `POST /api/access/role-resource-permission/apply-grant-plan`       | **授权页面唯一写入口**：记录级 `plan{creates/updates/removes}` + 单事务原子 + 受影响行数断言 + 授权版本乐观并发控制（`expectedGrantVersion` 条件递增，20082） |
| 子权限类型查询 | `POST /api/access/role-resource-permission/sub-perm-allowed-types` | **授权页只读契约（契约 §11.5）**：按父资源类型返回 SUB_PERM 允许策略（mode/reason/allowedChildResourceTypeCodes），AppService 直接映射 `resolveSubPermissionPolicy` 结果 |

> wire 契约（请求/响应/错误码）以 `access-service-api-contract.md §11.2/§11.3/§11.4/§11.5` 为唯一权威；本文不重复完整字段定义。**砍**：grant_revision 列 / 幂等表 grant_plan_idempotency / clientRequestId / @Idempotent / 20037/20039 / `docs/contracts/perm-grant.schema.json`；原砍掉的 expectedRevision CAS 已由独立版本表 `role_grant_version` + `expectedGrantVersion` 条件递增 + 20082 取代（T-ACCESS-171）。

### 4.2 聚合授权执行链路（apply-grant-plan）

#### 入参 DTO（结构示意，字段定义以契约总册为准）

```java
/** POST /api/access/role-resource-permission/apply-grant-plan */
public record ApplyGrantPlanReq(
    String domainCode,
    String roleTypeCode,
    String roleExternalId,
    Long expectedGrantVersion,    // 必填非负：list 响应的 grantVersion，锁内条件递增的期望值（不一致 20082）
    GrantPlan plan                // creates/updates/removes 记录级变更
) {}

public record GrantPlan(
    List<CreateItem> creates,     // 主权限可带 children 嵌套建树（新父子树唯一通道）；
                                  // 子权限 parentPermissionId 仅引用提交前已存在的父记录
    List<UpdateItem> updates,     // id + canGrant/conditionCode（三态：缺省=不改 / ""=清除 / 非空=覆盖）
    List<Long> removes            // 主权限 id 级联删子；子权限 id 单条删；与 updates 互斥
) {}
```

#### 出参 DTO（结构示意）

```java
// list 与 apply-grant-plan 共用（perm-common 单源）：条目与版本取自同一快照
public record RolePermissionItemsResp(
    List<RolePermissionItemResp> items,  // 完整持久化结果（无 revision/currentRevision/replayed，砍）
    long grantVersion                   // 保存后的授权版本；授权页下次提交作为 expectedGrantVersion 回传
) {}
```

#### 执行链路

列表入口 `PermissionGrantAppServiceImpl.listPermissions` 在只读 `REPEATABLE_READ` 事务内读取条目与当前授权版本：条目与版本须取自同一快照——默认隔离级别下两条语句各取各的快照，并发保存提交后会拼出「旧条目 + 新版本」的响应，授权页据此回传 `expectedGrantVersion` 即静默覆写他人刚保存的授权。角色解析失败或操作者无 `ROLE:VIEW` 时返回空条目与版本 0。

保存入口 `PermissionGrantAppServiceImpl.applyGrantPlan`，单事务：

1. 解析目标角色，解析不到返回 20001。
2. 门禁：操作者对目标角色持有 `ROLE:MANAGE`，不满足抛 `SecurityException`。门禁读的不是自动授权的推导输入，放在取锁之前。
3. 取 `RESOURCE_ENTITY` 树写锁，与 manifest 编译、资源、类型、操作、角色删除的写路径共用同一把锁；锁内读取角色有效性，角色不存在或已停用返回 20001、20003。
4. 按 `expectedGrantVersion` 条件递增授权版本（`RoleGrantVersionDomainService.incrementIfCurrent`，只写独立表 `role_grant_version`、不读写 `abstract_role` 行）：与当前版本不一致返回 20082，整批回滚。先于预检，陈旧页面提交不触发任何校验副作用。
5. 唯一预检 `prevalidate`：`prepare`（四个独立包私有组件按预检阶段顺序编排，见下表）。
6. `apply`：软删 `removes` 并级联软删子权限，更新属性，插入 `creates` 及其子权限（内联条件随行三列写入，或随改绑/清除同事务解除）。受影响行数与计划不符返回 20036，唯一约束冲突返回 20033。
7. 同事务重算该角色的 `AUTO_DEP`，与现有行做差异后落库；AUTO_DEP 行有真实增删时再递增一次该角色的授权版本。
8. 登记缓存失效范围。
9. 重新查询角色权限行并组装响应（条目 + 当前授权版本）。事务提交后由 `@PermissionChange` 统一失效缓存并广播。

预览入口 `previewGrantPlan` 使用相同的门禁与角色有效性检查（请求复用 `ApplyGrantPlanReq`，其中 `expectedGrantVersion` 随同构结构必填，预览只读、不校验版本），在只读事务（`REPEATABLE_READ`）内调用 `AutoGrantInsightDomainService.previewGrantPlan`：`prepare` 加三次共享推导，不取写锁、不写数据（契约 §11.4.1）。

#### 预检阶段顺序

`prepare` 由保存与预览共用，内部按固定顺序编排四个独立包私有组件类（同包独立文件，各自仅注入最小必要依赖，物理隔离职责）——结构校验 `PlanStructureValidator`（零 Bean 依赖，只读请求本身）、解析装配 `PlanAssembler`（装载既有行、解析身份与定义、编译内联条件、构建计划行）、规则守卫 `PlanRuleGuard`（对已装载事实的拒绝判定）、委托校验 `DelegationVerifier`（仅依赖 `PermissionGrantDomainService`），阶段间中间态由包私有 `GrantPlanContext` 承载；T-ACCESS-175 正式拆类，阶段顺序与错误码优先级不变。下表自上而下执行，任一阶段拒绝即返回该阶段的错误码，后续阶段不再执行；错误码与规则原文见契约 §11.4。授权版本条件递增（20082）不属于本表：由保存入口在调用 `prepare` 之前执行，预览不做版本校验。

| 阶段 | 内容 | 主要错误码 |
| --- | --- | --- |
| 1 计划形状 | `creates` 的 API 类型拒绝；空计划；`updates`、`removes` 各自不得重复；同一 id 不得同时出现在 `updates` 与 `removes` | 20044、20002、20027 |
| 2 既有行与引用 | 装载角色现有授权行；被触达的 API 类型行拒绝；被引用的权限 id 必须存在；墓碑孪生行（操作命中墓碑身份上被撤销操作的非种子行）、`AUTO_DEP`、授权根、平台种子行只读；子权限不可更新 | 20044、20009、20036、20075、20034、20061、20074、20043 |
| 3 新建项的键 | 挂父的子权限不得再带子权限；父权限必须是主权限且不在本次删除中；子权限不带条件与再授予；键的形状 | 20027、20009、20010、20043、20012、20006 |
| 4 身份解析 | 资源类型值与资源实例的批量解析；按类型集合读取操作定义（新建项解析出的类型值加被更新行的类型）；条件码（引用轨只接受公共条件模板）的存在性；新建项内联表达式的 CEL 编译；装载被更新行的现绑定公共条件 | 20007、20006、20031 |
| 5 构建新建行 | 按 `creates` 顺序逐项判定，子权限在主权限之后：操作码适用性、资源实例存在性、属性不变量（条件不可转授、条件必须启用）；收集委托键（内联表达式已编译进计划行） | 20005、20004、20041、20042 |
| 6 唯一性与子权限 | 直接授权唯一性，按本请求 `removes` 生效后的状态查重；子权限类型策略；资源关联绑定 | 20033、20011 |
| 7 更新行定义解析 | 被更新行的类型码、资源实例与操作 ID（按 ID 反查操作码，「权限定义已变更」守卫与委托键解析用） | — |
| 8 构建更新行 | 至少改一项；条件二选一；内联表达式的 CEL 编译；属性不变量；操作定义或资源已不存在时拒绝 | 20027、20031、20041、20042、20036 |
| 9 委托校验 | `creates` 与 `updates` 的委托键同批校验 | 20040 |

`creates` 的校验先于 `updates`，委托校验最后。`creates` 内部按请求顺序逐项判定，一项的操作码适用性、资源实例存在性与属性不变量全部通过后才判定下一项。契约只规定了 20041 → 20042 → 20033 的先后和子权限规则的优先，`creates` 与 `updates` 之间的先后由本表决定。

行级属性不变量、直接授权唯一性与委托校验在 `PermissionGrantDomainService`，表达式编译与条件读取在 `PermissionConditionDomainService`（内联条件不再有独立的写与回收），子权限类型策略的唯一公开解析入口是 `PermissionGrantPlanDomainService.resolveSubPermissionPolicy`。`prepare` 是编排方法：调用四个独立包私有组件类的步骤，调用顺序即上表顺序——结构校验（只读请求本身：阶段 1）、解析装配（装载既有行、解析身份与定义、构建计划行：阶段 2 的装载与阶段 4、5、7、8）、规则守卫（对已装载事实的拒绝判定：阶段 2 的守卫与阶段 3、6）与委托校验（阶段 9）；阶段间的中间结果由单次计划内的 `GrantPlanContext` 承载。拆分不改变阶段顺序与错误码优先级（原「保持单方法」的口径已随 T-ACCESS-171 的墓碑操作维度改动取代，拆分评估见 [Q-065](../../pending-problems.md#q-065)）。

墓碑孪生判定带操作维度（T-ACCESS-171）：按身份归并软删种子行的操作（以 `operation_permission_id` 表达，T-ACCESS-172 前为操作位），触达的非种子行操作与之有交集才判为孪生行——同一资源上其他操作的授权行不受单个操作墓碑牵连。启动检查仍按身份分组判定，放行与拒启结论不随操作维度变化。

#### 操作定义读取

T-PERM-119 定向、2026-11-26 用户确认，[T-PERM-125](../../archive/2026-12-04/tasks/T-PERM-125.md) 实施。授权计划预检、角色权限列表与保存后的响应组装、来源解释的目标解析都经 `OperationPermissionDomainService.selectByTenantAndResourceTypes` 按资源类型集合读取操作定义，不再装载全租户操作定义。

- 预检的类型集合是新建项解析出的类型值加上被更新行的 `resource_type`（非空）。删除项与级联子权限自 T-ACCESS-164 起不再参与操作定义读取（原用于装配变更日志审计键），预检不再装载级联子权限；类型集合为空时不产生 SQL。
- 新建项的操作码在该类型下没有同码定义时返回 20005，判定位置不变；不再区分操作码是否存在于其他资源类型，20008 已退役。
- 被更新行按操作 ID 反查操作码；操作定义缺失时被更新行拒绝 20036（删除项不再读取操作定义）。
- 角色权限列表与保存后的响应组装按权限行的类型值集合读取；来源解释只读取目标类型的操作定义，没有同码定义返回 20005。

- **写入口三项清单（定案，写入口必须齐全）**：① `@Transactional(rollbackFor=Exception.class)` 单事务原子 ② `@PermissionChange` 缓存失效 AOP（afterCommit flush markRoles -> 广播 + evict）③ `PermissionChangeContext.markRoles` 登记影响范围。缺任一项会导致缓存失效遗漏（markRoles 未绑上下文时 no-op）。原「`@OperationLog` 入口级操作日志」与「`auditDomainService.recordChangeLog` 同事务聚合变更日志」两项已随 T-ACCESS-164 移除。
- **无幂等表 / 无 clientRequestId**（收窄）：并发覆写防护由授权版本乐观并发控制承担（`expectedGrantVersion` 条件递增，不一致 20082，T-ACCESS-171）；前端 saving 期间按钮 disabled 防重复点击，版本冲突时自动重拉基线与版本并保留变更清单；超时提示刷新确认；后端靠授权版本条件递增 + 单事务原子 + uk 约束 + 受影响行数断言保证不重复/不部分成功。
- **受影响行数断言（问题 5 修复）**：`updates`/`removes` 执行后核对实际影响行数，少于预期（并发删除/修改）-> 20036 整体回滚；plan 至少含一项变更，update 至少改 canGrant/conditionCode，拒绝重复 ID 与 update/remove 交叉 ID。
- **hasPermissionByCode 显式判断**：`queryGate.hasPermissionByCode()` 返回 boolean 不自动抛异常（判定面纯查询），必须 `if(!...) throw SecurityException`，否则 ROLE:MANAGE 门禁失效。

## 5. 缓存设计

### 5.1 缓存 Key 与 TTL 汇总

| 缓存内容                    | Catalog / Key 模式                                                                 | 模式      | L1 TTL    | L2 TTL   |
| --------------------------- | ---------------------------------------------------------------------------------- | --------- | --------- | -------- |
| 用户有效角色集合            | `AccessCacheCatalog.EFFECTIVE_ROLES` / `{tenantId}:perm:effective-roles:{userId}`    | `L2_ONLY` | —         | 10 秒（快照链路安全边界，T-ACCESS-008） |
| 角色权限快照（资源+操作 ID） | `AccessCacheCatalog.ROLE_PERM_SNAPSHOT` / `{tenantId}:perm:role-perm-snapshot:{roleId}` | `L2_ONLY` | — | 10 秒（仅清单与范围读取按 `ReadMode.CACHED_SNAPSHOT` 消费；判定与准入的授权行直接查库） |
| 条件规则                    | `AccessCacheCatalog.CONDITION_RULES` / `{tenantId}:perm:condition-rules:{conditionId}` | `L2_ONLY` | —       | 10 秒（快照链路安全边界） |
| 角色互斥规则                | `AccessCacheCatalog.ROLE_MUTEX_RULE` / `{tenantId}:perm:role-mutex-rule:all`         | `L2_ONLY`   | —       | 10 秒（快照链路安全边界） |
| Gateway 准入路由表 | `GatewayCacheCatalog.INTERFACE_ADMISSION_ROUTES` / `{tenantId}:gw:interface-admission-routes:{serviceCode}` | `L1_ONLY` | 默认 15 秒 | 无 |
| Gateway 准入候选 | `GatewayCacheCatalog.INTERFACE_ADMISSION_CANDIDATES` / `{tenantId}:gw:interface-admission-candidates:{subjectTypeCode}:{userId}:{serviceCode}` | `L1_ONLY` | 默认 15 秒 | 无 |

> **缓存 key 修订（2026-06-20 审计 S-001 + T-PERM-018）**：已删除"角色权限版本号"缓存条目（`perm:permission-version:role:*`，原"永不过期（主动更新）"）。T-PERM-018 缓存下沉后，permission-center 侧不再缓存 INTERFACE_SNAPSHOT(L2)，Gateway 侧由本地 Caffeine 缓存准入快照（key 不再含 `permissionVersion`/`permissionDigest`，令牌机制已整体移除），靠 Redis 广播 `PermInvalidateEvent`（含 serviceCodes）+ TTL 兜底失效；T-ACCESS-181 起分路由表（按 `(tenantId, serviceCode)`）与候选（按 `(tenantId, subjectTypeCode, userId, serviceCode)`）两层缓存。access-service 侧缓存 key 以 `AccessCacheCatalog` + `CacheKeyUtil` 为准；Gateway 侧目录为 `GatewayCacheCatalog.INTERFACE_ADMISSION_ROUTES` 与 `INTERFACE_ADMISSION_CANDIDATES`，键由 `InterfaceSnapshotCacheKeys` 构造，均为 `L1_ONLY`。

### 5.2 缓存失效触发点

```
权限变更（role_resource_permission）
  → AppService/DomainService 登记影响范围（PermissionChangeContext.markRoles/markUsers）
  → AppService AOP afterCommit 统一处理：
    → cacheService.evictBatch(ROLE_PERM_SNAPSHOT, tenantId, roleIds)
    → SubjectDomainService.invalidateRoleCacheByRoles(tenantId, roleIds)
      （按直接绑定批量反查受影响用户，一次 evictBatch(EFFECTIVE_ROLES)）
    → Redis pub/sub 广播 PermInvalidateEvent(tenantId, roleIds, userIds, serviceCodes)
  → 订阅方（Gateway）收到事件 evict 本地快照；快照自身 TTL（≤15s，串行授权安全总预算 30s）兜底

用户-角色关联变更（user_role）
  → PermissionChangeContext.markUsers 登记受影响用户
  → afterCommit 批量失效 EFFECTIVE_ROLES（SubjectDomainService.invalidateRoleCacheBatch）

依赖规则变更（dependency-auto-grant 简化方案，T-PERM-071～073 已交付）
  → 从当前显式种子与依赖图完整重算受影响角色 desired AUTO_DEP
  → 同事务与 actual diff；不按单来源字段单边清理（grantDepId 列已随 T-PERM-105 退役），不存全路径 support
  → 角色权限快照失效（evictBatch ROLE_PERM_SNAPSHOT）+ 用户缓存失效 + Redis 广播 PermInvalidateEvent

API mapping / serviceCode-only 变更
  → PermissionChangeContext.markServiceCodes 登记受影响 serviceCode
  → afterCommit 仅广播 serviceCodes（不清 permission-center 缓存）
  → Gateway 按 tenant+serviceCodes evict 本地接口快照

API 资源删除 / 资源软删导致角色权限事实变化
  → PermissionChangeContext.markRoles + markServiceCodes 双重登记
  → afterCommit 失效 ROLE_PERM_SNAPSHOT / EFFECTIVE_ROLES，并广播 serviceCodes 清 Gateway 本地快照

角色停用（abstract_role.status=0）
  → 递归失效关联所有用户的角色缓存
  → 相关接口快照失效

本地投影实体软删（USER/ORG/ROLE，T-ACCESS-170 ProjectionCleanupDomainService；外部主体与外部角色的同步删除同经该服务，T-ACCESS-171）
  → 同事务回收被删角色持有授权与目标侧授权（含 depend_on 子权限；行上内联条件随行消亡），软删 user_role 绑定与投影行
  → PermissionChangeContext.markRoles/markRoleSnapshots/markUsers/markServiceCodes
  → afterCommit 失效 ROLE_PERM_SNAPSHOT / EFFECTIVE_ROLES，并广播 serviceCodes 清 Gateway 本地快照
  → 停用/删除用户：markLogoutUsers 登记的用户在提交后逐个 StpUtil.logout（单个失败只告警）

条件规则变更（permission_condition）
  → PermissionChangeContext.markConditions(conditionIds)
  → afterCommit 批量失效 CONDITION_RULES；RolePermEntry 缓存只保存 conditionId，条件仍实时评估

互斥规则变更（permission_conflict_rule：create/update/remove，T-ACCESS-175）
  → 涉及 ROLE_MUTEX（新建/删除或类型切换触及 ROLE_MUTEX）：PermissionChangeContext.markConflictRules(tenantId)
    → afterCommit 失效 ROLE_MUTEX_RULE 租户级单键，并以 tenantWide=true 广播（Gateway 整租户清理快照）
  → 纯 PERM_MUTEX（判定直读 DB、准入不执行权限互斥）：PermissionChangeContext.markVisibility(tenantId)
    → afterCommit 仅清理 ORG_VISIBILITY，不触发 ROLE_MUTEX_RULE 清理与网关整租户广播风暴

内联条件变更（授权行 inline_condition 三列，T-ACCESS-175）
  → 随授权行写入/软删，经授权写入口的 markRoles 失效 ROLE_PERM_SNAPSHOT；没有独立条件行与回收

操作权限定义变更（operation_permission：createOperation/updateOperation/deleteOperations；
  resource_type 创建联动预置、type-definition/remove 级联软删同口径；操作蕴含边增删
  implication/add、implication/remove 同属目录变更）
  → T-PERM-113 起无缓存失效：OPERATION_PERMISSIONS_BY_TYPE 操作目录缓存已退役，普通判定与准入
    均每请求从数据库批量装载新鲜操作目录（`FactStore.catalogs` 请求内记忆，冷/热形态不重复读取）；
    写提交后新建请求即时按新目录判定，在途请求保留装载时点值（不承诺与后续提交线性化）。
    原 per-type evict 接线（T-PERM-047/050）随目录退役删除
```

### 5.3 Gateway 操作准入流程

Gateway 使用已验证身份与服务编码定位两层准入快照（T-ACCESS-181）：服务路由表按 `(tenantId, serviceCode)` 共享一份，用户准入候选按 `(tenantId, subjectTypeCode, userId, serviceCode)` 缓存，任一层 L1 未命中时调用对应端点。候选快照构建：服务端读取完整启用路由，按业务类型/操作去重后`AdmissionExecutor.collectCandidates` 一次批量收集准入候选，保留条件身份并延后业务互斥与父上下文判定（T-ACCESS-176：候选结果随带条件行携带编译结果，装配器据此给出 `conditionKind` 与可下发文本——只引用 `request.*` 的条件下发规范化 CEL、由网关用同一份共享运行时本地求值，其余带条件分支与上下文子行回源；快照协议 `schemaVersion = 4`，T-ACCESS-181 提版）；两层构建都做配置代次自一致及服务启停终校验，通过后返回。

网关以四态匹配（ALLOW/FALLBACK/DENY/CONFIG_FAULT）处理两层快照——路由匹配对共享 `normalizedPath` 规范化后的请求路径查预编译路由表，与在线判定是同一份 `AdmissionRouteTable`——需回源时调用同语义 `interface-admission`，不消费旧 API:ACCESS 授权。进入业务后仍执行实际目标最终鉴权。目录 `gw:interface-admission-routes` 与 `gw:interface-admission-candidates` 为 L1_ONLY，TTL≤15s、加载截止≤5s，上游权限事实 L2≤10s，总陈旧边界≤30s。完整协议见 [契约总册 §25](../access-service-api-contract.md#operation-admission-protocol)。

旧检查/快照/专用装配器已随 T-ACCESS-062 删除，所有服务统一操作准入，模式配置字段不存在；当前发布的缓存与在途清理见[暂停恢复手册](../../ops/runbook-service-mode-switch.md)；旧库迁移支持见契约 §25.1。

---

## 6. DTO 与内部模型边界

Controller Request/Response DTO 是对外契约的一部分，统一以 [`access-service-api-contract.md`](../access-service-api-contract.md) 为准；本节只说明实现层需要维护的转换边界，避免把内部数据库 ID 泄漏成外部接口依赖。

### 6.1 Controller DTO 原则

```java
// 对外运行时接口使用稳定业务键，租户来自 X-Tenant-Id 或安全上下文。
record AuthCheckReq(String subjectTypeCode, String subjectExternalId,
                    String resourceTypeCode, String resourceCode,
                    String operationCode, String domainCode,
                    String codeType, String inheritMode,
                    Map<String, Object> context) {}

record RoleResourcePermissionSaveReq(String domainCode, String roleTypeCode,
                                      String roleExternalId,
                                      List<GrantAddItem> add,
                                      List<GrantUpdateItem> update,
                                      List<Long> remove) {}
```

### 6.2 内部 Command 原则

```java
// 内部 Command 可以使用 tenantId 和数据库 ID，但只能由 Controller/Assembler 解析生成。
record AuthCheckCommand(Long tenantId, Long abstractUserId,
                        Long resourceEntityId, Long operationPermissionId,
                        Long domainId, String inheritMode, // 内部域 ID，由 domainCode 解析得到；非实体内嵌字段
                        Map<String, Object> context) {}

record RoleResourcePermissionSaveCommand(Long tenantId, Long abstractRoleId,
                                         List<RolePermGrantItem> add,
                                         List<RolePermUpdateItem> update,
                                         List<Long> remove) {}

record RolePermEntry(Long roleId, Long resourceEntityId, Long operationPermissionId,
                     Long conditionId, boolean scopeAll, boolean canGrant,
                     Long dependOn) {}
```

转换规则：

- Request DTO 不包含 `tenantId`；`tenantId` 只能来自 `X-Tenant-Id` 或安全上下文。
- 运行时接口不要求调用方传 `abstractUserId/resourceEntityId/operationPermissionId`。
- Controller 或 Assembler 负责把 `subjectExternalId/resourceCode/operationCode` 解析成内部 ID。
- Response DTO 使用 `reason`，错误原因枚举以契约总册为准。
- 列表响应统一包在 `data.items`；分页结构以最终项目规范和契约总册对齐后执行。

### 6.3 公共内部对象

```java
// 角色权限快照 = List<RolePermEntry>（ROLE_PERM_SNAPSHOT 缓存值）；每条携带 operationPermissionId，
// 操作覆盖由引擎按蕴含边闭包计算，条目本身不展开（T-ACCESS-172 起不再是位图）
record RolePermEntry(Long permissionId, Long roleId, Long resourceEntityId, String resourceCode, Integer resourceType,
                     Long operationPermissionId, String operationCode, String grantSource, Boolean canGrant,
                     Long conditionId, boolean hasCondition, Long dependOn, Boolean scopeAll) {}
// 单资源类型的操作目录：操作定义 + 蕴含边传递闭包（判定面与展示面共用；按类型请求内装载、不缓存）
record OperationCatalog(Integer resourceType, Map<Long, OperationDefinition> operations,
                        Map<Long, Set<Long>> covers, Map<Long, Set<Long>> coveredBy) {}

// 原 AuditDomainService.ChangeLogContext / ChangeLogEntry 已随 T-ACCESS-164 移除
```

---

> **下一步建议**：
>
> - 在此基础上补充用户管理（abstract_user + user_role）模块的执行链路设计
> - 或直接开始 access-service 权限面代码骨架搭建（pom.xml + 主启动类 + 基础配置）

---

## 7. 统一权限检查方案

### 7.1 `canGrant` 字段业务含义

`role_resource_permission.can_grant` 字段表示该权限条目是否可被当前角色关联的用户授予（委托）给他人。

**关键区分**：

- **`canGrant` ≠ 管理权限**：`canGrant` 只用于授权流程判断，不用于鉴权判断
- **管理权限判断**：应通过 `operation_permission.code = "MANAGE"` 实现
- **授权流程**：用户想将某权限授予他人时，需检查该用户对该权限是否拥有 `canGrant=true`

**命名变更记录**：
| 旧字段名 | 新字段名 | 旧语义（错误） | 新语义（正确） |
|----------|----------|----------------|----------------|
| `can_manage` | `can_grant` | 可管理该资源 | 可授权给他人 |

**使用场景**：

- 授权时校验：授权者必须拥有目标权限且 `canGrant=true` 才能将同一权限授予他人
- 委托限制：授权者只能授权自己已有的权限，不能扩大资源、操作或范围
- 被授权对象：由业务服务控制候选范围，permission-center 不负责生成候选列表

---

### 7.2 统一权限检查入口

#### 内部入口 `QueryGate`

access-service 内部各 Service 的常规鉴权统一通过 `QueryGate` 完成（终态 API 见 §3.1，T-PERM-089 起判定面唯一门面）。对单目标使用 `hasPermissionByCode`，对批量目标使用 `getDeniedResourceCodes`（抛异常语义走 `AdminPermissionValidator` 门面）；涉及资源实体管理链路（id 即 `resource_entity.id`）使用 `hasPermissionByEntityId`/`getDeniedEntityIds`；清单/范围/原始行/准入面由对应引擎 AppService/DomainService 调用相应执行器（入口形态见 §3.8）。

```java
// 单目标鉴权（业务编码语义）
if (!queryGate.hasPermissionByCode(tenantId, subjectId, ResourceTypeCode.ROLE,
        roleId.toString(), OperationCode.MANAGE)) {
    throw new SecurityException("Permission denied");
}

// 批量获取拒绝集合（业务编码语义，纯查询）
Set<String> deniedRoleCodes = queryGate.getDeniedResourceCodes(
    tenantId, subjectId, ResourceTypeCode.ROLE, roleCodes, OperationCode.MANAGE
);

// 资源实体管理链路（req.id() 本就是 resource_entity.id）
if (!queryGate.hasPermissionByEntityId(tenantId, subjectId, ResourceTypeCode.RESOURCE,
        req.id(), OperationCode.MANAGE)) {
    throw new SecurityException("Permission denied");
}
```

**适用边界（T-ACCESS-016 定稿口径，T-PERM-089 起入口=QueryGate）**：
| 场景 | 入口 |
|------|------|
| 业务对象单目标鉴权（USER/ROLE 等，业务编码） | `queryGate.hasPermissionByCode` |
| 业务对象批量校验（业务编码） | `queryGate.getDeniedResourceCodes`（抛异常由门面/调用方封装） |
| 资源实体管理链路单目标/批量（`resource_entity.id`） | `queryGate.hasPermissionByEntityId` / `queryGate.getDeniedEntityIds` |
| 资源编码、接口路径、范围查询 | 引擎适配层调用对应执行器（§3.8） |
| 授权流程中的 `canGrant` 校验 | `PermissionGrantDomainService.checkCanGrant()`（`listRawFacts`＋`ReadMode.FRESH_DB`，§3.8） |

---

### 7.3 批量权限检查建议

批量操作禁止循环调用单目标鉴权，必须复用 `QueryGate` 的批量 API（内部一次判定请求多目标），避免 N+1 查询。

```java
Set<String> deniedRoleCodes = queryGate.getDeniedResourceCodes(
    tenantId, subjectId, ResourceTypeCode.ROLE, roleCodes, OperationCode.MANAGE
);
if (!deniedRoleCodes.isEmpty()) {
    throw new SecurityException("No permission to manage roles: " + deniedRoleCodes);
}
```

**N+1 对比**：
| 方式 | 批量删除 100 个用户 | 批量删除 100 个角色 |
|------|---------------------|---------------------|
| 循环调用 `hasPermissionByCode` | 100 次校验/查询 | 100 次校验/查询 |
| 使用 `getDeniedResourceCodes`（admin 门禁经 `checkBatchInstanceLevel` 同源） | 1 次统一管线 + 批量查询 | 1 次统一管线 + 批量查询 |

---

### 7.4 `canGrant` 授权校验

`canGrant` 语义只用于授权流程，不属于通用鉴权。`canGrant` 校验通过 `PermissionGrantDomainService.checkCanGrant()` 完成：

```java
// operator 需拥有目标权限且 canGrant=true 才能授予他人
// PermissionGrantDomainServiceImpl.checkCanGrant 内部经范围与资源执行器读原始授权行（listRawFacts，ReadMode.FRESH_DB，不评估）
// 直查 operator 的 role_resource_permission 保留事实（写校验面新鲜度），
// 检查 operator 是否拥有相同的 (resourceType, resourceCode 或内部 scopeAll, operationCode) 授权且 canGrant=true
```

**内部 scopeAll / 对外 scopeMode 授权规则**：

- 授权对外 `scopeMode=INSTANCE`（内部 `scopeAll=false`，特定资源）：operator 可用内部 `scopeAll=true` 或同一特定资源权限
- 授权对外 `scopeMode=ALL`（内部 `scopeAll=true`，全量范围）：operator 必须已有内部 `scopeAll=true` 权限

**适用边界**：
| 场景 | 入口 |
|------|------|
| 判断是否有普通管理权限 | `QueryGate` |
| 判断是否可以把某权限授予他人 | `PermissionGrantDomainService.checkCanGrant()`（`listRawFacts`＋`ReadMode.FRESH_DB`，同行资格验证） |

---

### 7.6 实现注意事项

1. **移除 `CAN_MANAGE` 误用**：不再使用 `CAN_MANAGE` 作为权限判断条件，统一使用 `OperationCode.MANAGE`
2. **`canGrant` 只用于授权流程**：在 `PermissionGrantAppServiceImpl` 中通过 `PermissionGrantDomainService.checkCanGrant()` 校验，不在普通鉴权时使用
3. **统一入口**：内部权限检查统一调用 `QueryGate.hasPermissionByCode/getDeniedResourceCodes`（业务编码）或 `hasPermissionByEntityId/getDeniedEntityIds`（资源实体管理链路），清单/范围/原始行/准入面由引擎适配层调用对应执行器，避免各 Service 分散实现（T-ACCESS-016 终态；T-PERM-089 起入口=QueryGate，T-PERM-092 旧引擎删除）
4. **批量检查避免 N+1**：批量操作（删除、修改）使用 `getDeniedResourceCodes`/`getDeniedEntityIds`，一次统一管线完成全部权限校验
5. **业务例外显式处理**：如”允许操作自己”之类的场景，由具体业务服务在调用引擎前后显式处理，不再引入独立的 `PermissionCheckUtils` 抽象

### 7.7 授权安全校验（Grant Validation）

**问题背景**：原 `batchGrant` 方法只检查 operator 是否有 MANAGE 权限，未检查是否能授予特定权限。这导致：用户可授予自己不拥有的权限；用户可授予自己拥有但 `canGrant=false` 的权限；用户可授予对外 `scopeMode=ALL` 但自己只有特定资源权限的权限。

**修复方案**：授权写链路收敛为 `apply-grant-plan` 唯一写入口后，授权校验在 `prevalidateGrantPlan` 内统一执行（批量 `checkCanGrant`），AppService 禁止自行拼门禁。条件权限按 T-PERM-041 不可转授，因此操作者可用于转授的来源记录必为无条件，`conditionCode` 不参与授权传递身份。

#### 校验逻辑（prevalidateGrantPlan 内）

```java
// 对每个 creates 项校验（updates 改 canGrant=true 或 conditionCode 变更同样走此校验）：
// 1. operator 必须有相同的权限（resourceType + resource 或 scopeAll + operation）
// 2. operator 的该权限必须有 canGrant=true
// 3. 授予对外 scopeMode=ALL -> operator 必须有内部 scopeAll=true（不能从特定资源权限授权全量）
// 4. conditionCode 不参与身份：可转授来源按 T-PERM-041 必为无条件

Set<PermissionGrantDomainService.GrantCheckKey> grantKeys = plan.creates().stream()
    .map(item -> new PermissionGrantDomainService.GrantCheckKey(
        item.key().resourceTypeCode(), item.key().resourceCode(), item.key().codeType(),
        item.key().operationCode(),
        ScopeModeSupport.toScopeAllForGrant(item.key().scopeMode(), item.key().resourceCode(), item.key().codeType())
    )).collect(Collectors.toSet());
// 结果键 = GrantCheckKey 元组本身（T-PERM-096，见 §8.4）
Map<PermissionGrantDomainService.GrantCheckKey, PermissionGrantDomainService.GrantCheckResult> grantResults =
    permissionGrantDomainService.checkCanGrant(tenantId, operatorId, grantKeys, domainCode);
// 不满足 -> 20040 GRANT_CANNOT_DELEGATE
```

#### 实现要点

1. **scopeMode 校验**：`INSTANCE` -> operator 可用 `scopeAll=true` 或同一特定资源权限；`ALL` -> operator 必须已有 `scopeAll=true`。
2. **update 项**：`canGrant=true` 或 `conditionCode`/`inlineCondition` 变更（清空/覆盖）-> 走 `verifyDelegation` 同批 `checkCanGrant` 校验（update 项与 creates 共组 GrantCheckKey 集合；`canGrantPermission` 单键入口现为测试消费面，生产写路径均经批量校验）。
3. **批量收口**：`prevalidateGrantPlan` 内一次 `selectByTenantAndResourceTypes` 加载后内存分组，查询次数与资源类型数量无关。
4. **条件不可转授**：`conditionCode` 或 `inline_condition` 非 null -> `canGrant=false` 由数据库约束与预检共同保证，因此不存在“受限条件 + canGrant”的合法来源记录。

---

<a id="business-keys"></a>

## 8. 业务键统一构造（T-PERM-019 D2）

### 8.1 定位与边界

后端全部业务键的统一构造/解析入口为 `perm-common` 的 `cn.ac.fage.accessmesh.perm.common.util.BusinessKeyUtil`（2026-09-07 收敛，格式由 `BusinessKeyUtilParityTest` 以 golden 值锁定——改格式即测试失败，不是运行时静默错配）。

- **为什么收敛**：同一格式的构造与消费曾分散多类（类型解析缓存键由 TypeResolutionServiceImpl 写入、TypeDefinitionAppServiceImpl 失效，靠缓存目录册注释口头约定一致；转授检查五段键在授权域/授权计划域逐字重复实现），任一侧手改格式即静默错配。
- **范围**：跨类格式契约键（类型解析缓存、操作编码、资源三段、转授五段、relationKey 解析、typeCode 生成码、对外权限串）+ 单文件内部映射键（主体/角色定位、关系去重、diff 去重、API 路由）——2026-09-07 用户定案 A+B 全收。**补收（2026-09-08，业务键统一定案）**：竖线分隔族入 BusinessKeyUtil——`roleProjectionIndexKey`/`userRoleTripleKey`（投影三元组）/`apiRouteResourceKey`（映射同步活跃键）/`apiMappingPresenceKey`（bootstrap 缺行判定）——`scopeItemKey`（T-PERM-090）与 `permEntrySourceKey`/`inheritedEntryKey`（T-PERM-092）随唯一生产调用方（旧执行体）删除而注销；`sync_metadata.sync_key` 三段归 `SyncKeyCodecUtil.syncKey`（同步通道族），`resource_api_mapping.extra.syncKey` 两段随映射同步停写而注销 `apiMappingSyncKey`（T-ACCESS-058）。**退役（T-PERM-096，2026-10-01）**：`resourceCodeTypeKey`/`resourceTripleCodeKey`/`grantCheckKey` 三个纯内存索引键构造器删除——键段含自由文本（resourceCode/codeType 可含分隔符），拼接串无法区分碰撞对，消费方改结构化 record 元组（§8.4）。
- **出界（不经 BusinessKeyUtil）**：sync API 契约键（percent-encoded）归 access-service `SyncKeyCodecUtil`；缓存框架存储信封（common cache）；Gateway 本地快照键；登录计数/任务幂等/树写锁等基础设施键；错误文案与日志 summary 拼接，以及网关内部身份凭证的签名载荷（perm-common `GatewayIdentityCredential`）。
- **放置依据**：落 perm-common 而非 access-service 自身 util，依据 §3 单一来源先例（PageResp/ItemsResp 同款）——SDK 侧（starter 测试夹具、未来投影数据）需与 access-service 同格式构造 relationKey 等键；任务卡 acceptance 明写「收敛到 perm-common」。
- **TYPE_DEFINITION 实例投影（T-PERM-051 已落地 2026-09-07）**：`typeInstanceBusinessKey(typeKey, typeCode)` 复合键是实例投影与门禁的唯一构造入口（`LocalProjectionDomainService.upsertTypeDefinitionResource`/`TypeDefinitionAppServiceImpl` 全部消费方经此构造，不得裸拼）；语义与级联细节见 architecture §12.3。

业务键格式防回归由 `BusinessKeyUtilParityTest` golden 值锁定，不另建裸拼源码扫描守卫。跨层契约编码键与仅用于单类内存匹配的元组键须区分：资源批量创建/删除的 `TripleKey` 私有 record 保留结构化元组，不能为统一字符串形式重新引入分隔符碰撞；改变公共编码需单独核实全部消费方与 golden 契约。[来源](../../archive/2026-09-26/decision-registry-before.md)（原第 53、168 行）。

### 8.2 大小写口径（T-PERM-066 定案：raw 严格化，2026-09-14）

`operationCodeKey` 族**统一 raw 裸拼、不做大小写归一**——大写由入站 DTO `@Pattern("^[A-Z][A-Z0-9_]*$")` 在边界保证（400/90001 前置拒绝），小写/混合大小写/首尾空格在授权面与查询面**一致拒绝**（原「授权域 `toUpperCase()`/`trim()` 归一 → apply-grant-plan 传小写 `view` 可匹配 DB `VIEW` 授权成功；查询/解析域裸拼 → 同一份小写走 check/dependency 链路 20005 fail-closed 拒绝」的双语义已消除——授权域归一站点随 T-PERM-066 全部退役）。定义侧（operation-permission `code`、type-definition `typeCode`）同款 @Pattern 锁死，小写定义不可再建（未部署零存量）。覆盖面、边界（roleTypeCode/subjectTypeCode/domainCode/typeKey 不在锁范围；OrgQuery VIEW/CREATE 白名单维持既有口径）与守卫测试见总册 §2.5 T-PERM-066 注记；定案原文见 [历史定案原文](../../archive/2026-09-26/decision-registry-before.md) 2026-09-14 行。

### 8.3 D3 一致性核对结论（2026-09-07）

- 代码门禁调用对 36 组 + bootstrap GrantSpec 33 组逐一比对 DDL 种子：**全部有对应 `operation_permission` 种子行，零缺失**。
- 原旧册 `OperationCodeConstants.ASSIGN/REVOKE` 曾按本口径删除（死常量：DDL 有 ROLE:ASSIGN/REVOKE 种子、授权矩阵可见可授予，但无任何代码门禁消费——历史用户角色代理门禁遗物），种子保留（数据面不动）。**T-ACCESS-034 口径变更（2026-09-13）**：两册常量类合一为 `OperationCode`（engine.constant 唯一常量源）后改为「统一常量面=注册表镜像」——DDL 种子在册即收录（ASSIGN/REVOKE 恢复常量收录、另补录 API:ACCESS），「常量类只镜像代码引用面」约束随之退役；变更登记见 T-ACCESS-034 任务卡。
- typeCode 服务端生成码确认为 `<TYPEKEY大写>_<typeValue>`（如 `RESOURCE_TYPE_12`）；原 javadoc `TYPEKEY_<typeValue>` 为占位示意写法，已订正为准确表述。

### 8.4 内存索引元组边界（T-PERM-096，2026-10-01）

**内存索引禁拼接**：凡键段含自由文本（resourceCode/codeType 可含 `:`、`|` 等分隔符）的**纯内存索引**（查找映射、结果映射、去重集合），必须用结构化元组（record）做 Map/Set 键，禁止分隔符拼接串——DB 完整元组唯一性按列精确匹配不拦拼接碰撞形态，`(sys:user,default)` 与 `(sys,user:default)` 这类碰撞对在 MANAGED 资源下合法可建，拼接键下轻则静默覆盖（共享批量解析错取资源 ID），重则转授资格串扰（碰撞键互取对方结果）。已迁移消费面（回归锁=碰撞对各归各，旧拼接语义下实证红）：

| 消费面 | 元组键 | 归属 |
| --- | --- | --- |
| `TypeResolutionServiceImpl.batchResolveResourceIds` 的 resourceLookup | `ResourceCodeTypeKey(code, codeType)`（两侧 null→DEFAULT 归一） | 私有 record |
| `PermissionGrantDomainServiceImpl.checkCanGrant` 结果映射 | `GrantCheckKey`（入参 record 即键） | 接口嵌套 record |
| `PermissionGrantDomainServiceImpl.checkCanGrant` 实例解析映射 | `ResourceTripleKey(typeCode 大写归一, code, codeType)`（原 `resourceTripleCodeKey` 的 toUpperCase 语义随元组保留） | 私有 record |

**持久化/对外协议键维持 BusinessKeyUtil 单源**：golden 锁继续有效；`checkCanGrant` 拒绝消息（20040）以 `GrantCheckKey` record `toString` 呈现完整键，契约锁定的 `Cannot delegate <key>; reason=<REASON>` 形态不变（`<key>` 编码不属契约锁定面）。

### example 行列消费验收

query-scopes 的真实业务 SQL 消费由 example 的固定字段目录、策略版本和行列执行器完成；引擎仍只返回权限事实，不负责拼业务 SQL。普通用户、四态、跨报表字段身份和多租户链路的验证见 [T-PERM-036](../../archive/2026-10-20/tasks/T-PERM-036.md)，不新增第二套查询或授权算法。
