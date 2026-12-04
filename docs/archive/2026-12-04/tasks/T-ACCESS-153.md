---
doc_type: task
id: T-ACCESS-153
title: 现役架构规则与交付状态订正
status: done
plan: docs/archive/2026-12-04/architecture-boundary-remediation-plan.md
domain: cross-service
design_refs:
  - docs/design/engine/overview.md
  - docs/design/engine/implementation.md
  - docs/design/architecture.md
  - docs/design/project-rules.md
  - docs/design/services/gateway.md
  - docs/ops/deployment.md
  - docs/design/services/example-service.md
  - docs/design/resource-association.md
depends_on: []
acceptance:
  - "原报告 §六各项均有文件/章节级处置，涉及工程规范的同型表述一并核对。"
  - "现役文档明确区分已采纳目标、代码现状、交付事实和历史追溯；旧类名仅在历史语境出现。"
  - "链接/锚点/语义及过程词扫描通过；无生产代码、可执行 DDL 或未经批准的新安全策略变更。"
design_writeback:
  required: true
  status: done
last_updated: 2026-11-09
---

## 背景

来源：原报告（外评快照按定规不入库） §五数据库与部署、§六、§七现役文档；覆盖定位见[范围映射](evidence/architecture-boundary-remediation/scope-map.md)。基线为 `44e5b03e2`，原报告的推测与测试声明不自动作为本任务已完成证据。

已核实：概览仍含同路径多资源 OR、退役 SnapshotAssembler 和有效角色 L1；无外键绝对规则与资源关系 DDL 冲突；安全头/限流和 example/关系交付状态有漂移。

## 范围

按具体主题修正原权威文件及 .claude/rules/security-standards.md 的冲突表述；以现行准入协议、schema、部署边界和交付证据核对，不按文档新旧简单取舍。

## 当前口径

保留当前完整路由匹配/歧义拒绝、有效角色 L2_ONLY、资源关系复合外键、TLS 终止层安全头及首期限流边界。未消解来源冲突先逐项交用户，不静默新增限流或删除外键。T-PERM-113/115 的目标与交付现状须同时准确表达（两卡已于 2026-11-02 收口，implementation §3.11 已标注实施完毕）。

权威回写位置：[docs/design/engine/overview.md](../../../../docs/design/engine/overview.md)、[docs/design/engine/implementation.md](../../../../docs/design/engine/implementation.md)、[docs/design/architecture.md](../../../../docs/design/architecture.md)、[docs/design/project-rules.md](../../../../docs/design/project-rules.md)、[docs/design/services/gateway.md](../../../../docs/design/services/gateway.md)、[docs/ops/deployment.md](../../../../docs/ops/deployment.md)、[docs/design/services/example-service.md](../../../../docs/design/services/example-service.md)、[docs/design/resource-association.md](../../../../docs/design/resource-association.md)。本卡建卡时处于 proposed、仅编排后续工作；2026-11-09 经用户授权执行（「完成 T-ACCESS-153」）并当日收口，两项未决形态（限流规则 MUST 处置、example 菜单/按钮行表达）经用户拍板后实施。现有明确取舍按原范围消费，不重复要求用户决定。

2026-11-09 实施收口（用户授权执行，未消解项经逐项拍板）：按代码/schema/部署真值订正现役表述——overview.md 五处（设计原则补 `resource_association` 复合外键例外、有效角色改 `EFFECTIVE_ROLES` L2_ONLY 现役链路、同路径多资源 OR 旧语义改完整路由匹配/歧义拒绝/唯一要求终态、退役 SnapshotAssembler 叙事改 T-ACCESS-062 终态、广播兜底 TTL 修正 ≤15s/30s 总预算，另审计节补判定证据专属提交一句）；architecture.md §7 与 project-rules §13.1/§13.3 外键绝对句改「默认逻辑 ID＋resource_association 复合外键唯一例外」；gateway.md 边界句拆三项（请求体 10MB=WebFluxConfig 实存、限流=Q3 首期不做、安全响应头=TLS 终止层）；security-standards §2/§4/§5 订正（限流保留 MUST＋钉死 Q3 首期边界与适用时点、安全头改 TLS 终止层注入、删「经 Gateway 过滤器设头」不实句、SSL 重定向归位 TLS 终止层——限流规则形态经用户拍板「保留 MUST+边界注记」）；implementation.md §2.3 接口清单补 `asyncRecordQueryEvidence` 与三通道分级注记、§5.2 兜底 TTL 同步修正；example-service.md 演示场景表「报表范围权限」「条件权限」由「规划」改「已交付」（锚定 T-ACCESS-140/T-PERM-036/T-ACCESS-142），「菜单/按钮权限」保留「规划（无现役承接任务）」经用户拍板；resource-association.md §6「ALL 与实例选择」状态由「目标待实施」订正为已随 T-ACCESS-148~150 交付；deployment.md 核对后无需改动（TLS 终止层口径本为正确侧）。连带修正：计划任务表 T-PERM-113/114/115 状态快照 ⚙️→✅ 与看板对齐。验证：全部新写入事实逐项对代码实证（AccessCacheCatalog EFFECTIVE_ROLES 行、schema:883-885 复合外键、WebFluxConfig:29、网关无限流与安全头代码全模块扫描、QueryAuditCollector CONFLICT_DETECTED、引擎关系运行时面）；语义残留扫描（任一资源权限/同一路径可映射/L1 CacheService/30-60s/目标待实施）现役文档零命中；旧类名清扫——现役文件中 SnapshotAssembler/PermQueryEngine 等仅存于退役标注或 superseded 文档；双轨本地评审自修两处（共享池 bean 名 accessAsyncExecutor 非 accessTaskExecutor、overview 映射字段名改中性表述避免引入第三字段名）。无生产代码、可执行 DDL 或部署配置改动。

