export type AssociationMode = "NONE" | "EXCLUSIVE" | "SHARED" | "UNKNOWN";

export interface ResourceTypeDeclarationLike {
  managedMode?: string | null;
  syncSourceService?: string | null;
  associationMode?: string | null;
  associationParentTypeCodes?: string[] | null;
}

/** 禁止再写入 type_definition.extra 的旧安全元数据键（T-ACCESS-169 已晋升为强类型列/关系表） */
export const FORBIDDEN_TYPE_EXTRA_KEYS = [
  "managedMode",
  "syncSourceService",
  "associationMode",
  "associationParentTypeCodes",
  "grantOriginRole"
] as const;

export const FORBIDDEN_TYPE_EXTRA_KEY_LABELS: Readonly<Record<string, string>> =
  {
    managedMode: "资源维护方",
    syncSourceService: "来源服务",
    associationMode: "关系性质",
    associationParentTypeCodes: "允许主类型",
    grantOriginRole: "所有者角色"
  };

/** 从结构化类型定义读取所有权与关联声明；未知模式不能退化成无限制类型。 */
export function resourceDeclaration(
  type: ResourceTypeDeclarationLike | null | undefined
) {
  if (!type) {
    return {
      mode: "NONE" as AssociationMode,
      managedMode: "MANAGED",
      source: "",
      parentTypes: [] as string[]
    };
  }
  const declared = type.associationMode ?? "NONE";
  const mode: AssociationMode =
    declared === "NONE" || declared === "EXCLUSIVE" || declared === "SHARED"
      ? declared
      : "UNKNOWN";
  const managedMode =
    type.managedMode === "MANAGED" || type.managedMode === "SYNC"
      ? type.managedMode
      : type.managedMode == null
        ? "MANAGED"
        : "UNKNOWN";
  return {
    mode,
    managedMode,
    source:
      typeof type.syncSourceService === "string" ? type.syncSourceService : "",
    parentTypes: Array.isArray(type.associationParentTypeCodes)
      ? type.associationParentTypeCodes.filter(
          (v): v is string => typeof v === "string" && v.trim() !== ""
        )
      : []
  };
}

export const associationLabel = (mode: AssociationMode) =>
  ({
    NONE: "普通资源",
    EXCLUSIVE: "专属资源",
    SHARED: "通用资源（整类引用）",
    UNKNOWN: "不支持的关系声明"
  })[mode];

/** 检查纯扩展属性 JSON 文本是否误包含已结构化的旧安全键。 */
export function findForbiddenTypeExtraKeys(extra: string): string[] {
  const source = extra.trim();
  if (!source) return [];
  try {
    const parsed: unknown = JSON.parse(source);
    if (!parsed || typeof parsed !== "object" || Array.isArray(parsed)) {
      return [];
    }
    const root = parsed as Record<string, unknown>;
    return FORBIDDEN_TYPE_EXTRA_KEYS.filter(key => Object.hasOwn(root, key));
  } catch {
    return [];
  }
}
