import type { BatchDeleteResp } from "@/api/batch-delete";
/**
 * 资源与操作定义 API
 * 经 @/utils/http 使用 POST + JSON 调用 /api/access/**；Gateway 外部路径与服务路径一致。
 * 响应统一为后端 R<T> 信封（code=200 为成功），本层按 code 解包并抛错，对组件暴露裸数据。
 * 信封类型与 unwrap 工具函数共享自 `@/api/_envelope`；分页/列表包络复用 role-manage 定义。
 *
 * 契约依据：docs/design/access-service-api-contract.md §12.1
 * 后端实现：access-service ResourceController + OperationController
 *
 * T-PERM-028 收口（位字段部分已随 T-ACCESS-172 去位掩码退役）：
 * - detail/update/move/remove 均切业务键定位（resource: resourceTypeCode+code+codeType，
 *   codeType 缺省 default；operation: resourceTypeCode+code），不再接受内部 id。
 * - 操作覆盖关系经 operation_implication 蕴含边表达（implication/{list,add,remove}），
 *   操作定义响应携带直接出边 impliedOperationIds，传递闭包由引擎计算、响应不展开。
 * - update 支持 extraClear 显式清空 extra（JSON null 无法区分「未传」与「清空」）。
 */
import { http } from "@/utils/http";
import { type R, unwrap } from "./_envelope";
import type { ItemsResp, PageResp } from "./role-manage";

// ========== 业务键 ==========

/** 资源实体业务键（uk_resource_entity: tenant+resourceType+code+codeType） */
export type ResourceKey = {
  resourceTypeCode: string;
  code: string;
  /** 可选，缺省 "default" */
  codeType?: string | null;
};

export type ResourceAssociationOwnerResp = {
  resourceTypeCode: string;
  code: string;
  codeType: string;
  name: string;
  status: number;
};

export type ResourceAssociationDetailResp = {
  associationMode: string;
  associationOwner: ResourceAssociationOwnerResp | null;
  referencedTypeCodes: string[];
  exclusiveResourceCount: number;
  referencingResourceCount: number;
  sourceService: string | null;
};

export type ResourceAssociationCandidatesReq = {
  parentResource: ResourceKey;
  resourceTypeCode: string;
  pageNum?: number;
  pageSize?: number;
};

/** 操作权限业务键（uk_operation_permission_typed；全局操作概念已退役，resourceTypeCode 必填） */
export type OperationKey = {
  resourceTypeCode: string;
  code: string;
};

// ========== 资源实体 ==========

/** 资源实体响应（对齐后端 ResourceResp） */
export type ResourceResp = {
  id: number;
  tenantId: number;
  parentId: number | null;
  resourceTypeCode: string;
  resourceTypeName: string | null;
  code: string;
  codeType: string;
  name: string;
  path: string | null;
  status: number;
  extra: string | null;
  createdAt: string;
  updatedAt: string;
};

/** 资源树节点（对齐后端 ResourceTreeResp.ResourceTreeNode） */
export type ResourceTreeNode = {
  id: number;
  parentId: number | null;
  resourceTypeCode: string;
  code: string;
  codeType: string;
  name: string;
  path: string | null;
  status: number;
  children: ResourceTreeNode[] | null;
  associationMode?: string;
  associationOwner?: ResourceAssociationOwnerResp | null;
};

export const getResourceAssociationCandidates = async (
  data: ResourceAssociationCandidatesReq
): Promise<PageResp<ResourceResp>> => {
  const result = await http.request<R<PageResp<ResourceResp>>>(
    "post",
    "/api/access/resource-entity/association-candidates",
    { data }
  );
  return unwrap(result);
};

export const getResourceAssociationDetail = async (
  data: ResourceKey
): Promise<ResourceAssociationDetailResp> => {
  const result = await http.request<R<ResourceAssociationDetailResp>>(
    "post",
    "/api/access/resource-entity/association-detail",
    { data }
  );
  return unwrap(result);
};

