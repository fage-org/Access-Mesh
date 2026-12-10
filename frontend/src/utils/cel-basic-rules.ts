/**
 * CEL 条件基础模式：表单模型与表达式互转（T-ACCESS-176，重构方案 §7.1「前端双模式编辑」）。
 *
 * 基础模式用可视化表单（日期范围 / 时间范围 / 星期 / IP 白名单 / IP 黑名单）拼出条件项，
 * 全部条件项用同一个逻辑（全部满足 / 任一满足）连接。本模块负责：
 * - 把条件项生成规范 CEL（`buildBasicCel`）；
 * - 把完全落在基础模型内的表达式解析回条件项（`parseBasicCel`）。
 * 解析不了的表达式（引用 subject.* / resource.*、且与或混用等）返回 null，
 * 由调用方留在高级模式按文本编辑。
 *
 * 生成文本与服务端规范化文本同形（perm-common `CelConditionRuntime`：字符串统一双引号、
 * 列表逗号后带空格、黑名单写成 `!(cidrMatch(...))`），所以基础模式保存的表达式重新打开时能
 * 原样解析回表单。解析只接受能无损转回条件项的写法：转回去会改变语义的文本一律拒绝。
 *
 * 零依赖纯函数，供编辑器组件与单测引用。
 */

export type BasicLogic = "AND" | "OR";

export type BasicItem =
  | { type: "DATE_RANGE"; startDate: string; endDate: string }
  | { type: "TIME_RANGE"; startTime: string; endTime: string }
  | { type: "DAY_OF_WEEK"; days: number[] }
  | { type: "IP_WHITELIST"; cidrs: string[] }
  | { type: "IP_BLACKLIST"; cidrs: string[] };

export type BasicRules = {
  logic: BasicLogic;
  items: BasicItem[];
};

export const BASIC_LOGIC_OPTIONS = [
  { label: "全部满足（且）", value: "AND" },
  { label: "任一满足（或）", value: "OR" }
] as const;

export const BASIC_ITEM_TYPE_OPTIONS = [
  { label: "日期范围", value: "DATE_RANGE" },
  { label: "时间范围", value: "TIME_RANGE" },
  { label: "星期", value: "DAY_OF_WEEK" },
  { label: "IP 白名单", value: "IP_WHITELIST" },
  { label: "IP 黑名单", value: "IP_BLACKLIST" }
] as const;

/** request.dayOfWeek 取值 1..7，周一 = 1。 */
export const WEEKDAY_OPTIONS = [
  { label: "周一", value: 1 },
  { label: "周二", value: 2 },
  { label: "周三", value: 3 },
  { label: "周四", value: 4 },
  { label: "周五", value: 5 },
  { label: "周六", value: 6 },
  { label: "周日", value: 7 }
] as const;

const DATE_PATTERN = /^\d{4}-\d{2}-\d{2}$/;
const TIME_PATTERN = /^([01]\d|2[0-3]):[0-5]\d$/;

/** 严格公历日期校验（YYYY-MM-DD 且为真实存在的日期，拒绝 2026-02-31 / 2026-99-99 等非法日期）。 */
function isValidCalendarDate(value: string): boolean {
  if (!DATE_PATTERN.test(value)) return false;
  const [year, month, day] = value.split("-").map(Number);
  const date = new Date(Date.UTC(year, month - 1, day));
  return (
    date.getUTCFullYear() === year &&
    date.getUTCMonth() === month - 1 &&
    date.getUTCDate() === day
  );
}

// ========== 表单模型 ==========

export function createEmptyBasicRules(): BasicRules {
  return { logic: "AND", items: [] };
}

/** 新建条件项（按类型初始化字段；切类型时也用它替换旧值）。 */
export function createEmptyBasicItem(type: BasicItem["type"]): BasicItem {
  switch (type) {
    case "TIME_RANGE":
      return { type, startTime: "", endTime: "" };
    case "DAY_OF_WEEK":
      return { type, days: [] };
    case "IP_WHITELIST":
      return { type, cidrs: [] };
    case "IP_BLACKLIST":
      return { type, cidrs: [] };
    default:
      return { type: "DATE_RANGE", startDate: "", endDate: "" };
  }
}

