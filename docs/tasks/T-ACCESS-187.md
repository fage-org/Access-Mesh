---
doc_type: task
id: T-ACCESS-187
title: 阶段三联合回归验收、零残留核查与权威基线回写
status: proposed
plan: docs/plans/iam-architecture-refactoring-plan.md
domain: cross-service
design_refs:
  - docs/design/iam-architecture-refactoring-design.md#s1-2-affected-docs
  - docs/design/access-service-architecture.md
  - docs/design/access-service-rebuild-runbook.md
  - docs/design/access-service-api-contract.md
  - docs/design/engine/implementation.md
  - docs/design/tenant-lifecycle.md
  - docs/design/services/gateway.md
  - docs/design/service-authentication.md
  - docs/design/services/example-service.md
  - docs/design/example-service-api-contract.md
  - docs/design/example-permission-demo.md
  - docs/design/extension-guide.md
  - docs/design/browser-session-authentication.md
  - docs/design/frontend/login.md
  - docs/design/project-rules.md
  - docs/design/decision-registry.md
  - docs/design/architecture.md
  - docs/design/dto-field-coverage.md
  - docs/ops/deployment.md
  - docs/ops/runbook-service-mode-switch.md
  - docs/ops/example-database.md
  - .claude/rules/security-standards.md
depends_on:
  - T-ACCESS-180
  - T-ACCESS-181
  - T-ACCESS-182
  - T-ACCESS-183
  - T-ACCESS-184
  - T-ACCESS-185
  - T-ACCESS-188
  - T-ACCESS-186
acceptance:
  - "全仓零残留扫描通过：源码、配置、部署基线、前端与测试中无 `ACCESSMESH_SIGNATURE_SECRET` / 对称 HMAC 内部签名、旧手写 `/api/access/auth/oauth2/*` 与 `password` 授权模式、`sa-token.jwt-secret-key`、Gateway 单层合并 O(U×R) 准入快照与 `AntPathMatcher` 路由/白名单/透传原始路径匹配、全仓 `spring-cloud-starter-openfeign` 依赖与旧 `PermissionFeignClient`/`PermissionManifestClient`，以及 `example-service` 内存报表路由族 `/api/example/report/**` 的活引用。"
  - "阶段三关键准出行为联检均有实跑通过证据：标准 OAuth2/OIDC 端点与 JWKS `kid` 轮换（含 `authorization_code`+PKCE、`client_credentials`、`refresh_token` 轮换与 `chain_exp`、撤销与 `session_epoch`/`credential_version` 即时失效、SPA `/#/oauth2/consent` 与 `consent-info`）、非对称网关内部签名与共享 `normalizedPath`、认证滑动窗口限流与登录锁定前置、Gateway 两层缓存匹配（含矩阵参数 `;` 负测）与租户分片失效、`perm-client-core` 零 Feign 与宿主探针、`example-service` CRUD/`@RequirePermission` 与迁移后的跨服务垂直切片 E2E；并逐条核对 [T-ACCESS-186](T-ACCESS-186.md) 内存报表路由族迁出映射表，确认 `T-ACCESS-161` 独有证据零流失。"
  - "确认本机 9100/8080/9300 端口空闲后，根目录执行 `mvn clean install -DskipTests` 与完整回归 `mvn test -T 1C`（不带 `-DskipE2E` 与 `-DskipHeavyIT`，整文件落盘），全模块测试、容器组、heavy 组与 E2E 全部 0 失败 0 跳过；前端执行 `pnpm typecheck`、`pnpm lint:check`、`pnpm test`、`pnpm contracts:check`、`pnpm build` 全通过。"
  - "阶段三受影响的权威设计文档、契约总册、工程规范（含 §3.3 限流状态码映射、§14 OpenFeign 退役取代与 RFC 6749 例外）、`.claude/rules/security-standards.md`（限流与 CSRF/Spring Security 口径）、运维基线、技能双副本（`dual-layer-cache-framework`、`permission-query-pipeline`、`accessmesh-patterns`）、`AGENTS.md`、`docs/pending-problems.md`（核验 [Q-090](../pending-problems.md#q-090) 已收敛）与看板/计划完成回写与本地双轨核对，无悬空链接与轮次词残留。"
design_writeback:
  required: true
  status: pending
last_updated: 2026-12-12
---

## 背景

[重构分阶段计划](../plans/iam-architecture-refactoring-plan.md)阶段三包含跨模块改造卡 [T-ACCESS-180](T-ACCESS-180.md) ~ [T-ACCESS-186](T-ACCESS-186.md) 与 [T-ACCESS-188](T-ACCESS-188.md)，覆盖非对称网关签名与共享路径规范化、Gateway 两层快照与响应式化、认证防爆破限流与登录锁定前置、Spring Authorization Server 多租户 OAuth2/OIDC 标准化、零框架 `perm-client-core` 抽离、`@RequirePermission` 注解契约与 AOP 切面，以及 `example-service` 接入与内存报表路由族清扫。本卡在全部前置改造卡完成后，统一执行跨服务零残留扫描、完整全模块回归（含容器 heavy 组与跨服务 E2E）、前端五项门禁及阶段三全部受影响权威文档/规范/技能回写核对，标志阶段三达成准出标准并解锁阶段四拆卡与启动。

## 范围

