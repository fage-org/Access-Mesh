---
doc_type: task
id: T-ACCESS-163
title: Flyway 唯一 DDL 基线与测试基建切换
status: proposed
plan: docs/plans/iam-architecture-refactoring-plan.md
domain: cross-service
design_refs:
  - docs/design/iam-architecture-refactoring-design.md#s8-3-flyway-template
  - docs/design/schema/access-service.sql
  - docs/design/access-service-rebuild-runbook.md
  - docs/ops/deployment.md
  - docs/ops/engineering-baseline.md
depends_on: []
acceptance:
  - "引入 Flyway 依赖并建立 `access-service/src/main/resources/db/migration/V1__init_schema.sql` 作为唯一权威 DDL 编辑源；应用连接空 PostgreSQL 库启动时由 Flyway 自动完成建表、索引、约束、基线函数与初始种子初始化。"
  - "`docs/design/schema/access-service.sql` 转为指向 Flyway 迁移目录的索引说明，不再双源手工维护 DDL。"
  - "`ItInfra`（含底层 `PgTestInfra`）与 `AccessServiceSchemaPostgresTest` 统一切换为通过 Flyway 执行空库建库与结构验证，模板库初始化与 `initialize_tenant_baseline(1)` 语义保持通过。"
  - "`docker-compose.yml`、`docs/ops/*`、`tools/*`、`e2e/*` 与 `.github/workflows/ci.yml` 中引用原 `docs/design/schema/access-service.sql` 初始化数据库的入口全部切换至 Flyway 或明确说明由应用 Flyway 自动初始化。"
  - "定向容器测试 `AccessServiceSchemaPostgresTest` 与 `access-service` 单测轨道全部通过。"
design_writeback:
  required: true
  status: pending
last_updated: 2026-12-04
---

## 背景

依据[重构方案 §8.3](../design/iam-architecture-refactoring-design.md#s8-3-flyway-template)，现行表结构依赖手工维护与执行的 `docs/design/schema/access-service.sql`，应用启动、`ItInfra`、`AccessServiceSchemaPostgresTest`、本地 Docker Compose 与运维脚本各自读取 SQL 文件，缺乏受控的迁移基线。作为阶段一首卡，先立 Flyway 唯一 DDL 编辑源，后续阶段一与阶段二全部表结构变更直接维护 `V1__init_schema.sql`，避免反复修改旧 SQL 再二次搬迁。

## 范围

| 位置 | 实施前 | 目标 |
|---|---|---|
| `pom.xml` / `access-service/pom.xml` | 无 Flyway 依赖 | 引入与 Spring Boot 4 匹配的 `flyway-core` + `flyway-database-postgresql` |
| `access-service/src/main/resources/db/migration/V1__init_schema.sql` | 不存在 | 承接现行完整 DDL 作为唯一权威编辑源（首个正式版本发布前允许随重构重写 `V1`） |
| `access-service/src/main/resources/application*.yml` | 无 Flyway 配置 | 开启 Flyway 自动迁移（空库建表、校验 checksum、保持 `initialize_tenant_baseline` 函数可执行） |
| `docs/design/schema/access-service.sql` | 手工维护的完整 SQL 文件 | 改为指向 `V1__init_schema.sql` 的说明文件，禁止双源维护 |
| `access-service/.../it/ItInfra.java`、`test-support/.../PgTestInfra.java`、`AccessServiceSchemaPostgresTest.java` | 直接读取 `../docs/design/schema/access-service.sql` 经 JDBC 执行 | 统一切换为 Flyway API 执行迁移建库，保留模板库克隆与空库结构断言 |
| `docker-compose.yml`、`tools/*`、`docs/ops/*`、`e2e/*`、`.github/workflows/ci.yml` | 挂载或读取 `docs/design/schema/access-service.sql` | 移除重复手工建表挂载或改由应用 Flyway 初始化，保留 `example-service.sql` 原状 |

## 当前口径

- **唯一编辑源**：切换完成后，全仓一切 `access-service` DDL 变更只改 `access-service/src/main/resources/db/migration/V1__init_schema.sql`；项目尚未正式上线，首个正式版本发布前允许直接重写 `V1`，发布后严禁修改已发布版本文件。
- **范围边界**：本卡只做迁移机制与基建切换，**不提前删除或新增业务表列**（删租户审计表归 [T-ACCESS-164](T-ACCESS-164.md)，删平台杂项表归 [T-ACCESS-165](T-ACCESS-165.md)，租户门禁与凭据版本加列归 [T-ACCESS-167](T-ACCESS-167.md)）。
- **新租户初始化**：保留现有 `initialize_tenant_baseline` SQL 函数与可重入固定图初始化，不建设 `sys_tenant.baseline_version` 及老租户增量升级状态机（[重构方案 §8.3](../design/iam-architecture-refactoring-design.md#s8-3-flyway-template)）。
- **PG 特性兼容**：`V1__init_schema.sql` 含 PostgreSQL PL/pgSQL 函数（`$$` 块）、部分唯一索引与 `NULLS NOT DISTINCT`，必须以真实 PostgreSQL 容器（Testcontainers）验证 Flyway 解析与执行无语法拆分问题。

## 验收对照

- [ ] 引入 Flyway 依赖并建立 `access-service/src/main/resources/db/migration/V1__init_schema.sql` 作为唯一权威 DDL 编辑源；应用连接空 PostgreSQL 库启动时由 Flyway 自动完成建表、索引、约束、基线函数与初始种子初始化。
- [ ] `docs/design/schema/access-service.sql` 转为指向 Flyway 迁移目录的索引说明，不再双源手工维护 DDL。
- [ ] `ItInfra`（含底层 `PgTestInfra`）与 `AccessServiceSchemaPostgresTest` 统一切换为通过 Flyway 执行空库建库与结构验证，模板库初始化与 `initialize_tenant_baseline(1)` 语义保持通过。
- [ ] `docker-compose.yml`、`docs/ops/*`、`tools/*`、`e2e/*` 与 `.github/workflows/ci.yml` 中引用原 `docs/design/schema/access-service.sql` 初始化数据库的入口全部切换至 Flyway 或明确说明由应用 Flyway 自动初始化。
- [ ] 定向容器测试 `AccessServiceSchemaPostgresTest` 与 `access-service` 单测轨道全部通过。

## 非目标 / 遗留

- 不迁移 `example-service` 演示库 DDL（`docs/design/schema/example-service.sql` 保持原状）。
- 不提前建设 `sys_tenant.baseline_version` 或老租户增量迁移框架。
