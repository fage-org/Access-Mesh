package cn.ac.fage.accessmesh.access.resource.service.domain.impl;

import cn.ac.fage.accessmesh.access.grant.service.domain.AutoGrantMaterializationDomainService;
import cn.ac.fage.accessmesh.access.grant.service.domain.RoleResourcePermissionDomainService;
import cn.ac.fage.accessmesh.access.infrastructure.PermissionChangeContext;
import cn.ac.fage.accessmesh.access.infrastructure.TreeWriteLockSupport;
import cn.ac.fage.accessmesh.access.infrastructure.enums.AccessErrorCode;
import cn.ac.fage.accessmesh.access.resource.entity.ResourceApiMapping;
import cn.ac.fage.accessmesh.access.resource.service.domain.DependencyCompilationDomainService;
import cn.ac.fage.accessmesh.access.resource.service.domain.ResourceApiMappingDomainService;
import cn.ac.fage.accessmesh.access.resource.service.domain.ResourceAssociationDomainService;
import cn.ac.fage.accessmesh.access.resource.service.domain.ResourceEntityDomainService;
import cn.ac.fage.accessmesh.access.rule.service.domain.PermissionConditionDomainService;
import cn.ac.fage.accessmesh.common.exception.BizException;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.InOrder;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/**
 * 统一资源删除入口（T-ACCESS-171，重构方案 §5.1）：波及集迭代展开、先盘点后写入的顺序、
 * 授权行与子权限回收、依赖收缩与 AUTO_DEP 重算、缓存失效登记，以及服务删除的依赖足迹清理。
 */
@ExtendWith(MockitoExtension.class)
class ResourceDeletionDomainServiceImplTest {

    @Mock private ResourceEntityDomainService resourceEntities;
    @Mock private ResourceAssociationDomainService associations;
    @Mock private RoleResourcePermissionDomainService grants;
    @Mock private PermissionConditionDomainService conditions;
    @Mock private DependencyCompilationDomainService compilation;
    @Mock private AutoGrantMaterializationDomainService autoGrants;
    @Mock private ResourceApiMappingDomainService apiMappings;
    @Mock private TreeWriteLockSupport locks;

    private ResourceDeletionDomainServiceImpl service;

    @BeforeEach
    void setUp() {
        service = new ResourceDeletionDomainServiceImpl(resourceEntities, associations, grants, conditions,
            compilation, autoGrants, apiMappings, locks);
        PermissionChangeContext.bindIfAbsent();
    }

    @AfterEach
    void tearDown() {
        PermissionChangeContext.clear();
    }

    /** 单目标无后代无专属子资源：展开一轮即稳定。 */
    private void stubLeafScope(Long resourceId) {
        when(resourceEntities.batchGetDescendantIds(1L, Set.of(resourceId))).thenReturn(Map.of());
        when(associations.expandResourceDeletion(1L, Set.of(resourceId))).thenReturn(Set.of(resourceId));
    }

    @Test
    @DisplayName("波及集迭代展开：树子孙一次取全，EXCLUSIVE 专属子资源沿嵌套链迭代到不再增长；锁先于首次读取")
    void expandsDescendantsAndExclusiveChildrenUntilStable() {
        // 首轮：目标 1 的子孙 {2}；按「种子 ∪ 子孙」展开专属子资源得 9
        when(resourceEntities.batchGetDescendantIds(1L, Set.of(1L))).thenReturn(Map.of(1L, List.of(2L)));
        when(associations.expandResourceDeletion(1L, Set.of(1L, 2L))).thenReturn(Set.of(1L, 2L, 9L));
        // 次轮：专属子资源 9 无子孙，其下再有专属子资源 10
        when(resourceEntities.batchGetDescendantIds(1L, Set.of(9L))).thenReturn(Map.of());
        when(associations.expandResourceDeletion(1L, Set.of(9L))).thenReturn(Set.of(9L, 10L));
        // 末轮：10 的子孙 3 并入，专属展开无新增，迭代结束
        when(resourceEntities.batchGetDescendantIds(1L, Set.of(10L))).thenReturn(Map.of(10L, List.of(3L)));
        when(associations.expandResourceDeletion(1L, Set.of(3L, 10L))).thenReturn(Set.of(3L, 10L));

        Set<Long> scope = service.expandDeletionScope(1L, Set.of(1L));

        assertThat(scope).containsExactlyInAnyOrder(1L, 2L, 3L, 9L, 10L);
        InOrder inOrder = inOrder(locks, resourceEntities);
        inOrder.verify(locks).lockTreeWrites(1L, TreeWriteLockSupport.TreeLockTarget.RESOURCE_ENTITY);
        inOrder.verify(resourceEntities).batchGetDescendantIds(1L, Set.of(1L));
        // 只读展开：不产生任何写入
        verify(resourceEntities, never()).softDeleteBatch(any(), anyList(), any());
        verify(associations, never()).removeResourceAssociations(any(), any(), any());
    }

