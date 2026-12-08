---
doc_type: task
id: T-ACCESS-172
title: 操作模型去位掩码、操作蕴含 DAG 与依赖图操作 ID 化（2B-1）
status: done
plan: docs/plans/iam-architecture-refactoring-plan.md
domain: cross-service
design_refs:
  - docs/design/iam-architecture-refactoring-design.md#s2-1-no-bitmask
  - docs/design/iam-architecture-refactoring-design.md#s5-3-dependency
  - docs/design/dependency-auto-grant.md
  - docs/design/access-service-api-contract.md
  - docs/design/project-rules.md#74-日期时间类型
  - docs/design/dto-field-coverage.md
depends_on:
  - T-ACCESS-171
acceptance:
  - "Flyway `V1__init_schema.sql` 完成：`operation_permission` 移除 `binary_bit`/`inherit_mask`；新增 `operation_implication` 表（无物理外键、`CHECK (parent_op_id <> implied_op_id)`、唯一索引）并按既有种子映射口径展开初始覆盖边；`role_resource_permission` 将 `granted_bits` 替换为 `operation_permission_id BIGINT NOT NULL` 与联合索引；`permission_dependency_declaration` 改为 `source_operation_id` + `required_operation_ids JSONB`（更新 `ck_dependency_declaration_state`）；`resource_dependency` 改为每目标操作独立边行与新部分唯一索引。"
  - "实现操作蕴含关系写入口（持 `RESOURCE_ENTITY` 锁与迭代式禁环校验，禁止双向互相覆盖）与操作删除全引用守卫（覆盖授权行、接口映射、`operation_implication`、`PERM_MUTEX`、依赖声明与编译图）；系统类型与自定义类型删除操作均触发依赖声明重编译与 `AUTO_DEP` 重算。"
  - "自动授权依赖图升级：判环切换为迭代式增量拓扑序判环；资源停用（`status = 0`）暂停作为 `AUTO_DEP` 传播节点且启停触发受影响角色重算；`AutoGrantEngineContractPgIT` 按 DAG 传递覆盖口径更新并通过。"
  - "`BusinessKeyUtil`、`perm-common` / `access-service` 公开 DTO（`OperationPermissionResp`、`RolePermissionItemResp` 等）完成去位掩码切换，无 `binaryBit`/`grantedBits`/`inheritMask` 写读路径；相关单测与容器测试通过。"
design_writeback:
  required: true
  status: done
last_updated: 2026-12-08
---

## 背景

