package cn.ac.fage.accessmesh.access.grant.service.domain.impl;

import cn.ac.fage.accessmesh.access.grant.mapper.RoleGrantVersionMapper;
import cn.ac.fage.accessmesh.access.grant.mapper.RoleResourcePermissionMapper;
import cn.ac.fage.accessmesh.access.grant.service.domain.RoleResourcePermissionDomainService;
import cn.ac.fage.accessmesh.access.infrastructure.enums.AccessErrorCode;
import cn.ac.fage.accessmesh.common.exception.BizException;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.InOrder;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/**
 * 授权事实门面软删授权行的授权版本联动（T-ACCESS-171）：软删前按行盘点归属角色，软删后同事务
 * 递增这些角色的授权版本。资源删除、类型删除级联、投影清理、关联关系变更四条删除路径全部经
 * {@link #softDeleteBatch}，盘点与递增都在门面内完成，调用方无需各自补递增。
 */
@ExtendWith(MockitoExtension.class)
class RoleResourcePermissionDomainServiceImplTest {

    private static final Long TENANT = 1L;
    private static final LocalDateTime AT = LocalDateTime.of(2026, 12, 7, 10, 0);

    @Mock private RoleResourcePermissionMapper roleResourcePermissionMapper;
    @Mock private RoleGrantVersionMapper roleGrantVersionMapper;

    private RoleResourcePermissionDomainServiceImpl service;

    @BeforeEach
    void setUp() {
        service = new RoleResourcePermissionDomainServiceImpl(roleResourcePermissionMapper, roleGrantVersionMapper);
    }

    @Test
    void softDeleteBumpsGrantVersionOfOwningRoles() {
        when(roleResourcePermissionMapper.selectRoleIdsByPermIds(TENANT, List.of(1L, 2L, 3L)))
            .thenReturn(new HashSet<>(List.of(20L, 10L)));
        when(roleResourcePermissionMapper.softDeleteBatch(TENANT, List.of(1L, 2L, 3L), AT)).thenReturn(3);

        assertThat(service.softDeleteBatch(TENANT, List.of(1L, 2L, 3L), AT)).isEqualTo(3);

        @SuppressWarnings("unchecked")
        ArgumentCaptor<List<Long>> roles = ArgumentCaptor.forClass(List.class);
        verify(roleGrantVersionMapper).incrementBatch(eq(TENANT), roles.capture(), eq(AT));
        assertThat(roles.getValue()).containsExactly(10L, 20L);
    }

    @Test
    void ownersAreLookedUpBeforeTheRowsAreSoftDeleted() {
        // 行软删后 delete_flag != 0，盘点只能查到空集——盘点晚于软删即静默漏递增（旧实现无盘点）
        when(roleResourcePermissionMapper.selectRoleIdsByPermIds(TENANT, List.of(1L))).thenReturn(Set.of(20L));
        when(roleResourcePermissionMapper.softDeleteBatch(TENANT, List.of(1L), AT)).thenReturn(1);

        service.softDeleteBatch(TENANT, List.of(1L), AT);

        InOrder order = inOrder(roleResourcePermissionMapper, roleGrantVersionMapper);
        order.verify(roleResourcePermissionMapper).selectRoleIdsByPermIds(TENANT, List.of(1L));
        order.verify(roleResourcePermissionMapper).softDeleteBatch(TENANT, List.of(1L), AT);
        order.verify(roleGrantVersionMapper).incrementBatch(eq(TENANT), eq(List.of(20L)), eq(AT));
    }

    @Test
    void alreadyDeletedRowsBumpNoRole() {
        // 幂等重放：入参全是已软删行 → 盘点为空、删除零行，不得产生虚假的版本变更
        when(roleResourcePermissionMapper.selectRoleIdsByPermIds(TENANT, List.of(1L))).thenReturn(Set.of());
        when(roleResourcePermissionMapper.softDeleteBatch(TENANT, List.of(1L), AT)).thenReturn(0);

        assertThat(service.softDeleteBatch(TENANT, List.of(1L), AT)).isZero();

        verify(roleGrantVersionMapper, never()).incrementBatch(any(), any(), any());
    }

    @Test
    void ownerLookupDeletionAndIncrementAllFollowSqlBatches() {
        List<Long> ids = new ArrayList<>();
        for (long id = 1; id <= 1200; id++) {
            ids.add(id);
        }
        // 每批的归属角色 = 该批行 id 自身（不同批不重叠）
        when(roleResourcePermissionMapper.selectRoleIdsByPermIds(eq(TENANT), any())).thenAnswer(invocation -> {
            List<Long> batch = invocation.getArgument(1);
            return new HashSet<>(batch);
        });
        when(roleResourcePermissionMapper.softDeleteBatch(eq(TENANT), any(), eq(AT)))
            .thenAnswer(invocation -> ((List<?>) invocation.getArgument(1)).size());

        assertThat(service.softDeleteBatch(TENANT, ids, AT)).isEqualTo(1200);

        @SuppressWarnings("unchecked")
        ArgumentCaptor<List<Long>> owners = ArgumentCaptor.forClass(List.class);
        verify(roleResourcePermissionMapper, times(3)).selectRoleIdsByPermIds(eq(TENANT), owners.capture());
        assertThat(owners.getAllValues()).allSatisfy(batch -> assertThat(batch).hasSizeLessThanOrEqualTo(500));
        assertThat(owners.getAllValues().stream().flatMap(List::stream)).containsExactlyElementsOf(ids);
        @SuppressWarnings("unchecked")
        ArgumentCaptor<List<Long>> bumped = ArgumentCaptor.forClass(List.class);
        verify(roleGrantVersionMapper, times(3)).incrementBatch(eq(TENANT), bumped.capture(), eq(AT));
        List<Long> flattened = bumped.getAllValues().stream().flatMap(List::stream).toList();
        assertThat(bumped.getAllValues()).allSatisfy(batch -> assertThat(batch).hasSizeLessThanOrEqualTo(500));
        assertThat(flattened).hasSize(1200).isSorted().doesNotHaveDuplicates();
    }

