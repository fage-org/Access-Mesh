---
doc_type: task
id: T-ACCESS-171
title: 统一资源删除、授权乐观锁独立版本表与授权管线拆解（2A-3，含 2A 端到端回归）
status: done
plan: docs/plans/iam-architecture-refactoring-plan.md
domain: cross-service
design_refs:
  - docs/design/iam-architecture-refactoring-design.md#module-3-subject-org-role
  - docs/design/iam-architecture-refactoring-design.md#s4-3-lock-order
  - docs/design/iam-architecture-refactoring-design.md#module-4-resource
  - docs/design/iam-architecture-refactoring-design.md#s6-1-grant-version
  - docs/design/iam-architecture-refactoring-design.md#module-5-grant
  - docs/design/access-service-api-contract.md#grant-contract
  - docs/design/access-service-api-contract.md#contract-section-19-4
  - docs/design/redis-transaction-locks.md
  - docs/design/access-service-architecture.md
  - docs/design/engine/implementation.md
  - docs/ops/runbook-full-sync.md
  - docs/design/dto-field-coverage.md
  - docs/design/frontend/permission-grant.md
depends_on:
  - T-ACCESS-169
  - T-ACCESS-170
acceptance:
  - "建立 `ResourceDeletionDomainService.deleteResources(tenantId, targetIds, actorId)`，合并管理面删除、单条同步 `DELETE`、全量同步漂移删除与删除 `ServiceConfig` 四条资源清理路径（含 `service_manifest_sync`/`permission_dependency_declaration`/`resource_dependency` 清理与 `AUTO_DEP` 重算）。"
  - "新增独立版本表 `role_grant_version`（无物理外键，隶属 `RESOURCE_ENTITY` 锁域，绝不在 `RESOURCE_ENTITY` 锁内更新 `abstract_role` 行）：授权读取返回 `grantVersion`，`apply-grant-plan` 校验 `expectedGrantVersion` 并在冲突时明确拒绝，全部改权入口（含 `apply-grant-plan`、`ResourceDeletionDomainService`、`ProjectionCleanupDomainService`、同步清理、依赖重编译与类型/操作级联清理）同事务递增受影响角色版本；前端授权页联动携带版本并处理冲突提示。"
  - "将 `PermissionGrantPlanDomainServiceImpl.prepare` 拆分为结构校验、解析装配、规则守卫、委托校验四个职责单一的内部组件；`TombstoneIdentity` 补全操作维度，防止单操作墓碑误锁同资源其他合法操作。"
  - "同步通道删除外部主体与外部角色（`abstract-user/sync`、`abstract-role/sync` 的 DELETE 与对应 full-sync 的缺失差异校准）接入统一投影清理：投影行、`user_role` 绑定、角色持有的授权与目标侧授权同事务回收。"
  - "里程碑 2A 端到端验证通过：全库零物理外键，`domain_config`/`sys_org.path`/`GROUP_ROLE`/菜单投影零残留；后端并发/容器测试、跨服务模块编译测试与前端 `typecheck`/`lint:check`/`test`/`contracts:check`/`build` 全部通过。"
design_writeback:
  required: true
  status: done
last_updated: 2026-12-08
---

## 背景

