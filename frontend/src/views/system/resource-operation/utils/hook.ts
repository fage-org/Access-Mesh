import { resourceDeclaration } from "@/utils/resource-association";
import { deleteResultNotice } from "@/utils/delete-result";
import { loadAllTypeDefs } from "@/api/type-def-options";
import { ref, reactive, computed, onMounted } from "vue";
import { message } from "@/utils/message";
import { ElMessageBox } from "element-plus";
import { hasPerms } from "@/utils/auth";
import { toErrorMessage } from "@/api/_envelope";
import { useListLoad } from "@/utils/list-load";
import {
  getResourceTree,
  createResource,
  updateResource,
  moveResource,
  removeResources,
  getOperationList,
  createOperation,
  updateOperation,
  removeOperations,
  listImplications,
  addImplication,
  removeImplication,
  OPERATION_IMPLICATION_ERROR_MESSAGES,
  type ResourceKey,
  type OperationKey,
  type ResourceTreeNode,
  type ResourceResp,
  type OperationPermissionResp,
  type OperationImplicationResp
} from "@/api/resource-operation";
import { TYPE_KEY, type TypeDefResp } from "@/api/type-def";
import { RESOURCE_OPERATION_PERMS } from "./perms";
import type {
  ResourceFormData,
  OperationFormData,
  ResourceMoveFormData,
  ImplicationFormData
} from "./types";

/**
 * 资源与操作定义页 hook。
 *
 * 布局：左侧资源树（按资源类型过滤）+ 右侧选中资源信息条 + 该资源类型的操作权限表。
 *
 * 联动语义：
 * - `selectedResourceTypeCode` 是全局筛选维度，切换时同时刷新资源树与操作权限表，并清空选中节点。
 * - 选中树节点只更新 `selectedNode`（右侧信息条），不重载操作权限表（操作权限按 resourceType 维度，不跟单实例）。
 *
 * 权限隔离（设计 §7）：
 * - `canViewResource`（RESOURCE:VIEW）门控资源树加载与可见性。
 * - `canViewOperation`（OPERATION:VIEW）门控操作权限表加载与可见性。
 * - `loadTree`/`loadOperations` 内置权限短路，无权限直接清空返回，避免越权加载。
 *
 * 范式对齐 role/utils/hook.ts（左树右详情）+ type-def/utils/hook.ts（表格 CRUD）。
 */
