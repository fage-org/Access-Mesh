---
doc_type: task
id: T-ACCESS-151
title: 审计饱和与事务连接占用验证
status: done
plan: docs/plans/architecture-boundary-remediation-plan.md
domain: access-service
design_refs:
  - docs/design/access-service-architecture.md
  - docs/design/engine/implementation.md
depends_on: []
acceptance:
  - "记录外层事务资源是否保留、实际提交线程、第二连接等待与恢复结果，区分可达风险和实测故障。"
  - "核对失败告警、去重标记、请求关联与异常隔离；不宣称证据持久必达。"
  - "提交验证证据和方案差异交用户决定；本卡不自动改变审计策略或普通日志可靠性。"
design_writeback:
  required: true
  status: done
last_updated: 2026-11-04
---

## 背景

来源：原报告（外评快照按定规不入库） §一.3、§三.16、§五测试；覆盖定位见[范围映射](evidence/architecture-boundary-remediation/scope-map.md)。基线为 `44e5b03e2`，原报告的推测与测试声明不自动作为本任务已完成证据。

P2 风险：查询证据经 asyncRecordLog 提交，审计池满后 CallerRuns，REQUIRES_NEW 在外层业务事务尚占连接时再取连接。源码链路成立，尚无本次饱和实测。

## 范围

复用 AsyncConfigTest、QueryAuditAndTraceTest 和 ItInfra，控制有界池/连接池占用，验证事务内触发证据、同步降级与连接等待；定位其他同型提交路径。

## 当前口径

验证须用可释放的闸门和有界等待，不靠裸 sleep 或制造无法清理的永久等待。不把 REQUIRES_NEW 本身或普通 CallerRuns 背压一概认定错误；区分操作日志与尽力查询证据。

权威回写位置：[docs/design/access-service-architecture.md](../../docs/design/access-service-architecture.md)、[docs/design/engine/implementation.md](../../docs/design/engine/implementation.md)。本卡处于 proposed，仅编排后续工作；本次建卡不执行生产代码或测试改动。核查卡只授权形成证据/方案，具体实现必须由用户确认后另行登记实现卡。现有明确取舍按原范围消费，不重复要求用户决定。

2026-11-04 验证执行完毕（生产代码零改动）：四场景容器轨实测（A 异步独立事务提交/外层资源保留、B CallerRuns 同线程双连接〔获取等待 14ms＋持有重叠 ~7ms〕、C 有界等待 27ms 全程在释放前阻塞/释放后即时获得、D 全饱和 2011ms 超时失败+ERROR 告警+业务隔离）+ 去重标记回滚单测红跑实证；实测数据与新发现（饱和失败首例叠加异常翻译再取连接，进程级一次性）见[验证证据](evidence/architecture-boundary-remediation/T-ACCESS-151/verification.md)。运行记录：`AuditSaturationPgIT` 4/4 绿（29.71s）、`QueryAuditAndTraceTest` 23/23 绿（8.03s）。codex sol 外评处置随批：P2×3（C 阻塞判据加严/日志收集器并发安全/场景收尾等待后台退出）与 P3×1（量化口径订正）直修、StackWalker 裁剪、Awaitility 建议撤回（全仓无先例），处置后复跑全绿；同日用户三项拍板后回写收口：权威落点=[服务架构#query-evidence-submission](../../docs/design/access-service-architecture.md#query-evidence-submission) 饱和验证结论段（两项边界拍板+生产池形态事实）与 [engine/implementation](../../docs/design/engine/implementation.md) 审计证据条目指针；T-ACCESS-152 当前口径同批补两项边界。

## 验收对照

- [x] 记录外层事务资源是否保留、实际提交线程、第二连接等待与恢复结果，区分可达风险和实测故障。（AuditSaturationPgIT 四场景：A 外层连接保留+池线程独立提交实测；B 同线程双连接〔获取等待与持有重叠分列量化〕；C 有界等待全程在释放前阻塞、释放后即时获得；D 2011ms 超时实测故障形态；生产触达条件推算与可达风险/实测故障分列表见[验证证据](evidence/architecture-boundary-remediation/T-ACCESS-151/verification.md)）
- [x] 核对失败告警、去重标记、请求关联与异常隔离；不宣称证据持久必达。（WARN/ERROR 双告警容器轨捕获；去重标记失败回滚单测新增且红跑实证；requestId 落库断言；D 场景业务隔离实测+证据行不落库如实记录为尽力而为）
- [x] 提交验证证据和方案差异交用户决定；本卡不自动改变审计策略或普通日志可靠性。（2026-11-04 用户三项拍板：证据确认收口、T-ACCESS-152 验收句取最小口径〔只消除 CallerRuns 形态的鉴权线程阻塞〕、异常翻译双段等待登记为已知边界不入 152 范围；拍板与落点见[验证证据](evidence/architecture-boundary-remediation/T-ACCESS-151/verification.md)末节，权威落点=服务架构#query-evidence-submission 饱和验证结论段；本卡零生产代码/审计策略改动）

## 非目标 / 遗留

不自动启动本计划外暂缓事项。新发现缺陷或范围变化须先核实；有现有任务/问题载体则回链，无载体且暂不可执行才按治理登记。需要增加实现卡时从看板计数器取未占用编号，同步计划与 T-ACCESS-159 的依赖；不以本卡核查结论自动授权实施。

