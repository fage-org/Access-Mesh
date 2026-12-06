---
doc_type: task
id: T-ACCESS-170
title: 主体/组织/角色规范化、取消菜单投影与统一投影清理（2A-2）
status: proposed
plan: docs/plans/iam-architecture-refactoring-plan.md
domain: cross-service
design_refs:
  - docs/design/iam-architecture-refactoring-design.md#module-3-subject-org-role
  - docs/design/iam-architecture-refactoring-design.md#s4-3-lock-order
  - docs/design/default-org-tree-user-lifecycle.md
  - docs/design/redis-transaction-locks.md#subject-lifecycle-lock
  - docs/design/access-service-architecture.md#tree-write-lock
  - docs/design/access-service-api-contract.md
depends_on:
  - T-ACCESS-168
acceptance:
  - "取消 `resource_entity(MENU)` 逐行投影与 `SYS_MENU` 树写锁：菜单管理与访问控制统一走类型级 `MENU:*` 门禁，清除菜单写入链路及自举固定图中的菜单资源投影逻辑。"
  - "建立 `ProjectionCleanupDomainService` 统一承接 `USER`/`ORG`/`ROLE` 本地投影实体软删时的级联清理（`resource_entity` 投影行、目标侧授权行及 `depend_on` 子权限、删角色同事务软删 `user_role` 与持有授权行、缓存失效登记）；`UserWriteAppServiceImpl` 停用与删除租户用户后同事务提交后立即调用 `StpUtil.logout(userId)` 吊销原生会话。"
  - "完成组织与角色表结构规范化：`sys_user_org` 新增 `tree_config_id BIGINT NOT NULL` 与默认树主组织唯一部分索引；`sys_org.org_type` 收紧为 `SMALLINT NOT NULL CHECK (org_type IN (1, 2))` 并移除死列 `sys_org.path` 及索引 `idx_org_path`；彻底清除已退役 `GROUP_ROLE` 枚举/种子/兼容分支；冻结 `PERSONAL` 手工创建入口。"
  - "修正 `RoleManageAppServiceImpl.deleteRoles` 锁序（`RESOURCE_ENTITY` 锁提前到一切 `resource_entity` 写操作之前，紧随 `ABSTRACT_ROLE` 锁与主体事务锁），全部批量 `FOR UPDATE` 查询补齐 `ORDER BY id`；对应单测与 PG 容器测试全部通过。"
design_writeback:
  required: true
  status: pending
last_updated: 2026-12-06
---

## 背景

