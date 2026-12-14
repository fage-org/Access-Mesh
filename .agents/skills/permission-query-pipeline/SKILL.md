---
name: permission-query-pipeline
description: >-
  统一权限查询引擎规范（共享内核 + 三执行器）。
  TRIGGER when: 涉及 QueryGate、DecisionExecutor、ScopeAndResourceExecutor、AdmissionExecutor、权限查询、
  权限校验、OperationCode、ResourceTypeCode、批量权限检查、validate、hasPermission、getDeniedIds、
  CEL 条件表达式（CelConditionRuntime、cidrMatch、公共条件模板与授权行内联条件）的编译、预载与求值；
  准入快照候选的条件身份（conditionKind / conditionExpression）与网关本地 CEL 求值（T-ACCESS-176）；
  准入快照两层端点（interface-admission-routes / interface-admission-candidates）、准入路由路径模式与
  AdmissionRouteTable 路由匹配（T-ACCESS-181）。
origin: project
metadata:
  project: AccessMesh
  version: "9.2.0"
---

# 统一权限查询引擎规范

> **现行形态（T-ACCESS-173）**：权限查询 = 共享内核（`engine.kernel`）＋ 三个语义专用执行器
> （`engine.executor`）；`engine.query` 只保留判定面薄门面 `QueryGate`。旧 `PermQueryEngine` 与四旧 DTO
> （`PermQuery`/`PermResult`/`PermBatchQuery`/`PermBatchResult`）、`TargetMode`、`ResolveContext`
> （T-PERM-092）与单入口混批协议壳 `QueryExecutionEngine.execute(QueryRequest)`（及其
> `QueryRequest`/`QueryItem`/`OutputSpec`/`ReadOptions` 等，T-ACCESS-173）均已删除；X04 退役锁=
> `QueryBoundaryArchitectureTest`（主源码再现即红）。
> check 族 `inheritMode` 线格式解析收编于 `PermissionCheckAppServiceImpl.inheritClosureOf`。

## 核心组件

| 组件 | 职责 | 使用场景 |
|------|------|---------|
| `QueryGate` | 判定面薄门面：`hasPermissionByCode` / `hasPermissionByEntityId` / `getDeniedResourceCodes` / `getDeniedEntityIds`（T-PERM-089） | 管理面单点门禁与批量拒绝集合的唯一入口 |
| `DecisionExecutor` | `check(DecisionRequest)`：主体能否对目标做操作（授权行精确查库，条件与权限互斥都评估） | check/batchCheck 适配层与 `QueryGate` |
| `ScopeAndResourceExecutor` | `listAccessibleResources` 可访问资源清单（固定读快照）/ `queryScopes` 主资源上下文下的数据范围（父权限判定与范围授权同源读取）/ `listRawFacts` 不评估的原始授权行（读取来源必须显式给出） | query-resources、权限码与菜单派生、query-scopes、转授校验 |
| `AdmissionExecutor` | `checkAdmission` 在线操作准入 / `collectCandidates` 准入候选分支（网关快照） | interface-admission 族 |
| `EngineKernel` | 三执行器共用：结构校验 → 运行态（单时钟、请求内记忆、预算观测）→ 主体解析（有效角色＋角色互斥）→ 执行体 → 证据与指标收尾；查询侧缓存读取全部经内核 | 只经执行器间接使用，业务代码不直接注入 |
| `OperationCode` | 操作码常量（CREATE/MANAGE/DELETE等） | 业务层权限校验参数 |
| `ResourceTypeCode` | 资源类型常量（ROLE/USER/SERVICE等） | 业务层权限校验参数 |

## 业务层 API（Service Impl 使用）

> **门禁主体契约（T-ORG-001 统一后）**：操作者 ID 即主体 ID
> （`operatorId = abstract_user.id = sys_user.id`），直接传给 queryGate 门禁，无任何运行时 ID 空间转换层。

