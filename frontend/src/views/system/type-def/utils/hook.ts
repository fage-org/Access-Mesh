import { reactive, onMounted } from "vue";
import { message } from "@/utils/message";
import { ElMessageBox } from "element-plus";
import { toErrorMessage } from "@/api/_envelope";
import { usePagedList } from "@/utils/list-load";
import {
  getTypeDefList,
  createTypeDef,
  updateTypeDef,
  removeTypeDefs,
  type TypeDefResp
} from "@/api/type-def";
import { createEmptyTypeDefForm, type TypeDefFormData } from "./types";

export function useTypeDef() {
  const searchForm = reactive({
    keyword: "",
    typeKey: null as string | null
  });

  const {
    tableData,
    loading,
    pagination,
    loadTable,
    onSearch,
    onPageChange,
    onPageSizeChange
  } = usePagedList<TypeDefResp>({
    errorText: "加载类型定义失败",
    fetcher: (page, size) =>
      getTypeDefList({
        typeKey: searchForm.typeKey ?? undefined,
        keyword: searchForm.keyword || undefined,
        pageNum: page,
        pageSize: size
      })
  });

  function onReset() {
    searchForm.keyword = "";
    searchForm.typeKey = null;
    onSearch();
  }

  async function handleSubmitForm(
    mode: "create" | "edit",
    form: TypeDefFormData,
    editingId?: number,
    original?: TypeDefResp
  ): Promise<boolean> {
    const isResourceType = form.typeKey === "resource_type";
    const trimmedExtra = form.extra.trim();
    try {
      if (mode === "create") {
        await createTypeDef({
          typeKey: form.typeKey,
          typeCode: form.typeCode || undefined,
          name: form.name,
          description: form.description.trim() || null,
          sortOrder: form.sortOrder,
          extra: trimmedExtra || null,
          ownerRoleTypeCode:
            isResourceType && form.ownerRoleExternalId
              ? "BASIC_ROLE"
              : undefined,
          ownerRoleExternalId:
            isResourceType && form.ownerRoleExternalId
              ? form.ownerRoleExternalId
              : undefined,
          managedMode: isResourceType ? form.managedMode : undefined,
          syncSourceService:
            isResourceType && form.managedMode === "SYNC"
              ? form.syncSourceService.trim()
              : undefined,
          associationMode: isResourceType ? form.associationMode : undefined,
          associationParentTypeCodes:
            isResourceType && form.associationMode !== "NONE"
              ? form.associationParentTypeCodes
              : undefined,
          subPermChildTypeCodes: isResourceType
            ? form.subPermChildTypeCodes
            : undefined
        });
        message("创建成功", { type: "success" });
      } else if (editingId) {
        const isSystem = !!original?.isSystem;
        const extraCleared =
          original?.extra != null && original.extra !== "" && !trimmedExtra;
        const ownerChanged =
          isResourceType &&
          !isSystem &&
          !!form.ownerRoleExternalId &&
          form.ownerRoleExternalId !== (original?.ownerRoleExternalId ?? "");
        await updateTypeDef({
          typeId: editingId,
          name: isSystem ? undefined : form.name,
          description: form.description || null,
          descriptionClear: original?.description != null && !form.description,
          sortOrder: form.sortOrder,
          extra: extraCleared ? null : trimmedExtra || null,
          extraClear: extraCleared || undefined,
          managedMode:
            isResourceType && !isSystem ? form.managedMode : undefined,
          syncSourceService:
            isResourceType && !isSystem && form.managedMode === "SYNC"
              ? form.syncSourceService.trim()
              : undefined,
          associationMode:
            isResourceType && !isSystem ? form.associationMode : undefined,
          associationParentTypeCodes:
            isResourceType && !isSystem
              ? form.associationMode !== "NONE"
                ? form.associationParentTypeCodes
                : []
              : undefined,
          subPermChildTypeCodes: isResourceType
            ? form.subPermChildTypeCodes
            : undefined,
          ownerRoleTypeCode: ownerChanged ? "BASIC_ROLE" : undefined,
          ownerRoleExternalId: ownerChanged
            ? form.ownerRoleExternalId
            : undefined
        });
        message("更新成功", { type: "success" });
      }
      await loadTable();
      return true;
    } catch (e) {
      message(toErrorMessage(e, "操作失败"), { type: "error" });
      return false;
    }
  }

  async function handleDelete(row: TypeDefResp) {
    try {
      await ElMessageBox.confirm(
        `确认删除类型「${row.name}」？删除后该类型的 code/value 映射将失效。`,
        "删除确认",
        {
          confirmButtonText: "确定删除",
          cancelButtonText: "取消",
          type: "warning"
        }
      );
    } catch {
      return;
    }
    try {
      await removeTypeDefs([row.id]);
      message("删除成功", { type: "success" });
      await loadTable();
    } catch (e) {
      message(toErrorMessage(e, "删除失败"), { type: "error" });
    }
  }

  onMounted(() => {
    loadTable();
  });

  return {
    tableData,
    loading,
    searchForm,
    pagination,
    loadTable,
    onSearch,
    onReset,
    onPageChange,
    onPageSizeChange,
    handleSubmitForm,
    handleDelete,
    createEmptyForm: createEmptyTypeDefForm
  };
}
