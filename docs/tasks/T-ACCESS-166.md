---
doc_type: task
id: T-ACCESS-166
title: 缓存瘦身（移除 L1_L2/RTopic）与 Redis 事务锁有界等待及耗时观测
status: done
plan: docs/plans/iam-architecture-refactoring-plan.md
domain: cross-service
design_refs:
  - docs/design/iam-architecture-refactoring-design.md#s11-2-cache-lock
  - docs/design/redis-transaction-locks.md
  - docs/design/project-rules.md#backend-concurrency
  - docs/design/access-service-architecture.md
depends_on: []
acceptance:
  - "`common` 模块彻底删除 `CombinedL1L2Store`、`RedissonCacheInvalidationBroadcaster`、`CacheInvalidationBroadcaster`、`CacheInvalidationMessage` 及 `CacheMode.L1_L2` 分支与相关自动装配/配置；全平台缓存模型收敛为 `access-service(L2_ONLY)` + `gateway(L1_ONLY)`。"
  - "`RedisTransactionLocks.lock` 改为基于 `tryLockAsync(waitTime, -1, ...)` 的有界等待（默认 8 秒，支持配置；2026-12-05 外评 P2-1 后经用户确认，由「默认 10~15 秒」修订），超时抛出 `common.lock.LockBusyException`（非受检异常，触发 Spring `@Transactional` 完整回滚）；`tryLock` 保持立即返回 `false` 的既有语义；保留中断后释放已得锁的既有契约。"
  - "`access-service` 全局异常处理器将 `LockBusyException` 统一映射为并发繁忙业务错误码与 HTTP 409（或 503）友好响应；`TreeWriteLockSupport` 等全部 `RedisTransactionLocks.lock` 调用方自动受有界等待保护。"
  - "承接原 `T-PERM-127` 纯日志需求：`SubjectDomainServiceImpl.lockUserWrites` 与 `TreeWriteLockSupport.lockTreeWrites` 记录锁等待耗时（`waitMs`）与事务结束时持锁耗时（`holdMs`），同一事务对同一把锁重复获取只记一条；超过可配置阈值 `accessmesh.lock.observe.warn-wait-ms`（默认 1000）/ `warn-hold-ms`（默认 5000）输出 WARN，否则 DEBUG（0 表示不告警），日志失败不改变事务结果。"
  - "同步更新 `dual-layer-cache-framework` 技能双副本（`.agents/skills/` 与 `.claude/skills/`）及 `redis-transaction-locks.md`；`common`、`access-service`、`gateway` 单测轨道与锁超时/中断/耗时观测回归锁全部通过。"
design_writeback:
  required: true
  status: done
last_updated: 2026-12-05
---

## 背景

