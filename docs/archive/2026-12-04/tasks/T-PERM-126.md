---
doc_type: task
id: T-PERM-126
title: 类型所有权声明解析合并、提示订正与关联服务接口收窄
status: done
plan: docs/archive/2026-12-04/architecture-boundary-remediation-plan.md
domain: access-service
design_refs: []
depends_on: []
acceptance:
  - "所有权声明的结构规则只有一份实现：ResourceTypeOwnershipGuard 内保存边界校验与读取解析调用同一个结构解析；结构不合法时，保存侧仍按既有消息文本拒绝（20044），读取侧仍记录 WARN 并按 MANAGED 处理。"
  - "保存侧只替换结构解析：关联声明校验、所有权引用校验（含 access-service 内部来源对系统预置类型豁免注册查询）的拒绝位置、顺序、消息文本和错误码不变。"
  - "同一组结构样本分别交给保存校验与读取解析：不合法样本保存侧拒绝、读取侧回退 MANAGED，合法样本两侧得到相同的声明值。"
  - "20056 的两条提示不再包含 Java 对象默认文本，包含类型编码与变更前后的维护方、来源；现有断言不变。"
  - "ResourceAssociationDomainService 接口不再暴露 findByPrimaryIds 与 findByExclusiveIds，实现类内部的使用不变。"
  - "无契约、DTO、schema 改动；access-service 单测轨道通过，相关容器测试通过。"
design_writeback:
  required: false
last_updated: 2026-11-30
---

## 背景

来源：[T-PERM-120](T-PERM-120.md) 核查，2026-11-29 用户确认实施；2026-11-30 用户审阅卡内细节后确认启动。

类型 `extra` 中的维护方与来源服务，在 `ResourceTypeOwnershipGuard` 里有两段手写的结构规则。保存边界校验 `validateExtraDeclaration` 遇到不合法结构抛出 `IllegalArgumentException`，由调用方转为 20044；读取解析 `parseOwnership` 遇到不合法结构记录 WARN 并按 MANAGED 处理。

两段规则目前一致，但需要各自修改。此前读取侧比保存侧少一条「来源不超过 128 字符」的检查：来源超长的类型被读取成合法的「业务服务维护」，外部同步因来源对不上被拒，管理面因类型由业务服务维护而只读，维护方又因类型下有资源行不能改回，这个类型没有任何写入方（提交 `6a800049d` 补齐）。规则保留两份手写，新增规则只改一边会重现同一后果。

同批处理两项核查发现：

- 20056 的两条提示把 `Ownership` 记录的默认文本拼进消息，管理员看到的是 `Ownership[managedMode=SYNC, syncSourceService=example-service] -> Ownership[managedMode=MANAGED, syncSourceService=null]`。
- `ResourceAssociationDomainService` 接口的 `findByPrimaryIds`、`findByExclusiveIds` 在实现类之外没有调用方，主代码与测试中都没有。

## 范围

| 位置 | 实施前 | 目标 |
|---|---|---|
| `ResourceTypeOwnershipGuard` 的结构规则 | `validateExtraDeclaration` 与 `parseOwnership` 各写一份 | 一个私有的结构解析，返回声明值或不合法原因；保存侧与读取侧各自决定失败处理 |
| `ResourceTypeOwnershipGuard.rejectIfDeclarationChangeBlocked` | 提示拼接 `Ownership[...]` | 可读文本 |
| `ResourceAssociationDomainService` 及其实现 | 两个查询方法在接口上 | 降为实现类的私有方法 |

## 当前口径

