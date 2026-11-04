<script setup lang="ts">
import { DEFAULT_PAGE_SIZE, ORG_TYPE } from "@/constants/access";

import { ref, reactive, computed, watch, h } from "vue";
import { useRouter } from "vue-router";
import {
  getOrgPage,
  getOrgUsers,
  getMemberCandidates,
  createOrg,
  updateOrg,
  deleteOrg,
  assignUserOrgs,
  removeUserOrg,
  type OrgPageItem,
  type OrgUserItem
} from "@/api/user-manage";
import { toErrorMessage } from "@/api/_envelope";
import { message } from "@/utils/message";
import { useRenderIcon } from "@/components/ReIcon/src/hooks";
import { ElMessageBox } from "element-plus";
import { addDialog } from "@/components/ReDialog";
import { hasPerms } from "@/utils/auth";
import { ORG_USER_PERMS } from "../utils/perms";
import { buildPositionPageQuery } from "../utils/positionList";
import { useRemotePagedOptions, mergeSelected } from "../utils/remoteOptions";
import { PERMISSION_GRANT_PERMS } from "@/views/perm/grant/utils/perms";
import { resolveGrantEntryLabel } from "@/views/perm/grant/utils/grant-entry";
import OrgForm from "./OrgForm.vue";
import AddFill from "~icons/ri/add-circle-line";
import User from "~icons/ep/user";
import ArrowDown from "~icons/ep/arrow-down";
import ArrowUp from "~icons/ep/arrow-up";
import Delete from "~icons/ep/delete";
import Search from "~icons/ep/search";
import Refresh from "~icons/ep/refresh";
import EditPen from "~icons/ep/edit-pen";
import Plus from "~icons/ep/plus";
import Location from "~icons/ep/location";
import Key from "~icons/ep/key";

defineOptions({
  name: "PositionTab"
});

const props = defineProps<{
  orgId: number | null;
  orgTree?: any[];
}>();

// ========== 权限门控 ==========
// 与 docs/design/org-user-permission-contract.md §4 矩阵 D 区对齐。
const canAddPosition = computed(() => hasPerms(ORG_USER_PERMS.POSITION_ADD));
const canEditPosition = computed(() => hasPerms(ORG_USER_PERMS.POSITION_EDIT));
const canDeletePosition = computed(() =>
  hasPerms(ORG_USER_PERMS.POSITION_DELETE)
);
/** 挂载/移除岗位用户（无该权限时整体只读） */
const canAssignPositionUser = computed(() =>
  hasPerms(ORG_USER_PERMS.POSITION_ASSIGN)
);

// ========== 权限授予入口（4.1 v3 组织入口，T-FE-037；岗位 = POSITION 主体） ==========

const router = useRouter();

/** 权限授予入口可用：ROLE:VIEW（授予页矩阵查看门禁，permission-grant.md §10 轨道 2） */
const canGrantPerm = computed(() => hasPerms(PERMISSION_GRANT_PERMS.ROLE_VIEW));

/** 入口文案按 ROLE:MANAGE 二分（T-FE-055）：仅 VIEW 用户进授予页为只读矩阵，文案不承诺授予 */
const grantEntryLabel = computed(() =>
  resolveGrantEntryLabel(hasPerms(PERMISSION_GRANT_PERMS.ROLE_MANAGE))
);

/** 跳转授权页组织入口并预选该岗位（GrantContext = POSITION + String(sys_org.id)） */
function goPermissionGrant(position: PositionItem) {
  router.push({
    path: "/perm/grant",
    query: {
      subjectType: "ORG",
      roleExternalId: String(position.id)
    }
  });
}

// ========== 类型 ==========

type PositionItem = OrgPageItem;

// ========== 状态 ==========

const loading = ref(false);
const positionList = ref<PositionItem[]>([]);
const expandedIds = ref<Set<number>>(new Set());
const positionUsers = ref<Record<number, OrgUserItem[]>>({});
const positionUserCounts = ref<Record<number, number>>({});
/** 岗位成员展开区加载失败标记（Q-036②：失败态与空态区分，失败可重试） */
const positionUserFailed = ref<Set<number>>(new Set());

// 搜索（T-FE-058：服务端 orgName 模糊，替代本地过滤——本地过滤只能作用于已取回的第一页）
const searchKeyword = ref("");
/** 状态筛选（服务端参数，对齐 MemberTab 状态筛选先例）：undefined=全部状态——管理面保留停用岗位（T-FE-057） */
const statusFilter = ref<number>();

