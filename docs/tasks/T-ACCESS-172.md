---
doc_type: task
id: T-ACCESS-172
title: 操作模型去位掩码、操作蕴含 DAG 与依赖图操作 ID 化（2B-1）
status: proposed
plan: docs/plans/iam-architecture-refactoring-plan.md
domain: cross-service
design_refs:
  - docs/design/iam-architecture-refactoring-design.md#s2-1-no-bitmask
  - docs/design/iam-architecture-refactoring-design.md#s5-3-dependency
  - docs/design/dependency-auto-grant.md
  - docs/design/access-service-api-contract.md
  - docs/design/project-rules.md#74-日期时间类型
  - docs/design/dto-field-coverage.md
depends_on:
  - T-ACCESS-171
acceptance:
  - "Flyway `V1__init_schema.sql` 完成：`operation_permission` 移除 `binary_bit`/`inherit_mask`；新增 `operation_implication` 表（无物理外键、`CHECK (parent_op_id <> implied_op_id)`、唯一索引）并按既有种子映射口径展开初始覆盖边；`role_resource_permission` 将 `granted_bits` 替换为 `operation_permission_id BIGINT NOT NULL` 与联合索引；`permission_dependency_declaration` 改为 `source_operation_id` + `required_operation_ids JSONB`（更新 `ck_dependency_declaration_state`）；`resource_dependency` 改为每目标操作独立边行与新部分唯一索引。"
  - "实现操作蕴含关系写入口（持 `RESOURCE_ENTITY` 锁与迭代式禁环校验，禁止双向互相覆盖）与操作删除全引用守卫（覆盖授权行、接口映射、`operation_implication`、`PERM_MUTEX`、依赖声明与编译图）；系统类型与自定义类型删除操作均触发依赖声明重编译与 `AUTO_DEP` 重算。"
  - "自动授权依赖图升级：判环切换为迭代式增量拓扑序判环；资源停用（`status = 0`）暂停作为 `AUTO_DEP` 传播节点且启停触发受影响角色重算；`AutoGrantEngineContractPgIT` 按 DAG 传递覆盖口径更新并通过。"
  - "`BusinessKeyUtil`、`perm-common` / `access-service` 公开 DTO（`OperationPermissionResp`、`RolePermissionItemResp` 等）完成去位掩码切换，无 `binaryBit`/`grantedBits`/`inheritMask` 写读路径；相关单测与容器测试通过。"
design_writeback:
  required: true
  status: pending
last_updated: 2026-12-06
---

## 背景

