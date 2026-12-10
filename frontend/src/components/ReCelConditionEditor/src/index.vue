<script setup lang="ts">
/**
 * CEL 条件双模式编辑器（T-ACCESS-176，重构方案 §7.1「前端双模式编辑」）。
 * - 基础模式：可视化表单（日期范围 / 时间范围 / 星期 / IP 白黑名单）生成规范 CEL；
 * - 高级模式：CEL 表达式输入框 + 变量说明弹层。实时校验由宿主的 useExpressionCheck 承担，
 *   校验状态经 props 传入，编辑器自己不发请求。
 *
 * 值与完整性分离：
 * - 基础模式条件项全部填完 → 生成文本并 emit；全部删空 → emit 空串；
 * - 基础模式存在未填完的条件项 → 不覆写 modelValue（防止切换模式或授权弹窗切换槽位时丢失
 *   已有条件项），并经 `defineExpose({ isIncomplete })` 暴露未完成态由宿主拦截提交。
 * - 切到高级模式：输入框保留当前 modelValue，基础表单草稿留在组件内，文本没被改过时切回来
 *   原样恢复；文本改过时切回基础模式按当前文本重建表单（解析不了提示并留在高级模式）。
 * - 宿主重置 modelValue（换成另一条记录）：按新文本重新初始化。
 * 模式切换与草稿规则在 ./model.ts（createCelEditorModel），本文件只做模板与宿主接线。
 */
import { watch } from "vue";
import { message } from "@/utils/message";
import {
  CEL_EXPRESSION_MAX_LENGTH,
  CEL_VARIABLE_HINT
} from "@/utils/cel-condition";
import {
  BASIC_ITEM_TYPE_OPTIONS,
  BASIC_LOGIC_OPTIONS,
  WEEKDAY_OPTIONS,
  findBasicItemProblem,
  type BasicItem
} from "@/utils/cel-basic-rules";
import { createCelEditorModel, type CelEditorRow } from "./model";

defineOptions({ name: "ReCelConditionEditor" });

const props = withDefaults(
  defineProps<{
    /** CEL 表达式（v-model） */
    modelValue: string;
    /** 最近一次校验的失败原因（宿主 useExpressionCheck.error） */
    error?: string | null;
    /** 校验进行中 */
    checking?: boolean;
    /** 最近一次校验得出的可下发属性：true = 可下发 Gateway 本地评估；null = 尚未得出结论 */
    gatewayEvaluable?: boolean | null;
    disabled?: boolean;
    /** 高级模式输入框行数 */
    rows?: number;
    placeholder?: string;
  }>(),
  {
    error: null,
    checking: false,
    gatewayEvaluable: null,
    disabled: false,
    rows: 4,
    placeholder: "CEL 表达式，如 request.hour >= 9 && request.hour < 18"
  }
);

const emit = defineEmits<{
  (e: "update:modelValue", value: string): void;
}>();

/** 变量说明弹层宽度（文案按行排版，窄了会频繁折行） */
const HINT_POPOVER_WIDTH = 440;

// 模式切换与草稿规则在 ./model.ts（可用单测锁定），这里只做宿主接线
const model = createCelEditorModel({
  getExpression: () => props.modelValue,
  setExpression: text => emit("update:modelValue", text),
  notify: text => message(text, { type: "warning" })
});
const {
  mode,
  logic,
  rows: basicRows,
  cidrInputs,
  basicComplete,
  basicIncomplete,
  basicPreview,
  syncFromBasic,
  addRow,
  removeRow,
  changeType,
  addCidr,
  removeCidr,
  requestMode,
  editExpression
} = model;

watch(() => props.modelValue, model.reset, { immediate: true });

function problemOf(row: CelEditorRow): string | null {
  return findBasicItemProblem(row.data);
}

function handleRemoveCidr(row: CelEditorRow, cidr: string) {
  if (props.disabled) return;
  removeCidr(row, cidr);
}

defineExpose({
  /** 基础模式存在未填完或取值自相矛盾的条件项时返回 true（供宿主拦截提交） */
  isIncomplete: () => basicIncomplete.value
});
</script>