/** 资源树响应（对齐后端 ResourceTreeResp，单 root 包裹） */
export type ResourceTreeResp = {
  root: ResourceTreeNode | null;
};

/** 资源树查询参数（对齐 ResourceTreeReq） */
export type ResourceTreeQuery = {
  enabledOnly?: boolean;
  resourceTypeCode?: string | null;
  domainCode?: string | null;
};

/** 资源列表查询参数（对齐 ResourceListReq；本页以树为主不消费，保留对齐契约） */
export type ResourceListQuery = {
  resourceTypeCode?: string | null;
  domainCode?: string | null;
  pageNum?: number;
  pageSize?: number;
  sort?: string | null;
};

/** 资源创建请求（对齐 ResourceCreateReq） */
export type ResourceCreateReq = {
  parentId?: number | null;
  /** 可选父资源业务键；同 parentId 定位现有父资源，类型须同源。 */
  parentResourceTypeCode?: string | null;
  parentResourceCode?: string | null;
  parentCodeType?: string | null;
  parentDomainCode?: string | null;
  resourceTypeCode: string;
  code: string;
  codeType?: string | null;
  name: string;
  path?: string | null;
  status?: number;
  extra?: string | null;
};

/** 资源更新请求（对齐 ResourceUpdateReq；业务键定位 + 可编辑字段） */
export type ResourceUpdateReq = {
  resourceTypeCode: string;
  code: string;
  codeType?: string | null;
  name?: string;
  path?: string | null;
  status?: number;
  extra?: string | null;
  /** true=清空 extra 为 null（JSON null 无法区分「未传」与「清空」）；T-API-004 起与 extra 同传后端 400 拒绝 */
  extraClear?: boolean;
};

/** 资源移动请求（对齐 ResourceMoveReq；parent null=移动到顶层） */
export type ResourceMoveReq = {
  resource: ResourceKey;
  parent: ResourceKey | null;
};

// ========== 操作权限 ==========

/** 操作权限响应（对齐后端 OperationPermissionResp；T-ACCESS-172 去位掩码——
 *  覆盖关系经 operation_implication 蕴含边表达，响应携带直接出边操作 ID） */
export type OperationPermissionResp = {
  id: number;
  tenantId: number;
  /** 资源类型编码（全局操作概念已退役，恒非空） */
  resourceTypeCode: string;
  resourceTypeName: string | null;
  code: string;
  name: string;
  /** 本操作直接覆盖的操作 ID 集合（蕴含边出边，无出边为空数组）；传递覆盖由引擎按闭包计算，响应不展开 */
  impliedOperationIds: number[];
  createdAt: string;
  updatedAt: string;
};

/** 操作权限列表查询参数（对齐 OperationListReq；无分页；全局操作概念已退役，操作定义按类型返回；
 *  domainCode 死参数已随 T-PERM-040 删除——后端从未实现过滤、零调用方） */
export type OperationListQuery = {
  resourceTypeCode?: string | null;
};

/** 操作权限创建请求（对齐 OperationCreateReq；位字段已随去位掩码退役） */
export type OperationCreateReq = {
  resourceTypeCode: string;
  code: string;
  name: string;
};

/** 操作权限更新请求（对齐 OperationUpdateReq；业务键定位，code/resourceType 不可改且必填，仅名称可更新） */
export type OperationUpdateReq = {
  resourceTypeCode: string;
  code: string;
  name?: string;
};

// ========== 操作蕴含边（operation_implication，T-ACCESS-172 / T-ACCESS-174 前端接线） ==========

/** 操作蕴含边响应（对齐后端 OperationImplicationResp）：parent 覆盖 implied，同类型有效操作 */
export type OperationImplicationResp = {
  id: number;
  resourceTypeCode: string;
  parentOperationId: number;
  parentOperationCode: string;
  impliedOperationId: number;
  impliedOperationCode: string;
  createdAt: string;
};

