# 外部业务服务 sync / full-sync 运维手册（runbook）

> 适用对象：接入 AccessMesh 的**外部业务服务**（如 hr-service、bi-service）的同步运维人员与平台管理员。
> 契约权威：`docs/design/access-service-api-contract.md`（契约总册）§19.1~§19.11（正文依赖含 §19.7 scope 维度、§19.9 syncTypes 白名单、§19.11 已应用状态查询——2026-10-06 逐任务评审修正旧范围行）；安全边界：`docs/design/access-service-architecture.md` §6.2。
> 产出任务：T-PERM-021 F1.e（2026-09-12）。内部 admin→permission full-sync 编排已随 T-ACCESS-005 删除——管理事实由 access.application 同事务本地投影维护，**不经本手册任何接口**。

## 1. 通道总览与选择

| 通道 | 接口 | 用途 | 语义 |
|---|---|---|---|
| 资源实体逐条 | `POST /api/access/resource-entity/sync` | 外部对象 ↔ 自有资源类型实例（UPSERT/DISABLE/DELETE） | 幂等单条 |
| 资源实体全量 | `POST /api/access/resource-entity/full-sync` | scope 内全量校准 | 补缺失 + 清多余 |
| 主体/角色/成员逐条 | `POST /api/access/abstract-user/sync`、`abstract-role/sync`、`user-role/sync` | 主体/角色 UPSERT/DISABLE/DELETE、成员 BIND/UNBIND | 幂等单条 |
| 主体/角色/成员全量 | 对应 `/full-sync` | scope 内全量校准 | 补缺失 + 清多余 |
| 服务接口清单 | `POST /api/access/service-config/sync-v2`（契约 §19.8） | API 清单登记（service-config 声明通道，每条接口必填业务操作要求；旧 /sync 已随 T-ACCESS-062 删除） | 全量替换 |

**选择规则**：常态增量事件 → 逐条 `sync`；对账/初始化/源侧发生过批量修复 → `full-sync`（单请求 = scope 内完整事实声明，**缺失即删除**）。只有协议允许的独立 scope 才能分别调用，例如互不重叠的角色树根；不得把同一 scope 的完整清单切成多次 FULL（后一次会删除前一次的缺失项）。

### 1.1 规模与分批纪律

full-sync `items` 维持完整快照豁免，不套用查询的 1000 或分页的 200 上限；服务端没有异步作业/进度接口，也没有“分片 FULL 合并”协议。源端先完成一致快照采集，再发布一次完整清单。资源 FULL 的 publicationGeneration 与完整快照绑定，不用当前时间临时换号重试。

