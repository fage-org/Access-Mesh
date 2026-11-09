---
doc_type: task
id: T-ACCESS-152
title: 判定证据提交饱和策略修复
status: done
plan: docs/plans/architecture-boundary-remediation-plan.md
domain: access-service
design_refs:
  - docs/design/access-service-architecture.md#query-evidence-submission
  - docs/design/engine/implementation.md
depends_on:
  - T-ACCESS-151
acceptance:
  - "专属执行器的用途、生命周期、饱和/关闭处理与容量依据先归服务架构，再实施；T-ACCESS-151 的验证先完成。"
  - "饱和场景不再造成所选方案声明要消除的连接等待/响应阻塞，失败不覆盖主查询异常。"
  - "普通日志可靠性不被顺带降低，角色对去重及已有 requestId/subject 关联保持。"
  - "复用既有审计与真实事务证据验证，不引入 MQ/补偿平台；本卡依赖验证结论并等待实施授权。"
design_writeback:
  required: true
  status: done
last_updated: 2026-11-09
---

## 背景

来源：原报告（外评快照按定规不入库） §一.3、§三.16；覆盖定位见[范围映射](evidence/architecture-boundary-remediation/scope-map.md)。基线为 `44e5b03e2`，原报告的推测与测试声明不自动作为本任务已完成证据。

承接 T-ACCESS-151 的风险验证；查询证据的非阻塞目标与共享审计池同步降级存在冲突。

## 范围

实施用户确认的证据提交策略，核对执行器生命周期、饱和/关闭处理、失败指标、角色对去重回退与权限规则证据。

## 当前口径

方案已确认，目标以服务架构对应锚点为准：冲突判定证据使用专属小型有界异步通道，饱和/关闭放弃本次提交并告警、计失败，不在鉴权线程落库，不增加补偿重试。普通操作日志保留原 CallerRuns，登录及权限事实变更审计保持各自语义。具体容量先核对现有负载与配置；新增容量取舍若无依据须再请用户确认。

T-ACCESS-151 验证已收口（2026-11-04）并明确两项边界（拍板见[验证证据](evidence/architecture-boundary-remediation/T-ACCESS-151/verification.md)末节）：① 验收句「饱和场景不再造成连接等待/响应阻塞」取**最小口径**——消除 CallerRuns 形态的鉴权线程同步落库与同线程双连接；专属通道 worker 线程的连接获取等待保留为尽力而为（等满 connection-timeout 后放弃＋告警计失败），不另设独立短超时。② 饱和失败首例的异常翻译双段等待为**已知边界**，不入本卡范围（记录于服务架构锚点）；Hikari 生产池形态事实（Boot 默认 10 连接/30s）随本卡容量核对显式化。

权威回写位置：[docs/design/access-service-architecture.md#query-evidence-submission](../../docs/design/access-service-architecture.md#query-evidence-submission)、[docs/design/engine/implementation.md](../../docs/design/engine/implementation.md)。本卡处于 proposed，仅编排后续工作；本次建卡不执行生产代码或测试改动。核查卡只授权形成证据/方案，具体实现必须由用户确认后另行登记实现卡。现有明确取舍按原范围消费，不重复要求用户决定。

2026-11-09 实施完成：容量拍板（core=2/max=4/queue=100，`access.query-evidence.executor.*`，sys_job 池同数值先例对齐）后设计定稿段先归服务架构锚点再实施。交付面——`QueryEvidenceExecutorConfig`（独立配置类，拒绝即告警抛 REE，对齐 accessTaskExecutor 先例）、`AuditDomainService.asyncRecordQueryEvidence`（`@Async("queryEvidenceExecutor") + REQUIRES_NEW`，与 asyncRecordLog 共享落库与截断兜底）、`QueryAuditCollector` 切换专属通道（既有 catch 承接拒绝：去重标记回滚＋失败指标）、application.yml 专属池配置＋Hikari 原值显式化（10/30000ms）。验证：QueryAuditAndTraceTest 23/23 绿（拒绝形态 stub 换 TaskRejectedException 真实类型）；AuditSaturationPgIT 扩为七场景全绿（28s）——E 专属池 worker 独立事务提交（获取连接 0ms、外层回滚不吞证据）、F 饱和拒绝 8ms 返回＋调用线程零第二连接＋ERROR 告警（对照 151-B CallerRuns 同线程双连接）、G 停机拒绝同路径告警。普通日志通道（asyncRecordLog/共享池/CallerRuns）零改动。codex sol 外评处置随批：P2×1（设计段 Hikari 超时示例误写 `30s` Duration 形态——该属性绑定毫秒 long，照抄即启动失败；实际 yml 一直为 30000ms 正确）直修并注明单位，专项五项复核（入口隔离/拒绝承接/生命周期测试隔离/既有测试影响/配置覆盖）全过、过度设计无、存量观察 1 条（worker 落库失败不计指标，151 既有接受面未放大，不动）；全量回归 -T 1C 含 E2E/heavy 全绿后收口。

## 验收对照

- [x] 专属执行器的用途、生命周期、饱和/关闭处理与容量依据先归服务架构，再实施；T-ACCESS-151 的验证先完成。（151 已于 2026-11-04 done；设计定稿段〔用途与边界/生命周期/饱和关闭处理/容量 2/4/100 拍板依据/Hikari 显式化〕先写入服务架构 #query-evidence-submission 后实施，2026-11-09）
- [x] 饱和场景不再造成所选方案声明要消除的连接等待/响应阻塞，失败不覆盖主查询异常。（最小口径达成：F 场景实测饱和拒绝 8ms 返回、调用线程零第二连接获取——消除 CallerRuns 形式同步落库与同线程双连接；worker 等待保留尽力而为按 151 拍板①；失败经 QueryAuditCollector 既有 catch 只计指标不外抛，单测轨 TaskRejectedException 形态锁去重标记回滚）
- [x] 普通日志可靠性不被顺带降低，角色对去重及已有 requestId/subject 关联保持。（asyncRecordLog/共享池/CallerRuns 零改动，OperationLogAspect/网关审计/冲突通知不动；E 场景 requestId 落库断言、QueryAuditAndTraceTest 去重回退用例全绿）
- [x] 复用既有审计与真实事务证据验证，不引入 MQ/补偿平台；本卡依赖验证结论并等待实施授权。（复用 AuditSaturationPgIT 真库真实事务观测器扩 E/F/G 三场景、QueryAuditAndTraceTest 既有证据链；无 MQ/补偿/独立数据源新增；实施经 2026-11-09 用户授权）

## 非目标 / 遗留

不自动启动本计划外暂缓事项。新发现缺陷或范围变化须先核实；有现有任务/问题载体则回链，无载体且暂不可执行才按治理登记。需要增加实现卡时从看板计数器取未占用编号，同步计划与 T-ACCESS-159 的依赖；不以本卡核查结论自动授权实施。

