---
doc_type: task
id: T-ADMIN-037
title: 平台公告与文件容量边界核查
status: cancelled
plan: docs/archive/2026-12-04/architecture-boundary-remediation-plan.md
domain: access-service
design_refs:
  - docs/design/access-service-architecture.md
  - docs/design/access-service-api-contract.md
  - docs/design/frontend/file-management.md
depends_on: []
acceptance:
  - "取消结论已回写计划与看板，下游依赖已在看板依赖告警登记。"
design_writeback:
  required: false
  status: done
last_updated: 2026-12-03
---

## 背景

来源：原报告（外评快照按定规不入库） §三.17、§五数据库；覆盖定位见[范围映射](evidence/architecture-boundary-remediation/scope-map.md)。基线为 `44e5b03e2`，原报告的推测与测试声明不自动作为本任务已完成证据。

公告本人查询读取全部可见记录；文件下载整文件 readAllBytes，单文件上限不能限制并发内存。字典锁、任务和有限系统配置均有真实用途，不能当残留删除。

## 范围

本任务取消，不再执行核查。取消前原定的核查范围（未执行）：实证公告积累与文件并发的真实成本、分页/筛选语义、下载响应/权限/失败清理及本地存储单实例前提；核对软删与 JSONB 数据增长，区分已接受范围。

## 当前口径

2026-12-03 用户决定取消本卡：项目计划与演进方向将依据新的审计报告重新制定，原报告对应的核查不再执行。本卡承载的原报告条目仍可在[范围映射](evidence/architecture-boundary-remediation/scope-map.md)定位，重订计划前没有责任任务。编号保留，卡随所属计划归档。

## 验收对照

- [x] 取消结论已回写计划与看板，下游依赖已在看板依赖告警登记。

## 非目标 / 遗留

不能把本卡编号重新用于其他核查或实现工作。