codex sol 外评处置随批（gpt-6.1-sol + max，read-only，multi_agent 硬关；P0:0/P1:0/P2:1/P3:1）：P2 属实——首轮自扫 pattern 变体未覆盖的同型旧语义残留在类推面命中：契约总册 §22.1 第 11 项「任一映射资源权限通过即允许」多要求 OR 旧语义、architecture.md 模块表与鉴权流程图「OR 合并+三态判定/allowedApis」旧快照模型、permission-center-v3.5-design §1.3「接入侧鉴权全在 Gateway/业务服务不感知权限引擎/perm-client 无默认消费者」（T-ACCESS-061 交付前旧口径，该文件 status: adopted 现役）——三处全部直修为现行终态（要求唯一/四态/两层判定/perm-client 为业务最终检查默认通道）；P3 属实——project-rules §8.4.4 示例「resolveEffectiveRoles() 内置 L1/L2 缓存」直修为 EFFECTIVE_ROLES L2_ONLY；存量观察 2 条均属实并同批处置——implementation §2.3 示例保留的旧九参 asyncRecordLog 签名改实际 `OperationLogEntry` 形态、本卡建卡期「本卡处于 proposed」「T-PERM-113/115 未交付」两句终态订正。修复后以扩展 pattern（任一映射/通过即允许/OR 合并/三态判定/allowedApis/鉴权全在 Gateway/无默认消费者/内置 L1）复扫现役文档归零；专项七项中拍板忠实度/治理一致性/链接锚点/旧类名语境维持通过，过度设计无、存疑无。

## 验收对照

- [x] 原报告 §六各项均有文件/章节级处置，涉及工程规范的同型表述一并核对。（准入 OR/旧装配器/角色缓存三处归 overview.md 订正；无外键绝对规则归 overview/architecture/project-rules 三文件例外表述；限流安全头归 gateway.md+security-standards（deployment.md 为正确侧核对不动）；example/关系状态归 example-service.md 状态表+resource-association.md §6 标记；工程规范同型=project-rules §13.1/§13.3 两处一并订正）
- [x] 现役文档明确区分已采纳目标、代码现状、交付事实和历史追溯；旧类名仅在历史语境出现。（implementation.md §3.11 差异段已随 T-PERM-113/115/152 收口标注实施完毕——本次核对无需改；本次订正后旧类名仅存于显式退役标注〔overview:110 终态句/implementation §3.9/gateway.md:65/api-contract:2468/capability-structure:389〕或 superseded 文档〔query-engine-unification/r2-unified〕）
- [x] 链接/锚点/语义及过程词扫描通过；无生产代码、可执行 DDL 或未经批准的新安全策略变更。（新增链接目标与 #query-evidence-submission 锚点全部解析；语义残留现役零命中——首轮自扫 pattern 有限，codex sol 外评类推面补出四处同型残留并同批直修，扩展 pattern 复扫归零，见外评处置随批；过程词扫描任务卡与 design_refs 通过；git diff 仅含 docs/*.md 与 .claude/rules/security-standards.md；限流规则改动按用户拍板形态执行）

## 非目标 / 遗留

不自动启动本计划外暂缓事项。新发现缺陷或范围变化须先核实；有现有任务/问题载体则回链，无载体且暂不可执行才按治理登记。需要增加实现卡时从看板计数器取未占用编号，同步计划与 T-ACCESS-159 的依赖；不以本卡核查结论自动授权实施。

