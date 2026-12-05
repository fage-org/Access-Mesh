# 文档治理规范

> 权威规则在 `docs/design/project-rules.md` §文档治理（仓库级，对 Codex 等所有工具生效）。
> 本文件为 Claude Code `.claude/rules/` 加载入口，内容以 project-rules.md 为准，不重复正文。

详见 `docs/design/project-rules.md` 末尾「文档治理」章节：

- 分层职责（API 契约/任务卡为唯一详细来源；phase plan/README 只留标题/状态/依赖/链接；待解决问题登记走 `docs/pending-problems.md` 前置队列，不复制定案正文）
- 写入口通用清单（事务/@PermissionChange/mark\*；原操作日志与审计记录两项已随 T-ACCESS-164 移除）
- 定稿前关键词扫描
- 测试适用性覆盖（禁止笛卡尔积）
- 方案收窄流程
- 禁止在活跃文档中记录讨论/评审轮次（只保留当前结论，按主题或决策编号组织）
- 任务卡正文与设计同等适用；`review → done` 的轮次词扫描步骤见 `design-plan-task-lifecycle` skill，词表见 `project-rules` §文档治理