// 分页（T-FE-058）：不再固定第一页 100 条——第 101 个岗位须可翻页到
const positionPage = ref(1);
const positionPageSize = ref(DEFAULT_PAGE_SIZE);
const positionTotal = ref(0);

// 用户选择弹窗
const userSelectorVisible = ref(false);
const currentPositionId = ref<number | null>(null);
const selectedUserIds = ref<number[]>([]);
/** 已选用户选项缓存（key=userId）：换词/翻页后已选 tag 仍有 label，提交对象取自缓存 */
const selectedUserOptions = reactive(new Map<number, UserOption>());

// ========== 计算属性 ==========

/** 空态文案区分：带搜索/筛选条件=无匹配 vs 无数据（服务端过滤语义，T-FE-057→T-FE-058） */
const emptyDescription = computed(() =>
  searchKeyword.value || statusFilter.value !== undefined
    ? "无匹配岗位（调整关键词或状态筛选）"
    : "暂无岗位数据"
);

/** 递归查找父组织名称 */
function findParentOrgName(
  nodes: any[],
  parentId: number | null
): string | null {
  if (!parentId) return null;
  for (const node of nodes) {
    if (node.id === parentId) return node.orgName;
    if (node.children?.length) {
      const found = findParentOrgName(node.children, parentId);
      if (found) return found;
    }
  }
  return null;
}

/** 获取组织路径（从当前节点向上追溯） */
function getOrgPath(position: PositionItem): string {
  if (!props.orgTree) return position.parentOrgName || "-";
  const parts: string[] = [];
  // 从当前节点向上追溯父组织链
  let currentId = position.parentOrgId;
  while (currentId) {
    const parentName = findParentOrgName(props.orgTree, currentId);
    if (parentName) {
      parts.unshift(parentName);
      // 继续向上找
      const parentNode = findNodeById(props.orgTree, currentId);
      currentId = parentNode?.parentOrgId ?? null;
    } else {
      break;
    }
  }
  return parts.length > 0 ? parts.join(" > ") : position.parentOrgName || "-";
}

/** 递归查找节点 */
function findNodeById(nodes: any[], id: number): any | null {
  for (const node of nodes) {
    if (node.id === id) return node;
    if (node.children?.length) {
      const found = findNodeById(node.children, id);
      if (found) return found;
    }
  }
  return null;
}

// ========== 加载数据 ==========

/** 岗位列表请求代际（T-FE-057 双轨评审 P3-1，用户拍板顺手加）：筛选/组织切换/翻页并发时旧响应不回写 */
let positionReqSeq = 0;

/** 保留数据（最后一次成功加载）的分页身份（T-FE-081 类推）：翻页/改页大小失败的恢复
 *  锚点=成功身份而非调用时快照——交错翻页（A 在途、B 再翻后失败）时快照是 A 的乐观页，
 *  会恢复出「页码=乐观页、数据=更早成功页」的失配；切组织预清空时作废。 */
let positionLastGood: { page: number; size: number } | null = null;

/** 加载岗位列表；返回是否成功（翻页调用方据此回滚页码，codex 外评 P2） */
async function loadPositions(): Promise<boolean> {
  const seq = ++positionReqSeq;
  // 分页身份随请求捕获（T-FE-081 类推）：响应返回前页码可能已被下一次翻页乐观改写
  const reqPage = positionPage.value;
  const reqSize = positionPageSize.value;
  loading.value = true;
  try {
    const res = await getOrgPage(
      buildPositionPageQuery({
        orgId: props.orgId,
        status: statusFilter.value,
        orgName: searchKeyword.value,
        pageNum: reqPage,
        pageSize: reqSize
      })
    );
    if (seq !== positionReqSeq) return false;
    positionList.value = res.items as PositionItem[];
    positionTotal.value = res.total;
    positionLastGood = { page: reqPage, size: reqSize };
    // 并行加载每个岗位的用户数（避免 N+1 串行阻塞渲染）
    await Promise.all(
      positionList.value.map(pos => loadPositionUserCount(pos.id))
    );
    return true;
  } catch (e) {
    if (seq !== positionReqSeq) return false;
    message(toErrorMessage(e, "加载岗位失败"), { type: "error" });
    return false;
  } finally {
    if (seq === positionReqSeq) {
      loading.value = false;
    }
  }
}

