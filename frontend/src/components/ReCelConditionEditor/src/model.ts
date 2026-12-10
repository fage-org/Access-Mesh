import { computed, reactive, type ComputedRef, type Ref, ref } from "vue";
import {
  buildBasicCel,
  createEmptyBasicItem,
  isBasicRulesComplete,
  isValidCidrInput,
  parseBasicCel,
  type BasicItem,
  type BasicLogic,
  type BasicRules
} from "@/utils/cel-basic-rules";

export type CelEditorMode = "basic" | "advanced";

/** 基础模式的一行条件项；key 只用于 v-for，切换类型时整项替换 */
export interface CelEditorRow {
  key: number;
  data: BasicItem;
}

export interface CelEditorModelOptions {
  /** 取宿主当前持有的表达式（modelValue） */
  getExpression: () => string;
  /** 表达式变化通知宿主（emit update:modelValue） */
  setExpression: (text: string) => void;
  /** 无法切回基础模式、网段片段被忽略等提示 */
  notify: (text: string) => void;
}

export interface CelEditorModel {
  mode: Ref<CelEditorMode>;
  logic: Ref<BasicLogic>;
  rows: Ref<CelEditorRow[]>;
  /** 网段输入框的临时文本（key = 行 key），删行或切类型时随之清理 */
  cidrInputs: Record<number, string>;
  basicRules: ComputedRef<BasicRules>;
  basicComplete: ComputedRef<boolean>;
  /** 基础模式存在未填完或取值自相矛盾的条件项时为 true（供宿主拦截提交） */
  basicIncomplete: ComputedRef<boolean>;
  /** 当前表单对应的表达式（未填完的条件项不输出），只用于预览 */
  basicPreview: ComputedRef<string>;
  /** 按宿主的表达式（重新）初始化：挂载时与宿主重置表达式时调用；宿主回写模型刚给出的值不算重置 */
  reset: (expression: string) => void;
  /** 基础模式改动后同步到宿主：全部填完生成表达式、删空全部条件项给出空串；有未填完项时不覆写宿主已有表达式 */
  syncFromBasic: () => void;
  addRow: () => void;
  removeRow: (index: number) => void;
  changeType: (row: CelEditorRow, type: BasicItem["type"]) => void;
  addCidr: (row: CelEditorRow) => void;
  removeCidr: (row: CelEditorRow, cidr: string) => void;
  /** 切换模式（模式单选组的取值） */
  requestMode: (value: unknown) => void;
  /** 高级模式输入 */
  editExpression: (text: string) => void;
}

/**
 * CEL 双模式编辑器的模式与草稿生命周期（自 SFC 抽出，形态对齐 ReOrgTreePanel/src/model.ts）。
 *
 * 值与完整性分离：
 * - 基础模式条件项全部填完 → 生成规范文本交给宿主；全部删空 → 交给宿主空串；
 * - 基础模式存在未填完的条件项 → 不覆写宿主已有表达式（避免切到高级模式或切换聚焦槽位时丢失
 *   已填好的条件项），同时将 `basicIncomplete` 置为 true，由宿主在提交前以明确提示拦截。
 * - 切到高级模式：输入框保留宿主当前文本，记录离开时的文本快照；文本没被改过时切回基础模式
 *   原样恢复未填完的表单草稿；文本被改过时按新文本解析重建表单（解析不了提示并留在高级模式）。
 */
