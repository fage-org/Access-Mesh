---
doc_type: task
id: T-ACCESS-178
title: 删除路径回收序列合并（资源删除、投影清理与类型删除）
status: proposed
plan: docs/plans/iam-architecture-refactoring-plan.md
domain: access-service
design_refs:
  - docs/design/iam-architecture-refactoring-design.md#module-3-subject-org-role
  - docs/design/iam-architecture-refactoring-design.md#module-4-resource
  - docs/design/access-service-architecture.md
depends_on:
  - T-ACCESS-171
  - T-ACCESS-177
acceptance:
  - "资源删除（`deleteResources`）、投影清理的目标侧回收、类型删除（`deleteTypesByIds` 的 TYPE_DEFINITION 投影级联）对「指向被删资源行的 API 映射行软删、授权行及 `depend_on` 子权限回收」只经 `ResourceDeletionDomainService` 的同一个领域方法实现；`ResourceApiMappingDomainService.softDeleteWithResources` 与 `RoleResourcePermissionDomainService.recycleGrantsOnResources` 的生产调用方只剩该方法的实现类（架构测试锁定）。"
  - "合并前后数据结果逐项一致：映射行与所属服务准入快照配置代次、授权行及子权限、`role_grant_version`、登记的角色与服务编码集合；`deleteTypesByIds` 先处理 TYPE_DEFINITION 投影行、后软删类型级授权行的顺序不变。"
  - "`ResourceDeletionDomainServiceImplTest`、`ProjectionCleanupDomainServiceImplTest`、`TypeDefinitionAppServiceImplTest` 按共享方法重写断言后通过；类型删除路径的映射行随行软删有回归锁；`ProjectionCleanupPgIT`、`TypeDefinitionProjectionPgIT`、`InterfaceAdmissionPgIT` 通过。"
  - "共享方法不取锁，调用方仍在已持 `RESOURCE_ENTITY` 锁的事务内调用；`GrantRowWriteBoundaryTest`、`ResourceSoftDeleteBoundaryTest` 白名单不变且双向锁定通过。"
  - "重构方案 §4.1、§5.1，服务架构「投影软删级联统一入口」与权限面编码规范 §5 的入口表述同步为共享方法，不再有各自编排的描述。"
  - "阶段二最终验收（自 T-ACCESS-177 移入）：确认本机 9100 端口空闲后，根目录执行 `mvn clean install -DskipTests` 与完整回归 `mvn test -T 1C`（不带 `-DskipE2E` 与 `-DskipHeavyIT`，整文件落盘），全模块测试、容器组与 E2E（含操作覆盖传播跨服务用例）全部 0 失败 0 跳过；零残留复扫确认三条删除路径不再有各自编排的调用；T-ACCESS-169 ~ T-ACCESS-177 与 T-ACCESS-179 的 `design_writeback` 全部 `done`。"
design_writeback:
  required: true
  status: pending
last_updated: 2026-12-11
---

## 背景

