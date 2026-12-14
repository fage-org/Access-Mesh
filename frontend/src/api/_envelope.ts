/**
 * 统一响应信封（对齐 common.model.R）。
 * <p>
 * AccessMesh 后端所有 HTTP 响应统一为 `{ code, message, data, requestId?, traceId? }` 结构，
 * code=200 视为成功；非 200 抛错由调用方 try/catch 处理。
 *
 * 使用：
 * ```ts
 * import { type R, unwrap } from "@/api/_envelope";
 *
 * const res = await http.request<R<UserItem>>(...);
 * return unwrap(res);
 * ```
 *
 * 当前调用方：`api/user-manage.ts`、`api/auth.ts`（信封类型/unwrap）及各列表 hook 的
 * 错误文案消费（toErrorMessage，T-FE-051 起）。
 * 新增 API 文件请优先复用本文件，避免每个 API 文件重复定义信封类型。
 */

/** 后端统一响应包装：code=200 为成功 */
export type R<T> = {
  code: number;
  message: string;
  data: T;
  requestId?: string;
  traceId?: string;
};

/**
 * 错误分类（T-FE-034 Q1：明确拒绝白名单，禁止靠 message 判断）。
 * - business：后端业务码 / 明确拒绝响应（400/401/403/409/422），服务端未提交，可安全重试
 * - timeout：ECONNABORTED / ETIMEDOUT / 408，服务端可能已提交
 * - network：ERR_NETWORK / 离线 / 无 response / 中途取消，服务端可能已提交
 * - unknown：无法识别来源，保守归结果未知
 */
export type ErrorKind = "business" | "timeout" | "network" | "unknown";

/**
 * 类型化错误（带 appCode / httpStatus / kind）。
 * 业务错经 unwrap 抛出（kind=business, appCode=R.code）；
 * http 层错误（axios）由 classifySaveError 按 code/status 分类，不靠 message。
 */
export class RequestError extends Error {
  readonly appCode: number | null;
  readonly httpStatus: number | null;
  readonly kind: ErrorKind;
  constructor(
    message: string,
    opts: {
      appCode?: number | null;
      httpStatus?: number | null;
      kind: ErrorKind;
    }
  ) {
    super(message);
    this.name = "RequestError";
    this.appCode = opts.appCode ?? null;
    this.httpStatus = opts.httpStatus ?? null;
    this.kind = opts.kind;
  }
}

/** 按 code 解包，非 200 抛 RequestError（kind=business, appCode=code），交由调用方 try/catch 处理 */
export function unwrap<T>(res: R<T>): T {
  if (res.code !== 200) {
    throw new RequestError(res.message || "请求失败", {
      appCode: res.code,
      kind: "business"
    });
  }
  return res.data;
}

/**
 * 统一错误文案来源（T-FE-051）：
 * - 非 2xx（axios AxiosError 形态）：优先消费后端 body message（Gateway/服务端错误处理器
 *   均返回 R 信封），无 body 文案回落 fallback——axios 默认 message
 *   「Request failed with status code xxx」对用户无信息量，不透出；
 * - 业务错（RequestError）/普通 Error（网络断「Network Error」等）：透出 message；
 * - 非 Error 值（确认弹窗 cancel 字符串等）：fallback。
 */
export function toErrorMessage(error: unknown, fallback: string): string {
  const axiosLike = error as {
    response?: { data?: { message?: unknown } } | null;
  } | null;
  // null 也是 object——显式排除，防 response:null 形态取 .data 抛 TypeError（双轨评审 P3）
  if (
    axiosLike &&
    typeof axiosLike.response === "object" &&
    axiosLike.response !== null
  ) {
    const body = axiosLike.response.data?.message;
    return typeof body === "string" && body.trim() ? body : fallback;
  }
  if (error instanceof Error && error.message) return error.message;
  return fallback;
}

