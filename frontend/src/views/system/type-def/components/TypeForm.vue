<script setup lang="ts">
import { loadAllTypeDefs } from "@/api/type-def-options";
import {
  FORBIDDEN_TYPE_EXTRA_KEY_LABELS,
  findForbiddenTypeExtraKeys,
  resourceDeclaration
} from "@/utils/resource-association";
import { message } from "@/utils/message";
import { ENUM_PAGE_SIZE } from "@/constants/access";

import { ref, reactive, computed, watch } from "vue";
import type { FormInstance, FormRules } from "element-plus";
import { TYPE_KEY_LABEL, type TypeDefResp, type TypeKey } from "@/api/type-def";
import { getRoleList, type RoleResp } from "@/api/role-manage";
import type { TypeDefFormData } from "../utils/types";
import { TYPE_KEY_OPTIONS, isSystemPreset } from "../utils/types";

defineOptions({
  name: "TypeForm"
});

const props = defineProps<{
  mode: "create" | "edit";
  initialData?: TypeDefResp | null;
  defaultTypeKey?: TypeKey | "";
}>();

const defaultFormData = (): TypeDefFormData => ({
  typeKey: props.defaultTypeKey ?? "",
  typeCode: "",
  name: "",
  description: "",
  isSystem: false,
  sortOrder: 0,
  extra: "",
  managedMode: "MANAGED",
  syncSourceService: "",
  associationMode: "NONE",
  associationParentTypeCodes: [],
  subPermChildTypeCodes: [],
  ownerRoleExternalId: ""
});

const formData = reactive<TypeDefFormData>({ ...defaultFormData() });
const formRef = ref<FormInstance>();

const isEdit = computed(() => props.mode === "edit");
const isSystemRow = computed(
  () => isEdit.value && isSystemPreset(props.initialData)
);
const isResourceType = computed(() => formData.typeKey === "resource_type");

/** 自定义资源类型可配置维护方、关联模式与所有者角色 */
const customResourceFieldsVisible = computed(
  () => isResourceType.value && (!isEdit.value || !formData.isSystem)
);

const ownerRoleOptions = ref<RoleResp[]>([]);
const ownerRoleLoading = ref(false);
let ownerRolesLoaded = false;

async function loadOwnerRoles() {
  if (ownerRolesLoaded) return;
  ownerRoleLoading.value = true;
  try {
    const roles: RoleResp[] = [];
    let pageNum = 1;
    for (;;) {
      const res = await getRoleList({
        roleTypeCodes: ["BASIC_ROLE"],
        pageNum,
        pageSize: ENUM_PAGE_SIZE
      });
      roles.push(...res.items);
      if (!res.hasNext) break;
      pageNum++;
    }
    ownerRoleOptions.value = roles.filter(
      role => role.status === 1 && !!role.externalId
    );
    ownerRolesLoaded = true;
  } catch {
    ownerRoleOptions.value = [];
  } finally {
    ownerRoleLoading.value = false;
  }
}

watch(customResourceFieldsVisible, visible => visible && loadOwnerRoles(), {
  immediate: true
});

const resourceTypeOptions = ref<TypeDefResp[]>([]);
const resourceTypesError = ref<string | null>(null);
watch(
  isResourceType,
  async visible => {
    if (!visible) return;
    try {
      resourceTypeOptions.value = await loadAllTypeDefs({
        typeKey: "resource_type"
      });
      resourceTypesError.value = null;
    } catch {
      resourceTypesError.value =
        "资源类型候选加载失败，可输入类型编码；保存时仍由服务端核验";
    }
  },
  { immediate: true }
);

const eligibleParents = computed(() =>
  resourceTypeOptions.value.filter(type => {
    const parent = resourceDeclaration(type);
    return (
      !type.isSystem &&
      type.typeCode !== formData.typeCode &&
      parent.mode === "NONE" &&
      parent.managedMode === "SYNC" &&
      (formData.associationMode !== "EXCLUSIVE" ||
        parent.source === formData.syncSourceService.trim())
    );
  })
);

const eligibleSubPermChildren = computed(() =>
  resourceTypeOptions.value.filter(type => type.typeCode !== formData.typeCode)
);

function onManagedModeChange(mode: "MANAGED" | "SYNC") {
  formData.managedMode = mode;
  if (mode === "MANAGED") {
    formData.syncSourceService = "";
  }
}

function onAssociationModeChange(mode: "NONE" | "EXCLUSIVE" | "SHARED") {
  formData.associationMode = mode;
  if (mode === "NONE") {
    formData.associationParentTypeCodes = [];
  }
}

