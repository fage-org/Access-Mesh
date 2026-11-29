/**
 * 服务表单「可同步的类型」（extra.syncTypes）的分离与回写（T-FE-087）。
 *
 * syncTypes 是服务端解释的键：声明该服务可以同步的主体类型、角色类型与来源类型，
 * 未声明的分类同步全部拒绝（契约 §19.9）。本组用例锁三件事：结构合法性按服务端
 * 保存规则判定；没有修改的分类原样回写（不 trim、不排序）；修改后清空的分类删除键，
 * 三个分类全部清空时不保留 syncTypes。
 */
import { describe, expect, it } from "vitest";
import {
  buildSyncTypesText,
  openSyncTypesDraft,
  serviceSystemSettings
} from "./sync-types";

const FULL = {
  subjectTypeCodes: ["EMP", "DEPT_ADMIN"],
  roleTypeCodes: ["TEAM_ROLE"],
  sourceTypes: ["HR_MEMBER"]
};

const verdict = (value: unknown) =>
  serviceSystemSettings.findInText(JSON.stringify({ syncTypes: value }));

describe("syncTypes 的结构合法性", () => {
  it.each([
    ["三个分类齐全", FULL],
    ["只有部分分类", { subjectTypeCodes: ["EMP"] }],
    ["空对象", {}],
    ["空数组的分类", { subjectTypeCodes: [] }],
    ["带首尾空白的非空字符串", { sourceTypes: [" HR_MEMBER "] }]
  ])("合法：%s", (_name, value) => {
    expect(verdict(value)).toEqual(["syncTypes"]);
  });

  it.each([
    ["显式 null", null],
    ["数组", ["EMP"]],
    ["字符串", "EMP"],
    ["已退役的 resourceTypeCodes", { ...FULL, resourceTypeCodes: ["ORDER"] }],
    ["拼错的分类名", { subjectTypeCode: ["EMP"] }],
    ["分类为 null", { subjectTypeCodes: null }],
    ["分类为字符串", { roleTypeCodes: "TEAM_ROLE" }],
    ["数组含空字符串", { sourceTypes: [""] }],
    ["数组含纯空白", { sourceTypes: ["HR_MEMBER", "  "] }],
    ["数组含非字符串", { sourceTypes: [1] }]
  ])("不合法：%s", (_name, value) => {
    expect(verdict(value)).toEqual([]);
  });
});

describe("服务表单系统设置的分离与合并", () => {
  it("结构合法的 syncTypes 交给输入项，其余键留在文本框", () => {
    expect(
      serviceSystemSettings.split(
        '{"owner":"platform","syncTypes":{"subjectTypeCodes":["EMP"]}}'
      )
    ).toEqual({
      settings: '{"syncTypes":{"subjectTypeCodes":["EMP"]}}',
      rest: '{"owner":"platform"}'
    });
  });

  it("结构不合法的 syncTypes 留在文本框，输入项侧设置值后在合并时覆盖它", () => {
    const extra = '{"syncTypes":{"subjectTypeCodes":"EMP"},"owner":"platform"}';
    expect(serviceSystemSettings.split(extra)).toEqual({
      settings: "",
      rest: extra
    });
    expect(serviceSystemSettings.findInText(extra)).toEqual([]);
    expect(
      serviceSystemSettings.merge(
        '{"syncTypes":{"roleTypeCodes":["TEAM_ROLE"]}}',
        extra
      )
    ).toBe('{"owner":"platform","syncTypes":{"roleTypeCodes":["TEAM_ROLE"]}}');
  });

  it("空对象原样保留在文本框", () => {
    expect(serviceSystemSettings.split("{}")).toEqual({
      settings: "",
      rest: "{}"
    });
  });
});