```java
// 注入 QueryGate（T-PERM-089）
private final QueryGate queryGate;

// 统一主体 ID：operatorId 直接用于门禁/自查/委托链

// —— 业务编码轨（对外；USER/ROLE 等业务对象门禁与跨服务 SDK 统一使用）——
// resource_entity(USER).code = subjectId、resource_entity(ROLE).code = roleId（architecture §12.3）

// 非抛出检查（返回 boolean；code 传 null/空白 = 类型级校验）
boolean allowed = queryGate.hasPermissionByCode(tenantId, subjectId,
    ResourceTypeCode.ROLE, String.valueOf(roleId), OperationCode.MANAGE);

// 获取被拒绝的业务编码集合（批量非抛出；门面纯查询，异常由调用方显式抛出）
Set<String> denied = queryGate.getDeniedResourceCodes(tenantId, subjectId,
    ResourceTypeCode.DOMAIN, domainCodes, OperationCode.VIEW);
if (!denied.isEmpty()) {
    throw new SecurityException("Permission denied: ...");
}

// —— entityId 轨（仅已完成解析的调用方：资源树、API 映射等 resource_entity 管理链路）——

boolean ok = queryGate.hasPermissionByEntityId(tenantId, subjectId,
    ResourceTypeCode.RESOURCE, resourceEntityId, OperationCode.MANAGE);

Set<Long> deniedEntityIds = queryGate.getDeniedEntityIds(tenantId, subjectId,
    ResourceTypeCode.RESOURCE, resourceEntityIds, OperationCode.DELETE);
```

> **门面评估口径（T-PERM-089）**：实例目标先判类型级授权再判实例授权（整类授权覆盖任意实例）、
> 判定面继承开（授父覆盖子）；clientIp 自动装配（无请求上下文时 IP 类条件 fail-closed）。
> 门面纯查询不抛 `SecurityException`——管理轨 AppService（auth/menu/user/org/platform 管理入口与 role 包 `UserRoleQueryAppService` 读聚合）经引擎门面 `AdminPermissionValidator`（`checkTypeLevel` / `checkInstanceLevel` / `checkBatchInstanceLevel`）抛出；权限轨 AppService（角色/主体/授权/资源/类型/条件等管理入口）显式 `if-throw`——按调用入口的轨道分，不按能力包分（role 包内两轨并存）。

## 执行器直连面（引擎 AppService / DomainService 适配层）

新业务代码一律走 `QueryGate`；下列直连只属于既有的引擎适配层，新增直连入口须先确认没有可复用入口。

```java
// check / batchCheck — PermissionCheckAppServiceImpl 适配层
// check：空白 resourceCode 归一为类型级目标；有编码 → 实例目标（inheritMode PARENT/BOTH → inheritAncestors）
DecisionBatchResult result = decisions.check(new DecisionRequest(tenantId, new User(userId),
    callerContext(req.context()), List.of(target)));
return PermResultUtils.toAuthCheckResp(result.outcome(CHECK_KEY));

// batchCheck：多个独立目标一次判定请求（目标键=输入下标，原序/重复项天然对齐；禁循环 N 次调用）
// 拒绝原因词表（NO_ROLE/NO_PERMISSION/CONDITION_NOT_MET/PERMISSION_CONFLICT/
// DEPENDENT_NOT_IN_PARENT_CONTEXT/RESOURCE_NOT_IN_PARENT_CONTEXT）与 DenyReason 枚举 1:1（.name() 输出）

// 可访问资源清单 — query-resources / effective-permission-codes / 菜单派生
// （固定读 ROLE_PERM_SNAPSHOT、完整评估；expansion=includeChildren/includeInherited → CHILDREN/PARENTS/BOTH/NONE）
ResourceListResult listed = scopes.listAccessibleResources(
    new ResourceListRequest(tenantId, new User(userId), CallerContext.fromCallerMap(req.context()), expansion));

// 数据范围 — query-scopes（父对象存在性预检查在外层：resolveResourceId 落空 → OBJECT_KEY_NOT_FOUND）
// 端点固定 ReadMode.CACHED_SNAPSHOT：父权限判定与范围授权读同一份快照；撤权经 afterCommit 失效传播，
// 广播丢失时最长一个快照 TTL（10s）内仍可能读到旧范围。NO_ROLE/NO_PERMISSION → 顶层 reason="NO_PERMISSION"
ScopeResult scoped = scopes.queryScopes(new ScopeRequest(tenantId, new User(userId),
    CallerContext.fromCallerMap(req.context()), parent, requirements, ReadMode.CACHED_SNAPSHOT));
// scoped.groups() 即四态分组（DENIED/EMPTY/ALL/INSTANCE），AppService 只做线格式平移

// 转授校验 — 授权传递检查（canGrant；读原始授权行、不评估，ReadMode.FRESH_DB 保证写校验面新鲜度；
// 操作定义装载留领域侧〔2026-09-27 拍板〕）
boolean canGrant = permissionGrantDomainService.canGrantPermission(
  tenantId, subjectId, resourceTypeCode, resourceCode, codeType, operationCode, scopeAll, domainCode
);
// 结果键 = GrantCheckKey 元组本身（T-PERM-096；旧 Map<String,...> 拼接键有碰撞对已退役）
Map<PermissionGrantDomainService.GrantCheckKey, PermissionGrantDomainService.GrantCheckResult> results =
  permissionGrantDomainService.checkCanGrant(tenantId, subjectId, permissions, domainCode);
```

