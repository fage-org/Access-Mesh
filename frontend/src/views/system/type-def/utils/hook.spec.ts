import { describe, it, expect, vi, beforeEach } from "vitest";

const getTypeDefList = vi.fn();
const createTypeDef = vi.fn();
const updateTypeDef = vi.fn();
const removeTypeDefs = vi.fn();

vi.mock("@/utils/http", () => ({ http: { request: vi.fn() } }));
vi.mock("@/utils/auth", () => ({ hasPerms: () => true }));
vi.mock("@/utils/message", () => ({ message: vi.fn() }));
vi.mock("element-plus", () => ({
  ElMessageBox: { confirm: vi.fn().mockResolvedValue("confirm") }
}));
vi.mock("@/api/type-def", async importOriginal => {
  const actual = await importOriginal<typeof import("@/api/type-def")>();
  return {
    ...actual,
    getTypeDefList: (...args: unknown[]) => getTypeDefList(...args),
    createTypeDef: (...args: unknown[]) => createTypeDef(...args),
    updateTypeDef: (...args: unknown[]) => updateTypeDef(...args),
    removeTypeDefs: (...args: unknown[]) => removeTypeDefs(...args)
  };
});

import { useTypeDef } from "./hook";

describe("类型定义页 hook（强类型声明与清空协议）", () => {
  beforeEach(() => {
    vi.clearAllMocks();
    getTypeDefList.mockResolvedValue({ items: [], total: 0 });
    createTypeDef.mockResolvedValue({ id: 1 });
    updateTypeDef.mockResolvedValue({ id: 1 });
    removeTypeDefs.mockResolvedValue(undefined);
  });

  it("创建自定义 resource_type 时成对组装所有者、SYNC 来源、关联主类型与子权限白名单", async () => {
    const hook = useTypeDef();
    const ok = await hook.handleSubmitForm("create", {
      typeKey: "resource_type",
      typeCode: "HR_FIELD",
      name: "HR 字段",
      description: " 专属字段 ",
      isSystem: false,
      sortOrder: 5,
      extra: ' {"display":"badge"} ',
      ownerRoleExternalId: "hr-admin",
      managedMode: "SYNC",
      syncSourceService: " hr-service ",
      associationMode: "EXCLUSIVE",
      associationParentTypeCodes: ["HR_REPORT"],
      subPermChildTypeCodes: ["HR_CELL"]
    });
    expect(ok).toBe(true);
    expect(createTypeDef).toHaveBeenCalledWith({
      typeKey: "resource_type",
      typeCode: "HR_FIELD",
      name: "HR 字段",
      description: "专属字段",
      sortOrder: 5,
      extra: '{"display":"badge"}',
      ownerRoleTypeCode: "BASIC_ROLE",
      ownerRoleExternalId: "hr-admin",
      managedMode: "SYNC",
      syncSourceService: "hr-service",
      associationMode: "EXCLUSIVE",
      associationParentTypeCodes: ["HR_REPORT"],
      subPermChildTypeCodes: ["HR_CELL"]
    });
  });

  it("创建非 resource_type 时不发送所有权、所有者与子权限白名单字段", async () => {
    const hook = useTypeDef();
    const ok = await hook.handleSubmitForm("create", {
      typeKey: "role_type",
      typeCode: "CUSTOM_ROLE",
      name: "自定义角色类型",
      description: "",
      isSystem: false,
      sortOrder: 0,
      extra: "",
      ownerRoleExternalId: "should-ignore",
      managedMode: "SYNC",
      syncSourceService: "hr-service",
      associationMode: "EXCLUSIVE",
      associationParentTypeCodes: ["HR_REPORT"],
      subPermChildTypeCodes: ["BUTTON"]
    });
    expect(ok).toBe(true);
    expect(createTypeDef).toHaveBeenCalledWith({
      typeKey: "role_type",
      typeCode: "CUSTOM_ROLE",
      name: "自定义角色类型",
      description: null,
      sortOrder: 0,
      extra: null,
      ownerRoleTypeCode: undefined,
      ownerRoleExternalId: undefined,
      managedMode: undefined,
      syncSourceService: undefined,
      associationMode: undefined,
      associationParentTypeCodes: undefined,
      subPermChildTypeCodes: undefined
    });
  });

  it("编辑自定义 resource_type 清空原 extra 与 description 时按清空协议发送 extraClear/descriptionClear", async () => {
    const hook = useTypeDef();
    const ok = await hook.handleSubmitForm(
      "edit",
      {
        typeKey: "resource_type",
        typeCode: "REPORT",
        name: "报表",
        description: "",
        isSystem: false,
        sortOrder: 1,
        extra: "   ",
        ownerRoleExternalId: "new-owner",
        managedMode: "MANAGED",
        syncSourceService: "",
        associationMode: "NONE",
        associationParentTypeCodes: ["IGNORED"],
        subPermChildTypeCodes: ["FIELD"]
      },
      12,
      {
        id: 12,
        tenantId: 1,
        typeKey: "resource_type",
        typeCode: "REPORT",
        typeValue: 20,
        name: "旧报表",
        description: "旧描述",
        isSystem: false,
        sortOrder: 0,
        extra: '{"max_depth":3}',
        managedMode: "MANAGED",
        syncSourceService: null,
        associationMode: "NONE",
        associationParentTypeCodes: [],
        subPermChildTypeCodes: [],
        grantOriginRoleId: 55,
        ownerRoleTypeCode: "BASIC_ROLE",
        ownerRoleExternalId: "old-owner"
      }
    );
    expect(ok).toBe(true);
    expect(updateTypeDef).toHaveBeenCalledWith({
      typeId: 12,
      name: "报表",
      description: null,
      descriptionClear: true,
      sortOrder: 1,
      extra: null,
      extraClear: true,
      managedMode: "MANAGED",
      syncSourceService: undefined,
      associationMode: "NONE",
      associationParentTypeCodes: [],
      subPermChildTypeCodes: ["FIELD"],
      ownerRoleTypeCode: "BASIC_ROLE",
      ownerRoleExternalId: "new-owner"
    });
  });

  it("编辑系统预置 resource_type 时不发送 name、所有权、关联与所有者字段", async () => {
    const hook = useTypeDef();
    const ok = await hook.handleSubmitForm(
      "edit",
      {
        typeKey: "resource_type",
        typeCode: "MENU",
        name: "不可改名",
        description: "菜单描述",
        isSystem: true,
        sortOrder: 2,
        extra: '{"icon":"menu"}',
        ownerRoleExternalId: "bootstrap-admin",
        managedMode: "SYNC",
        syncSourceService: "access-service",
        associationMode: "NONE",
        associationParentTypeCodes: [],
        subPermChildTypeCodes: ["BUTTON"]
      },
      1,
      {
        id: 1,
        tenantId: 1,
        typeKey: "resource_type",
        typeCode: "MENU",
        typeValue: 1,
        name: "菜单",
        description: null,
        isSystem: true,
        sortOrder: 0,
        extra: null,
        managedMode: "SYNC",
        syncSourceService: "access-service",
        associationMode: "NONE",
        associationParentTypeCodes: [],
        subPermChildTypeCodes: [],
        grantOriginRoleId: null,
        ownerRoleTypeCode: null,
        ownerRoleExternalId: null
      }
    );
    expect(ok).toBe(true);
    expect(updateTypeDef).toHaveBeenCalledWith({
      typeId: 1,
      name: undefined,
      description: "菜单描述",
      descriptionClear: false,
      sortOrder: 2,
      extra: '{"icon":"menu"}',
      extraClear: undefined,
      managedMode: undefined,
      syncSourceService: undefined,
      associationMode: undefined,
      associationParentTypeCodes: undefined,
      subPermChildTypeCodes: ["BUTTON"],
      ownerRoleTypeCode: undefined,
      ownerRoleExternalId: undefined
    });
  });
});
