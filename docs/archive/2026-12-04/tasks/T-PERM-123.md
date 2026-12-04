---
doc_type: task
id: T-PERM-123
title: GROUP_ROLE 运行时展开退役
status: done
plan: docs/archive/2026-12-04/architecture-boundary-remediation-plan.md
domain: access-service
design_refs:
  - docs/design/access-service-api-contract.md
  - docs/design/engine/implementation.md
  - docs/design/engine/core-flows.md
  - docs/design/engine/overview.md
  - docs/design/frontend/role-manage.md
  - docs/design/iam-task-closure.md
  - docs/design/schema/access-service.sql
depends_on:
  - T-PERM-118
acceptance:
  - "有效角色解析、原始持有候选装载与缓存失效反查不再展开或反查 GROUP_ROLE 绑定；user_role 中 target_type='GROUP_ROLE' 的行被忽略，不产生权限，不提供数据订正。"
  - "GROUP_ROLE 的类型码、类型种子、create/update 与同步和绑定入口的拒绝、tree/list 与 /user-role/view 的读取、move/remove 与 user-role/revoke 的清理通道保持不变。"
  - "专用于展开的 Mapper 语句、extra.basicRoleIds 解析及其测试夹具随实现删除；互斥写守卫、缓存失效与角色树行为的既有语义各有测试锁定，并有在旧实现下失败的用例证明展开不再生效。"
  - "管理接口各拒绝点的提示说明文字与实际支持面一致；契约总册 §10.5、§10.6，引擎实现、核心流程、概览与 schema 注释中关于 GROUP_ROLE 运行时展开的表述改为已退役，CHANGELOG 记录行为变更。"
  - "access-service 单测轨道通过；涉及展开语义的容器测试通过。"
design_writeback:
  required: true
  status: done
last_updated: 2026-11-25
---

## 背景

