/**
 * CEL 条件表达式共享常量与展示辅助（T-ACCESS-175 最小对齐）。
 *
 * 条件模型已由 JSON 规则（{logic, items[]}，ConditionEvalUtils）切换为 Google CEL 表达式：
 * 编辑入口收敛为普通 textarea + check-expression 实时校验；可视化表单编辑器
 * （ReConditionEditor / condition-rules）由 T-ACCESS-176 改造为 CEL 生成器后移除，本页不再引用。
 *
 * 本模块保持零依赖（纯常量/纯函数），供纯函数工具与单测无副作用引用；
 * 实时校验 composable 见 `@/utils/cel-condition-check`（依赖 vue 与条件 API）。
 */

/** CEL 表达式最大长度（与服务端写入口径一致） */
export const CEL_EXPRESSION_MAX_LENGTH = 4096;

/** 可用变量与自定义函数静态提示（textarea 旁固定文案；变量提示弹层为 T-ACCESS-176 范围） */
export const CEL_VARIABLE_HINT = [
  "可用变量：request.ip · request.date（YYYY-MM-DD）· request.time（HH:mm）·",
  "request.hour（0-23）· request.dayOfWeek（1-7，周一=1）· subject.userId ·",
  "subject.typeCode · subject.externalId · subject.attrs（map）·",
  "resource.typeCode · resource.code · resource.attrs（map）；",
  "自定义函数：cidrMatch(ip, cidrList)。",
  "属性存在性：has(subject.attrs.键) · has(resource.attrs.键)。",
  "结果须为 bool，最长 4096 字符。",
  "示例：cidrMatch(request.ip, ['10.0.0.0/8'])｜request.hour >= 9 && request.hour < 18｜",
  "request.dayOfWeek <= 5｜subject.typeCode == 'VIP'｜resource.code != 'blocked'｜",
  "!has(resource.attrs.department) || resource.attrs.department != 'finance'"
].join("\n");

/** 表达式展示底稿：换行与连续空白折叠为单空格并去首尾空白，不截断。
 *  变更分组键必须用它（截断摘要会把仅尾部不同的两条内联条件并成一组）。 */
export function collapseCelWhitespace(
  expression: string | null | undefined
): string {
  return (expression ?? "").replace(/\s+/g, " ").trim();
}

/** 内联/列表展示用表达式短摘要：空白折叠后超长截断加省略号 */
export function summarizeCelExpression(
  expression: string | null | undefined,
  max = 40
): string {
  const text = collapseCelWhitespace(expression);
  if (!text) return "空表达式";
  return text.length > max ? `${text.slice(0, max)}…` : text;
}

/** 内联条件哈希短摘要（展示用：8 位 hex 前缀；空值回退占位符） */
export function shortConditionHash(hash: string | null | undefined): string {
  return hash ? hash.slice(0, 8) : "?";
}
