<script setup lang="ts">
import { computed, reactive, ref, watch } from "vue";
import type { FormInstance, FormRules } from "element-plus";
import type { ServiceConfigResp } from "@/api/service-interface";
import { loadAllTypeDefs } from "@/api/type-def-options";
import type { TypeDefResp } from "@/api/type-def";
import { message } from "@/utils/message";
import {
  createEmptyServiceForm,
  validateOptionalJson,
  type ServiceConfigFormData
} from "../utils/types";
import {
  buildSyncTypesText,
  openSyncTypesDraft,
  serviceSystemSettings,
  type SyncTypeCategory,
  type SyncTypesDraft
} from "../utils/sync-types";

defineOptions({ name: "ServiceInterfaceServiceForm" });

const props = defineProps<{
  mode: "create" | "edit";
  initialData?: ServiceConfigResp | null;
}>();

const formRef = ref<FormInstance>();
const formData = reactive<ServiceConfigFormData>(createEmptyServiceForm());
const isEdit = computed(() => props.mode === "edit");

// ========== 可同步的类型（extra.syncTypes，T-FE-087） ==========
// 未声明的分类，该服务的对应同步全部被拒绝（契约 §19.9）。它由服务端解释，
// 只经下面三个输入项维护，不出现在「扩展属性」文本框。

/** 三个输入项的状态：打开表单时的值、输入项当前值、被改动过的分类 */
const syncTypes = reactive<SyncTypesDraft>(openSyncTypesDraft("").draft);

const SYNC_TYPE_INPUTS: ReadonlyArray<{
  category: SyncTypeCategory;
  label: string;
  placeholder: string;
}> = [
  {
    category: "subjectTypeCodes",
    label: "主体类型",
    placeholder: "选择或输入主体类型编码"
  },
  {
    category: "roleTypeCodes",
    label: "角色类型",
    placeholder: "选择或输入角色类型编码"
  },
  {
    category: "sourceTypes",
    label: "来源类型",
    placeholder: "输入来源类型编码，回车添加"
  }
];

/** 主体类型与角色类型的候选来自类型定义；来源类型是调用方自有类型，没有候选 */
const subjectTypeOptions = ref<TypeDefResp[]>([]);
const roleTypeOptions = ref<TypeDefResp[]>([]);
const typeCandidatesError = ref(false);

async function loadTypeCandidates() {
  // 两路独立收果：单路失败不清空另一路的候选；失败时仍可手输，不阻止保存
  const [subject, role] = await Promise.allSettled([
    loadAllTypeDefs({ typeKey: "user_type" }),
    loadAllTypeDefs({ typeKey: "role_type" })
  ]);
  subjectTypeOptions.value =
    subject.status === "fulfilled" ? subject.value : [];
  roleTypeOptions.value = role.status === "fulfilled" ? role.value : [];
  typeCandidatesError.value =
    subject.status === "rejected" || role.status === "rejected";
}
void loadTypeCandidates();

function optionsOf(category: SyncTypeCategory): TypeDefResp[] {
  if (category === "subjectTypeCodes") return subjectTypeOptions.value;
  if (category === "roleTypeCodes") return roleTypeOptions.value;
  return [];
}

/** 只有被改动过的分类在回写时使用输入项的值，其余分类原样写回 */
function markSyncTypesDirty(category: SyncTypeCategory) {
  syncTypes.dirty.add(category);
}

const rules = computed<FormRules>(() => ({
  serviceCode: [
    { required: true, message: "请输入服务编码", trigger: "blur" },
    { max: 128, message: "服务编码最长 128 字符", trigger: "blur" }
  ],
  name: [
    { required: true, message: "请输入服务名称", trigger: "blur" },
    { max: 128, message: "服务名称最长 128 字符", trigger: "blur" }
  ],
  basePath: [
    { required: true, message: "请输入基础路径", trigger: "blur" },
    {
      pattern: /^\//,
      message: "基础路径必须以 / 开头",
      trigger: "blur"
    },
    { max: 256, message: "基础路径最长 256 字符", trigger: "blur" }
  ],
  extra: [
    {
      validator: (_rule, value: string, callback) => {
        const error = validateOptionalJson(value);
        callback(error ? new Error(error) : undefined);
      },
      trigger: "blur"
    }
  ]
}));

function initForm() {
  if (props.mode === "edit" && props.initialData) {
    // 结构合法的 syncTypes 交给输入项，其余键与结构不合法的 syncTypes 留在文本框
    const { draft, rest } = openSyncTypesDraft(props.initialData.extra);
    Object.assign(syncTypes, draft);
    Object.assign(formData, {
      serviceCode: props.initialData.serviceCode,
      name: props.initialData.name,
      basePath: props.initialData.basePath || "/",
      description: props.initialData.description || "",
      status: props.initialData.status,
      extra: rest
    });
    return;
  }
  Object.assign(syncTypes, openSyncTypesDraft("").draft);
  Object.assign(formData, createEmptyServiceForm());
}

