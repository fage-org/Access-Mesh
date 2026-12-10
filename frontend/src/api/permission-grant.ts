/**
 * 权限授予 API（4.1 权限授予页 v3，T-FE-036）
 * 经 @/utils/http 使用 POST + JSON 调用 /api/access/**；Gateway 外部路径与服务路径一致。
 * 响应统一为后端 R<T> 信封（code=200 为成功），本层按 code 解包并抛错，对组件暴露裸数据。
 * 信封类型与 unwrap 工具函数共享自 `@/api/_envelope`；列表包络复用 role-manage 定义。
 *
 * 契约依据：docs/design/access-service-api-contract.md §11.1 / §11.2 / §11.3 / §11.4
 * 后端实现：access-service PermissionGrantController + PermissionGrantAppServiceImpl
 *
 * T-PERM-034 已实现的契约要点：
 * - `RolePermissionItem` 统一返回 15 字段（T-ACCESS-175 增 `inlineCondition`）；list 支持 resourceTypeCode/includeChildren。
 * - `apply-grant-plan` 是授权页面唯一写入口（记录级 creates/updates/removes，
 *   单事务原子 + 受影响行数断言；无幂等表/clientRequestId，第十四轮收窄），
 *   旧写端点 save/revoke/children/add-child/remove-child 已删除（网关 403——注册清单外拦截，请求不达后端；§11.2 端点退役收口）。
 * - 授权版本乐观并发控制（T-ACCESS-171，契约 §11.2/§11.4）：list 与 apply-grant-plan 响应携带
 *   角色 `grantVersion`（与条目取自同一快照），提交时以 `expectedGrantVersion` 原样回传；
 *   版本不一致返回 20082，服务端一行不落。
 * - T-ACCESS-174：preview-grant-plan 内层解耦为 GrantPlanPreviewRequest（无版本字段）并增补
 *   生效集合段（effective/effectiveTotal/effectiveTruncated）；grantedBits 已随 T-ACCESS-172
 *   去位掩码退役（一行一个操作），生效操作集合与来源链由后端单一权威计算。
 */
import { http } from "@/utils/http";
import { type R, unwrap } from "./_envelope";
import type { ItemsResp } from "./role-manage";

// ========== 常量 ==========

/** 授权范围模式（对齐 ScopeModeSupport.fromScopeAll；授予侧仅 INSTANCE/ALL 两态合法） */
export const GRANT_SCOPE_MODE = {
  INSTANCE: "INSTANCE",
  ALL: "ALL"
} as const;

export type GrantScopeMode =
  (typeof GRANT_SCOPE_MODE)[keyof typeof GRANT_SCOPE_MODE];

/** 授权来源（对齐 access-service GrantSource 枚举；INHERITED 为查询时克隆、不落库不返回） */
export const GRANT_SOURCE = {
  MANUAL: "MANUAL",
  AUTO_DEP: "AUTO_DEP",
  /** 🔧 T-PERM-062：类型授权根种子（类型生命周期维护，授权页只读） */
  AUTHORITY_ROOT: "AUTHORITY_ROOT",
  BOOTSTRAP_SEED: "BOOTSTRAP_SEED"
} as const;

export type GrantSource = (typeof GRANT_SOURCE)[keyof typeof GRANT_SOURCE];

/**
 * apply-grant-plan 链路错误码（api-contract §11.4 错误码枚举，第十四轮精简；
 * 20037/20039 已砍）。用于页面错误提示映射（DoD-1）。
 */