依据[重构方案 §2.1](../design/iam-architecture-refactoring-design.md#s2-1-no-bitmask) 与 [§5.3](../design/iam-architecture-refactoring-design.md#s5-3-dependency)，当前 64 位位掩码模型受限于单类型 63 个操作上限、位运算导致 SQL 无法走索引下推且 `inherit_mask` 无法表达清晰的 DAG 传递覆盖，依赖声明与编译图同样耦合位掩码。本卡在里程碑 2B 首步完成存储、操作蕴含 DAG、依赖图与共享 DTO 的去位掩码迁移，为 [T-ACCESS-173](T-ACCESS-173.md) 三执行器引擎重写与 [T-ACCESS-174](T-ACCESS-174.md) 前端切透打通数据结构。

## 范围

| 位置 | 改动内容 |
|---|---|
| `V1__init_schema.sql` | `operation_permission` 删除 `binary_bit`、`inherit_mask`；新增 `operation_implication(id, tenant_id, resource_type, parent_op_id, implied_op_id, created_at, created_by)`；按既有预置映射展开初始蕴含边（原 `inherit_mask = 2` 的写操作均生成 `op -> VIEW` 边，`inherit_mask = 0` 无初始出边）；`role_resource_permission` 将 `granted_bits` 替换为 `operation_permission_id BIGINT NOT NULL` 与联合索引；`permission_dependency_declaration` 改 `source_operation_id BIGINT` + `required_operation_ids JSONB`；`resource_dependency` 改为每目标操作独立边行（`source_operation_id`, `required_operation_id`）及新部分唯一索引。 |
| `access-service`（`type`/`grant`/`resource`） | 新增操作蕴含边增/删 API 与 DomainService（持 `RESOURCE_ENTITY` 锁、校验同租户同类型有效操作、加载该类型全量边迭代式判环禁止有向环）；补齐操作删除六类引用守卫并让系统/自定义类型删除操作均触发依赖声明重编译与 `AUTO_DEP` 重算；`TombstoneIdentity` 切 `operationPermissionId`；替换依赖图逐边 BFS/递归 DFS 为迭代式增量拓扑序判环；资源启停触发 `AUTO_DEP` 传播状态重算。 |
| `perm-sdk/perm-common` + `access-service` DTO | `BusinessKeyUtil` 移除位掩码业务键形态；`OperationPermissionResp`、`RolePermissionItemResp` 等 DTO 移除 `binaryBit`/`inheritMask`/`grantedBits`，统一为 `operationPermissionId` / `operationCode` / `impliedOperationIds`（按需）；同步更新 `AutoGrantEngineContractPgIT` 等契约测试。 |

## 当前口径

- **传递覆盖显式取代旧口径**：操作覆盖语义统一为「DAG 传递覆盖、写时禁环」，显式取代 `dependency-auto-grant.md` 中非传递与相互覆盖约定。
- **种子映射与自定义操作默认值**：预置操作按原 `(binary_bit, inherit_mask)` 确定性生成初始 `operation_implication` 边；租户新建自定义操作默认无出边，由管理员显式配置。
- **多目标操作保留**：`permission_dependency_declaration.required_operation_ids` 使用正整数 ID 的 JSONB 数组（`compile_status = 'RESOLVED'` 时 `jsonb_array_length > 0`），`resource_dependency` 按每条目标操作展开独立边行，避免同资源对多目标操作唯一键冲突。
- **防写放大边界不变**：继续维持「仅显式实例 `MANUAL` 作为种子、`scope_all` 与树继承不触发写时物化」。

## 验收对照

- [x] Flyway `V1__init_schema.sql` 完成：`operation_permission` 移除 `binary_bit`/`inherit_mask`；新增 `operation_implication` 表（无物理外键、`CHECK (parent_op_id <> implied_op_id)`、唯一索引）并按既有种子映射口径展开初始覆盖边；`role_resource_permission` 将 `granted_bits` 替换为 `operation_permission_id BIGINT NOT NULL` 与联合索引；`permission_dependency_declaration` 改为 `source_operation_id` + `required_operation_ids JSONB`（更新 `ck_dependency_declaration_state`）；`resource_dependency` 改为每目标操作独立边行与新部分唯一索引。
- [x] 实现操作蕴含关系写入口（持 `RESOURCE_ENTITY` 锁与迭代式禁环校验，禁止双向互相覆盖）与操作删除全引用守卫（覆盖授权行、接口映射、`operation_implication`、`PERM_MUTEX`、依赖声明与编译图）；系统类型与自定义类型删除操作均触发依赖声明重编译与 `AUTO_DEP` 重算。
- [x] 自动授权依赖图升级：判环切换为迭代式增量拓扑序判环；资源停用（`status = 0`）暂停作为 `AUTO_DEP` 传播节点且启停触发受影响角色重算；`AutoGrantEngineContractPgIT` 按 DAG 传递覆盖口径更新并通过。
- [x] `BusinessKeyUtil`、`perm-common` / `access-service` 公开 DTO（`OperationPermissionResp`、`RolePermissionItemResp` 等）完成去位掩码切换，无 `binaryBit`/`grantedBits`/`inheritMask` 写读路径；相关单测与容器测试通过。

## 非目标 / 遗留

- 不在本卡拆解三执行器引擎内部实现（归 [T-ACCESS-173](T-ACCESS-173.md)）。
- 不在本卡移除前端 `source-chain.ts` 与操作覆盖 UI（归 [T-ACCESS-174](T-ACCESS-174.md)）；`PERM_MUTEX` 与 `operation_permission_id` 及 CEL 互斥缓存失效归 [T-ACCESS-175](T-ACCESS-175.md)（本卡保证 `PERM_MUTEX` 正常编译通过并引用操作 ID）。
- 评审核实并登记的存量问题（不在本卡范围）：资源类型删除后引用其操作的 PERM_MUTEX 规则未清理 (Q-097)；`auth/query-resources` 按被覆盖的操作查询时条目消失 (Q-098)。

## 完成记录

- **存储模型（`V1__init_schema.sql` 重写，空库重建）**：`operation_permission` 去掉 `binary_bit`/`inherit_mask`；新增 `operation_implication`（同租户同类型唯一边、`CHECK` 禁自环，无物理外键、物理删除）；`role_resource_permission` 以 `operation_permission_id` 取代 `granted_bits`（一行一个操作），操作维度普通索引与 `scope_all` 部分索引均按 `(tenant_id, abstract_role_id, resource_type, operation_permission_id)` 建列以匹配运行态角色+类型+操作下推查询；`permission_dependency_declaration` 改 `source_operation_id` + `required_operation_ids JSONB`；`resource_dependency` 每条目标操作一行边。种子边由 `initialize_tenant_baseline` 按原「写类继承 VIEW」口径种入，类型创建预置 CRUD 时同事务种入 `UPDATE/DELETE → VIEW`。不做旧库迁移：V1 checksum 变化后按重建手册清库重建。落地口径见重构方案 §2.1，契约见契约总册 §12.1 与 §19.10。
- **操作蕴含边接口与覆盖计算**：`operation-permission/implication/{add,remove,list}`（写 `OPERATION:MANAGE`、读 `OPERATION:VIEW`，已登记 bootstrap 固定图路由）。写入口持 `RESOURCE_ENTITY` 锁、锁内直查数据库解析两端并迭代式判环（`OperationImplicationMapper` 判环与守卫查询显式 `flushCache="true"` 防命中锁前 MyBatis 一级缓存）——自环、双向互相覆盖与传递闭包成环同按 20083 拒绝，重复边 20084；`removeImplication` 单条精确 `DELETE` 按影响行数判断是否存在。`engine.query.OperationCatalog` 按类型装载操作定义与蕴含边并计算传递闭包，判定面、授权写校验、自动授权推导与来源解释共用同一口径（`OperationPermissionUtils` 位运算方法族删除）。边增删不重编译依赖声明、不重写编译边、不置 `service_manifest_sync.is_dirty`，仅按该类型直查编译边源端点并重算受影响角色 `AUTO_DEP`，同时显式登记 `ORG_VISIBILITY` 与服务编码失效；移除本就不存在的边不触发，两端同码的移除请求同按边不存在处理。`implication/list` 带类型过滤时按类型查边，不带过滤时按租户直查全部边、类型码由边回填并过滤类型已删的孤儿边。
- **操作删除全引用守卫**：`deleteOperations` 在 `RESOURCE_ENTITY` 锁内直查 `type_definition`（不经 `TYPE_VALUE`/`TYPE_CODE` 缓存）；守卫覆盖授权行（`AUTHORITY_ROOT` 基座除外，走同事务级联清理，报错精确列出被引用子集）、接口准入映射、蕴含边、PERM_MUTEX 规则、依赖声明（已编译的按操作 ID，降级为 REJECTED 的没有解析后的操作 ID、按声明原文的操作码）与编译边，任一引用即整批拒绝（20069 更名 `OPERATION_REFERENCED`）；系统类型与自定义类型同口径触发重编译与重算。`operation-permission/update` 仅名称可更新。
- **依赖图操作 ID 化与判环**：编译器按声明产出每条目标操作一行的边；判环改为 `IncrementalTopologicalOrder`（迭代式增量拓扑序），`DependencyAppServiceImpl` 的只读预检复用同一实现；`required_operation_ids` 的读写口径收敛到 `DependencyOperationIds`；`AutoGrantInsightDomainService.explain` 对脱离当前编译图的孤立 `AUTO_DEP` 行兜底反查操作码，不再渲染为 null。
- **资源启停触发面**：停用资源（`status = 0`）暂停作为 `AUTO_DEP` 传播节点（其上的种子不沿出边传播、也不接收推导事实），恢复后按当前种子与图重建。同步通道的单条 UPSERT/DISABLE 与 FULL 批量在写完后同事务重算「本资源持有者 ∪ 全部上游资源持有者」；编译图上没有边触及的资源启停不触发。触发入口只有同步通道：管理面对 SYNC 类型只读（20055），MANAGED 资源不在依赖图内，`resource-entity/update` 的启停不接入本触发面。
- **Bootstrap 身份键与公开 DTO**：`AccessBootstrapInitializer.GrantIdentity` 补齐 `operationPermissionId`（与 `TombstoneIdentity` 完全同口径），同类型单操作硬删不再被同类型其余操作掩盖为属性漂移。`OperationPermissionResp` 以 `impliedOperationIds` 取代两个位字段，`RolePermissionItemResp` 以 `operationPermissionId` 取代 `grantedBits`，携带退役字段的请求在反序列化层被拒；`BusinessKeyUtil.operationBitKey` 删除；`ResourceDependencyResp` 下发操作 ID 并同步批量反查 `sourceOperationCode` / `requiredOperationCode`。`tools/init-example-permission-demo.ps1` 改经蕴含边接口校验演示操作的零覆盖。

回归证据（2026-12-08）：

- `mvn -o test -T 1C`：BUILD SUCCESS，3280 项 0 失败 0 错误（耗时 11 分 01 秒）——access-service 2645（单测轨 2023、容器轨 622，含 heavy 组）、common 143、gateway 168、example-service 176、e2e 41、perm-sdk 102、sdk-host-probe 5。该次 e2e 的 `ExampleBusinessFinalCheckE2EIT` 因所在 fork 的 Docker 环境探测失败被整类跳过（19 项，`disabledWithoutDocker`；日志 `Could not find a valid Docker environment`），其余模块 0 跳过；同一份代码随后单独复跑 e2e 模块（`mvn -o test -pl e2e -am -Dtest='*E2EIT,E2eProcessSupportTest'`）：41 项 0 失败 0 跳过（耗时 5 分 03 秒），该类 19 项全部执行通过。未再重跑一次无跳过的完整全量。
- 语义修正的回归锁都在旧实现下失败（变异核查，源码均已恢复）：操作目录集合不可变（`OperationCatalogTest`）、启停重算含上游资源持有者与分批反查（`AutoGrantMaterializationDomainServiceImplTest`）、蕴含边自环按成环拒绝（`OperationImplicationDomainServiceImplTest`）、同步通道启停触发与整批一次重算（`ResourceEntitySyncAppServiceTest`）、停用暂停传播（`AutoGrantDerivationTest` 单测与 `AutoGrantMaterializationPgIT` 容器轨）。移除不存在的边不重算由 `OperationAppServiceImplTest.shouldSkipRecomputeWhenRemovedImplicationIsAbsent` 锁定（旧实现无条件触发重编译与重算，该断言不成立）；两端同码的移除按边不存在处理由 `OperationImplicationDomainServiceImplTest.shouldTreatSelfLoopRemovalAsAbsentEdge` 锁定（旧实现因集合重复元素抛异常）。守卫对降级声明按原文操作码匹配由 `DependencyLifecyclePgIT` 锁定（旧实现下声明降级后删除被放行）；覆盖关系列表不带类型过滤时按租户直查由 `OperationAppServiceImplTest.shouldListImplicationsAcrossAllTypesWhenFilterOmitted` 锁定（旧实现下结果为空），该 mapper 语句的租户隔离与 ID 升序由 `ResourceOperationKeyPgIT` 锁定。
- 保留的 `scope_all` 部分索引由 `AccessServiceSchemaPostgresTest` 按 `indexdef` 锁定；类型级候选查询在新旧索引集合下的计划差异以 60 万行合成数据 `EXPLAIN ANALYZE` 实证（并入普通索引时堆访问 9375 行、成本 845，补回后成本 29）。
- 操作删除的各引用面经真实 SQL 由容器用例锁定：授权行与蕴含边（`OperationPermissionFreshnessPgIT`、`AutoGrantMaterializationPgIT`、`AdmissionMappingPgIT`）、接口准入映射（`AdmissionMappingPgIT`）、依赖声明与编译边（`AutoGrantMaterializationPgIT`、`DependencyLifecyclePgIT`，含声明先降级为 REJECTED、再删除其原文所点名操作的方向——触发操作与目标操作各一条）、PERM_MUTEX 规则（`OperationPermissionFreshnessPgIT`），已软删角色持有的行不构成引用由 `AutoGrantMaterializationPgIT` 锁定；`AutoGrantEngineContractPgIT` 锁定 DAG 传递覆盖、反向不覆盖与环数据下的确定性。
- 重建手册订正语句与服务运行手册盘点语句在新 schema 的测试库上 `BEGIN…ROLLBACK` 实证（订正语句原写法 `UPDATE … FROM a JOIN b ON b.x = 目标表.y` 被 PG 拒绝，已改为逗号 FROM + WHERE）。
- 前端：`pnpm -C frontend contracts:check` 对 `RolePermissionItemResp` 与 `OperationPermissionResp` 报字段不一致（过渡期已知，T-ACCESS-174 切透后消除）；其余前端检查不在本卡范围。
- 上述全量回归之后的增量改动（缺陷修复与四项架构决策落地，仅涉及 `access-service/`、`docs/` 与 `.claude/rules/`）先以定向运行复验（2026-12-08）：
  - `mvn -o test -pl access-service -DskipTestcontainers=true`：BUILD SUCCESS，2024 项 0 失败 0 错误 0 跳过（耗时 2 分 38 秒，覆盖全部单测与架构测试）。
  - `mvn -o test -pl access-service -DfailIfNoTests=false -Dtest="AccessServiceSchemaPostgresTest,AccessBootstrapPgIT,AutoGrantMaterializationPgIT,AutoGrantInsightPgIT,OperationPermissionFreshnessPgIT,ResourceOperationKeyPgIT"`：BUILD SUCCESS，102 项 0 失败 0 错误 0 跳过（耗时 1 分 30 秒），实证并发互斥成环与 `flushCache="true"`、两索引含 `operation_permission_id`、同类型单操作授权硬删 fail-fast、蕴含边增删不重编译不置 `is_dirty`、孤立 `AUTO_DEP` 兜底渲染操作码。
  - 随后在最终代码上重跑 `mvn -o test -T 1C`：BUILD SUCCESS，3284 项 0 失败 0 错误 0 跳过（耗时 10 分 54 秒）——access-service 2649（单测轨 2024、容器轨 625，含 heavy 组）、common 143、gateway 168、example-service 176、e2e 41、perm-sdk 102、sdk-host-probe 5；运行期间工作区未变。
