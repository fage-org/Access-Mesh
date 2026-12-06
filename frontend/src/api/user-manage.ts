import { type OPERATION_CODE, SUBJECT_TYPE } from "@/constants/access";
/**
 * 用户与组织管理 API
 * 经 @/utils/http 使用 POST + JSON 调用 /api/access/**；Gateway 外部路径与服务路径一致。
 * 响应统一为后端 R<T> 信封（code=200 为成功），本层按 code 解包并抛错，对组件暴露裸数据。
 * 信封类型与 unwrap 工具函数共享自 `@/api/_envelope`。
 */
import { http } from "@/utils/http";
import type { PageResp } from "./role-manage";
import { type R, unwrap } from "./_envelope";

// ========== 类型定义 ==========

/** 组织树查询参数（对齐后端 OrgQuery，T-ADMIN-021 全字段落地：operationCode/treeConfigId/includePositions） */
export type OrgQuery = {
  /** 操作语义：VIEW=可视范围 / CREATE=新增用户挂载点（限默认树，禁止与 treeConfigId/includePositions 同传） */
  operationCode?: typeof OPERATION_CODE.VIEW | typeof OPERATION_CODE.CREATE;
  /** 组织树配置 ID；不传=默认树子树（多树租户下其他树须显式传 id） */
  treeConfigId?: number;
  orgName?: string;
  /** 后端条件必填：includePositions 未传或为 false 时必须传（后端按 orgType 分发 ORG:VIEW / ORG:VIEW_POSITION 门禁，缺省 10107；1=普通组织 / 2=岗位）；includePositions=true 时后端忽略本字段 */
  orgType?: number;
  /** true=组织+岗位一体树（岗位作为所属组织子节点；orgType 被忽略；岗位按 ORG:VIEW_POSITION 后端裁剪） */
  includePositions?: boolean;
  status?: number;
  parentOrgId?: number;
};

/** 组织树配置（对齐后端 OrgTreeConfigResp） */
export type OrgTreeConfig = {
  id: number;
  treeName: string;
  rootOrgId: number;
  isDefault: boolean;
};

/** 组织树节点（对齐后端 OrgResp） */
export type OrgTreeNode = {
  id: number;
  orgName: string;
  code: string;
  parentOrgId: number | null;
  parentOrgName?: string | null;
  orgType: number; // 1=组织、2=岗位（后端 Integer 线格式）
  status: number;
  sort: number;
  children: OrgTreeNode[];
};

export type UserItem = {
  id: number;
  username: string;
  name: string;
  phone: string | null;
  email: string | null;
  status: 0 | 1;
  orgs: {
    orgId: number;
    orgName: string;
    /** 后端为字符串线格式（type code），消费方按需转换 */
    orgType?: number;
    isPrimary: boolean;
  }[];
  createdAt: string;
};

/** 分页查询参数（对齐后端 UserPageReq，orgId 为子树成员过滤） */
export type UserPageQuery = {
  pageNum: number;
  pageSize: number;
  sort?: string;
  username?: string;
  name?: string;
  phone?: string;
  email?: string;
  status?: number;
  /** 按组织子树筛选成员 */
  orgId?: number;
};

export type UserRoleItem = {
  roleTypeCode: string;
  roleExternalId: string;
  roleName: string;
  roleTypeLabel: string;
  targetType: string;
  relationId: number | null;
  relationOrgName: string | null;
  validFrom: string | null;
  validTo: string | null;
};

/** 组织简要信息（对齐后端 OrgBrief，orgType 为数字线格式） */
export type OrgBrief = {
  orgId: number;
  orgName: string;
  orgType?: number;
  isPrimary: boolean;
};

/** 组织下的用户项（对齐后端 OrgUserItemResp） */
export type OrgUserItem = {
  userId: number;
  username: string;
  name: string;
  avatar?: string;
  isPrimary: boolean;
};

/** 创建用户响应（对齐后端 UserCreateResp——初始密码由后端生成，仅本次返回明文） */
export type CreateUserResult = {
  id: number;
  /** 系统生成的随机初始密码 */
  initialPassword: string;
};

// ========== 组织 CRUD 类型 ==========

