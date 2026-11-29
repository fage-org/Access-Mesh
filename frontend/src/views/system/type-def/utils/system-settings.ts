/**
 * 类型表单的系统设置：extra 里由服务端解释的键（T-FE-087）。
 *
 * 值合法性逐条对应服务端保存校验的结构规则（契约 §13.1、§12.6）：
 * - 资源维护方、来源服务：ResourceTypeOwnershipGuard.validateExtraDeclaration
 * - 关系性质、允许主类型：ResourceAssociationDeclaration.from
 * - 所有者角色：GrantOriginDomainService.parseGrantOriginPointer
 * 只看单个键的结构。来源服务是否注册、主类型是否存在、所有者角色是否存在与启用，
 * 仍由服务端保存时拒绝，前端不重复校验。
 */
import {
  createSystemSettingSplitter,
  type SystemSettingRule
} from "@/utils/extra-system-settings";

/** 来源编码长度上限，对齐 service_config.service_code 的列宽 */
const SOURCE_SERVICE_MAX_LENGTH = 128;
/** 允许主类型的项数上限 */
const PARENT_TYPES_MAX = 200;
/** 类型编码格式：大写字母开头，大写字母、数字、下划线，最长 64 */
const TYPE_CODE_PATTERN = /^[A-Z][A-Z0-9_]{0,63}$/;

/** 类型所有者指针（extra.grantOriginRole） */
export interface OwnerPointer {
  roleTypeCode: string;
  roleExternalId: string;
}

const isNonBlankString = (value: unknown): value is string =>
  typeof value === "string" && value.trim() !== "";

function parseOwnerPointerValue(value: unknown): OwnerPointer | null {
  if (!value || typeof value !== "object" || Array.isArray(value)) return null;
  const pointer = value as Record<string, unknown>;
  const { roleTypeCode, roleExternalId } = pointer;
  return isNonBlankString(roleTypeCode) && isNonBlankString(roleExternalId)
    ? { roleTypeCode, roleExternalId }
    : null;
}

export const TYPE_SYSTEM_SETTING_RULES: readonly SystemSettingRule[] = [
  {
    key: "managedMode",
    label: "资源维护方",
    isValid: value => value === "MANAGED" || value === "SYNC"
  },
  {
    key: "syncSourceService",
    label: "来源服务",
    // 非空白、不含首尾空白、不超过 128 个字符
    isValid: value =>
      typeof value === "string" &&
      value !== "" &&
      value === value.trim() &&
      value.length <= SOURCE_SERVICE_MAX_LENGTH
  },
  {
    key: "associationMode",
    label: "关系性质",
    isValid: value =>
      value === "NONE" || value === "EXCLUSIVE" || value === "SHARED"
  },
  {
    key: "associationParentTypeCodes",
    label: "允许主类型",
    // 非空数组、最多 200 项、每项是合法类型编码且不重复
    isValid: value =>
      Array.isArray(value) &&
      value.length >= 1 &&
      value.length <= PARENT_TYPES_MAX &&
      value.every(
        item => typeof item === "string" && TYPE_CODE_PATTERN.test(item)
      ) &&
      new Set(value).size === value.length
  },
  {
    key: "grantOriginRole",
    label: "所有者角色",
    isValid: value => parseOwnerPointerValue(value) !== null
  }
];

export const typeSystemSettings = createSystemSettingSplitter(
  TYPE_SYSTEM_SETTING_RULES
);

/** 解析 extra 里值合法的所有者指针；没有指针或结构不合法返回 null。 */
export function parseOwnerPointer(
  extra: string | null | undefined
): OwnerPointer | null {
  const source = extra?.trim();
  if (!source) return null;
  try {
    const root: unknown = JSON.parse(source);
    if (!root || typeof root !== "object" || Array.isArray(root)) return null;
    return parseOwnerPointerValue(
      (root as Record<string, unknown>).grantOriginRole
    );
  } catch {
    return null;
  }
}

/**
 * 编辑态把「所有者角色」选择器的值合并进明确字段一侧的 extra。
 * 清空选择表示不变更所有者：有原指针时回写原指针；没有原指针时不保留指针键。
 * 选的就是原指针时回写原指针整体，保留原 roleTypeCode，不把它改写成 BASIC_ROLE。
 * extra 不是 JSON 对象时原样返回，提交由服务端拒绝。
 */
export function applyOwnerPointer(
  extra: string,
  original: OwnerPointer | null,
  selectedExternalId: string
): string {
  const pointer: OwnerPointer | null =
    original && selectedExternalId === original.roleExternalId
      ? original
      : selectedExternalId
        ? { roleTypeCode: "BASIC_ROLE", roleExternalId: selectedExternalId }
        : original;
  let root: Record<string, unknown> = {};
  if (extra.trim()) {
    try {
      const parsed: unknown = JSON.parse(extra);
      if (!parsed || typeof parsed !== "object" || Array.isArray(parsed))
        return extra;
      root = parsed as Record<string, unknown>;
    } catch {
      return extra;
    }
  }
  if (pointer) {
    root.grantOriginRole = pointer;
  } else if (Object.hasOwn(root, "grantOriginRole")) {
    delete root.grantOriginRole;
  } else {
    return extra;
  }
  return Object.keys(root).length ? JSON.stringify(root) : "";
}
