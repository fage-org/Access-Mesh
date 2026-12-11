/**
 * 扩展属性（extra）里系统设置的分离、合并与识别。
 *
 * 服务表单把 extra 里由服务端解释的键（系统设置，如 syncTypes）交给明确字段维护，
 * 其余键留在「扩展属性」文本框，并提供键与值的合法规则。共用这里的三件事：
 *
 * - 分离：值合法的系统设置交给明确字段；其余键与值不合法的系统设置留在文本框。
 * - 合并：提交前把两段合并回一个字符串，明确字段的值覆盖文本框里的同名键。
 * - 识别：文本框里出现了值合法的系统设置时提交前拦截；残留的不合法值给出提示。
 *
 * 其余键只做文本切分，不解析后再序列化：JSON 往返会把超出安全整数范围的数字、
 * `1.230` 这类数字写法改掉，管理员没有修改的键不能在保存时被改写。
 */

/** 单个系统设置键的规则。值合法性按服务端保存规则只看单个键的结构，引用类校验仍由服务端保存时拒绝。 */
export interface SystemSettingRule {
  /** extra 里的键名 */
  readonly key: string;
  /** 对应表单字段的名称，用于提示 */
  readonly label: string;
  isValid(value: unknown): boolean;
}

export interface SystemSettingSplit {
  /** 值合法的系统设置，JSON 对象文本；没有则为空串 */
  settings: string;
  /** 其余键与值不合法的系统设置，JSON 对象文本；没有则为空串 */
  rest: string;
}

export interface SystemSettingSplitter {
  /** 系统设置键名列表，用于提示 */
  readonly keys: readonly string[];
  /** 各键在表单上的字段名称 */
  readonly labels: readonly string[];
  split(extra: string | null | undefined): SystemSettingSplit;
  merge(settings: string, rest: string): string;
  /** 文本里出现的值合法的系统设置键 */
  findInText(text: string): string[];
  /** 文本里残留的值不合法的系统设置键；明确字段已设置同名键的不算，提交时会被覆盖 */
  findInvalidInText(text: string, settings: string): string[];
}

/** 顶层键值对在原文中的位置：起点是键名的引号，终点是值的末尾（不含）。 */
interface Entry {
  key: string;
  start: number;
  end: number;
}

const isWhitespace = (ch: string | undefined) =>
  ch === " " || ch === "\t" || ch === "\n" || ch === "\r";

function parseJsonObject(text: string): Record<string, unknown> | null {
  if (!text.trim()) return null;
  try {
    const value: unknown = JSON.parse(text);
    if (!value || typeof value !== "object" || Array.isArray(value))
      return null;
    return value as Record<string, unknown>;
  } catch {
    return null;
  }
}

function skipWhitespace(text: string, start: number): number {
  let index = start;
  while (index < text.length && isWhitespace(text[index])) index++;
  return index;
}

/** 读取起点上的 JSON 字符串，返回解码后的值与结束位置。 */
function readString(
  text: string,
  start: number
): { value: string; end: number } | null {
  if (text[start] !== '"') return null;
  let index = start + 1;
  while (index < text.length) {
    const ch = text[index];
    if (ch === "\\") {
      index += 2;
      continue;
    }
    if (ch === '"') {
      const value: unknown = JSON.parse(text.slice(start, index + 1));
      return typeof value === "string" ? { value, end: index + 1 } : null;
    }
    index++;
  }
  return null;
}

/** 返回从起点开始的一个 JSON 值的结束位置（不含）。 */
function skipValue(text: string, start: number): number {
  const first = text[start];
  if (first === '"') {
    const string = readString(text, start);
    return string ? string.end : -1;
  }
  if (first === "{" || first === "[") {
    let depth = 0;
    let index = start;
    while (index < text.length) {
      const ch = text[index];
      if (ch === '"') {
        const string = readString(text, index);
        if (!string) return -1;
        index = string.end;
        continue;
      }
      if (ch === "{" || ch === "[") depth++;
      else if (ch === "}" || ch === "]") {
        depth--;
        if (depth === 0) return index + 1;
      }
      index++;
    }
    return -1;
  }
  // 数字与 true/false/null：到下一个结构字符或空白为止
  let index = start;
  while (
    index < text.length &&
    !isWhitespace(text[index]) &&
    ",}]".indexOf(text[index]) < 0
  ) {
    index++;
  }
  return index;
}