const declarationError = computed(() => {
  if (!customResourceFieldsVisible.value) return null;
  if (
    formData.associationMode === "EXCLUSIVE" &&
    formData.managedMode !== "SYNC"
  ) {
    return "专属资源必须选择业务服务维护";
  }
  if (
    formData.associationMode === "SHARED" &&
    formData.managedMode !== "MANAGED"
  ) {
    return "通用资源必须选择 IAM 管理";
  }
  if (formData.managedMode === "SYNC" && !formData.syncSourceService.trim()) {
    return "请填写维护资源的业务服务编码";
  }
  if (
    formData.associationMode !== "NONE" &&
    formData.associationParentTypeCodes.length === 0
  ) {
    return "请选择允许使用此类型的主资源类型";
  }
  return null;
});

const rules = computed<FormRules>(() => ({
  typeKey: [{ required: true, message: "请选择类型分组", trigger: "change" }],
  name: [
    { required: true, message: "请输入名称", trigger: "blur" },
    { min: 2, max: 64, message: "长度 2-64 字符", trigger: "blur" }
  ],
  typeCode: [
    {
      pattern: /^$|^[A-Z][A-Z0-9_]*$/,
      message: "仅支持大写字母、数字、下划线（留空自动生成）",
      trigger: "blur"
    },
    { max: 64, message: "最长 64 字符", trigger: "blur" }
  ],
  sortOrder: [{ required: true, message: "请输入排序号", trigger: "blur" }]
}));

function initFormData() {
  if (props.mode === "edit" && props.initialData) {
    const row = props.initialData;
    const declared = resourceDeclaration(row);
    Object.assign(formData, {
      typeKey: row.typeKey as TypeKey,
      typeCode: row.typeCode,
      name: row.name,
      description: row.description ?? "",
      isSystem: row.isSystem,
      sortOrder: row.sortOrder,
      extra: row.extra ?? "",
      managedMode: declared.managedMode === "SYNC" ? "SYNC" : "MANAGED",
      syncSourceService: declared.source,
      associationMode:
        declared.mode === "EXCLUSIVE" || declared.mode === "SHARED"
          ? declared.mode
          : "NONE",
      associationParentTypeCodes: [...declared.parentTypes],
      subPermChildTypeCodes: Array.isArray(row.subPermChildTypeCodes)
        ? [...row.subPermChildTypeCodes]
        : [],
      ownerRoleExternalId: row.ownerRoleExternalId ?? ""
    });
  } else {
    Object.assign(formData, defaultFormData());
  }
}

function getFormData(): TypeDefFormData {
  return {
    ...formData,
    associationParentTypeCodes: [...formData.associationParentTypeCodes],
    subPermChildTypeCodes: [...formData.subPermChildTypeCodes]
  };
}

async function validate(): Promise<boolean> {
  if (!formRef.value) return false;
  try {
    await formRef.value.validate();
  } catch {
    return false;
  }
  const forbiddenKeys = findForbiddenTypeExtraKeys(formData.extra);
  if (forbiddenKeys.length) {
    const labels = forbiddenKeys
      .map(key => FORBIDDEN_TYPE_EXTRA_KEY_LABELS[key] ?? key)
      .join("、");
    message(
      `扩展属性不能填写已结构化的安全字段：${labels}，请改用上方表单控件设置`,
      { type: "warning" }
    );
    return false;
  }
  if (declarationError.value) {
    message(declarationError.value, { type: "warning" });
    return false;
  }
  return true;
}

function resetForm() {
  Object.assign(formData, defaultFormData());
  formRef.value?.resetFields();
}

watch(
  () => props.initialData,
  () => initFormData(),
  { immediate: true }
);

defineExpose({
  validate,
  getFormData,
  resetForm,
  formData
});
</script>

