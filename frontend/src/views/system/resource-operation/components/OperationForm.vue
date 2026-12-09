<script setup lang="ts">
import { ref, reactive, computed, watch } from "vue";
import type { FormInstance, FormRules } from "element-plus";
import type { OperationPermissionResp } from "@/api/resource-operation";
import type { OperationFormData } from "../utils/types";

defineOptions({ name: "OperationForm" });

const props = defineProps<{
  mode: "create" | "edit";
  /** 编辑时的初始数据 */
  initialData?: OperationPermissionResp | null;
  /** 当前资源类型编码（新建预填，固定只读） */
  resourceTypeCode: string;
}>();

const defaultFormData = (): OperationFormData => ({
  resourceTypeCode: props.resourceTypeCode,
  code: "",
  name: ""
});

const formData = reactive<OperationFormData>({ ...defaultFormData() });
const formRef = ref<FormInstance>();
const isEdit = computed(() => props.mode === "edit");

/** 校验规则。code 为业务键（uk_operation_permission_typed: tenant+type+code），编辑态只读；
 *  T-ACCESS-172 去位掩码后无位值/掩码字段，覆盖关系经蕴含边接口单独配置。 */
const rules = computed<FormRules>(() => ({
  code: [
    { required: true, message: "请输入操作编码", trigger: "blur" },
    {
      pattern: /^[A-Z][A-Z0-9_]*$/,
      message: "大写字母开头，仅大写字母、数字、下划线",
      trigger: "blur"
    },
    { max: 64, message: "最长 64 字符", trigger: "blur" }
  ],
  name: [
    { required: true, message: "请输入操作名称", trigger: "blur" },
    { max: 128, message: "最长 128 字符", trigger: "blur" }
  ]
}));

function initFormData() {
  if (props.mode === "edit" && props.initialData) {
    Object.assign(formData, {
      resourceTypeCode: props.initialData.resourceTypeCode ?? "",
      code: props.initialData.code,
      name: props.initialData.name
    });
  } else {
    Object.assign(formData, defaultFormData());
  }
}

function getFormData(): OperationFormData {
  return { ...formData };
}

async function validate(): Promise<boolean> {
  if (!formRef.value) return false;
  try {
    await formRef.value.validate();
    return true;
  } catch {
    return false;
  }
}

watch(
  () => props.initialData,
  () => initFormData(),
  { immediate: true }
);

defineExpose({ validate, getFormData });
</script>

<template>
  <el-form
    ref="formRef"
    :model="formData"
    :rules="rules"
    label-width="90px"
    class="operation-form"
  >
    <el-form-item label="资源类型">
      <el-input
        :model-value="formData.resourceTypeCode"
        readonly
        class="w-full!"
      />
    </el-form-item>

    <el-form-item label="操作编码" prop="code">
      <!-- 编辑态只读：code 为业务键（uk_operation_permission_typed） -->
      <el-input
        v-if="isEdit"
        :model-value="formData.code"
        readonly
        class="w-full!"
      />
      <el-input
        v-else
        v-model="formData.code"
        placeholder="如 CREATE / VIEW / UPDATE / DELETE"
        clearable
        maxlength="64"
      />
    </el-form-item>

    <el-form-item label="操作名称" prop="name">
      <el-input
        v-model="formData.name"
        placeholder="用于显示的名称"
        clearable
        maxlength="128"
      />
    </el-form-item>

    <div class="field-tip">
      操作间的覆盖关系（如 UPDATE →
      VIEW）在下方「操作覆盖关系」区域经蕴含边配置， 不随操作定义表单维护。
    </div>
  </el-form>
</template>

<style lang="scss" scoped>
.operation-form {
  :deep(.el-form-item) {
    margin-bottom: 18px;
  }
}

.field-tip {
  margin-top: 4px;
  font-size: 12px;
  line-height: 1.5;
  color: var(--el-text-color-secondary);
}
</style>
