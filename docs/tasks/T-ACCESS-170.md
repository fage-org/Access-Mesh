---
doc_type: task
id: T-ACCESS-170
title: 主体/组织/角色规范化、取消菜单投影与统一投影清理（2A-2）
status: done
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
  - "取消 `resource_entity(MENU)` 逐行投影：菜单管理与访问控制统一走类型级 `MENU:*` 门禁，菜单写入链路及自举固定图中的菜单资源投影逻辑清除；`SYS_MENU` 树写锁保留为只保护菜单树自身的单表锁，退出跨库锁序。"
  - "建立 `ProjectionCleanupDomainService` 统一承接 `USER`/`ORG`/`ROLE` 本地投影实体软删时的级联清理（`resource_entity` 投影行、目标侧授权行及 `depend_on` 子权限、删角色同事务软删 `user_role` 与持有授权行、缓存失效登记）；`UserWriteAppServiceImpl` 停用与删除租户用户后同事务提交后立即调用 `StpUtil.logout(userId)` 吊销原生会话。"
  - "完成组织与角色表结构规范化：`sys_user_org` 新增 `tree_config_id BIGINT NOT NULL` 与默认树主组织唯一部分索引；`sys_org.org_type` 收紧为 `SMALLINT NOT NULL CHECK (org_type IN (1, 2))` 并移除死列 `sys_org.path` 及索引 `idx_org_path`；彻底清除已退役 `GROUP_ROLE` 枚举/种子/兼容分支；冻结 `PERSONAL` 手工创建入口。"
  - "修正 `RoleManageAppServiceImpl.deleteRoles` 锁序（`RESOURCE_ENTITY` 锁提前到一切 `resource_entity` 写操作之前，紧随 `ABSTRACT_ROLE` 锁与主体事务锁），全部批量 `FOR UPDATE` 查询补齐 `ORDER BY id`；对应单测与 PG 容器测试全部通过。"
design_writeback:
  required: true
  status: done
last_updated: 2026-12-07
---

## 背景

