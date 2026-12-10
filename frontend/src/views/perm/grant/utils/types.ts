/**
 * 权限授予页（4.1 v3）页面级类型模型。
 * 设计依据：docs/design/frontend/permission-grant.md §2.1（GrantContext）/ §4（单直接授权模型）/ §6（草稿模型）。
 */
import type {
  GrantRecordKey,
  GrantScopeMode,
  RolePermissionItem
} from "@/api/permission-grant";
import { encodeKeyTuple } from "./grant-keys";

// ========== 主体上下文（设计 §2.1） ==========

/** 主体入口类型（PERSONAL 预留，首期不挂路由） */
export type SubjectType = "ROLE" | "ORG";

/**
 * 主体上下文：页面所有 list / apply-grant-plan 调用统一携带，禁止散落拼装。
 * 由左栏选中节点派生（P1-1，对齐 api-contract §5.5 角色定位三元组）。
 */
export type GrantContext = {
  /** 恒 null（P1-1：abstract_role 无域列，domainCode 仅校验域存在性、不按域过滤） */
  domainCode: null;
  /** BASIC_ROLE（角色入口）/ ORG / POSITION（组织入口，T-FE-037 已联调） */
  roleTypeCode: string;
  /** 角色 externalId（组织入口为 String(sys_org.id)，对齐 abstract_role 投影） */
  roleExternalId: string;
  /** 页头展示名 */
  displayName: string;
};

/**
 * 左栏主体树节点（角色入口：主体树仅 BASIC_ROLE。组织入口 T-FE-037：ORG/POSITION）
 */
export type SubjectTreeNode = {
  /** el-tree node-key（角色经 grant-keys roleSubjectKey：externalId/id 分命名空间；组织入口 `org:{id}`） */
  key: string;
  /**
   * 节点种类（不依赖 roleTypeCode 猜测，评审问题 5）：
   * - ROLE：真实角色节点（T-PERM-043 后主体树仅 BASIC_ROLE，来自 getRoleTree，含嵌套真实 children）
   * - ORG / POSITION：组织入口主体节点（T-FE-037，来自 org-tree includePositions，
   *   roleExternalId = String(sys_org.id)，对齐 abstract_role 投影 external_id，设计 §2.1）
   */
  kind: "ROLE" | "ORG" | "POSITION";
  roleTypeCode: string;
  externalId: string | null;
  name: string;
  status: number;
  children?: SubjectTreeNode[];
};

// ========== 操作定义（页面模型） ==========

/** 操作定义（T-ACCESS-172 去位掩码：无位值/掩码字段；覆盖关系经蕴含边由后端闭包计算，
 *  前端不复刻任何传递覆盖推导——生效操作集合唯一来自 preview-grant-plan） */
export type OperationDef = {
  /** 操作 ID（operation_permission.id；按 id 升序稳定列序） */
  id: number;
  code: string;
  name: string;
  /** 操作定义必属某类型（全局操作概念已退役） */
  resourceTypeCode: string;
};

// ========== 草稿变更模型（设计 §6.1） ==========

/** 变更清单条目摘要（分组聚合展示用：操作+条件+canGrant+scopeMode，§4 多选确定第十四轮） */
export type ChangeSummary = {
  operationCode: string | null;
  conditionCode: string | null;
  canGrant: boolean;
  scopeMode: GrantScopeMode;
  /** 展示文本（如 "销售报表 · VIEW · 无条件"） */
  label: string;
  /** 内联条件表达式（空白折叠后的完整文本，T-ACCESS-175）：草稿绑定内联定义时非空——
   *  分组键按完整文本（截断摘要会把仅尾部不同的条件并组），展示层另行截断 */
  inlineExpression?: string | null;
  /** 资源维度展示（资源名或 "全部资源"；定位用） */
  resourceLabel: string;
  resourceTypeCode: string;
  resourceCode: string | null;
  codeType: string | null;
};

/** 新增变更（弹窗授权 / 弹窗添加子权限） */
export type AddChange = {
  kind: "add";
  changeId: string;
  /** 新记录键（主权限或子权限；operationCode 必传——MANUAL 只写单操作记录） */
  recordKey: GrantRecordKey;
  /** 子权限挂已存在父（详情层；仅引用提交前已存在的父记录） */
  parentPermissionId?: number;
  /** 子权限挂草稿中的新父（虚拟挂载；提交时并入父 change 的 children 一次性建树，设计 §5 P1-4a） */
  parentChangeId?: string;
  summary: ChangeSummary;
};

