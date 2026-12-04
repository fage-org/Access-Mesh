---
doc_type: task
id: T-PERM-118
title: 角色类型支持面与管理提示核查
status: done
plan: docs/archive/2026-12-04/architecture-boundary-remediation-plan.md
domain: access-service
design_refs:
  - docs/design/access-service-api-contract.md
  - docs/design/engine/implementation.md
  - docs/design/frontend/role-manage.md
  - docs/design/frontend/permission-grant.md
  - docs/design/engine/overview.md
  - docs/design/engine/core-flows.md
  - docs/design/default-org-tree-user-lifecycle.md
depends_on: []
acceptance:
  - "核对原报告所列建议与当前实现/规范/已有任务，明确成立、已覆盖、已知边界或证据不足，不照单全收。"
  - "形成具体场景与可审阅方案；未确认项保持待定，不能记为接受风险或已经决定不改。"
  - "用户确认后的长期结论归 design_refs；需要实施时分配未占用实现任务并同步本计划、看板和依赖。"
  - "核查阶段仅做必要只读/最小验证；不默认写测试、跑全量或启动大范围重构。"
design_writeback:
  required: true
  status: done
last_updated: 2026-11-25
---

## 背景

来源：原报告（外评快照按定规不入库） §三.6、§四角色、§七 GROUP_ROLE/PERSONAL；覆盖定位见[范围映射](evidence/architecture-boundary-remediation/scope-map.md)。基线为 `44e5b03e2`，原报告的推测与测试声明不自动作为本任务已完成证据。

管理页以 BASIC_ROLE 为主；GROUP_ROLE 写入口受限而有历史展开与清理，PERSONAL 生命周期预留，自定义类型主要经同步。底层可表达不等于产品已开放。

## 范围

核对类型下拉、手工管理/同步/历史读取/清理矩阵及拒绝提示，检查支持说明与实际调用；枚举拟裁剪机制的存量事实与消费者。

## 当前口径

核查完成（2026-11-25）。当前口径：

