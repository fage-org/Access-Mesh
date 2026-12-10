/**
 * 权限条件页表单类型。
 *
 * 字段对齐后端 DTO（api-contract.md §15.1，T-ACCESS-175 CEL 化）：
 * - ConditionCreateReq / ConditionUpdateReq：expression 为 Google CEL 表达式
 *   （结果须为 bool，最长 4096；服务端 check-expression / 20031 权威校验）；
 * - gatewayEvaluable 由服务端 AST 静态分析派生（仅引用 request.* → true），表单不再提供客户端开关；
 * - 编辑入口是 ReCelConditionEditor 双模式编辑器（T-ACCESS-176）：基础模式表单生成的表达式
 *   同样写回 expression 字段，表单数据只有 expression 一个来源。
 */

/** 条件新增/编辑表单数据 */
export type ConditionFormData = {
  code: string;
  name: string;
  enabled: boolean;
  description: string;
  /** CEL 条件表达式（提交前经 check-expression 实时校验；长度上限 CEL_EXPRESSION_MAX_LENGTH） */
  expression: string;
};

/** 条件表单空值工厂（新建用） */
export function createEmptyConditionForm(): ConditionFormData {
  return {
    code: "",
    name: "",
    enabled: true,
    description: "",
    expression: ""
  };
}
