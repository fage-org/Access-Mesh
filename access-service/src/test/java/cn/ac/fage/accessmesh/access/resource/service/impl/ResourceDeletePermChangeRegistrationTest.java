package cn.ac.fage.accessmesh.access.resource.service.impl;

import cn.ac.fage.accessmesh.access.engine.constant.OperationCode;
import cn.ac.fage.accessmesh.access.engine.core.TypeResolutionService;
import cn.ac.fage.accessmesh.access.engine.query.QueryGate;
import cn.ac.fage.accessmesh.access.domain.service.domain.DomainClassifyService;
import cn.ac.fage.accessmesh.access.infrastructure.TreeWriteLockSupport;
import cn.ac.fage.accessmesh.access.infrastructure.dto.BatchDeleteResp;
import cn.ac.fage.accessmesh.access.resource.entity.ResourceEntity;
import cn.ac.fage.accessmesh.access.resource.mapper.ResourceApiMappingMapper;
import cn.ac.fage.accessmesh.access.resource.mapper.ResourceEntityMapper;
import cn.ac.fage.accessmesh.access.resource.service.domain.ResourceDeletionDomainService;
import cn.ac.fage.accessmesh.access.resource.service.domain.ResourceEntityDomainService;
import cn.ac.fage.accessmesh.access.type.enums.ResourceTypeCode;
import cn.ac.fage.accessmesh.access.type.service.domain.ResourceTypeOwnershipGuard;
import cn.ac.fage.accessmesh.common.exception.BizException;
import cn.ac.fage.accessmesh.perm.common.dto.req.ResourceKeyReq;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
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
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anySet;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * 管理面资源删除入口的委托契约（T-ACCESS-171，重构方案 §5.1）。
 * <p>
 * 授权行/子权限/内联条件回收、关系行清理、依赖收缩、AUTO_DEP 重算、授权版本递增与角色/路由失效
 * 登记已随统一资源删除入口收入领域层（见 {@code ResourceDeletionDomainServiceImplTest}）。本类
 * 锁定应用服务一侧：取锁 → 波及集展开 → SYNC 类型守卫对全集判定 → 统一入口执行一次（拿的是
 * 全集），响应按入口返回的已删集合分类。
 * </p>
 */
@ExtendWith(MockitoExtension.class)
class ResourceDeletePermChangeRegistrationTest {

    private static final ResourceKeyReq KEY = new ResourceKeyReq("MENU", "x", null);

    @Mock private ResourceEntityMapper resourceEntityMapper;
    @Mock private ResourceApiMappingMapper apiMappingMapper;
    @Mock private ResourceEntityDomainService resourceEntityDomainService;
    @Mock private TypeResolutionService typeResolutionService;
    @Mock private DomainClassifyService domainClassifyService;
    @Mock private QueryGate engine;
    @Mock private ResourceTypeOwnershipGuard resourceTypeOwnershipGuard;
    @Mock private TreeWriteLockSupport treeWriteLockSupport;
    @Mock private ResourceDeletionDomainService resourceDeletion;

    private ResourceManageAppServiceImpl service;

    @BeforeEach
    void setUp() {
        service = new ResourceManageAppServiceImpl(
            resourceEntityMapper, apiMappingMapper,
            org.mockito.Mockito.mock(cn.ac.fage.accessmesh.access.resource.mapper.ServiceConfigMapper.class),
            resourceEntityDomainService,
            typeResolutionService, domainClassifyService, engine,
            resourceTypeOwnershipGuard,
            treeWriteLockSupport,
            org.mockito.Mockito.mock(cn.ac.fage.accessmesh.access.resource.service.domain.ApiMappingWriteDomainService.class),
            org.mockito.Mockito.mock(cn.ac.fage.accessmesh.access.type.service.domain.OperationPermissionDomainService.class),
            org.mockito.Mockito.mock(cn.ac.fage.accessmesh.access.resource.service.domain.ResourceAssociationDomainService.class),
            org.mockito.Mockito.mock(cn.ac.fage.accessmesh.access.grant.service.domain.PermissionGrantPlanDomainService.class),
            resourceDeletion);
    }

