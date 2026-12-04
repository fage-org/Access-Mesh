# T-FE-087 实施验证

日期：2026-11-29。代码基线：`f8a79a208` 加本卡改动。

## 自动验证

- `pnpm typecheck`、`pnpm lint:check`（ESLint、Prettier、Stylelint）、`pnpm test:run`（65 files / 750 tests）、`pnpm contracts:check`（49 registered groups）与 `pnpm build` 通过。
- 新增用例落在四个文件：`src/utils/extra-system-settings.spec.ts`（分离、合并、文本框识别）、`src/views/system/type-def/utils/system-settings.spec.ts`（五个键的值合法性、所有者指针）、`src/views/system/service-interface/utils/sync-types.spec.ts`（`syncTypes` 结构合法性、输入项回写）、`src/utils/resource-association.spec.ts`（关系性质切回普通资源）。
- 修复锁：`applyRelationMode` 改回写入空数组时，「从专属或通用切回普通资源时删除允许主类型键」用例失败。
- 变异核查：逐个改坏实现的关键分支后运行对应用例，均失败，随后还原并复跑通过。改坏的分支是合并时对其余键重新序列化、合并时保留文本框里的同名键、空对象折叠为空串、非对象文本并入系统设置、未修改的分类按输入项回写、清空的分类保留空数组、空白名单仍写出 `syncTypes`、接受未知字段、接受空白项，以及五个键各自的边界（空的主类型数组、主类型上限、来源首尾空白、来源长度上限、主类型重复、指针空白字段、小写类型编码）。
- 文本切分另做了一次性随机核对（不入库）：四万个随机 JSON 对象，其中五千余个是对象，分离后明确字段一侧恰为值合法的系统设置，其余键的值逐项等于原文，合并结果等于两段的并集。

## 真实浏览器验证

环境：本机 `pnpm dev`（端口 8890）、gateway 8080、access-service 9100，PostgreSQL/Redis/Nacos 取自独立 compose 项目的新数据卷，经平台开通的验证租户 `tfe087`。保存结果以数据库里的 `extra` 为准，回读以重新打开的表单为准。验证结束后服务、容器与数据卷已删除。

服务表单：

1. 登记 `tfe087-svc`：主体类型选候选「人员（USER）」并手输 `EMP`，角色类型手输 `TEAM_ROLE`，来源类型手输 `HR_MEMBER`，扩展属性填 `{"owner":"platform"}`。库里 `syncTypes` 的三个分类与输入一致，`owner` 保留。
2. 文本框改成含结构合法的 `syncTypes` 后点确定：提示「扩展属性里不能填写「可同步的类型」（syncTypes），请从文本框删除，改用上方的输入项设置」，弹窗不关闭，服务数不变。[截图](service-paste-blocked.png)
3. 重新打开：三个输入项显示原值，文本框只有 `{"owner": "platform"}`。
4. 角色类型手输新增 `AUDITOR`，文本框改成 `{"owner":"team-a","max_depth":2}`，保存后回读一致；库里 `subjectTypeCodes` 仍是 `["USER","EMP"]`。
5. 删除来源类型的唯一一项后保存：库里不再有 `sourceTypes`，其余分类与其他键不变。[回读截图](service-reopened.png)

类型表单：

1. 新建 `TFE087_MAIN`（业务服务，来源 `tfe087-svc`），关系性质先选专属再改回普通资源。文本框粘入 `{"max_depth":3,"managedMode":"MANAGED"}` 后点确定：提示「扩展属性里不能填写系统设置：资源维护方。请从文本框删除，改用表单中的对应字段设置」，弹窗不关闭，列表里没有这个类型。[截图](type-paste-blocked.png)
2. 文本框改成 `{"max_depth":3}` 后保存成功。库里 `associationMode` 为 `NONE`，没有 `associationParentTypeCodes`。
3. 重新打开：资源维护方、来源服务、关系性质、所有者角色与文本框的显示与保存前一致。[截图](type-reopened.png)
4. 新建 `TFE087_CHILD`（专属资源，允许主类型从候选里选「验证主类型（TFE087_MAIN）」，文本框 `{"label":"child"}`）：保存成功，库里 `associationParentTypeCodes` 为 `["TFE087_MAIN"]`；回读时允许主类型显示该候选，文本框只有 `{"label": "child"}`。
5. 编辑 `TFE087_CHILD`，关系性质从专属改回普通资源后保存成功，库里不再有 `associationParentTypeCodes`。
6. 编辑 `TFE087_MAIN`：资源维护方改为 IAM 管理员（来源服务字段随之消失），文本框改成 `{"max_depth":5}`，保存成功；回读一致，库里不再有 `syncSourceService`。
7. 把 `TFE087_CHILD` 库里的 `managedMode` 改成 `BOGUS` 后打开编辑：该值留在文本框，文本框下方提示「扩展属性中有值不合法的系统设置：资源维护方」，资源维护方显示缺省的 IAM 管理员。[截图](type-invalid-setting-shown.png) 用资源维护方字段选「业务服务」后提示消失，保存成功，库里 `managedMode` 为 `SYNC`。

没有在浏览器里走到的路径，由单测承担：三个输入项全部清空且文本框为空时发出显式清空标志（`hook.spec.ts` 的清空公式用例与 `sync-types.spec.ts`）；所有者指针出现在文本框时的拦截（规则与另外四个键共用 `findInText`，用例在「只认结构合法的值」）；新建态切换类型分组时系统设置的并回与重新分离（用例锁分离与合并，表单里的接线没有单独验证）；没有修改的分类带首尾空白时原样回写（`sync-types.spec.ts`）。

## 本地评审

代码轨：主代理只读核对两个表单的初始化、明确字段读写、提交合并、提交前拦截、新建态切换分组，以及纯函数的分离、合并、识别。发现并修正两处：`TypeForm.vue` 里一条不再可达的「关系声明无法识别」分支；`TypeDefFormData.extra` 的过时注释。其余未发现确定性缺陷。

文档轨：核对任务卡口径与实现、契约总册 §13.1 与 §19.9、三份前端设计、CHANGELOG，以及其他文档里对这些键的描述。没有残留的旧口径；其他文档对这些键的描述都在接口与数据层面，不受本卡影响。
