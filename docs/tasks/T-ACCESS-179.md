---
doc_type: task
id: T-ACCESS-179
title: CEL 条件规范化同构校验接受同运算符右侧分组（Q-103）
status: done
plan: docs/plans/iam-architecture-refactoring-plan.md
domain: cross-service
design_refs:
  - docs/design/iam-architecture-refactoring-design.md#s7-1-cel
  - docs/design/access-service-api-contract.md#contract-section-15-1
depends_on:
  - T-ACCESS-175
acceptance:
  - "同运算符右侧分组的合法表达式可通过共享 CEL 运行时编译：`A && (B && C)`、`A || (B || C)` 及其多层嵌套、整体再加括号、外层衔接其他运算符、出现在三目分支／取反／函数实参里的同款分组，规范化文本、哈希、可下发属性与引用变量集和去掉这对括号的写法逐项相同。"
  - "同构校验对其余结构差异照旧拒绝：`!(!(request.hour >= 9))`、`-(-request.hour) >= 0` 仍返回 `NOT_NORMALIZABLE`；结构指纹对「节点编号、同运算符 `&&`／`||` 链的结合方式」以外的每个字段都敏感，字段清单由逐字段用例锁定。"
  - "结构指纹遇到不认识的节点种类或常量种类时返回无法比较，按不可规范化拒绝，不放宽为通过。"
  - "改动前能通过编译的写法全部保持通过；`gateway` 与 `access-service` 消费同一份运行时，两边的代码与配置不改。"
  - "重构方案 §7.1 与契约总册 §15.1 写明规范化文本与原表达式的等价判定；`CHANGELOG.md` 登记；[Q-103](../pending-problems.md#q-103) 收敛。"
design_writeback:
  required: true
  status: done
last_updated: 2026-12-12
---

## 背景

