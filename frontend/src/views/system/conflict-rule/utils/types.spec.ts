/**
 * PERM_MUTEX 资源类型 × 操作候选过滤纯函数测试（T-ACCESS-175）。
 * 后端口径：resourceTypeValue 已选时，两操作必须同属该类型——跨类型操作对
 * create/update 被 20027 VALIDATION_FAILED 拒绝；前端候选过滤 + 失效清空。
 */
import { describe, expect, it, vi } from "vitest";

// types.ts 经 CONFLICT_TYPE 引 @/api/conflict-rule → @/utils/http（路由/store 链），
// 纯函数测试阻断该链（同 hook.spec.ts 范式）
vi.mock("@/utils/http", () => ({ http: { request: vi.fn() } }));

import {
  operationsForTypeValue,
  resourceTypeValueOfOperation,
  staleOperationIdsOf,
  type ConflictOperationOption,
  type ConflictResourceTypeOption
} from "./types";

const TYPE_OPTIONS: ConflictResourceTypeOption[] = [
  { typeValue: 1, typeCode: "REPORT", name: "报表" },
  { typeValue: 2, typeCode: "DATA", name: "数据" }
];

function op(id: number, resourceTypeCode: string): ConflictOperationOption {
  return { id, name: `op-${id}`, code: `OP_${id}`, resourceTypeCode };
}

const OPERATIONS: ConflictOperationOption[] = [
  op(11, "REPORT"),
  op(12, "REPORT"),
  op(21, "DATA"),
  op(22, "DATA")
];

describe("operationsForTypeValue（候选随已选类型过滤）", () => {
  it("未选类型 → 全量候选（先选操作，再由操作推导类型）", () => {
    expect(operationsForTypeValue(OPERATIONS, TYPE_OPTIONS, null)).toHaveLength(
      4
    );
  });

  it("已选类型 → 仅该类型操作（typeValue → typeCode 映射）", () => {
    const allowed = operationsForTypeValue(OPERATIONS, TYPE_OPTIONS, 2);
    expect(allowed.map(o => o.id)).toEqual([21, 22]);
  });

  it("类型映射缺失（未知 typeValue）→ 空候选（fail-closed，不放行跨类型对）", () => {
    expect(operationsForTypeValue(OPERATIONS, TYPE_OPTIONS, 99)).toEqual([]);
  });
});

describe("staleOperationIdsOf（类型切换后失效已选清空）", () => {
  it("不再属于候选集的已选 id 被标记", () => {
    const allowed = operationsForTypeValue(OPERATIONS, TYPE_OPTIONS, 1);
    expect(staleOperationIdsOf([11, 21, 22], allowed)).toEqual([21, 22]);
  });

  it("候选集内的已选 id 与空位（null）不标记", () => {
    const allowed = operationsForTypeValue(OPERATIONS, TYPE_OPTIONS, 1);
    expect(staleOperationIdsOf([11, null], allowed)).toEqual([]);
  });

  it("全量候选（未选类型）时无失效", () => {
    expect(staleOperationIdsOf([11, 21], OPERATIONS)).toEqual([]);
  });
});

describe("resourceTypeValueOfOperation（按所选操作推导资源类型值）", () => {
  it("已知操作映射回所属资源类型的 typeValue", () => {
    expect(resourceTypeValueOfOperation(OPERATIONS, TYPE_OPTIONS, 11)).toBe(1);
    expect(resourceTypeValueOfOperation(OPERATIONS, TYPE_OPTIONS, 22)).toBe(2);
  });

  it("空 ID 或未知操作返回 null", () => {
    expect(
      resourceTypeValueOfOperation(OPERATIONS, TYPE_OPTIONS, null)
    ).toBeNull();
    expect(
      resourceTypeValueOfOperation(OPERATIONS, TYPE_OPTIONS, 999)
    ).toBeNull();
  });
});