describe("「可同步的类型」输入项的回写", () => {
  it("打开表单：输入项取原值的拷贝，此时回写与原值逐项相同", () => {
    const { draft, rest } = openSyncTypesDraft(
      JSON.stringify({ syncTypes: FULL, owner: "platform" })
    );
    expect(rest).toBe('{"owner":"platform"}');
    expect(draft.values).toEqual(FULL);
    expect(buildSyncTypesText(draft)).toBe(JSON.stringify({ syncTypes: FULL }));
    // 输入项是拷贝：改动输入项不影响原值
    draft.values.subjectTypeCodes.push("X");
    expect(draft.original?.subjectTypeCodes).toEqual(["EMP", "DEPT_ADMIN"]);
  });

  it("没有修改的分类原样回写：带首尾空白的项与顺序都不变", () => {
    const original = { sourceTypes: [" B ", "A", " C"], subjectTypeCodes: [] };
    const { draft } = openSyncTypesDraft(
      JSON.stringify({ syncTypes: original })
    );
    const built = buildSyncTypesText(draft);
    expect(built).not.toBeNull();
    expect(JSON.parse(built!)).toEqual({ syncTypes: original });
  });

  it("修改过的分类用输入项的值：去掉首尾空白与空白项、去重、保持输入顺序；其他分类原样", () => {
    const { draft } = openSyncTypesDraft(JSON.stringify({ syncTypes: FULL }));
    draft.values.roleTypeCodes = [
      " TEAM_LEAD ",
      "TEAM_ROLE",
      "",
      "TEAM_LEAD",
      "AUDITOR"
    ];
    draft.dirty.add("roleTypeCodes");
    expect(buildSyncTypesText(draft)).toBe(
      JSON.stringify({
        syncTypes: {
          subjectTypeCodes: FULL.subjectTypeCodes,
          roleTypeCodes: ["TEAM_LEAD", "TEAM_ROLE", "AUDITOR"],
          sourceTypes: FULL.sourceTypes
        }
      })
    );
  });

  it("修改后清空的分类删除对应的键", () => {
    const { draft } = openSyncTypesDraft(JSON.stringify({ syncTypes: FULL }));
    draft.values.subjectTypeCodes = [];
    draft.dirty.add("subjectTypeCodes");
    expect(buildSyncTypesText(draft)).toBe(
      JSON.stringify({
        syncTypes: {
          roleTypeCodes: FULL.roleTypeCodes,
          sourceTypes: FULL.sourceTypes
        }
      })
    );
  });

  it("三个分类全部清空时不保留 syncTypes，文本框也为空时提交的 extra 为空", () => {
    const { draft, rest } = openSyncTypesDraft(
      JSON.stringify({ syncTypes: FULL })
    );
    for (const category of [
      "subjectTypeCodes",
      "roleTypeCodes",
      "sourceTypes"
    ] as const) {
      draft.values[category] = [];
      draft.dirty.add(category);
    }
    expect(buildSyncTypesText(draft)).toBeNull();
    expect(
      serviceSystemSettings.merge(buildSyncTypesText(draft) ?? "", rest)
    ).toBe("");
  });

  it("打开时没有 syncTypes：不修改就不写这个键，填了才写", () => {
    const { draft } = openSyncTypesDraft('{"owner":"platform"}');
    expect(draft.original).toBeNull();
    expect(buildSyncTypesText(draft)).toBeNull();
    draft.values.sourceTypes = ["HR_MEMBER"];
    draft.dirty.add("sourceTypes");
    expect(buildSyncTypesText(draft)).toBe(
      '{"syncTypes":{"sourceTypes":["HR_MEMBER"]}}'
    );
  });

  it("打开时没有 syncTypes，填了又清空：不写这个键", () => {
    const { draft } = openSyncTypesDraft("");
    draft.values.roleTypeCodes = ["TEAM_ROLE"];
    draft.dirty.add("roleTypeCodes");
    draft.values.roleTypeCodes = [];
    expect(buildSyncTypesText(draft)).toBeNull();
  });
});