依据[重构方案 §4](../design/iam-architecture-refactoring-design.md#module-3-subject-org-role)，当前菜单逐行投影至 `resource_entity(MENU)` 增加维护负担与多余树锁，`USER`/`ORG`/`ROLE` 软删投影清理分散在多处服务且停用/删除用户未即时吊销原生会话，`sys_user_org` 缺乏 `tree_config_id` 导致每次校验需展开整棵默认树，`sys_org.org_type` 与死列 `sys_org.path`、`GROUP_ROLE` 残留及 `deleteRoles` 锁序隐患长期拖累并发可靠性。本卡统一完成主体、组织、角色与本地投影域的减法与规范化。

## 范围

| 位置 | 改动内容 |
|---|---|
| `V1__init_schema.sql` | `sys_user_org` 增加 `tree_config_id BIGINT NOT NULL` 与默认树 `is_primary = true` 唯一部分索引；`sys_org.org_type` 改为 `SMALLINT NOT NULL CHECK (org_type IN (1, 2))`；删除 `sys_org.path` 列及 `idx_org_path` 索引；移除 `GROUP_ROLE` 种子与约束残留。 |
| `access-service`（`menu`/`projection`/`infrastructure`） | 移除 `resource_entity(MENU)` 逐行投影写入与自举菜单投影种子；移除 `TreeLockTarget.SYS_MENU` 树锁（锁序收敛为 `SYS_ORG → ABSTRACT_ROLE → 主体事务锁 → RESOURCE_ENTITY`）；菜单接口与菜单派生逻辑统一按类型级 `MENU:*` 执行门禁。 |
| `access-service`（`projection`/`user`/`org`/`role`） | 新建 `ProjectionCleanupDomainService`，统一 `USER`/`ORG`/`ROLE` 软删投影与关联授权/绑定清理；`UserWriteAppServiceImpl` 停用与删除用户提交后调用 `StpUtil.logout(userId)`；`sys_user_org` 读写与 `single_assoc`/`is_primary` 校验切至 `(tenant_id, user_id, tree_config_id)` 维度（非默认树禁写 `is_primary = true`）；消除 `org_type` 字符串/数字混判；删除 `GROUP_ROLE` 全仓残留并冻结 `PERSONAL` 手工创建入口。 |
| 锁序与行锁安全 | 修正 `RoleManageAppServiceImpl.deleteRoles`，在一切 `resource_entity` 写操作之前（紧随 `ABSTRACT_ROLE` 锁与主体事务锁之后）获取 `RESOURCE_ENTITY` 锁；核查并补齐全部批量 `FOR UPDATE` Mapper 查询的 `ORDER BY id`。 |

## 当前口径

- **跨存储锁序**：严格保持 `SYS_ORG → ABSTRACT_ROLE → 主体事务锁（PG 咨询锁） → RESOURCE_ENTITY`，仅获取各入口所需子集；已持有 `RESOURCE_ENTITY` 锁的入口不得反向申请更高序锁或更新低序表行。
- **菜单访问控制**：不再在 `resource_entity` 表维护菜单实例投影，管理入口与菜单可见性统一按类型级 `MENU:*` 授权判断（声明式 `visibility_rules` 归阶段四 §9.1，不在本卡实现）。
- **用户停用/删除会话吊销**：事务提交后立即执行 `StpUtil.logout(userId)`，防止已登录会话在 TTL 内继续访问白名单或自服务接口。
- **`PERSONAL` 角色边界**：仅冻结手工创建入口，不破坏既有模型结构，待未来明确定义生命周期后另行立项。
- **与 `T-ACCESS-171` 协作边界**：`ProjectionCleanupDomainService` 清理目标侧授权行时对 `role_grant_version` 的递增在 [T-ACCESS-171](T-ACCESS-171.md) 建表后接入同一事务。

## 验收对照

- [ ] 取消 `resource_entity(MENU)` 逐行投影与 `SYS_MENU` 树写锁：菜单管理与访问控制统一走类型级 `MENU:*` 门禁，清除菜单写入链路及自举固定图中的菜单资源投影逻辑。
- [ ] 建立 `ProjectionCleanupDomainService` 统一承接 `USER`/`ORG`/`ROLE` 本地投影实体软删时的级联清理（`resource_entity` 投影行、目标侧授权行及 `depend_on` 子权限、删角色同事务软删 `user_role` 与持有授权行、缓存失效登记）；`UserWriteAppServiceImpl` 停用与删除租户用户后同事务提交后立即调用 `StpUtil.logout(userId)` 吊销原生会话。
- [ ] 完成组织与角色表结构规范化：`sys_user_org` 新增 `tree_config_id BIGINT NOT NULL` 与默认树主组织唯一部分索引；`sys_org.org_type` 收紧为 `SMALLINT NOT NULL CHECK (org_type IN (1, 2))` 并移除死列 `sys_org.path` 及索引 `idx_org_path`；彻底清除已退役 `GROUP_ROLE` 枚举/种子/兼容分支；冻结 `PERSONAL` 手工创建入口。
- [ ] 修正 `RoleManageAppServiceImpl.deleteRoles` 锁序（`RESOURCE_ENTITY` 锁提前到一切 `resource_entity` 写操作之前，紧随 `ABSTRACT_ROLE` 锁与主体事务锁），全部批量 `FOR UPDATE` 查询补齐 `ORDER BY id`；对应单测与 PG 容器测试全部通过。

## 非目标 / 遗留

- 不在本卡引入声明式 `sys_menu.visibility_rules`（归阶段四 §9.1）。
- 不在本卡新增 `role_grant_version` 表与 `ResourceDeletionDomainService`（归 [T-ACCESS-171](T-ACCESS-171.md)）。
