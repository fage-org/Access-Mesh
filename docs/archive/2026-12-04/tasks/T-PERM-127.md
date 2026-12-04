---
doc_type: task
id: T-PERM-127
title: 锁等待与持锁时长的观测日志
status: cancelled
plan: docs/archive/2026-12-04/architecture-boundary-remediation-plan.md
domain: access-service
design_refs:
  - docs/design/redis-transaction-locks.md
depends_on: []
acceptance:
  - "主体锁与四棵树的写锁在获取处记录等待耗时，在事务结束时记录持锁耗时；同一事务对同一把锁的重复获取只记一条。"
  - "等待或持锁超过阈值时输出 WARN，否则 DEBUG；阈值可配置，0 表示不告警；日志输出失败不改变事务结果。"
  - "全量类入口的操作日志摘要带本次条目数（四个实体全量带 items，依赖清单带 dependencies，接口清单带 interfaces），锁日志带 requestId，两者可以对应。"
  - "锁的键空间、获取时机、释放时机、锁序与业务行为不变；access-service 单测轨道通过。"
design_writeback:
  required: true
  status: pending
last_updated: 2026-12-04
---

## 背景

来源：[T-PERM-117](T-PERM-117.md) 核查，2026-11-30 用户确认「主体锁和树锁都记」。

主体锁是一条不带日志的 `pg_advisory_xact_lock`；树锁经 `RedisTransactionLocks` 获取，只在解锁失败时告警。操作日志的 `costTime` 是入口的总耗时，等待与持锁合在一起。T-PERM-117 实测：主体全量同步 1 万条期间，另一个取主体锁的事务等待了 20–52 秒。这类排队在现有日志里只能看到某个入口总耗时很长，分不清是在排队还是自身慢。

## 范围

| 位置 | 实施前 | 目标 |
|---|---|---|
| `SubjectDomainServiceImpl.lockUserWrites` | 直接调用 Mapper 取锁 | 记录等待耗时；首次取得时登记事务结束回调，记录持锁耗时 |
| `TreeWriteLockSupport.lockTreeWrites` | 直接调用 `RedisTransactionLocks.lock` | 同上，按锁键区分 |
| 新增配置 `accessmesh.lock.observe` | 无 | `warn-wait-ms`（默认 1000）、`warn-hold-ms`（默认 5000） |
| 全量类入口的 `@OperationLog` 摘要 | 只有来源服务或固定文本 | 追加条目数或接口数 |

## 当前口径

