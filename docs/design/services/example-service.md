---
doc_type: design
title: Example Service 设计
status: adopted
domain: example-service
last_reviewed: 2026-11-09（T-ACCESS-153：演示场景表「报表范围权限」「条件权限」由「规划」订正为已交付——与持久化演示已交付事实对齐；「菜单/按钮权限」保留规划并注明无承接任务）
---

# Example Service 设计

本文档是 example-service 的精简设计入口。旧版完整设计已归档到 `../../archive/2026-04-28/example-service-design.full.md`，仅用于追溯。

## 持久化权限演示进度

[权限演示设计](../example-permission-demo.md)与[API 契约](../example-service-api-contract.md)为现役依据。独立业务库、元数据可靠发布、动态 SQL 行列过滤、CSV 导入、持久快照和内部定时任务已交付；[执行计划](../../archive/2026-10-20/example-permission-demo-plan.md)已完成并归档。[接入指南](../../../example-service/examples/permission-demo.md)与[联合场景包](../../../example-service/examples/permission-demo-scenarios.md)提供可执行脚本和请求预期。普通用户、双租户、同一主体联合权限变化及可执行 JAR 重启证据见 [T-ACCESS-142](../../archive/2026-10-20/tasks/T-ACCESS-142.md)。既有 hello/report 路由继续保留其内存探针和独有回归证据，不与持久业务数据混用。

## 职责边界

- 在核心主线稳定后，提供 AccessMesh 权限中心真实接入示例。
- 覆盖接口鉴权、菜单权限、按钮权限、范围权限、条件权限、权限查询等典型场景。
- 提供 Spring Boot starter、普通 Java SDK 和其他语言接口文档的参考集成方式与验证样板。
- 不作为生产业务系统模板的强制实现，只用于验证和展示权限中心能力。

## 已交付：单受保护接口（T-API-001）与业务最终检查路由族（T-ACCESS-061）

[首次接入操作示例](../../../example-service/examples/first-access.md)与配套 FULL 清单覆盖 hello、报表 view/list/create；VIEW 路径用 `EXAMPLE/report-1` 与 `report-2` 做允许/拒绝对照。示例实际报表为按租户隔离的内存数据，资源登记不会创建业务内容，重建示例容器会丢失运行期新建报表。当前租户已具权限但业务对象不存在时返回 30001，实例权限不足返回 30004，凭证认证失败等查询依赖故障返回 30005。固定候选的两租户凭证、授撤、对象隔离及防直调已由代理验证，详见 [T-ACCESS-133 证据](../../archive/2026-10-18/tasks/evidence/candidate-deployment/T-ACCESS-133/verification.md)；不据此声称独立新人接入或真实 SQL 过滤已验证。

T-ACCESS-135 在相同冻结镜像上完成源栈/恢复栈普通用户允许、拒绝及文件组合冒烟，并通过包含示例 E2E 的完整回归；[最终候选结论](../../archive/2026-10-18/tasks/evidence/candidate-deployment/verification.md)保留版本与边界。该冻结版本的报表数据为内存样本；当前分支持久化演示见本文数据库节，不回改历史验收边界。