    /** 业务键 MENU:x 定位到资源 10；统一入口把后代 11 并入波及集。 */
    private void stubRootWithExpandedDescendant() {
        ResourceEntity root = new ResourceEntity();
        root.setId(10L);
        root.setResourceType(1);
        root.setCode("x");
        root.setCodeType("default");
        ResourceEntity child = new ResourceEntity();
        child.setId(11L);
        child.setResourceType(1);
        when(typeResolutionService.batchResolveTypeValues(1L, "resource_type", Set.of("MENU")))
            .thenReturn(Map.of("MENU", 1));
        when(resourceEntityMapper.selectByTypesAndCodesAndCodeTypes(eq(1L), eq(Set.of(1)), anySet(), anySet()))
            .thenReturn(List.of(root));
        when(engine.getDeniedEntityIds(1L, 99L, ResourceTypeCode.RESOURCE, Set.of(10L), OperationCode.MANAGE))
            .thenReturn(Set.of());
        when(resourceDeletion.expandDeletionScope(1L, Set.of(10L))).thenReturn(Set.of(10L, 11L));
        when(resourceEntityDomainService.batchSelectByIdsMap(1L, Set.of(10L, 11L)))
            .thenReturn(Map.of(10L, root, 11L, child));
    }

    @Test
    @DisplayName("取锁 → 展开波及集 → 守卫对全集判定 → 统一入口执行一次；响应按入口返回的已删集合分类")
    void delegatesExpandedScopeToUnifiedDeletionEntry() {
        stubRootWithExpandedDescendant();
        when(resourceDeletion.deleteResources(1L, Set.of(10L, 11L), 99L)).thenReturn(Set.of(10L, 11L));

        BatchDeleteResp<ResourceKeyReq> resp = service.deleteResources(1L, List.of(KEY), 99L);

        InOrder order = inOrder(treeWriteLockSupport, resourceDeletion, resourceTypeOwnershipGuard);
        order.verify(treeWriteLockSupport).lockTreeWrites(1L,
            TreeWriteLockSupport.TreeLockTarget.RESOURCE_ENTITY);
        order.verify(resourceDeletion).expandDeletionScope(1L, Set.of(10L));
        order.verify(resourceTypeOwnershipGuard).rejectIfAnySyncManagedByValues(1L, Set.of(1));
        order.verify(resourceDeletion).deleteResources(1L, Set.of(10L, 11L), 99L);
        // 响应回的是归一化后的业务键（codeType 空白 → default）
        assertThat(resp.deleted()).isEqualTo(List.of(new ResourceKeyReq("MENU", "x", "default")));
        assertThat(resp.denied()).isEmpty();
        assertThat(resp.notFound()).isEmpty();
        // 资源行软删只经统一入口：应用服务不再直写资源领域服务
        verify(resourceEntityDomainService, never()).softDeleteBatch(anyLong(), anyList(), any());
    }

    @Test
    @DisplayName("SYNC 类型守卫对展开后的全集拒绝时不进入统一删除入口")
    void guardRejectionStopsBeforeDeletionEntry() {
        stubRootWithExpandedDescendant();
        org.mockito.Mockito.doThrow(new BizException(20055, "资源由外部来源维护，请到来源系统操作"))
            .when(resourceTypeOwnershipGuard).rejectIfAnySyncManagedByValues(1L, Set.of(1));

        assertThatThrownBy(() -> service.deleteResources(1L, List.of(KEY), 99L))
            .isInstanceOf(BizException.class)
            .extracting(e -> ((BizException) e).getErrorCode())
            .isEqualTo(20055);

        verify(resourceDeletion, never()).deleteResources(anyLong(), anySet(), any());
    }
}