/** 加载岗位下的用户数量 */
async function loadPositionUserCount(positionId: number) {
  try {
    const users = await getOrgUsers(positionId);
    positionUsers.value[positionId] = users;
    positionUserCounts.value[positionId] = users.length;
    positionUserFailed.value.delete(positionId);
  } catch {
    positionUserCounts.value[positionId] = 0;
  }
}

/** 加载岗位下的用户列表（展开时调用；force 用于失败重试，Q-036②） */
async function loadPositionUsers(positionId: number, force = false) {
  if (!force && positionUsers.value[positionId]) return;
  try {
    const users = await getOrgUsers(positionId);
    positionUsers.value[positionId] = users;
    positionUserCounts.value[positionId] = users.length;
    positionUserFailed.value.delete(positionId);
  } catch (e) {
    positionUserFailed.value.add(positionId);
    message(toErrorMessage(e, "加载用户失败"), { type: "error" });
  }
}

// ========== 交互操作 ==========

function toggleExpand(positionId: number) {
  if (expandedIds.value.has(positionId)) {
    expandedIds.value.delete(positionId);
  } else {
    expandedIds.value.add(positionId);
    loadPositionUsers(positionId);
  }
}

function isExpanded(positionId: number): boolean {
  return expandedIds.value.has(positionId);
}

// ========== 岗位 CRUD ==========

/** 打开新增岗位弹窗 */
function openCreatePositionDialog() {
  let formRef: any = null;
  // Q-035：上级组织经 parentOrgId prop 传入（index.vue openOrgForm 同通道先例）——
  // create 模式 initFormData 只认 prop，旧 initialData.parentOrgId 通道失效（恒默认根组织）
  const parentOrgName = props.orgId
    ? findNodeById(props.orgTree ?? [], props.orgId)?.orgName
    : undefined;
  addDialog({
    title: "新增岗位",
    width: "480px",
    contentRenderer: () =>
      h(OrgForm, {
        ref: (el: any) => {
          formRef = el;
        },
        mode: "create",
        parentOrgId: props.orgId,
        parentOrgName,
        initialData: {
          orgType: ORG_TYPE.POSITION,
          status: 1
        }
      }),
    beforeSure: async (done, { closeLoading }) => {
      if (!formRef) {
        closeLoading();
        return;
      }
      const valid = await formRef.validate();
      if (!valid) {
        closeLoading();
        return;
      }
      const formData = formRef.getFormData();
      try {
        await createOrg({
          orgName: formData.orgName,
          code: formData.code,
          orgType: ORG_TYPE.POSITION,
          parentOrgId: formData.parentOrgId,
          status: formData.status,
          sort: formData.sort
        });
        message("创建成功", { type: "success" });
        done();
        await loadPositions();
      } catch (e) {
        closeLoading();
        message(toErrorMessage(e, "创建失败"), { type: "error" });
      }
    }
  });
}

/** 打开编辑岗位弹窗（模板已加 @click.stop，无需在此再次 stopPropagation） */
function openEditPositionDialog(position: PositionItem) {
  let formRef: any = null;
  // 打开时绑定目标上下文（T-FE-059）：提交时与当前选中组织核对，不一致拒绝
  const openedAtOrgId = props.orgId;
  addDialog({
    title: "编辑岗位",
    width: "480px",
    contentRenderer: () =>
      h(OrgForm, {
        ref: (el: any) => {
          formRef = el;
        },
        mode: "edit",
        initialData: {
          orgName: position.orgName,
          code: position.code,
          orgType: position.orgType,
          parentOrgId: position.parentOrgId,
          status: position.status,
          sort: position.sort
        }
      }),
    beforeSure: async (done, { closeLoading }) => {
      if (!formRef) {
        closeLoading();
        return;
      }
      const valid = await formRef.validate();
      if (!valid) {
        closeLoading();
        return;
      }
      if (!Object.is(openedAtOrgId, props.orgId)) {
        message("该岗位不属于当前选中组织，请刷新后重试", {
          type: "warning"
        });
        closeLoading();
        return;
      }
      const formData = formRef.getFormData();
      try {
        await updateOrg({
          id: position.id,
          orgName: formData.orgName,
          code: formData.code,
          parentOrgId: formData.parentOrgId,
          status: formData.status,
          sort: formData.sort
        });
        message("更新成功", { type: "success" });
        done();
        await loadPositions();
      } catch (e) {
        closeLoading();
        message(toErrorMessage(e, "更新失败"), { type: "error" });
      }
    }
  });
}