/** 条件项未填完或取值自相矛盾时返回原因；完整返回 null。 */
export function findBasicItemProblem(item: BasicItem): string | null {
  switch (item.type) {
    case "DATE_RANGE": {
      if (
        !isValidCalendarDate(item.startDate) ||
        !isValidCalendarDate(item.endDate)
      ) {
        return "请选择开始与结束日期";
      }
      return item.startDate <= item.endDate ? null : "结束日期不能早于开始日期";
    }
    case "TIME_RANGE": {
      if (
        !TIME_PATTERN.test(item.startTime) ||
        !TIME_PATTERN.test(item.endTime)
      ) {
        return "请选择开始与结束时间";
      }
      // 开始晚于结束表示跨午夜（如 22:00 至 06:00）；两者相同是空区间
      return item.startTime === item.endTime ? "开始与结束时间不能相同" : null;
    }
    case "DAY_OF_WEEK":
      return item.days.length > 0 ? null : "请至少选择一个星期";
    default:
      return item.cidrs.length > 0 ? null : "请至少添加一个 IP 或网段";
  }
}

function isBasicItemComplete(item: BasicItem): boolean {
  return findBasicItemProblem(item) === null;
}

/** 至少一个条件项，且每个条件项都完整。 */
export function isBasicRulesComplete(rules: BasicRules): boolean {
  return rules.items.length > 0 && rules.items.every(isBasicItemComplete);
}

// ========== CIDR 输入基础校验（T-PERM-109） ==========

/**
 * CIDR 输入合法性（基础形态校验）：合法 = IPv4/IPv6 字面量（无 /），或 字面量/前缀
 * （1-3 位纯数字且 ≤ 地址族位数，IPv4=32、IPv6=128）。负数/带符号/超界/全角数字前缀与
 * 主机名样串、结构非法 IPv6（如 :::）均非法。求值期按畸形地址不通过处理，前端只提前拦截
 * 明显非法输入。
 */
export function isValidCidrInput(value: string): boolean {
  const v = value.trim();
  if (!v) return false;
  const slash = v.indexOf("/");
  const literal = slash < 0 ? v : v.slice(0, slash);
  const bits = literalAddressBits(literal);
  if (bits < 0) return false;
  if (slash < 0) return true;
  const prefix = v.slice(slash + 1);
  return /^\d{1,3}$/.test(prefix) && Number(prefix) <= bits;
}

/** 数值地址字面量形态判定：IPv4=严格点分四段（每段 0-255）；IPv6=结构合法字面量。返回位数，非法 -1。 */
function literalAddressBits(literal: string): number {
  if (literal.includes(":")) {
    return isValidIpv6Literal(literal) ? 128 : -1;
  }
  const octets = literal.split(".");
  if (octets.length !== 4) return -1;
  return octets.every(o => /^\d{1,3}$/.test(o) && Number(o) <= 255) ? 32 : -1;
}

/**
 * IPv6 结构校验（与 Java 侧同一算法）：8 组 1-4 位 hex（或 6 组+IPv4 尾）或恰一个 :: 且
 * 两侧组数 ≤7；IPv4 点分尾仅允许整地址末组（压缩左侧出现 v4 尾即 1.2.3.4:: 形态拒绝）；
 * zone（%scope）一律拒绝——CIDR 条目无 zone 匹配语义且其解析平台相关。
 */
function isValidIpv6Literal(literal: string): boolean {
  if (literal.includes("%")) return false;
  if (!literal) return false;
  const compressIndex = literal.indexOf("::");
  if (compressIndex >= 0) {
    if (literal.indexOf("::", compressIndex + 1) >= 0) return false;
    const left = ipv6Groups(literal.slice(0, compressIndex), false);
    const right = ipv6Groups(literal.slice(compressIndex + 2), true);
    if (left < 0 || right < 0) return false;
    return left + right <= 7;
  }
  return ipv6Groups(literal, true) === 8;
}

/** 冒号侧组数：空串=0；每组 1-4 位 hex；v4 点分尾（计 2 组）仅当 allowV4Tail（=该侧为整地址
 *  末侧）且为本侧末组时接受；违规 -1。 */
