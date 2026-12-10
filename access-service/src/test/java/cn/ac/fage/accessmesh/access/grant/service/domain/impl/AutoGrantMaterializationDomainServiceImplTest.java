package cn.ac.fage.accessmesh.access.grant.service.domain.impl;


import cn.ac.fage.accessmesh.access.engine.core.SubjectDomainService;
import cn.ac.fage.accessmesh.access.grant.entity.RoleResourcePermission;
import cn.ac.fage.accessmesh.access.grant.mapper.RoleResourcePermissionMapper;
import cn.ac.fage.accessmesh.access.grant.service.domain.AutoGrantDerivation;
import cn.ac.fage.accessmesh.access.resource.service.domain.DependencyCompilationDomainService;
import cn.ac.fage.accessmesh.access.resource.service.domain.DependencyCompiler;
import cn.ac.fage.accessmesh.access.resource.service.domain.ResourceEntityDomainService;
import cn.ac.fage.accessmesh.access.resource.entity.ResourceEntity;
import cn.ac.fage.accessmesh.access.role.entity.AbstractRole;
import cn.ac.fage.accessmesh.access.type.service.domain.OperationPermissionDomainService;
import tools.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anySet;
import static org.mockito.Mockito.atLeastOnce;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * 自动授权物化实现的装载分批回归锁：受影响角色集合与 manifest 条目数无关（一条声明×
 * 一个源资源即可波及全租户持有角色），角色维度的有效角色与授权行装载必须按
 * {@code SqlBatches}（500/批）分批防 IN 参数上限，且合批结果覆盖完整集合、不退化为整批直传。
 * 授权版本联动（T-ACCESS-171）：重算只对 AUTO_DEP 行真实增删的角色递增版本；角色删除通道的
 * 整体回收不递增。
 * 资源启停触发面（T-ACCESS-172）：重算角色集 = 本资源持有者 ∪ 全部上游资源持有者，上游角色反查
 * 同样按 {@code SqlBatches} 分批。
 * 内联条件随授权行存储（T-ACCESS-175）：带内联条件的种子推导出的 AUTO_DEP 行复制规范化表达式、
 * 哈希与可下推标记；授权行删除不再有孤儿条件回收。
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
    @Mock private cn.ac.fage.accessmesh.access.grant.service.domain.RoleGrantVersionDomainService roleGrantVersionDomainService;

    private AutoGrantMaterializationDomainServiceImpl service;

    /** 状态触发面用例中 {@code selectRoleIdsByResourceIds} 每批请求的资源集合（按调用序）。 */
    private final List<List<Long>> requestedResourceBatches = new ArrayList<>();

    @BeforeEach
    void setUp() {
        service = new AutoGrantMaterializationDomainServiceImpl(rolePermissionMapper, derivation,
            compilation, subjectDomainService, resourceEntities, operations, roleGrantVersionDomainService);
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

        assertThat(service.recompute(TENANT, roleIds)).isEmpty();

        // 图索引跨全部角色只构建一次（多角色共享 PreparedGraph，不逐角色重建）
        verify(derivation, times(1)).prepareGraph(any(), any(), any());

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

        assertThat(service.recompute(TENANT, Set.of(1L, 2L))).containsExactly(2L);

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

        assertThat(service.recompute(TENANT, Set.of(1L))).isEmpty();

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

    @Test
    void derivedRowMustCarrySeedInlineConditionVerbatim() {
        // 种子行带内联条件：推导出的 AUTO_DEP 行复制规范化表达式/哈希/可下推标记（内联条件随行存储，
        // 没有可引用的条件行）；公共条件仍按 conditionId 直传
        String hash = "a".repeat(64);
        RoleResourcePermission inlineSeed = row(101L, 1L, "MANUAL");
        inlineSeed.setInlineCondition("request.hour >= 9");
        inlineSeed.setInlineConditionHash(hash);
        inlineSeed.setInlineGatewayEvaluable(true);
        RoleResourcePermission publicSeed = row(102L, 1L, "MANUAL");
        publicSeed.setConditionId(77L);
        stubRecomputeWithSeedRows(List.of(inlineSeed, publicSeed));
        when(derivation.derive(any(), any(), any())).thenReturn(new AutoGrantDerivation.Result(List.of(
            new AutoGrantDerivation.Fact(200L, 11L, null, hash),
            new AutoGrantDerivation.Fact(200L, 11L, 77L, null)), Map.of()));

        assertThat(service.recompute(TENANT, Set.of(1L))).containsExactly(1L);

        List<RoleResourcePermission> inserted = insertedRows();
        assertThat(inserted).hasSize(2);
        RoleResourcePermission inline = inserted.stream()
            .filter(row -> row.getInlineConditionHash() != null).findFirst().orElseThrow();
        assertThat(inline.getInlineCondition()).isEqualTo("request.hour >= 9");
        assertThat(inline.getInlineConditionHash()).isEqualTo(hash);
        assertThat(inline.getInlineGatewayEvaluable()).isTrue();
        assertThat(inline.getConditionId()).isNull();
        assertThat(inline.getGrantSource()).isEqualTo("AUTO_DEP");
        RoleResourcePermission publicCondition = inserted.stream()
            .filter(row -> row.getConditionId() != null).findFirst().orElseThrow();
        assertThat(publicCondition.getConditionId()).isEqualTo(77L);
        assertThat(publicCondition.getInlineCondition()).isNull();
        assertThat(publicCondition.getInlineConditionHash()).isNull();
        assertThat(publicCondition.getInlineGatewayEvaluable()).isNull();
    }

    @Test
    void derivedFactWithUnknownInlineHash_mustNotBePersisted() {
        // 防御面：推导事实的内联哈希在已装载行里找不到定义 → 写不出满足三列同步 CHECK 的行，跳过不落库
        String known = "a".repeat(64);
        RoleResourcePermission seed = row(101L, 1L, "MANUAL");
        seed.setInlineCondition("request.hour >= 9");
        seed.setInlineConditionHash(known);
        seed.setInlineGatewayEvaluable(true);
        stubRecomputeWithSeedRows(List.of(seed));
        when(derivation.derive(any(), any(), any())).thenReturn(new AutoGrantDerivation.Result(
            List.of(new AutoGrantDerivation.Fact(200L, 11L, null, "b".repeat(64))), Map.of()));

        assertThat(service.recompute(TENANT, Set.of(1L))).isEmpty();

        verify(rolePermissionMapper, never()).insertBatch(anyList());
        verifyNoInteractions(roleGrantVersionDomainService);
    }

    @Test
    void recyclingGrantsOfDeletedRoles_mustOnlySoftDeleteRows() {
        // 角色删除级联：全部有效授权行（含带内联条件的行）一次软删，不再有条件行回收
        RoleResourcePermission inline = row(101L, 9L, "MANUAL");
        inline.setInlineCondition("request.hour >= 9");
        inline.setInlineConditionHash("a".repeat(64));
        inline.setInlineGatewayEvaluable(true);
        when(rolePermissionMapper.selectValidByRoleIds(eq(TENANT), anySet()))
            .thenReturn(List.of(inline, row(202L, 9L, "AUTO_DEP")));
        when(rolePermissionMapper.softDeleteBatch(eq(TENANT), anyList(), any())).thenReturn(2);

        service.recycleRoleGrants(TENANT, Set.of(9L));

        ArgumentCaptor<List<Long>> captor = ArgumentCaptor.forClass(List.class);
        verify(rolePermissionMapper).softDeleteBatch(eq(TENANT), captor.capture(), any());
        assertThat(captor.getValue()).containsExactlyInAnyOrder(101L, 202L);
    }

    @Test
    void shouldRecomputeHoldersOfChangedResourceAndOfEveryUpstreamResource_onStatusChange() {
        // 编译图 1 → 2 → 10；50 → 60 与 10 无关（不属上游）
        when(compilation.loadCompiledEdges(TENANT)).thenReturn(List.of(
            edge(1L, 2L), edge(2L, 10L), edge(50L, 60L)));
        // 10 的持有角色：1；上游 2 的持有角色：1、2；上游 1 的持有角色：3
        holders(Map.of(10L, Set.of(1L), 2L, Set.of(1L, 2L), 1L, Set.of(3L)));
        stubEmptyRecompute();

        assertThat(service.recomputeForResourceStatusChange(TENANT, Set.of(10L))).isEmpty();

        // 重算角色集 = 本资源持有者 ∪ 全部上游（传递）持有者；同时持有两侧授权行的角色只重算一次
        assertThat(requestedRoles()).containsExactlyInAnyOrder(1L, 2L, 3L);
        assertThat(requestedResources()).containsExactlyInAnyOrder(10L, 2L, 1L);
    }

    @Test
    void shouldStillRecomputeUpstreamHolders_whenChangedResourceHasNoGrantRows() {
        // 停用期间上游角色的推导事实不在本资源上（暂停节点不接收事实）：恢复传播时本资源上可能没有授权行
        when(compilation.loadCompiledEdges(TENANT)).thenReturn(List.of(edge(2L, 10L)));
        holders(Map.of(2L, Set.of(2L)));
        stubEmptyRecompute();

        assertThat(service.recomputeForResourceStatusChange(TENANT, Set.of(10L))).isEmpty();

        assertThat(requestedRoles()).containsExactly(2L);
    }

    @Test
    void shouldRecomputeOnlyHoldersOfChangedResource_whenItHasNoUpstream() {
        // 10 只有出边：下游资源的持有角色不受启停影响，不参与重算
        when(compilation.loadCompiledEdges(TENANT)).thenReturn(List.of(edge(10L, 20L), edge(50L, 60L)));
        holders(Map.of(10L, Set.of(7L), 20L, Set.of(9L)));
        stubEmptyRecompute();

        assertThat(service.recomputeForResourceStatusChange(TENANT, Set.of(10L))).isEmpty();

        assertThat(requestedRoles()).containsExactly(7L);
    }

    @Test
    void shouldLookUpUpstreamHoldersInSqlBatches_onStatusChange() {
        // 1200 个上游资源（1000~2199）直接指向 10：角色反查按 SqlBatches（500/批）分批，合批覆盖完整上游集合
        List<DependencyCompiler.Edge> edges = new ArrayList<>();
        Map<Long, Set<Long>> holdersByResource = new HashMap<>();
        for (long id = 1000; id <= 2199; id++) {
            edges.add(edge(id, 10L));
            holdersByResource.put(id, Set.of(1L));
        }
        when(compilation.loadCompiledEdges(TENANT)).thenReturn(edges);
        holders(holdersByResource);
        stubEmptyRecompute();

        assertThat(service.recomputeForResourceStatusChange(TENANT, Set.of(10L))).isEmpty();

        // 首批 = 本资源自身，其后 3 批 = 1200 个上游资源
        List<List<Long>> batches = requestedResourceBatches();
        assertThat(batches).hasSize(4);
        assertThat(batches.get(0)).containsExactly(10L);
        assertThat(batches.subList(1, batches.size())).allSatisfy(batch -> assertThat(batch).hasSizeLessThanOrEqualTo(500));
        assertThat(batches.stream().flatMap(List::stream))
            .containsExactlyInAnyOrderElementsOf(
                java.util.stream.Stream.concat(java.util.stream.Stream.of(10L),
                    java.util.stream.LongStream.rangeClosed(1000, 2199).boxed()).toList());
        assertThat(requestedRoles()).containsExactly(1L);
    }

    @Test
    void shouldSkipRoleLookup_whenChangedResourceIsNotTouchedByTheCompiledGraph() {
        // 管理面资源不能产生合法声明：启停不触及任何编译边，不做角色反查与重算
        when(compilation.loadCompiledEdges(TENANT)).thenReturn(List.of(edge(50L, 60L)));

        assertThat(service.recomputeForResourceStatusChange(TENANT, Set.of(10L))).isEmpty();

        verifyNoInteractions(rolePermissionMapper, subjectDomainService, derivation);
    }

    @Test
    void shouldSkipGraphLoadingAndRoleLookup_whenNoResourceStatusChanged() {
        assertThat(service.recomputeForResourceStatusChange(TENANT, List.of())).isEmpty();
        assertThat(service.recomputeForResourceStatusChange(TENANT, null)).isEmpty();

        verifyNoInteractions(compilation, rolePermissionMapper, subjectDomainService, derivation);
    }

    /** 重算主体：角色 1 有效，授权行为给定行集，目标资源 200 类型 30 且启用。 */
    private void stubRecomputeWithSeedRows(List<RoleResourcePermission> rows) {
        when(subjectDomainService.selectValidRolesByIds(eq(TENANT), anySet())).thenReturn(List.of(role(1L)));
        when(rolePermissionMapper.selectValidByRoleIds(eq(TENANT), anySet())).thenReturn(rows);
        // 不落任何行的用例（防御面）不会走到插入：共享夹具桩放宽严格度
        org.mockito.Mockito.lenient().when(rolePermissionMapper.insertBatch(anyList()))
            .thenAnswer(invocation -> ((List<?>) invocation.getArgument(0)).size());
        ResourceEntity target = new ResourceEntity();
        target.setId(200L);
        target.setResourceType(30);
        target.setStatus(1);
        when(resourceEntities.selectValidByIds(eq(TENANT), anySet())).thenReturn(List.of(target));
    }

    @SuppressWarnings("unchecked")
    private List<RoleResourcePermission> insertedRows() {
        ArgumentCaptor<List<RoleResourcePermission>> captor = ArgumentCaptor.forClass(List.class);
        verify(rolePermissionMapper).insertBatch(captor.capture());
        return captor.getValue();
    }

    private static DependencyCompiler.Edge edge(long sourceId, long targetId) {
        return new DependencyCompiler.Edge(sourceId, targetId, 101L, 102L);
    }

    /** 按批内资源并集返回持有角色（无持有角色的资源不产生条目），并记录每批请求的资源。 */
    private void holders(Map<Long, Set<Long>> holdersByResource) {
        when(rolePermissionMapper.selectRoleIdsByResourceIds(eq(TENANT), anyList())).thenAnswer(invocation -> {
            List<Long> batch = invocation.getArgument(1);
            requestedResourceBatches.add(new ArrayList<>(batch));
            Set<Long> result = new java.util.LinkedHashSet<>();
            for (Long resourceId : batch) {
                result.addAll(holdersByResource.getOrDefault(resourceId, Set.of()));
            }
            return result;
        });
    }

    /** 重算主体：有效角色按请求集合原样返回，授权行为空且推导无增删。 */
    private void stubEmptyRecompute() {
        when(subjectDomainService.selectValidRolesByIds(eq(TENANT), anySet())).thenAnswer(invocation -> {
            Set<Long> requested = invocation.getArgument(1);
            return requested.stream().map(AutoGrantMaterializationDomainServiceImplTest::role).toList();
        });
        when(derivation.derive(any(), any(), any()))
            .thenReturn(new AutoGrantDerivation.Result(List.of(), Map.of()));
    }

    private Set<Long> requestedRoles() {
        @SuppressWarnings("unchecked")
        ArgumentCaptor<Set<Long>> captor = ArgumentCaptor.forClass(Set.class);
        verify(subjectDomainService).selectValidRolesByIds(eq(TENANT), captor.capture());
        return captor.getValue();
    }

    private List<Long> requestedResources() {
        return requestedResourceBatches().stream().flatMap(List::stream).distinct().toList();
    }

    private List<List<Long>> requestedResourceBatches() {
        @SuppressWarnings("unchecked")
        ArgumentCaptor<List<Long>> captor = ArgumentCaptor.forClass(List.class);
        verify(rolePermissionMapper, atLeastOnce())
            .selectRoleIdsByResourceIds(eq(TENANT), captor.capture());
        return captor.getAllValues();
    }

    private static RoleResourcePermission row(long id, long roleId, String grantSource) {
        RoleResourcePermission row = new RoleResourcePermission();
        row.setId(id);
        row.setTenantId(TENANT);
        row.setAbstractRoleId(roleId);
        row.setResourceEntityId(id * 100);
        row.setOperationPermissionId(2L);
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
