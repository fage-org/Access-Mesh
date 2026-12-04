---
doc_type: task
id: T-ACCESS-157
title: 投影初始化与公共设施职责核查
status: cancelled
plan: docs/archive/2026-12-04/architecture-boundary-remediation-plan.md
domain: cross-service
design_refs:
  - docs/design/access-service-architecture.md
  - docs/design/access-service-capability-structure.md
  - docs/design/project-rules.md
depends_on: []
acceptance:
  - "取消结论已回写计划与看板，下游依赖已在看板依赖告警登记。"
design_writeback:
  required: false
  status: done
last_updated: 2026-12-03
---

## 背景

来源：原报告（外评快照按定规不入库） §二 common、§三.14/15/18、§七保留机制；覆盖定位见[范围映射](evidence/architecture-boundary-remediation/scope-map.md)。基线为 `44e5b03e2`，原报告的推测与测试声明不自动作为本任务已完成证据。

同库投影、固定图初始化、公共缓存/事务锁/任务租约/attempt fencing 有真实消费者；common 与 infrastructure 职责广，但原报告未证明需要新模块。

## 范围

本任务取消，不再执行核查。取消前原定的核查范围（未执行）：核对本地投影门面委托、初始化/启动校验/存量升级边界、横向服务凭证生命周期及公共能力真实复用，定位重复表达或跨边界业务决策。核查跨边界业务决策时含授权计划内的墓碑孪生行守卫（`PermissionGrantPlanDomainServiceImpl.assertNotTombstonedSeedIdentity` 引用 bootstrap 包常量；T-PERM-119 核查转出）。

## 当前口径

2026-12-03 用户决定取消本卡：项目计划与演进方向将依据新的审计报告重新制定，原报告对应的核查不再执行。本卡承载的原报告条目仍可在[范围映射](evidence/architecture-boundary-remediation/scope-map.md)定位，重订计划前没有责任任务。T-PERM-119 转入本卡的墓碑孪生行守卫核查未执行，随卡取消不再有载体。编号保留，卡随所属计划归档。

## 验收对照

- [x] 取消结论已回写计划与看板，下游依赖已在看板依赖告警登记。

## 非目标 / 遗留

不能把本卡编号重新用于其他核查或实现工作。
