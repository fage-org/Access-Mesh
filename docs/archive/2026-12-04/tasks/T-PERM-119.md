---
doc_type: task
id: T-PERM-119
title: 授权计划处理阶段与目录装载核查
status: done
plan: docs/archive/2026-12-04/architecture-boundary-remediation-plan.md
domain: access-service
design_refs:
  - docs/design/engine/implementation.md
  - docs/design/access-service-api-contract.md
  - docs/design/dependency-auto-grant.md
depends_on: []
acceptance:
  - "核对原报告所列建议与当前实现/规范/已有任务，明确成立、已覆盖、已知边界或证据不足，不照单全收。"
  - "形成具体场景与可审阅方案；未确认项保持待定，不能记为接受风险或已经决定不改。"
  - "用户确认后的长期结论归 design_refs；需要实施时分配未占用实现任务并同步本计划、看板和依赖。"
  - "核查阶段仅做必要只读/最小验证；不默认写测试、跑全量或启动大范围重构。"
design_writeback:
  required: true
  status: done
last_updated: 2026-11-28
---

## 背景

来源：原报告（外评快照按定规不入库） §三.7；覆盖定位见[范围映射](evidence/architecture-boundary-remediation/scope-map.md)。基线为 `44e5b03e2`，原报告的推测与测试声明不自动作为本任务已完成证据。

PermissionGrantPlanDomainServiceImpl 汇集身份/条件/转授/子权限/级联与审计准备；已有 prepare/apply 等阶段与复用服务，准备时读全租户操作目录。

## 范围

按稳定阶段绘制当前职责和真实复用点；核对窄化目录读取必须包含创建、更新、删除及级联子项的类型与审计解析，不只取 create 的 allKeys。

## 当前口径

核查完成（2026-11-26）。当前口径：

