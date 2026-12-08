package cn.ac.fage.accessmesh.access.grant.service.domain.impl;


import cn.ac.fage.accessmesh.access.engine.core.SubjectDomainService;
import cn.ac.fage.accessmesh.access.grant.entity.RoleResourcePermission;
import cn.ac.fage.accessmesh.access.grant.mapper.RoleResourcePermissionMapper;
import cn.ac.fage.accessmesh.access.grant.service.domain.AutoGrantDerivation;
import cn.ac.fage.accessmesh.access.resource.service.domain.DependencyCompilationDomainService;
import cn.ac.fage.accessmesh.access.resource.service.domain.ResourceEntityDomainService;
import cn.ac.fage.accessmesh.access.role.entity.AbstractRole;
import cn.ac.fage.accessmesh.access.rule.service.domain.PermissionConditionDomainService;
import cn.ac.fage.accessmesh.access.type.service.domain.OperationPermissionDomainService;
import tools.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anySet;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * 自动授权物化实现的装载分批回归锁：受影响角色集合与 manifest 条目数无关（一条声明×
 * 一个源资源即可波及全租户持有角色），角色维度的有效角色与授权行装载必须按
 * {@code SqlBatches}（500/批）分批防 IN 参数上限，且合批结果覆盖完整集合、不退化为整批直传。
 * 授权版本联动（T-ACCESS-171）：重算只对 AUTO_DEP 行真实增删的角色递增版本；角色删除通道的
 * 整体回收不递增。
 */
@ExtendWith(MockitoExtension.class)
class AutoGrantMaterializationDomainServiceImplTest {

    private static final Long TENANT = 1L;

    @Mock private RoleResourcePermissionMapper rolePermissionMapper;
    @Mock private AutoGrantDerivation derivation;
    @Mock private DependencyCompilationDomainService compilation;
    @Mock private SubjectDomainService subjectDomainService;
    @Mock private ResourceEntityDomainService resourceEntities;
    @Mock private OperationPermissionDomainService operations;
    @Mock private PermissionConditionDomainService conditionDomainService;
    @Mock private cn.ac.fage.accessmesh.access.grant.service.domain.RoleGrantVersionDomainService roleGrantVersionDomainService;

    private AutoGrantMaterializationDomainServiceImpl service;

    @BeforeEach
    void setUp() {
        service = new AutoGrantMaterializationDomainServiceImpl(rolePermissionMapper, derivation,
            compilation, subjectDomainService, resourceEntities, operations,
            conditionDomainService, roleGrantVersionDomainService);
    }

    @Test
    void shouldLoadRoleDimensionInSqlBatches() {
        List<Long> roleIds = new ArrayList<>();
        for (long id = 1; id <= 1200; id++) {
            roleIds.add(id);
        }
        when(subjectDomainService.selectValidRolesByIds(eq(TENANT), anySet())).thenAnswer(invocation -> {
            Set<Long> requested = invocation.getArgument(1);
            return requested.stream().map(AutoGrantMaterializationDomainServiceImplTest::role).toList();
        });
        when(rolePermissionMapper.selectValidByRoleIds(eq(TENANT), anySet())).thenReturn(List.of());
        when(derivation.derive(any(), any(), any()))
            .thenReturn(new AutoGrantDerivation.Result(List.of(), Map.of()));

        assertThat(service.recompute(TENANT, roleIds, null)).isEmpty();

        // 图索引跨全部角色只构建一次（多角色共享 PreparedGraph，不逐角色重建）
        verify(derivation, times(1)).prepareGraph(any(), any());

        @SuppressWarnings("unchecked")
        ArgumentCaptor<Set<Long>> validCaptor = ArgumentCaptor.forClass(Set.class);
        @SuppressWarnings("unchecked")
        ArgumentCaptor<Set<Long>> rowsCaptor = ArgumentCaptor.forClass(Set.class);
        verify(subjectDomainService, times(3)).selectValidRolesByIds(eq(TENANT), validCaptor.capture());
        verify(rolePermissionMapper, times(3)).selectValidByRoleIds(eq(TENANT), rowsCaptor.capture());
        assertThat(validCaptor.getAllValues())
            .allSatisfy(batch -> assertThat(batch).hasSizeLessThanOrEqualTo(500));
        assertThat(rowsCaptor.getAllValues())
            .allSatisfy(batch -> assertThat(batch).hasSizeLessThanOrEqualTo(500));
        assertThat(validCaptor.getAllValues().stream().flatMap(Set::stream))
            .containsExactlyInAnyOrderElementsOf(roleIds);
        assertThat(rowsCaptor.getAllValues().stream().flatMap(Set::stream))
            .containsExactlyInAnyOrderElementsOf(roleIds);
    }