- 例如某服务某资源类型有 10 万条事实：不能拆成十次同 scope 的 1 万条 FULL；每次都把另外 9 万条当作缺失。若只是新增/变更，可分批调单条 sync；需要校准删除时仍须发送完整 FULL。
- 仅按既有协议维度划分真正独立、互不重叠的 scope；资源通道为服务+类型，主体为主体类型，角色/成员按契约树根范围。不要为规避请求大小临时改 sourceService 或虚构类型。
- 首次大规模对接在隔离环境记录请求字节数、对象数、总耗时、数据库事务/连接占用和应用内存峰值；本仓 heavy 用例是特定参数边界证据，不承诺任意部署的“10 万条耗时”。据实对齐入口代理、网关、调用方与服务超时/请求体限制。
- 超时或断连表示结果未知，不能直接判失败，也不能发布空清单。保留原请求、原版本/代次、requestId 与响应明细；核对已应用状态（§19.11 `/sync-status/list` 查询面，2026-10-06 逐任务评审补回链），按 §4 原样重试。不要仅把业务请求超时无限加大，仍须限定单 scope 容量与并发发布数。
- **单次条目数的技术边界**（T-PERM-117 核查，2026-11-30）：数据库驱动限制单条语句最多 65,535 个绑定参数。主体、角色、成员三个通道的全量同步在预载阶段有未分批的 `IN (...)` 查询，条目数或被清理的缺失行数超过边界时，整个请求以技术异常回滚，零行落库，重试结果相同。各通道的边界不同，不要把任何一个数字当作保证值：主体通道请求里不同的外部 ID 不超过 65,533 个；角色通道不超过 65,531 个（版本账本预载的固定参数更多）；成员通道对主体、角色、关系三类外部 ID 的解析查询各有上限，关系预载按已解析的内部 ID 三类之和计算。三个通道被清理的缺失行数同样受软删语句的参数上限约束。由于同一 scope 不能拆片，超过边界的类型当前无法做全量校准。资源通道对条目、父节点与缺失行都已分批，只有类型值与编码类型两个小集合不分批；65540 行的用例只覆盖空清单清理，不覆盖大批量条目的预载。首次大规模对接按上一条在隔离环境用完整快照试跑。
- **执行期间的排队**（同上）：主体、角色、成员通道的全量同步从取锁到提交一直持有租户级主体锁，角色与成员通道还同时持有角色树锁。同租户的这些写请求会排队：管理页面的用户增改启停、成员分配、角色成员分配、角色编辑与删除，以及这些通道的单条同步。等待时长取决于到达时同步还剩多少时间，以及前面排队的请求。排队分两种：等主体锁的请求会一直等到锁释放——页面请求 10 秒超时不会自动取消服务端事务，同步结束后它仍会执行并提交，最终结果须回页面核对，例如创建用户超时后重试会提示用户名已存在，初始密码需要重置；等树写锁的请求有等待上限 `accessmesh.lock.wait-timeout`（默认 8 秒，按每把锁各计），单把锁等待耗尽时返回 HTTP 409 + `11114`（数据正在被其他请求处理，请稍后重试），本次不写入任何数据，稍后重试即可（T-ACCESS-166）。等待按每把锁各计：组织新建/修改/删除依次取 3 把树锁，角色同步的删除与角色删除取 2 把，类型定义删除取 1～2 把，最坏累计等待 24 秒或 16 秒；这类请求可能在页面 10 秒超时之后才取到锁并提交，结果同样须回页面核对。全量同步安排在低峰执行，执行期间避免这些写操作。量级参考（本机容器实测）：主体 5 千条约 12 秒，1 万条 20–50 秒；各环境按上一条自行记录。排查排队时可按 `requestId` 检索锁耗时日志（`Transaction lock wait` / `Transaction lock hold`，等待或持锁达到阈值时为 WARN）。

### 1.2 离职与删除后的校准

外部主体 DELETE（及主体 full-sync 缺失清理）与经管理入口删除外部主体同一业务结果（T-ACCESS-171）：主体行软删时，它的全部 `user_role` 成员关系行同事务软删（不论由哪个来源写入，含人工分配），经管理入口建立的 USER 投影行与指向它的授权行一并回收，不需要先对成员通道逐条 UNBIND，也不会留下旧成员关系行。共享角色上的授权属于角色，不因一个用户离职而删除。主体 full-sync 只校准主体本身，不能代替成员校准；成员 full-sync 只清本 source/scope 账本拥有的缺失绑定，人工维护或其他来源的绑定不会被该成员 FULL 代删。

外部角色 DELETE（及角色 full-sync 缺失清理）的清理内容与经管理入口删除角色一致（T-ACCESS-171）：角色行软删时，它持有的授权行（MANUAL/AUTO_DEP/授权根按生命周期）、指向它的全部 `user_role` 成员关系行、经管理入口建立的 ROLE 投影行与指向该投影行的授权行同事务回收，角色关联的成员行不需要再由成员通道清理。以上都是带删除标记的软删，不是物理清空；停用（`DISABLE`）只改角色状态，不清理关联行。

单条角色 DELETE 的目标角色下仍有子角色时被拒绝（`retryClass=DEPENDENCY_MISSING`、reason=`CHILDREN_EXIST`，不消耗版本）：先删子角色，或先把子角色迁到其他父角色下，再按同一版本重发 DELETE。全量校准不做这项拦截：清单里漏了父角色却保留了引用它的子角色时，子角色先被应用、父角色随后被删，子角色在管理面再编辑会报「父资源投影缺失」，须由来源方修正清单后迁移该子角色，或先在管理面把它移到其他父角色或根下。

