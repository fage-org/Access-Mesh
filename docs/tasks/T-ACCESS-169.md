---
doc_type: task
id: T-ACCESS-169
title: 类型强约束列结构化、去物理外键、类型关系表与业务域简化（2A-1）
status: done
plan: docs/plans/iam-architecture-refactoring-plan.md
domain: cross-service
design_refs:
  - docs/design/iam-architecture-refactoring-design.md#s2-2-type-columns
  - docs/design/iam-architecture-refactoring-design.md#s2-3-biz-domain
  - docs/design/iam-architecture-refactoring-design.md#s5-2-type-relation
  - docs/design/resource-association.md
  - docs/design/access-service-api-contract.md#type-lifecycle
  - docs/design/access-service-api-contract.md#domain-classify
  - docs/design/access-service-api-contract.md#resource-association-contract
  - docs/design/dto-field-coverage.md
  - docs/design/project-rules.md#133-设计原则
depends_on:
  - T-ACCESS-168
acceptance:
  - "Flyway `V1__init_schema.sql` 完成：`type_definition` 新增 `managed_mode`/`sync_source_service`/`association_mode`/`grant_origin_role_id` 强约束列与 CHECK；移除 `resource_association` 三条物理外键使全库零物理外键；新增 `resource_type_relation`（含 `relation_kind` 且无 `*` 通配）；淘汰 `domain_config` 表，`biz_domain` 新增 `classification_declared` 并新增 `biz_domain_resource_type`。"
  - "类型定义、资源关系守卫、子权限白名单与业务域分类服务全部切换至结构化列与两张逻辑关系表：取消 `SUB_PERM` 通配 `*`（`ALLOW_ALL`），删除 `domain_config` 全链与零调用分类方法（`matchesTypeCode`/`getClassifiedTypeCodes`/`DOMAIN_ONLY`），多域重叠查询按 `biz_domain.id ASC` 确定性排序，类型码全大写标准化。"
  - "前端类型设置页、业务域管理页、资源关联工具、`tools/contracts/dto-fields.json` 及 `tools/`/`e2e` 夹具同批完成迁移，不再读写旧 `type_definition.extra` 安全键与 `/api/access/domain-config/*`。"
  - "`AccessServiceSchemaPostgresTest`（零物理外键与新表/列约束）、类型/业务域/资源关系容器测试、后端单测及前端 `typecheck`/`lint:check`/`test`/`contracts:check`/`build` 全部通过。"
design_writeback:
  required: true
  status: done
last_updated: 2026-12-07
---

## 背景

