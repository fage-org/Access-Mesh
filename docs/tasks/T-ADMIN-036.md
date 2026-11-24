---
doc_type: task
id: T-ADMIN-036
title: 菜单读取故障与无权限表达核查
status: done
plan: docs/plans/architecture-boundary-remediation-plan.md
domain: access-service
design_refs:
  - docs/design/frontend/login.md#session-permissions
  - docs/design/access-service-architecture.md
  - docs/design/access-service-api-contract.md
depends_on: []
acceptance:
  - "核对原报告所列建议与当前实现/规范/已有任务，明确成立、已覆盖、已知边界或证据不足，不照单全收。"
  - "形成具体场景与可审阅方案；未确认项保持待定，不能记为接受风险或已经决定不改。"
  - "用户确认后的长期结论归 design_refs；需要实施时分配未占用实现任务并同步本计划、看板和依赖。"
  - "核查阶段仅做必要只读/最小验证；不默认写测试、跑全量或启动大范围重构。"
design_writeback:
  required: true
  status: done
last_updated: 2026-11-24
---

## 背景

来源：原报告（外评快照按定规不入库） §三.5、§四公共 HTTP/列表；覆盖定位见[范围映射](evidence/architecture-boundary-remediation/scope-map.md)。基线为 `44e5b03e2`，原报告的推测与测试声明不自动作为本任务已完成证据。

UserMenuQueryAppServiceImpl 对部分权限读取异常返回空权限或缩减菜单，安全保守但可能与真实无权混淆；前端已有菜单失败和重试设施，需判断是否覆盖后端吞错。

## 范围

对照菜单/用户信息响应、前端 menuLoadFailed 和现有重试，实证读取故障能否被用户区分，核对目录/纯展示菜单的降级。

## 当前口径

核查完成（2026-11-24）。当前口径：

1. 前端已能区分加载失败与账号无菜单：`user-menu` 请求失败时，登录提示为「登录成功，但菜单与权限加载失败」，侧栏占位为「菜单加载失败，点击重试」，着陆页提供重试；请求成功但菜单为空时提示联系管理员（T-FE-049、T-FE-056）。
2. 后端 `UserMenuQueryAppServiceImpl` 对角色、权限码、有效资源访问、类型与资源解析、组织关系的读取异常逐处捕获。经 `PermissionViewAppService` 事务代理的读取失败在外层提交时抛 `UnexpectedRollbackException`，表现为请求失败；类型与资源解析、组织关系与角色读取的非 SQL 异常被吞掉，返回成功响应。原报告所述「技术故障被理解成权限被撤回」在后一类成立。
3. 目标口径：上述聚合读取失败一律使请求失败，由前端既有的加载失败与重试表达承接，不新增响应字段与错误码（2026-11-24 用户确认）。实施卡为 [T-ADMIN-038](T-ADMIN-038.md)，已加入本计划与 T-ACCESS-159 的依赖。
4. `/api/access/user/user-menus` 与 `/api/access/role/my-info` 由同一聚合服务支撑，前端没有消费方，随 T-ADMIN-038 同口径处理。