export function createCelEditorModel(
  options: CelEditorModelOptions
): CelEditorModel {
  const mode = ref<CelEditorMode>("advanced");
  const logic = ref<BasicLogic>("AND");
  const rows = ref<CelEditorRow[]>([]);
  const cidrInputs = reactive<Record<number, string>>({});
  let rowSeq = 0;
  /** 最近一次交给宿主的文本：宿主回写同一个值时不算外部重置 */
  let lastEmitted: string | null = null;
  /** 离开基础模式时宿主持有的表达式快照：用于切回基础模式判断高级模式是否改过文本 */
  let expressionOnLeaveBasic: string | null = null;

  function loadRows(items: BasicItem[]) {
    rows.value = items.map(data => ({ key: ++rowSeq, data }));
    Object.keys(cidrInputs).forEach(key => delete cidrInputs[Number(key)]);
  }

  function reset(expression: string) {
    if (expression === lastEmitted) return;
    lastEmitted = expression;
    expressionOnLeaveBasic = null;
    const parsed = parseBasicCel(expression);
    logic.value = parsed?.logic ?? "AND";
    loadRows(parsed?.items ?? []);
    mode.value = parsed ? "basic" : "advanced";
  }

  const basicRules = computed<BasicRules>(() => ({
    logic: logic.value,
    items: rows.value.map(row => row.data)
  }));
  const basicComplete = computed(() => isBasicRulesComplete(basicRules.value));
  const basicIncomplete = computed(
    () =>
      mode.value === "basic" && rows.value.length > 0 && !basicComplete.value
  );
  const basicPreview = computed(() =>
    buildBasicCel(basicRules.value.logic, basicRules.value.items)
  );

  function emitExpression(text: string) {
    lastEmitted = text;
    options.setExpression(text);
  }

  function syncFromBasic() {
    if (rows.value.length === 0) {
      emitExpression("");
      return;
    }
    if (basicComplete.value) {
      emitExpression(basicPreview.value);
    }
  }

  function addRow() {
    rows.value.push({
      key: ++rowSeq,
      data: createEmptyBasicItem("DATE_RANGE")
    });
    syncFromBasic();
  }

  function removeRow(index: number) {
    const removed = rows.value.splice(index, 1)[0];
    if (removed) delete cidrInputs[removed.key];
    syncFromBasic();
  }

  function changeType(row: CelEditorRow, type: BasicItem["type"]) {
    row.data = createEmptyBasicItem(type);
    delete cidrInputs[row.key];
    syncFromBasic();
  }

  function addCidr(row: CelEditorRow) {
    const raw = (cidrInputs[row.key] ?? "").trim();
    if (!raw) return;
    // 逗号、换行、空格分隔批量录入；形态非法的片段拦截不录入
    const pieces = raw.split(/[\s,]+/).filter(Boolean);
    const invalid = pieces.filter(piece => !isValidCidrInput(piece));
    if (invalid.length > 0) {
      options.notify(`已忽略非法 IP 或网段：${invalid.join("、")}`);
    }
    if (row.data.type === "IP_WHITELIST" || row.data.type === "IP_BLACKLIST") {
      for (const piece of pieces) {
        if (isValidCidrInput(piece) && !row.data.cidrs.includes(piece)) {
          row.data.cidrs.push(piece);
        }
      }
    }
    cidrInputs[row.key] = "";
    syncFromBasic();
  }

  function removeCidr(row: CelEditorRow, cidr: string) {
    if (row.data.type === "IP_WHITELIST" || row.data.type === "IP_BLACKLIST") {
      row.data.cidrs = row.data.cidrs.filter(item => item !== cidr);
    }
    syncFromBasic();
  }

  function requestMode(value: unknown) {
    const next: CelEditorMode = value === "basic" ? "basic" : "advanced";
    if (next === mode.value) return;
    if (next === "advanced") {
      expressionOnLeaveBasic = options.getExpression();
      mode.value = "advanced";
      return;
    }
    const expression = options.getExpression();
    // 高级模式未改过文本且基础表单里还留着草稿（切到高级模式看了一眼又切回来）：原样恢复草稿
    if (
      expressionOnLeaveBasic !== null &&
      expression === expressionOnLeaveBasic &&
      rows.value.length > 0
    ) {
      expressionOnLeaveBasic = null;
      mode.value = "basic";
      return;
    }
    const parsed = parseBasicCel(expression);
    if (!parsed) {
      options.notify("当前表达式无法用基础表单表示，请在高级模式编辑");
      return;
    }
    expressionOnLeaveBasic = null;
    logic.value = parsed.logic;
    loadRows(parsed.items);
    mode.value = "basic";
  }

  function editExpression(text: string) {
    emitExpression(text);
  }

  return {
    mode,
    logic,
    rows,
    cidrInputs,
    basicRules,
    basicComplete,
    basicIncomplete,
    basicPreview,
    reset,
    syncFromBasic,
    addRow,
    removeRow,
    changeType,
    addCidr,
    removeCidr,
    requestMode,
    editExpression
  };
}
