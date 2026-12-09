/**
 * 资源与操作定义页表单类型与常量。
 *
 * 字段对齐后端 DTO（契约总册 access-service-api-contract.md §12.1）：
 * - 资源：ResourceCreateReq / ResourceUpdateReq / ResourceMoveReq
 * - 操作：OperationCreateReq / OperationUpdateReq（T-ACCESS-172 去位掩码：无位值/掩码字段，
 *   覆盖关系经 operation_implication 蕴含边表达，本页提供蕴含边查看与增删交互）
 */

/** 默认编码类型（schema resource_entity.code_type 默认 'default'） */
export const CODE_TYPE_DEFAULT = "default";

/** 资源状态选项（status：0=停用，1=启用） */
export const RESOURCE_STATUS_OPTIONS = [
  { label: "启用", value: 1 },
  { label: "停用", value: 0 }
] as const;

/** 资源新增/编辑表单数据 */
export type ResourceFormData = {
  resourceTypeCode: string;
  code: string;
  codeType: string;
  name: string;
  parentId: number | null;
  status: number;
  extra: string;
};

/** 操作权限新增/编辑表单数据（一行一操作，无位字段；仅名称可更新） */
export type OperationFormData = {
  resourceTypeCode: string;
  code: string;
  name: string;
};

/** 资源移动表单数据（即 ResourceMoveReq 请求体：业务键对定位，parent null=顶层） */
export type ResourceMoveFormData = {
  resource: {
    resourceTypeCode: string;
    code: string;
    codeType?: string | null;
  };
  parent: {
    resourceTypeCode: string;
    code: string;
    codeType?: string | null;
  } | null;
};

/** 资源表单空值工厂（新建用） */
export function createEmptyResourceForm(
  resourceTypeCode = "",
  parentId: number | null = null
): ResourceFormData {
  return {
    resourceTypeCode,
    code: "",
    codeType: CODE_TYPE_DEFAULT,
    name: "",
    parentId,
    status: 1,
    extra: ""
  };
}

/** 操作表单空值工厂（新建用） */
export function createEmptyOperationForm(
  resourceTypeCode = ""
): OperationFormData {
  return {
    resourceTypeCode,
    code: "",
    name: ""
  };
}

/** 蕴含边新增表单数据（parent 覆盖 implied，两端同类型有效操作） */
export type ImplicationFormData = {
  resourceTypeCode: string;
  parentOperationCode: string;
  impliedOperationCode: string;
};
