---
doc_type: design
title: access-service 能力包结构与两域融合
status: adopted
domain: cross-service
last_reviewed: 2026-12-13（T-ACCESS-181：§8.2 归位表 engine.controller 行的操作准入端点清单改两层快照端点）；此前 2026-12-11（T-ACCESS-178：§8.2 resource 节与 §8.4 projection 豁免注记补资源行足迹回收共享方法 `recycleResourceFootprint` 的消费方口径）；此前 2026-12-11（T-ACCESS-177：§2.1 menu 能力包说明与 §8.2 归位表 JsonValidationUtils 行去掉菜单资源投影、域配置与条件 JSON 校验的旧消费面口径；§5.1 操作码节的「本无 MANAGE 位」改「操作」）；此前 2026-12-10（T-ACCESS-175：rule 能力包 DTO 清单补条件表达式实时校验 ConditionCheckReq/ConditionCheckResp，枚举清单去已退役的 ConditionSource）；此前 2026-12-09（T-ACCESS-173：§2 引擎包说明与 §8 归位表改共享内核＋三执行器口径，引擎对 rule 域评估 DomainService 的依赖改由共享内核承载）；此前 2026-12-08（T-ACCESS-172：OperationPermissionUtils 退役（覆盖计算归 engine.query.OperationCatalog）、operation_permission 全链归 type 包）；此前 2026-12-07（T-ACCESS-171：grant/resource 包登记授权版本与统一资源删除入口类）；此前 2026-12-07（T-ACCESS-170：菜单双轨对移除，projection 包增 ProjectionCleanupDomainService）；此前 2026-12-07（T-ACCESS-169：type 增加 resource_type_relation，domain 淘汰 domain_config/DomainConfig* 改以 biz_domain_resource_type 承接分类，登记 type↔domain 经 DomainService 的包级双向边）；此前 2026-12-06（T-ACCESS-168：platform 随零消费 system_config 整包移除，JsonValidationUtils 迁至 infrastructure.util）；此前 2026-12-06（T-ACCESS-165：platform 收窄为 system_config，任务治理设施随 infrastructure.task 移除）；此前 2026-12-05（T-ACCESS-164：audit 能力包收窄为平台审计，日志三表移除）；此前 2026-11-28（T-PERM-125：收敛进度注记中 grant 的操作定义读取改为按类型集合读取，全租户读取方法退役）；此前 2026-11-23（T-PERM-122：role 归位表与跨模块同名清单标注 perm-common 份 `UserRolesResp` 删除）；此前 2026-10-22（T-ACCESS-062 退役清扫：engine 归位表 check-interface/interface-snapshot/SnapshotAssembler/CheckInterfaceResp 标注删除）；此前 2026-09-26
---

# access-service 能力包结构与两域融合

> 定位：本文件承载 2026-09-13 用户确认的两域融合定案（决策登记见 [decision-registry.md](decision-registry.md) 2026-09-13 行），是能力包终态结构、概念收敛项与文档重组的**目标设计**。
>
> `status: adopted`（T-ACCESS-032 于 2026-09-13 完成 §8 归属清单与边界断言细化，十项裁决用户拍板后转正）；结构迁移由 T-ACCESS-033 于 2026-09-13 执行完成（500 类搬迁 + 17 对改名 + 僵尸 DTO 三件删除 + 五测试重建，全量回归含 E2E 绿），代码包结构已与本文 §2/§8 一致，本文件即现行结构契约。
>
> 与 access-service-architecture.md 的关系：该文档 §1.2「本阶段不把两个领域立即完全扁平化」与 §11「重复领域模型扁平化」演进方向由本文件承接启用；§3 模块边界、§9 错误码表述由本文件修订（T-ACCESS-032/038 执行回写，修订对照见本文 §9）。

## 1. 融合目标与验收

一句话：把 access-service 从「归并了但内部平行的两个域」变成「一套能力包 + 独立权限引擎子系统」——结构上消灭 admin/permission 边界与全部平行设施，概念上保持「管理事实/权限计算」双轨表语义、只做字段级消减与单点收口，对外表面基本维持现状。

验收五条（融合完成判定）：

1. 新增一个纯管理对象（无权限语义，如一项系统配置）：只碰 platform 一个包，零跨包协调。（可判定形态：ArchUnit 规则——**platform 包类不 import 其他能力包的 mapper 包**；Service/DomainService/枚举/DTO 依赖为既有形态允许（ResourceTypeCode 查码、Notice 用户投递等 2026-09-13 拍板弱化——原「零 import 其他能力包」绝对规则与归属清单保留的既有依赖冲突、机械迁移不可满足），032 设计、033 落地）
2. 新增一个权限资源对象：type 登记 + 资源维护 + 门禁调用三步，全程不出现「属于哪个域」的问题。（可判定形态：032 归属清单含 type 登记/资源维护/门禁调用三步的落地类映射）
3. 平行设施归零：错误码一册、缓存目录一册、操作码一册（§5.1 结果）；审计写入入口维持 `@OperationLog` 单入口（融合时 permission_change_log 为权限事实变更语义并存，见 §4.2）；租户侧审计写入已随 T-ACCESS-164 整体移除，`@OperationLog` 现只服务平台审计。
4. `QueryBoundaryArchitectureTest` 以能力为对象重建（能力间不互读 Mapper）且通过。
5. 项目规则文件不再按 admin/permission 域描述规范（按能力 + 引擎口径重写）。

## 2. 包结构终态

### 2.1 能力包

每个能力包内含 Controller → AppService → DomainService → Mapper 全链。下表为指示性归属，终态以 §8 归属清单为准：

| 包 | 领域范围 |
|---|---|
| auth | 租户登录会话、独立平台账号与认证、OAuth2 授权及客户端管理 |
| user | sys_user 管理、abstract_user 主体管理、USER 投影与资源投影、user 同步执行层 |
| org | sys_org / org-tree-config / user-org 管理、ORG/POSITION 容器投影、组织可见性查询 |
| menu | sys_menu 管理、用户菜单派生查询（菜单不做资源投影，T-ACCESS-170；MENU 资源类型仅承载类型级授权） |
| role | abstract_role 管理、user-role 持有管理、角色同步执行层、互斥守卫 |
| grant | role_resource_permission 授权与授权视图/计划、AUTHORITY_ROOT 种子 |
| resource | resource_entity、resource_api_mapping、resource_dependency、资源同步执行层 |
| type | type_definition、operation_permission、resource_type_relation、类型投影与所有权声明门禁 |
| domain | biz_domain、biz_domain_resource_type、业务域分类查询（原 domain_config 已随 T-ACCESS-169 移除） |
| rule | permission_condition、permission_conflict_rule |
| audit | 平台审计（`platform_audit_log`）、平台写入口失败/PENDING 切面与查询面（租户操作／权限变更／登录审计已随 T-ACCESS-164 移除；`JsonValidationUtils` 已随 T-ACCESS-168 迁至 `infrastructure.util`） |
| ~~platform~~ | 已移除（字典、公告、文件、定时任务随 T-ACCESS-165 移除，零消费 `system_config` 随 T-ACCESS-168 移除，整包清空退出顶层包集合） |
| tenant | 租户注册、运营开通、启停、首管理员凭据恢复与租户门禁协调（Q-063） |

### 2.2 sync 通道包

- 归属 sync 包：6 组 sync/status Controller——四组 sync/full-sync 基类（AbstractUserSyncController、AbstractRoleSyncController、UserRoleSyncController、ResourceEntitySyncController 及 full-sync 变体）+ SyncStatusController（T-PERM-108 已应用状态查询）+ PermissionManifestController（T-PERM-071 MANIFEST 通道；2026-10-06 逐任务评审修正旧「4 组」计数）、通道级守卫（来源/所有权/白名单的通道面）、`sync_metadata` 记账设施（SyncMetadataDomainService + mapper + 实体 + 契约测试锚点——全仓只有同步通道消费它）。
- 执行层随实体：AbstractUserSyncAppServiceImpl 等执行 AppService 留在对应能力包；内部投影（LocalProjectionDomainService）不属于 sync 包，随实体同事务写路径。
- 依赖形态：sync→实体包（Controller 编排）与实体包→sync（执行层调记账设施）构成包级双向边，接受；类级无环即可，「能力间不互读 Mapper」断言不受影响（记账 mapper 经 DomainService 封装）。同理，T-ACCESS-169 引入的 `type`↔`domain` 包级双向边（`TypeDefinitionAppServiceImpl` 在删类型时调用 `BizDomainResourceTypeDomainService` 清理分类映射；`BizDomainAppServiceImpl`/`DomainClassifyServiceImpl` 调用 `TypeDefinitionDomainService` 与 `ResourceTypeOwnershipGuard` 校验/解析类型）两侧均经 DomainService/守卫封装、不直读对方 Mapper、类级无环，按同口径接受。

### 2.3 引擎子系统与 infrastructure

权限引擎（共享内核 `engine.kernel`＋三执行器 `engine.executor`＋判定面门面 `QueryGate`，T-ACCESS-173；事实/投影管线 + 引擎专属缓存）为独立子系统包（`engine`），不塞入任何能力包；infrastructure 底座（请求上下文、拦截器、TypeHandler、跨能力通用实体等）照旧。

