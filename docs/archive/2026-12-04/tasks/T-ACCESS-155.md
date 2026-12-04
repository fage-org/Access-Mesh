---
doc_type: task
id: T-ACCESS-155
title: 租户运营结果与运行时门禁表达核查
status: done
plan: docs/archive/2026-12-04/architecture-boundary-remediation-plan.md
domain: access-service
design_refs:
  - docs/design/tenant-lifecycle.md
  - docs/ops/tenant-operations.md
  - docs/design/access-service-api-contract.md
depends_on: []
acceptance:
  - "核对原报告所列建议与当前实现/规范/已有任务，明确成立、已覆盖、已知边界或证据不足，不照单全收。"
  - "形成具体场景与可审阅方案；未确认项保持待定，不能记为接受风险或已经决定不改。"
  - "用户确认后的长期结论归 design_refs；需要实施时分配未占用实现任务并同步本计划、看板和依赖。"
  - "核查阶段仅做必要只读/最小验证；不默认写测试、跑全量或启动大范围重构。"
design_writeback:
  required: true
  status: done
last_updated: 2026-11-21
---

## 背景

来源：原报告（外评快照按定规不入库） §三.2、§四独立平台运营；覆盖定位见[范围映射](evidence/architecture-boundary-remediation/scope-map.md)。基线为 `44e5b03e2`，原报告的推测与测试声明不自动作为本任务已完成证据。

数据库租户状态与 Redis 门禁发布可能不同时就绪；当前已有区分数据库与运行时状态的设计，单主 Redis 边界明确。

## 范围

核对启停、恢复、运营返回及页面对数据库已提交但门禁未就绪的表达；核对 Redis 进程身份、旧会话代次和真实恢复步骤的既有证据。

## 当前口径

核查完成（2026-11-21）。正确性面结论：原报告 tenant 责任项（数据库/门禁运行时结果与恢复、独立平台运营）在当前实现/规范/证据下**全部已覆盖**，无结构性修改必要；「产品状态字段」无需新增（`TenantResp.accessState` 双状态已承载）。两处前端表达缺口经用户拍板「两处都补」，转出实现卡 [T-FE-086](T-FE-086.md)（同日完成）：详情弹窗补双状态显示、操作失败后自动刷新列表。单主 Redis 与当前恢复协议继续作为既有前提，不扩到自动故障切换一致性。

权威回写位置：[docs/design/tenant-lifecycle.md](../../../../docs/design/tenant-lifecycle.md)、[docs/ops/tenant-operations.md](../../../../docs/ops/tenant-operations.md)、[docs/design/access-service-api-contract.md](../../../../docs/design/access-service-api-contract.md)。

## 验收对照

- [x] 核对原报告所列建议与当前实现/规范/已有任务，明确成立、已覆盖、已知边界或证据不足，不照单全收。
- [x] 形成具体场景与可审阅方案；未确认项保持待定，不能记为接受风险或已经决定不改。
- [x] 用户确认后的长期结论归 design_refs；需要实施时分配未占用实现任务并同步本计划、看板和依赖。
- [x] 核查阶段仅做必要只读/最小验证；不默认写测试、跑全量或启动大范围重构。

## 非目标 / 遗留

不自动启动本计划外暂缓事项。新发现缺陷或范围变化须先核实；有现有任务/问题载体则回链，无载体且暂不可执行才按治理登记。需要增加实现卡时从看板计数器取未占用编号，同步计划与 T-ACCESS-159 的依赖；不以本卡核查结论自动授权实施。

## 完成记录

2026-11-21 完成（核查全程只读，无生产代码/测试改动；实施由 T-FE-086 承载同日完成）。

五项结论（原报告 §三.2 tenant、§四独立平台运营责任项）：

1. 「数据库已提交但门禁未就绪」API 表达——已覆盖：`TenantResp.accessState`（ENABLED/DISABLED/UNAVAILABLE）按「库状态+代次双匹配才显示真实状态」推导（`TenantResp.from`）；发布失败在库提交后抛 503+11113（`TenantAvailabilityExceptionHandler`），契约 §26.2 明文「此时数据库可能已提交」；`TenantOpeningPgIT` 已锁 publish 失败路径。
2. 审计区分数据库变更与门禁就绪——已覆盖：事务内启用记 `TENANT_ENABLE_REQUESTED`（摘要「启用已登记，待门禁就绪」），从不断言访问已恢复；发布失败由操作日志切面在主事务外补记 PENDING（`OperationLogAspect` 11113→PENDING、其余 FAILURE），与设计「不把尚未成功发布的启用状态表述为访问已恢复」一致。
3. Redis 进程身份——已覆盖：`tenant-gate.lua` 原子读 `run_id`+`role=master`+`cluster_enabled=0`，异进程/畸形记录判 UNAVAILABLE，PUBLISH 只能消费当前进程仍存在的阻断令牌；`TenantGateRedisIT` 九用例锁协议语义（另一进程记录拒绝/旧发布者不能覆盖新停用/缺失记录不重建/令牌一次性消费等）。
4. 旧会话代次——已覆盖：停用同 UPDATE 原子递增 `session_epoch`（`TenantMapper.xml`）；`permitsSession` 要求 ENABLED+代次精确匹配，原生会话戳绑定签发时进程（READ_SESSION 原子读）；Gateway `TenantGateFilter` 与服务端 `TenantAccessGuard` 双端执行；T-ACCESS-132 独立环境实测过「停用后新请求拒绝、恢复后旧会话拒绝及新登录」。
5. 真实恢复步骤——已覆盖：`docs/ops/tenant-operations.md` 完整（门禁未就绪诊断/巡检 200 租户·默认 1000ms/备份恢复先阻断后核对再放行/PG 旧备份须清会话+轮换 JWT 密钥）；T-ACCESS-134（2026-10-18）真实成套备份+独立资源同版本恢复演练通过（恢复环境空 Redis、旧 Bearer 401、新登录及授权通过、nginx 重启顺序坑已修入部署手册）。

表达缺口两处（用户 2026-11-21 拍板「两处都补」→ T-FE-086 同日实施完成，前端门禁 vitest 662 全过/typecheck/lint/build 绿）：

- 详情弹窗不显示登记状态/访问状态（列表双列已有、详情缺失，ops「先刷新详情核对」指引与详情实际能力不匹配）→ 已补两行 el-tag，共用映射纯函数。
- 启停 503 后列表不自动刷新（操作员需手动查询才能看到「登记已变+门禁未就绪」组合）→ 失败分支已自动 `loadTable()`。

design_writeback：核对 tenant-lifecycle.md、tenant-operations.md、契约 §26.2 与实现逐项一致，无需设计变更——「已覆盖」结论的载体即三册现文；表达补齐为 UI 对齐既有契约，不产生新规范。类推面核实：平台账号页无详情弹窗（仅创建/交付弹窗），不存在同类「详情缺状态」缺口。

验证方式：设计文档/契约与代码/测试逐项只读对照（本卡）；实现验证与前端门禁见 T-FE-086 完成记录；未运行 Maven/容器测试（无后端改动）。