/** 修改变更（详情层改条件 / canGrant 微调；不涉及资源/操作/范围） */
export type UpdateChange = {
  kind: "update";
  changeId: string;
  /** 持久化记录 id */
  recordId: number;
  /** 变更前快照（清单展示 + 撤销回滚） */
  before: RolePermissionItem;
  /** 变更后值（仅微变更字段；conditionCode=null 表示清除条件，提交时映射为 ""；
   *  inlineCondition 非空=最终条件为内联定义（T-PERM-048，conditionCode 须为 null）） */
  after: {
    canGrant: boolean;
    conditionCode: string | null;
    inlineCondition?:
      | import("@/api/permission-grant").InlineConditionDef
      | null;
  };
  summary: ChangeSummary;
};

/** 移除变更（弹窗取消勾选 / 弹窗撤销子权限） */
export type RemoveChange = {
  kind: "remove";
  changeId: string;
  /** 被移除记录快照 */
  records: RolePermissionItem[];
  /** 主权限级联删子数量（>0 时清单提示"该权限下 N 条子权限将随主权限一并移除"） */
  cascadeChildCount: number;
  reason: "dialog-uncheck" | "detail-delete";
  summary: ChangeSummary;
};

/**
 * 跨键替换变更（详情层跨键编辑：范围/资源/操作变化 = removes 旧 + creates 新，
 * 同一 apply-grant-plan 请求内原子执行；子权限不迁移——随旧主权限级联删除，设计 §4/§6.4）。
 */
export type ReplaceChange = {
  kind: "replace";
  changeId: string;
  /** 旧记录快照（removes；主权限级联删子） */
  removedRecords: RolePermissionItem[];
  /** 新记录键（creates） */
  newKey: GrantRecordKey;
  /** 子权限跨键替换时挂已存在父 */
  parentPermissionId?: number;
  cascadeChildCount: number;
  summary: ChangeSummary;
};

export type DraftChange =
  | AddChange
  | UpdateChange
  | RemoveChange
  | ReplaceChange;

// ========== 提交状态机（设计 §6.5，第十四轮收窄四态） ==========

/**
 * 提交状态（discriminated union，四态）：
 * idle → dirty（有变更）→ saving（保存中，按钮 disabled）→ 成功回 idle / 失败 saveFailed。
 * 砍八态的 loading/ready/outcomeUnknown/stale + 代际号 + list 对比恢复 + 重放；
 * 超时/网络未知由 saveFailed(unknownOutcome=true) 提示"网络异常，请刷新页面确认当前状态"覆盖。
 */
export type SubmitState =
  | { kind: "idle" }
  | { kind: "dirty" }
  | { kind: "saving" }
  | {
      kind: "saveFailed";
      message: string;
      unknownOutcome: boolean;
      /** 20082 授权版本冲突后是否已成功重定基重载基线（用于通知页面层同步刷新条件列表） */
      reloadedBaseline?: boolean;
    };

/** 页面能力（与状态正交，§6.5 第十一轮 P2-7）：仅由门禁派生（ROLE:VIEW→view / ROLE:MANAGE→edit） */
export type PageCapability = "edit" | "view";

/** 记录级只读原因（与页面 capability 正交；AUTO_DEP 派生） */
export type ReadonlyReason = "AUTO_DEP" | null;

// ========== 变更清单分组（§6.3 + §4 多选聚合） ==========

/** 清单分组键（操作+条件+内联表达式摘要+canGrant+scopeMode 聚合多选新增，避免 N 行刷屏；
 *  grant-keys 元组编码——表达式可含 `|`，旧拼接可致两变更误并一组，T-FE-060 类推） */
export function changeGroupKey(summary: ChangeSummary): string {
  return encodeKeyTuple(
    summary.operationCode,
    summary.conditionCode,
    summary.inlineExpression,
    summary.canGrant,
    summary.scopeMode
  );
}

/** 生成变更 id（草稿内唯一，无需持久化语义） */
let changeSeq = 0;
export function nextChangeId(): string {
  changeSeq += 1;
  return `chg-${Date.now()}-${changeSeq}`;
}
