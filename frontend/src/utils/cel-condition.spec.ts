/**
 * CEL 条件表达式纯辅助测试（T-ACCESS-175）。
 * 实时校验 composable（useExpressionCheck）见 cel-condition-check.spec.ts。
 */
import { describe, expect, it } from "vitest";
import {
  collapseCelWhitespace,
  summarizeCelExpression,
  shortConditionHash
} from "./cel-condition";

describe("summarizeCelExpression（表达式短摘要）", () => {
  it("空值/空白 → 空表达式占位", () => {
    expect(summarizeCelExpression(null)).toBe("空表达式");
    expect(summarizeCelExpression("   ")).toBe("空表达式");
  });

  it("换行折叠为空格", () => {
    expect(summarizeCelExpression("a\n  b")).toBe("a b");
  });

  it("超长截断加省略号", () => {
    expect(summarizeCelExpression("x".repeat(41))).toBe(`${"x".repeat(40)}…`);
    expect(summarizeCelExpression("x".repeat(40))).toBe("x".repeat(40));
  });
});

describe("collapseCelWhitespace（分组键用展示底稿：折叠空白但不截断）", () => {
  it("超过摘要上限的表达式保留完整文本", () => {
    expect(collapseCelWhitespace(`a\n  ${"b".repeat(60)}`)).toBe(
      `a ${"b".repeat(60)}`
    );
    // 仅尾部不同的两条表达式底稿不同（截断摘要会相同）
    const head = "a".repeat(45);
    expect(collapseCelWhitespace(`${head}x`)).not.toBe(
      collapseCelWhitespace(`${head}y`)
    );
    expect(collapseCelWhitespace("   ")).toBe("");
  });
});

describe("shortConditionHash（内联条件哈希短摘要）", () => {
  it("取 8 位前缀；空值回退占位符", () => {
    expect(shortConditionHash("abcdef123456")).toBe("abcdef12");
    expect(shortConditionHash(null)).toBe("?");
  });
});
