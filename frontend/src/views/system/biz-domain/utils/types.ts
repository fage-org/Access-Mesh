import type { BizDomainResp } from "@/api/biz-domain";

/** 业务域表单数据（新建/编辑共用）。
 *  code 为唯一键（uk_biz_domain），编辑只读——改它等于新建新域，与 type-def 稳定编码同口径。
 *  global 仅 create 态生效（T-PERM-046：true=全局域每租户仅一个；创建后不可变，edit 表单不展示开关）。
 *  classificationDeclared + resourceTypeCodes 取代旧 domain_config(CLASSIFY)（T-ACCESS-169）。 */
export interface BizDomainFormData {
  /** 业务域编码（新建必填，编辑只读——租户内唯一） */
  code: string;
  /** 业务域名称（必填） */
  name: string;
  /** 描述（可空） */
  description: string;
  /** 是否全局域（仅新建提交携带；编辑态恒不提交） */
  global: boolean;
  /** 是否显式声明分类范围（全局域 false=动态补集，true+空数组=显式空集） */
  classificationDeclared: boolean;
  /** 关联的资源类型编码列表 */
  resourceTypeCodes: string[];
}

/** 新建业务域默认表单 */
export function createEmptyBizDomainForm(): BizDomainFormData {
  return {
    code: "",
    name: "",
    description: "",
    global: false,
    classificationDeclared: false,
    resourceTypeCodes: []
  };
}

export type { BizDomainResp };
