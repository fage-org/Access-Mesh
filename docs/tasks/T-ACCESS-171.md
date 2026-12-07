---
doc_type: task
id: T-ACCESS-171
title: 统一资源删除、授权乐观锁独立版本表与授权管线拆解（2A-3，含 2A 端到端回归）
status: in-progress
plan: docs/plans/iam-architecture-refactoring-plan.md
domain: cross-service
design_refs:
  - docs/design/iam-architecture-refactoring-design.md#module-4-resource
  - docs/design/iam-architecture-refactoring-design.md#s6-1-grant-version
  - docs/design/iam-architecture-refactoring-design.md#module-5-grant
  - docs/design/access-service-api-contract.md#grant-contract
  - docs/design/dto-field-coverage.md
  - docs/design/frontend/permission-grant.md
depends_on:
  - T-ACCESS-169
  - T-ACCESS-170
acceptance:
  - "建立 `ResourceDeletionDomainService.deleteResources(tenantId, targetIds, actorId)`，合并管理面删除、单条同步 `DELETE`、全量同步漂移删除与删除 `ServiceConfig` 四条资源清理路径（含 `service_manifest_sync`/`permission_dependency_declaration`/`resource_dependency` 清理与 `AUTO_DEP` 重算）。"
  - "新增独立版本表 `role_grant_version`（无物理外键，隶属 `RESOURCE_ENTITY` 锁域，绝不在 `RESOURCE_ENTITY` 锁内更新 `abstract_role` 行）：授权读取返回 `grantVersion`，`apply-grant-plan` 校验 `expectedGrantVersion` 并在冲突时明确拒绝，全部改权入口（含 `apply-grant-plan`、`ResourceDeletionDomainService`、`ProjectionCleanupDomainService`、同步清理、依赖重编译与类型/操作级联清理）同事务递增受影响角色版本；前端授权页联动携带版本并处理冲突提示。"
  - "将 `PermissionGrantPlanDomainServiceImpl.prepare` 拆分为结构校验、解析装配、规则守卫、委托校验四个职责单一的内部组件；`TombstoneIdentity` 补全操作维度，防止单操作墓碑误锁同资源其他合法操作。"
  - "同步通道删除外部主体（`abstract-user/sync` 的 DELETE 与 `abstract-user/full-sync` 的缺失差异校准）接入统一投影清理：USER 投影行、`user_role` 绑定与目标侧授权同事务回收。"
  - "里程碑 2A 端到端验证通过：全库零物理外键，`domain_config`/`sys_org.path`/`GROUP_ROLE`/菜单投影零残留；后端并发/容器测试、跨服务模块编译测试与前端 `typecheck`/`lint:check`/`test`/`contracts:check`/`build` 全部通过。"
design_writeback:
  required: true
  status: pending
last_updated: 2026-12-07
---

## 背景

