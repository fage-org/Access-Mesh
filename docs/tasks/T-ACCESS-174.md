---
doc_type: task
id: T-ACCESS-174
title: preview-grant-plan 有效操作/来源链后端增强与前端操作 ID 端到端切透（2B-3，含 2B 端到端回归）
status: in_progress
plan: docs/plans/iam-architecture-refactoring-plan.md
domain: cross-service
design_refs:
  - docs/design/iam-architecture-refactoring-design.md#s9-2-frontend-grant
  - docs/design/iam-architecture-refactoring-design.md#s2-1-no-bitmask
  - docs/design/frontend/permission-grant.md
  - docs/design/frontend/resource-operation.md
  - docs/design/access-service-api-contract.md#grant-contract
  - docs/design/dto-field-coverage.md
depends_on:
  - T-ACCESS-173
acceptance:
  - "增强 `POST /api/access/role-resource-permission/preview-grant-plan`：预览请求的内层 `request` 改为预览专用请求记录（不含 `expectedGrantVersion`；外层 `PreviewGrantPlanReq` 与保存请求 `ApplyGrantPlanReq` 不变，预览不返回 `versionStale`）；后端基于 `OperationCatalog` 与三执行器统一返回草稿提交后的最终有效操作集合（含操作 DAG 传递闭包、资源树继承与 `AUTO_DEP` 推导）及来源链，并保留 `maxItems`/`truncated` 响应预算保护。"
  - "前端完成去位掩码端到端切透：删除 `frontend/src/views/perm/grant/utils/source-chain.ts` 与全部 `BigInt` 位运算复刻代码；授权页消费后端预览结果与操作 ID/操作码；资源与操作定义页补齐操作覆盖关系（`operation_implication`）配置 UI。"
  - "跨服务全仓清扫：`access-service`、`gateway`、`perm-sdk`、`example-service`、`e2e` 与 `frontend` 零 `binaryBit`/`grantedBits`/`inheritMask` 活引用，`tools/contracts/dto-fields.json` 同步更新。"
  - "里程碑 2B 端到端验证通过：后端全模块编译/单测/关键跨服务与容器回归通过，前端 `typecheck`/`lint:check`/`test`/`contracts:check`/`build` 全部通过。"
design_writeback:
  required: true
  status: done
last_updated: 2026-12-09
---

## 背景

