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
acceptance:
  - "资源删除（`deleteResources`）、投影清理的目标侧回收、类型删除（`deleteTypesByIds` 的 TYPE_DEFINITION 投影级联）对「指向被删资源行的 API 映射行软删、授权行及 `depend_on` 子权限回收、内联条件回收」只经 `ResourceDeletionDomainService` 的同一个领域方法实现；`ResourceApiMappingDomainService.softDeleteWithResources` 与 `RoleResourcePermissionDomainService.recycleGrantsOnResources` 的生产调用方只剩该方法的实现类（架构测试锁定）。"
  - "合并前后数据结果逐项一致：映射行与所属服务准入快照配置代次、授权行及子权限、内联条件、`role_grant_version`、登记的角色与服务编码集合；`deleteTypesByIds` 先软删类型级授权行再处理投影行。"
  - "`ResourceDeletionDomainServiceImplTest`、`ProjectionCleanupDomainServiceImplTest`、`TypeDefinitionAppServiceImplTest` 按共享方法重写断言后通过；类型删除路径的映射行随行软删有回归锁；`ProjectionCleanupPgIT`、`TypeDefinitionProjectionPgIT`、`InterfaceAdmissionPgIT` 通过。"
  - "共享方法不取锁，调用方仍在已持 `RESOURCE_ENTITY` 锁的事务内调用；`GrantRowWriteBoundaryTest`、`ResourceSoftDeleteBoundaryTest` 白名单不变且双向锁定通过。"
  - "重构方案 §4.1、§5.1，服务架构「投影软删级联统一入口」与权限面编码规范 §5 的入口表述同步为共享方法，不再有各自编排的描述。"
design_writeback:
  required: true
  status: pending
last_updated: 2026-12-08
---

## 背景

