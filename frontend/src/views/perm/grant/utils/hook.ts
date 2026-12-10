import { loadAllTypeDefs } from "@/api/type-def-options";
/**
 * 权限授予页（4.1 v3）编排 composable。
 * 职责：只读依赖加载（资源树/操作/条件）→ 门控派生 → 生效视图投影（消费后端生效集合段） →
 * 弹窗/详情层/变更清单事件编排 → 保存/放弃/离开保护。
 * 状态归属：baseline + 草稿 + 提交状态机在 grant-store（Pinia 四态）；本 hook 只做编排与派生。
 */
import {
  computed,
  nextTick,
  onActivated,
  onMounted,
  onBeforeUnmount,
  ref,
  watch
} from "vue";
import { onBeforeRouteLeave, useRoute, useRouter } from "vue-router";
import { ElMessageBox } from "element-plus";
import { message } from "@/utils/message";
import { hasPerms, isSessionTerminated } from "@/utils/auth";
import {
  draftKey,
  readDraft,
  readDraftOwner,
  removeDraft,
  writeDraft
} from "./draft-storage";
import { refreshSessionCapability } from "@/router/utils";
import {
  getOperationList,
  getResourceTree,
  type ResourceTreeNode
} from "@/api/resource-operation";
import {
  getConditionList,
  type ConditionResp
} from "@/api/permission-condition";
import { TYPE_KEY, type TypeDefResp } from "@/api/type-def";
import {
  getRolePermissionList,
  previewGrantPlan,
  type GrantPlanPreviewResp,
  type PreviewEffectiveElement
} from "@/api/permission-grant";
import { PERMISSION_GRANT_PERMS } from "./perms";
import { useGrantStore } from "./grant-store";
import {
  applyDraftToRecords,
  buildGrantPlan,
  draftParentKey,
  parentLocateOf,
  persistedParentKey,
  rebaseUpdateChangesOnBaseline,
  type EffectiveRecord
} from "./grant-plan";
import { buildEffectiveMatrix, type EffectiveMatrix } from "./effective-view";
import { decideRefreshAction, isSamePresetSubject } from "./subject-tree";
import type {
  DraftChange,
  GrantContext,
  OperationDef,
  PageCapability,
  SubjectType,
  SubjectTreeNode
} from "./types";
import type { GrantPlan } from "@/api/permission-grant";

/** 操作列显示配置 localStorage 前缀（🔧 T-FE-038：按 resourceTypeCode 隔离，§3.2；原按 subjectType 隔离的 "perm-grant:columns" 键不再使用，§13.2 决策 7 修订） */
const COLUMN_STORAGE_PREFIX = "permission-grant:hidden-columns:";

/** 上次选择类型 localStorage 前缀（按 subjectType 隔离，§2.2 默认选中上次选择类型） */
const LAST_TYPE_STORAGE_PREFIX = "perm-grant:last-type:";

