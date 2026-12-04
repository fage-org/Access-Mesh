---
doc_type: task
id: T-ACCESS-160
title: OAuth2 用户活跃判定收敛共享
status: done
plan: docs/archive/2026-12-04/architecture-boundary-remediation-plan.md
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
last_updated: 2026-11-23
---

## 背景

来源：[T-ACCESS-154](T-ACCESS-154.md) 核查发现（2026-11-17 用户拍板收敛）。OAuth2 用户活跃谓词存在两份字面相同拷贝：`RequestContextInterceptor.java` OAuth2 JWT 入口内联（约 520 行）与 `OAuth2AppServiceImpl.assertActiveUser`（约 890 行，兑换/刷新路径经 `requireActiveUser` 调用）。

风险场景：将来用户新增第三种停用形态（如锁定列）只改一份拷贝时，兑换/刷新拒绝而已签发 JWT 照常放行（或反向），两入口行为分叉；各自测试只锁自己那份谓词，分叉不会被现有用例暴露。

## 范围

提取共享判定到 `UserDomainService`（如 `assertActive(SysUser)`），`RequestContextInterceptor` 与 `OAuth2AppServiceImpl` 两处改为调用共享方法。不改错误码、不改任何拒绝路径语义、不新增契约或 schema。纯代码收敛，无设计文本变更；实施中若发现架构 §6.1 描述需订正则一并处理并回填 design_refs。

## 当前口径

用户已确认实施（2026-11-17，T-ACCESS-154 核查取舍：收敛共享）。当前口径：OAuth2 用户活跃判定由 `UserDomainService.isActive` 单源承担，已签发令牌入口与授权码签发（含授权预览）、兑换、刷新令牌路径调用它，各入口拒绝形态不变；实现与验证见完成记录。

## 验收对照

- [x] 收敛为单一共享方法，两处调用，两份拷贝删除。
- [x] 行为零变化（错误码与拒绝路径不变）。
- [x] access-service 单测轨道全绿。

## 非目标 / 遗留

不做认证通道统一、不拆 `OAuth2AppServiceImpl`、不改其他认证逻辑——T-ACCESS-154 已评估并拍板维持现状（依据见该卡完成记录）。

## 完成记录

2026-11-23 完成。

实现：`UserDomainService.isActive(SysUser)`（用户存在、已启用且未处于强制重置密码状态，启用即 status=1）是 OAuth2 用户活跃判定的唯一实现；`RequestContextInterceptor`（已签发令牌入口）与 `OAuth2AppServiceImpl.assertActiveUser`（授权码签发——含授权预览，及兑换、刷新令牌路径）改为调用它，两份内联判断删除。拒绝形态不变：令牌入口 401；authorize 为 OAUTH2_CLIENT_INVALID，兑换为 OAUTH2_CODE_INVALID，刷新为 OAUTH2_TOKEN_INVALID，失败审计保留。范围举例的 `assertActive(SysUser)` 只能抛单一错误码，无法保持各路径原有错误码，故共享的是返回布尔值的判定，拒绝仍由调用方执行。无契约、DTO、schema 改动。

测试：新增 `UserDomainServiceImplTest`（判定真值表；纯内存判定、不访问数据库）。mock `UserDomainService` 的既有用例补「判定为活跃」的设定，断言未改；`RequestContextInterceptorTest.shouldBindUser_whenValidOAuth2Jwt` 与 `OAuth2AuthorizeSerializeRecheckTest.authorizeRejectedWhenSessionSubjectChangedAfterLockRead` 各加一条「入口确实调用共享方法」的断言，入口重新内联判断时失败。断言有效性实证：判定实现临时漏掉强制改密条件时 `shouldReturnInactive_whenUserForcedToResetPassword` 失败（`Expecting value to be false but was true`）；两处入口临时还原为内联判断时上述两条调用断言失败（`Wanted but not invoked: userDomainService.isActive(`）。

验证（2026-11-23）：`mvn test -pl access-service -DskipTestcontainers=true` — 1996 项（含新增 6 项）0 失败 0 错误 0 跳过。容器轨道与 E2E 未运行，由 T-ACCESS-159 联合验收覆盖。

设计核对：架构 §6.1 与契约不描述该判定的代码位置，行为口径（未改密用户不能签发或使用 OAuth2 委托凭据）未变，无设计文本变更。登录入口的状态检查（`AuthAppServiceImpl`，仅判断启用——强制改密用户须能登录改密）语义不同，不在收敛范围。

**codex sol 外评处置（2026-11-23，gpt-6.1-sol + max，read-only，multi_agent 硬关）**：P0~P3 均为 0，过度设计可裁剪项无，专项八项核查全过。存量观察 1 条属实并同批处置——契约 §6.2 仍写启动防护「禁止覆盖 `/api/access/**` 内部凭证空间」，与 T-ACCESS-042 守卫退役裁决及架构 §6.1 不一致，已订正为现行口径（superseded 旧册同款表述为历史证据不动）。对照评审枚举的入口全集，注释、任务卡与计划中的路径列表补上授权预览（`previewAuthorization`，与 authorize 共用 `prepareAuthorization`）。
