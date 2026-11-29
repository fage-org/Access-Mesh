/**
 * 类型表单系统设置的值合法性（T-FE-087）。
 *
 * 每条规则对应服务端保存校验的一处结构规则（契约 §13.1、§12.6）：
 * ResourceTypeOwnershipGuard.validateExtraDeclaration（资源维护方、来源服务）、
 * ResourceAssociationDeclaration.from（关系性质、允许主类型）、
 * GrantOriginDomainService.parseGrantOriginPointer（所有者角色）。只看单个键的结构；
 * 来源服务是否注册、主类型是否存在、角色是否启用仍由服务端保存时拒绝。
 */
import { describe, expect, it } from "vitest";
import {
  applyOwnerPointer,
  parseOwnerPointer,
  typeSystemSettings
} from "./system-settings";

const POINTER = { roleTypeCode: "BASIC_ROLE", roleExternalId: "owner" };
const FULL = {
  max_depth: 3,
  managedMode: "SYNC",
  syncSourceService: "example-service",
  associationMode: "EXCLUSIVE",
  associationParentTypeCodes: ["ORDER"],
  grantOriginRole: POINTER
};

describe.each([
  ["资源维护方", "managedMode"],
  ["来源服务", "syncSourceService"],
  ["关系性质", "associationMode"],
  ["允许主类型", "associationParentTypeCodes"],
  ["所有者角色", "grantOriginRole"]
])("%s（%s）", (_label, key) => {
  const verdict = (value: unknown) =>
    typeSystemSettings.findInText(JSON.stringify({ [key]: value }));

  it("只认结构合法的值", () => {
    const valid: Record<string, unknown[]> = {
      managedMode: ["MANAGED", "SYNC"],
      syncSourceService: [
        "example-service",
        "a".repeat(128),
        "report-service_v2.prod"
      ],
      associationMode: ["NONE", "EXCLUSIVE", "SHARED"],
      associationParentTypeCodes: [
        ["ORDER"],
        ["ORDER", "ORDER_ITEM"],
        Array.from({ length: 200 }, (_, i) => `T${i}`),
        ["A"]
      ],
      grantOriginRole: [
        POINTER,
        { ...POINTER, roleTypeCode: " LEGACY ", roleExternalId: " x " }
      ]
    };
    for (const value of valid[key]) expect(verdict(value)).toEqual([key]);
  });

  it("显式 null、非对应类型与服务端会拒绝的值都不合法", () => {
    const invalid: Record<string, unknown[]> = {
      managedMode: [null, 1, "", "MANAGED ", "managed", "FUTURE"],
      syncSourceService: [
        null,
        7,
        "",
        "   ",
        " example-service",
        "example-service ",
        "a".repeat(129)
      ],
      associationMode: [null, true, "", "NONE ", "EXCLUSIV", "FUTURE"],
      associationParentTypeCodes: [
        null,
        "ORDER",
        [],
        [null],
        [1],
        [""],
        ["order"],
        ["ORDER ITEM"],
        ["1ORDER"],
        ["A".repeat(65)],
        ["ORDER", "ORDER"],
        Array.from({ length: 201 }, (_, i) => `T${i}`)
      ],
      grantOriginRole: [
        null,
        "owner",
        ["BASIC_ROLE", "owner"],
        {},
        { roleTypeCode: "BASIC_ROLE" },
        { ...POINTER, roleTypeCode: "" },
        { ...POINTER, roleExternalId: "   " },
        { ...POINTER, roleExternalId: 12 }
      ]
    };
    for (const value of invalid[key]) expect(verdict(value)).toEqual([]);
  });
});

