---
doc_type: task
id: T-ACCESS-188
title: "@RequirePermission 注解契约定稿与条件装配 AOP 切面（§10.2-1b）"
status: proposed
plan: docs/plans/iam-architecture-refactoring-plan.md
domain: cross-service
design_refs:
  - docs/design/iam-architecture-refactoring-design.md#s10-2-sdk
  - docs/design/extension-guide.md
  - docs/design/service-authentication.md#sdk-client-scope
depends_on:
  - T-ACCESS-185
acceptance:
  - "在 `docs/design/extension-guide.md` 定稿 `@RequirePermission` 注解契约：明确注解属性（资源类型码、操作码、资源编码表达式、可选父资源类型/编码/操作表达式、是否类型级检查）、SpEL 参数提取规则、当前请求主体/租户上下文来源、多租户显式凭证解析扩展点及拒绝/技术故障异常语义。"
  - "`perm-client-core` 落地 `@RequirePermission` 注解定义与核心校验执行器（消费 [T-ACCESS-185](T-ACCESS-185.md) 的 `PermClient` 与网关验签后的可信请求上下文），支持静态值与表达式提取资源编码及可选父上下文。"
  - "`perm-client-spring-boot-starter` 新增可选 AOP 自动装配切面：仅按 `@ConditionalOnClass(ProceedingJoinPoint.class)` 条件装配（不设多余 `aop.enabled` 开关，不向宿主传递 AspectJ）——引入 AspectJ 时拦截标注 `@RequirePermission` 的方法并先于业务逻辑执行最终权限检查；未引入 AspectJ 时不装配切面且零启动报错，并在启动阶段扫描宿主 Bean 方法：若发现标注了 `@RequirePermission` 则输出明确 `WARN` 告警提示补引 `spring-boot-starter-aspectj`（未标注该注解的宿主零告警）。"
  - "补齐 SpEL 参数解析（含嵌套 DTO 属性、空值/缺失拒绝、防非法表达式边界）、正向放行、403 拒绝、服务端不可达 fail-closed、无 AspectJ 宿主带注解输出 `WARN` / 无注解静默通过（含 `sdk-host-probe` / `sdk-host-probe-log4j2`）回归测试，全部通过。"
design_writeback:
  required: true
  status: pending
last_updated: 2026-12-12
---

## 背景