/** 删除岗位（模板已加 @click.stop） */
async function handleDeletePosition(position: PositionItem) {
  // 入口捕获当前选中组织（T-FE-059）：确认框期间上下文可能已变，提交前核对
  const openedAtOrgId = props.orgId;
  try {
    await ElMessageBox.confirm(
      `确认删除岗位 "${position.orgName}"？`,
      "删除确认",
      {
        confirmButtonText: "确认删除",
        cancelButtonText: "取消",
        type: "warning"
      }
    );
    if (!Object.is(openedAtOrgId, props.orgId)) {
      message("该岗位不属于当前选中组织，请刷新后重试", {
        type: "warning"
      });
      return;
    }
    await deleteOrg(position.id);
    message("删除成功", { type: "success" });
    await loadPositions();
  } catch (e: any) {
    if (e !== "cancel") {
      message(toErrorMessage(e, "删除失败"), { type: "error" });
    }
  }
}

// ========== 用户挂载/卸载 ==========

/** 成员候选选择器选项形态 */
type UserOption = { id: number; name: string; username: string };

/**
 * 成员候选远程分页装载（T-FE-058）：/user/member-candidates 既有 keyword+分页
 * （后端先默认树可见性过滤再分页，§7.2 T-ORG-003）——替代固定第一页 100 条本地过滤。
 */
const {
  items: userItems,
  total: userTotal,
  hasNext: userHasNext,
  loading: userRemoteLoading,
  pageNum: userPageNum,
  search: searchUsers,
  prevPage: prevUserPage,
  nextPage: nextUserPage,
  reset: resetUserSelector
} = useRemotePagedOptions<UserOption>(
  async q => {
    // T-FE-015：候选用户查询切专用接口（语义=默认树身份目录候选；门禁与 user-org/assign
    // 同权——岗位 ORG:ASSIGN_POSITION_USER（按目标类型解析，T-ORG-003），区别于成员列表
    // /user/page）；alreadyAssigned 后端恒 false，已在当前岗位的过滤本地完成
    const res = await getMemberCandidates({
      targetOrgId: currentPositionId.value!,
      keyword: q.keyword || undefined,
      pageNum: q.pageNum,
      pageSize: q.pageSize
    });
    const currentPositionUsers =
      positionUsers.value[currentPositionId.value!] || [];
    const currentUserIds = new Set(currentPositionUsers.map(u => u.userId));
    return {
      items: res.items
        .filter(u => !currentUserIds.has(u.id))
        .map(u => ({ id: u.id, name: u.name, username: u.username })),
      total: res.total,
      hasNext: res.hasNext
    };
  },
  {
    pageSize: DEFAULT_PAGE_SIZE,
    onError: e => message(toErrorMessage(e, "加载用户失败"), { type: "error" })
  }
);

/** 下拉渲染源 = 当前页 ∪ 已选（已选不在当前页的补尾，tag 不退化为裸 id） */
const userDisplayOptions = computed(() =>
  mergeSelected(userItems.value, selectedUserOptions, u => u.id)
);

/** 选择变化同步已选缓存：新选中入缓存、取消选中出缓存 */
watch(selectedUserIds, ids => {
  for (const id of ids) {
    if (!selectedUserOptions.has(id)) {
      const found = userDisplayOptions.value.find(u => u.id === id);
      if (found) selectedUserOptions.set(id, found);
    }
  }
  for (const id of [...selectedUserOptions.keys()]) {
    if (!ids.includes(id)) selectedUserOptions.delete(id);
  }
});

function openAddUserDialog(positionId: number) {
  currentPositionId.value = positionId;
  selectedUserIds.value = [];
  selectedUserOptions.clear();
  resetUserSelector();
  userSelectorVisible.value = true;
  void searchUsers("");
}