依据[重构方案 §11.2](../design/iam-architecture-refactoring-design.md#s11-2-cache-lock)：
1. `common` 中的 `CombinedL1L2Store` 与 `RedissonCacheInvalidationBroadcaster` 在当前架构下无生产消费者（`access-service` 目录除 `DICT_TYPES` 外均已收敛 `L2_ONLY`，`gateway` 使用 `L1_ONLY` + 独立 `PermInvalidationSubscriber`），属于零收益维护负担；
2. `RedisTransactionLocks.lock` 原调用无限等待的 `lockAsync().toCompletableFuture().join()`，持锁事务慢或异常滞留时会让并发请求无限阻塞并耗尽 Servlet 线程与数据库连接池；
3. 原暂停卡 [T-PERM-127](../archive/2026-12-04/tasks/T-PERM-127.md) 已取消归档，经用户 2026-12-04 确认，将其纯「锁等待与持锁耗时 WARN/DEBUG 结构化日志」需求并入本卡统筹实现（原卡中依赖租户 `@OperationLog` 的摘要追加部分已作废）。

## 范围

| 模块 / 位置 | 实施前 | 实施结果 |
|---|---|---|
| `common/cache` | 含 `CacheMode.L1_L2`、`CombinedL1L2Store`、`RedissonCacheInvalidationBroadcaster`、`CacheInvalidationBroadcaster`、`CacheInvalidationMessage` 及对应自动装配/配置 | 删除 `L1_L2` 复合存储与 RTopic 广播器；仅保留 `L1_ONLY`、`L2_ONLY`、`CacheService`、`CaffeineLocalCacheStore`、`RedissonBucketStore` 与 `CacheReadToken`。`CacheCatalogEntry.mode` 原缺省落 `L1_L2`，删除后改为必填 |
| `common/lock` | `RedisTransactionLocks.lock` 无限等待 `lockAsync()` | 新增非受检异常 `LockBusyException`；`lock(redis, key, waitTime)` 改用 `tryLockAsync(waitTime, -1, unit)` 有界等待，超时抛 `LockBusyException`；保留 `tryLock` 非阻塞语义与中断释放契约 |
| `access-service` 缓存目录 | `AccessCacheCatalog.DICT_TYPES` 为全平台最后一个 `L1_L2` 目录 | 改 `L2_ONLY`（保留 60 分钟 L2 TTL 与 code），access-service 全册目录一律 L2_ONLY；字典模块本身的删除归 [T-ACCESS-165](T-ACCESS-165.md) |
| `access-service` 锁接入与异常处理 | 无 `LockBusyException` 映射；`TreeWriteLockSupport` 无超时配置；主体锁与树锁无等待/持锁耗时日志 | 新增配置 `LockProperties`（`accessmesh.lock.wait-timeout` 与 `accessmesh.lock.observe.*`）、耗时观测支撑 `LockObserveSupport`、异常映射 `LockBusyExceptionHandler`（HTTP 409 + `11114 LOCK_BUSY`） |
| 技能与文档 | `dual-layer-cache-framework`（双副本）仍记载 `L1_L2`/RTopic；`redis-transaction-locks.md` 仍记载无限等待且无耗时观测 | 同步更新两份 skill 副本、`redis-transaction-locks.md`、`project-rules.md` §9.4 与 §12、服务架构 §17.1/§18.1、契约总册错误码索引与 §2.6、全量同步运维手册、定案入口 |

## 当前口径

- **缓存边界**：仅删除 `L1_L2` 与 `RedissonCacheInvalidationBroadcaster`，保留 `access-service` 到 `gateway` 的既有权限变更发布/订阅通道（`PermInvalidationPublisher` / `PermInvalidationSubscriber`）；不预先引入 L2 TTL 抖动与进程内 single-flight。
- **有界等待契约**：`RedisTransactionLocks.lock` 必须保持 `-1` 租约参数以启用 Redisson Watchdog 自动续期（不改固定租约），仅将等待时间收紧为有界值；线程中断时继续先释放可能已拿到的锁再失败退出。`waitTime` 由调用方显式传入且必须为正值，`common` 不设默认重载、不绑定 Spring 配置——默认值只在 access-service 配置一处。
- **等待上限默认 8 秒，按每把锁各计**：`accessmesh.lock.wait-timeout` 默认 8 秒，须低于前端请求超时（10 秒）并留余量——等满一把锁的请求才能把「请稍后重试」在浏览器超时前送到；调到同值或更长时浏览器必然先超时，用户只看到请求超时提示。同一事务串行取多把树锁的入口不共享预算，最坏累计为上限的 N 倍：组织新建/修改/删除取 3 把，角色全量同步、单角色同步、角色删除、类型定义删除取 2 把。卡面原定「默认 10~15 秒」，2026-12-05 按 claude 外评 P2-1 经用户确认改为 8 秒，不引入请求级共享等待预算（理由见[锁规范](../design/redis-transaction-locks.md#lock-wait-bound)）。
- **超时映射取 HTTP 409**：锁竞争是调用方稍后重试即可恢复的并发冲突，不是服务故障，不落 5xx（不计入服务错误率告警）。对外错误码 `AccessErrorCode.LOCK_BUSY(11114)` 落管理段 `111xx`、紧邻同为「请稍后重试」的 `TENANT_GATE_NOT_READY(11113)`；树写锁同时保护管理面与权限面入口，属跨面通用拒绝。Redis 取锁的技术失败不走该映射，仍为 500 + 系统错误码；密码重置的非等待锁冲突维持 HTTP 200 + `10015`。
- **有界等待的范围**：只覆盖公共 Redis 事务锁的等待式获取，当前唯一调用方是 `TreeWriteLockSupport`。主体锁 `SubjectDomainService.lockUserWrites` 是 PostgreSQL 事务咨询锁，不在本卡机制内，仍按原口径排队（T-PERM-117 用户确认维持租户级主体锁）。
- **行为变化**：排在长持锁事务（如全量同步）之后的树写请求，单把锁等待超过上限即被拒绝（此前会一直排队直到成功）。「页面超时后服务端仍会执行并提交」的情况有两种：等主体锁的请求（无等待上限，同步结束后仍会执行）；串行取多把树锁、累计等待或临近上限才取到锁的请求（浏览器 10 秒超时后服务端仍可能提交，须回页面核对结果）。
- **耗时观测日志口径**（承接原 `T-PERM-127` 纯日志部分）：
  - 字段：`lock`（`subject` 或 `tree:{key}`）、`tenantId`、`requestId`、`waitMs` / `holdMs`、`outcome`（`COMMIT` / `ROLLBACK` / `UNKNOWN`），单行结构化输出，不记录业务数据；`requestId` 取自请求上下文，非 HTTP 线程如实为 null；
  - 同一事务对同一把锁重复获取只记录一次等待与一次持锁（实际取锁/解锁配平不变）；去重作用域随事务绑定，挂起/恢复/结束对应处理，登记失败即撤回（线程池线程复用，残留会让后续事务的首次获取漏记）；
  - 阈值配置 `accessmesh.lock.observe.warn-wait-ms`（默认 1000）、`warn-hold-ms`（默认 5000），`0` 表示不告警，负值启动失败；日志异常只告警不改变事务结果。
- **上游 SNAPSHOT 刷新**：本卡改动 `common`，下游编译/测试前已执行 `mvn install -pl common -DskipTests`。
- **时序测试禁裸 sleep**：锁超时与并发占用测试使用确定性同步原语（`CountDownLatch` 持锁 + 短等待上限 200ms），未使用裸 sleep 余量。

## 验收对照

- [x] `common` 模块彻底删除 `CombinedL1L2Store`、`RedissonCacheInvalidationBroadcaster`、`CacheInvalidationBroadcaster`、`CacheInvalidationMessage` 及 `CacheMode.L1_L2` 分支与相关自动装配/配置；全平台缓存模型收敛为 `access-service(L2_ONLY)` + `gateway(L1_ONLY)`。（`CacheAutoConfigurationTest` 锁定 Redisson 可用时不再订阅失效 topic；`AccessCacheCatalogBoundaryTest` 反射精确集锁定 access-service 全册 L2_ONLY）
- [x] `RedisTransactionLocks.lock` 改为基于 `tryLockAsync(waitTime, -1, ...)` 的有界等待（默认 8 秒，支持配置），超时抛出 `common.lock.LockBusyException`（非受检异常，触发 Spring `@Transactional` 完整回滚）；`tryLock` 保持立即返回 `false` 的既有语义；保留中断后释放已得锁的既有契约。（`RedisTransactionLocksTest`；真实 Redis：`TreeCycleHardeningPgIT` 等待耗尽用例、`UserLoginRowLockPgIT` 中断迟到成功用例）
- [x] `access-service` 全局异常处理器将 `LockBusyException` 统一映射为并发繁忙业务错误码与 HTTP 409 友好响应；`TreeWriteLockSupport` 等全部 `RedisTransactionLocks.lock` 调用方自动受有界等待保护。（`LockBusyExceptionHandlerTest`、`TreeWriteLockSupportTest`、`LockPropertiesBindingTest`）
- [x] 承接原 `T-PERM-127` 纯日志需求：`SubjectDomainServiceImpl.lockUserWrites` 与 `TreeWriteLockSupport.lockTreeWrites` 记录锁等待耗时（`waitMs`）与事务结束时持锁耗时（`holdMs`），同一事务对同一把锁重复获取只记一条；超过可配置阈值 `accessmesh.lock.observe.warn-wait-ms`（默认 1000）/ `warn-hold-ms`（默认 5000）输出 WARN，否则 DEBUG（0 表示不告警），日志失败不改变事务结果。（`LockObserveSupportTest`）
- [x] 同步更新 `dual-layer-cache-framework` 技能双副本（`.agents/skills/` 与 `.claude/skills/`）及 `redis-transaction-locks.md`；`common`、`access-service`、`gateway` 单测轨道与锁超时/中断/耗时观测回归锁全部通过。

## 非目标 / 遗留

- 不改动锁的键空间与锁序（`deleteRoles` 补锁顺序调整归阶段二里程碑 2A）。
- 不接入 Micrometer 锁指标，不恢复任何租户 `@OperationLog` 摘要。
- 不为主体锁（PostgreSQL 事务咨询锁）加等待上限。

## 完成记录

实施与验证完成于 2026-12-05。

**回归证据（2026-12-05，外评修订前的代码）**

- 全量收口回归：`mvn -B test -T 1C`（不带 `-DskipE2E` / `-DskipHeavyIT`，13:18–14:01，Reactor 12 个模块全部 SUCCESS）→ BUILD SUCCESS。日志逐模块汇总与各模块 surefire 报告 `TEST-*.xml` 的 `<testcase>` 元素交叉一致，共 3297 项，0 失败 0 错误 0 跳过：access-service 2693（单测 2064 + 容器组 629）、example-service 176、gateway 152、common 126、perm-common 54、e2e 42、perm-client 30、perm-registration 19、sdk-host-probe 4、sdk-host-probe-log4j2 1。heavy 组（`InterfaceAdmissionHeavyPgIT`、`ResourcePublicationHeavyPgIT`）与 e2e 模块均实际执行，日志中无 Docker 环境探测失败与端口占用。
- 单测轨道：`mvn -B clean test -pl access-service,example-service -am -DskipTestcontainers=true` → BUILD SUCCESS；gateway `mvn -B -o test -pl gateway` → BUILD SUCCESS。按 surefire 报告逐用例统计共 2536 项，0 失败 0 跳过：access-service 2064、common 126、example-service 91、gateway 152、perm-common 54、perm-client 30、perm-registration 19。
- 受影响容器组定向：`mvn test -pl access-service -Dtest='TreeCycleHardeningPgIT,UserLoginRowLockPgIT,DualInstanceContainerTest,ResourcePublicationPgIT,SyncFailureAtomicityPgIT' -Dit.forkCount=1` → BUILD SUCCESS，42 项，0 失败 0 跳过。首次按默认双 fork 并行执行时，一个 fork 的 Docker 探测偶发失败，其分到的四个 `@Testcontainers` 类 37 项被静默跳过而构建仍显示成功；该次结果未计入，按[测试规范 §10.2](../../.claude/rules/testing-standards.md#test-tracks) 改单 fork 串行复跑定性（该情形同日补入测试规范）。
- 回归锁强度：`RedisTransactionLocksTest` 做反向变异（固定租约取代 watchdog、超时不抛异常、中断后不释放迟到的锁），access-service 侧做反向变异（去掉 advice 优先级、目录改回本地模式、去掉同锁去重、登记失败不撤回作用域、忽略配置的等待上限），对应用例全部变红后恢复源码。

**外部评审处置（claude 首轮，2026-12-05）**

评审结论 P0 0、P1 0、P2 1、P3 2，判断「需修订」。逐条代码级核实后的处置：

- P2-1（成立）：等待上限按每把锁各计，默认 10s 与前端请求超时同值时浏览器必然先超时，409 送不到浏览器；多把锁串行等待可累计到上限的 N 倍，任务卡原「页面超时后服务端仍会提交只适用于等主体锁的请求」的说法不成立。经用户确认：默认值改为 8 秒，不引入请求级共享等待预算；设计 §11.2、契约 §2.6、服务架构 §17.1/§18.1、锁规范、运维手册与任务卡口径同步修订，`LockPropertiesBindingTest` 新增「默认上限低于前端请求超时」回归锁。评审员列的多锁入口漏了 `RoleManageAppServiceImpl#deleteRoles`，本文口径按程序枚举结果。
- P3-1（机制属实，不适用）：滚动升级期间旧实例的字典本地缓存收不到失效广播。[重构计划](../plans/iam-architecture-refactoring-plan.md)写明项目尚未上线，不存在新旧版本实例并存，不处置。
- P3-2（成立，已修）：服务架构 §17.1 取锁机制句仍写「阻塞获取」；缓存技能把迁移前的复合存储说成「没有实际消费者」。两处措辞已订正，技能双副本保持逐字一致。
- 存量观察（成立，已修）：`OrgWriteAppServiceImpl` 注释自称「全仓唯一多树持锁方」，与角色同步、角色删除、类型定义删除的多锁入口不符，注释已订正，行为不变。
- 专项清单第 7 条的保留意见（不成立）：被删用例 `redisOutage_shouldBypassCacheWithoutException` 走的是已删除的复合存储；保留路径的读失败回源仍由 `CacheEffectiveTtlTest.readFailure_shouldBypassCacheToDbThenBackfillStillBounded` 与 `AuthorizationCacheBypassToDbTest.cacheDown_shouldBypassToDbAndReturnTrustedResult` 锁定。`RedissonBucketStore` 本次未改动，其写失败吞掉在存储层改动前后都没有直接用例，属存量缺口。
- 评审证据限制：评审会话禁用了 PowerShell，未能核对 Redisson 字节码；该点已由本地 `javap` 核对覆盖（等待耗尽以 `false` 正常返回，租约 -1 走续期）。

修订后的验证：

- 单测档：`mvn -B clean test -pl access-service,example-service -am -DskipTestcontainers=true` → BUILD SUCCESS；按 surefire 报告逐用例统计 2385 项，0 失败 0 跳过（access-service 2065、common 126、example-service 91、perm-common 54、perm-client 30、perm-registration 19）。
- 受影响容器组定向：`mvn test -pl access-service -Dtest='TreeCycleHardeningPgIT,UserLoginRowLockPgIT,DualInstanceContainerTest,ResourcePublicationPgIT,SyncFailureAtomicityPgIT' -Dit.forkCount=1` → BUILD SUCCESS，42 项，0 失败 0 跳过。
- 回归锁强度：`LockPropertiesBindingTest` 做反向变异（注解默认值与构造器兜底一并改回 10s；仅构造器兜底改为 10s），`defaultWaitTimeout_shouldStayBelowFrontendRequestTimeout` 均变红，恢复源码并重新编译后复跑通过。
- 未重跑：全量回归（含 e2e 与 heavy）没有在修订后重跑，上一节的全量证据对应外评修订前的代码；修订带来的代码差异只有默认值 8s、Javadoc、一条新测试与一条注释，gateway 未受影响。

**实施中订正的事项**

- 卡面背景称 `access-service` 已全部收敛 `L2_ONLY`，实施时发现 `DICT_TYPES` 仍为 `L1_L2` 且被字典服务真实读写；删除该模式前先把它改为 `L2_ONLY`（共享 L2 删除即全实例可见，语义不降级），否则 access-service 无法编译。
- 原双实例缓存一致性用例 `DualInstanceCacheInvalidationTest` 的跨实例 L1 广播部分随被测代码删除；其中与 L1 无关的证据（L2 回填绝对过期时刻锚定读取起点、租户级 evictAll 只清本命名空间）迁至 `L2OnlyCacheStoreTest` 保留。`DualInstanceContainerTest` 的跨实例用例改为验证共享 L2 的同步失效。
- 观测支撑首版在登记事务结束回调失败时会留下已绑定的线程级作用域，定向测试暴露后改为失败即撤回并补回归锁。

**未确认**

- Nacos 配置中心对新增 `accessmesh.lock.*` 键有无覆盖未核（实施时本机 Nacos 未运行）。
- OWASP 依赖扫描未在本地执行（CI 对应 job 为门禁）。
- 全量同步持树锁期间并发树写被拒绝的真实排队表现只在短等待上限的容器用例上验证，未在生产规模数据上观测。
