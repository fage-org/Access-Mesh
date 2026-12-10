/**
 * 权限条件 API
 * 经 @/utils/http 使用 POST + JSON 调用 /api/access/**；Gateway 外部路径与服务路径一致。
 * 响应统一为后端 R<T> 信封（code=200 为成功），本层按 code 解包并抛错，对组件暴露裸数据。
 *
 * 契约依据：docs/design/access-service-api-contract.md §15.1（T-PERM-029 收口：detail/update/remove
 * 均以业务键 code 定位，uk tenant+code；ConditionResp 含 updatedAt；detail 查不到抛 20006）。
 * T-ACCESS-175：条件模型由 JSON 规则（{logic, items[]}）切换为 Google CEL 表达式（expression），
 * gatewayEvaluable 改为服务端 AST 静态分析派生（仅引用 request 命名空间 → true；引用
 * subject/resource 命名空间 → false），客户端写入不再携带；列表只含公共条件模板
 * （INLINE 内联条件不再出现在 list 响应，includeInline 请求字段删除）。
 * 后端实现：access-service ConditionController + ConditionAppServiceImpl。
 */
import { http } from "@/utils/http";
import { type R, unwrap } from "./_envelope";
import type { ItemsResp } from "./role-manage";

/** 权限条件响应（对齐后端 ConditionResp） */
export type ConditionResp = {
  /** 内部主键（授权链路 conditionId 引用；管理端点定位一律用 code） */
  id: number;
  tenantId: number;
  /** 条件编码（业务键，uk tenant+code，创建后不可改） */
  code: string;
  /** 条件名称 */
  name: string;
  /** 条件表达式（Google CEL；结果须为 bool，最长 4096，T-ACCESS-175） */
  expression: string;
  /** 是否启用 */
  enabled: boolean;
  /** 是否可下发 Gateway 评估（T-ACCESS-175 起由服务端派生：表达式仅引用 request.* 为 true，
   *  引用 subject/resource 命名空间为 false；只读，随 list/detail/create/update 响应返回） */
  gatewayEvaluable: boolean;
  /** 条件描述 */
  description: string | null;
  /** 创建时间 */
  createdAt: string;
  /** 更新时间（T-PERM-029 补齐） */
  updatedAt: string;
};

/** 条件创建请求（对齐 ConditionCreateReq；T-ACCESS-175：expression 必填，
 *  客户端 gatewayEvaluable 已删除——由服务端对表达式 AST 静态分析派生） */
export type ConditionCreateReq = {
  code: string;
  name: string;
  /** CEL 条件表达式（结果须为 bool） */
  expression: string;
  enabled?: boolean;
  description?: string;
};

/** 条件更新请求（对齐 ConditionUpdateReq；code 为定位键，业务键本身不可改。
 *  T-ACCESS-175：expression 缺省=不变更） */
export type ConditionUpdateReq = {
  code: string;
  name?: string;
  expression?: string;
  enabled?: boolean;
  description?: string | null;
  descriptionClear?: boolean;
};

/** 表达式实时校验请求（对齐 ConditionCheckReq，T-ACCESS-175 新增端点 check-expression） */
export type ConditionCheckReq = {
  /** 待校验的 CEL 条件表达式 */
  expression: string;
};

/** 表达式实时校验响应（对齐 ConditionCheckResp）。
 *  valid=false ⇒ gatewayEvaluable/normalizedExpression 为 null，reason 说明原因；
 *  valid=true ⇒ reason 为 null。 */
export type ConditionCheckResp = {
  valid: boolean;
  /** 服务端派生的 Gateway 可下发标记（valid=false 时为 null） */
  gatewayEvaluable: boolean | null;
  /** 规范化后的表达式（valid=false 时为 null） */
  normalizedExpression: string | null;
  /** 失败原因（valid=true 时为 null） */
  reason: string | null;
};

/** 查询条件列表（POST /api/access/permission-condition/list）。
 *  后端返回 ItemsResp<ConditionResp> 全量不分页（T-PERM-029 设计定案：条件模板数量有界，
 *  与 domain-config/service-config 同款；keyword/enabled 过滤由前端本地完成）。
 *  T-ACCESS-175：请求体为空对象——列表只含公共条件模板（旧 includeInline 双轨制退役，
 *  内联条件随授权行保存，经 RolePermissionItemResp.inlineCondition 回显）。 */
export const getConditionList = async (): Promise<ItemsResp<ConditionResp>> => {
  const res = await http.request<R<ItemsResp<ConditionResp>>>(
    "post",
    "/api/access/permission-condition/list",
    { data: {} }
  );
  return unwrap(res);
};

/** 表达式实时校验（POST /api/access/permission-condition/check-expression，T-ACCESS-175）。
 *  CEL 语法/结果类型/长度等服务端权威校验；网关准入为已登录租户会话
 *  （Gateway authenticated-only-paths），无操作门禁。 */
export const checkConditionExpression = async (
  data: ConditionCheckReq
): Promise<ConditionCheckResp> => {
  const res = await http.request<R<ConditionCheckResp>>(
    "post",
    "/api/access/permission-condition/check-expression",
    { data }
  );
  return unwrap(res);
};

/** 查询条件详情（POST /api/access/permission-condition/detail，ConditionDetailReq{conditionCode}）。
 *  读取无门禁（2026-08-08 产品确认：条件表达式全租户开放）；查不到抛 20006 CONDITION_NOT_FOUND。
 *  ⚠️ 该端点未注册 bootstrap Gateway 清单（本页不消费，T-FE-020 口径）——
 *  后续页面接入前须先在 BootstrapGraphDefinition.apiRoutes() 补注册，否则 fail-closed 403。 */
export const getConditionDetail = async (
  conditionCode: string
): Promise<ConditionResp> => {
  const res = await http.request<R<ConditionResp>>(
    "post",
    "/api/access/permission-condition/detail",
    { data: { conditionCode } }
  );
  return unwrap(res);
};

/** 创建条件（POST /api/access/permission-condition/create）。
 *  表达式非法时后端 20031 CONDITION_RULES_INVALID 拒绝（页面保存前经 check-expression 预校验）。 */
export const createCondition = async (
  data: ConditionCreateReq
): Promise<ConditionResp> => {
  const res = await http.request<R<ConditionResp>>(
    "post",
    "/api/access/permission-condition/create",
    { data }
  );
  return unwrap(res);
};

/** 更新条件（POST /api/access/permission-condition/update）。
 *  以业务键 code 定位（创建后不可改）；expression 缺省=不变更。 */
export const updateCondition = async (
  data: ConditionUpdateReq
): Promise<ConditionResp> => {
  const res = await http.request<R<ConditionResp>>(
    "post",
    "/api/access/permission-condition/update",
    { data }
  );
  return unwrap(res);
};

/** 按业务键删除条件，支持批量（POST /api/access/permission-condition/remove，ConditionRemoveReq{codes}）。
 *  请求中不存在的 code 静默跳过（幂等语义）。 */
export const removeConditions = async (codes: string[]): Promise<void> => {
  unwrap(
    await http.request<R<void>>(
      "post",
      "/api/access/permission-condition/remove",
      { data: { codes } }
    )
  );
};

export { type ItemsResp };