async function handleAddUsers() {
  if (selectedUserIds.value.length === 0) {
    message("请选择用户", { type: "warning" });
    return;
  }
  const positionId = currentPositionId.value;
  if (!positionId) return;
  try {
    // 并行挂载所有选中用户（无序列依赖）；提交对象=选中的稳定 userId，
    // 不取自当前页选项（换词/翻页后当前页不含已选，T-FE-058 陈旧对象防护）
    await Promise.all(
      selectedUserIds.value.map(userId =>
        assignUserOrgs({ userId, orgIds: [positionId] })
      )
    );
    message("添加成功", { type: "success" });
    // 刷新该岗位的用户列表（删除缓存，强制重新加载）
    delete positionUsers.value[positionId];
    await loadPositionUsers(positionId, true);
    userSelectorVisible.value = false;
  } catch (e) {
    message(toErrorMessage(e, "添加失败"), { type: "error" });
  }
}

async function handleRemoveUser(positionId: number, userId: number) {
  try {
    await ElMessageBox.confirm("确认从该岗位移除此用户？", "提示", {
      confirmButtonText: "确认",
      cancelButtonText: "取消",
      type: "warning"
    });
    await removeUserOrg({ userId, orgId: positionId });
    // 刷新该岗位的用户列表
    positionUsers.value[positionId] =
      positionUsers.value[positionId]?.filter(u => u.userId !== userId) || [];
    positionUserCounts.value[positionId] =
      (positionUserCounts.value[positionId] || 0) - 1;
    message("移除成功", { type: "success" });
  } catch (e: any) {
    if (e !== "cancel") {
      message(toErrorMessage(e, "移除失败"), { type: "error" });
    }
  }
}

function onSearch() {
  // 服务端搜索（T-FE-058）：换词回第 1 页重查
  positionPage.value = 1;
  void loadPositions();
}

function onReset() {
  // 单发化（claude 外评 P3）：状态筛选有值时其清空必经 watcher 重查（pre-flush 微任务），
  // 此处不再显式补发避免双请求。重置须回首页（codex 外评 P2）：无筛选条件但停在
  // 后页时，watcher 不触发——由本函数显式回第 1 页重查；全净且在第 1 页则不动。
  const statusDirty = statusFilter.value !== undefined;
  const needsReload = searchKeyword.value !== "" || positionPage.value !== 1;
  searchKeyword.value = "";
  statusFilter.value = undefined;
  if (!statusDirty && needsReload) {
    positionPage.value = 1;
    void loadPositions();
  }
}

function onPageChange(page: number) {
  // 页码先行更新，失败回滚到与保留数据一致的分页身份（codex 外评 P2）；回滚锚点=最后一次
  // 成功身份（T-FE-081 类推——快照在交错翻页时会取到另一在途请求的乐观页），且必须
  // 恢复完整 page+size——本回调虽只改页码，交错时 size 可能是另一在途改页大小请求的
  // 乐观值（该请求已被本次接管，不会自己回滚），只恢复页码会留下 size 失配甚至越界页码；
  // 回滚仅在本次请求仍是最新代际时执行（迟到失败不覆写新请求的页码）
  const mySeq = positionReqSeq + 1;
  positionPage.value = page;
  void loadPositions().then(ok => {
    if (!ok && positionReqSeq === mySeq && positionLastGood) {
      positionPage.value = positionLastGood.page;
      positionPageSize.value = positionLastGood.size;
    }
  });
}

function onPageSizeChange(size: number) {
  const mySeq = positionReqSeq + 1;
  positionPageSize.value = size;
  positionPage.value = 1;
  void loadPositions().then(ok => {
    if (!ok && positionReqSeq === mySeq && positionLastGood) {
      positionPageSize.value = positionLastGood.size;
      positionPage.value = positionLastGood.page;
    }
  });
}

// ========== 监听 ==========

// 状态筛选变更即时重查（含 clearable 清空回全部状态）；同值赋值不触发
watch(statusFilter, () => {
  positionPage.value = 1;
  void loadPositions();
});

watch(
  () => props.orgId,
  () => {
    expandedIds.value.clear();
    positionUsers.value = {};
    positionUserCounts.value = {};
    positionUserFailed.value.clear();
    // 切换组织立即清空旧组织岗位行（T-FE-059，F011 同模式）：加载失败不回填，
    // 旧组织岗位不得在新组织下可写；在途请求由 positionReqSeq 代际废弃，
    // 分页身份一并作废（T-FE-081 类推：失败不得恢复旧组织页码）
    positionList.value = [];
    positionPage.value = 1;
    positionTotal.value = 0;
    positionLastGood = null;
    void loadPositions();
  },
  { immediate: true }
);
</script>

