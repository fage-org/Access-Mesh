---
doc_type: task
id: T-PERM-124
title: 角色同步与成员关系同步的角色类型收口
status: done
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
  status: done
last_updated: 2026-11-25
---

## 背景

来源：[T-PERM-118](T-PERM-118.md) 的核查结论。核查时契约总册 §19.4 写同步的 `roleTypeCode`「均为调用方自有类型」，§19.9 的拒绝清单只有保留键与 GROUP_ROLE；实现对声明了 `BASIC_ROLE` 或 `PERSONAL` 的服务两条通道都放行，`abstract-role/sync` 按业务键定位同名已有角色并直接改写（`AbstractRoleSyncAppServiceImpl.applyToTargetWithExisting`），不区分该行的创建来源。全量同步的差异清理只处理该服务自己同步过的行。

场景：管理员登记「人事系统」时，在扩展属性里写了 `{"syncTypes":{"roleTypeCodes":["BASIC_ROLE"]}}`。人事系统用自己的服务凭证调用 `abstract-role/sync`，传 `roleExternalId=finance-auditor`、`operation=DELETE`，管理台创建的这个角色被删除，持有者失去权限。白名单由管理员配置、接入指南只教自有类型，所以没有接入方触发。

## 范围

- `AbstractRoleSyncAppServiceImpl` 的 `sync` 与 `fullSync`：系统预置角色类型在入口拒绝，先于服务-类型白名单。
- `UserRoleSyncAppServiceImpl` 的 `sync` 与 `fullSync`：`PERSONAL` 目标拒绝。
- 预置类型的判定取 `RoleType` 枚举（预置角色类型与枚举一一对应，系统预置类型只能经租户初始化种子产生）；角色同步在类型解析后按类型值再判一次。
- 测试：各入口的拒绝用例与旧实现下失败的实证；以 BASIC_ROLE 作为同步样例类型的测试夹具改为自定义类型码。
- 文档与注释：契约总册 §10.6、§19.4、§19.9，接入指南的角色同步说明，核心流程，schema 的 `abstract_role` 表注释；角色管理页前端代码注释（`views/system/role/utils` 的 `hook.ts`、`perms.ts`、`types.ts`）中「ORG/POSITION 由外部同步生成」改为由能力写编排层同事务维护，只改注释不改行为；CHANGELOG。

## 当前口径

（2026-11-25 用户确认）

- 角色同步（`abstract-role/sync|full-sync`）只接受自定义 role_type。`BASIC_ROLE`、`PERSONAL` 与 `GROUP_ROLE` 一样在入口拒绝，沿用 `ROLE_TYPE_MISMATCH(20022)`，不新增错误码；保留键 `ORG`、`POSITION` 的 `LOCAL_PROJECTION_IMMUTABLE(20045)` 不变。
- 成员关系同步（`user-role/sync|full-sync`）：`BASIC_ROLE` 是普通角色，服务声明后可绑定；`PERSONAL` 拒绝，沿用 `20022`；`GROUP_ROLE` 与保留键的既有拒绝不变。
- 两个通道共用白名单字段 `syncTypes.roleTypeCodes`，声明 `BASIC_ROLE` 只对成员关系同步有意义。
- 角色同步路径上的最后管理员守卫与类型所有者守卫保留为纵深防御。预置类型在入口拒绝后，同步只处理自定义类型，而受保护角色与类型所有者都只可能是 BASIC_ROLE，同步路径上没有能触发这两段守卫的请求。