依据[重构方案 §2.1](../design/iam-architecture-refactoring-design.md#s2-1-no-bitmask) 与 [§5.3](../design/iam-architecture-refactoring-design.md#s5-3-dependency)，当前 64 位位掩码模型受限于单类型 63 个操作上限、位运算导致 SQL 无法走索引下推且 `inherit_mask` 无法表达清晰的 DAG 传递覆盖，依赖声明与编译图同样耦合位掩码。本卡在里程碑 2B 首步完成存储、操作蕴含 DAG、依赖图与共享 DTO 的去位掩码迁移，为 [T-ACCESS-173](T-ACCESS-173.md) 三执行器引擎重写与 [T-ACCESS-174](T-ACCESS-174.md) 前端切透打通数据结构。

## 范围

| 位置 | 改动内容 |
|---|---|
| `V1__init_schema.sql` | `operation_permission` 删除 `binary_bit`、`inherit_mask`；新增 `operation_implication(id, tenant_id, resource_type, parent_op_id, implied_op_id, created_at, created_by)`；按既有预置映射展开初始蕴含边（原 `inherit_mask = 2` 的写操作均生成 `op -> VIEW` 边，`inherit_mask = 0` 无初始出边）；`role_resource_permission` 将 `granted_bits` 替换为 `operation_permission_id BIGINT NOT NULL` 与联合索引；`permission_dependency_declaration` 改 `source_operation_id BIGINT` + `required_operation_ids JSONB`；`resource_dependency` 改为每目标操作独立边行（`source_operation_id`, `required_operation_id`）及新部分唯一索引。 |
| `access-service`（`type`/`grant`/`resource`） | 新增操作蕴含边增/删 API 与 DomainService（持 `RESOURCE_ENTITY` 锁、校验同租户同类型有效操作、加载该类型全量边迭代式判环禁止有向环）；补齐操作删除六类引用守卫并让系统/自定义类型删除操作均触发依赖声明重编译与 `AUTO_DEP` 重算；`TombstoneIdentity` 切 `operationPermissionId`；替换依赖图逐边 BFS/递归 DFS 为迭代式增量拓扑序判环；资源启停触发 `AUTO_DEP` 传播状态重算。 |
| `perm-sdk/perm-common` + `access-service` DTO | `BusinessKeyUtil` 移除位掩码业务键形态；`OperationPermissionResp`、`RolePermissionItemResp` 等 DTO 移除 `binaryBit`/`inheritMask`/`grantedBits`，统一为 `operationPermissionId` / `operationCode` / `impliedOperationIds`（按需）；同步更新 `AutoGrantEngineContractPgIT` 等契约测试。 |

## 当前口径

- **传递覆盖显式取代旧口径**：操作覆盖语义统一为「DAG 传递覆盖、写时禁环」，显式取代 `dependency-auto-grant.md` 中非传递与相互覆盖约定。
- **种子映射与自定义操作默认值**：预置操作按原 `(binary_bit, inherit_mask)` 确定性生成初始 `operation_implication` 边；租户新建自定义操作默认无出边，由管理员显式配置。
- **多目标操作保留**：`permission_dependency_declaration.required_operation_ids` 使用正整数 ID 的 JSONB 数组（`compile_status = 'RESOLVED'` 时 `jsonb_array_length > 0`），`resource_dependency` 按每条目标操作展开独立边行，避免同资源对多目标操作唯一键冲突。
- **防写放大边界不变**：继续维持「仅显式实例 `MANUAL` 作为种子、`scope_all` 与树继承不触发写时物化」。

## 验收对照

- [ ] Flyway `V1__init_schema.sql` 完成：`operation_permission` 移除 `binary_bit`/`inherit_mask`；新增 `operation_implication` 表（无物理外键、`CHECK (parent_op_id <> implied_op_id)`、唯一索引）并按既有种子映射口径展开初始覆盖边；`role_resource_permission` 将 `granted_bits` 替换为 `operation_permission_id BIGINT NOT NULL` 与联合索引；`permission_dependency_declaration` 改为 `source_operation_id` + `required_operation_ids JSONB`（更新 `ck_dependency_declaration_state`）；`resource_dependency` 改为每目标操作独立边行与新部分唯一索引。
- [ ] 实现操作蕴含关系写入口（持 `RESOURCE_ENTITY` 锁与迭代式禁环校验，禁止双向互相覆盖）与操作删除全引用守卫（覆盖授权行、接口映射、`operation_implication`、`PERM_MUTEX`、依赖声明与编译图）；系统类型与自定义类型删除操作均触发依赖声明重编译与 `AUTO_DEP` 重算。
- [ ] 自动授权依赖图升级：判环切换为迭代式增量拓扑序判环；资源停用（`status = 0`）暂停作为 `AUTO_DEP` 传播节点且启停触发受影响角色重算；`AutoGrantEngineContractPgIT` 按 DAG 传递覆盖口径更新并通过。
- [ ] `BusinessKeyUtil`、`perm-common` / `access-service` 公开 DTO（`OperationPermissionResp`、`RolePermissionItemResp` 等）完成去位掩码切换，无 `binaryBit`/`grantedBits`/`inheritMask` 写读路径；相关单测与容器测试通过。

## 非目标 / 遗留

- 不在本卡拆解三执行器引擎内部实现（归 [T-ACCESS-173](T-ACCESS-173.md)）。
- 不在本卡移除前端 `source-chain.ts` 与操作覆盖 UI（归 [T-ACCESS-174](T-ACCESS-174.md)）；`PERM_MUTEX` 与 `operation_permission_id` 及 CEL 互斥缓存失效归 [T-ACCESS-175](T-ACCESS-175.md)（本卡保证 `PERM_MUTEX` 正常编译通过并引用操作 ID）。
