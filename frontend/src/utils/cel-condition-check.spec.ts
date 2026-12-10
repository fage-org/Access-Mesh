/**
 * CEL 表达式实时校验 composable 测试（T-ACCESS-175，check-expression 防抖通道）。
 * 覆盖：防抖后校验、失败文案取服务端 reason、空串不发请求、ensureChecked
 * 提交兜底（同串放行/防抖未落地补校验）、verdict 确认前裁决只认当前表达式、
 * 端点异常不置错误文案、reset 乱序守卫、可下发属性随校验结论给出。
 */
import { describe, expect, it, vi, beforeEach } from "vitest";

const checkConditionExpression = vi.fn();

vi.mock("@/api/permission-condition", () => ({
  checkConditionExpression: (...args: unknown[]) =>
    checkConditionExpression(...args)
}));

import { useExpressionCheck } from "./cel-condition-check";

beforeEach(() => {
  vi.clearAllMocks();
});

describe("useExpressionCheck（check-expression 防抖校验通道）", () => {
  function flushTimer() {
    return new Promise<void>(resolve => setTimeout(resolve, 0));
  }

  it("scheduleCheck 防抖后校验通过：valid=true、error 清空", async () => {
    checkConditionExpression.mockResolvedValue({
      valid: true,
      gatewayEvaluable: true,
      normalizedExpression: "request.hour >= 9",
      reason: null
    });
    const check = useExpressionCheck();
    check.scheduleCheck("request.hour >= 9", 0);
    await flushTimer();
    await flushTimer();
    expect(check.valid.value).toBe(true);
    expect(check.error.value).toBeNull();
    expect(checkConditionExpression).toHaveBeenCalledWith({
      expression: "request.hour >= 9"
    });
  });

  it("valid=false 时错误文案取服务端 reason", async () => {
    checkConditionExpression.mockResolvedValue({
      valid: false,
      gatewayEvaluable: null,
      normalizedExpression: null,
      reason: "unknown field: request.foo"
    });
    const check = useExpressionCheck();
    check.scheduleCheck("request.foo", 0);
    await flushTimer();
    await flushTimer();
    expect(check.valid.value).toBe(false);
    expect(check.error.value).toBe("unknown field: request.foo");
  });

  it("可下发属性取服务端结论：通过时透出，不通过/端点异常/空串/复位后为 null", async () => {
    checkConditionExpression.mockResolvedValue({
      valid: true,
      gatewayEvaluable: false,
      normalizedExpression: "subject.attrs.level == 'vip'",
      reason: null
    });
    const check = useExpressionCheck();
    expect(check.gatewayEvaluable.value).toBeNull();
    check.scheduleCheck("subject.attrs.level == 'vip'", 0);
    await flushTimer();
    await flushTimer();
    expect(check.gatewayEvaluable.value).toBe(false);

    // 换成不通过的表达式：上一条的可下发属性不能留着
    checkConditionExpression.mockResolvedValue({
      valid: false,
      gatewayEvaluable: null,
      normalizedExpression: null,
      reason: "表达式无效"
    });
    check.scheduleCheck("subject.attrs", 0);
    await flushTimer();
    await flushTimer();
    expect(check.gatewayEvaluable.value).toBeNull();

    check.reset();
    expect(check.gatewayEvaluable.value).toBeNull();

    checkConditionExpression.mockRejectedValue(new Error("network"));
    check.scheduleCheck("request.hour >= 9", 0);
    await flushTimer();
    await flushTimer();
    expect(check.unavailable.value).toBe(true);
    expect(check.gatewayEvaluable.value).toBeNull();
  });

  it("空串不发起远端请求并清态", async () => {
    const check = useExpressionCheck();
    check.scheduleCheck("   ", 0);
    await flushTimer();
    expect(checkConditionExpression).not.toHaveBeenCalled();
    expect(check.valid.value).toBe(false);
    expect(check.error.value).toBeNull();
  });

  it("ensureChecked：同串已通过直接放行不发请求", async () => {
    checkConditionExpression.mockResolvedValue({
      valid: true,
      gatewayEvaluable: true,
      normalizedExpression: "true",
      reason: null
    });
    const check = useExpressionCheck();
    check.scheduleCheck("true", 0);
    await flushTimer();
    await flushTimer();
    expect(checkConditionExpression).toHaveBeenCalledTimes(1);
    await expect(check.ensureChecked("true")).resolves.toBe(true);
    expect(checkConditionExpression).toHaveBeenCalledTimes(1);
  });

  it("ensureChecked：防抖未落地时同步补校验并返回结果", async () => {
    checkConditionExpression.mockResolvedValue({
      valid: false,
      gatewayEvaluable: null,
      normalizedExpression: null,
      reason: "结果类型非 bool"
    });
    const check = useExpressionCheck();
    check.scheduleCheck("request.ip", 10_000); // 防抖远未落地
    await expect(check.ensureChecked("request.ip")).resolves.toBe(false);
    expect(check.error.value).toBe("结果类型非 bool");
  });

  it("端点异常：不置错误文案并标记 unavailable（调用方不阻断提交，后端 20031 兜底）", async () => {
    checkConditionExpression.mockRejectedValue(new Error("网络异常"));
    const check = useExpressionCheck();
    await expect(check.ensureChecked("request.ip")).resolves.toBe(false);
    expect(check.error.value).toBeNull();
    expect(check.unavailable.value).toBe(true);
    // 之后一次成功校验复位 unavailable，结论以服务端为准
    checkConditionExpression.mockResolvedValueOnce({
      valid: true,
      gatewayEvaluable: true,
      normalizedExpression: "request.ip != ''",
      reason: null
    });
    await expect(check.ensureChecked("request.ip")).resolves.toBe(true);
    expect(check.unavailable.value).toBe(false);
    // reset 同样复位（换一个表达式：同串已通过会免校验，不再发请求）
    checkConditionExpression.mockRejectedValueOnce(new Error("403"));
    await expect(check.ensureChecked("request.hour >= 9")).resolves.toBe(false);
    expect(check.unavailable.value).toBe(true);
    check.reset();
    expect(check.unavailable.value).toBe(false);
  });

  it("reset 复位后旧响应不写回（乱序守卫），新校验通道可用", async () => {
    let resolveSlow!: (v: unknown) => void;
    checkConditionExpression.mockImplementationOnce(
      () => new Promise(resolve => (resolveSlow = resolve))
    );
    const check = useExpressionCheck();
    const pending = check.ensureChecked("request.hour >= 9");
    check.reset();
    resolveSlow({
      valid: true,
      gatewayEvaluable: true,
      normalizedExpression: "x",
      reason: null
    });
    await pending;
    expect(check.valid.value).toBe(false);
    // reset 后重新校验可正常通过（迟到响应未污染通道）
    checkConditionExpression.mockResolvedValueOnce({
      valid: true,
      gatewayEvaluable: true,
      normalizedExpression: "request.hour >= 9",
      reason: null
    });
    await expect(check.ensureChecked("request.hour >= 9")).resolves.toBe(true);
    expect(check.valid.value).toBe(true);
  });

  it("verdict：上一条表达式的失败原因在场时，按当前表达式的校验结论裁决（claude 外评 P3-1）", async () => {
    checkConditionExpression.mockResolvedValueOnce({
      valid: false,
      gatewayEvaluable: null,
      normalizedExpression: null,
      reason: "结果类型非 bool"
    });
    const check = useExpressionCheck();
    check.scheduleCheck("request.ip", 0); // 非法表达式：校验后 error 置位
    await flushTimer();
    await flushTimer();
    expect(check.error.value).toBe("结果类型非 bool");
    // 改成合法表达式后立刻确认：防抖未落地，error 仍是上一条表达式的结论
    check.scheduleCheck("request.hour >= 9", 10_000);
    expect(check.error.value).toBe("结果类型非 bool");
    checkConditionExpression.mockResolvedValueOnce({
      valid: true,
      gatewayEvaluable: true,
      normalizedExpression: "request.hour >= 9",
      reason: null
    });
    await expect(
      check.verdict("request.hour >= 9", "内联条件表达式无效")
    ).resolves.toBeNull();
    expect(checkConditionExpression).toHaveBeenLastCalledWith({
      expression: "request.hour >= 9"
    });
  });

  it("verdict：当前表达式非法返回失败原因；端点不可用不阻断", async () => {
    checkConditionExpression.mockResolvedValueOnce({
      valid: false,
      gatewayEvaluable: null,
      normalizedExpression: null,
      reason: "undeclared reference to 'request.foo'"
    });
    const check = useExpressionCheck();
    await expect(
      check.verdict("request.foo == 1", "内联条件表达式无效")
    ).resolves.toBe("undeclared reference to 'request.foo'");
    checkConditionExpression.mockRejectedValueOnce(new Error("网络异常"));
    await expect(
      check.verdict("request.hour >= 9", "内联条件表达式无效")
    ).resolves.toBeNull();
    expect(check.unavailable.value).toBe(true);
  });
});