function ipv6Groups(side: string, allowV4Tail: boolean): number {
  if (!side) return 0;
  const parts = side.split(":");
  let count = 0;
  for (let i = 0; i < parts.length; i++) {
    const group = parts[i];
    if (!group) return -1;
    if (group.includes(".")) {
      if (!allowV4Tail || i !== parts.length - 1) return -1;
      const octets = group.split(".");
      if (octets.length !== 4) return -1;
      if (!octets.every(o => /^\d{1,3}$/.test(o) && Number(o) <= 255)) {
        return -1;
      }
      count += 2;
    } else {
      if (!/^[0-9a-fA-F]{1,4}$/.test(group)) return -1;
      count++;
    }
  }
  return count;
}

// ========== 表单 → CEL ==========

/** CEL 双引号字符串字面量（转义反斜杠与引号）。 */
function quote(value: string): string {
  return `"${value.replace(/\\/g, "\\\\").replace(/"/g, '\\"')}"`;
}

/** 条件项的 CEL 片段；connective 表示片段内部含有的逻辑运算（没有则 null）。 */
interface Atom {
  text: string;
  connective: "&&" | "||" | null;
}

function atomOf(item: BasicItem): Atom {
  switch (item.type) {
    case "DATE_RANGE":
      return {
        text: `request.date >= ${quote(item.startDate)} && request.date <= ${quote(item.endDate)}`,
        connective: "&&"
      };
    case "TIME_RANGE": {
      // 开始晚于结束 = 跨午夜：两段区间取「或」；否则是一段区间，含开始、不含结束
      const crossMidnight = item.startTime > item.endTime;
      return {
        text: `request.time >= ${quote(item.startTime)} ${crossMidnight ? "||" : "&&"} request.time < ${quote(item.endTime)}`,
        connective: crossMidnight ? "||" : "&&"
      };
    }
    case "DAY_OF_WEEK":
      return {
        text: `request.dayOfWeek in [${item.days.join(", ")}]`,
        connective: null
      };
    default: {
      const call = `cidrMatch(request.ip, [${item.cidrs.map(quote).join(", ")}])`;
      return {
        text: item.type === "IP_BLACKLIST" ? `!(${call})` : call,
        connective: null
      };
    }
  }
}

/**
 * 把条件项生成规范 CEL。未填完的条件项不输出，调用方按 `isBasicRulesComplete` 决定
 * 生成结果能不能提交：不完整时表单里还有没填完的条件项，生成文本只是预览。
 */
export function buildBasicCel(logic: BasicLogic, items: BasicItem[]): string {
  const atoms = items.filter(isBasicItemComplete).map(atomOf);
  // 「且」逻辑下跨午夜时段内部的「或」必须加括号（只有一个条件项时不必）；「或」逻辑下时段
  // 内部的「且」优先级更高，不加括号——服务端规范化后的文本也不带
  const textOf = (atom: Atom) =>
    logic === "AND" && atoms.length > 1 && atom.connective === "||"
      ? `(${atom.text})`
      : atom.text;
  return atoms.map(textOf).join(logic === "AND" ? " && " : " || ");
}

// ========== CEL → 表单 ==========

type Operator =
  | "&&"
  | "||"
  | "!"
  | ">="
  | "<="
  | ">"
  | "<"
  | "=="
  | "!="
  | "in";
type Punct = "(" | ")" | "[" | "]" | ",";

type Token =
  | { kind: "string"; value: string }
  | { kind: "int"; value: number }
  | { kind: "ident"; value: string }
  | { kind: "operator"; value: Operator }
  | { kind: "punct"; value: Punct };

type Operand =
  | { kind: "variable"; name: string }
  | { kind: "string"; value: string }
  | { kind: "int"; value: number };

type CompareNode = {
  kind: "compare";
  operator: Operator;
  left: Operand;
  right: Operand;
};

type Node =
  | CompareNode
  | { kind: "logic"; operator: "&&" | "||"; left: Node; right: Node }
  | { kind: "not"; operand: Node }
  | { kind: "in"; operand: Operand; list: Operand[] }
  | { kind: "cidr"; list: string[] };

/** 范围类条件项的半个边界；整点写法（request.hour）折算成 HH:mm。 */
interface Bound {
  variable: "date" | "time";
  side: "lower" | "upper";
  value: string;
}

const TWO_CHAR_OPERATORS: Operator[] = ["&&", "||", ">=", "<=", "==", "!="];
const ONE_CHAR_OPERATORS: Operator[] = ["!", ">", "<"];
const COMPARE_OPERATORS: Operator[] = [">=", "<=", ">", "<", "==", "!="];
const PUNCTUATION: Punct[] = ["(", ")", "[", "]", ","];
const STRING_ESCAPES: Record<string, string> = {
  "\\": "\\",
  '"': '"',
  "'": "'",
  n: "\n",
  r: "\r",
  t: "\t"
};