/** 组织创建请求（对齐后端 OrgCreateReq） */
export type OrgCreateReq = {
  orgName: string;
  code: string;
  orgType: number;
  parentOrgId?: number | null;
  status?: number;
  sort?: number;
};

/**
 * 组织更新请求（对齐后端 OrgUpdateReq——无 orgType 字段，组织类型不可改；
 * 编辑表单应禁用类型选择）
 */
export type OrgUpdateReq = {
  id: number;
  orgName?: string;
  code?: string;
  parentOrgId?: number | null;
  status?: number;
  sort?: number;
};

/** 组织分页查询参数（orgType 必填——后端按其分发 VIEW/VIEW_POSITION 门禁，缺省 ORG_TYPE_REQUIRED） */
export type OrgPageQuery = {
  pageNum: number;
  pageSize: number;
  orgName?: string;
  orgType: number;
  status?: number;
  /** 按选中组织子树筛选（用于岗位 Tab） */
  orgId?: number;
};

/** 组织分页项（平铺；后端分页项即 OrgResp，父名随响应提供） */
export type OrgPageItem = {
  id: number;
  orgName: string;
  code: string;
  parentOrgId: number | null;
  parentOrgName?: string | null;
  orgType: number;
  status: number;
  sort: number;
};

// ========== 成员候选类型（member-candidates，T-FE-015 接入） ==========

/** 成员候选查询参数（对齐后端 MemberCandidatesReq） */
export type MemberCandidatesQuery = {
  /** 目标组织（岗位）ID，必填 */
  targetOrgId: number;
  pageNum?: number;
  pageSize?: number;
  keyword?: string;
};

/** 成员候选项（对齐后端 MemberCandidateItemResp；alreadyAssigned 后端恒 false，占用过滤由调用方本地完成） */
export type MemberCandidateItem = {
  id: number;
  username: string;
  name: string;
  avatar?: string;
  primaryOrgName?: string | null;
  alreadyAssigned: boolean;
};

// ========== API 函数 ==========

/** 获取可用组织树配置列表（POST /api/access/org-tree-config/page；按 hasNext 循环拉全——
 * 单页上限 200，只取首页会静默截断超页配置，2026-10-06 拍板对齐 loadAllRoles 范式） */
export const getOrgTreeConfigs = async (): Promise<OrgTreeConfig[]> => {
  const configs: OrgTreeConfig[] = [];
  let pageNum = 1;
  for (;;) {
    const res = await http.request<R<PageResp<OrgTreeConfig>>>(
      "post",
      "/api/access/org-tree-config/page",
      { data: { pageNum, pageSize: 200 } }
    );
    const page = unwrap(res);
    configs.push(...page.items);
    if (!page.hasNext) return configs;
    pageNum++;
  }
};

/** 获取组织树（POST /api/access/org/tree；T-ADMIN-021 起响应统一 {items:[...]} 包装，此处解包保持调用方数组契约） */
export const getOrgTree = async (params: OrgQuery): Promise<OrgTreeNode[]> => {
  const res = await http.request<R<{ items: OrgTreeNode[] }>>(
    "post",
    "/api/access/org/tree",
    { data: params }
  );
  return unwrap(res).items;
};

/** 获取用户分页列表（POST /api/access/user/page） */
export const getUserPage = async (
  params: UserPageQuery
): Promise<PageResp<UserItem>> => {
  const res = await http.request<R<PageResp<UserItem>>>(
    "post",
    "/api/access/user/page",
    { data: params }
  );
  return unwrap(res);
};

/** 创建用户（POST /api/access/user/create；orgId 非空时后端同事务一步入组，primaryOrg 缺省 true） */
export const createUser = async (data: {
  username: string;
  name: string;
  phone?: string;
  email?: string;
  /** 所属组织ID（可选；需属默认组织树） */
  orgId?: number;
}): Promise<CreateUserResult> => {
  const res = await http.request<R<CreateUserResult>>(
    "post",
    "/api/access/user/create",
    { data }
  );
  return unwrap(res);
};

