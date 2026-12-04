# 2026-12-04 归档

2026-12-04 启动[AccessMesh 通用 IAM 架构重构分阶段计划](../../plans/iam-architecture-refactoring-plan.md)（`status: active`）与[重构目标方案](../../design/iam-architecture-refactoring-design.md)（`status: adopted`），经用户逐项确认，将 2026-12-03 起暂停的三份既有计划及全部 39 张附属任务卡、3 个附属证据目录统一归档至本批次。

## 归档计划与处置口径

1. **[架构边界修复与维护复杂度收敛计划](architecture-boundary-remediation-plan.md)**（37 张卡，随迁 `tasks/` 及 `tasks/evidence/architecture-boundary-remediation`、`tasks/evidence/T-FE-087`、`tasks/evidence/T-FE-088`）
   - 28 张已完成卡（`T-PERM-113`~`120`、`122`~`126`、`T-ACCESS-151`~`156`、`160`、`T-ADMIN-036`、`038`、`T-FE-081`~`083`、`086`~`088`）保持 `done` 历史交付事实，已回写的权威设计结论继续有效。
   - 6 张核查卡（`T-PERM-121`、`T-ACCESS-157`、`T-ADMIN-037`、`T-FE-084`、`T-FE-085`、`T-ACCESS-158`）已于 2026-12-03 标 `cancelled`。
   - 剩余 3 张暂停卡于 2026-12-04 标 `cancelled`：
     - [T-PERM-127](tasks/T-PERM-127.md)：原 `@OperationLog` 摘要追加条目数随阶段一移除租户旧审计作废，原不加锁超时前提被有界等待取代；经用户确认，其中纯「锁等待与持锁耗时 WARN/DEBUG 结构化日志」需求并入阶段一任务卡 [T-ACCESS-166](../../tasks/T-ACCESS-166.md)。
     - [T-PERM-128](tasks/T-PERM-128.md)：与重构方案 §4.2 收紧 `sys_org.org_type` 为 `SMALLINT CHECK (1, 2)` 冲突，取消。
     - [T-ACCESS-159](tasks/T-ACCESS-159.md)：联合验收被新重构计划取代，原推迟至联合验收的回归由新重构计划各阶段验收承接，取消。
2. **[example 内存报表路由族证据迁出计划](example-report-probe-migration-plan.md)**（1 张卡：[T-ACCESS-161](tasks/T-ACCESS-161.md)）
   - 经用户确认取消 `T-ACCESS-161` 并归档；过渡内存报表路由族（`/api/example/report/**`）清理与独有 SDK/E2E 证据迁出统一并入重构计划阶段三（[重构方案 §10.2](../../design/iam-architecture-refactoring-design.md#s10-2-sdk)）。
3. **[个人角色随用户创建的生命周期计划](personal-role-lifecycle-plan.md)**（1 张卡：[T-ACCESS-162](tasks/T-ACCESS-162.md)）
   - 与重构方案 §4.2 冻结未定稿的 `PERSONAL` 手工创建入口方向冲突，取消 `T-ACCESS-162` 并归档，待未来明确定义生命周期时另行立项。

## 当前权威入口

- 目标架构：[docs/design/iam-architecture-refactoring-design.md](../../design/iam-architecture-refactoring-design.md)
- 当前唯一活跃执行计划：[docs/plans/iam-architecture-refactoring-plan.md](../../plans/iam-architecture-refactoring-plan.md)
- 任务看板：[docs/tasks/README.md](../../tasks/README.md)