    @Test
    @DisplayName("空入参不取锁、不产生任何交互")
    void emptyTargetsAreNoOp() {
        assertThat(service.expandDeletionScope(1L, Set.of())).isEmpty();
        assertThat(service.deleteResources(1L, null, 99L)).isEmpty();
        assertThat(service.deleteServiceDependencies(1L, Set.of())).isEmpty();
        verifyNoInteractions(locks, resourceEntities, associations, grants, conditions, compilation, autoGrants);
    }

    @Test
    @DisplayName("完整级联：失效范围先盘点，再依次软删资源 → 映射行 → 授权行与子权限（门面内盘点先于软删）→ 回收内联条件 → 关系行 → 收缩依赖 → 重算 AUTO_DEP")
    void deletesResourcesGrantsAndDependenciesInOrder() {
        when(resourceEntities.batchGetDescendantIds(1L, Set.of(1L))).thenReturn(Map.of(1L, List.of(2L)));
        when(associations.expandResourceDeletion(1L, Set.of(1L, 2L))).thenReturn(Set.of(1L, 2L));
        // 授权事实门面的回收结果：持有角色 20，被回收行上的内联条件 77
        when(grants.recycleGrantsOnResources(1L, List.of(1L, 2L)))
            .thenReturn(new RoleResourcePermissionDomainService.GrantRecycleResult(Set.of(20L), Set.of(77L)));
        ResourceApiMapping mapping = new ResourceApiMapping();
        mapping.setId(500L);
        mapping.setServiceCode("svc-a");
        when(apiMappings.selectByResourceEntityIds(1L, Set.of(1L, 2L))).thenReturn(List.of(mapping));
        when(compilation.resourcesDeleted(eq(1L), eq(List.of(1L, 2L)), any())).thenReturn(Set.of(5L));
        when(autoGrants.recomputeByResourceEntities(1L, Set.of(5L))).thenReturn(Set.of(30L));
        // 持有角色 20 不在受影响实体的反查结果里：仍按删除前盘点的集合重算一次
        when(autoGrants.recompute(1L, Set.of(20L), Set.of())).thenReturn(Set.of(20L));

        Set<Long> deleted = service.deleteResources(1L, Set.of(1L), 99L);

        assertThat(deleted).containsExactlyInAnyOrder(1L, 2L);
        InOrder inOrder = inOrder(locks, apiMappings, grants, resourceEntities, associations, conditions, compilation,
            autoGrants);
        inOrder.verify(locks).lockTreeWrites(1L, TreeWriteLockSupport.TreeLockTarget.RESOURCE_ENTITY);
        // 失效范围与随资源失效的映射行先于首个写入盘点；映射行软删紧随资源行，
        // 授权行的盘点与回收经授权事实门面一次完成，内联条件回收紧随其后
        inOrder.verify(apiMappings).selectByResourceEntityIds(1L, Set.of(1L, 2L));
        inOrder.verify(resourceEntities).softDeleteBatch(eq(1L), eq(List.of(1L, 2L)), any());
        inOrder.verify(apiMappings).softDeleteWithResources(eq(1L), eq(List.of(mapping)), any());
        inOrder.verify(grants).recycleGrantsOnResources(1L, List.of(1L, 2L));
        inOrder.verify(conditions).recycleOrphanInlineConditions(1L, Set.of(77L));
        inOrder.verify(associations).removeResourceAssociations(1L, Set.of(1L, 2L), 99L);
        inOrder.verify(compilation).resourcesDeleted(eq(1L), eq(List.of(1L, 2L)), any());
        inOrder.verify(autoGrants).recomputeByResourceEntities(1L, Set.of(5L));
        // 种子行已删，持有角色不能只靠剩余授权行反查：依赖收缩后按删除前的角色集合再重算一轮
        inOrder.verify(autoGrants).recompute(1L, Set.of(20L), Set.of());
        // 受影响角色 = 被删授权行的持有角色 ∪ AUTO_DEP 真实增删的角色；服务路由按资源 → API 映射反查
        PermissionChangeContext.Accumulator acc = PermissionChangeContext.snapshot();
        assertThat(acc.roleIds()).containsExactlyInAnyOrder(20L, 30L);
        assertThat(acc.serviceCodes()).containsExactly("svc-a");
    }