退化输入定案（2026-09-27 用户拍板）：resourceCode 空白串归一类型级目标；
context 顶层 evaluatedAt/timestamp 保留键由 CallerContext 结构拒绝（400 VALIDATION_FAILED），clientIp 提取不受影响。

## 引擎执行管线

```
EngineKernel.execute（三执行器共用）
  结构校验（零权限 I/O） → RunContext（固定评估时刻 + 请求内记忆 + 观测预算） → 调用方上下文边界
  → 主体解析（User→有效角色＋角色互斥双删 / Roles 直供）
  → 执行体：
      判定    操作解析 → 关系核验 → TYPE_GRANT（整类授权）→ INSTANCE（实例＋祖先闭包）
              每阶段：候选按子句配对还原 → 关系适用性过滤 → depend_on 父绑定 → 条件 → 权限互斥
      清单    整份授权清单 → 条件 → 权限互斥 → 展示投影/有效操作投影/描述块
      范围    整份授权清单 → 父权限判定（同一份清单）→ 父绑定 → 关系过滤 → 条件 → 权限互斥 → 四态分组
      准入    要求解析（配置故障 20071 优先于 NO_ROLE）→ 候选装载 → 子行核父结构 → 评估本行条件/只核条件状态
  → 收尾：冲突证据一次受控输出（ConflictEvidence：execution＋item＋stage＋ruleRef）→ 观测摘要 → 终态指标
（设计：docs/design/engine/implementation.md §3；落地口径：docs/design/iam-architecture-refactoring-design.md §3）
```

**读取与评估在入口上焊死**：清单固定读快照并完整评估；范围由调用方给出 `ReadMode`（端点固定快照）；原始行不评估、`ReadMode` 必须显式给出（转授校验固定 `FRESH_DB`）；判定与准入的授权行精确查库、不经快照。**不要给执行器加「读哪里、评不评」的开关**——这是混批协议壳被取代的原因。

操作准入（T-ACCESS-057）：准入要求的操作定义不存在即配置故障（20071），该校验先于「无角色」短路；候选按角色的整类与实例原行一次装载（`OperationCatalog.covering`，蕴含边传递闭包，T-ACCESS-172 去位掩码）；子行只批量核父结构，标 CONTEXT_DEFERRED，不评父条件；PERM_MUTEX 固定延后业务。在线评本行条件并可存在性短路；候选收集只核条件可用状态、排除坏条件、完整保留有效条件身份而不按当前环境过滤，并随结果携带带条件行的编译结果（授权行 ID → 编译结果，`AdmissionCandidatesResult.conditions`）。条件是 CEL 表达式（T-ACCESS-175）：公共条件模板按条件 ID 经条件会话预载（请求级共享读令牌，同一条规则一次执行至多回源一次），授权行内联条件取行上表达式、编译结果请求级记忆；两者都在条件阶段评估，引用未绑定变量（如没有请求上下文时的 `request.ip`）的条件不通过。禁止从清单结果推导准入候选；可进入（MAY_ENTER）恒要求最终检查。**准入快照候选的显式条件身份（T-ACCESS-176）**：装配器按「type-operation＋条件身份＋候选类别」归并，每个候选输出 `conditionKind`（`UNCONDITIONAL` / `MANAGED` / `INLINE` / `CONTEXT_DEFERRED`）与 `conditionExpression`（可下发内联条件按规范化文本去重，不可下发内联条件同要求同类别合为一条回源分支），候选快照顶层单源携带 `conditionTimeZone`（部署级条件时区，网关不另配）；公共条件或内联条件存在时不得输出 `UNCONDITIONAL`（标志声称带条件而两列为空、条件不可用的行仍按带条件分支输出）；只引用 `request.*` 的条件才下发规范化文本（取编译结果的可下发属性），引用主体或资源变量的条件不下发。网关按 `conditionKind` 分流：带文本的本地求值（通过放行；未通过或求值失败按不通过，不回源），不带文本与上下文子行回源，`conditionKind` 缺失或未知、或候选快照 `conditionTimeZone` 缺失或非法按配置故障；**不得以 `conditionId == null` 判定无条件放行**（内联条件的 `conditionId` 也为 null）。端点：`POST /api/access/auth/interface-admission`（在线判定，PermissionAdmissionAppService）与网关消费的两层快照 `interface-admission-routes`（服务路由表，请求只有 `serviceCode`）、`interface-admission-candidates`（用户准入候选，请求为 `subjectTypeCode` / `subjectExternalId` / `serviceCode`）。两层协议 `schemaVersion = 4`，网关只认 4；构建带 configGeneration 前后自一致校验（至多三次）与服务启用状态终检，网关本地判定走 InterfaceAdmissionMatcher 四态。**准入路由的路径模式与匹配（T-ACCESS-181）**：`pathPattern` 只接受「规范化精确路径」与「规范化前缀加尾部 `/**`」，其余写法在保存入口 `ApiMappingWriteDomainServiceImpl.saveAll` 拒绝（20071）；匹配只走 `perm-common` 的 `AdmissionRouteTable`（精确路径 `HashMap` 加预编译 `PathPattern`），输入必须是共享 `normalizedPath` 的结果，取同一请求的全部命中后由调用方裁决（无命中拒绝，多命中且要求不同按配置故障）——网关本地判定与在线判定共用这一份实现，不得改用 `AntPathMatcher`，也不得拿未规范化的请求路径比较。更早的 check-interface / interface-snapshot 端点、专用 DTO 与装配器已删除（T-ACCESS-062），合并快照端点 `interface-admission-snapshot` 及其 DTO 已由两层端点取代（T-ACCESS-181）；服务不再提供模式配置，API 类型只登记、不授权。

