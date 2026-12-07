import { describe, expect, it } from "vitest";
import {
  findForbiddenTypeExtraKeys,
  resourceDeclaration
} from "./resource-association";

describe("资源关系结构化声明", () => {
  it("未知关联模式或维护方不可退化为普通资源", () => {
    expect(resourceDeclaration({ associationMode: "FUTURE" }).mode).toBe(
      "UNKNOWN"
    );
    expect(resourceDeclaration({ managedMode: "LEGACY" }).managedMode).toBe(
      "UNKNOWN"
    );
  });

  it("空对象或未声明默认普通且由系统托管", () => {
    expect(resourceDeclaration(null)).toEqual({
      mode: "NONE",
      managedMode: "MANAGED",
      source: "",
      parentTypes: []
    });
  });

  it("正确读取专属与通用资源的结构化字段并过滤空白父类型", () => {
    expect(
      resourceDeclaration({
        managedMode: "SYNC",
        syncSourceService: "example-service",
        associationMode: "EXCLUSIVE",
        associationParentTypeCodes: ["DEMO_REPORT", "  "]
      })
    ).toEqual({
      mode: "EXCLUSIVE",
      managedMode: "SYNC",
      source: "example-service",
      parentTypes: ["DEMO_REPORT"]
    });
  });

  it("检测纯扩展属性 extra 中禁止再写入的旧安全键", () => {
    expect(
      findForbiddenTypeExtraKeys(
        '{"managedMode":"SYNC","grantOriginRole":{"roleExternalId":"a"},"displayColor":"#fff"}'
      )
    ).toEqual(["managedMode", "grantOriginRole"]);
    expect(findForbiddenTypeExtraKeys('{"displayColor":"#fff"}')).toEqual([]);
    expect(findForbiddenTypeExtraKeys("not-json")).toEqual([]);
  });
});
