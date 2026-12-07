<script setup lang="ts">
import { ref, reactive, computed, watch, onMounted } from "vue";
import type { FormInstance, FormRules } from "element-plus";
import type { BizDomainResp } from "@/api/biz-domain";
import { TYPE_KEY, type TypeDefResp } from "@/api/type-def";
import { loadAllTypeDefs } from "@/api/type-def-options";
import type { BizDomainFormData } from "../utils/types";

defineOptions({
  name: "BizDomainForm"
});

const props = defineProps<{
  mode: "create" | "edit";
  /** 编辑时的初始数据（来自表格行） */
  initialData?: BizDomainResp | null;
  /** 租户下是否已存在全局域（仅 create 态消费：已存在时开关禁用+提示，后端 20057 兜底） */
  globalExists?: boolean;
}>();

const defaultFormData = (): BizDomainFormData => ({
  code: "",
  name: "",
  description: "",
  global: false,
  classificationDeclared: false,
  resourceTypeCodes: []
});

const formData = reactive<BizDomainFormData>({ ...defaultFormData() });
const formRef = ref<FormInstance>();
const resourceTypeOptions = ref<TypeDefResp[]>([]);
const loadingTypes = ref(false);

const isEdit = computed(() => props.mode === "edit");
const globalExists = computed(() => props.globalExists === true);
const isGlobalDomain = computed(() =>
  isEdit.value ? props.initialData?.global === true : formData.global
);

const rules = computed<FormRules>(() => ({
  code: [
    { required: true, message: "请输入业务域编码", trigger: "blur" },
    {
      pattern: /^[A-Z][A-Z0-9_]*$/,
      message: "仅支持大写字母开头，含大写字母/数字/下划线",
      trigger: "blur"
    },
    { max: 64, message: "最长 64 字符", trigger: "blur" }
  ],
  name: [
    { required: true, message: "请输入业务域名称", trigger: "blur" },
    { max: 128, message: "最长 128 字符", trigger: "blur" }
  ]
}));

async function loadResourceTypes() {
  loadingTypes.value = true;
  try {
    resourceTypeOptions.value = await loadAllTypeDefs({
      typeKey: TYPE_KEY.RESOURCE_TYPE
    });
  } catch {
    resourceTypeOptions.value = [];
  } finally {
    loadingTypes.value = false;
  }
}

function onGlobalChange(val: boolean) {
  if (!val) {
    formData.classificationDeclared = formData.resourceTypeCodes.length > 0;
  }
}

function onDeclaredChange(val: boolean) {
  if (!val) {
    formData.resourceTypeCodes = [];
  }
}

function initFormData() {
  if (props.mode === "edit" && props.initialData) {
    Object.assign(formData, {
      code: props.initialData.code,
      name: props.initialData.name,
      description: props.initialData.description ?? "",
      global: props.initialData.global === true,
      classificationDeclared: props.initialData.classificationDeclared === true,
      resourceTypeCodes: [...(props.initialData.resourceTypeCodes ?? [])]
    });
  } else {
    Object.assign(formData, defaultFormData());
  }
}

function getFormData(): BizDomainFormData {
  return {
    ...formData,
    resourceTypeCodes: [...formData.resourceTypeCodes]
  };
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

function resetForm() {
  Object.assign(formData, defaultFormData());
  formRef.value?.resetFields();
}

watch(
  () => props.initialData,
  () => initFormData(),
  { immediate: true }
);

onMounted(() => {
  loadResourceTypes();
});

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
    label-width="108px"
    class="biz-domain-form"
  >
    <el-form-item label="域编码" prop="code">
      <el-input
        v-if="isEdit"
        :model-value="formData.code"
        readonly
        class="w-full!"
      />
      <el-input
        v-else
        v-model="formData.code"
        placeholder="如 HR / ORDER / CRM"
        clearable
        maxlength="64"
      />
    </el-form-item>

    <el-form-item label="域名称" prop="name">
      <el-input
        v-model="formData.name"
        placeholder="如 人事域"
        clearable
        maxlength="128"
      />
    </el-form-item>

    <el-form-item label="描述" prop="description">
      <el-input
        v-model="formData.description"
        type="textarea"
        :rows="2"
        placeholder="可空，业务域用途说明"
      />
    </el-form-item>

    <el-form-item v-if="!isEdit" label="全局域">
      <el-switch
        v-model="formData.global"
        :disabled="globalExists"
        active-text="设为全局域"
        @change="onGlobalChange"
      />
      <div v-if="globalExists" class="form-hint">
        该租户已存在全局域（每租户仅一个），本次将创建普通域
      </div>
    </el-form-item>

    <el-form-item v-if="isGlobalDomain" label="显式声明分类">
      <el-switch
        v-model="formData.classificationDeclared"
        active-text="显式声明"
        inactive-text="动态补集"
        @change="onDeclaredChange"
      />
      <div class="form-hint">
        {{
          formData.classificationDeclared
            ? "已开启显式声明：下方留空时表示全局域归类为空集；选择类型后仅包含所选类型。"
            : "未开启显式声明：全局域自动承接未被任何普通域归类的全部资源类型（动态补集）。"
        }}
      </div>
    </el-form-item>

    <el-form-item
      v-if="!isGlobalDomain || formData.classificationDeclared"
      label="关联资源类型"
      prop="resourceTypeCodes"
    >
      <el-select
        v-model="formData.resourceTypeCodes"
        multiple
        filterable
        clearable
        :loading="loadingTypes"
        placeholder="选择归属该业务域的资源类型（可多选）"
        class="w-full!"
      >
        <el-option
          v-for="item in resourceTypeOptions"
          :key="item.typeCode"
          :label="`${item.name}（${item.typeCode}）`"
          :value="item.typeCode"
        />
      </el-select>
      <div class="form-hint">
        业务域仅用于分类展示，不参与鉴权判定；同一资源类型可同时归类到多个业务域。
      </div>
    </el-form-item>
  </el-form>
</template>

<style lang="scss" scoped>
.biz-domain-form {
  :deep(.el-form-item) {
    margin-bottom: 18px;
  }

  :deep(.el-form-item:last-child) {
    margin-bottom: 0;
  }
}

.form-hint {
  width: 100%;
  margin-top: 4px;
  font-size: 12px;
  line-height: 1.4;
  color: var(--el-color-info);
}
</style>
