---
doc_type: task
id: T-PERM-122
title: SDK 凭证通道定位落地（移除管理方法）
status: done
plan: docs/archive/2026-12-04/architecture-boundary-remediation-plan.md
domain: cross-service
design_refs:
  - docs/design/service-authentication.md
  - docs/design/extension-guide.md
  - docs/design/access-service-api-contract.md
  - docs/design/architecture.md
  - docs/design/access-service-architecture.md
  - docs/design/access-service-capability-structure.md
depends_on: []
acceptance:
  - "`PermissionFeignClient` 只保留凭证通道方法：运行时查询四件套、资源 sync/full-sync、接口准入两端点，含既有显式凭证头重载；管理面方法声明全部移除，类注释写明全部方法走服务凭证通道、管理面不在 SDK。"
  - "`PermissionFeignClientContractTest` 的封闭路径清单与显式凭证头重载清单同剩余方法一一对应；SDK 各模块测试与两个宿主探针通过。"
  - "剩余方法的路径、DTO 与凭证注入不变；example-service 与 e2e 按适用轨道通过。"
  - "无服务端端点、schema 与在用契约 DTO 改动，随方法移除而失去全部引用方的 perm-common `UserRolesResp` 与仓库内零引用的 `IdWithTenantReq` 删除；各设计文档对管理方法的残余表述订正，服务认证 §3.6 的存量声明移除说明清除；CHANGELOG 记录不兼容变更。"
design_writeback:
  required: true
  status: done
last_updated: 2026-11-23
---

## 背景

来源：[T-PERM-116](T-PERM-116.md) 核查（2026-11-23）。`PermissionFeignClient` 的管理面方法在仓库内没有 SDK 消费方，且在任何受支持的配置下都返回 403：SDK 凭证拦截器不向白名单外路径注入凭证，服务端仲裁器拒绝无凭证、无内部密钥的直连请求；平台内部密钥自 T-ACCESS-080 起不再分发给 SDK 接入方。这批声明曾与服务端形态不一致（契约总册资源同步章节记载 T-PERM-028 的三处订正）。管理方法移除后，perm-common 的 `UserRolesResp` 失去全部引用方（服务端使用自己的同名类，前端字段对账清单未登记 perm-common 份），2026-11-23 确认并入本卡删除；仓库内本就零引用的 perm-common `IdWithTenantReq` 同日确认删除。

## 范围

移除 `PermissionFeignClient` 的管理面方法声明（用户删除、角色增查、用户角色查/分配/撤销、资源增改删、操作列表、有效权限码、资源关系候选与详情），保留凭证通道方法并补充类注释；同步 `PermissionFeignClientContractTest` 的封闭路径清单；订正引用这些方法的文档表述——含契约总册「Req 单源」段落对 SDK 消费方及 `PermissionFeignClient.getRole`、`deleteResources` 的记述，以及各设计文档中的存量声明移除过渡说明；删除失去引用方的 perm-common `UserRolesResp` 与仓库内零引用的 `IdWithTenantReq`；CHANGELOG 记录不兼容变更。

协议 DTO 保留在 perm-common：管理面请求类型与资源关系的候选、详情类型由服务端控制器使用，`RoleResp`、`ResourceResp`、`OperationPermissionResp` 由前端字段对账清单（`tools/contracts/dto-fields.json`）登记。`PermCommonReqContractTest`（注解签名、组件顺序与类型快照）与 `BatchEntrySizeValidationTest` 检查的是 DTO 契约，不依赖 Feign 方法声明，不受方法移除影响。

## 当前口径

