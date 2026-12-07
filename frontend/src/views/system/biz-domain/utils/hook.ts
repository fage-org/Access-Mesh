import { reactive, onMounted } from "vue";
import { ElMessageBox } from "element-plus";
import { message } from "@/utils/message";
import { toErrorMessage } from "@/api/_envelope";
import { usePagedList } from "@/utils/list-load";
import {
  getBizDomainList,
  createBizDomain,
  updateBizDomain,
  removeBizDomain,
  type BizDomainResp
} from "@/api/biz-domain";
import { createEmptyBizDomainForm, type BizDomainFormData } from "./types";

/**
 * 业务域页 hook（单表 + 域分类维护，T-ACCESS-169 淘汰 domain-config 子表）。
 *
 * - list 服务端 keyword 过滤（code/name/description）+ 分页（ORDER BY code,id），前端只消费。
 * - 分类声明（classificationDeclared）与关联资源类型（resourceTypeCodes）直接随 create/update 提交。
 */
export function useBizDomain() {
  const searchForm = reactive({ keyword: "" });

  const {
    tableData,
    loading,
    pagination,
    loadTable,
    onSearch,
    onPageChange,
    onPageSizeChange
  } = usePagedList<BizDomainResp>({
    errorText: "加载业务域失败",
    fetcher: (page, size) =>
      getBizDomainList({
        keyword: searchForm.keyword || undefined,
        pageNum: page,
        pageSize: size
      })
  });

  function onReset() {
    searchForm.keyword = "";
    onSearch();
  }

  /** 检查租户下是否已存在全局域（create 弹窗打开时调用；查询失败按不存在处理，后端 20057 兜底）。 */
  async function checkGlobalDomainExists(): Promise<boolean> {
    try {
      const res = await getBizDomainList({});
      return res.items.some(item => item.global === true);
    } catch {
      return false;
    }
  }

  /** 提交业务域表单（create/edit 区分，同时维护分类声明与关联资源类型）。 */
  async function handleSubmitBizDomain(
    mode: "create" | "edit",
    form: BizDomainFormData,
    original?: BizDomainResp | null
  ): Promise<boolean> {
    const isGlobal = mode === "edit" ? original?.global === true : form.global;
    const classificationDeclared = isGlobal
      ? form.classificationDeclared
      : form.resourceTypeCodes.length > 0;
    const resourceTypeCodes = classificationDeclared
      ? [...form.resourceTypeCodes]
      : [];

    try {
      if (mode === "create") {
        await createBizDomain({
          code: form.code,
          name: form.name,
          description: form.description || null,
          global: form.global,
          classificationDeclared,
          resourceTypeCodes
        });
        message("创建成功", { type: "success" });
      } else {
        const domainCode = original?.code;
        if (!domainCode) {
          message("缺少业务域编码", { type: "error" });
          return false;
        }
        await updateBizDomain({
          domainCode,
          name: form.name,
          description: form.description,
          classificationDeclared,
          resourceTypeCodes
        });
        message("保存成功", { type: "success" });
      }
      await loadTable();
      return true;
    } catch (e) {
      message(toErrorMessage(e, mode === "create" ? "创建失败" : "保存失败"), {
        type: "error"
      });
      return false;
    }
  }

  /** 删除业务域（批量软删）。全局域不可删，域下仍有关联分类资源类型时后端 20051 拒绝。 */
  async function handleDeleteBizDomain(ids: number[]): Promise<boolean> {
    try {
      await ElMessageBox.confirm(
        `确认删除选中的 ${ids.length} 个业务域？域下仍关联了分类资源类型时将被拒绝（请先取消其归类）。`,
        "删除确认",
        {
          confirmButtonText: "确定删除",
          cancelButtonText: "取消",
          type: "warning"
        }
      );
    } catch {
      return false;
    }
    try {
      await removeBizDomain(ids);
      message("删除成功", { type: "success" });
      await loadTable();
      return true;
    } catch (e) {
      message(toErrorMessage(e, "删除失败"), { type: "error" });
      return false;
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
    handleSubmitBizDomain,
    checkGlobalDomainExists,
    handleDeleteBizDomain,
    createEmptyBizDomainForm
  };
}
