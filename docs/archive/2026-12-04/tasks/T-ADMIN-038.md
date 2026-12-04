---
doc_type: task
id: T-ADMIN-038
title: 菜单聚合读取失败改为请求失败
status: done
plan: docs/archive/2026-12-04/architecture-boundary-remediation-plan.md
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
  status: done
last_updated: 2026-11-24
---

## 背景

来源：[T-ADMIN-036](T-ADMIN-036.md) 的核查结论。核查时 `UserMenuQueryAppServiceImpl` 对角色、权限码、有效资源访问、类型与资源解析、组织关系的读取异常逐处捕获并返回空值或缩减菜单。经 `PermissionViewAppService` 事务代理的读取失败在外层提交时抛 `UnexpectedRollbackException`，表现为请求失败，日志里不是根因异常；其余读取失败返回成功响应。前端自 T-FE-049、T-FE-056 起已有加载失败与重试的完整表达。同向先例：`AdminPermissionValidatorImpl` 对引擎技术故障向上抛系统异常，不降级为拒绝或裁剪结果。

场景：类型与资源解析读取失败时，响应的 `menus` 仍含纯展示的首页与权限条件，前端按加载成功处理——登录提示「登录成功」，侧栏只剩这两项，其余业务路由被门禁拦到全屏 403 页；已登录用户手动刷新权限时提示「权限已刷新」，业务菜单消失。用户把技术故障理解成权限被撤回。

## 范围

删除 `UserMenuQueryAppServiceImpl` 各读取点的 `catch (Exception)` 降级，保留 `resolveUserId` 为空时按无角色处理的分支。`UserMenuQueryAppServiceImplTest` 中锁定降级的用例改为断言异常原样抛出，并补齐尚无用例的读取点（类型与资源解析、角色读取）。新增经真实事务代理的回归测试：真实 `UserMenuQueryAppServiceImpl` 与 `PermissionViewAppServiceImpl` bean、事务代理开启、单测轨道的 H2 数据源、mock 协作者。服务架构、契约总册与登录设计的当前实现表述随实施改写。前端无代码改动。

## 当前口径

用户已确认实施（2026-11-24，T-ADMIN-036 核查取舍：读取失败即请求失败）。当前口径：`UserMenuQueryAppServiceImpl` 不捕获角色、权限码、有效资源访问、类型与资源解析、组织关系的读取异常，`/api/access/auth/user-menu`、`/api/access/user/user-menus`、`/api/access/role/my-info` 读取失败时按全局异常处理返回 HTTP 500 与通用系统错误码，日志记录根因异常；解析不到投影主体仍按无角色处理。登录半成功提示、菜单重试编排、首次加载失败时路由门禁 fail-open 的既有口径不变，前端无代码改动。

