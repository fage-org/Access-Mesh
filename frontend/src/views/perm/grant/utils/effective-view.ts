/**
 * 生效视图构建（T-ACCESS-174，重构方案 §9.2「有效权限与来源链收归后端」）。
 *
 * 前端不再自算来源链：生效操作集合（操作蕴含闭包 × 资源树继承 × AUTO_DEP 推导）唯一由
 * 后端 preview-grant-plan 依据最新事实与 OperationCatalog 计算（计算单一权威）；本模块
 * 只做两件事——把后端 EffectiveElement 投影为矩阵单元格模型、以及 before/after 集合差
 * 推导草稿三态标记（add=计划新建来源 / remove=基线独有来源 / update=记录级 update 标记，
 * 集合差不是传递覆盖推导）。
 *
 * 继承开关（树级/操作）为查看态过滤：按来源两段标注属性本地隐藏（隐藏来源不是推导），
 * 过滤后无来源的单元格不渲染。
 */
import type {
  GrantScopeMode,
  GrantSource,
  PreviewConditionRef,
  PreviewEffectiveElement,
  PreviewEffectiveSource,
  PreviewResourceKey
} from "@/api/permission-grant";
import type { ResourceTreeNode } from "@/api/resource-operation";
import { encodeKeyTuple } from "./grant-keys";

// ========== 行键（T-FE-060 元组编码，与 GrantMatrixPanel 行 key 同构） ==========

/** ALL 虚拟行键（承载 scopeMode=ALL 记录，与实例行互斥展示） */
export function allRowKey(resourceTypeCode: string): string {
  return encodeKeyTuple("ALL", resourceTypeCode);
}

/** 资源实例行键（resourceTypeCode + resourceCode + codeType，§2.1 资源键） */
export function instanceRowKey(
  resourceTypeCode: string,
  resourceCode: string,
  codeType: string
): string {
  return encodeKeyTuple("RES", resourceTypeCode, resourceCode, codeType);
}

// ========== 单元格模型 ==========

/** 单元格来源（后端生效来源 + 草稿三态标记，标记含义见文件头） */
export type CellSource = {
  /** 来源稳定身份（单元格 + 行引用 + 两段 + 来源类型；不含条件等可变属性） */
  identity: string;
  /** 来源行引用：现有行 permissionId / 计划新建 requestItemRef / AUTO_DEP 未物化（均空） */
  permissionId: number | null;
  requestItemRef: string | null;
  grantSource: GrantSource;
  /** 资源继承段：来源授权所在资源编码（目标行自身或 ALL 行时为 null） */
  nodeInheritFromCode: string | null;
  /** 资源继承段展示名（资源树查找；找不到时回退编码） */
  nodeInheritFromName: string | null;
  /** 操作覆盖段：命中的授予操作码（本列直接授予时为 null） */
  opInheritFromCode: string | null;
  /** 条件身份（NONE / EXISTING / INLINE） */
  conditionRef: PreviewConditionRef;
  canGrant: boolean;
  scopeMode: GrantScopeMode;
  createdAt: string | null;
  childCount: number;
  /** 草稿三态标记：add=计划新建 / update=待更新 / remove=待撤销 / null=当前有效 */
  mark: "add" | "update" | "remove" | null;
};

/** 单元格状态（sources 为空 = 无权限） */
export type CellState = {
  sources: CellSource[];
};

export type EffectiveMatrix = {
  /** 资源类型 → 操作列（当前类型操作定义，按 id 升序） */
  columnsByType: Map<string, { code: string; name: string }[]>;
  /** 行键 → (列操作 code → CellState) */
  cells: Map<string, Map<string, CellState>>;
};

// ========== 内部工具 ==========

function rowKeyOf(
  target: PreviewResourceKey,
  scopeAll: boolean
): string | null {
  if (scopeAll) {
    return target.resourceTypeCode == null
      ? null
      : allRowKey(target.resourceTypeCode);
  }
  if (
    target.resourceTypeCode == null ||
    target.resourceCode == null ||
    target.codeType == null
  ) {
    return null;
  }
  return instanceRowKey(
    target.resourceTypeCode,
    target.resourceCode,
    target.codeType
  );
}

/** 未物化 AUTO_DEP 条件身份编码：同格多条不同条件的推导事实时保持身份唯一。
 *  T-ACCESS-175：INLINE 以 inlineConditionHash 编码——hash 为规范化表达式的 SHA-256
 *  稳定摘要（保存前后一致），身份不再依赖 requestItemRef。 */