[重构方案 §4.1](../design/iam-architecture-refactoring-design.md#module-3-subject-org-role) 与 [§5.1](../design/iam-architecture-refactoring-design.md#module-4-resource) 要求：删除资源行或投影行时，同一事务内软删指向它的 API 映射行、回收授权行及其 `depend_on` 子权限，并递增受影响角色的授权版本、登记缓存失效；授权行上的内联条件存在行上的列里，随授权行软删，没有独立的条件回收步骤。这段序列目前由 `ResourceDeletionDomainServiceImpl.deleteResources`、`ProjectionCleanupDomainServiceImpl.recycleTargetGrants` 和 `TypeDefinitionAppServiceImpl.deleteTypesByIds` 的 TYPE_DEFINITION 投影级联各自编排（[T-ACCESS-171](T-ACCESS-171.md)）。映射行随行软删在统一删除入口、投影清理和类型删除里是分别加入的，类型删除里的这一步没有测试。本卡把这段序列收拢为一个领域方法，后续同类改动只需要改这个方法。本卡同时承接阶段二的最终全量回归与准出条件。

## 范围

| 位置 | 改动内容 |
|---|---|
| `access-service`（`resource`） | `ResourceDeletionDomainService` 新增不取锁的领域方法（建议名 `recycleResourceFootprint(tenantId, resourceIds, deletedAt)`）：盘点指向这些资源行的 API 映射行 → 软删映射行（递增所属服务的准入快照配置代次）→ 经授权事实门面 `recycleGrantsOnResources` 回收授权行及 `depend_on` 子权限（含 `role_grant_version` 递增与行数守卫）；返回受影响角色与服务编码，由调用方登记 `PermissionChangeContext`。 |
| `access-service`（`resource` / `projection` / `type`） | `deleteResources`、`ProjectionCleanupDomainServiceImpl` 的目标侧回收、`deleteTypesByIds` 的投影级联改为调用上述方法，不再各自调用 `ResourceApiMappingDomainService.softDeleteWithResources` 与 `RoleResourcePermissionDomainService.recycleGrantsOnResources`；资源行软删仍由现有各类执行。 |
| `access-service`（测试） | `ResourceDeletionDomainServiceImplTest`、`ProjectionCleanupDomainServiceImplTest`、`TypeDefinitionAppServiceImplTest` 的顺序断言改为对共享方法的断言；类型删除路径补映射行随行软删的回归锁；新增架构断言，锁定 `ResourceApiMappingDomainService.softDeleteWithResources` 与 `RoleResourcePermissionDomainService.recycleGrantsOnResources` 的生产调用方只剩共享方法的实现类。 |
| 文档 | 重构方案 §4.1、§5.1，服务架构「投影软删级联统一入口」，`.claude/rules/permission-coding-standards.md` §5 的入口表述同步为共享方法。 |
| 验收 | 落地后执行阶段二最终全量回归（`mvn clean install -DskipTests` 与 `mvn test -T 1C`，含容器 heavy 组与 E2E）与零残留复扫，承接 [T-ACCESS-177](T-ACCESS-177.md) 的联合验收口径。 |

## 当前口径

- **一处实现**：映射行软删、授权行与子权限回收只在共享方法里编排。失效登记（`PermissionChangeContext.markRoles` / `markServiceCodes`）留在调用方，因为各路径还要并入别的角色来源：资源删除并入 `AUTO_DEP` 重算结果，类型删除并入类型级授权的持有角色。
- **结果等价**：合并前后，映射行与所属服务准入快照配置代次、授权行及子权限、`role_grant_version`、登记的角色与服务编码集合逐项一致。
- **类型删除的顺序**：`deleteTypesByIds` 保持现有顺序——先对 TYPE_DEFINITION 投影行做级联（映射行、投影行、投影行授权），再软删类型级授权行（含 `depend_on` 子权限）。共享方法只承接投影行这一段，类型级授权行不经过它。
- **锁与写入边界不变**：共享方法不取锁，调用方继续在已持 `RESOURCE_ENTITY` 锁的事务内调用。授权行写入仍只经授权事实门面，共享方法不放进授权事实门面（保持其 mapper-only 硬契约）。`GrantRowWriteBoundaryTest` 与 `ResourceSoftDeleteBoundaryTest` 的白名单不变。
- **阶段二最终验收**：本卡是阶段二最后一张卡，`done` 即标志阶段二达成准出条件，解锁阶段三（SAS OAuth2/OIDC、网关非对称签名与两层快照、SDK 解耦）拆卡与启动。

## 验收对照

- [ ] 资源删除（`deleteResources`）、投影清理的目标侧回收、类型删除（`deleteTypesByIds` 的 TYPE_DEFINITION 投影级联）对「指向被删资源行的 API 映射行软删、授权行及 `depend_on` 子权限回收」只经 `ResourceDeletionDomainService` 的同一个领域方法实现；`ResourceApiMappingDomainService.softDeleteWithResources` 与 `RoleResourcePermissionDomainService.recycleGrantsOnResources` 的生产调用方只剩该方法的实现类（架构测试锁定）。
- [ ] 合并前后数据结果逐项一致：映射行与所属服务准入快照配置代次、授权行及子权限、`role_grant_version`、登记的角色与服务编码集合；`deleteTypesByIds` 先处理 TYPE_DEFINITION 投影行、后软删类型级授权行的顺序不变。
- [ ] `ResourceDeletionDomainServiceImplTest`、`ProjectionCleanupDomainServiceImplTest`、`TypeDefinitionAppServiceImplTest` 按共享方法重写断言后通过；类型删除路径的映射行随行软删有回归锁；`ProjectionCleanupPgIT`、`TypeDefinitionProjectionPgIT`、`InterfaceAdmissionPgIT` 通过。
- [ ] 共享方法不取锁，调用方仍在已持 `RESOURCE_ENTITY` 锁的事务内调用；`GrantRowWriteBoundaryTest`、`ResourceSoftDeleteBoundaryTest` 白名单不变且双向锁定通过。
- [ ] 重构方案 §4.1、§5.1，服务架构「投影软删级联统一入口」与权限面编码规范 §5 的入口表述同步为共享方法，不再有各自编排的描述。
- [ ] 阶段二最终验收（自 T-ACCESS-177 移入）：确认本机 9100 端口空闲后，根目录执行 `mvn clean install -DskipTests` 与完整回归 `mvn test -T 1C`（不带 `-DskipE2E` 与 `-DskipHeavyIT`，整文件落盘），全模块测试、容器组与 E2E（含操作覆盖传播跨服务用例）全部 0 失败 0 跳过；零残留复扫确认三条删除路径不再有各自编排的调用；T-ACCESS-169 ~ T-ACCESS-177 与 T-ACCESS-179 的 `design_writeback` 全部 `done`。

## 非目标 / 遗留

- 不把 TYPE_DEFINITION 投影行的资源行软删并入 `deleteResources`，不改变各路径的波及集、取锁顺序与失效广播范围。
- 不改授权事实门面、`AutoGrantMaterializationDomainService` 与依赖编译的现有行为。
