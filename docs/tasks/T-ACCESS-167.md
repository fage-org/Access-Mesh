---
doc_type: task
id: T-ACCESS-167
title: 租户门禁云原生化与原生会话 credential_version
status: proposed
plan: docs/plans/iam-architecture-refactoring-plan.md
domain: cross-service
design_refs:
  - docs/design/iam-architecture-refactoring-design.md#s8-4-tenant-gate
  - docs/design/iam-architecture-refactoring-design.md#s8-1-oauth2
  - docs/design/tenant-lifecycle.md#redis-gate
  - docs/design/services/gateway.md
  - docs/ops/deployment.md
depends_on:
  - T-ACCESS-163
  - T-ACCESS-165
acceptance:
  - "Flyway `V1__init_schema.sql` 中 `sys_tenant` 新增 `gate_revision BIGINT NOT NULL DEFAULT 1`（每次 `1→0` 与 `0→1` 启停变更均递增；`session_epoch` 保持仅 `1→0` 递增），`sys_user` 新增 `credential_version BIGINT NOT NULL DEFAULT 1`（改密与重置密码递增）。"
  - "`common` 租户门禁协议与 `tenant-gate.lua` 彻底移除 `INFO`、`run_id` 与多 Key `READ_BATCH` Lua；单租户单 Key `access:tenant-gate:{tenantId}` 存储 `\"{status}|{session_epoch}|{gate_revision}\"` 并带短 TTL（15~30s，可配置）；读路径走普通单 Key `GET`，写路径走无 `INFO` 单 Key Lua 按严格 `new_gate_revision > current_gate_revision` 条件写入。"
  - "`TenantGateRepairScheduler` 维持纯 `@Scheduled` + PG `FOR UPDATE SKIP LOCKED`，续期前从 PG 重读最新 `status`/`session_epoch`/`gate_revision` 核对一致后再按单 Key 写入，不再调用多 Key `READ_BATCH` 或盲目延长 TTL。"
  - "`access-service` 提供受控内部端点 `/internal/tenant-gate/resolve`（走内部服务认证）；`gateway` `TenantGateFilter` 遇 Key 缺失或 `BLOCKED` 时执行单租户进程内合并回源（短超时默认 500ms），回源失败或超时一律 fail-closed 返回 503。"
  - "`TenantSessionStamp`、`TenantAccessGuard`、`TenantGateFilter` 及登录/改密/重置密码链路移除 `redisProcessId` 依赖，补齐 `credential_version` 校验（改密/重置密码后旧原生会话被拒绝）；同步回写 `tenant-lifecycle.md` §144–147 与 `docs/ops/deployment.md`（关闭门禁/会话 Redis 旧 RDB 恢复基线）；定向容器测试与单测全绿。"
design_writeback:
  required: true
  status: pending
last_updated: 2026-12-04
---

## 背景