export const GRANT_ERROR_CODE = {
  ROLE_NOT_FOUND: 20001,
  ROLE_DISABLED: 20003,
  RESOURCE_NOT_FOUND: 20004,
  OPERATION_NOT_FOUND: 20005,
  CONDITION_NOT_FOUND: 20006,
  RESOURCE_TYPE_NOT_FOUND: 20007,
  PARENT_PERMISSION_NOT_FOUND: 20009,
  PARENT_PERMISSION_NOT_TOP_LEVEL: 20010,
  SUB_PERMISSION_RESOURCE_TYPE_NOT_ALLOWED: 20011,
  RESOURCE_CODE_REQUIRED: 20012,
  DIRECT_PERMISSION_CONFLICT: 20033,
  AUTO_DEP_READONLY: 20034,
  PERMISSION_NOT_FOUND: 20036,
  GRANT_CANNOT_DELEGATE: 20040,
  /** 🔧 T-PERM-041：条件权限不可转授（conditionCode != null 时 canGrant 必须 false） */
  CONDITIONAL_PERMISSION_CANNOT_DELEGATE: 20041,
  /** 🔧 T-FE-040 v3.1：条件已停用（主权限 conditionCode 新写入或变更时必须 enabled=true，api-contract §11.4 20042） */
  CONDITION_DISABLED: 20042,
  /** 🔧 T-FE-040 v3.1：子权限属性系统不变量（conditionCode 必须 null、canGrant 必须 false；子权限 update 不支持），错误优先级先于 20041/20042（api-contract §11.4 20043） */
  SUB_PERMISSION_ATTRIBUTE_NOT_ALLOWED: 20043,
  /** 🔧 T-PERM-062：授权根种子行只读（updates/removes/挂子权限拒绝；随类型生命周期维护） */
  AUTHORITY_ROOT_READONLY: 20061,
  BOOTSTRAP_SEED_READONLY: 20074,
  /** 🔧 T-ACCESS-171：授权版本冲突——他人已先提交，本次计划一行未落（契约 §11.4） */
  GRANT_VERSION_CONFLICT: 20082
} as const;

export const GRANT_SOURCE_LABELS: Readonly<Record<string, string>> = {
  MANUAL: "直接授权",
  AUTO_DEP: "自动补全",
  AUTHORITY_ROOT: "授权根",
  BOOTSTRAP_SEED: "平台种子"
};

export const GRANT_SOURCE_READONLY_HINTS: Readonly<Record<string, string>> = {
  AUTO_DEP: "由资源依赖自动补全，只读不可修改或删除",
  AUTHORITY_ROOT: "类型授权根种子，随类型生命周期维护，只读不可修改或删除",
  BOOTSTRAP_SEED: "平台初始化种子，只读不可修改或删除"
};

export type GrantErrorCode =
  (typeof GRANT_ERROR_CODE)[keyof typeof GRANT_ERROR_CODE];