来源：[T-PERM-118](T-PERM-118.md) 的核查结论。`GROUP_ROLE` 的写入入口全部拒绝（[契约总册 §10.5](../../../../docs/design/access-service-api-contract.md#contract-section-10-5)），`extra.basicRoleIds` 没有写入方。核查时引擎仍在解析有效角色与原始持有候选时展开存量组绑定，缓存失效反查保留组绑定与祖先组分支，`AbstractRoleMapper` 保留组树与祖先组的递归查询。

场景：新租户没有 GROUP_ROLE 角色行，也没有组绑定行，这些分支在新建环境中不会被执行。锁定展开语义的测试靠直接插库构造组树。

## 范围

删除引擎的组角色展开与 `extra.basicRoleIds` 解析、缓存失效反查中的组绑定与祖先组分支，以及对应的 Mapper 方法与 XML 语句。改写或删除只服务于展开的测试与夹具：`SubjectDomainServiceImplTest`、`UserRoleWriteProjectionPgIT`、`RoleMutexGuardPgIT`、`PermissionCharacterizationPgIT`、`PermissionConflictDomainServiceImplTest`、`TreeCycleHardeningPgIT` 中的相关用例。更新受影响的 Javadoc 与注释。管理接口各拒绝点的提示说明文字随本卡订正。契约、设计文档与 schema 注释回写。

## 当前口径

运行时展开退役，`target_type='GROUP_ROLE'` 的绑定行被忽略。没有在用的环境存在 GROUP_ROLE 存量行，不提供数据订正语句（2026-11-25 用户确认）。

保留不动：`RoleType.GROUP_ROLE` 与 role_type 种子；`create`、`update`、`abstract-role` 同步、`assign`、`batch-assign` 与成员关系同步对 GROUP_ROLE 的拒绝；`tree`、`list`、`/user-role/view` 对存量行的读取；`move`、`remove` 清理通道；互斥规则页的角色选项。`user-role/revoke` 按 `target_type='ROLE'` 查既有关系，查不到 `target_type='GROUP_ROLE'` 形态的存量绑定行；这类行不产生持有，不需要清理。

随展开退役一并删除的无调用方代码：`SubjectDomainService.invalidateRoleCacheByRole`（单角色版缓存失效，主代码无调用方）与 `SubjectDomainServiceImpl` 只为解析 `extra.basicRoleIds` 而持有的 JSON 解析器依赖。

拒绝提示的说明文字以[契约总册 §10.6](../../../../docs/design/access-service-api-contract.md#contract-section-10-6) 为准，不再使用「首期」「仅 BASIC_ROLE」的说法；错误码不变。

权威回写位置：契约总册 §10.5 与 §10.6、[引擎实现](../../../../docs/design/engine/implementation.md)（缓存失效段与互斥守卫段）、[核心流程](../../../../docs/design/engine/core-flows.md)、[概览](../../../../docs/design/engine/overview.md)、[角色管理页设计](../../../../docs/design/frontend/role-manage.md)（分组角色一节）、[schema](../../../../docs/design/schema/access-service.sql)（`abstract_role` 的类型说明、`abstract_role.extra` 与 `user_role.target_type` 注释）。

## 验收对照

- [x] 有效角色解析、原始持有候选装载与缓存失效反查不再展开或反查 GROUP_ROLE 绑定；user_role 中 target_type='GROUP_ROLE' 的行被忽略，不产生权限，不提供数据订正。
- [x] GROUP_ROLE 的类型码、类型种子、create/update 与同步和绑定入口的拒绝、tree/list 与 /user-role/view 的读取、move/remove 与 user-role/revoke 的清理通道保持不变。
- [x] 专用于展开的 Mapper 语句、extra.basicRoleIds 解析及其测试夹具随实现删除；互斥写守卫、缓存失效与角色树行为的既有语义各有测试锁定，并有在旧实现下失败的用例证明展开不再生效。
- [x] 管理接口各拒绝点的提示说明文字与实际支持面一致；契约总册 §10.5、§10.6，引擎实现、核心流程、概览与 schema 注释中关于 GROUP_ROLE 运行时展开的表述改为已退役，CHANGELOG 记录行为变更。
- [x] access-service 单测轨道通过；涉及展开语义的容器测试通过。

## 非目标 / 遗留

不删除 GROUP_ROLE 的类型码、种子、拒绝与清理通道；不恢复分组角色功能（角色包含关系按 role_inclusion 单事实源另行立项）。不改前端，互斥规则页的角色选项仍含 GROUP_ROLE，用于存量行。

不自动启动本计划外暂缓事项。新发现缺陷或范围变化须先核实；有现有任务/问题载体则回链，无载体且暂不可执行才按治理登记。

## 完成记录

2026-11-25 完成。

实现：`SubjectDomainServiceImpl` 解析有效角色与装载原始持有候选时跳过 `target_type='GROUP_ROLE'` 的行，不再查询组角色树；缓存失效反查（`findUserIdsByEffectiveRoles`、`invalidateRoleCacheByRoles`）只按 `ROLE` 直绑查用户。删除组角色批量解析、内存展开与 `extra.basicRoleIds` 解析，`AbstractRoleMapper` 的 `selectRoleTreeByGroupIds`、`selectAncestorGroupRoleIds`、`selectAncestorGroupRoleIdsBatch` 及其 XML 语句，以及无调用方的 `invalidateRoleCacheByRole`；`SubjectDomainServiceImpl` 构造函数不再接收 JSON 解析器。管理接口（`abstract-role/create`、`update`、`user-role/assign`、`batch-assign`）对 GROUP_ROLE 的拒绝提示改为「分组角色已冻结」的说法。互斥规则页、前端代码与 `RoleType.GROUP_ROLE` 枚举、种子、各入口拒绝没有改动。

测试：

- `SubjectDomainServiceImplTest`：原先锁定组展开与禁用子树剪枝的参数化用例改为「存量组绑定行被有效角色与原始持有候选忽略」，缓存失效用例改为只按直接绑定反查。
- `PermissionCharacterizationPgIT`：组树展开用例改为「存量组绑定行被忽略，直接持有的停用角色仍被过滤」。
- `RoleMutexGuardPgIT`：经组绑定持有对端角色而拒绝立规的用例改为「存量组绑定不计入互斥候选，立规成功」。
- `UserRoleWriteProjectionPgIT`：组角色生命周期与嵌套组剪枝两个用例合并改为「存量组绑定不产生权限；删除组角色保持可用并级联子孙」，保留清理通道的行为锁。
- `TreeCycleHardeningPgIT` 去掉祖先组递归查询的断言，角色子孙递归查询的成环防护断言保留；`PermissionConflictDomainServiceImplTest` 删除以组展开为前提的用例。

断言有效性实证（旧实现下运行）：`SubjectDomainServiceImplTest` 3 项失败，均为改写后的用例，报旧实现仍在查询组角色树与组绑定；容器测试 `PermissionCharacterizationPgIT`、`RoleMutexGuardPgIT`、`UserRoleWriteProjectionPgIT` 合计 21 项中 3 项失败——组内角色被展开进有效角色（实际含组内角色、期望只有直接持有）、组成员经组绑定获得权限、经组绑定的用户被互斥立规拒绝（20063）。

验证（2026-11-25）：

- `mvn test -pl access-service -am -Dtest='PermissionCharacterizationPgIT,RoleMutexGuardPgIT,UserRoleWriteProjectionPgIT,TreeCycleHardeningPgIT,AuthorizationChangeInvalidationPgIT,AutoGrantMaterializationPgIT' -Dsurefire.failIfNoSpecifiedTests=false` — 50 项 0 失败 0 错误 0 跳过（分别 3、9、9、6、3、20）。
- `mvn test -pl access-service -am -DskipTestcontainers=true` — access-service 2012 项 0 失败 0 错误 0 跳过，BUILD SUCCESS。
- E2E 未运行，由 T-ACCESS-159 联合验收覆盖。

本地双轨核对：代码轨核对有效角色、原始持有候选、缓存失效反查与互斥存量查询各路径只剩直接绑定；存量角色行清理通道（`move`、`remove`）、`user-role/revoke` 与各入口拒绝的代码未改动；已删方法在主代码与测试中没有残留调用，全仓其余模块不引用；主代码与测试里「组展开」「首期功能角色」的现在时表述已清除。文档轨核对契约总册 §10.5、§10.6、§15.2 与引擎实现、核心流程、概览、角色管理页设计、schema 注释、CHANGELOG 表述一致，看板与计划的状态、链接与锚点通过检查，轮次词扫描无命中。

**codex sol 外评处置（2026-11-25，gpt-6.1-sol + max，read-only，multi_agent 硬关）**：评审范围 `1935439ac..1d7a50fa2`，与 T-PERM-118、T-PERM-124 同批。引擎忽略存量组绑定行、缓存失效反查只查直接绑定、互斥存量候选三处，未发现仍让该形态行产生权限的读路径；删除的 Mapper 方法与测试用例没有带走仍保留行为的唯一断言。处置：`SubjectDomainServiceImpl` 中展开逻辑删除后已无引用的日志字段，以及仍写「批量展开组角色」的步骤注释，一并清除；`findUserIdsByEffectiveRoles` 的接口注释不再称反查依赖角色树；契约 §15.2、引擎实现文档、核心流程、用户角色控制器注释中仍把组展开、祖先组反查或已删除方法写成现状的表述订正，同类关键词全扫补订正文未点名的同类残留；`RoleManageAppServiceImpl.moveRole` 中移动前的旧树用户预查询与重复的用户失效登记经用户确认删除（见 T-PERM-124 记录）；`design_refs` 补入实际回写的 `iam-task-closure.md`。`user-role/revoke` 对 `GROUP_ROLE` 形态存量绑定行的实际情况见「当前口径」。验证见 T-PERM-124 的外评处置记录。
