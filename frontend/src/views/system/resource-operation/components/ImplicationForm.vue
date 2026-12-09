<script setup lang="ts">
import { computed, reactive } from "vue";
import type { OperationPermissionResp } from "@/api/resource-operation";
import type { ImplicationFormData } from "../utils/types";

defineOptions({ name: "ImplicationForm" });

const props = defineProps<{
  /** 当前资源类型编码（固定只读展示） */
  resourceTypeCode: string;
  /** 当前类型操作定义（两端候选，按 id 升序由调用方保证） */
  operations: Pick<OperationPermissionResp, "id" | "code" | "name">[];
}>();

const formData = reactive<ImplicationFormData>({
  resourceTypeCode: props.resourceTypeCode,
  parentOperationCode: "",
  impliedOperationCode: ""
});

/** 候选互斥过滤（排除对方端；自环由两端互斥共同防住，提交前再校验一次） */
const parentCandidates = computed(() =>
  props.operations.filter(op => op.code !== formData.impliedOperationCode)
);
const impliedCandidates = computed(() =>
  props.operations.filter(op => op.code !== formData.parentOperationCode)
);

async function validate(): Promise<boolean> {
  return (
    formData.parentOperationCode !== "" &&
    formData.impliedOperationCode !== "" &&
    formData.parentOperationCode !== formData.impliedOperationCode
  );
}

function getFormData(): ImplicationFormData {
  return { ...formData };
}

defineExpose({ validate, getFormData });
</script>

<template>
  <div class="implication-form">
    <div class="implication-tip">
      覆盖方持有即自动覆盖被覆盖方（沿蕴含边传递，如 MANAGE → UPDATE →
      VIEW）；同类型内禁止成环。
    </div>
    <el-form label-width="90px">
      <el-form-item label="资源类型">
        <el-input :model-value="resourceTypeCode" readonly class="w-full!" />
      </el-form-item>
      <el-form-item label="覆盖方" required>
        <el-select
          v-model="formData.parentOperationCode"
          placeholder="持有它即覆盖对方"
          class="w-full!"
          filterable
          clearable
        >
          <el-option
            v-for="op in parentCandidates"
            :key="op.id"
            :value="op.code"
            :label="`${op.code}（${op.name}）`"
          />
        </el-select>
      </el-form-item>
      <div class="implication-arrow">覆盖 ↓</div>
      <el-form-item label="被覆盖方" required>
        <el-select
          v-model="formData.impliedOperationCode"
          placeholder="被自动覆盖的操作"
          class="w-full!"
          filterable
          clearable
        >
          <el-option
            v-for="op in impliedCandidates"
            :key="op.id"
            :value="op.code"
            :label="`${op.code}（${op.name}）`"
          />
        </el-select>
      </el-form-item>
    </el-form>
  </div>
</template>

<style lang="scss" scoped>
.implication-form {
  .implication-tip {
    margin-bottom: 12px;
    font-size: 12px;
    line-height: 1.5;
    color: var(--el-text-color-secondary);
  }

  .implication-arrow {
    margin: 0 0 4px 8px;
    font-size: 12px;
    color: var(--el-text-color-secondary);
  }
}
</style>
