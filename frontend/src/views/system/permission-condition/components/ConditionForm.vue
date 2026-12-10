<script setup lang="ts">
import { ref, reactive, computed, watch, onBeforeUnmount } from "vue";
import type { FormInstance, FormRules } from "element-plus";
import { type ConditionResp } from "@/api/permission-condition";
import { ReCelConditionEditor } from "@/components/ReCelConditionEditor";
import { CEL_EXPRESSION_MAX_LENGTH } from "@/utils/cel-condition";
import { useExpressionCheck } from "@/utils/cel-condition-check";
import {
  createEmptyConditionForm,
  type ConditionFormData
} from "../utils/types";

defineOptions({ name: "ConditionForm" });

const props = defineProps<{
  mode: "create" | "edit";
  /** 编辑时的完整条件数据 */
  initialData?: ConditionResp | null;
}>();

const formData = reactive<ConditionFormData>({ ...createEmptyConditionForm() });
const formRef = ref<FormInstance>();
const editorRef = ref<InstanceType<typeof ReCelConditionEditor>>();

const isEdit = computed(() => props.mode === "edit");

// T-ACCESS-175：CEL 表达式经 check-expression 防抖校验（服务端权威；20031 仅保存时兜底）；
// T-ACCESS-176：编辑器为双模式（基础表单生成 / 高级表达式输入），校验状态在这里持有并传给编辑器
const expressionCheck = useExpressionCheck();

const rules = computed<FormRules>(() => ({
  code: [
    { required: true, message: "请输入条件编码", trigger: "blur" },
    {
      pattern: /^[a-zA-Z0-9_-]+$/,
      message: "仅支持字母、数字、下划线、中划线",
      trigger: "blur"
    },
    { max: 64, message: "最长 64 字符", trigger: "blur" }
  ],
  name: [
    { required: true, message: "请输入条件名称", trigger: "blur" },
    { max: 128, message: "最长 128 字符", trigger: "blur" }
  ],
  expression: [
    {
      validator: (_rule, _value, callback) => {
        if (editorRef.value?.isIncomplete()) {
          callback(new Error("请先填完或删除未完成的条件项"));
          return;
        }
        callback();
      },
      trigger: "change"
    },
    {
      required: true,
      message:
        "条件表达式不能为空：请在基础模式添加并填完条件项，或在高级模式输入表达式",
      trigger: "blur"
    },
    {
      max: CEL_EXPRESSION_MAX_LENGTH,
      message: "最长 4096 字符",
      trigger: "blur"
    }
  ]
}));

function initFormData() {
  if (props.mode === "edit" && props.initialData) {
    Object.assign(formData, {
      code: props.initialData.code,
      name: props.initialData.name,
      enabled: props.initialData.enabled,
      description: props.initialData.description ?? "",
      expression: props.initialData.expression
    });
  } else {
    Object.assign(formData, createEmptyConditionForm());
  }
  expressionCheck.reset();
}

function getFormData(): ConditionFormData {
  return { ...formData };
}

async function validate(): Promise<boolean> {
  if (!formRef.value) return false;
  try {
    await formRef.value.validate();
  } catch {
    return false;
  }
  // CEL 表达式合法性以服务端 check-expression 为准（T-ACCESS-175）：
  // 空串由必填规则拦截（基础模式有没填完的条件项时编辑器给出的就是空串）；
  // 非空但最近一次校验未通过/未落地时同步补校验，失败阻断提交
  if (!formData.expression.trim()) return false;
  const ok = await expressionCheck.ensureChecked(formData.expression);
  // 校验端点不可用（网络异常）：不以前端校验阻断，
  // 合法性由后端保存校验（20031）兜底
  return ok || expressionCheck.unavailable.value;
}

watch(
  () => props.initialData,
  () => initFormData(),
  { immediate: true }
);

onBeforeUnmount(() => {
  expressionCheck.reset();
});

defineExpose({ validate, getFormData });
</script>

<template>
  <el-form
    ref="formRef"
    :model="formData"
    :rules="rules"
    label-width="100px"
    class="condition-form"
  >
    <el-form-item label="条件编码" prop="code">
      <!-- 编辑态只读：code 为业务键（uk_permission_condition: tenant+code） -->
      <el-input
        v-if="isEdit"
        :model-value="formData.code"
        readonly
        class="w-full!"
      />
      <el-input
        v-else
        v-model="formData.code"
        placeholder="条件编码（业务键，创建后不可改）"
        clearable
        maxlength="64"
      />
    </el-form-item>

    <el-form-item label="条件名称" prop="name">
      <el-input
        v-model="formData.name"
        placeholder="请输入条件名称"
        clearable
        maxlength="128"
        show-word-limit
      />
    </el-form-item>

    <el-form-item label="启用">
      <el-switch v-model="formData.enabled" />
    </el-form-item>

    <el-form-item label="Gateway 评估">
      <!-- T-ACCESS-175：gatewayEvaluable 由服务端按表达式引用的变量派生，表单只读展示 -->
      <el-tag
        v-if="isEdit && initialData"
        :type="initialData.gatewayEvaluable ? 'warning' : 'info'"
        size="small"
        effect="plain"
      >
        {{ initialData.gatewayEvaluable ? "可下发" : "实时鉴权" }}
      </el-tag>
      <span class="form-tip">
        由服务端按表达式引用的变量自动判定（仅引用 request.* 可下发 Gateway
        评估），保存后更新
      </span>
    </el-form-item>

    <el-form-item label="描述">
      <el-input
        v-model="formData.description"
        type="textarea"
        :rows="2"
        placeholder="可空"
        maxlength="512"
      />
    </el-form-item>

    <el-form-item label="条件表达式" prop="expression" required>
      <!-- T-ACCESS-176：CEL 双模式编辑器（基础表单生成规范表达式 / 高级模式直接输入），
           长度上限由编辑器 maxlength 承担、实时校验状态由本表单持有并传入 -->
      <ReCelConditionEditor
        ref="editorRef"
        v-model="formData.expression"
        :error="expressionCheck.error.value"
        :checking="expressionCheck.checking.value"
        :gateway-evaluable="expressionCheck.gatewayEvaluable.value"
        @update:model-value="expressionCheck.scheduleCheck"
      />
    </el-form-item>
  </el-form>
</template>

<style lang="scss" scoped>
.condition-form {
  :deep(.el-form-item) {
    margin-bottom: 18px;
  }

  :deep(.el-form-item:last-child) {
    margin-bottom: 0;
  }
}

.form-tip {
  margin-left: var(--space-2);
  font-size: 12px;
  color: var(--el-text-color-secondary);
}
</style>
