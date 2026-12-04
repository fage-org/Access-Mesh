---
doc_type: plan
title: 架构边界修复与维护复杂度收敛
status: archived
domain: cross-service
design_refs:
  - docs/design/access-service-architecture.md
  - docs/design/engine/implementation.md
  - docs/design/access-service-api-contract.md
  - docs/design/project-rules.md
tasks:
  - T-PERM-113
  - T-FE-081
  - T-PERM-114
  - T-PERM-115
  - T-ACCESS-151
  - T-ACCESS-152
  - T-ACCESS-153
  - T-FE-082
  - T-FE-083
  - T-ACCESS-154
  - T-ACCESS-155
  - T-PERM-116
  - T-ACCESS-156
  - T-PERM-117
  - T-ADMIN-036
  - T-PERM-118
  - T-PERM-119
  - T-PERM-120
  - T-PERM-121
  - T-ACCESS-157
  - T-ADMIN-037
  - T-FE-084
  - T-FE-085
  - T-ACCESS-158
  - T-ACCESS-159
  - T-ACCESS-160
  - T-FE-086
  - T-PERM-122
  - T-ADMIN-038
  - T-PERM-123
  - T-PERM-124
  - T-PERM-125
  - T-PERM-126
  - T-FE-087
  - T-FE-088
  - T-PERM-127
  - T-PERM-128
acceptance: "原报告全部建议有明确去向；确认方案完成适用实施与验证，未决项经用户逐项确定，设计回写、联合验收及索引一致后归档。"
last_updated: 2026-12-04
---

# 架构边界修复与维护复杂度收敛计划

## 目标

对原报告（外评快照按定规不入库）涉及的问题与建议建立完整跟踪，按[范围映射](tasks/evidence/architecture-boundary-remediation/scope-map.md)定位责任任务。先处理明确边界问题，再凭实际证据决定结构优化；全部纳入跟踪不表示全部建议均已成立或获准实施。结构建议采用已确认的核查先行安排：证据齐后逐项交用户确认，需要实施才追加实现卡；维持现状或暂缓也须用户明确决定。

## 非目标

本次仅交付计划、任务与已经确认的目标设计，不修改生产代码、测试、可执行 DDL 或部署配置。保留各权威文档中的当前支持范围；现有暂缓事项不因进入本计划自动重启，不将规划、核查或历史通过数写成修复完成。

## 准入条件