依据[重构方案 §5.1](../design/iam-architecture-refactoring-design.md#module-4-resource) 与 [§6](../design/iam-architecture-refactoring-design.md#module-5-grant)，当前资源删除逻辑分散在管理面删除、单条同步、全量同步漂移清理与删除 `ServiceConfig` 四处，容易在级联关系、授权行与依赖重算上出现遗漏；授权页缺乏版本并发控制导致多人并发编辑静默覆写；`PermissionGrantPlanDomainServiceImpl.prepare` 职责过重且墓碑身份缺少操作维度。本卡完成统一删除、授权乐观锁与授权管线拆解，并作为里程碑 2A 的收尾验收卡执行前后端与网关端到端验证。同步通道删除外部主体与外部角色不经统一投影清理的遗留（[Q-095](../pending-problems.md#q-095) 及其角色版）随本卡并入处理。

## 范围

| 位置 | 改动内容 |
|---|---|
| `V1__init_schema.sql` | 新增 `role_grant_version(tenant_id BIGINT NOT NULL, abstract_role_id BIGINT NOT NULL, grant_version BIGINT NOT NULL DEFAULT 0, updated_at TIMESTAMPTZ NOT NULL DEFAULT now(), PRIMARY KEY (tenant_id, abstract_role_id))`（无物理外键）。 |
| `access-service`（`resource`） | 新建 `ResourceDeletionDomainService`，收口四条资源删除路径：在 `RESOURCE_ENTITY` 锁内迭代展开子孙节点 ∪ EXCLUSIVE 专属子资源 → 批量软删 `resource_entity` 与指向它们的 API 映射行 → 批量软删主/子两侧 `resource_association` → 批量软删关联授权行及 `depend_on` 子权限 → 收缩依赖声明/编译图并同事务重算受影响角色 `AUTO_DEP` → 递增 `role_grant_version` → 统一登记 `PermissionChangeContext`；删除 `ServiceConfig` 同步清理名下 `service_manifest_sync`/`permission_dependency_declaration`/`resource_dependency`。 |
| `access-service`（`grant`/`projection`/`sync`/`type`） | 新建 `RoleGrantVersionDomainService` 与 Mapper，在 `RESOURCE_ENTITY` 锁内提供首次 UPSERT / 条件递增（`WHERE grant_version = #{expectedGrantVersion}`）与批量递增；全改权入口同事务递增受影响角色版本；`RolePermissionItemsResp` 返回 `grantVersion`，`ApplyGrantPlanReq` 携带 `expectedGrantVersion` 并分配并发冲突业务错误码；将 `PermissionGrantPlanDomainServiceImpl.prepare` 拆分为四个单一职责内部组件；`TombstoneIdentity` 补齐操作维度；类型定义删除对全部类型键取 `RESOURCE_ENTITY` 锁（投影级联的授权行软删与版本递增隶属该锁域）。 |
| `access-service`（`user`/`role` 同步） | 单条同步 `abstract-user/sync` 的 `DELETE` 与全量同步 `abstract-user/full-sync` 的缺失差异校准接入 `ProjectionCleanupDomainService.cleanupSubjectUserProjections`：同事务软删 `user_role` 绑定行、回收目标侧授权并软删 USER 投影行；删除路径在主体事务锁之后、首个写入之前取 `RESOURCE_ENTITY` 锁，不删除的同步不取（[Q-095](../pending-problems.md#q-095)）。单条同步 `abstract-role/sync` 的 `DELETE` 与全量同步 `abstract-role/full-sync` 的缺失差异校准接入 `ProjectionCleanupDomainService.cleanupRoleProjections`：同事务软删指向被删角色的 `user_role` 绑定行、回收角色持有的授权与目标侧授权并软删 ROLE 投影行；删除路径在 `ABSTRACT_ROLE` 树写锁与主体事务锁之后、清理自身的首个读取之前取 `RESOURCE_ENTITY` 锁，不删除的同步不取（Q-095 角色版）。单条角色同步 `DELETE` 在目标角色仍有有效子角色时按 `CHILDREN_EXIST`（`DEPENDENCY_MISSING`）拒绝，不消耗同步版本。 |
| `frontend` + `tools/contracts/dto-fields.json` | 授权页读取保存 `grantVersion`，提交 `apply-grant-plan` 透传 `expectedGrantVersion`，收到版本冲突错误码时给出明确刷新提示；同步更新 DTO 契约与 Vitest 单测。 |

## 当前口径

- **零锁序冲突原则**：`role_grant_version` 完全隶属 `RESOURCE_ENTITY` 锁域，`apply-grant-plan` 与任何持 `RESOURCE_ENTITY` 锁的入口严禁更新 `abstract_role` 行。
- **乐观锁冲突语义**：无记录视为 `grant_version = 0`；条件递增受影响行数为 0 时抛专用业务异常并回滚事务，禁止静默覆盖他人已提交的授权变更。
- **全改权入口覆盖**：除 `apply-grant-plan` 外，资源删除、投影清理、外部同步清理、依赖重编译触发的 `AUTO_DEP` 重算、类型/操作级联清理均须在同事务内递增受影响角色的 `role_grant_version`。
- **同步删除外部主体与外部角色**：同步通道删除外部主体与经管理入口删除同一业务结果——主体行与 `user_role` 绑定行软删、目标侧授权回收、USER 投影行软删在同一事务内完成；同步通道删除外部角色的清理内容与经管理入口删除角色一致——角色行软删后，指向它的 `user_role` 绑定行、角色持有的授权与目标侧授权回收、ROLE 投影行软删在同一事务内完成（此前只回收角色持有的授权行）。主体同步入口沿用主体事务锁，角色同步入口沿用 `ABSTRACT_ROLE` 树写锁与主体事务锁；只有真正删除时（单条 `DELETE`、全量缺失差异校准的待删集非空）才取 `RESOURCE_ENTITY` 锁（在上述锁之后、清理自身的首个读取与写入之前），不删除的同步不与授权写入口互斥；失效登记经入口的 `@PermissionChange` 在提交后执行。
- **删除的三项边界口径**：资源删除的波及集取全部树后代（不按类型过滤），SYNC 类型级联守卫只在管理面 `remove` 上判定，同步通道不做；角色同步单条 `DELETE` 与全量缺失差异校准均执行有子拒绝（全量按 `descendants(softDeleteIds) − softDeleteIds` 补集判定，父与子同在缺失集一起删除时放行，2026-12-08 评审补齐）；类型定义删除对全部类型键持 `RESOURCE_ENTITY` 锁，含 role_type 时按 `ABSTRACT_ROLE` → `RESOURCE_ENTITY` 取锁。
- **里程碑 2A 准出门禁**：本卡完成即标志里程碑 2A 达成端到端可独立构建并回归状态，解锁里程碑 2B（[T-ACCESS-172](T-ACCESS-172.md)）。

## 验收对照

- [x] 建立 `ResourceDeletionDomainService.deleteResources(tenantId, targetIds, actorId)`，合并管理面删除、单条同步 `DELETE`、全量同步漂移删除与删除 `ServiceConfig` 四条资源清理路径（含 `service_manifest_sync`/`permission_dependency_declaration`/`resource_dependency` 清理与 `AUTO_DEP` 重算）。
- [x] 新增独立版本表 `role_grant_version`（无物理外键，隶属 `RESOURCE_ENTITY` 锁域，绝不在 `RESOURCE_ENTITY` 锁内更新 `abstract_role` 行）：授权读取返回 `grantVersion`，`apply-grant-plan` 校验 `expectedGrantVersion` 并在冲突时明确拒绝，全部改权入口（含 `apply-grant-plan`、`ResourceDeletionDomainService`、`ProjectionCleanupDomainService`、同步清理、依赖重编译与类型/操作级联清理）同事务递增受影响角色版本；前端授权页联动携带版本并处理冲突提示。
- [x] 将 `PermissionGrantPlanDomainServiceImpl.prepare` 拆分为结构校验、解析装配、规则守卫、委托校验四个职责单一的内部组件；`TombstoneIdentity` 补全操作维度，防止单操作墓碑误锁同资源其他合法操作。
- [x] 同步通道删除外部主体与外部角色（单条 DELETE 与全量同步缺失差异校准）接入统一投影清理：投影行、`user_role` 绑定、角色持有的授权与目标侧授权同事务回收。
- [x] 里程碑 2A 端到端验证通过：全库零物理外键，`domain_config`/`sys_org.path`/`GROUP_ROLE`/菜单投影零残留；后端并发/容器测试、跨服务模块编译测试与前端 `typecheck`/`lint:check`/`test`/`contracts:check`/`build` 全部通过。

## 非目标 / 遗留

- 不在本卡修改 `role_resource_permission.granted_bits`（操作位掩码去除与 `TombstoneIdentity` 切 `operationPermissionId` 随 [T-ACCESS-172](T-ACCESS-172.md) 联动完成）。
- 不在本卡重写权限查询引擎（归 [T-ACCESS-173](T-ACCESS-173.md)）或改造 CEL 条件（归 [T-ACCESS-175](T-ACCESS-175.md)）。

## 完成记录

- **统一资源删除**：`ResourceDeletionDomainService` 是唯一的资源删除入口，管理面删除、单条同步 `DELETE`、全量同步缺失差异校准、接口同步的孤立资源清理与服务删除的孤立 API 资源清理都经它执行；指向被删资源的 API 映射行随行软删（所属服务的准入快照配置代次同事务递增）；服务删除同时清理依赖发布足迹，不清理其 `sync_metadata`（全量同步的所有权登记与版本屏障）。资源删除与投影清理的目标侧授权回收共用授权事实门面的 `recycleGrantsOnResources`。落地口径见重构方案 §5.1，契约见契约总册 §12.1/§12.2/§19.1/§19.8。
- **授权版本乐观并发控制**：独立表 `role_grant_version`；授权读取返回 `grantVersion`，`apply-grant-plan` 必填 `expectedGrantVersion`，冲突返回 20082；授权行写入限定在与版本联动的三类内（`GrantRowWriteBoundaryTest` 双向锁定）。落地口径见重构方案 §6.1，契约见 §11.2/§11.4，前端见授权页设计 §6.4。
- **授权管线拆解与墓碑精度**：本卡先在类内完成 `prepare` 步骤分组（按结构校验、解析装配、规则守卫、委托校验四组编排，阶段顺序与错误码优先级不变，见引擎实现「预检阶段顺序」）；真正的四组件独立类抽离延至 [T-ACCESS-175](T-ACCESS-175.md)（待 T-ACCESS-172 去位掩码与 T-ACCESS-175 去内联假模板行后再一次抽离，避免两轮大改双倍返工，2026-12-08 拍板）。墓碑孪生判定带操作维度（重构方案 §6.2，契约 20075）。
- **同步通道删除外部主体与外部角色**（[Q-095](../pending-problems.md#q-095) 及其角色版）：主体的单条同步 `DELETE` 与全量同步缺失差异校准经 `ProjectionCleanupDomainService.cleanupSubjectUserProjections`，与经管理入口删除同一业务结果；角色的单条同步 `DELETE` 与全量同步缺失差异校准经 `ProjectionCleanupDomainService.cleanupRoleProjections`，清理内容与经管理入口删除角色一致（此前只回收角色持有的授权行，绑定行与投影行残留）。落地口径见重构方案 §4.1 与 §4.3，契约见 §19 导言与 §19.4，删除后校准的运维口径见全量同步运维手册 §1.2。
- **删除边界补齐**：角色同步单条 `DELETE` 与全量缺失差异校准均执行有子拒绝（单条拒绝 `CHILDREN_EXIST`，全量按 `descendants(softDeleteIds) − softDeleteIds` 补集判定，父与子同在缺失集一起删除时放行，2026-12-08 评审补齐）——父角色被删而子角色留存会让子角色的 ROLE 投影父链断裂，管理面再编辑该子角色报 20046；类型定义删除对全部类型键取 `RESOURCE_ENTITY` 锁（投影授权回收复用 `recycleGrantsOnResources`，类型级授权删除同步展开 `depend_on` 子权限，2026-12-08 评审补齐）——纯 user_type/role_type 删除的投影级联此前与授权写入口不互斥；资源删除波及集口径统一为全部树后代，契约写明同步通道不做 SYNC 类型守卫。接入示例 `example-service/examples/first-access.md` 的授权计划请求补上必填的 `expectedGrantVersion`。

回归证据（2026-12-08）：

- `mvn -o test -T 1C`：BUILD SUCCESS，3223 项 0 失败 0 跳过——access-service 2587（单测轨 1974、容器轨 613，含 heavy 组）、common 143、gateway 168、example-service 176、e2e 41、perm-sdk 103、sdk-host-probe 5。
- 前端：`pnpm typecheck`、`pnpm lint:check`、`pnpm test`（58 文件 / 696 项）、`pnpm contracts:check`（44 组）、`pnpm build` 全部通过。
- 里程碑 2A 准出：DDL 零物理外键，`domain_config`、`sys_org.path`、`GROUP_ROLE` 无残留，菜单不再逐行投影；`role_grant_version`、`ProjectionCleanupDomainService`、`ResourceDeletionDomainService` 均已落地（`AccessServiceSchemaPostgresTest` 锁定零外键与零残留）。
- 语义修正的回归锁都在旧实现下失败：授权行随资源删除回收（`ResourceDeletionDomainServiceImplTest`、`RoleGrantVersionPgIT`，变异核查）、同步通道统一清理（`ProjectionCleanupPgIT` 同步通道用例）、墓碑操作维度（`PermissionGrantPlanDomainServiceImplTest`）、同步入口只在删除时取 `RESOURCE_ENTITY` 锁（`AbstractUserSyncAppServiceTest`；角色同步的「先取锁再清理」顺序与非删除路径不取锁由 `AbstractRoleSyncAppServiceTest` 锁定，锁序变异核查）、角色同步通道统一清理与失效广播（`ProjectionCleanupPgIT` 角色同步用例，旧实现与去掉 `@PermissionChange` 的变异核查）、角色同步 DELETE 有子拒绝（`AbstractRoleSyncAppServiceTest`、`ProjectionCleanupPgIT`，旧实现下失败）、类型删除先取 `RESOURCE_ENTITY` 锁再读授权引用（`TypeDefinitionAppServiceImplTest`）、纯 user_type 删除与持锁的授权写事务互斥（`MixedTypeDeletionLockPgIT`，旧实现下取锁闸门等不到）、被删资源的 API 映射行随行软删（`InterfaceAdmissionPgIT`，变异核查）。