依据[重构方案 §5.1](../design/iam-architecture-refactoring-design.md#module-4-resource) 与 [§6](../design/iam-architecture-refactoring-design.md#module-5-grant)，当前资源删除逻辑分散在管理面删除、单条同步、全量同步漂移清理与删除 `ServiceConfig` 四处，容易在级联关系、授权行与依赖重算上出现遗漏；授权页缺乏版本并发控制导致多人并发编辑静默覆写；`PermissionGrantPlanDomainServiceImpl.prepare` 职责过重且墓碑身份缺少操作维度。本卡完成统一删除、授权乐观锁与授权管线拆解，并作为里程碑 2A 的收尾验收卡执行前后端与网关端到端验证。同步通道删除外部主体不经统一投影清理的遗留（[Q-095](../pending-problems.md#q-095)）随本卡并入处理。

## 范围

| 位置 | 改动内容 |
|---|---|
| `V1__init_schema.sql` | 新增 `role_grant_version(tenant_id BIGINT NOT NULL, abstract_role_id BIGINT NOT NULL, grant_version BIGINT NOT NULL DEFAULT 0, updated_at TIMESTAMPTZ NOT NULL DEFAULT now(), PRIMARY KEY (tenant_id, abstract_role_id))`（无物理外键）。 |
| `access-service`（`resource`） | 新建 `ResourceDeletionDomainService`，收口四条资源删除路径：在 `RESOURCE_ENTITY` 锁内迭代展开同类型子孙 ∪ EXCLUSIVE 专属子资源 → 批量软删 `resource_entity` → 批量软删主/子两侧 `resource_association` → 批量软删关联授权行及 `depend_on` 子权限 → 收缩依赖声明/编译图并同事务重算受影响角色 `AUTO_DEP` → 递增 `role_grant_version` → 统一登记 `PermissionChangeContext`；删除 `ServiceConfig` 同步清理名下 `service_manifest_sync`/`permission_dependency_declaration`/`resource_dependency`。 |
| `access-service`（`grant`/`projection`/`sync`/`type`） | 新建 `RoleGrantVersionDomainService` 与 Mapper，在 `RESOURCE_ENTITY` 锁内提供首次 UPSERT / 条件递增（`WHERE grant_version = #{expectedGrantVersion}`）与批量递增；全改权入口同事务递增受影响角色版本；`RolePermissionItemsResp` 返回 `grantVersion`，`ApplyGrantPlanReq` 携带 `expectedGrantVersion` 并分配并发冲突业务错误码；将 `PermissionGrantPlanDomainServiceImpl.prepare` 拆分为四个单一职责内部组件；`TombstoneIdentity` 补齐操作维度。 |
| `access-service`（`user` 同步） | 单条同步 `abstract-user/sync` 的 `DELETE` 与全量同步 `abstract-user/full-sync` 的缺失差异校准接入 `ProjectionCleanupDomainService.cleanupSubjectUserProjections`：同事务软删 `user_role` 绑定行、回收目标侧授权并软删 USER 投影行；两条入口在主体事务锁之后、入口内首次读取之前取 `RESOURCE_ENTITY` 锁（[Q-095](../pending-problems.md#q-095)）。 |
| `frontend` + `tools/contracts/dto-fields.json` | 授权页读取保存 `grantVersion`，提交 `apply-grant-plan` 透传 `expectedGrantVersion`，收到版本冲突错误码时给出明确刷新提示；同步更新 DTO 契约与 Vitest 单测。 |

## 当前口径

- **零锁序冲突原则**：`role_grant_version` 完全隶属 `RESOURCE_ENTITY` 锁域，`apply-grant-plan` 与任何持 `RESOURCE_ENTITY` 锁的入口严禁更新 `abstract_role` 行。
- **乐观锁冲突语义**：无记录视为 `grant_version = 0`；条件递增受影响行数为 0 时抛专用业务异常并回滚事务，禁止静默覆盖他人已提交的授权变更。
- **全改权入口覆盖**：除 `apply-grant-plan` 外，资源删除、投影清理、外部同步清理、依赖重编译触发的 `AUTO_DEP` 重算、类型/操作级联清理均须在同事务内递增受影响角色的 `role_grant_version`。
- **同步删除外部主体**：同步通道删除外部主体与经管理入口删除同一业务结果——主体行与 `user_role` 绑定行软删、目标侧授权回收、USER 投影行软删在同一事务内完成；两条同步入口沿用主体事务锁，并在其后取 `RESOURCE_ENTITY` 锁。
- **里程碑 2A 准出门禁**：本卡完成即标志里程碑 2A 达成端到端可独立构建并回归状态，解锁里程碑 2B（[T-ACCESS-172](T-ACCESS-172.md)）。

## 验收对照

- [ ] 建立 `ResourceDeletionDomainService.deleteResources(tenantId, targetIds, actorId)`，合并管理面删除、单条同步 `DELETE`、全量同步漂移删除与删除 `ServiceConfig` 四条资源清理路径（含 `service_manifest_sync`/`permission_dependency_declaration`/`resource_dependency` 清理与 `AUTO_DEP` 重算）。
- [ ] 新增独立版本表 `role_grant_version`（无物理外键，隶属 `RESOURCE_ENTITY` 锁域，绝不在 `RESOURCE_ENTITY` 锁内更新 `abstract_role` 行）：授权读取返回 `grantVersion`，`apply-grant-plan` 校验 `expectedGrantVersion` 并在冲突时明确拒绝，全部改权入口（含 `apply-grant-plan`、`ResourceDeletionDomainService`、`ProjectionCleanupDomainService`、同步清理、依赖重编译与类型/操作级联清理）同事务递增受影响角色版本；前端授权页联动携带版本并处理冲突提示。
- [ ] 将 `PermissionGrantPlanDomainServiceImpl.prepare` 拆分为结构校验、解析装配、规则守卫、委托校验四个职责单一的内部组件；`TombstoneIdentity` 补全操作维度，防止单操作墓碑误锁同资源其他合法操作。
- [ ] 同步通道删除外部主体（单条 DELETE 与全量同步缺失差异校准）接入统一投影清理：USER 投影行、`user_role` 绑定与目标侧授权同事务回收。
- [ ] 里程碑 2A 端到端验证通过：全库零物理外键，`domain_config`/`sys_org.path`/`GROUP_ROLE`/菜单投影零残留；后端并发/容器测试、跨服务模块编译测试与前端 `typecheck`/`lint:check`/`test`/`contracts:check`/`build` 全部通过。

## 非目标 / 遗留

- 不在本卡修改 `role_resource_permission.granted_bits`（操作位掩码去除与 `TombstoneIdentity` 切 `operationPermissionId` 随 [T-ACCESS-172](T-ACCESS-172.md) 联动完成）。
- 不在本卡重写权限查询引擎（归 [T-ACCESS-173](T-ACCESS-173.md)）或改造 CEL 条件（归 [T-ACCESS-175](T-ACCESS-175.md)）。