- `POST /api/example/demo/hello`（身份回显接口）：入参 `{name}`，返回问候语 + Gateway `HeaderEnrichFilter` 注入的 `X-User-Id`/`X-Tenant-Id` 回显；`name` 空白拒绝 30001、身份头缺失拒绝 30002（example 业务域错误码段 30001-39999，`ExampleErrorCode`）。
- 接口级鉴权（第一层）由 Gateway 承担（规范 §2.4）：Gateway `Path=/api/example/**` 路由（无 StripPrefix、`serviceCode=example-service`，T-ACCESS-042 单命名空间）按操作准入快照放行/拒绝（MAY_ENTER=存在类型-操作覆盖候选，非最终许可）。
- **业务最终检查（第二层，T-ACCESS-061 §8.6 逐路由参考实现）**：`ReportController` 七路由覆盖检查表全部七行——`view`（实际资源+对应操作）、`batch-view`（独立批量逐项 DECISION）、`list`（`query-resources` 范围过滤+分页 total 同口径）、`create`（TYPE_LEVEL）、`sub-view`（depend_on 真实父上下文）、`export/submit`+`export/status`（异步作业提交与执行时点各自鉴权）；`/hello` 最终检查定位=身份头存在性。主体/租户恒取自已验签身份头（请求 DTO 无主体/租户字段）；业务拒绝=信封 **30004**、鉴权服务不可用=fail-closed **30005**；反向拒绝测试=`ReportControllerTest` + `ReportControllerValidationTest`（HTTP 入参边界）（迁移资格载体——契约 §25.7）。
- 接入路径（E2E `ExampleProtectedApiE2EIT` ③~⑧ 钉死；T-ACCESS-059/061 现行口径）：管理员经 Gateway 先建业务类型与实例（`type-definition/create` 建 `EXAMPLE`、`resource-entity/create` 建示例报表实例），再调 `/api/access/service-config/sync-v2`（FULL 接口声明，ApiItem 必填 `requiredPermission={resourceTypeCode:EXAMPLE, operationCode:VIEW}`）一步创建 API 登记资源与 `resource_api_mapping`（owner=example-service、maintainSource=SERVICE_SYNC、pathPattern=basePath+path=外部路径）→ 授予角色业务操作授权（`EXAMPLE:VIEW`）→ 网关操作准入放行（MAY_ENTER）→ 业务最终检查放行 → 200。旧 `/sync`（v1）协议不携带操作引用，不再用于新链接入；`API:ACCESS` 授权行自 T-ACCESS-059 起不参与网关判定（legacy 资源语义，062 受控清理面）。API 登记资源的唯一事实入口仍是 service-config 声明通道（API 类型种子声明 SYNC+access-service，T-PERM-069：外部同步来源不匹配一律 RESOURCE_TYPE_OWNERSHIP_DENIED、资源管理面手工 CRUD 20055）。
- 依赖形态（T-ACCESS-061 用户拍板修订）：POM 重新引入 `perm-client-spring-boot-starter`（Feign——业务最终检查调用 `auth/check` 族端点；服务认证=per-service 凭证；共享实例按网关验签租户从 `example.permission.tenant-credentials` 选择独立凭证并显式传入 SDK；无映射拒绝 30004，不回落固定凭证，异步执行沿捕获租户重查；原租户发头 ThreadLocal 已退役）；T-ACCESS-137 接入 MyBatis-Flex/PostgreSQL；仍无缓存消费（`accessmesh.cache.enabled=false`），不引入 perm-data、Redis、MapStruct 或 JSqlParser。
- 报表范围权限与条件权限演示已随持久化演示交付（见下方演示场景表）；菜单/按钮权限演示仍为规划，暂无承接任务。
- 错误码子段约定：30001-30099 为演示接口相关历史编号；30003 随验签迁至 SDK 的 PermClientErrorCode，保留兼容编号，其余由 ExampleErrorCode 定义，30001+ 段位分配随新资源扩展时在代码枚举中登记。
- **身份签名校验（perm-client starter 的 `GatewaySignatureFilter`）**：复算 Gateway `SignatureEnrichFilter` 注入的 `X-User-Signature`（HMAC-SHA256(secret, userId|tenantId|timestamp)，常量时间比较），时效窗 `perm.client.signature.valid-seconds`（默认 300s，本服务验签窗口，与 access-service `perm.signature.valid-seconds` 独立；两者均须覆盖各自时钟偏差与传输延迟）；携带身份头但签名缺失/不匹配/超窗的请求拒绝信封 **30003**。密钥经 `perm.client.signature.secret`（默认取环境变量 `ACCESSMESH_SIGNATURE_SECRET`，须与 Gateway 同源）——未配置时 fail-closed（凡携带身份头的请求一律拒绝，启动日志 ERROR 提示）。信任边界的根本保障仍是网络隔离（业务服务仅 Gateway 可达），签名校验是纵深防御/直连自证示例。

## 已完成导出产物领取