    @Test
    void emptyIdsTouchNeitherTable() {
        assertThat(service.softDeleteBatch(TENANT, List.of(), AT)).isZero();
        assertThat(service.softDeleteBatch(TENANT, null, AT)).isZero();

        verifyNoInteractions(roleResourcePermissionMapper, roleGrantVersionMapper);
    }

    // ---- 资源侧授权回收（资源删除入口与投影实体删除共用）----

    @Test
    void recycleGrantsOnResourcesInventoriesBeforeSoftDeleteAndCoversChildren() {
        when(roleResourcePermissionMapper.selectRoleIdsByResourceIds(TENANT, List.of(900L)))
            .thenReturn(Set.of(20L, 10L));
        when(roleResourcePermissionMapper.selectValidPermIdsByResourceIds(TENANT, List.of(900L)))
            .thenReturn(List.of(1000L));
        when(roleResourcePermissionMapper.selectValidChildPermIdsByDependOnIds(TENANT, List.of(1000L)))
            .thenReturn(List.of(1001L));
        when(roleResourcePermissionMapper.selectConditionIdsByPermIds(TENANT, List.of(1000L, 1001L)))
            .thenReturn(Set.of(77L));
        // 软删时按行反查归属角色并递增版本（子权限行与其父行同属一个角色）
        when(roleResourcePermissionMapper.selectRoleIdsByPermIds(TENANT, List.of(1000L, 1001L)))
            .thenReturn(Set.of(20L, 10L));
        when(roleResourcePermissionMapper.softDeleteBatch(eq(TENANT), eq(List.of(1000L, 1001L)), any())).thenReturn(2);

        RoleResourcePermissionDomainService.GrantRecycleResult recycled =
            service.recycleGrantsOnResources(TENANT, List.of(900L));

        assertThat(recycled.holderRoleIds()).containsExactly(10L, 20L);
        assertThat(recycled.conditionIds()).containsExactly(77L);
        // 盘点（授权行、子权限、行上条件）全部先于软删；软删后递增归属角色的授权版本
        InOrder order = inOrder(roleResourcePermissionMapper, roleGrantVersionMapper);
        order.verify(roleResourcePermissionMapper).selectValidPermIdsByResourceIds(TENANT, List.of(900L));
        order.verify(roleResourcePermissionMapper).selectValidChildPermIdsByDependOnIds(TENANT, List.of(1000L));
        order.verify(roleResourcePermissionMapper).selectConditionIdsByPermIds(TENANT, List.of(1000L, 1001L));
        order.verify(roleResourcePermissionMapper).softDeleteBatch(eq(TENANT), eq(List.of(1000L, 1001L)), any());
        verify(roleGrantVersionMapper).incrementBatch(eq(TENANT), eq(List.of(10L, 20L)), any());
    }

    @Test
    void recycleGrantsOnResourcesRejectsWhenRowsChangeBetweenInventoryAndDelete() {
        when(roleResourcePermissionMapper.selectValidPermIdsByResourceIds(TENANT, List.of(900L)))
            .thenReturn(List.of(1000L, 1001L));
        when(roleResourcePermissionMapper.selectConditionIdsByPermIds(TENANT, List.of(1000L, 1001L)))
            .thenReturn(Set.of());
        // 盘点到 2 行、软删只命中 1 行：行在盘点后被并发改动
        when(roleResourcePermissionMapper.softDeleteBatch(eq(TENANT), eq(List.of(1000L, 1001L)), any())).thenReturn(1);

        assertThatThrownBy(() -> service.recycleGrantsOnResources(TENANT, List.of(900L)))
            .isInstanceOf(BizException.class)
            .extracting(e -> ((BizException) e).getErrorCode())
            .isEqualTo(AccessErrorCode.PERMISSION_NOT_FOUND.getCode());
    }

    @Test
    void recycleGrantsOnResourcesWithoutGrantRowsOnlyReads() {
        when(roleResourcePermissionMapper.selectValidPermIdsByResourceIds(TENANT, List.of(900L))).thenReturn(List.of());

        RoleResourcePermissionDomainService.GrantRecycleResult recycled =
            service.recycleGrantsOnResources(TENANT, List.of(900L));

        assertThat(recycled.holderRoleIds()).isEmpty();
        assertThat(recycled.conditionIds()).isEmpty();
        verify(roleResourcePermissionMapper, never()).selectValidChildPermIdsByDependOnIds(any(), any());
        verify(roleResourcePermissionMapper, never()).softDeleteBatch(any(), any(), any());
        verifyNoInteractions(roleGrantVersionMapper);
        assertThat(service.recycleGrantsOnResources(TENANT, List.of())).isEqualTo(new RoleResourcePermissionDomainService.GrantRecycleResult(Set.of(), Set.of()));
    }
}
