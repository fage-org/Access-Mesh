<script setup lang="ts">
import { ref, h, computed } from "vue";
import { useBizDomain } from "./utils/hook";
import BizDomainForm from "./components/BizDomainForm.vue";
import { PureTableBar } from "@/components/RePureTableBar";
import { addDialog } from "@/components/ReDialog";
import { hasPerms } from "@/utils/auth";
import { BIZ_DOMAIN_PERMS } from "./utils/perms";
import type { BizDomainResp } from "@/api/biz-domain";
import { useRenderIcon } from "@/components/ReIcon/src/hooks";
import AddFill from "~icons/ri/add-circle-line";
import Search from "~icons/ep/search";
import Refresh from "~icons/ep/refresh";
import EditPen from "~icons/ep/edit-pen";
import Delete from "~icons/ep/delete";

defineOptions({
  name: "SystemBizDomain"
});

const {
  tableData,
  loading,
  searchForm,
  pagination,
  onSearch,
  onReset,
  onPageChange,
  onPageSizeChange,
  handleSubmitBizDomain,
  checkGlobalDomainExists,
  handleDeleteBizDomain
} = useBizDomain();

const tableRef = ref();

const canManage = computed(() => hasPerms(BIZ_DOMAIN_PERMS.DOMAIN_MANAGE));

const columns = [
  { label: "域编码", prop: "code", minWidth: 150, slot: "code" },
  { label: "域名称", prop: "name", minWidth: 140 },
  {
    label: "资源类型分类",
    prop: "resourceTypeCodes",
    minWidth: 260,
    slot: "classification"
  },
  { label: "描述", prop: "description", minWidth: 180 },
  { label: "创建时间", prop: "createdAt", width: 170 },
  {
    label: "操作",
    prop: "operation",
    width: 150,
    fixed: "right" as const,
    slot: "operation"
  }
];

let bizDomainFormOpenSeq = 0;

async function openBizDomainForm(mode: "create" | "edit", row?: BizDomainResp) {
  const seq = ++bizDomainFormOpenSeq;
  const globalExists =
    mode === "create" ? await checkGlobalDomainExists() : false;
  if (seq !== bizDomainFormOpenSeq) return;
  let formRef: any = null;
  addDialog({
    title: mode === "edit" ? "编辑业务域" : "新增业务域",
    width: "560px",
    contentRenderer: () =>
      h(BizDomainForm, {
        ref: (el: any) => {
          formRef = el;
        },
        mode,
        initialData: mode === "edit" ? row : null,
        globalExists
      }),
    beforeSure: async (done: Function, { closeLoading }: any) => {
      if (!formRef) {
        done();
        return;
      }
      const valid = await formRef.validate();
      if (!valid) {
        closeLoading();
        return;
      }
      const formData = formRef.getFormData();
      const ok = await handleSubmitBizDomain(
        mode,
        formData,
        mode === "edit" ? row : null
      );
      if (ok) done();
      else closeLoading();
    }
  });
}

function onDeleteBizDomain(row: BizDomainResp) {
  handleDeleteBizDomain([row.id]);
}
</script>