<template>
  <div class="cel-editor">
    <div class="cel-editor__bar">
      <el-radio-group
        :model-value="mode"
        size="small"
        :disabled="disabled"
        @update:model-value="requestMode"
      >
        <el-radio-button value="basic">基础模式</el-radio-button>
        <el-radio-button value="advanced">高级模式</el-radio-button>
      </el-radio-group>
      <el-popover
        v-if="mode === 'advanced'"
        placement="bottom-end"
        :width="HINT_POPOVER_WIDTH"
        trigger="click"
      >
        <template #reference>
          <el-button link type="primary" size="small">变量与函数说明</el-button>
        </template>
        <pre class="cel-hint">{{ CEL_VARIABLE_HINT }}</pre>
      </el-popover>
      <el-tag v-else type="warning" size="small" effect="plain">
        基础模式生成的条件可下发 Gateway 评估
      </el-tag>
    </div>

    <div v-if="mode === 'basic'" class="cel-basic">
      <el-alert
        type="info"
        :closable="false"
        show-icon
        title="日期、时间与星期按部署配置的条件时区换算（缺省 UTC），与浏览器时区无关"
      />
      <div class="cel-basic__logic">
        <span class="cel-basic__label">条件项之间</span>
        <el-radio-group
          v-model="logic"
          size="small"
          :disabled="disabled"
          @change="syncFromBasic"
        >
          <el-radio
            v-for="option in BASIC_LOGIC_OPTIONS"
            :key="option.value"
            :value="option.value"
          >
            {{ option.label }}
          </el-radio>
        </el-radio-group>
      </div>

      <div
        v-for="(row, index) in basicRows"
        :key="row.key"
        class="cel-basic__item"
      >
        <div class="cel-basic__item-head">
          <span class="cel-basic__label">条件 {{ index + 1 }}</span>
          <el-select
            :model-value="row.data.type"
            size="small"
            class="cel-basic__type"
            :disabled="disabled"
            @update:model-value="
              (type: string) => changeType(row, type as BasicItem['type'])
            "
          >
            <el-option
              v-for="option in BASIC_ITEM_TYPE_OPTIONS"
              :key="option.value"
              :label="option.label"
              :value="option.value"
            />
          </el-select>
          <el-button
            link
            type="danger"
            size="small"
            :disabled="disabled"
            @click="removeRow(index)"
          >
            删除
          </el-button>
        </div>

        <div v-if="row.data.type === 'DATE_RANGE'" class="cel-basic__params">
          <el-date-picker
            v-model="row.data.startDate"
            type="date"
            value-format="YYYY-MM-DD"
            placeholder="开始日期（含）"
            size="small"
            class="cel-basic__bound"
            :disabled="disabled"
            @update:model-value="syncFromBasic"
          />
          <span class="cel-basic__label">至</span>
          <el-date-picker
            v-model="row.data.endDate"
            type="date"
            value-format="YYYY-MM-DD"
            placeholder="结束日期（含）"
            size="small"
            class="cel-basic__bound"
            :disabled="disabled"
            @update:model-value="syncFromBasic"
          />
        </div>

        <div
          v-else-if="row.data.type === 'TIME_RANGE'"
          class="cel-basic__params"
        >
          <el-time-picker
            v-model="row.data.startTime"
            format="HH:mm"
            value-format="HH:mm"
            placeholder="开始时间（含）"
            size="small"
            class="cel-basic__bound"
            :disabled="disabled"
            @update:model-value="syncFromBasic"
          />
          <span class="cel-basic__label">至</span>
          <el-time-picker
            v-model="row.data.endTime"
            format="HH:mm"
            value-format="HH:mm"
            placeholder="结束时间（不含）"
            size="small"
            class="cel-basic__bound"
            :disabled="disabled"
            @update:model-value="syncFromBasic"
          />
        </div>

        <el-checkbox-group
          v-else-if="row.data.type === 'DAY_OF_WEEK'"
          v-model="row.data.days"
          :disabled="disabled"
          @update:model-value="syncFromBasic"
        >
          <el-checkbox
            v-for="option in WEEKDAY_OPTIONS"
            :key="option.value"
            :value="option.value"
          >
            {{ option.label }}
          </el-checkbox>
        </el-checkbox-group>

        <div v-else class="cel-basic__ip">
          <div class="cel-basic__cidr-row">
            <el-input
              v-model="cidrInputs[row.key]"
              placeholder="输入 IP 或网段后回车添加，如 192.168.1.0/24"
              size="small"
              class="cel-basic__cidr-input"
              :disabled="disabled"
              @keyup.enter="addCidr(row)"
            />
            <el-button size="small" :disabled="disabled" @click="addCidr(row)">
              添加
            </el-button>
          </div>
          <div v-if="row.data.cidrs.length" class="cel-basic__tags">
            <el-tag
              v-for="cidr in row.data.cidrs"
              :key="cidr"
              :closable="!disabled"
              size="small"
              :disable-transitions="true"
              @close="handleRemoveCidr(row, cidr)"
            >
              {{ cidr }}
            </el-tag>
          </div>
        </div>

        <div v-if="problemOf(row)" class="cel-basic__problem">
          {{ problemOf(row) }}
        </div>
      </div>

      <el-button
        size="small"
        type="primary"
        plain
        :disabled="disabled"
        @click="addRow"
      >
        添加条件项
      </el-button>

      <div class="cel-basic__preview">
        <span class="cel-basic__label">生成的表达式</span>
        <pre class="cel-basic__expression">{{
          basicPreview || "（尚无完整条件项）"
        }}</pre>
        <div v-if="!basicComplete" class="cel-basic__problem">
          {{
            basicRows.length === 0
              ? "请至少添加一个条件项，或切到高级模式直接编写表达式"
              : "有条件项还没填完，填完或删除后才会更新表达式并允许提交"
          }}
        </div>
      </div>
    </div>

    <template v-else>
      <el-input
        :model-value="modelValue"
        type="textarea"
        :rows="rows"
        :maxlength="CEL_EXPRESSION_MAX_LENGTH"
        show-word-limit
        :placeholder="placeholder"
        :disabled="disabled"
        @update:model-value="editExpression"
      />
      <div v-if="error" class="cel-editor__error" role="alert">{{ error }}</div>
      <div v-else-if="checking" class="cel-editor__tip">表达式校验中…</div>
      <div v-else-if="gatewayEvaluable !== null" class="cel-editor__tip">
        <el-tag
          :type="gatewayEvaluable ? 'warning' : 'info'"
          size="small"
          effect="plain"
        >
          {{
            gatewayEvaluable
              ? "可下发 Gateway 评估"
              : "引用主体或资源变量，回源实时判定"
          }}
        </el-tag>
      </div>
    </template>
  </div>
