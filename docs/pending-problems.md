---
doc_type: problems
title: 待解决问题清单
counter: Q-109           # 已分配最大问题号；分配后冻结，不复用不重排
last_updated: 2026-12-15
---

# 待解决问题清单（pending problems）

**定位**：登记**已确认存在、但暂不足以立任务/计划**的问题——方案未定、范围未明，或用户明示暂不解决。本文件是 design/plan/task 三层（`design-plan-task-lifecycle` skill）的**前置队列**：问题在此排队，一旦可执行（方案清晰/用户拍板启动）即转任务/计划并回填关联；不在本文件长滞。

**边界**：决定（含“不解决”拍板）当轮归所属权威规范或任务，本文件只更新问题状态与引用；不复制规则、例外正文或转出后的实施细节。统一协议见 [文档治理](design/project-rules.md#decision-governance)，主题定位见[定案入口](design/decision-registry.md)。

## 未收敛问题

**阅读约定**：按根因或可共同处理的范围合并，子项各自保留证据、影响与既有边界。旧编号的去向见文末索引；编号合并不代表缺陷修复。原始登记细节见 [合并前快照](archive/2026-09-30/pending-problems-before-consolidation.md)，外部报告核实见 [核实记录](archive/2026-09-30/logic-review-verification.md)。2026-09-30 合并本身没有重新运行业务复现；后续验证与修复以各条目的关联任务及证据为准。

<a id="q-060"></a>
## Q-060 权限排障能力新形态重做待重启

- **状态**：open（暂缓；2026-12-05 T-ACCESS-164 已移除租户旧审计，重做范围含新一代租户审计，归重构阶段五）
- **登记**：2026-10-05
- **来源**：使用者视角评审立项拍板（D16=B 只做 G2/G3 小改，重做待重启；G4/G5 首次归属重做面）
- **关联**：[T-PERM-107](archive/2026-10-06/tasks/T-PERM-107.md)（已承接的解释字段小修）；既有安排载体=[T-PERM-059](archive/2026-09-12/tasks/T-PERM-059.md)（done，「新设计方向另立任务」定案）与 [T-FE-043](archive/2026-09-12/tasks/T-FE-043.md)（cancelled，重做考虑事项随卡归档）；同事项旧登记 [Q-005](#q-005)（已收敛）；[计划](archive/2026-10-06/usage-review-remediation-plan.md)

**现象与证据**：2026-09-10 旧 permission-query 页面与 7 个诊断端点整体删除，重做安排既有载体在归档卡（T-PERM-059 定案③「另立任务」+T-FE-043 重做基线）——2026-10-05 D16=B 拍板维持延后并**新增 G4（实例粒度）/G5（授权时间线）归属重做面**，故立本条作活跃指针（延续 Q-005 收敛时「重做启动时从看板计数器取号」的裁定，编号即取号入口）。现存排障手段=auth/check（服务凭证专用面，管理员无开箱通道）+用户详情角色列表+自行拼四层接口心算条件与互斥；effective-permission-codes 粒度只到类型:操作；授权溯源无时间线读端点。2026-12-05 T-ACCESS-164 移除租户旧审计（操作日志/权限变更日志/登录日志三表与查询端点），失败尝试与冲突证据改为本地 WARN 日志，`tenant-lifecycle.md` 的管理员成员变更审计要求（C1）随之挂起；重做范围见[重构方案 §11.1](design/iam-architecture-refactoring-design.md#s11-1-audit-boundary)与[分阶段计划](plans/iam-architecture-refactoring-plan.md)阶段五。

**影响与边界**：排障是 IAM 核心日常旅程，当前靠领域专家人肉拼图。重启约束：Q-045 定案（外部查询不开放 TRACE、生产固定关闭）；新诊断入口须先定义身份来源与诊断授权；新端点=bootstrap 固定图加行（存量库 fail-fast）。

**设想方向（未定案）**：单用户单资源「说人话」诊断入口+实例粒度+授权时间线；真实排障痛点积累后立项。

**处理入口**：暂缓与重启边界见[管理诊断交付状态](design/engine/implementation.md#permission-diagnostics-status)。

<a id="q-062"></a>
## Q-062 剩余接口契约补册（等接口完全稳定）

- **状态**：open（继续暂缓，2026-10-17 确认）
- **登记**：2026-10-05
- **来源**：使用者视角评审立项拍板（D9=暂不补写，等接口完全稳定再做）
- **关联**：[T-API-013](archive/2026-10-06/tasks/T-API-013.md)（已承接的导航件：册首指针/跨册锚链/错误码索引）；[计划](archive/2026-10-06/usage-review-remediation-plan.md)

**现象与证据**：登记时涉及 auth 登录族、dict、notice、job、login-log 与零散入口的形状文档缺口；login-log、审计导出与部署任务（审计保留清理）的契约已随 T-ACCESS-164 整体移除，不再计入补册面；dict、notice、job 三族与文件契约（§17.1）已随 T-ACCESS-165 整体移除，补册面收窄为 auth 登录族与零散入口。其余未成册入口仍主要通过总册导航查阅 Controller/DTO 源码，不能把已补齐部分继续计作缺失。

**影响与边界**：剩余未成册接口的第三方接入与脚本消费方仍需读源码；已交付页面及局部契约不计作缺失。补册重访条件=接口完全稳定（避免文档腐化，原取舍理由维持）。

**设想方向（未定案）**：为剩余未成册端点补最小形状表（字段+错误码），保留并引用已有登录等契约，不重复补写已交付内容。

**处理入口**：继续暂缓的启动条件见[契约总册使用者导航](design/access-service-api-contract.md#contract-navigation)。

<a id="q-068"></a>
## Q-068 独立强制下线与验证码替代通道（继续暂缓）

- **状态**：open
- **登记**：2026-10-06
- **来源**：逐任务三通道评审 P3 处置时发现的任务卡登记缺口——T-ACCESS-082（两条延期项）、T-ACCESS-083（验证码延后）、T-FE-064（C10）各自声称「登记/延后」但本清单此前零对应条目（2026-10-06 逐任务评审补录合并）
- **关联**：[T-ACCESS-082](archive/2026-10-06/tasks/T-ACCESS-082.md)、[T-ACCESS-083](archive/2026-10-06/tasks/T-ACCESS-083.md)、[T-FE-064](archive/2026-10-06/tasks/T-FE-064.md)

**现象与证据**：三项延后能力在任务卡「非目标/遗留」节声明但无登记载体：①**强制下线**——管理员主动终结指定租户用户原生会话的能力（现仅重置密码链路顺带 logout，无独立入口）；②**验证码替代通道**——图形验证码的无障碍/行为式/音频替代（当前唯一形态 4 位纯数字，限制见[登录设计](design/frontend/login.md#captcha-accessibility-status)）；③**跨标签同步与令牌承载**（T-FE-064 C10）——两项独立事项：租户同步已由 T-FE-071 实施；HttpOnly Cookie 与 CSRF 改造已由 T-ACCESS-109 实施并验收。独立平台运营页同类状态问题已随 T-FE-072 收敛（Q-082）。

**影响与边界**：强制下线及验证码替代属于延期能力；跨标签同步已处理租户旧界面与新身份不一致窗口，不能与 HttpOnly 改造混为同一交付。此前预览期需求压力较小，不代表现有边界不存在。另：T-ACCESS-082 卡内「并发窗口已由 085e1d5fa 行锁实施闭合」的后续补丁指针缺失（卡为归档时点快照不回改，本条为指针补录载体）。

**设想方向（未定案）**：按需求优先级逐项立项；②重启时核对[当前登录锁与审计边界](design/access-service-architecture.md#login-audit-transaction-boundary)（Q-067 已修复，不解除验证码替代通道的暂缓）。跨标签同步与 HttpOnly/CSRF 已交付，不再列为待启动事项。

**处理入口**：强制下线继续暂缓，边界见[会话吊销契约](design/access-service-api-contract.md#admin-force-logout-status)；验证码替代通道继续暂缓，已明确[无法读图用户的限制](design/frontend/login.md#captcha-accessibility-status)；跨标签租户会话同步已完成，由 [T-FE-071](archive/2026-10-17/tasks/T-FE-071.md) 承接，范围见[登录设计](design/frontend/login.md#cross-tab-session-status)；平台同步由 [T-FE-072](archive/2026-10-17/tasks/T-FE-072.md) 完成；HttpOnly 改造由 [T-ACCESS-109](archive/2026-10-17/tasks/T-ACCESS-109.md) 完成，当前范围与兼容边界见[认证设计](design/browser-session-authentication.md)。

<a id="q-065"></a>
## Q-065 大型应用服务的职责拆分评估

- **状态**：open
- **登记**：2026-10-06
- **来源**：[T-ACCESS-089](archive/2026-10-06/tasks/T-ACCESS-089.md) 已定范围：本次只评估，实际拆分进入路线图
- **关联**：[工程基线](ops/engineering-baseline.md)；同类结论的任务：[T-PERM-119](archive/2026-12-04/tasks/T-PERM-119.md)（授权计划预检）、[T-PERM-120](archive/2026-12-04/tasks/T-PERM-120.md)（资源归属与引用的领域服务）、[T-ACCESS-171](tasks/T-ACCESS-171.md)（授权计划 `prepare` 拆为编排方法）、[T-ACCESS-175](tasks/T-ACCESS-175.md)（授权计划 `prepare` 正式拆为四个内部组件类）

**现象与证据**：资源管理、授权计划、用户管理和 OAuth2 服务聚合多个相关入口和校验步骤，改动定位与测试准备成本较高。职责盘点见[工程基线](ops/engineering-baseline.md)，不以文件行数直接推导拆分必要性。资源归属与引用的领域服务、授权计划的预检方法按同一口径评估（T-PERM-119、T-PERM-120）。授权计划服务的预检管线已随 T-ACCESS-175 拆为四个内部组件类，不再是待评估对象。

**影响与边界**：现有功能有回归覆盖；尚无证据表明仅按行数拆分能改善事务边界或复用。不能为缩短文件把同一事务拆成分散编排。

**设想方向（未定案）**：后续真实功能改动时识别独立职责与复用单元，再决定是否抽取 DomainService；本计划不做大型重构。

<a id="q-090"></a>
## Q-090 SDK 客户端未覆盖全部凭证通道端点

- **状态**：converted（2026-12-12 随重构计划阶段三拆卡转入 `T-ACCESS-185`：抽离 `perm-client-core` 时同步补齐 `service-config/sync-v2` 与主体/角色/成员同步接口）
- **登记**：2026-11-23
- **来源**：[T-PERM-116](archive/2026-12-04/tasks/T-PERM-116.md) 核查盘点（原报告未列）；处理方式为登记待定，不并入其转出的实现卡 [T-PERM-122](archive/2026-12-04/tasks/T-PERM-122.md)
- **关联**：[T-ACCESS-185](tasks/T-ACCESS-185.md)；[重构分阶段计划](plans/iam-architecture-refactoring-plan.md)（阶段三）；[服务认证 §3.6](design/service-authentication.md#sdk-client-scope)、[扩展指南 §2.3](design/extension-guide.md#23-sdk-接线)

**现象与证据**：服务凭证白名单（`common` 的 `M2mCredentialEndpoints`）中，SDK 客户端只覆盖运行时查询、接口准入、资源同步与依赖清单发布；`/api/access/service-config/sync-v2`、`abstract-user/sync`、`abstract-user/full-sync`、`abstract-role/sync`、`abstract-role/full-sync`、`user-role/sync`、`user-role/full-sync` 没有 SDK 方法。Java 接入方调用这些端点只能自行发送 HTTP 并自造请求体；仓库 e2e 用例（`ExampleProtectedApiE2EIT`）即直接发 HTTP。

**影响与边界**：扩展指南接入主线第②步「声明接口」（service-config/sync-v2）与场景三的主体、角色同步没有 SDK 方法可调。指南已写明可按契约直接发送凭证头，当前没有接入方因此受阻的记录，不构成缺陷。SDK 定位见服务认证 §3.6；补方法属于新增能力，须逐端点核对请求体与服务端 DTO 并同步契约固化测试。

**设想方向（未定案）**：出现真实的 Java 接入需求时，按端点族评估补入 `PermissionFeignClient`，或维持按契约直接发送凭证头；届时从看板计数器取号立卡。

<a id="q-091"></a>
## Q-091 授权页设计对契约总册的章节引用仍是合并前旧编号

- **状态**：open
- **登记**：2026-12-03
- **来源**：T-PERM-119 核查转出至 T-FE-084；T-FE-084 于 2026-12-03 取消后无任务载体
- **关联**：—

**现象与证据**：`docs/design/frontend/permission-grant.md` 按两册合并前的编号引用契约总册：L16 写 `§5.5`（`role-resource-permission/*`）、`§6.4`（list 接口）、`§6.5`（子权限语义）、`§6.5.1`（`apply-grant-plan`）；L369、L426 同样以 `§6.5.1` 指代统一写入口。现册里 `§6.1` 是授权端点（`/auth/oauth2/*`，L367）、`§6.4` 是租户登录端点族（L479）、`§6.5` 是网页 HttpOnly 会话（L506），授权关系在 `§11`（L1462）。

**影响与边界**：按设计文档里的编号去契约总册会查到不相干的章节。与 20008 相关的表述已由 T-PERM-125 处理，不在本条范围。

**设想方向（未定案）**：按契约总册附录 C 的合并源对照（L3957）逐条换成现册编号；纯文档订正，可直接修正，也可在重订计划时并入相应任务。








<a id="q-092"></a>
## Q-092 Redis 不可用时网关在会话校验阶段返回 500/99999

- **状态**：open
- **登记**：2026-12-06
- **来源**：T-ACCESS-167 评审核实为存量行为；该卡只在运维文档写明现状，未改代码
- **关联**：[T-ACCESS-167](tasks/T-ACCESS-167.md)

**现象与证据**：网关 `AuthTokenFilter`（order -70）先于 `TenantGateFilter`（-65）执行会话校验，只捕获 `NotLoginException`；Redis 整体不可用时 Sa-Token 读写会话抛出的连接异常直接上抛，落入 `GlobalExceptionHandler` 的兜底分支，返回 500/`99999`「网关内部异常」。`TenantGateFilter` 的 503/`11113` 只覆盖「会话读取成功、门禁记录读取或回源失败」的情形。拒绝语义成立（不放行），差异只在状态码与提示。

**影响与边界**：Redis 故障期间用户与运维看到的是 500 而不是 503，按「503 表示门禁未就绪」排查会误判。属网关存量行为，与门禁协议改造无关；当前运维口径见[租户运营](ops/tenant-operations.md)。

**设想方向（未定案）**：在网关为会话存储不可用单独定义映射（503 加固定业务码），与门禁未就绪区分；或维持现状、只靠文档说明。是否统一须单独决策。

<a id="q-097"></a>
## Q-097 资源类型删除后引用其操作的 PERM_MUTEX 规则未清理

- **状态**：open
- **登记**：2026-12-08
- **来源**：T-ACCESS-172 评审核实为存量行为；该卡只给单操作删除入口补了 PERM_MUTEX 引用守卫，未改类型删除路径
- **关联**：—

**现象与证据**：类型删除路径 `TypeDefinitionAppServiceImpl.deleteTypesByIds` 内对被删资源类型的操作处理段只做接口映射守卫（`apiMappingDomainService.assertOperationsUnreferenced`），随后软删操作并物理删除蕴含边，既不检查也不清理 `permission_conflict_rule` 中 `first_operation_permission_id` / `second_operation_permission_id` 指向这些操作的 PERM_MUTEX 行。对照面：单操作删除入口 `OperationAppServiceImpl.deleteOperations` 对授权行、接口映射、蕴含边、PERM_MUTEX 规则、依赖声明与编译边任一引用即整批拒绝，PERM_MUTEX 方向由 `OperationPermissionFreshnessPgIT.deleteShouldBeRejectedWhileOperationIsAnEndpointOfPermMutexRule` 锁定。

**影响与边界**：删除类型后规则表留下两端操作均已删除的互斥规则。操作 ID 不复用，类型删除前置校验要求类型下没有有效资源行，这些规则不参与任何判定；是否出现在不带类型过滤的规则列表里未核。属存量行为，与 T-ACCESS-175 的范围（规则写入口实时失效、按类型与操作 ID 精确匹配）不重叠。

**设想方向（未定案）**：类型删除时对引用其操作的 PERM_MUTEX 规则二选一——同事务软删，或作为不可删除条件拒绝；可并入 T-ACCESS-175，是否处理须单独决策。

<a id="q-098"></a>
## Q-098 auth/query-resources 按被覆盖的操作查询时条目消失

- **状态**：open
- **登记**：2026-12-08
- **来源**：T-ACCESS-172 评审核实为存量行为（基线提交 `282da414a` 的同名方法同形）；该卡只把匹配判定切到操作 ID + 蕴含闭包
- **关联**：—

**现象与证据**：`PermissionQueryAppServiceImpl.queryResources` 先按覆盖关系匹配授权行（`opMatch`：授权操作覆盖请求操作即命中），再组装条目的 `operations`——只取授权行直接授予的操作码（`grantedOperationCode`，注释写明不展开覆盖），并再按请求操作码过滤一遍；过滤后为空且请求带了操作码时整条丢弃。推导示例（按代码推导，未做运行时复现）：主体在资源 R 上只有 `UPDATE` 授权，类型上有 `UPDATE → VIEW` 蕴含边。`auth/check`（R，VIEW）为允许；`auth/query-resources`（`operationCodes=[VIEW]`）的结果里没有 R；不传 `operationCodes` 时 R 出现且 `operations=["UPDATE"]`。

**影响与边界**：清单面与判定面口径不一致——调用方按被覆盖的操作查「能访问哪些资源」会漏掉靠覆盖关系取得该操作的条目。管理面典型用法是按 `MANAGE` 查询且授权行直接授予的就是 `MANAGE`，所以现有调用不暴露。契约总册 §18.5 没有定义 `operationCodes` 过滤与 `operations` 输出对覆盖关系的口径。`auth/query-resources` 的路径已由 T-ACCESS-173 交范围与资源执行器接管（行为原样保留；该卡范围是引擎拆解，不含本语义）。

**设想方向（未定案）**：`operations` 改为输出「请求操作码中被该授权覆盖的那些」，与匹配口径对齐；或维持只列直接操作码、把匹配改成精确相等。两种都不改线格式，差别只在条目是否出现。T-ACCESS-173 接管该路径时未定，仍待单独决策。

<a id="q-100"></a>
## Q-100 授权页生效集合不含子权限

- **状态**：open（暂缓——2026-12-09 用户拍板「先保持现状，记录问题，后面再决策」）
- **登记**：2026-12-09
- **来源**：T-ACCESS-174 本地双轨评审（2026-12-09）；契约总册 §11.4.1 生效集合段
- **关联**：—

**现象与证据**：`preview-grant-plan` 生效集合段把 `dependOn` 非空的授权行全部跳过——`AutoGrantInsightDomainService.computeEffective` 对存留行、更新后行、计划新建行三个循环都以 `getDependOn() != null` 为排除条件。运行时判定不是这个口径：`DecisionCore.bind` 只保留主授权行和「父授权在实际通过集合内」的子权限行，父权限已授予时子权限参与判定。示例（按代码推导，未做运行时复现）：角色在「订单 UPDATE」上有一条父权限，下面挂一条子权限「订单明细 DELETE」。鉴权检查「订单明细 DELETE」放行；授权页矩阵切到「订单明细」类型时 DELETE 格为空。契约总册 §11.4.1 把这一段称作「草稿应用后的最终有效操作集合」，同段正文又写「子权限不进生效集」。`GoldenFixturePgIT` 的用例集没有 `dependOn` 场景，`AutoGrantInsightPgIT` 也没有断言子权限行的投影。

**影响与边界**：管理员在「订单明细」类型的矩阵上会判断该角色没有 DELETE，可能重复授予，或在核对时漏看一条真实生效的权限。当前不构成行为回退：改动前前端 `source-chain.ts` 同样只取 `dependOn==null` 的主权限；子权限在父格的「子权限数」和详情抽屉里可见。只影响授权页的生效视图，不影响鉴权结果。

**设想方向（未定案）**：维持排除，把契约措辞改成「主权限生效集合」并在矩阵上说明；或把「父权限已生效」的子权限行纳入投影（需要先判定父授权是否生效，矩阵会多一类格）。两个方向都应给 `GoldenFixturePgIT` 补一条 `dependOn` 用例，锁住选定的口径。

<a id="q-101"></a>
## Q-101 角色权限只读查看面不足

- **状态**：converted（2026-12-09 方案定案：网关 `ROLE:VIEW` 映射对齐已在 `T-ACCESS-174` 落地；其余部分纳入重构计划阶段四，待阶段四启动拆卡回填任务 ID）
- **登记**：2026-12-09
- **来源**：T-ACCESS-174 本地双轨评审（2026-12-09）；[T-ACCESS-174](tasks/T-ACCESS-174.md)「非目标 / 遗留」
- **关联**：[T-ACCESS-174](tasks/T-ACCESS-174.md)（已落地角色授权读/分档端点网关 `ROLE:VIEW` 映射对齐）；[重构分阶段计划](plans/iam-architecture-refactoring-plan.md)（阶段四）；[重构方案 §9.3](design/iam-architecture-refactoring-design.md#s9-3-role-and-self-perm-view)；关联演进：[Q-060](#q-060)（阶段五单用户排障与审计时间线）、[Q-100](#q-100)（同属 `preview-grant-plan` 生效集合段的口径问题）

**现象与证据**：两项表现，共同点是查看者看不到被查看角色的全部权限；另核查发现的网关层准入映射错配（`BootstrapGraphDefinition.java:136-138` 原绑定 `ROLE:MANAGE`）已随 [T-ACCESS-174](tasks/T-ACCESS-174.md) 修正为 `ROLE:VIEW`（存量开发库需按 [部署基线](ops/deployment.md) 重建或手工更新映射）。

① **看得到角色、但看不到某些资源的管理员，授权页上看不到该角色在这些资源上的权限。** 接口侧按被查看角色的全部授权计算，不按操作者的资源可见范围裁剪：`preview-grant-plan` 生效集合（`AutoGrantInsightDomainService.java:704` `computeEffective`，无可见范围过滤）与 `role-resource-permission/list`（`PermissionGrantAppServiceImpl.java:237` `selectPermissionItems`，按角色取行）。页面侧的资源树按操作者自己的可见范围裁剪（`ResourceManageAppServiceImpl.java:486`、`:804`），矩阵只画树里有的行（`GrantMatrixPanel.vue:153`、`:213` 按树行取格）。例：操作者只有实例级 `SERVICE:service-a` 的 VIEW，查看角色「审计员」；审计员另有 `SERVICE:service-b:VIEW`。两个接口都返回 service-b 这一条，页面只有 service-a 一行。平台管理员持有 `*:*:*`，资源树不裁剪，碰不到此项。

② **没有 `ROLE:VIEW` 的用户没有任何页面能查看角色有什么权限。** 授权页路由与入口按钮要求 `ROLE:VIEW`（`frontend/src/router/gate.ts:27`），角色管理页同样以 `ROLE:VIEW` 为读门禁（[契约 §10.3](design/access-service-api-contract.md#contract-section-10-3)）。后端两个接口在无查看权限时口径不同：`list` 返回空列表（`PermissionGrantAppServiceImpl.java:222`），`preview-grant-plan` 空草稿返回 403（同文件 `:180`）。旧权限查询页已删除（见 Q-060），仓库内没有其他角色权限只读页面。页面表现按代码推导，未做浏览器复现。

**影响与边界**：① 审批人按页面判断角色范围会低估——上例中把「审计员」分配给新员工，以为只放开 service-a，实际连带 service-b；接口响应与页面显示不一致。② 用户申请角色前只能问管理员或按角色名称猜。

**处理入口**：定案方案见[重构方案 §9.3](design/iam-architecture-refactoring-design.md#s9-3-role-and-self-perm-view)，实施编排纳入[重构分阶段计划](plans/iam-architecture-refactoring-plan.md)阶段四（授权页树外权限独立只读平铺区 + 按角色 `discoverable` 开关控制的独立基础角色只读目录且隐去 CEL 原文；同期阶段四另设独立任务落地「我的权限」自助查看页）。

<a id="q-102"></a>
## Q-102 内联条件随自动授权派生行逐行复制，角色授权快照与授权列表体积随行数线性增长

- **状态**：open（2026-12-10 用户拍板：登记，上线前测一次；超阈值再做去重改造）
- **登记**：2026-12-10
- **来源**：T-ACCESS-175 外部评审（claude，2026-12-10）；[T-ACCESS-175](tasks/T-ACCESS-175.md)「非目标 / 遗留」
- **关联**：[T-ACCESS-175](tasks/T-ACCESS-175.md)（内联条件收归授权行）；[自动授权设计 §6.4](design/dependency-auto-grant.md#64-diff撤销与条件回收)（派生行复制种子的内联表达式）

**现象与证据**：内联条件是授权行上的表达式文本，自动授权派生时每条派生行各存一份。`AutoGrantFacts.isSeed`（`AutoGrantFacts.java:30`）判定种子时不看条件，带内联条件的 `MANUAL` 实例主授权同样是种子；`AutoGrantMaterializationDomainServiceImpl.toRow`（`:289`）把种子的表达式原文写进每一条派生行。读路径逐行带出：`RolePermEntry.inlineCondition`（`RolePermEntry.java:48`）进 `ROLE_PERM_SNAPSHOT` 缓存（`AccessCacheCatalog.java:81`，L2、TTL 10s，没有载荷大小上限），`role-resource-permission/list` 每个条目带 `inlineCondition`（`PermissionGrantAppServiceImpl.java:345`）。`EngineLimits.maxSnapshotBytes`（默认 245760）只约束准入快照，不约束这两个面。下列体积按代码推导，未实测。

**影响与边界**：表达式短时增量有限。例：种子条件 `cidrMatch(request.ip, ["10.0.0.0/8"])` 规范化后 37 个字符，连同字段名每行约 60 字节；某角色有 1000 条带该条件的派生行时，快照与列表各多出约 60 KB，而公共条件引用每行只带约 20 字节的条件 ID。上限场景是接近 4096 字符上限的表达式配大量派生行（5000 行 × 4 KB ≈ 20 MB），会放大 Redis 往返、反序列化与列表响应体积。鉴权结果不受影响：同一表达式只编译一次（编译缓存按表达式文本复用）。产品尚未上线，没有实测数据，所以当前不构成缺陷。

**设想方向（未定案）**：上线前在最大的依赖图上实测单角色 `ROLE_PERM_SNAPSHOT` 载荷字节数与 `role-resource-permission/list` 响应体积，定一个阈值。超过阈值时把载荷改成「条目只带 `inlineConditionHash`，表达式按哈希存一份映射」，派生行多的角色受益最大；不超阈值则维持现状。

<a id="q-107"></a>
## Q-107 服务路由映射变更时联动清空该服务全部用户的候选缓存，用户规模上来后有一次集中回源

- **状态**：open（2026-12-13 用户拍板：维持现行联动清理，登记观察，规模上来后再优化）
- **登记**：2026-12-14
- **来源**：T-ACCESS-181 实现完成后的复核（2026-12-13）；[T-ACCESS-181](tasks/T-ACCESS-181.md)「非目标 / 遗留」
- **关联**：[重构方案 §10.1](design/iam-architecture-refactoring-design.md#s10-1-gateway)（两层协同失效）；[Gateway 服务设计](design/services/gateway.md)（候选层跟踪索引与服务级失效）

**现象与证据**：带服务编码的失效广播到达时，网关清掉该服务的路由表缓存，并按跟踪索引清掉该服务下全部在线用户的候选缓存（`InterfaceSnapshotCacheInvalidator`）；每个用户的下一次请求各自回源 `interface-admission-candidates`，而 access-service 每次构建候选都重新读取该服务全部启用映射（`PermissionAdmissionAppServiceImpl.interfaceAdmissionCandidates` → `selectEnabledByServiceCode`）。联动是有意为之：新增路由后，旧候选缓存里没有新路由要求的操作，不驱逐会在缓存有效期内（≤15 秒）误拒。

**影响与边界**：例：某服务有 500 条启用路由映射、网关节点缓存着 3000 个在线用户的候选，管理员新增一条复用既有操作的路由——一次广播驱逐 3000 条候选，随后各自回源，每次构建再读一遍 500 条映射。这是按代码推导的量级，没有实测。产品未上线，当前在线用户是个位数、单服务路由在百条量级，集中回源感觉不到；鉴权结论不受影响。

**设想方向（未定案）**：上线后在最大的真实服务上压测「一次映射变更后的回源峰值与 access-service 负载」，超过阈值再改——候选快照记录它覆盖的要求集合，路由匹配到的要求已在其中时不回源，只有引入新操作的路由变更才让访问新路由的用户按需回源。

<a id="q-108"></a>
## Q-108 标准 OAuth2 的同意被记住之后没有撤回同意的入口

- **状态**：converted（2026-12-15 并入 T-ACCESS-184，待其 done 后收敛）
- **登记**：2026-12-15
- **来源**：T-ACCESS-183 实现中的取舍；[T-ACCESS-183](tasks/T-ACCESS-183.md)「非目标 / 遗留」
- **关联**：[契约总册 §6.1.6](design/access-service-api-contract.md#contract-section-6-1-6)（同意）；[T-ACCESS-184](tasks/T-ACCESS-184.md)（同意页迁移，验收含撤回入口）

**现象与证据**：协议面的同意按「客户端 + 用户」记住（`oauth2_authorization_consent`），之后的授权请求不超出已同意范围时直接签发授权码，不再询问。用户改变主意时没有任何入口删除这条同意记录：撤销端点只作废令牌、不碰同意记录——把某个客户端的令牌全部撤掉之后再发起授权，仍然不询问。

**影响与边界**：例：用户第一次给某报表应用同意了 `profile email`，之后只想让它读 `openid`，但该应用再发起 `openid profile email` 的授权请求时照旧直接放行。用户能做的只有请管理员停用整个客户端（影响该客户端的全部用户）。产品未上线，协议面经 Gateway 的路由要到 T-ACCESS-184 才打通，现在没有用户能触发。数据上撤回同意就是删除 `oauth2_authorization_consent` 里（注册客户端、用户）对应的那一行。

**转出**：并入 [T-ACCESS-184](tasks/T-ACCESS-184.md) 的同意页范围，入口形态与语义见该卡「当前口径」「撤回同意」。

<a id="q-109"></a>
## Q-109 标准 OAuth2 授权记录的过期清理不分批

- **状态**：open（暂缓：2026-12-15 定案本次不改，出现大量堆积时再处理）
- **登记**：2026-12-15
- **来源**：T-ACCESS-183 实现中的取舍；[T-ACCESS-183](tasks/T-ACCESS-183.md)「非目标 / 遗留」
- **关联**：[部署基线](ops/deployment.md#oauth2-protocol-endpoints)（授权记录清理）

**现象与证据**：`OAuth2AuthorizationCleanup` 每小时用一条 `DELETE` 删除创建满一小时且凭据全部过期的 `oauth2_authorization` 行，不分批；`created_at` 上没有索引，而绝大多数行都满足「创建满一小时」，加索引也筛不掉多少。

**影响与边界**：例：表里有几万行时清理耗时几十毫秒，没有影响。某个已登录用户用脚本不停发授权请求且不提交同意时，每次请求落一行，一小时可堆几十万行，到点清理成为一个大事务（秒级负载与日志突增）。产品未上线，协议面经 Gateway 的路由要到 T-ACCESS-184 才打通。

**设想方向（未定案）**：按主键分批删除（每批若干行，循环到删不到为止），单个事务的大小有上限。

> closed（合并）只关闭旧登记编号，实际问题由关联 open 条目继续承载；修复、重复与合并分别注明，不回收编号。合并依据为 2026-09-30 本次“重复或类似问题精练合并”要求，原证据见 [合并前快照](archive/2026-09-30/pending-problems-before-consolidation.md)。

| Q-ID | 标题 | 收敛形态 | 关联 | 收敛日期 |
|---|---|---|---|---|
| <a id="q-104"></a>Q-104 | 网关另三处按路径放行的匹配未消费规范化路径 | 已修复（2026-12-13 随 T-ACCESS-181 收敛）：浏览器会话入口分类、M2M 凭证通道端点匹配与强制改密期放行都改读共享 `normalizedPath`，与白名单、签名的规范化口径一致 | [T-ACCESS-181](tasks/T-ACCESS-181.md) | 2026-12-13 |
| <a id="q-105"></a>Q-105 | access-service 匿名公开路径判定按原始请求 URI，与网关白名单的规范化口径未统一 | 已修复（2026-12-13 随 T-ACCESS-181 收敛）：`isPublicPath` 改对共享 `normalizedPath` 的结果匹配，公开端点的编码变体不再出现「网关放行、下游 401」 | [T-ACCESS-181](tasks/T-ACCESS-181.md) | 2026-12-13 |
| <a id="q-106"></a>Q-106 | Sa-Token 1.46 防火墙按框架默认生效：网关入口对路径变体的拒绝是 HTTP 200 文本并回显原始路径 | closed（2026-12-13 用户定案接受为边界，不另行配置）：防火墙默认开启，先行拒绝含 `..`、`;`、`//` 与编码分隔符的路径（HTTP 200 + 文本「非法请求」，不转发下游），网关的路径规范化过滤器（HTTP 400）是其后第二层；口径见 [Gateway 服务设计](design/services/gateway.md#gateway-identity-credential)，[T-ACCESS-180](tasks/T-ACCESS-180.md) 验收 ② 按此改写 | [T-ACCESS-180](tasks/T-ACCESS-180.md) | 2026-12-13 |
| <a id="q-103"></a>Q-103 | CEL 条件规范化同构校验拒绝「同运算符右侧分组」的合法表达式 | 已修复（2026-12-10 随 T-ACCESS-179 收敛）：同构校验改为直接递归比较语法树与节点引用表（不看节点编号），同运算符的 `&&`、`||` 链按操作数序列比较，`a && (b && c)` 与 `a && b && c` 是同一个条件；其余结构差异（如双重否定）照旧拒绝 | [T-ACCESS-179](tasks/T-ACCESS-179.md) | 2026-12-10 |
| <a id="q-099"></a>Q-099 | 引擎重写后遗留的零调用领域方法（判定角色集入口、批量有效角色、关联后代闭包） | 已清理（2026-12-09 随 T-ACCESS-173 收敛）：删除 `PermissionConflictDomainService.resolveJudgementRoleIds`/`filterRoleMutex`（含去重日志包装）、`SubjectDomainService.batchResolveEffectiveRoles` 与 `ResourceAssociationDomainService.relatedDescendantClosures`（含 `ResourceEntityMapper.selectRelatedAncestorClosures` 的 `descendants` 分支），锚定用例迁移到 `computeRoleMutex` / `resolveEffectiveRoles` / `batchResolveTypeValuesCached` | [T-ACCESS-173](tasks/T-ACCESS-173.md) | 2026-12-09 |
| <a id="q-095"></a>Q-095 | 同步通道删除外部主体后，USER 投影行、角色绑定与目标侧授权行不随之清理（含外部角色同步同款缺口） | 已修复（2026-12-08 随 T-ACCESS-171 收敛）：外部主体与外部角色的单条 `DELETE` 与全量缺失差异校准经统一投影清理，与管理入口删除同一清理结果；只有真正删除时才取 RESOURCE_ENTITY 锁 | [T-ACCESS-171](tasks/T-ACCESS-171.md) | 2026-12-08 |
| <a id="q-094"></a>Q-094 | 默认组织树多关联收窄改根后，被移出范围留有指向默认树的关系行 | 已修复（2026-12-07 随 T-ACCESS-170 实施，拒绝并返回 11019）：默认配置改根在归属损失判定之后同受成员归属快照守卫约束，被移出范围上存在任一成员关系则拒绝 | [T-ACCESS-170](tasks/T-ACCESS-170.md) | 2026-12-07 |
| <a id="q-093"></a>Q-093 | 非默认组织树改根后 sys_user_org.tree_config_id 快照失配 | 已修复（2026-12-07 随 T-ACCESS-170 实施，拒绝并返回 11019）：非默认树改根后被移出范围上存在成员关系则拒绝，同类的「删除树下有成员的非默认树配置」一并拦截；默认树的同类场景见 [Q-094](#q-094) | [T-ACCESS-170](tasks/T-ACCESS-170.md) | 2026-12-07 |
| <a id="q-083"></a>Q-083 | 旧实体回写覆盖凭据、状态及删除 | 已修复：行锁/主体事务锁与请求触达列更新 | [T-ACCESS-123](archive/2026-10-18/tasks/T-ACCESS-123.md) | 2026-10-18 |
| <a id="q-084"></a>Q-084 | 类型锁后旧缓存 | 已修复：Mapper新鲜读取与类型/操作/同步写入数据库身份 | [T-ACCESS-124](archive/2026-10-18/tasks/T-ACCESS-124.md)、[T-ACCESS-129](archive/2026-10-18/tasks/T-ACCESS-129.md) | 2026-10-18 |
| <a id="q-085"></a>Q-085 | 岗位成员使用锁前parent | 已修复：SYS_ORG锁内结构读取与投影写入 | [T-ACCESS-125](archive/2026-10-18/tasks/T-ACCESS-125.md) | 2026-10-18 |
| <a id="q-086"></a>Q-086 | 主体删除与成员绑定孤儿 | 已修复：共享主体生命周期事务锁 | [T-ACCESS-126](archive/2026-10-18/tasks/T-ACCESS-126.md) | 2026-10-18 |
| <a id="q-087"></a>Q-087 | 主体FULL使用旧预载 | 已修复：预载与版本应用纳入共同锁，保留CAS | [T-ACCESS-126](archive/2026-10-18/tasks/T-ACCESS-126.md) | 2026-10-18 |
| <a id="q-088"></a>Q-088 | 字典父子生命周期 | 已修复：父行锁覆盖删除/创建/改绑，并补创建默认值；字典能力其后已随 T-ACCESS-165 移除 | [T-ACCESS-127](archive/2026-10-18/tasks/T-ACCESS-127.md) | 2026-10-18 |
| <a id="q-089"></a>Q-089 | Gateway清理代际回退 | 已修复：删除代际同步提升epoch，拒绝旧token复活 | [T-ACCESS-128](archive/2026-10-18/tasks/T-ACCESS-128.md) | 2026-10-18 |
| <a id="q-056"></a>Q-056 | API 路由复合键碰撞前提 | closed：正常声明入口的资源编码不允许分隔符，嵌套校验已验证；理论工具碰撞不等于可达缺陷，保留离线脏数据边界 | [T-ACCESS-119](archive/2026-10-18/tasks/T-ACCESS-119.md) | 2026-10-18 |
| <a id="q-070"></a>Q-070 | 记住我死分支 | 已裁剪：删除未使用状态与动作，保留路由会话标记 | [T-ACCESS-119](archive/2026-10-18/tasks/T-ACCESS-119.md) | 2026-10-18 |
| <a id="q-072"></a>Q-072 | iframe 模板 hash 刷新 | 已修复：查询参数正确设置并保留 hash，不启用模板入口 | [T-ACCESS-119](archive/2026-10-18/tasks/T-ACCESS-119.md) | 2026-10-18 |
| <a id="q-079"></a>Q-079 | 非法参数异常日志原始消息 | 已修复技术兜底消息输出；保留请求关联与异常类型，不将合成输入探针等同真实认证凭据泄露 | [T-ACCESS-119](archive/2026-10-18/tasks/T-ACCESS-119.md) | 2026-10-18 |
| <a id="q-081"></a>Q-081 | 重置密码重叠请求与交付窗口 | 已收敛：Redis 非等待锁拒绝事务期间重叠重置；提交后的交付窗口按用户确认边界保留 | [T-ACCESS-119](archive/2026-10-18/tasks/T-ACCESS-119.md)、[中断清理补强 T-ACCESS-120](archive/2026-10-18/tasks/T-ACCESS-120.md) | 2026-10-18 |
| <a id="q-071"></a>Q-071 | 顶栏虚构消息与红点 | 已收敛：三种布局移除演示入口，删除无消费者模板代码并完成页面验证 | [T-FE-077](archive/2026-10-18/tasks/T-FE-077.md) | 2026-10-18 |
| <a id="q-078"></a>Q-078 | 标准文件能力不可达 | 已收敛：标准租户路由、可转授文件权限与最小页面交付，Gateway、分类委派、隔离和持久卷验收通过；旧库按备份重建边界处理 | [计划与验收](archive/2026-10-18/standard-capability-completion-plan.md) | 2026-10-18 |
| <a id="q-067"></a>Q-067 | 登录事务内同步独立审计的连接池双重占用 | 已收敛：登录事务结束后同步独立写审计，保留密码重置行锁、失败日志与异常隔离；生产池配置未变（T-ACCESS-164 起登录日志表移除，失败留痕为本地 WARN 日志，不再占数据库连接） | [T-ACCESS-117](archive/2026-10-18/tasks/T-ACCESS-117.md) | 2026-10-18 |
| <a id="q-069"></a>Q-069 | OAuth2 client_id 跨租户命名冲突与注册面存在性泄露 | 已收敛：租户内唯一索引及按凭据租户解析已交付，注册面不再泄露他租户占用；完成于 2026-10-08，本次补齐索引与归档 | [T-ACCESS-097](archive/2026-10-18/tasks/T-ACCESS-097.md) | 2026-10-18 |
| <a id="q-076"></a>Q-076 | 服务凭证验密成本 | 已收敛：SHA-256 替换逐请求 BCrypt，保留实时状态检查；旧凭证重新签发，无兼容。部署吞吐不作本任务承诺 | [T-ACCESS-114](archive/2026-10-18/tasks/T-ACCESS-114.md) | 2026-10-18 |
| <a id="q-073"></a>Q-073 | 已完成导出产物领取 | 已收敛：成功产物归原提交者领取，保留接口准入与租户/用户归属检查 | [T-ACCESS-112](archive/2026-10-17/tasks/T-ACCESS-112.md) | 2026-10-17 |
| <a id="q-074"></a>Q-074 | 服务删除与旧凭证复活 | 已收敛：新版删除同事务回收凭证；旧版本遗留由维护人员在同码重建前人工清理 | [T-ACCESS-111](archive/2026-10-17/tasks/T-ACCESS-111.md) | 2026-10-17 |
| <a id="q-075"></a>Q-075 | 内置服务停用删除自锁 | 已修复：租户管理入口禁止停用或删除内置登记 | [T-ACCESS-110](archive/2026-10-17/tasks/T-ACCESS-110.md) | 2026-10-17 |
| <a id="q-077"></a>Q-077 | 功能角色多关系撤回 | 已修复：保留多关系，列表与撤回按完整关系定位 | [T-FE-073](archive/2026-10-17/tasks/T-FE-073.md) | 2026-10-17 |
| <a id="q-080"></a>Q-080 | OAuth2 clientSecret 字节上限 | 已修复：新增/更新限制 UTF-8 72 字节，存量验密保留 | [T-ACCESS-113](archive/2026-10-17/tasks/T-ACCESS-113.md) | 2026-10-17 |
| <a id="q-082"></a>Q-082 | 独立平台运营页跨标签状态滞留 | 已收敛：独立会话保护及一次性密码弹窗清理已实施 | [T-FE-072](archive/2026-10-17/tasks/T-FE-072.md) | 2026-10-17 |
| <a id="q-061"></a>Q-061 | 审计三表导出与保留策略、location 退出 | 已收敛：有界 CSV 与默认关闭的部署清理已实施；停用租户暂停 | [T-ACCESS-107/108、T-FE-070](archive/2026-10-17/audit-log-lifecycle-plan.md) | 2026-10-17 |
| <a id="q-059"></a>Q-059 | 管理员治理：能力守卫与最后管理员保护 | 已收敛：保底成员连续性与成员审计已实施；成员管理保留既有门禁，规则见租户生命周期 | [T-ACCESS-106](archive/2026-10-17/tasks/T-ACCESS-106.md) | 2026-10-17 |
| <a id="q-064"></a>Q-064 | 不存在的 MVC 资源被兜底映射为 HTTP 500 | 已修复（2026-10-07 轻量清扫批）：common `GlobalExceptionHandler` 补 `NoResourceFoundException` 映射——HTTP 404 + 信封 code=404（与 SecurityException→403 映射形态一致），不再落 `Exception` 兜底 500；`ExampleServiceApplicationTest` 恢复业务端口未知路径断言（404+code=404 实跑绿；旧实现 500 已有 2026-10-06 实跑记录实证）。边界核对随批闭合：`NoHandlerFoundException` 需 `throwExceptionIfNoHandlerFound` 显式开启（默认关）本栈不可达不处理；`HttpRequestMethodNotSupportedException`（405 族）仍走兜底 500，非本条登记面不扩。架构册 `/actuator/**` 行同批订正 | —（2026-10-07 轻量清扫批，无任务卡载体） | 2026-10-07 |
| <a id="q-058"></a>Q-058 | MenuDomainService 两个零调用树写方法（deleteWithChildren/insertBatch） | 已删除（2026-10-07 轻量清扫批）：接口+实现整体删除，全仓零调用复核（含测试）；消除无锁树批量软删 API 未来误用绕过菜单树写互斥的通道（Q-048 同型；Q-010 死方法清理先例）；menu 定向测试 28 项绿 | [T-ADMIN-031](archive/2026-10-04/tasks/T-ADMIN-031.md)（发现载体） | 2026-10-07 |
| <a id="q-066"></a>Q-066 | sys_org.org_type 标签语义与数字解析的潜在错配 | 已修复（2026-10-07 轻量清扫批短期防御）：三处读面组装（OrgAppServiceImpl.toResp / UserAppServiceImpl 用户页 OrgBrief / UserOrgDomainServiceImpl.getUserOrgBriefs）收敛至 `OrgOperationCodeMapper.parseWireOrgType` 单源——null/空白/不可识别标签→null 降级不中断读取、历史标签 ORG/POSITION 归一 1/2、数值原样解析；红跑实证旧实现两炸法（null 与 POSITION 均 NumberFormatException，2 红）。**登记口径修正**：旧实现失败形态是信封 400「参数错误」（NumberFormatException 经 IllegalArgumentException 处理器），非登记的 500。独立边界随 T-ACCESS-170 收敛（2026-12-07）：`org_type` 列定为 `SMALLINT NOT NULL CHECK (org_type IN (1, 2))`，读面兼容解析 `parseWireOrgType` 随列类型收敛删除 | [T-API-011](archive/2026-10-06/tasks/T-API-011.md)、[T-ACCESS-170](tasks/T-ACCESS-170.md) | 2026-12-07 |
| <a id="q-032"></a>Q-032 | 创建挂载成员动作码与岗位裁剪边界 | closed（关联任务已验收，已确认的独立边界保持） | [T-ORG-005](archive/2026-10-04/tasks/T-ORG-005.md) | 2026-10-04 |
| <a id="q-038"></a>Q-038 | 树过滤展示根、资源状态与父组织名称 | closed（关联任务已验收，已确认的独立边界保持） | [T-ACCESS-065](archive/2026-10-04/tasks/T-ACCESS-065.md) | 2026-10-04 |
| <a id="q-015"></a>Q-015 | 设计、契约与代码注释漂移 | closed（文档/注释主题核对与原样 schema 验证完成；无本卡运行时行为变更） | [T-ACCESS-066](archive/2026-10-04/tasks/T-ACCESS-066.md) | 2026-10-04 |
| <a id="q-040"></a>Q-040 | 服务凭证覆盖运行时查询规划 | closed（运行时查询及剩余同步凭证接线已落地；真实密钥轮换按部署步骤执行） | [T-ACCESS-068](archive/2026-10-04/tasks/T-ACCESS-068.md)、[T-ACCESS-079](archive/2026-10-04/tasks/T-ACCESS-079.md)、[T-ACCESS-080](archive/2026-10-04/tasks/T-ACCESS-080.md) | 2026-10-04 |
| <a id="q-043"></a>Q-043 | 可选字段显式清空协议 | closed（逐域边界、DTO、真实 NULL 与已有表单已由 T-API-006 实施） | [T-API-005](archive/2026-10-04/tasks/T-API-005.md)、[T-API-006](archive/2026-10-04/tasks/T-API-006.md) | 2026-10-04 |
| <a id="q-045"></a>Q-045 | 外部查询不开放 TRACE 的适配边界 | closed（关联任务已验收，范围与证据见任务） | [T-PERM-102](archive/2026-10-04/tasks/T-PERM-102.md) | 2026-10-04 |
| <a id="q-028"></a>Q-028 | 主体组共享遍历等价重构 | closed（关联任务已验收，范围与证据见任务） | [T-PERM-101](archive/2026-10-04/tasks/evidence/T-PERM-101/verification.md) | 2026-10-04 |
| <a id="q-024"></a>Q-024 | 树根重叠守卫与并发互斥 | closed（关联任务已验收，范围与证据见任务） | [T-ORG-004](archive/2026-10-04/tasks/T-ORG-004.md) | 2026-10-04 |
| <a id="q-018"></a>Q-018 | 业务字段空白与列宽校验 | closed（关联任务已验收，范围与证据见任务） | [T-ADMIN-033](archive/2026-10-04/tasks/T-ADMIN-033.md) | 2026-10-04 |
| <a id="q-049"></a>Q-049 | cron 写前校验与本实例注册观测 | closed（关联任务已验收，范围与证据见任务） | [T-ADMIN-032](archive/2026-10-04/tasks/T-ADMIN-032.md) | 2026-10-04 |
| <a id="q-029"></a>Q-029 | OAuth2 委托租户与用户有效性 | closed（同租户及每次请求动态用户检查已由 T-ADMIN-035 实施） | [T-ADMIN-034](archive/2026-10-04/tasks/T-ADMIN-034.md)、[T-ADMIN-035](archive/2026-10-04/tasks/T-ADMIN-035.md) | 2026-10-04 |
| <a id="q-022"></a>Q-022 | grant_dep_id 闲置列去留评估 | closed（删除定案与 T-PERM-105 实施已落地） | [T-PERM-103](archive/2026-10-04/tasks/T-PERM-103.md)、[T-PERM-105](archive/2026-10-04/tasks/T-PERM-105.md) | 2026-10-04 |
| <a id="q-037"></a>Q-037 | 停用主体入口失败并静默清空授权草稿 | closed（入口禁用提示；失效预选确认放弃，取消保留草稿） | [T-FE-061](archive/2026-10-04/tasks/T-FE-061.md) | 2026-10-04 |
| <a id="q-021"></a>Q-021 | 菜单种子图标未完整注册 | closed（T-FE-062：离线注册补齐，保留既有键；coins/history 使用 coin/clock 图形） | [T-FE-062 证据](archive/2026-10-04/tasks/evidence/T-FE-062/verification.md) | 2026-10-04 |
| <a id="q-014"></a>Q-014 | 会话、网关测试依赖固定 sleep 构造时序 | closed（真实到期轮询、续写验证及同族固定余量清扫完成；完整并行回归通过，跨层安全预算按明确范围保留） | [T-ACCESS-067](archive/2026-10-04/tasks/T-ACCESS-067.md) | 2026-10-04 |
| <a id="q-057"></a>Q-057 | 用户角色分配入口的 roleKey/subjectKey 拼接与 roleTypeDomainKey+split 反解可构造碰撞 | 已修复（随 T-PERM-104 收敛，2026-10-03 拍板 C 双管齐下）：三写入口标识码 `subjectTypeCode`/`roleTypeCode`/`domainCode` 补 @Pattern（^[A-Z][A-Z0-9_]*$，与建域/建类型入口同款；`domainCode` 空串从「视为 null」改拒 400——全局域须显式传 null）+ 服务层分组/回读键改 record 元组键（split 反解删除，`BusinessKeyUtil.subjectKey/roleKey/roleTypeDomainKey` 三键退役）；核实修正登记口径两处（subjectKey 侧无静默碰撞随批统一元组化、batch-assign 链路无暴露——注解为入口族一致性对齐）；碰撞对回归锁旧实现实证红 2（「期望异常未抛」=静默错配形态）+ @Pattern 用例红 3；契约 §10.4 落账 | [T-PERM-104](archive/2026-10-04/tasks/T-PERM-104.md) | 2026-10-03 |
| <a id="q-048"></a><a id="q-048-closed"></a>Q-048 | 菜单创建、删除缺树写互斥 | 已修复；createMenu/deleteMenu 补 SYS_MENU 树写锁（锁先于门禁与首次树读取，对齐 updateMenu 与 §17.1 锁序），并发「删父+挂子」两方向交错分别收敛为 10201/10204；契约与验证见关联任务 | [T-ADMIN-031](archive/2026-10-04/tasks/T-ADMIN-031.md) | 2026-10-03 |
| <a id="q-031"></a>Q-031 | 同步资源 codeType 与业务键归一不一致 | 已修复；契约与验证见关联任务（T-PERM-100 两拍板：存量=无部署无存量不订正、寻址侧 TypeResolution 一并 trim 扩面；写入/寻址/发布指纹同源归一，契约 §12.1/§19.1/§19.2/§19.7） | [T-PERM-100](archive/2026-10-04/tasks/T-PERM-100.md) | 2026-10-03 |
| <a id="q-023"></a>Q-023 | 删除类型所有者角色缺引用守卫或提示 | 已修复；契约与验证见关联任务（T-PERM-099 三拍板：硬守卫整批拒绝+覆盖缺省引用+sync 通道扩面收口；契约 §10.3/§13.1/§19.4） | [T-PERM-099](archive/2026-10-04/tasks/T-PERM-099.md) | 2026-10-03 |
| <a id="q-050"></a>Q-050 | 操作位写入与准入目录校验边界不一致 | 已修复；契约与验证见关联任务 | [T-PERM-098](archive/2026-10-04/tasks/T-PERM-098.md) | 2026-10-03 |
| <a id="q-047"></a>Q-047 | 角色重新指派静默忽略窗口或关系变更 | 已修复；契约与验证见关联任务 | [T-ADMIN-030](archive/2026-10-04/tasks/T-ADMIN-030.md) | 2026-10-02 |
| <a id="q-027"></a>Q-027 | 新增分组角色未展开成员检查互斥 | closed（2026-10-02 随 T-PERM-097 收敛——实施核实任务前提与现实断层并经用户拍板改卡：危害场景要求新增行 `target_type='GROUP_ROLE'`，该形态自 T-PERM-043 起无任何写入方（现行写入口全部写死 `'ROLE'`），现行唯一活口（assign/sync 绑存量组角色）产出行在写守卫与运行时**一致不展开**、不发生 Y 静默失效，实际后果为零权限假绑定。改卡落地「绑定面入口收紧」：assign/batch-assign（字符串层+role_type=5 值层双保险）与 user-role sync/full-sync（scope 级、先于服务-类型白名单）拒绑 GROUP_ROLE（20022，对齐角色面先例），revoke 保留为存量行清理通道；持有侧/运行时组展开零改动；碰撞对红跑单测 5+PG 1 旧实现实证红。原「新增侧展开子树」设想随 role_inclusion 单事实源立项〔T-PERM-043 双事实源技术债〕另行处理） | [T-PERM-097](archive/2026-10-04/tasks/T-PERM-097.md) | 2026-10-02 |
| <a id="q-044"></a>Q-044 | 资源复合拼接键碰撞 | closed（T-PERM-096+T-FE-060 done：后端三内存索引（共享批量解析 resourceLookup、转授 resourceEntityIdByKey/结果映射）改结构化 record 元组，checkCanGrant 结果键=GrantCheckKey 本身；BusinessKeyUtil 四拼接构造器退役（resourceCodeTypeKey/resourceTripleCodeKey/grantCheckKey + 类推清扫零调用死方法 resourceTripleValueKey），golden 锁与对外协议键不动；前端 grant-keys.ts 单源 JSON 元组编码收口授权决策五段键/资源三段/树节点键/矩阵行键/主体树角色键 + 类推 changeGroupKey（inlineName 自由文本）；碰撞对回归锁双端旧实现实证红（后端 expected 100 got 200 与 duplicate element、前端 8 红）；元组边界口径入 engine/implementation §8.4、键约定入 permission-grant.md §2.3；类推核实 roleProjectionIndexKey 无碰撞形态（受限段+尾段自由文本）；roleKey/subjectKey 初判「无碰撞」经收口后外评订正（分配入口无 @Pattern+split 反解，登记 Q-057）、apiRouteResourceKey（path 中段自由文本）理论碰撞面登记 Q-056，两者均属「内部消费者全量迁移分开评估」范围随清单批次排期） | [T-PERM-096](archive/2026-10-04/tasks/T-PERM-096.md)、[T-FE-060](archive/2026-10-04/tasks/T-FE-060.md) | 2026-10-01 |
| <a id="q-055"></a>Q-055 | 签名过滤器顺序注释 | closed（重复登记，按 2026-09-30 本次合并要求归入 Q-015；合并本身不代表修复，当前处置见关联问题） | [Q-015](#q-015) | 2026-09-30 |
| <a id="q-054"></a>Q-054 | 系统配置前端设计陈旧 | closed（文档漂移同族，按 2026-09-30 本次合并要求归入 Q-015；合并本身不代表修复，当前处置见关联问题） | [Q-015](#q-015) | 2026-09-30 |
| <a id="q-053"></a>Q-053 | 自动授权旧 TODO | closed（注释漂移同族，按 2026-09-30 本次合并要求归入 Q-015；合并本身不代表修复，当前处置见关联问题） | [Q-015](#q-015) | 2026-09-30 |
| <a id="q-052"></a>Q-052 | 业务字段缺长度校验 | closed（写入口字段校验同族，按 2026-09-30 本次合并要求归入 Q-018；合并本身不代表修复，当前处置见关联问题） | [Q-018](#q-018) | 2026-09-30 |
| <a id="q-051"></a>Q-051 | v3.5 旧准入设计未标替代 | closed（文档漂移同族，按 2026-09-30 本次合并要求归入 Q-015；合并本身不代表修复，当前处置见关联问题） | [Q-015](#q-015) | 2026-09-30 |
| <a id="q-042"></a>Q-042 | 用户角色查询端点旧指代 | closed（契约指代漂移同族，按 2026-09-30 本次合并要求归入 Q-015；合并本身不代表修复，当前处置见关联问题） | [Q-015](#q-015) | 2026-09-30 |
| <a id="q-041"></a>Q-041 | SDK 总览漏服务凭证拦截器 | closed（文档漂移同族，按 2026-09-30 本次合并要求归入 Q-015；合并本身不代表修复，当前处置见关联问题） | [Q-015](#q-015) | 2026-09-30 |
| <a id="q-039"></a>Q-039 | 资源树与列表状态过滤不同 | closed（树过滤与展示同族，按 2026-09-30 本次合并要求归入 Q-038；合并本身不代表修复，当前处置见关联问题） | [Q-038](#q-038) | 2026-09-30 |
| <a id="q-034"></a>Q-034 | 岗位可见性未按 VIEW_POSITION 精化 | closed（动作码入口覆盖同族，按 2026-09-30 本次合并要求归入 Q-032；合并本身不代表修复，当前处置见关联问题） | [Q-032](#q-032) | 2026-09-30 |
| <a id="q-030"></a>Q-030 | OAuth2 客户端与会话租户未匹配 | closed（委托链校验同族，按 2026-09-30 本次合并要求归入 Q-029；合并本身不代表修复，当前处置见关联问题） | [Q-029](#q-029) | 2026-09-30 |
| <a id="q-026"></a>Q-026 | 组织根节点 DDL 注释不一致 | closed（注释漂移同族，按 2026-09-30 本次合并要求归入 Q-015；合并本身不代表修复，当前处置见关联问题） | [Q-015](#q-015) | 2026-09-30 |
| <a id="q-019"></a>Q-019 | 过滤后树无法解析父组织名 | closed（树过滤与展示同族，按 2026-09-30 本次合并要求归入 Q-038；合并本身不代表修复，当前处置见关联问题） | [Q-038](#q-038) | 2026-09-30 |
| <a id="q-046"></a>Q-046 | 旧 /sync 写路径在 OPERATION_ADMISSION 下「能删不能增」——新路由整批 20071 且错误码指错方向 | closed（2026-09-28 随 T-ACCESS-062 收敛——登记时拍板的设想方向②落地：`POST /api/access/service-config/sync` 端点、`ServiceConfigSyncReq` DTO、`InterfaceSyncDefinition.from` v1 适配与前端「仅接口登记（旧协议）」选项整体删除（404 负向锁=LegacyInterfaceRetirementTest），接口声明唯一入口=sync-v2；契约 §25.1 同批改写） | [T-ACCESS-062](archive/2026-10-01/tasks/T-ACCESS-062.md) | 2026-09-28 |
| <a id="q-033"></a>Q-033 | 契约总册 org CRUD 门禁行/正文未带岗位精化码 | closed（2026-09-24 随 T-ACCESS-055 doc-only 收敛——§4 门禁表三行+§8.4~§8.6 补「按目标 orgType 解析精化码（岗位 *_POSITION）」注记，与 org-user-permission-contract 对齐；[历史定案原文](archive/2026-09-26/decision-registry-before.md) 同日行；正文条目 2026-09-25 补迁本索引） | [T-ACCESS-055](archive/2026-09-24/tasks/T-ACCESS-055.md) | 2026-09-24 |
| <a id="q-036"></a>Q-036 | PositionTab 展示面两处存量：位置列恒「-」与成员加载失败落空态 | closed（T-FE-058 done：①index.vue 传 org-tree prop 修复父路径解析；②展开区三态区分（成员列表/失败占位+重试/暂无成员），失败不再误显空态） | [T-FE-058](archive/2026-09-24/tasks/T-FE-058.md) | 2026-09-23 |
| <a id="q-035"></a>Q-035 | 新增岗位弹窗 initialData.parentOrgId 通道失效——上级恒默认根组织 | closed（T-FE-058 done：openCreatePositionDialog 改传 parentOrgId/parentOrgName prop 对齐 index.vue 先例；浏览器实测上级预选「默认组织」、不手选直接提交创建成功） | [T-FE-058](archive/2026-09-24/tasks/T-FE-058.md) | 2026-09-23 |
| <a id="q-025"></a>Q-025 | UserOrgAppServiceImpl 读面 resolveDefaultTreeOrgIds 私有副本与新共享入口并存 | closed（2026-09-22 随 T-ORG-003 收敛：换绑 OrgTreeConfigDomainService.resolveDefaultTreeOrgIds 共享入口并删除私有副本——[历史定案原文](archive/2026-09-26/decision-registry-before.md) 2026-09-21 行绑定的收敛时机兑现；退化根（配置在而根失联）由共享入口空返回统一折算 ORG_TREE_CONFIG_NOT_FOUND，正常形态两实现等价；顺带清无调用方死 helper isPositionOrg） | [T-ORG-003](archive/2026-09-24/tasks/T-ORG-003.md) | 2026-09-22 |
| <a id="q-016"></a>Q-016 | logOut 本地清理被服务端注销 await 推迟 + T-FE-048 两变体（同会话并发无 single-flight、跨会话旧响应覆盖） | closed（T-FE-054 done：2026-09-20 AskUserQuestion 四问拍板「注销改 fire-and-forget」——四子项全收口：①注销请求发出即不等（黑洞挂 ≤10s 消除）②本地清理同步段完成、注销完成后不再补清理（新登录凭据竞态消除，回归锁含红跑态 try/finally 收尾防污染）③refreshSessionCapability 入口内共享在途 Promise single-flight（指纹=accessToken，同会话并发只发一次 user-menu）④refreshUserMenu 回写（Pinia+userKey）与侧栏重建前代际守卫（旧会话响应〔成功/失败〕不污染新会话）。原登记行方向 B〔令牌代际守卫保留 await〕随拍板弃用；定案见 [历史定案原文](archive/2026-09-26/decision-registry-before.md) 2026-09-20 行） | [T-FE-054](archive/2026-09-20/tasks/T-FE-054.md) | 2026-09-20 |
| <a id="q-020"></a>Q-020 | /menu-retry 页会话过期后「重新检查菜单」按陈旧状态提示（本地凭证已无时不发请求） | closed（T-FE-054 done：2026-09-20 拍板「随本卡收口」——initRouter 开头无凭证分支：统一提示「会话已过期」+ logOut 跳登录 + 抛 SessionExpiredError，menu-retry retry() catch 后不再按陈旧 menuLoadFailed 弹失真业务提示。判定挂在会话能力初始化统一入口（initRouter），非 menu-retry 单点判 token——2026-09-19「不做单入口判空」口径的落地形态；定案见 [历史定案原文](archive/2026-09-26/decision-registry-before.md) 同日行） | [T-FE-054](archive/2026-09-20/tasks/T-FE-054.md) | 2026-09-20 |
| <a id="q-017"></a>Q-017 | user/index.vue 死解构 + 组织点击双请求（useUserManage 双实例各发一次 /user/page） | closed（T-FE-051 done：2026-09-19 AskUserQuestion 拍板「就地化」——index.vue 删除整个 useUserManage 实例（未消费解构整体清零），selectedOrgId 就地化本地 ref，onOrgChange 不再调 loadTable，成员表加载由 MemberTab watch(orgId)→onSearch 链路独占（点组织单请求、挂载即首载一次）；重复点击同一节点行为不变（watch 值不变不触发，原 index 实例刷新本就无人消费）。同卡两项拍板之二：handleToggleStatus 移入 hook 透后端 error.message。定案见 [历史定案原文](archive/2026-09-26/decision-registry-before.md) 同日行） | [T-FE-051](archive/2026-09-20/tasks/T-FE-051.md) | 2026-09-19 |
| <a id="q-013"></a>Q-013 | TaskExecutionLeaseConcurrencyTest 剩余两个裸 sleep(1200) 方法未改有界轮询 | closed（T-ACCESS-051 done：takeoverAfterExpiryPreventsOldHolderFromOverwriting 改 5s 有界轮询至 tryClaim 接管成功、takeoverReexecutesWithSameIdempotencyKey 改每轮扫描+终态检查（断言语义均不变），终态条件抽 isTerminal 与 awaitTerminal 共用；双轨评审零 P0-P2；定向容器轨 10/10 绿 + 收口全量含 E2E 1724 项 0 失败。纪律出处 [历史定案原文](archive/2026-09-26/decision-registry-before.md) 2026-09-06/2026-09-16 行；评审上报三处同族裸 sleep 登记 Q-014） | [T-ACCESS-051](archive/2026-09-18/tasks/T-ACCESS-051.md) | 2026-09-18 |
| <a id="q-008"></a>Q-008 | SERVICE/API 固定图种子行维持 MANAGED，是否声明内部来源收紧 | closed（T-PERM-069 done：2026-09-18 用户拍板「仅 API 收紧」——①API 种子声明 SYNC+access-service，唯一事实入口=service-config/sync 接口声明通道+bootstrap 固定图，管理面资源 CRUD 20055（回归锁旧种子下实证失败）；②SERVICE 维持 MANAGED（新行唯一通道=管理面手工建行做按服务实例级授权，收紧即零 writer 死局，重启评估须以 service-config 联动建行配套为前置）；存量 dev 库 86 行 MANUAL 全为固定图零野行、订正语句登记 runbook；双轨评审全处置、全量含 E2E 1721 项 0 失败。定案见 [历史定案原文](archive/2026-09-26/decision-registry-before.md) 2026-09-18 行） | [T-PERM-069](archive/2026-09-18/tasks/T-PERM-069.md) | 2026-09-18 |
| <a id="q-007"></a>Q-007 | sync 通道跨类型父子边是否收紧为同类型父边 | closed（T-PERM-068 done：三定案全落地——①sync/full-sync 显式异类型父边 NON_RETRYABLE/PARENT_TYPE_MISMATCH（先于父解析与版本写入）+ 缺省回填同类型（契约 §19.2 原意兑现，半传静默解挂漂移同步修复）；②管理面 create/batch-create 对齐 move 20053 + 单条裸 parentId 补存在性/类型校验；③判定面闭包止步与 remove 跨类型级联守卫保留作 DB 直写脏数据防线。10 回归锁旧实现下实证失败；全量含 E2E 1716 项 0 失败。定案见 [历史定案原文](archive/2026-09-26/decision-registry-before.md) 2026-09-17 行） | [T-PERM-068](archive/2026-09-17/tasks/T-PERM-068.md) | 2026-09-17 |
| <a id="q-006"></a>Q-006 | ORG_VISIBILITY 缓存 key 改名后的滚动发布双命名空间失效 | closed（T-ACCESS-048 done：ORG_VISIBILITY_LEGACY evict-only 别名 + flush 同批双 evictAll + 未知覆盖键启动 WARN + 三处回归锁；部署镜像日志实证 legacy evict 生效；定案见 [历史定案原文](archive/2026-09-26/decision-registry-before.md) 2026-09-16 处置行，机制入 dual-layer-cache-framework skill 双副本。滚动发布过渡窗口结束后删除别名与第二次 evictAll 即回退面。2026-09-24 T-ACCESS-054 终结：用户确认无 pre-T-ACCESS-048 构建实例在跑（U011 拍板），别名条目+第二次 evictAll+三处回归锁整体删除，AccessCacheCatalogBoundaryTest 升反射精确集双向锁（9 条目），机制模式留 skill 双副本供未来 catalog 改名复用） | [T-ACCESS-048](archive/2026-09-16/tasks/T-ACCESS-048.md)、[T-ACCESS-054](archive/2026-09-24/tasks/T-ACCESS-054.md) | 2026-09-16 |
| <a id="q-009"></a>Q-009 | 存量跨能力 mapper 直读收敛（19 类 30 边冻结白名单的后续消化） | closed（T-ACCESS-043~046 done：四批全量收敛 30 边至零、白名单退役为零容忍绝对禁断、负向自证改测试源集夹具；全量回归含 E2E 绿 + 双轨评审；定案与硬契约见 [历史定案原文](archive/2026-09-26/decision-registry-before.md) 2026-09-15 两行） | [capability-mapper-convergence-plan](archive/2026-09-15/capability-mapper-convergence-plan.md)（T-ACCESS-043~046，已归档） | 2026-09-15 |
| <a id="q-001"></a>Q-001 | URL 路径风格统一（admin 裸路径 vs perm 前缀路径） | closed（T-ACCESS-042 done：全链路单命名空间 /api/access/**——外部=服务路径、无 Gateway StripPrefix、无 admin/perm 家族段；登录族并入 /api/access/auth/**；user-role/list 双轨碰撞管理轨改名 view；一次性切换零兼容。定案与实施期裁决见 [历史定案原文](archive/2026-09-26/decision-registry-before.md) 2026-09-15 行） | [T-ACCESS-042](archive/2026-09-16/tasks/T-ACCESS-042.md) | 2026-09-15 |
| <a id="q-002"></a>Q-002 | USER 写入口自身豁免的范围限定 | closed（T-PERM-067 done：收窄为档案字段——档案字段豁免保留、启停/删除不豁免（admin 轨 /user/update 自禁对齐 CANNOT_DISABLE_SELF 硬禁 + perm 轨死分支语义统一）、/user/reset-password 定位自助改密通道；定案见 [历史定案原文](archive/2026-09-26/decision-registry-before.md) 2026-09-14 行；盘点修正=可达暴露面全在 admin 轨） | [T-PERM-067](archive/2026-09-14/tasks/T-PERM-067.md) | 2026-09-14 |
| <a id="q-003"></a>Q-003 | operationCodeKey 族大小写口径不一致（授权域归一 vs 查询域裸拼） | closed（T-PERM-066 done：raw 严格化——入站 DTO @Pattern 大写 400/90001 + 定义侧锁死 + 授权域归一退役两域统一 raw；定案见 [历史定案原文](archive/2026-09-26/decision-registry-before.md) 2026-09-14 行，契约总册 §2.5 集中注记） | [T-PERM-066](archive/2026-09-14/tasks/T-PERM-066.md) | 2026-09-14 |
| <a id="q-004"></a>Q-004 | BusinessKeys / SyncKeyCodec 命名偏离 XxxUtil 规范 | closed（2026-09-14 轻量清扫批次：`BusinessKeys`→`BusinessKeyUtil`、`SyncKeyCodec`→`SyncKeyCodecUtil`，按 project-rules §6.2「去掉末尾 s」规则机械改名；代码+测试+XML 注释+skills 双副本+AGENTS+活设计文档（34+17 文件）同批替换，[历史定案原文](archive/2026-09-26/decision-registry-before.md) 带日期历史行不改写；golden 锁测试随类更名 `BusinessKeyUtilParityTest`） | [2026-09-14 批次四](archive/2026-09-14/README.md) | 2026-09-14 |
| <a id="q-011"></a>Q-011 | 资源依赖页（3.4）页面级真实联调与 mock 退役缺口 | closed（T-FE-044 done 且验收覆盖：Gateway +6 端点 + mock 退役 + 六场景冒烟；联调并修复 api 路径 /perm 前缀缺陷——登记时「api 层已按契约对齐」断言的路径部分被证伪，URL 契约锁 6 用例钉住） | [T-FE-044](archive/2026-09-14/tasks/T-FE-044.md) | 2026-09-14 |
| <a id="q-012"></a>Q-012 | mock/refreshToken.ts 模板死文件（拦截虚构端点、零调用） | closed（随 Q-011 并入 T-FE-044 顺带删除） | [T-FE-044](archive/2026-09-14/tasks/T-FE-044.md) | 2026-09-14 |
| <a id="q-010"></a>Q-010 | SystemConfigMapper.selectByTenantId 零消费死方法 | closed（随 2026-09-14 轻量清扫批次顺带删除：接口方法 + XML 语句；全仓零调用 T-ACCESS-037 已双轨核实，删除后 SystemConfigAppServiceImplTest 10/10 绿；无任务卡载体，登记口径即顺带删） | —（2026-09-14 归档清扫批次，见 archive/2026-09-14/README.md 批次二） | 2026-09-14 |
| <a id="q-005"></a>Q-005 | 权限视图/排查页删除后新形态重做 | closed（重复——任务层已有安排载体：T-FE-043 随卡归档「新形态另立任务」+ T-PERM-059 定案③「另立任务」；2026-09-13 用户裁定：已有任务载体的事项不登记问题清单，重做启动时从看板计数器取号） | T-PERM-059（done）、T-FE-043（cancelled，已归档） | 2026-09-13 |
| <a id="q-063"></a>Q-063 | 租户开通／运营能力 | converted → 已收敛（关联八项任务 done，验收覆盖） | [计划与验收](archive/2026-10-08/tenant-lifecycle-plan.md) | 2026-10-08 |
