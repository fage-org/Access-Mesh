---
name: permission-coding-standards
description: >-
  权限面（access-service engine 引擎子系统 + 权限事实能力包）编码规范。
  Rule type: ALWAYS — applies to all access-service permission-face code changes
  (engine 子系统、role/grant/resource/type/domain/rule/sync 能力包、user/org 的主体与投影轨、projection 门面；
  原独立 permission-center 模块经 T-ACCESS-001~012 归并、又经 T-ACCESS-033 能力包融合，
  「permission 域」口径已随 T-ACCESS-041 重写为能力+引擎口径).
  Covers: layered architecture, QueryGate/三执行器（DecisionExecutor/ScopeAndResourceExecutor/AdmissionExecutor）/共享内核, naming conventions, transaction boundaries,
  batch loading, platform audit annotation boundary (tenant-side operation logging removed, T-ACCESS-164),
  domain classification, type resolution.
origin: project
metadata:
  project: AccessMesh
  module: access-service
  version: "8.1.0"
---

# 权限面（engine + 权限事实能力包）编码规范

## 1. 分层职责

**MUST** 严格遵守四层架构：

```
Controller(参数适配) → AppService(编排/事务/门禁) → DomainService(领域规则) → Mapper(数据)
```

- **Controller**: 参数适配、请求验证、响应组装。不包含业务逻辑。
- **AppService**: 编排领域服务、声明事务边界、入口级权限校验。
- **DomainService**: 领域规则、缓存管理、内部逻辑复用。
- **Mapper**: 纯数据访问，不包含业务逻辑。

```java
// ✅ 正确 — AppService 编排事务和门禁
@Service
public class RoleManageAppServiceImpl implements RoleManageAppService {
    @Override
    @Transactional(rollbackFor = Exception.class)
    public RoleResp createRole(Long tenantId, RoleCreateReq req, Long operatorId) {
        // 1. 操作者解析（Controller 免登通道传 null 时从上下文回填，成熟先例 RoleManageAppServiceImpl）
        operatorId = OperatorUtil.resolveOrDefault(operatorId);
        // 2. 门禁校验
        if (!queryGate.hasPermissionByCode(tenantId, operatorId, ResourceTypeCode.ROLE, null, OperationCode.CREATE)) {
            throw new SecurityException("Permission denied");
        }
        // 2. 调用 DomainService
        Long roleId = subjectDomainService.createRole(tenantId, req.parentId(), roleType, req.externalId(), req.name(), req.sortOrder(), req.extra());
        // 3. 返回
        return toRoleResp(abstractRoleMapper.selectOneById(roleId));
    }
}

// ❌ 禁止 — Controller 中包含业务逻辑
@PostMapping("/save")
public R<RoleResp> create(@RequestBody RoleCreateReq req) {
    // 不要在 Controller 中直接操作 Mapper 或编写业务逻辑
    AbstractRole role = abstractRoleMapper.insert(...); // WRONG
}
```

## 2. 权限查询铁律

**MUST** 所有判定经判定面薄门面 `QueryGate`（`engine.query` 包，T-PERM-089 起唯一入口，内部经判定执行器 `DecisionExecutor`；引擎=共享内核 `engine.kernel`＋三执行器 `engine.executor`，T-ACCESS-173）：
- 业务编码轨（对外，USER/ROLE 等业务对象门禁统一使用，`resource_entity(USER).code = subjectId`、`resource_entity(ROLE).code = roleId`）：`queryGate.hasPermissionByCode(tenantId, subjectId, type, code, op)`（code 传 null = 类型级）、`queryGate.getDeniedResourceCodes(...)`（门面纯查询，拒绝时调用方显式 throw）。
- 实体 ID 轨（仅已完成解析的调用方：资源树、API 映射等 resource_entity 管理链路）：`queryGate.hasPermissionByEntityId(...)`、`queryGate.getDeniedEntityIds(...)`。
- check/batchCheck 外部端点在 `PermissionCheckAppServiceImpl` 适配层构造 `DecisionRequest` 调 `DecisionExecutor.check`（不经门面四方法）。

旧 `PermQueryEngine` 与四旧 DTO（`PermQuery`/`PermResult`/`PermBatchQuery`/`PermBatchResult`）、
`TargetMode`、`ResolveContext` 已删除（T-PERM-092：判定面/管理门禁/getDenied〔089〕、范围查询〔090〕、视图/转授〔091〕全部迁统一引擎后整删；X04 退役锁=
`QueryBoundaryArchitectureTest` 断言主源码不得再现）——**禁止引用或恢复**；
check 族 `inheritMode` 线格式解析收编于 `PermissionCheckAppServiceImpl.inheritClosureOf`。
单入口混批执行器 `QueryExecutionEngine.execute(QueryRequest)` 及其协议类型（`QueryRequest`/`QueryItem`/`OutputSpec`/`ReadOptions`/`ListGrantRead`/`DecisionResult`/`GrantSetResult`/`AdmissionResult`/`ScopeCoverageProjector` 等）已于 T-ACCESS-173 删除、由共享内核＋三执行器取代——同样**禁止引用或恢复**（同一退役锁）。

**仅**管理查询可直查 Mapper（如 `listResources`, `listRoles`）。

判定面角色集一律由共享内核在主体解析阶段给出（`SubjectResolver`：`resolveEffectiveRoles`＋`computeRoleMutex`，互斥过滤后集合，T-PERM-075 共同判定语义——三个执行器同源）；这些查询侧缓存读取入口（另含 `openBatchEvaluator`/`openBatchMutexEvaluator`/`batchResolveTypeValuesCached`/`batchResolveTypeCodesCached` 以及 `AccessCacheCatalog.ROLE_PERM_SNAPSHOT` 读取）只允许 `engine.kernel` 调用，业务代码不得直接调用（T-ACCESS-173 缓存入口锁）；用户-角色写入口的互斥守卫经 `SubjectDomainService.batchResolveRawHoldings`（原始持有窗口，写时看原始候选）。