**判定/展示两语义拆分**：判定面继承（`DecisionTarget.inheritAncestors`，查询前目标∪同类型祖先链，改变 allowed/denied）≠ 展示面展开（`ResourceListRequest.expansion`，查询后为保留事实派生 PARENT/CHILD 展示行，对外 `grantSource=INHERITED`，不改变判定）。**角色互斥经 User 主体在共享内核主体解析阶段统一过滤**（T-PERM-075 共同判定语义，三个执行器同源；写守卫看原始持有窗口经 `SubjectDomainService.batchResolveRawHoldings`，不经此入口）。

## 工具类

| 工具类 | 方法 | 用途 |
|--------|------|------|
| `PermResultUtils` | `toAuthCheckResp(DecisionOutcome)` | 单项判定→AuthCheckResp（纯转换，T-PERM-089） |
| `OperationCatalog`（engine.kernel） | `covers(grantedId, targetId)` | 操作覆盖检查：沿同类型蕴含边传递闭包（T-ACCESS-172 取代位掩码 `OperationPermissionUtils`） |
| `OperationCatalog` | `covering(targetId)` | 能命中目标操作的全部操作 ID（含自身），按操作 ID 精确查授权行 |
| `OperationCatalog` | `byType` / `of` | 按资源类型在请求内装载目录（不缓存）；出边目标不在目录内时该边不参与闭包 |
| `CelConditionRuntime`（perm-common `cel` 包） | `compile()` / `evaluate()` / `passes()` | CEL 条件编译（校验、规范化、SHA-256、可下发静态分析）与求值；自定义函数 `cidrMatch(ip, cidrList)` 做字节级网段匹配（T-ACCESS-175 取代旧 JSON 规则求值）。网关 `InterfaceAdmissionMatcher` 注入同一份运行时做本地求值（T-ACCESS-176），两端变量声明集与 `cidrMatch` 实现同源 |

## 常量类

### OperationCode（操作码）

```java
OperationCode.CREATE      // 创建
OperationCode.VIEW        // 查看
OperationCode.MANAGE      // 管理
OperationCode.UPDATE      // 更新
OperationCode.DELETE      // 删除
OperationCode.SYNC        // 同步
OperationCode.MANAGE_API_MAPPING // API映射管理
OperationCode.SYNC_INTERFACE     // 接口同步
```

### ResourceTypeCode（资源类型）

```java
ResourceTypeCode.ROLE              // 角色
ResourceTypeCode.USER              // 用户
ResourceTypeCode.SERVICE           // 服务
ResourceTypeCode.DOMAIN            // 业务域
ResourceTypeCode.TYPE_DEFINITION   // 类型定义
ResourceTypeCode.SYSTEM_CONFIG     // 系统配置
ResourceTypeCode.API               // API接口
```

## 禁止事项