<template>
  <div class="position-tab">
    <!-- 搜索栏 -->
    <div class="search-bar">
      <el-input
        v-model="searchKeyword"
        placeholder="搜索岗位名称"
        clearable
        class="w-60!"
        @keyup.enter="onSearch"
      >
        <template #prefix>
          <IconifyIconOffline
            :icon="useRenderIcon(Search)"
            width="14px"
            height="14px"
            class="text-gray-400"
          />
        </template>
      </el-input>
      <!-- 状态筛选（T-FE-057）：默认全部状态——管理面保留停用岗位；词汇沿用组织域「禁用」（OrgForm/组织信息卡先例） -->
      <el-select
        v-model="statusFilter"
        placeholder="全部状态"
        clearable
        class="w-24!"
      >
        <el-option label="启用" :value="1" />
        <el-option label="禁用" :value="0" />
      </el-select>
      <el-button type="primary" :icon="useRenderIcon(Search)" @click="onSearch">
        搜索
      </el-button>
      <el-button :icon="useRenderIcon(Refresh)" @click="onReset">
        重置
      </el-button>
      <el-button
        v-if="canAddPosition"
        type="primary"
        :icon="useRenderIcon(Plus)"
        @click="openCreatePositionDialog"
      >
        新增岗位
      </el-button>
    </div>

    <!-- 岗位折叠卡片列表（T-FE-058：服务端搜索+分页，本地不再过滤） -->
    <div v-loading="loading" class="position-list">
      <template v-if="positionList.length > 0">
        <div
          v-for="position in positionList"
          :key="position.id"
          class="position-card"
        >
          <!-- 卡片头部（可点击展开/收起） -->
          <div class="position-card-header" @click="toggleExpand(position.id)">
            <div class="position-info">
              <div class="position-name">
                <IconifyIconOffline
                  :icon="useRenderIcon(User)"
                  width="16px"
                  height="16px"
                  class="text-primary mr-1"
                />
                <span class="font-medium">{{ position.orgName }}</span>
                <el-tag size="small" type="info" effect="plain" class="ml-2">
                  {{ position.code }}
                </el-tag>
                <!-- 状态标识（T-FE-057，组织信息卡同款）：停用岗位保留可见，经编辑弹窗恢复 -->
                <el-tag
                  v-if="position.status !== 1"
                  size="small"
                  type="danger"
                  class="ml-2"
                >
                  禁用
                </el-tag>
              </div>
              <div class="position-meta">
                <span class="meta-item">
                  <IconifyIconOffline
                    :icon="useRenderIcon(User)"
                    width="12px"
                    height="12px"
                    class="text-gray-400 mr-0.5"
                  />
                  {{ positionUserCounts[position.id] || 0 }} 人已分配
                </span>
                <span class="meta-item">
                  <IconifyIconOffline
                    :icon="useRenderIcon(Location)"
                    width="12px"
                    height="12px"
                    class="text-gray-400 mr-0.5"
                  />
                  {{ getOrgPath(position) }}
                </span>
              </div>
            </div>
            <div class="position-actions">
              <!-- 停用岗位授权入口死路收敛（claude 外评 P3-1，2026-09-22 拍板入口侧收敛）：授予页
                   主体树请求层 status=1（2026-09-04 定案）过滤停用岗位，preset 预选必 !found——
                   入口对停用岗位置禁用态提示先恢复，不触碰树定案面 -->
              <el-tooltip
                v-if="canGrantPerm"
                :disabled="position.status === 1"
                content="岗位已禁用，恢复启用后可在授权页选择"
                placement="top"
              >
                <span>
                  <el-button
                    link
                    type="primary"
                    size="small"
                    :icon="useRenderIcon(Key)"
                    :disabled="position.status !== 1"
                    @click.stop="goPermissionGrant(position)"
                  >
                    {{ grantEntryLabel }}
                  </el-button>
                </span>
              </el-tooltip>
              <el-button
                v-if="canAssignPositionUser"
                link
                type="primary"
                size="small"
                :icon="useRenderIcon(AddFill)"
                @click.stop="openAddUserDialog(position.id)"
              >
                添加成员
              </el-button>
              <el-button
                v-if="canEditPosition"
                link
                type="primary"
                size="small"
                :icon="useRenderIcon(EditPen)"
                @click.stop="openEditPositionDialog(position)"
              >
                编辑
              </el-button>
              <el-button
                v-if="canDeletePosition"
                link
                type="danger"
                size="small"
                :icon="useRenderIcon(Delete)"
                @click.stop="handleDeletePosition(position)"
              >
                删除
              </el-button>
              <el-button link type="primary" size="small" class="expand-btn">
                <IconifyIconOffline
                  :icon="
                    useRenderIcon(isExpanded(position.id) ? ArrowUp : ArrowDown)
                  "
                  width="14px"
                  height="14px"
                />
                {{ isExpanded(position.id) ? "收起" : "展开" }}
              </el-button>
            </div>
          </div>

          <!-- 展开后的用户列表（Q-036②：加载失败与空成员区分——失败显示错误占位可重试） -->
          <el-collapse-transition>
            <div v-show="isExpanded(position.id)" class="position-users">
              <div
                v-if="
                  positionUsers[position.id] &&
                  positionUsers[position.id].length > 0
                "
                class="user-list"
              >
                <div
                  v-for="user in positionUsers[position.id]"
                  :key="user.userId"
                  class="user-item"
                >
                  <div class="user-info">
                    <div class="user-avatar-sm">
                      {{ user.name.slice(0, 1) }}
                    </div>
                    <div class="user-detail">
                      <span class="user-name">{{ user.name }}</span>
                      <span class="user-username">{{ user.username }}</span>
                    </div>
                  </div>
                  <el-button
                    v-if="canAssignPositionUser"
                    link
                    type="danger"
                    size="small"
                    :icon="useRenderIcon(Delete)"
                    @click="handleRemoveUser(position.id, user.userId)"
                  >
                    移除
                  </el-button>
                </div>
              </div>
              <div
                v-else-if="positionUserFailed.has(position.id)"
                class="user-load-error"
              >
                <span class="text-xs text-gray-400">成员加载失败</span>
                <el-button
                  link
                  type="primary"
                  size="small"
                  @click.stop="loadPositionUsers(position.id, true)"
                >
                  重试
                </el-button>
              </div>
              <el-empty v-else description="暂无成员" :image-size="60" />
            </div>
          </el-collapse-transition>
        </div>
      </template>

      <!-- 空状态 -->
      <el-empty v-else :description="emptyDescription" :image-size="80" />

      <!-- 分页（T-FE-058）：服务端分页信息落地，第 101 个岗位可翻页到达 -->
      <div v-if="positionTotal > 0" class="pagination-bar">
        <el-pagination
          background
          size="small"
          layout="total, sizes, prev, pager, next"
          :total="positionTotal"
          :current-page="positionPage"
          :page-size="positionPageSize"
          :page-sizes="[20, 50, 100]"
          @current-change="onPageChange"
          @size-change="onPageSizeChange"
        />
      </div>
    </div>

    <!-- 添加用户弹窗（T-FE-058：远程搜索 + 下拉内翻页；已选跨换词/翻页保留） -->
    <el-dialog
      v-model="userSelectorVisible"
      title="添加成员到岗位"
      width="500px"
      destroy-on-close
    >
      <el-select
        v-model="selectedUserIds"
        multiple
        filterable
        remote
        reserve-keyword
        :remote-method="searchUsers"
        :loading="userRemoteLoading"
        placeholder="输入姓名/用户名/手机/邮箱搜索"
        class="w-full!"
      >
        <el-option
          v-for="user in userDisplayOptions"
          :key="user.id"
          :label="`${user.name} (${user.username})`"
          :value="user.id"
        />
        <!-- 本页全被过滤时占位保菜单（claude 外评 P2）：EP remote 空态规则下选项数为 0
             会让整个下拉含 #footer 翻页不渲染——占位 option 维持可达，可输词或翻页 -->
        <el-option
          v-if="userDisplayOptions.length === 0 && !userRemoteLoading"
          disabled
          label="本页候选均已在本岗位，可输入关键词或翻页"
          value="__empty_placeholder__"
        />
        <template #footer>
          <div class="selector-pagination">
            <el-button
              size="small"
              text
              :disabled="userPageNum <= 1 || userRemoteLoading"
              @click="prevUserPage"
            >
              上一页
            </el-button>
            <span class="page-indicator">
              第 {{ userPageNum }} 页<template v-if="userTotal > 0">
                · 共 {{ userTotal }} 条</template
              >
            </span>
            <el-button
              size="small"
              text
              :disabled="!userHasNext || userRemoteLoading"
              @click="nextUserPage"
            >
              下一页
            </el-button>
          </div>
        </template>
      </el-select>
      <template #footer>
        <el-button @click="userSelectorVisible = false">取消</el-button>
        <el-button type="primary" @click="handleAddUsers">确定</el-button>
      </template>
    </el-dialog>
  </div>