    @Test
    @DisplayName("授权回收被门面拒绝（盘点与软删行数不一致）→ 整体回滚，后续清理不再执行")
    void stopsWhenGrantRecycleRejectsConcurrentChange() {
        stubLeafScope(1L);
        when(apiMappings.selectByResourceEntityIds(1L, Set.of(1L))).thenReturn(List.of());
        when(grants.recycleGrantsOnResources(1L, List.of(1L))).thenThrow(
            new BizException(AccessErrorCode.PERMISSION_NOT_FOUND.getCode(), "授权行在回收期间被并发改动，请重试"));

        assertThatThrownBy(() -> service.deleteResources(1L, Set.of(1L), 99L))
            .isInstanceOf(BizException.class)
            .extracting(e -> ((BizException) e).getErrorCode())
            .isEqualTo(AccessErrorCode.PERMISSION_NOT_FOUND.getCode());
        // 行数守卫失败后不得回收条件、清关系行、收缩依赖与重算
        verify(conditions, never()).recycleOrphanInlineConditions(any(), any());
        verify(associations, never()).removeResourceAssociations(any(), any(), any());
        verify(compilation, never()).resourcesDeleted(any(), anyList(), any());
    }

    @Test
    @DisplayName("被删资源上没有授权行：不回收内联条件，仍收缩依赖并重算 AUTO_DEP")
    void skipsGrantCascadeWhenNoGrantRows() {
        stubLeafScope(1L);
        when(grants.recycleGrantsOnResources(1L, List.of(1L))).thenReturn(new RoleResourcePermissionDomainService.GrantRecycleResult(Set.of(), Set.of()));
        when(apiMappings.selectByResourceEntityIds(1L, Set.of(1L))).thenReturn(List.of());
        when(compilation.resourcesDeleted(eq(1L), eq(List.of(1L)), any())).thenReturn(Set.of(5L));
        when(autoGrants.recomputeByResourceEntities(1L, Set.of(5L))).thenReturn(Set.of(30L));

        service.deleteResources(1L, Set.of(1L), null);

        verify(resourceEntities).softDeleteBatch(eq(1L), eq(List.of(1L)), any());
        verify(associations).removeResourceAssociations(1L, Set.of(1L), null);
        // 被删资源上没有映射行：不触发映射软删
        verify(apiMappings, never()).softDeleteWithResources(any(), any(), any());
        verify(grants, never()).softDeleteBatch(any(), anyList(), any());
        verify(conditions, never()).recycleOrphanInlineConditions(any(), any());
        // 没有被删授权行的持有角色：不触发按角色集合的那一轮重算
        verify(autoGrants, never()).recompute(any(), any(), any());
        PermissionChangeContext.Accumulator acc = PermissionChangeContext.snapshot();
        assertThat(acc.roleIds()).containsExactly(30L);
        assertThat(acc.serviceCodes()).isEmpty();
    }

