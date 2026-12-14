---
doc_type: design
title: 公共 Redis 事务锁与后端并发接入规范
status: adopted
domain: common
last_reviewed: 2026-12-14（T-ACCESS-181：「Gateway 清理代际」改为现行形态——失效标记按租户分片、路由表与候选两层各一个代际，不再有全局代际与同步区，孤立清理与租户级失效按「取快照 → 递增代际 → 删除」丢弃标记，另三条配套约定见该节）；此前 2026-12-12（T-ACCESS-178：「接入与验收」统一资源删除入口一段的盘点口径收窄——波及集与映射行/服务编码的盘点先于首个写入，授权行盘点在门面内先于授权行软删）；此前 2026-12-08（T-ACCESS-172：操作删除、蕴含边 add/remove 纳入 RESOURCE_ENTITY 锁内直查数据库口径，OperationImplicationMapper 读语句加 flushCache="true"）；此前 2026-12-08（T-ACCESS-171：明示例外扩到外部角色同步的删除清理；类型定义删除对全部类型键取 RESOURCE_ENTITY 锁）；此前 2026-12-07（T-ACCESS-171：登记统一资源删除入口的取锁位置，与外部主体同步删除清理「锁先于首次读取」的明示例外）；此前 2026-12-07（T-ACCESS-170：SYS_MENU 退出联合锁序；deleteRoles 的 RESOURCE_ENTITY 锁先于一切 resource_entity 写；用户删除两条路径的取锁要求）；此前 2026-12-06
---

# 公共 Redis 事务锁与后端并发接入规范

