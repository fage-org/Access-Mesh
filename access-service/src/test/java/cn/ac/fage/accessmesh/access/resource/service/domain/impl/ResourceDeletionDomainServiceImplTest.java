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
import cn.ac.fage.accessmesh.access.resource.service.domain.ResourceDeletionDomainService.FootprintRecycleResult;
import cn.ac.fage.accessmesh.access.resource.service.domain.ResourceEntityDomainService;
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

import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.LongStream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/**
 * 统一资源删除入口（T-ACCESS-171，重构方案 §5.1）：波及集迭代展开、先盘点后写入的顺序、
 * 授权行与子权限回收、依赖收缩与 AUTO_DEP 重算、缓存失效登记，以及服务删除的依赖足迹清理。
 * 资源行足迹回收（映射行 → 授权行）的共享方法 {@code recycleResourceFootprint} 也在这里直接验证
 * （T-ACCESS-178）：资源删除、投影清理与类型删除三条路径共用。
 */
@ExtendWith(MockitoExtension.class)
class ResourceDeletionDomainServiceImplTest {

    private static final LocalDateTime AT = LocalDateTime.of(2026, 12, 11, 10, 0);

    @Mock private ResourceEntityDomainService resourceEntities;
    @Mock private ResourceAssociationDomainService associations;
    @Mock private RoleResourcePermissionDomainService grants;
    @Mock private DependencyCompilationDomainService compilation;
    @Mock private AutoGrantMaterializationDomainService autoGrants;
    @Mock private ResourceApiMappingDomainService apiMappings;
    @Mock private TreeWriteLockSupport locks;

    private ResourceDeletionDomainServiceImpl service;