依据[重构方案 §10.2](../design/iam-architecture-refactoring-design.md#s10-2-sdk) 与 2026-12-12 拆卡拍板，SDK 解耦改造拆分为两张聚焦卡：[T-ACCESS-185](T-ACCESS-185.md) 负责 `perm-client-core` 核心传输、补齐凭证通道端点、非对称网关验签过滤与全 `perm-sdk` 去 OpenFeign；本卡在 `T-ACCESS-185` 落地后先于 `docs/design/extension-guide.md` 定稿 `@RequirePermission` 注解契约，再实现注解执行器与条件装配 AOP 切面，供 [T-ACCESS-186](T-ACCESS-186.md) 的 `example-service` 常规 CRUD 接入范例直接消费。

## 范围

| 位置 | 改动内容 |
|---|---|
| `docs/design/extension-guide.md` | 定稿 `@RequirePermission` 注解契约（属性清单、SpEL 表达式解析规则、主体/租户上下文来源、共享多租户实例的凭证选择器 SPI、拒绝与技术故障语义、以及「网关操作准入 + `@RequirePermission` 业务最终检查」配合边界）。 |
| `perm-sdk/perm-client-core` | 新增 `@RequirePermission` 注解、凭证/主体上下文解析 SPI 与核心校验执行器（调用 `PermClient.check(...)`，无 AspectJ 强依赖）。 |
| `perm-sdk/perm-client-spring-boot-starter` | 新增 `PermClientAopAutoConfiguration` 与 AOP 切面（仅按 `@ConditionalOnClass(ProceedingJoinPoint.class)` 条件装配，不设 `perm.client.aop.enabled` 开关），支持 SpEL 参数求值（限定安全只读求值上下文 `SimpleEvaluationContext`，禁用任意类/方法调用防 SpEL 注入）；同时新增 `@ConditionalOnMissingClass("org.aspectj.lang.ProceedingJoinPoint")` 启动期轻量检查器，扫描宿主 Bean 方法若发现 `@RequirePermission` 则输出明确 `WARN` 告警（未标注该注解时静默零告警）。 |
| 测试与宿主探针 | 补齐注解切面单测（类型级、实例级、带父上下文、SpEL 取参、空参 fail-closed、拒绝与不可达异常映射）、缺 AspectJ 时带注解输出 `WARN` 与无注解静默两种启动行为单测，以及 `sdk-host-probe` / `sdk-host-probe-log4j2` 零侵入回归锁。 |

## 当前口径

- **条件装配零强制依赖与缺依赖告警（2026-12-13 定案）**：自动装配切面仅受 `@ConditionalOnClass(ProceedingJoinPoint.class)` 保护，不设多余开关；`perm-client-spring-boot-starter` 仅以 `optional=true`（或 `provided`）声明 AspectJ 编译期可见，不向宿主传递 `spring-boot-starter-aspectj`。当宿主未引入 AspectJ 但代码中标注了 `@RequirePermission` 时，启动检查器输出明确 `WARN` 告警防止安全注解静默失效；未使用该注解的宿主零告警。
- **安全 SpEL 边界**：参数提取表达式一律使用 `SimpleEvaluationContext.forReadOnlyDataBinding()`（禁用 `T(...)` 类型引用与构造器调用），防止表达式注入；必需的资源编码求值为空或空白时 fail-closed 拒绝，不退化为类型级放行。
- **不替代网关准入与验签**：`@RequirePermission` 仅承载业务层的最终实例/类型检查，前置网关非对称验签过滤器（高优先级）必须先于本切面建立可信主体上下文；无合法主体上下文时直接拒绝。

## 验收对照

- [ ] 在 `docs/design/extension-guide.md` 定稿 `@RequirePermission` 注解契约：明确注解属性（资源类型码、操作码、资源编码表达式、可选父资源类型/编码/操作表达式、是否类型级检查）、SpEL 参数提取规则、当前请求主体/租户上下文来源、多租户显式凭证解析扩展点及拒绝/技术故障异常语义。
- [ ] `perm-client-core` 落地 `@RequirePermission` 注解定义与核心校验执行器（消费 [T-ACCESS-185](T-ACCESS-185.md) 的 `PermClient` 与网关验签后的可信请求上下文），支持静态值与表达式提取资源编码及可选父上下文。
- [ ] `perm-client-spring-boot-starter` 新增可选 AOP 自动装配切面：仅按 `@ConditionalOnClass(ProceedingJoinPoint.class)` 条件装配（不设多余 `aop.enabled` 开关，不向宿主传递 AspectJ）——引入 AspectJ 时拦截标注 `@RequirePermission` 的方法并先于业务逻辑执行最终权限检查；未引入 AspectJ 时不装配切面且零启动报错，并在启动阶段扫描宿主 Bean 方法：若发现标注了 `@RequirePermission` 则输出明确 `WARN` 告警提示补引 `spring-boot-starter-aspectj`（未标注该注解的宿主零告警）。
- [ ] 补齐 SpEL 参数解析（含嵌套 DTO 属性、空值/缺失拒绝、防非法表达式边界）、正向放行、403 拒绝、服务端不可达 fail-closed、无 AspectJ 宿主带注解输出 `WARN` / 无注解静默通过（含 `sdk-host-probe` / `sdk-host-probe-log4j2`）回归测试，全部通过。

## 非目标 / 遗留

- 不在本卡改写 `example-service` 业务范例或清理内存报表路由族（归 [T-ACCESS-186](T-ACCESS-186.md)）。
- 不新增通用 SQL 数据过滤自动改写注解（范围过滤继续由业务层显式调用 `PermClient.queryScopes` 完成）。
