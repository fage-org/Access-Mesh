---
doc_type: task
id: T-ACCESS-156
title: example 最小接入与完整样例分工核查
status: done
plan: docs/archive/2026-12-04/architecture-boundary-remediation-plan.md
domain: cross-service
design_refs:
  - docs/design/services/example-service.md
  - docs/design/example-permission-demo.md
  - docs/design/example-service-api-contract.md
  - docs/design/architecture.md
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

来源：原报告（外评快照按定规不入库） §二 example、§五 e2e、§七样例外壳；覆盖定位见[范围映射](evidence/architecture-boundary-remediation/scope-map.md)。基线为 `44e5b03e2`，原报告的推测与测试声明不自动作为本任务已完成证据。

内存 report 探针与持久化演示分别有首次接入及完整行为证据，文档已有入口说明；内存任务不承诺持久恢复或长期清理。

## 范围

走查 first-access 与 permission-demo 的真实使用旅程、重复外壳和独有验收，校核内存 Map 任务与真实 SQL 行列权限的教学定位。

## 当前口径

核查完成（2026-11-24）。当前口径：

1. 内存报表路由族（`/api/example/report/**`）按过渡处理：当前全部保留并继续运行，独有证据迁出后删除。迁出范围只含该路由族，hello 不在其中；已有接替证据的范围、尚未等价承接的证据与迁出完成条件见[服务设计](../../../../docs/design/services/example-service.md#report-probe-transition)。
2. 批量判定 `batch-check`、列表范围 `query-resources`、带父资源与父操作的 `check` 在生产源码中只被该路由族调用，由持久化演示新增行为承接；SDK 方法保留，具体接口由迁出方案的定稿卡确定。
3. 迁出由独立计划 [example 内存报表路由族证据迁出](../example-report-probe-migration-plan.md)跟踪，方案定稿卡为 [T-ACCESS-161](T-ACCESS-161.md)。只建卡未启动，启动须经用户确认；本计划不等待迁出完成。
4. 不合并两个入口：重复外壳由迁出消除。过渡期内 hello 授权闭环、首次接入示例与持久化演示三档入口保持现状。

权威回写位置：[docs/design/services/example-service.md](../../../../docs/design/services/example-service.md)（过渡定位一节、持久化权限演示进度段、业务最终检查段与演示场景表）、[docs/design/example-permission-demo.md](../../../../docs/design/example-permission-demo.md)（§5、§10）、[docs/design/example-service-api-contract.md](../../../../docs/design/example-service-api-contract.md)（开篇定位段、§元数据与资源发布）、[docs/design/architecture.md](../../../../docs/design/architecture.md)（§1.1、§4.1、§4.3）、[docs/design/access-service-api-contract.md](../../../../docs/design/access-service-api-contract.md)（§25.7）、[docs/ops/example-database.md](../../../../docs/ops/example-database.md)（过渡定位指针）。本卡只做只读核查，不修改生产代码与测试；核查中修正的事实性错误见完成记录。

## 验收对照

- [x] 核对原报告所列建议与当前实现/规范/已有任务，明确成立、已覆盖、已知边界或证据不足，不照单全收。
- [x] 形成具体场景与可审阅方案；未确认项保持待定，不能记为接受风险或已经决定不改。
- [x] 用户确认后的长期结论归 design_refs；需要实施时分配未占用实现任务并同步本计划、看板和依赖。
- [x] 核查阶段仅做必要只读/最小验证；不默认写测试、跑全量或启动大范围重构。

## 非目标 / 遗留

`ReportStore` 的类注释仍写「演示服务无数据库」，与 example 已接入独立业务库不符；迁出前是否订正由 T-ACCESS-161 交用户确认。首次接入示例的 `qa-133-*` 接口编码没有功能影响；它的 FULL 提交不带预检，但已有文字警告。两者不构成缺陷，不登记问题。

不自动启动本计划外暂缓事项。新发现缺陷或范围变化须先核实；有现有任务/问题载体则回链，无载体且暂不可执行才按治理登记。需要增加实现卡时从看板计数器取未占用编号，同步计划与 T-ACCESS-159 的依赖；不以本卡核查结论自动授权实施。

## 完成记录

2026-11-24 完成（只读核查；生产代码与测试未改动，改动为文档与一份演示接口清单）。

盘点：入口文档已按三档分工——hello 授权闭环（`docs/quickstart.md`）、首次接入示例（固定内存报表样本，`example-service/examples/first-access.md`）、持久化演示（真实数据与行列权限，`example-service/examples/permission-demo.md`）。两份 FULL 接口清单可共存：演示初始化脚本在提交前按路径与准入要求核对已有路由，并保留其接口编码（`tools/init-example-permission-demo.ps1`）。SDK 调用在 example 内的分布：`BusinessPermChecker` 的 `batchCheck`、`accessibleScope` 与 `Target.childOf` 在生产源码中只被 `ReportController` 调用，单测另有直接调用；持久化演示的数据入口经 `DemoDataPermissions` 使用 `checkAuth` 与 `queryScopes`，元数据入口经 `BusinessPermChecker.check` 使用 `checkAuth`。`batchCheckAuth` 与 `queryResources` 在 example 之外没有客户端调用方，只有 SDK 接口声明与 access-service 服务端的控制器和单测。内存报表路由族承载的证据：`ExampleBusinessFinalCheckE2EIT` 的内存报表各步、`ReportControllerTest`、`ReportControllerValidationTest`，以及首次接入示例的报表允许/拒绝对照。持久化演示侧已有的行为层接替证据以 `DemoDataPgIT`、`MetadataPersistencePgIT`、`ExampleServiceApplicationTest` 与该端到端类的持久化演示各步为准；尚未等价承接的部分见服务设计的过渡定位一节。原迁移安排只存在于归档证据，「迁移完成」没有任务或问题载体；文档对路由族的称呼在「过渡探针」与「已交付参考路由族」之间不一致。

原报告建议判定（§二 example、§五 e2e 的 example 部分、§七 example 外壳）：

- 内存探针与持久化演示并存增加学习成本：部分成立——入口文档已分工，成本在定位表述不一致、同名的 `DemoReport` 类与两套异步作业实现；按当前口径由迁出消除。
- 两者各有独立证据、不能直接删除：成立——删除会同时去掉批量判定、列表范围与带父资源检查在生产源码中的唯一使用方、端到端的内存报表各步、首次接入示例的报表对照，以及扩展指南 §2.4 的子权限示例。
- 应明确两类样例的入口与用途：大部分已有；缺口是路由族的定位与迁出条件没有现行载体，已写入服务设计。
- 内存任务是已声明的探针形态：部分成立——文档已声明不承诺持久化，`ReportStore` 类注释与现况不符，处置见「非目标 / 遗留」。
- 真实数据路径对字段、谓词、参数数量与租户条件有约束：属实，无需处置（`DemoDataSql`：列名只取自服务端字段目录，值全部是绑定参数）。
- example 规划状态残留：已由 T-ACCESS-153 处理，本卡不重复。

核查中发现、原报告未列：`example-service/examples/permission-demo-interfaces.json` 的 `groupName` 自提交 `99c963f51` 起被转码为乱码——已恢复为首次提交 `e29b76e37` 的原值「持久化权限演示与原有探针」。该字段只做非空校验，接口声明同步不落库，也不作为同步结果或接口列表字段展示（`MappingSyncHandlerImpl` 与 `ResourceSyncHandlerImpl` 只遍历 `group.apis()`；前端接口声明表单只回显输入的原始 JSON），所以乱码不影响运行，影响限于阅读该示例文件的人；全仓文本文件按字节级往返扫描，只有这一行。`architecture.md` §4.1 写 example「包含前后端」与现况不符（无独立业务前端）——已订正。契约 §25.7 对 `ReportControllerValidationTest` 的用例计数已过时——按注释去计数化规则改为指向测试类。根 `README.md` 仍写内部定时任务「按计划继续交付」，与已交付事实不符——已订正。

design_writeback：services/example-service.md（新增「内存报表路由族的过渡定位」一节；持久化权限演示进度段、业务最终检查段与演示场景表补过渡指针）、example-permission-demo.md（§5 过渡定位与承接安排，§10 指向当前安排）、example-service-api-contract.md（开篇定位段与 FULL 清单保留范围）、architecture.md（§1.1 与 §4.3 过渡定位，§4.1 前端表述订正）、access-service-api-contract.md（§25.7 计数订正与过渡指针）、ops/example-database.md（过渡定位指针）、根 README.md（example 交付状态订正）。

本地双轨核对：无生产代码与测试改动。代码轨核对演示清单修正——`groupName` 只做非空校验，接口声明同步不落库，也不作为同步结果或接口列表字段展示，修正不影响运行；设计文档写入的代码事实（SDK 调用分布、端到端内存报表各步、演示脚本预检、`DemoDataSql` 的标识符与参数来源）与代码逐项对照，无过度设计可裁剪项。文档轨核对新计划与新卡的 frontmatter、看板与两个计划的状态、计数器、相对链接与显式锚点，轮次词与旧表述残留扫描无命中；`ReportStore` 过时注释与首次接入示例的展示性事项已列入「非目标 / 遗留」。本地核对未发现的缺口由下段外部评审补出。

**codex sol 外评处置（2026-11-24，gpt-6.1-sol + max，read-only，multi_agent 硬关）**：评审对象为基线 `2ed6e48db` 之上的未提交工作树改动；未发现具有明确证据的生产级缺陷，过度设计可裁剪项无，专项核查逐条执行并报告结果。P3 发现均属实并已订正：服务设计与 T-ACCESS-161 把端到端的权限互斥（`PERM_MUTEX`）场景误写为角色互斥；本卡完成记录把乱码的引入提交记错。专项核查的补充经逐条代码核实后并入——迁出缺口清单改为按「已有接替证据」与「尚未等价承接」分列，补入 EXPORT 本身在提交与执行之间撤销、批量整批拒绝无泄漏、他人结果与不存在的成对比较、类型级创建的完整前提、第二租户凭证的完整组合，并把「直连伪造身份头拒绝」改为服务级 HTTP 测试已覆盖；「只被内存报表调用」限定为生产源码；T-ACCESS-161 的引用面补入 `BusinessPermCheckerTest` 对内存导出的直接实例化、扩展指南的路由声明与拒绝形态示例、FULL 清单保留约束与已登记旧映射的处置、两处指向 `ReportController` 的注释，并注明名称相同但无关的引用不属迁出范围；服务设计中同一行的路由计数按去计数化规则清理。存量观察订正一项：根 README 的内部定时任务交付状态；`ReportStore` 过时注释仍由 T-ACCESS-161 跟踪。T-ACCESS-159 无需新增对新计划的依赖。

验证方式：代码、测试、脚本与设计文档逐项只读对照；字节级复核演示清单的分组名，并逐提交比对该文件的分组名。`mvn -q test -pl example-service -am -Dtest=DemoInterfaceManifestTest -Dsurefire.failIfNoSpecifiedTests=false -DskipTestcontainers=true`（2026-11-24）：`DemoInterfaceManifestTest` 1 项 0 失败。持久化演示的 PG 与端到端测试本次未重跑；既有 surefire 报告（2026-11-23）中 `DemoDataPgIT`、`MetadataPersistencePgIT`、`ExampleServiceApplicationTest` 与 `ExampleBusinessFinalCheckE2EIT` 均为 0 失败 0 错误。