```java
// ✅ 正确 — 权限判定走 QueryGate 显式入口（T-PERM-089）
if (!queryGate.hasPermissionByCode(tenantId, subjectId, ResourceTypeCode.ROLE, String.valueOf(roleId), OperationCode.MANAGE)) {
    throw new SecurityException("Permission denied: MANAGE on ROLE:" + roleId);
}
Set<String> denied = queryGate.getDeniedResourceCodes(tenantId, subjectId, ResourceTypeCode.DOMAIN, domainCodes, OperationCode.VIEW);
if (!denied.isEmpty()) {
    throw new SecurityException("Permission denied: VIEW on DOMAIN:" + denied);
}

// ✅ 正确 — 管理查询可直查 Mapper（不涉及权限判定）
List<ResourceEntity> resources = resourceEntityMapper.selectResourceListPaged(tenantId, resourceType, matchNone, offset, limit);

// ❌ 禁止 — 直接查 DB 做权限判定
rolePermMapper.selectListByQuery(QueryWrapper.create().where(ROLE_RESOURCE_PERMISSION.ABSTRACT_ROLE_ID.in(roleIds))...)

// ❌ 禁止 — 引用已删除的旧引擎/四旧 DTO（T-PERM-092 删除，X04 退役锁）
engine.hasPermissionByCode(...)   // T-PERM-089 起改 queryGate；PermQueryEngine 已不存在
```

### 引擎适配层 API（check 族/清单/范围/转授经三执行器）

```java
// ✅ check 族（T-PERM-089 已迁）— PermissionCheckAppServiceImpl 适配层构造判定请求
DecisionBatchResult result = decisions.check(new DecisionRequest(tenantId, new User(userId),
    callerContext(req.context()), List.of(target)));
return PermResultUtils.toAuthCheckResp(result.outcome(CHECK_KEY));

// batchCheck（T-PERM-089 已迁）：多个独立目标一次判定请求（目标键=输入下标，
// 原序/重复项天然对齐；禁循环 N 次调用）

// 清单/范围（T-PERM-090/091 已迁）：query-resources/权限码/菜单派生=listAccessibleResources
// （读快照＋完整评估；PermissionQueryAppServiceImpl/PermissionViewAppServiceImpl/PermViewAssembler/
// PermViewResult 消费保留事实＋展示投影＋有效操作投影）；query-scopes=queryScopes
// （父权限判定与范围授权同源读取，端点固定 ReadMode.CACHED_SNAPSHOT）

// 转授（T-PERM-091 已迁）：checkCanGrant=listRawFacts（ReadMode.FRESH_DB，不评估；
// 写校验面新鲜度；操作定义装载留领域侧，2026-09-27 拍板）
```

### 异常边界（权限面）

**MUST** 在权限面能力包/引擎新增或修改代码时明确区分三类公开异常，**不要**把所有失败都收敛为 `SecurityException`：

- `SecurityException`：仅用于操作者身份缺失、Gateway 签名失败、权限不足、越权访问等安全拒绝。
- `BizException`：用于资源不存在、业务键无效、角色已禁用、状态冲突、重复创建、配置不满足业务规则等**预期内业务拒绝**。
- `SystemException`：用于数据库/RPC/序列化/算法初始化等**非预期技术故障**，需要保留 `cause` 时必须包装。

补充限制：

- **MUST NOT** 用 `SecurityException` 表达“资源不存在”“状态不合法”“参数不满足业务约束”这类非安全问题。
- **SHOULD NOT** 在 AppService / DomainService 的公开业务分支新增裸 `IllegalArgumentException` / `IllegalStateException`。
- `IllegalArgumentException` 仅保留给私有 helper、enum/factory、框架适配层的编程契约校验。
- `IllegalStateException` 仅保留给配置缺失、启动失败、内部不变量破坏、理论不可达分支等 fail-fast 场景。
- 当前存量代码已存在混用现象；后续触达相关方法时，按本规则逐步收敛到 `BizException` / `SystemException` / `SecurityException`。

示例：

```java
// ✅ 鉴权失败
if (!queryGate.hasPermissionByCode(tenantId, subjectId, ResourceTypeCode.ROLE, String.valueOf(roleId), OperationCode.MANAGE)) {
    throw new SecurityException("Permission denied: MANAGE on ROLE:" + roleId);
}

// ✅ 业务拒绝（不要再新增裸 IllegalArgumentException）
if (role == null) {
    throw new BizException(errorCode, "Role not found");
}

// ✅ 技术故障包装
try {
    // serialize / rpc / io
} catch (Exception e) {
    throw new SystemException(systemErrorCode, "serialize role permission failed", e);
}
```

## 3. 命名规范

### Service 层

| 层次               | 命名规则               | 示例                                                        |
| ------------------ | ---------------------- | ----------------------------------------------------------- |
| AppService 接口    | `XxxAppService`        | `RoleManageAppService`, `PermissionGrantAppService`         |
| AppService 实现    | `XxxAppServiceImpl`    | `RoleManageAppServiceImpl`, `PermissionGrantAppServiceImpl` |
| DomainService 接口 | `XxxDomainService`     | `SubjectDomainService`, `TypeResolutionService`                |
| DomainService 实现 | `XxxDomainServiceImpl` | `SubjectDomainServiceImpl`, `TypeResolutionServiceImpl`        |

### Controller 层

```java
// ✅ 正确 — 不带 "Manage" 后缀
public class RoleController { }
public class UserController { }
public class ResourceController { }
public class OperationController { }
public class ConditionController { }

// ❌ 禁止 — 带 "Manage" 后缀（已重命名）
public class RoleManageController { }
public class UserManageController { }
```

### Engine 层

权限判定统一走 `engine.query.QueryGate`（T-PERM-089 起判定面唯一门面，内部经判定执行器 `DecisionExecutor`（引擎=`engine.kernel` 共享内核＋`engine.executor` 三执行器，T-ACCESS-173 重组）；引擎子系统独立于能力包，T-ACCESS-033 终态结构）；旧 `PermQueryEngine` 已删除（§2 铁律，T-PERM-092，禁止引用或恢复）。