function conditionIdentityOf(ref: PreviewConditionRef): string {
  if (ref.kind === "EXISTING") return `EXISTING:${ref.conditionId ?? ""}`;
  if (ref.kind === "INLINE") {
    return `INLINE:${ref.inlineConditionHash ?? ""}`;
  }
  return "NONE";
}

/** 来源稳定身份：单元格 + 行引用 + 两段标注 + 来源类型。
 *  - 既有持久化行（permissionId）不含条件/canGrant：update 只换条件时身份不变，标黄而非红绿对；
 *  - 未物化 AUTO_DEP（permissionId/requestItemRef 均空）纳入条件身份，避免同格不同条件碰撞；
 *  - 资源继承段纳入 codeType，避免同 code 不同 codeType 碰撞。 */
function identityOf(
  rowKey: string,
  opCode: string,
  source: PreviewEffectiveSource
): string {
  const seed =
    source.seed.permissionId != null
      ? `id:${source.seed.permissionId}`
      : source.seed.requestItemRef != null
        ? `ref:${source.seed.requestItemRef}`
        : `auto:${conditionIdentityOf(source.conditionRef)}`;
  const node = source.inheritedFrom
    ? `${source.inheritedFrom.resourceCode ?? ""}\u0000${source.inheritedFrom.codeType ?? "default"}`
    : "-";
  const via = source.viaOperationCode ?? "-";
  return `${rowKey}|${opCode}|${seed}|${source.grantSource}|${node}|${via}`;
}

/** 资源树扁平索引（资源名回显用：继承段展示名查当前类型树） */
function flattenNames(
  forest: ResourceTreeNode[],
  sink = new Map<string, string>()
): Map<string, string> {
  for (const node of forest) {
    sink.set(`${node.code}\u0000${node.codeType}`, node.name);
    if (node.children?.length) flattenNames(node.children, sink);
  }
  return sink;
}

// ========== 构建入口 ==========

/**
 * 构建矩阵生效视图。
 *
 * @param baselineElements 空 plan 预览结果（当前状态生效集合；红色撤销标记的基准）
 * @param liveElements     草稿应用后预览结果（无草稿时与 baseline 相同）
 * @param recordMarkInfo   记录级草稿标记（applyDraftToRecords 的 markInfo：持久化 id → update/remove）
 * @param resourceTypeCode 当前矩阵类型（矩阵一次只呈现一个类型，响应按类型过滤）
 * @param columns          当前类型操作列（operation-permission/list 按类型查询）
 * @param resourceForest   当前类型资源树（继承段展示名回显）
 * @param includeResourceInherit 树级继承开关（默认 true）；false=隐藏资源继承来源
 * @param includeOpInherit 操作继承开关（默认 true）；false=隐藏操作覆盖来源
 */