依据[重构方案 §8.4](../design/iam-architecture-refactoring-design.md#s8-4-tenant-gate)与[§8.1](../design/iam-architecture-refactoring-design.md#s8-1-oauth2)，现行租户门禁在每次请求的 Lua 脚本内调用 `redis.call('INFO', 'server')` 读取 `run_id`，并使用多 Key `READ_BATCH` Lua，与公有云托管 Redis（常禁用 `INFO`）及 Redis Cluster 跨槽限制不兼容；同时 `session_epoch` 仅在停用时递增，若只用 `session_epoch` 做条件写会在「停用后重新启用」时产生同代次写竞争。本卡落地无 `INFO` 的云原生租户门禁与 `credential_version` 会话校验，显式取代 [tenant-lifecycle.md](../design/tenant-lifecycle.md#redis-gate) §144–147 的单主 `run_id` 绑定条款。

## 范围

| 模块 / 位置 | 实施前 | 目标 |
|---|---|---|
| `V1__init_schema.sql`、`SysTenant`、`SysUser`、`TenantMapper`、`UserMapper` | 无 `gate_revision`、`credential_version` | `sys_tenant` 增 `gate_revision BIGINT NOT NULL DEFAULT 1`；`sys_user` 增 `credential_version BIGINT NOT NULL DEFAULT 1`；启停状态变更同时递增 `gate_revision`（停用时同步递增 `session_epoch`）；改密/重置密码递增 `credential_version` |
| `common/security` 与 `security/tenant-gate.lua` | Lua 调 `INFO`/`run_id`、多 Key `READ_BATCH`；`TenantSessionStamp` 存 `redisProcessId` | 去掉 `INFO`/`run_id`/`READ_BATCH`；单 Key `access:tenant-gate:{tenantId}` 值 `"{status}\|{session_epoch}\|{gate_revision}"` + 短 TTL（15~30s）；单 Key 写 Lua 严格比较 `new_gate_revision > current_gate_revision`；`TenantSessionStamp` 改存 `epoch`、`credentialVersion`、`forceResetPwd` |
| `access-service/tenant`、`auth`、`user` | `TenantGateRepairScheduler` 调 `readBatch`；无内部回源端点；改密靠截取密码盐前缀 | 新增受控内部端点 `/internal/tenant-gate/resolve`（查 PG 并按 `gate_revision` 条件回填 Redis）；`TenantGateRepairScheduler` 逐批从 PG 核对最新行后单 Key 刷新；`TenantAccessGuard` 与登录/改密链路按 `credential_version` 签发与校验 |
| `gateway` | `TenantGateFilter` 执行 `READ_SESSION` Lua 并核对 `redisProcessId` | 正常流量执行单 Key `GET`；遇 Key 缺失或 `BLOCKED` 时走单租户进程内合并回源 `/internal/tenant-gate/resolve`（短超时 ~500ms，失败 fail-closed 503）；校验 `session_epoch`、`credential_version` 与 `forceResetPwd` |
| 文档与部署基线 | `tenant-lifecycle.md` §144–147 要求单主 `run_id` | 显式回写云原生门禁协议，并在 `docs/ops/deployment.md` 写明承载门禁与会话的 Redis 须关闭旧 RDB 快照自动恢复（或放流量前清空门禁与会话键） |

## 当前口径

- **严格递增防倒退**：单 Key Lua 条件写使用 `new_gate_revision > current_gate_revision`（严格大于，不再允许同值覆写）；停用（`1→0`）递增 `gate_revision` 与 `session_epoch`，恢复（`0→1`）仅递增 `gate_revision`、`session_epoch` 不变，确保「停用→恢复→延迟旧停用写」无法覆盖最新状态。
- **Gateway 回源控制**：`/internal/tenant-gate/resolve` 仅接受内部服务认证，不暴露给外部客户端；Gateway 侧按 `tenantId` 做进程内单飞（single-flight）合并并发回源请求，避免 Key 过期瞬间的回源风暴；超时或任何异常严格 fail-closed 返回 HTTP 503（业务码 `11113`）。
- **原生会话 `credential_version`**：原生 Sa-Token 会话签发时写入用户当前 `credential_version`；改密或管理员重置密码时同事务递增 `sys_user.credential_version`；`TenantAccessGuard` 与 Gateway `TenantGateFilter` 校验会话中 `credential_version`（缺失或落后均按 401 拒绝，不再截取 BCrypt 盐前缀）。
- **显式取代与安全边界**：本卡取代 `tenant-lifecycle.md` §144–147 的 `INFO`/`run_id` 防线，防旧快照复活改由三道机制共同承接——部署基线禁旧 RDB 恢复 + `session_epoch`/`credential_version` 校验 + 15~30s 短 TTL 收敛窗口。
- **上游 SNAPSHOT 刷新**：改动 `common` 后须先执行 `mvn install -pl common -DskipTests` 再编译/测试 `access-service` 与 `gateway`。

## 验收对照

- [ ] Flyway `V1__init_schema.sql` 中 `sys_tenant` 新增 `gate_revision BIGINT NOT NULL DEFAULT 1`（每次 `1→0` 与 `0→1` 启停变更均递增；`session_epoch` 保持仅 `1→0` 递增），`sys_user` 新增 `credential_version BIGINT NOT NULL DEFAULT 1`（改密与重置密码递增）。
- [ ] `common` 租户门禁协议与 `tenant-gate.lua` 彻底移除 `INFO`、`run_id` 与多 Key `READ_BATCH` Lua；单租户单 Key `access:tenant-gate:{tenantId}` 存储 `"{status}|{session_epoch}|{gate_revision}"` 并带短 TTL（15~30s，可配置）；读路径走普通单 Key `GET`，写路径走无 `INFO` 单 Key Lua 按严格 `new_gate_revision > current_gate_revision` 条件写入。
- [ ] `TenantGateRepairScheduler` 维持纯 `@Scheduled` + PG `FOR UPDATE SKIP LOCKED`，续期前从 PG 重读最新 `status`/`session_epoch`/`gate_revision` 核对一致后再按单 Key 写入，不再调用多 Key `READ_BATCH` 或盲目延长 TTL。
- [ ] `access-service` 提供受控内部端点 `/internal/tenant-gate/resolve`（走内部服务认证）；`gateway` `TenantGateFilter` 遇 Key 缺失或 `BLOCKED` 时执行单租户进程内合并回源（短超时默认 500ms），回源失败或超时一律 fail-closed 返回 503。
- [ ] `TenantSessionStamp`、`TenantAccessGuard`、`TenantGateFilter` 及登录/改密/重置密码链路移除 `redisProcessId` 依赖，补齐 `credential_version` 校验（改密/重置密码后旧原生会话被拒绝）；同步回写 `tenant-lifecycle.md` §144–147 与 `docs/ops/deployment.md`（关闭门禁/会话 Redis 旧 RDB 恢复基线）；定向容器测试与单测全绿。

## 非目标 / 遗留

- 认证防爆破限流（登录/验证码/OAuth2 滑动窗口限流及登录锁定前置）排入阶段三，不在本卡实现。
- OAuth2/OIDC 令牌的 `se`/`cv` 校验随阶段三 Spring Authorization Server 一并落地。