/** 错误码 → 页面提示文案（DoD-1：20033/20034/20036/20011/20040 + 任务卡 20009/20010） */
export const GRANT_ERROR_MESSAGES: Readonly<Record<number, string>> = {
  [GRANT_ERROR_CODE.BOOTSTRAP_SEED_READONLY]:
    "平台初始化种子只读，不可修改或删除",
  [GRANT_ERROR_CODE.ROLE_NOT_FOUND]: "目标角色不存在，请刷新后重试",
  [GRANT_ERROR_CODE.ROLE_DISABLED]: "目标角色已停用，无法授权",
  [GRANT_ERROR_CODE.RESOURCE_NOT_FOUND]: "目标资源不存在，请刷新后重试",
  [GRANT_ERROR_CODE.OPERATION_NOT_FOUND]: "目标操作权限不存在，请刷新后重试",
  [GRANT_ERROR_CODE.CONDITION_NOT_FOUND]: "目标权限条件不存在，请刷新后重试",
  [GRANT_ERROR_CODE.RESOURCE_TYPE_NOT_FOUND]: "资源类型不存在，请刷新后重试",
  [GRANT_ERROR_CODE.PARENT_PERMISSION_NOT_FOUND]: "父权限不存在，请刷新后重试",
  [GRANT_ERROR_CODE.PARENT_PERMISSION_NOT_TOP_LEVEL]:
    "父权限不是主权限，不能挂载子权限",
  [GRANT_ERROR_CODE.SUB_PERMISSION_RESOURCE_TYPE_NOT_ALLOWED]:
    "该资源类型不允许作为子权限（SUB_PERM 配置不允许）",
  [GRANT_ERROR_CODE.RESOURCE_CODE_REQUIRED]: "实例范围授权缺少资源编码",
  [GRANT_ERROR_CODE.DIRECT_PERMISSION_CONFLICT]:
    "同一资源与操作已存在直接授权，请编辑已有授权",
  [GRANT_ERROR_CODE.AUTO_DEP_READONLY]: "自动补全记录只读，不可修改或删除",
  [GRANT_ERROR_CODE.PERMISSION_NOT_FOUND]:
    "目标记录不存在或已被修改，请刷新页面确认当前状态",
  [GRANT_ERROR_CODE.GRANT_CANNOT_DELEGATE]:
    "当前账号无权转授该权限（授权传递校验未通过）",
  [GRANT_ERROR_CODE.CONDITIONAL_PERMISSION_CANNOT_DELEGATE]:
    "条件权限不可转授：带条件的权限不能设置可再授予，请先清除条件后重试",
  [GRANT_ERROR_CODE.CONDITION_DISABLED]:
    "该权限条件已停用，请重新选择启用中的条件后重试",
  [GRANT_ERROR_CODE.SUB_PERMISSION_ATTRIBUTE_NOT_ALLOWED]:
    "子权限不承载条件与再授予属性（系统不变量），仅可删除，请修正后重试",
  [GRANT_ERROR_CODE.AUTHORITY_ROOT_READONLY]:
    "授权根种子行只读（随类型生命周期维护：创建类型/追加操作补种、所有者变更迁移、类型删除清理），不可在授权页修改或删除",
  [GRANT_ERROR_CODE.GRANT_VERSION_CONFLICT]:
    "该角色的授权已被他人修改，请刷新后重新保存"
};

// ========== 类型定义 ==========

/**
 * 角色权限配置项（对齐后端 RolePermissionItemResp）。
 * grantSource/createdAt/childCount 已由权限中心列表与提交结果统一返回；
 * grantedBits 已随 T-ACCESS-172 去位掩码退役（一行一个操作，operationCode 恒有值）。
 */
export type RolePermissionItem = {
  /** 记录 id（持久化行键，update/remove 按 id） */
  id: number;
  /** 资源类型码 */
  resourceTypeCode: string;
  /** 资源实例码（scopeMode=ALL 时为 null） */
  resourceCode: string | null;
  /** 资源码类型（scopeMode=ALL 时为 null） */
  codeType: string | null;
  /** 资源名（展示用；scopeMode=ALL 时为 null） */
  resourceName: string | null;
  /** 操作码；契约 §11.2 MANUAL 一行一操作恒有值（T-FE-018 收紧，不再容 null） */
  operationCode: string;
  /** 授予的操作 ID（operation_permission.id，T-ACCESS-172 取代 grantedBits） */
  operationPermissionId: number;
  /** 是否可再授予 */
  canGrant: boolean;
  /** 条件码；无条件或内联条件绑定为 null（T-ACCESS-175：inlineCondition 与 conditionCode 互斥，
   *  inlineCondition 非空 = 该行最终条件为该内联表达式） */
  conditionCode: string | null;
  /** 内联条件表达式（规范化后的 CEL，T-ACCESS-175 随授权行存储；null=未绑定内联条件） */
  inlineCondition: string | null;
  /** 范围模式 INSTANCE / ALL */
  scopeMode: GrantScopeMode;
  /** 父权限 id；主权限为 null */
  dependOn: number | null;
  /** 授权来源 MANUAL / AUTO_DEP / AUTHORITY_ROOT（授权根种子，只读） */
  grantSource: GrantSource;
  /** 创建时间，ISO-8601 无时区（如 2026-04-20T10:30:00） */
  createdAt: string;
  /** 直接子权限数（depend_on = 本 id，不含孙代） */
  childCount: number;
};

