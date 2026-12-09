<script setup lang="ts">
import { PREVIEW_BOUNDARY_NOTES } from "./utils/preview-impact";
/**
 * 4.1 权限授予页（v3，T-FE-036）。
 * 查看为主：左栏主体树 + 中栏矩阵（el-table-v2 虚拟滚动）+ 右栏变更清单 + 底部保存条；
 * 授予/撤销、已有授权属性与子权限配置 = 授权弹窗本地事务；授权记录/子权限现状 = 详情层只读展示；统一提交 = apply-grant-plan 单入口。
 * 路由：/perm/grant?subjectType=ROLE|ORG（角色/组织两入口已联调；PERSONAL 预留不挂路由）。
 */
import { computed, ref } from "vue";
import { hasPerms } from "@/utils/auth";
import { PERMISSION_GRANT_PERMS } from "./utils/perms";
import { usePermissionGrant } from "./utils/hook";
import SubjectTreePanel from "./components/SubjectTreePanel.vue";
import GrantMatrixPanel from "./components/GrantMatrixPanel.vue";
import ChangeListPanel from "./components/ChangeListPanel.vue";
import GrantDialog from "./components/GrantDialog.vue";
import PermissionDetailDrawer from "./components/PermissionDetailDrawer.vue";
import GrantPreviewDrawer from "./components/GrantPreviewDrawer.vue";
import { previewGrantPlan } from "@/api/permission-grant";
import type { GrantPlanPreviewResp } from "@/api/permission-grant";
import { buildGrantPlan } from "./utils/grant-plan";
import View from "~icons/ep/view";

defineOptions({ name: "PermGrant" });

const {
  subjectType,
  canView,
  capability,
  grantStore,
  allResourceForest,
  allOperationDefs,
  resourceForest,
  operationDefs,
  conditions,
  depsLoading,
  typePermDenied,
  retryLoadDeps,
  retryInFlight,
  typeCandidates,
  currentTypeCode,
  subjectPermissionTypes,
  matrixLoading,
  includeResourceInherit,
  includeOpInherit,
  resourceKeyword,
  hiddenColumnCodes,
  effective,
  sourceChain,
  effectiveTruncated,
  unionColumns,
  visibleColumns,
  handleSelectSubject,
  handleSwitchType,
  confirmDiscardIfDirty,
  subjectTreeRef,
  activeKey,
  selectingKey,
  onSelectSubject,
  frozen,
  dialogVisible,
  dialogInitial,
  openGrantDialog,
  handleDialogConfirm,
  drawerVisible,
  drawerTarget,
  drawerRecords,
  openDetail,
  childrenOf,
  handleSaveAll,
  handleRevertAll,
  locateRequest,
  handleLocateChange
} = usePermissionGrant();

const hasSubject = computed(() => grantStore.context != null);

// ========== 授撤影响预览（T-PERM-073，M5：仅供参考、保存独立） ==========

const previewVisible = ref(false);
const previewLoading = ref(false);
const previewResp = ref<GrantPlanPreviewResp | null>(null);
const previewError = ref<string | null>(null);

/** 手动预览（用户定案 2026-09-21：变更清单手动按钮触发，保存不依赖预览）。
 *  与保存共用同一 plan 构建（buildGrantPlan）；失败=无法预览，不展示为零影响。 */
async function handlePreviewImpact() {
  const context = grantStore.context;
  if (!context || grantStore.changes.length === 0) return;
  const plan = buildGrantPlan(grantStore.changes);
  if (!plan) return;
  previewVisible.value = true;
  previewLoading.value = true;
  previewResp.value = null;
  previewError.value = null;
  try {
    previewResp.value = await previewGrantPlan({
      request: {
        // domainCode 恒 null（P1-1：授权页全部请求恒传 null，GrantContext 定案）
        domainCode: null,
        roleTypeCode: context.roleTypeCode,
        roleExternalId: context.roleExternalId,
        // T-ACCESS-174：预览专用请求无版本字段（预览只读，旧版本由保存时 20082 拦截）
        plan
      },
      // 影响抽屉只消费授撤影响段，跳过生效集合子孙展开
      includeImpact: true,
      includeEffective: false
    });
  } catch (error: unknown) {
    const message =
      error && typeof error === "object" && "message" in error
        ? String((error as { message?: unknown }).message ?? "")
        : "";
    previewError.value = message || "预览请求失败";
  } finally {
    previewLoading.value = false;
  }
}