export function useResourceOperation() {
  // ========== 权限门控 ==========
  const canViewResource = computed(() =>
    hasPerms(RESOURCE_OPERATION_PERMS.RESOURCE_VIEW)
  );
  const canViewOperation = computed(() =>
    hasPerms(RESOURCE_OPERATION_PERMS.OPERATION_VIEW)
  );

  // ========== 资源类型下拉（数据源 type_definition typeKey=resource_type） ==========
  const resourceTypes = ref<TypeDefResp[]>([]);
  const selectedResourceTypeCode = ref<string | null>(null);

  async function loadResourceTypes() {
    try {
      const res = await loadAllTypeDefs({ typeKey: TYPE_KEY.RESOURCE_TYPE });
      resourceTypes.value = res
        .filter(t => t.typeKey === TYPE_KEY.RESOURCE_TYPE)
        .sort((a, b) => a.sortOrder - b.sortOrder || a.id - b.id);
    } catch (e) {
      message(toErrorMessage(e, "加载资源类型失败"), { type: "error" });
    }
  }

  // ========== 资源树 ==========
  // T-FE-051：树/操作表两路加载收敛 useListLoad（latest-wins 代际——切资源类型时
  // 旧类型的慢响应不再覆盖新类型的数据；权限门禁留在包装层）
  // T-FE-059：数据归属选中资源类型——切类型取数发起即清空旧类型数据（失败不回填），
  // 旧类型树/操作行不得在新类型下可写（F011 同模式）
  const {
    list: treeData,
    loading: resourceLoading,
    load: loadTreeCore,
    clear: clearTree
  } = useListLoad<ResourceTreeNode>({
    errorText: "加载资源树失败",
    contextKey: () => selectedResourceTypeCode.value,
    fetcher: async () => {
      const res = await getResourceTree({
        resourceTypeCode: selectedResourceTypeCode.value!
      });
      return res.items
        .map(i => i.root)
        .filter((n): n is ResourceTreeNode => n != null);
    },
    // 刷新后重新定位选中节点（名称/状态/路径可能已变；节点被删/移出本类型则置 null）
    // ——仅最新请求触发，迟到响应不重定位
    onLoaded: () => {
      if (selectedNode.value) {
        selectedNode.value = findNodeById(
          treeData.value,
          selectedNode.value.id
        );
      }
    }
  });
  const resourceSearch = ref("");
  const selectedNode = ref<ResourceTreeNode | null>(null);

  /** 在森林中递归查找指定 id 的节点（loadTree 后重定位 selectedNode 用） */
  function findNodeById(
    nodes: ResourceTreeNode[],
    id: number
  ): ResourceTreeNode | null {
    for (const node of nodes) {
      if (node.id === id) return node;
      if (node.children) {
        const found = findNodeById(node.children, id);
        if (found) return found;
      }
    }
    return null;
  }

  async function loadTree() {
    if (!canViewResource.value || !selectedResourceTypeCode.value) {
      // 权限失效/类型置空：清空并作废在途请求（T-FE-059，迟到响应不回写）；
      // 信息条同步置空防孤儿节点（其编辑/移动/删除入口随树数据失效）
      clearTree();
      selectedNode.value = null;
      return;
    }
    return loadTreeCore();
  }

  /** 切换资源类型：回写 typeCode，清空选中节点，按权限刷新树与操作表 */
  async function onResourceTypeChange(typeCode: string) {
    selectedResourceTypeCode.value = typeCode;
    selectedNode.value = null;
    await Promise.all([loadTree(), loadOperations(), loadImplications()]);
  }

  function selectNode(node: ResourceTreeNode | null) {
    selectedNode.value = node;
  }

  // ========== 操作权限表 ==========
  const {
    list: operations,
    loading: operationLoading,
    load: loadOperationsCore,
    clear: clearOperations
  } = useListLoad<OperationPermissionResp>({
    errorText: "加载操作权限失败",
    // T-FE-059：与资源树同上下文（选中资源类型）
    contextKey: () => selectedResourceTypeCode.value,
    fetcher: async () => {
      const res = await getOperationList({
        resourceTypeCode: selectedResourceTypeCode.value!
      });
      // 一行一操作无位值（T-ACCESS-172）：按 id 升序稳定列序
      return res.items.slice().sort((a, b) => a.id - b.id);
    }
  });
  const operationSearch = reactive({ keyword: "" });

  async function loadOperations() {
    if (!canViewOperation.value || !selectedResourceTypeCode.value) {
      // 权限失效/类型置空：清空并作废在途请求（T-FE-059）
      clearOperations();
      return;
    }
    return loadOperationsCore();
  }

  const filteredOperations = computed(() => {
    if (!operationSearch.keyword) return operations.value;
    const kw = operationSearch.keyword.toLowerCase();
    return operations.value.filter(
      op =>
        op.code.toLowerCase().includes(kw) || op.name.toLowerCase().includes(kw)
    );
  });

  function resetOperationFilters() {
    operationSearch.keyword = "";
  }

  // ========== 资源 CRUD ==========

  /** 树节点 → 业务键（codeType 缺省 default 与后端归一一致） */
  function keyOfNode(node: ResourceTreeNode): ResourceKey {
    return {
      resourceTypeCode: node.resourceTypeCode,
      code: node.code,
      codeType: node.codeType || "default"
    };
  }

  async function submitResource(
    form: ResourceFormData,
    mode: "create" | "edit",
    editing?: ResourceResp
  ): Promise<boolean> {
    try {
      if (mode === "create") {
        await createResource({
          parentId: form.parentId,
          resourceTypeCode: form.resourceTypeCode,
          code: form.code,
          codeType: form.codeType || undefined,
          name: form.name,
          status: form.status,
          extra: form.extra.trim() || null
        });
        message("资源创建成功", { type: "success" });
      } else if (editing) {
        // 保存时核对仍属于预期上下文（T-FE-059）：行所属类型与当前选中不一致即拒绝
        if (editing.resourceTypeCode !== selectedResourceTypeCode.value) {
          message("该资源不属于当前选中资源类型，请刷新后重试", {
            type: "warning"
          });
          return false;
        }
        await updateResource({
          resourceTypeCode: editing.resourceTypeCode,
          code: editing.code,
          codeType: editing.codeType,
          name: form.name,
          status: form.status,
          // 原有 extra 被清空 → extraClear 显式清空（JSON null 无法区分「未传」与「清空」）
          extra: form.extra || null,
          extraClear: editing.extra != null && !form.extra
        });
        message("资源更新成功", { type: "success" });
      }
      await loadTree();
      return true;
    } catch (e) {
      message(toErrorMessage(e, "操作失败"), { type: "error" });
      return false;
    }
  }

  async function deleteResource(node: ResourceTreeNode): Promise<boolean> {
    try {
      await ElMessageBox.confirm(
        `确认删除资源「${node.name}」吗？其所有子资源将一并删除，关联的权限配置将失效。${resourceDeclaration(resourceTypes.value.find(t => t.typeCode === node.resourceTypeCode)).mode === "SHARED" ? "这是通用目录实例，删除会影响全部引用方；整类引用及其他实例保持。" : ""}`,
        "删除资源",
        {
          type: "warning",
          confirmButtonText: "删除",
          cancelButtonText: "取消"
        }
      );
    } catch {
      return false;
    }
    try {
      // 保存时核对仍属于预期上下文（T-FE-059）：确认框期间页面上下文可能已变
      if (node.resourceTypeCode !== selectedResourceTypeCode.value) {
        message("该资源不属于当前选中资源类型，请刷新后重试", {
          type: "warning"
        });
        return false;
      }
      const result = await removeResources([keyOfNode(node)]);
      const notice = deleteResultNotice(result);
      message(notice.text, { type: notice.type });
      if (selectedNode.value?.id === node.id && result.denied.length === 0)
        selectedNode.value = null;
      await loadTree();
      return result.deleted.length > 0;
    } catch (e) {
      message(toErrorMessage(e, "删除失败"), { type: "error" });
      return false;
    }
  }

  async function submitMove(form: ResourceMoveFormData): Promise<boolean> {
    try {
      // 保存时核对仍属于预期上下文（T-FE-059）：移动弹窗捕获的资源键与当前选中
      // 类型不一致即拒绝（双轨评审处置：与同页编辑/删除守卫对称）
      if (form.resource.resourceTypeCode !== selectedResourceTypeCode.value) {
        message("该资源不属于当前选中资源类型，请刷新后重试", {
          type: "warning"
        });
        return false;
      }
      await moveResource({
        resource: form.resource,
        parent: form.parent
      });
      message("资源已移动", { type: "success" });
      await loadTree();
      return true;
    } catch (e) {
      message(toErrorMessage(e, "移动失败"), { type: "error" });
      return false;
    }
  }

  // ========== 操作权限 CRUD ==========
  async function submitOperation(
    form: OperationFormData,
    mode: "create" | "edit",
    editing?: OperationPermissionResp
  ): Promise<boolean> {
    if (form.resourceTypeCode !== selectedResourceTypeCode.value) {
      message("该操作权限不属于当前选中资源类型，请刷新后重试", {
        type: "warning"
      });
      return false;
    }
    try {
      if (mode === "create") {
        await createOperation({
          resourceTypeCode: form.resourceTypeCode,
          code: form.code,
          name: form.name
        });
        message("操作权限创建成功", { type: "success" });
      } else if (editing) {
        // 保存时核对仍属于预期上下文（T-FE-059）：行所属类型与当前选中不一致即拒绝
        if (editing.resourceTypeCode !== selectedResourceTypeCode.value) {
          message("该操作权限不属于当前选中资源类型，请刷新后重试", {
            type: "warning"
          });
          return false;
        }
        // 仅名称可更新（T-ACCESS-172 去位掩码；覆盖关系走蕴含边接口）
        await updateOperation({
          resourceTypeCode: editing.resourceTypeCode,
          code: editing.code,
          name: form.name
        });
        message("操作权限更新成功", { type: "success" });
      }
      await loadOperations();
      return true;
    } catch (e) {
      message(toErrorMessage(e, "操作失败"), { type: "error" });
      return false;
    }
  }

  async function deleteOperation(
    row: OperationPermissionResp
  ): Promise<boolean> {
    try {
      await ElMessageBox.confirm(
        `确认删除操作「${row.name}（${row.code}）」吗？关联的授权关系将失效。`,
        "删除操作权限",
        {
          type: "warning",
          confirmButtonText: "删除",
          cancelButtonText: "取消"
        }
      );
    } catch {
      return false;
    }
    try {
      // 保存时核对仍属于预期上下文（T-FE-059）：确认框期间页面上下文可能已变
      if (row.resourceTypeCode !== selectedResourceTypeCode.value) {
        message("该操作权限不属于当前选中资源类型，请刷新后重试", {
          type: "warning"
        });
        return false;
      }
      const key: OperationKey = {
        resourceTypeCode: row.resourceTypeCode,
        code: row.code
      };
      await removeOperations([key]);
      message("操作权限已删除", { type: "success" });
      await loadOperations();
      return true;
    } catch (e) {
      message(toErrorMessage(e, "删除失败"), { type: "error" });
      return false;
    }
  }

  // ========== 操作蕴含边（operation_implication，T-ACCESS-174 前端接线） ==========
  const {
    list: implications,
    loading: implicationLoading,
    load: loadImplicationsCore,
    clear: clearImplications
  } = useListLoad<OperationImplicationResp>({
    errorText: "加载操作覆盖关系失败",
    contextKey: () => selectedResourceTypeCode.value,
    fetcher: async () => {
      const res = await listImplications({
        resourceTypeCode: selectedResourceTypeCode.value!
      });
      return res.items;
    }
  });

  async function loadImplications() {
    if (!canViewOperation.value || !selectedResourceTypeCode.value) {
      clearImplications();
      return;
    }
    return loadImplicationsCore();
  }

  /** 蕴含边文案（列表行展示用） */
  function implicationLabel(row: OperationImplicationResp): string {
    return `持有 ${row.parentOperationCode} 自动覆盖 ${row.impliedOperationCode}`;
  }

  function implicationErrorMessage(e: unknown): string {
    const appCode = (e as { appCode?: number | null })?.appCode;
    if (appCode != null && OPERATION_IMPLICATION_ERROR_MESSAGES[appCode]) {
      return OPERATION_IMPLICATION_ERROR_MESSAGES[appCode];
    }
    return toErrorMessage(e, "覆盖关系操作失败");
  }

  /** 新增蕴含边（同类型两端；成环 20083 / 重复 20084 映射文案） */
  async function submitImplication(
    form: ImplicationFormData
  ): Promise<boolean> {
    if (form.resourceTypeCode !== selectedResourceTypeCode.value) {
      message("该覆盖关系不属于当前选中资源类型，请刷新后重试", {
        type: "warning"
      });
      return false;
    }
    if (!form.parentOperationCode || !form.impliedOperationCode) {
      message("请选择覆盖方与被覆盖操作", { type: "warning" });
      return false;
    }
    if (form.parentOperationCode === form.impliedOperationCode) {
      message("操作不能覆盖自身", { type: "warning" });
      return false;
    }
    try {
      await addImplication({
        resourceTypeCode: form.resourceTypeCode,
        parentOperationCode: form.parentOperationCode,
        impliedOperationCode: form.impliedOperationCode
      });
      message("覆盖关系已添加", { type: "success" });
      await loadImplications();
      return true;
    } catch (e) {
      message(implicationErrorMessage(e), { type: "error" });
      return false;
    }
  }

  /** 移除蕴含边（边不存在静默幂等；刷新列表） */
  async function deleteImplication(
    row: OperationImplicationResp
  ): Promise<boolean> {
    try {
      await ElMessageBox.confirm(
        `确认移除覆盖关系「${row.parentOperationCode} → ${row.impliedOperationCode}」吗？` +
          "依赖该覆盖的授权展示与自动推导将按剩余边重算。",
        "移除覆盖关系",
        { type: "warning", confirmButtonText: "移除", cancelButtonText: "取消" }
      );
    } catch {
      return false;
    }
    try {
      if (row.resourceTypeCode !== selectedResourceTypeCode.value) {
        message("该覆盖关系不属于当前选中资源类型，请刷新后重试", {
          type: "warning"
        });
        return false;
      }
      await removeImplication({
        resourceTypeCode: row.resourceTypeCode,
        parentOperationCode: row.parentOperationCode,
        impliedOperationCode: row.impliedOperationCode
      });
      message("覆盖关系已移除", { type: "success" });
      await loadImplications();
      return true;
    } catch (e) {
      message(implicationErrorMessage(e), { type: "error" });
      return false;
    }
  }

  // ========== 刷新入口 ==========
  /** 刷新全部（左侧目录 + 右侧操作表 + 蕴含边，按权限） */
  async function refreshAll() {
    await Promise.all([loadTree(), loadOperations(), loadImplications()]);
  }

  onMounted(async () => {
    await loadResourceTypes();
    if (resourceTypes.value.length > 0) {
      selectedResourceTypeCode.value = resourceTypes.value[0].typeCode;
      await Promise.all([loadTree(), loadOperations(), loadImplications()]);
    }
  });

  return {
    // 权限
    canViewResource,
    canViewOperation,
    // 资源类型
    resourceTypes,
    selectedResourceTypeCode,
    onResourceTypeChange,
    // 资源树
    treeData,
    resourceLoading,
    resourceSearch,
    selectedNode,
    selectNode,
    loadTree,
    // 资源 CRUD
    submitResource,
    deleteResource,
    submitMove,
    // 操作权限
    operations,
    operationLoading,
    operationSearch,
    filteredOperations,
    resetOperationFilters,
    loadOperations,
    submitOperation,
    deleteOperation,
    // 操作蕴含边（覆盖关系）
    implications,
    implicationLoading,
    implicationLabel,
    loadImplications,
    submitImplication,
    deleteImplication,
    // 刷新
    refreshAll
  };
}
