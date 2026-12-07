/**
 * 业务域 API
 * 经 @/utils/http 使用 POST + JSON 调用 /api/access/**；Gateway 外部路径与服务路径一致。
 *
 * 契约依据：docs/design/access-service-api-contract.md §14.1（T-ACCESS-169 淘汰 domain-config，
 * 分类声明与关联资源类型直接归属 biz-domain）
 * 后端实现：access-service BizDomainController + BizDomainAppServiceImpl
 */
import { http } from "@/utils/http";
import { type R, unwrap } from "./_envelope";
import type { PageResp } from "./role-manage";

// ========== 业务域定义 ==========

/** 业务域响应（对齐后端 BizDomainResp，T-ACCESS-169 新增 classificationDeclared 与 resourceTypeCodes） */
export type BizDomainResp = {
  id: number;
  tenantId?: number;
  code: string;
  name: string;
  description?: string | null;
  global: boolean;
  /** 是否已显式声明分类范围（全局域 true 且 resourceTypeCodes 为空 = 显式空集；false = 动态补集） */
  classificationDeclared: boolean;
  /** 已关联的资源类型编码列表（全大写排序） */
  resourceTypeCodes: string[];
  createdAt?: string;
};

export type BizDomainListQuery = {
  keyword?: string | null;
  pageNum?: number;
  pageSize?: number;
};

export type BizDomainCreateReq = {
  code: string;
  name: string;
  description?: string | null;
  global?: boolean;
  classificationDeclared?: boolean | null;
  resourceTypeCodes?: string[] | null;
};

export type BizDomainUpdateReq = {
  domainCode: string;
  name?: string | null;
  description?: string | null;
  classificationDeclared?: boolean | null;
  resourceTypeCodes?: string[] | null;
};

// ========== API 函数 ==========

export const getBizDomainList = async (
  params: BizDomainListQuery
): Promise<PageResp<BizDomainResp>> => {
  const res = await http.request<R<PageResp<BizDomainResp>>>(
    "post",
    "/api/access/biz-domain/list",
    { data: params }
  );
  return unwrap(res);
};

export const getBizDomainDetail = async (
  domainCode: string
): Promise<BizDomainResp | null> => {
  const res = await http.request<R<BizDomainResp | null>>(
    "post",
    "/api/access/biz-domain/detail",
    { data: { domainCode } }
  );
  return unwrap(res);
};

export const createBizDomain = async (
  data: BizDomainCreateReq
): Promise<BizDomainResp> => {
  const res = await http.request<R<BizDomainResp>>(
    "post",
    "/api/access/biz-domain/create",
    { data }
  );
  return unwrap(res);
};

export const updateBizDomain = async (
  data: BizDomainUpdateReq
): Promise<BizDomainResp> => {
  const res = await http.request<R<BizDomainResp>>(
    "post",
    "/api/access/biz-domain/update",
    { data }
  );
  return unwrap(res);
};

export const removeBizDomain = async (ids: number[]): Promise<void> => {
  const res = await http.request<R<void>>(
    "post",
    "/api/access/biz-domain/remove",
    {
      data: { ids }
    }
  );
  unwrap(res);
};
