---
doc_type: task
id: T-PERM-124
title: 角色同步与成员关系同步的角色类型收口
status: proposed
plan: docs/plans/architecture-boundary-remediation-plan.md
domain: access-service
design_refs:
  - docs/design/access-service-api-contract.md
  - docs/design/extension-guide.md
  - docs/design/engine/core-flows.md
  - docs/design/schema/access-service.sql
depends_on:
  - T-PERM-118
acceptance:
  - "abstract-role/sync 与 full-sync 对系统预置角色类型一律拒绝，只有自定义 role_type（is_system=false）可同步；白名单声明 BASIC_ROLE 或 PERSONAL 不生效。"
  - "user-role/sync 与 full-sync 绑定 PERSONAL 目标时拒绝；BASIC_ROLE 目标在服务白名单声明后照常绑定，未声明仍为 SERVICE_TYPE_NOT_ALLOWED。"
  - "拒绝先于版本写入与任何事实写入；各入口有测试锁定，并有在旧实现下失败的用例。"
  - "同步相关测试中以 BASIC_ROLE 作为同步样例类型的夹具改为自定义类型码后测试通过。"
  - "同步入口的拒绝提示说明文字与实际支持面一致；契约总册 §10.6、§19.4、§19.9，接入指南与 schema 的 abstract_role 表注释改为当前口径，角色管理页前端代码注释中「ORG/POSITION 由外部同步生成」的表述订正；CHANGELOG 记录不兼容变更。"
  - "access-service 单测轨道通过；涉及同步的容器测试通过。"
design_writeback:
  required: true
  status: pending
last_updated: 2026-11-25
---

## 背景

来源：[T-PERM-118](T-PERM-118.md) 的核查结论。契约总册 §19.4 写同步的 `roleTypeCode`「均为调用方自有类型」，§19.9 的拒绝清单只有保留键与 GROUP_ROLE。当前实现对声明了 `BASIC_ROLE` 或 `PERSONAL` 的服务两条通道都放行；`abstract-role/sync` 按业务键定位同名已有角色并直接改写（`AbstractRoleSyncAppServiceImpl.applyToTargetWithExisting`），不区分该行的创建来源。全量同步的差异清理只处理该服务自己同步过的行。

场景：管理员登记「人事系统」时，在扩展属性里写了 `{"syncTypes":{"roleTypeCodes":["BASIC_ROLE"]}}`。人事系统用自己的服务凭证调用 `abstract-role/sync`，传 `roleExternalId=finance-auditor`、`operation=DISABLE`。管理台创建的这个角色被停用，持有者立即失去权限。白名单由管理员配置、接入指南只教自有类型，所以没有接入方触发。

以上行为由读代码得出，未运行实证；本卡的拒绝用例在旧实现下失败即为实证。

## 范围

- `AbstractRoleSyncAppServiceImpl` 的 `sync` 与 `fullSync`：系统预置角色类型在入口拒绝，先于服务-类型白名单。
- `UserRoleSyncAppServiceImpl` 的 `sync` 与 `fullSync`：`PERSONAL` 目标拒绝。
- 预置类型的判定取类型定义的 `is_system`；写入路径使用数据库新鲜读取，批量路径不循环单条解析。
- 测试：各入口的拒绝用例与旧实现下失败的实证；以 BASIC_ROLE 作为同步样例类型的测试夹具改为自定义类型码。
- 文档与注释：契约总册 §10.6、§19.4、§19.9，接入指南的角色同步说明，核心流程，schema 的 `abstract_role` 表注释；角色管理页前端代码注释（`views/system/role/utils` 的 `hook.ts`、`perms.ts`、`types.ts`）中「ORG/POSITION 由外部同步生成」改为由能力写编排层同事务维护，只改注释不改行为；CHANGELOG。

## 当前口径

（2026-11-25 用户确认）

- 角色同步（`abstract-role/sync|full-sync`）只接受自定义 role_type。`BASIC_ROLE`、`PERSONAL` 与 `GROUP_ROLE` 一样在入口拒绝，沿用 `ROLE_TYPE_MISMATCH(20022)`，不新增错误码；保留键 `ORG`、`POSITION` 的 `LOCAL_PROJECTION_IMMUTABLE(20045)` 不变。
- 成员关系同步（`user-role/sync|full-sync`）：`BASIC_ROLE` 是普通角色，服务声明后可绑定；`PERSONAL` 拒绝，沿用 `20022`；`GROUP_ROLE` 与保留键的既有拒绝不变。
- 两个通道共用白名单字段 `syncTypes.roleTypeCodes`，声明 `BASIC_ROLE` 只对成员关系同步有意义。

权威回写位置：契约总册 §10.6（[角色类型支持矩阵](../../docs/design/access-service-api-contract.md#contract-section-10-6)）、§19.4、§19.9、[接入指南](../../docs/design/extension-guide.md)、[核心流程](../../docs/design/engine/core-flows.md)、[schema](../../docs/design/schema/access-service.sql)。

## 验收对照

- [ ] abstract-role/sync 与 full-sync 对系统预置角色类型一律拒绝，只有自定义 role_type（is_system=false）可同步；白名单声明 BASIC_ROLE 或 PERSONAL 不生效。
- [ ] user-role/sync 与 full-sync 绑定 PERSONAL 目标时拒绝；BASIC_ROLE 目标在服务白名单声明后照常绑定，未声明仍为 SERVICE_TYPE_NOT_ALLOWED。
- [ ] 拒绝先于版本写入与任何事实写入；各入口有测试锁定，并有在旧实现下失败的用例。
- [ ] 同步相关测试中以 BASIC_ROLE 作为同步样例类型的夹具改为自定义类型码后测试通过。
- [ ] 同步入口的拒绝提示说明文字与实际支持面一致；契约总册 §10.6、§19.4、§19.9，接入指南与 schema 的 abstract_role 表注释改为当前口径，角色管理页前端代码注释中「ORG/POSITION 由外部同步生成」的表述订正；CHANGELOG 记录不兼容变更。
- [ ] access-service 单测轨道通过；涉及同步的容器测试通过。

## 非目标 / 遗留

不引入角色类型级所有权声明（资源侧的形态）。两个服务声明同一个自定义 role_type 时，后同步者仍可改写前者写入的同名角色行；这一边界由读代码得出，是否处理待用户确认，不在本卡范围。

不自动启动本计划外暂缓事项。新发现缺陷或范围变化须先核实；有现有任务/问题载体则回链，无载体且暂不可执行才按治理登记。