</template>

<style lang="scss" scoped>
/* 响应式 */
@media (width <= 768px) {
  .position-card-header {
    flex-direction: column;
    gap: var(--space-2);
    align-items: flex-start;
  }

  .position-actions {
    margin-left: 0;
  }
}

.position-tab {
  display: flex;
  flex-direction: column;
  height: 100%;
  overflow: hidden;
}

/* 搜索栏 */
.search-bar {
  display: flex;
  flex-wrap: wrap;
  gap: var(--space-2);
  align-items: center;
  padding: var(--space-3) var(--space-3) 0;
}

/* 岗位列表 */
.position-list {
  flex: 1;
  min-height: 0;
  padding: var(--space-3);
  overflow-y: auto;
}

/* 分页条（贴列表底部） */
.pagination-bar {
  display: flex;
  justify-content: flex-end;
  padding-top: var(--space-2);
}

/* 下拉内翻页 footer */
.selector-pagination {
  display: flex;
  gap: var(--space-2);
  align-items: center;
  justify-content: space-between;
  padding: var(--space-1) var(--space-2);
}

.page-indicator {
  font-size: 12px;
  color: var(--el-text-color-secondary);
}

/* 成员加载失败占位（Q-036②） */
.user-load-error {
  display: flex;
  gap: var(--space-2);
  align-items: center;
  justify-content: center;
  padding: var(--space-3) 0;
}

