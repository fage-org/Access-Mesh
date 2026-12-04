---
doc_type: task
id: T-PERM-116
title: SDK 协议与客户端职责边界核查
status: done
plan: docs/archive/2026-12-04/architecture-boundary-remediation-plan.md
domain: cross-service
design_refs:
  - docs/design/service-authentication.md
  - docs/design/extension-guide.md
  - docs/design/access-service-api-contract.md
  - docs/design/architecture.md
  - docs/design/project-rules.md
depends_on: []
acceptance:
  - "核对原报告所列建议与当前实现/规范/已有任务，明确成立、已覆盖、已知边界或证据不足，不照单全收。"
  - "形成具体场景与可审阅方案；未确认项保持待定，不能记为接受风险或已经决定不改。"
  - "用户确认后的长期结论归 design_refs；需要实施时分配未占用实现任务并同步本计划、看板和依赖。"
  - "核查阶段仅做必要只读/最小验证；不默认写测试、跑全量或启动大范围重构。"
design_writeback:
  required: true
  status: done
last_updated: 2026-11-23
---

## 背景

来源：原报告（外评快照按定规不入库） §二 perm-common／client／registration、§七 SDK 管理接口；覆盖定位见[范围映射](evidence/architecture-boundary-remediation/scope-map.md)。基线为 `44e5b03e2`，原报告的推测与测试声明不自动作为本任务已完成证据。

perm-common 含协议与 Feign 传输适配；PermissionFeignClient 混有运行时、同步和管理方法，各方法认证前提不同；registration 有真实显式发布消费者。

## 范围

枚举真实消费方、认证前提、宿主装配及依赖边；核对按包分层和拆小接口是否能降低误用，识别未消费管理方法的兼容承诺。

## 当前口径

核查完成（2026-11-23）。当前口径：