- **全仓零残留扫描**：覆盖 `common`、`access-service`、`gateway`、`perm-sdk`、`example-service`、`sdk-host-probe*`、`frontend`、`e2e`、`tools`、`docker-compose.yml`、`.env.example` 与 `docs/design/`，核查阶段三全部退役协议、对称密钥、旧手写 OAuth2、单层快照、OpenFeign 强绑定与内存报表路由族零活引用。
- **阶段三准出联检**：核实非对称网关凭证、标准 OAuth2/OIDC 与 JWKS、认证限流与登录锁定前置、Gateway 两层缓存与矩阵参数 `;` 负测、`perm-client-core` 宿主零侵入探针及迁移后的跨服务垂直切片 E2E 全部有实跑通过证据；逐条核对 [T-ACCESS-186](T-ACCESS-186.md) 的内存报表路由族迁出映射表，确认 [T-ACCESS-161](../archive/2026-12-04/tasks/T-ACCESS-161.md) 全部独有证据无流失。
- **全量回归与前端门禁**：执行 `mvn clean install -DskipTests`、`mvn test -T 1C`（整文件落盘，不带 `-DskipE2E` 与 `-DskipHeavyIT`）以及前端 `typecheck`/`lint:check`/`test`/`contracts:check`/`build`。
- **本地双轨核对与基线回写**：确认 [T-ACCESS-180](T-ACCESS-180.md) ~ [T-ACCESS-186](T-ACCESS-186.md) 与 [T-ACCESS-188](T-ACCESS-188.md) 的 `design_writeback` 全部 `done`，完成阶段三受影响权威设计、契约、规则、双副本技能、[Q-090](../pending-problems.md#q-090) 收敛及看板/计划状态刷新。

## 当前口径

- 严格遵守仓库测试运行纪律：全量回归前先停本机 9100/8080/9300 dev 服务，测试期间不修改源码，命令输出整文件落盘后再解析，不得携带 `-DskipE2E` 或 `-DskipHeavyIT`。
- 发现失败先隔离复跑定性，属阶段三引入的问题直接在对应边界修复并补回归锁，不以「历史抖动」豁免新回归。
- 本卡仅执行本地代码/文档双轨核对，不自动触发外部 AI 评审。
- 本卡 `done` 即标志阶段三达成准出条件，解锁阶段四（声明式菜单可见规则、`GrantDialog.vue` 拆解、角色权限只读查看面与「我的权限」自助页；拆卡前确定 [Q-100](../pending-problems.md#q-100) 子权限呈现口径）的拆卡与启动。

## 验收对照

- [ ] 全仓零残留扫描通过：源码、配置、部署基线、前端与测试中无 `ACCESSMESH_SIGNATURE_SECRET` / 对称 HMAC 内部签名、旧手写 `/api/access/auth/oauth2/*` 与 `password` 授权模式、`sa-token.jwt-secret-key`、Gateway 单层合并 O(U×R) 准入快照与 `AntPathMatcher` 路由/白名单/透传原始路径匹配、全仓 `spring-cloud-starter-openfeign` 依赖与旧 `PermissionFeignClient`/`PermissionManifestClient`，以及 `example-service` 内存报表路由族 `/api/example/report/**` 的活引用。
- [ ] 阶段三关键准出行为联检均有实跑通过证据：标准 OAuth2/OIDC 端点与 JWKS `kid` 轮换（含 `authorization_code`+PKCE、`client_credentials`、`refresh_token` 轮换与 `chain_exp`、撤销与 `session_epoch`/`credential_version` 即时失效、SPA `/#/oauth2/consent` 与 `consent-info`）、非对称网关内部签名与共享 `normalizedPath`、认证滑动窗口限流与登录锁定前置、Gateway 两层缓存匹配（含矩阵参数 `;` 负测）与租户分片失效、`perm-client-core` 零 Feign 与宿主探针、`example-service` CRUD/`@RequirePermission` 与迁移后的跨服务垂直切片 E2E；并逐条核对 [T-ACCESS-186](T-ACCESS-186.md) 内存报表路由族迁出映射表，确认 `T-ACCESS-161` 独有证据零流失。
- [ ] 确认本机 9100/8080/9300 端口空闲后，根目录执行 `mvn clean install -DskipTests` 与完整回归 `mvn test -T 1C`（不带 `-DskipE2E` 与 `-DskipHeavyIT`，整文件落盘），全模块测试、容器组、heavy 组与 E2E 全部 0 失败 0 跳过；前端执行 `pnpm typecheck`、`pnpm lint:check`、`pnpm test`、`pnpm contracts:check`、`pnpm build` 全通过。
- [ ] 阶段三受影响的权威设计文档、契约总册、工程规范（含 §3.3 限流状态码映射、§14 OpenFeign 退役取代与 RFC 6749 例外）、`.claude/rules/security-standards.md`（限流与 CSRF/Spring Security 口径）、运维基线、技能双副本（`dual-layer-cache-framework`、`permission-query-pipeline`、`accessmesh-patterns`）、`AGENTS.md`、`docs/pending-problems.md`（核验 [Q-090](../pending-problems.md#q-090) 已收敛）与看板/计划完成回写与本地双轨核对，无悬空链接与轮次词残留。

## 非目标 / 遗留

- 不提前展开阶段四的 `sys_menu.visibility_rules`、`GrantDialog.vue` 拆解或「我的权限」自助页改造（归阶段四）。
- 不归档[重构分阶段计划](../plans/iam-architecture-refactoring-plan.md)（须待阶段一至阶段五全部完成后统一归档）。