共享 CEL 运行时在保存条件前把表达式反解析成规范化文本，再把规范化文本重新编译并与原表达式比较语法树，结构不同即拒绝（运行时抛 `NOT_NORMALIZABLE`，对外是 20031 `CONDITION_RULES_INVALID`，实时校验接口返回 `valid=false`）。CEL 解析器把 `A && B && C` 建成左结合的树，手写的 `A && (B && C)` 建成右结合的树；反解析器认为这对括号多余，输出 `A && B && C`。两棵树语义相同而结构不同，合法表达式因此被拒（[Q-103](../pending-problems.md#q-103)）。本卡把比较方式改为「同运算符逻辑链摊平后比较」，其余结构差异照旧拒绝。

## 范围

| 位置 | 改动内容 |
|---|---|
| `perm-sdk/perm-common`（`cel`） | 新增包私有类 `CelAstIsomorphism`：直接在内存中递归比较两棵语法树与对应节点的引用表，不看节点编号，同运算符的 `&&`、`||` 二元链只看操作数序列（并核对链内全部调用节点引用一致），其余节点的每个字段直接逐项比较；遇无法比较的节点或常量种类（`NOT_SET`、`BYTES_VALUE`、未来新增种类）或悬空未比对引用返回 `false`；`CelConditionRuntime.compileNormalized` 改为调用它。 |
| `perm-sdk/perm-common`（测试） | 新增 `CelAstIsomorphismTest`（逐字段敏感、同运算符结合方式等价、节点与引用表绑定校验、悬空引用拒绝、无法比较的形态）；`CelConditionRuntimeCompileTest` 增同运算符右侧分组的编译、求值、「其余结构差异仍拒绝」与映射字面量编译求值的用例。 |
| `access-service`（测试） | `ConditionAppServiceImplTest` 增写入口落库与实时校验接口对同运算符右侧分组的用例（真实领域服务加真实运行时）。 |
| 文档 | [重构方案 §7.1](../design/iam-architecture-refactoring-design.md#s7-1-cel)、[契约总册 §15.1](../design/access-service-api-contract.md#contract-section-15-1)、`CHANGELOG.md`；[T-ACCESS-176](T-ACCESS-176.md) 的遗留条目改为已随本卡落地；Q-103 收敛。 |

## 当前口径

- **等价判定**：规范化文本再编译后的语法树与原表达式的语法树直接递归同构比较——表达式结构一致、每个节点上的引用一致，且引用表没有悬空未比对的条目即视为等价。比较不看节点编号；同运算符的 `&&`、`||` 二元链只看操作数序列，`a && (b && c)`、`(a && b) && c`、`a && b && c` 同形；其余每个字段都直接逐项比较——函数名、有无接收者与接收者表达式、实参顺序，字段名与存在性测试标志，列表元素与可选下标，映射与结构体条目的键、值与可选标志，结构体名，循环变量的各段，常量的种类与取值。无需中间文本编码，结构上不存在分隔符或边界移位碰撞，且保留节点到引用表的精确绑定。
- **只摊平 `&&` 与 `||`**：两者满足结合律，操作数求值没有副作用，摊平不改变结果。其他运算符不摊平——例如整数加法在溢出即失败的选项下 `(a + b) + c` 与 `a + (b + c)` 的结果可以不同，相等比较本身不满足结合律。
- **fail-closed 不变**：遇到不认识的节点种类或常量种类（`NOT_SET`、`BYTES_VALUE`、未来新增种类）或悬空引用一律返回 `false` 按不可规范化拒绝；`!(!(x))`、`-(-x)` 这类解析时被折叠、反解析后又写出来的写法仍被拒绝。
- **对外表现**：`A && (B && C)` 保存后落库为 `A && B && C`，与直接这样写的条件是同一身份（同一哈希）；错误码、消息与其余拒绝原因不变。
- **两端同源**：`gateway` 与 `access-service` 用同一份 `perm-common` 运行时，本卡不改两个服务的代码与配置；已落库的条件都是规范化文本，没有存量数据要迁移。

## 验收对照

- [x] 同运算符右侧分组的合法表达式可通过共享 CEL 运行时编译：`A && (B && C)`、`A || (B || C)` 及其多层嵌套、整体再加括号、外层衔接其他运算符、出现在三目分支／取反／函数实参里的同款分组，规范化文本、哈希、可下发属性与引用变量集和去掉这对括号的写法逐项相同。
- [x] 同构校验对其余结构差异照旧拒绝：`!(!(request.hour >= 9))`、`-(-request.hour) >= 0` 仍返回 `NOT_NORMALIZABLE`；结构指纹对「节点编号、同运算符 `&&`／`||` 链的结合方式」以外的每个字段都敏感，字段清单由逐字段用例锁定。
- [x] 结构指纹遇到不认识的节点种类或常量种类时返回无法比较，按不可规范化拒绝，不放宽为通过。
- [x] 改动前能通过编译的写法全部保持通过；`gateway` 与 `access-service` 消费同一份运行时，两边的代码与配置不改。
- [x] 重构方案 §7.1 与契约总册 §15.1 写明规范化文本与原表达式的等价判定；`CHANGELOG.md` 登记；[Q-103](../pending-problems.md#q-103) 收敛。

## 非目标 / 遗留

- 不放宽「不得存下语义走样的文本」这条不变量，不改反解析与字符串重新转义逻辑，不新增错误码。
- 不放宽双重否定、双重取负的写法（去掉多余的一层即可通过）；这类写法被拒时的提示仍是「规范化后的表达式与原表达式不一致」，没有补「怎么改」的说明。
- 不改前端编辑器与基础模式的生成形态。

## 完成记录

- **直接递归同构比较**：新增包私有类 `CelAstIsomorphism`，入口 `isomorphic` 在内存中直接递归比较两棵语法树与对应节点的引用表，不看节点编号、同运算符逻辑链按操作数序列比较并核对链内全部调用节点引用一致、拒绝悬空未比对引用与无法比较的节点/常量，并保留节点到引用表的精确绑定。
- **同构判定**：`CelConditionRuntime.compileNormalized` 改为调用 `CelAstIsomorphism.isomorphic`。
- **对外表现**：带同运算符冗余分组的条件保存后落库为平铺文本，哈希与直接写平铺形式相同；`check-expression` 返回 `valid=true` 与平铺后的规范化文本。
- **回归锁**：`CelAstIsomorphismTest`（节点编号忽略、同运算符链等价与运算符/操作数序敏感、不同运算符与非二元/带接收者逻辑调用不摊平、CALL/SELECT/LIST/MAP/STRUCT/COMPREHENSION 逐字段敏感、常量种类与双精度符号位敏感、NOT_SET 与 bytes 拒绝、节点绑定引用交换拒绝与悬空引用拒绝）、`CelConditionRuntimeCompileTest`（右侧分组与平铺写法的编译结果逐项相同、三种结合方式的求值结果一致并含「一侧为假、另一侧出错」、双重否定与双重取负仍被拒、映射字面量可编译可求值）、`ConditionAppServiceImplTest`（写入口落库平铺文本、实时校验接口返回平铺文本）。
- **与卡面原验收的差异**：
  - `has()` 在映射键上展开为带存在性测试标志的字段选择节点，不产生循环节点。映射字面量在开放面内（`request.dayOfWeek in {1: true, 2: true}` 可编译），映射分支是真实参与面；循环与结构体字面量在当前开放面内不可达，这两个分支的锁定是 `CelAstIsomorphismTest` 里的防御面。
  - 卡面验收写的是「结构指纹」与「遇到无法比较的形态返回无法比较」；实现是直接递归比较，无法比较的形态直接判为不同构，效果同为按不可规范化拒绝，且不需要文本编码。
  - T-ACCESS-176 批次里的 `InterfaceAdmissionSnapshotProjectionTest.should_mergeInlineCandidatesByExpressionHash_withinRequirementAndCandidateKind` 断言依赖 `Map.of` 的遍历顺序（每次 JVM 启动都可能不同），改为只比较归并结果的集合；归并行为本身不变。
- **文档回写**：[重构方案](../design/iam-architecture-refactoring-design.md#s7-1-cel) §7（落地状态与规范化规则）、[契约总册](../design/access-service-api-contract.md#contract-section-15-1) §15.1、`CHANGELOG.md`（Fixed）、[T-ACCESS-176](T-ACCESS-176.md) 遗留条目、[待解决问题清单](../pending-problems.md)（Q-103 收敛进索引）、看板与计划卡。技能与规则里没有描述同构判定的条文，未改。

回归证据（2026-12-10 至 2026-12-12，基线 `3c4350ade` 加未提交工作区）：

- **红跑**：先落用例、后落实现。旧实现下 `CelConditionRuntimeCompileTest` 为 `Tests run: 20, Errors: 2`（`sameOperatorGroupingIsSameExpressionAsFlatChain`、`sameOperatorGroupingEvaluatesAsWritten`，报「规范化后的表达式与原表达式不一致」；`isomorphismGuardStillRejectsStructuralDrift` 通过），`ConditionAppServiceImplTest` 为 `Tests run: 33, Failures: 1, Errors: 1`（`shouldPersistFlatChain_whenSameOperatorGroupedOnTheRight`、`shouldAcceptSameOperatorRightGrouping_andReturnFlatText`）。落实现后两类分别为 20 项与 33 项全绿。
- **形态探针**（一次性探针，直接调 `CelConditionRuntime.compile`，56 种写法）：改动前 51 种通过、4 种被 `NOT_NORMALIZABLE` 拒绝，另有 1 种是探针自身的笔误、按无效表达式拒绝；改动后 54 种通过（最终实现上复跑，输出逐行相同），通过者的规范化文本逐条不变且再次编译幂等，被拒的只剩双重否定 `!(!(request.hour >= 9)) && request.dayOfWeek in [1, 2]`。
- **回归**：本卡最初的实现（文本编码的结构指纹）上，`mvn clean install -DskipTests` 后 `mvn test -T 1C -Dtest.useLocalInfra=true`（收口形态：含 e2e 与 heavy，不带跳过开关）BUILD SUCCESS：3453 项 0 失败 0 错误 0 跳过（耗时 12 分 57 秒）——access-service 2718、common 143、gateway 202、example-service 176、e2e 42、perm-sdk 167（perm-common 118、registration starter 19、client starter 30）、sdk-host-probe 5；heavy 组与四条跨服务 E2E 全部执行，运行前后工作区内容未变。改为直接递归比较后的最终工作区另跑过一次（2026-12-11 00:20 至 00:25）：2705 项 0 失败 0 错误 0 跳过——access-service 2100、common 143、gateway 202、example-service 91、e2e 12（`ExampleProtectedApiE2EIT`）、perm-sdk 152（perm-common 103、registration starter 19、client starter 30）、sdk-host-probe 5。heavy 组（`InterfaceAdmissionHeavyPgIT`、`ResourcePublicationHeavyPgIT`）、`DualInstanceContainerTest` 与其余三条跨服务 E2E（`BasicRoleGrantVerticalSliceE2EIT`、`ExampleBusinessFinalCheckE2EIT`、`E2eProcessSupportTest`）没有在这次执行。最终代码随 [T-ACCESS-178](T-ACCESS-178.md) 的阶段二终验收在 2026-12-12 跑完整全量：`mvn test -T 1C -De2e.forkCount=1`（含 e2e 与 heavy，不带跳过开关）3447 项 0 失败 0 错误 0 跳过，上述 heavy 组、`DualInstanceContainerTest` 与跨服务 E2E 均实跑。计数取自 surefire XML 的 `testcase` 条目。
- **未实测项**：没有在条件页与授权弹窗的真实页面上手写 `A && (B && C)` 做浏览器验证，依据是服务层单测（真实领域服务加真实运行时）与前端高级模式原样提交表达式、前端未改；跨服务 E2E 没有扩展同运算符分组形态，网关求值的是落库后的规范化文本（平铺形式），与改动前相同。