已软删的主体、角色再次 UPSERT，按当前有效行查询可能创建新的主体/角色 ID；不会靠相同 externalId 自动恢复旧 ID 上的绑定，角色旧 ID 上已回收的授权也不会回来。恢复时按源事实重推主体或角色，再通过独立成员通道恢复期望绑定（角色还需重新授权），核对最终权限；禁止直改删除标记来绕过同步版本与来源归属。

## 2. 触发前置检查清单

- [ ] **类型声明**（资源实体通道）：目标 `resourceTypeCode` 已经 `type-definition/create` 建为自有类型，且 `managedMode=SYNC`、`syncSourceService=<本服务>`（类型定义接口的顶层字段，持久化于 `type_definition.managed_mode`/`sync_source_service` 列）。门禁不满足一律 `SECURITY_DENIED`/`RESOURCE_TYPE_OWNERSHIP_DENIED`（类型不存在同码 fail-closed，真实原因只在服务端日志）。事实链路六类型 `USER/ORG/MENU/ROLE/TYPE_DEFINITION/CONDITION` 为 access-service 内部独占，外部一律入口拒绝。
- [ ] **主体/角色/成员通道**：`subjectTypeCode`/`roleTypeCode`/`sourceType` 均为本服务自有类型，且命中 service-config `extra.syncTypes` 三维白名单（subjectTypeCodes/roleTypeCodes/sourceTypes）；保留键 `LOCAL_USER`、`ORG|POSITION`、`SYS_USER_ORG` 一律 20045 拒绝。角色同步的 `roleTypeCode` 只能是自定义类型：预置 `BASIC_ROLE`、`PERSONAL` 入口 20022 拒绝，白名单声明不生效；成员关系同步绑定 `BASIC_ROLE` 属于例外，白名单声明后放行，绑定 `PERSONAL` 拒绝（契约 §10.6）。角色同步的父角色类型须与角色自身类型一致，跨类型父边按 `NON_RETRYABLE`/`PARENT_TYPE_MISMATCH` 返回、不推进版本。
- [ ] **服务注册与凭证**：本服务在 service_config 注册、未软删、`status=1` 启用；服务凭证已配置并生效（身份由凭证行派生，`sourceService` 必须与凭证所属服务一致，不匹配 `SECURITY_DENIED`；自报 `X-Service-Code`/`X-Tenant-Id` 头不参与判定）。服务停用/注销 = 四个同步通道一起断。
- [ ] **scope 规划**（full-sync）：明确 `scope`（资源实体=`sourceService+resourceTypeCode`；主体=`subjectTypeCode`；角色=`roleTypeCode+treeRootExternalId`；成员=`sourceType+roleTypeCode+treeRootExternalId`）。scope 是删除边界——**请求中缺失的同步事实会被软删/解绑**。
- [ ] **租户备份**：full-sync 前对目标租户 `resource_entity`/`abstract_user`/`abstract_role`/`user_role` 做快照或备份（见 §6 回滚）。

## 3. 执行步骤

1. 逐条 sync：按事件顺序发送；同幂等键乱序到达由服务端 `sync_metadata` 版本原子比较兜底（旧版本 no-op，见 §4）。
2. full-sync：构造单请求完整事实清单（含每个 item 的 `syncVersion`）。父边限同类型（T-PERM-068）：`parentResourceTypeCode` 缺省即按 item/scope 类型解析（同步同类型树只需传 `parentResourceCode`），**显式传异类型会被 `NON_RETRYABLE`/`PARENT_TYPE_MISMATCH` 拒绝**——不要为「不同类型的父」补传该字段；仅 `parentCodeType≠default` 时需显式传 codeType。父字段组仅 UPSERT 生效（DISABLE/DELETE 忽略父字段）；单条 DELETE 在存在有效子资源时返回 `DEPENDENCY_MISSING`/`CHILDREN_EXIST`（先删子再重发父，同版本重发自愈）；角色通道同款，目标角色仍有子角色时同样返回 `CHILDREN_EXIST`（先删子角色或先把子角色迁走，再重发父）。
3. 解析响应：先检查 HTTP 状态与信封 code；参数校验、保留键/本地投影不可变 20045 及技术异常走请求级错误信封，不能假定 data 存在。正常返回同步结果的信封为 `code=200`，再检查 `data.accepted`、`data.stale`、`retryClass` 和 FULL 明细，200 不代表所有项成功。
4. full-sync 逐 item 核对 `data.detail.itemResults`（businessKey 级明细）；sync 接口 `data.detail=null`，只看顶层。
5. 对 `RETRYABLE`/`DEPENDENCY_MISSING` 项按 §4 表重发；对 `NON_RETRYABLE` 项修正请求或源数据后重发——环路/互斥/依赖类拒绝不推进同步版本，修正后同版本重发不会被 STALE 挡；推进 `syncVersion` 作为新事件发送是可选保险（便于区分修复轮次）。

