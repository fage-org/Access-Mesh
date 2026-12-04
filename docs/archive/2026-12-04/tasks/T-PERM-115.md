---
doc_type: task
id: T-PERM-115
title: 内部计算预算改为执行观测日志
status: done
plan: docs/archive/2026-12-04/architecture-boundary-remediation-plan.md
domain: access-service
design_refs:
  - docs/design/access-service-architecture.md#query-observation-boundary
  - docs/design/engine/implementation.md
  - docs/design/access-service-api-contract.md
depends_on:
  - T-PERM-114
acceptance:
  - "旧内部阈值被跨越时不再因这些阈值拒绝，执行结果与无预算基线语义一致。"
  - "上下文/快照边界、DTO 校验、Gateway 截止、继承/互斥/条件/关系核验保持有效。"
  - "正常/失败/大规模日志符合定稿频率且无敏感载荷；保留观测不能改变主查询结果。"
  - "复用 QueryBudgetPgIT、引擎行为及观测测试，改为证明观测与独立边界；只在需证明 SQL/事务时跑 ItInfra 定向组。"
design_writeback:
  required: true
  status: done
last_updated: 2026-11-02
---

## 背景

来源：原报告（外评快照按定规不入库） §一.2、§三.12、§五测试；覆盖定位见[范围映射](evidence/architecture-boundary-remediation/scope-map.md)。基线为 `44e5b03e2`，原报告的推测与测试声明不自动作为本任务已完成证据。

承接已确认的预算简化方向及 T-PERM-114 的实施口径；不再按原报告建议增加授权 SQL 返回上限。

## 范围

撤除已确认的内部规模/时间拒绝路径，接入定稿后的执行摘要日志；清理旧配置、异常包装、输出探测与相关断言，保留独立输入/传输保护及现有阶段指标。

## 当前口径

仅按 T-PERM-114 已定稿规则实施。超过旧阈值继续完整求值并如实观测；数据库/权限读取故障仍整体技术失败，不能静默返回半份事实。不得引入新预算框架、SQL 硬限、全局超时或绕过引擎的快路径。

2026-11-02 实施收口：EngineLimits 观测化（A 组 7 字段 check 移除、Budget 记 items/selections 计数与 triggered 触发集、checkpoint 改 deadline 观测、溢出防御保留）、`outputReadLimit` 与 `exclusiveScope` limit 参数整体移除（DomainService/Mapper/XML 同批）、观测摘要接入 execute finally（单条 DEBUG/超阈单条 WARN 含 triggered、成功/失败各一条、防御吞掉不改结果）、`BUDGET_EXCEEDED` 终态与异常收窄为保留边界、RunState/指标/部署文档 Javadoc 同步。红跑锚点 `should_completeWholeFactsAcrossCandidateObservationLine_whenThresholdExceeded` 在旧实现下抛 `CANDIDATE_PAIRS` 硬拒绝红、新实现绿。单测轨道 1989 项 0 失败；容器 PgIT 定向组 9 类 73 项 0 失败 0 跳过（QueryBudgetPgIT 改写为跨线成功+保留边界 500 两用例、heavy 含）。

权威回写位置：[docs/design/access-service-architecture.md#query-observation-boundary](../../../../docs/design/access-service-architecture.md#query-observation-boundary)（转「已实施」）、[docs/design/engine/implementation.md](../../../../docs/design/engine/implementation.md) §3.11 差异段与实施清单转已实施、[docs/design/access-service-api-contract.md](../../../../docs/design/access-service-api-contract.md) §18.1/§12.6/§25.6 注记转正。

## 验收对照

- [x] 旧内部阈值被跨越时不再因这些阈值拒绝，执行结果与无预算基线语义一致。（EngineLimitsTest 四观测用例 + QueryStagesTest 跨候选观测线逐 item 完整求值 + QueryBudgetPgIT maxItems=1 下 2 项 batch-check 全 200/allowed；红跑锚点旧实现抛 CANDIDATE_PAIRS 硬拒绝红）
- [x] 上下文/快照边界、DTO 校验、Gateway 截止、继承/互斥/条件/关系核验保持有效。（B 组用例零改动保留绿〔CONTEXT_DEPTH/嵌套结构/负数配置、InterfaceAdmissionSnapshotLimitsTest 快照两边界〕；QueryBudgetPgIT 新增保留边界用例深嵌套上下文仍 500+99999；外部 DTO 1000 上限与 Gateway 截止无变更面，关联族 PgIT 10+5 项绿）
- [x] 正常/失败/大规模日志符合定稿频率且无敏感载荷；保留观测不能改变主查询结果。（两个新日志用例：正常执行单条 DEBUG 含 executionId/tenantId/outcome/计数、超阈同次单条 WARN 含 triggered=[GRANT_ROWS] 且无 DEBUG 叠加、doesNotContain resourceCode/permissionId；日志块 try-catch 防御吞掉不改结果；QueryAuditAndTraceTest 收窄用例失败终态=BUDGET_EXCEEDED 仍有摘要路径）
- [x] 复用 QueryBudgetPgIT、引擎行为及观测测试，改为证明观测与独立边界；只在需证明 SQL/事务时跑 ItInfra 定向组。（QueryBudgetPgIT 原位改写两用例真库证明；PgIT 定向组 9 类〔含 heavy InterfaceAdmissionHeavyPgIT〕73 项 0 失败 0 跳过）

## 非目标 / 遗留

不自动启动本计划外暂缓事项。新发现缺陷或范围变化须先核实；有现有任务/问题载体则回链，无载体且暂不可执行才按治理登记。需要增加实现卡时从看板计数器取未占用编号，同步计划与 T-ACCESS-159 的依赖；不以本卡核查结论自动授权实施。