export function usePermissionGrant() {
  const route = useRoute();
  const router = useRouter();
  const grantStore = useGrantStore();

  // ========== 主体入口（§1.1：角色/组织两入口共用；PERSONAL 预留不挂路由） ==========

  const subjectType = computed<SubjectType>(() =>
    route.query.subjectType === "ORG" ? "ORG" : "ROLE"
  );

  /** 主体称呼（提示文案用，组织入口含岗位主体） */
  const subjectLabel = computed(() =>
    subjectType.value === "ORG" ? "组织/岗位" : "角色"
  );

  // ========== 门控（§10 双层门禁；页面 capability 仅门禁派生） ==========

  const canView = computed(() => hasPerms(PERMISSION_GRANT_PERMS.ROLE_VIEW));
  const canManage = computed(() =>
    hasPerms(PERMISSION_GRANT_PERMS.ROLE_MANAGE)
  );
  /**
   * 页面能力（§6.5「仅由门禁派生」的忠实实现）：canManage 的响应式派生，
   * 权限热刷新（T-FE-048 refreshSessionCapability）后即时重算——
   * 升权即时可授权、降权即时只读；未选主体不再是 view 态（旧「主体加载时快照」
   * 随 T-FE-055 外评处置退役：快照在热刷新/未选主体形态下与门禁真相失真）。
   */
  const capability = computed<PageCapability>(() =>
    canManage.value ? "edit" : "view"
  );
  // ========== 只读依赖（首次加载；切换主体/类型不重复拉取） ==========

  /**
   * 资源类型定义全集（type-definition/list 筛选 type_key=resource_type，§2.2）。
   * 候选 = **全集**，不取主体已有权限类型（无权限主体才能完成首次授权，防死锁 S11）。
   */
  const typeCandidates = ref<TypeDefResp[]>([]);
  /** 全量资源森林（授权弹窗子权限配置器与详情层使用；子权限可跨类型） */
  const allResourceForest = ref<ResourceTreeNode[]>([]);
  /** 全量操作定义（子权限按所选资源类型本地过滤） */
  const allOperationDefs = ref<OperationDef[]>([]);
  /** 当前矩阵类型资源树（§3.6 按类型查询；驱动矩阵行/ALL 虚拟行/授权弹窗资源树） */
  const resourceForest = ref<ResourceTreeNode[]>([]);
  /**
   * 当前矩阵类型操作定义（operation-permission/list 携带 resourceTypeCode；
   * 全局操作概念已退役，操作定义按类型完全隔离，§3.2）。
   * 切换类型必须重新查询，禁止复用上一类型。
   */
  const operationDefs = ref<OperationDef[]>([]);
  /** 当前矩阵类型（MatrixContext，§2.2：资源树/操作列/主权限记录/ALL 行/继承计算/列配置全部绑定） */
  const currentTypeCode = ref<string | null>(null);
  /** 类型加载中（§3.6 中栏统一骨架屏）；matrixToken 序号守卫：快速连续切换丢弃旧请求响应（S8-8） */
  const matrixLoading = ref(false);
  /**
   * 交互/加载统一代际（T-FE-038 review P1-1）：主体选择（含 no-op）、分组切换、类型切换、
   * 加载管线入口统一递增，所有 await 后校验同一代际——任何新交互作废全部在途请求
   * （store 层在途由 cancelPending 作废 baselineToken；hook 层在途由本代际作废）。
   */
  let matrixToken = 0;

  // 当前标签页暂存；身份快照在 401 清理登录信息后仍能保护该账号自己的草稿。
  let draftOwner = readDraftOwner();
  let lastStoredKey: string | null = null;
  let suppressDraftStorage = false;
  let storageWarningShown = false;
  let draftStorage: Storage | null = null;
  try {
    draftStorage =
      typeof sessionStorage === "undefined" ? null : sessionStorage;
  } catch {
    /* 浏览器禁用存储 */
  }
  function currentDraftKey(): string | null {
    if (!draftOwner || !grantStore.context || !currentTypeCode.value)
      return null;
    const currentOwner = readDraftOwner();
    if (
      currentOwner &&
      (currentOwner.userId !== draftOwner.userId ||
        currentOwner.tenantId !== draftOwner.tenantId)
    )
      return null;
    return draftKey(draftOwner, grantStore.context, currentTypeCode.value);
  }
  function persistDraft() {
    if (suppressDraftStorage) return;
    const key = currentDraftKey();
    if (!key) return;
    if (grantStore.changes.length) {
      const unknown =
        grantStore.submit.kind === "saving" ||
        (grantStore.submit.kind === "saveFailed" &&
          grantStore.submit.unknownOutcome);
      if (
        draftStorage &&
        writeDraft(draftStorage, key, grantStore.changes, unknown)
      )
        lastStoredKey = key;
      else if (!storageWarningShown) {
        storageWarningShown = true;
        message("浏览器无法暂存草稿，请保持本页打开并及时保存", {
          type: "warning"
        });
      }
    } else if (draftStorage && lastStoredKey === key) {
      removeDraft(draftStorage, key);
      lastStoredKey = null;
    }
  }
  const stopDraftStorage = watch(
    [() => grantStore.changes, () => grantStore.submit],
    persistDraft,
    { deep: true, flush: "sync" }
  );
  async function restoreDraft(generation: number) {
    const key = currentDraftKey();
    if (!key || !draftStorage || !canManage.value || grantStore.changes.length)
      return;
    const saved = readDraft(draftStorage, key);
    if (!saved) return;
    try {
      await ElMessageBox.confirm(
        `发现本账号为当前角色暂存的 ${saved.changes.length} 条变更，是否恢复？当前权限已重新加载，恢复后请逐项核对；不会自动提交。`,
        "恢复授权草稿",
        {
          confirmButtonText: "恢复草稿",
          cancelButtonText: "丢弃草稿",
          distinguishCancelAndClose: true,
          type: "warning"
        }
      );
      if (
        generation !== matrixToken ||
        currentDraftKey() !== key ||
        !canManage.value
      )
        return;
      if (grantStore.applyChanges(saved.changes)) {
        // 恢复后重定基：update 变更的 before 对齐当前基线行（2026-10-06 逐任务评审 P2，
        // 旧实现保留下次会话快照——展示按 after、提交按 before→after 差异，失配即静默丢
        // 意图或 20041 整批拒绝且再编辑无法修复）
        rebaseUpdateChangesOnBaseline(grantStore.changes, grantStore.baseline);
        if (saved.unknownOutcome)
          grantStore.submit = {
            kind: "saveFailed",
            unknownOutcome: true,
            message: "已恢复草稿，上次保存结果未确认，请先核对当前权限"
          };
        message("草稿已恢复，请核对后再保存", { type: "success" });
      }
    } catch (action) {
      if (action === "cancel") removeDraft(draftStorage, key);
    }
  }

  /** 主体已有权限类型（§2.2 仅用于下拉标记与排序——有权限的排前；主体切换时全量主权限查询一次） */
  const subjectPermissionTypes = ref<string[]>([]);
  const conditions = ref<ConditionResp[]>([]);
  const depsLoading = ref(false);
  let depsLoaded = false;
  /**
   * 🔧 T-FE-018（理解 A，2026-09-02 定案）：当前用户缺少 TYPE_DEFINITION:VIEW 软依赖。
   * true 时类型下拉与矩阵区禁用并显示「权限不足+重试」（GrantMatrixPanel），
   * 不误报为「暂无资源类型配置」空态；页面其余部分（主体树等）保持可用。
   */
  const typePermDenied = ref(false);

  /** 默认矩阵类型：上次选择（localStorage 按 subjectType 隔离）优先，否则候选第一个（§2.2） */
  function resolveDefaultTypeCode(): string | null {
    if (typeCandidates.value.length === 0) return null;
    const last = localStorage.getItem(
      `${LAST_TYPE_STORAGE_PREFIX}${subjectType.value}`
    );
    if (last && typeCandidates.value.some(t => t.typeCode === last)) {
      return last;
    }
    return typeCandidates.value[0].typeCode;
  }

  /**
   * 条件列表刷新（T-PERM-048 claude 外评 P2-1 通道保留）：仅公共条件模板
   * （T-ACCESS-175：内联条件随授权行 inlineCondition 回显，不再进入条件列表）。
   * 独立于 depsLoaded 闩锁——保存/重定基后刷新，保证他人新增的公共条件名称/表达式
   * 可正确回显。
   */
  /** 条件刷新单调代际（codex 外评 P2-4：连续保存/与首载并发时旧响应晚归会回写过期列表，
   *  主从页请求序号守卫先例同款——过期响应丢弃） */
  let conditionsSeq = 0;

  async function refreshConditions() {
    const seq = ++conditionsSeq;
    try {
      const conditionResp = await getConditionList();
      if (seq !== conditionsSeq) return; // 已有更新请求在途/完成，本响应过期
      conditions.value = conditionResp.items ?? [];
    } catch {
      // 刷新失败保持旧列表：回显退化为裸 code，不阻断保存主流程
    }
  }

  async function loadDeps() {
    if (depsLoaded || depsLoading.value) return;
    depsLoading.value = true;
    try {
      // 🔧 T-FE-018（理解 A）：类型候选只读依赖探查——后端 type-definition/list 强制
      // TYPE_DEFINITION:VIEW（类型级），缺权限时 loadDeps 会整体失败。缺权限不发起
      // 四个依赖请求（全部服务于矩阵区，已禁用），仅标记降级态；重试入口见 retryLoadDeps。
      if (!hasPerms(PERMISSION_GRANT_PERMS.TYPE_VIEW)) {
        typePermDenied.value = true;
        typeCandidates.value = [];
        return;
      }
      typePermDenied.value = false;
      // 🔧 T-FE-018 评审补（2026-09-03 终案）：后端 type-definition/list 门禁已放宽为
      // 「类型级或任一实例级 VIEW」（与登录权限串投影口径对齐）；本端 403 捕获保留为
      // 防御层（覆盖未来门禁变化）——权限拒绝进入降级块（可重试），不落「暂无资源类型
      // 配置」空态、不弹通用错误；其余错误（含资源树/操作列 403——二者无前端前置为
      // 既定口径）维持原路径。
      let typeResp: Awaited<ReturnType<typeof loadAllTypeDefs>>;
      try {
        typeResp = await loadAllTypeDefs({ typeKey: TYPE_KEY.RESOURCE_TYPE });
      } catch (error: any) {
        if (error?.response?.status === 403 || error?.appCode === 403) {
          typePermDenied.value = true;
          typeCandidates.value = [];
          return;
        }
        throw error;
      }
      const [treeResp, opResp] = await Promise.all([
        // 门控说明（T-ACCESS-021 GUI 段缺陷修复）：资源树/操作列不做前端 capability 前置
        // （访问控制由后端类型级 VIEW 门禁 T-PERM-042 承担，无权限者收到接口错误提示；
        // RESOURCE/OPERATION 虽已随 T-PERM-025 补入 /api/access/auth/user-menu 权限串白名单，
        // 仍维持不做前端前置的既有设计）
        getResourceTree({ enabledOnly: true }),
        getOperationList({})
      ]);
      // 🔧 T-FE-040 v3.1（S5）：条件查看全租户开放（2026-08-08 产品确认），条件列表始终加载；
      // 🔧 T-ACCESS-175：列表仅公共条件模板（内联条件随授权行 inlineCondition 回显）
      await refreshConditions();
      typeCandidates.value = typeResp
        .filter(
          t => t.typeKey === TYPE_KEY.RESOURCE_TYPE && t.typeCode !== "API"
        )
        .sort((a, b) => a.sortOrder - b.sortOrder);
      allResourceForest.value = (treeResp.items ?? [])
        .filter(it => it.root?.resourceTypeCode !== "API")
        .map(it => it.root)
        .filter(Boolean) as ResourceTreeNode[];
      allOperationDefs.value = (opResp.items ?? [])
        .filter(op => op.resourceTypeCode !== "API")
        .map(op => ({
          id: op.id,
          code: op.code,
          name: op.name,
          resourceTypeCode: op.resourceTypeCode
        }))
        .sort((a, b) => a.id - b.id);
      depsLoaded = true;
    } catch (error: any) {
      message(error.message || "加载基础数据失败", { type: "error" });
    } finally {
      depsLoading.value = false;
    }
    // 候选就绪后确定默认类型（挂载时 currentTypeCode 尚为 null）
    if (currentTypeCode.value == null) {
      const typeCode = resolveDefaultTypeCode();
      if (typeCode != null) currentTypeCode.value = typeCode;
    }
    // 挂载竞态兜底：主体在候选就绪前已选中（空候选路径补加载因候选未就绪跳过）→
    // 候选就绪后矩阵仍空则补加载（统一代际后任何主体选择都推进 matrixToken，
    // 原 matrixToken===0 条件恒假失效；改用矩阵空态判定）
    if (
      grantStore.context != null &&
      currentTypeCode.value != null &&
      !matrixLoading.value &&
      resourceForest.value.length === 0
    ) {
      loadMatrixForType({ typeCode: currentTypeCode.value }).catch(() => {});
    }
  }

  /** 授予页重试在途标记（T-FE-048 评审 P3-3 处置，2026-09-20 用户拍板补 loading）：
   * 前置能力刷新段位于 loadDeps 闩锁之外，防连点并发双发 user-menu（函数短路 + 按钮 loading 双保险） */
  const retryInFlight = ref(false);

  /**
   * 🔧 T-FE-018：typePermDenied 降级态的重试入口——先走会话能力刷新入口（T-FE-048）
   * 重拉权限串再 loadDeps：管理员补授 TYPE_DEFINITION:VIEW 后无需重登/刷新页面，
   * 重试即读到新权限串（原实现读 store 旧值，重试永远降级——hook 注释自认「生效于
   * 下一次登录态刷新」）。刷新失败不阻断重试（旧权限串下照常走既有降级判定，行为
   * 不劣化）；重试幂等。
   */
  async function retryLoadDeps() {
    if (retryInFlight.value) return;
    retryInFlight.value = true;
    try {
      try {
        await refreshSessionCapability();
      } catch {
        // 刷新失败静默：能力刷新入口已保证侧栏/权限串维持旧态，此处继续旧权限串重试
      }
      await loadDeps();
    } finally {
      retryInFlight.value = false;
    }
  }

  // ========== 查看态（§3.4 开关为查看态过滤，不影响草稿与数据） ==========

  const includeResourceInherit = ref(true);
  const includeOpInherit = ref(true);
  const resourceKeyword = ref("");

  /**
   * 隐藏操作列集合（🔧 T-FE-038：按 resourceTypeCode 隔离，存储键
   * `permission-grant:hidden-columns:{resourceTypeCode}`，禁止跨类型共享配置，§3.2）。
   * 类型切换后读取/写入对应键。
   */
  const hiddenColumnCodes = ref<string[]>([]);

  function loadHiddenColumns(typeCode: string | null): string[] {
    if (typeCode == null) return [];
    try {
      const raw = localStorage.getItem(`${COLUMN_STORAGE_PREFIX}${typeCode}`);
      const parsed = raw ? JSON.parse(raw) : [];
      return Array.isArray(parsed)
        ? parsed.filter(x => typeof x === "string")
        : [];
    } catch {
      return [];
    }
  }

  /** 类型切换 → 读取该类型的隐藏列配置 */
  watch(
    currentTypeCode,
    typeCode => {
      hiddenColumnCodes.value = loadHiddenColumns(typeCode);
    },
    { immediate: true }
  );

  /** 当前类型持久化（§2.2 默认选中上次选择的类型，localStorage 按 subjectType 隔离） */
  watch(currentTypeCode, typeCode => {
    if (typeCode != null) {
      localStorage.setItem(
        `${LAST_TYPE_STORAGE_PREFIX}${subjectType.value}`,
        typeCode
      );
    }
  });

  /** 隐藏列变化 → 写回当前类型键 */
  watch([hiddenColumnCodes, currentTypeCode], ([, typeCode]) => {
    if (typeCode != null) {
      localStorage.setItem(
        `${COLUMN_STORAGE_PREFIX}${typeCode}`,
        JSON.stringify(hiddenColumnCodes.value)
      );
    }
  });

  /** 操作定义删除/调整后清理当前类型配置中已不存在的操作码（§3.2，按 code 比对） */
  function pruneHiddenColumns(ops: OperationDef[]): void {
    if (hiddenColumnCodes.value.length === 0) return;
    const valid = new Set(ops.map(op => op.code));
    const pruned = hiddenColumnCodes.value.filter(code => valid.has(code));
    if (pruned.length !== hiddenColumnCodes.value.length) {
      hiddenColumnCodes.value = pruned;
    }
  }

  // ========== 生效视图（后端单一权威，T-ACCESS-174） + 记录级草稿视图 ==========

  /** 记录级草稿视图（弹窗预填/详情层子权限分组/变更定位；不承载闭包展开） */
  const effective = computed(() =>
    applyDraftToRecords({
      baseline: grantStore.baseline,
      changes: grantStore.changes
    })
  );

  /**
   * 生效操作集合与来源链唯一由后端 preview-grant-plan 计算（计算单一权威）：
   * baselineElements = 空 plan 纯读结果（当前状态，红色撤销标记基准）；
   * liveElements = 草稿应用后结果（无草稿时与基线相同，不发请求）。
   * 草稿三态标记 = before/after 集合差 + 记录级 update 标记（effective-view.ts）。
   */
  const EMPTY_PREVIEW_PLAN = { creates: [], updates: [], removes: [] };
  const baselineEffective = ref<PreviewEffectiveElement[]>([]);
  const liveEffective = ref<PreviewEffectiveElement[]>([]);
  /** 基线侧与草稿侧截断标识：对外统一合并（任一侧截断即禁集合差标记并弹顶部告警，口径同源） */
  const baselineEffectiveTruncated = ref(false);
  const liveEffectiveTruncated = ref(false);
  const effectiveTruncated = computed(
    () => baselineEffectiveTruncated.value || liveEffectiveTruncated.value
  );
  let effectiveToken = 0;

  /** 生效视图随主体/矩阵上下文一并失效：递增令牌作废在途响应并清空状态。 */
  function resetEffectiveState() {
    ++effectiveToken;
    baselineEffective.value = [];
    liveEffective.value = [];
    baselineEffectiveTruncated.value = false;
    liveEffectiveTruncated.value = false;
  }

  async function fetchEffective(
    plan: GrantPlan
  ): Promise<GrantPlanPreviewResp | null> {
    const context = grantStore.context;
    const typeCode = currentTypeCode.value;
    if (!context || !typeCode) return null;
    const token = ++effectiveToken;
    try {
      const resp = await previewGrantPlan({
        request: {
          domainCode: null,
          roleTypeCode: context.roleTypeCode,
          roleExternalId: context.roleExternalId,
          plan
        },
        maxItems: 2000,
        // 单类型矩阵只投影当前类型并跳过影响段 diff，避免跨类型挤爆 2000 预算（T-ACCESS-174）
        effectiveResourceTypeCode: typeCode,
        includeImpact: false,
        includeEffective: true
      });
      if (token !== effectiveToken) return null;
      return resp;
    } catch (error) {
      if (token !== effectiveToken) return null;
      throw error;
    }
  }

  /** 重载基线生效视图（空 plan 纯读；主体/类型切换、保存成功、冲突重定基后调用） */
  async function reloadBaselineEffective(): Promise<void> {
    try {
      const resp = await fetchEffective(EMPTY_PREVIEW_PLAN);
      if (!resp) return;
      baselineEffective.value = resp.effective ?? [];
      baselineEffectiveTruncated.value = resp.effectiveTruncated;
      liveEffectiveTruncated.value = resp.effectiveTruncated;
      if (grantStore.changes.length === 0) {
        liveEffective.value = baselineEffective.value;
      } else {
        // 基线重载时草稿仍在（恢复草稿的 watcher 先发请求会被共享令牌丢弃；20082 原地
        // 重定基不触发 watcher）→ 显式按新基线重算草稿态，否则集合差按旧 live 误标（评审 P2）
        await refreshDraftEffective();
      }
    } catch (error: any) {
      message(error.message || "加载生效视图失败", { type: "error" });
    }
  }

  /** 草稿变化 → 刷新草稿态生效视图（无草稿或计划抵消为空时直接采用基线，不发请求并作废在途） */
  async function refreshDraftEffective(): Promise<void> {
    const plan =
      grantStore.changes.length === 0
        ? null
        : buildGrantPlan(grantStore.changes);
    if (!plan) {
      // 作废在途旧草稿预览：防止放弃/撤销草稿后迟到响应把已删草稿写回矩阵（评审 P1）
      ++effectiveToken;
      liveEffective.value = baselineEffective.value;
      liveEffectiveTruncated.value = baselineEffectiveTruncated.value;
      return;
    }
    try {
      const resp = await fetchEffective(plan);
      if (!resp) return;
      liveEffective.value = resp.effective ?? [];
      liveEffectiveTruncated.value = resp.effectiveTruncated;
    } catch (error: any) {
      // 矩阵保留旧视图（保存仍按服务端事实校验）；降权边界（T-FE-055）下 403 同口径
      message(error.message || "刷新生效视图失败", { type: "error" });
    }
  }

  watch(
    () => grantStore.changes,
    () => {
      void refreshDraftEffective();
    }
  );

  /**
   * 矩阵生效视图（§3.5 语义由后端计算；本地仅做当前类型过滤、开关过滤与三态标记）。
   */
  const sourceChain = computed<EffectiveMatrix>(() =>
    buildEffectiveMatrix({
      baselineElements: baselineEffective.value,
      liveElements: liveEffective.value,
      recordMarkInfo: effective.value.markInfo,
      resourceTypeCode: currentTypeCode.value,
      columns: operationDefs.value.map(op => ({
        code: op.code,
        name: op.name
      })),
      resourceForest: resourceForest.value,
      includeResourceInherit: includeResourceInherit.value,
      includeOpInherit: includeOpInherit.value,
      // 集合差推导依赖 before/after 两态完整：与页面顶部告警共用合并后的 effectiveTruncated
      truncated: effectiveTruncated.value
    })
  );

  /**
   * 操作列 = 当前类型操作定义（operationDefs 即 operation-permission/list 按类型的
   * 响应；全局操作概念已退役）。单类型矩阵上下文不跨类型 union。
   */
  const unionColumns = computed(() =>
    operationDefs.value.map(op => ({
      code: op.code,
      name: op.name
    }))
  );

  /** 可见操作列（操作列配置过滤） */
  const visibleColumns = computed(() =>
    unionColumns.value.filter(c => !hiddenColumnCodes.value.includes(c.code))
  );

  // ========== 主体选择（未保存变更拦截，§6.5 离开保护同源） ==========

  async function confirmDiscardIfDirty(): Promise<boolean> {
    if (!grantStore.isDirty) return true;
    const savedKey = currentDraftKey();
    try {
      await ElMessageBox.confirm(
        "当前存在未保存的授权变更，切换/离开将放弃这些变更，是否继续？",
        "未保存变更",
        {
          confirmButtonText: "放弃变更",
          cancelButtonText: "取消",
          type: "warning"
        }
      );
      if (savedKey && draftStorage) removeDraft(draftStorage, savedKey);
      // 确认放弃即清内存变更（2026-10-06 逐任务评审 P2）：只删存储项时 changes 存活到
      // commitSubject，主体/类型切换完成前的失败窗口内 persistDraft 会按旧快照错分区重建草稿
      grantStore.discardChanges();
      return true;
    } catch {
      return false;
    }
  }

  async function handleSelectSubject(context: GrantContext): Promise<boolean> {
    if (
      grantStore.context?.roleTypeCode === context.roleTypeCode &&
      grantStore.context?.roleExternalId === context.roleExternalId
    ) {
      // 同主体 no-op（review P1-1 场景 1）：当前主体 A 的点击必须作废在途的
      // 后选主体请求——A 只推进 hook 代际时 B 的 selectSubject 仍会提交 context=B，
      // 树高亮 A 但保存作用于 B。故此处同时作废 store 层在途（cancelPending）；
      // 在途加载的 finally 因代际过期不清理 → 同步复位 matrixLoading 防骨架屏卡死
      ++matrixToken;
      matrixLoading.value = false;
      grantStore.cancelPending();
      // 消费残留 query（评审问题 5 防御）
      if (route.query.roleExternalId === context.roleExternalId) {
        router.replace({
          query: { ...route.query, roleExternalId: undefined }
        });
      }
      // T-FE-038：上次加载失败但 context 已提交（矩阵空）→ 重试加载当前类型
      if (
        !matrixLoading.value &&
        currentTypeCode.value != null &&
        resourceForest.value.length === 0
      ) {
        loadMatrixForType({ typeCode: currentTypeCode.value }).catch(() => {});
      }
      return true;
    }
    // 确认弹窗（模态）期间在途请求可正常完成；确认通过后才取得交互所有权
    if (!(await confirmDiscardIfDirty())) return false;
    const gen = ++matrixToken;
    // 在途加载的 finally 因代际过期不清理 → 同步复位（防骨架屏卡死）
    matrixLoading.value = false;
    grantStore.cancelPending();
    // §2.2 默认矩阵类型：上次选择（localStorage 按 subjectType 隔离）或候选第一个；
    // 候选全集为空 → 仅提交主体上下文，矩阵区 el-empty 空态（S8：候选为空）
    const typeCode = resolveDefaultTypeCode();
    if (typeCode == null) {
      try {
        // review P1-2/P2-4：类型标记 + 主体基线**并行预取**（均无副作用）→ 全部成功
        // 后 commitSubject 原子提交；任一读失败时 context 未提交（杜绝部分提交）
        const [markResp, baseline] = await Promise.all([
          getRolePermissionList({
            domainCode: context.domainCode,
            roleTypeCode: context.roleTypeCode,
            roleExternalId: context.roleExternalId,
            includeChildren: false
          }),
          grantStore.prepareBaseline(context, null)
        ]);
        // 代际校验：读请求期间新交互（cancelPending 使预取过期返回 null）→ 放弃
        if (gen !== matrixToken) return false;
        if (baseline === null) return false;
        if (!grantStore.commitSubject(context, baseline)) return false;
        // 提交成功才写入"已有权限类型"标记
        const types = new Set<string>();
        for (const item of markResp.items ?? []) {
          types.add(item.resourceTypeCode);
        }
        subjectPermissionTypes.value = [...types].sort();
      } catch (error: any) {
        // 代际校验：过期请求的失败提示无意义（且不得回滚后选主体的状态）
        if (gen !== matrixToken) return false;
        message(error.message || "加载权限配置失败", { type: "error" });
        return false;
      }
      // 补加载（T-FE-038 review P1-2）：候选可能在标记/提交期间才就绪——
      // 本流程尚未触发加载（matrixToken === gen）则补触发；补加载自身递增一次（gen+1）
      if (gen === matrixToken) {
        const resolved = resolveDefaultTypeCode();
        if (resolved != null) {
          currentTypeCode.value = resolved;
          try {
            await loadMatrixForType({ typeCode: resolved });
          } catch (error: any) {
            // 仅允许本流程的这一次补加载（gen+1）；期间新交互 → 放弃提示
            if (matrixToken !== gen + 1) return false;
            message(error.message || "加载权限配置失败", { type: "error" });
          }
        }
      }
      // 后处理守卫：恰好允许本流程的补加载（gen+1）；任何新交互 → 放弃 query 消费
      if (matrixToken !== gen && matrixToken !== gen + 1) return false;
      if (route.query.roleExternalId === context.roleExternalId) {
        router.replace({
          query: { ...route.query, roleExternalId: undefined }
        });
      }
      return true;
    }
    const prevTypeCode = currentTypeCode.value;
    currentTypeCode.value = typeCode;
    try {
      // 主体切换 + 默认类型：loadMatrixForType 内"读请求全部成功后才统一提交主体"（review P1-2）
      const ok = await loadMatrixForType({
        typeCode,
        subject: context
      });
      if (!ok) {
        // 代际校验：加载期间新交互（类型切换等）→ 放弃回滚（不得取消后选类型）
        if (matrixToken !== gen + 1) return false;
        // store 拒绝（saving 冻结等）→ 回滚类型选择，
        // 避免"下拉已切新类型 + 矩阵空（树/操作列已清空）"不一致态
        currentTypeCode.value = prevTypeCode;
        return false;
      }
      // 代际校验：过期则放弃后处理（后选主体的流程会消费自己的 query）
      if (matrixToken !== gen + 1) return false;
    } catch (error: any) {
      // 代际校验：过期不回滚 currentTypeCode（可能已被后选主体/类型设置）
      if (matrixToken !== gen + 1) return false;
      currentTypeCode.value = prevTypeCode;
      message(error.message || "加载权限配置失败", { type: "error" });
      return false;
    }
    // 一次性入口指令消费：预选成功后移除 query（问题 6）
    if (route.query.roleExternalId === context.roleExternalId) {
      router.replace({
        query: { ...route.query, roleExternalId: undefined }
      });
    }
    return true;
  }

  /**
   * 矩阵数据加载管线（§3.6 类型切换与主体切换共用）。
   * - 步骤 1（未保存变更确认）/步骤 2（清空旧数据）由调用方与 store action 完成；
   *   本函数负责：清空旧矩阵/旧操作列 → 三类数据并行查询
   *   （角色权限记录 store action + 当前类型资源树 + 当前类型操作列）→ 全部完成后构建。
   * - matrixToken 请求序号守卫（S8-8）：快速连续切换 A→B→C，A/B 迟到响应被丢弃。
   * - subject 传入 = 主体切换（store.selectSubject 原子提交 context）；缺省 = 类型切换
   *   （store.switchMatrixType 立即清空 baseline）。
   */
  async function loadMatrixForType(opts: {
    typeCode: string;
    subject?: GrantContext;
  }): Promise<boolean> {
    const token = ++matrixToken;
    matrixLoading.value = true;
    // 旧类型详情层数据已失效 → 关闭（T-FE-038：详情层记录绑定旧类型）
    drawerVisible.value = false;
    // 生效视图随矩阵上下文一并失效（评审 P2）：旧主体/旧类型的视图不残留到加载失败态，
    // 且在途预览响应因令牌过期不得写回新上下文
    resetEffectiveState();
    // §3.6 步骤 2：清空旧矩阵（资源行 + ALL 虚拟行 + 单元格状态）与旧操作列
    resourceForest.value = [];
    operationDefs.value = [];
    try {
      const subject = opts.subject ?? grantStore.context;
      if (!subject) return false;
      if (opts.subject) {
        // 主体切换（review P1-2 + P2-4）：四类读取**并行**（资源树/操作列/类型标记/
        // prepareBaseline 无副作用预取主体权限记录），全部成功并校验代际后才 commitSubject
        // 原子提交（context+baseline，无网络）；任一读失败整体失败、context 不提交，
        // 杜绝"树/操作/标记失败但主体已切换"的部分提交
        const [treeResp, opResp, markResp, baseline] = await Promise.all([
          getResourceTree({
            resourceTypeCode: opts.typeCode,
            enabledOnly: true
          }),
          getOperationList({ resourceTypeCode: opts.typeCode }),
          // 全量主权限查询一次 → "已有权限类型"标记（§2.2 标记/排序；
          // 缺省 resourceTypeCode 返回全量，兼容契约 §6.4）
          getRolePermissionList({
            domainCode: opts.subject.domainCode,
            roleTypeCode: opts.subject.roleTypeCode,
            roleExternalId: opts.subject.roleExternalId,
            includeChildren: false
          }),
          grantStore.prepareBaseline(opts.subject, opts.typeCode)
        ]);
        // 序号守卫：读取期间新交互（cancelPending 使预取过期返回 null）→ 不提交
        if (token !== matrixToken) return false;
        if (baseline === null) return false;
        if (!grantStore.commitSubject(opts.subject, baseline)) return false;
        resourceForest.value = (treeResp.items ?? [])
          .map(it => it.root)
          .filter(Boolean) as ResourceTreeNode[];
        operationDefs.value = (opResp.items ?? [])
          .map(op => ({
            id: op.id,
            code: op.code,
            name: op.name,
            resourceTypeCode: op.resourceTypeCode
          }))
          .sort((a, b) => a.id - b.id);
        // 操作列配置清理：当前类型操作定义中已不存在的操作码（§3.2）
        pruneHiddenColumns(operationDefs.value);
        const types = new Set<string>();
        for (const item of markResp.items ?? []) {
          types.add(item.resourceTypeCode);
        }
        subjectPermissionTypes.value = [...types].sort();
        await restoreDraft(token);
        // 生效视图（后端单一权威）：空 plan 基线；恢复出的草稿由 changes watcher 刷新草稿态
        await reloadBaselineEffective();
        return true;
      }
      // 类型切换：switchMatrixType（立即清空 baseline）与读请求并行（不提交 context，
      // 无部分提交问题；失败不回滚，§3.6 步骤 2 语义）
      const [storeOk, treeResp, opResp] = await Promise.all([
        grantStore.switchMatrixType(opts.typeCode),
        getResourceTree({ resourceTypeCode: opts.typeCode, enabledOnly: true }),
        getOperationList({ resourceTypeCode: opts.typeCode })
      ]);
      // 序号守卫：过期请求不写任何状态
      if (token !== matrixToken) return false;
      // store 拒绝（saving 冻结/无 context/内部过期）：丢弃树/操作，避免与新旧 baseline 不一致
      if (!storeOk) return false;
      resourceForest.value = (treeResp.items ?? [])
        .map(it => it.root)
        .filter(Boolean) as ResourceTreeNode[];
      operationDefs.value = (opResp.items ?? [])
        .map(op => ({
          id: op.id,
          code: op.code,
          name: op.name,
          resourceTypeCode: op.resourceTypeCode
        }))
        .sort((a, b) => a.id - b.id);
      // 操作列配置清理：当前类型操作定义中已不存在的操作码（§3.2）
      pruneHiddenColumns(operationDefs.value);
      await restoreDraft(token);
      // 生效视图（后端单一权威）：空 plan 基线；恢复出的草稿由 changes watcher 刷新草稿态
      await reloadBaselineEffective();
      return true;
    } catch (error) {
      if (token !== matrixToken) return false;
      throw error;
    } finally {
      if (token === matrixToken) {
        matrixLoading.value = false;
      }
    }
  }

  /** 类型切换（§3.6）：未保存变更确认（取消则中止）→ 清空 → 并行查询 → 构建 → 骨架屏 */
  async function handleSwitchType(typeCode: string): Promise<boolean> {
    if (typeCode === currentTypeCode.value) return true;
    if (grantStore.isSaving) {
      message("正在保存中，请稍后再切换", { type: "warning" });
      return false;
    }
    // review P1-1：仅用 selectingKey 判断"主体切换中"——baselineLoading 同时由
    // switchMatrixType 设置（类型 B 加载中选 C 时误拦，违反 A→B→C 最终为 C 验收），
    // 不能用共享的 baselineLoading；主体切换保护由 selectingKey（P1-2 按 key 值清理）
    // 独立承担，快速类型切换不受主体基线加载影响
    if (selectingKey.value != null) {
      message("主体切换中，请稍后再切换类型", { type: "warning" });
      return false;
    }
    if (!(await confirmDiscardIfDirty())) return false;
    currentTypeCode.value = typeCode;
    try {
      const ok = await loadMatrixForType({ typeCode });
      if (!ok) return false;
      return true;
    } catch (error: any) {
      message(error.message || "加载类型数据失败", { type: "error" });
      return false;
    }
  }

  // ========== 主体选择 UI 状态（受控协议，问题 3+6） ==========

  type SubjectTreeExpose = {
    loadTree: () => Promise<void>;
    findNode: (
      externalId: string,
      roleTypeCode?: string
    ) => SubjectTreeNode | null;
    preselect: (externalId: string) => void;
  };
  const subjectTreeRef = ref<SubjectTreeExpose | null>(null);
  const activeKey = ref<string | null>(null);
  const selectingKey = ref<string | null>(null);
  const refreshInFlight = ref(false);

  /** 冻结态（saving/切换期间，评审问题 3+4：禁用所有写入口） */
  const frozen = computed(
    () =>
      grantStore.isSaving ||
      grantStore.baselineLoading ||
      selectingKey.value != null
  );

  /**
   * 主体选择调用序号（review 复核 should-fix）：selectingKey 清理仅由最新调用执行——
   * 同主体读取在途时再次点击（树面板仅 isSaving 时 disabled），旧流程的 finally 不得
   * 清掉新流程的选择状态（否则窗口期 selectingKey=null + baselineLoading=false 时
   * 类型切换保护被绕过，切类型作废新流程的读取 → 主体切换静默失败）
   */
  let selectSeq = 0;

  async function onSelectSubject(payload: {
    key: string;
    context: GrantContext;
  }) {
    const seq = ++selectSeq;
    selectingKey.value = payload.key;
    try {
      const ok = await handleSelectSubject(payload.context);
      if (ok) {
        activeKey.value = payload.key;
      }
    } finally {
      // 仅最新调用清理（过期流程的 finally 不清新流程的选择状态）
      if (seq === selectSeq) {
        selectingKey.value = null;
      }
    }
  }

  /**
   * 刷新树 + 预选/当前主体处理（问题 6）。
   * single-flight 防止 onMounted/onActivated/watch 并发重复加载。
   */
  async function refreshAndPreset() {
    if (refreshInFlight.value) return;
    refreshInFlight.value = true;
    try {
      await subjectTreeRef.value?.loadTree();
      const externalId = route.query.roleExternalId;
      const hasQuery = typeof externalId === "string" && externalId;
      const ctx = grantStore.context;
      // 无 query 时才查当前主体角色是否仍在树中（有 query 走 preset 分支）
      const node =
        !hasQuery && ctx
          ? (subjectTreeRef.value?.findNode(
              ctx.roleExternalId,
              ctx.roleTypeCode
            ) ?? null)
          : null;
      const action = decideRefreshAction({
        queryExternalId: externalId,
        context: ctx,
        node
      });
      switch (action.kind) {
        case "preset": {
          // 角色入口限定 BASIC_ROLE；组织入口不限（sys_org.id 全表唯一，组织/岗位共用 id 空间）
          const found = subjectTreeRef.value?.findNode(
            action.externalId,
            subjectType.value === "ORG" ? undefined : "BASIC_ROLE"
          );
          if (!found) {
            if (!(await confirmDiscardIfDirty())) {
              // 放弃跳转时回到草稿所属入口，避免下次刷新用另一类主体树误清旧草稿。
              const current = grantStore.context;
              await router.replace({
                query: {
                  ...route.query,
                  subjectType:
                    current?.roleTypeCode === "ORG" ||
                    current?.roleTypeCode === "POSITION"
                      ? "ORG"
                      : "ROLE",
                  roleExternalId: undefined
                }
              });
              await nextTick();
              await subjectTreeRef.value?.loadTree();
              break;
            }
            // 确认后清空旧主体并消费失效预选，作废在途响应防止旧主体复活。
            ++matrixToken;
            matrixLoading.value = false;
            resetEffectiveState();
            grantStore.cancelPending();
            grantStore.resetAll();
            activeKey.value = null;
            router.replace({
              query: { ...route.query, roleExternalId: undefined }
            });
            message(
              `未找到指定${subjectLabel.value}或该主体已停用，请重新选择`,
              {
                type: "warning"
              }
            );
            break;
          }
          if (isSamePresetSubject(grantStore.context, found)) {
            // 同主体 no-op：同步名称 + 消费 query（不重载 baseline，评审问题 5）；
            // 双字段比对防跨入口 id 碰撞（角色业务键 "1" vs 组织 id "1"，评审 P1）
            grantStore.syncDisplayName(found.name);
            router.replace({
              query: { ...route.query, roleExternalId: undefined }
            });
          } else {
            // 不同主体：preselect -> handleSelectSubject -> selectSubject + router.replace
            subjectTreeRef.value?.preselect(action.externalId);
          }
          break;
        }
        case "syncName":
          // 角色仍存在：同步改名，不重载 baseline（问题 6）
          grantStore.syncDisplayName(action.displayName);
          break;
        case "clearSubject":
          // 主体已删除：清空主体 + 提示（review 复核 should-fix：先作废 hook 代际与
          // store 在途——否则先读后提交流程的 prepareBaseline 已成功返回后，树/操作/标记
          // 在途时触发本分支，resetAll 后 Promise.all 恢复仍通过 token 校验复活已清空的主体）。
          // 文案用中性「当前主体」（跨入口残留 context 被清时按入口称呼会指称不准，评审 P3）
          ++matrixToken;
          matrixLoading.value = false;
          resetEffectiveState();
          grantStore.cancelPending();
          grantStore.resetAll();
          activeKey.value = null;
          message("当前主体已不存在，请重新选择", {
            type: "warning"
          });
          break;
        case "none":
          break;
      }
    } finally {
      refreshInFlight.value = false;
    }
  }

  // ========== 授权弹窗（§4；触发：无权限单元格 / 工具栏授权按钮） ==========

  const dialogVisible = ref(false);
  const dialogInitial = ref<{
    operationCode?: string;
    resourceTypeCode?: string;
    resourceCode?: string | null;
    codeType?: string | null;
    scopeMode?: "INSTANCE" | "ALL";
  }>({});

  function openGrantDialog(initial: typeof dialogInitial.value = {}) {
    if (capability.value !== "edit") {
      message("当前为只读视图，无授权权限", { type: "warning" });
      return;
    }
    if (frozen.value) {
      message("正在保存或切换主体，请稍后", { type: "warning" });
      return;
    }
    dialogInitial.value = initial;
    dialogVisible.value = true;
  }

  function handleDialogConfirm(changes: DraftChange[]) {
    grantStore.applyChanges(changes);
    dialogVisible.value = false;
  }

  // ========== 详情层（§5；触发：有权限单元格点击） ==========

  const drawerVisible = ref(false);
  /** 详情目标：单元格（资源行 × 操作列） */
  const drawerTarget = ref<{
    resourceTypeCode: string;
    resourceCode: string | null;
    codeType: string | null;
    resourceName: string;
    operationCode: string;
    scopeMode: "INSTANCE" | "ALL";
  } | null>(null);

  function openDetail(target: NonNullable<typeof drawerTarget.value>) {
    drawerTarget.value = target;
    drawerVisible.value = true;
  }

  /** 详情目标分组键下的全部生效记录（MANUAL + AUTO_DEP 并列，§3.3） */
  const drawerRecords = computed<EffectiveRecord[]>(() => {
    const target = drawerTarget.value;
    if (!target) return [];
    return effective.value.mains.filter(record => {
      if (record.resourceTypeCode !== target.resourceTypeCode) return false;
      if ((record.resourceCode ?? null) !== target.resourceCode) return false;
      if ((record.codeType ?? null) !== target.codeType) return false;
      if (record.scopeMode !== target.scopeMode) return false;
      // 一行一操作（T-ACCESS-172）：operationCode 相等即命中；覆盖/继承投影来源
      // 由后端生效视图（sourceChain 单元格来源链）表达，记录列表只列直接记录
      return record.operationCode === target.operationCode;
    });
  });

  /** 子权限（详情层 Tab2）：按父记录 id 分组（含草稿虚拟挂载） */
  function childrenOf(record: EffectiveRecord): EffectiveRecord[] {
    if (record.draftMark === "add" && record.changeId) {
      return (
        effective.value.childrenByParent.get(draftParentKey(record.changeId)) ??
        []
      );
    }
    return (
      effective.value.childrenByParent.get(persistedParentKey(record.id)) ?? []
    );
  }

  // ========== 保存 / 放弃（§6.4 单入口） ==========

  async function handleSaveAll() {
    // 单类型矩阵：保存响应按当前类型过滤（filterBaselineByType，review P1-1）
    const ok = await grantStore.saveAll(currentTypeCode.value);
    if (ok) {
      // T-FE-038 review P2-2：保存成功后刷新"已授权类型"标记（subjectPermissionTypes 仅标记/排序用）——
      // 新增首条主权限 → 当前类型加入标记；删除最后一条 → 移出标记。
      // baseline 已按当前类型过滤（filterBaselineByType），主权限是否为空即类型是否有授权。
      const typeCode = currentTypeCode.value;
      if (typeCode != null) {
        const hasMain = grantStore.baseline.some(r => r.dependOn == null);
        const types = new Set(subjectPermissionTypes.value);
        if (hasMain) {
          types.add(typeCode);
        } else {
          types.delete(typeCode);
        }
        subjectPermissionTypes.value = [...types].sort();
      }
      // T-ACCESS-175：保存后刷新公共条件列表（他人新增条件名称/表达式可回显；
      // 内联条件不再入列，随授权行 inlineCondition 回显）
      await refreshConditions();
      // 保存成功 → 基线生效视图按新事实重载（changes 已清空，watcher 不再触发草稿态刷新）
      await reloadBaselineEffective();
      message("保存成功", { type: "success" });
    } else if (grantStore.submit.kind === "saveFailed") {
      if (grantStore.submit.reloadedBaseline) {
        // 20082 版本冲突重定基后同步刷新条件列表（他人新增公共条件可回显）与基线生效视图；changes 经 store 原地重定基
        // （rebaseUpdateChangesOnBaseline 不换数组引用，changes watcher 不触发）——草稿态
        // 由 reloadBaselineEffective 尾部按存留草稿显式重算（评审 C1/P2 修复），
        // 否则新基线独有来源（他人新增行）被集合差误标红（remove）
        await refreshConditions();
        await reloadBaselineEffective();
      }
      // 失败条目保留标红、整体重试；文案经错误码映射（DoD-1）
      message(grantStore.submit.message, { type: "error" });
    }
  }

  async function handleRevertAll() {
    if (!grantStore.isDirty) return;
    try {
      await ElMessageBox.confirm(
        `确认放弃全部 ${grantStore.changeCount} 条未保存变更？`,
        "放弃全部",
        { confirmButtonText: "放弃", cancelButtonText: "取消", type: "warning" }
      );
    } catch {
      return;
    }
    grantStore.revertAll();
  }

  // ========== 变更清单定位（§6.3：滚动矩阵到对应单元格并闪烁） ==========

  const locateRequest = ref<{
    resourceTypeCode: string;
    resourceCode: string | null;
    codeType: string | null;
    operationCode: string | null;
    ts: number;
  } | null>(null);

  /**
   * 变更定位（§6.3：滚动矩阵到对应单元格并闪烁）。
   * T-FE-038 review P2-4：子权限变更（含跨类型子权限）投影到父主权限单元格
   * （父一定在当前类型矩阵内）；主权限变更用自身定位。
   */
  function handleLocateChange(change: DraftChange) {
    const parent = parentLocateOf(
      change,
      grantStore.changes,
      effective.value.mains
    );
    const target = parent ?? {
      resourceTypeCode: change.summary.resourceTypeCode,
      resourceCode: change.summary.resourceCode,
      codeType: change.summary.codeType,
      operationCode: change.summary.operationCode
    };
    locateRequest.value = {
      ...target,
      ts: Date.now()
    };
  }

  // ========== 离开保护（§6.5：路由切换/刷新/切换主体 → 确认提示） ==========

  onBeforeRouteLeave(async () => {
    if (isSessionTerminated()) {
      persistDraft();
      suppressDraftStorage = true;
      ++matrixToken;
      resetEffectiveState();
      grantStore.resetAll();
      activeKey.value = null;
      suppressDraftStorage = false;
      return true;
    }
    // saving 优先拦截（评审问题 1）：请求已发出不可放弃，禁止离开且不提供放弃选项
    if (grantStore.isSaving) {
      message("正在保存，禁止离开", { type: "warning" });
      return false;
    }
    // 未保存离开拦截（§6.5）：确认放弃 → 清空草稿放行（keepAlive 下组件不销毁，需显式回滚）
    if (!grantStore.isDirty) return true;
    const ok = await confirmDiscardIfDirty();
    if (ok) grantStore.revertAll();
    return ok;
  });

  function handleBeforeUnload(event: BeforeUnloadEvent) {
    // dirty 或 saving 均拦截（评审问题 1：saving 期间刷新/关闭也禁止；returnValue 兼容浏览器）
    if (grantStore.isDirty || grantStore.isSaving) {
      event.preventDefault();
      event.returnValue = "";
    }
  }

  // ========== 生命周期 ==========

  onMounted(() => {
    loadDeps();
    window.addEventListener("beforeunload", handleBeforeUnload);
    // 首次加载树（onActivated 也会触发，single-flight 去重，问题 6）
    refreshAndPreset();
  });

  onActivated(() => {
    const currentOwner = readDraftOwner();
    if (
      currentOwner &&
      (currentOwner.userId !== draftOwner?.userId ||
        currentOwner.tenantId !== draftOwner?.tenantId)
    ) {
      suppressDraftStorage = true;
      ++matrixToken;
      resetEffectiveState();
      grantStore.resetAll();
      activeKey.value = null;
      draftOwner = currentOwner;
      lastStoredKey = null;
      suppressDraftStorage = false;
    }
    // keep-alive 重入刷新树（覆盖新建/改名/删除/层级/关联变化，问题 6）
    refreshAndPreset();
  });

  // 已激活时 query 更新（角色管理页跳转）：预选（问题 6；空 query 忽略）
  watch(
    () => route.query.roleExternalId,
    externalId => {
      if (typeof externalId !== "string" || !externalId) return;
      refreshAndPreset();
    },
    { flush: "post" }
  );

  onBeforeUnmount(() => {
    persistDraft();
    stopDraftStorage();
    window.removeEventListener("beforeunload", handleBeforeUnload);
    // review P1-3：卸载必须先作废 hook 代际（++matrixToken）——resetAll 只能作废已启动的
    // store 请求；先读后提交的读阶段在途请求若未被代际作废，卸载后仍会通过 token 校验
    // 并 commitSubject 向全局 store 提交主体（甚至继续路由后处理）
    ++matrixToken;
    matrixLoading.value = false;
    resetEffectiveState();
    grantStore.cancelPending();
    grantStore.resetAll();
  });

  return {
    // 主体/门控
    subjectType,
    canView,
    canManage,
    capability,
    grantStore,
    // 依赖数据
    /** 全量资源森林（授权弹窗子权限配置器与详情层使用，子权限可跨类型） */
    allResourceForest,
    /** 全量操作定义（授权弹窗子权限配置器与详情层使用） */
    allOperationDefs,
    resourceForest,
    operationDefs,
    conditions,
    depsLoading,
    /** 🔧 T-FE-018：TYPE_DEFINITION:VIEW 软依赖降级态（true=类型下拉/矩阵区禁用+重试） */
    typePermDenied,
    retryLoadDeps,
    /** 授予页重试在途标记（T-FE-048 评审 P3-3）：重试按钮 loading 消费 */
    retryInFlight,
    // 矩阵上下文（T-FE-038）
    typeCandidates,
    currentTypeCode,
    subjectPermissionTypes,
    matrixLoading,
    // 查看态
    includeResourceInherit,
    includeOpInherit,
    resourceKeyword,
    hiddenColumnCodes,
    // 派生
    effective,
    sourceChain,
    effectiveTruncated,
    unionColumns,
    visibleColumns,
    // 主体选择
    handleSelectSubject,
    handleSwitchType,
    confirmDiscardIfDirty,
    subjectTreeRef,
    activeKey,
    selectingKey,
    onSelectSubject,
    frozen,
    /** 树刷新+预选编排（生命周期驱动；暴露供回归测试锁定预选失败分支的状态清理） */
    refreshAndPreset,
    // 弹窗
    dialogVisible,
    dialogInitial,
    openGrantDialog,
    handleDialogConfirm,
    // 详情层
    drawerVisible,
    drawerTarget,
    drawerRecords,
    openDetail,
    childrenOf,
    // 保存/放弃
    handleSaveAll,
    refreshConditions,
    handleRevertAll,
    // 定位
    locateRequest,
    handleLocateChange
  };
}