- 结构规则的范围不变：已知键不接受显式 null；维护方只能是 `MANAGED` 或 `SYNC`；`SYNC` 必须携带来源；来源是非空白字符串、不含首尾空白、不超过 128 个字符；`MANAGED` 不携带来源；非 `resource_type` 不携带这两个键。保存侧的消息文本不变。
- 保存侧只把结构解析换成共享实现，其余保持现有顺序。`validateExtraDeclaration` 先做关联声明校验，再做所有权声明的结构校验。结构合法且维护方为 `SYNC` 时依次检查：缺来源即拒绝；`API` 类型只接受种子同款来源 `access-service`；来源为 `access-service` 时仅系统预置类型可声明，通过后直接放行，不查询服务注册；保留的内部来源拒绝；其余来源查询服务注册与启用状态。
- 读取侧的 WARN 带上不合法原因，保持可诊断。
- 对照用例覆盖的结构样本：无声明、`MANAGED`、`SYNC` 带来源、已知键显式 null、仅有来源没有维护方、维护方不是字符串或取值超出范围、`MANAGED` 带来源、`SYNC` 缺来源、来源为空白、来源含首尾空白、来源超过 128 个字符、来源不是字符串。
- 对照用例在合并前后都通过，作用是防止两段规则再次分叉，不是修复锁。同时违反多条结构规则的样本，保存侧的消息与合并前相同。
- 20056 提示的目标形态：「系统预置类型所有权声明不可变更: API，业务服务维护（access-service）→ IAM 管理员维护」「类型所有权声明不可变更（类型下存在有效资源行）: DEMO_FIELD，业务服务维护（example-service）→ IAM 管理员维护」。`ResourceTypeOwnershipGuardTest` 新增消息断言（包含类型编码与变更前后的可读文本，不含 `Ownership[`），其中「不含 `Ownership[`」在旧实现下失败；现有用例对 20056 只断言错误码，不变。
- 接口收窄由编译锁定。测试没有引用这两个方法名，不需要改测试。
- `SyncTypeGuard` 的保存校验与读取解析不合并。读取侧对缺失配置与非法 JSON 按无权限处理，对部分非法结构按分类或元素容错读取，结果只会是合法声明的子集，不会放大权限；两边的差异不会造成保存能过而运行时锁死的类型（[T-PERM-120](T-PERM-120.md) 核查结论）。

测试落在 `ResourceTypeOwnershipGuardTest`。验证方式按[测试技能](../../../../.agents/skills/access-mesh-testing/SKILL.md)选择最小充分层级：现有用例与新增用例都不需要容器；`ResourceAssociationDomainService` 的行为没有变化，容器用例按受影响范围定向运行。

权威回写位置：无契约变化。实施中若发现契约 §13.1 对所有权声明的表述需要订正，一并处理并回填 `design_refs`。

## 验收对照

- [x] 所有权声明的结构规则只有一份实现：`ResourceTypeOwnershipGuard` 内保存边界校验与读取解析调用同一个结构解析；结构不合法时，保存侧仍按既有消息文本拒绝（20044），读取侧仍记录 WARN 并按 MANAGED 处理。
- [x] 保存侧只替换结构解析：关联声明校验、所有权引用校验（含 `access-service` 内部来源对系统预置类型豁免注册查询）的拒绝位置、顺序、消息文本和错误码不变。
- [x] 同一组结构样本分别交给保存校验与读取解析：不合法样本保存侧拒绝、读取侧回退 MANAGED，合法样本两侧得到相同的声明值。
- [x] 20056 的两条提示不再包含 Java 对象默认文本，包含类型编码与变更前后的维护方、来源；现有断言不变。
- [x] `ResourceAssociationDomainService` 接口不再暴露 `findByPrimaryIds` 与 `findByExclusiveIds`，实现类内部的使用不变。
- [x] 无契约、DTO、schema 改动；access-service 单测轨道通过，相关容器测试通过。

## 非目标 / 遗留

