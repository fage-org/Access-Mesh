/**
 * 冲突规则页表单类型与常量。
 *
 * 字段对齐后端 DTO（api-contract.md §5.6）：
 * - ConflictRuleReq / ConflictRuleUpdateReq / ConflictRuleDetectReq
 * - conflictType: ROLE_MUTEX（角色互斥）/ PERM_MUTEX（权限互斥）
 * - ROLE_MUTEX 字段集：firstAbstractRoleId + secondAbstractRoleId
 * - PERM_MUTEX 字段集：firstOperationPermissionId + secondOperationPermissionId + resourceTypeValue
 *
 * resourceTypeValue 为 type_definition 表 type_key='resource_type' 的 type_value（数值），
 * 非 resourceTypeCode（字符串）。前端通过 getTypeDefList 建立映射（设计 §Q1）。
 */

import { CONFLICT_TYPE, type ConflictTypeCode } from "@/api/conflict-rule";

/** 冲突类型选项（下拉用） */
export const CONFLICT_TYPE_OPTIONS = [
  { label: "角色互斥", value: CONFLICT_TYPE.ROLE_MUTEX },
  { label: "权限互斥", value: CONFLICT_TYPE.PERM_MUTEX }
] as const;

/** 冲突规则新增/编辑表单数据 */
export type ConflictFormData = {
  conflictType: ConflictTypeCode;
  /** ROLE_MUTEX：第一个角色 ID */
  firstAbstractRoleId: number | null;
  /** ROLE_MUTEX：第二个角色 ID */
  secondAbstractRoleId: number | null;
  /** PERM_MUTEX：第一个操作权限 ID */
  firstOperationPermissionId: number | null;
  /** PERM_MUTEX：第二个操作权限 ID */
  secondOperationPermissionId: number | null;
  /** PERM_MUTEX：资源类型值（type_definition.type_value；留空时服务端按两端操作所属类型自动推导，
   *  两端操作必须同属一个资源类型，跨类型提交会被后端 20027 拒绝） */
  resourceTypeValue: number | null;
  description: string;
};

/** 冲突规则表单空值工厂（新建用，默认 ROLE_MUTEX） */
export function createEmptyConflictForm(): ConflictFormData {
  return {
    conflictType: CONFLICT_TYPE.ROLE_MUTEX,
    firstAbstractRoleId: null,
    secondAbstractRoleId: null,
    firstOperationPermissionId: null,
    secondOperationPermissionId: null,
    resourceTypeValue: null,
    description: ""
  };
}

// ========== PERM_MUTEX 资源类型 × 操作候选过滤（T-ACCESS-175 口径） ==========

/** 操作权限选项（表单/检测对话框选择器用；全局操作概念已退役，操作必属某类型） */
export type ConflictOperationOption = {
  id: number;
  name: string;
  code: string;
  resourceTypeCode: string | null;
};

/** 资源类型选项（type_definition type_key=resource_type：typeValue 数值主键 / typeCode 编码） */
export type ConflictResourceTypeOption = {
  typeValue: number;
  typeCode: string;
  name: string;
};

/**
 * 按已选资源类型过滤操作候选（T-ACCESS-175：PERM_MUTEX 两端操作必须同属一个资源类型，
 * 已选资源类型时操作候选收窄为该类型；未选时展示全部类型供先选操作并由操作自动推导类型）。
 */
export function operationsForTypeValue(
  operations: ConflictOperationOption[],
  typeOptions: ConflictResourceTypeOption[],
  typeValue: number | null
): ConflictOperationOption[] {
  if (typeValue == null) return operations;
  const typeCode = typeOptions.find(t => t.typeValue === typeValue)?.typeCode;
  if (typeCode == null) return [];
  return operations.filter(op => op.resourceTypeCode === typeCode);
}

/**
 * 根据操作 ID 推导其所属资源类型的 typeValue（供先选操作后自动同步资源类型）。
 */
export function resourceTypeValueOfOperation(
  operations: ConflictOperationOption[],
  typeOptions: ConflictResourceTypeOption[],
  operationId: number | null
): number | null {
  if (operationId == null) return null;
  const op = operations.find(o => o.id === operationId);
  if (!op?.resourceTypeCode) return null;
  return (
    typeOptions.find(t => t.typeCode === op.resourceTypeCode)?.typeValue ?? null
  );
}

/**
 * 类型切换后不再属于候选集的已选操作 id（须清空，避免提交被 20027 整批拒绝）。
 */
export function staleOperationIdsOf(
  selectedIds: Array<number | null>,
  allowed: ConflictOperationOption[]
): number[] {
  const allowedIds = new Set(allowed.map(op => op.id));
  return selectedIds.filter(
    (id): id is number => id != null && !allowedIds.has(id)
  );
}