- ❌ 禁止使用 `ResourcePermissionValidator`（已删除）— 使用 `QueryGate`
- ❌ 禁止使用 `OperationType` 枚举（已删除）— 使用 `OperationCode`
- ❌ 禁止使用 `ResourcePermissionStrategy`（已删除）— ID转换由 Engine 内部处理
- ❌ 禁止引用/恢复 `PermQueryEngine`、`PermQuery`、`PermResult`、`PermBatchQuery`、`PermBatchResult`、`TargetMode`、`ResolveContext`（T-PERM-092 删除），以及 `QueryExecutionEngine`、`QueryRequest`、`QueryItem`、`OutputSpec`、`ReadOptions`、`ListGrantRead`、`DecisionResult`、`GrantSetResult`、`AdmissionResult`、`ScopeCoverageProjector` 等混批协议壳类型（T-ACCESS-173 删除）——X04 退役锁
- ❌ 禁止直接调 `rolePermMapper.selectListByQuery()` 做权限判定 — 通过 `QueryGate` / 执行器
- ❌ 禁止在 service impl 中写权限查询逻辑 — 通过 `QueryGate` / 执行器
- ❌ 禁止在 `engine.kernel` 之外调用查询侧缓存读取入口（`resolveEffectiveRoles`、`computeRoleMutex`、`openBatchEvaluator`、`openBatchMutexEvaluator`、`batchResolveTypeValuesCached`、`batchResolveTypeCodesCached` 与 `AccessCacheCatalog.ROLE_PERM_SNAPSHOT` 读取；`QueryBoundaryArchitectureTest` 缓存入口锁）
- ❌ 禁止给执行器新增「读取来源/是否评估」开关或把清单结果当判定结果用 — 用途变了就找对应执行器入口
- ❌ 禁止 new `RolePermEntry(...)` — 使用 `RolePermEntryMapper`
- ❌ 禁止私有 `loadResources/loadOperations/loadRoles` — 使用对应 Mapper 批量查询（`selectValidByIds(tenantId, ids)` 等；`EntityBatchLoadDomainService` 已删除勿引用）

## 相关文件

| 文件 | 说明 |
|------|------|
| `engine/query/QueryGate.java` | 判定面薄门面（四方法，T-PERM-089） |
| `engine/executor/DecisionExecutor.java` | 判定执行器 `check(DecisionRequest)` |
| `engine/executor/ScopeAndResourceExecutor.java` | 清单 / 范围 / 原始行执行器 |
| `engine/executor/AdmissionExecutor.java` | 在线准入与准入候选执行器 |
| `engine/kernel/EngineKernel.java` | 共享内核入口（运行态生命周期与组件装配） |
| `engine/EngineConfiguration.java` | 内核一个 Bean、三执行器各一个 Bean 的装配 |
| `engine/util/PermResultUtils.java` | 判定结果→外部响应纯转换 |
| `engine/constant/OperationCode.java` | 操作码常量 |
| `type/enums/ResourceTypeCode.java` | 资源类型常量 |
| `engine/kernel/OperationCatalog.java` | 蕴含边闭包（covers/covering；写入口禁环复用 `wouldFormCycle`） |
| `perm-common` 的 `cn.ac.fage.accessmesh.perm.common.cel.CelConditionRuntime` | CEL 条件编译与求值共享运行时（变量声明集供 access-service 与网关共用） |
| `perm-common` 的 `cn.ac.fage.accessmesh.perm.common.admission.AdmissionRouteTable` | 准入路由表（精确路径表加预编译 `PathPattern`）：路径模式形态校验 `supports` 与取全部命中的 `match`，网关本地判定与 access-service 在线判定共用（T-ACCESS-181） |
| `engine/util/RolePermEntryMapper.java` | 实体→VO（ROLE_PERM_SNAPSHOT 缓存载荷例外保留对象） |
| `engine/service/impl/PermissionAdmissionAppServiceImpl.java` | interface-admission 族端点：在线判定 `interface-admission`（T-ACCESS-059），服务路由表 `interface-admission-routes` 与用户准入候选 `interface-admission-candidates` 两层快照（T-ACCESS-181） |
| `engine/util/InterfaceAdmissionSnapshotAssembler.java` | 准入快照两层构建与候选投影（T-ACCESS-059）：路由要求解析、路由表编译 `compileRouteTable` 与在线判定取命中路由的 `matchedRoutePatterns`（T-ACCESS-181，路径模式不受支持按配置故障 20071）；候选按条件身份＋候选类别归并，输出 `conditionKind` / `conditionExpression` 与候选快照顶层单源 `conditionTimeZone`（T-ACCESS-176）；只消费候选结果里的编译结果，不自编译、不读条件表 |