SDK 客户端定位为服务凭证通道客户端，保持单一接口、不按用途拆分；完整口径见[服务认证 §3.6](../../../../docs/design/service-authentication.md#sdk-client-scope)。`PermissionFeignClient` 只声明凭证通道方法，SDK 支持范围的封闭清单由 `PermissionFeignClientContractTest` 锁定。

## 验收对照

- [x] `PermissionFeignClient` 只保留凭证通道方法：运行时查询四件套、资源 sync/full-sync、接口准入两端点，含既有显式凭证头重载；管理面方法声明全部移除，类注释写明全部方法走服务凭证通道、管理面不在 SDK。
- [x] `PermissionFeignClientContractTest` 的封闭路径清单与显式凭证头重载清单同剩余方法一一对应；SDK 各模块测试与两个宿主探针通过。
- [x] 剩余方法的路径、DTO 与凭证注入不变；example-service 与 e2e 按适用轨道通过。
- [x] 无服务端端点、schema 与在用契约 DTO 改动，随方法移除而失去全部引用方的 perm-common `UserRolesResp` 与仓库内零引用的 `IdWithTenantReq` 删除；各设计文档对管理方法的残余表述订正，服务认证 §3.6 的存量声明移除说明清除；CHANGELOG 记录不兼容变更。

## 非目标 / 遗留

不拆分 `PermissionFeignClient`；不补白名单中未在 SDK 暴露的端点（[Q-090](../../../../docs/pending-problems.md#q-090)）；不改凭证拦截器、宿主装配与 registration starter；perm-common 包分层只保留[工程规范 §5.5](../../../../docs/design/project-rules.md#55-依赖传递边界common--权限-sdkt-access-100-收口)的文档口径，不设架构测试。

## 完成记录

2026-11-23 完成。

实施：`PermissionFeignClient` 移除管理面方法声明（用户删除、角色增查、用户角色查/分配/撤销、资源增改删、操作列表、有效权限码、资源关系候选与详情），保留凭证通道方法与既有显式凭证头重载，类注释写明全部方法走服务凭证通道、管理面不在 SDK；剩余方法的路径、DTO 与注解未改动。`PermissionFeignClientContractTest` 的封闭路径清单同步收窄，类注释改为锁定凭证通道契约。管理面方法在仓库内没有调用点：按方法名扫描全部 Java 源码，命中只有 access-service 自身 AppService 的同名方法。编译面：SDK 各模块、example-service 与两个宿主探针在依赖变更后重新编译并通过测试；gateway 与 access-service 依赖 perm-common，增量构建对二者判定无需编译，e2e 通过不能代替编译证据；最终以全仓 `mvn clean test-compile` 强制全量编译通过。DTO 引用面按全限定名逐类核对：随方法移除而失去引用方的 perm-common `UserRolesResp` 删除（服务端 `access.role.dto.resp.UserRolesResp` 不受影响），仓库内零引用的 `IdWithTenantReq` 一并删除；其余协议 DTO 的引用方见「范围」。

回归证据（2026-11-23）：

- 红跑：先收窄封闭清单、接口未动时 `PermissionFeignClientContractTest.contractPathsAreFrozen` 失败（期望 8 条路径、实际 23 条）；移除后同一命令 8 项 0 失败——`mvn test -pl perm-sdk/perm-client-spring-boot-starter -am -Dtest=PermissionFeignClientContractTest -Dsurefire.failIfNoSpecifiedTests=false`。
- `mvn test -pl perm-sdk/perm-common,perm-sdk/perm-client-spring-boot-starter,perm-sdk/perm-registration-spring-boot-starter,sdk-host-probe,sdk-host-probe-log4j2,example-service -am`（含 example-service 容器组，Docker 在线）：403 项 0 失败 0 错误 0 跳过。
- e2e：`mvn test -pl e2e -am -Dtest='*E2EIT,E2eProcessSupportTest' -Dsurefire.failIfNoSpecifiedTests=false`：42 项 0 失败 0 错误 0 跳过。
- `node tools/contracts/check-dto-fields.mjs`：49 个登记组通过。
- 全仓 `mvn clean test-compile`：BUILD SUCCESS，各模块均有实际编译记录。

未运行：access-service 与 gateway 的测试轨、前端测试（两模块的代码与依赖输入未改动）；全量回归留待 T-ACCESS-159 联合验收。

收尾（提交 `9b0e386d5`，2026-11-23）：删除 `IdWithTenantReq`，并订正与本卡无关的过时表述——`ExampleBusinessFinalCheckE2EIT` 类注释的认证通道（内部密钥改为服务凭证）、扩展指南 §2.4 与 `dependency-auto-grant.md` §16 的「动态 SQL 仍暂缓」。上述回归证据在收尾后的最终代码上重跑，结果不变。

design_writeback：service-authentication.md（§3.6 清除存量声明移除说明，改为 SDK 不声明管理方法）、access-service-api-contract.md（§2.5 Req 单源段落订正 SDK 消费方与 T-PERM-028 订正记述，§24.3 清除存量声明移除安排）、architecture.md（§4.5.1 `PermissionFeignClient` 行）、access-service-capability-structure.md（role 归位表与跨模块同名清单标注 perm-common 份 `UserRolesResp` 删除）。extension-guide.md（§2.3、§6）与 access-service-architecture.md（§6）经核对已是目标口径，未改动。CHANGELOG `[Unreleased]` 的 Removed 记录不兼容变更。

本地双轨核对：代码轨核对保留方法逐行未变、剩余路径全部在 `M2mCredentialEndpoints` 白名单内、DTO 引用面、注释现在时残留；文档轨核对轮次词扫描、去计数化、存量声明移除说明残留与链接可解析。代码轨查出的 perm-common `UserRolesResp` 失去引用方已按「范围」处置，其余无待处置项。

**codex sol 外评处置（2026-11-23，gpt-6.1-sol + max，read-only，multi_agent 硬关）**：评审范围 `6470a7b6e..9b0e386d5`，未发现具有明确证据的生产级缺陷，过度设计可裁剪项无；专项核查七项中，残留调用方、DTO 引用面、契约固化测试双向锁、安全面不变量与收尾订正均通过。文档与治理残留三条属实并同批处置：契约总册 §10.1 与 §22.2 把 `/user-role/list` 写成 SDK 消费或 SDK 持有角色查询，订正为业务键入参并注明 SDK 方法已移除；契约 §2.5「Req 单源」段的同名 Req 计数按触达清理；本卡验收与完成记录补记 `IdWithTenantReq` 与收尾提交。存量观察一条属实并同批处置：architecture.md §4.2 数据权限演示行仍写「延后 example 阶段／仅演进方向」，与 T-PERM-036 已交付不一致，订正为已交付口径。