资源同步还须遵守范围发布顺序（契约 §19.2.1）：

- 资源 FULL 必填 `publicationGeneration`，由源侧在一致快照切点分配并绑定完整快照；范围为 tenant + sourceService + resourceType。逐项 syncVersion 不能替代该范围代次，SDK 不得临时取当前时间或给旧快照换号。
- 混用 FULL 的 scope 中，增量也须带源侧可比较的代次。首次切换前一次性排空旧客户端并升级该 scope 的全部写者；此后可并发 FULL/增量，不需要每次暂停源变更。未切换且仅用增量的 scope 可保留旧协议；切换成功后无代次请求拒绝。
- 重试同一 FULL 必须保留原代次和完整快照。部分失败会推进范围屏障，原请求可重试失败项；若期间已有更高代次成功，旧重试返回 `PUBLICATION_GENERATION_STALE`，应重新采集完整快照并分配新代次。修改清单内容需要新的发布，不能沿用旧代次。
- 明确完整空 `items=[]` 可以清理本同步范围；缺失/null items 非法。读取失败、分页未完成或 Provider 异常必须停止发布，不能转换为空数组。其他类型、服务及无本 scope 同步账本的资源不在清理范围。

## 4. 响应分类与重试决策表

| retryClass | 含义 | 重试策略 |
|---|---|---|
| `RETRYABLE` | 瞬时失败（部分失败时顶层 `FULL_SYNC_PARTIAL_FAILURE`） | 指数退避重发**原请求**（同版本原样重发不会被 STALE 挡） |
| `DEPENDENCY_MISSING` | 父资源/关联角色不存在（依赖与判环先于版本写入，不推进版本）；资源 DELETE 命中有效子资源（`CHILDREN_EXIST`，T-PERM-068）、角色 DELETE 命中有效子角色（T-ACCESS-171） | 短退避重发原请求；持续失败先补齐依赖侧 sync；`CHILDREN_EXIST` 先删子资源或子角色（角色也可先迁走子角色）再重发父（同版本重发自愈） |
| `STALE_VERSION` | 旧版本 no-op（唯一 `accepted=true` 的失败：`applied=false, stale=true`） | **不重试**——服务端已持更新事实，调度器置 SUCCESS |
| `NON_RETRYABLE` | 参数/结构错误：父环路 `RESOURCE_PARENT_INVALID`、跨类型父边 `PARENT_TYPE_MISMATCH`（父类型码 ≠ item/scope 类型，修正源数据）、成员关系互斥 `ROLE_MUTEX_CONFLICT` 等返回同步结果的业务拒绝 | 不盲目重试；修正请求/源数据后重发（此类拒绝不推进同步版本，同版本重发不会被 STALE 挡；推进版本作新事件为可选保险） |
| `SECURITY_DENIED` | 服务身份不匹配 / 类型所有权门禁拒绝 / 白名单未命中 / 未注册停用 | **先排根因再动**：核对类型声明、syncTypes 白名单、服务注册状态；排除配置前重发只会继续被拒 |

请求级错误（例如参数校验 HTTP 400、保留键/本地投影不可变信封 20045、技术异常）不映射为某个 item 的 retryClass。修正请求级业务错误后重发；技术异常按整批回滚处理，恢复服务后重发原请求。

