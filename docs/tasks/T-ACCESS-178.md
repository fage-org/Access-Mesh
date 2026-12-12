---
doc_type: task
id: T-ACCESS-178
title: 删除路径回收序列合并（资源删除、投影清理与类型删除）
status: done
plan: docs/plans/iam-architecture-refactoring-plan.md
domain: access-service
design_refs:
  - docs/design/iam-architecture-refactoring-design.md#module-3-subject-org-role
  - docs/design/iam-architecture-refactoring-design.md#module-4-resource
  - docs/design/access-service-architecture.md
  - docs/design/access-service-capability-structure.md
depends_on:
  - T-ACCESS-171
  - T-ACCESS-177
acceptance:
  - "资源删除（`deleteResources`）、投影清理的目标侧回收、类型删除（`deleteTypesByIds` 的 TYPE_DEFINITION 投影级联）对「指向被删资源行的 API 映射行软删、授权行及 `depend_on` 子权限回收」只经 `ResourceDeletionDomainService` 的同一个领域方法实现；`ResourceApiMappingDomainService.softDeleteWithResources` 与 `RoleResourcePermissionDomainService.recycleGrantsOnResources` 的生产调用方只剩该方法的实现类（架构测试锁定）。"
  - "合并前后数据结果逐项一致：映射行与所属服务准入快照配置代次、授权行及子权限、`role_grant_version`、登记的角色与服务编码集合；`deleteTypesByIds` 先处理 TYPE_DEFINITION 投影行、后软删类型级授权行的顺序不变。"
  - "`ResourceDeletionDomainServiceImplTest`、`ProjectionCleanupDomainServiceImplTest`、`TypeDefinitionAppServiceImplTest` 按共享方法重写断言后通过；类型删除路径的映射行随行软删有回归锁；`ProjectionCleanupPgIT`、`TypeDefinitionProjectionPgIT`、`InterfaceAdmissionPgIT` 通过。"
  - "共享方法不取锁，调用方仍在已持 `RESOURCE_ENTITY` 锁的事务内调用；`GrantRowWriteBoundaryTest`、`ResourceSoftDeleteBoundaryTest` 白名单不变且双向锁定通过。"
  - "重构方案 §4.1、§5.1，服务架构「投影软删级联统一入口」与权限面编码规范 §5 的入口表述同步为共享方法，不再有各自编排的描述。"
  - "阶段二最终验收（自 T-ACCESS-177 移入）：确认本机 9100 端口空闲后，根目录执行 `mvn clean install -DskipTests` 与完整回归 `mvn test -T 1C`（不带 `-DskipE2E` 与 `-DskipHeavyIT`，整文件落盘），全模块测试、容器组与 E2E（含操作覆盖传播跨服务用例）全部 0 失败 0 跳过；零残留复扫确认三条删除路径不再有各自编排的调用；T-ACCESS-169 ~ T-ACCESS-177 与 T-ACCESS-179 的 `design_writeback` 全部 `done`。"
design_writeback:
  required: true
  status: done
last_updated: 2026-12-12
---

## 背景