/* 岗位卡片 */
.position-card {
  margin-bottom: var(--space-3);
  background: var(--el-bg-color);
  border: 1px solid var(--el-border-color-lighter);
  border-radius: 8px;
  transition: box-shadow 0.2s;

  &:hover {
    box-shadow: 0 2px 12px 0 rgb(0 0 0 / 6%);
  }
}

/* 卡片头部 */
.position-card-header {
  display: flex;
  align-items: center;
  justify-content: space-between;
  padding: var(--space-4);
  cursor: pointer;
  transition: background 0.2s;

  &:hover {
    background: var(--el-fill-color-lighter);
  }
}

.position-info {
  display: flex;
  flex: 1;
  flex-direction: column;
  gap: var(--space-1);
  min-width: 0;
}

.position-name {
  display: flex;
  align-items: center;
  font-size: 14px;
}

.position-meta {
  display: flex;
  flex-wrap: wrap;
  gap: var(--space-3);
  font-size: 12px;
  color: var(--el-text-color-secondary);
}

.meta-item {
  display: flex;
  align-items: center;
}

/* 操作按钮区域 */
.position-actions {
  display: flex;
  flex-shrink: 0;
  gap: var(--space-2);
  align-items: center;
  margin-left: var(--space-3);
}

.expand-btn {
  display: flex;
  align-items: center;
}

/* 用户列表区域 */
.position-users {
  padding: 0 var(--space-4) var(--space-4);
  border-top: 1px solid var(--el-border-color-lighter);
}

.user-list {
  padding-top: var(--space-3);
}

.user-item {
  display: flex;
  align-items: center;
  justify-content: space-between;
  padding: var(--space-2) var(--space-3);
  margin-bottom: var(--space-2);
  background: var(--el-fill-color-lighter);
  border-radius: 6px;
  transition: background 0.2s;

  &:hover {
    background: var(--el-fill-color-light);
  }
}

.user-info {
  display: flex;
  gap: var(--space-2);
  align-items: center;
}

.user-avatar-sm {
  display: flex;
  flex-shrink: 0;
  align-items: center;
  justify-content: center;
  width: 28px;
  height: 28px;
  font-size: 12px;
  color: var(--el-color-white);
  background: var(--el-color-primary-light-5);
  border-radius: 50%;
}

.user-detail {
  display: flex;
  flex-direction: column;
}

.user-name {
  font-size: 13px;
  color: var(--el-text-color-primary);
}

.user-username {
  font-size: 12px;
  color: var(--el-text-color-secondary);
}
</style>