1. SDK 客户端定位为服务凭证通道客户端，管理面方法不再受支持并移除；保持单一接口、不按用途拆分。实施由 [T-PERM-122](T-PERM-122.md) 承载，完整口径见[服务认证 §3.6](../../../../docs/design/service-authentication.md#sdk-client-scope)。
2. perm-common 按包分层：`dto`、`enums`、`event` 为协议，`util` 为算法，`feign` 为传输适配；只落文档口径（[工程规范 §5.5](../../../../docs/design/project-rules.md#55-依赖传递边界common--权限-sdkt-access-100-收口)），不另拆 Maven 模块，不设架构测试。
3. registration starter 维持显式发布，不做后台扫描、自动重试、自动建资源、自动授权，边界写入[扩展指南](../../../../docs/design/extension-guide.md) §6 能力边界；两个宿主探针保留。
4. 白名单中未在 SDK 暴露的端点登记为 [Q-090](../../../../docs/pending-problems.md#q-090)，不在本计划处理。
5. 原报告的接入旅程建议在文档侧已由扩展指南 §2 的接入主线覆盖，前端导航部分归 [T-FE-085](T-FE-085.md)。

权威回写位置：[docs/design/service-authentication.md](../../../../docs/design/service-authentication.md)（§3.6、§4）、[docs/design/extension-guide.md](../../../../docs/design/extension-guide.md)（§2.3、§6）、[docs/design/access-service-api-contract.md](../../../../docs/design/access-service-api-contract.md)（§24.3、资源关系章节）、[docs/design/architecture.md](../../../../docs/design/architecture.md)（§4.4、§4.5.1）、[docs/design/project-rules.md](../../../../docs/design/project-rules.md) §5.5。本卡只做只读核查，不修改生产代码与测试；代码改动由 T-PERM-122 承载。

## 验收对照

- [x] 核对原报告所列建议与当前实现/规范/已有任务，明确成立、已覆盖、已知边界或证据不足，不照单全收。
- [x] 形成具体场景与可审阅方案；未确认项保持待定，不能记为接受风险或已经决定不改。
- [x] 用户确认后的长期结论归 design_refs；需要实施时分配未占用实现任务并同步本计划、看板和依赖。
- [x] 核查阶段仅做必要只读/最小验证；不默认写测试、跑全量或启动大范围重构。

## 非目标 / 遗留

不自动启动本计划外暂缓事项。新发现缺陷或范围变化须先核实；有现有任务/问题载体则回链，无载体且暂不可执行才按治理登记。需要增加实现卡时从看板计数器取未占用编号，同步计划与 T-ACCESS-159 的依赖；不以本卡核查结论自动授权实施。

## 完成记录

2026-11-23 完成（只读核查，无生产代码与测试改动）。

盘点：`PermissionFeignClient` 的方法声明分两组——凭证通道方法（运行时查询、资源同步、接口准入，前两组各有显式凭证头重载）与管理面方法（用户、角色、用户角色、资源、操作、有效权限码、资源关系候选与详情），声明清单以 `PermissionFeignClientContractTest` 的封闭路径清单为准。仓库内经 SDK 调用的生产代码只有 example-service 的 `BusinessPermChecker`、`DemoDataPermissions`、`DemoPublicationAppServiceImpl`，使用 checkAuth、batchCheckAuth、queryResources、queryScopes、syncResource；管理面方法与 fullSyncResources、interfaceAdmission 没有仓库内消费方。管理面路径不在 `M2mCredentialEndpoints` 白名单，SDK 凭证拦截器不注入凭证，`ServiceAuthArbiter` 对无凭证、无内部密钥的直连请求返回 403。perm-common 的 `dto`、`enums`、`event`、`util` 四个包不依赖 Spring、Feign 与 `feign` 包，`feign` 包只被两个 starter 的 `@FeignClient` 接口引用。registration starter 开关默认关闭，无定时、异步、重试或扫描，仅配置 `manifest-location` 时启动发布一次。两个宿主探针各锁一种宿主侵入回归，Log4j2 宿主形态只有 `sdk-host-probe-log4j2` 能测到。

原报告建议判定（§二 perm-common／client／registration、§五 宿主探针、§七 SDK 管理接口、§四 接入旅程）：

- perm-common 协议与传输混放属实；按包区分在代码上已成立，缺文档口径——已写入工程规范 §5.5。
- 单一 Feign 接口混合认证前提不同的方法属实；管理面方法移除后前提只剩服务凭证一种，保持单一接口——实施见 T-PERM-122。
- 接入方误以为服务凭证可调全部方法的风险属实，服务端不因此放行（拦截器不注入、仲裁器白名单）。
- registration starter 显式发布边界与两个宿主探针保留，现状即建议形态——边界写入扩展指南能力边界表。
- 接入旅程在文档侧已由扩展指南 §2 接入主线（T-ACCESS-053）覆盖；前端导航归 T-FE-085。

核查中发现、原报告未列：白名单中 service-config/sync-v2 与 abstract-user、abstract-role、user-role 的 sync、full-sync 未在 SDK 暴露，登记 Q-090；管理面方法曾与服务端形态不一致（契约总册资源同步章节记载 T-PERM-028 三处订正）；契约 §24.3「只允许四运行时查询追加显式凭证头」与接口现状（资源 sync/full-sync 亦有显式凭证头重载）不一致，已订正。

本地双轨核对：无代码改动；文档轨将各新增表述与代码逐项对照（接口方法与白名单、拦截器与仲裁器拒绝路径、perm-common 各包 import、registration starter 装配、探针用例），无待处置项。

**codex sol 外评处置（2026-11-23，gpt-6.1-sol + max，read-only，multi_agent 硬关）**：评审范围 `1b86b3f4a..aa08493c2`，未发现具有明确证据的生产级缺陷，过度设计可裁剪项无，专项核查全部通过，T-ACCESS-160 的外评处置提交 `b2d8a0397` 一并复核通过。文字订正已采纳：T-PERM-122 对 DTO 守卫测试的描述改为「检查 DTO 契约，不依赖 Feign 方法声明」；服务认证 §3.6 与本卡完成记录去掉清单总量数字，改以接口与 `PermissionFeignClientContractTest` 的封闭清单为准，Q-090 同款一并处理。

design_writeback：service-authentication.md（新增 §3.6 SDK 客户端支持范围，订正 §4 候选与详情表述）、extension-guide.md（§2.3 支持范围表述，§6 能力边界新增 SDK 调用管理接口与 registration 自动化两行）、access-service-api-contract.md（§24.3 新增 SDK 支持范围并订正显式凭证头重载表述，资源关系章节订正候选与详情表述）、architecture.md（§4.4 与 §4.5.1 的 SDK 组件口径对齐，显式凭证头重载表述补资源同步）、project-rules.md §5.5（perm-common 包分层）。T-PERM-122 完成时，由该卡清除服务认证 §3.6 的存量声明移除说明，并订正其余文档对管理方法的表述。

验证方式：代码、测试、设计文档与归档任务卡逐项只读对照；未运行 Maven、前端测试或容器轨（无代码改动）。