/** 更新用户（POST /api/access/user/update；改己豁免仅限档案字段——T-PERM-067 收窄，status 变更不豁免） */
export const updateUser = async (data: {
  id: number;
  name?: string;
  phone?: string | null;
  email?: string | null;
  /** 显式清空标志（T-API-004）：true=对应字段清为 NULL；与新值同传后端 400 */
  phoneClear?: boolean;
  emailClear?: boolean;
}): Promise<void> => {
  unwrap(
    await http.request<R<void>>("post", "/api/access/user/update", { data })
  );
};

/** 删除用户（POST /api/access/user/delete，IdsReq 批量） */
export const deleteUser = async (ids: number[]): Promise<void> => {
  unwrap(
    await http.request<R<void>>("post", "/api/access/user/delete", {
      data: { ids }
    })
  );
};

// ========== /api/access/user-org API ==========

/** 查询用户所属组织（POST /api/access/user-org/list，IdReq.id=userId） */
export const getUserOrgs = async (userId: number): Promise<OrgBrief[]> => {
  const res = await http.request<R<{ items: OrgBrief[] }>>(
    "post",
    "/api/access/user-org/list",
    { data: { id: userId } }
  );
  // T-ADMIN-027：后端改 {items:[...]} 包装，此处解包保持调用方数组契约
  return unwrap(res).items;
};

/** 分配组织（POST /api/access/user-org/assign；普通组织 ORG:MANAGE_MEMBER / 岗位 ORG:ASSIGN_POSITION_USER） */
export const assignUserOrgs = async (data: {
  userId: number;
  orgIds: number[];
  primaryOrgId?: number;
}): Promise<void> => {
  unwrap(
    await http.request<R<void>>("post", "/api/access/user-org/assign", {
      data
    })
  );
};

/** 移除组织关联（POST /api/access/user-org/remove；默认树走 USER:UPDATE、非默认树走成员关系操作码） */
export const removeUserOrg = async (data: {
  userId: number;
  orgId: number;
}): Promise<void> => {
  unwrap(
    await http.request<R<void>>("post", "/api/access/user-org/remove", {
      data
    })
  );
};

/** 设置主组织（POST /api/access/user-org/set-primary；仅默认组织树内主归属） */
export const setPrimaryOrg = async (data: {
  userId: number;
  orgId: number;
}): Promise<void> => {
  unwrap(
    await http.request<R<void>>("post", "/api/access/user-org/set-primary", {
      data
    })
  );
};

// ========== 用户角色（admin 聚合读 + permission 域写；admin 侧写端点已随 T-ADMIN-024 退役） ==========

/** 获取用户角色列表（POST /api/access/user-role/view，全类型角色含 ORG/POSITION 投影） */
export const getUserRoles = async (userId: number): Promise<UserRoleItem[]> => {
  const res = await http.request<R<{ items: UserRoleItem[] }>>(
    "post",
    "/api/access/user-role/view",
    { data: { userId } }
  );
  return unwrap(res).items;
};

/**
 * 分配功能角色（POST /api/access/user-role/assign，items[] 批量、业务键标识；
 * T-ACCESS-042 起单命名空间 /api/access/**（原 permission 域 /perm 前缀形态退役）——与 bootstrap 映射注册及全部页面一致）。
 * 门禁 ROLE:MANAGE（目标角色实例）；domainCode 功能角色可空。
 */
export const assignRole = async (data: {
  userId: number;
  roleTypeCode: string;
  roleExternalId: string;
  validFrom?: string;
  validTo?: string;
}): Promise<void> => {
  unwrap(
    await http.request<R<void>>("post", "/api/access/user-role/assign", {
      data: {
        items: [
          {
            // 本地管理页用户为 LOCAL_USER 主体（user_type 种子：USER=外部人员 /
            // LOCAL_USER=本地访问主体，T-ORG-001 external_id=主体 ID 字符串化）
            subjectTypeCode: SUBJECT_TYPE.LOCAL_USER,
            subjectExternalId: String(data.userId),
            roleTypeCode: data.roleTypeCode,
            roleExternalId: data.roleExternalId,
            validFrom: data.validFrom,
            validTo: data.validTo
          }
        ]
      }
    })
  );
};