[重构方案 §4.1](../design/iam-architecture-refactoring-design.md#module-3-subject-org-role) 与 [§5.1](../design/iam-architecture-refactoring-design.md#module-4-resource) 要求：删除资源行或投影行时，同一事务内软删指向它的 API 映射行、回收授权行及其 `depend_on` 子权限，并递增受影响角色的授权版本、登记缓存失效；授权行上的内联条件存在行上的列里，随授权行软删，没有独立的条件回收步骤。本卡落地前，这段序列由 `ResourceDeletionDomainServiceImpl.deleteResources`、`ProjectionCleanupDomainServiceImpl.recycleTargetGrants` 和 `TypeDefinitionAppServiceImpl.deleteTypesByIds` 的 TYPE_DEFINITION 投影级联各自编排（[T-ACCESS-171](T-ACCESS-171.md)）。映射行随行软删在统一删除入口、投影清理和类型删除里是分别加入的，类型删除里的这一步没有测试。本卡把这段序列收拢为一个领域方法，后续同类改动只需要改这个方法。本卡同时承接阶段二的最终全量回归与准出条件。

## 范围

| 位置 | 改动内容 |
|---|---|
| `access-service`（`resource`） | `ResourceDeletionDomainService` 新增不取锁的领域方法 `recycleResourceFootprint(tenantId, resourceIds, deletedAt)`：盘点指向这些资源行的 API 映射行 → 软删映射行（递增所属服务的准入快照配置代次）→ 经授权事实门面 `recycleGrantsOnResources` 回收授权行及 `depend_on` 子权限（含 `role_grant_version` 递增与行数守卫）；返回受影响角色与服务编码，由调用方登记 `PermissionChangeContext`。 |
| `access-service`（`resource` / `projection` / `type`） | `deleteResources`、`ProjectionCleanupDomainServiceImpl` 的目标侧回收、`deleteTypesByIds` 的投影级联改为调用上述方法，不再各自调用 `ResourceApiMappingDomainService.softDeleteWithResources` 与 `RoleResourcePermissionDomainService.recycleGrantsOnResources`；资源行软删仍由现有各类执行。 |
| `access-service`（测试） | `ResourceDeletionDomainServiceImplTest`、`ProjectionCleanupDomainServiceImplTest`、`TypeDefinitionAppServiceImplTest` 的顺序断言改为对共享方法的断言；类型删除路径补映射行随行软删的回归锁；新增架构断言 `ResourceFootprintRecycleBoundaryTest`，锁定两个回收入口的生产调用方只剩共享方法的实现类。 |
| 文档 | 重构方案 §4.1、§5.1，服务架构「投影软删级联统一入口」，能力包结构契约，`.claude/rules/permission-coding-standards.md` §5 的入口表述同步为共享方法。 |
| 验收 | 落地后执行阶段二最终全量回归（`mvn clean install -DskipTests` 与 `mvn test -T 1C`，含容器 heavy 组与 E2E）与零残留复扫，承接 [T-ACCESS-177](T-ACCESS-177.md) 的联合验收口径。 |

## 当前口径

- **一处实现**：映射行软删、授权行与子权限回收只在 `ResourceDeletionDomainService.recycleResourceFootprint(tenantId, resourceIds, deletedAt)` 里编排——盘点指向这些资源行的 API 映射行 → 软删映射行（所属服务的准入快照配置代次在映射事实服务内同事务递增）→ 经授权事实门面 `recycleGrantsOnResources` 回收授权行及 `depend_on` 子权限，返回受影响角色与服务编码。失效登记（`PermissionChangeContext.markRoles` / `markServiceCodes`）留在调用方，因为各路径还要并入别的角色来源：资源删除并入 `AUTO_DEP` 重算结果，类型删除并入类型级授权的持有角色。
- **调用位置**：三条路径都在资源行软删之前调用共享方法。映射行与授权行的盘点只读各自的表，不依赖资源行有效性，与资源行软删的先后不改变盘点结果；删除路径与映射行、授权行的写入口共持 `RESOURCE_ENTITY` 树写锁，事务内三段软删的先后不产生新的并发交错。统一排在前面是为三条路径同形：资源删除入口对映射行与服务编码的盘点仍先于首个写入，授权行盘点在门面内先于授权行软删。
- **结果等价**：合并前后，映射行与所属服务准入快照配置代次、授权行及子权限、`role_grant_version`、登记的角色与服务编码集合逐项一致。
- **类型删除的顺序**：`deleteTypesByIds` 先软删类型行与逻辑关系行，再对 TYPE_DEFINITION 投影行做级联（映射行软删 → 投影行授权回收 → 投影行软删），最后软删类型级授权行（含 `depend_on` 子权限）。共享方法只承接投影行足迹这一段，类型级授权行不经过它。原「映射行、投影行、投影行授权」的交错顺序已由共享方法取代：共享方法是一整段，中间不再插入投影行软删。
- **锁与写入边界不变**：共享方法不取锁，调用方继续在已持 `RESOURCE_ENTITY` 锁的事务内调用。授权行写入仍只经授权事实门面，共享方法不放进授权事实门面（保持其 mapper-only 硬契约）。`GrantRowWriteBoundaryTest` 与 `ResourceSoftDeleteBoundaryTest` 的白名单不变；`ResourceFootprintRecycleBoundaryTest` 逐入口锁定两个回收入口的生产调用点只有共享方法本身（方法级：同类其他方法直接调用同样失败）。
- **阶段二最终验收**：本卡是阶段二最后一张卡，`done` 即标志阶段二达成准出条件，解锁阶段三（SAS OAuth2/OIDC、网关非对称签名与两层快照、SDK 解耦）拆卡与启动。

## 验收对照

- [x] 资源删除（`deleteResources`）、投影清理的目标侧回收、类型删除（`deleteTypesByIds` 的 TYPE_DEFINITION 投影级联）对「指向被删资源行的 API 映射行软删、授权行及 `depend_on` 子权限回收」只经 `ResourceDeletionDomainService` 的同一个领域方法实现；`ResourceApiMappingDomainService.softDeleteWithResources` 与 `RoleResourcePermissionDomainService.recycleGrantsOnResources` 的生产调用方只剩该方法的实现类（架构测试锁定）。
- [x] 合并前后数据结果逐项一致：映射行与所属服务准入快照配置代次、授权行及子权限、`role_grant_version`、登记的角色与服务编码集合；`deleteTypesByIds` 先处理 TYPE_DEFINITION 投影行、后软删类型级授权行的顺序不变。
- [x] `ResourceDeletionDomainServiceImplTest`、`ProjectionCleanupDomainServiceImplTest`、`TypeDefinitionAppServiceImplTest` 按共享方法重写断言后通过；类型删除路径的映射行随行软删有回归锁；`ProjectionCleanupPgIT`、`TypeDefinitionProjectionPgIT`、`InterfaceAdmissionPgIT` 通过。
- [x] 共享方法不取锁，调用方仍在已持 `RESOURCE_ENTITY` 锁的事务内调用；`GrantRowWriteBoundaryTest`、`ResourceSoftDeleteBoundaryTest` 白名单不变且双向锁定通过。
- [x] 重构方案 §4.1、§5.1，服务架构「投影软删级联统一入口」与权限面编码规范 §5 的入口表述同步为共享方法，不再有各自编排的描述。
- [x] 阶段二最终验收（自 T-ACCESS-177 移入）：确认本机 9100 端口空闲后，根目录执行 `mvn clean install -DskipTests` 与完整回归 `mvn test -T 1C`（不带 `-DskipE2E` 与 `-DskipHeavyIT`，整文件落盘），全模块测试、容器组与 E2E（含操作覆盖传播跨服务用例）全部 0 失败 0 跳过；零残留复扫确认三条删除路径不再有各自编排的调用；T-ACCESS-169 ~ T-ACCESS-177 与 T-ACCESS-179 的 `design_writeback` 全部 `done`。

## 非目标 / 遗留

- 不把 TYPE_DEFINITION 投影行的资源行软删并入 `deleteResources`，不改变各路径的波及集、取锁顺序与失效广播范围。
- 不改授权事实门面、`AutoGrantMaterializationDomainService` 与依赖编译的现有行为。

## 完成记录

- **共享方法**：`ResourceDeletionDomainService.recycleResourceFootprint(tenantId, resourceIds, deletedAt)` 入口先对 `resourceIds` 去重升序（忽略 `null`），再按批盘点映射行、按批软删，服务编码取自行上并滤掉空值，随后经授权事实门面以同一 `deletedAt` 回收授权行；返回的 `FootprintRecycleResult(roleIds, serviceCodes)` 是不可变集合，入参为空时返回空结果且不产生任何交互。方法体不取锁、不软删资源行、不动关系行、依赖图与 `AUTO_DEP`、不登记失效。
- **三条路径**：`deleteResources` 用共享方法的返回值替换原有的盘点与登记，受影响角色仍为「被删授权行的持有角色 ∪ `AUTO_DEP` 真实增删的角色」；`ProjectionCleanupDomainServiceImpl` 的私有方法由 `recycleTargetGrants` 更名 `recycleProjectionFootprint`（对应用户侧包装同步更名 `recycleUserProjectionFootprint`），只负责调用共享方法并登记返回值，不再依赖授权事实门面与映射事实服务；`deleteTypesByIds` 不再自行盘点映射行，投影级联段只剩共享方法调用、登记与投影行软删。
- **架构锁定**：`ResourceFootprintRecycleBoundaryTest` 基于 ArchUnit 字节码级调用图与方法引用扫描 `softDeleteWithResources` 与 `recycleGrantsOnResources` 的全部生产调用点，逐入口声明双向锁定——目标类与方法必须真实声明，且调用点集合恰为 `ResourceDeletionDomainServiceImpl#recycleResourceFootprint`（方法级精度，防同类其他方法绕过、实现类内部无限定符自调漏网及无关类同名方法误报）；负向自证经独立夹具 `FootprintRecycleBypassFixture` 覆盖直接调用、方法引用、同类错误方法、无关同名方法与改名死条目。
- **类型删除路径的回归锁**：`TypeDefinitionAppServiceImplTest` 断言类型行软删 → 共享方法（投影行 ID）→ 投影行软删的顺序，并断言共享方法返回的角色与服务编码被登记失效；`TypeDefinitionProjectionPgIT` 的删除级联用例在投影行上挂一条 API 映射行，断言删除后映射行软删且所属服务的 `config_generation` 恰好递增一次。
- **回归锁在目标错误变体下失败的实证**：在类型删除路径与统一删除入口的另一个方法里各加一处直接调用授权回收（共享方法调用保留），架构断言以多出 `TypeDefinitionAppServiceImpl#deleteTypesByIds` 与 `ResourceDeletionDomainServiceImpl#deleteResources` 两个调用点失败；把类型删除路径的共享方法调用整段去掉，两个类型删除用例以未调用共享方法失败；保留授权回收、只去掉映射行软删，共享方法的单测以未调用映射行软删失败、容器用例在映射行断言处失败（用例全部实跑，无跳过）。
- **与卡面原口径的差异**：
  - 共享方法是一整段，无法保持「映射行软删 → 投影行软删 → 投影行授权回收」的交错顺序。三条路径统一改为在资源行软删之前调用：资源删除里资源行软删挪到映射行与授权行之后，类型删除里投影行授权回收挪到投影行软删之前，投影清理不变。落盘结果与并发交错不变（见「当前口径」的调用位置）。
  - 类型删除路径的映射行盘点由单条未分批查询变为共享方法内的分批盘点。
  - 完整回归命令带 `-De2e.forkCount=1`（不是跳过开关）：让 E2E 单 fork 串行，避免多 fork 下单个 fork 的 Docker 探测失败造成整类跳过。
  - 回写面在卡面所列文档之外增加能力包结构契约（共享方法的消费方口径）。
- **文档回写**：[重构方案](../design/iam-architecture-refactoring-design.md) §4.1、§5.1；[服务架构](../design/access-service-architecture.md)「投影软删级联统一入口」；[能力结构](../design/access-service-capability-structure.md) resource 节与 projection 豁免注记；`.claude/rules/permission-coding-standards.md` §5（资源行足迹回收只经共享方法、两个回收入口不得直接调用）。两个回收入口的 Javadoc 改为「生产调用方只有共享方法」。
- **回写状态核对**：T-ACCESS-169 ~ T-ACCESS-177 与 T-ACCESS-179 的 `design_writeback` 均为 `done`。

回归证据（2026-12-12，基线 `e19212970` 加本次工作区）：

- 本机 9100/8080/9300 端口空闲、Docker 引擎在线。根目录 `mvn clean install -DskipTests`：BUILD SUCCESS。随后 `mvn test -T 1C -De2e.forkCount=1`（含 e2e 与 heavy，不带 `-DskipE2E` 与 `-DskipHeavyIT`，输出整文件保存后解析）：BUILD SUCCESS，12 个 reactor 模块全部 SUCCESS，3447 项 0 失败 0 错误 0 跳过。日志的 execution 汇总行合计与各模块 `TEST-*.xml` 的 testcase 条目合计一致（access-service 2724、common 143、perm-common 103、perm-registration-starter 19、perm-client-starter 30、gateway 202、example-service 176、sdk-host-probe 4、sdk-host-probe-log4j2 1、e2e 45）。回归前后工作区指纹一致（全部未提交文件的 SHA-256），回归期间无文件改动，回归之后只改写任务卡。
- E2E 全部实跑：`BasicRoleGrantVerticalSliceE2EIT` 12 项含操作覆盖传播三步，`ExampleBusinessFinalCheckE2EIT` 19 项，`ExampleProtectedApiE2EIT` 12 项。heavy 组 `InterfaceAdmissionHeavyPgIT` 与 `ResourcePublicationHeavyPgIT` 实跑。
- 未实测项：E2E 只在单 fork 串行形态下实跑，`e2e.forkCount=3` 并行形态下未单独验证。
