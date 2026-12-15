# 定案入口

## 使用说明

当前规则、有效例外及修订/评审协议以[文档治理](project-rules.md#decision-governance)为准。按任务 design_refs、修改及调用范围、业务概念定位下列主题的相关章节；此入口不存逐项决定，也不要求整读目标文档。新决定当轮归所属规范或任务。

报告前核对当前依据；恢复机制、调整范围、已知取舍或冲突须追溯来源。已修记录不豁免回归，任务 done 不证明例外解除。治理切换另须通过[增量核对门槛](project-rules.md#decision-migration-gate)。

## 主题路由

| 主题/触发场景 | 当前权威位置 |
|---|---|
| 报文、分页、分层、对象、时间、业务键 | [工程规范](project-rules.md) §1–14（分页 §1.3：统一上限 200、超限 400，取代专属上限优先）；[业务键](engine/implementation.md#business-keys) |
| 后端并发、Redis 事务锁、跨存储锁序 | [工程规范 §9.4](project-rules.md#backend-concurrency)；[公共锁规范](redis-transaction-locks.md#transaction-lock-contract)、[业务接入](redis-transaction-locks.md#lock-integration)、[等待上限与耗时观测](redis-transaction-locks.md#lock-wait-bound)、[验收](redis-transaction-locks.md#lock-verification) |
| 权限查询、互斥、继承、范围、执行与观测 | [引擎实现](engine/implementation.md#permission-query) §2.4/§3（R2 已收口：§3.11 观测落地与上线门槛；[查询技能](../../.agents/skills/permission-query-pipeline/SKILL.md)）；共享内核＋三执行器取代单入口混批执行器、读取来源与评估口径按入口固定、query-scopes 两步同读快照（T-ACCESS-173）：[重构方案 §3](iam-architecture-refactoring-design.md#module-2-engine)；操作覆盖（蕴含边 DAG 传递覆盖、写时禁环、操作删除全引用守卫，T-ACCESS-172）：[重构方案 §2.1](iam-architecture-refactoring-design.md#s2-1-no-bitmask)、[操作契约 §12.1](access-service-api-contract.md#contract-section-12-1)；旧 R2 实施设计（superseded，历史追溯）见 [r2-unified-query-and-admission.md](r2-unified-query-and-admission.md#r2-migration) 与 [归档计划](../archive/2026-10-01/r2-query-engine-and-admission-plan.md) |
| 类型/资源所有权、授权根、条件生命周期、业务域分类、授权写入并发控制 | [类型契约](access-service-api-contract.md#type-lifecycle)、[条件契约](access-service-api-contract.md#condition-lifecycle)（CEL 条件引擎、授权行内联条件与互斥规则作用域：[重构方案 §7](iam-architecture-refactoring-design.md#module-6-rule)）、[授权契约](access-service-api-contract.md#grant-contract)、[域分类契约](access-service-api-contract.md#domain-classify)、[引擎域分类](engine/implementation.md#domain-classify)；授权版本乐观并发（apply-grant-plan 并发覆写防护）：[重构方案 §6.1](iam-architecture-refactoring-design.md#s6-1-grant-version)、[授权契约 §11.4](access-service-api-contract.md#grant-contract) |
| 专属资源归属、通用资源引用与原授权页候选 | [资源关系设计](resource-association.md)；[实施契约](access-service-api-contract.md#resource-association-contract) |
| 依赖发布、自动授权、预览、来源 | [自动授权](dependency-auto-grant.md#architecture) §3–8/11–12（对账任务已随 T-ACCESS-165 移除，§13 仅存退役说明）；预览请求解耦、空 plan 门禁分档与生效集合单源投影（T-ACCESS-174）：[预览契约 §11.4.1](access-service-api-contract.md#contract-section-11-4-1)；依赖图操作 ID 化、迭代式增量拓扑判环与资源停用暂停传播（T-ACCESS-172）：[重构方案 §5.3](iam-architecture-refactoring-design.md#s5-3-dependency)、[自动授权 §6.1/§7](dependency-auto-grant.md#materializer) |
| 非 IAM 平台杂项（字典、公告、文件、定时任务与任务租约） | 已整体移除（T-ACCESS-165，2026-12-06）：[重构方案 §11.3](iam-architecture-refactoring-design.md#s11-3-platform-trim)；退役登记与负向锁见[契约总册 §17](access-service-api-contract.md#contract-section-17)，存量库处置见[部署基线](../ops/deployment.md) |
| 主体投影、树锁、默认组织、岗位、目录准入 | [服务架构](access-service-architecture.md#tree-write-lock) §4/12/17；[组织生命周期](default-org-tree-user-lifecycle.md#default-tree)；[目录准入](access-service-api-contract.md#resource-directory) |
| 服务身份、接口准入、网关、部署 | [服务认证](service-authentication.md) §2–3；[准入协议契约](access-service-api-contract.md#operation-admission-protocol) §25（T-ACCESS-056 落账：错误码 20070/20071、reason 词表、迁移门槛）；[Gateway](services/gateway.md)对应信任头/白名单/CORS章节 |
| 前端会话、菜单、路由、加载上下文 | [浏览器 HttpOnly 认证与 CSRF](browser-session-authentication.md)、[会话设计](frontend/login.md#session-permissions)、[路由门禁](frontend/login.md#route-gate)、[列表约束](../../.claude/rules/frontend-coding-standards.md#list-context)；页面设计见[前端索引](frontend/README.md) |
| 登录认证、验证码、登录锁定与认证限流 | [契约总册 §6](access-service-api-contract.md#contract-section-6)、[平台认证 §26](access-service-api-contract.md#contract-section-26)；[登录审计事务边界](access-service-architecture.md#login-audit-transaction-boundary)；[安全标准 §4](../../.claude/rules/security-standards.md)；配置键与默认值见[部署基线](../ops/deployment.md#auth-rate-limit) |
| 标准 OAuth2/OIDC 协议端点（`/oauth2/{tenantCode}/**`）与 RS256 签名密钥 | [契约总册 §6.1.6](access-service-api-contract.md#contract-section-6-1-6)（端点、客户端认证、令牌声明、撤销/自省/userinfo）、[§6.3](access-service-api-contract.md#contract-section-6-3)（客户端授权类型写校验）；[重构方案 §8.1](iam-architecture-refactoring-design.md#s8-1-oauth2)；RFC 6749 的 GET 与表单请求的协议例外边界见[工程规范 §2.1](project-rules.md)；[安全标准 §3](../../.claude/rules/security-standards.md)；配置与轮换见[部署基线](../ops/deployment.md#oauth2-protocol-endpoints) |
| 租户开通、独立平台身份与运营边界 | [平台与租户边界](services/gateway.md#platform-tenant-boundary)；[租户生命周期](tenant-lifecycle.md)；[运营契约](access-service-api-contract.md#contract-section-26)；[部署与恢复](../ops/tenant-operations.md)；[平台审计](tenant-lifecycle.md#platform-audit)，审计与留痕口径见[契约总册 §16](access-service-api-contract.md#contract-section-16)与[服务架构 §8.2](access-service-architecture.md#audit-transaction-tiers) |
| 缓存、失效、TTL、滚动别名 | [缓存技能](../../.agents/skills/dual-layer-cache-framework/SKILL.md)；[架构读取边界](access-service-architecture.md#cache-boundaries) |
| 测试轨道、容器隔离、时序 | [测试规范](../../.claude/rules/testing-standards.md#test-tracks) §10；[运行命令](../../AGENTS.md#常用命令开发阶段预估) |
| 任务/计划/问题、收口、本地及外评 | [生命周期技能](../../.agents/skills/design-plan-task-lifecycle/SKILL.md)、[本地评审](../../.agents/skills/dual-track-local-review/SKILL.md)、[外评](../../.agents/skills/external-review/SKILL.md)；治理正文见上方使用说明 |

## 历史追溯

[2026-09-26迁移批次](../archive/2026-09-26/README.md)保存迁移前[现行册](../archive/2026-09-26/decision-registry-before.md)、[历史册](../archive/2026-09-26/decision-registry-history.md)、[压缩前原文](../archive/2026-09-26/decision-registry-precompression.md)及一次性语义对照。实施基线 `f8dee10f9`，压缩前 `c6270d034`；历史协议已被当前治理替代，不能作为当前消费指令。后续历史优先沿当前规则来源或 `git log/show` 定位，必要时读取相关归档上下文。
