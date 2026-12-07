import { ROLE_TYPE_CODE, type RoleTypeCode } from "@/api/role-manage";

/**
 * 用户详情面板「分配功能角色」候选类型（T-PERM-097 外评处置，2026-10-02）。
 * 仅功能角色类型 BASIC_ROLE/PERSONAL——勿套用角色管理页 MANAGEABLE_ROLE_TYPES
 * （仅 BASIC_ROLE，会误删 PERSONAL）。PERSONAL 保留可分配：手工创建入口已冻结
 * （T-ACCESS-170），存量个人角色的分配/展示/撤销不受影响。
 */
export const ASSIGNABLE_ROLE_TYPE_CODES: RoleTypeCode[] = [
  ROLE_TYPE_CODE.BASIC_ROLE,
  ROLE_TYPE_CODE.PERSONAL
];
