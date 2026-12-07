import type { TypeDefResp, TypeKey } from "@/api/type-def";
import { ALL_TYPE_KEYS, TYPE_KEY_LABEL, TYPE_KEY } from "@/api/type-def";

/** 类型定义表单数据（新建/编辑共用，T-ACCESS-169 强类型结构化字段）。 */
export interface TypeDefFormData {
  typeKey: TypeKey | "";
  typeCode: string;
  name: string;
  description: string;
  isSystem: boolean;
  sortOrder: number;
  /** 纯展示或非安全扩展属性 JSON（可空） */
  extra: string;
  /** 资源维护方模式：MANAGED / SYNC（仅 resource_type） */
  managedMode: "MANAGED" | "SYNC";
  /** 同步来源服务编码（managedMode=SYNC 时必填） */
  syncSourceService: string;
  /** 资源关联模式：NONE / EXCLUSIVE / SHARED（仅自定义 resource_type） */
  associationMode: "NONE" | "EXCLUSIVE" | "SHARED";
  /** 允许归属或引用的主资源类型编码列表（ASSOCIATION_PARENT） */
  associationParentTypeCodes: string[];
  /** 普通子权限白名单类型编码列表（SUB_PERM_CHILD，取消通配 *） */
  subPermChildTypeCodes: string[];
  /** 类型所有者角色 externalId（空串=新建走缺省引导角色/编辑不变更） */
  ownerRoleExternalId: string;
}

export function createEmptyTypeDefForm(
  typeKey: TypeKey | "" = ""
): TypeDefFormData {
  return {
    typeKey,
    typeCode: "",
    name: "",
    description: "",
    isSystem: false,
    sortOrder: 0,
    extra: "",
    managedMode: "MANAGED",
    syncSourceService: "",
    associationMode: "NONE",
    associationParentTypeCodes: [],
    subPermChildTypeCodes: [],
    ownerRoleExternalId: ""
  };
}

export const TYPE_KEY_OPTIONS = ALL_TYPE_KEYS.map(key => ({
  label: TYPE_KEY_LABEL[key],
  value: key
}));

export function isSystemPreset(row?: { isSystem?: boolean } | null): boolean {
  return !!row?.isSystem;
}

export type { TypeDefResp, TypeKey };
export { TYPE_KEY, TYPE_KEY_LABEL };
