---
doc_type: task
id: T-PERM-117
title: 主体组织写入与 FULL 同步规模核查
status: done
plan: docs/archive/2026-12-04/architecture-boundary-remediation-plan.md
domain: access-service
design_refs:
  - docs/design/access-service-architecture.md
  - docs/design/default-org-tree-user-lifecycle.md
  - docs/design/redis-transaction-locks.md
  - docs/design/access-service-api-contract.md
  - docs/ops/runbook-full-sync.md
depends_on: []
acceptance:
  - "核对原报告所列建议与当前实现/规范/已有任务，明确成立、已覆盖、已知边界或证据不足，不照单全收。"
  - "形成具体场景与可审阅方案；未确认项保持待定，不能记为接受风险或已经决定不改。"
  - "用户确认后的长期结论归 design_refs；需要实施时分配未占用实现任务并同步本计划、看板和依赖。"
  - "核查阶段仅做必要只读/最小验证；不默认写测试、跑全量或启动大范围重构。"
design_writeback:
  required: true
  status: done
last_updated: 2026-11-30
---

## 背景

来源：原报告（外评快照按定规不入库） §三.3/4/13；覆盖定位见[范围映射](evidence/architecture-boundary-remediation/scope-map.md)。基线为 `44e5b03e2`，原报告的推测与测试声明不自动作为本任务已完成证据。

创建/编辑/绑定/同步共用租户级主体生命周期边界；FULL 在共同锁内预载、应用和校准，组织还联动角色/资源/成员，org_type 兼容标签与数值。

## 范围

枚举竞争写入口、锁序、锁内工作与现有观测；定位 FULL 规模与重试说明，核对组织联动统一入口和 org_type 的真实写入/兼容集合。

## 当前口径

核查完成（2026-11-30）。四项拍板：

