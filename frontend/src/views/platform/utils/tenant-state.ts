/**
 * 租户双状态展示映射（登记状态=status 数据库事实，访问状态=accessState 运行时门禁）。
 * 列表列与详情弹窗共用，保证同一状态只有一处文案/配色口径（T-FE-086）。
 */

export type TagView = { type: "success" | "info" | "warning"; label: string };

/** 登记状态：数据库已提交的启停事实 */
export function registrationTag(status: number): TagView {
  return status === 1
    ? { type: "success", label: "启用" }
    : { type: "info", label: "停用" };
}

/** 访问状态：ENABLED/DISABLED 之外的值（含 UNAVAILABLE）统一按门禁未就绪表达 */
export function accessTag(accessState: string): TagView {
  if (accessState === "ENABLED") return { type: "success", label: "可访问" };
  if (accessState === "DISABLED") return { type: "warning", label: "已阻断" };
  return { type: "warning", label: "门禁未就绪" };
}