## 4. 构造函数依赖

**SHOULD** 不设硬上限，逻辑内聚优先于依赖数量。当类职责过重时（逻辑分散、事务边界交叉、测试难以编写），考虑拆分类。

## 5. 事务边界

并发写入必须遵守[工程规范 §9.4](../../docs/design/project-rules.md#backend-concurrency)与[公共 Redis 事务锁规范](../../docs/design/redis-transaction-locks.md)：按业务不变量选择共同保障，已有业务锁门面优先复用，核对真实事务结束点、跨 Redis/PG 锁序和全部竞争入口。

**MUST** 事务边界默认在 AppService 入口声明（写路径单事务原子）。DomainService 默认不声明事务（事务由调用方声明，如 `SyncMetadataDomainService` 契约明示）；确需独立事务语义的领域组件可声明——如 `PlatformAuditDomainServiceImpl.recordAttempt` 的 `REQUIRES_NEW` 独立短事务、`SubjectDomainServiceImpl` 领域内写事务。禁止的是把编排级事务边界下沉到领域层，而非领域层一律禁事务。

```java
// ✅ 正确 — AppService 声明事务
@Service
public class RoleManageAppServiceImpl implements RoleManageAppService {
    @Override
    @Transactional(rollbackFor = Exception.class)
    public RoleResp createRole(Long tenantId, RoleCreateReq req, Long operatorId) {
        // 写操作
    }

    @Override
    @Transactional(readOnly = true)
    public RoleResp getRole(Long tenantId, String roleTypeCode, String roleExternalId) {
        // 只读操作（未命中返回 null，与 list 空分页同口径）
    }
}

// ✅ 缓存写入在事务提交后执行
// 【铁律 P1-B】禁止业务侧（DomainService / AppService 业务方法内）手写 TransactionSynchronizationManager。
// afterCommit 注册统一由 @PermissionChange AOP（PermissionChangeAspect，框架侧）完成；
// 业务侧仅通过 PermissionChangeContext.mark* 登记影响范围。
// 落地状态（T-PERM-002，2026-06-20）：业务侧 15 处手写同步已全部消除。
// T-PERM-007（2026-06-27）代码层一致性核对：业务侧注释与实现均不得再表达“版本递增”。
// 业务侧禁止手写 TransactionSynchronizationManager；框架/基础设施侧（PermissionChangeAspect、
// CacheService.evictAfterCommit 等）可封装使用。
// 已删除 permissionVersionDomainService.increment（审计 S-001 / design-review §A'-3），
// 缓存失效改由 Redis pub/sub 主动广播 PermInvalidateEvent + TTL 兜底。
// 注：role_grant_version（T-ACCESS-171）是授权页乐观并发控制的版本，与缓存失效无关——
// 随授权行写入在改权事务内递增（见本节末「授权行写入边界」），不广播、不登记缓存失效。
// T-PERM-018（2026-06-20）缓存下沉：INTERFACE_SNAPSHOT(L2)/permissionVersion/notModified 已移除，
// 引擎清单读取激活 ROLE_PERM_SNAPSHOT 读缓存（T-ACCESS-173 起经共享内核 FactStore 消费；per-role 精确失效）；事件载荷扩展 serviceCodes。
//
// AppService 写方法标注 @PermissionChange，方法体内登记影响范围：
@Override
@Transactional(rollbackFor = Exception.class)
@PermissionChange
public RolePermissionItemsResp applyGrantPlan(Long tenantId, ApplyGrantPlanReq req) {
    // ... 业务逻辑 ...
    // 登记受影响范围（mark 方法在未绑定时 no-op，越界调用安全）
    PermissionChangeContext.markRoles(tenantId, roleId);
    // 响应 = 完整持久化结果 + 保存后的授权版本（条目与 grantVersion，契约 §11.4）
    return new RolePermissionItemsResp(toItemRespList(...), roleGrantVersionDomainService.currentVersion(tenantId, roleId));
}
// AOP afterCommit 自动执行（框架侧 PermissionChangeAspect.flush）：
//   subjectDomainService.invalidateRoleCacheByRoles(tenantId, roleIds);  // roleIds（批量反查受影响用户）
//   cacheService.evictBatch(ROLE_PERM_SNAPSHOT, tenantId, roleIds);     // roleIds → per-role 精确失效
//   subjectDomainService.invalidateRoleCacheBatch(tenantId, userIds);   // userIds
//   cacheService.evictBatch(CONDITION_RULES, tenantId, conditionIds);   // conditionIds
//   cacheService.evictBatch(ROLE_PERM_SNAPSHOT, tenantId, roleSnapshotIds); // roleSnapshotIds（角色删除直清）
//   if (conflictRulesChanged) cacheService.evict(ROLE_MUTEX_RULE, tenantId, "all"); // ROLE_MUTEX 规则变更（T-ACCESS-175）
//   cacheService.evictAll(ORG_VISIBILITY, tenantId);                  // 可见范围依赖全部权限，操作者不可枚举——租户级无条件清除
//   publisher.publish(tenantId, roleIds, userIds, serviceCodes, conflictRulesChanged); // 广播 PermInvalidateEvent（ROLE_MUTEX 变更 tenantWide=true）
// 注：markServiceCodes 仅触发广播（Gateway 侧清本地快照，T-PERM-006），不清权限面缓存。

// ✅ mark API（PermissionChangeContext，ThreadLocal 累积器，同 TenantContextHolder 语义）：
//   markRoles(tenantId, roleIds|roleId)          // 角色权限变更 → 失效 EFFECTIVE_ROLES + ROLE_PERM_SNAPSHOT
//   markUsers(tenantId, userIds)                 // 用户角色关系变更 → 失效 EFFECTIVE_ROLES
//   markConditions(tenantId, conditionIds)       // 条件规则变更 → 失效 CONDITION_RULES
//   markRoleSnapshots(tenantId, roleIds)         // 角色删除 → 直清 ROLE_PERM_SNAPSHOT
//   markServiceCodes(tenantId, serviceCodes|serviceCode) // API mapping/资源/sync 变更 → 广播（Gateway 清本地快照）
//   markConflictRules(tenantId)                  // ROLE_MUTEX 规则变更 → 失效 ROLE_MUTEX_RULE 单键 + tenantWide=true 广播网关（T-ACCESS-175；纯 PERM_MUTEX 仅走 markVisibility）
//   markVisibility(tenantId)                    // 可见范围配置变更 → 触发 flush（ORG_VISIBILITY 租户级清除由 flush 无条件执行）
//   markLogoutUsers(tenantId, userIds)          // 停用/删除租户用户 → 事务提交后逐个 StpUtil.logout(userId) 吊销原生会话（单条失败只告警，不阻断其余登出与缓存失效；T-ACCESS-170）

// ❌ 禁止 — 业务侧手写同步（违反 P1-B，已由 @PermissionChange AOP 取代）
if (TransactionSynchronizationManager.isSynchronizationActive()) {
    TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
        @Override public void afterCommit() { subjectDomainService.invalidateRoleCacheByRoles(...); }
    });
}

// ❌ 禁止 — 事务提交前失效缓存（缓存可能被回滚数据污染）
cacheService.evict(AccessCacheCatalog.ROLE_PERM_SNAPSHOT, tenantId, roleId);
// 如果后续回滚，缓存已被错误清理
```

**MUST** 授权行（`role_resource_permission`）的写入只出现在与授权版本联动的三类之内，新增改权路径复用这三类、不新增直写方（架构测试 `GrantRowWriteBoundaryTest` 双向锁定）：

- 新增、更新手动授权行经授权计划（`PermissionGrantPlanDomainService`）；删除既有授权行一律经授权事实门面 `RoleResourcePermissionDomainService`（`softDeleteBatch`，软删前盘点归属角色并同事务递增其 `role_grant_version`；回收指向某些资源行的授权行及其子权限用 `recycleGrantsOnResources`——该入口只经下一条的共享方法调用）；AUTO_DEP 行只经自动授权物化 `AutoGrantMaterializationDomainService.recompute` 增删。新增直写方而不接入版本递增，授权页会按旧版本静默覆写他人已提交的授权变更（T-ACCESS-171，[重构方案 §6.1](../../docs/design/iam-architecture-refactoring-design.md#s6-1-grant-version)）。
- 授权版本隶属 `RESOURCE_ENTITY` 锁域：条件递增与批量递增都在调用方已持该锁的事务内完成（含类型删除的 TYPE_DEFINITION 投影级联——`deleteTypesByIds` 对全部类型键取该锁），任何持该锁的入口不得更新 `abstract_role` 行。
- 资源行软删只经 `ResourceDeletionDomainService`（授权行、关系行、依赖收缩与 AUTO_DEP 重算随行生效，`ResourceSoftDeleteBoundaryTest` 锁定）；USER/ORG/ROLE 投影实体删除只经 `ProjectionCleanupDomainService`。资源行足迹回收——指向资源行的 API 映射行软删、授权行及 `depend_on` 子权限回收——只经 `ResourceDeletionDomainService.recycleResourceFootprint`，资源删除、投影清理与类型删除的 TYPE_DEFINITION 投影级联共用；业务代码不得直接调用 `ResourceApiMappingDomainService.softDeleteWithResources` 与 `RoleResourcePermissionDomainService.recycleGrantsOnResources`（`ResourceFootprintRecycleBoundaryTest` 逐入口双向锁定）。共享方法不取锁、不登记失效：调用方在已持 `RESOURCE_ENTITY` 锁的事务内、资源行软删之前调用，并把返回的受影响角色与服务编码并入自己的 `PermissionChangeContext` 登记。两个入口内部的读取与盘点都在调用方所持的锁内完成、各入口的盘点先于其自身的写入（同步通道在待删集确定后才取 `RESOURCE_ENTITY` 锁；[重构方案 §4.1](../../docs/design/iam-architecture-refactoring-design.md#module-3-subject-org-role) 与 §5.1）。

## 6. 批量实体加载

**MUST** 使用对应的 Mapper 批量查询方法，**禁止**在 service impl 中写私有 `load*()` 方法。

```java
// ✅ 正确 — 使用 Mapper 批量查询方法
Map<Long, ResourceEntity> resourceMap = resourceEntityMapper.selectValidByIds(tenantId, resourceIds)
    .stream().collect(Collectors.toMap(ResourceEntity::getId, r -> r));
Map<Long, OperationPermission> opMap = operationPermissionMapper.selectValidByIds(tenantId, opIds)
    .stream().collect(Collectors.toMap(OperationPermission::getId, op -> op));
Map<Long, AbstractRole> roleMap = abstractRoleMapper.selectValidByIds(tenantId, roleIds)
    .stream().collect(Collectors.toMap(AbstractRole::getId, r -> r));

// ✅ 正确 — 按资源类型批量加载操作权限
Map<Integer, List<OperationPermission>> opByType = new LinkedHashMap<>();
for (Integer resourceType : resourceTypes) {
    opByType.put(resourceType, operationPermissionMapper.selectByTenantAndResourceType(tenantId, resourceType));
}

// ❌ 禁止：私有 load 方法
private Map<Long, ResourceEntity> loadResources(Long tenantId, Set<Long> ids) { ... }
private Map<Long, OperationPermission> loadOperations(Set<Long> ids) { ... }

// ❌ 禁止：使用已删除的 EntityBatchLoadDomainService
entityBatchLoadDomainService.batchLoadResources(...);  // 类已删除
```

## 7. 操作日志（平台审计专用）

租户侧入口级操作日志与变更日志已随 T-ACCESS-164 整体移除（[重构方案 §11.1](../../docs/design/iam-architecture-refactoring-design.md#s11-1-audit-boundary)）：

- **MUST NOT** 在租户侧方法（权限事实能力包、引擎、user/org 主体与投影轨等）标注 `@OperationLog`，也不得引入变更日志/审计表的写调用。`@OperationLog` 只标注三个平台写入口（`TenantAppServiceImpl`、`PlatformAccountAppServiceImpl`、`PlatformAuthAppServiceImpl`），由切面在主事务结束后补记平台失败/PENDING 审计；回潮由 `AppServiceOperationLogCoverageTest` 拒绝（base 包内其他主代码类零标注）。
- 需要留痕的安全相关失败（登录失败、OAuth2 令牌兑换/刷新失败、引擎互斥冲突证据）用结构化 WARN 日志（`LOGIN_FAILED`/`OAUTH2_FAILED`/`CONFLICT_DETECTED`），口径与字段见[契约总册 §16.2](../../docs/design/access-service-api-contract.md#contract-section-16-2)；日志不含密码、令牌、验证码，不为留痕新增表或异步落库通道。
- 引擎冲突证据统一经 `QueryAuditCollector` 在根级 execute 的 finally 输出，业务代码不得另起证据日志出口；角色对 1 小时去重口径不变。

```java
// ❌ 禁止 — 租户侧写入口标注 @OperationLog（注解只服务平台审计，T-ACCESS-164）
@OperationLog(action = "ROLE_REMOVE", targetType = "abstract_role", targetId = "#id")
public void removeRole(Long tenantId, Long id) { ... }

// ❌ 禁止 — 引入审计表写调用（AuditDomainService/recordChangeLog 已删除，不得恢复）
auditDomainService.recordChangeLog(...);
```

## 8. 同层横向调用边界

同层横向调用**允许**（project-rules §8.2，2026-08-22 全局放开）：AppService 互调、DomainService 互调、跨能力 Service/AppService 注入复用（如 `ServiceConfigAppServiceImpl` 注入 `ResourceManageAppService`）均可，无需登记例外。通用约束：仅限同层（跳层禁令不变）、**不得形成循环依赖**、复用方不得重复实现被复用方已有的领域逻辑、**能力包 Mapper 边界不变**（能力包之间不互读 Mapper，断言面=mapper 包、零容忍；豁免面见 capability-structure §8.4——存量冻结白名单已随 Q-009 收敛退役，T-ACCESS-043~046，跨包读改走被读方 DomainService/engine 主体域服务，新服务硬契约=mapper-only+无缓存直读+不声明事务）。

```java
// ✅ 允许 — 同层横向注入复用（无循环依赖即可；字段为各类型示意，非该类完整依赖清单）
@Service
public class ServiceConfigAppServiceImpl implements ServiceConfigAppService {
    private final ResourceManageAppService resourceManageAppService; // 同层 AppService 复用 OK
    private final SubjectDomainService subjectDomainService;         // DomainService OK
    private final QueryGate queryGate;                               // Engine OK
    private final AbstractRoleMapper abstractRoleMapper;             // Mapper OK（AppService 注入 Mapper 本身合法）
}

// ❌ 禁止 — 循环依赖与反向跳层
// AAppServiceImpl 注入 BAppService，BAppServiceImpl 又注入 AAppService → 循环依赖
// DomainService 注入 AppService（反向调用调度层）→ 跳层
```

## 9. 业务域分类

**MUST** 通过 `DomainClassifyService` 进行管理查询的域范围过滤。权限查询管线不感知业务域（T-ACCESS-169 起淘汰 `domain_config`、`DOMAIN_ONLY` 与零调用的 `matchesTypeCode`/`getClassifiedTypeCodes`，改由 `biz_domain.classification_declared` + `biz_domain_resource_type` 逻辑关系表驱动）。

```java
// ✅ 正确 — 一次预载模式覆盖集，循环内 contains 复用（类型码全大写标准化）
Set<String> covered = domainClassifyService.preloadCoveredTypeCodes(
    tenantId, DomainQueryMode.GLOBAL_PLUS, "HR");
boolean visibleInBatch = covered.contains(ResourceTypeCode.USER);

// ✅ 正确 — 通过资源类型码批量反查域（返回 类型码→域ID 映射，多域重叠按 biz_domain.id ASC 确定性排序）
Map<String, Long> domainIds = domainClassifyService.findDomainIdsByTypeCodes(tenantId, Set.of("ORG"));

// ❌ 禁止 — 在实体上使用 bizDomainId 字段（已从 abstract_role, resource_entity 等表中删除）
role.setBizDomainId(domainIds.get("ORG"));  // 字段已删除
role.getBizDomainId();           // 字段已删除
```

### 查询模式

| 模式          | 含义                                           |
| ------------- | ---------------------------------------------- |
| `ALL`         | 不过滤，查看全部                               |
| `GLOBAL_PLUS` | 全局域 + 指定域（指定域类型 + 全局域实际范围） |

### 全局域

- 每个租户有且仅有一个全局域（`biz_domain.global = true`）
- 全局域范围：`classification_declared = true` 按 `biz_domain_resource_type` 声明收窄；`classification_declared = false` 为未被其他域认领的资源类型动态补集（create 可选 global 入口每租户仅一个，20057）
- `DomainClassifyService` 仅负责查询与匹配，不承担全局域创建（biz-domain create 入口）

## 10. 类型解析

需要把可删除/重建的类型身份写入事实时，使用 `TypeResolutionService.resolveTypeValueFromDatabase` 或既有返回当前类型行的领域入口；批量路径保持锁内批量数据库读取，不能循环调用单条解析。只读解析可沿用缓存。具体读取与生命周期边界见[公共锁规范](../../docs/design/redis-transaction-locks.md#write-guards)。

**MUST** 通过 `TypeResolutionService` 的批量方法，**禁止**循环调用单个解析方法。

```java
// ✅ 正确 — 批量方法
Map<String, Integer> typeValues = typeResolutionService.batchResolveTypeValues(tenantId, "resource_type", codes);
Map<ResourceResolveKey, Long> resourceIds = typeResolutionService.batchResolveResourceIds(tenantId, requests);
Map<String, Long> opIds = typeResolutionService.batchResolveOperationIds(tenantId, resourceTypeCode, opCodes);

// ❌ 禁止 — 循环调用单个解析方法
for (String code : codes) {
    Integer type = typeResolutionService.resolveTypeValue(tenantId, "resource_type", code);
}
```

## 11. 角色解析

**MUST** 按语义分两条轨道，**禁止**业务代码直接绕过引擎调用查询侧角色缓存读取入口（T-PERM-075 判定面/写守卫分离；T-ACCESS-173 判定面角色解析收口共享内核 `SubjectResolver`，旧领域包装 `resolveJudgementRoleIds` / `filterRoleMutex` / `batchResolveEffectiveRoles` 已删除）：

```java
// ✅ 正确 — 判定面（门禁/菜单/视图/转授等权限判定场景）：
// 一律经 QueryGate 或对应执行器（User 主体由共享内核 SubjectResolver 完成有效角色解析＋互斥双删，
// 禁止业务侧直接调用 resolveEffectiveRoles / computeRoleMutex，架构测试缓存入口锁强制）
boolean allowed = queryGate.hasPermissionByCode(tenantId, userId, ResourceTypeCode.ROLE, String.valueOf(roleId), OperationCode.MANAGE);

// ✅ 正确 — 写守卫面（用户-角色持有写入口的互斥/重叠校验）：
// 原始持有窗口（未过期含未来、含禁用，带有效期），DB 新鲜读不经缓存
Set<SubjectDomainService.RawHolding> raw = subjectDomainService.resolveRawHoldings(tenantId, userId);
Map<Long, Set<SubjectDomainService.RawHolding>> rawBatch =
    subjectDomainService.batchResolveRawHoldings(tenantId, userIds);

// ❌ 禁止 — 自己查 UserRole 表，或内核外直调 resolveEffectiveRoles / computeRoleMutex
userRoleMapper.selectListByQuery(...)
```

## 12. 操作覆盖（OperationCatalog 蕴含边闭包）

**MUST** 使用 `engine.kernel.OperationCatalog`（T-ACCESS-172 去位掩码；`OperationPermissionUtils` 位运算方法族已删除，勿引用）。

```java
// ✅ 正确：按资源类型在请求内装载目录（FactStore.catalogs /
// OperationPermissionDomainService.selectCatalogsByResourceTypes），不缓存
OperationCatalog catalog = catalogs.get(resourceType);
boolean ok = catalog.covers(grantedOperationId, targetOperationId); // 沿同类型蕴含边传递覆盖
Set<Long> coveringIds = catalog.covering(targetOperationId);        // 能命中目标的全部操作 ID（含自身）

// ❌ 禁止 — 位值/掩码运算、跨类型混用同码定义、在调用点自算闭包或缓存目录
long bits = granted | mask;
```

- 写入口判环复用同一份边遍历：`OperationCatalog.wouldFormCycle(directEdges, parent, implied)`（自环与双向互相覆盖恒 true）；新增蕴含边经 `OperationImplicationDomainService.addImplication`，禁止直写 `operation_implication`。
- 授权行只存 `operation_permission_id`；按操作筛授权行一律用操作 ID（`covering` 的结果集），禁止按类型全量拉取后在内存筛选。

## 13. RolePermEntry 构造

**MUST** 使用 `RolePermEntryMapper`。

```java
// ✅ 正确
RolePermEntry entry = rolePermEntryMapper.toEntry(perm);
RolePermEntry entry = rolePermEntryMapper.toEntryWithOpCode(perm, opCode);

// ❌ 禁止
new RolePermEntry(p.getId(), p.getAbstractRoleId(), ...)
```

## 14. Condition 条件评估

**MUST** 经内核 `PolicyEvaluator` 评估条件（T-ACCESS-175：条件是 CEL 表达式，公共条件模板与授权行内联条件同一语法）。每段行集到手后先预载再求值：`preload` / `preloadAll` / `preloadByIds` 按条件 ID 并集一次装载，随后段内 `evaluate*` 零 IO。条件会话由内核每次执行打开一个；执行器不得自开会话或接触条件存储。准入快照要下发条件文本时取编译结果而不重新编译：`AdmissionExecutor.collectCandidates` 经内核 `PolicyEvaluator.compiledCondition(fact)` 取（内部走条件会话的 `compiledRule` / `compiledInline`——公共条件必须已预载，未预载即抛错；不可用或编译失败的行返回 null，快照按不可下发处理），`InterfaceAdmissionSnapshotAssembler` 只消费候选结果里的编译结果，不自编译、不读条件表（T-ACCESS-176）。

```java
// ✅ 正确：预载一次，段内求值零 IO
policy.preload(rawFacts);
PolicyEvaluator.Verdict verdict = policy.evaluate(rawFacts, accessed);
CompiledCelCondition compiled = policy.compiledCondition(fact);        // 准入候选收集：编译结果随候选结果交给装配器

// ❌ 禁止
permissionConditionMapper.selectValidByIds(tenantId, ids);   // 判定链路直查条件表
conditionDomainService.openBatchEvaluator(tenantId);         // 执行器自开会话，破坏请求级读令牌共享
CelConditionRuntime.create(CelRuntimeOptions.defaults());    // 自建运行时：编译缓存与变量声明集必须全局一份
cel.compile(fact.getInlineCondition());                      // 执行器/装配器自编译：绕过请求级编译结果与预载约束
```

## 15. MyBatis-Flex TableDef 使用（全模块）

**ALL MODULES MUST** 使用普通导入（`XxxTableDef` 类名引用），**禁止静态导入 `*TableDef` 类**；本仓未开启 MyBatis-Flex 聚合 `Tables` 类生成（构建产物无 `Tables.java`），勿引用。

```java
// ✅ 正确 — 普通导入 TableDef + 类名引用（本仓唯一可用形态）
import cn.ac.fage.accessmesh.access.role.entity.table.AbstractRoleTableDef;

QueryWrapper qw = QueryWrapper.create()
    .where(AbstractRoleTableDef.ABSTRACT_ROLE.ID.eq(roleId));

// ❌ 禁止 — 静态导入
import static cn.ac.fage.accessmesh.access.role.entity.table.AbstractRoleTableDef.ABSTRACT_ROLE;
// mvn clean 后编译失败

// ❌ 勿引用 — 聚合 Tables 类本仓未生成（无 Tables.java），照抄必编译失败
import cn.ac.fage.accessmesh.access.role.entity.table.Tables;
```

## 16. 常量类使用

### OperationCode（操作码）

**MUST** 使用统一操作码常量面 `engine.constant.OperationCode`（T-ACCESS-034 两旧册合一），禁止使用已删除的 `OperationType` 枚举、`AdminOperationCode`、`OperationCodeConstants`。

```java
// ✅ 正确
import cn.ac.fage.accessmesh.access.engine.constant.OperationCode;

queryGate.hasPermissionByCode(tenantId, subjectId, ResourceTypeCode.ROLE, String.valueOf(roleId), OperationCode.MANAGE);
queryGate.hasPermissionByCode(tenantId, subjectId, ResourceTypeCode.USER, String.valueOf(userId), OperationCode.CREATE);

// ❌ 禁止
OperationType.MANAGE          // 类已删除
AdminOperationCode.XXX        // 册已删除（T-ACCESS-034 并入 OperationCode）
OperationCodeConstants.XXX    // 册已删除（T-ACCESS-034 并入 OperationCode）
```

### ResourceTypeCode（资源类型）

**MUST** 使用 `ResourceTypeCode` 常量（`type.enums` 包，按资源类型分节），禁止字符串硬编码。

```java
// ✅ 正确
import cn.ac.fage.accessmesh.access.type.enums.ResourceTypeCode;

queryGate.hasPermissionByCode(tenantId, subjectId, ResourceTypeCode.ROLE, String.valueOf(roleId), OperationCode.MANAGE);

// ❌ 禁止
queryGate.hasPermissionByCode(tenantId, subjectId, "ROLE", String.valueOf(roleId), "MANAGE");  // 拼写错误风险
```

### AccessErrorCode（错误码）

**MUST** 使用单册 `infrastructure.enums.AccessErrorCode`（T-ACCESS-038 合类不合号：两旧枚举合一，编号段零重排；能力无专属段——新增码按错误业务语义选 `1xxxx`/`2xxxx` 段），禁止使用已删除的 `AdminErrorCode` / `PermissionErrorCode`。

### AccessCacheCatalog（缓存目录）

**MUST** 使用单册 `infrastructure.cache.AccessCacheCatalog`（T-ACCESS-039 目录合一；T-PERM-113 退役操作目录缓存、T-ACCESS-165 随字典能力移除 `DICT_TYPES`，条目全集由 `AccessCacheCatalogBoundaryTest` 反射精确集锁定），禁止使用已删除的 `AdminCacheCatalog` / `PermCacheCatalog`、禁止业务侧新建目录册；操作定义不进缓存（判定面每请求新鲜库读，T-PERM-113）。

## 17. 已删除的类（禁止引用）

| 类                                                | 替代方案                                                     |
| -------------------------------------------------- | ------------------------------------------------------------ |
| `EntityBatchLoadDomainService`                    | 使用对应 Mapper 批量查询方法                                 |
| `EntityBatchLoadDomainServiceImpl`                | 使用对应 Mapper 批量查询方法                                 |
| `ResourcePermissionValidator`                     | 使用 `QueryGate`                                             |
| `OperationType` 枚举                              | 使用 `OperationCode`                                         |
| `AdminOperationCode` / `OperationCodeConstants`   | 统一操作码册 `engine.constant.OperationCode`（T-ACCESS-034） |
| `AdminErrorCode` / `PermissionErrorCode`          | 单册 `infrastructure.enums.AccessErrorCode`（T-ACCESS-038）  |
| `AdminCacheCatalog` / `PermCacheCatalog`          | 单册 `infrastructure.cache.AccessCacheCatalog`（T-ACCESS-039） |
| `ResourcePermissionStrategy` 接口                 | ID 转换由 Engine 内部处理                                    |
| `ServicePermissionStrategy`                       | 无需替代                                                     |
| `DomainPermissionStrategy`                        | 无需替代                                                     |
| `TypeDefPermissionStrategy`                       | 直接查询实体检查                                             |
| `PermissionCheckUtils`                            | 使用 `QueryGate` 或 `PermResultUtils`                        |
| `OperationPermissionUtils`                        | 使用 `engine.kernel.OperationCatalog`（T-ACCESS-172 去位掩码删除） |
| `AuthorizationService`                            | 已删除（Phase 3），授权校验已合并到各 AppService             |
| `PermQueryEngine` / `ResolveContext`              | 使用 `QueryGate` / 判定执行器 `DecisionExecutor`（T-PERM-092 删除） |
| `PermQuery` / `PermResult` / `PermBatchQuery` / `PermBatchResult` | 判定请求/结果模型（`DecisionRequest`/`DecisionTarget`/`DecisionOutcome`）；`inheritMode` 解析收编 `PermissionCheckAppServiceImpl.inheritClosureOf`（T-PERM-092 删除） |
| `TargetMode` 枚举                                 | `DecisionTarget` 两形态（类型级目标／实例目标；T-PERM-092 删除） |
| `QueryExecutionEngine` / `QueryEngineConfiguration` / `QueryReadSupport` / `QueryProjector` / `QueryRequestValidator` / `RunState` / `CandidateEvaluator` | 共享内核 `EngineKernel`（`engine.kernel`）＋装配 `EngineConfiguration`；执行主体=`DecisionExecutor`/`ScopeAndResourceExecutor`/`AdmissionExecutor`（T-ACCESS-173 删除） |
| `QueryRequest` / `QueryItem` / `OutputSpec` / `ReadOptions` / `ListGrantRead` / `Evaluation` / `ConditionMode` / `MutexMode` / `Inheritance` / `TypeFallback` / `ResultForm` / `FactDetail` / `Selection` / `TypeLevel` / `TargetSet` / `GrantList` / `OperationAdmission` | 每种用途一个强类型请求（`DecisionRequest`/`ResourceListRequest`/`ScopeRequest`/`RawFactsRequest`/`AdmissionCheckRequest`/`AdmissionCandidatesRequest`）；读取与评估口径在入口上焊死（T-ACCESS-173 删除） |
| `DecisionResult` / `GrantSetResult` / `AdmissionResult` / `QueryResult` / `ItemResult` / `ResultDetails` / `EvaluationCoverage` / `ScopeCoverageProjector` | 对应结果模型（`DecisionBatchResult`/`DecisionOutcome`、`ResourceListResult`、`ScopeResult`/`ScopeGroup`、`RawFactsResult`、`AdmissionCheckResult`/`AdmissionCandidatesResult`）；四态分组在 `ScopeAndResourceExecutor` 内完成（T-ACCESS-173 删除） |
| `ConfigManageController` / `ConfigManageService`  | 已拆分为 TypeDefinitionController + TypeDefinitionAppService |
| `ConfigController` / `ConfigAppService(Impl)` / `ConfigUpdateReq` / `ConfigResp` | 已随 admin `/config` 入口退役删除（T-ACCESS-037，system_config 单入口 `/api/perm/system-config`） |
| `*ManageService` / `*ManageServiceImpl`（旧命名） | 已重命名为 `*AppService` / `*AppServiceImpl`                 |
| `*ManageController`（旧命名）                     | 已重命名为 `*Controller`                                     |
| `ConditionEvalUtils`（旧 JSON 条件解释器）        | 已随 T-ACCESS-175 切 CEL 删除，取代为 `perm-common` `CelConditionRuntime` |
| `GatewayPushableRules`（旧 JSON 可下发规则容器）  | 已随 T-ACCESS-175 删除                                       |
| `PermEvalContext`（旧条件评估上下文）             | 已随 T-ACCESS-175 删除，取代为 `engine.kernel.ConditionEnvironment` |
| `ConditionSource`（旧 MANAGED/INLINE 双轨枚举）   | 已随 T-ACCESS-175 删除（`permission_condition` 单轨公共模板，内联随授权行） |

## 18. 已删除的实体字段（禁止引用）

以下实体类的 `bizDomainId` 字段已删除：

| 实体类                   | 说明                                                                  |
| ------------------------ | --------------------------------------------------------------------- |
| `AbstractRole`           | 角色不再内嵌域归属，通过 `DomainClassifyService` 按资源类型码间接关联 |
| `ResourceEntity`         | 同上                                                                  |
| `TypeDefinition`         | 同上                                                                  |
| `ResourceApiMapping`     | 同上                                                                  |
| `PermissionConflictRule` | 同上                                                                  |

域分类通过 `biz_domain.classification_declared` 与 `biz_domain_resource_type` 逻辑关系表实现（T-ACCESS-169 取代原 `domain_config`），参见 §9。

## 19. AI 代码生成检查清单

在权限面能力包/引擎生成或修改代码时，**必须**逐项检查：

### 编码前检查

| # | 检查点 | 参考 |
|---|--------|------|
| 1 | 是否有可复用的 DomainService 方法？ | §6 批量实体加载、§8 同层横向调用边界 |
| 2 | 命名是否符合分层规范？ | §3 命名规范 |
| 3 | 是否引用了已删除的类？ | §17 已删除的类 |
| 4 | 是否引用了已删除的实体字段（如 `bizDomainId`）？ | §18 已删除的实体字段 |
| 5 | 批量操作是否使用 Mapper 批量方法（禁止循环单条）？ | §6 批量实体加载、§10 类型解析 |
| 6 | 权限判定是否走判定面门面 `QueryGate`（四个显式入口 `hasPermissionByCode`/`getDeniedResourceCodes`/`hasPermissionByEntityId`/`getDeniedEntityIds`；清单/范围/原始行/准入面调用对应执行器入口，不新增「读哪里、评不评」开关）？ | §2 权限查询铁律 |

### 编码后检查

| # | 检查点 | 参考 |
|---|--------|------|
| 7 | 事务边界是否在 AppService 声明？ | §5 事务边界 |
| 8 | 异常类型是否正确（BizException / SystemException / SecurityException）？ | §2 异常边界 |
| 9 | 租户侧是否零 `@OperationLog` 标注、留痕是否走结构化 WARN 日志而非审计表？ | §7 操作日志 |
| 10 | 缓存失效是否绑定事务提交后执行（`evictAfterCommit`）？ | §5 事务边界 |
| 11 | 同层横向调用是否合规（无循环依赖、不重复实现被复用逻辑、能力包 Mapper 边界不新增直读）？ | §8 同层横向调用边界 |
| 12 | 业务域过滤是否通过 `DomainClassifyService`（而非直查 `bizDomainId`）？ | §9 业务域分类 |

### 文档与提交检查

| # | 检查点 | 参考 |
|---|--------|------|
| 13 | 文档使用中文标题和描述 | 项目约定 |
| 14 | Commit message 格式：`<type>(<scope>): <中文描述>` | Conventional Commits |
| 15 | 提交前按 AGENTS.md 测试运行纪律选轨道验证（日常 `-DskipTestcontainers=true` 单测轨道；收口全量 `-T 1C` 含 E2E；上游 API 变更先 `mvn install -pl <上游模块> -DskipTests`） | 提交前验证要求 |

### 过度设计警示

生成代码时避免以下倾向：

| 倾向 | 替代做法 |
|------|----------|
| 过度抽象（多余接口/策略类） | 保持扁平，必要时才分层 |
| 多层继承 | 优先接口 + 单实现 |
| 过多策略类 | 统一入口替代（如 QueryGate） |
| 过度泛型 | 具体类型优先 |
| DDD 重架构轻实效 | 渐进式重构，Revert 不合适的模块 |