`bootstrap` 承载平台首次初始化与租户标准模板，`projection` 承载内部事实投影门面。Q-063 增加 tenant 能力后，当前顶层包由 §2.1 能力包以及 sync、engine、projection、bootstrap、infrastructure 构成；精确集合由 §8.4 的架构断言维护。

### 2.4 application 包解散

`access.application` 跨域写编排与 `application.query` 只读查询按归属并入能力包：写编排随主实体（UserWriteAppService→user、OrgWrite→org、MenuWrite→menu、UserOrgWrite→org）；查询按主实体（UserMenuQuery→menu、UserRoleQuery→role、OrgVisibilityQuery→org）。能力包合一后原「跨域」语义消失，跨能力写事务由主实体能力的 AppService 编排；`application.bootstrap` 独立为顶层 `bootstrap` 包（§8.0 裁决 6）。

### 2.5 命名收敛

全仓统一 `XxxAppService/XxxAppServiceImpl` + `XxxDomainService/XxxDomainServiceImpl`（project-rules §8 既有规范）；admin 域 14 对 `XxxService/Impl` 改名为事实性修正，非新决策。application.query 三对 QueryService 随 033 改名 `XxxQueryAppService` 口径（§8.0 裁决 5，2026-09-13 拍板），全仓不留第二套调度层命名；perm 轨用户 DTO 三组改名消歧见 §8.3(a)。

## 3. 设施收敛

- **错误码**：合类不合号——已合一为单册 `infrastructure.enums.AccessErrorCode`（T-ACCESS-038，2026-09-13），`1xxxx`、`2xxxx` 编号段原值保留、不重排（architecture §9 分段与不重编号的字面保持）；同名异号三组（USER_NOT_FOUND/USER_ALREADY_EXISTS/INVALID_PARAM）以 `ADMIN_`/`PERM_` 段前缀消解；新增码归属段规则=**能力无专属段**、按错误业务语义选段（architecture §9 成文）。
- **缓存目录**：已合一为单册 `infrastructure.cache.AccessCacheCatalog`（T-ACCESS-039，2026-09-13；OPERATION_CODE 死条目已随 T-ACCESS-034 删除），全部条目 mode/TTL 零改动；`admin:org-visibility` 越域命名归位为 `access:org-visibility`（跨能力条目取服务级前缀，不做兼容双读；Q-006 滚动发布边界曾以 T-ACCESS-048 legacy 别名同批 evict 过渡，别名已随 T-ACCESS-054〔2026-09-24〕过渡窗口关闭整体删除）。
- **操作码**：见 §5.1。

## 4. 概念边界维持项（不合并清单）

### 4.1 表级维持

双轨表维持（用户 sys_user↔abstract_user、组织 sys_org↔abstract_role 容器；菜单 sys_menu 自 T-ACCESS-170 起不再投影 resource_entity，访问控制走类型级 MENU:* 门禁；原字典 sys_dict_*↔type_definition、文件 sys_file↔ADMIN_FILE 两对已随 T-ACCESS-165 移除，日志三表已随 T-ACCESS-164 移除）；**引擎零直读 sys_\* 管理事实表**的不变量保持（引擎输入面 = 投影表）。

### 4.2 必须留的字段与双写（评估结论）

- `sys_user.status` ↔ `abstract_user.enabled` 双写：登录读前者、引擎读后者，同事务同源正是防「认证放行 + 主体停用分裂」的契约；当前无绕过投影的写入口。
- name 类三写（sys_user→abstract_user→resource_entity 等）：主体管理页、授权页资源树、角色树有真实展示读取方。
- 日志三表（operation_log、permission_change_log、sys_login_log）：融合评估时按「操作审计」与「权限事实变更」双语义并存保留，request_id 同值 JOIN 复原审计链；三表已随 T-ACCESS-164 整体移除，仅 `platform_audit_log`（独立平台审计）保留。
- `sys_user_org` ↔ `user_role` 关系级双写：投影设计。

## 5. 概念收敛项

### 5.1 操作码（唯一权限语义变更）

- **常量面合一**：AdminOperationCode 与 OperationCodeConstants 并为单一操作码常量面（按资源类型分节）；补录 `API:ACCESS`（消除 bootstrap/快照装配/接口判定四处裸字符串）与 `ROLE:ASSIGN`/`ROLE:REVOKE`（DDL 种子在册、后端零代码引用——按「统一常量面=注册表镜像」收录，与既有「常量类只镜像代码引用面」口径的关系随 T-ACCESS-034 登记）。
- **USER 轨细粒度化**：UserManageAppServiceImpl 换绑——updateUser 按字段分档（name/extra 变更查 `USER:UPDATE`；`enabled != null` 查 `USER:ENABLE`，防 UPDATE 绕过启停分权）、deleteUsers 查 `USER:DELETE`；`USER:MANAGE` 退役（无消费即删，仓库既有政策）。bootstrap 固定图 USER 段本无 MANAGE 操作（空库上 perm 轨 update/remove 恒拒不可用）——换绑后由拒转放行是**预期的行为变化**（修复该死锁），非等价改写。自身豁免（两轨同款 operatorId==targetId 跳过门禁）保留；豁免**范围限定**（改自己的可变字段/动作边界）登记为已知遗留（docs/pending-problems.md Q-002）、不在本计划解决（2026-09-13 定案）【已收敛：2026-09-14 T-PERM-067 定案豁免收窄为档案字段，启停/删除不豁免，见同日 [历史定案原文](../archive/2026-09-26/decision-registry-before.md) 行】。
- 粗细粒度双轨仅统一 USER 一处；ROLE / RESOURCE 等的 `MANAGE` 惯例不动。
- SDK `DefaultOpCode`（VIEW/EDIT/DELETE）维持（SDK 自身契约）；EDIT 在服务端操作码注册表无预置，登记为已知差异。
- 影响面：DDL 种子与 schema/表征测试（InstanceGate/UserRoleWriteProjectionPgIT 的 MANAGE 行迁细码）、注释残留清扫、契约文档；bootstrap 固定图零变更（仅加无 MANAGE 断言）；前端 user 页已用细粒度且零 abstract-user 消费、e2e 无 MANAGE 断言（均已核实，无迁移项）。

### 5.2 字段消减（六项，零读取方实证）

1. `abstract_user.extra` 的 username 投影（删投影写入；extra 列本体留）
2. `abstract_role` 容器行 `sort_order` 停投影（列本体由功能角色使用，保留）
3. `abstract_role` 容器行 `extra.orgType` 停写（orgType 语义已由 role_type 承载，extra.orgType 键整体消亡）
4. `resource_entity.sort_order` 全字段面退役（列 + SDK 双册 Create/Update Req 字段 + ResourceResp/ResourceTreeResp + 全部写入点 + 前端提交载荷停发——独立任务 T-ACCESS-036，涉对外契约与前端提交面）
5. `AdminCacheCatalog.OPERATION_CODE` 死缓存条目删除（DualInstanceContainerTest 换验通样例）
6. MenuAppServiceImpl / AuthAppServiceImpl 的 validator 死注入、死 import 清扫（T-ACCESS-033 改名后类名）

### 5.3 system_config 单入口化

退役 admin `/config` 入口（ConfigController + ConfigAppService + 测试 + 契约段（契约总册 §17.3 登记位）；前端与 e2e 零消费已核实）；保留 `/api/access/system-config`（前端唯一消费方，T-PERM-024 收口）。

## 6. 对外表面

- **URL**：融合时点维持两风格并登记 Q-001——已由 T-ACCESS-042（2026-09-15）收敛：全链路单命名空间 `/api/access/**`，外部路径=服务路径（Q-001 转 T-ACCESS-042 实施）。
- **错误码编号段**：维持 `1xxxx`/`2xxxx` 不重排。
- **前端信息架构**：维持一棵「系统管理」树 + 隐藏授权入口，不纳入融合；菜单重组如做另独立立项（产品决策）。

## 7. 文档与叙事

> **执行注记（T-ACCESS-040，2026-09-13）**：本节三项已执行——契约总册 `docs/design/access-service-api-contract.md` 落地（两册合一、按能力分章、锚点对照见总册附录 C）；本节所提 permission-center 旧目录与旧 admin 契约册已转 superseded 留原位；设计内档三份迁 `docs/design/engine/` 保裸文件名。

- **API 契约深合一**：两份契约并为一份 access-service 契约总册（按能力分章、两个 URL 家族同册分列）；`docs/design/permission-center/` 目录解散重组、原 admin 契约册退役并入；overview / core-flows / implementation 等设计内档归引擎子系统文档位；全仓引用一次更新。
- **任务 ID 前缀**：T-PERM / T-ADMIN 等不动（历史档案索引）。
- **规则与技能文件**：按能力 + 引擎口径重写（.claude/rules 单副本、skills 双副本同步纪律不变、AGENTS.md 指针表随改）。

## 8. 归属清单与边界断言（T-ACCESS-032 定稿，2026-09-13）

> 本章为 T-ACCESS-033 机械迁移的**唯一搬迁依据**；十项裁决用户已拍板（[历史定案原文](../archive/2026-09-26/decision-registry-before.md) 2026-09-13 融合定稿行与 T-ACCESS-032 行）。源类基线 = 归并后 live 树 `cn.ac.fage.accessmesh.access` 主源码全部类（完整性由 033 全量核对兜底；测试树随主类同规则迁移，不在表中重复）。

