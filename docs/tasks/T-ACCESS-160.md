---
doc_type: task
id: T-ACCESS-160
title: OAuth2 用户活跃判定收敛共享
status: proposed
plan: docs/plans/architecture-boundary-remediation-plan.md
domain: access-service
design_refs:
  - docs/tasks/T-ACCESS-154.md
depends_on: []
acceptance:
  - "用户活跃判定（user == null / status != 1 / forceResetPwd）收敛为单一共享方法（建议 UserDomainService 提供，两处调用），删除两份拷贝。"
  - "行为零变化：兑换/刷新路径错误码保持 OAUTH2_CODE_INVALID/OAUTH2_TOKEN_INVALID 族，OAuth2 JWT 入口保持 401 认证失败。"
  - "access-service 单测轨道全绿；无契约、DTO、schema 改动。"
design_writeback:
  required: false
last_updated: 2026-11-17
---

## 背景

来源：[T-ACCESS-154](T-ACCESS-154.md) 核查发现（2026-11-17 用户拍板收敛）。OAuth2 用户活跃谓词存在两份字面相同拷贝：`RequestContextInterceptor.java` OAuth2 JWT 入口内联（约 520 行）与 `OAuth2AppServiceImpl.assertActiveUser`（约 890 行，兑换/刷新路径经 `requireActiveUser` 调用）。

风险场景：将来用户新增第三种停用形态（如锁定列）只改一份拷贝时，兑换/刷新拒绝而已签发 JWT 照常放行（或反向），两入口行为分叉；各自测试只锁自己那份谓词，分叉不会被现有用例暴露。

## 范围

提取共享判定到 `UserDomainService`（如 `assertActive(SysUser)`），`RequestContextInterceptor` 与 `OAuth2AppServiceImpl` 两处改为调用共享方法。不改错误码、不改任何拒绝路径语义、不新增契约或 schema。纯代码收敛，无设计文本变更；实施中若发现架构 §6.1 描述需订正则一并处理并回填 design_refs。

## 当前口径

用户已确认实施（2026-11-17，T-ACCESS-154 核查取舍：收敛共享）。本卡为该拍板的实现载体，无待定项。

## 验收对照

- [ ] 收敛为单一共享方法，两处调用，两份拷贝删除。
- [ ] 行为零变化（错误码与拒绝路径不变）。
- [ ] access-service 单测轨道全绿。

## 非目标 / 遗留

不做认证通道统一、不拆 `OAuth2AppServiceImpl`、不改其他认证逻辑——T-ACCESS-154 已评估并拍板维持现状（依据见该卡完成记录）。