1. 角色类型在各入口的支持面以[契约总册 §10.6](../../../../docs/design/access-service-api-contract.md#contract-section-10-6) 的矩阵为准。管理台角色页只维护 `BASIC_ROLE`，「新增角色」与表单类型选项只有它。
2. `GROUP_ROLE`：写入入口全部拒绝，存量角色行可读、可经 `move`、`remove` 清理；运行时展开退役已由 [T-PERM-123](T-PERM-123.md) 实施。没有在用的环境存在存量行，不提供数据订正。
3. 角色同步只接受自定义类型；成员关系同步对 `BASIC_ROLE` 须声明后放行、对 `PERSONAL` 拒绝。两者已由 [T-PERM-124](T-PERM-124.md) 实施。
4. `PERSONAL`：维持现状——通用接口可创建、授权与分配，没有生命周期，管理台没有维护页与授权入口。个人角色随用户创建的生命周期转入独立[计划](../personal-role-lifecycle-plan.md)，由 [T-ACCESS-162](T-ACCESS-162.md) 定稿，只建卡未启动。
5. 拒绝提示的说明文字与表结构注释已随 T-PERM-123、T-PERM-124 订正，以契约总册 §10.6 为准。

权威回写位置：契约总册（§10.1、§10.6、§19.4、§19.9）、[角色管理页设计](../../../../docs/design/frontend/role-manage.md)、[授权页设计](../../../../docs/design/frontend/permission-grant.md)、[引擎概览](../../../../docs/design/engine/overview.md)、[核心流程](../../../../docs/design/engine/core-flows.md)、[引擎实现](../../../../docs/design/engine/implementation.md)、[组织与用户生命周期](../../../../docs/design/default-org-tree-user-lifecycle.md)。本卡只做只读核查，不修改生产代码与测试。

## 验收对照

- [x] 核对原报告所列建议与当前实现/规范/已有任务，明确成立、已覆盖、已知边界或证据不足，不照单全收。
- [x] 形成具体场景与可审阅方案；未确认项保持待定，不能记为接受风险或已经决定不改。
- [x] 用户确认后的长期结论归 design_refs；需要实施时分配未占用实现任务并同步本计划、看板和依赖。
- [x] 核查阶段仅做必要只读/最小验证；不默认写测试、跑全量或启动大范围重构。

## 非目标 / 遗留

- 自定义 role_type 之间的同名改写：两个服务声明同一个自定义类型时，后同步者仍可改写前者写入的同名角色行。行为已由 T-PERM-124 的旧实现下失败用例实证（单测与容器测试两层）；本次不处理（2026-11-25 用户确认），登记在 [T-PERM-124](T-PERM-124.md) 的非目标。
- `RoleResp.roleTypeName` 对自定义角色类型返回空串（`RoleType.safeGetLabel`）。用户详情的分配候选只含 `BASIC_ROLE` 与 `PERSONAL`，其他页面是否展示它未核。
- 成员关系同步的绑定经过角色互斥写守卫：`UserRoleSyncAppServiceImpl` 在绑定路径装载互斥规则（T-PERM-064、T-PERM-075 的守卫），核对于 T-PERM-124。
- 同步通道的结论（预置类型放行、同名角色行改写）已由 T-PERM-124 的旧实现下失败用例实证，单测与容器测试两层。

不自动启动本计划外暂缓事项。新发现缺陷或范围变化须先核实；有现有任务/问题载体则回链，无载体且暂不可执行才按治理登记。需要增加实现卡时从看板计数器取未占用编号，同步计划与 T-ACCESS-159 的依赖；不以本卡核查结论自动授权其他实施。

## 完成记录

2026-11-25 完成（只读核查；生产代码与测试未改动，改动为文档）。

盘点（按源码核对）：

- 管理台角色页：`MANAGEABLE_ROLE_TYPES` 只含 `BASIC_ROLE`，「新增角色」下拉与表单类型选项由它派生。
- `abstract-role/create`：`ORG`、`POSITION` 由本地投影保护拒绝（20045），`GROUP_ROLE` 拒绝（20022），`PERSONAL` 走通用路径；自定义类型在应用服务层放行，但领域层的类型枚举校验只接受预置类型值，实际以 400 返回。`update` 对 `GROUP_ROLE` 与本地投影行拒绝；`move`、`remove` 对本地投影行拒绝，对 `GROUP_ROLE` 可用。
- 同步：`abstract-role` 的 `sync|full-sync` 拒绝保留键与 `GROUP_ROLE`，其余按服务-类型白名单放行；`user-role` 的 `sync|full-sync` 同样只拦这两类。白名单保存只校验结构。
- 用户详情的分配候选为 `BASIC_ROLE` 与 `PERSONAL`；授权页角色入口只列 `BASIC_ROLE`；互斥规则页的角色选项请求 `BASIC_ROLE` 与 `GROUP_ROLE`。
- 拒绝点：管理接口与同步接口对 `GROUP_ROLE` 的拒绝共用 `ROLE_TYPE_MISMATCH(20022)` 与同一句式，括注「首期功能角色仅 BASIC_ROLE」与接口实际支持面不符。
- `PERSONAL` 在后端没有专属逻辑，后端测试没有引用。
- `GROUP_ROLE` 的运行时展开仍有消费者：引擎有效角色与原始持有候选、缓存失效反查、`AbstractRoleMapper` 的组树与祖先组递归查询。`UserRoleWriteProjectionPgIT`、`RoleMutexGuardPgIT`、`PermissionCharacterizationPgIT`、`TreeCycleHardeningPgIT`、`SubjectDomainServiceImplTest`、`PermissionConflictDomainServiceImplTest` 锁定展开语义，其中前四个类是容器测试。
- 新租户只有 role_type 类型种子，引导只种 `bootstrap-admin`，没有 `GROUP_ROLE` 或 `PERSONAL` 角色行。

原报告建议判定（§三.6、§四角色管理、§七）：

- 产品支持面小于底层模型表达面：属实，见契约总册 §10.6。
- 不宜把这些类型都写成当前用户可用功能：部分成立——README、契约总册 §10.3 与 §10.5、角色管理页设计 §1、授权页设计已写对；引擎概览与核心流程、组织与用户生命周期、契约总册 §10.1 的表述过时，已订正。
- 统一类型能力说明：成立，支持面原先分散在契约总册 §5、§10、§19 与多份设计文档；已新增契约总册 §10.6。
- 统一错误提示：基本已覆盖，各拒绝点同码同句式；括注说明与实际支持面不符，由 T-PERM-123、T-PERM-124 订正。
- 类型下拉别让人以为所有类型都能手工管理：已覆盖。
- 暂不扩展个人角色、分组组合入口：分组角色一侧已覆盖；个人角色按用户确认的方向转入独立计划。

核查中发现、原报告未列：

- 外部服务在白名单声明 `BASIC_ROLE` 或 `PERSONAL` 后，可经角色同步改写同名已有角色行（含管理台创建的角色），与契约总册 §19.4「均为调用方自有类型」不符；处理方式由 T-PERM-124 承接。
- 表结构注释与实现不符：`abstract_role` 表注释称 `ORG/POSITION` 可由外部系统同步，`user_role.target_type` 注释列出的取值多于实际写入。随 T-PERM-123、T-PERM-124 订正。

design_writeback：契约总册（§10.1 过时表述订正、新增 §10.6 角色类型支持矩阵、§19.4 与 §19.9 补目标口径、§10.5 补退役指针）、引擎概览与核心流程（角色模型表述改为当前事实）、引擎实现（缓存失效段补退役指针；目录移除已不存在章节的条目并修正 DTO 章节锚点）、组织与用户生命周期（功能角色分配的类型列表订正）、角色管理页设计（补类型支持面指针、订正「由外部同步生成」、个人角色去向）、授权页设计（个人角色去向）。

本地双轨核对：无生产代码与测试改动。代码轨核对各入口的类型判定、拒绝先后顺序与测试消费者，写入的代码事实与源码逐项对照。文档轨核对本卡与新卡的 frontmatter、看板与计划的状态、计数器、相对链接与显式锚点，轮次词扫描无命中。

验证方式：后端与前端代码只读对照，未运行测试，未在浏览器中操作页面。

**codex sol 外评处置（2026-11-25，gpt-6.1-sol + max，read-only，multi_agent 硬关）**：评审范围 `1935439ac..1d7a50fa2`，本卡与 T-PERM-124、T-PERM-123 同批。核查结论有两处与代码不符，均已订正：`abstract-role/create` 对自定义类型实际以 400 返回（领域层只接受预置类型值），本卡盘点与契约 §10.6 的「自定义类型可经管理接口创建」改为「创建不可、更新可」，按用户确认不改实现；`user-role/revoke` 查不到 `GROUP_ROLE` 形态的存量绑定行，「存量行可读、可清理」限定为角色行经 `move`、`remove` 清理。同名改写的遗留项表述与 T-PERM-124 的非目标对齐（本次不处理）。实现侧的处置见 T-PERM-123、T-PERM-124。