/** 蕴含边写入请求（add/remove 同构；两端为同租户同 resourceType 的有效操作编码） */
export type OperationImplicationReq = {
  resourceTypeCode: string;
  parentOperationCode: string;
  impliedOperationCode: string;
};

/** 蕴含边链路错误码（契约总册 §12.1） */
export const OPERATION_IMPLICATION_ERROR_CODE = {
  /** 类型不存在 */
  TYPE_CODE_NOT_FOUND: 20021,
  /** 任一端操作不存在 */
  OPERATION_NOT_FOUND: 20005,
  /** 自环、双向互相覆盖或任何会闭合有向环的边 */
  OPERATION_IMPLICATION_CYCLE: 20083,
  /** 同向边已存在 */
  OPERATION_IMPLICATION_DUPLICATE: 20084
} as const;

export const OPERATION_IMPLICATION_ERROR_MESSAGES: Readonly<
  Record<number, string>
> = {
  [OPERATION_IMPLICATION_ERROR_CODE.TYPE_CODE_NOT_FOUND]:
    "资源类型不存在，请刷新后重试",
  [OPERATION_IMPLICATION_ERROR_CODE.OPERATION_NOT_FOUND]:
    "操作不存在，请刷新后重试",
  [OPERATION_IMPLICATION_ERROR_CODE.OPERATION_IMPLICATION_CYCLE]:
    "该蕴含边会形成覆盖环（含自环或双向互相覆盖），禁止添加",
  [OPERATION_IMPLICATION_ERROR_CODE.OPERATION_IMPLICATION_DUPLICATE]:
    "该覆盖关系已存在"
};

// ========== API 函数 ==========

/** 查询资源树（POST /api/access/resource-entity/tree）。
 *  后端返回 ItemsResp<ResourceTreeResp>，每个 item.root 为一棵树的根；
 *  按 resourceTypeCode 过滤后，顶层资源各自作为 root 返回（森林）。 */
export const getResourceTree = async (
  params: ResourceTreeQuery
): Promise<ItemsResp<ResourceTreeResp>> => {
  const res = await http.request<R<ItemsResp<ResourceTreeResp>>>(
    "post",
    "/api/access/resource-entity/tree",
    { data: params }
  );
  return unwrap(res);
};

/** 查询资源列表（POST /api/access/resource-entity/list，分页）。
 *  本页以树为主不消费，保留对齐契约。 */
export const getResourceList = async (
  params: ResourceListQuery
): Promise<PageResp<ResourceResp>> => {
  const res = await http.request<R<PageResp<ResourceResp>>>(
    "post",
    "/api/access/resource-entity/list",
    { data: params }
  );
  return unwrap(res);
};

/** 查询资源详情（POST /api/access/resource-entity/detail，业务键定位）。 */
export const getResourceDetail = async (
  key: ResourceKey
): Promise<ResourceResp> => {
  const res = await http.request<R<ResourceResp>>(
    "post",
    "/api/access/resource-entity/detail",
    { data: key }
  );
  return unwrap(res);
};

/** 创建资源（POST /api/access/resource-entity/create） */
export const createResource = async (
  data: ResourceCreateReq
): Promise<ResourceResp> => {
  const res = await http.request<R<ResourceResp>>(
    "post",
    "/api/access/resource-entity/create",
    { data }
  );
  return unwrap(res);
};

/** 更新资源（POST /api/access/resource-entity/update，业务键定位）。 */
export const updateResource = async (
  data: ResourceUpdateReq
): Promise<ResourceResp> => {
  const res = await http.request<R<ResourceResp>>(
    "post",
    "/api/access/resource-entity/update",
    { data }
  );
  return unwrap(res);
};

/** 移动资源（POST /api/access/resource-entity/move，业务键对定位）。
 *  parent 为 null 表示移动到顶层。 */
export const moveResource = async (data: ResourceMoveReq): Promise<void> => {
  unwrap(
    await http.request<R<void>>("post", "/api/access/resource-entity/move", {
      data
    })
  );
};

