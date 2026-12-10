/**
 * 生效视图构建测试（T-ACCESS-174：来源链收归后端后的前端投影）。
 * 覆盖：三态标记推导（计划新建=绿 / 基线独有=红 / 记录级 update=黄）、
 * 继承开关过滤（查看态隐藏，非推导）、ALL 虚拟行落位、当前类型过滤、
 * 继承段资源名回显回退。
 */
import { describe, it, expect } from "vitest";
import type {
  PreviewEffectiveElement,
  PreviewEffectiveSource,
  PreviewResourceKey
} from "@/api/permission-grant";
import type { ResourceTreeNode } from "@/api/resource-operation";
import {
  allRowKey,
  buildEffectiveMatrix,
  instanceRowKey
} from "./effective-view";

const NONE = {
  kind: "NONE",
  conditionId: null,
  conditionCode: null,
  inlineConditionHash: null,
  requestItemRef: null
} as const;

function resourceKey(
  typeCode: string,
  code: string | null
): PreviewResourceKey {
  return code == null
    ? { resourceTypeCode: typeCode, resourceCode: null, codeType: null }
    : { resourceTypeCode: typeCode, resourceCode: code, codeType: "default" };
}

function source(
  partial: Partial<PreviewEffectiveSource> = {}
): PreviewEffectiveSource {
  return {
    seed: { permissionId: 1, requestItemRef: null },
    grantSource: "MANUAL",
    inheritedFrom: null,
    viaOperationCode: null,
    conditionRef: { ...NONE },
    canGrant: false,
    createdAt: "2026-12-09T10:00:00",
    childCount: 0,
    ...partial
  };
}

function element(
  typeCode: string,
  code: string | null,
  opCode: string,
  sources: PreviewEffectiveSource[],
  scopeAll = false
): PreviewEffectiveElement {
  return {
    target: resourceKey(typeCode, code),
    scopeAll,
    operationCode: opCode,
    sources
  };
}

const TYPE = "REPORT";
const FOREST: ResourceTreeNode[] = [
  {
    id: 1,
    parentId: null,
    resourceTypeCode: TYPE,
    code: "rpt:dept",
    codeType: "default",
    name: "部门报表",
    path: null,
    status: 1,
    children: [
      {
        id: 2,
        parentId: 1,
        resourceTypeCode: TYPE,
        code: "rpt:dept:sales",
        codeType: "default",
        name: "销售报表",
        path: null,
        status: 1,
        children: []
      }
    ]
  }
];

function build(
  baseline: PreviewEffectiveElement[],
  live: PreviewEffectiveElement[],
  options: Partial<Parameters<typeof buildEffectiveMatrix>[0]> = {}
) {
  return buildEffectiveMatrix({
    baselineElements: baseline,
    liveElements: live,
    recordMarkInfo: new Map(),
    resourceTypeCode: TYPE,
    columns: [
      { code: "VIEW", name: "查看" },
      { code: "MANAGE", name: "管理" }
    ],
    resourceForest: FOREST,
    ...options
  });
}

