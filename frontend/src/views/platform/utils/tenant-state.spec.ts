import { describe, expect, it } from "vitest";
import { accessTag, registrationTag } from "./tenant-state";

describe("registrationTag", () => {
  it("启用租户显示 success/启用", () => {
    expect(registrationTag(1)).toEqual({ type: "success", label: "启用" });
  });

  it("停用租户显示 info/停用", () => {
    expect(registrationTag(0)).toEqual({ type: "info", label: "停用" });
  });
});

describe("accessTag", () => {
  it("ENABLED 显示可访问", () => {
    expect(accessTag("ENABLED")).toEqual({ type: "success", label: "可访问" });
  });

  it("DISABLED 显示已阻断而非可访问", () => {
    expect(accessTag("DISABLED")).toEqual({ type: "warning", label: "已阻断" });
  });

  it("UNAVAILABLE（数据库已提交但门禁未就绪）显示门禁未就绪", () => {
    expect(accessTag("UNAVAILABLE")).toEqual({
      type: "warning",
      label: "门禁未就绪"
    });
  });

  it("未知值按门禁未就绪表达，不显示原始码", () => {
    expect(accessTag("")).toEqual({ type: "warning", label: "门禁未就绪" });
  });
});