<template>
  <div class="biz-domain-page">
    <el-alert
      title="业务域分类说明"
      description="业务域仅用于将资源类型分组展示，不影响鉴权判定；授权子权限白名单请前往「类型定义」页按资源类型直接配置。"
      type="info"
      :closable="false"
      show-icon
      class="mb-3"
    />

    <div class="table-wrap main-table-wrap">
      <PureTableBar title="业务域" :columns="columns" @refresh="onSearch">
        <template #title>
          <el-form
            :inline="true"
            :model="searchForm"
            class="search-form-inline"
          >
            <el-form-item label="关键字" class="mb-0!">
              <el-input
                v-model="searchForm.keyword"
                placeholder="请输入域编码/名称/描述"
                clearable
                class="w-50!"
                @keyup.enter="onSearch"
              />
            </el-form-item>
            <el-form-item class="mb-0!">
              <el-button
                type="primary"
                :icon="useRenderIcon(Search)"
                :loading="loading"
                @click="onSearch"
              >
                搜索
              </el-button>
              <el-button :icon="useRenderIcon(Refresh)" @click="onReset()">
                重置
              </el-button>
            </el-form-item>
          </el-form>
        </template>
        <template #buttons>
          <el-button
            v-if="canManage"
            type="primary"
            :icon="useRenderIcon(AddFill)"
            @click="openBizDomainForm('create')"
          >
            新增业务域
          </el-button>
        </template>
        <template v-slot="{ size, dynamicColumns }">
          <pure-table
            ref="tableRef"
            row-key="id"
            align-whole="center"
            table-layout="auto"
            :loading="loading"
            :size="size"
            :data="tableData"
            :columns="dynamicColumns"
            :pagination="{
              currentPage: pagination.page,
              pageSize: pagination.size,
              total: pagination.total
            }"
            :header-cell-style="{
              background: 'var(--el-fill-color-light)',
              color: 'var(--el-text-color-primary)'
            }"
            @page-size-change="onPageSizeChange"
            @page-current-change="onPageChange"
          >
            <template #code="{ row }">
              <span class="font-mono text-sm">{{ row.code }}</span>
              <el-tag
                v-if="row.global"
                size="small"
                effect="plain"
                class="ml-2"
              >
                全局
              </el-tag>
            </template>

            <template #classification="{ row }">
              <template v-if="row.global && !row.classificationDeclared">
                <el-tag size="small" type="info" effect="plain">
                  动态补集（未显式声明）
                </el-tag>
              </template>
              <template
                v-else-if="
                  row.global &&
                  row.classificationDeclared &&
                  (!row.resourceTypeCodes || row.resourceTypeCodes.length === 0)
                "
              >
                <el-tag size="small" type="warning" effect="plain">
                  显式空集
                </el-tag>
              </template>
              <template
                v-else-if="
                  row.resourceTypeCodes && row.resourceTypeCodes.length > 0
                "
              >
                <div class="type-tags">
                  <el-tag
                    v-for="code in row.resourceTypeCodes"
                    :key="code"
                    size="small"
                    effect="plain"
                    class="font-mono"
                  >
                    {{ code }}
                  </el-tag>
                </div>
              </template>
              <span v-else class="text-sm text-gray-400">未关联类型</span>
            </template>

            <template #operation="{ row }">
              <el-button
                v-if="canManage"
                class="reset-margin"
                link
                type="primary"
                :size="size"
                :icon="useRenderIcon(EditPen)"
                @click="openBizDomainForm('edit', row)"
              >
                编辑
              </el-button>
              <el-button
                v-if="canManage"
                class="reset-margin"
                link
                type="danger"
                :size="size"
                :disabled="row.global === true"
                :icon="useRenderIcon(Delete)"
                @click="onDeleteBizDomain(row)"
              >
                删除
              </el-button>
              <span v-if="!canManage" class="text-sm text-gray-400">—</span>
            </template>
          </pure-table>
        </template>
      </PureTableBar>
    </div>
  </div>
</template>

<style lang="scss" scoped>
.biz-domain-page {
  display: flex;
  flex-direction: column;
  height: 100%;
  overflow: hidden;
}

.search-form-inline {
  display: flex;
  flex-wrap: wrap;
  gap: 4px;
  align-items: center;

  :deep(.el-form-item) {
    margin-right: 0;
    margin-bottom: 0;
  }

  :deep(.el-form-item__label) {
    padding-right: 4px;
  }
}

.table-wrap {
  display: flex;
  flex-direction: column;
  min-height: 0;
  overflow: hidden;
}

.main-table-wrap {
  flex: 1;
}

.table-wrap :deep(.el-scrollbar) {
  flex: 1;
  min-height: 0;
}

.table-wrap :deep(.el-scrollbar__wrap) {
  height: 100%;
}

.table-wrap :deep(.el-scrollbar__view) {
  display: flex;
  flex-direction: column;
  height: 100%;
}

.table-wrap :deep(.pure-table) {
  display: flex;
  flex: 1;
  flex-direction: column;
  min-height: 0;
}

.table-wrap :deep(.el-table) {
  flex: 1;
  min-height: 0;
}

.table-wrap :deep(.el-table__body-wrapper) {
  max-height: calc(100vh - var(--table-offset));
  overflow-y: auto;
}

.type-tags {
  display: flex;
  flex-wrap: wrap;
  gap: 4px;
  justify-content: center;
}
</style>

<style>
div.biz-domain-page.main-content {
  margin: var(--space-3);
}
</style>