1. 授权计划的结构保持现状：`PermissionGrantPlanDomainServiceImpl.prepare` 不拆分，保存与预览共用；保存入口的步骤与预检阶段顺序以[引擎实现 §4.2](../../../../docs/design/engine/implementation.md) 为准。拆分的候选形态是按预检阶段拆为类内步骤方法，是否拆分后续再评估，归 [Q-065](../../../pending-problems.md#q-065)（2026-11-26 用户确认）。
2. 操作定义读取：授权计划预检、角色权限列表与保存后的响应组装、来源解释的目标解析都按资源类型集合读取；操作码在该资源类型下不存在时返回 20005，不再区分它是否存在于其他资源类型，20008 退役（2026-11-26 用户确认）。已由 [T-PERM-125](T-PERM-125.md) 实施；读取范围与顺序见引擎实现 §4.2「操作定义读取」与契约总册 §11.4。
3. 行级规则不在预检内重复实现：属性不变量、直接授权唯一性与委托校验在 `PermissionGrantDomainService`，条件的读写、校验与回收在 `PermissionConditionDomainService`，子权限类型策略的唯一公开解析入口是 `PermissionGrantPlanDomainService.resolveSubPermissionPolicy`，资源关联绑定在 `ResourceAssociationDomainService`。

权威回写位置：[引擎实现](../../../../docs/design/engine/implementation.md)（§4.1 的契约章节编号订正；§4.2 的时序图与伪代码改写为保存入口步骤、预检阶段顺序与操作定义读取）、[契约总册](../../../../docs/design/access-service-api-contract.md)（§11.4 新增目标口径注记）、[自动授权设计](../../../../docs/design/dependency-auto-grant.md)（预览与保存的表述核对无误，未改）。生产代码与测试的逻辑没有改动，只订正了注释里的契约章节编号。

## 验收对照

- [x] 核对原报告所列建议与当前实现/规范/已有任务，明确成立、已覆盖、已知边界或证据不足，不照单全收。
- [x] 形成具体场景与可审阅方案；未确认项保持待定，不能记为接受风险或已经决定不改。
- [x] 用户确认后的长期结论归 design_refs；需要实施时分配未占用实现任务并同步本计划、看板和依赖。
- [x] 核查阶段仅做必要只读/最小验证；不默认写测试、跑全量或启动大范围重构。

## 非目标 / 遗留

- 授权页设计 `docs/design/frontend/permission-grant.md` 对契约总册的章节引用仍是两册合并前的旧编号，由 [T-FE-084](T-FE-084.md) 统一订正；计划索引中已归档行的历史叙述与已废弃的旧契约册不改。T-FE-084 已于 2026-12-03 取消，订正转登记 [Q-091](../../../pending-problems.md#q-091)。
- `PermissionGrantAppServiceImpl.buildOperationIndex` 与 `DependencyAppServiceImpl.resolveExplainTarget` 的全租户读取已随 [T-PERM-125](T-PERM-125.md) 改为按类型读取；后者所在的 resource 能力包由 [T-PERM-120](T-PERM-120.md) 核查，已回链。
- 墓碑孪生行守卫（`PermissionGrantPlanDomainServiceImpl.assertNotTombstonedSeedIdentity`）位于授权计划领域服务并引用 bootstrap 包的常量，是否属于跨能力包的业务规则由 [T-ACCESS-157](T-ACCESS-157.md) 核查，已回链。
- 引擎实现 §7.7 的授权安全校验示意代码没有逐行核对与现状的差异；本次只确认其中「委托校验按类型批量装载」的表述与代码一致。

不自动启动本计划外暂缓事项。新发现缺陷或范围变化须先核实；有现有任务/问题载体则回链，无载体且暂不可执行才按治理登记。需要增加实现卡时从看板计数器取未占用编号，同步计划与 T-ACCESS-159 的依赖；不以本卡核查结论自动授权其他实施。

## 完成记录

2026-11-26 完成（只读核查；生产代码与测试的逻辑未改动，改动为文档与注释里的契约章节编号）。

盘点（按源码核对）：

- 入口：保存 `PermissionGrantAppServiceImpl.applyGrantPlan`——解析角色、`ROLE:MANAGE` 门禁、`RESOURCE_ENTITY` 树写锁与锁内角色有效性、`prevalidate`、`apply`、自动授权重算、失效登记与聚合变更日志、组装响应。预览 `previewGrantPlan` 在只读一致视图内经 `AutoGrantInsightDomainService.previewGrantPlan` 调用 `prepare`。种子通道 `seedGrants` 复用 `apply`，调用方是 bootstrap 固定图与类型授权根。
- 预检阶段顺序：计划形状 → 既有行与引用 → 新建项的键 → 身份解析 → 构建新建行 → 唯一性与子权限 → 删除相关 → 构建更新行 → 删除审计 → 委托校验。`creates` 的校验先于 `updates`，委托校验最后；契约只规定 20041 → 20042 → 20033 的先后与子权限规则的优先。
- 操作定义的全租户读取（`OperationPermissionDomainService.selectAllOperationsByTenant`）的调用方：`prepare`（新建项按全部操作码区分 20005 与 20008，被更新行按操作位反查操作码，被删除行与级联子权限生成审计键）、`PermissionGrantAppServiceImpl.buildOperationIndex`（角色权限列表与保存后的响应组装）、`DependencyAppServiceImpl.resolveExplainTarget`（来源解释的目标解析，同样区分 20005 与 20008）。该方法的注释写明不得收窄为按请求类型过滤，契约 §11.4 锁定两种错误码的区分；引擎与授权链其余路径按类型集合读取。
- 规模与频度：新租户基线的操作定义是百行量级（权威 DDL 的 `initialize_tenant_baseline`，每个预置资源类型 4 个操作，另有扩展操作），表上有以 `tenant_id` 开头的索引。`PermissionGrantPlanDomainServiceImpl` 自 2026-08-08 起被多次功能与修复提交触及，最近一次是 2026-10-22（T-ACCESS-148）。
- 已有载体：Q-065 登记「行数不是拆分理由，真实功能改动时再定拆分点」；定案登记表没有授权计划结构的条目。

原报告建议判定（§三.7）：

- 统一入口、先校验后应用、主子授权同事务、自动授权不作为推导种子，值得保留：属实。
- 身份解析、条件处理、转授、子权限、删除级联和审计准备汇集在一处：属实，这些准备都在 `prepare` 这一个方法里线性排列；行级规则已在上述复用服务中。
- 按稳定处理阶段提取具体组件、保持一个事务编排入口：事务编排入口只有应用服务一处；组件提取本次不做。没有发现由结构导致的缺陷或被卡住的待办（按提交标题与任务卡核对，未逐个审阅代码差异）；用户确认先不拆，后续再评估。
- 准备计划时读取全租户操作定义，可评估收窄：读取属实。只取新建项类型的收窄不成立——被更新行会被 20036 误拒，删除审计键丢失操作码；保留 20005 与 20008 区分的收窄需要在未命中时补查其他类型。用户确认改为按类型读取并取消 20008 的区分，转出 T-PERM-125。

核查中发现、原报告未列：

- 契约两册合并后，授权章节由旧册的 §5.5、§6.4、§6.5、§6.5.1、§6.5.2 变为 §11.1 至 §11.5。`PermissionGrantPlanDomainService` 与 `PermissionGrantPlanDomainServiceImpl` 的注释、`PermissionGrantAppServiceImplTest` 与 `PermissionGrantPlanDomainServiceImplTest` 的注释、引擎实现 §4.1 仍写旧编号，已订正。
- 引擎实现 §4.2 的时序图与伪代码与代码不符：引用已删除的 `engine.hasPermissionByCode`，方法名 `applyPlan` 与现名不符，缺树写锁、角色有效性与自动授权重算。已改写为保存入口步骤、预检阶段顺序与操作定义读取。

design_writeback：引擎实现（§4.1、§4.2）、契约总册（§11.4）。

本地双轨核对：代码轨核对生产代码与测试的差异只有注释行，编译与受影响测试类通过。文档轨核对本卡与 T-PERM-125、T-FE-084、T-PERM-120、T-ACCESS-157、T-ACCESS-159 的 frontmatter 与链接，看板与计划的状态、计数器、任务行和依赖同步，被删小节在活文档中没有入链，旧编号在代码、测试与引擎实现中没有残留，轮次词扫描无命中。

验证（2026-11-26）：

- `mvn test -pl access-service -am -Dtest='PermissionGrantPlanDomainServiceImplTest,PermissionGrantAppServiceImplTest' -Dsurefire.failIfNoSpecifiedTests=false` — 93 项 0 失败 0 错误 0 跳过（`PermissionGrantPlanDomainServiceImplTest` 82、`PermissionGrantAppServiceImplTest` 11，按 surefire 报告的 testcase 条目计），BUILD SUCCESS；access-service 主代码与测试代码均实际编译。
- 未跑全量与容器测试：生产代码与测试的逻辑未改动。

验证方式：后端代码只读对照。未做性能测量（查询是否走索引未用 EXPLAIN 核实），未在浏览器操作页面。