1. **观测**：主体锁与树锁都记录等待与持锁时长，全量类入口的操作日志摘要带条目数，转出实现卡 [T-PERM-127](T-PERM-127.md)。
2. **规模口径**：写入手册，代码不动。[运维手册 §1.1](../../../ops/runbook-full-sync.md#11-规模与分批纪律) 已补单次条目数的技术边界与执行期间的排队表现：主体、角色、成员三个通道的预载查询未分批，各通道边界不同（主体约 65,533、角色约 65,531 个不同外部 ID，成员通道按多类集合分别计算），被清理的缺失行数同样受限；这些记为已知边界，真实对接出现再立项。条目不设上限的 2026-09-21 拍板不变，预载分批与显式拒绝两个备选未采纳。
3. **锁粒度**：维持租户级主体锁，结论已写入[锁规范](../../../../docs/design/redis-transaction-locks.md#subject-lifecycle-lock)。
4. **org_type**：存储类型不动。库内只写 `"1"`/`"2"`、读取侧不新增兼容形态的口径已写入[主体生命周期设计 §4.1](../../../../docs/design/default-org-tree-user-lifecycle.md)，兼容规则按岗位判定、线格式解析、父节点准入、开通校验、按类型筛选五个读面分列；表结构注释订正与岗位判定合并转出实现卡 [T-PERM-128](T-PERM-128.md)。

两张实现卡已加入本计划与 T-ACCESS-159 的依赖，待用户审阅卡内细节后启动。

原报告建议的逐条判定如下。

| 原报告 | 判定 | 依据 |
|---|---|---|
| 三.3 同租户主体写入串行，FULL 可能阻塞普通用户维护 | 已知边界，事实成立 | 主体锁是租户级 PostgreSQL 事务咨询锁，[锁规范](../../../../docs/design/redis-transaction-locks.md#subject-lifecycle-lock)已写明「FULL 期间其他主体写入会等待」；实测见完成记录 |
| 三.3 先补锁等待、持锁时长、批次规模的观测 | 成立，部分已覆盖 → 转出 T-PERM-127 | 操作日志已记各入口的总耗时，等待与持锁合在一起；两者不区分，全量条目数不记录，没有超阈提示 |
| 三.3 不能仅把锁改成 userId 粒度 | 与既有定案一致 | 锁规范：细化必须保留不存在目标、全部关系写者与 FULL 漂移清理的共同边界，不能删版本 CAS |
| 三.4 组织联动保留在明确的写编排入口 | 已覆盖 | `sys_org` 的写者只有组织写编排（创建、编辑含移动、删除）与开通初始化写入的根组织；外部同步对组织类型在入口拒绝 |
| 三.4 org_type 新增写入收敛到单一格式 | 已覆盖 | 库内只写 `"1"`（开通根组织、管理接口的普通组织）与 `"2"`（管理接口的岗位）；接口只接受 1/2，编辑不允许改类型 |
| 三.4 org_type 不再扩大兼容集合 | 成立 → 口径写入设计，转出 T-PERM-128 | 读取兼容清单没有冻结为规则；[Q-066](../../../pending-problems.md#q-066) 收敛时把表结构口径记为未拍板 |
| 三.13 FULL 在共同锁内预载、应用和校准，可能形成长事务 | 已知边界，事实成立 | 单事务、不分批提交是完整校准语义的要求；主体、角色、成员三个通道的全量同步都持有主体锁 |
| 三.13 明确重试要求 | 已覆盖 | [运维手册 §4](../../../ops/runbook-full-sync.md) 的重试决策表（T-PERM-108） |
| 三.13 明确支持规模 | 部分已覆盖，另有新发现 → 写入手册 | 条目不设上限是 2026-09-21 拍板；手册要求首次大规模对接自行记录，不承诺耗时。新发现：三个通道的单次请求存在未记载的条目数硬上限 |
| 三.13 不抽万能同步模板 | 现状符合 | 各实体同步流程各自成篇，共用的是元数据、结果构造、白名单与锁，没有带回调与开关的模板 |
| 三.18 全局锁序继续作为设计审查重点 | 已覆盖 | 锁序在锁规范与[服务架构 §17.1](../../../../docs/design/access-service-architecture.md#tree-write-lock)；现存取锁点经扫描没有反向获取 |

权威回写位置：[docs/design/access-service-architecture.md](../../../../docs/design/access-service-architecture.md)（本次无需改动，§19 已指向锁规范）、[docs/design/default-org-tree-user-lifecycle.md](../../../../docs/design/default-org-tree-user-lifecycle.md)、[docs/design/redis-transaction-locks.md](../../../../docs/design/redis-transaction-locks.md)、[docs/design/access-service-api-contract.md](../../../../docs/design/access-service-api-contract.md)、[docs/ops/runbook-full-sync.md](../../../ops/runbook-full-sync.md)。现有明确取舍按原范围消费，不重复要求用户决定。

## 验收对照

- [x] 核对原报告所列建议与当前实现/规范/已有任务，明确成立、已覆盖、已知边界或证据不足，不照单全收。
- [x] 形成具体场景与可审阅方案；未确认项保持待定，不能记为接受风险或已经决定不改。
- [x] 用户确认后的长期结论归 design_refs；需要实施时分配未占用实现任务并同步本计划、看板和依赖。
- [x] 核查阶段仅做必要只读/最小验证；不默认写测试、跑全量或启动大范围重构。

## 非目标 / 遗留

- 观测的落地形态（阈值、日志字段、条目数写法）由 T-PERM-127 的卡内细节承载，未经用户审阅不启动。
- 表结构注释订正与判定合并由 T-PERM-128 承载，未经用户审阅不启动。

不自动启动本计划外暂缓事项。新发现缺陷或范围变化须先核实；有现有任务/问题载体则回链，无载体且暂不可执行才按治理登记。需要增加实现卡时从看板计数器取未占用编号，同步计划与 T-ACCESS-159 的依赖；不以本卡核查结论自动授权实施。

## 完成记录

2026-11-30 完成只读核查。生产代码与测试没有改动。

- **核查方式**：读取锁规范、主体生命周期设计、服务架构 §17/§19、契约总册 §19、运维手册与归档定案；扫描主代码全部取锁调用点与 `sys_org` 的写者；对照 `FullSyncN1GuardTest`、`BackendWriteConcurrencyPgIT`、`TreeCycleHardeningPgIT`、`ResourcePublicationHeavyPgIT` 与 Q-066。
- **取主体锁的入口**（按接口归组）：原生用户 `user/create`（带组织时先取 SYS_ORG 树锁）、`user/update`、`user/delete`、`user/enable`；管理主体 `abstract-user/create|update|remove`、`user-role/assign|batch-assign|batch-revoke`；成员关系 `user-org/assign|remove`（先取 SYS_ORG 树锁）；外部同步 `abstract-user/sync|full-sync`、`user-role/sync|full-sync` 与 `abstract-role/sync|full-sync`（后两者先取 ABSTRACT_ROLE 树锁）；角色更新与角色删除（`RoleManageAppServiceImpl.updateRole`、`deleteRoles`，先取 ABSTRACT_ROLE 树锁）经保底管理员连续性守卫取同一把锁；开通初始化同样取这把锁。角色移动（`moveRole`）只取角色树锁。资源实体全量同步只持 RESOURCE_ENTITY 树锁，不取主体锁。
- **锁内工作**：非全量入口的语句数不随请求规模变化（门禁查询、写事实、写投影、写一条变更日志）；全量同步逐条执行版本账本写入、事实写入、状态回填、目标回填。`FullSyncN1GuardTest` 只约束查询不逐条、差异清理批量软删，事实表逐条插入在该测试注释中记为可接受（主键回填）。
- **锁序**：SYS_ORG → ABSTRACT_ROLE → SYS_MENU → 主体事务锁 → RESOURCE_ENTITY。同时持多把树锁的入口有：组织写编排（SYS_ORG → ABSTRACT_ROLE → RESOURCE_ENTITY）、角色删除与角色同步的删除路径（ABSTRACT_ROLE → 主体事务锁 → RESOURCE_ENTITY）、混合类型删除（ABSTRACT_ROLE → RESOURCE_ENTITY）。各入口都按上述顺序首次取锁，包括在领域服务内部取锁的调用（`ResourceAssociationDomainServiceImpl`、`ApiMappingWriteDomainServiceImpl` 及资源、授权、类型、服务配置、接口清单、开通各调用链）；没有先持主体锁或 RESOURCE_ENTITY 再取前序锁的入口。锁序没有自动守护测试，靠各入口的单测与评审。
- **观测现状**：Micrometer 只用于查询引擎；主体锁是一条不带日志的 `pg_advisory_xact_lock`；`RedisTransactionLocks` 只在解锁失败时告警；操作日志的 `costTime` 覆盖带 `@OperationLog` 的入口，但不区分等待与持锁，全量同步的摘要不带条目数。默认连接池上限 10、取连接超时 30 秒；没有配置 `lock_timeout`，不加 `statement_timeout` 与等待保险丝是 2026-09-06 定案。页面请求的 HTTP 超时是 10 秒，代码中未见客户端取消向事务传播的机制。
- **规模**：数据库驱动限制单条语句最多 65,535 个绑定参数。主体、角色、成员三个通道的全量同步在预载阶段有未分批的 `IN (...)` 查询：主体与角色外部 ID 查询（`AbstractUserMapper`、`AbstractRoleMapper` 的 `selectByTypeAndExternalIds`，固定参数两个）、角色版本账本预载（`SyncMetadataMapper.selectByBusinessKeyHashes`，固定参数四个）、成员关系预载（`selectValidByUserTargetRelation` 绑定已解析的主体、角色、关系三个内部 ID 集合，`selectValidByUserIdsUnexpired` 绑定已解析的主体 ID）；三个通道的缺失行清理（`softDeleteBatch`）同样未分批。资源通道对条目、父节点与缺失行都已分批（`SqlBatches`），关联预载只对资源编码分批，类型值与编码类型两个小集合不分批；65540 行的 heavy 用例用空清单做缺失清理，不覆盖大批量条目的预载。
- **org_type**：接口线格式为 Integer 1/2（T-API-011）。库内写入点只有开通初始化的根组织（`"1"`）与管理接口的创建（`"1"` 或 `"2"`），`OrgUpdateReq` 没有类型字段。读取侧规则按用途各不相同：岗位判定 `isPositionOrg` 只认 `"2"` 与 `"POSITION"`（不分大小写）；线格式解析 `parseWireOrgType` 把 `ORG`、`POSITION` 归一为 1、2，其他数值串原样解析，`null`、空白与不可识别标签返回 null；父节点准入 `OrgWriteAppServiceImpl.isRegularOrgType` 只接受 `null`、空白、`"1"`、`"ORG"`；开通校验要求默认树根组织是 `"1"`；组织树与分页按类型筛选是字符串精确匹配。表结构列是 `VARCHAR(32)`，注释写「组织类型标签（字典管理），仅分类用」，全仓没有该字段的字典，`"2"` 在投影与操作码分派上有硬语义。`OrgOperationCodeMapper.isPositionOrg` 与 `isPositionOrgType` 对所有输入行为相同。
- **最小实测**（2026-11-30，本机 Docker 容器 PostgreSQL、测试环境配置，直接调用应用服务，条目全部是新主体；命令 `mvn test -pl access-service -Dtest=TPerm117SubjectFullSyncScaleProbePgIT -Dit.forkCount=1`，最后一次运行 3 项 0 失败；该用例是临时验证，运行后删除，不入库）：

| 主体全量同步条目数 | 事务耗时（近似持锁时长） | 并发取主体锁的等待 |
|---|---|---|
| 1,000 | 2.4 秒、4.2 秒 | — |
| 5,000 | 12.5 秒、12.5 秒 | — |
| 10,000 | 51.9 秒、20.5 秒、32.8 秒 | 51.9 秒、20.5 秒、32.8 秒 |

- **超上限**：`abstract-user/full-sync`、`abstract-role/full-sync`、`user-role/full-sync` 各以 65,536 个条目调用，都在预载阶段 1 秒内抛出 `MyBatisSystemException`，根因是 `PSQLException: PreparedStatement can have at most 65,535 parameters ... Given query has 65,538 parameters`，事实表与版本账本零行落库。
- **未验证**：角色通道版本账本预载的边界（65,531，代码事实）与各通道缺失行清理的边界没有实测；角色、成员通道的持锁时长；网关一侧的响应超时；真实部署环境的耗时。重复测量之间波动明显，数值只说明量级。
- **设计回写**：运维手册 §1.1（单次条目数上限与执行期间的排队）、契约总册 §19 的指针句、锁规范（维持租户级主体锁）、主体生命周期设计 §4.1（org_type 口径）。
