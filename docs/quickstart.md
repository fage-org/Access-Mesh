# 快速开始（Quickstart）

> 本文档面向第一次接触 AccessMesh 的使用者：从 clone 到跑起全栈、登录管理台、体验一次完整的「接口授权生效」闭环。开发者深入文档入口见 [docs/README.md](README.md)。

## 系统要求

| 工具 | 版本 | 用途 |
|------|------|------|
| Docker / Docker Compose | Docker 24+（含 compose v2） | 基础设施 + 全栈预览 |
| JDK | 21+ | 构建服务 jar（全栈档需要） |
| Maven | 3.9+ | 构建服务 jar |
| Node.js + pnpm | 推荐 Node 24、pnpm 11.5.0；支持范围见 [工程验证基线](ops/engineering-baseline.md#前端开发环境) | 仅开发模式改前端时需要（全栈档前端在容器内构建） |

> 平台先启动，管理员签发服务凭证后再启动业务示例。

前端公开构建默认值由受版本管理的 `frontend/.env` 提供（hash 路由、根路径、关闭生产 mock），干净检出可直接构建。个人差异使用被忽略的 `frontend/.env.production.local` 等覆盖文件；`VITE_*` 会进入浏览器产物，不能存放密钥。根目录 `.env` 仍用于下方容器部署密钥，与前端默认文件用途不同。

## 路径 A：全栈预览（推荐第一次使用）

```bash
# 1. 构建三个服务 jar（跳过测试，约 1~3 分钟）
mvn package -DskipTests

# 2. 准备密钥（复制模板并填值，数据库/Redis 密码及四个应用密钥均必填）
cp .env.example .env

# 3. 先启动管理平台（前端 + gateway + access-service + PG/Redis/Nacos）
docker compose --profile app up -d --build frontend gateway access-service
```

`.env` 必填项：`DB_PASSWORD`、`REDIS_PASSWORD`（仅基建也必填）、`ACCESS_PLATFORM_ADMIN_PASSWORD`（平台初始管理员密码）、`JWT_SECRET_KEY`（≥32 字符）、标准 OAuth2/OIDC 协议端点的 `ACCESS_OAUTH2_PUBLIC_BASE_URL`（浏览器与客户端访问网关的地址，不带路径）与 RS256 签名密钥 `ACCESS_OAUTH2_SIGNING_ACTIVE_KID` / `ACCESS_OAUTH2_SIGNING_KEYS`（access-service；生成命令见模板注释）、网关身份凭证密钥对 `ACCESSMESH_SIGNATURE_ACTIVE_KID` / `ACCESSMESH_SIGNATURE_PRIVATE_KEY`（仅 gateway）与 `ACCESSMESH_SIGNATURE_PUBLIC_KEYS`（gateway 的全部下游同一份，须含与私钥配对的条目）、`PERM_INTERNAL_SECRET`（仅 gateway 与 access-service 同值）——分发范围详见模板注释。

首次启动时 access-service 连接空库 `access_db`，由 Flyway 自动执行唯一权威迁移建成全部表结构（PostgreSQL 容器本身只提供空库，不挂载初始化脚本）；access-service 仅初始化平台账号 `admin`（密码=你填的值，已有账号时重启不重置），不会自动创建租户。

就绪后访问：

| 入口 | 地址 |
|------|------|
| 管理前端 | http://127.0.0.1/ |
| Gateway（API 直调试） | http://127.0.0.1:8080 |
| Nacos 控制台 | http://127.0.0.1:8848/nacos |

> 默认 `docker compose up -d` 只起基础设施（PG/Redis/Nacos）不启应用——日常开发用这个；`--profile app` 才是全栈。所有端口只绑定 127.0.0.1（本地预览边界，见 [部署基线](ops/deployment.md)）。
> 前端镜像构建约 3~8 分钟（容器内 pnpm install + vite build），JVM 服务镜像秒级（拷 jar）。

**登录与开通**：打开 http://127.0.0.1/#/platform/login，用平台账号 `admin` 和 `.env` 中的平台密码登录。开通租户并妥善交付一次展示的随机密码；客户从租户登录页填写租户编码、`admin` 和初始密码，完成首次改密后重新登录。后续 example-service 配置与业务授权由该租户管理员完成。详见[租户运营](ops/tenant-operations.md)。

登录后在各接入租户的「服务与接口」登记 `example-service`，持该租户管理员会话调用 `POST /api/access/service-credential/create`，请求 `{"serviceCode":"example-service"}`。把各自返回的凭证填入 `.env` 的 `EXAMPLE_PERMISSION_CONFIG_JSON`，结构见模板（`example.permission.tenant-credentials`，键为租户 ID，以各租户开通后的实际 ID 为准）。本地 `example.permission.allow-insecure=true` 明示单信任域；也可通过 Nacos 配置同一映射。

首次启动 example 前，还需填写独立的 `EXAMPLE_DB_PASSWORD` 并按[业务库初始化](ops/example-database.md)创建 example_db/example_app；不能直接复用 access_db 的管理账号。初始化只执行一次，不在服务启动时自动建表。完成后运行：

```bash
docker compose --profile app up -d --build example-service
```

示例不再接收平台内部共享密钥；未配置凭证的租户立即拒绝，不回落默认凭证。凭证签发细节见[服务认证契约](design/access-service-api-contract.md#24-服务凭证与-m2m-服务认证t-perm-070)。

**体验授权闭环**（example 演示接口 403 → 授权 → 200 → 撤销 → 403）：

1. 登录管理台，在「类型定义」创建业务资源类型 `EXAMPLE`，再在「资源与操作」下创建该类型的示例实例（例如编码 `demo-report`）。进入「服务与接口」登记 example-service 并全量声明接口，给 `POST /api/example/demo/hello` 配置业务操作要求 `EXAMPLE:VIEW`（清单字段 `requiredPermission: {"resourceTypeCode":"EXAMPLE","operationCode":"VIEW"}`）。接口声明使用 sync-v2，自动创建 API 登记资源和 Gateway 映射；
2. 创建普通用户和功能角色并建立绑定。在「角色管理」的权限入口，向该普通角色授予 `EXAMPLE` 类型下 `demo-report` 实例的 `VIEW` 权限。API 类型仅用于登记，不出现在授权页。用普通用户验证，避免管理员已有类型授权影响结果；
3. 用持有该角色的用户会话调 `POST http://127.0.0.1:8080/api/example/demo/hello`（body `{"name":"accessmesh"}`）——已登录但未授权时 403（无效会话为 401），授权后 30 秒内变 200（网关快照撤权边界），响应回显 Gateway 注入的用户与租户身份。原生工具先取验证码，再调用 `POST /api/access/auth/login`，用响应 `data.accessToken` 作为 `Authorization: Bearer <token>`。网页登录走 HttpOnly Cookie/CSRF，不从浏览器存储提取令牌；
4. 撤销与恢复：回到第 2 步删除该条 `EXAMPLE:VIEW` 授权——没有其他覆盖 VIEW 的授权时，30 秒内再调同接口回到 403。对同一业务实例重新授予 VIEW 后恢复；报表等有实际数据目标的接口还会在业务层检查请求目标，不能只靠网关准入放行。

完整接入指引（含服务身份——**查询与同步统一使用 per-service 凭证**、SDK 现状、业务资源类型与授权根）见 [扩展指南 §2/§3](design/extension-guide.md)。

需要验证实际报表对象时，使用 [example 首次接入操作示例](../example-service/examples/first-access.md)及配套 FULL 清单。它使用固定的 `EXAMPLE/report-1`、`report-2` 内存样本；hello 的 `demo-report` 候选授权不等于拥有这些报表的实例权限。

需要真实数据与权限演示时，使用[接入指南](../example-service/examples/permission-demo.md)和[联合场景包](../example-service/examples/permission-demo-scenarios.md)：独立业务库、可靠资源发布、CSV 导入、动态 SQL 行列过滤、快照及本人内部定时任务。初始化、导入和导出均有脚本；不新增业务页面。

## 路径 B：开发模式（改代码热迭代）

基础设施用 compose，应用跑在本机便于调试：

```bash
# 1. 复制 .env.example 为 .env，填写 DB_PASSWORD 与 REDIS_PASSWORD，再起基建
docker compose up -d

# 2. 本机 Java 不自动读取 .env；先显式 export DB_PASSWORD 和 REDIS_PASSWORD（同 .env）
# access-service 首启再注入密钥与平台初始管理员密码（幂等，重复启动 no-op）；另需协议端点的对外地址与签名密钥（必填）
ACCESS_PLATFORM_BOOTSTRAP_ENABLED=true ACCESS_PLATFORM_ADMIN_PASSWORD=<密码> \
  JWT_SECRET_KEY=<密钥> ACCESSMESH_SIGNATURE_PUBLIC_KEYS='<kid>=<公钥 Base64>' PERM_INTERNAL_SECRET=<内部密钥> \
  ACCESS_OAUTH2_PUBLIC_BASE_URL=http://127.0.0.1:8080 \
  ACCESS_OAUTH2_SIGNING_ACTIVE_KID=<kid> ACCESS_OAUTH2_SIGNING_KEYS='<kid>=<私钥 Base64，生成命令见 .env.example>' \
  mvn spring-boot:run -pl access-service

# 3. Gateway（另开终端）
ACCESSMESH_SIGNATURE_ACTIVE_KID=<kid> ACCESSMESH_SIGNATURE_PRIVATE_KEY='<私钥 Base64>' PERM_INTERNAL_SECRET=<与上同值> \
  mvn spring-boot:run -pl gateway

# 4. example-service（先按 ops/example-database.md 初始化独立业务库，另开终端）
# 本机进程另需注入 EXAMPLE_DB_PASSWORD，不自动读取 .env
ACCESSMESH_SIGNATURE_PUBLIC_KEYS='<与 access-service 同值>' \
  SPRING_APPLICATION_JSON='<与 .env 模板相同结构的凭证映射 JSON>' \
  mvn spring-boot:run -pl example-service

# 5. 前端（frontend/ 目录；preinstall 强制 pnpm，禁 npm/yarn）
cd frontend && pnpm install && pnpm dev
```

> 前端 dev 默认端口 8848 与 Nacos 控制台同端口——本机同起 Nacos 时用 `VITE_PORT=8890 pnpm dev` 覆盖。前端经 vite 代理把 `/api` 同路径转发到 Gateway 8080；代理转发会携带页面 Origin 到 Gateway（`changeOrigin` 只改写 Host 头），`localhost`/`127.0.0.1` × 8848/8890 四个页面形态均在 Gateway 默认 CORS 白名单内（T-GW-010）——换其他端口/域名时须同步设置 Gateway 的 `GATEWAY_CORS_ALLOWED_ORIGINS`（**设值=整体替换默认四条**，需保留其他形态时全列出），否则请求被 Gateway 以 CORS 拒绝（403 且无 JSON 信封）。

## 常见问题

| 现象 | 归因 | 处置 |
|------|------|------|
| access-service 容器反复重启 | `.env` 密钥缺失（服务 fail-fast 并打印缺失项） | `docker compose logs access-service` 看启动失败原因并补齐 `.env` |
| 经 Gateway 的请求全部返回信封 30003（example）或 403（access 接口） | example-service / access-service 的 `ACCESSMESH_SIGNATURE_PUBLIC_KEYS` 不含与 Gateway 当前私钥配对的条目（`kid` 不一致或公钥不成对，网关身份凭证验签失败）；未配置公钥清单时同样如此 | 按 `.env.example` 生成并配对密钥对后重启 |
| gateway 或 access-service 容器反复重启，日志提示网关身份凭证配置缺失 | 未配置 `ACCESSMESH_SIGNATURE_*` 密钥对（启动 fail-fast） | 按 `.env.example` 生成密钥对并填写后重启 |
| example 启动时数据库认证失败或找不到 demo_dataset | 独立业务库未初始化，或 EXAMPLE_DB_* 配置不一致 | 按[业务库说明](ops/example-database.md)核对账号/库/密码，非空库不重复初始化或清库 |
| 403，响应体无 JSON 信封，Console 报 CORS 错误 | 请求**已到 Gateway**，但页面 Origin 不在 CORS 白名单（不要归因为「未走 Gateway」） | 用四个默认形态之一访问（`localhost`/`127.0.0.1` × 8848/8890）；自定义端口/域名时设 `GATEWAY_CORS_ALLOWED_ORIGINS` 放行该 Origin（设值=整体替换默认四条，需保留其他形态时全列出） |
| 404，JSON 信封 `code=404`（message 为 `No static resource` 类路由文案，无 `requestId`） | 路径或路由不对（`/api` 前缀被改写、`VITE_PROXY_TARGET` 指错目标） | 核对请求路径（应为 `/api/<服务命名空间>/**`）与代理目标（Gateway 8080） |
| 400 提示租户缺失 | 请求绕过了 Gateway 直连 access-service（租户头由 Gateway 注入） | 前端必须经 vite 代理（dev）或 nginx（http://127.0.0.1/）/Gateway 8080 访问，不要直连 9100 |
| 401/403，响应体是 JSON 信封（有 `code` 字段） | 已过 Gateway 且 CORS 放行，是会话/权限问题 | 401=令牌缺失/过期重新登录；403=无权限（核对角色授权与接口声明） |
| DDL（Flyway 迁移脚本）变更后想重建库 | 首个正式版本前允许重写 V1，重写后已有库启动校验 checksum 失败（`down -v` 会清掉数据卷，勿对有数据的库使用） | `docker compose --profile app down -v` 后重来；细节见 [rebuild runbook](design/access-service-rebuild-runbook.md) |

## 下一步

- [架构总览](design/architecture.md) / [引擎概念模型](design/engine/overview.md)
- [API 契约总册](design/access-service-api-contract.md)（单命名空间 `/api/access/**`）
- [业务服务接入扩展指南](design/extension-guide.md)
- [生产部署基线](ops/deployment.md)