权威回写位置：[服务架构](../../../../docs/design/access-service-architecture.md#menu-read-failure)（菜单聚合读取失败的表达）、[契约总册 §6.4](../../../../docs/design/access-service-api-contract.md#contract-section-6-4)（`user-menu` 读取失败语义）、[登录设计](../../../../docs/design/frontend/login.md#session-permissions)（API 依赖的失败分支）。

## 验收对照

- [x] 角色、权限码、有效资源访问、类型与资源解析、组织关系的读取失败时，`UserMenuQueryAppServiceImpl` 原样抛出异常，不再返回空角色、空权限码或只含纯展示菜单的成功响应；解析不到投影主体仍按无角色处理。
- [x] `/api/access/auth/user-menu`、`/api/access/user/user-menus`、`/api/access/role/my-info` 读取失败按既有全局异常处理返回，不新增响应字段、错误码或专用异常处理器。
- [x] 各读取失败点有单测断言异常原样抛出，且在旧实现下失败；另有经真实 Spring 事务代理的回归测试，断言权限视图读取失败时抛出的是原始异常而不是 `UnexpectedRollbackException`。
- [x] access-service 单测轨道通过；前端无代码改动，锁定加载失败与重试的既有测试（登录提示、菜单重试编排、路由门禁状态机、用户 store）通过。
- [x] 服务架构、契约总册 §6.4 与登录设计中「读取失败」的当前实现表述改为已交付。

## 非目标 / 遗留

不把读取失败包装为 `SystemException`，理由见完成记录。不实证 PostgreSQL 事务中止行为：读取失败统一使请求失败，表达不依赖该行为。不为各读取点增加发生频次的指标（现状只有全局异常处理的错误日志），出现真实排障需要时再议。

不自动启动本计划外暂缓事项。新发现缺陷或范围变化须先核实；有现有任务/问题载体则回链，无载体且暂不可执行才按治理登记。需要增加实现卡时从看板计数器取未占用编号，同步计划与 T-ACCESS-159 的依赖；不以本卡结论自动授权其他实施。

## 完成记录

2026-11-24 完成。

实现：`UserMenuQueryAppServiceImpl` 删除各读取点的 `catch (Exception)` 降级及随之失去用途的日志字段——角色与权限码加载（`buildUserMenuTree` 开头）、有效资源访问读取、类型值与资源实例解析（`deriveVisibleMenuIds`）、角色投影读取与权限码读取（`fetchUserRoles`、`fetchUserPermissions`）。读取失败原样抛出，经全局异常处理返回 HTTP 500 与 `code=99999`，错误日志为根因异常。解析不到投影主体（`resolveUserId` 为空）仍按无角色处理，实例解析不到的菜单仍不可见。`PermissionViewAppService.EffectiveResourceAccess.empty()` 的注释去掉「查询失败时调用方兜底用」。无契约字段、错误码、DTO 与 schema 改动；CHANGELOG 的 Changed 记录该行为变更。

不包装为 `SystemException`：同一入口的 `sys_menu` 读取失败已是原样抛出并返回 HTTP 500，包装会使同一入口按失败位置返回不同的 HTTP 状态；权限面编码规范的包装要求适用于权限面能力包与引擎的代码，本类是管理面组合查询。

测试：`UserMenuQueryAppServiceImplTest` 中锁定降级的用例改为断言异常原样抛出（`isSameAs`），并补齐主体解析、角色投影读取、菜单树入口的权限码读取、类型值解析、资源实例解析各读取点；新增用例锁「解析不到投影主体按无角色处理、不查角色投影」。新增 `UserMenuQueryAppServiceTransactionTest`：真实 `UserMenuQueryAppServiceImpl` 与 `PermissionViewAppServiceImpl` bean、事务代理开启、H2 数据源、mock 协作者，断言经事务代理的权限视图读取失败抛出原始异常（权限码读取失败、权限码成功后资源访问读取失败、角色与权限聚合入口），并以无有效角色的成功路径作对照。H2 只承载事务的开始、提交与回滚，不证明数据库语义。

断言有效性实证（旧实现下运行同两个测试类）：`UserMenuQueryAppServiceImplTest` 各读取点的断言报 `Expecting code to raise a throwable`，`UserMenuQueryAppServiceTransactionTest` 各失败断言报 `UnexpectedRollbackException: Transaction rolled back because it has been marked as rollback-only`；合计 29 项中 11 项失败，其余为既有可见性用例与成功路径对照。

验证（2026-11-24）：`mvn -q test -pl access-service -am -Dtest='UserMenuQueryAppServiceImplTest,UserMenuQueryAppServiceTransactionTest' -Dsurefire.failIfNoSpecifiedTests=false -DskipTestcontainers=true` — 29 项 0 失败。`mvn test -pl access-service -am -DskipTestcontainers=true` — access-service 2006 项 0 失败 0 错误 0 跳过，BUILD SUCCESS。前端无代码改动，既有回归锁 `pnpm vitest run src/views/login/utils/messages.spec.ts src/views/error/menu-retry-reload.spec.ts src/router/index.spec.ts src/store/modules/user.spec.ts`（同日运行）— 4 个文件 63 项 0 失败。容器轨道、E2E 与浏览器页面操作未运行（本机 Docker 未启动），由 T-ACCESS-159 联合验收覆盖。

本地双轨核对：代码轨核对各读取点无残留捕获、成功路径行为不变、事务注解未变、门禁未触及；类推扫描未见同款注释残留。文档轨核对服务架构、契约总册、登录设计与 CHANGELOG 的表述同口径，看板与计划的状态、链接与锚点、轮次词扫描通过。