**已完成导出领取**：提交和执行时检查 EXPORT；成功生成后，产物允许原提交者领取，不因源报表 EXPORT 后续撤销而失去领取资格。`export/status` 仍要求接口准入、可信身份和同租户同用户归属；不重新检查源报表 EXPORT，也不延长任务存活时间。完整边界见[契约总册 §25.7](../access-service-api-contract.md#completed-export-ownership)（T-ACCESS-112，2026-10-17 确认）。

## 报表列表分页

`POST /api/example/report/list` 使用 `{keyword, pageNum, pageSize}`，默认 1/20、pageSize 最大 200，非正页码/页大小和超限均 HTTP 400。响应复用 `PageResp<ListItem>`：`items/total/pageNum/pageSize/hasNext`，先按权限与关键词过滤再分页，total 与 items 同范围。接入方从旧 `page/size` 改为新字段，逐页读取直到 hasNext=false；旧字段不提供别名。

## 演示场景

| 场景               | 目标                                                           | 状态 |
| ------------------- | -------------------------------------------------------------- | ---- |
| 服务注册与接口同步 | 展示业务服务如何向 access-service 全量同步接口资源               | ✅ 已交付（service-config/sync-v2 声明通道，每条接口必填业务操作要求；E2E ③） |
| 接口权限           | 展示 Gateway 操作准入 + 业务最终检查两层判定                      | ✅ 已交付（403→授权→200→**撤销→403→重授恢复**完整主线，T-ACCESS-053/061；E2E ④~⑥+⑧） |
| 服务身份（凭证）   | 展示 per-service 凭证签发/认证/轮换吊销（T-PERM-070）           | ✅ 已交付（E2E ⑦ 凭证认证链；业务凭证与平台内部互信边界见 extension-guide §2.2） |
| 菜单/按钮权限      | 展示前端资源和操作权限控制                                     | 规划（无现役承接任务） |
| 报表范围权限       | 展示 `query-scopes`、`DIRECT ∪ DEPENDENT`、`scopeMode=ALL`     | ✅ 已交付（真实 SQL 行列过滤与字段投影 T-ACCESS-140、行列四报表隔离 T-PERM-036、联合场景包 T-ACCESS-142） |
| 条件权限           | 展示时间、IP 等条件评估                                        | ✅ 已交付（时间/IP 条件夹具入联合场景包并经 T-ACCESS-142 验收；任务侧按实际执行时点评估） |
| 业务最终检查       | 展示 §8.6 两层判定：网关准入 MAY_ENTER + 业务实例级最终检查（N01 双路/批量/列表/CREATE/子权限/异步/N25） | ✅ 已交付（T-ACCESS-061，E2E `ExampleBusinessFinalCheckE2EIT`；模式切换 runbook 演练⑪） |
| 权限查询           | 展示 `auth/check`、`auth/query-resources`、`auth/query-scopes` | ✅ 已交付（业务最终检查路由族经 SDK 消费 check/batch-check/query-resources，T-ACCESS-061） |

## 报表范围权限推荐模型

- 报表建模为主资源，例如 `report:sales`。
- 部门、城市、门店、数据集建模为范围资源，例如 `data:dept:A`。
- 推荐使用主资源业务数据动作：`DATA_READ`、`DATA_EDIT`。
- 直接范围权限表示通用范围能力，例如 A 部门主管拥有 `data:dept:A + DATA_READ`。
- 子权限表示当前报表下额外范围，例如仅在销售报表下允许查看 B 部门数据。
- 全量范围通过对外 `scopeMode=ALL` 表达，不使用 `data:all` 这类特殊资源编码。

## SDK 接入边界

> 接口级鉴权继续由 Gateway 承担。**业务最终检查自 T-ACCESS-061（2026-09-28 用户拍板）消费 `perm-client-spring-boot-starter`**（Feign 调 `auth/check`/`auth/batch-check`/`auth/query-resources`，服务凭证通道；e2e 子进程拓扑：access/gateway 子进程须 `--perm.client.enabled=false` 防测试类路径传染）。T-PERM-071 可选 registration starter 维持默认关闭，仅在显式配置后独立发布依赖；示例与 profile 见 [permission-manifest.md](../../../example-service/examples/permission-manifest.md)。资源同步不因此强制使用 SDK。

- Spring Boot 项目使用 perm-client starter 的 Feign 查询与 Servlet 身份头验签；example 不再保留验签副本。Gateway 准入逻辑属于 gateway 服务，空壳 perm-gateway starter 已退役。SQL 自动改写参考实现仍未提供独立模块。
- 普通 Java 项目（规划）：提供轻量 client SDK，复用稳定鉴权和权限查询契约，不依赖 Spring Boot 自动配置。
- 其他语言项目：通过稳定 HTTP API 契约和接入文档对接，不要求依赖 Java SDK。

当前 starter 模块是接入形态与能力边界的参考实现；最终交付形态需要在核心主线稳定后再统一收敛与裁决。

具体契约以 `../access-service-api-contract.md`（契约总册）为准。

## 数据库

本服务使用独立 example_db/example_app，已接入 MyBatis-Flex/PostgreSQL；唯一 DDL 为 [example-service.sql](../schema/example-service.sql)，原未使用 BI schema 已替换。初始化、环境变量与备份范围见[业务库说明](../../ops/example-database.md)。启动检查连接与基础表，不自动执行 DDL 或灌业务样本。

持久层覆盖报表/字段、策略、业务数据及导入、待发布事件、任务和执行结果，均显式约束租户。PG 测试验证唯一约束、归属、UTC 映射和事务；真实 E2E 及可执行 JAR 验证业务编排、权限变化、重启与结果领取。字段资源编码由不可复用主键生成。

## 有界权限快照

`/api/example/demo-snapshot/submit` 保存可信创建者和稳定字段选择，后台按实际执行时间重新检查 TRIGGER、EXPORT 和行列范围，不保存用户 IP。`demo-execution/get/page/download` 提供本人状态及有界 CSV 领取；请求重试沿 triggerKey，结果与 SUCCESS 按 attempt 同事务提交，默认后台恢复与期限清理。详细预算和边界见[权限演示设计](../example-permission-demo.md#scheduled-tasks)及[API 契约](../example-service-api-contract.md#tasks)。T-ACCESS-141 已完成验收；自定义 cron 与本人任务管理已实现，已完成 T-ACCESS-143 验收。
