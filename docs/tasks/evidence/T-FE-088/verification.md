# T-FE-088 实施验证

日期：2026-11-29。代码基线：`f8a79a208` 加 T-FE-087 与本卡的改动。

## 自动验证

- `pnpm typecheck`、`pnpm lint:check`（ESLint、Prettier、Stylelint）、`pnpm test:run`（65 files / 759 tests）与 `pnpm build` 通过。
- 新增用例在 `src/views/system/type-def/utils/system-settings.spec.ts` 的「类型所有者指针的合并」：没有原指针时选后清空不保留指针、从未选择原串不变、有原指针时清空回写原指针整体、选的就是原指针时不改写 `roleTypeCode`、清空时其余键保留、不是 JSON 对象时原串不变、空白串按空处理。
- 修复锁：把实现改回「算出的指针为空时原样返回」，两个用例失败（没有原指针时选后清空、清空时其余键保留），还原后通过。
- 另做的变异核查：选的就是原指针时改写成 `BASIC_ROLE`、空结果序列化为 `{}`、非对象文本被强行写入，对应用例均失败。

## 真实浏览器验证

环境：本机 `pnpm dev`（端口 8890）、gateway 8080、access-service 9100，PostgreSQL/Redis/Nacos 取自独立 compose 项目的新数据卷，经平台开通的验证租户 `tfe088`。租户里另建功能角色 `owner-b`。验证结束后服务、容器与数据卷已删除。

1. 新建自定义资源类型 `TFE088_TYPE`，库里 `extra` 是 `{"grantOriginRole": {"roleTypeCode": "BASIC_ROLE", "roleExternalId": "bootstrap-admin"}}`；该类型的授权根行（`role_resource_permission`，`grant_source = AUTHORITY_ROOT`）有四行，都属于 `bootstrap-admin`。
2. 把库里这个类型的 `grantOriginRole` 键去掉，模拟没有指针的存量类型。
3. 打开编辑：所有者角色显示缺省，扩展属性文本框是 `{}`。选择「所有者乙（owner-b）」。[选择后截图](tfe088-picked.png)
4. 用选择框的清除图标清空选择：所有者角色回到缺省。[清空后截图](tfe088-cleared.png) 点确定，提示「更新成功」。[保存截图](tfe088-saved.png)
5. 库里 `extra` 是 `{}`，没有 `grantOriginRole`；授权根行仍是原来那四行，都属于 `bootstrap-admin`，没有被软删，也没有属于 `owner-b` 的行。
6. 对照：再次打开编辑，选择「所有者乙（owner-b）」后不清空直接保存。库里 `extra` 的指针是 `owner-b`；`bootstrap-admin` 的四行被软删，`owner-b` 得到四行。这说明只要提交的内容带着指针，迁移就会发生；上一步没有发生迁移，是因为指针没有被提交。

没有在浏览器里走到的路径，由单测承担：有原指针的类型清空选择回写原指针；选的就是原指针时保留原 `roleTypeCode`。

## 本地评审

代码轨：主代理只读核对 `applyOwnerPointer` 与表单的调用、编辑态初始化时选择器的首次触发、清空后明确字段一侧为空串时的提交合并。没有发现确定性缺陷；前端没有其他地方写 `grantOriginRole`。

文档轨：核对任务卡口径与实现、类型定义页设计 §4.3 的所有者角色条目、CHANGELOG。后端语义没有变化，契约总册不动。