/** 调用前文本须已经确认是合法的 JSON 对象；切分失败返回 null，由调用方放弃分离。 */
function scanEntries(text: string): Entry[] | null {
  let index = skipWhitespace(text, 0);
  if (text[index] !== "{") return null;
  index = skipWhitespace(text, index + 1);
  const entries: Entry[] = [];
  // index 处是右花括号时，对象到此结束，其后不能再有内容
  const atEnd = () => skipWhitespace(text, index + 1) === text.length;
  if (text[index] === "}") return atEnd() ? entries : null;
  for (;;) {
    const start = index;
    const key = readString(text, index);
    if (!key) return null;
    index = skipWhitespace(text, key.end);
    if (text[index] !== ":") return null;
    index = skipWhitespace(text, index + 1);
    const end = skipValue(text, index);
    if (end <= index) return null;
    entries.push({ key: key.value, start, end });
    index = skipWhitespace(text, end);
    if (text[index] === ",") {
      index = skipWhitespace(text, index + 1);
      continue;
    }
    if (text[index] === "}") return atEnd() ? entries : null;
    return null;
  }
}

function entriesOf(
  text: string
): { object: Record<string, unknown>; entries: Entry[] } | null {
  const object = parseJsonObject(text);
  if (!object) return null;
  const entries = scanEntries(text);
  return entries ? { object, entries } : null;
}

/** 按保留的片段重组对象文本；其余内容保持原文。 */
function joinEntries(text: string, entries: Entry[]): string {
  return `{${entries.map(entry => text.slice(entry.start, entry.end)).join(",")}}`;
}

export function createSystemSettingSplitter(
  rules: readonly SystemSettingRule[]
): SystemSettingSplitter {
  const keys = rules.map(rule => rule.key);
  const labels = rules.map(rule => rule.label);

  return {
    keys,
    labels,

    split(extra) {
      const source = extra?.trim() ?? "";
      if (!source) return { settings: "", rest: "" };
      const scanned = entriesOf(source);
      // 不是 JSON 对象：不分离，原文交给既有校验或服务端拒绝
      if (!scanned) return { settings: "", rest: source };
      const settings: Record<string, unknown> = {};
      const taken = new Set<string>();
      for (const rule of rules) {
        const value = scanned.object[rule.key];
        if (Object.hasOwn(scanned.object, rule.key) && rule.isValid(value)) {
          settings[rule.key] = value;
          taken.add(rule.key);
        }
      }
      const kept = scanned.entries.filter(entry => !taken.has(entry.key));
      // 原文只有系统设置时文本框为空；原文本来就是空对象时保留 `{}`——服务表单把「原值非 null
      // 且文本框为空」判为清空 extra（extraClear=true 即撤销同步白名单），空对象保存时不算清空
      const rest = kept.length
        ? joinEntries(source, kept)
        : taken.size
          ? ""
          : "{}";
      return {
        settings: Object.keys(settings).length ? JSON.stringify(settings) : "",
        rest
      };
    },

    merge(settings, rest) {
      const settingsText = settings.trim();
      const text = rest.trim();
      if (!text) return settingsText;
      // 文本框不是 JSON 对象时无法并入系统设置：原文提交，由既有校验或服务端拒绝
      if (!settingsText || settingsText === "{}") return rest;
      const scanned = entriesOf(text);
      if (!scanned) return rest;
      const overridden = new Set(Object.keys(parseJsonObject(settingsText)));
      const kept = scanned.entries.filter(entry => !overridden.has(entry.key));
      const inner = kept
        .map(entry => text.slice(entry.start, entry.end))
        .join(",");
      return inner ? `{${inner},${settingsText.slice(1)}` : settingsText;
    },

    findInText(text) {
      const object = parseJsonObject(text);
      if (!object) return [];
      return rules
        .filter(
          rule =>
            Object.hasOwn(object, rule.key) && rule.isValid(object[rule.key])
        )
        .map(rule => rule.key);
    },

    findInvalidInText(text, settings) {
      const object = parseJsonObject(text);
      if (!object) return [];
      const overridden: Record<string, unknown> =
        parseJsonObject(settings) ?? {};
      return rules
        .filter(
          rule =>
            Object.hasOwn(object, rule.key) &&
            !Object.hasOwn(overridden, rule.key) &&
            !rule.isValid(object[rule.key])
        )
        .map(rule => rule.key);
    }
  };
}