function operatorAt(source: string, start: number): Operator | null {
  for (const op of TWO_CHAR_OPERATORS) {
    if (source.startsWith(op, start)) return op;
  }
  for (const op of ONE_CHAR_OPERATORS) {
    if (source.startsWith(op, start)) return op;
  }
  return null;
}

function readString(
  source: string,
  start: number,
  quoteChar: string
): { value: string; next: number } | null {
  let value = "";
  for (let i = start + 1; i < source.length; i++) {
    const ch = source[i];
    if (ch === quoteChar) return { value, next: i + 1 };
    if (ch === "\\") {
      const escaped = STRING_ESCAPES[source[i + 1]];
      if (escaped === undefined) return null;
      value += escaped;
      i++;
      continue;
    }
    value += ch;
  }
  return null;
}

function tokenize(source: string): Token[] | null {
  const tokens: Token[] = [];
  let i = 0;
  while (i < source.length) {
    const ch = source[i];
    if (/\s/.test(ch)) {
      i++;
      continue;
    }
    if (ch === '"' || ch === "'") {
      const read = readString(source, i, ch);
      if (!read) return null;
      tokens.push({ kind: "string", value: read.value });
      i = read.next;
      continue;
    }
    if (/[0-9]/.test(ch)) {
      const digits = /^[0-9]+/.exec(source.slice(i))[0];
      const value = Number(digits);
      if (!Number.isSafeInteger(value)) return null;
      tokens.push({ kind: "int", value });
      i += digits.length;
      continue;
    }
    if (/[A-Za-z_]/.test(ch)) {
      // 变量名带点号整体识别（request.dayOfWeek、subject.attrs.level）
      const word = /^[A-Za-z_][A-Za-z0-9_]*(?:\.[A-Za-z_][A-Za-z0-9_]*)*/.exec(
        source.slice(i)
      )[0];
      tokens.push(
        word === "in"
          ? { kind: "operator", value: "in" }
          : { kind: "ident", value: word }
      );
      i += word.length;
      continue;
    }
    const operator = operatorAt(source, i);
    if (operator) {
      tokens.push({ kind: "operator", value: operator });
      i += operator.length;
      continue;
    }
    const punct = PUNCTUATION.find(p => p === ch);
    if (punct) {
      tokens.push({ kind: "punct", value: punct });
      i++;
      continue;
    }
    return null;
  }
  return tokens;
}