/** 回收后读取实际关系；成功信封可能包含被服务端跳过的无权项，不能据此推断已移除。 */
export const revokeRole = async (data: {
  userId: number;
  roleTypeCode: string;
  roleExternalId: string;
  relationId: number | null;
}): Promise<UserRoleItem[]> => {
  unwrap(
    await http.request<R<void>>("post", "/api/access/user-role/revoke", {
      data: {
        items: [
          {
            subjectTypeCode: SUBJECT_TYPE.LOCAL_USER,
            subjectExternalId: String(data.userId),
            roleTypeCode: data.roleTypeCode,
            roleExternalId: data.roleExternalId,
            relationId: data.relationId
          }
        ]
      }
    })
  );
  return getUserRoles(data.userId);
};

// ========== /api/access/org CRUD API ==========

/** 创建组织（POST /api/access/org/create；响应 data 为裸 Long——新组织 ID） */
export const createOrg = async (data: OrgCreateReq): Promise<number> => {
  const res = await http.request<R<number>>("post", "/api/access/org/create", {
    data
  });
  return unwrap(res);
};

/** 更新组织（POST /api/access/org/update，仅传变更字段；类型不可改） */
export const updateOrg = async (data: OrgUpdateReq): Promise<void> => {
  unwrap(
    await http.request<R<void>>("post", "/api/access/org/update", { data })
  );
};

/** 删除组织（POST /api/access/org/delete，IdReq） */
export const deleteOrg = async (id: number): Promise<void> => {
  unwrap(
    await http.request<R<void>>("post", "/api/access/org/delete", {
      data: { id }
    })
  );
};

/** 组织分页列表（POST /api/access/org/page，平铺不含 children） */
export const getOrgPage = async (
  params: OrgPageQuery
): Promise<PageResp<OrgPageItem>> => {
  const res = await http.request<R<PageResp<OrgPageItem>>>(
    "post",
    "/api/access/org/page",
    { data: params }
  );
  return unwrap(res);
};

// ========== /api/access/user 启停 & 重置密码 & 成员候选 ==========

/** 批量启用/停用用户（POST /api/access/user/enable，IdsReq + status；启停合一端点） */
export const enableUsers = async (data: {
  ids: number[];
  status: 0 | 1;
}): Promise<void> => {
  unwrap(
    await http.request<R<void>>("post", "/api/access/user/enable", {
      data
    })
  );
};

/** 重置用户密码（POST /api/access/user/reset-password；newPassword 可选（8-32 位），不传则系统生成；改己豁免） */
export const resetUserPassword = async (data: {
  userId: number;
  newPassword?: string;
}): Promise<{ newPassword: string }> => {
  const res = await http.request<R<{ newPassword: string }>>(
    "post",
    "/api/access/user/reset-password",
    { data }
  );
  return unwrap(res);
};

/**
 * 成员候选查询（POST /api/access/user/member-candidates；语义=默认树身份目录候选，
 * 区别于成员列表 /user/page。门禁与 user-org/assign 同权：普通组织 ORG:MANAGE_MEMBER、
 * 岗位 ORG:ASSIGN_POSITION_USER（按目标类型解析，T-ORG-003，无需 ORG:UPDATE）。
 * alreadyAssigned 后端恒 false——已在目标组织的过滤由调用方本地完成）
 */
export const getMemberCandidates = async (
  params: MemberCandidatesQuery
): Promise<PageResp<MemberCandidateItem>> => {
  const res = await http.request<R<PageResp<MemberCandidateItem>>>(
    "post",
    "/api/access/user/member-candidates",
    { data: params }
  );
  return unwrap(res);
};

// ========== /api/access/org/users 查询组织下用户 ==========

/** 组织下的用户（POST /api/access/org/users，IdReq.id=orgId） */
export const getOrgUsers = async (orgId: number): Promise<OrgUserItem[]> => {
  const res = await http.request<R<{ items: OrgUserItem[] }>>(
    "post",
    "/api/access/org/users",
    { data: { id: orgId } }
  );
  // T-ADMIN-027：后端改 {items:[...]} 包装，此处解包保持调用方数组契约
  return unwrap(res).items;
};