### 8.0 裁决汇总（十项拍板）

| # | 裁决项 | 结论 |
|---|---|---|
| 1 | 跨域同名 DTO 三组（UserCreateReq / UserUpdateReq / UserResp） | perm 轨改名 `AbstractUserCreateReq` / `AbstractUserUpdateReq` / `AbstractUserResp`（与端点 `/api/access/abstract-user/*` 语义对齐）；admin 轨保名；perm-common SDK 副本不动（T-PERM-065 单源纪律）。仅 Java 类名变，JSON 契约零变化 |
| 2 | operation_permission 全链 | **type 包**（操作定义与蕴含边按类型隔离的核心语义；类型删除级联同包闭环） |
| 3 | service_config 全链 | **resource 包**（MappingSyncHandler 直读 ResourceEntity/ApiMapping mapper，同步产物即资源行；resource 行既有「资源同步执行层」） |
| 4 | 任务治理设施（sys_task_execution 链 11 类） | **infrastructure.task**（job 业务链归 platform；租约/执行/调度设施归底座，对齐 architecture §8.1 多实例协调定位）。该裁决的全部迁入对象已随 T-ACCESS-165 删除，`infrastructure.task` 包不复存在 |
| 5 | application.query 三对 QueryService | 随 033 改名 `UserMenuQueryAppService` / `UserRoleQueryAppService` / `OrgVisibilityQueryAppService`（对齐 §2.5 唯一调度层命名；只读语义由方法注解表达） |
| 6 | bootstrap 设施 | **独立顶层 bootstrap 包**（BootstrapSeedWriter 接口与实现随包迁入；断言排除集收敛为单包） |
| 7 | 门禁设施与操作码常量面 | **都归 engine**：AdminPermissionValidator（含 Impl）为引擎门面；AdminOperationCode + OperationCodeConstants 033 先两册随迁 engine、034 合一为单册 |
| 8 | LocalProjectionDomainService + PermConstants | **独立顶层 projection 包**（内部事实投影统一门面，横跨 user/org/type/condition 四能力不可拆；两个 ProjectionWriter 各随实体；T-ACCESS-170 增 ProjectionCleanupDomainService 承接投影软删级联清理） |
| 9 | 存量跨能力 mapper 直读（双轨评审发现） | **已收敛退役**（2026-09-13 拍板冻结白名单锁「不得新增」；2026-09-15 Q-009 转出 T-ACCESS-043~046 四批全量收敛 19 类 30 边至零，白名单退役为**零容忍绝对禁断**，断言负向自证改测试源集夹具形态；定案与硬契约见 [历史定案原文](../archive/2026-09-26/decision-registry-before.md) 2026-09-15 两行） |
| 10 | 僵尸 DTO 扩面（双轨评审发现） | `BatchResultResp`、`OperationDetailReq` 与 `PermissionCheckReq` 同批随 033 删除（全仓零消费实测，「无消费即删」政策） |

### 8.1 终态顶层包总览