/** 角色权限配置查询请求（对齐 RolePermissionListReq + T-PERM-034 includeChildren + T-PERM-040 resourceTypeCode） */
export type RolePermissionListReq = {
  /** 可省略或 null：仅校验域存在性，不按域过滤（P1-1）；授权页恒传 null */
  domainCode?: string | null;
  roleTypeCode: string;
  roleExternalId: string;
  /**
   * 可选，默认不传；🔧 T-PERM-040 单类型矩阵上下文：
   * 按资源类型过滤主权限（dependOn==null 且 resource_type 匹配）。
   * 授权矩阵调用必填（矩阵一次只呈现一个类型）；null/缺省 = 不过滤（兼容既有调用方）。
   * includeChildren=true 时返回该类型主权限及其全部子权限，子权限按 depend_on 挂父返回
   * （子权限自身可跨类型，不能按子记录自身类型过滤）。
   */
  resourceTypeCode?: string | null;
  /** 可选，默认 true 兼容现行为；false 时只返回主权限（dependOn==null） */
  includeChildren?: boolean;
};

/**
 * 授权页内联条件定义（T-ACCESS-175）：CEL 表达式随 apply-grant-plan 同事务写在授权行上，
 * 1:1 属于其授权记录、随行消亡（不可被 conditionCode 显式引用/共享）；门禁随授权入口
 * ROLE:MANAGE 携带。表达式由服务端校验并派生 gatewayEvaluable，客户端不可指定可下发位。
 */
export type InlineConditionDef = {
  /** CEL 条件表达式（结果须为 bool；服务端 check-expression 同口径校验） */
  expression: string;
};

/**
 * 授权记录键（apply-grant-plan creates 的 key / children 项）。
 * 跨字段约束：scopeMode=INSTANCE -> resourceCode/codeType 必填；scopeMode=ALL -> 两者为 null；
 * 条件绑定二选一（T-ACCESS-175）：conditionCode（引用公共条件模板）或 inlineCondition（授权行内联表达式）。
 */
export type GrantRecordKey = {
  resourceTypeCode: string;
  resourceCode: string | null;
  codeType: string | null;
  /** 操作码（必填非空白——MANUAL 一行只写一个操作位，契约 §11.4 validateKeyShapes；T-FE-018 收紧） */
  operationCode: string;
  scopeMode: GrantScopeMode;
  conditionCode: string | null;
  /** 内联条件定义（T-PERM-048）：与 conditionCode 互斥；子权限不得携带（20043 同口径） */
  inlineCondition?: InlineConditionDef | null;
  /** 缺省 false */
  canGrant?: boolean;
};

/** plan.creates[] 项：key + 可选 parentPermissionId（挂已存在父）+ 可选 children（仅主权限一次性建树） */
export type GrantPlanCreate = {
  key: GrantRecordKey;
  /** 仅引用提交前已存在的父记录（协议无 clientTempId/parentTempId） */
  parentPermissionId?: number;
  /** 仅主权限可用；子权限写在父权限 children 数组内，服务端生成父 id 后回填 depend_on */
  children?: GrantRecordKey[];
};

/**
 * plan.updates[] 项（三态协议）：
 * - canGrant：null/缺省=不改 / true / false
 * - conditionCode：缺省或 null=不改 / ""=清除 / 非空=覆盖（值域=公共条件模板）
 * - inlineCondition（T-ACCESS-175）：非空=该记录最终条件为该授权行内联表达式（覆盖原无条件/
 *   公共条件/旧内联；与 conditionCode 非空互斥）
 */
export type GrantPlanUpdate = {
  id: number;
  canGrant?: boolean | null;
  conditionCode?: string | null;
  inlineCondition?: InlineConditionDef | null;
};