describe("类型表单系统设置的分离与合并", () => {
  it("五个系统设置交给明确字段，业务键留在文本框", () => {
    expect(typeSystemSettings.split(JSON.stringify(FULL))).toEqual({
      settings: JSON.stringify({
        managedMode: "SYNC",
        syncSourceService: "example-service",
        associationMode: "EXCLUSIVE",
        associationParentTypeCodes: ["ORDER"],
        grantOriginRole: POINTER
      }),
      rest: '{"max_depth":3}'
    });
  });

  it("只有来源没有维护方时按单个键的结构判断，组合由表单提示与服务端表达", () => {
    expect(
      typeSystemSettings.split('{"syncSourceService":"example-service"}')
    ).toEqual({
      settings: '{"syncSourceService":"example-service"}',
      rest: ""
    });
  });

  it("不合法的系统设置留在文本框，在文本框里改成合法值会被识别为拦截项", () => {
    const extra =
      '{"managedMode":"BOGUS","grantOriginRole":null,"max_depth":9007199254740993}';
    expect(typeSystemSettings.split(extra)).toEqual({
      settings: "",
      rest: extra
    });
    expect(typeSystemSettings.findInText(extra)).toEqual([]);
    expect(typeSystemSettings.findInvalidInText(extra, "")).toEqual([
      "managedMode",
      "grantOriginRole"
    ]);
    expect(
      typeSystemSettings.findInvalidInText(extra, '{"managedMode":"MANAGED"}')
    ).toEqual(["grantOriginRole"]);
    expect(
      typeSystemSettings.findInText('{"max_depth":1,"managedMode":"SYNC"}')
    ).toEqual(["managedMode"]);
  });

  it("用明确字段设置过的键在合并时覆盖文本框里的不合法值", () => {
    expect(
      typeSystemSettings.merge(
        '{"managedMode":"MANAGED"}',
        '{"managedMode":"BOGUS","max_depth":3}'
      )
    ).toBe('{"max_depth":3,"managedMode":"MANAGED"}');
  });

  it("字段名称跟随键，用于提示", () => {
    expect(typeSystemSettings.keys).toEqual([
      "managedMode",
      "syncSourceService",
      "associationMode",
      "associationParentTypeCodes",
      "grantOriginRole"
    ]);
    expect(typeSystemSettings.labels).toEqual([
      "资源维护方",
      "来源服务",
      "关系性质",
      "允许主类型",
      "所有者角色"
    ]);
  });
});

describe("类型所有者指针", () => {
  it("值合法的指针解析成业务键", () => {
    expect(parseOwnerPointer(JSON.stringify({ ...FULL, note: "x" }))).toEqual(
      POINTER
    );
  });

  it.each([
    null,
    "",
    "{}",
    "bad json",
    '{"grantOriginRole":null}',
    '{"grantOriginRole":{"roleTypeCode":"BASIC_ROLE"}}',
    '{"grantOriginRole":{"roleTypeCode":"","roleExternalId":"owner"}}'
  ])("没有指针或指针不合法时按未指定处理：%s", extra => {
    expect(parseOwnerPointer(extra)).toBeNull();
  });
});

describe("类型所有者指针的合并（T-FE-088）", () => {
  const PICKED = { roleTypeCode: "BASIC_ROLE", roleExternalId: "owner-b" };

  it("没有原指针：选择角色后写入所选角色，随后清空则不保留指针", () => {
    // 旧实现在算出的指针为空时直接返回，上一步写入的指针留在 extra 里，
    // 服务端会按所有者变更把授权根迁移到这个已被清空的角色
    const picked = applyOwnerPointer("", null, "owner-b");
    expect(JSON.parse(picked)).toEqual({ grantOriginRole: PICKED });
    expect(applyOwnerPointer(picked, null, "")).toBe("");
  });

  it("没有原指针且从未选择：原串不变", () => {
    const extra = '{"managedMode":"SYNC","syncSourceService":"example"}';
    expect(applyOwnerPointer(extra, null, "")).toBe(extra);
  });

  it("有原指针：选择其他角色写入所选角色，清空后回写原指针整体", () => {
    const original = { roleTypeCode: "LEGACY", roleExternalId: "owner" };
    const base = JSON.stringify({
      managedMode: "MANAGED",
      grantOriginRole: original
    });
    const picked = JSON.parse(applyOwnerPointer(base, original, "owner-b"));
    expect(picked).toEqual({ managedMode: "MANAGED", grantOriginRole: PICKED });
    const cleared = JSON.parse(
      applyOwnerPointer(JSON.stringify(picked), original, "")
    );
    expect(cleared).toEqual({
      managedMode: "MANAGED",
      grantOriginRole: original
    });
  });

  it("有原指针：选的就是原指针时回写原指针整体，不改写 roleTypeCode", () => {
    const original = { roleTypeCode: "LEGACY", roleExternalId: "owner" };
    const same = JSON.parse(applyOwnerPointer("{}", original, "owner"));
    expect(same).toEqual({ grantOriginRole: original });
  });

  it("清空时其余键保留", () => {
    const cleared = JSON.parse(
      applyOwnerPointer(
        '{"managedMode":"SYNC","grantOriginRole":{"roleTypeCode":"BASIC_ROLE","roleExternalId":"owner-b"}}',
        null,
        ""
      )
    );
    expect(cleared).toEqual({ managedMode: "SYNC" });
  });

  it.each(["bad json", "[1]", '"x"'])("不是 JSON 对象时原串不变：%s", extra => {
    expect(applyOwnerPointer(extra, null, "owner-b")).toBe(extra);
    expect(applyOwnerPointer(extra, null, "")).toBe(extra);
  });

  it("空白串按空处理：没有原指针且清空时原串不变，选择角色时写入指针", () => {
    expect(applyOwnerPointer("   ", null, "")).toBe("   ");
    expect(JSON.parse(applyOwnerPointer("   ", null, "owner-b"))).toEqual({
      grantOriginRole: PICKED
    });
  });
});