describe("buildEffectiveMatrix（三态标记推导）", () => {
  it("计划新建来源（requestItemRef）标记 add；存续来源无标记", () => {
    const matrix = build(
      [element(TYPE, "rpt:dept", "VIEW", [source()])],
      [
        element(TYPE, "rpt:dept", "VIEW", [source()]),
        element(TYPE, "rpt:dept", "MANAGE", [
          source({
            seed: { permissionId: null, requestItemRef: "creates[0]" },
            conditionRef: {
              kind: "INLINE",
              conditionId: null,
              conditionCode: null,
              inlineConditionHash: "a".repeat(64),
              requestItemRef: "creates[0]"
            },
            createdAt: null
          })
        ])
      ]
    );
    const viewCell = matrix.cells
      .get(instanceRowKey(TYPE, "rpt:dept", "default"))!
      .get("VIEW")!;
    expect(viewCell.sources[0].mark).toBeNull();
    const manageCell = matrix.cells
      .get(instanceRowKey(TYPE, "rpt:dept", "default"))!
      .get("MANAGE")!;
    expect(manageCell.sources[0].mark).toBe("add");
    expect(manageCell.sources[0].createdAt).toBeNull();
    expect(manageCell.sources[0].conditionRef.kind).toBe("INLINE");
  });

  it("基线独有来源（被删记录投影/消失的推导）标记 remove 并渲染红色侧", () => {
    const matrix = build(
      [
        element(TYPE, "rpt:dept", "VIEW", [
          source({ seed: { permissionId: 7, requestItemRef: null } })
        ]),
        element(TYPE, "rpt:dept:sales", "VIEW", [
          source({
            seed: { permissionId: 7, requestItemRef: null },
            inheritedFrom: resourceKey(TYPE, "rpt:dept")
          })
        ])
      ],
      []
    );
    const direct = matrix.cells
      .get(instanceRowKey(TYPE, "rpt:dept", "default"))!
      .get("VIEW")!;
    expect(direct.sources[0].mark).toBe("remove");
    // 继承投影随删除消失：子资源行同格出现 remove 来源
    const inherited = matrix.cells
      .get(instanceRowKey(TYPE, "rpt:dept:sales", "default"))!
      .get("VIEW")!;
    expect(inherited.sources[0].mark).toBe("remove");
    expect(inherited.sources[0].nodeInheritFromCode).toBe("rpt:dept");
  });

  it("记录级 update 标记传递为黄（身份不含条件属性，仅换条件不产生红绿对）", () => {
    const updated = source({
      seed: { permissionId: 7, requestItemRef: null },
      conditionRef: {
        kind: "EXISTING",
        conditionId: 11,
        conditionCode: "office-hours",
        inlineConditionHash: null,
        requestItemRef: null
      }
    });
    const matrix = build(
      [
        element(TYPE, "rpt:dept", "VIEW", [
          source({ seed: { permissionId: 7, requestItemRef: null } })
        ])
      ],
      [element(TYPE, "rpt:dept", "VIEW", [updated])],
      {
        recordMarkInfo: new Map([[7, { mark: "update", changeId: "c1" }]])
      }
    );
    const cell = matrix.cells
      .get(instanceRowKey(TYPE, "rpt:dept", "default"))!
      .get("VIEW")!;
    expect(cell.sources).toHaveLength(1);
    expect(cell.sources[0].mark).toBe("update");
    expect(cell.sources[0].conditionRef.conditionCode).toBe("office-hours");
  });

  it("基线与草稿同身份来源共存时不重复（live 优先，不叠加 remove）", () => {
    const same = source({ seed: { permissionId: 7, requestItemRef: null } });
    const matrix = build(
      [element(TYPE, "rpt:dept", "VIEW", [same])],
      [element(TYPE, "rpt:dept", "VIEW", [same])]
    );
    const cell = matrix.cells
      .get(instanceRowKey(TYPE, "rpt:dept", "default"))!
      .get("VIEW")!;
    expect(cell.sources).toHaveLength(1);
    expect(cell.sources[0].mark).toBeNull();
  });

  it("草稿新推导未物化 AUTO_DEP 标 add；基线已有未物化 AUTO_DEP 保持 null；同格不同条件不碰撞", () => {
    const cond1 = {
      kind: "EXISTING" as const,
      conditionId: 11,
      conditionCode: "office-hours",
      inlineConditionHash: null,
      requestItemRef: null
    };
    const cond2 = {
      kind: "INLINE" as const,
      conditionId: null,
      conditionCode: null,
      inlineConditionHash: "b".repeat(64),
      requestItemRef: "creates[0]"
    };
    const baselineAuto = source({
      seed: { permissionId: null, requestItemRef: null },
      grantSource: "AUTO_DEP",
      conditionRef: cond1,
      createdAt: null
    });
    const newAuto = source({
      seed: { permissionId: null, requestItemRef: null },
      grantSource: "AUTO_DEP",
      conditionRef: cond2,
      createdAt: null
    });
    const matrix = build(
      [element(TYPE, "rpt:dept", "VIEW", [baselineAuto])],
      [element(TYPE, "rpt:dept", "VIEW", [baselineAuto, newAuto])]
    );
    const cell = matrix.cells
      .get(instanceRowKey(TYPE, "rpt:dept", "default"))!
      .get("VIEW")!;
    expect(cell.sources).toHaveLength(2);
    expect(
      cell.sources.find(s => s.conditionRef.kind === "EXISTING")?.mark
    ).toBeNull();
    expect(cell.sources.find(s => s.conditionRef.kind === "INLINE")?.mark).toBe(
      "add"
    );
  });

  it("T-ACCESS-175：INLINE 身份按 inlineConditionHash 编码——同 hash 基线/草稿同身份不标 remove，不同 hash 身份互异", () => {
    const autoWithHash = (hash: string) =>
      source({
        seed: { permissionId: null, requestItemRef: null },
        grantSource: "AUTO_DEP",
        conditionRef: {
          kind: "INLINE",
          conditionId: null,
          conditionCode: null,
          inlineConditionHash: hash,
          requestItemRef: null
        },
        createdAt: null
      });
    // 同 hash（hash 保存前后稳定，requestItemRef 不参与身份）：基线来源不误标 remove
    const sameHash = build(
      [element(TYPE, "rpt:dept", "VIEW", [autoWithHash("c".repeat(64))])],
      [element(TYPE, "rpt:dept", "VIEW", [autoWithHash("c".repeat(64))])]
    );
    const sameCell = sameHash.cells
      .get(instanceRowKey(TYPE, "rpt:dept", "default"))!
      .get("VIEW")!;
    expect(sameCell.sources).toHaveLength(1);
    expect(sameCell.sources[0].mark).toBeNull();
    // 不同 hash（内联表达式被改写）：live 独有标 add、基线独有标 remove（身份互异不合并）
    const changedHash = build(
      [element(TYPE, "rpt:dept", "VIEW", [autoWithHash("c".repeat(64))])],
      [element(TYPE, "rpt:dept", "VIEW", [autoWithHash("d".repeat(64))])]
    );
    const diffCell = changedHash.cells
      .get(instanceRowKey(TYPE, "rpt:dept", "default"))!
      .get("VIEW")!;
    expect(diffCell.sources).toHaveLength(2);
    expect(diffCell.sources.filter(s => s.mark === "remove")).toHaveLength(1);
    expect(diffCell.sources.filter(s => s.mark === "add")).toHaveLength(1);
  });

  it("同 code 不同 codeType 的资源继承来源身份互不碰撞（基线独有正常标 remove）", () => {
    const inheritedA = source({
      seed: { permissionId: 7, requestItemRef: null },
      inheritedFrom: {
        resourceTypeCode: TYPE,
        resourceCode: "rpt:dept",
        codeType: "typeA"
      }
    });
    const inheritedB = source({
      seed: { permissionId: 7, requestItemRef: null },
      inheritedFrom: {
        resourceTypeCode: TYPE,
        resourceCode: "rpt:dept",
        codeType: "typeB"
      }
    });
    const matrix = build(
      [element(TYPE, "rpt:dept:sales", "VIEW", [inheritedA])],
      [element(TYPE, "rpt:dept:sales", "VIEW", [inheritedB])]
    );
    const cell = matrix.cells
      .get(instanceRowKey(TYPE, "rpt:dept:sales", "default"))!
      .get("VIEW")!;
    expect(cell.sources).toHaveLength(2);
    expect(cell.sources.filter(s => s.mark === "remove")).toHaveLength(1);
  });
});