资源发布顺序拒绝需单独识别 reason：`PUBLICATION_GENERATION_STALE` 表示范围或逐键发布已过期；`PUBLICATION_GENERATION_CONFLICT` 表示同代次内容不同；`PUBLICATION_GENERATION_REQUIRED/INVALID` 表示代次缺失或非法。`SYNC_VERSION_CONFLICT` 表示 FULL 项版本更旧，或相等版本要求改变有效事实。不要把这些情况按瞬时故障反复重试；新发布须重新取得源事实与合法代次。资源 FULL 的缺失/null/空白代次在 HTTP 校验阶段即返回 400。

### 4.1 类型所有权与身份拒绝定位

统一拒绝原因不对调用方泄露具体内部状态，词表口径保持既有（运维手册不自设新词）。按以下顺序排查；不能用反复尝试不同租户/类型枚举内部信息。

| 观察值 | 检查项 | 修复位置 |
|---|---|---|
| HTTP 401/403，尚无 SyncResult | 凭证 ID/secret、停用/过期、端点是否在 M2M 白名单；身份由凭证派生 | 凭证管理与接入配置；不补自报租户头 |
| SECURITY_DENIED + SOURCE_SERVICE_MISMATCH（四通道同措辞：sourceService mismatch with credential-derived service identity） | 请求 sourceService 与凭证所属服务是否一致 | 请求与服务凭证配对；自报 X-Service-Code/X-Tenant-Id 头不参与判定（2026-10-06 role 侧旧文本已对齐 user 侧，不再提及该头） |
| SECURITY_DENIED + SERVICE_TYPE_NOT_ALLOWED | 服务是否注册/启用；extra.syncTypes 的 subjectTypeCodes/roleTypeCodes/sourceTypes 是否包含本次写入类型 | 服务配置白名单；资源类型不走这三维白名单 |
| SECURITY_DENIED + RESOURCE_TYPE_OWNERSHIP_DENIED | 目标类型是否存在；有效 `managedMode` 是否 SYNC；syncSourceService 是否等于已验证服务；服务是否注册/启用 | 类型定义与服务配置。缺失/损坏的所有权声明按 MANAGED 对外拒绝；具体分支由平台按 requestId 查内部日志 |
| 信封 20045 | LOCAL_USER、ORG/POSITION、SYS_USER_ORG 或内部来源/本地投影保护 | 调整同步对象为自有类型；不重试侵入平台事实 |
| 管理写入 20055 / 声明变更 20056 | SYNC 类型管理面只读 / 已有资源或系统类型禁止变更声明 | 由所属来源维护；不要通过改声明绕过保护 |

## 5. 验收检查

- [ ] `detail.appliedCount + staleCount + failedCount = items 总数`，`deactivatedCount` 与预期的「源侧已删对象数」一致。
- [ ] 抽查 `sync_metadata`（`source_service/scope_key/sync_key_hash/last_sync_occurred_at/last_sync_sequence_no`）与源侧最新事件版本一致。
- [ ] 资源范围抽查 `resource_publication_state` 的最大代次、最近 FULL 代次/hash/status，以及逐键 `sync_metadata.last_publication_generation/hash`；部分失败不得被记录为全部成功。
- [ ] 管理面对应查询（资源树 / 主体 / 角色 / 成员关系）所见与源侧一致；被 full-sync 清理的对象在管理面已消失（软删）或成员已解绑。
- [ ] 鉴权面冒烟：依赖该批事实的授权判定（或网关接口检查）符合预期。

## 6. 回滚与误删恢复

- **full-sync 不可直接回滚**（删除语义是声明式结果，无事务级逆操作）。恢复手段 = 反向补数据：从备份/源系统导出被误删对象，按逐条 `sync`（UPSERT）重新写入，**syncVersion 必须严格大于历史最高序**（相等版本为 STALE，不会重建事实）。
- 误删影响面：full-sync 只清理 `sync_metadata` 命中 scope 的同步事实，不触碰 MANUAL 管理面数据与其他通道（`service-config/sync-v2` 是独立 ownership 通道）——恢复时同样只影响本 scope。
- `DISABLE`/`DELETE` 单条误操作：以新的 UPSERT + 更高版本覆盖恢复（按当前通道的业务键 upsert，不承诺复用旧内部 ID；主体与成员分开恢复，见 §1.2）。