- 实施前读取[定案入口](../../design/decision-registry.md)、任务 design_refs、适用 Rules/Skills 与有效例外，复查工作树增量及消费方。
- 计划已获用户启动确认（2026-11-02），首批执行已确认批源卡（清单见「当前进度」），核查批须在已确认批收口后启动。缓存、查询观测及审计的已确认目标按[服务架构](../../design/access-service-architecture.md#operation-catalog-consistency)对应主题消费。
- 每项待定取舍逐项向用户展示真实场景、数据、后果与推荐/备选；答复前不进入相关实现，不把沉默、原报告建议或 agent 倾向当作确认。
- 先执行核查/定稿卡，再登记获准的实现卡并重连依赖。已有问题/任务回链，避免为 Q-060、Q-068 或已受支持边界重复立项。
- 任务验收仅采用适用性覆盖；优先复用现有测试和 ItInfra，不默认新增框架、笛卡尔积测试或每卡全量回归。

## 任务清单

唯一清单及状态见[任务看板](../../tasks/README.md)，详细范围与待定门槛只在任务卡。

| ID | 标题 | 状态 | 直接依赖 |
|---|---|---|---|
| [T-PERM-113](tasks/T-PERM-113.md) | 操作定义读取统一与掩码缓存退役 | ✅ | — |
| [T-FE-081](tasks/T-FE-081.md) | 公共分页失败后的页码与数据一致性 | ✅ | — |
| [T-PERM-114](tasks/T-PERM-114.md) | 查询预算退役范围与日志口径定稿 | ✅ | — |
| [T-PERM-115](tasks/T-PERM-115.md) | 内部计算预算改为执行观测日志 | ✅ | T-PERM-114 |
| [T-ACCESS-151](tasks/T-ACCESS-151.md) | 审计饱和与事务连接占用验证 | ✅ | — |
| [T-ACCESS-152](tasks/T-ACCESS-152.md) | 判定证据提交饱和策略修复 | ✅ | T-ACCESS-151 |
| [T-ACCESS-153](tasks/T-ACCESS-153.md) | 现役架构规则与交付状态订正 | ✅ | — |
| [T-FE-082](tasks/T-FE-082.md) | 零消费存储与打印工具裁剪 | ✅ | — |
| [T-FE-083](tasks/T-FE-083.md) | 依赖图的 ECharts 按需注册精简 | ✅ | — |
| [T-ACCESS-154](tasks/T-ACCESS-154.md) | 认证通道矩阵与 OAuth2 职责核查 | ✅ | — |
| [T-ACCESS-155](tasks/T-ACCESS-155.md) | 租户运营结果与运行时门禁表达核查 | ✅ | — |
| [T-PERM-116](tasks/T-PERM-116.md) | SDK 协议与客户端职责边界核查 | ✅ | — |
| [T-ACCESS-156](tasks/T-ACCESS-156.md) | example 最小接入与完整样例分工核查 | ✅ | — |
| [T-PERM-117](tasks/T-PERM-117.md) | 主体组织写入与 FULL 同步规模核查 | ✅ | — |
| [T-ADMIN-036](tasks/T-ADMIN-036.md) | 菜单读取故障与无权限表达核查 | ✅ | — |
| [T-ADMIN-038](tasks/T-ADMIN-038.md) | 菜单聚合读取失败改为请求失败 | ✅ | T-ADMIN-036 |
| [T-PERM-118](tasks/T-PERM-118.md) | 角色类型支持面与管理提示核查 | ✅ | — |
| [T-PERM-119](tasks/T-PERM-119.md) | 授权计划处理阶段与目录装载核查 | ✅ | — |
| [T-PERM-120](tasks/T-PERM-120.md) | 资源类型配置与生命周期职责核查 | ✅ | — |
| [T-PERM-121](tasks/T-PERM-121.md) | 业务域分类与条件互斥解释边界核查 | ❌ | — |
| [T-ACCESS-157](tasks/T-ACCESS-157.md) | 投影初始化与公共设施职责核查 | ❌ | — |
| [T-ADMIN-037](tasks/T-ADMIN-037.md) | 平台公告与文件容量边界核查 | ❌ | — |
| [T-FE-084](tasks/T-FE-084.md) | 授权交互状态与局部类型边界核查 | ❌ | — |
| [T-FE-085](tasks/T-FE-085.md) | 管理导航与身份交互一致性核查 | ❌ | — |
| [T-ACCESS-158](tasks/T-ACCESS-158.md) | 工程验证与发布支持范围核查 | ❌ | — |
| [T-ACCESS-159](tasks/T-ACCESS-159.md) | 边界修复联合验收与计划归档 | ❌ | T-PERM-113、T-FE-081、T-PERM-114、T-PERM-115、T-ACCESS-151、T-ACCESS-152、T-ACCESS-153、T-FE-082、T-FE-083、T-ACCESS-154、T-ACCESS-155、T-PERM-116、T-ACCESS-156、T-PERM-117、T-ADMIN-036、T-PERM-118、T-PERM-119、T-PERM-120、T-PERM-121、T-ACCESS-157、T-ADMIN-037、T-FE-084、T-FE-085、T-ACCESS-158、T-ACCESS-160、T-FE-086、T-PERM-122、T-ADMIN-038、T-PERM-123、T-PERM-124、T-PERM-125、T-PERM-126、T-FE-087、T-FE-088、T-PERM-127、T-PERM-128 |
| [T-ACCESS-160](tasks/T-ACCESS-160.md) | OAuth2 用户活跃判定收敛共享 | ✅ | — |
| [T-FE-086](tasks/T-FE-086.md) | 租户运营页双状态表达补齐 | ✅ | — |
| [T-PERM-122](tasks/T-PERM-122.md) | SDK 凭证通道定位落地（移除管理方法） | ✅ | — |
| [T-PERM-123](tasks/T-PERM-123.md) | GROUP_ROLE 运行时展开退役 | ✅ | T-PERM-118 |
| [T-PERM-124](tasks/T-PERM-124.md) | 角色同步与成员关系同步的角色类型收口 | ✅ | T-PERM-118 |
| [T-PERM-125](tasks/T-PERM-125.md) | 授权链操作定义按类型读取与 20008 退役 | ✅ | T-PERM-119 |
| [T-PERM-126](tasks/T-PERM-126.md) | 类型所有权声明解析合并、提示订正与关联服务接口收窄 | ✅ | — |
| [T-FE-087](tasks/T-FE-087.md) | 类型表单与服务表单的系统设置移出扩展属性文本框 | ✅ | — |
| [T-FE-088](tasks/T-FE-088.md) | 类型表单清空所有者角色后的指针残留 | ✅ | T-FE-087 |
| [T-PERM-127](tasks/T-PERM-127.md) | 锁等待与持锁时长的观测日志 | ❌ | — |
| [T-PERM-128](tasks/T-PERM-128.md) | org_type 表结构注释订正与等价判定合并 | ❌ | — |

## 归档条件

全部已登记及后续加入的任务 done/cancelled；用户确认事项无未落地安排，维持/暂缓均有明确决定与权威落点；各 design_writeback 完成，原报告映射可追溯。T-ACCESS-159 的适用联合验收、收口回归和本地双轨核对完成后，按[生命周期规范](../../../.agents/skills/design-plan-task-lifecycle/SKILL.md#65-归档)迁移计划、任务及证据，同步文档/计划/任务索引。

## 当前进度

2026-11-02 用户确认计划启动，首批执行已确认批源卡（T-PERM-113、T-PERM-114、T-FE-081、T-ACCESS-151、T-ACCESS-153、T-FE-082、T-FE-083），下游 T-PERM-115、T-ACCESS-152 随各自上游完成后解锁。已确认批当前进度：T-PERM-113/114/115、T-FE-081、T-ACCESS-151/152、T-ACCESS-153 已 done（2026-11-02~09）；T-FE-082、T-FE-083 已于 2026-11-16 完成（实施+冒烟+双轨评审零缺陷，完成记录见任务卡），已确认批任务全部收口。核查批随之可启动（2026-12-03 用户暂停，核查卡已取消，见本节末段），结构建议按核查先行安排逐项讨论。已确认目标见所属权威设计。

核查批进度：T-ACCESS-154 已于 2026-11-17 完成（五项结论+三项拍板：认证通道维持现状并在 gateway.md 增补认证通道汇总矩阵、Redis 往返/回源占比不立测量任务（观测面已具备）、OAuth2 用户活跃判定两份拷贝收敛转出实现卡 T-ACCESS-160——已加入本计划与 T-ACCESS-159 依赖）。

T-ACCESS-155 已于 2026-11-21 完成（五项结论全部已覆盖：accessState 双状态表达/审计 PENDING 区分/Redis 进程身份/会话代次/恢复步骤均有实现与测试或实测证据，无需设计变更；两处前端表达缺口经用户拍板补齐，转出实现卡 T-FE-086 同日实施完成——详情弹窗双状态+失败后自动刷新，前端门禁全绿；已加入本计划与 T-ACCESS-159 依赖）。

T-ACCESS-160 已于 2026-11-23 完成（`UserDomainService.isActive` 成为 OAuth2 用户活跃判定的唯一实现，已签发令牌入口与授权码签发（含授权预览）、兑换、刷新路径调用它，各入口拒绝形态不变；access-service 单测轨道全绿，证据见任务卡）。

T-PERM-116 已于 2026-11-23 完成（只读核查：SDK 客户端定位为服务凭证通道客户端，管理面方法不再支持并转出实现卡 [T-PERM-122](tasks/T-PERM-122.md)；perm-common 包分层口径写入工程规范 §5.5；registration starter 显式发布边界写入扩展指南能力边界，两个宿主探针保留；未在 SDK 暴露的凭证端点登记 Q-090；已加入本计划与 T-ACCESS-159 依赖）。

T-PERM-122 已于 2026-11-23 完成（`PermissionFeignClient` 只保留服务凭证通道方法，管理面方法声明移除，契约固化测试的封闭清单同步收窄；随方法移除而失去引用方的 perm-common `UserRolesResp` 与仓库内零引用的 `IdWithTenantReq` 经用户确认删除；SDK 三模块、两个宿主探针、example-service 与 e2e 测试通过，全仓强制干净编译通过；服务认证 §3.6、契约总册、架构与能力包结构文档的残余表述订正，CHANGELOG 记录不兼容变更；证据见[任务卡](tasks/T-PERM-122.md)）。

T-ACCESS-156 已于 2026-11-24 完成（只读核查：入口文档已按 hello、首次接入、持久化演示分工；内存报表路由族的定位在文档间不一致，且「独有证据迁移」没有载体。当前口径为路由族过渡保留、迁出后删除，批量判定、列表范围与带父资源检查的 SDK 调用形态由持久化演示新增行为承接，迁出范围与完成条件写入[服务设计](../../design/services/example-service.md#report-probe-transition)。核查中修正演示接口清单的分组名乱码；转出独立计划 [example 内存报表路由族证据迁出](example-report-probe-migration-plan.md)与方案定稿卡 T-ACCESS-161，只建卡未启动。详情见[任务卡](tasks/T-ACCESS-156.md)）。

T-ADMIN-036 已于 2026-11-24 完成（只读核查：前端已能区分加载失败与账号无菜单；后端 `UserMenuQueryAppServiceImpl` 捕获聚合读取异常，经事务代理的权限视图读取失败表现为请求失败，类型与资源解析、组织关系与角色读取的非 SQL 异常被吞成成功响应。用户确认目标口径为聚合读取失败一律使请求失败，不新增字段与错误码，转出实现卡 [T-ADMIN-038](tasks/T-ADMIN-038.md)（同日完成），已加入本计划与 T-ACCESS-159 依赖；服务架构新增「菜单聚合读取失败的表达」段，契约总册 §6.4 与登录设计补读取失败语义。详情见[任务卡](tasks/T-ADMIN-036.md)）。

T-ADMIN-038 已于 2026-11-24 完成（`UserMenuQueryAppServiceImpl` 不再捕获角色、权限码、有效资源访问、类型与资源解析、组织关系的读取异常，`user-menu`、`user/user-menus`、`role/my-info` 读取失败按全局异常处理返回，日志记录根因异常；解析不到投影主体仍按无角色处理，前端无代码改动。各读取点与经事务代理的失败路径均有回归锁并在旧实现下失败；access-service 单测轨道通过，证据见[任务卡](tasks/T-ADMIN-038.md)）。

T-PERM-118 已于 2026-11-25 完成（只读核查：原报告对角色类型支持面的判断属实，代码与契约 §10.5 一致；角色类型在各入口的支持面汇总为契约总册 §10.6。核查发现外部服务在白名单声明预置类型后可经角色同步改写同名已有角色行，处理方式经用户确认；转出实现卡 [T-PERM-123](tasks/T-PERM-123.md)（GROUP_ROLE 运行时展开退役，无存量行不提供数据订正）与 [T-PERM-124](tasks/T-PERM-124.md)（角色同步只接受自定义类型，成员关系同步对 BASIC_ROLE 须声明后放行、对 PERSONAL 拒绝），已加入本计划与 T-ACCESS-159 依赖。个人角色随用户创建的生命周期按用户确认的方向转出独立[计划](personal-role-lifecycle-plan.md)与定稿卡 T-ACCESS-162，只建卡未启动。详情见[任务卡](tasks/T-PERM-118.md)）。

T-PERM-124 已于 2026-11-25 完成（角色同步 `abstract-role/sync|full-sync` 只接受自定义角色类型，预置类型在入口拒绝并先于服务-类型白名单，白名单声明不生效；成员关系同步对 BASIC_ROLE 须声明后绑定、对 PERSONAL 拒绝。角色同步的父角色类型须与角色自身类型一致，跨类型父边按 `PARENT_TYPE_MISMATCH` 拒绝且不推进版本；成员关系全量同步对保留键 scope 的拒绝与逐条同步同口径（20045）。预置类型与 PERSONAL 的拒绝沿用 20022，不新增错误码。同步路径上的最后管理员守卫与类型所有者守卫保留为纵深防御。旧实现下的失败用例在单测与容器测试两层取得实证，契约总册、接入指南、核心流程、schema 注释与 CHANGELOG 同步回写；证据见[任务卡](tasks/T-PERM-124.md)）。

T-PERM-123 已于 2026-11-25 完成（GROUP_ROLE 运行时展开退役：有效角色与原始持有候选忽略存量组绑定行，缓存失效反查与互斥存量查询只按直接绑定；组角色树与祖先组递归查询及无调用方的单角色缓存失效方法删除。类型码、类型种子、各入口拒绝、读取与清理通道保留，无存量行不提供数据订正。管理接口对 GROUP_ROLE 的拒绝提示订正；旧实现下的失败用例在单测与容器测试两层取得实证；证据见[任务卡](tasks/T-PERM-123.md)）。

T-PERM-119 已于 2026-11-26 完成（只读核查：授权计划的预检 `prepare` 保持单方法，保存入口的步骤与预检阶段顺序写入引擎实现 §4.2，拆分评估归 Q-065；操作定义读取经用户确认改为按资源类型集合读取，并取消 20005 与 20008 的区分，转出实现卡 [T-PERM-125](tasks/T-PERM-125.md)，已加入本计划与 T-ACCESS-159 依赖。生产代码与测试只改了注释里的契约章节编号；详情见[任务卡](tasks/T-PERM-119.md)）。

T-PERM-125 已于 2026-11-28 完成（授权计划预检、角色权限列表的响应组装与来源解释的目标解析改为按资源类型集合读取操作定义，不再装载全租户操作定义；操作码在目标类型下没有同码定义时统一返回 20005，20008 退役，全租户读取方法、错误码常量与前端常量和提示删除。预检的类型集合覆盖新建项、被更新行、被删除行与级联子权限。旧实现下返回 20008 的用例在单测与容器测试两层取得实证，读取范围由回归锁锁定；契约总册、引擎实现、核心流程、能力包结构与授权页设计同步回写，CHANGELOG 记录不兼容变更；证据见[任务卡](tasks/T-PERM-125.md)）。

T-PERM-120 已于 2026-11-29 完成（只读核查：类型 `extra` 中后端解释的键在提交时省略的结果各不相同——维护方与来源被清除、所有者指针保留、关联声明回到 NONE；类型表单已有明确字段但与扩展属性文本框共用一份数据，服务表单的 `syncTypes` 没有专门控件；关联读取、关联清理与同步发布由同一个领域服务承接，除对固定的主资源各查一次外查询按集合批量执行，没有发现由结构导致的问题，经用户确认暂不拆分。转出实现卡 [T-PERM-126](tasks/T-PERM-126.md)（所有权声明解析合并、20056 提示订正与关联服务接口收窄）与 [T-FE-087](tasks/T-FE-087.md)（类型表单与服务表单的系统设置移出扩展属性文本框，文本框里出现系统设置时提交前拦截，并修复关系性质切回普通资源后保存被拒），已加入本计划与 T-ACCESS-159 依赖；T-FE-087 已于同日完成，T-PERM-126 已于 2026-11-30 完成（见下文）。详情见[任务卡](tasks/T-PERM-120.md)）。

T-FE-087 已于 2026-11-29 完成（类型表单与服务表单的系统设置移出扩展属性文本框：自定义资源类型的资源维护方、来源服务、关系性质、允许主类型、所有者角色只经各自的字段修改，服务表单以「可同步的类型」三个输入项维护 `syncTypes`；文本框里出现这些键时提交前拦截，值不合法的留在文本框并提示；关系性质从专属或通用改回普通资源后可以保存。两个表单各完成浏览器保存回读，其余键保存时逐字保留，接口与错误码不变；类型定义页、服务接口页、资源与操作页设计与契约总册 §13.1、§19.9 同步回写；证据见[任务卡](tasks/T-FE-087.md)）。

T-FE-088 由 [T-FE-087](tasks/T-FE-087.md) 实施中的发现转出，已于 2026-11-29 完成（类型表单清空所有者角色后的指针残留：编辑态把所有者角色的选择合并进明确字段一侧 `extra` 的逻辑抽为 `applyOwnerPointer`，没有原指针且清空选择时不保留 `grantOriginRole` 键，授权根不再随保存迁移到已被清空的角色；单测修复锁加浏览器验证与对照，类型定义页设计 §4.3 同步回写；证据见[任务卡](tasks/T-FE-088.md)）。

T-PERM-126 已于 2026-11-30 完成（`ResourceTypeOwnershipGuard` 的保存边界校验与读取解析共用同一个私有的结构解析 `parseDeclaration`：结构不合法时保存侧仍按既有消息文本拒绝（20044），读取侧记 WARN 并按 MANAGED 处理；「声明键仅适用于 resource_type」留在保存侧，报出顺序不变。20056 的两条提示改为可读文本，形如「类型所有权声明不可变更（类型下存在有效资源行）: DEMO_FIELD，业务服务维护（example-service）→ IAM 管理员维护」。`ResourceAssociationDomainService` 接口不再暴露 `findByPrimaryIds` 与 `findByExclusiveIds`。提示文本用例在旧实现下失败；access-service 单测轨道 2044 项 0 失败，受影响的定向容器用例通过；无契约、DTO、schema 改动，CHANGELOG 记录提示文本变化。读取侧空白判定的边界观察记入任务卡「非目标 / 遗留」，处理方式待定。证据见[任务卡](tasks/T-PERM-126.md)）。
T-PERM-117 已于 2026-11-30 完成（只读核查：原报告建议逐条判定，主体写入串行与全量持锁属已知边界，新发现主体、角色、成员三个全量通道的单次请求存在未记载的条目数技术边界并已写入手册；四项拍板转出实现卡 [T-PERM-127](tasks/T-PERM-127.md)（锁等待与持锁时长的观测日志）与 [T-PERM-128](tasks/T-PERM-128.md)（org_type 表结构注释订正与岗位判定合并），两张卡已加入本计划与 T-ACCESS-159 依赖，待用户审阅后启动。证据见[任务卡](tasks/T-PERM-117.md)）。

2026-12-03 用户暂停本计划：项目计划与演进方向将依据新的审计报告重新制定，重订前不启动、不推进任何未完成任务，恢复或取消由用户在重订计划时决定。T-PERM-121、T-ACCESS-157、T-ADMIN-037、T-FE-084、T-FE-085、T-ACCESS-158 取消，未执行核查，计划状态置 blocked；T-PERM-127、T-PERM-128、T-ACCESS-159 保持 proposed 暂停。

取消后的去向：[范围映射](tasks/evidence/architecture-boundary-remediation/scope-map.md)中由已取消核查卡承载的原报告条目在重订计划前没有责任任务。已完成卡转入已取消核查卡的事项随卡取消不再有载体：T-PERM-116 转入 T-FE-085 的前端接入旅程导航核查，T-PERM-119 转入 T-ACCESS-157 的墓碑孪生行守卫核查，T-PERM-120 与 T-FE-087 转入 T-PERM-121 的业务域配置 `extra` 核查，T-PERM-120 指向 T-ACCESS-158 的 schema 面核查；T-PERM-119 转入 T-FE-084 的授权页设计章节编号订正改登记为 [Q-091](../../pending-problems.md#q-091)。T-ACCESS-159 对已取消卡的依赖登记在看板「依赖告警」，重订计划时决定重连或取消。已完成卡推迟到 T-ACCESS-159 联合验收的验证在暂停期间不执行，包括 T-FE-086 的浏览器冒烟，T-PERM-122、T-PERM-123、T-PERM-124、T-PERM-125 的测试轨与 E2E。

2026-12-04 终态归档：本计划被[AccessMesh 通用 IAM 架构重构分阶段计划](../../plans/iam-architecture-refactoring-plan.md)取代，经用户确认，剩余三张暂停卡 `T-PERM-127`、`T-PERM-128`、`T-ACCESS-159` 均转 `cancelled`（其中 `T-PERM-127` 中纯「锁等待与持锁耗时 WARN/DEBUG 结构化日志」需求并入阶段一任务卡 [T-ACCESS-166](../../tasks/T-ACCESS-166.md)），已完成批 28 张任务卡保持 `done` 历史事实，原推迟至联合验收的回归由新重构计划各阶段验收承接。本计划、37 张任务卡及附属证据目录一并归档至 `docs/archive/2026-12-04/`。
