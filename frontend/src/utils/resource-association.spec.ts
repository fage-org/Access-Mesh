import { describe, expect, it } from "vitest";
import {
  applyRelationMode,
  resourceDeclaration,
  updateResourceDeclaration
} from "./resource-association";

describe("资源关系声明", () => {
  it.each([
    "bad json",
    "[]",
    '{"associationMode":null}',
    '{"associationMode":"FUTURE"}'
  ])("未知声明不可当普通资源：%s", extra => {
    expect(resourceDeclaration(extra).mode).toBe("UNKNOWN");
  });
  it("未声明保持普通类型，编辑一个字段保留所有者与来源", () => {
    expect(resourceDeclaration(null).mode).toBe("NONE");
    const before = {
      grantOriginRole: { roleTypeCode: "BASIC_ROLE", roleExternalId: "owner" },
      managedMode: "SYNC",
      syncSourceService: "example"
    };
    const after = JSON.parse(
      updateResourceDeclaration(
        JSON.stringify(before),
        "associationMode",
        "EXCLUSIVE"
      )
    );
    expect(after).toEqual({ ...before, associationMode: "EXCLUSIVE" });
    expect(resourceDeclaration(JSON.stringify(after))).toMatchObject({
      mode: "EXCLUSIVE",
      managedMode: "SYNC",
      source: "example"
    });
  });
});

describe("关系性质切换（T-FE-087）", () => {
  it("从专属或通用切回普通资源时删除允许主类型键，业务键保留", () => {
    // 旧实现写入空数组：服务端对普通资源携带允许主类型拒绝（NONE 不允许声明
    // associationParentTypeCodes），先选专属再改回普通后无法保存
    const after = JSON.parse(
      applyRelationMode(
        '{"associationMode":"EXCLUSIVE","associationParentTypeCodes":["ORDER"],"max_depth":3}',
        "NONE"
      )
    );
    expect(after).toEqual({ associationMode: "NONE", max_depth: 3 });
  });

  it("切到专属或通用资源时只写关系性质，不动其他键", () => {
    expect(JSON.parse(applyRelationMode("{}", "SHARED"))).toEqual({
      associationMode: "SHARED"
    });
    expect(JSON.parse(applyRelationMode("", "EXCLUSIVE"))).toEqual({
      associationMode: "EXCLUSIVE"
    });
    expect(
      JSON.parse(
        applyRelationMode(
          '{"max_depth":3,"associationParentTypeCodes":[]}',
          "EXCLUSIVE"
        )
      )
    ).toEqual({
      associationMode: "EXCLUSIVE",
      max_depth: 3,
      associationParentTypeCodes: []
    });
  });
});