- 不改 `extra` 的线格式、保存规则与错误码。
- 不拆分 `ResourceAssociationDomainServiceImpl`（[T-PERM-120](T-PERM-120.md) 核查，拆分评估归 [Q-065](../../../pending-problems.md#q-065)）。
- 不处理 `SyncTypeGuard`。
- 页面上的系统设置与扩展属性文本框分离由 [T-FE-087](T-FE-087.md) 实施，本卡不改前端。
- 读取侧的空白判定随合并改为与保存侧相同：来源 `trim()` 后为空才算空白。合并前读取侧用的是 `isBlank()`，它还识别 Unicode 空白（全角空格等）。差别只出现在来源仅由这类空白组成的类型行上：合并前读取侧回退 MANAGED，现在解析为合法的 SYNC 声明，来源是该空白串。这类行无法经 API 写入——保存时来源须等于已注册的服务编码，而 `ServiceConfigReq` 对 `serviceCode` 的校验是 `^[A-Za-z0-9][A-Za-z0-9._-]*$`；只有直写库才会出现。来源首尾带 Unicode 空白的行在合并前后都解析为合法 SYNC，是既有状态。是否收紧空白判定属于规则范围变更，本卡不改，处理方式待定。

不自动启动本计划外暂缓事项。新发现缺陷或范围变化须先核实；有现有任务/问题载体则回链，无载体且暂不可执行才按治理登记。需要增加实现卡时从看板计数器取未占用编号，同步计划与 T-ACCESS-159 的依赖；不以本卡结论自动授权其他实施。

## 完成记录

2026-11-30 实施并自验：

- **改动面**：`ResourceTypeOwnershipGuard` 增加私有的结构解析 `parseDeclaration`，保存边界校验 `validateExtraDeclaration` 与读取解析 `parseOwnership` 都调用它。结构不合法时，保存侧仍抛 `IllegalArgumentException`（调用方转为 20044，消息文本不变），读取侧记 WARN（带原因）并按 MANAGED 处理。「声明键仅适用于 resource_type」需要类型种类，留在保存侧，位置在显式 null 之后、其余结构原因之前。`Ownership` 增加 `describe()`，20056 的两条提示改为可读文本。`ResourceAssociationDomainService` 接口删除 `findByPrimaryIds` 与 `findByExclusiveIds`，实现类内改为私有方法；接口上随之失去引用的 `ResourceAssociation` import 一并删除。无契约、DTO、schema 改动。
- **测试**：`ResourceTypeOwnershipGuardTest` 新增结构对照用例（同一组样本分别交给保存校验与读取解析，含同时违反多条规则的样本，保存侧断言合并前的消息原文）、保存侧报出顺序用例（关联声明 → 显式 null → 类型种类限定 → 其余结构原因）与 20056 提示文本用例；现有用例不变。
- **旧实现下的结果（2026-11-30）**：`mvn test -pl access-service -DskipTestcontainers=true -Dtest=ResourceTypeOwnershipGuardTest` 54 项 1 失败。失败的是提示文本用例的「不含 `Ownership[`」断言，实际消息为 `系统预置类型所有权声明不可变更: API Ownership[managedMode=SYNC, syncSourceService=access-service] -> Ownership[managedMode=MANAGED, syncSourceService=null]`。结构对照与报出顺序用例在旧实现下通过，它们的作用是防止规则分叉，不是修复锁。
- **结构对照的敏感性**：把共享解析里的长度规则临时改成「达到 128 个字符即不合法」后，「来源恰为 128 字符」样本失败，其余样本通过；规则复原后全部通过。
- **回归（2026-11-30）**：access-service 单测轨道 `mvn test -pl access-service -DskipTestcontainers=true` 2044 项 0 失败 0 跳过。定向容器用例 `ResourceAssociationDomainPgIT`、`ResourceAssociationAuthorizationPgIT`、`AutoGrantMaterializationPgIT`、`CustomResourceTypeSlicePgIT`、`TypeDefinitionProjectionPgIT` 58 项 0 失败。默认 fork 并行的第一次运行里，一个 fork 的 Docker 探测失败，分到它的四个类整类跳过（37 项 Skipped，构建仍为成功），只有 `AutoGrantMaterializationPgIT` 执行；以 `-Dit.forkCount=1` 串行复跑这四个类后全部执行通过（38 项）。
- **双轨评审（主代理直跑）**：代码轨核对保存侧的报出顺序与消息文本、读取侧对各输入的结果、接口收窄的编译锁定与调用面、换行符与编码，没有发现确定性缺陷；空白判定的边界观察记入「非目标 / 遗留」。文档轨核对任务卡口径与实现、契约总册 §13.1、能力包结构文档与 CHANGELOG；对外行为只有 20056 的提示文本变化，契约不动。