/** 记录级授权计划（唯一写入口；单事务原子执行，任一失败整体回滚） */
export type GrantPlan = {
  creates?: GrantPlanCreate[];
  updates?: GrantPlanUpdate[];
  /** 记录 id 数组：主权限级联删子、子权限单条删 */
  removes?: number[];
};

/** apply-grant-plan 请求（统一响应壳见总册 §2.2；请求体封闭对象） */
export type ApplyGrantPlanReq = {
  domainCode?: string | null;
  roleTypeCode: string;
  roleExternalId: string;
  /** 期望的授权版本：取自 list 响应的 grantVersion（授权页基线加载时的值），不一致返回 20082 */
  expectedGrantVersion: number;
  plan: GrantPlan;
};

/**
 * 角色权限条目与授权版本（对齐后端 RolePermissionItemsResp；list 与 apply-grant-plan 响应同构）。
 * grantVersion 与 items 取自同一快照，授权页以响应对整体更新基线，提交时回传 expectedGrantVersion。
 */
export type RolePermissionItemsResp = ItemsResp<RolePermissionItem> & {
  /** 角色当前授权版本；尚未发生过授权变更的角色为 0 */
  grantVersion: number;
};

// ========== API 函数 ==========

/**
 * 查询角色权限配置（POST /api/access/role-resource-permission/list）。
 * 门禁：目标抽象角色 ROLE:VIEW（失败返回空列表）。
 * 本页调用约定：includeChildren=true 一次取全量（主+子），记录级数据供弹窗预填、详情层与 plan
 * 构建使用（详情层按 dependOn 分组子权限，免逐项懒加载，对齐设计 §12 缺口 5）；
 * 矩阵来源链由 preview-grant-plan 生效集合段提供。
 * 响应的 grantVersion 与条目取自同一快照，授权页保存时作为 expectedGrantVersion 回传。
 */
export const getRolePermissionList = async (
  params: RolePermissionListReq
): Promise<RolePermissionItemsResp> => {
  const res = await http.request<R<RolePermissionItemsResp>>(
    "post",
    "/api/access/role-resource-permission/list",
    { data: params }
  );
  return unwrap(res);
};

/**
 * 聚合授权提交（POST /api/access/role-resource-permission/apply-grant-plan，唯一写入口）。
 * 记录级 plan = creates（主权限可带 children 一次性建树 / 子权限 parentPermissionId 挂父）
 * + updates（canGrant/conditionCode 微变更）+ removes（主权限级联删子/子权限单条删），
 * 单事务原子执行（任一失败整体回滚）。
 * expectedGrantVersion 与当前版本不一致时整批拒绝（20082）；响应 = 完整持久化结果 + 保存后的
 * 授权版本，成功后前端整体替换 baseline 与版本。
 */
export const applyGrantPlan = async (
  params: ApplyGrantPlanReq
): Promise<RolePermissionItemsResp> => {
  const res = await http.request<R<RolePermissionItemsResp>>(
    "post",
    "/api/access/role-resource-permission/apply-grant-plan",
    { data: params }
  );
  return unwrap(res);
};

// ========== 授撤影响预览（T-PERM-073，总册 §11.4.1） ==========

/** 条件身份：NONE / EXISTING（conditionId+可见描述）/ INLINE（内联表达式，T-ACCESS-175 取代
 *  PREVIEW_INLINE；inlineConditionHash=规范化表达式 SHA-256 64 位小写 hex，保存前后稳定，
 *  requestItemRef 仅当前请求首次引入该 hash 的计划条目非空，如 "creates[0]"） */
export type PreviewConditionRef = {
  kind: "NONE" | "EXISTING" | "INLINE";
  conditionId: number | null;
  conditionCode: string | null;
  /** 内联条件规范化表达式哈希（kind=INLINE 时非空；其余 null） */
  inlineConditionHash: string | null;
  requestItemRef: string | null;
};