/** 把基础模式语法内的表达式解析成语法树；语法不对或用了语法外的写法返回 null。 */
function parseExpression(source: string): Node | null {
  const tokens = tokenize(source);
  if (!tokens) return null;
  let index = 0;

  function isOperator(value: Operator): boolean {
    const token = tokens[index];
    return !!token && token.kind === "operator" && token.value === value;
  }

  function isPunct(value: Punct): boolean {
    const token = tokens[index];
    return !!token && token.kind === "punct" && token.value === value;
  }

  function parseOperand(): Operand | null {
    const token = tokens[index];
    if (!token) return null;
    if (token.kind === "ident") {
      index++;
      return { kind: "variable", name: token.value };
    }
    if (token.kind === "string") {
      index++;
      return { kind: "string", value: token.value };
    }
    if (token.kind === "int") {
      index++;
      return { kind: "int", value: token.value };
    }
    return null;
  }

  /** 调用前已确认当前是 "["。 */
  function parseList(): Operand[] | null {
    index++;
    const list: Operand[] = [];
    if (isPunct("]")) {
      index++;
      return list;
    }
    for (;;) {
      const operand = parseOperand();
      if (!operand) return null;
      list.push(operand);
      if (isPunct(",")) {
        index++;
        continue;
      }
      if (isPunct("]")) {
        index++;
        return list;
      }
      return null;
    }
  }

  function parsePrimary(): Node | null {
    if (isPunct("(")) {
      index++;
      const inner = parseOr();
      if (!inner || !isPunct(")")) return null;
      index++;
      return inner;
    }
    const head = tokens[index];
    if (!head) return null;
    if (head.kind === "ident" && head.value === "cidrMatch") {
      index++;
      if (!isPunct("(")) return null;
      index++;
      const target = parseOperand();
      if (
        !target ||
        target.kind !== "variable" ||
        target.name !== "request.ip" ||
        !isPunct(",")
      ) {
        return null;
      }
      index++;
      if (!isPunct("[")) return null;
      const list = parseList();
      if (!list || !isPunct(")")) return null;
      index++;
      const cidrs: string[] = [];
      for (const entry of list) {
        if (entry.kind !== "string") return null;
        cidrs.push(entry.value);
      }
      return { kind: "cidr", list: cidrs };
    }
    const left = parseOperand();
    if (!left) return null;
    const token = tokens[index];
    if (!token || token.kind !== "operator") return null;
    if (token.value === "in") {
      index++;
      if (!isPunct("[")) return null;
      const list = parseList();
      return list ? { kind: "in", operand: left, list } : null;
    }
    if (!COMPARE_OPERATORS.includes(token.value)) return null;
    index++;
    const right = parseOperand();
    return right
      ? { kind: "compare", operator: token.value, left, right }
      : null;
  }

  function parseUnary(): Node | null {
    if (isOperator("!")) {
      index++;
      const operand = parseUnary();
      return operand ? { kind: "not", operand } : null;
    }
    return parsePrimary();
  }

  function parseAnd(): Node | null {
    let left = parseUnary();
    while (left && isOperator("&&")) {
      index++;
      const right = parseUnary();
      left = right ? { kind: "logic", operator: "&&", left, right } : null;
    }
    return left;
  }

  function parseOr(): Node | null {
    let left = parseAnd();
    while (left && isOperator("||")) {
      index++;
      const right = parseAnd();
      left = right ? { kind: "logic", operator: "||", left, right } : null;
    }
    return left;
  }

  const root = parseOr();
  return root && index === tokens.length ? root : null;
}

function flatten(node: Node, operator: "&&" | "||"): Node[] {
  if (node.kind !== "logic" || node.operator !== operator) return [node];
  return [...flatten(node.left, operator), ...flatten(node.right, operator)];
}

/** 比较节点是范围类条件项的边界时返回边界信息。只认「变量 比较运算符 字面量」这一种写法。 */
function boundOf(node: CompareNode): Bound | null {
  const { left, right, operator } = node;
  if (left.kind !== "variable") return null;
  if (right.kind === "string") {
    if (left.name === "request.date" && isValidCalendarDate(right.value)) {
      if (operator === ">=") {
        return { variable: "date", side: "lower", value: right.value };
      }
      if (operator === "<=") {
        return { variable: "date", side: "upper", value: right.value };
      }
    }
    if (left.name === "request.time" && TIME_PATTERN.test(right.value)) {
      if (operator === ">=") {
        return { variable: "time", side: "lower", value: right.value };
      }
      // 含开始、不含结束
      if (operator === "<") {
        return { variable: "time", side: "upper", value: right.value };
      }
    }
    return null;
  }
  // 整点写法 request.hour >= 9 / request.hour < 18 与 request.time 的 HH:00 等价
  if (right.kind === "int" && left.name === "request.hour") {
    if (operator === ">=" && right.value >= 0 && right.value <= 23) {
      return {
        variable: "time",
        side: "lower",
        value: `${String(right.value).padStart(2, "0")}:00`
      };
    }
    if (operator === "<" && right.value >= 1 && right.value <= 23) {
      return {
        variable: "time",
        side: "upper",
        value: `${String(right.value).padStart(2, "0")}:00`
      };
    }
  }
  return null;
}

/**
 * 两个边界组成范围类条件项。normal = 一段区间（日期含两端；时间含开始、不含结束）；
 * cross = 跨午夜时段（只有时间范围有，开始必须晚于结束）。
 */
function rangeItem(
  shape: "normal" | "cross",
  first: Bound,
  second: Bound
): BasicItem | null {
  const lower = first.side === "lower" ? first : second;
  const upper = first.side === "lower" ? second : first;
  if (lower.variable !== upper.variable) return null;
  if (shape === "cross") {
    return lower.variable === "time" && lower.value > upper.value
      ? { type: "TIME_RANGE", startTime: lower.value, endTime: upper.value }
      : null;
  }
  if (lower.variable === "date") {
    return lower.value <= upper.value
      ? { type: "DATE_RANGE", startDate: lower.value, endDate: upper.value }
      : null;
  }
  return lower.value < upper.value
    ? { type: "TIME_RANGE", startTime: lower.value, endTime: upper.value }
    : null;
}