    @Test
    void shouldBumpGrantVersionOnlyForRolesWhoseAutoDepRowsChanged() {
        // 角色 1 仅持 MANUAL 种子且推导结果无增删；角色 2 持一条不再被推导的 AUTO_DEP 行，同事务回收
        when(subjectDomainService.selectValidRolesByIds(eq(TENANT), anySet())).thenAnswer(invocation -> {
            Set<Long> requested = invocation.getArgument(1);
            return requested.stream().map(AutoGrantMaterializationDomainServiceImplTest::role).toList();
        });
        when(rolePermissionMapper.selectValidByRoleIds(eq(TENANT), anySet()))
            .thenReturn(List.of(row(101L, 1L, "MANUAL"), row(202L, 2L, "AUTO_DEP")));
        when(rolePermissionMapper.softDeleteBatch(eq(TENANT), anyList(), any())).thenReturn(1);
        when(derivation.derive(any(), any(), any()))
            .thenReturn(new AutoGrantDerivation.Result(List.of(), Map.of()));

        assertThat(service.recompute(TENANT, Set.of(1L, 2L), Set.of())).containsExactly(2L);

        verify(roleGrantVersionDomainService).incrementAll(TENANT, Set.of(2L));
    }

    @Test
    void shouldNotBumpGrantVersionWhenNoGrantRowChanges() {
        // 授权行零增删（无 diff）时版本不动：版本只随真实授权变更前进，避免无谓的授权页冲突
        when(subjectDomainService.selectValidRolesByIds(eq(TENANT), anySet())).thenAnswer(invocation -> {
            Set<Long> requested = invocation.getArgument(1);
            return requested.stream().map(AutoGrantMaterializationDomainServiceImplTest::role).toList();
        });
        when(rolePermissionMapper.selectValidByRoleIds(eq(TENANT), anySet()))
            .thenReturn(List.of(row(101L, 1L, "MANUAL")));
        when(derivation.derive(any(), any(), any()))
            .thenReturn(new AutoGrantDerivation.Result(List.of(), Map.of()));

        assertThat(service.recompute(TENANT, Set.of(1L), Set.of())).isEmpty();

        verifyNoInteractions(roleGrantVersionDomainService);
    }

    @Test
    void shouldNotBumpGrantVersionWhenRecyclingGrantsOfDeletedRoles() {
        // recycleRoleGrants 只服务角色删除通道（角色已软删）：无授权页可打开，递增没有读者
        when(rolePermissionMapper.selectValidByRoleIds(eq(TENANT), anySet()))
            .thenReturn(List.of(row(202L, 9L, "AUTO_DEP")));
        when(rolePermissionMapper.softDeleteBatch(eq(TENANT), anyList(), any())).thenReturn(1);

        service.recycleRoleGrants(TENANT, Set.of(9L));

        verifyNoInteractions(roleGrantVersionDomainService);
    }

    private static RoleResourcePermission row(long id, long roleId, String grantSource) {
        RoleResourcePermission row = new RoleResourcePermission();
        row.setId(id);
        row.setTenantId(TENANT);
        row.setAbstractRoleId(roleId);
        row.setResourceEntityId(id * 100);
        row.setGrantedBits(2L);
        row.setResourceType(30);
        row.setScopeAll(false);
        row.setGrantSource(grantSource);
        return row;
    }

    private static AbstractRole role(long id) {
        AbstractRole role = new AbstractRole();
        role.setId(id);
        role.setTenantId(TENANT);
        return role;
    }
}
