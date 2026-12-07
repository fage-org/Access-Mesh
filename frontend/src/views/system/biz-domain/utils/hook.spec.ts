import { describe, it, expect, vi, beforeEach } from "vitest";

const getBizDomainList = vi.fn();
const createBizDomain = vi.fn();
const updateBizDomain = vi.fn();
const removeBizDomain = vi.fn();

vi.mock("@/utils/http", () => ({ http: { request: vi.fn() } }));
vi.mock("@/utils/auth", () => ({ hasPerms: () => true }));
vi.mock("@/utils/message", () => ({ message: vi.fn() }));
vi.mock("element-plus", () => ({
  ElMessageBox: { confirm: vi.fn().mockResolvedValue("confirm") }
}));
vi.mock("@/api/biz-domain", () => ({
  getBizDomainList: (...args: unknown[]) => getBizDomainList(...args),
  createBizDomain: (...args: unknown[]) => createBizDomain(...args),
  updateBizDomain: (...args: unknown[]) => updateBizDomain(...args),
  removeBizDomain: (...args: unknown[]) => removeBizDomain(...args)
}));

import { useBizDomain } from "./hook";

describe("业务域页 hook（结构化分类）", () => {
  beforeEach(() => {
    vi.clearAllMocks();
    getBizDomainList.mockResolvedValue({ items: [], total: 0 });
    createBizDomain.mockResolvedValue({ id: 1 });
    updateBizDomain.mockResolvedValue({ id: 1 });
    removeBizDomain.mockResolvedValue(undefined);
  });

  it("创建普通业务域时自动根据已选类型设置 classificationDeclared", async () => {
    const hook = useBizDomain();
    const ok = await hook.handleSubmitBizDomain("create", {
      code: "ORDER_DOMAIN",
      name: "订单域",
      description: "订单相关",
      global: false,
      classificationDeclared: false,
      resourceTypeCodes: ["ORDER", "ORDER_ITEM"]
    });
    expect(ok).toBe(true);
    expect(createBizDomain).toHaveBeenCalledWith({
      code: "ORDER_DOMAIN",
      name: "订单域",
      description: "订单相关",
      global: false,
      classificationDeclared: true,
      resourceTypeCodes: ["ORDER", "ORDER_ITEM"]
    });
  });

  it("编辑全局域关闭显式声明时清空 resourceTypeCodes 以避免参数冲突", async () => {
    const hook = useBizDomain();
    const ok = await hook.handleSubmitBizDomain(
      "edit",
      {
        code: "GLOBAL",
        name: "全局域",
        description: "",
        global: true,
        classificationDeclared: false,
        resourceTypeCodes: ["REPORT"]
      },
      {
        id: 1,
        code: "GLOBAL",
        name: "全局域",
        global: true,
        classificationDeclared: true,
        resourceTypeCodes: ["REPORT"]
      }
    );
    expect(ok).toBe(true);
    expect(updateBizDomain).toHaveBeenCalledWith({
      domainCode: "GLOBAL",
      name: "全局域",
      description: "",
      classificationDeclared: false,
      resourceTypeCodes: []
    });
  });

  it("编辑全局域开启显式声明且未选类型时提交显式空集", async () => {
    const hook = useBizDomain();
    const ok = await hook.handleSubmitBizDomain(
      "edit",
      {
        code: "GLOBAL",
        name: "全局域",
        description: "",
        global: true,
        classificationDeclared: true,
        resourceTypeCodes: []
      },
      {
        id: 1,
        code: "GLOBAL",
        name: "全局域",
        global: true,
        classificationDeclared: false,
        resourceTypeCodes: []
      }
    );
    expect(ok).toBe(true);
    expect(updateBizDomain).toHaveBeenCalledWith({
      domainCode: "GLOBAL",
      name: "全局域",
      description: "",
      classificationDeclared: true,
      resourceTypeCodes: []
    });
  });
});