</template>

<style lang="scss" scoped>
.cel-editor {
  --cel-basic-type-width: 128px;
  --cel-basic-bound-width: 172px;
  --cel-basic-cidr-min-width: 200px;

  display: flex;
  flex-direction: column;
  gap: var(--space-2);
  width: 100%;
}

.cel-editor__bar {
  display: flex;
  gap: var(--space-2);
  align-items: center;
  justify-content: space-between;
}

.cel-editor__error {
  font-size: var(--el-font-size-extra-small);
  color: var(--el-color-danger);
}

.cel-editor__tip {
  display: flex;
  gap: var(--space-1);
  align-items: center;
  font-size: var(--el-font-size-extra-small);
  color: var(--el-text-color-secondary);
}

.cel-hint {
  max-height: var(--popover-max-height);
  padding: 0;
  margin: 0;
  overflow: auto;
  font-family: ui-monospace, SFMono-Regular, Menlo, Monaco, Consolas, monospace;
  font-size: var(--el-font-size-extra-small);
  line-height: 1.6;
  color: var(--el-text-color-regular);
  white-space: pre-wrap;
}

.cel-basic {
  display: flex;
  flex-direction: column;
  gap: var(--space-2);
}

.cel-basic__logic {
  display: flex;
  gap: var(--space-2);
  align-items: center;
}

.cel-basic__label {
  font-size: var(--el-font-size-small);
  color: var(--el-text-color-regular);
}

.cel-basic__item {
  padding: var(--space-2);
  background: var(--el-fill-color-light);
  border: 1px solid var(--el-border-color-lighter);
  border-radius: var(--radius-md);
}

.cel-basic__item-head {
  display: flex;
  gap: var(--space-2);
  align-items: center;
  justify-content: space-between;
  margin-bottom: var(--space-2);
}

.cel-basic__type {
  flex: 1;
  width: var(--cel-basic-type-width);
}

.cel-basic__params {
  display: flex;
  flex-wrap: wrap;
  gap: var(--space-2);
  align-items: center;
}

.cel-basic__bound {
  width: var(--cel-basic-bound-width);
}

.cel-basic__ip {
  display: flex;
  flex-direction: column;
  gap: var(--space-1);
}

.cel-basic__cidr-row {
  display: flex;
  gap: var(--space-2);
  align-items: center;
}

.cel-basic__cidr-input {
  flex: 1;
  min-width: var(--cel-basic-cidr-min-width);
}

.cel-basic__tags {
  display: flex;
  flex-wrap: wrap;
  gap: var(--space-1);
}

.cel-basic__problem {
  margin-top: var(--space-1);
  font-size: var(--el-font-size-extra-small);
  color: var(--el-color-warning);
}

.cel-basic__preview {
  display: flex;
  flex-direction: column;
  gap: var(--space-1);
}

.cel-basic__expression {
  padding: var(--space-2);
  margin: 0;
  font-family: ui-monospace, SFMono-Regular, Menlo, Monaco, Consolas, monospace;
  font-size: var(--el-font-size-extra-small);
  line-height: 1.6;
  color: var(--el-text-color-regular);
  word-break: break-all;
  white-space: pre-wrap;
  background: var(--el-fill-color-lighter);
  border-radius: var(--radius-md);
}
</style>