/** 资源业务键 */
export type PreviewResourceKey = {
  resourceTypeCode: string | null;
  resourceCode: string | null;
  codeType: string | null;
};

/** 完整逻辑事实键 */
export type PreviewFactKey = {
  resource: PreviewResourceKey;
  operationCode: string | null;
  conditionRef: PreviewConditionRef;
};

/** 根显式来源引用：现有授权 permissionId 或预览新建条目 requestItemRef（严格二选一） */
export type PreviewSeedRef = {
  permissionId: number | null;
  requestItemRef: string | null;
};

/** 影响事实元素（不返回完整路径组合） */
export type PreviewFactElement = {
  fact: PreviewFactKey;
  seeds: PreviewSeedRef[];
};

/** 生效来源：一条授权（或 AUTO_DEP 推导事实）经（可能的）资源继承与操作蕴含闭包
 *  展开后命中本格的投影（T-ACCESS-174 生效集合段）。 */
export type PreviewEffectiveSource = {
  /** 来源行引用：现有行 permissionId / 计划新建 requestItemRef / AUTO_DEP 尚未物化（两者皆空） */
  seed: PreviewSeedRef;
  /** MANUAL / AUTO_DEP / AUTHORITY_ROOT / BOOTSTRAP_SEED */
  grantSource: GrantSource;
  /** 资源继承段：来源授权所在资源（目标行自身或 ALL 行时为 null） */
  inheritedFrom: PreviewResourceKey | null;
  /** 操作覆盖段：命中的授予操作码（本列直接授予时为 null） */
  viaOperationCode: string | null;
  conditionRef: PreviewConditionRef;
  canGrant: boolean;
  /** 来源行创建时间（计划新建为 null） */
  createdAt: string | null;
  /** 来源行直接子权限数 */
  childCount: number;
};

/** 生效单元格：目标资源 × 操作码 × 生效来源链（scopeAll=true 为 ALL 虚拟行，code/codeType 为 null） */
export type PreviewEffectiveElement = {
  target: PreviewResourceKey;
  scopeAll: boolean;
  operationCode: string | null;
  sources: PreviewEffectiveSource[];
};

/** 授撤影响预览响应：仅供参考（advisory 恒 true），保存按最新事实重算（M5 定案）。
 *  removed/added/retained 为计划导致的变化；driftDetected 表示现有漂移（非计划导致）；
 *  truncated=true 时空数组不能独立解释为无影响；effective 为草稿应用后的生效集合
 *  （后端单一权威：操作蕴含闭包 × 资源树继承 × AUTO_DEP 推导，T-ACCESS-174）。 */
export type GrantPlanPreviewResp = {
  advisory: boolean;
  viewedAt: string;
  removed: PreviewFactElement[];
  added: PreviewFactElement[];
  retained: PreviewFactElement[];
  /** 分组完整数量（maxItems 只截断展示，分组数字以此为准确非 items.length） */
  removedTotal: number;
  addedTotal: number;
  retainedTotal: number;
  totalCount: number;
  truncated: boolean;
  driftDetected: boolean;
  /** 草稿应用后的生效单元格（maxItems 截断展示） */
  effective: PreviewEffectiveElement[];
  /** 生效单元格完整数量（矩阵计数以本字段为准） */
  effectiveTotal: number;
  /** 生效集合输出数小于 effectiveTotal 时 true——矩阵视图不完整 */
  effectiveTruncated: boolean;
};

/** 预览专用授权计划请求（T-ACCESS-174 预览/保存解耦）：无 expectedGrantVersion——
 *  预览只读、不做版本漂移提示，旧版本由保存时的 20082 拦截。
 *  plan 三个列表全空 = 纯读形态（授权矩阵生效视图，门禁降为 ROLE:VIEW）。 */
export type GrantPlanPreviewRequest = {
  domainCode?: string | null;
  roleTypeCode: string;
  roleExternalId: string;
  plan: GrantPlan;
};