权威回写位置：契约总册 §10.6（[角色类型支持矩阵](../../docs/design/access-service-api-contract.md#contract-section-10-6)）、§19.4、§19.9、[接入指南](../../docs/design/extension-guide.md)、[核心流程](../../docs/design/engine/core-flows.md)、[schema](../../docs/design/schema/access-service.sql)。

## 验收对照

- [x] abstract-role/sync 与 full-sync 对系统预置角色类型一律拒绝，只有自定义 role_type（is_system=false）可同步；白名单声明 BASIC_ROLE 或 PERSONAL 不生效。
- [x] user-role/sync 与 full-sync 绑定 PERSONAL 目标时拒绝；BASIC_ROLE 目标在服务白名单声明后照常绑定，未声明仍为 SERVICE_TYPE_NOT_ALLOWED。
- [x] 拒绝先于版本写入与任何事实写入；各入口有测试锁定，并有在旧实现下失败的用例。
- [x] 同步相关测试中以 BASIC_ROLE 作为同步样例类型的夹具改为自定义类型码后测试通过。
- [x] 同步入口的拒绝提示说明文字与实际支持面一致；契约总册 §10.6、§19.4、§19.9，接入指南与 schema 的 abstract_role 表注释改为当前口径，角色管理页前端代码注释中「ORG/POSITION 由外部同步生成」的表述订正；CHANGELOG 记录不兼容变更。
- [x] access-service 单测轨道通过；涉及同步的容器测试通过。

## 非目标 / 遗留

不引入角色类型级所有权声明（资源侧的形态）。两个服务声明同一个自定义 role_type 时，后同步者仍可改写前者写入的同名角色行；这一边界不处理（2026-11-25 用户确认）。

管理接口（`abstract-role/create`、`update`、`user-role/assign`、`batch-assign`）对 GROUP_ROLE 的拒绝提示仍带「首期功能角色仅 BASIC_ROLE」的括注，随 T-PERM-123 订正。

不自动启动本计划外暂缓事项。新发现缺陷或范围变化须先核实；有现有任务/问题载体则回链，无载体且暂不可执行才按治理登记。

## 完成记录

2026-11-25 完成。

实现：`RoleType` 新增预置类型判定（`isPresetCode`、`isPresetValue`）。`AbstractRoleSyncAppServiceImpl` 的 `sync` 与 `fullSync` 在保留类型检查之后、服务-类型白名单之前拒绝预置角色类型（GROUP_ROLE 提示已冻结，BASIC_ROLE 与 PERSONAL 提示只接受自定义类型），并在类型解析后按类型值再判一次；`UserRoleSyncAppServiceImpl` 的 `sync` 与 `fullSync` 拒绝 PERSONAL 目标，BASIC_ROLE 照常按白名单放行。拒绝均抛 `ROLE_TYPE_MISMATCH(20022)`，不新增错误码、响应字段或 DTO。

测试：

- `AbstractRoleSyncAppServiceTest` 的样例类型由 BASIC_ROLE 改为自定义类型 `TEAM_ROLE`；新增预置类型在 sync 与 full-sync 的入口拒绝（不查白名单、不碰版本与角色表）、自定义别名映射到预置类型值的拒绝。原先以 BASIC_ROLE 样例编写的最后管理员守卫与类型所有者守卫用例改用自定义类型样例配合守卫 mock，用例名由「内置角色」改为「受保护角色」，继续锁定守卫命中时先于版本推进与事实写入拒绝。
- `UserRoleSyncAppServiceTest` 新增 PERSONAL 在 sync 与 full-sync 的拒绝、BASIC_ROLE 绑定照常应用。
- `FullSyncResponseContractTest` 的角色同步样例改为自定义类型。
- `AutoGrantMaterializationPgIT`：「同步删除回收授权」用例的夹具角色改用测试内建的自定义角色类型，保留该通道的行为锁；新增「服务声明 BASIC_ROLE 白名单也不能经同步删除管理面创建的角色」的用例，断言入口 20022 且角色与授权行原样保留。

断言有效性实证（旧实现下运行）：`AbstractRoleSyncAppServiceTest` 32 项中 6 项失败、`UserRoleSyncAppServiceTest` 26 项中 2 项失败，均为新增拒绝用例，报 `Expecting code to raise a throwable`；容器测试 `AutoGrantMaterializationPgIT` 20 项中 1 项失败，为新增的预置类型拒绝用例，同一报错——旧实现下声明 BASIC_ROLE 的服务可以经同步删除管理面创建的角色。

验证（2026-11-25）：

- `mvn test -pl access-service -am -Dtest='AutoGrantMaterializationPgIT,SyncFailureAtomicityPgIT,BackendWriteConcurrencyPgIT' -Dsurefire.failIfNoSpecifiedTests=false` — 42 项 0 失败 0 错误 0 跳过（`AutoGrantMaterializationPgIT` 20、`SyncFailureAtomicityPgIT` 8、`BackendWriteConcurrencyPgIT` 14）。
- `mvn test -pl access-service -am -DskipTestcontainers=true` — access-service 2015 项 0 失败 0 错误 0 跳过，BUILD SUCCESS。
- `pnpm exec eslint src/views/system/role/utils/hook.ts src/views/system/role/utils/perms.ts src/views/system/role/utils/types.ts`（frontend 目录）— 通过；前端只改注释。
- E2E 未运行，由 T-ACCESS-159 联合验收覆盖；e2e 用例经管理接口创建 BASIC_ROLE，不经角色同步。

本地双轨核对：代码轨核对各入口的检查先后（身份、内部来源、保留类型、预置类型、白名单、类型解析、类型值），拒绝均在版本推进与事实写入之前；成员关系同步的 item 角色类型须等于 scope 类型，scope 级拒绝覆盖 item 面；守卫代码未改动。类推扫描其余调用同步服务的测试与脚本：`BackendWriteConcurrencyPgIT` 使用自定义类型，`SecurityMatrixIT` 的请求在身份校验处即被拒，仓库脚本与示例没有使用角色同步。文档轨核对契约总册 §10.6、§10.5、§19.4、§19.9 与接入指南、核心流程、CHANGELOG 表述一致，看板与计划的状态、链接与锚点通过检查，轮次词扫描无命中。
