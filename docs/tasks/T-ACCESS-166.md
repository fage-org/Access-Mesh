---
doc_type: task
id: T-ACCESS-166
title: 缓存瘦身（移除 L1_L2/RTopic）与 Redis 事务锁有界等待及耗时观测
status: proposed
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
  - "`RedisTransactionLocks.lock` 改为基于 `tryLockAsync(waitTime, -1, ...)` 的有界等待（默认 10~15 秒，支持配置），超时抛出 `common.lock.LockBusyException`（非受检异常，触发 Spring `@Transactional` 完整回滚）；`tryLock` 保持立即返回 `false` 的既有语义；保留中断后释放已得锁的既有契约。"
  - "`access-service` 全局异常处理器将 `LockBusyException` 统一映射为并发繁忙业务错误码与 HTTP 409（或 503）友好响应；`TreeWriteLockSupport` 等全部 `RedisTransactionLocks.lock` 调用方自动受有界等待保护。"
  - "承接原 `T-PERM-127` 纯日志需求：`SubjectDomainServiceImpl.lockUserWrites` 与 `TreeWriteLockSupport.lockTreeWrites` 记录锁等待耗时（`waitMs`）与事务结束时持锁耗时（`holdMs`），同一事务对同一把锁重复获取只记一条；超过可配置阈值 `accessmesh.lock.observe.warn-wait-ms`（默认 1000）/ `warn-hold-ms`（默认 5000）输出 WARN，否则 DEBUG（0 表示不告警），日志失败不改变事务结果。"
  - "同步更新 `dual-layer-cache-framework` 技能双副本（`.agents/skills/` 与 `.claude/skills/`）及 `redis-transaction-locks.md`；`common`、`access-service`、`gateway` 单测轨道与锁超时/中断/耗时观测回归锁全部通过。"
design_writeback:
  required: true
  status: pending
last_updated: 2026-12-04
---

## 背景

