/**
 * 类型定义 API
 * 经 @/utils/http 使用 POST + JSON 调用 /api/access/**；Gateway 外部路径与服务路径一致。
 * 响应统一为后端 R<T> 信封（code=200 为成功），本层按 code 解包并抛错，对组件暴露裸数据。
 *
 * 契约依据：docs/design/access-service-api-contract.md §13.1
 * 后端实现：access-service TypeDefinitionController + TypeDefinitionAppService
 */
import { http } from "@/utils/http";
import { type R, unwrap } from "./_envelope";
import type { PageResp, ItemsResp } from "./role-manage";

// ========== 类型种类常量（type_key 分组） ==========

export const TYPE_KEY = {
  USER_TYPE: "user_type",
  ROLE_TYPE: "role_type",
  RESOURCE_TYPE: "resource_type",
  GROUP_TYPE: "group_type"
} as const;

export type TypeKey = (typeof TYPE_KEY)[keyof typeof TYPE_KEY];

export const TYPE_KEY_LABEL: Record<string, string> = {
  user_type: "用户类型",
  role_type: "角色类型",
  resource_type: "资源类型",
  group_type: "分组类型"
};

export const ALL_TYPE_KEYS: TypeKey[] = [
  TYPE_KEY.USER_TYPE,
  TYPE_KEY.ROLE_TYPE,
  TYPE_KEY.RESOURCE_TYPE,
  TYPE_KEY.GROUP_TYPE
];

// ========== 类型定义 ==========

/** 类型定义响应（对齐后端 TypeDefinitionResp，T-ACCESS-169 结构化强类型列） */
export type TypeDefResp = {
  id: number;
  tenantId?: number;
  typeKey: string;
  typeCode: string;
  typeValue: number;
  name: string;
  description: string | null;
  isSystem: boolean;
  sortOrder: number;
  /** 纯展示或非安全扩展属性 JSON（可空） */
  extra: string | null;
  createdAt?: string;
  /** 资源维护方模式：MANAGED / SYNC */
  managedMode: string;
  /** 同步来源服务编码（managedMode=SYNC 时非空） */
  syncSourceService: string | null;
  /** 资源关联模式：NONE / EXCLUSIVE / SHARED */
  associationMode: string;
  /** 允许归属或引用的主资源类型编码列表（ASSOCIATION_PARENT） */
  associationParentTypeCodes: string[];
  /** 独立维护的普通子权限白名单类型编码列表（SUB_PERM_CHILD） */
  subPermChildTypeCodes: string[];
  /** 类型授权根所有者角色 ID（仅自定义 resource_type 可选携带） */
  grantOriginRoleId: number | null;
  /** 类型授权根所有者角色类型编码 */
  ownerRoleTypeCode: string | null;
  /** 类型授权根所有者角色外部 ID */
  ownerRoleExternalId: string | null;
};

export type TypeDefListQuery = {
  typeKey?: string | null;
  keyword?: string | null;
  pageNum?: number;
  pageSize?: number;
};

/** 类型定义创建请求（对齐后端 TypeCreateReq，T-ACCESS-169 强类型顶层字段） */
export type TypeDefCreateReq = {
  typeKey: string;
  typeCode?: string | null;
  name: string;
  description?: string | null;
  sortOrder?: number;
  extra?: string | null;
  ownerRoleTypeCode?: string;
  ownerRoleExternalId?: string;
  managedMode?: string | null;
  syncSourceService?: string | null;
  associationMode?: string | null;
  associationParentTypeCodes?: string[] | null;
  subPermChildTypeCodes?: string[] | null;
};

/** 类型定义更新请求（对齐后端 TypeUpdateReq，T-ACCESS-169 强类型顶层字段） */
export type TypeDefUpdateReq = {
  typeId: number;
  name?: string;
  description?: string | null;
  descriptionClear?: boolean;
  sortOrder?: number;
  extra?: string | null;
  /** 显式清空纯展示扩展属性 extra 为 null（与 extra 同传拒绝） */
  extraClear?: boolean;
  managedMode?: string | null;
  syncSourceService?: string | null;
  associationMode?: string | null;
  associationParentTypeCodes?: string[] | null;
  subPermChildTypeCodes?: string[] | null;
  ownerRoleTypeCode?: string | null;
  ownerRoleExternalId?: string | null;
};

// ========== API 函数 ==========

export const getTypeDefList = async (
  params: TypeDefListQuery
): Promise<PageResp<TypeDefResp>> => {
  const res = await http.request<R<PageResp<TypeDefResp>>>(
    "post",
    "/api/access/type-definition/list",
    { data: params }
  );
  return unwrap(res);
};

export const getTypeDefDetail = async (id: number): Promise<TypeDefResp> => {
  const res = await http.request<R<TypeDefResp>>(
    "post",
    "/api/access/type-definition/detail",
    { data: { id } }
  );
  return unwrap(res);
};

export const createTypeDef = async (
  data: TypeDefCreateReq
): Promise<TypeDefResp> => {
  const res = await http.request<R<TypeDefResp>>(
    "post",
    "/api/access/type-definition/create",
    { data }
  );
  return unwrap(res);
};

export const updateTypeDef = async (
  data: TypeDefUpdateReq
): Promise<TypeDefResp> => {
  const res = await http.request<R<TypeDefResp>>(
    "post",
    "/api/access/type-definition/update",
    { data }
  );
  return unwrap(res);
};

export const removeTypeDefs = async (ids: number[]): Promise<void> => {
  unwrap(
    await http.request<R<void>>("post", "/api/access/type-definition/remove", {
      data: { ids }
    })
  );
};

export { type PageResp, type ItemsResp };