[重构方案 §4.1](../design/iam-architecture-refactoring-design.md#module-3-subject-org-role) 与 [§5.1](../design/iam-architecture-refactoring-design.md#module-4-resource) 要求：删除资源行或投影行时，同一事务内软删指向它的 API 映射行、回收授权行及其 `depend_on` 子权限、按引用归零回收行上内联条件，并递增受影响角色的授权版本、登记缓存失效。这段序列目前由 `ResourceDeletionDomainServiceImpl.deleteResources`、`ProjectionCleanupDomainServiceImpl.recycleTargetGrants` 和 `TypeDefinitionAppServiceImpl.deleteTypesByIds` 的 TYPE_DEFINITION 投影级联各自编排（[T-ACCESS-171](T-ACCESS-171.md)）。映射行随行软删在统一删除入口、投影清理和类型删除里是分别加入的，类型删除里的这一步没有测试。本卡把这段序列收拢为一个领域方法，后续同类改动只需要改这个方法。

## 范围

| 位置 | 改动内容 |
|---|---|
| `access-service`（`resource`） | `ResourceDeletionDomainService` 新增不取锁的领域方法（建议名 `recycleResourceFootprint(tenantId, resourceIds, deletedAt)`）：盘点指向这些资源行的 API 映射行 → 软删映射行（递增所属服务的准入快照配置代次）→ 经授权事实门面 `recycleGrantsOnResources` 回收授权行及 `depend_on` 子权限（含 `role_grant_version` 递增与行数守卫）→ 按引用归零回收行上内联条件；返回受影响角色、内联条件与服务编码，由调用方登记 `PermissionChangeContext`。 |
| `access-service`（`resource` / `projection` / `type`） | `deleteResources`、`ProjectionCleanupDomainServiceImpl` 的目标侧回收、`deleteTypesByIds` 的投影级联改为调用上述方法，不再各自调用 `ResourceApiMappingDomainService.softDeleteWithResources` 与 `RoleResourcePermissionDomainService.recycleGrantsOnResources`；资源行软删仍由现有各类执行。 |
| `access-service`（测试） | `ResourceDeletionDomainServiceImplTest`、`ProjectionCleanupDomainServiceImplTest`、`TypeDefinitionAppServiceImplTest` 的顺序断言改为对共享方法的断言；类型删除路径补映射行随行软删的回归锁；新增架构断言，锁定 `ResourceApiMappingDomainService.softDeleteWithResources` 与 `RoleResourcePermissionDomainService.recycleGrantsOnResources` 的生产调用方只剩共享方法的实现类。 |
| 文档 | 重构方案 §4.1、§5.1，服务架构「投影软删级联统一入口」，`.claude/rules/permission-coding-standards.md` §5 的入口表述同步为共享方法。 |

## 当前口径

- **一处实现**：映射行软删、授权行与子权限回收、内联条件回收只在共享方法里编排。失效登记（`PermissionChangeContext.markRoles` / `markServiceCodes`）留在调用方，因为各路径还要并入别的角色来源：资源删除并入 `AUTO_DEP` 重算结果，类型删除并入类型级授权的持有角色。
- **结果等价**：合并前后，映射行与所属服务准入快照配置代次、授权行及子权限、内联条件、`role_grant_version`、登记的角色与服务编码集合逐项一致。
- **类型删除的先后顺序**：`deleteTypesByIds` 先软删类型级授权行（含 `depend_on` 子权限），再对 TYPE_DEFINITION 投影行调用共享方法。内联条件按引用归零回收，顺序反了的时候，同时被两侧授权行引用的条件不会被回收。正常数据下内联条件与授权行一对一，这种共享引用只出现在防御分支；顺序约束保证合并在防御分支上的结果也不变。
- **锁与写入边界不变**：共享方法不取锁，调用方继续在已持 `RESOURCE_ENTITY` 锁的事务内调用。授权行写入仍只经授权事实门面，共享方法不放进授权事实门面（保持其 mapper-only 硬契约）。`GrantRowWriteBoundaryTest` 与 `ResourceSoftDeleteBoundaryTest` 的白名单不变。
- **与 [T-ACCESS-175](T-ACCESS-175.md) 不设先后依赖**：本卡先完成时，各删除路径的孤儿条件回收由该卡在共享方法内一次移除。

## 验收对照

- [ ] 资源删除（`deleteResources`）、投影清理的目标侧回收、类型删除（`deleteTypesByIds` 的 TYPE_DEFINITION 投影级联）对「指向被删资源行的 API 映射行软删、授权行及 `depend_on` 子权限回收、内联条件回收」只经 `ResourceDeletionDomainService` 的同一个领域方法实现；`ResourceApiMappingDomainService.softDeleteWithResources` 与 `RoleResourcePermissionDomainService.recycleGrantsOnResources` 的生产调用方只剩该方法的实现类（架构测试锁定）。
- [ ] 合并前后数据结果逐项一致：映射行与所属服务准入快照配置代次、授权行及子权限、内联条件、`role_grant_version`、登记的角色与服务编码集合；`deleteTypesByIds` 先软删类型级授权行再处理投影行。
- [ ] `ResourceDeletionDomainServiceImplTest`、`ProjectionCleanupDomainServiceImplTest`、`TypeDefinitionAppServiceImplTest` 按共享方法重写断言后通过；类型删除路径的映射行随行软删有回归锁；`ProjectionCleanupPgIT`、`TypeDefinitionProjectionPgIT`、`InterfaceAdmissionPgIT` 通过。
- [ ] 共享方法不取锁，调用方仍在已持 `RESOURCE_ENTITY` 锁的事务内调用；`GrantRowWriteBoundaryTest`、`ResourceSoftDeleteBoundaryTest` 白名单不变且双向锁定通过。
- [ ] 重构方案 §4.1、§5.1，服务架构「投影软删级联统一入口」与权限面编码规范 §5 的入口表述同步为共享方法，不再有各自编排的描述。

## 非目标 / 遗留

- 不把 TYPE_DEFINITION 投影行的资源行软删并入 `deleteResources`，不改变各路径的波及集、取锁顺序与失效广播范围。
- 不改授权事实门面、`AutoGrantMaterializationDomainService` 与依赖编译的现有行为。