资源 scope 已切换发布顺序时，以上恢复还必须携带源侧新分配的更高代次；不得回退或删除发布屏障来复用旧请求。

## 7. 常见故障与处置

| 现象 | 根因方向 | 处置 |
|---|---|---|
| 全量 `SECURITY_DENIED`/`RESOURCE_TYPE_OWNERSHIP_DENIED` | 类型未声明 SYNC / 声明来源非本服务 / 类型不存在 / 服务未注册或停用 | 核对 type-definition extra 与 service_config；修配置后原请求重发 |
| `DEPENDENCY_MISSING` 长期不消 | 父资源/关联角色从未同步 | 先对依赖侧跑 sync/full-sync，再重发 |
| 明明有新数据却 `stale=true` | 调用方时钟回拨或序号生成器重置，`syncVersion` 不单调 | 修版本源；以更高 `sequenceNo` 重发 |
| 成员 BIND `NON_RETRYABLE` + `ROLE_MUTEX_CONFLICT` | 目标用户已持互斥角色（T-PERM-063/064 授权时校验） | 业务侧解绑互斥角色后再发；这不是平台故障 |
| 批量 `RETRYABLE` 持续失败 | access-service 或存储异常 | 查服务端日志与健康端点，恢复后原请求重发（幂等安全） |
| NON_RETRYABLE 永久放弃的后果 | 该事实在平台内**永久缺失**（如新员工 UPSERT 失败 → 该员工所有鉴权拒绝） | 放弃前必须确认影响并留档；恢复=修正后推进版本重发 |

## 8. 已消费失败版本的定点恢复（T-PERM-074）

代码修复只保证后续失败不记账，不会自动识别或清理旧错误账本。`target_id IS NULL`、事实不存在或 `target_status` 不一致只能筛选候选，不能证明某版本失败：合法 DELETE/UNBIND、本地后续删除也会出现类似形态。

1. 从源侧发布记录与失败响应确认完整身份：tenant、entity_kind、source_service、scope_key、business_key、失败的 occurredAt/sequenceNo；保存对应 metadata 行及事实快照。确认没有更新版本成功、没有后续合法解绑/删除，也没有其他来源接管。
2. 停止该范围的同步和管理写入，清空在途请求后，在数据库事务内锁定目标 metadata 与仍存在的事实行；逐个复核期望版本和上述完整身份，任何不符即回滚，不能自动覆盖。
3. 有可核验的最后成功快照时，恢复该键的原版本、target_id、target_status 与对应事实的一致状态；若可证明失败发生在首次应用且从未写入事实，仅删除这一条错误 metadata，随后重发原请求。不得只凭缺失事实删除版本基线，也不得批量按空 target_id 清账。
4. 无法证明最后成功状态时不回退账本；继续核对源侧记录。若源侧决定重新发布当前真实事实，由源侧按正常版本生成规则产生新事件，不在平台或 SDK 临时捏造版本。
5. 恢复事务提交后重发已核验的原请求，核对事实、版本、归属和授权效果。保留操作前后快照与调用响应（租户侧审计记录已随 T-ACCESS-164 移除），然后恢复写入。

本手册给出恢复约束，不自动操作任何部署环境或业务数据。

## 9. 依据锚点

- 同步结果信封 200，仍须检查 `accepted/retryClass` 与 FULL 明细；请求级异常另走错误信封：契约总册 §19.3。
- 类型级所有权门禁与七内部类型：契约总册 §19 规则条 + T-PERM-052 定案（[历史定案原文](../archive/2026-09-26/decision-registry-before.md) 2026-09-05 行）。
- full-sync ownership 以 `sync_metadata` 为准、两记录列不作清理依据：契约总册 §19.1/§19.2 + access-service-architecture §4.3（T-PERM-021 F1.c 定案 2026-09-12）。
- 角色/资源同步互斥守卫（BIND 逐条 `ROLE_MUTEX_CONFLICT`）：T-PERM-063/064（[历史定案原文](../archive/2026-09-26/decision-registry-before.md) 2026-09-12 两行）。
- 服务间认证与凭证绑定：契约总册 §19.5、access-service-architecture §6.2。