    @Test
    @DisplayName("服务删除：清理依赖发布足迹后重算受影响角色 AUTO_DEP，返回真实增删的角色")
    void deleteServiceDependenciesRecomputesAffectedRoles() {
        when(compilation.servicesDeleted(eq(1L), eq(Set.of("svc-a", "svc-b")), any())).thenReturn(Set.of(5L, 7L));
        when(autoGrants.recomputeByResourceEntities(1L, Set.of(5L, 7L))).thenReturn(Set.of(30L));

        Set<Long> changedRoles = service.deleteServiceDependencies(1L, Set.of("svc-b", "svc-a"));

        assertThat(changedRoles).containsExactly(30L);
        assertThat(PermissionChangeContext.snapshot().roleIds()).containsExactly(30L);
        verify(locks).lockTreeWrites(1L, TreeWriteLockSupport.TreeLockTarget.RESOURCE_ENTITY);
    }

    @Test
    @DisplayName("波及集超过单批时，每一批盘点到的映射行都交给映射软删（不是只有最后一批）")
    void handsEveryInventoriedMappingToTheSoftDelete() {
        // 600 个叶子资源：无后代，专属展开返回自身
        when(resourceEntities.batchGetDescendantIds(eq(1L), any())).thenReturn(Map.of());
        when(associations.expandResourceDeletion(eq(1L), any())).thenAnswer(invocation -> invocation.getArgument(1));
        when(grants.recycleGrantsOnResources(eq(1L), any()))
            .thenReturn(new RoleResourcePermissionDomainService.GrantRecycleResult(Set.of(), Set.of()));
        // 每个资源一条映射行：行 id = 资源 id × 10，服务编码按批内奇偶交替
        when(apiMappings.selectByResourceEntityIds(eq(1L), any())).thenAnswer(invocation -> {
            Set<Long> batch = invocation.getArgument(1);
            List<ResourceApiMapping> rows = new java.util.ArrayList<>();
            for (Long resourceId : batch) {
                ResourceApiMapping row = new ResourceApiMapping();
                row.setId(resourceId * 10);
                row.setServiceCode(resourceId % 2 == 0 ? "svc-even" : "svc-odd");
                rows.add(row);
            }
            return rows;
        });
        Set<Long> targets = new java.util.LinkedHashSet<>();
        for (long id = 1; id <= 600; id++) {
            targets.add(id);
        }

        service.deleteResources(1L, targets, 99L);

        @SuppressWarnings("unchecked")
        ArgumentCaptor<List<ResourceApiMapping>> dead = ArgumentCaptor.forClass(List.class);
        verify(apiMappings).softDeleteWithResources(eq(1L), dead.capture(), any());
        assertThat(dead.getValue()).hasSize(600);
        assertThat(dead.getValue().stream().map(ResourceApiMapping::getId)).containsExactlyElementsOf(
            targets.stream().map(id -> id * 10).toList());
        assertThat(PermissionChangeContext.snapshot().serviceCodes()).containsExactlyInAnyOrder("svc-odd", "svc-even");
    }

    @Test
    @DisplayName("服务删除：该服务没有编译边时不重算 AUTO_DEP")
    void deleteServiceDependenciesSkipsRecomputeWhenNoEdges() {
        when(compilation.servicesDeleted(eq(1L), eq(Set.of("svc-a")), any())).thenReturn(Set.of());

        Set<Long> changedRoles = service.deleteServiceDependencies(1L, Set.of("svc-a"));

        assertThat(changedRoles).isEmpty();
        verify(autoGrants, never()).recomputeByResourceEntities(any(), any());
        assertThat(PermissionChangeContext.snapshot().roleIds()).isEmpty();
    }
}