权威回写位置：[登录设计](../../docs/design/frontend/login.md#session-permissions)（API 依赖的 `user-menu` 条目）、[服务架构](../../docs/design/access-service-architecture.md#menu-read-failure)（菜单聚合读取失败的表达）、[契约总册](../../docs/design/access-service-api-contract.md#contract-section-6-4)（`user-menu` 读取失败语义）。本卡只做只读核查，不修改生产代码与测试。

## 验收对照

- [x] 核对原报告所列建议与当前实现/规范/已有任务，明确成立、已覆盖、已知边界或证据不足，不照单全收。
- [x] 形成具体场景与可审阅方案；未确认项保持待定，不能记为接受风险或已经决定不改。
- [x] 用户确认后的长期结论归 design_refs；需要实施时分配未占用实现任务并同步本计划、看板和依赖。
- [x] 核查阶段仅做必要只读/最小验证；不默认写测试、跑全量或启动大范围重构。

## 非目标 / 遗留

PostgreSQL 的事务中止行为（一条 SQL 出错后同事务的后续语句失败、中止事务的提交不报错）是文档行为，本次未运行实证，本机 Docker 未启动。它与「SQL 故障是否被吞成成功」有关；T-ADMIN-038 实施后读取失败统一使请求失败，表达不再依赖该行为，不另立验证任务。各读取故障在真实环境的发生频次没有度量（只有 WARN 日志），是否发生过未确认，不据此登记问题。

不自动启动本计划外暂缓事项。新发现缺陷或范围变化须先核实；有现有任务/问题载体则回链，无载体且暂不可执行才按治理登记。需要增加实现卡时从看板计数器取未占用编号，同步计划与 T-ACCESS-159 的依赖；不以本卡核查结论自动授权实施。

## 完成记录

2026-11-24 完成（只读核查；生产代码与测试未改动，改动为文档）。

盘点：聚合入口是 `/api/access/auth/user-menu`（`AuthAppServiceImpl.getUserMenu` → `buildUserMenuTree`）、`/api/access/user/user-menus` 与 `/api/access/role/my-info`（`loadUserRolesAndPermissions`）。`buildUserMenuTree` 依次执行角色与权限码读取、`sys_menu` 读取、有效资源访问与类型资源解析；`sys_menu` 读取未被捕获，失败即请求失败。引擎区分失败与无权限：`QueryExecutionEngine.execute` 把运行时异常包装后重新抛出，无角色与无授权以集合状态返回。前端的 `menuLoadFailed` 只在请求抛错时置位（`frontend/src/store/modules/user.ts` 的 `refreshUserMenu`）。默认菜单种子中首页与权限条件是纯展示菜单；类型与资源解析失败时响应的 `menus` 仍含这两项，前端按加载成功处理——登录提示「登录成功」，侧栏只剩这两项，其余业务路由被门禁拦到全屏 403 页。

实测：以真实的 `UserMenuQueryAppServiceImpl` 与 `PermissionViewAppServiceImpl` bean、开启事务代理、H2 数据源与 mock 协作者搭最小 Spring 上下文，逐个触发读取点。

| 读取故障发生在 | 是否经事务代理 | 实际表现 |
|---|---|---|
| 权限码读取 | 是 | 抛 `UnexpectedRollbackException` |
| 有效资源访问读取 | 是 | 抛 `UnexpectedRollbackException` |
| 类型与资源解析 | 否 | 正常返回，业务菜单消失 |
| 组织关系读取（非 SQL 异常） | 否 | 正常返回，角色与权限码为空 |
| 角色读取（非 SQL 异常） | 否 | 正常返回，角色为空 |

表中经事务代理的权限码与有效资源访问读取，表现与单测相反：`PermissionViewAppServiceImpl` 带类级 `@Transactional`，它抛出异常时外层事务被标记为只能回滚，外层捕获后提交仍抛异常。`UserMenuQueryAppServiceImplTest` 中锁定降级的用例使用 mock 协作者，看不到这一层。全局异常处理记录的是 `UnexpectedRollbackException`，根因只在它之前的 WARN 日志里。

原报告建议判定（§三.5、§四公共 HTTP）：

- 菜单只管导航、权限决定可见性、不能代替服务端授权：属实，无需处置。
- 读取失败被理解成权限被撤回：部分成立——经事务代理的权限视图读取失败已表现为请求失败；类型与资源解析、组织关系与角色读取的失败成立。
- 让页面区分无权与加载失败并提供重试：前端部分已覆盖；后端部分成立，按当前口径由 T-ADMIN-038 实施。
- 公共 HTTP 的会话归属检查与并发合并（`refreshUserMenu` 的会话代际守卫、`refreshSessionCapability` 的在途合并）：已覆盖。

核查中发现、原报告未列：服务架构原写「权限事实查询失败降级为纯展示菜单（登录链路容错）」，与实测不符——已按实测与目标口径改写。

design_writeback：access-service-architecture.md（菜单可见性判定下新增「菜单聚合读取失败的表达」段，含 `menu-read-failure` 锚点）、access-service-api-contract.md（§6.4 补 `user-menu` 读取失败语义）、frontend/login.md（API 依赖的 `user-menu` 条目补后端读取失败分支）。

本地双轨核对：无生产代码与测试改动。代码轨核对各读取点的调用顺序、事务传播与前端失败分支的触发条件，写入的代码事实与源码逐项对照，无过度设计可裁剪项。类推扫描：调用权限查询服务的其他类中，`catch` 块为唯一索引映射、审计快照序列化回退、缓存旁路或诊断行回退，未发现把权限查询故障吞成无权限或空结果的同类调用点；`AdminPermissionValidatorImpl` 已有同向先例——引擎技术故障向上抛系统异常，不降级为拒绝或裁剪结果。文档轨核对新卡与本卡的 frontmatter、看板与计划的状态、计数器、相对链接与显式锚点，轮次词扫描无命中。

验证方式：后端与前端代码只读对照。探针 `mvn -q test -pl access-service -am -Dtest=UserMenuDegradeTxProbeTest -Dsurefire.failIfNoSpecifiedTests=false -DskipTestcontainers=true`（2026-11-24）：7 项 0 失败（surefire 报告）；探针为临时文件，跑完已从测试树删除、不入库，回归锁由 T-ADMIN-038 承接。前端既有回归锁 `pnpm vitest run src/views/login/utils/messages.spec.ts src/views/error/menu-retry-reload.spec.ts src/router/index.spec.ts src/store/modules/user.spec.ts`（2026-11-24）：4 个文件 63 项 0 失败。未在浏览器中实际操作验证页面表现；容器轨道与 E2E 未运行。