依据[重构方案 §2.1](../design/iam-architecture-refactoring-design.md#s2-1-no-bitmask) 与 [§9.2](../design/iam-architecture-refactoring-design.md#s9-2-frontend-grant)，授权页此前在前端维护了 `source-chain.ts` 并使用 `BigInt` 位运算复刻操作覆盖、资源树继承与来源链展示，与后端双写语义易漂移。在 [T-ACCESS-172](T-ACCESS-172.md) 与 [T-ACCESS-173](T-ACCESS-173.md) 完成去位掩码与三执行器引擎重写后，本卡同批将有效操作与来源链计算收归后端 `preview-grant-plan`，并端到端切透前端、网关与 SDK，避免二次返工。

## 范围

| 位置 | 改动内容 |
|---|---|
| `access-service`（`grant` / `bootstrap`） | 预览请求的内层 `request` 由 `ApplyGrantPlanReq` 改为新增的预览专用请求记录（`domainCode`、`roleTypeCode`、`roleExternalId`、`plan`，不含版本字段；类名 `GrantPlanPreviewRequest`——`PreviewGrantPlanReq` 已是外层信封，保留不动），保存请求 `ApplyGrantPlanReq` 及其 DTO 校验不变；增强 `AutoGrantInsightDomainService.previewGrantPlan` 与 `GrantPlanPreviewResp`：返回草稿应用后的有效操作集合（合并操作 DAG 传递闭包、资源树继承与 `AUTO_DEP` 推导）及结构化来源链；保持 `REPEATABLE_READ` 只读事务无写锁语义与 `maxItems`/`truncated` 响应预算保护；同步将 `BootstrapGraphDefinition` 中 `role-resource-permission/list`、`sub-perm-allowed-types` 与 `preview-grant-plan` 读/分档端点的网关准入映射由 `ROLE:MANAGE` 对齐为 `ROLE:VIEW`（`apply-grant-plan` 维持 `ROLE:MANAGE`），并补齐真实 PG 引导与网关准入回归（`AccessBootstrapPgIT`、`GrantReadRoutesBootstrapAdmissionPgIT`）。 |
| `frontend` | 彻底删除 `frontend/src/views/perm/grant/utils/source-chain.ts` 及其 `BigInt` 位运算辅助逻辑；授权页（`grant-plan`/`grant-store`/`GrantMatrixPanel`/`ExplainViewerDrawer` 等）改为消费操作 ID/操作码与后端 `preview-grant-plan` 返回的有效操作/来源链；资源与操作定义页新增操作蕴含覆盖边（`operation_implication`）查看与增删交互；预览请求的 TS 类型随内层请求解耦去掉 `expectedGrantVersion`（`PreviewGrantPlanReq.request` 与授权页预览调用处）；同步改造 Vitest 单测。 |
| `gateway` / `perm-sdk` / `example-service` / `e2e` / `tools` | 清理跨服务 DTO 与测试夹具中的 `binaryBit`/`grantedBits`/`inheritMask` 残留；更新 `tools/contracts/dto-fields.json`（登记新增的预览请求类型）。端到端授权与操作覆盖传播验收用例不在本卡新增，由 [T-ACCESS-177](T-ACCESS-177.md) 的联合回归承接。 |

## 当前口径

- **预览请求与保存请求解耦（2026-12-08 拍板）**：现状是外层 `PreviewGrantPlanReq{request, maxItems}` 的内层 `request` 复用保存请求 `ApplyGrantPlanReq`，`expectedGrantVersion` 随 `@Valid` 级联校验必填且非负，预览不读取也不比对。本卡保留外层信封，把内层 `request` 换成预览专用请求记录，预览不再要求调用方传版本；保存请求与其 DTO 校验不动。预览不做版本漂移提示（不返回 `versionStale`）：预览仅供参考，旧版本由保存时的 20082 `GRANT_VERSION_CONFLICT` 拦截。
- **计算单一权威**：有效操作集合与来源链唯一由后端 `preview-grant-plan` 依据最新事实与 `OperationCatalog` 计算，前端不再复刻任何位掩码或传递覆盖推导逻辑。
- **预算保护不退化**：预览响应继续保留 `maxItems` 与 `truncated` 截断上限，防止超大授权草稿撑爆单次响应载荷。
- **网关准入与服务层分档同源**：`BootstrapGraphDefinition` 中 `list`、`sub-perm-allowed-types` 与 `preview-grant-plan` 端点绑定 `ROLE:VIEW`（非空草稿预览仍在服务层强制 `ROLE:MANAGE` 守卫，写入口 `apply-grant-plan` 保持 `ROLE:MANAGE`）；管理员所持 `ROLE:MANAGE` 经 `operation_implication`（`MANAGE → VIEW`）继续通过网关准入。`AccessBootstrapInitializer` 仅检查映射缺失而不覆盖已有映射行的操作列，存量开发库需按[部署基线](../ops/deployment.md)重建数据库（或手工更新上述映射的 `required_operation_id`）。
- **里程碑 2B 准出门禁**：本卡完成即达成里程碑 2B 端到端准出标准（全仓零位掩码残留、三执行器全量接管、前后端与跨服务测试通过），解锁里程碑 2C（[T-ACCESS-175](T-ACCESS-175.md)）。

## 验收对照

- [ ] 增强 `POST /api/access/role-resource-permission/preview-grant-plan`：预览请求的内层 `request` 改为预览专用请求记录（不含 `expectedGrantVersion`；外层 `PreviewGrantPlanReq` 与保存请求 `ApplyGrantPlanReq` 不变，预览不返回 `versionStale`）；后端基于 `OperationCatalog` 与三执行器统一返回草稿提交后的最终有效操作集合（含操作 DAG 传递闭包、资源树继承与 `AUTO_DEP` 推导）及来源链，并保留 `maxItems`/`truncated` 响应预算保护。
- [ ] 前端完成去位掩码端到端切透：删除 `frontend/src/views/perm/grant/utils/source-chain.ts` 与全部 `BigInt` 位运算复刻代码；授权页消费后端预览结果与操作 ID/操作码；资源与操作定义页补齐操作覆盖关系（`operation_implication`）配置 UI。
- [ ] 跨服务全仓清扫：`access-service`、`gateway`、`perm-sdk`、`example-service`、`e2e` 与 `frontend` 零 `binaryBit`/`grantedBits`/`inheritMask` 活引用，`tools/contracts/dto-fields.json` 同步更新。
- [ ] 里程碑 2B 端到端验证通过：后端全模块编译/单测/关键跨服务与容器回归通过，前端 `typecheck`/`lint:check`/`test`/`contracts:check`/`build` 全部通过。

## 非目标 / 遗留

- 不在本卡拆解 `GrantDialog.vue` 组件树或将序号锁改为 `AbortController`（归阶段四 §9.2）。
- 不在本卡替换旧 JSON 条件编辑器为 CEL 编辑器（归 [T-ACCESS-176](T-ACCESS-176.md)）。
- 不在本卡新增端到端授权与操作覆盖传播验收用例——由 [T-ACCESS-177](T-ACCESS-177.md) 的联合回归承接（2026-12-09 拍板）。
- 生效集合不含子权限（`dependOn` 非空的授权行不进 `preview-grant-plan` 生效集合段，父权限已授予时运行时判定仍生效）——保持现状，是否纳入与契约措辞另行决策（[Q-100](../pending-problems.md#q-100)）。
- 生效集合与授权列表按被查看角色的全部授权返回，不按操作者的资源可见范围裁剪；授权页资源树仍按查看者范围裁剪，页面看不到被查看角色在其余资源上的权限。无 `ROLE:VIEW` 的用户也没有页面可查看角色权限。两者保持现状，登记 [Q-101](../pending-problems.md#q-101) 统一处理（2026-12-09 拍板）。