function cidrItem(list: string[], blacklist: boolean): BasicItem | null {
  if (list.length === 0 || !list.every(isValidCidrInput)) return null;
  return blacklist
    ? { type: "IP_BLACKLIST", cidrs: [...list] }
    : { type: "IP_WHITELIST", cidrs: [...list] };
}

/** 不需要跨节点配对的条件项：星期、IP 白/黑名单，或自成一体的一对边界。 */
function singleItemOf(node: Node): BasicItem | null {
  switch (node.kind) {
    case "in": {
      if (
        node.operand.kind !== "variable" ||
        node.operand.name !== "request.dayOfWeek"
      ) {
        return null;
      }
      const days: number[] = [];
      for (const entry of node.list) {
        if (
          entry.kind !== "int" ||
          entry.value < 1 ||
          entry.value > 7 ||
          days.includes(entry.value)
        ) {
          return null;
        }
        days.push(entry.value);
      }
      return days.length > 0 ? { type: "DAY_OF_WEEK", days } : null;
    }
    case "cidr":
      return cidrItem(node.list, false);
    case "not":
      return node.operand.kind === "cidr"
        ? cidrItem(node.operand.list, true)
        : null;
    case "logic": {
      // 自成一体的一对边界：「且」连接的是一段区间，「或」连接的是跨午夜时段
      if (node.left.kind !== "compare" || node.right.kind !== "compare") {
        return null;
      }
      const left = boundOf(node.left);
      const right = boundOf(node.right);
      if (!left || !right || left.side === right.side) return null;
      return rangeItem(
        node.operator === "&&" ? "normal" : "cross",
        left,
        right
      );
    }
    default:
      return null;
  }
}

/**
 * 顶层用同一个逻辑连接的条件项序列 → 条件项列表；有任何落不进基础模型的片段返回 null。
 * 顶层平铺的两个边界只在能保持原义时配成范围：「且」下配一段区间，「或」下配跨午夜时段。
 */
function collectItems(parts: Node[], logic: "AND" | "OR"): BasicItem[] | null {
  const pending = [...parts];
  const items: BasicItem[] = [];
  while (pending.length > 0) {
    const head = pending.shift();
    if (head.kind === "compare") {
      const bound = boundOf(head);
      if (!bound) return null;
      const partnerIndex = pending.findIndex(candidate => {
        if (candidate.kind !== "compare") return false;
        const other = boundOf(candidate);
        return (
          !!other &&
          other.variable === bound.variable &&
          other.side !== bound.side
        );
      });
      if (partnerIndex < 0) return null;
      const partner = pending.splice(partnerIndex, 1)[0] as CompareNode;
      const item = rangeItem(
        logic === "AND" ? "normal" : "cross",
        bound,
        boundOf(partner)
      );
      if (!item) return null;
      items.push(item);
      continue;
    }
    const item = singleItemOf(head);
    if (!item) return null;
    items.push(item);
  }
  return items;
}

/**
 * 把表达式解析回基础模式表单。空表达式得到空表单；落不进基础模型的表达式返回 null。
 * 解析成功即保证 `buildBasicCel(结果)` 与原文等价（基础模式生成的文本逐字相同）。
 * 只有一个条件项时连接逻辑从文本上看不出来，按「全部满足」返回。
 */
export function parseBasicCel(
  expression: string | null | undefined
): BasicRules | null {
  const text = (expression ?? "").trim();
  if (!text) return createEmptyBasicRules();
  const root = parseExpression(text);
  if (!root) return null;
  if (root.kind !== "logic") {
    const items = collectItems([root], "AND");
    return items ? { logic: "AND", items } : null;
  }
  // 单个范围类条件项本身就是一个逻辑节点：先按「自成一体」整体识别
  const whole = singleItemOf(root);
  if (whole) return { logic: "AND", items: [whole] };
  const items = collectItems(
    flatten(root, root.operator),
    root.operator === "&&" ? "AND" : "OR"
  );
  return items ? { logic: root.operator === "&&" ? "AND" : "OR", items } : null;
}