依据[重构方案 §4](../design/iam-architecture-refactoring-design.md#module-3-subject-org-role)，改造前菜单逐行投影至 `resource_entity(MENU)` 增加维护负担与多余树锁，`USER`/`ORG`/`ROLE` 软删投影清理分散在多处服务且停用/删除用户未即时吊销原生会话，`sys_user_org` 缺乏 `tree_config_id` 导致每次校验需展开整棵默认树，`sys_org.org_type` 与死列 `sys_org.path`、`GROUP_ROLE` 残留及 `deleteRoles` 锁序隐患长期拖累并发可靠性。本卡统一完成主体、组织、角色与本地投影域的减法与规范化。

## 范围

| 位置 | 改动内容 |
|---|---|
| `V1__init_schema.sql` | `sys_user_org` 增加 `tree_config_id BIGINT NOT NULL` 与默认树 `is_primary = true` 唯一部分索引；`sys_org.org_type` 改为 `SMALLINT NOT NULL CHECK (org_type IN (1, 2))`；删除 `sys_org.path` 列及 `idx_org_path` 索引；移除 `GROUP_ROLE` 种子与约束残留。 |
| `access-service`（`menu`/`projection`/`infrastructure`） | 移除 `resource_entity(MENU)` 逐行投影写入与自举菜单投影种子；`SYS_MENU` 树写锁保留为只保护菜单树自身的单表锁（跨库锁序收敛为 `SYS_ORG → ABSTRACT_ROLE → 主体事务锁 → RESOURCE_ENTITY`）；菜单接口与菜单派生逻辑统一按类型级 `MENU:*` 执行门禁。 |
| `access-service`（`projection`/`user`/`org`/`role`） | 新建 `ProjectionCleanupDomainService`，统一 `USER`/`ORG`/`ROLE` 软删投影与关联授权/绑定清理（外部主体删除 `UserManageAppServiceImpl.deleteUsers` 同样接入）；`UserWriteAppServiceImpl` 停用与删除用户提交后 `StpUtil.logout(userId)`；`sys_user_org` 读写与 `single_assoc`/`is_primary` 校验切至 `(tenant_id, user_id, tree_config_id)` 维度（非默认树不写 `is_primary = true`）；消除 `org_type` 字符串/数字混判；删除 `GROUP_ROLE` 全仓残留并冻结 `PERSONAL` 手工创建入口。 |
| `access-service`（`org` 树配置写入口） | 成员归属快照守卫：改根后被移出范围内存在成员关系（默认配置改根在归属损失判定之后判定，非默认配置改根直接判定）、或删除树下存在成员关系的非默认配置时拒绝（11019 `ORG_TREE_MEMBERS_EXIST`）。 |
| 锁序与行锁安全 | 修正 `RoleManageAppServiceImpl.deleteRoles`，在一切 `resource_entity` 写操作之前（紧随 `ABSTRACT_ROLE` 锁与主体事务锁之后）获取 `RESOURCE_ENTITY` 锁；`UserWriteAppServiceImpl.deleteUser` 与 `UserManageAppServiceImpl.deleteUsers` 经统一清理回收目标侧授权，在主体事务锁之后、入口内首次读取之前取 `RESOURCE_ENTITY` 锁；核查并补齐全部批量 `FOR UPDATE` Mapper 查询的 `ORDER BY id`。 |
| 前端与 SDK 注释 | `role-manage.ts` 类型码/标签表、冲突规则与授权页主体树、用户详情角色候选去掉分组角色；`perm-common` 两个请求 DTO 注释同步（无字段变更）。 |

## 当前口径

- **跨存储锁序**：严格保持 `SYS_ORG → ABSTRACT_ROLE → 主体事务锁（PG 咨询锁） → RESOURCE_ENTITY`，仅获取各入口所需子集；已持有 `RESOURCE_ENTITY` 锁的入口不得反向申请更高序锁，写低序表（`abstract_role`、`sys_org`）须在取锁阶段已按序持有对应树写锁。
- **`SYS_MENU` 树写锁保留**：原范围与验收为取消该锁，当前口径为保留，只保护菜单树自身。菜单写事务只持这一把锁、不与其他树锁同事务，因此不在跨库锁序内，验收①按此口径落实。
- **菜单访问控制**：不在 `resource_entity` 维护菜单实例投影，管理入口（`menu/create|update|delete`）与菜单可见性统一按类型级 `MENU:*` 授权判断（`update`/`delete` 门禁由实例级改为类型级；声明式 `visibility_rules` 归阶段四 §9.1，不在本卡实现）。
- **统一投影清理**：`ProjectionCleanupDomainService` 的 `cleanupUserProjections` / `cleanupSubjectUserProjections` / `cleanupOrgProjection` / `cleanupRoleProjections` 分别由 `deleteUser`（本地租户用户）、`deleteUsers`（外部主体：主体行与 `user_role` 绑定行由调用方软删，本服务回收目标侧授权并软删 USER 投影行）、`deleteOrg`、`deleteRoles`（最终级联删除集）调用，事务与锁由调用方声明：先取主体事务锁、再取 `RESOURCE_ENTITY` 锁，且都先于入口内首次读取。顺序固定为：盘点受影响角色/服务/授权行 → 回收被删角色（组织为容器角色）持有的授权 → 软删目标侧授权行及其 `depend_on` 子权限 → 按引用归零回收内联条件 → 软删投影行 → 删角色时同事务软删 `user_role` 绑定行；盘点与软删行数不一致抛 `PERMISSION_NOT_FOUND` 整体回滚。缓存失效经 `PermissionChangeContext` 登记。
- **成员关系树维度**：`sys_user_org.tree_config_id` 在关系写入时解析为组织所属树配置（游离组织整批拒绝 11002）；`is_primary` 仅默认组织树生效，非默认树关系行恒为 false；`assign` 的 `primaryOrgId` 须落在 `orgIds` 或用户已有关系内（否则 11015）；`set-primary` 无默认树返回 11001、目标组织不在默认树返回 11014。
- **`single_assoc` 按树真正限制**：请求命中的 `single_assoc=true` 的树内，用户「已有组织归属数 + 本次新增数」超过 1 整批拒绝 10106，岗位关系不计入。`org-tree-config/update` 将 `single_assoc` 由 `false` 收紧为 `true` 时，在既有 `SYS_ORG` 锁内检查该树是否已有用户持有超过 1 条非岗位组织归属，存在同样拒绝 10106 并提示受影响人数（2026-12-08 评审补充）。
- **成员归属快照守卫**：`tree_config_id` 是关系写入时的快照，组织移出树后关系行仍指向原树。改根后被移出范围（旧根子树 − 新根子树）上存在任一成员关系时拒绝 11019：非默认配置改根直接判定；默认配置改根先过身份目录归属损失判定（11018），通过后同受本守卫约束——多关联默认树收窄时，同时挂在保留范围与移出范围的用户不失去归属，但移出范围上的关系行会让 `user-org/assign` 把主组织置到默认树之外。删除树配置时，树下存在成员关系同样拒绝。判定收敛于 `OrgTreeConfigDomainService.findUsersInRemovedRange`，只看被移出范围上是否存在关系行，不看用户是否在保留范围内另有归属；安全扩围放行。
- **用户停用/删除会话吊销**：停用（含经资料编辑入口改为停用）与删除事务提交后立即 `StpUtil.logout(userId)`，经 `markLogoutUsers` 登记由 `@PermissionChange` 切面在提交后执行；事务回滚不登出，单个用户登出失败只告警、不阻断其余登出与缓存失效。
- **`PERSONAL` 角色边界**：仅冻结手工创建入口（`abstract-role/create` 拒绝 `ROLE_TYPE_MISMATCH(20022)`，类型码与类型值两层判定），不破坏既有模型结构，更新/移动/删除/分配不受影响，待未来明确定义生命周期后另行立项。
- **`GROUP_ROLE`**：枚举、`role_type` 种子与各入口的拒绝/兼容分支全部删除，`role_type` 值 5 不复用；请求传入该类型码按未知类型码处理。
- **与 `T-ACCESS-171` 协作边界**：`ProjectionCleanupDomainService` 清理目标侧授权行时对 `role_grant_version` 的递增在 [T-ACCESS-171](T-ACCESS-171.md) 建表后接入同一事务。

## 验收对照

- [x] 取消 `resource_entity(MENU)` 逐行投影，菜单管理与访问控制统一走类型级 `MENU:*` 门禁；`SYS_MENU` 树写锁保留为只保护菜单树自身的单表锁，退出跨库锁序。锁定：`MenuWriteAppServiceTest`、`MenuWritePostgresIT`（菜单写入不产生 MENU 资源行）、`AccessBootstrapPgIT`（固定图零 MENU 投影）。
- [x] 建立 `ProjectionCleanupDomainService` 统一承接 `USER`/`ORG`/`ROLE` 本地投影实体软删时的级联清理；停用与删除租户用户后提交后立即 `StpUtil.logout(userId)`。锁定：`ProjectionCleanupDomainServiceImplTest`、`ProjectionCleanupPgIT`、`UserSessionRevocationRegistrationTest`、`UserWriteSessionRevocationPgIT`；外部主体删除接入统一清理与两条删除路径的取锁顺序锁定：`UserWriteAppServiceDeleteLockTest`、`UserManageAppServiceImplTest`（取锁顺序）、`ProjectionCleanupPgIT.deleteExternalUserShouldCleanupTargetGrants`。
- [x] 完成组织与角色表结构规范化。锁定：`AccessServiceSchemaPostgresTest.shouldNormalizeOrgAndUserOrgStructure`、`UserOrgTreeDimensionPgIT`、`UserOrgWriteAppServiceTest`、`UserOrgAppServiceTest`、`OrgTreeConfigDomainServiceResolveTest`、`RoleManageAppServiceImplTest`（PERSONAL 创建拒绝，去掉拒绝分支后两个用例失败的实证已做）。
- [x] 成员归属快照守卫：改根收窄（默认配置改根在归属损失判定之后）与删除树下有成员的非默认树配置拒绝 11019。锁定：`OrgTreeConfigAppServiceImplTest`、`OrgTreeConfigDomainServiceMemberGuardTest`、`DefaultTreeDirectoryGuardPgIT`（守卫用例在退化实现下红跑后转绿）。
- [x] 修正 `RoleManageAppServiceImpl.deleteRoles` 锁序，全部批量 `FOR UPDATE` 查询补齐 `ORDER BY id`。锁定：`RoleManageAppServiceImplTest`（取锁顺序）、`RowLockQueryOrderTest`。

## 回归证据（2026-12-07）

- **后端收口全量（最终代码）**：`mvn -B -o test -T 1C`（含容器组、E2E 与重型用例）→ `BUILD SUCCESS`（Wall Clock 12 分 06 秒）；全仓 surefire 报告按 `TEST-*.xml` 的 testcase 条目合计 3152 项，Failures 0 / Errors 0 / Skipped 0（access-service 2516 项=单测轨 1920 + 容器组 596，e2e 41 项；重型用例 `InterfaceAdmissionHeavyPgIT`、`ResourcePublicationHeavyPgIT` 已执行）。
- **成员归属快照守卫红跑**：非默认树——领域方法先落恒返回空集的退化实现，此时 `OrgTreeConfigDomainServiceMemberGuardTest`（`Tests run: 5, Failures: 3, Errors: 1`）、`OrgTreeConfigAppServiceImplTest` 的守卫嵌套类（`Tests run: 6, Failures: 4`）、`DefaultTreeDirectoryGuardPgIT`（`Tests run: 16, Failures: 3`）均因「应拒绝却放行」失败；换真实实现后三类分别为 5、22、16 项全绿。默认树（[Q-094](../pending-problems.md#q-094)）——旧实现下默认配置改根只过归属损失判定，`OrgTreeConfigAppServiceImplTest`（`Tests run: 25, Failures: 3`：拒绝用例应拒绝却放行，另两条快照守卫未被调用）、`DefaultTreeDirectoryGuardPgIT`（`Tests run: 17, Failures: 1`：新用例应拒绝却放行）失败；落实现后定向复跑两类分别为 25、17 项全绿（Failures 0 / Skipped 0）。
- **外部主体删除接入统一清理与取锁顺序的回归锁红跑（2026-12-07）**：先落只加接线、不改行为的中间态，`UserWriteAppServiceDeleteLockTest`（`Tests run: 1, Failures: 1`）、`UserManageAppServiceImplTest`（`Tests run: 23, Failures: 3`）、`ProjectionCleanupDomainServiceImplTest`（`Tests run: 10, Failures: 2, Errors: 1`）均因「应发生的取锁、统一清理或授权回收没有发生」失败，`ProjectionCleanupPgIT` 的外部主体删除用例因目标侧授权残留失败（期望 0 行、实际 2 行）；落修复后全仓单测轨道（`mvn test -T 1C -DskipTestcontainers=true -DskipE2E=true`）`BUILD SUCCESS`。
- **配套验证（2026-12-07）**：`SyncMetadataMapperPgIT` 做变异核查——临时去掉 `invalidateResourceTargets` 的租户过滤与 `markResourcesDeleted` 的 scope 过滤后 `Tests run: 3, Failures: 2`（期望 2 行、实际 3 行），随后按字节恢复 Mapper；`TestForkSlot` 的槽位有界等待用占满 4 个槽位的探针验证——多出的 fork 打印等待提示后等待，放行后用例通过，提示每 30 秒至多一次；`tools/test-fast.ps1 -Mode affected` 对未映射到测试步骤的变更的兜底经四个场景空跑验证（仅未映射路径→告警并回退 unit；仅文档→回退 unit；可映射与未映射并存→告警并执行规划步骤；工作区干净→回退 unit）。
- **前端五项门禁**：`frontend/` 依次执行 `pnpm typecheck`、`pnpm lint:check`、`pnpm test`（58 文件 / 692 项通过）、`pnpm contracts:check`（42 组通过）、`pnpm build` 全部通过。

## 非目标 / 遗留

- 不在本卡引入声明式 `sys_menu.visibility_rules`（归阶段四 §9.1）。
- 不在本卡新增 `role_grant_version` 表与 `ResourceDeletionDomainService`（归 [T-ACCESS-171](T-ACCESS-171.md)）。
- 外部同步通道删除主体的统一清理不在本卡：随 [T-ACCESS-171](T-ACCESS-171.md) 落地（[Q-095](../pending-problems.md#q-095) 已收敛）。
- 设计回写范围含不在本卡 `design_refs` 内的活文档（引擎三册、扩展指南、闭环方案、默认树恢复手册、全量同步手册、前端设计与根 README）：这些文档把已删除的 `GROUP_ROLE`、菜单逐行投影与 `SYS_MENU` 联合锁序当作现行机制描述，随本卡行为变更一并改写，不属于 [T-ACCESS-169](T-ACCESS-169.md) 遗留的存量漂移移交范围。