    @BeforeEach
    void setUp() {
        service = new ResourceDeletionDomainServiceImpl(resourceEntities, associations, grants,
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

    private static ResourceApiMapping mapping(Long id, String serviceCode) {
        ResourceApiMapping mapping = new ResourceApiMapping();
        mapping.setId(id);
        mapping.setServiceCode(serviceCode);
        return mapping;
    }

    private static RoleResourcePermissionDomainService.GrantRecycleResult holders(Long... roleIds) {
        return new RoleResourcePermissionDomainService.GrantRecycleResult(Set.of(roleIds));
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
        assertThat(service.recycleResourceFootprint(1L, null, AT))
            .isEqualTo(FootprintRecycleResult.EMPTY);
        assertThat(service.recycleResourceFootprint(1L, List.of(), AT))
            .isEqualTo(FootprintRecycleResult.EMPTY);
        verifyNoInteractions(locks, resourceEntities, associations, grants, compilation, autoGrants, apiMappings);
    }

    @Test
    @DisplayName("完整级联：足迹回收（盘点映射行 → 软删映射行 → 授权行与子权限）先于资源行软删 → 关系行 → 收缩依赖 → 重算 AUTO_DEP")
    void deletesResourcesGrantsAndDependenciesInOrder() {
        when(resourceEntities.batchGetDescendantIds(1L, Set.of(1L))).thenReturn(Map.of(1L, List.of(2L)));
        when(associations.expandResourceDeletion(1L, Set.of(1L, 2L))).thenReturn(Set.of(1L, 2L));
        // 授权事实门面的回收结果：持有角色 20
        when(grants.recycleGrantsOnResources(eq(1L), eq(List.of(1L, 2L)), any())).thenReturn(holders(20L));
        ResourceApiMapping mapping = mapping(500L, "svc-a");
        when(apiMappings.selectByResourceEntityIds(1L, Set.of(1L, 2L))).thenReturn(List.of(mapping));
        when(compilation.resourcesDeleted(eq(1L), eq(List.of(1L, 2L)), any())).thenReturn(Set.of(5L));
        when(autoGrants.recomputeByResourceEntities(1L, Set.of(5L))).thenReturn(Set.of(30L));
        // 持有角色 20 不在受影响实体的反查结果里：仍按删除前盘点的集合重算一次
        when(autoGrants.recompute(1L, Set.of(20L))).thenReturn(Set.of(20L));

        Set<Long> deleted = service.deleteResources(1L, Set.of(1L), 99L);

        assertThat(deleted).containsExactlyInAnyOrder(1L, 2L);
        InOrder inOrder = inOrder(locks, apiMappings, grants, resourceEntities, associations, compilation,
            autoGrants);
        inOrder.verify(locks).lockTreeWrites(1L, TreeWriteLockSupport.TreeLockTarget.RESOURCE_ENTITY);
        // 足迹回收经共享方法完成并先于资源行软删：失效范围与随资源失效的映射行先盘点（先于首个写入），
        // 授权行的盘点与回收经授权事实门面一次完成
        inOrder.verify(apiMappings).selectByResourceEntityIds(1L, Set.of(1L, 2L));
        inOrder.verify(apiMappings).softDeleteWithResources(eq(1L), eq(List.of(mapping)), any());
        inOrder.verify(grants).recycleGrantsOnResources(eq(1L), eq(List.of(1L, 2L)), any());
        inOrder.verify(resourceEntities).softDeleteBatch(eq(1L), eq(List.of(1L, 2L)), any());
        inOrder.verify(associations).removeResourceAssociations(1L, Set.of(1L, 2L), 99L);
        inOrder.verify(compilation).resourcesDeleted(eq(1L), eq(List.of(1L, 2L)), any());
        inOrder.verify(autoGrants).recomputeByResourceEntities(1L, Set.of(5L));
        // 种子行已删，持有角色不能只靠剩余授权行反查：依赖收缩后按删除前的角色集合再重算一轮
        inOrder.verify(autoGrants).recompute(1L, Set.of(20L));
        // 受影响角色 = 被删授权行的持有角色 ∪ AUTO_DEP 真实增删的角色；服务路由按资源 → API 映射反查
        PermissionChangeContext.Accumulator acc = PermissionChangeContext.snapshot();
        assertThat(acc.roleIds()).containsExactlyInAnyOrder(20L, 30L);
        assertThat(acc.serviceCodes()).containsExactly("svc-a");
    }

    @Test
    @DisplayName("授权回收被门面拒绝（盘点与软删行数不一致）→ 整体回滚，资源行与后续清理都不再执行")
    void stopsWhenGrantRecycleRejectsConcurrentChange() {
        stubLeafScope(1L);
        when(apiMappings.selectByResourceEntityIds(1L, Set.of(1L))).thenReturn(List.of());
        when(grants.recycleGrantsOnResources(eq(1L), eq(List.of(1L)), any())).thenThrow(
            new BizException(AccessErrorCode.PERMISSION_NOT_FOUND.getCode(), "授权行在回收期间被并发改动，请重试"));

        assertThatThrownBy(() -> service.deleteResources(1L, Set.of(1L), 99L))
            .isInstanceOf(BizException.class)
            .extracting(e -> ((BizException) e).getErrorCode())
            .isEqualTo(AccessErrorCode.PERMISSION_NOT_FOUND.getCode());
        // 行数守卫失败后不得软删资源行、清关系行、收缩依赖与重算
        verify(resourceEntities, never()).softDeleteBatch(any(), anyList(), any());
        verify(associations, never()).removeResourceAssociations(any(), any(), any());
        verify(compilation, never()).resourcesDeleted(any(), anyList(), any());
    }

    @Test
    @DisplayName("被删资源上没有授权行：仍收缩依赖并重算 AUTO_DEP")
    void skipsGrantCascadeWhenNoGrantRows() {
        stubLeafScope(1L);
        when(grants.recycleGrantsOnResources(eq(1L), eq(List.of(1L)), any())).thenReturn(new RoleResourcePermissionDomainService.GrantRecycleResult(Set.of()));
        when(apiMappings.selectByResourceEntityIds(1L, Set.of(1L))).thenReturn(List.of());
        when(compilation.resourcesDeleted(eq(1L), eq(List.of(1L)), any())).thenReturn(Set.of(5L));
        when(autoGrants.recomputeByResourceEntities(1L, Set.of(5L))).thenReturn(Set.of(30L));

        service.deleteResources(1L, Set.of(1L), null);

        verify(resourceEntities).softDeleteBatch(eq(1L), eq(List.of(1L)), any());
        verify(associations).removeResourceAssociations(1L, Set.of(1L), null);
        // 被删资源上没有映射行：不触发映射软删
        verify(apiMappings, never()).softDeleteWithResources(any(), any(), any());
        verify(grants, never()).softDeleteBatch(any(), anyList(), any());
        // 没有被删授权行的持有角色：不触发按角色集合的那一轮重算
        verify(autoGrants, never()).recompute(any(), any());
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
    @DisplayName("足迹回收：盘点映射行 → 软删映射行 → 经门面回收授权行；不取锁、不软删资源行、不登记失效")
    void recyclesFootprintInOrderWithoutLockOrRegistration() {
        ResourceApiMapping svcA = mapping(501L, "svc-a");
        ResourceApiMapping svcB = mapping(502L, "svc-b");
        when(apiMappings.selectByResourceEntityIds(1L, Set.of(1L, 2L))).thenReturn(List.of(svcA, svcB));
        when(grants.recycleGrantsOnResources(1L, List.of(1L, 2L), AT)).thenReturn(holders(10L, 20L));

        FootprintRecycleResult footprint =
            service.recycleResourceFootprint(1L, List.of(1L, 2L), AT);

        assertThat(footprint.roleIds()).containsExactlyInAnyOrder(10L, 20L);
        assertThat(footprint.serviceCodes()).containsExactlyInAnyOrder("svc-a", "svc-b");
        InOrder inOrder = inOrder(apiMappings, grants);
        // 映射行盘点先于映射行软删（软删后 delete_flag != 0，事后盘点得到空集）；映射行软删先于授权回收
        inOrder.verify(apiMappings).selectByResourceEntityIds(1L, Set.of(1L, 2L));
        inOrder.verify(apiMappings).softDeleteWithResources(1L, List.of(svcA, svcB), AT);
        inOrder.verify(grants).recycleGrantsOnResources(1L, List.of(1L, 2L), AT);
        // 共享方法不取锁、不软删资源行、不动关系/依赖/AUTO_DEP；失效登记留给调用方
        verifyNoInteractions(locks, resourceEntities, associations, compilation, autoGrants);
        assertThat(PermissionChangeContext.snapshot().isEmpty()).isTrue();
    }

    @Test
    @DisplayName("足迹回收：资源行上没有映射行时不触发映射软删，授权回收照常")
    void skipsMappingSoftDeleteWhenResourceHasNoMappings() {
        when(apiMappings.selectByResourceEntityIds(1L, Set.of(1L))).thenReturn(List.of());
        when(grants.recycleGrantsOnResources(1L, List.of(1L), AT)).thenReturn(holders(20L));

        FootprintRecycleResult footprint =
            service.recycleResourceFootprint(1L, List.of(1L), AT);

        verify(apiMappings, never()).softDeleteWithResources(any(), any(), any());
        verify(grants).recycleGrantsOnResources(1L, List.of(1L), AT);
        assertThat(footprint.roleIds()).containsExactly(20L);
        assertThat(footprint.serviceCodes()).isEmpty();
    }

    @Test
    @DisplayName("足迹回收：服务编码为空的映射行照样软删（已注销的路由），只是不进服务编码返回值")
    void softDeletesMappingsWithoutUsableServiceCodeButReportsNone() {
        ResourceApiMapping blank = mapping(503L, "  ");
        ResourceApiMapping unnamed = mapping(504L, null);
        when(apiMappings.selectByResourceEntityIds(1L, Set.of(1L))).thenReturn(List.of(blank, unnamed));
        when(grants.recycleGrantsOnResources(1L, List.of(1L), AT)).thenReturn(holders());

        FootprintRecycleResult footprint =
            service.recycleResourceFootprint(1L, List.of(1L), AT);

        verify(apiMappings).softDeleteWithResources(1L, List.of(blank, unnamed), AT);
        assertThat(footprint.serviceCodes()).isEmpty();
        assertThat(footprint.roleIds()).isEmpty();
    }

    @Test
    @DisplayName("足迹回收：资源行超过单批时，每一批盘点到的映射行都交给映射软删（不是只有最后一批）")
    void handsEveryInventoriedMappingToTheSoftDelete() {
        when(grants.recycleGrantsOnResources(eq(1L), any(), eq(AT))).thenReturn(holders());
        // 每个资源一条映射行：行 id = 资源 id × 10，服务编码按资源 id 奇偶交替
        when(apiMappings.selectByResourceEntityIds(eq(1L), any())).thenAnswer(invocation -> {
            Set<Long> batch = invocation.getArgument(1);
            List<ResourceApiMapping> rows = new java.util.ArrayList<>();
            for (Long resourceId : batch) {
                rows.add(mapping(resourceId * 10, resourceId % 2 == 0 ? "svc-even" : "svc-odd"));
            }
            return rows;
        });
        List<Long> resourceIds = LongStream.rangeClosed(1, 600).boxed().toList();

        FootprintRecycleResult footprint =
            service.recycleResourceFootprint(1L, resourceIds, AT);

        // 600 行跨两批盘点：两批的结果都进入同一次映射软删
        verify(apiMappings, times(2)).selectByResourceEntityIds(eq(1L), any());
        @SuppressWarnings("unchecked")
        ArgumentCaptor<List<ResourceApiMapping>> dead = ArgumentCaptor.forClass(List.class);
        verify(apiMappings).softDeleteWithResources(eq(1L), dead.capture(), eq(AT));
        assertThat(dead.getValue()).hasSize(600);
        assertThat(dead.getValue().stream().map(ResourceApiMapping::getId)).containsExactlyElementsOf(
            resourceIds.stream().map(id -> id * 10).toList());
        assertThat(footprint.serviceCodes()).containsExactlyInAnyOrder("svc-odd", "svc-even");
        // 授权回收拿到完整资源清单与同一删除时间戳，分批由门面自行完成
        verify(grants).recycleGrantsOnResources(1L, resourceIds, AT);
    }

    @Test
    @DisplayName("足迹回收：跨批重复的资源 ID 与 null 入参先去重再分批，同一映射行不被收集两次")
    void deduplicatesResourceIdsAcrossBatchesBeforeInventory() {
        when(grants.recycleGrantsOnResources(eq(1L), any(), eq(AT))).thenReturn(holders());
        when(apiMappings.selectByResourceEntityIds(eq(1L), any())).thenAnswer(invocation -> {
            Set<Long> batch = invocation.getArgument(1);
            List<ResourceApiMapping> rows = new java.util.ArrayList<>();
            for (Long resourceId : batch) {
                rows.add(mapping(resourceId * 10, "svc-a"));
            }
            return rows;
        });
        // 1..500 后再附加跨 500 批边界的重复 ID 1、2 与 null：去重后恰 500 条（仅 1 批）
        List<Long> withDuplicates = new java.util.ArrayList<>(LongStream.rangeClosed(1, 500).boxed().toList());
        withDuplicates.add(1L);
        withDuplicates.add(2L);
        withDuplicates.add(null);

        service.recycleResourceFootprint(1L, withDuplicates, AT);

        verify(apiMappings, times(1)).selectByResourceEntityIds(eq(1L), any());
        @SuppressWarnings("unchecked")
        ArgumentCaptor<List<ResourceApiMapping>> dead = ArgumentCaptor.forClass(List.class);
        verify(apiMappings).softDeleteWithResources(eq(1L), dead.capture(), eq(AT));
        assertThat(dead.getValue()).hasSize(500);
        verify(grants).recycleGrantsOnResources(1L, LongStream.rangeClosed(1, 500).boxed().toList(), AT);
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