async function validate(): Promise<boolean> {
  if (!formRef.value) return false;
  try {
    await formRef.value.validate();
  } catch {
    return false;
  }
  // 文本框改不了系统设置：手输或粘贴进来的结构合法的 syncTypes 在提交前拦截，
  // 键留在文本框直到删除
  if (serviceSystemSettings.findInText(formData.extra).length) {
    message(
      "扩展属性里不能填写「可同步的类型」（syncTypes），请从文本框删除，改用上方的输入项设置",
      { type: "warning" }
    );
    return false;
  }
  return true;
}

/** extra 是输入项与文本框合并后的字符串 */
function getFormData(): ServiceConfigFormData {
  return {
    ...formData,
    extra: serviceSystemSettings.merge(
      buildSyncTypesText(syncTypes) ?? "",
      formData.extra
    )
  };
}

watch(() => props.initialData, initForm, { immediate: true });

defineExpose({ validate, getFormData });
</script>

<template>
  <el-form
    ref="formRef"
    :model="formData"
    :rules="rules"
    label-width="96px"
    class="service-form"
  >
    <el-form-item label="服务编码" prop="serviceCode">
      <el-input
        v-if="isEdit"
        :model-value="formData.serviceCode"
        readonly
        class="font-mono"
      />
      <el-input
        v-else
        v-model.trim="formData.serviceCode"
        placeholder="如 example-service"
        maxlength="128"
        clearable
      />
    </el-form-item>
    <el-form-item label="服务名称" prop="name">
      <el-input
        v-model.trim="formData.name"
        placeholder="如 管理服务"
        maxlength="128"
        clearable
      />
    </el-form-item>
    <el-form-item label="基础路径" prop="basePath">
      <el-input
        v-model.trim="formData.basePath"
        placeholder="如 /admin"
        maxlength="256"
        class="font-mono"
      />
    </el-form-item>
    <el-form-item label="服务状态">
      <el-radio-group v-model="formData.status">
        <el-radio :value="1">启用</el-radio>
        <el-radio
          :value="0"
          :disabled="formData.serviceCode === 'access-service'"
          >停用</el-radio
        >
      </el-radio-group>
      <span v-if="formData.serviceCode === 'access-service'"
        >内置管理服务不能停用</span
      >
    </el-form-item>
    <el-form-item label="服务说明">
      <el-input
        v-model="formData.description"
        type="textarea"
        :rows="3"
        maxlength="512"
        show-word-limit
        placeholder="说明服务的职责或接入边界（可选）"
      />
    </el-form-item>
    <el-form-item label="可同步的类型">
      <div class="sync-types">
        <div
          v-for="input in SYNC_TYPE_INPUTS"
          :key="input.category"
          class="sync-types__row"
        >
          <span class="sync-types__label">{{ input.label }}</span>
          <el-select
            v-model="syncTypes.values[input.category]"
            multiple
            filterable
            allow-create
            default-first-option
            :placeholder="input.placeholder"
            class="w-full!"
            @change="markSyncTypesDirty(input.category)"
          >
            <el-option
              v-for="type in optionsOf(input.category)"
              :key="type.id"
              :label="`${type.name}（${type.typeCode}）`"
              :value="type.typeCode"
            />
          </el-select>
        </div>
        <div class="form-help">
          未声明的分类，该服务的对应同步全部被拒绝。角色同步只接受自定义角色类型，预置角色类型
          （BASIC_ROLE/PERSONAL）声明不生效；成员关系同步声明 BASIC_ROLE
          后可绑定。
        </div>
        <div v-if="typeCandidatesError" class="form-help">
          类型候选加载失败，可直接输入类型编码；保存时仍由服务端核验
        </div>
      </div>
    </el-form-item>
    <el-form-item label="扩展属性" prop="extra">
      <el-input
        v-model="formData.extra"
        type="textarea"
        :rows="3"
        placeholder='可选 JSON，其他扩展设置，如 {"owner":"platform"}'
        class="font-mono"
      />
    </el-form-item>
  </el-form>
</template>

<style lang="scss" scoped>
.service-form {
  :deep(.el-form-item) {
    margin-bottom: 18px;
  }

  :deep(.el-form-item:last-child) {
    margin-bottom: 0;
  }
}

.sync-types {
  width: 100%;
}

.sync-types__row {
  display: flex;
  gap: var(--space-2);
  align-items: center;

  & + & {
    margin-top: var(--space-2);
  }
}

.sync-types__label {
  flex: none;
  font-size: 12px;
  color: var(--el-text-color-secondary);
}

.form-help {
  width: 100%;
  margin-top: var(--space-2);
  font-size: 12px;
  line-height: 1.4;
  color: var(--el-text-color-secondary);
}
</style>