/** preview-grant-plan 请求：预览专用内层请求 + 可选展示预算 + 单类型生效过滤与分段开关。 */
export type PreviewGrantPlanReq = {
  request: GrantPlanPreviewRequest;
  maxItems?: number;
  /** 可选：限定生效集合仅投影指定资源类型（缺省=全类型；未知类型 fail-closed 返回空集） */
  effectiveResourceTypeCode?: string | null;
  /** 可选：是否计算授撤影响段（added/removed/retained/driftDetected），缺省 true */
  includeImpact?: boolean;
  /** 可选：是否计算生效集合段（effective/effectiveTotal/effectiveTruncated），缺省 true */
  includeEffective?: boolean;
};

/**
 * 授撤影响预览（POST /api/access/role-resource-permission/preview-grant-plan）。
 * 只读：非空 plan 与保存同源校验（不写任何行）、门禁=ROLE:MANAGE；
 * 空 plan 为纯读形态（矩阵生效视图），门禁=ROLE:VIEW（T-ACCESS-174 分档）。
 * 预览失败 = 无法预览（显式标识），不能展示为零影响；保存独立进行、不依赖预览。
 */
export const previewGrantPlan = async (
  params: PreviewGrantPlanReq
): Promise<GrantPlanPreviewResp> => {
  const res = await http.request<R<GrantPlanPreviewResp>>(
    "post",
    "/api/access/role-resource-permission/preview-grant-plan",
    { data: params }
  );
  return unwrap(res);
};

// ========== v3.1 子权限类型只读契约（总册 §11.5，T-FE-040） ==========

/** 子权限类型策略 mode（T-ACCESS-169 取消通配 ALLOW_ALL，仅保留显式白名单 ALLOW_LIST 与 ALLOW_NONE） */
export type SubPermissionMode = "ALLOW_LIST" | "ALLOW_NONE";

/** ALLOW_NONE 细分原因（ALLOW_LIST 时为 null） */
export type SubPermissionDenyReason =
  | "PARENT_NOT_CONFIGURED"
  | "ASSOCIATION_NOT_AVAILABLE";

/**
 * 子权限类型策略（sub-perm-allowed-types 响应 data）。
 * mode=ALLOW_LIST 时 allowedChildResourceTypeCodes 为允许集；ALLOW_NONE 时为空数组。
 */
export type SubPermissionPolicy = {
  /** 回显请求父资源类型 */
  parentResourceTypeCode: string;
  mode: SubPermissionMode;
  reason: SubPermissionDenyReason | null;
  allowedChildResourceTypeCodes: string[];
};

/** sub-perm-allowed-types 请求（目标角色业务键，门禁定位用；domainCode 授权页恒传 null） */
export type SubPermAllowedTypesReq = {
  domainCode?: string | null;
  roleTypeCode: string;
  roleExternalId: string;
  /** 父资源类型（必填；不存在 -> 20007） */
  parentResourceTypeCode: string;
  parentResourceCode?: string | null;
  parentCodeType?: string | null;
};

/**
 * 查询子权限允许类型（POST /api/access/role-resource-permission/sub-perm-allowed-types）。
 * 只读契约：判定口径与 §11.3 SUB_PERM fail-closed 写校验同一策略解析函数。
 *
 * 后端已随 T-PERM-034 落地（2026-08-30，PermissionGrantController 已有该端点），联调验证归 T-FE-018
 * （原 T-FE-041 遗留登记已解除，见该卡 2026-08-30 更新注记）。
 */
export const getSubPermAllowedTypes = async (
  params: SubPermAllowedTypesReq
): Promise<SubPermissionPolicy> => {
  const res = await http.request<R<SubPermissionPolicy>>(
    "post",
    "/api/access/role-resource-permission/sub-perm-allowed-types",
    { data: params }
  );
  return unwrap(res);
};

export { type ItemsResp };