/** 删除资源，支持批量（POST /api/access/resource-entity/remove，业务键集合）。 */
export const removeResources = async (
  keys: ResourceKey[]
): Promise<BatchDeleteResp<ResourceKey>> => {
  return unwrap(
    await http.request<R<BatchDeleteResp<ResourceKey>>>(
      "post",
      "/api/access/resource-entity/remove",
      {
        data: { items: keys }
      }
    )
  );
};

/** 查询操作权限列表（POST /api/access/operation-permission/list）。
 *  后端返回 ItemsResp（无分页），前端本地处理。 */
export const getOperationList = async (
  params: OperationListQuery
): Promise<ItemsResp<OperationPermissionResp>> => {
  const res = await http.request<R<ItemsResp<OperationPermissionResp>>>(
    "post",
    "/api/access/operation-permission/list",
    { data: params }
  );
  return unwrap(res);
};

/** 查询操作权限详情（POST /api/access/operation-permission/detail，业务键定位）。
 *  resourceTypeCode 必填（全局操作概念已退役）。 */
export const getOperationDetail = async (
  key: OperationKey
): Promise<OperationPermissionResp> => {
  const res = await http.request<R<OperationPermissionResp>>(
    "post",
    "/api/access/operation-permission/detail",
    { data: key }
  );
  return unwrap(res);
};

/** 创建操作权限（POST /api/access/operation-permission/create） */
export const createOperation = async (
  data: OperationCreateReq
): Promise<OperationPermissionResp> => {
  const res = await http.request<R<OperationPermissionResp>>(
    "post",
    "/api/access/operation-permission/create",
    { data }
  );
  return unwrap(res);
};

/** 更新操作权限（POST /api/access/operation-permission/update，业务键定位）。 */
export const updateOperation = async (
  data: OperationUpdateReq
): Promise<OperationPermissionResp> => {
  const res = await http.request<R<OperationPermissionResp>>(
    "post",
    "/api/access/operation-permission/update",
    { data }
  );
  return unwrap(res);
};

/** 删除操作权限，支持批量（POST /api/access/operation-permission/remove，业务键集合）。 */
export const removeOperations = async (keys: OperationKey[]): Promise<void> => {
  unwrap(
    await http.request<R<void>>(
      "post",
      "/api/access/operation-permission/remove",
      { data: { items: keys } }
    )
  );
};

// ========== 操作蕴含边 API（T-ACCESS-174 前端接线，契约总册 §12.1） ==========

/** 查询操作蕴含边（POST /api/access/operation-permission/implication/list）。
 *  resourceTypeCode 缺省=租户全量；指定但类型不存在=空列表（fail-closed）。 */
export const listImplications = async (
  params: OperationListQuery
): Promise<ItemsResp<OperationImplicationResp>> => {
  const res = await http.request<R<ItemsResp<OperationImplicationResp>>>(
    "post",
    "/api/access/operation-permission/implication/list",
    { data: params }
  );
  return unwrap(res);
};

/** 新增操作蕴含边（POST /api/access/operation-permission/implication/add）。
 *  自环/双向互相覆盖/传递成环 20083，重复边 20084；写入口持 RESOURCE_ENTITY 锁串行。 */
export const addImplication = async (
  data: OperationImplicationReq
): Promise<OperationImplicationResp> => {
  const res = await http.request<R<OperationImplicationResp>>(
    "post",
    "/api/access/operation-permission/implication/add",
    { data }
  );
  return unwrap(res);
};

/** 移除操作蕴含边（POST /api/access/operation-permission/implication/remove）。
 *  边不存在时静默返回（幂等）。 */
export const removeImplication = async (
  data: OperationImplicationReq
): Promise<void> => {
  unwrap(
    await http.request<R<void>>(
      "post",
      "/api/access/operation-permission/implication/remove",
      { data }
    )
  );
};

export { type PageResp, type ItemsResp };