/** 认证入口触发防爆破限流的业务码：后端以 HTTP 429 + 本码 + `Retry-After` 返回（T-ACCESS-182）。 */
export const AUTH_RATE_LIMITED_CODE = 10912;

/** 认证入口读到 HTTP 503 且后端 body 无文案时的兜底提示（限流依赖不可用时后端 fail-closed 返回 503）。 */
export const AUTH_ENTRY_UNAVAILABLE_MESSAGE = "认证服务暂不可用，请稍后重试";

/** 认证入口类型：登录（租户/平台）与图形验证码，决定限流提示的主语。 */
export type AuthEntryKind = "login" | "captcha";

/**
 * 认证入口请求是否被限流拒绝（HTTP 429 超限，或限流器不可用的 HTTP 503 + 信封码 503）（T-ACCESS-182）。
 * 这类拒绝发生在任何业务处理之前，后端没有消费验证码——登录页据此保留当前验证码、不重拉
 * （重拉只会白耗验证码配额；验证码入口同样被拒时还会叠弹第二条报错）。
 * 其余 503（如租户门禁暂不可用）发生在验证码已被消费之后，网络错误无法确定请求是否到达后端：
 * 都按「已消费」处理，照常刷新。
 */
export function isRateLimitRejection(error: unknown): boolean {
  const response = (
    error as {
      response?: { status?: number; data?: { code?: unknown } | null } | null;
    } | null
  )?.response;
  return (
    response?.status === 429 ||
    (response?.status === 503 && response?.data?.code === 503)
  );
}

/**
 * 读 `Retry-After` 响应头（秒）。只接受正整数：HTTP-date 形态与非法值一律视为读不到。
 * 跨域访问且网关未暴露该头时浏览器读不到，返回 null，调用方退回不带秒数的提示。
 */
function retryAfterSeconds(headers: unknown): number | null {
  if (!headers || typeof headers !== "object") return null;
  const record = headers as Record<string, unknown>;
  const raw = record["retry-after"] ?? record["Retry-After"];
  if (typeof raw !== "string" && typeof raw !== "number") return null;
  if (!/^\d+$/.test(String(raw).trim())) return null;
  const seconds = Number(raw);
  return seconds > 0 ? seconds : null;
}

/**
 * 认证入口（登录/验证码）的失败文案（T-ACCESS-182）：
 * - 限流（HTTP 429 或业务码 10912）：按入口给出限流提示与重试引导，能读到 `Retry-After`
 *   时带上等待秒数；
 * - HTTP 503：认证服务或限流依赖不可用，优先后端 body 文案；
 * - 其余沿 `toErrorMessage`：业务失败（HTTP 200 + code≠200，经 unwrap 抛 RequestError）
 *   原样透出后端文案——锁定期内无论密码对错都是 10004「临时锁定」提示（后端先判锁再验密），
 *   停用提示 10003 仍只在密码正确后出现。
 * 不透出 axios 默认的「Request failed with status code xxx」。
 */
export function authEntryErrorMessage(
  error: unknown,
  kind: AuthEntryKind,
  fallback: string
): string {
  const response = (
    error as {
      response?: {
        status?: number;
        headers?: unknown;
        data?: { code?: unknown } | null;
      } | null;
    } | null
  )?.response;
  const limited =
    response?.status === 429 ||
    // 业务失败经 unwrap 抛出、没有 response：HTTP 200 + 10912 的形态在这里识别
    (error instanceof RequestError && error.appCode === AUTH_RATE_LIMITED_CODE);
  if (limited) {
    const subject = kind === "login" ? "登录尝试" : "验证码获取";
    const seconds = retryAfterSeconds(response?.headers);
    return seconds === null
      ? `${subject}过于频繁，请稍后重试`
      : `${subject}过于频繁，请在 ${seconds} 秒后重试`;
  }
  if (response?.status === 503) {
    return toErrorMessage(error, AUTH_ENTRY_UNAVAILABLE_MESSAGE);
  }
  return toErrorMessage(error, fallback);
}
