---
doc_type: task
id: T-ACCESS-154
title: 认证通道矩阵与 OAuth2 职责核查
status: done
plan: docs/archive/2026-12-04/architecture-boundary-remediation-plan.md
domain: cross-service
design_refs:
  - docs/design/access-service-architecture.md
  - docs/design/services/gateway.md
  - docs/design/browser-session-authentication.md
depends_on: []
acceptance:
  - "核对原报告所列建议与当前实现/规范/已有任务，明确成立、已覆盖、已知边界或证据不足，不照单全收。"
  - "形成具体场景与可审阅方案；未确认项保持待定，不能记为接受风险或已经决定不改。"
  - "用户确认后的长期结论归 design_refs；需要实施时分配未占用实现任务并同步本计划、看板和依赖。"
  - "核查阶段仅做必要只读/最小验证；不默认写测试、跑全量或启动大范围重构。"
design_writeback:
  required: true
  status: done
last_updated: 2026-11-17
---

## 背景

来源：原报告（外评快照按定规不入库） §二 gateway、§三.1、§四登录；覆盖定位见[范围映射](evidence/architecture-boundary-remediation/scope-map.md)。基线为 `44e5b03e2`，原报告的推测与测试声明不自动作为本任务已完成证据。

匿名、Cookie、Bearer、OAuth2、M2M 有独立前提；自有 OAuth2 将授权码、刷新、客户端状态、密码指纹、租户代次和注销联动，原报告未指出新的协议漏洞。

## 范围

逐入口对照身份互斥/白名单/放行矩阵及已有测试，定位 OAuth2 不变量的实现归属与实际重复；结合 Redis 往返和在线回源占比判断是否需要测量。

## 当前口径

核查完成（2026-11-17）。三项拍板：①认证通道维持现状，gateway.md 增补「认证通道汇总矩阵」导出视图（规则权威仍在各节+契约+测试）；②OAuth2 用户活跃判定两份拷贝收敛共享，转出实现卡 [T-ACCESS-160](T-ACCESS-160.md)；③Redis 往返与在线回源占比不立专项测量任务，观测面已具备（指标名见 gateway.md 监控指标节）。通道统一经评估维持现状（依据见完成记录）。验证码替代通道沿 Q-068 暂缓。

权威回写位置：[docs/design/access-service-architecture.md](../../../../docs/design/access-service-architecture.md)、[docs/design/services/gateway.md](../../../../docs/design/services/gateway.md)、[docs/design/browser-session-authentication.md](../../../../docs/design/browser-session-authentication.md)。核查卡只授权形成证据/方案；具体实现由用户确认后另行登记实现卡。

## 验收对照

- [x] 核对原报告所列建议与当前实现/规范/已有任务，明确成立、已覆盖、已知边界或证据不足，不照单全收。
- [x] 形成具体场景与可审阅方案；未确认项保持待定，不能记为接受风险或已经决定不改。
- [x] 用户确认后的长期结论归 design_refs；需要实施时分配未占用实现任务并同步本计划、看板和依赖。
- [x] 核查阶段仅做必要只读/最小验证；不默认写测试、跑全量或启动大范围重构。

## 非目标 / 遗留

不自动启动本计划外暂缓事项。新发现缺陷或范围变化须先核实；有现有任务/问题载体则回链，无载体且暂不可执行才按治理登记。需要增加实现卡时从看板计数器取未占用编号，同步计划与 T-ACCESS-159 的依赖；不以本卡核查结论自动授权实施。

## 完成记录

2026-11-17 完成（只读核查，无生产代码/测试改动）。

五项结论（原报告 §二 gateway、§三.1、§四登录 责任项）：

1. 登录 Cookie/会话代际/迟到响应保护——已覆盖：T-ACCESS-109、T-FE-071/072 已实现并有行为测试（`BrowserAuthenticationTest` 四用例、`BrowserSessionFilterTest` 三用例）；Cookie+Bearer 同域混用拒绝在契约总册网页会话节（400）。验证码替代通道沿 Q-068 暂缓载体，不重复立项。
2. MAY_ENTER 不升级最终 ALLOW——已覆盖：现役实现即网关快照 MAY_ENTER + 业务服务最终检查（T-ACCESS-061 SDK starter 承载 §8.6）。
3. 五通道互斥/放行矩阵——规则全部存在且被测试锁定（`M2mCredentialFilterTest` 半头/管理端回落、`OAuth2PassthroughFilterTest` uuid 会话/无头/非 Bearer 不透传+相对序断言、`SecurityMatrixIT` 服务端矩阵）；过滤器链序实测与文档一致（-100/-90/-85/-80/-79/-75/-70/-65/-60/-50/-40/-35）；缺口仅为一屏汇总视图。拍板：gateway.md 增补「认证通道汇总矩阵」（已回写）。
4. OAuth2 维护成本——负担成立（`OAuth2AppServiceImpl` 1144 行六协议阶段汇集），但六不变量实现归属单源：指纹/链期限=`OAuth2JwtSupport.isCurrentCredential`（兑换/刷新/JWT 入口三处共用）、租户代次=`tenantAccess.requireEpoch`（三入口）、客户端定位=`OAuth2ClientDomainService`（三入口）、注销联动=改密 `StpUtil.logout(userId)`（`UserAppServiceImpl`）+ JWT 黑名单 + 指纹切断；未发现新协议漏洞。实际重复一处：用户活跃谓词两份拷贝（`RequestContextInterceptor` OAuth2 JWT 入口内联 vs `OAuth2AppServiceImpl.assertActiveUser`）。拍板：收敛共享，转出 [T-ACCESS-160](T-ACCESS-160.md)。
5. Redis 往返与回源占比——盘点：会话类路径（Cookie 适配后与原生 Bearer 同链）每请求约 2~3 次 Redis 往返（会话键校验、token-session 读、门禁 Lua）、OAuth2/M2M 透传网关侧 0 次；快照本地判定 O(1)，未命中才回源（5s 硬截止）。观测面已具备（`cache.l1.hits/misses`、`gateway.perm.unreachable`、`gateway.perm.fallback`，管理端口 Prometheus）。拍板：不立测量任务，结论已回写 gateway.md 监控指标节。

通道统一评估（用户要求补充）：合并通道损失安全语义或兼容承诺——Cookie↔Bearer 受 2026-10-17 S1/T1 拍板约束；OAuth2/M2M/平台身份语义不可并入用户会话（委托变全权、服务获用户全权、平台越租户边界）；统一认证入口为负收益（三个透传过滤器合计约 220 行单职责，合并即同类分支搬家+大类交叉状态）。维持一通道一过滤器+共享下游链现状。

design_writeback：gateway.md（「认证通道汇总矩阵」节+监控指标节测量结论+`last_reviewed`）。browser-session-authentication.md 与架构 §6.2 核对后无需变更（现文已准确反映行为）。

验证方式：设计文档与代码/测试逐项只读对照；全仓检索确认无既有汇总矩阵；未运行 Maven/前端测试（无代码改动）。