<template>
  <el-form
    ref="formRef"
    :model="formData"
    :rules="rules"
    label-width="110px"
    class="type-form"
  >
    <el-form-item label="类型分组" prop="typeKey">
      <el-input
        v-if="isEdit"
        :model-value="TYPE_KEY_LABEL[formData.typeKey] || formData.typeKey"
        readonly
        class="w-full!"
      />
      <el-select
        v-else
        v-model="formData.typeKey"
        placeholder="请选择类型分组"
        class="w-full!"
      >
        <el-option
          v-for="opt in TYPE_KEY_OPTIONS"
          :key="opt.value"
          :label="opt.label"
          :value="opt.value"
        />
      </el-select>
    </el-form-item>

    <el-form-item label="类型编码" prop="typeCode">
      <el-input
        v-if="isEdit"
        :model-value="formData.typeCode"
        readonly
        class="w-full!"
      />
      <el-input
        v-else
        v-model="formData.typeCode"
        placeholder="留空自动生成（建议填写以便外部系统引用）"
        clearable
        maxlength="64"
      />
    </el-form-item>

    <el-form-item label="名称" prop="name">
      <el-input
        v-if="isSystemRow"
        :model-value="formData.name"
        readonly
        class="w-full!"
      />
      <el-input
        v-else
        v-model="formData.name"
        placeholder="请输入名称"
        clearable
        maxlength="64"
        show-word-limit
      />
    </el-form-item>

    <el-form-item label="描述" prop="description">
      <el-input
        v-model="formData.description"
        type="textarea"
        :rows="2"
        placeholder="可空，类型用途说明"
      />
    </el-form-item>

    <el-form-item v-if="isEdit" label="系统预置" prop="isSystem">
      <el-tag :type="formData.isSystem ? 'info' : 'success'">
        {{ formData.isSystem ? "系统预置" : "租户自定义" }}
      </el-tag>
    </el-form-item>

    <el-form-item label="排序号" prop="sortOrder">
      <el-input-number
        v-model="formData.sortOrder"
        :min="0"
        :max="9999"
        controls-position="right"
        class="w-full!"
      />
    </el-form-item>

    <template v-if="customResourceFieldsVisible">
      <el-form-item label="资源维护方">
        <el-select
          :model-value="formData.managedMode"
          class="w-full!"
          @update:model-value="onManagedModeChange"
        >
          <el-option label="IAM 管理员" value="MANAGED" />
          <el-option label="业务服务" value="SYNC" />
        </el-select>
      </el-form-item>
      <el-form-item v-if="formData.managedMode === 'SYNC'" label="来源服务">
        <el-input
          v-model="formData.syncSourceService"
          placeholder="例如 example-service"
        />
      </el-form-item>
      <el-form-item label="关系性质">
        <el-select
          :model-value="formData.associationMode"
          class="w-full!"
          @update:model-value="onAssociationModeChange"
        >
          <el-option label="普通资源（不声明归属或引用）" value="NONE" />
          <el-option
            label="专属资源（每个实例归属一个主资源）"
            value="EXCLUSIVE"
          />
          <el-option label="通用资源（主资源整类引用）" value="SHARED" />
        </el-select>
      </el-form-item>
      <el-form-item
        v-if="
          formData.associationMode === 'EXCLUSIVE' ||
          formData.associationMode === 'SHARED'
        "
        label="允许主类型"
      >
        <el-select
          v-model="formData.associationParentTypeCodes"
          multiple
          filterable
          allow-create
          default-first-option
          :multiple-limit="200"
          class="w-full!"
          placeholder="选择或输入主资源类型编码"
        >
          <el-option
            v-for="type in eligibleParents"
            :key="type.id"
            :label="`${type.name}（${type.typeCode}）`"
            :value="type.typeCode"
          />
        </el-select>
      </el-form-item>
      <el-alert
        v-if="declarationError || resourceTypesError"
        :title="declarationError ?? resourceTypesError ?? ''"
        type="warning"
        :closable="false"
      />
      <el-form-item>
        <span class="owner-role-hint"
          >专属实例与关系由业务服务发布；通用实例由 IAM
          维护，业务服务只发布整类引用。已使用的类型不能直接改用途，保存时由服务端检查。</span
        >
      </el-form-item>
      <el-form-item label="所有者角色" prop="ownerRoleExternalId">
        <el-select
          v-model="formData.ownerRoleExternalId"
          :loading="ownerRoleLoading"
          placeholder="缺省引导角色（bootstrap-admin）"
          clearable
          filterable
          class="w-full!"
        >
          <el-option
            v-for="role in ownerRoleOptions"
            :key="role.id"
            :label="`${role.name}（${role.externalId ?? role.id}）`"
            :value="role.externalId!"
          />
        </el-select>
        <div v-if="isEdit" class="owner-role-hint">
          变更所有者将同事务迁移该类型的授权根种子（旧所有者行清理、新所有者补齐全部操作首授行）
        </div>
      </el-form-item>
    </template>

    <el-form-item v-if="isResourceType" label="允许子权限类型">
      <el-select
        v-model="formData.subPermChildTypeCodes"
        multiple
        filterable
        clearable
        :multiple-limit="200"
        class="w-full!"
        placeholder="显式选择允许挂载为本类型子权限的资源类型（不支持 * 通配）"
      >
        <el-option
          v-for="type in eligibleSubPermChildren"
          :key="type.id"
          :label="`${type.name}（${type.typeCode}）`"
          :value="type.typeCode"
        />
      </el-select>
      <div class="owner-role-hint">
        专属/通用关联子类型会自动允许作为对应主类型的子权限；此处独立维护普通子权限白名单，不按业务域分叉。
      </div>
    </el-form-item>

    <el-form-item label="扩展属性">
      <el-input
        v-model="formData.extra"
        type="textarea"
        :rows="2"
        placeholder='可空，纯展示或非安全扩展 JSON（如 {"max_depth":5}）'
      />
    </el-form-item>
  </el-form>
</template>

<style lang="scss" scoped>
.type-form {
  :deep(.el-form-item) {
    margin-bottom: 18px;
  }

  :deep(.el-form-item:last-child) {
    margin-bottom: 0;
  }
}

.owner-role-hint {
  width: 100%;
  margin-top: 4px;
  font-size: 12px;
  line-height: 1.4;
  color: var(--el-text-color-secondary);
}
</style>