// ========== 矩阵单元格事件 ==========

function onCellGrant(initial: {
  operationCode: string;
  resourceTypeCode: string;
  resourceCode: string | null;
  codeType: string | null;
  scopeMode: "INSTANCE" | "ALL";
}) {
  openGrantDialog(initial);
}

function onCellDetail(target: NonNullable<typeof drawerTarget.value>) {
  openDetail(target);
}
</script>

<template>
  <div class="perm-grant-page">
    <!-- 无矩阵查看权限（ROLE:VIEW）→ 整页占位（§10 无权降级） -->
    <div v-if="!canView" class="page-empty-card">
      <el-result
        icon="warning"
        title="无权限"
        sub-title="您没有权限查看权限授予页（需要 ROLE:VIEW），请联系管理员"
      />
    </div>

    <template v-else>
      <!-- 三栏：主体树 / 矩阵 / 变更清单 -->
      <div class="page-body">
        <aside class="subject-col">
          <SubjectTreePanel
            ref="subjectTreeRef"
            :subject-type="subjectType"
            :active-key="activeKey"
            :selecting-key="selectingKey"
            :disabled="grantStore.isSaving"
            @request-select="onSelectSubject"
          />
        </aside>

        <main class="matrix-col">
          <el-alert
            v-if="effectiveTruncated"
            class="matrix-truncation-alert"
            title="当前资源类型生效视图超出展示预算（前 2000 条），矩阵可能不完整"
            type="warning"
            :closable="false"
            show-icon
          />
          <GrantMatrixPanel
            v-model:keyword="resourceKeyword"
            v-model:include-resource-inherit="includeResourceInherit"
            v-model:include-op-inherit="includeOpInherit"
            v-model:hidden-column-codes="hiddenColumnCodes"
            class="matrix-panel-fill"
            :source-chain="sourceChain"
            :resource-forest="resourceForest"
            :type-candidates="typeCandidates"
            :type-perm-denied="typePermDenied"
            :retry-in-flight="retryInFlight"
            :current-type-code="currentTypeCode"
            :permission-type-codes="subjectPermissionTypes"
            :visible-columns="visibleColumns"
            :union-columns="unionColumns"
            :capability="capability"
            :matrix-loading="matrixLoading"
            :has-subject="hasSubject"
            :subject-name="grantStore.context?.displayName ?? null"
            :locate-request="locateRequest"
            @switch-type="handleSwitchType"
            @retry-deps="retryLoadDeps"
            @cell-detail="onCellDetail"
            @cell-grant="onCellGrant"
            @grant="openGrantDialog()"
          />
        </main>

        <aside
          v-if="grantStore.isDirty || grantStore.submit.kind === 'saveFailed'"
          class="change-col"
        >
          <ChangeListPanel
            :changes="grantStore.changes"
            :disabled="frozen"
            :submit="grantStore.submit"
            @locate="handleLocateChange"
            @revert="change => grantStore.revertChange(change.changeId)"
          />
        </aside>
      </div>

      <!-- 底部固定条：放弃全部 / 保存全部 (N) -->
      <el-alert
        v-if="hasSubject && grantStore.isDirty"
        :title="PREVIEW_BOUNDARY_NOTES[1]"
        :description="PREVIEW_BOUNDARY_NOTES[2]"
        type="info"
        :closable="false"
        show-icon
      />
      <footer
        v-if="
          hasSubject &&
          (grantStore.isDirty || grantStore.submit.kind !== 'idle')
        "
        class="page-footer"
      >
        <span
          v-if="grantStore.submit.kind === 'saveFailed'"
          class="footer-status failed"
        >
          <span class="status-dot" />{{ grantStore.submit.message }}
        </span>
        <span v-else-if="grantStore.isDirty" class="footer-status">
          <span class="status-dot" />{{ grantStore.changeCount }} 条未保存变更
        </span>
        <div class="footer-actions">
          <el-button
            :disabled="!grantStore.isDirty || frozen"
            @click="handleRevertAll"
          >
            放弃全部
          </el-button>
          <el-button
            v-if="capability === 'edit'"
            :icon="View"
            :loading="previewLoading"
            :disabled="!grantStore.isDirty || frozen"
            @click="handlePreviewImpact"
          >
            预览影响
          </el-button>
          <el-button
            v-if="capability === 'edit'"
            type="primary"
            :loading="grantStore.isSaving"
            :disabled="!grantStore.isDirty || frozen"
            @click="handleSaveAll"
          >
            保存全部（{{ grantStore.changeCount }}）
          </el-button>
        </div>
      </footer>

      <!-- 授权弹窗（操作 + 资源树单屏编辑，勾选授权/取消撤销） -->
      <GrantDialog
        v-model="dialogVisible"
        :initial="dialogInitial"
        :operations="operationDefs"
        :resource-forest="resourceForest"
        :all-operations="allOperationDefs"
        :all-resource-forest="allResourceForest"
        :resource-types="typeCandidates"
        :conditions="conditions"
        :records="effective.mains"
        :baseline="grantStore.baseline"
        :draft-changes="grantStore.changes"
        :subject-key="
          grantStore.context ?? { roleTypeCode: '', roleExternalId: '' }
        "
        @confirm="handleDialogConfirm"
      />

      <!-- 权限详情仅展示授权记录与子权限；所有变更统一在授权弹窗完成。 -->
      <PermissionDetailDrawer
        v-model="drawerVisible"
        :target="drawerTarget"
        :records="drawerRecords"
        :children-provider="childrenOf"
        :conditions="conditions"
      />

      <!-- 授撤影响预览（T-PERM-073：仅供参考；保存独立、不依赖预览结果） -->
      <GrantPreviewDrawer
        v-model="previewVisible"
        :loading="previewLoading"
        :resp="previewResp"
        :error="previewError"
      />
    </template>
  </div>