export function buildEffectiveMatrix(input: {
  baselineElements: PreviewEffectiveElement[];
  liveElements: PreviewEffectiveElement[];
  recordMarkInfo: ReadonlyMap<
    number,
    { mark: "add" | "update" | "remove"; changeId: string }
  >;
  resourceTypeCode: string | null;
  columns: { code: string; name: string }[];
  resourceForest: ResourceTreeNode[];
  includeResourceInherit?: boolean;
  includeOpInherit?: boolean;
  truncated?: boolean;
}): EffectiveMatrix {
  const includeResourceInherit = input.includeResourceInherit !== false;
  const includeOpInherit = input.includeOpInherit !== false;
  const typeCode = input.resourceTypeCode;
  const nameByCode = flattenNames(input.resourceForest);
  const columnsByType = new Map<string, { code: string; name: string }[]>();
  if (typeCode != null) columnsByType.set(typeCode, input.columns);

  // baseline / live 双向身份集：
  // - baseline 独有 → remove（红）；
  // - live 独有的未物化 AUTO_DEP（草稿新推导）→ add（绿）。
  const baselineIdentities = new Set<string>();
  const liveIdentities = new Set<string>();
  if (typeCode != null) {
    for (const element of input.baselineElements) {
      if (element.target.resourceTypeCode !== typeCode) continue;
      const rowKey = rowKeyOf(element.target, element.scopeAll);
      if (rowKey == null || element.operationCode == null) continue;
      for (const source of element.sources) {
        baselineIdentities.add(
          identityOf(rowKey, element.operationCode, source)
        );
      }
    }
    for (const element of input.liveElements) {
      if (element.target.resourceTypeCode !== typeCode) continue;
      const rowKey = rowKeyOf(element.target, element.scopeAll);
      if (rowKey == null || element.operationCode == null) continue;
      for (const source of element.sources) {
        liveIdentities.add(identityOf(rowKey, element.operationCode, source));
      }
    }
  }

  const cells = new Map<string, Map<string, CellState>>();
  const pushSource = (rowKey: string, opCode: string, source: CellSource) => {
    let row = cells.get(rowKey);
    if (!row) {
      row = new Map<string, CellState>();
      cells.set(rowKey, row);
    }
    let cell = row.get(opCode);
    if (!cell) {
      cell = { sources: [] };
      row.set(opCode, cell);
    }
    cell.sources.push(source);
  };

  const toCellSource = (
    element: PreviewEffectiveElement,
    source: PreviewEffectiveSource,
    mark: CellSource["mark"]
  ): CellSource | null => {
    // 查看态过滤（开关只隐藏来源，不是推导）：关闭后不显示对应继承段来源
    if (!includeResourceInherit && source.inheritedFrom != null) return null;
    if (!includeOpInherit && source.viaOperationCode != null) return null;
    const rowKey = rowKeyOf(element.target, element.scopeAll);
    if (rowKey == null) return null;
    const inheritCode = source.inheritedFrom?.resourceCode ?? null;
    return {
      identity: identityOf(rowKey, element.operationCode ?? "", source),
      permissionId: source.seed.permissionId,
      requestItemRef: source.seed.requestItemRef,
      grantSource: source.grantSource,
      nodeInheritFromCode: inheritCode,
      nodeInheritFromName:
        inheritCode == null || source.inheritedFrom == null
          ? null
          : (nameByCode.get(
              `${inheritCode}\u0000${source.inheritedFrom.codeType ?? "default"}`
            ) ?? inheritCode),
      opInheritFromCode: source.viaOperationCode,
      conditionRef: source.conditionRef,
      canGrant: source.canGrant,
      scopeMode: element.scopeAll ? "ALL" : "INSTANCE",
      createdAt: source.createdAt,
      childCount: source.childCount,
      mark
    };
  };

  if (typeCode != null) {
    // 截断守卫（评审 P2）：before/after 任一侧被 maxItems 截断时集合差不可信——
    // 被挤出窗口的存留来源会误标 remove/add，禁用依赖集合差的推导（截断告警由页面顶部提示）
    const diffMarkDisabled = input.truncated === true;
    // 1) 草稿应用后（绿/黄）：计划新建=绿 add；草稿新推导未物化 AUTO_DEP=绿 add；update 标记记录=黄；其余=当前有效
    for (const element of input.liveElements) {
      if (element.target.resourceTypeCode !== typeCode) continue;
      if (element.operationCode == null) continue;
      const rowKey = rowKeyOf(element.target, element.scopeAll);
      if (rowKey == null) continue;
      for (const source of element.sources) {
        let mark: CellSource["mark"] = null;
        if (source.seed.requestItemRef != null) {
          mark = "add";
        } else if (source.seed.permissionId != null) {
          mark =
            input.recordMarkInfo.get(source.seed.permissionId)?.mark ===
            "update"
              ? "update"
              : null;
        } else if (
          !diffMarkDisabled &&
          source.grantSource === "AUTO_DEP" &&
          !baselineIdentities.has(
            identityOf(rowKey, element.operationCode, source)
          )
        ) {
          mark = "add";
        }
        const cell = toCellSource(element, source, mark);
        if (cell) pushSource(rowKey, element.operationCode, cell);
      }
    }
    // 2) 基线独有（红）：身份不在 live 集合中的基线来源（被删记录的全部投影 + 消失的推导/继承）
    if (!diffMarkDisabled) {
      for (const element of input.baselineElements) {
        if (element.target.resourceTypeCode !== typeCode) continue;
        if (element.operationCode == null) continue;
        for (const source of element.sources) {
          const rowKey = rowKeyOf(element.target, element.scopeAll);
          if (rowKey == null) continue;
          if (
            liveIdentities.has(
              identityOf(rowKey, element.operationCode, source)
            )
          ) {
            continue;
          }
          const cell = toCellSource(element, source, "remove");
          if (cell) pushSource(rowKey, element.operationCode, cell);
        }
      }
    }
  }

  return { columnsByType, cells };
}

/** 单元格是否有任一来源带条件（EXISTING/INLINE；NONE=无条件） */
export function isConditionalSource(source: CellSource): boolean {
  return source.conditionRef.kind !== "NONE";
}