依据[重构方案 §11.2](../design/iam-architecture-refactoring-design.md#s11-2-cache-lock)：
1. `common` 中的 `CombinedL1L2Store` 与 `RedissonCacheInvalidationBroadcaster` 在当前架构下无生产消费者（`access-service` 已全部收敛 `L2_ONLY`，`gateway` 使用 `L1_ONLY` + 独立 `PermInvalidationSubscriber`），属于零收益维护负担；
2. `RedisTransactionLocks.lock` 当前调用无限等待的 `lockAsync().toCompletableFuture().join()`，持锁事务慢或异常滞留时会让并发请求无限阻塞并耗尽 Servlet 线程与数据库连接池；
3. 原暂停卡 [T-PERM-127](../archive/2026-12-04/tasks/T-PERM-127.md) 已取消归档，经用户 2026-12-04 确认，将其纯「锁等待与持锁耗时 WARN/DEBUG 结构化日志」需求并入本卡统筹实现（原卡中依赖租户 `@OperationLog` 的摘要追加部分已作废）。

## 范围

| 模块 / 位置 | 实施前 | 目标 |
|---|---|---|
| `common/cache` | 含 `CacheMode.L1_L2`、`CombinedL1L2Store`、`RedissonCacheInvalidationBroadcaster`、`CacheInvalidationBroadcaster`、`CacheInvalidationMessage` 及对应自动装配/配置 | 删除 `L1_L2` 复合存储与 RTopic 广播器；仅保留 `L1_ONLY`、`L2_ONLY`、`CacheService`、`CaffeineLocalCacheStore`、`RedissonBucketStore` 与 `CacheReadToken` |
| `common/lock` | `RedisTransactionLocks.lock` 无限等待 `lockAsync()` | 新增非受检异常 `LockBusyException`；`lock` 改用 `tryLockAsync(waitTime, -1, ...)` 有界等待（支持传入或配置默认等待时长，默认 10~15 秒），超时抛 `LockBusyException`；保留 `tryLock` 非阻塞语义与中断释放契约 |
| `access-service` 全局异常处理与锁接入 | 无 `LockBusyException` 映射；`TreeWriteLockSupport` 无超时配置；主体锁与树锁无等待/持锁耗时日志 | 映射 `LockBusyException` 为并发繁忙业务错误码 + HTTP 409（或 503）；绑定等待超时配置；在 `SubjectDomainServiceImpl.lockUserWrites` 与 `TreeWriteLockSupport.lockTreeWrites` 落地等待/持锁耗时观测日志与 `accessmesh.lock.observe` 配置 |
| 技能与文档 | `dual-layer-cache-framework`（双副本）仍记载 `L1_L2`/RTopic；`redis-transaction-locks.md` 仍记载无限等待且无耗时观测 | 同步更新两份 skill 副本、`redis-transaction-locks.md` 与 `project-rules.md` §9.4 |

## 当前口径

- **缓存边界**：仅删除 `L1_L2` 与 `RedissonCacheInvalidationBroadcaster`，保留 `access-service` 到 `gateway` 的既有权限变更发布/订阅通道（`PermInvalidationPublisher` / `PermInvalidationSubscriber`）；不预先引入 L2 TTL 抖动与进程内 single-flight。
- **有界等待契约**：`RedisTransactionLocks.lock` 必须保持 `-1` 租约参数以启用 Redisson Watchdog 自动续期（不改固定租约），仅将等待时间收紧为有界值（默认 10~15 秒，可配置）；线程中断时继续先释放可能已拿到的锁再失败退出。
- **耗时观测日志口径**（承接原 `T-PERM-127` 纯日志部分）：
  - 字段：`lock`（`subject` 或 `tree:{key}`）、`tenantId`、`requestId`、`waitMs` / `holdMs`、`outcome`（`COMMIT` / `ROLLBACK` / `UNKNOWN`），单行结构化输出，不记录业务数据；
  - 同一事务对同一把锁重复获取只记录一次等待与一次持锁（实际取锁/解锁配平不变）；
  - 阈值配置 `accessmesh.lock.observe.warn-wait-ms`（默认 1000）、`warn-hold-ms`（默认 5000），`0` 表示不告警；日志异常只吞吐告警不改变事务结果。
- **上游 SNAPSHOT 刷新**：本卡改动 `common` 后，必须执行 `mvn install -pl common -DskipTests` 再编译/测试 `access-service` 与 `gateway`。
- **时序测试禁裸 sleep**：锁超时与并发占用测试须使用确定性同步原语（如 `CountDownLatch` + 短配置超时如 100~300ms），禁止大余量裸 sleep。

## 验收对照

- [ ] `common` 模块彻底删除 `CombinedL1L2Store`、`RedissonCacheInvalidationBroadcaster`、`CacheInvalidationBroadcaster`、`CacheInvalidationMessage` 及 `CacheMode.L1_L2` 分支与相关自动装配/配置；全平台缓存模型收敛为 `access-service(L2_ONLY)` + `gateway(L1_ONLY)`。
- [ ] `RedisTransactionLocks.lock` 改为基于 `tryLockAsync(waitTime, -1, ...)` 的有界等待（默认 10~15 秒，支持配置），超时抛出 `common.lock.LockBusyException`（非受检异常，触发 Spring `@Transactional` 完整回滚）；`tryLock` 保持立即返回 `false` 的既有语义；保留中断后释放已得锁的既有契约。
- [ ] `access-service` 全局异常处理器将 `LockBusyException` 统一映射为并发繁忙业务错误码与 HTTP 409（或 503）友好响应；`TreeWriteLockSupport` 等全部 `RedisTransactionLocks.lock` 调用方自动受有界等待保护。
- [ ] 承接原 `T-PERM-127` 纯日志需求：`SubjectDomainServiceImpl.lockUserWrites` 与 `TreeWriteLockSupport.lockTreeWrites` 记录锁等待耗时（`waitMs`）与事务结束时持锁耗时（`holdMs`），同一事务对同一把锁重复获取只记一条；超过可配置阈值 `accessmesh.lock.observe.warn-wait-ms`（默认 1000）/ `warn-hold-ms`（默认 5000）输出 WARN，否则 DEBUG（0 表示不告警），日志失败不改变事务结果。
- [ ] 同步更新 `dual-layer-cache-framework` 技能双副本（`.agents/skills/` 与 `.claude/skills/`）及 `redis-transaction-locks.md`；`common`、`access-service`、`gateway` 单测轨道与锁超时/中断/耗时观测回归锁全部通过。

## 非目标 / 遗留

- 不改动锁的键空间与锁序（`deleteRoles` 补锁顺序调整归阶段二里程碑 2A）。
- 不接入 Micrometer 锁指标，不恢复任何租户 `@OperationLog` 摘要。