</template>

<style lang="scss" scoped>
/* ==========================================================
   简约商务风（页面私有，不污染其他页面）
   - 画布：浅灰 --el-bg-color-page，面板：白色卡片
   - 层级：1px 浅边框 + 轻阴影 + --radius-lg 圆角
   - 全部使用 Element Plus CSS 变量，dark 模式自动适配
   ========================================================== */
.perm-grant-page {
  display: flex;
  flex-direction: column;
  gap: var(--space-3);
  height: calc(100vh - var(--header-offset, 84px));
  padding: var(--space-3);
  background: var(--el-bg-color-page);

  /* 无权限占位：居中白卡片 */
  .page-empty-card {
    display: flex;
    flex: 1;
    align-items: center;
    justify-content: center;
    background: var(--el-bg-color);
    border: 1px solid var(--el-border-color-lighter);
    border-radius: var(--radius-lg);
  }

  /* ---------- 三栏：白卡片，间距分隔 ---------- */
  .page-body {
    display: flex;
    flex: 1;
    gap: var(--space-3);
    min-height: 0;

    .subject-col {
      flex-shrink: 0;
      width: 252px;
    }

    .matrix-col {
      display: flex;
      flex: 1;
      flex-direction: column;
      gap: var(--space-2);
      min-width: 0;
      min-height: 0;

      .matrix-truncation-alert {
        flex-shrink: 0;
      }

      .matrix-panel-fill {
        flex: 1;
        height: auto;
        min-height: 0;
      }
    }

    .change-col {
      flex-shrink: 0;
      width: 312px;
    }
  }

  /* ---------- 底部保存条（卡片化） ---------- */
  .page-footer {
    display: flex;
    flex-shrink: 0;
    gap: var(--space-4);
    align-items: center;
    justify-content: space-between;
    padding: var(--space-3) var(--space-5);
    background: var(--el-bg-color);
    border: 1px solid var(--el-border-color-lighter);
    border-radius: var(--radius-lg);
    box-shadow: 0 -2px 12px rgb(15 23 42 / 5%);

    .footer-status {
      display: inline-flex;
      gap: var(--space-2);
      align-items: center;
      font-size: 13px;
      color: var(--el-text-color-secondary);

      .status-dot {
        width: 6px;
        height: 6px;
        background: var(--el-color-warning);
        border-radius: var(--radius-full);
      }

      &.failed {
        color: var(--el-color-danger);

        .status-dot {
          background: var(--el-color-danger);
        }
      }
    }

    .footer-actions {
      display: flex;
      gap: var(--space-2);
    }
  }
}
</style>
