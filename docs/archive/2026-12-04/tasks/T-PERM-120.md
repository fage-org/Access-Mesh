---
doc_type: task
id: T-PERM-120
title: 资源类型配置与生命周期职责核查
status: done
plan: docs/archive/2026-12-04/architecture-boundary-remediation-plan.md
domain: access-service
design_refs:
  - docs/design/resource-association.md
  - docs/design/access-service-api-contract.md
  - docs/design/frontend/resource-operation.md
  - docs/design/access-service-architecture.md
  - docs/design/frontend/type-definition.md
depends_on: []
acceptance:
  - "核对原报告所列建议与当前实现/规范/已有任务，明确成立、已覆盖、已知边界或证据不足，不照单全收。"
  - "形成具体场景与可审阅方案；未确认项保持待定，不能记为接受风险或已经决定不改。"
  - "用户确认后的长期结论归 design_refs；需要实施时分配未占用实现任务并同步本计划、看板和依赖。"
  - "核查阶段仅做必要只读/最小验证；不默认写测试、跑全量或启动大范围重构。"
design_writeback:
  required: true
  status: done
last_updated: 2026-11-29
---

## 背景

来源：原报告（外评快照按定规不入库） §三.8/9、§四资源类型操作；覆盖定位见[范围映射](evidence/architecture-boundary-remediation/scope-map.md)。基线为 `44e5b03e2`，原报告的推测与测试声明不自动作为本任务已完成证据。

parent_id、depend_on、专属归属/通用引用、维护来源具有不同语义；已有 ResourceAssociationDeclaration、GrantOriginRole 等类型化解析。

## 范围

核对关联读取/生命周期清理/依赖重算的职责、真实批量成本与现有解析器；走查 JSON 编辑时已知配置键的保存/保留规则及错误反馈。来源解释目标解析（`DependencyAppServiceImpl.resolveExplainTarget`）的操作定义读取与 20005 判定已由 [T-PERM-125](T-PERM-125.md) 处理（T-PERM-119 转出），本卡不重复定方案。

## 当前口径

核查完成（2026-11-29）。当前口径：

