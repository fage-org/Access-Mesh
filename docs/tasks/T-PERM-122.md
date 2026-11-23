---
doc_type: task
id: T-PERM-122
title: SDK 凭证通道定位落地（移除管理方法）
status: proposed
plan: docs/plans/architecture-boundary-remediation-plan.md
domain: cross-service
design_refs:
  - docs/design/service-authentication.md
  - docs/design/extension-guide.md
  - docs/design/access-service-api-contract.md
  - docs/design/architecture.md
  - docs/design/access-service-architecture.md
depends_on: []
acceptance:
  - "`PermissionFeignClient` 只保留凭证通道方法：运行时查询四件套、资源 sync/full-sync、接口准入两端点，含既有显式凭证头重载；管理面方法声明全部移除，类注释写明全部方法走服务凭证通道、管理面不在 SDK。"
  - "`PermissionFeignClientContractTest` 的封闭路径清单与显式凭证头重载清单同剩余方法一一对应；SDK 各模块测试与两个宿主探针通过。"
  - "剩余方法的路径、DTO 与凭证注入不变；example-service 与 e2e 按适用轨道通过。"
  - "无服务端端点、契约 DTO、schema 改动；各设计文档对管理方法的残余表述订正，服务认证 §3.6 的存量声明移除说明清除；CHANGELOG 记录不兼容变更。"
design_writeback:
  required: true
  status: pending
last_updated: 2026-11-23
---

## 背景

来源：[T-PERM-116](T-PERM-116.md) 核查（2026-11-23）。`PermissionFeignClient` 的管理面方法在仓库内没有 SDK 消费方，且在任何受支持的配置下都返回 403：SDK 凭证拦截器不向白名单外路径注入凭证，服务端仲裁器拒绝无凭证、无内部密钥的直连请求；平台内部密钥自 T-ACCESS-080 起不再分发给 SDK 接入方。这批声明曾与服务端形态不一致（契约总册资源同步章节记载 T-PERM-028 的三处订正）。

## 范围

移除 `PermissionFeignClient` 的管理面方法声明（用户删除、角色增查、用户角色查/分配/撤销、资源增改删、操作列表、有效权限码、资源关系候选与详情），保留凭证通道方法并补充类注释；同步 `PermissionFeignClientContractTest` 的封闭路径清单；订正引用这些方法的文档表述——含契约总册「Req 单源」段落对 SDK 消费方及 `PermissionFeignClient.getRole`、`deleteResources` 的记述，以及各设计文档中的存量声明移除过渡说明；CHANGELOG 记录不兼容变更。协议 DTO 保留在 perm-common：服务端控制器与前端对账清单仍在使用；`PermCommonReqContractTest`（注解签名、组件顺序与类型快照）与 `BatchEntrySizeValidationTest` 检查的是 DTO 契约，不依赖 Feign 方法声明，不受方法移除影响。

## 当前口径

SDK 客户端定位为服务凭证通道客户端，保持单一接口、不按用途拆分；完整口径见[服务认证 §3.6](../../docs/design/service-authentication.md#sdk-client-scope)。

## 验收对照

- [ ] `PermissionFeignClient` 只保留凭证通道方法：运行时查询四件套、资源 sync/full-sync、接口准入两端点，含既有显式凭证头重载；管理面方法声明全部移除，类注释写明全部方法走服务凭证通道、管理面不在 SDK。
- [ ] `PermissionFeignClientContractTest` 的封闭路径清单与显式凭证头重载清单同剩余方法一一对应；SDK 各模块测试与两个宿主探针通过。
- [ ] 剩余方法的路径、DTO 与凭证注入不变；example-service 与 e2e 按适用轨道通过。
- [ ] 无服务端端点、契约 DTO、schema 改动；各设计文档对管理方法的残余表述订正，服务认证 §3.6 的存量声明移除说明清除；CHANGELOG 记录不兼容变更。

## 非目标 / 遗留

不拆分 `PermissionFeignClient`；不补白名单中未在 SDK 暴露的端点（[Q-090](../../docs/pending-problems.md#q-090)）；不改凭证拦截器、宿主装配与 registration starter；perm-common 包分层只保留[工程规范 §5.5](../../docs/design/project-rules.md#55-依赖传递边界common--权限-sdkt-access-100-收口) 的文档口径，不设架构测试。