2026-12-04 用户确认取消本卡并随[原计划](../architecture-boundary-remediation-plan.md)归档：原卡中全量接口 `@OperationLog` 摘要追加条目数因阶段一移除租户旧审计（[重构方案 §11.1](../../../design/iam-architecture-refactoring-design.md#s11-1-audit-boundary)）作废；原「不加锁超时」前提亦被阶段一 Redis 事务锁有界等待（[重构方案 §11.2](../../../design/iam-architecture-refactoring-design.md#s11-2-cache-lock)）取代。经用户确认，本卡中纯「锁等待与持锁耗时 WARN/DEBUG 结构化日志」需求并入阶段一任务卡 [T-ACCESS-166](../../../tasks/T-ACCESS-166.md) 统筹实施。编号冻结，不再执行。

---

原待审阅口径（历史保留）：

- **记录时机**：等待耗时是取锁调用的耗时，取到后立即输出。持锁耗时是该事务首次取得该锁到事务结束（提交、回滚或结果未知）的时长，在事务结束回调里输出。同一事务内对同一把锁的重复获取不重复记录。树锁按锁键区分，主体锁按租户区分。
- **日志形态**：结构化单行，字段为锁名（`subject` 或 `tree:{key}`）、tenantId、requestId、waitMs 或 holdMs、事务结果（COMMIT / ROLLBACK / UNKNOWN）。不记录业务内容，不逐条数据打日志。
- **级别**：等待不小于 `warn-wait-ms` 或持锁不小于 `warn-hold-ms` 输出 WARN，否则 DEBUG；阈值为 0 表示该项不告警。默认 1000 / 5000 的依据：页面请求超时是 10 秒，等待 1 秒以上操作者能感知；持锁 5 秒以上只有全量同步这类动作会达到。配置绑定沿用 `EngineLimits` 的方式（record 加 `@DefaultValue`），可被 Nacos 覆盖。
- **条目数**（入口与字段逐一对应）：
  - `abstract-user/full-sync`、`abstract-role/full-sync`、`user-role/full-sync`、`resource-entity/full-sync`：摘要追加 `items=<条目数>`，取 `#req.items().size()`。
  - `permission-manifest/full-sync`（`PermissionManifestAppServiceImpl.fullSync`，入参名是 `request`）：摘要追加 `dependencies=<条目数>`，取 `#request.dependencies().size()`。
  - `service-config/sync-v2`（`ServiceSyncAppServiceImpl.syncInterfacesV2`）：载荷是 `groups[].apis`，没有 `dependencies`；接口总数在服务内统计后经 `OperationLogRuntimeContext.setSummary` 写入，摘要追加 `interfaces=<接口数>`。
  摘要列 512 字符、尾部截断的规则不变。
- **去重只作用于日志**：每次实际获取仍调用 common 的取锁与释放，同一事务 N 次加锁 N 次解锁的配平不变；观测只额外登记一个事务结束回调，与 `RedisTransactionLocks` 登记的回调互不影响。事务结果取自 `afterCompletion` 的状态参数。
- **不改动**：锁的键空间、取锁与释放时机、锁序、等待策略（不加超时）、业务行为与错误码。`common` 模块不动，记录落在 access-service 的两个调用点与一个观测支撑类。日志输出失败只影响日志，不改变事务结果。
- 测试落在单测：阈值分级（纯方法）、同一事务重复获取只记一条、事务结束后才输出持锁、摘要含条目数与接口数。日志捕获复用 `QueryAuditAndTraceTest` 的 `RecordingAppender` 写法：log4j-core 在主运行时是 jar，`ListAppender` 不在类路径，测试内自实现 appender。「摘要含条目数」与「重复获取只记一条」在旧实现下失败。真实事务下的回调时机复用公共锁机制已有证据（`TreeCycleHardeningPgIT`、`BackendWriteConcurrencyPgIT`），不新增容器用例。

权威回写位置：[锁规范](../../../../docs/design/redis-transaction-locks.md)，在主体生命周期一节补观测口径，并在业务接入规范写明树锁同样记录。本卡为待审阅的实施稿，卡内细节经用户确认后启动。

## 验收对照

- [ ] 主体锁与四棵树的写锁在获取处记录等待耗时，在事务结束时记录持锁耗时；同一事务对同一把锁的重复获取只记一条。
- [ ] 等待或持锁超过阈值时输出 WARN，否则 DEBUG；阈值可配置，0 表示不告警；日志输出失败不改变事务结果。
- [ ] 全量类入口的操作日志摘要带本次条目数（四个实体全量带 items，依赖清单带 dependencies，接口清单带 interfaces），锁日志带 requestId，两者可以对应。
- [ ] 锁的键空间、获取时机、释放时机、锁序与业务行为不变；access-service 单测轨道通过。

## 非目标 / 遗留

- 不接 Micrometer 指标，不改连接池、超时与锁粒度（T-PERM-117 拍板）。
- 不改全量同步的写入方式与条目数上限。

不自动启动本计划外暂缓事项。新发现缺陷或范围变化须先核实；有现有任务/问题载体则回链，无载体且暂不可执行才按治理登记。需要增加实现卡时从看板计数器取未占用编号，同步计划与 T-ACCESS-159 的依赖；不以本卡结论自动授权其他实施。