1. 页面上的系统设置只经明确字段修改。类型表单与服务表单中，值合法的系统设置不出现在「扩展属性」文本框，文本框只显示其余键与值不合法的系统设置；文本框里出现值合法的系统设置时提交前拦截；提交时合并为一个 JSON 字符串，接口格式不变。类型表单的关系性质选为普通资源时删除允许主类型键，不再写入空数组。由 [T-FE-087](T-FE-087.md) 实施（2026-11-29 用户确认）。
2. 所有权声明的结构规则只有一份实现，保存拒绝与读取回退共用；20056 的提示改为可读文本；`ResourceAssociationDomainService` 接口的两个查询方法降为实现类私有方法。由 [T-PERM-126](T-PERM-126.md) 实施（2026-11-29 用户确认）。
3. `ResourceAssociationDomainServiceImpl` 不拆分。关联读取、关联清理、同步发布、管理面展示、授权守卫与类型声明守卫由它承接，与[服务架构](../../../../docs/design/access-service-architecture.md#resource-association-storage)一致；除每个请求对固定的主资源各查一次外，查询按集合批量执行，运行时只在带父资源时读关系表。拆分评估归 [Q-065](../../../pending-problems.md#q-065)，下次真实改到某一段时再定（2026-11-29 用户确认）。
4. `extra` 的线格式（JSON 字符串）与未知键的处理（原样保存、不校验）维持现状；关系只支持一层（2026-11-29 用户确认维持）。
5. `SyncTypeGuard` 的保存校验与读取解析不合并。读取侧对缺失配置与非法 JSON 按无权限处理，对部分非法结构按分类或元素容错读取，结果只会是合法声明的子集，不会放大权限。

权威回写位置：[资源关系设计](../../../../docs/design/resource-association.md)（§2 补关联领域服务不拆分的结论）、[类型定义页设计](../../../../docs/design/frontend/type-definition.md)（§4.3 补表单现状与目标口径注记；正文缺所有者角色选择器与关系声明明确字段，由 [T-FE-087](T-FE-087.md) 回写时补齐）。[契约总册](../../../../docs/design/access-service-api-contract.md) §12.6、§13.1、§19.9，[资源与操作页设计](../../../../docs/design/frontend/resource-operation.md) §2 与[服务架构](../../../../docs/design/access-service-architecture.md)的关系存储段同实现核对一致，未改。

## 验收对照

- [x] 核对原报告所列建议与当前实现/规范/已有任务，明确成立、已覆盖、已知边界或证据不足，不照单全收。
- [x] 形成具体场景与可审阅方案；未确认项保持待定，不能记为接受风险或已经决定不改。
- [x] 用户确认后的长期结论归 design_refs；需要实施时分配未占用实现任务并同步本计划、看板和依赖。
- [x] 核查阶段仅做必要只读/最小验证；不默认写测试、跑全量或启动大范围重构。

## 非目标 / 遗留

- 类型定义页设计没有反映所有者角色选择器（T-PERM-062）与关系声明明确字段（T-FE-080）两次表单改动，本卡只在 §4.3 补注记，正文由 [T-FE-087](T-FE-087.md) 回写。
- `ResourceAssociationDomainServiceImpl` 的拆分评估归 [Q-065](../../../pending-problems.md#q-065)；[T-PERM-119](T-PERM-119.md) 对授权计划预检的结论相同。
- JSONB 的长期数据维护成本没有测量需求：类型定义的行数等于租户内的类型数。schema 面的核查范围见 T-ACCESS-153、T-ACCESS-158、T-ADMIN-037。
- 业务域配置的 `extra` 是声明式 JSON 文本框，由 [T-PERM-121](T-PERM-121.md) 核查。

不自动启动本计划外暂缓事项。新发现缺陷或范围变化须先核实；有现有任务/问题载体则回链，无载体且暂不可执行才按治理登记。需要增加实现卡时从看板计数器取未占用编号，同步计划与 T-ACCESS-159 的依赖；不以本卡核查结论自动授权其他实施。

## 完成记录

2026-11-29 完成（只读核查；生产代码、测试与前端代码未改动，改动为文档）。

盘点（按源码核对）：

- 类型 `extra` 中后端解释的键：

| 键 | 含义 | 保存时拒绝的条件 |
|---|---|---|
| `managedMode` | 维护方，`MANAGED` 由 IAM 管理员维护，`SYNC` 由业务服务同步维护 | 变更声明：系统预置类型，或类型下已有有效资源行（20056） |
| `syncSourceService` | `SYNC` 的来源服务编码 | `SYNC` 缺来源，或来源未注册、未启用（20044） |
| `grantOriginRole` | 类型所有者角色 | 新建请求的 `extra` 自带该键，或非自定义资源类型携带（20044） |
| `associationMode` | 关系性质，`NONE`、`EXCLUSIVE`、`SHARED` | 改变关系用途：类型曾有资源、关系或业务授权（20081） |
| `associationParentTypeCodes` | 允许的主资源类型 | 专属或通用却为空、超过上限、含自身（20044） |
| 其他键 | 租户自己的扩展 | 不校验 |

- 提交内容决定这些键的结果（带 `extra` 时是整串替换）：

| 提交内容 | 维护方与来源 | 关系声明 | 所有者指针 | 其他键 |
|---|---|---|---|---|
| 更新请求不带 `extra` | 保持原值 | 保持原值 | 保持原值 | 保持原值 |
| 更新请求带 `extra`，整组键都没有 | 声明被清除，回到 `MANAGED`；系统预置类型或类型下已有资源行时拒绝（20056） | 回到 `NONE`；类型曾有资源、关系或业务授权时拒绝（20081） | 保留原值，服务端合并回去 | 丢失 |
| 更新请求带 `extra`，只带组内一个键 | 拒绝（20044）：`SYNC` 缺来源，或来源没有维护方 | 拒绝（20044）：专属或通用缺允许主类型，允许主类型缺关系性质，或 `NONE` 带允许主类型 | 不携带即保留 | — |
| 新建请求 | 按提交内容保存 | 按提交内容保存 | 由请求字段 `ownerRoleTypeCode`、`ownerRoleExternalId` 注入 | 按提交内容保存 |

- 保存入口：`TypeDefinitionAppServiceImpl` 的新建与更新路径依次执行 JSON 校验、所有权与关联声明的结构校验、声明变更守卫、指针的保留与迁移判定。读取入口有三个解析器：`ResourceTypeOwnershipGuard.parseOwnership`、`GrantOriginDomainService.parseGrantOriginPointer`、`ResourceAssociationDeclaration.parse`。读取侧对不合法结构的处理各不相同：所有权记 WARN 后按 `MANAGED` 处理；指针在更新入口对存量降级为无指针；关联声明拒绝。
- 页面形态：类型表单从 T-FE-080 起有明确字段，数据源是 `formData.extra` 字符串，文本框与明确字段共用（`TypeForm.vue:160-205`、`:469-476`）；系统预置类型在页面上没有编辑入口。服务表单只有 JSON 文本框，提示文字没有提到 `syncTypes`（`ServiceForm.vue:147-155`）。T-FE-080 的提交 `ca952ae7a` 是原报告基线 `44e5b03e2` 的祖先。
- 关联领域服务：`ResourceAssociationDomainServiceImpl` 承接类型声明守卫、关联清理、同步发布、管理面展示、运行时读取与授权守卫。调用方是类型管理（`assertTypeChangeAllowed`、`assertTypesDeletable`）、资源管理与资源同步（删除展开、关联清理、发布）、资源管理页与授权页（候选与展示）、授权保存（`validateGrantBindings`）、权限判定引擎（`QueryReadSupport` 的运行时读取）。运行时读取只在带父资源时进入，并有请求内缓存；同步发布在 `preparePublications` 一次预载后逐项校验；除每个请求对固定的主资源各查一次外，查询按集合批量执行，没有发现循环内的单条查询。依赖编译与自动授权重算在 `DependencyCompilationDomainService` 与 `AutoGrantMaterializationDomainService`，关联服务只在清理授权后调用它们。
- 能力包之间经领域服务互相调用，没有直读其他能力包的 Mapper（架构断言零容忍）。

原报告建议判定：

- resource 包：「职责密集」属实，服务登记、接口映射、资源 CRUD、同步、依赖编译与关联关系都在一个能力包。「四种关系分别建模有必要」属实，与资源关系设计 §3 一致。「关联读取、生命周期清理和依赖重算应分别清楚」部分成立：依赖编译与重算已独立；关联读取与关联清理在同一个领域服务，按调用点与方法走查没有发现由结构导致的问题（未逐行审阅实现，未逐个审阅提交差异），是否拆分经用户确认暂不拆。「关系只支持一层值得保留」已覆盖。
- type 包：「`extra` 同时承载开放扩展和强约束配置」属实。「整体 JSON 编辑迫使前后端理解多个键的保存规则」属实，见上表。「解析、校验、页面编辑收敛为类型化模型，线格式兼容」：解析已是类型化，页面已有明确字段，所有权声明的保存校验与读取解析是两份手写的同构规则，转出 T-PERM-126。「不必拆表或新增配置引擎」已覆盖。「操作缓存问题优先」已由 T-PERM-113 完成。
- 前端：「明确字段编辑和校验反馈」：自定义资源类型已有明确字段，文本框与明确字段共用一份数据，转出 T-FE-087。前端对组合错误有提交前拦截；后端的拒绝以整条消息弹出，不定位到输入项。
- schema：「JSONB 长期成本」证据不足，没有测量需求。

核查中发现、原报告未列：

- 所有权声明的保存校验（`validateExtraDeclaration`）与读取解析（`parseOwnership`）各写一份。此前读取侧缺少来源长度的检查，来源超长的类型被读取成合法的「业务服务维护」，没有任何写入方（提交 `6a800049d` 补齐）。转出 T-PERM-126。
- 20056 的提示把 `Ownership` 记录的默认文本拼进消息（`ResourceTypeOwnershipGuard.java:393`、`:399`）。转出 T-PERM-126。
- `ResourceAssociationDomainService` 接口的 `findByPrimaryIds`、`findByExclusiveIds` 在实现类之外没有调用方，主代码与测试中都没有。转出 T-PERM-126。
- 服务配置的 `extra.syncTypes` 没有专门控件，服务表单只有 JSON 文本框。转出 T-FE-087。
- 类型定义页设计没有反映所有者角色选择器与关系声明明确字段。已补注记，正文由 T-FE-087 回写。

design_writeback：资源关系设计（§2）、类型定义页设计（§4.3）。

验证方式：后端与前端代码只读对照，未运行测试，未做性能测量，未在浏览器操作页面。

**codex sol 外评（2026-11-29，gpt-6.1-sol + max，read-only，multi_agent 硬关）**：评审范围是本卡收口与 [T-PERM-126](T-PERM-126.md)、[T-FE-087](T-FE-087.md) 建卡的工作区改动，P0、P1 为零，P2 三项、P3 两项，过度设计可裁剪项无。五项经代码核实全部属实，处置如下：

- T-PERM-126 的保存校验顺序写错，并遗漏内部来源对系统预置类型的注册豁免。已按代码改为实际顺序。
- T-FE-087 允许在文本框输入合法的系统设置，与「只经明确字段修改」冲突。经用户确认改为提交前拦截，文本框与明确字段分别保存、提交时合并。
- T-FE-087 对不合法存量数据的可修正范围承诺过大。已限定为现有更新接口能保存的形态，无法恢复的边界写入非目标。
- 本卡对 `SyncTypeGuard` 读取侧的描述有误：读取侧对部分非法结构容错读取，不是一律按无权限处理。「不合并」的结论不变，理由已改。
- 本卡的省略结果表混淆了删除整组与省略单键。已改写为键的含义与提交内容对应的结果两张表。

同批订正：查询批量的表述（固定的主资源每个请求各查一次）、来源类型的校验说明、T-PERM-126 的 `design_refs`（没有设计改动，改为空）。评审另指出类型表单在关系性质切回普通资源后保存被拒（`TypeForm.vue:198`、`ResourceAssociationDeclaration.java:39`），经核实属实，经用户确认并入 T-FE-087。
