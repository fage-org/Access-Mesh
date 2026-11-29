/**
 * 服务表单的系统设置：extra.syncTypes（T-FE-087）。
 *
 * syncTypes 声明该服务可以同步的主体类型、角色类型与来源类型，未声明的分类同步全部
 * 拒绝（契约 §19.9）。它由服务端解释，不能留在「扩展属性」文本框里被整段覆盖。
 * 结构合法性对应服务端 SyncTypeGuard.validateSyncTypesExtra：必须是对象，只允许三个
 * 分类字段，各分类如存在必须是非空白字符串数组。类型编码是否存在、是否为保留键，
 * 仍由服务端保存与同步时拒绝。
 */
import {
  createSystemSettingSplitter,
  type SystemSettingRule
} from "@/utils/extra-system-settings";

export const SYNC_TYPE_CATEGORIES = [
  "subjectTypeCodes",
  "roleTypeCodes",
  "sourceTypes"
] as const;

export type SyncTypeCategory = (typeof SYNC_TYPE_CATEGORIES)[number];

export type SyncTypesValue = Partial<Record<SyncTypeCategory, string[]>>;

function isValidSyncTypes(value: unknown): boolean {
  if (!value || typeof value !== "object" || Array.isArray(value)) return false;
  const record = value as Record<string, unknown>;
  const known = SYNC_TYPE_CATEGORIES as readonly string[];
  if (!Object.keys(record).every(key => known.includes(key))) return false;
  return SYNC_TYPE_CATEGORIES.every(category => {
    if (!Object.hasOwn(record, category)) return true;
    const items = record[category];
    return (
      Array.isArray(items) &&
      items.every(item => typeof item === "string" && item.trim() !== "")
    );
  });
}

export const serviceSystemSettings = createSystemSettingSplitter([
  { key: "syncTypes", label: "可同步的类型", isValid: isValidSyncTypes }
] satisfies SystemSettingRule[]);

/** 「可同步的类型」三个输入项的状态。 */
export interface SyncTypesDraft {
  /** 打开表单时结构合法的 syncTypes；没有或结构不合法为 null */
  original: SyncTypesValue | null;
  /** 三个输入项的当前值 */
  values: Record<SyncTypeCategory, string[]>;
  /** 被改动过的分类；只有这些分类在回写时使用输入项的值 */
  dirty: Set<SyncTypeCategory>;
}

/** 打开表单：分离出结构合法的 syncTypes 交给输入项，其余内容留在文本框。 */
export function openSyncTypesDraft(extra: string | null | undefined): {
  draft: SyncTypesDraft;
  rest: string;
} {
  const { settings, rest } = serviceSystemSettings.split(extra);
  const original: SyncTypesValue | null = settings
    ? (JSON.parse(settings).syncTypes as SyncTypesValue)
    : null;
  return {
    draft: {
      original,
      values: {
        subjectTypeCodes: [...(original?.subjectTypeCodes ?? [])],
        roleTypeCodes: [...(original?.roleTypeCodes ?? [])],
        sourceTypes: [...(original?.sourceTypes ?? [])]
      },
      dirty: new Set()
    },
    rest
  };
}

function normalize(items: string[]): string[] {
  const result: string[] = [];
  for (const item of items) {
    const code = item.trim();
    if (code && !result.includes(code)) result.push(code);
  }
  return result;
}

/**
 * 回写输入项的值。没有修改的分类原样写回（不 trim、不排序）；修改后清空的分类不写；
 * 没有任何分类时不保留 syncTypes，返回 null。
 */
export function buildSyncTypesText(draft: SyncTypesDraft): string | null {
  const result: SyncTypesValue = {};
  for (const category of SYNC_TYPE_CATEGORIES) {
    if (draft.dirty.has(category)) {
      const items = normalize(draft.values[category]);
      if (items.length) result[category] = items;
    } else if (Object.hasOwn(draft.original ?? {}, category)) {
      result[category] = draft.original![category];
    }
  }
  return Object.keys(result).length
    ? JSON.stringify({ syncTypes: result })
    : null;
}
