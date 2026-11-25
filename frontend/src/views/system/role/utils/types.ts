import type {
  RoleResp,
  RoleTreeNode,
  RoleStatus,
  RoleTypeCode
} from "@/api/role-manage";
import { MANAGEABLE_ROLE_TYPES } from "@/api/role-manage";

/** 角色表单数据（新建/编辑共用） */
export interface RoleFormData {
  /** 角色类型编码（新建时必填，编辑时只读） */
  roleTypeCode: RoleTypeCode | "";
  /** 角色名称 */
  name: string;
  /** 外部标识（可空，用于与外部系统关联） */
  externalId: string;
  /** 父角色 ID（可空=顶层森林根，C2 后无类型虚拟根） */
  parentId: number | null;
  /** 状态：0=禁用，1=启用 */
  status: RoleStatus;
  /** 排序顺序 */
  sortOrder: number;
  /** 扩展属性 JSON（可空） */
  extra: string;
}

/** 新建默认表单 */
export function createEmptyRoleForm(
  roleTypeCode: RoleTypeCode = "BASIC_ROLE"
): RoleFormData {
  return {
    roleTypeCode,
    name: "",
    externalId: "",
    parentId: null,
    status: 1,
    sortOrder: 0,
    extra: ""
  };
}

/**
 * 角色管理页是否展示该类型节点（MANAGEABLE_ROLE_TYPES，T-PERM-043 后仅 BASIC_ROLE）；
 * ORG/POSITION 由能力写编排层随组织事实同事务维护、PERSONAL 类型保留但无同步自动生命周期，不归角色
 * 管理（归权限授予/用户详情）；
 * GROUP_ROLE 后端写入口已删除，存量节点不展示。
 */
export function isPageVisibleRoleType(roleTypeCode: string): boolean {
  return (MANAGEABLE_ROLE_TYPES as string[]).includes(roleTypeCode);
}

/** 节点是否为只读类型（ORG/POSITION 由能力写编排层同事务维护；PERSONAL 类型保留但无同步自动生命周期） */
export function isReadonlyRoleType(roleTypeCode: string): boolean {
  return (
    roleTypeCode === "ORG" ||
    roleTypeCode === "POSITION" ||
    roleTypeCode === "PERSONAL"
  );
}

export type { RoleResp, RoleTreeNode, RoleStatus, RoleTypeCode };
