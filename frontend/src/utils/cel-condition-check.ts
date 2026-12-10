/**
 * CEL 表达式实时校验 composable（check-expression 防抖通道，T-ACCESS-175）。
 * 消费方：`ReCelConditionEditor` 高级模式的两个宿主——权限条件页表单、授权弹窗内联条件编辑器；
 * composable 由宿主持有，校验状态经 props 传给编辑器。
 * 常量与纯展示辅助见 `@/utils/cel-condition`（零依赖，本文件承载 vue/API 依赖）。
 */
import { ref } from "vue";
import { checkConditionExpression } from "@/api/permission-condition";

/**
 * CEL 表达式实时校验状态。
 * 输入经 scheduleCheck 防抖校验；提交前经 verdict 裁决（内部 ensureChecked 兜底：防抖未落地时同步补一次，
 * 结论只认当前表达式）；reset 复位（弹窗重开/切换焦点时调用，防串态）。
 * 校验端点异常不置错误文案且置 unavailable：调用方不得据此阻断提交，
 * 合法性由后端保存校验（20031）兜底。
 */
export function useExpressionCheck() {
  /** 最近一次校验是否通过（空串/未校验为 false） */
  const valid = ref(false);
  /** 失败原因（valid=true 时为 null） */
  const error = ref<string | null>(null);
  const checking = ref(false);
  /** 最近一次校验因端点异常（网络错误/无查询门禁）未得出结论：调用方不应据此阻断提交，
   *  交后端保存校验（20031）兜底；任一次成功校验后复位 */
  const unavailable = ref(false);
  /** 最近一次校验得出的可下发属性（服务端派生）：true = 只引用 request.*，可下发 Gateway 本地
   *  评估；false = 引用主体或资源变量，需回源实时判定；null = 尚未得出结论或端点不可用 */
  const gatewayEvaluable = ref<boolean | null>(null);
  let seq = 0;
  let timer: ReturnType<typeof setTimeout> | null = null;
  /** 已通过校验的表达式串（同串免重校验；确保 checkedExpression 与 valid 同代） */
  let checkedExpression: string | null = null;

  async function runCheck(expression: string): Promise<void> {
    const current = ++seq;
    checking.value = true;
    try {
      const resp = await checkConditionExpression({ expression });
      if (current !== seq) return;
      checkedExpression = expression;
      unavailable.value = false;
      valid.value = resp.valid;
      gatewayEvaluable.value = resp.valid ? resp.gatewayEvaluable : null;
      error.value = resp.valid ? null : (resp.reason ?? "条件表达式无效");
    } catch {
      if (current !== seq) return;
      checkedExpression = null;
      valid.value = false;
      gatewayEvaluable.value = null;
      error.value = null;
      unavailable.value = true;
    } finally {
      if (current === seq) checking.value = false;
    }
  }

  /** 输入防抖校验入口；空串只清态（必填提示由表单规则/草稿校验承担，不发远端请求） */
  function scheduleCheck(expression: string, delay = 400): void {
    if (timer != null) {
      clearTimeout(timer);
      timer = null;
    }
    if (!expression.trim()) {
      ++seq; // 作废在途校验，防迟到响应写回新输入的态
      checking.value = false;
      valid.value = false;
      gatewayEvaluable.value = null;
      error.value = null;
      checkedExpression = null;
      unavailable.value = false;
      return;
    }
    timer = setTimeout(() => {
      timer = null;
      void runCheck(expression);
    }, delay);
  }

  /** 提交前兜底：同串已通过直接放行；否则取消未落地防抖并同步补一次校验 */
  async function ensureChecked(expression: string): Promise<boolean> {
    if (!expression.trim()) return false;
    if (valid.value && checkedExpression === expression) return true;
    if (timer != null) {
      clearTimeout(timer);
      timer = null;
    }
    await runCheck(expression);
    return valid.value && checkedExpression === expression;
  }

  /**
   * 确认前裁决：以当前表达式的校验结论为准——防抖窗口内 valid/error 可能还是上一条表达式的结论，
   * 调用方不得直接据此拦截或放行。端点不可用时不阻断（返回 null，交后端保存校验兜底）。
   */
  async function verdict(
    expression: string,
    invalidMessage: string
  ): Promise<string | null> {
    if (await ensureChecked(expression)) return null;
    return unavailable.value ? null : (error.value ?? invalidMessage);
  }

  /** 复位（弹窗重开/焦点切换/移除内联时调用） */
  function reset(): void {
    if (timer != null) {
      clearTimeout(timer);
      timer = null;
    }
    ++seq;
    checking.value = false;
    valid.value = false;
    gatewayEvaluable.value = null;
    error.value = null;
    checkedExpression = null;
    unavailable.value = false;
  }

  return {
    valid,
    error,
    checking,
    unavailable,
    gatewayEvaluable,
    scheduleCheck,
    ensureChecked,
    verdict,
    reset
  };
}
