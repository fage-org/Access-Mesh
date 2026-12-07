import { PERMISSION_CODE } from "@/constants/access";

/**
 * 「业务域」页按钮权限码（perm 串）目录 —— 单一事实源 (SSOT)。
 *
 * ## 引用关系
 * - 路由 `meta.auths`：`router/modules/system.ts` 通过 `BIZ_DOMAIN_PERM_LIST` 派生
 * - 角色矩阵 mock：`mock/login.ts` 反向 import 本对象拼装 ROLE_PERM_MATRIX
 * - 各组件 v-if/computed：直接 `hasPerms(BIZ_DOMAIN_PERMS.XXX)`
 *
 * ## 权限锚点（对齐后端 BizDomainAppServiceImpl；T-ACCESS-169 已淘汰 domain-config）
 *
 * - `DOMAIN:VIEW`（资源类型 DOMAIN，独立）—— biz-domain **list/detail** 门禁（类型级）。
 * - `SYSTEM_CONFIG:MANAGE`（资源类型 SYSTEM_CONFIG，复用）—— biz-domain **create/update/remove** 门禁
 *   （含业务域分类声明与关联资源类型维护）。
 */
export const BIZ_DOMAIN_PERMS = {
  /** 查看业务域列表/详情（资源类型 DOMAIN，独立） */
  DOMAIN_VIEW: PERMISSION_CODE.DOMAIN_VIEW,
  /** 维护业务域及域分类（create/update/remove，复用 SYSTEM_CONFIG:MANAGE） */
  DOMAIN_MANAGE: PERMISSION_CODE.SYSTEM_CONFIG_MANAGE
} as const;

export type BizDomainPermKey = keyof typeof BIZ_DOMAIN_PERMS;
export type BizDomainPermValue = (typeof BIZ_DOMAIN_PERMS)[BizDomainPermKey];

/** 全部 perm 串清单（派生 + 去重），用于路由 `meta.auths`。 */
export const BIZ_DOMAIN_PERM_LIST: ReadonlyArray<BizDomainPermValue> =
  Array.from(new Set(Object.values(BIZ_DOMAIN_PERMS)));

/** 仅查看类 perm 串（mock 角色矩阵的最小集合）。 */
export const BIZ_DOMAIN_VIEW_PERMS: ReadonlyArray<BizDomainPermValue> = [
  BIZ_DOMAIN_PERMS.DOMAIN_VIEW
];