describe("buildEffectiveMatrix（开关过滤与落位）", () => {
  it("关闭树级继承：资源继承来源隐藏，仅剩来源格", () => {
    const matrix = build(
      [],
      [
        element(TYPE, "rpt:dept", "VIEW", [source()]),
        element(TYPE, "rpt:dept:sales", "VIEW", [
          source({ inheritedFrom: resourceKey(TYPE, "rpt:dept") })
        ])
      ],
      { includeResourceInherit: false }
    );
    expect(
      matrix.cells.get(instanceRowKey(TYPE, "rpt:dept", "default"))?.get("VIEW")
    ).toBeDefined();
    // 子资源格来源被过滤后无来源 → 单元格不渲染
    expect(
      matrix.cells.get(instanceRowKey(TYPE, "rpt:dept:sales", "default"))
    ).toBeUndefined();
  });

  it("关闭操作继承：带 viaOperationCode 的来源隐藏", () => {
    const matrix = build(
      [],
      [
        element(TYPE, "rpt:dept", "VIEW", [
          source({ viaOperationCode: "MANAGE" })
        ])
      ],
      { includeOpInherit: false }
    );
    expect(
      matrix.cells.get(instanceRowKey(TYPE, "rpt:dept", "default"))
    ).toBeUndefined();
  });

  it("ALL 虚拟行：scopeAll 元素落 ALL 行键且 scopeMode=ALL", () => {
    const matrix = build([], [element(TYPE, null, "MANAGE", [source()], true)]);
    const cell = matrix.cells.get(allRowKey(TYPE))!.get("MANAGE")!;
    expect(cell.sources[0].scopeMode).toBe("ALL");
  });

  it("非当前类型的元素被过滤（单类型矩阵上下文）", () => {
    const matrix = build([], [element("OTHER", "o1", "VIEW", [source()])]);
    expect(matrix.cells.size).toBe(0);
  });

  it("继承段资源名从当前类型树回显，找不到回退编码", () => {
    const matrix = build(
      [],
      [
        element(TYPE, "rpt:dept:sales", "VIEW", [
          source({ inheritedFrom: resourceKey(TYPE, "rpt:dept") })
        ]),
        element(TYPE, "rpt:dept", "VIEW", [
          source({ inheritedFrom: resourceKey(TYPE, "rpt:ghost") })
        ])
      ]
    );
    const named = matrix.cells
      .get(instanceRowKey(TYPE, "rpt:dept:sales", "default"))!
      .get("VIEW")!;
    expect(named.sources[0].nodeInheritFromName).toBe("部门报表");
    const fallback = matrix.cells
      .get(instanceRowKey(TYPE, "rpt:dept", "default"))!
      .get("VIEW")!;
    expect(fallback.sources[0].nodeInheritFromName).toBe("rpt:ghost");
  });

  it("截断态禁用 remove 红标推导（集合差不可信，评审 P2：被挤出 live 窗口的存留来源误标红）", () => {
    const baselineOnly = element(TYPE, "rpt:dept", "VIEW", [
      source({ seed: { permissionId: 7, requestItemRef: null } })
    ]);
    // 未截断：基线独有来源标 remove
    const intact = build([baselineOnly], []);
    expect(
      intact.cells.get(instanceRowKey(TYPE, "rpt:dept", "default"))!.get("VIEW")
        ?.sources[0].mark
    ).toBe("remove");
    // 任一侧截断：禁用 remove 推导，红标不出现
    const truncated = build([baselineOnly], [], { truncated: true });
    expect(
      truncated.cells.get(instanceRowKey(TYPE, "rpt:dept", "default"))
    ).toBeUndefined();
  });

  it("columnsByType 携带当前类型操作列", () => {
    const matrix = build([], []);
    expect(matrix.columnsByType.get(TYPE)!.map(c => c.code)).toEqual([
      "VIEW",
      "MANAGE"
    ]);
  });
});