依据[重构方案 §2.2](../design/iam-architecture-refactoring-design.md#s2-2-type-columns)、[§2.3](../design/iam-architecture-refactoring-design.md#s2-3-biz-domain) 与 [§5.2](../design/iam-architecture-refactoring-design.md#s5-2-type-relation)，当前类型所有权、关联模式、授权根与父类型声明混存于无 Schema 的 `type_definition.extra` JSONB，子权限白名单与域分类混存于自由 JSON 表 `domain_config`，且 `resource_association` 残留三条物理外键违背仓库零物理外键原则。作为阶段二里程碑 2A 首卡，本卡先完成类型、类型关系与业务域的数据模型结构化改造，并同批联动前端与夹具，为 2A 后续统一删除及 2B/2C 奠定干净的元数据底座。

## 范围

| 位置 | 改动内容 |
|---|---|
| `V1__init_schema.sql` | `type_definition` 新增 `managed_mode`、`sync_source_service`、`association_mode`、`grant_origin_role_id` 及 CHECK 约束；删除 `resource_association` 三条 `FOREIGN KEY`（`fk_resource_association_primary`/`exclusive`/`shared`）；新建 `resource_type_relation(id, tenant_id, parent_type_id, child_type_id, relation_kind, created_at, created_by)`；删除 `domain_config` 表；`biz_domain` 新增 `classification_declared BOOLEAN NOT NULL DEFAULT false`；新建 `biz_domain_resource_type(id, tenant_id, biz_domain_id, resource_type_id, created_at, created_by)`；同步更新租户基线种子函数。 |
| `access-service`（`type`/`resource`/`domain`/`grant`/`bootstrap`） | `TypeDefinition`、`ResourceTypeOwnershipGuard`、`ResourceAssociationDomainService`、`PermissionGrantPlanDomainService`、`BizDomainAppService`、`DomainClassifyService` 切离旧 `extra` 安全键与 `domain_config`；取消 `SUB_PERM` 通配 `*`（`ALLOW_ALL`）；删除 `DomainConfigController`/`AppService`/`Entity`/`Mapper`/DTO 与对应自举路由；删除 `matchesTypeCode`/`getClassifiedTypeCodes`/`DOMAIN_ONLY` 等零调用方法；多域重叠查询按 `biz_domain.id ASC` 稳定排序。 |
| `frontend` + `tools/contracts/dto-fields.json` + `e2e` | 类型定义页、业务域页、资源关联工具迁移至新强类型字段与关系接口，移除 `domain-config` API 与表单逻辑；更新 DTO 字段契约清单与 `HttpApiPathSnapshotTest`（`/api/access/domain-config/*` 入退役清单）；同步更新 `tools/` 与 `e2e` 夹具。 |

## 当前口径

- **全库零物理外键**：移除 `resource_association` 物理外键后，同租户目标存在性校验与软删级联由 `RESOURCE_ENTITY` 锁内领域服务统一保障。
- **类型引用口径**：高频事实表（`operation_permission`、`resource_entity`、`role_resource_permission`）沿用 `resource_type INT`（`type_value`）；元数据关系表（`resource_type_relation`、`biz_domain_resource_type`）使用 `type_definition.id` 逻辑关联。
- **`resource_type_relation` 职责隔离**：`ASSOCIATION_PARENT` 写时执行 `ResourceTypeOwnershipGuard` 全部父类型不变量（自定义、父类型 `association_mode = NONE`、`SYNC`、非内部投影、`EXCLUSIVE` 同来源服务），且运行时自动允许作为该主类型的授权子权限；`SUB_PERM_CHILD` 独立维护普通子权限白名单，不按业务域分叉，且彻底取消 `*` 通配。
- **全局域双态语义**：`biz_domain.classification_declared = true` 且关联表无行表示显式空集；`false` 表示无声明动态补集（未被其他域认领的资源类型）；运行时鉴权管线继续不感知业务域。
- **`type_definition.extra`**：仅保留纯展示或非安全扩展属性，禁止再写入 `managedMode`/`syncSourceService`/`associationMode`/`associationParentTypeCodes`/`grantOriginRole`。2026-12-07 用户确认修订 [U006②](../design/iam-task-closure.md#clear-fields)：原安全键已移出 `extra`，拒绝清空的理由消失，`type-definition/update` 允许 `extraClear=true` 将纯扩展 `extra` 清空为 NULL（与 `extra` 同传仍拒绝）。
- **停用来源服务下更新与业务域更新保护（2026-12-07 评审拍板）**：① `type-definition/update` 仅在新建或 `(managedMode, syncSourceService)` 相对现值实际变更时校验来源服务启用，未变时放行名称、描述、扩展属性、子权限白名单与所有者迁移（同时兼容 API 省略字段与管理台整单回传）；② `biz-domain/update` 传入 `classificationDeclared=true` 时必须伴随非 null 的 `resourceTypeCodes`（省略拒绝 `20044`，清空须显式传 `[]`；`create` 维持现状），`resourceTypeCodes` 复用到统一编码校验（上限 200、禁空白/`*`/非法字符/重复项）。

## 验收对照

- [x] Flyway `V1__init_schema.sql` 完成：`type_definition` 新增 `managed_mode`/`sync_source_service`/`association_mode`/`grant_origin_role_id` 强约束列与 CHECK；移除 `resource_association` 三条物理外键使全库零物理外键；新增 `resource_type_relation`（含 `relation_kind` 且无 `*` 通配）；淘汰 `domain_config` 表，`biz_domain` 新增 `classification_declared` 并新增 `biz_domain_resource_type`。
- [x] 类型定义、资源关系守卫、子权限白名单与业务域分类服务全部切换至结构化列与两张逻辑关系表：取消 `SUB_PERM` 通配 `*`（`ALLOW_ALL`），删除 `domain_config` 全链与零调用分类方法（`matchesTypeCode`/`getClassifiedTypeCodes`/`DOMAIN_ONLY`），多域重叠查询按 `biz_domain.id ASC` 确定性排序，类型码全大写标准化。
- [x] 前端类型设置页、业务域管理页、资源关联工具、`tools/contracts/dto-fields.json` 及 `tools/`/`e2e` 夹具同批完成迁移，不再读写旧 `type_definition.extra` 安全键与 `/api/access/domain-config/*`。
- [x] `AccessServiceSchemaPostgresTest`（零物理外键与新表/列约束）、类型/业务域/资源关系容器测试、后端单测及前端 `typecheck`/`lint:check`/`test`/`contracts:check`/`build` 全部通过。

## 回归证据（2026-12-07）

- **后端定向单测（含架构边界、快照与清空协议）**：`mvn test -pl access-service -DskipTestcontainers=true -Dtest="TypeDefinitionAppServiceImplTest,ResourceTypeOwnershipGuardTest,BizDomainAppServiceImplTest,DomainClassifyServiceImplTest,ClearFieldProtocolValidationTest,AccessServiceArchitectureTest,QueryBoundaryArchitectureTest,ErrorCodeContractTest,HttpApiPathSnapshotTest"` → `Tests run: 167, Failures: 0, Errors: 0, Skipped: 0`（此前全量 `mvn test -pl access-service -DskipTestcontainers=true` 运行 1,876 项，除已修复的 `TypeDefinitionAppServiceImplTest` 多余 stub 外其余 1,875 项全绿）。
- **后端受影响真实 PG/Redis 容器测试**：`mvn test -pl access-service -Dit.forkCount=1 -DfailIfNoTests=false -Dtest="AccessServiceSchemaPostgresTest,FlywayEmptyDatabaseBootPgIT,BizDomainClassificationPgIT,TypeDefinitionProjectionPgIT,ResourceAssociationDomainPgIT,ExplicitClearFieldsPgIT"` → `Tests run: 77, Failures: 0, Errors: 0, Skipped: 0`（`AccessServiceSchemaPostgresTest` 26、`FlywayEmptyDatabaseBootPgIT` 6、`BizDomainClassificationPgIT` 8、`TypeDefinitionProjectionPgIT` 9、`ResourceAssociationDomainPgIT` 20、`ExplicitClearFieldsPgIT` 8）。
- **前端五项门禁**：`frontend/` 依次执行 `pnpm contracts:check`（42 组通过）、`pnpm test`（58 文件 / 692 项通过，含新增 `type-def/utils/hook.spec.ts` 4 项）、`pnpm typecheck`、`pnpm lint:check`、`pnpm build` 全部通过。
- **未运行范围**：跨服务 E2E 与全模块 `mvn test -T 1C` 留待阶段二联合收口 [T-ACCESS-177](T-ACCESS-177.md) 执行。

## 非目标 / 遗留

- 不在本卡处理操作位掩码去除（归 [T-ACCESS-172](T-ACCESS-172.md)）或统一资源删除入口（归 [T-ACCESS-171](T-ACCESS-171.md)）。
- 不在本卡改动 `sys_org`、`sys_user_org`、`sys_menu` 投影与角色类型清理（归 [T-ACCESS-170](T-ACCESS-170.md)）。
- 其余不在本卡 `design_refs` 内的活文档大篇幅回写（`docs/design/frontend/biz-domain.md`、`docs/design/frontend/type-definition.md`、`docs/design/frontend/permission-grant.md`、`docs/design/engine/overview.md`、`docs/design/engine/core-flows.md`、`docs/design/engine/implementation.md` §1 包树、`docs/design/access-service-architecture.md:485`、`docs/design/project-rules.md:155`、`example-service/examples/permission-demo.md`、`docs/design/example-permission-demo.md`）按 2026-12-07 评审拍板统一移交 [T-ACCESS-177](T-ACCESS-177.md) 在阶段二零残留与权威基线回写中一并处理。