> 当前实现已完成，[实施计划](../archive/2026-10-18/backend-concurrency-hardening.md)、[验收记录](../archive/2026-10-18/tasks/evidence/backend-concurrency/verification.md)及[类型身份写入核实](../archive/2026-10-18/tasks/evidence/T-ACCESS-129/verification.md)保存范围和证据。既有树锁、重置锁、数据库租约与接受边界保持；等待式获取的有界等待与耗时观测由 T-ACCESS-166 落地（见[等待上限与耗时观测](#lock-wait-bound)）。

## 适用范围与现状

本文件为生效的项目规范，工程总则入口为[project-rules §9.4](project-rules.md#backend-concurrency)。所有后端模块新增或修改同步 Spring 数据库事务的 Redis 互斥时，必须复用下述公共 API 或委托它的既有业务门面；不得在业务调用方复制获取、续期、释放逻辑。纯数据库原子操作、任务租约/fencing、缓存与进程内同步按各自协议处理。超出本组件支持范围的场景须明确独立的事务与释放协议，不能直接套用本 API。

`common.lock.RedisTransactionLocks` 承担原 access-service helper 的获取结果、事务结束释放与异常/中断清理。业务侧继续决定锁对象、竞争处理和需要保护的读取。提取公共类本身不会修复未参与互斥的写入口、锁前旧快照、MyBatis 一级缓存及整行旧值回写。

现有使用者为 TreeWriteLockSupport（有界等待）和 PasswordResetLockSupport（非等待）；键空间保留，等待式获取的等待上限与超时映射见[等待上限与耗时观测](#lock-wait-bound)。公共模块 Redis/Redisson 依赖保持 optional，不新增自动配置注册，不让 SDK、Gateway 或无 Redis 宿主被迫装配客户端。

<a id="transaction-lock-contract"></a>
## 公共 API 与事务契约

位置：common/src/main/java/cn/ac/fage/accessmesh/common/lock/RedisTransactionLocks.java。

```java
public static void lock(RedissonClient client, String key, Duration waitTime);
public static boolean tryLock(RedissonClient client, String key);
```

两个入口共用私有获取/释放实现，避免 boolean 参数出现在调用处。它们只面向同步 Spring 事务：获取前 actual transaction 与 transaction synchronization 均须有效；业务键在调用前确定，不能拼接未经规整的原始输入。TreeWriteLockSupport/PasswordResetLockSupport 保留为业务门面，common 不引用 access-service 或 perm-common，不定义业务错误码。

- lock 最多等待 waitTime 竞争锁，取锁命令固定为 `tryLockAsync(waitTime, -1, unit)`：等待耗尽仍未取得时抛非受检的 `common.lock.LockBusyException`，事务回滚、不登记释放、不降级为无锁继续。tryLock 仅在竞争失败时返回 false。两种形态下 Redis 故障都以原技术异常上抛，不能伪装成业务竞争或本地无锁继续。
- waitTime 由调用方显式传入且必须为正值（不等待的竞争拒绝用 tryLock 表达）；common 不绑定 Spring 配置，默认值由宿主服务的配置提供（access-service 见[等待上限与耗时观测](#lock-wait-bound)）。
- 租约恒传 -1，复用 watchdog。中断前置拒绝；获取过程中中断则等待异步结果确定（至多 waitTime），若成功先尝试释放，再以保留中断标记的技术异常退出。
- 成功获取后注册 afterCompletion，提交、回滚或未知结果均尝试解锁；注册失败立即清理。解锁等待异步结果，失败记日志，不改写已确定的事务结果。
- 同一同步事务重入沿用现有配平机制。不得把接口用于跨线程持有/释放、Reactive 事务或持锁后在独立 REQUIRES_NEW 事务中重入同 key；这些不在当前支持范围内。
- 不提供 try-with-resources 方法体释放、注解/AOP/SpEL、自动重试、补偿队列、配置化锁目录或多锁自动排序；当前没有调用方需要这些能力。

<a id="lock-wait-bound"></a>
## 等待上限与耗时观测

有界等待（T-ACCESS-166，[重构方案 §11.2](iam-architecture-refactoring-design.md#s11-2-cache-lock)）取代原「树写锁不设等待保险丝」的口径：持锁事务滞留时，并发请求不再无限排队耗尽 Servlet 线程与数据库连接。

- **等待上限（事务级共享总预算）**：同一事务内所有树写锁（`TreeWriteLockSupport`）与主体咨询锁（`SubjectDomainServiceImpl.lockUserWrites`）**共享同一份总等待预算** `accessmesh.lock.wait-timeout`（access-service 配置，默认 8s，须为正数，可被 Nacos 覆盖）。预算仅扣减取锁实际等待耗时（不把锁间业务处理耗时计入等待预算），避免组织写路径串行取 3 把树锁时累计放大为 3 倍（24s）超过浏览器 10s 请求超时。默认值须低于前端请求超时（10s）并留出余量（网关转发、鉴权与返回），等满预算的请求才能把「请稍后重试」送到浏览器；2026-12-06 阶段一评审经用户确认由「每把锁独立计」收敛为「同事务共享等待预算」并覆盖 PG 主体锁。
- **超时对外形态**：`LockBusyException` 由 access-service 的 `LockBusyExceptionHandler` 以高于 common 兜底的优先级映射为 HTTP 409 + `11114 LOCK_BUSY`（[契约总册 §2.6](access-service-api-contract.md#contract-section-2-6)）。锁竞争是调用方稍后重试即可恢复的并发冲突，不落 5xx、不计入服务错误率告警；对外只回友好提示，锁键只进日志。Redis 取锁或数据库非超时类技术失败不走该映射，仍为 500 + 系统错误码。
- **范围**：覆盖公共 Redis 事务锁的等待式获取（树写锁）以及 PostgreSQL 主体事务咨询锁（`SubjectDomainServiceImpl.lockUserWrites`：取锁前经 `SET LOCAL lock_timeout` 写入剩余等待预算毫秒数，取锁成功后立即恢复原 `lock_timeout`，遇 PostgreSQL `55P03` 锁等待超时统一转译为 `LockBusyException`）。全量同步期间的排队表现与分批纪律仍见[运维手册 §1.1](../ops/runbook-full-sync.md#11-规模与分批纪律)。
- **耗时观测**（承接原 T-PERM-127 的纯日志需求）：`SubjectDomainServiceImpl.lockUserWrites` 与 `TreeWriteLockSupport.lockTreeWrites` 取得锁后经 `LockObserveSupport` 记录——
  - 等待耗时 `waitMs`：取锁调用的耗时，取到后立即输出；持锁耗时 `holdMs`：事务内首次取得该锁到事务结束，在事务结束回调里输出，事务结果取自 afterCompletion 状态（`COMMIT` / `ROLLBACK` / 其余 `UNKNOWN`）。
  - 字段为 `lock`（主体锁 `subject`，树锁 `tree:{锁键}`）、`tenantId`、`requestId`、`waitMs` 或 `holdMs`、`outcome`，单行结构化输出，不含业务数据。`requestId` 取自请求上下文，非 HTTP 线程如实为 null。
  - 同一事务对同一把锁重复获取只记一次等待与一次持锁；去重只作用于日志，每次实际获取仍各自登记释放，N 次加锁 N 次解锁的配平不变。
  - 达到阈值输出 WARN、否则 DEBUG；阈值 `accessmesh.lock.observe.warn-wait-ms`（默认 1000）与 `warn-hold-ms`（默认 5000），0 表示该项不告警，负值启动失败。观测自身的失败只告警，不改变取锁结果或事务结果；作用域随事务绑定并在挂起/恢复/结束时对应处理，登记失败即撤回，避免线程池复用线程上残留去重记录。

<a id="lock-integration"></a>
## 业务接入规范

必须先识别共同不变量，再枚举所有写入口与竞争入口。锁从决定写入结果的第一次读取之前开始；必须预读以确定锁对象时，只能把不可变身份用作定位，锁内重新获取业务事实，且该查询必须实际访问数据库。READ_COMMITTED 不会清除 MyBatis 事务内一级缓存；是否使用 flushCache 查询或限定配置须以可失败的真实事务测试验证，不能仅把同一 mapper 方法再调用一次。

更新只写本次请求触达的字段；需要检查多字段组合或维护关联投影时，还须在共同串行边界内读取最新组合。不要用锁掩盖全实体旧值回写。

多锁遵循现有业务顺序：SYS_ORG → ABSTRACT_ROLE → RESOURCE_ENTITY。SYS_MENU 树写锁只保护菜单树自身：菜单不做资源投影（T-ACCESS-170），菜单写事务只持这一把锁、不与其他树锁同事务，因此不在该顺序内。该顺序不是枚举数字或 key 字符串排序。新增 Redis 与 PG 锁的组合必须画出竞争路径，不能在先持 PG 锁后等 Redis 的入口与反向入口之间形成环。

批量操作不得逐项无限扩展锁数量；先论证聚合边界，再决定是否需要单聚合锁。缓存失效继续 afterCommit；公共锁不替代缓存一致性协议。

## 保留的保障与使用选择

| 场景 | 建议机制 | 原因 |
|---|---|---|
| 现有树写/授权物化/发布 | 原树锁门面委托 common | 复用已定案共同锁、锁序及键空间 |
| 三个密码重置入口 | 原非等待门面委托 common | 保持目标账号互斥和10015，不改变提交后交付窗口 |
| 单行状态转换/唯一业务键 | 条件 UPDATE、唯一约束或 UPSERT | 数据库能原子表达时保留持久保障 |
| 删除父记录与新增子记录 | 共同行锁或经确认的聚合 Redis 锁 | 两端都须参与，单改某个入口无效 |
| 普通编辑覆盖未触达字段 | 最小列写；关联组合必要时加共同锁 | 加锁不是请求字段语义的替代品 |
| 任务执行/接管（当前无在用实现：access-service 任务租约已随 T-ACCESS-165 移除） | PG 租约与 attempt fencing | Redis mutex 不能替代旧执行者隔离和执行幂等 |
| 服务凭证签发/退役 | 现有服务行锁 | 保护与数据库事务绑定，已覆盖双方 |
| Gateway 与 SDK 进程内状态 | 原本地同步/代际机制 | 不扩大 Redis 依赖，不阻塞 Reactive 调用线程 |

<a id="lock-verification"></a>
## 接入与验收

资源关系写生命周期（T-ACCESS-146）复用 RESOURCE_ENTITY 边界：资源 single/FULL、类型用途变更与删除、归属/引用应用、删除集合扩展与关系回收均在同一事务持锁；不新增锁键或另一套释放机制。关系批量读取与类型/实体锁内读取显式避开 MyBatis 会话旧值。`ResourceAssociationDomainPgIT` 使用真实提交闸门覆盖竞争绑定、未提交字段发布与主资源删除、未提交引用与类型用途修改；授权提交和失效消费由 T-ACCESS-148 接入同一边界。

统一资源删除入口（`ResourceDeletionDomainService`，T-ACCESS-171）复用 RESOURCE_ENTITY 边界：管理面删除、资源 single `DELETE`、FULL 缺失差异校准、接口同步与服务删除的孤立资源清理都在入口内最先取锁，先于波及集展开的首次读取；服务删除的依赖足迹清理同样先取锁再读编译边。波及集与映射行/服务编码的盘点先于首个写入，授权行盘点在门面内先于授权行软删，授权行只经授权事实门面软删并同事务递增授权版本；调用方已持同一把可重入锁时，入口内重取不改变锁序。

现有公共实现与树写/重置门面迁移已完成，真实 Redis 中断迟到成功、事务提交/回滚、重入和身份键隔离证据保持。新增接入须覆盖相互竞争入口是否共用锁、锁是否持续到真实提交/回滚、锁内读取是否新鲜，以及所选竞争模式和适用异常路径；公共机制已有的证据优先复用，不为每个调用方重复整套底层测试。修复并发缺陷的新增用例必须在旧实现下稳定失败；使用闩锁/提交闸门安排交错，不依靠裸 sleep。等待式接入另须覆盖等待耗尽路径：持锁方以闩锁停在事务内，等待方用短等待上限（100~300ms）取同一把锁，断言抛 `LockBusyException`、持有者的锁未被释放、持有者事务结束后锁恢复可取（先例 `TreeCycleHardeningPgIT`）。数据库行为使用既有 ItInfra，单元模拟不能代替持久化结果。

common API 变化后先 install 刷新上游 SNAPSHOT；各批先定向验证，实施收口执行根 reactor 的 mvn test -T 1C（包含 E2E/heavy），输出整文件保存且运行时不得改源码。实现完成再按代码轨、文档轨独立本地评审；不会自动追加外部评审。

## 边界

Redis 互斥不是数据库提交或外部副作用的强一致证明。原有树锁续期丢失边界、重置提交后交付窗口保持在原适用范围内；新增业务不能自动继承未论证的例外。更强的故障隔离应使用对应数据库约束/条件更新/fencing，不通过任意延长 TTL 声称解决。等待上限只约束排队时长，不改变锁序、键空间与「锁先于首次读取」的要求；排在长事务（如全量同步）之后的树写请求等待耗尽即被拒绝，重试时机由调用方决定。


## 排查来源与处置

本方案由 [T-ACCESS-121](../archive/2026-10-18/tasks/T-ACCESS-121.md) 产出；[原始报告与逐项核实](../archive/2026-10-18/tasks/evidence/T-ACCESS-121/verification.md)基于 8733a51c2 的后端现状。排查项已由关联任务闭合，修复与验收见上述记录。

| 排查级别 | 问题入口 | 当前处理 |
|---|---|---|
| P1 | [Q-083 旧实体回写](../pending-problems.md#q-083) | 请求触达列 + 有效行条件；跨字段与投影放入共同事务守卫 |
| P1 | [Q-084 类型锁后旧缓存](../pending-problems.md#q-084) | 锁内首次解析或明确 fresh Mapper；不把清理 MyBatis 缓存塞进 common 锁 |
| P1 | [Q-085 岗位旧 parent](../pending-problems.md#q-085) | SYS_ORG 锁内批量读取结构，再构造 relation |
| P2 | [Q-086 主体删除与绑定](../pending-problems.md#q-086) | 领域共享主体生命周期协议，覆盖全部新增关系与清理路径 |
| P2 | [Q-087 主体 FULL 旧预载](../pending-problems.md#q-087) | 与主体生命周期同批设计；覆盖 single/FULL/漂移清理，保留版本 CAS |
| P2 | [Q-088 字典父子生命周期](../pending-problems.md#q-088) | 删除检查、创建、改绑共用父类型行锁，批量固定顺序（字典能力已随 T-ACCESS-165 移除，见下节） |
| P2 | [Q-089 Gateway 代际清理](../pending-problems.md#q-089) | 保证清理与 token 校验间不发生代际回退，使用本地同步 |

这些入口已按下述共同协议接入，验收完成与问题关闭由关联任务及验证记录判定；不凭 helper 提取完成关闭缺陷，也不恢复其他暂缓事项。


<a id="write-guards"></a>
## 写入事实与生命周期的共同边界

### 请求字段与有效行

OAuth2 客户端、条件、互斥规则以及类型编辑，在更新前通过 Mapper 的有效行锁查询取得当前事实，持锁至事务结束。查询显式带租户、身份与 delete_flag=0，flushCache=true 保证实际执行；原查询入口保留给只读调用。行锁保护读取后至更新期间的有效性，不能被并发软删除穿过；读到不存在沿用已有业务错误。业务域编辑复用既有域行锁。

通常仅写请求触达列和必要审计字段；显式清空通过 UpdateEntity 记录 NULL。互斥规则的归一字段、条件组合校验及类型的服务端授权根指针使用锁内最新状态，不能仅改 patch 就省掉组合校验的互斥。主体及投影的部分更新在下述共同主体锁内完成，避免事实与投影各自拼接不同时间的值。

### 类型与岗位的读取时机

类型的 selectValidById/selectValidByIds/selectByTypeKeyAndCode/selectByTypeKeyAndCodes 明确清理 MyBatis 会话缓存；类型编辑在所需树锁之后再锁定有效类型行。操作 create/update/remove 与操作蕴含边 add/remove 在 RESOURCE_ENTITY 锁内直接读取类型身份，写入口不使用 TYPE_VALUE/TYPE_CODE 缓存确定目标；`OperationImplicationMapper` 锁内判环与删除守卫查询同样标 `flushCache="true"` 防止命中锁前权限门禁留下的 MyBatis 一级缓存；只读查询仍可使用原解析缓存。所有者指针与授权根变更继续由原事务共同维护。

资源、角色、主体的 single/FULL 同步及管理主体创建，通过 `TypeResolutionService.resolveTypeValueFromDatabase` 确定持久化类型值。该共享入口复用清会话缓存的 Mapper，不读写 TYPE_VALUE；已有业务锁仍由调用方先取得。类型删除提交后的旧读取可能迟到回填缓存，短 TTL 只限制读取陈旧时间，不能修复引用旧 typeValue 的已落库事实，因此这类写入不能使用读取缓存。管理资源创建已消费所有权守卫返回的数据库类型行，操作写入已直接读取类型行，保持原实现；预置不可删除类型的固定图解析不扩大改造。只读类型缓存及其剩余 TTL 协议保留。

主体写入的当前类型读取不改变 user_type 删除的 best-effort 边界：类型删除尚未接入共同主体锁，读到当前类型之后的删除交错仍按[类型生命周期契约](access-service-api-contract.md#type-lifecycle)处理。已完成删除后的旧缓存身份写入不属于该交错，须拒绝或选择同码重建后的当前身份。

岗位成员 assign/remove 在 SYS_ORG 锁内读取最新结构，再构造 relation。批量分配仍批量读取，不引入循环查询。锁前对象不能作为锁内投影写入的 parent 来源。

<a id="subject-lifecycle-lock"></a>
### 主体生命周期与同步

`SubjectDomainService.lockUserWrites` 是共同领域入口，`LocalProjectionDomainService` 仅提供既有跨能力门面的委托。实际 SQL 单源为 `AbstractUserMapper.lockUserWrites`，沿用原管理员连续性锁的 PostgreSQL 事务咨询键 `(106, hashtext(tenantId))`；原 SysUserMapper 注解 SQL 入口删除。查询经 Mapper 执行并清理会话缓存，不能改为不参与 Flex 事务的裸 JdbcTemplate。事务外调用拒绝。取锁受事务级共享等待预算约束（取锁前通过 `SET LOCAL lock_timeout` 限制最大等待，取得后恢复原值，PostgreSQL `55P03` 转译为 `LockBusyException`），取得锁后的等待与持锁耗时经 `LockObserveSupport` 记录（[等待上限与耗时观测](#lock-wait-bound)）。

同一租户的原生主体创建/更新/启停/删除、管理主体创建/更新/删除、用户组织 assign/remove、管理角色成员分配/撤回、主体 single/FULL 同步和 user-role single/FULL 同步共用此边界；已有管理员连续性 begin 委托该入口，资格判定与错误码不变。锁必须先于目标读取、FULL 预载及版本 CAS；FULL 与 single 不会在版本仲裁后继续应用旧预载。绑定与删除持有至事务结束，绑定不能在删除清理后依据旧主体身份补入新关联。初始固定图仍由原开通/初始化隔离机制保护。

复用租户级锁覆盖尚不存在的主体及跨主体 FULL 预载，不只锁当前已存在的 ID。代价是同租户主体写入串行，FULL 期间其他主体写入会等待；本次不增加锁粒度配置。未来细化必须保留不存在目标、全部关系写者和 FULL 漂移清理的共同边界，不能删掉版本 CAS。

2026-11-30 用户确认维持租户级主体锁（T-PERM-117）：主体、角色、成员三个通道的全量同步是低频的对账与初始化动作，真实对接出现排队问题再立项细化，不以现有串行直接认定为吞吐缺陷。执行期间的排队表现与单次条目数上限见[运维手册 §1.1](../ops/runbook-full-sync.md#11-规模与分批纪律)。

联合锁序为 **SYS_ORG → ABSTRACT_ROLE → 主体事务锁 → RESOURCE_ENTITY**，只获取入口需要的部分（SYS_MENU 只保护菜单树自身，不在联合锁序内，T-ACCESS-170）。已有角色删除/sync 的角色树→主体事务锁→资源树顺序保持；角色批量删除（`RoleManageAppServiceImpl.deleteRoles`）的 RESOURCE_ENTITY 锁先于一切 resource_entity 写与授权引用读取，紧随 ABSTRACT_ROLE 锁与主体事务锁之后（T-ACCESS-170 修正）。类型定义删除（`TypeDefinitionAppServiceImpl.deleteTypesByIds`）对全部类型键都取 RESOURCE_ENTITY 锁：类型删除的 TYPE_DEFINITION 投影级联会软删授权行并递增角色授权版本，隶属该锁域；含 role_type 时按 ABSTRACT_ROLE → RESOURCE_ENTITY 的顺序，取锁后重读类型行（T-ACCESS-171，原「纯 user_type/role_type 删除尚未共持该锁」的边界随之关闭）。用户删除的两条路径（本地租户用户 `UserWriteAppServiceImpl.deleteUser`、外部主体 `UserManageAppServiceImpl.deleteUsers`）经统一清理回收目标侧授权，同样在主体事务锁之后、入口内首次读取之前取 RESOURCE_ENTITY 锁，与持该锁的授权写入口互斥（T-ACCESS-170）。原生创建带组织时先取 SYS_ORG，再取得主体锁，不得先写主体再等待组织锁；已持有 RESOURCE_ENTITY 的新入口不得首次反向请求主体锁。外部主体与外部角色的同步删除清理（`AbstractUserSyncAppServiceImpl`、`AbstractRoleSyncAppServiceImpl`：单条 `DELETE` 与全量缺失差异校准）是「锁先于首次读取」的明示例外：待删集确定后才取 RESOURCE_ENTITY 锁，先于清理自身的首个读取与写入（主体同步在主体事务锁之后；角色同步在 ABSTRACT_ROLE 树写锁与主体事务锁之后，角色行的软删先于取锁）；取锁前的主体、角色读取与 UPSERT 写入都在入口已持的锁内完成，授权写入口不改主体行、角色行、绑定与同步元数据，晚取锁不会读到被授权写入口改写的事实；不删除的同步不取这把锁（T-ACCESS-171）。

### 字典父子生命周期

> **已随 T-ACCESS-165 移除（2026-12-06，[重构方案 §11.3](iam-architecture-refactoring-design.md#s11-3-platform-trim)）**：字典类型/字典数据能力连同 `sys_dict_type`/`sys_dict_data` 表作为非 IAM 平台杂项整体删除。本节原述约定——删除类型前按 ID 升序锁定有效父类型再检查字典项、创建/改绑字典项先锁定目标类型、创建显式填写 schema 默认值——及其验收（[T-ACCESS-127](../archive/2026-10-18/tasks/T-ACCESS-127.md)）不再适用，本锚点仅作历史定位。

### Gateway 清理代际

孤立清理要删除某个键的标记（连同其键代际）时，按「取快照 → 递增该租户该层的代际 → 删除」进行，删除只针对快照里的条目并按「键＋标记值」匹配：删除会把缺失的键代际重新解释为 0，不先递增则「标记之前取得 token」的在途回源会重新成为当前代际、把失效之前拉到的旧快照提交回缓存；递增之后才写入的标记不删，它作废的在途回源仍由键代际拦住。清理之前取得的其他在途 token 随之作废，沿既有同截止时间重试一次或 503 路径处理；清理之后取得的 token 正常工作。没有被移除的标记时不递增。租户级失效丢弃整层标记时同样按这个次序。另有三条与之配套、缺一不可：标记代际取自租户内的发号器而不按键自增（标记被清理后按键自增会从头编号，与清理前取得的 token 重合）；取 token 先读层代际、后读键代际；校验先读键代际、后读层代际。标记自 T-ACCESS-181 起按租户分片（`ConcurrentHashMap<Long, TenantEpochState>`），路由表与候选两层各一个代际，没有全局代际与同步区——标记与代际都是原子量，读路径不与任何租户的失效互斥，单租户的租户级清理只影响本租户本层。保留 TTL、回源截止与本地协调，不接入 Redis 事务锁。
