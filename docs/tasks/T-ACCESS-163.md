---
doc_type: task
id: T-ACCESS-163
title: Flyway 唯一 DDL 基线与测试基建切换
status: done
plan: docs/plans/iam-architecture-refactoring-plan.md
domain: cross-service
design_refs:
  - docs/design/iam-architecture-refactoring-design.md#s8-3-flyway-template
  - docs/design/schema/access-service.sql
  - docs/design/access-service-rebuild-runbook.md
  - docs/design/access-service-architecture.md
  - docs/design/project-rules.md#133-设计原则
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
  status: done
last_updated: 2026-12-05
---

## 背景

依据[重构方案 §8.3](../design/iam-architecture-refactoring-design.md#s8-3-flyway-template)，切换前的表结构依赖手工维护与执行的 `docs/design/schema/access-service.sql`，测试基建、本地 Docker Compose 与运维文档各自读取该 SQL 文件，应用启动本身不建表，缺乏受控的迁移基线。作为阶段一首卡，先立 Flyway 唯一 DDL 编辑源，后续阶段一与阶段二全部表结构变更直接维护 `V1__init_schema.sql`，避免反复修改旧 SQL 再二次搬迁。

## 范围

| 位置 | 实施前 | 实施结果 |
|---|---|---|
| `access-service/pom.xml` | 无 Flyway 依赖 | 引入 `spring-boot-starter-flyway`（含 `flyway-core` 与 Boot 4 的独立自动配置模块 `spring-boot-flyway`）和 `flyway-database-postgresql`，版本由 Boot BOM 托管 |
| `access-service/src/main/resources/db/migration/V1__init_schema.sql` | 不存在 | 承接现行完整 DDL 作为唯一权威编辑源（首个正式版本发布前允许随重构重写 `V1`）；仅文件头注释改为 Flyway 执行规则，建表段起内容不变 |
| `access-service/src/main/resources/application.yml` | 无 Flyway 配置 | 开启 Flyway 自动迁移（空库建表、校验 checksum、保持 `initialize_tenant_baseline` 函数可执行）；注释写明连接池上限须 ≥2 |
| `docs/design/schema/access-service.sql` | 手工维护的完整 SQL 文件 | 改为指向 `V1__init_schema.sql` 的说明文件，禁止双源维护；全文为注释，执行为空操作 |
| `access-service/.../it/ItInfra.java`、`test-support/.../PgTestInfra.java`、`AccessServiceSchemaPostgresTest.java` | 直接读取 `../docs/design/schema/access-service.sql` 经 JDBC 执行 | 统一切换为 Flyway API 执行迁移建库，保留模板库克隆与空库结构断言 |
| `access-service/.../schema/FlywayEmptyDatabaseBootPgIT.java` | 不存在 | 新增回归锁：应用按 `application.yml` 装配的 Flyway 在空库上完成迁移、基线函数可调用、重复启动只校验、旧库与 checksum 漂移两种库启动 fail-fast |
| `docker-compose.yml`、`docs/ops/*`、`e2e/*` | compose 挂载该 DDL 作 initdb 脚本；E2E 读该 DDL 建 access 库 | compose 只提供空库，由应用启动迁移建成；E2E 改为测试侧调 Flyway 迁移，example-service 子进程以 `spring.flyway.enabled=false` 隔离类路径带入的 Flyway；运维文档改述 Flyway 流程与两种 fail-fast 的处置。保留 `example-service.sql` 原状 |
| `tools/*`、`.github/workflows/ci.yml` | 卡面按「挂载或读取该 DDL」列为本卡范围 | 实施时核实两处从未引用该 DDL，无切换面 |

## 当前口径

- **唯一编辑源**：全仓一切 `access-service` DDL 变更只改 `access-service/src/main/resources/db/migration/V1__init_schema.sql`；项目尚未正式上线，首个正式版本发布前允许直接重写 `V1`，发布后严禁修改已发布版本文件。
- **范围边界**：本卡只做迁移机制与基建切换，**不提前删除或新增业务表列**（删租户审计表归 [T-ACCESS-164](T-ACCESS-164.md)，删平台杂项表归 [T-ACCESS-165](T-ACCESS-165.md)，租户门禁与凭据版本加列归 [T-ACCESS-167](T-ACCESS-167.md)）。
- **新租户初始化**：保留现有 `initialize_tenant_baseline` SQL 函数与可重入固定图初始化，不建设 `sys_tenant.baseline_version` 及老租户增量升级状态机（[重构方案 §8.3](../design/iam-architecture-refactoring-design.md#s8-3-flyway-template)）。
- **旧库处置（不自动收编）**：`spring.flyway.baseline-on-migrate=false`。非空且无 `flyway_schema_history` 的库（切换前手工执行过 DDL 的 dev/验收库）启动 fail-fast，报 `Found non-empty schema(s) "public" but no schema history table`；`V1` 被重写后带着已迁移的库启动同样 fail-fast，报 `Migration checksum mismatch`。两种情况都按[重建 Runbook](../design/access-service-rebuild-runbook.md) 清库重建。不设 `baseline-on-migrate` 收编旧库：收编会跳过 checksum 校验，把结构未知的库当作 V1 继续启动。
- **连接池上限须 ≥2**：Flyway 在 Spring 上下文启动路径上同时持有主连接与迁移连接（当前 `flyway-core` 版本固定两条，无单连接模式），连接池上限为 1 的实例启动失败并报 `HikariPool-… Connection is not available … (total=1, active=1 …)`；默认上限 10 不受影响。迁移先于业务 Bean 的启动读库执行，`JobAppServiceImpl` 等启动期读库组件无需 `@DependsOnDatabaseInitialization`；种子缺失导致启动失败的报错提示指向迁移脚本与租户基线初始化。
- **数据库运行账号须有 schema 的 `CREATE` 权限**：建表由应用启动时的 Flyway 执行，只授予 DML 权限的账号启动时报 `permission denied for schema public`。PostgreSQL 16 的 `public` schema 归数据库属主，属主账号天然具备；独立最小权限账号须显式 `GRANT CREATE ON SCHEMA public`。迁移脚本不含 `CREATE EXTENSION`、`CREATE SCHEMA`、`GRANT`，无需超级用户。
- **测试侧**：`ItInfra` 模板库由 Flyway 迁移建成，模板含 `flyway_schema_history`，应用上下文启动只校验 checksum。`PgTestInfra` 经 `SchemaInitializer` 接收建库方式、不绑定迁移工具，example-service 仍走原 DDL 路径。以下上下文关闭应用启动迁移（`spring.flyway.enabled=false`）：H2 上下文装配轨（无 Flyway 支持模块）；「空库手工建部分表」通道（`ItInfra.register(..., false)`，`V1` 是 PostgreSQL 专用 DDL 且该通道本身不是空库）；连接池钉死为 1 条的 `LoginSessionPgIT`（见上一条）。「空库 + 应用自身迁移」由 `FlywayEmptyDatabaseBootPgIT` 锁定。
- **E2E**：测试侧用同一份类路径迁移脚本对空容器库执行 Flyway，再写入种子数据；随后启动的服务子进程只做 checksum 校验。example-service 子进程复用 e2e 测试类路径，Flyway 自动配置会在 example 库上生效并 fail-fast，须由 `exampleServiceArgs` 显式关闭（gateway 子进程无数据源，不受影响）。

## 验收对照

- [x] 引入 Flyway 依赖并建立 `access-service/src/main/resources/db/migration/V1__init_schema.sql` 作为唯一权威 DDL 编辑源；应用连接空 PostgreSQL 库启动时由 Flyway 自动完成建表、索引、约束、基线函数与初始种子初始化。（`FlywayEmptyDatabaseBootPgIT`）
- [x] `docs/design/schema/access-service.sql` 转为指向 Flyway 迁移目录的索引说明，不再双源手工维护 DDL。
- [x] `ItInfra`（含底层 `PgTestInfra`）与 `AccessServiceSchemaPostgresTest` 统一切换为通过 Flyway 执行空库建库与结构验证，模板库初始化与 `initialize_tenant_baseline(1)` 语义保持通过。（`AccessServiceSchemaPostgresTest` 与依赖模板库的容器组用例）
- [x] `docker-compose.yml`、`docs/ops/*`、`tools/*`、`e2e/*` 与 `.github/workflows/ci.yml` 中引用原 `docs/design/schema/access-service.sql` 初始化数据库的入口全部切换至 Flyway 或明确说明由应用 Flyway 自动初始化。（`tools/*` 与 `.github/workflows/ci.yml` 经核实无引用面）
- [x] 定向容器测试 `AccessServiceSchemaPostgresTest` 与 `access-service` 单测轨道全部通过。

## 非目标 / 遗留

- 不迁移 `example-service` 演示库 DDL（`docs/design/schema/example-service.sql` 保持原状）。
- 不提前建设 `sys_tenant.baseline_version` 或老租户增量迁移框架。

## 完成记录

实施与验证完成于 2026-12-05。

**回归证据（2026-12-05，最终代码）**

- 全量收口回归：`mvn -B test -T 1C`（12 个模块，含容器组、E2E 与大规模用例）→ BUILD SUCCESS，19 分 28 秒。按 surefire 报告逐用例统计 3269 项，0 失败 0 跳过：access-service 2672（单测 2044 + 容器 628）、example-service 176、gateway 152、e2e 42、common 119、perm-common 54、perm-client 30、perm-registration 19、sdk-host-probe 4 与 1。
- 定向容器测试：`mvn -B test -pl access-service -am -Dtest='AccessServiceSchemaPostgresTest,FlywayEmptyDatabaseBootPgIT' -Dsurefire.failIfNoSpecifiedTests=false` → BUILD SUCCESS，36 项（30 + 6），0 失败 0 跳过。
- 单测轨道：`mvn -B clean test -pl access-service,example-service -am -DskipTestcontainers=true` → BUILD SUCCESS，2357 项，0 失败 0 跳过。
- 切换时点等价性：`V1__init_schema.sql` 建表段起与原 DDL 逐字节一致；真实 PostgreSQL 16 上 Flyway 建成的对象与原 DDL 直接执行逐项一致（表/列/索引/约束/序列/函数/触发器/注释，本机临时实例验证）。
- 文档：全仓相对链接检查零断链；「无迁移框架」「权威 DDL 原样执行」「Compose 首启执行 DDL」类旧措辞零残留。

**引入 Flyway 带来的约束及回归锁**

- 数据源连接池上限须 ≥2。`LoginSessionPgIT` 为证明登录链路不借第二条连接把连接池钉死为 1 条，开启应用启动迁移时该类 4 个用例报 `flywayInitializer … Connection is not available (total=1, active=1)`；该类关闭应用启动迁移后通过。约束写入 `application.yml` 注释、[部署基线](../ops/deployment.md)、[重建 Runbook](../design/access-service-rebuild-runbook.md) 常见问题表与[测试规范](../../.claude/rules/testing-standards.md)。
- e2e 测试类路径含 Flyway，example-service 子进程须显式关闭。`ExampleProtectedApiE2EIT` 与 `ExampleBusinessFinalCheckE2EIT` 不关闭时 example-service 子进程启动即报 `Found non-empty schema(s) "public" but no schema history table`；两类 `exampleServiceArgs` 加 `spring.flyway.enabled=false` 后通过。注意事项记入 `e2e/pom.xml` 注释与 `AGENTS.md`。
- 数据库运行账号须有 schema 的 `CREATE` 权限（见当前口径）。容器测试与 Compose 默认使用数据库属主账号，权限不足的形态没有回归锁；约束写入[部署基线](../ops/deployment.md) §6 与[重建 Runbook](../design/access-service-rebuild-runbook.md) 常见问题表。

**未确认**

- Nacos 配置中心对新增 `spring.flyway.*` 键有无覆盖未核（实施时本机 Nacos 未运行；远程配置优先级高于本地 `application.yml`）。
- OWASP 依赖扫描未在本地执行（CI 对应 job 为门禁）。