顶层包由 §2.1 的能力包与 sync、engine、infrastructure、bootstrap、projection 构成。tenant 承载新增租户生命周期，平台账号与平台审计分别归 auth、audit；平台主数据例外见[平台身份与数据边界](tenant-lifecycle.md#platform-data-boundary)。

启动类 `AccessServiceApplication` **保留根包**（architecture §2 启动类锚点；e2e 以 FQCN 字符串引用，不迁能力包）。

能力包统一子结构（sync / engine / projection / bootstrap / infrastructure 形态见 8.2 各节）：

```text
<capability>/
├── controller/            # Controller 类名维持现状（AdminXxx/PermXxx 前缀不消解——命名收敛仅 Service 层，§2.5）
├── service/               # XxxAppService 接口 + impl/ 实现（033 改名面仅此层）
│   └── domain/ + impl/    # XxxDomainService
├── mapper/
├── entity/
├── dto/req/ dto/resp/     # 投影 record 另立 dto/projection/（按需）
└── enums/ util/           # 按需
```

Mapper XML 随包迁移：`resources/mapper/query/*.xml` → `resources/mapper/{org,menu,role}/`；其余 mapper XML（`resources/mapper/` 根下存量）随所属能力包同规则迁移，namespace/resultType FQCN 同批更新（033 任务卡断言面覆盖）。**Mapper 接口一律落 `*.mapper` 子包**（能力包 `{cap}.mapper`、`sync.mapper`、`infrastructure.mapper`——@MapperScan 按包清单扫描不漏注册；记账/租约的 DomainService 与实体可留在语义子包，mapper 接口不随行）。表基线：权威 DDL 各表在 §8.2 各节「表：」行登记（T-PERM-070 增 service_credential，落 infrastructure；T-PERM-071 增 permission_dependency_declaration、service_manifest_sync，落 resource，与 resource_publication_state，落 sync）。

### 8.2 逐包归属清单（源 → 目标）

除标注「改名」「删除」外一律保名搬迁；`admin.*` / `permission.*` / `application.*` 均省略前缀 `cn.ac.fage.accessmesh.access.`。

#### user

| 源 | 目标 | 说明 |
|---|---|---|
| admin.controller.AdminUserController | user.controller | |
| admin.dto.req：UserBatchCreateReq（**DTO 已删除**，2026-10-06 逐任务评审补注记——批量创建入口随合并裁决退役）、UserCreateReq、UserPageReq、UserQuery、UserUpdateReq、UserUpdateStatusReq、ResetPasswordReq、MemberCandidatesReq | user.dto.req | admin 轨保名 |
| admin.dto.resp：UserCreateResp、UserPageItemResp、UserResp、MemberCandidateItemResp（含 UserPageItemResp$OrgBrief 嵌套）、ResetPasswordResp | user.dto.resp | |
| admin.dto.resp.**BatchResultResp** | —（**删除**） | 零消费方（裁决 10） |
| admin.service.UserService/Impl | user.service.UserAppService/Impl | 改名（§2.5） |
| admin.service.domain.UserDomainService/Impl | user.service.domain | |
| admin.entity.SysUser + admin.mapper.SysUserMapper | user | |
| application.UserWriteAppService/Impl | user.service | §2.4 写编排归位 |
| permission.controller.PermUserController | user.controller | |
| permission.dto.req：UserCreateReq→**AbstractUserCreateReq**、UserUpdateReq→**AbstractUserUpdateReq**、UserDetailReq、UserListReq | user.dto.req | 裁决 1 改名 |
| permission.dto.resp：UserResp→**AbstractUserResp** | user.dto.resp | 裁决 1 改名 |
| permission.service.UserManageAppService/Impl、AbstractUserSyncAppService + permission.service.impl.AbstractUserSyncAppServiceImpl | user.service | 末者为 sync 执行层，随实体（§2.2） |
| permission.service.domain.impl.BatchAdminUserProjectionWriter | user.service.domain | |
| permission.entity.AbstractUser + permission.mapper.AbstractUserMapper | user | |

表：`sys_user`、`abstract_user`。

#### org

| 源 | 目标 | 说明 |
|---|---|---|
| admin.controller：OrgController、OrgTreeConfigController、UserOrgController | org.controller | |
| admin.dto.req：OrgBatchCreateReq、OrgCreateReq、OrgUpdateReq、OrgPageReq、OrgQuery、OrgTreeConfigCreateReq、OrgTreeConfigUpdateReq、UserOrgAssignReq、UserOrgRemoveReq、UserOrgSetPrimaryReq | org.dto.req | |
| admin.dto.resp：OrgResp、OrgTreeConfigResp、OrgUserItemResp | org.dto.resp | |
| admin.service：OrgService→OrgAppService、OrgTreeConfigService→OrgTreeConfigAppService、UserOrgService→UserOrgAppService（各含 Impl） | org.service | 改名（§2.5） |
| admin.service.domain：OrgDomainService、OrgTreeConfigDomainService、UserOrgDomainService（各含 Impl） | org.service.domain | |
| admin.entity：SysOrg、SysOrgTreeConfig、SysUserOrg + 对应 3 Mapper | org | |
| application.OrgWriteAppService/Impl、application.UserOrgWriteAppService/Impl | org.service | §2.4 |
| application.query.OrgVisibilityQueryService/Impl | org.service.**OrgVisibilityQueryAppService**/Impl | 裁决 5 改名 |
| application.query.mapper.OrgVisibilityQueryMapper + `mapper/query/OrgVisibilityQueryMapper.xml` | org.mapper + `resources/mapper/org/` | XML 直读 sys_org/sys_org_tree_config |
| admin.security.OrgOperationCodeMapper | **engine**（见 engine 节） | 门禁映射随操作码面（裁决 7） |

表：`sys_org`、`sys_org_tree_config`、`sys_user_org`。OrgTreeConfig 验收句落位：§2.1 org 行已含 org-tree-config，管理链归 org；其可见性查询链（OrgVisibilityQuery*）随裁决 5 同归 org。

#### menu

| 源 | 目标 | 说明 |
|---|---|---|
| admin.controller.MenuController | menu.controller | |
| admin.dto.req：MenuBatchCreateReq、MenuCreateReq、MenuUpdateReq；admin.dto.resp.MenuResp | menu.dto | |
| admin.service.MenuService/Impl | menu.service.**MenuAppService**/Impl | 改名（§2.5） |
| admin.service.domain.MenuDomainService/Impl | menu.service.domain | |
| admin.entity.SysMenu + SysMenuMapper | menu | |
| application.MenuWriteAppService/Impl | menu.service | §2.4 |
| application.query.UserMenuQueryService/Impl | menu.service.**UserMenuQueryAppService**/Impl | 裁决 5 改名 |
| application.query.mapper.UserMenuQueryMapper + XML | menu.mapper + `resources/mapper/menu/` | XML 直读 sys_menu + sys_user_org（跨能力表 XML 直读，§8.4 豁免口径） |
| application.query.projection：MenuProjection、UserOrgProjection | menu.dto.projection | 唯一消费方 UserMenuQueryMapper 链 |
| admin.dto.auth.UserMenuResp | menu.dto.resp | `/api/access/auth/user-menu` 响应随查询族（auth 跨包 import） |

表：`sys_menu`。

#### role

| 源 | 目标 | 说明 |
|---|---|---|
| admin.controller.AdminRoleController（/role/list、/role/my-info）+ **AdminUserRoleController**（/user-role/list） | role.controller | 后者双轨/外评补登（漏网修正）；/role/list 端点已随 T-FE-058 退役（2026-09-23），/role/my-info 在役 |
| admin.dto.req.UserRoleListReq、admin.dto.resp：UserRoleItemResp、RoleListItemResp | role.dto | user-role 持有视角查询族（§2.1 role 行）；RoleListItemResp 已随 /role/list 退役删除（T-FE-058） |
| permission.controller：PermRoleController、PermUserRoleController | role.controller | |
| permission.dto.req：RoleMoveReq、RoleUpdateReq、RoleTreeReq、UserRoleBatchAssignReq | role.dto.req | |
| permission.dto.resp：RoleResp、RoleTreeResp、UserRolesResp | role.dto.resp | access↔perm-common 同名跨模块不冲突，保名；perm-common 份 `UserRolesResp` 已随 T-PERM-122 删除（SDK 管理方法移除后失去引用方，仅存 access 侧） |
| permission.service：RoleManageAppService/Impl、UserRoleSyncAppService/Impl、AbstractRoleSyncAppService + permission.service.impl.AbstractRoleSyncAppServiceImpl | role.service | 末两行为 sync 执行层，随实体 |
| permission.service.domain.impl.UserRoleProjectionWriter | role.service.domain | |
| application.query.UserRoleQueryService/Impl | role.service.**UserRoleQueryAppService**/Impl | 裁决 5 改名 |
| application.query.mapper.UserRoleQueryMapper + XML | role.mapper + `resources/mapper/role/` | XML 直读 user_role/abstract_role/sys_org |
| application.query.projection：UserRoleProjection、FunctionalRoleProjection、OrgBriefProjection | role.dto.projection | 唯一消费方 UserRoleQueryMapper 链；FunctionalRoleProjection 已随 /role/list 退役删除（T-FE-058） |
| permission.entity：AbstractRole、UserRole + 2 Mapper | role | |

表：`abstract_role`、`user_role`。互斥守卫（assign/batch-assign 的 ROLE_MUTEX 拦截、存量立规守卫）随 user-role 写入口在 role；互斥规则本体（PermissionConflictDomainService）在 rule。

#### grant

| 源 | 目标 | 说明 |
|---|---|---|
| permission.controller.PermissionGrantController | grant.controller | |
| permission.dto.req：ApplyGrantPlanReq、RolePermissionListReq、SubPermAllowedTypesReq；resp：RolePermissionItemResp、RolePermissionItemsResp、SubPermAllowedTypesResp | grant.dto | |
| permission.service.PermissionGrantAppService/Impl | grant.service | |
| permission.service.domain：PermissionGrantDomainService、PermissionGrantPlanDomainService、GrantOriginDomainService（各含 Impl） | grant.service.domain | AUTHORITY_ROOT 种子（seedGrants）同链；同包 `RoleGrantVersionDomainService/Impl` 与 `RoleGrantVersionMapper` 承载授权版本读写（T-ACCESS-171） |
| permission.entity.RoleResourcePermission + Mapper | grant | |
| permission.enums：GrantSource、TargetMode | grant.enums | TargetMode 已随 T-PERM-092 旧执行体删除 |
| permission.util.DatabaseExceptionSupport | grant.util | 唯一消费方 GrantPlanDomainServiceImpl |

表：`role_resource_permission`、`role_grant_version`（授权版本，T-ACCESS-171）。

#### resource

| 源 | 目标 | 说明 |
|---|---|---|
| permission.controller：ResourceController、ResourceApiMappingController、ResourceDependencyController、**ServiceConfigController** | resource.controller | 裁决 3 |
| permission.dto.req：ResourceListReq、ResourceMoveReq、ResourceDetailReq、ResourceResolveKey、ResourceResolveRequest、ResourceTreeReq、DependencyListReq、ResourceDependencyCheckReq、ApiMappingAddReq、ApiMappingListReq、ApiMappingUpdateReq、ServiceConfigReq、ServiceConfigGetReq、ServiceConfigApisReq、ServiceConfigSyncReq | resource.dto.req | |
| permission.dto.resp：ResourceResp、ResourceTreeResp、ResourceDependencyResp、DependencyCycleCheckResp、ApiMappingResp、ServiceConfigResp、ServiceConfigSyncResp | resource.dto.resp | |
| permission.service：ResourceManageAppService/Impl、ResourceEntitySyncAppService/Impl（sync 执行层）、ServiceConfigAppService/Impl、ServiceSyncAppService/Impl、DependencyAppService/Impl | resource.service | |
| permission.service.domain：ResourceEntityDomainService/Impl、MappingSyncHandler/Impl、ResourceSyncHandler/Impl | resource.service.domain | 同包 `ResourceDeletionDomainService/Impl` 为统一资源删除入口（T-ACCESS-171）；其 `recycleResourceFootprint` 是资源行足迹（API 映射行与授权行）回收的共享方法，资源删除、`projection` 包的投影清理与 `type` 包的类型删除投影级联共用（T-ACCESS-178） |
| permission.entity：ResourceEntity、ResourceApiMapping、ResourceDependency、**ServiceConfig** + 4 Mapper | resource | 裁决 3 |

表：`resource_entity`、`resource_association`（专属实例归属与通用类型引用）、`resource_api_mapping`、`resource_dependency`、`service_config`、`permission_dependency_declaration`、`service_manifest_sync`（依赖声明与服务发布状态，T-PERM-071）。关系领域及 Mapper 留在 resource，类型与授权消费者经领域接口访问，不新增跨能力 Mapper 依赖。

#### type

| 源 | 目标 | 说明 |
|---|---|---|
| permission.controller：TypeDefinitionController、**OperationController** | type.controller | 裁决 2 |
| permission.dto.req：TypeCreateReq、TypeUpdateReq、TypeDetailReq、TypeListReq、OperationCreateReq、OperationUpdateReq、OperationKeyReq、OperationKeysReq；resp：TypeDefinitionResp、OperationPermissionResp | type.dto | |
| permission.dto.req.**OperationDetailReq** | —（**删除**） | 零消费方（裁决 10） |
| permission.service：TypeDefinitionAppService/Impl、OperationAppService/Impl | type.service | |
| permission.service.domain.ResourceTypeOwnershipGuard | type.service.domain | §2.1 type 行「所有权声明门禁」 |
| permission.entity：TypeDefinition、**OperationPermission** + 2 Mapper | type | 裁决 2；缓存条目归属注记随 T-PERM-113 目录退役失效（操作定义不再进缓存） |
| permission.enums：ResourceType、ResourceTypeCode、RoleType | type.enums | 类型注册表镜像；engine/各能力跨包 import 允许 |

表：`type_definition`、`operation_permission`、`resource_type_relation`（T-ACCESS-169 新增 `ResourceTypeRelation` 实体、`ResourceTypeRelationMapper` 与 `ResourceTypeRelationDomainService/Impl`）。

#### domain

> **现状（T-ACCESS-169）**：原 `DomainConfigController`/`DomainConfigAppService(Impl)`/`DomainConfigDomainService(Impl)`/`DomainConfig`/`DomainConfigMapper`/`DomainConfig*Req`/`DomainConfigResp`/`ConfigType` 与 `domain_config` 表已整体移除；新增 `BizDomainResourceType` 实体、`BizDomainResourceTypeMapper` 与 `BizDomainResourceTypeDomainService/Impl` 承接结构化域分类。

| 源 | 目标 |
|---|---|
| permission.controller：BizDomainController（~~DomainConfigController~~ 已删） | domain.controller |
| permission.dto.req：BizDomainCreateReq、BizDomainDetailReq、BizDomainListReq、BizDomainUpdateReq；resp：BizDomainResp（~~DomainConfig*~~ 已删） | domain.dto |
| permission.service：BizDomainAppService/Impl（~~DomainConfigAppService/Impl~~ 已删） | domain.service |
| permission.service.domain：DomainClassifyService/Impl；新增 BizDomainResourceTypeDomainService/Impl | domain.service.domain |
| permission.entity：BizDomain、BizDomainResourceType + 2 Mapper（~~DomainConfig~~ 已删） | domain |
| permission.enums：DomainQueryMode（仅 ALL/GLOBAL_PLUS；~~ConfigType~~ 已删） | domain.enums |

表：`biz_domain`、`biz_domain_resource_type`（原 `domain_config` 已随 T-ACCESS-169 移除）。

#### rule

| 源 | 目标 |
|---|---|
| permission.controller：ConditionController、ConflictRuleController | rule.controller |
| permission.dto.req：ConditionCheckReq、ConditionCreateReq、ConditionDetailReq、ConditionListReq、ConditionRemoveReq、ConditionUpdateReq、ConflictRuleReq、ConflictRuleUpdateReq、ConflictRuleDetectReq；resp：ConditionCheckResp、ConditionResp、ConflictRuleResp、ConflictDetectResp | rule.dto |
| permission.service：ConditionAppService/Impl、ConflictRuleAppService/Impl | rule.service |
| permission.service.domain：PermissionConditionDomainService/Impl、PermissionConflictDomainService/Impl | rule.service.domain |
| permission.entity：PermissionCondition、PermissionConflictRule + 2 Mapper | rule |
| permission.enums：ConflictType（ConditionSource 已随 T-ACCESS-175 退役） | rule.enums |

表：`permission_condition`、`permission_conflict_rule`。CONDITION 实例投影写路径经 projection 门面（跨包 DomainService 调用）。

#### audit

> **现状（T-ACCESS-164 / T-ACCESS-168）**：本包的租户审计迁入项——`LogQueryController`、审计查询 DTO、`LogQueryAppService`、`AuditDomainService`、登录日志全链（`LoginLogController`/`LoginLogAppService`/`LoginLogDomainService`/`SysLoginLog`）、`OperationLog`/`PermissionChangeLog` 实体与 Mapper、`OperationLogRuntimeContext`——已随租户旧审计移除；`JsonValidationUtils` 已随 T-ACCESS-168 迁至 `infrastructure.util`。现存：`audit.aop` 的 `@OperationLog` 注解与平台失败/PENDING 切面 `OperationLogAspect`（注解自 T-ACCESS-164 起只标注三个平台写入口，「全能力包 import audit 注解」的旧口径随之收敛为平台写入口）、平台审计查询链（`PlatformAuditController`/`PlatformAuditAppService`/`PlatformAuditDomainService`/`PlatformAuditLogMapper`/`PlatformAuditLog`）。

| 源 | 目标 | 说明 |
|---|---|---|
| permission.util.JsonValidationUtils | infrastructure.util（原 audit.util） | 消费面=类型定义 `extra` JSON 校验（原条件规则、域配置两个消费面已分别随 T-ACCESS-175、T-ACCESS-169 退役），T-ACCESS-168 归位底座 `infrastructure.util` |

表：`platform_audit_log`（独立平台审计）。原 `operation_log`、`permission_change_log`、`sys_login_log` 已随 T-ACCESS-164 移除。

#### platform

> **现状（T-ACCESS-165 / T-ACCESS-168，已整体移除）**：本包的字典、通知公告、文件、定时任务迁入项已随 T-ACCESS-165 移除，剩余零消费的 `system_config`（`SystemConfigController`/`SystemConfigAppService*`/`SystemConfig`/`SystemConfigMapper`/DTO）已随 T-ACCESS-168 移除（[重构方案 §11.3](iam-architecture-refactoring-design.md#s11-3-platform-trim)）。`platform` 主代码包已清空并移出架构顶层包集合。下表保留原始迁移映射作历史记录。

| 源 | 目标 | 说明 |
|---|---|---|
| admin.controller：DictController、NoticeController、FileController、JobController、ConfigController | platform.controller | ConfigController（/config）037 退役，033 先随迁；其余 Controller 已随 T-ACCESS-165 删除 |
| permission.controller.SystemConfigController（/api/access/system-config） | platform.controller | 保留入口（§5.3） |
| admin.dto req/resp：Dict 族（DictDataCreateReq/UpdateReq、DictTypeCreateReq、DictDataResp、DictTypeResp）、Notice 族（NoticeCreateReq/UpdateReq、NoticeResp）、File 族（FilePageReq、FileResp）、Job 族（JobCreateReq/UpdateReq、JobLogPageReq、JobResp、JobLogResp）、ConfigUpdateReq、ConfigResp | platform.dto | |
| permission.dto req/resp：SystemConfigGetReq、SystemConfigListReq、SystemConfigReq、SystemConfigResp | platform.dto | |
| admin.service：DictService→**DictAppService**、NoticeService→**NoticeAppService**、FileService→**FileAppService**、JobService→**JobAppService**、ConfigService→**ConfigAppService**（各含 Impl） | platform.service | 改名（§2.5） |
| permission.service.SystemConfigAppService/Impl | platform.service | 保名 |
| admin.service.domain：JobLogDomainService/Impl | platform.service.domain | 业务日志；**JobInvokeDomainService/Impl 归 infrastructure.task（裁决 4）** |
| admin.entity：SysDictType、SysDictData、SysNotice、SysUserNotice、SysFile、SysJob、SysJobLog + 7 Mapper | platform | |
| infrastructure.entity.SystemConfig + infrastructure.mapper.SystemConfigMapper | platform | |
| admin.security.AdminFileFolderRegistrar + application.security.AdminFileFolderRegistrarImpl | platform.service | ADMIN_FILE 文件夹实例惰性登记，file 链 |
| admin.dto.req.IdsReq → **infrastructure.dto**（见 infrastructure 节） | | 跨能力共享 DTO |

表：无（`system_config` 已随 T-ACCESS-168 移除；原 `sys_dict_type`、`sys_dict_data`、`sys_notice`、`sys_user_notice`、`sys_file`、`sys_job`、`sys_job_log` 已随 T-ACCESS-165 移除）。

#### auth

| 源 | 目标 | 说明 |
|---|---|---|
| admin.controller：AdminAuthController（/auth/**）、OAuth2Controller、Oauth2ClientController | auth.controller | |
| admin.dto.auth：CaptchaResp、LoginReq、LoginResp、UserInfoResp、UserMenuResp→menu；admin.dto.oauth2：AuthorizeReq、AuthorizeResp、TokenReq、TokenResp、OAuth2UserInfoResp | auth.dto | UserInfoResp 主入口在 auth（/auth/userinfo），menu/role 查询跨包复用 |
| admin.dto.req：Oauth2ClientCreateReq、Oauth2ClientPageReq、Oauth2ClientUpdateReq；resp：Oauth2ClientResp | auth.dto | |
| admin.service：AuthService→**AuthAppService**、OAuth2Service→**OAuth2AppService**、Oauth2ClientService→**Oauth2ClientAppService**（各含 Impl） | auth.service | 改名（§2.5） |
| admin.service.domain.OAuth2ClientDomainService/Impl | auth.service.domain | |
| admin.entity.SysOauth2Client + Mapper | auth | |
| infrastructure.OAuth2JwtSupport、OAuth2ResourcePathProperties | **infrastructure（留置）** | 被 RequestContextInterceptor 横切消费，非 auth 专属 |

表：`sys_oauth2_client`、`platform_account`（独立平台账号，不归属于任何租户）。

#### tenant

租户注册与运营编排落 `tenant.controller/dto/service`，持久化落 `tenant.service.domain` 与 `tenant.mapper`；门禁协调与修复同属该能力。标准种子函数调用留在 `bootstrap.mapper`，与 Java 固定图一起由开通事务编排。平台专属 API 不进入租户固定图映射。

表：`sys_tenant`（租户注册主数据，无所属 tenant_id）。

#### sync（§2.2）

| 源 | 目标 | 说明 |
|---|---|---|
| permission.controller：AbstractUserSyncController、AbstractRoleSyncController、UserRoleSyncController、ResourceEntitySyncController | sync.controller | 4 组 sync/full-sync 入口（full-sync 为同 Controller 方法） |
| permission.service.domain：SyncTypeGuard、**LocalProjectionGuard**；permission.constant.**LocalProjectionOwner** | sync.guard | 通道级守卫（来源/所有权/白名单通道面）；LocalProjectionGuard 消费面=sync 执行层+管理面，随通道守卫归 sync |
| permission.service.domain.SyncMetadataDomainService/Impl + permission.entity.SyncMetadata + permission.dto.common.SyncVersionRef | sync.metadata（**SyncMetadataMapper → sync.mapper**，§8.1 mapper 子包约定） | 记账设施，全仓仅同步通道消费（实测 4 个执行层 AppServiceImpl） |
| permission.service.sync：SyncAuthVerifier、SyncResultBuilder | sync | |
| permission.service.domain.sync：FullSyncStrategy、SyncContext、SyncMappingsResult、SyncModeStrategy、SyncModeStrategyFactory、SyncResourcesResult、SyncResult | sync.strategy | 同步策略族；执行层（user/role/resource 包内 4 个 XxxSyncAppServiceImpl）跨包调用 |
| permission.util.SyncKeyCodec | sync | sync API 契约键（类 2026-09-14 Q-004 改名 SyncKeyCodecUtil，现居 access.sync） |
| permission.dto.req：AbstractUserFullSyncReq、AbstractUserSyncItem、AbstractUserSyncReq、AbstractUserSyncScope、AbstractRoleFullSyncReq、AbstractRoleSyncItem、AbstractRoleSyncReq、AbstractRoleSyncScope、ResourceEntityFullSyncReq、ResourceEntitySyncItem、ResourceEntitySyncReq、ResourceEntitySyncScope、UserRoleFullSyncReq、UserRoleSyncItem、UserRoleSyncReq、UserRoleSyncScope | sync.dto | 通道契约 DTO 随 Controller；执行层跨包 import（能力→sync 边，§2.2 双向边接受） |

表：`sync_metadata`、`resource_publication_state`（资源 scope 发布代次，T-PERM-071）。

#### engine（§2.3 + 裁决 7）

| 源 | 目标 | 说明 |
|---|---|---|
| permission.service.domain.impl.PermQueryEngine | engine.core | 已随 T-PERM-092 删除（旧执行体；执行主体=engine.executor 三执行器，T-ACCESS-173） |
| permission.service.domain：TypeResolutionService/Impl、ResolveContext、SubjectDomainService/Impl、BatchConditionEvaluator、BatchPermMutexEvaluator | engine.core | 类型解析/主体装载/批量评估器=引擎管线输入面与评估器；ResolveContext 已随 T-PERM-092 删除（新引擎的请求内装载与去重在共享内核 engine.kernel：RunContext/FactStore，T-ACCESS-173） |
| permission.service：PermissionCheckAppService/Impl、PermissionQueryAppService/Impl、PermissionViewAppService/Impl | engine.service | 引擎对外查询编排 |
| permission.controller：PermAuthController、PermissionViewController | engine.controller | check/batch-check/query-resources/query-scopes/interface-admission(-routes/-candidates)/effective-permission-codes（旧 check-interface/interface-snapshot 已随 T-ACCESS-062 删除，合并快照 interface-admission-snapshot 已随 T-ACCESS-181 由两层取代） |
| admin.security.**AdminPermissionValidator** + application.security.**AdminPermissionValidatorImpl** | engine | 门禁门面（消费面横跨全部 admin 能力 Service、写编排与查询；Impl 委托 QueryGate〔T-PERM-089 起〕），裁决 7 |
| admin.security.**AdminOperationCode** + permission.constant.**OperationCodeConstants** + admin.security.**OrgOperationCodeMapper** | engine.constant | 033 两册先随迁，034 合一为单册按资源类型分节（裁决 7） |
| permission.util：PermResultUtils、SnapshotAssembler、PermViewAssembler、ScopeModeSupport、OperationPermissionUtils、RolePermEntryMapper；permission.vo.RolePermEntry | engine.util / engine.vo | SnapshotAssembler 已随 T-ACCESS-062 旧快照协议删除；OperationPermissionUtils 已随 T-ACCESS-172 去位掩码删除（覆盖计算归 `engine.kernel.OperationCatalog`，T-ACCESS-173 起）；操作准入快照装配=InterfaceAdmissionSnapshotAssembler |
| permission.dto.query：PermBatchQuery、PermBatchResult、PermEvalContext、PermQuery、PermResult、PermViewFilter、PermViewResult；permission.dto.resp：AuthCheckResp、BatchAuthCheckResp、CheckInterfaceResp | engine.dto | 查询模型 + check 族响应；四旧 DTO（PermQuery/PermResult/PermBatchQuery/PermBatchResult）已随 T-PERM-092 删除、CheckInterfaceResp 已随 T-ACCESS-062 删除、PermEvalContext 已随 T-ACCESS-175 删除（取代为 `engine.kernel.ConditionEnvironment`），请求/结果模型在 engine.executor（T-ACCESS-173 起） |
| permission.dto.req.**PermissionCheckReq** | —（**删除**） | 实测零消费方（僵尸 DTO，按「无消费即删」政策随 033 清除） |

引擎无自有 mapper；其直读投影/映射表 mapper（共享内核 FactStore→RoleResourcePermissionMapper/ResourceEntityMapper/AbstractRoleMapper，PermissionAdmissionAppServiceImpl→ResourceApiMappingMapper/ServiceConfigMapper 等既有输入面装载形态）属 §8.4 断言显式豁免。`engine.service` 对外查询编排与能力包 DomainService 同层互调为既有形态（`PermissionQueryAppServiceImpl`→`DomainClassifyService`；互斥检测自 T-ACCESS-173 起由共享内核 `engine.kernel` 调用 `PermissionConflictDomainService`，`engine.service` 不再直接调用）；`engine.core` 对能力包 Service/DomainService 的依赖仅限 rule 域条件/冲突评估 DomainService（批量评估器条件四态与互斥评估的既有形态，拆包前同包直调、随本归属清单拆包显式化为 engine.core→rule.service.domain；评估器现由 `engine.kernel` 共享内核消费）；其余能力包的 Service/DomainService 不依赖（对实体/DTO/枚举的跨包 import 与 mapper 直读为既有输入面形态，见 §8.4 豁免 1——非断言对象）。

#### projection（裁决 8）

| 源 | 目标 | 说明 |
|---|---|---|
| permission.service.domain.LocalProjectionDomainService/Impl | projection | 内部事实投影统一门面（user/org/type/condition 四能力投影写路径，菜单不做投影；消费方横跨写编排、管理面与 bootstrap，跨包调用）；同包 ProjectionCleanupDomainService/Impl 承接 USER/ORG/ROLE 投影软删级联清理（T-ACCESS-170） |
| permission.constant.PermConstants | projection | 跨能力共享投影常量（消费面实测含 engine.core、grant/resource/role/user 诸能力与 bootstrap，非仅写编排） |

#### bootstrap（裁决 6）

| 源 | 目标 | 说明 |
|---|---|---|
| application.bootstrap：AccessBootstrapInitializer、TenantBaselineInitializer、PlatformBootstrapProperties、PlatformBootstrapRunner、PlatformBootstrapInitializer、BootstrapGraphDefinition | bootstrap | |
| permission.service.domain.BootstrapSeedWriter + impl.BootstrapSeedWriterImpl | bootstrap | 直读 6 mapper 的固定图种子写入器随包迁入；`bootstrapSeedWriterIsBootstrapOnly` 断言排除集收敛为本包（§8.4） |

#### infrastructure（§2.3 + 裁决 4）

| 源 | 目标 | 说明 |
|---|---|---|
| infrastructure 现有底座：AccessRequestContext、CallerType、JsonbStringTypeHandler、MybatisFlexTenantConfig、MybatisFlexTypeHandlerConfig、OAuth2JwtSupport、OAuth2ResourcePathProperties、RequestContext、RequestContextInterceptor、SecurityAttributes、SignatureVerifier、TenantContextHolder、TimestamptzLocalDateTimeTypeHandler、TreeWriteLockSupport、infrastructure.util.HttpRequestUtils | 原位 | 照旧（SensitiveDataUtils 已随 T-ACCESS-164 删除——唯一消费面为租户审计读取脱敏） |
| permission.config：HeaderSignatureInterceptor、SecurityWebMvcConfig（InternalApiSecretInterceptor 已随 T-PERM-070 删除——ServiceAuthArbiter 取代〔凭证+旧密钥双策略〕；新增 infrastructure.credential 子包承载 service_credential 全链，结构断言零改动；AsyncConfig 已随 T-ACCESS-164 删除——主代码无 @Async 方法） | infrastructure.config | 安全拦截器配置 |
| permission.aop.PermissionChangeAspect + infrastructure.PermissionChange、PermissionChangeContext | infrastructure | 缓存失效横切（事务后广播） |
| permission.cache：PermInvalidationPublisher、PermCacheBoundaryValidator；admin.cache.**AdminCacheCatalog** + permission.cache.**PermCacheCatalog** | infrastructure.cache（039 已合一为单册 **AccessCacheCatalog**，两旧册消亡） | `admin:org-visibility` 同任务归位 `access:org-visibility`；条目 mode/TTL 零改动；Q-006 legacy 别名已随 T-ACCESS-054 过渡窗口关闭删除 |
| permission.util：OperatorContext、OperatorUtil、SecurityUtils、StringUtils、PageUtil、PermissionConstants、TreeBuilder、JsonValidationUtils（T-ACCESS-168 自 audit.util 归位）；permission.util.SecurityEventType、SecurityLogUtil | infrastructure.util | 跨能力通用（Operator 族消费面横跨全部能力与写编排；PermissionConstants 消费面 grant/resource/role/user；TreeBuilder 消费面 role/resource；JsonValidationUtils 消费面 rule/domain/type；SecurityLog/EventType 随拦截器） |
| **任务治理设施（裁决 4）**：admin.service.domain.TaskExecutionDomainService/Impl、JobInvokeDomainService/Impl；admin.config.TaskExecutorConfig；admin.schedule：JobScheduleReconciler、TaskLeaseTakeoverScheduler；infrastructure.entity.SysTaskExecution；infrastructure.task：JobInvocable、TaskExecutionContext；**SysTaskExecutionMapper → infrastructure.mapper**（§8.1 mapper 子包约定） | infrastructure.task（mapper 接口除外） | 唯一消费方=platform job 链（JobAppServiceImpl 跨包调用）；**本行全部迁入对象（含 `SysTaskExecutionMapper` 与 XML）已随 T-ACCESS-165 删除** |
| admin.dto.req.**IdsReq** + permission.dto.req.**EmptyReq** | infrastructure.dto | 跨能力共享 DTO（IdsReq 消费面横跨 platform/user/org 诸能力 Controller 与 Service；EmptyReq 消费面 rule+resource） |
| admin.enums.**AdminErrorCode** + permission.enums.**PermissionErrorCode** | infrastructure.enums.**AccessErrorCode**（038 已合一，两旧类消亡） | 033 两册随迁；038 合一为单册（合类不合号，碰撞三组 ADMIN_/PERM_ 段前缀，编号零重排） |

表：`sys_task_execution`（裁决 4，租约表随任务治理设施归底座；已随 T-ACCESS-165 移除）。

### 8.3 跨域同名类清单与逐组裁决

**（a）access-service 内部同名（搬包后同包冲突——裁决 1 改名消歧）**：

| 简单名 | 副本 | 裁决 |
|---|---|---|
| UserCreateReq | admin.dto.req（/user/create 管理页建档）vs permission.dto.req（abstract-user 同步通道 item） | admin 保名 → user.dto.req；perm 改名 **AbstractUserCreateReq** |
| UserUpdateReq | 同上两副本 | admin 保名；perm 改名 **AbstractUserUpdateReq** |
| UserResp | admin.dto.resp（/user/detail 档案）vs permission.dto.resp（abstract-user API）vs perm-common SDK（第三份，跨模块不冲突） | admin 保名；perm 改名 **AbstractUserResp**；perm-common 副本不动 |

**（b）infrastructure 内部同名（子包隔离即可，无需改名）**：`OperationLog` 注解（infrastructure.aop）与实体（infrastructure.entity）→ 均迁 audit 包后以 `audit.aop` / `audit.entity` 子包分置，Java 全限定名不冲突（实体已随 T-ACCESS-164 删除，现仅存 `audit.aop.OperationLog` 注解）。

**（c）access-service ↔ perm-common 跨模块同名（不冲突，全保名——T-PERM-065 单源纪律维持）**：AuthCheckResp、BatchAuthCheckResp、CheckInterfaceResp、OperationPermissionResp、ResourceResp、RolePermissionItemResp、RolePermissionItemsResp、RoleResp、UserResp（SDK 份）、UserRolesResp（perm-common 份已随 T-PERM-122 删除，仅存 access 侧）、IdsReq、UserRoleListReq；另 common.model.IdReq ↔ perm.common.dto.req.IdReq。搬包后 access 侧进各能力包或 engine（check 族三件见 §8.2 engine 节），跨模块同名互不可见。

**（d）无关项**：common 与 gateway 各一份 GlobalExceptionHandler（跨模块、跨部署单元）。

### 8.4 架构断言重建设计（五测试，能力口径）

**QueryBoundaryArchitectureTest（验收 4 载体）**：断言对象从「admin/permission 两域」改为 13 能力包枚举集合。

1. 能力包类不依赖**其他能力包**的 mapper 包（`..{capA}..` → `..{capB}.mapper..` 全组合禁断、**零容忍**——Q-009 收敛后冻结白名单已退役，见豁免 6 终态注记）。**断言面=mapper 包**：跨能力实体 import（如 grant 侧 import AbstractRole）为既有普遍形态、不禁止——「互不直读 Mapper/实体」的「实体」半句不落断言（architecture §3 / project-rules §8.2 同口径）。负向样例=测试源集夹具 `menu.fixture.BoundaryViolationFixture`（import `role.mapper.UserRoleMapper`，专用 ClassFileImporter 导入自证拒绝能力；DO_NOT_INCLUDE_TESTS 使其不进主扫描面）。
2. 豁免声明（显式白名单，逐条注释依据）：
   - **engine** 直读投影/映射表 mapper（PermissionView/QueryAppServiceImpl→ResourceEntityMapper、PermissionCheckAppServiceImpl→ResourceApiMappingMapper 等既有输入面装载形态）与 `engine.service`→能力包 DomainService 同层调用（DomainClassifyService/PermissionConflictDomainService）——engine 非能力包，mapper 豁免面之外的类依赖走同层通用约束；
   - **projection**（LocalProjectionDomainServiceImpl）直读投影目标表 mapper——投影写路径职责（裁决 8）；同包 ProjectionCleanupDomainServiceImpl 只经各能力 DomainService 读写，不直读 mapper（目标侧足迹回收经 resource 包的 `ResourceDeletionDomainService.recycleResourceFootprint`，T-ACCESS-178）；
   - **sync.metadata** 记账数据访问以 SyncMetadataDomainService 封装为主；ResourceEntitySyncAppServiceImpl 存量同时直读 SyncMetadataMapper 一处（033 机械保留，白名单登记）；
   - **bootstrap**（BootstrapSeedWriterImpl）直读 6 mapper——既有豁免，由 bootstrapSeedWriterIsBootstrapOnly 断言单独锁定；
   - **QueryMapper XML 直读跨能力表**（UserMenuQueryMapper.xml 读 sys_user_org 等）是 XML 面非 Java 类依赖，不属本断言；XML 语义由 QueryMapperXmlContractTest 继续 lock。
   - **存量跨能力 mapper 引用冻结集合（裁决 9，2026-09-13 拍板；2026-09-15 已全量收敛退役——下表为冻结期历史基线，现行断言零容忍无白名单）**：存量代码既有 DomainService/AppService 直读他实体 mapper 共 **19 类 30 边**，闭合清单如下（033 落地时在测试内按目标包类名逐行落 ArchUnit `ignoreDependency` 白名单，断言锁「**不得新增**」；存量收敛改走对方 DomainService 封装不在融合计划内，docs/pending-problems.md Q-009 登记，**该问题已于 2026-09-15 收敛**）：

     | 消费方（目标包.类） | 直读的其他能力包 mapper |
     |---|---|
     | grant.PermissionGrantAppServiceImpl | role.AbstractRoleMapper、rule.PermissionConditionMapper、type.OperationPermissionMapper、resource.ResourceEntityMapper |
     | grant.PermissionGrantPlanDomainServiceImpl | domain.DomainConfigMapper、rule.PermissionConditionMapper、type.OperationPermissionMapper、resource.ResourceEntityMapper |
     | grant.PermissionGrantDomainServiceImpl | type.OperationPermissionMapper、type.TypeDefinitionMapper |
     | grant.GrantOriginDomainServiceImpl | role.AbstractRoleMapper、type.OperationPermissionMapper |
     | user.UserManageAppServiceImpl | role.AbstractRoleMapper、role.UserRoleMapper |
     | user.UserServiceImpl（迁移后 UserAppServiceImpl） | org.SysUserOrgMapper |
     | user.BatchAdminUserProjectionWriter | role.UserRoleMapper、resource.ResourceEntityMapper |
     | role.UserRoleProjectionWriter | user.AbstractUserMapper |
     | menu.UserMenuQueryServiceImpl（迁移后 UserMenuQueryAppServiceImpl） | role.UserRoleQueryMapper |
     | domain.DomainClassifyServiceImpl | type.TypeDefinitionMapper |
     | type.TypeDefinitionAppServiceImpl | grant.RoleResourcePermissionMapper、resource.ResourceApiMappingMapper |
     | type.ResourceTypeOwnershipGuard | resource.ServiceConfigMapper |
     | resource.ResourceManageAppServiceImpl | grant.RoleResourcePermissionMapper |
     | resource.ResourceEntityDomainServiceImpl | grant.RoleResourcePermissionMapper |
     | resource.DependencyAppServiceImpl | type.OperationPermissionMapper |
     | rule.ConditionAppServiceImpl | grant.RoleResourcePermissionMapper |
     | rule.PermissionConditionDomainServiceImpl | grant.RoleResourcePermissionMapper |
     | rule.ConflictRuleAppServiceImpl | role.AbstractRoleMapper（内联 FQCN） |
     | rule.PermissionConflictDomainServiceImpl | type.OperationPermissionMapper |

     > **收敛进度（Q-009 转出，[capability-mapper-convergence-plan](../archive/2026-09-15/capability-mapper-convergence-plan.md)，已归档）**：上表为 2026-09-13 冻结基线（19 类 30 边）。批次①（T-ACCESS-043，2026-09-15）收敛 9 边——ResourceEntityDomainServiceImpl→grant（死注入删除）、PermissionGrantAppServiceImpl→role+resource、PermissionGrantPlanDomainServiceImpl→resource、GrantOriginDomainServiceImpl→role、UserManageAppServiceImpl→role.AbstractRoleMapper、UserAppServiceImpl→org、UserRoleProjectionWriter→user、ConflictRuleAppServiceImpl→role；批次②（T-ACCESS-044，2026-09-15）收敛 6 边——TypeDefinitionAppServiceImpl→grant、ResourceManageAppServiceImpl→grant、ConditionAppServiceImpl→grant、PermissionConditionDomainServiceImpl→grant（E8 同事务写后读经新 `RoleResourcePermissionDomainService` 无缓存直读保持）、PermissionGrantAppServiceImpl→rule、PermissionGrantPlanDomainServiceImpl→rule（`PermissionConditionDomainService` 新增三读，禁复用 loadRules 缓存路径）。批次③（T-ACCESS-045，2026-09-15）收敛 11 边——grant 三类 5 边（App/Plan 操作读走 `OperationPermissionDomainService.selectByTenantAndResourceTypes` 按类型集合读取——T-PERM-125 起，原全租户读取方法 `selectAllOperationsByTenant` 与 20008/20005 区分退役、GrantDom 双点含刻意缓存回避面、Origin IN 形态）、Plan→domain（SUB_PERM 走 `DomainConfigDomainService`）、Dependency→type、PermissionConflict 两处逐类型循环合并单 IN、DomainClassify→type（`TypeDefinitionDomainService`）、TypeDefinitionApp→resource.ApiMapping、OwnershipGuard→resource.ServiceConfig（`ServiceConfigDomainService`）。批次④（T-ACCESS-046，2026-09-15）收敛末 4 边——UserManageAppServiceImpl 5 读 4 写与 BatchAdminUserProjectionWriter 删除级联改走 `SubjectDomainService` user_role 原始行层（无缓存档与 effectiveRoles 缓存档同服务两档一致性）、投影 writer 资源读写改走 `ResourceEntityDomainService` 投影轨方法（code_type=default 语义保持）、UserMenuQueryAppServiceImpl 投影读改走 `SubjectDomainService.selectUserRoleProjections` 无门禁版。**至此 30 边全量收敛，FROZEN_WHITELIST 清空退役，断言改零容忍绝对禁断，负向自证改测试源集夹具形态；上表冻结为历史基线仅作追溯。**

     **采集口径（写死）**：字节码级依赖形态全采集（import 行 + 内联 FQCN 字段声明，同 ArchUnit 字节码分析口径）——禁用单 import 行扫描（内联 FQCN 形态实证存在于 ConflictRuleAppServiceImpl 等）；引擎（engine）/projection/bootstrap/sync 记账（含 ResourceEntitySyncAppServiceImpl→sync.mapper 直读一处，豁免 3 登记）不在此表（非能力包源集或另有豁免）。
3. 原「query 包」五条规则（admin/permission mapper 互禁、application 非 query 禁 mapper、query mapper 只读前缀、query 包不依赖域实体/Mapper）中：前三条随包结构消失（application 解散），只读前缀规则改为「QueryMapper（**按类名 `*QueryMapper` 匹配**，非整包——避免误杀同包写 Mapper）接口方法 select/count/list 前缀」继续生效。
4. **落位兜底断言（外评补充，033 落地）**：全部主源码类必须落在 18 顶层包（`..access..` 下类 `resideInAnyPackage(..access.auth.., ..access.user.., …, ..access.infrastructure..)` 全枚举；根包唯一例外=启动类 `AccessServiceApplication`——断言精确豁免该类，并反向锁根包仅允许它存在）——防漏行类静默残留旧包；负向样例：类残留 `..access.admin..` → 拒绝。

**AccessServiceArchitectureTest**：现行 admin↔permission 互不依赖族（adminShouldNotDependOnPermission / adminServiceImplShouldNotDependOnPermission / permissionShouldNotDependOnAdmin / applicationMayDependOnBothDomains 四条）**删除**——能力口径允许 AppService/DomainService 同层跨能力依赖（project-rules §8.2、设计 §2.4）。保留并重判：

1. Mapper 数据边界与 QueryBoundary 同源（同断言两处引用同一规则文本；实体面不禁，§8.4 规则 1 口径）；
2. `bootstrapSeedWriterIsBootstrapOnly`：排除集由「application.bootstrap + permission.service.domain.impl + architecture」重判为「**bootstrap 包** + architecture 测试包」（裁决 6 使排除集收敛单包）；
3. 现行规则对非实现类的排除细节（`..admin.controller..` 排除、enums 排除等）在能力口径下逐条核对后随包集合重写——能力包间实现类依赖已放开，排除细节仅保留在 Mapper 边界与 bootstrap 断言内。

每条重建规则附负向样例自证仍能拒绝违规（033 落地时以 ArchUnit 违规注入验证）。

**AppServiceOperationLogCoverageTest**（T-ACCESS-164 起改写为平台审计标注守卫，双向锁）：① 三个平台写入口（`TenantAppServiceImpl`/`PlatformAccountAppServiceImpl`/`PlatformAuthAppServiceImpl`）的公开方法要么标注 `@OperationLog`（action 为大写事件码、targetType 取 `sys_tenant`/`platform_account`、targetId 为合法 SpEL），要么登记为非写方法（登录/读/登出）且登记项无死条目；② base 包内其他主代码类（排除嵌套类与 test-classes 下的测试类，排除方式与 `HttpApiPathSnapshotTest#controllerClasses()` 同款）的方法零标注，扫描面自证覆盖租户写 AppService 且不含测试类。融合期（033）的旧口径——扫描包由三域 4 包改为 13 能力包 `service.impl` 包集合、覆盖下限自证由 `>= 40` 改为逐能力包断言、module 三值化、`KNOWN_TABLE_NAMES` 权威表清单、targetType 例外清单——随租户审计移除一并作废，仅作历史追溯。

**HttpApiPathSnapshotTest**：路径快照（EXPECTED_PATHS）**零变化**——URL 两风格维持（§6、Q-001）；签名快照（EXPECTED_SIGNATURES）因包名与裁决 1 改名**全量机械重生成**（`access.permission.dto.req.UserCreateReq` → `access.user.dto.req.AbstractUserCreateReq` 等），`normalize()` 剥离规则不变。迁移验收纪律：路径集合 diff 必须为空，任何路径增删即迁移引入契约漂移、禁止。RETIRED_PATHS 清单不变；037 执行时增补 `/config/*` 四条。

**QueryMapperXmlContractTest**：query XML 位于 `resources/mapper/{org,menu,role}/`。按 XML statement 检查只读、显式 tenant_id、非分页无 LIMIT、显式投影与 UserRoleProjection 有效期/LEFT JOIN；通过 MyBatis 实际生成空/null 集合 SQL 验证本语句守卫。原分页 selectFunctionalRoles 已随角色列表入口退役。真实租户隔离、有效期等值边界、缺失/异租户/软删关联保留关系行以及集合行为由 QueryMapperPgIT 保护（T-ACCESS-074）。

### 8.5 实施顺序与回归口径

1. **T-ACCESS-033（单任务，纯机械）**：按 §8.2 映射表搬包 + import 更新 + 改名面（admin 14 对 Service→AppService、QueryService 三对、perm 用户 DTO 三组）+ 僵尸 DTO 三件删除（PermissionCheckReq、BatchResultResp、OperationDetailReq）+ 五测试重建（含冻结白名单落地）+ XML 迁移。禁止任何业务逻辑改动；契约测试与双实例验收纪律沿用 T-ACCESS-001~012 剧本。
2. 每步验证序：全量编译 → 单测轨道（`-DskipTestcontainers=true`）→ 全量回归（`-T 1C` 含 E2E，收口形态）。
3. 033 完成后按计划「建议执行顺序」推进 040 契约深合一 → 034/035/036/037/038 并行 → 039（034 后）→ 041 收尾；各任务回归口径以各自任务卡为准。

## 9. 定案修订对照

| 既有定案 | 处置 |
|---|---|
| access-service-architecture §1.2「本阶段不把两个领域立即完全扁平化」/ §11 演进方向 | 本文件承接启用（演进方向立项） |
| access-service-architecture §3 模块边界（admin/permission 包、application 唯一跨域写编排层） | 重写为能力包口径（T-ACCESS-032） |
| access-service-architecture §9 错误码两域分立、不得重编号 | 字面保持（分段 + 不重编号）；枚举面已合一为单册 AccessErrorCode（T-ACCESS-038 落地） |
| dual-layer-cache-framework skill「Catalog 设计规范」 | 模块级单册口径维持（access-service=AccessCacheCatalog、Gateway=GatewayCacheCatalog）；条目 mode/TTL 与快照链路 6 条安全边界判据零改动（T-ACCESS-039 落地） |
| project-rules §8.2 跨域 Mapper 边界 + `QueryBoundaryArchitectureTest` | 以能力为对象重建（T-ACCESS-032 设计、T-ACCESS-033 落地） |
| access-service-architecture §5.2 管理事实表与权限计算表不强行合并 | **维持，无修订** |
| 2026-09-12 T-PERM-065 admin Req DTO 不换绑 | **维持，无修订**（实质口径随 T-ACCESS-041 改述为「管理面家族同名 `IdsReq`/`UserRoleListReq` 合法独立形态」） |
| project-rules §1.2「管理域和权限域枚举不得合并」互斥句 | 已随 T-ACCESS-038 单册落地废止，T-ACCESS-041 承接改写（单册 AccessErrorCode + 服务级册制表述） |
| 规则/skills/AGENTS/adopted 设计的 admin/permission 域现行结构叙事 | T-ACCESS-041 全量清扫，替换词汇=管理面/权限面（[历史定案原文](../archive/2026-09-26/decision-registry-before.md) 2026-09-14 行）；带日期历史句与「原 X 域」出处注记保留 |
