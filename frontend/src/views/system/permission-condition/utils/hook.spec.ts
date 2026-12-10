import { beforeEach, expect, it, vi } from "vitest";
import { usePermissionCondition } from "./hook";
import {
  createCondition,
  updateCondition,
  getConditionList
} from "@/api/permission-condition";
import { createEmptyConditionForm } from "./types";

vi.mock("@/utils/message", () => ({ message: vi.fn() }));
vi.mock("@/utils/auth", () => ({ hasPerms: () => true }));
vi.mock("@/api/permission-condition", () => ({
  getConditionList: vi.fn(),
  createCondition: vi.fn(),
  updateCondition: vi.fn(),
  removeConditions: vi.fn()
}));

beforeEach(() => {
  vi.clearAllMocks();
  vi.mocked(getConditionList).mockResolvedValue({ items: [] });
});

it("编辑清空原有描述，空值与 Clear 不同时发送", async () => {
  const { submitCondition } = usePermissionCondition();
  const form = {
    ...createEmptyConditionForm(),
    code: "condition",
    name: "condition"
  };
  expect(await submitCondition(form, "edit", "condition", "before")).toBe(true);
  expect(updateCondition).toHaveBeenCalledWith(
    expect.objectContaining({
      code: "condition",
      description: null,
      descriptionClear: true
    })
  );
});

it("新建空描述发送 null 而非空串（拍板 A：create 面空白拒绝，后端 400 兜底）", async () => {
  const { submitCondition } = usePermissionCondition();
  const form = {
    ...createEmptyConditionForm(),
    code: "cond-new",
    name: "条件A"
  };
  expect(await submitCondition(form, "create")).toBe(true);
  expect(createCondition).toHaveBeenCalledWith(
    expect.objectContaining({
      code: "cond-new",
      description: null
    })
  );
});

it("T-ACCESS-175：提交携带 CEL expression，不再发送 conditionRules/gatewayEvaluable", async () => {
  const { submitCondition } = usePermissionCondition();
  const expression = "request.hour >= 9 && request.hour < 18";
  const form = {
    ...createEmptyConditionForm(),
    code: "work-hours",
    name: "工作时间",
    expression
  };
  expect(await submitCondition(form, "create")).toBe(true);
  const created = vi.mocked(createCondition).mock.calls[0][0];
  expect(created.expression).toBe(expression);
  expect(created).not.toHaveProperty("conditionRules");
  expect(created).not.toHaveProperty("gatewayEvaluable");

  expect(await submitCondition(form, "edit", "work-hours")).toBe(true);
  const updated = vi.mocked(updateCondition).mock.calls[0][0];
  expect(updated.expression).toBe(expression);
  expect(updated).not.toHaveProperty("conditionRules");
  expect(updated).not.toHaveProperty("gatewayEvaluable");
});
