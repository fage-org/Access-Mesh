---
doc_type: task
id: T-ADMIN-038
title: 菜单聚合读取失败改为请求失败
status: proposed
plan: docs/plans/architecture-boundary-remediation-plan.md
domain: access-service
design_refs:
  - docs/design/access-service-architecture.md#menu-read-failure
  - docs/design/access-service-api-contract.md#contract-section-6-4
  - docs/design/frontend/login.md#session-permissions
depends_on:
  - T-ADMIN-036
acceptance:
  - "角色、权限码、有效资源访问、类型与资源解析、组织关系的读取失败时，UserMenuQueryAppServiceImpl 原样抛出异常，不再返回空角色、空权限码或只含纯展示菜单的成功响应；解析不到投影主体仍按无角色处理。"
  - "/api/access/auth/user-menu、/api/access/user/user-menus、/api/access/role/my-info 读取失败按既有全局异常处理返回，不新增响应字段、错误码或专用异常处理器。"
  - "各读取失败点有单测断言异常原样抛出，且在旧实现下失败；另有经真实 Spring 事务代理的回归测试，断言权限视图读取失败时抛出的是原始异常而不是 UnexpectedRollbackException。"
  - "access-service 单测轨道通过；前端无代码改动，锁定加载失败与重试的既有测试（登录提示、菜单重试编排、路由门禁状态机、用户 store）通过。"
  - "服务架构、契约总册 §6.4 与登录设计中「读取失败」的当前实现表述改为已交付。"
design_writeback:
  required: true
  status: pending
last_updated: 2026-11-24
---

## 背景

来源：[T-ADMIN-036](T-ADMIN-036.md) 的核查结论。`UserMenuQueryAppServiceImpl` 对角色、权限码、有效资源访问、类型与资源解析、组织关系的读取异常逐处捕获并返回空值或缩减菜单。经 `PermissionViewAppService` 事务代理的读取失败在外层提交时抛 `UnexpectedRollbackException`，表现为请求失败，日志里不是根因异常；其余读取失败返回成功响应。前端自 T-FE-049、T-FE-056 起已有加载失败与重试的完整表达。同向先例：`AdminPermissionValidatorImpl` 对引擎技术故障向上抛系统异常，不降级为拒绝或裁剪结果。

场景：类型与资源解析读取失败时，响应的 `menus` 仍含纯展示的首页与权限条件，前端按加载成功处理——登录提示「登录成功」，侧栏只剩这两项，其余业务路由被门禁拦到全屏 403 页；已登录用户手动刷新权限时提示「权限已刷新」，业务菜单消失。用户把技术故障理解成权限被撤回。目标口径与当前实现见[服务架构](../../docs/design/access-service-architecture.md#menu-read-failure)。

## 范围

删除 `UserMenuQueryAppServiceImpl` 各读取点的 `catch (Exception)` 降级，保留 `resolveUserId` 为空时按无角色处理的分支。`UserMenuQueryAppServiceImplTest` 中锁定降级的用例改为断言异常原样抛出，并补齐尚无用例的读取点（类型与资源解析、角色读取）。新增经真实事务代理的回归测试：真实 `UserMenuQueryAppServiceImpl` 与 `PermissionViewAppServiceImpl` bean、事务代理开启、单测轨道的 H2 数据源、mock 协作者。服务架构、契约总册与登录设计的当前实现表述随实施改写。前端无代码改动。

## 当前口径

方向经用户确认（2026-11-24，T-ADMIN-036 核查取舍：读取失败即请求失败）；实施尚未启动，启动须经用户确认。实施后：聚合读取失败一律使请求失败，失败响应沿用全局异常处理的通用系统错误，前端沿用既有加载失败与重试分支。登录半成功提示、菜单重试编排、首次加载失败时路由门禁 fail-open 的既有口径不变。读取失败的回归锁须在旧实现下失败。

权威回写位置：[docs/design/access-service-architecture.md](../../docs/design/access-service-architecture.md#menu-read-failure)（「当前实现（T-ADMIN-038 完成前）」一段改为已交付）、[docs/design/access-service-api-contract.md](../../docs/design/access-service-api-contract.md#contract-section-6-4)（`user-menu` 读取失败语义的实施标注）、[docs/design/frontend/login.md](../../docs/design/frontend/login.md#session-permissions)（API 依赖的实施标注）。

## 验收对照

- [ ] 角色、权限码、有效资源访问、类型与资源解析、组织关系的读取失败时，`UserMenuQueryAppServiceImpl` 原样抛出异常，不再返回空角色、空权限码或只含纯展示菜单的成功响应；解析不到投影主体仍按无角色处理。
- [ ] `/api/access/auth/user-menu`、`/api/access/user/user-menus`、`/api/access/role/my-info` 读取失败按既有全局异常处理返回，不新增响应字段、错误码或专用异常处理器。
- [ ] 各读取失败点有单测断言异常原样抛出，且在旧实现下失败；另有经真实 Spring 事务代理的回归测试，断言权限视图读取失败时抛出的是原始异常而不是 `UnexpectedRollbackException`。
- [ ] access-service 单测轨道通过；前端无代码改动，锁定加载失败与重试的既有测试（登录提示、菜单重试编排、路由门禁状态机、用户 store）通过。
- [ ] 服务架构、契约总册 §6.4 与登录设计中「读取失败」的当前实现表述改为已交付。

## 非目标 / 遗留

不实证 PostgreSQL 事务中止行为：实施后读取失败统一使请求失败，表达不再依赖该行为。不为各读取点增加发生频次的指标（现状只有 WARN 日志），出现真实排障需要时再议。

不自动启动本计划外暂缓事项。新发现缺陷或范围变化须先核实；有现有任务/问题载体则回链，无载体且暂不可执行才按治理登记。需要增加实现卡时从看板计数器取未占用编号，同步计划与 T-ACCESS-159 的依赖；不以本卡结论自动授权其他实施。
