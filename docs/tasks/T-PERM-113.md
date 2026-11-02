---
doc_type: task
id: T-PERM-113
title: 操作定义读取统一与掩码缓存退役
status: done
plan: docs/plans/architecture-boundary-remediation-plan.md
domain: access-service
design_refs:
  - docs/design/access-service-architecture.md#operation-catalog-consistency
  - docs/design/engine/implementation.md
depends_on: []
acceptance:
  - "请求在修改提交后新建时按新继承掩码判定；旧读取不再污染后续请求。"
  - "明确退役目录的调用、配置、启动校验与测试去向，不删除其他目录保护。"
  - "保留批量装载，无循环单条 SQL；冷/热形态不增加重复目录读取。"
  - "复用 QueryReadSupportTest、QueryReadSupportPgIT、OperationPermissionCacheEvictionPgIT 的独有证据；用确定性闸门覆盖交错，按新语义替换旧缓存约束并回写规范。"
design_writeback:
  required: true
  status: done
last_updated: 2026-11-02
---

## 背景

来源：原报告（外评快照按定规不入库） §一.1、§三.9/12、§七；覆盖定位见[范围映射](evidence/architecture-boundary-remediation/scope-map.md)。基线为 `44e5b03e2`，原报告的推测与测试声明不自动作为本任务已完成证据。

P1：QueryReadSupport.maskOperations 查库后无条件回填，可能越过 OperationAppServiceImpl 的提交后失效。VIEW.bit=2、UPDATE.bit=4、旧 inheritMask=2 改为 0 时，迟到回填可恢复旧覆盖关系。

## 范围

普通判定复用 resolveOperations 已装载的请求内 freshOperations；核对所有缓存读写入口，退役 OPERATION_PERMISSIONS_BY_TYPE、仅服务该目录的失效与配置/序列化约束。按实际依赖清理旧测试，保留顺序修改、并发交错、准入与最终判定一致性的有效证据。

## 当前口径

方案已确认，目标以服务架构对应锚点为准；当前代码尚未交付。请求内记忆维持首次读取语义，不承诺在途请求随提交线性化。公共缓存框架、其他目录及授权快照剩余 TTL 协议保持。缓存技能的 .agents/.claude 双副本在实现时同批更新。

权威回写位置：[docs/design/access-service-architecture.md#operation-catalog-consistency](../../docs/design/access-service-architecture.md#operation-catalog-consistency)、[docs/design/engine/implementation.md](../../docs/design/engine/implementation.md)（均已回写）。本卡属已确认批，2026-11-02 随计划启动并当日收口：普通判定改复用请求内 freshOperations（与 resolveOperations/准入同桶），OPERATION_PERMISSIONS_BY_TYPE 目录及其读取/回填/五处写路径失效/线格式约束整体退役；单测轨道 1987 项 0 失败、受影响容器 PgIT 组 9 类 83 项 0 失败 0 跳过；双轨评审代码轨 P3×4（「9 条目」旧口径与三处「对照对象已退役」现在时残留）直修、文档轨锚点/状态词全仓核对通过、无可裁剪项。核查卡只授权形成证据/方案，具体实现必须由用户确认后另行登记实现卡。现有明确取舍按原范围消费，不重复要求用户决定。

## 验收对照

- [x] 请求在修改提交后新建时按新继承掩码判定；旧读取不再污染后续请求。（OperationPermissionFreshnessPgIT 三场景〔update 掩码撤销/delete 覆盖删除/create 覆盖新增〕真库真链路翻转 + QueryReadSupportPgIT should_loadCurrentDatabaseInNewRun_whenWriteCommitsBetweenRuns〔写提交后新 run 按当前库装载、在途 run 保留装载时点值、两 run 热读零新 prepare〕+ 单测 should_loadNewDefinitionsInNewRun_whenWriteCommitsBetweenRuns；红跑锚点 should_honorFreshCoverageInheritanceInOrdinaryJudgement_withoutCacheInteraction 在旧实现〔缓存版〕下 NoInteractionsWanted 红、新实现绿）
- [x] 明确退役目录的调用、配置、启动校验与测试去向，不删除其他目录保护。（目录条目+operationPermissionsByTypeKey 键构造删除；maskOperations 与 Memory.maskByType 删除；写路径五处 evict 删除〔create/update/deleteOperations、resource_type 预置、type-definition/remove 级联〕；AccessCacheCatalogBoundaryTest 反射精确集改 8 条目双向锁〔目录再现即红〕；PermCacheBoundaryValidator SNAPSHOT_CATALOGS 集合与其余 8 目录零改动）
- [x] 保留批量装载，无循环单条 SQL；冷/热形态不增加重复目录读取。（prepareOperations 复用 resolveOperations 同一 freshOperations 桶——SqlBatches 批量装载，判定/互斥/展示共用一次装载：QueryStagesTest 三处 times(1) 锁 + PgIT 闸门零重复 prepare 断言）
- [x] 复用 QueryReadSupportTest、QueryReadSupportPgIT、OperationPermissionCacheEvictionPgIT 的独有证据；用确定性闸门覆盖交错，按新语义替换旧缓存约束并回写规范。（逐用例核对保留独有证据：请求内快照隔离/按 ID 负记忆不伪装目录行/写后翻转三场景；缓存形态用例退役〔回填载荷/冷目录隔离/负记忆不写共享缓存〕；原 OperationPermissionCacheEvictionPgIT 更名 OperationPermissionFreshnessPgIT 承载同三场景行为锁；规范回写：architecture#operation-catalog-consistency〔已实施〕、engine/implementation §3.9/§5.1/§5.2、契约总册 §25.4 与 type-definition remove 叙事、capability-structure §3 注记、rebuild-runbook 死键行、dual-layer-cache-framework 与 permission-query-pipeline 技能双副本、permission-coding-standards 目录册条目数）

## 非目标 / 遗留

不自动启动本计划外暂缓事项。新发现缺陷或范围变化须先核实；有现有任务/问题载体则回链，无载体且暂不可执行才按治理登记。需要增加实现卡时从看板计数器取未占用编号，同步计划与 T-ACCESS-159 的依赖；不以本卡核查结论自动授权实施。

