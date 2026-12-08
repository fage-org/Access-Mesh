package cn.ac.fage.accessmesh.access.engine.query;

import cn.ac.fage.accessmesh.access.engine.core.TypeResolutionService;
import cn.ac.fage.accessmesh.access.engine.util.RolePermEntryMapper;
import cn.ac.fage.accessmesh.access.engine.vo.RolePermEntry;
import cn.ac.fage.accessmesh.access.grant.entity.RoleResourcePermission;
import cn.ac.fage.accessmesh.access.grant.mapper.RoleResourcePermissionMapper;
import cn.ac.fage.accessmesh.access.infrastructure.cache.AccessCacheCatalog;
import cn.ac.fage.accessmesh.access.resource.service.domain.ResourceEntityDomainService;
import cn.ac.fage.accessmesh.access.resource.dto.req.ResourceResolveRequest;
import cn.ac.fage.accessmesh.access.resource.entity.ResourceEntity;
import cn.ac.fage.accessmesh.access.role.mapper.AbstractRoleMapper;
import cn.ac.fage.accessmesh.access.type.entity.OperationPermission;
import cn.ac.fage.accessmesh.access.type.service.domain.OperationPermissionDomainService;
import cn.ac.fage.accessmesh.common.cache.CacheReadToken;
import cn.ac.fage.accessmesh.common.cache.CacheService;
import cn.ac.fage.accessmesh.common.cache.CacheProperties;
import cn.ac.fage.accessmesh.common.cache.DefaultCacheService;
import cn.ac.fage.accessmesh.common.cache.spi.DistributedCacheStore;
import org.junit.jupiter.api.Test;

import java.time.Clock;
import java.time.Duration;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicLong;
import java.util.stream.Collectors;
import java.util.stream.IntStream;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

/** I02～I06 读取部件验收；execute 接线验收归 085/087。操作目录以操作 ID + 蕴含边闭包表达（T-ACCESS-172）。 */
class QueryReadSupportTest {
    private final TypeResolutionService types = mock(TypeResolutionService.class);
    private final OperationPermissionDomainService operations = mock(OperationPermissionDomainService.class);
    private final ResourceEntityDomainService resources = mock(ResourceEntityDomainService.class);
    private final AbstractRoleMapper roles = mock(AbstractRoleMapper.class);
    private final RoleResourcePermissionMapper grants = mock(RoleResourcePermissionMapper.class);
    private final CacheService cache = mock(CacheService.class);
    private final QueryReadSupport reads = new QueryReadSupport(types, operations, resources, roles, grants, cache,
        new RolePermEntryMapper(), org.mockito.Mockito.mock(cn.ac.fage.accessmesh.access.resource.service.domain.ResourceAssociationDomainService.class));

    static RunState run(ListGrantRead source) {
        return new RunState(new QueryRequest(1L, new Roles(Set.of(10L)), CallerContext.of(null),
            new ReadOptions(source), List.of()), Clock.systemUTC());
    }

    static OperationPermission operation(long id, int type, String code) {
        OperationPermission row = new OperationPermission();
        row.setId(id); row.setTenantId(1L); row.setResourceType(type); row.setCode(code);
        row.setName(code);
        return row;
    }

    /** 由操作行与其直接覆盖的操作构造类型目录（模拟目录读取的返回值）。 */
    static Map<Integer, OperationCatalog> catalogs(OperationPermission... rows) {
        return OperationCatalog.byType(java.util.Arrays.stream(rows)
            .map(row -> OperationDefinition.of(row, Set.of())).toList());
    }

    /** scopeAll 授权行：REPORT:VIEW（操作 11）。 */
    static RoleResourcePermission grant(long id, long role) {
        RoleResourcePermission row = new RoleResourcePermission();
        row.setId(id); row.setTenantId(1L); row.setAbstractRoleId(role); row.setResourceType(1);
        row.setOperationPermissionId(CatalogFixture.REPORT_VIEW); row.setScopeAll(true); row.setCanGrant(false);
        row.setGrantSource("MANUAL");
        return row;
    }

    @Test
    void should_readTwentyTypesTogetherAndRememberEmptyBuckets_whenFreshDefinitionsRequested() {
        Set<Integer> requested = IntStream.rangeClosed(1, 20).boxed().collect(Collectors.toSet());
        when(operations.selectCatalogsByResourceTypes(1L, requested)).thenReturn(catalogs(operation(11, 1, "VIEW")));
        RunState run = run(ListGrantRead.DATABASE);
        assertThat(reads.freshOperations(run, requested)).hasSize(20).containsEntry(20, List.of());
        assertThat(reads.freshOperations(run, Set.of(1, 20)).get(1)).extracting(OperationDefinition::id).containsExactly(11L);
        verify(operations, times(1)).selectCatalogsByResourceTypes(anyLong(), anySet());
    }

    /** 蕴含边闭包随目录装载：持有 UPDATE（经 VIEW 蕴含边）能命中 VIEW，反向命中集合含目标自身。 */
    @Test
    void should_exposeTransitiveCoverage_whenCatalogCarriesImplicationEdges() {
        when(operations.selectCatalogsByResourceTypes(1L, Set.of(1))).thenReturn(CatalogFixture.ofDefinitions(
            CatalogFixture.definition(11, 1, "VIEW"), CatalogFixture.definition(12, 1, "UPDATE", 11L),
            CatalogFixture.definition(13, 1, "MANAGE", 12L)));
        RunState run = run(ListGrantRead.DATABASE);
        OperationCatalog catalog = reads.catalogs(run, Set.of(1)).get(1);
        assertThat(catalog.covering(11L)).containsExactlyInAnyOrder(11L, 12L, 13L);
        assertThat(catalog.covers(13L, 11L)).isTrue();
        assertThat(catalog.covers(11L, 13L)).isFalse();
        // 同请求同类型只读一次
        reads.catalogs(run, Set.of(1));
        verify(operations, times(1)).selectCatalogsByResourceTypes(1L, Set.of(1));
    }

    @Test
    void should_skipAllOutputReads_whenMinimalOutputIncludesUnusedExtraKeys() {
        OutputSpec output = new OutputSpec(FactDetail.NONE, false, false, false, PresentationExpansion.NONE,
            Set.of(new TypeOperation("REPORT", "VIEW")), false);
        assertThat(reads.outputOperations(run(ListGrantRead.DATABASE), output, Set.of(1))).isEmpty();
        assertThat(reads.resourceDescriptions(run(ListGrantRead.DATABASE), output, Set.of(100L))).isEmpty();
        assertThat(reads.roleDescriptions(run(ListGrantRead.DATABASE), output, Set.of(10L))).isEmpty();
        verifyNoInteractions(types, operations, resources, roles, grants, cache);
    }

    @Test
    void should_loadExtraTargetDefinition_whenNoGrantsOfThatTypeExist() {
        when(types.batchResolveTypeValues(1L, "resource_type", Set.of("REPORT"))).thenReturn(Map.of("REPORT", 1));
        when(operations.selectCatalogsByResourceTypes(1L, Set.of(1))).thenReturn(catalogs(operation(11, 1, "VIEW")));
        OutputSpec output = new OutputSpec(FactDetail.KEPT, false, true, false, PresentationExpansion.NONE,
            Set.of(new TypeOperation("REPORT", "VIEW")), false);
        assertThat(reads.outputOperations(run(ListGrantRead.DATABASE), output, Set.of()).get(1))
            .extracting(OperationDefinition::code).containsExactly("VIEW");
        verifyNoInteractions(grants);
    }

    @Test
    void should_rememberMissingTypeAndOperation_whenRepeatedInOneRun() {
        RunState run = run(ListGrantRead.DATABASE);
        when(types.batchResolveTypeValues(1L, "resource_type", Set.of("REPORT", "MISSING"))).thenReturn(Map.of("REPORT", 1));
        Set<TypeOperation> keys = Set.of(new TypeOperation("REPORT", "MISSING"), new TypeOperation("MISSING", "VIEW"));
        assertThat(reads.resolveOperations(run, keys)).isEmpty();
        assertThat(reads.resolveOperations(run, keys)).isEmpty();
        verify(types, times(1)).batchResolveTypeValues(anyLong(), anyString(), anySet());
        verify(operations, times(1)).selectCatalogsByResourceTypes(1L, Set.of(1));
    }

    /** T-PERM-113：操作目录只走请求内新鲜装载——快照与源行隔离、新请求重新装载、对缓存零调用。 */
    @Test
    void should_snapshotDefinitionsPerRun_withoutCacheInteraction() {
        OperationPermission row = operation(11, 1, "VIEW");
        when(operations.selectCatalogsByResourceTypes(1L, Set.of(1))).thenAnswer(invocation -> catalogs(row));
        RunState run = run(ListGrantRead.DATABASE);
        assertThat(reads.freshOperations(run, Set.of(1)).get(1).getFirst().name()).isEqualTo("VIEW");
        row.setName("renamed after load");
        // 请求内快照与源行隔离：装载后的行突变不污染本请求既有记忆
        assertThat(reads.freshOperations(run, Set.of(1)).get(1).getFirst().name()).isEqualTo("VIEW");
        // 新请求重新装载，按当前库值
        assertThat(reads.freshOperations(run(ListGrantRead.DATABASE), Set.of(1)).get(1).getFirst().name())
            .isEqualTo("renamed after load");
        verify(operations, times(2)).selectCatalogsByResourceTypes(1L, Set.of(1));
        verifyNoInteractions(cache);
    }

    @Test
    void should_useOneReadTokenBeforeDatabaseAndKeepCachePayload_whenSnapshotHasMixedMisses() {
        RunState run = run(ListGrantRead.ROLE_SNAPSHOT);
        RolePermEntry hot = new RolePermEntryMapper().toEntry(grant(100, 10));
        when(cache.getBatch(AccessCacheCatalog.ROLE_PERM_SNAPSHOT, 1L, Set.of(10L, 20L, 30L)))
            .thenReturn(Map.of(10L, List.of(hot)));
        when(grants.selectValidByRoleIds(1L, Set.of(20L, 30L))).thenReturn(List.of(grant(200, 20)));
        @SuppressWarnings("unchecked") CacheReadToken<List<RolePermEntry>> token = mock(CacheReadToken.class);
        when(cache.beginRead(AccessCacheCatalog.ROLE_PERM_SNAPSHOT)).thenReturn(token);
        assertThat(reads.listGrants(run, Set.of(10L, 20L, 30L))).extracting(GrantFact::permissionId).containsExactlyInAnyOrder(100L, 200L);
        assertThat(reads.listGrants(run, Set.of(30L))).isEmpty();
        reads.listGrants(run, Set.of(40L));
        var order = inOrder(cache, grants);
        order.verify(cache).getBatch(AccessCacheCatalog.ROLE_PERM_SNAPSHOT, 1L, Set.of(10L, 20L, 30L));
        order.verify(cache).beginRead(AccessCacheCatalog.ROLE_PERM_SNAPSHOT);
        order.verify(grants).selectValidByRoleIds(1L, Set.of(20L, 30L));
        order.verify(cache).putBatch(eq(token), eq(1L), argThat(data -> data.containsKey(30L) && data.get(30L).isEmpty()
            && data.get(20L).getFirst() instanceof RolePermEntry));
        verify(cache, times(1)).beginRead(AccessCacheCatalog.ROLE_PERM_SNAPSHOT);
        verify(cache, times(2)).putBatch(eq(token), eq(1L), anyMap());
        verify(grants, times(2)).selectValidByRoleIds(anyLong(), anySet());
    }

    @Test
    void should_bypassSnapshotEntirelyAndMemoizeRawFacts_whenDatabaseModeSelected() {
        when(grants.selectValidByRoleIds(1L, Set.of(10L))).thenReturn(List.of(grant(100, 10)));
        RunState run = run(ListGrantRead.DATABASE);
        assertThat(reads.listGrants(run, Set.of(10L))).extracting(GrantFact::permissionId).containsExactly(100L);
        reads.listGrants(run, Set.of(10L));
        verifyNoInteractions(cache);
        verify(grants, times(1)).selectValidByRoleIds(1L, Set.of(10L));
    }

    @Test
    void should_neverQueryUnboundedGrants_whenAnyRequiredDimensionIsEmpty() {
        RunState run = run(ListGrantRead.DATABASE);
        assertThat(reads.scopeGrants(run, Set.of(), Map.of(1, Set.of(2L)))).isEmpty();
        assertThat(reads.scopeGrants(run, Set.of(10L), Map.of())).isEmpty();
        assertThat(reads.instanceGrants(run, Set.of(10L), Set.of(), Map.of(1, Set.of(2L)))).isEmpty();
        assertThat(reads.instanceGrants(run, Set.of(10L), Set.of(100L), Map.of(1, Set.of()))).isEmpty();
        assertThat(reads.listGrants(run, Set.of())).isEmpty();
        verifyNoInteractions(grants, cache);
    }

    /** 覆盖操作 ID 集合按绑定参数预算分批：单条 SQL 的操作 ID 数不超过批上限，同一请求内同键装载只读一次。 */
    @Test
    void should_chunkCoveringOperationIdsPerSql_andMemoizeIdenticalLoad() {
        RunState run = run(ListGrantRead.DATABASE);
        int size = cn.ac.fage.accessmesh.access.infrastructure.util.SqlBatches.BATCH_SIZE;
        Set<Long> covering = java.util.stream.LongStream.rangeClosed(1, size + 1).boxed().collect(Collectors.toCollection(HashSet::new));
        Map<Integer, Set<Long>> operationsByType = Map.of(1, covering);
        when(grants.selectScopeAllPermsByOperationsBatch(eq(1L), eq(Set.of(10L)), anyList()))
            .thenReturn(List.of(grant(100, 10)));
        assertThat(reads.scopeGrants(run, Set.of(10L), operationsByType)).extracting(GrantFact::permissionId).containsExactly(100L);
        reads.scopeGrants(run, Set.of(10L), operationsByType);
        var batches = org.mockito.ArgumentCaptor.forClass(List.class);
        verify(grants, times(2)).selectScopeAllPermsByOperationsBatch(eq(1L), eq(Set.of(10L)), batches.capture());
        // 首次装载两条 SQL，各带一条条目（500 + 1 个操作 ID）；二次装载命中请求内记忆不再查库
        assertThat(batches.getAllValues()).hasSize(2);
        assertThat(batches.getAllValues().get(0)).containsExactly(
            new RoleResourcePermissionMapper.OperationSetEntry(1,
                java.util.stream.LongStream.rangeClosed(1, size).boxed().collect(java.util.stream.Collectors.toSet())));
        assertThat(batches.getAllValues().get(1)).containsExactly(
            new RoleResourcePermissionMapper.OperationSetEntry(1, java.util.Set.of((long) size + 1)));
    }

    @Test
    void should_refuseInvalidTenantAndReleasedRun_beforeReading() {
        RunState invalid = new RunState(new QueryRequest(0L, new Roles(Set.of()), CallerContext.of(null), ReadOptions.defaults(), List.of()), Clock.systemUTC());
        assertThatThrownBy(() -> reads.freshOperations(invalid, Set.of(1))).isInstanceOf(QueryValidationException.class);
        RunState run = run(ListGrantRead.DATABASE);
        run.release();
        assertThatThrownBy(() -> reads.freshOperations(run, Set.of(1))).isInstanceOf(IllegalStateException.class);
        verifyNoInteractions(operations);
    }

    @Test
    void should_filterNullTypesAndChunkLargeRead_whenInputExceedsSqlBatch() {
        Set<Integer> requested = IntStream.rangeClosed(1, 501).boxed().collect(Collectors.toCollection(HashSet::new));
        requested.add(null);
        assertThat(reads.freshOperations(run(ListGrantRead.DATABASE), requested)).hasSize(501);
        verify(operations, times(2)).selectCatalogsByResourceTypes(eq(1L), anySet());
    }

    @Test
    void should_retryAfterTechnicalFailureAndRereadInNewRun_whenReadDidNotSucceed() {
        when(operations.selectCatalogsByResourceTypes(1L, Set.of(1)))
            .thenThrow(new IllegalStateException("DB unavailable")).thenReturn(catalogs(operation(11, 1, "VIEW")));
        RunState run = run(ListGrantRead.DATABASE);
        assertThatThrownBy(() -> reads.freshOperations(run, Set.of(1))).hasMessage("DB unavailable");
        assertThat(reads.freshOperations(run, Set.of(1)).get(1)).hasSize(1);
        reads.freshOperations(run(ListGrantRead.DATABASE), Set.of(1));
        verify(operations, times(3)).selectCatalogsByResourceTypes(1L, Set.of(1));
    }

    @Test
    void should_rejectMalformedExtraOperationPair_beforeAnyRead() {
        OutputSpec output = new OutputSpec(FactDetail.NONE, false, false, false, PresentationExpansion.NONE,
            Set.of(new TypeOperation("REPORT", " ")), false);
        QueryRequest request = new QueryRequest(1L, new Roles(Set.of()), CallerContext.of(null), ReadOptions.defaults(),
            List.of(QueryItem.decision("check", new TypeLevel(List.of(new TypeOperation("REPORT", "VIEW"))), output)));
        assertThatThrownBy(() -> QueryExecutionEngineTest.emptyEngine(Clock.systemUTC()).execute(request))
            .isInstanceOf(QueryValidationException.class).hasMessageContaining("operationCode");
    }

    @Test
    void should_deductReadTimeAndNotRestartBudget_whenLaterMissesOrExpiredBudgetOccur() {
        AtomicLong clock = new AtomicLong();
        DistributedCacheStore store = mock(DistributedCacheStore.class);
        CacheService realCache = new DefaultCacheService(store, null, new CacheProperties(), clock::get);
        QueryReadSupport timed = new QueryReadSupport(types, operations, resources, roles, grants, realCache, new RolePermEntryMapper(), org.mockito.Mockito.mock(cn.ac.fage.accessmesh.access.resource.service.domain.ResourceAssociationDomainService.class));
        when(grants.selectValidByRoleIds(1L, Set.of(10L))).thenAnswer(invocation -> {
            clock.set(Duration.ofSeconds(3).toNanos());
            return List.of(grant(100, 10));
        });
        when(grants.selectValidByRoleIds(1L, Set.of(20L))).thenAnswer(invocation -> {
            clock.set(Duration.ofSeconds(8).toNanos());
            return List.of(grant(200, 20));
        });
        when(grants.selectValidByRoleIds(1L, Set.of(30L))).thenAnswer(invocation -> {
            clock.set(Duration.ofSeconds(11).toNanos());
            return List.of(grant(300, 30));
        });
        RunState run = run(ListGrantRead.ROLE_SNAPSHOT);
        timed.listGrants(run, Set.of(10L));
        timed.listGrants(run, Set.of(20L));
        assertThat(timed.listGrants(run, Set.of(30L))).extracting(GrantFact::permissionId).containsExactly(300L);
        verify(store).putBatch(eq(AccessCacheCatalog.ROLE_PERM_SNAPSHOT), anyMap(), eq(Duration.ofSeconds(7)));
        verify(store).putBatch(eq(AccessCacheCatalog.ROLE_PERM_SNAPSHOT), anyMap(), eq(Duration.ofSeconds(2)));
        verify(store, times(2)).putBatch(eq(AccessCacheCatalog.ROLE_PERM_SNAPSHOT), anyMap(), any(Duration.class));
    }

    @Test
    void should_keepDatabaseTargetsIndependent_whenRoleSnapshotContainsDifferentFacts() {
        when(cache.getBatch(AccessCacheCatalog.ROLE_PERM_SNAPSHOT, 1L, Set.of(10L)))
            .thenReturn(Map.of(10L, List.of(new RolePermEntryMapper().toEntry(grant(100, 10)))));
        when(grants.selectScopeAllPermsByOperationsBatch(eq(1L), eq(Set.of(10L)), anyList()))
            .thenReturn(List.of(grant(200, 10)));
        RunState run = run(ListGrantRead.ROLE_SNAPSHOT);
        assertThat(reads.listGrants(run, Set.of(10L))).extracting(GrantFact::permissionId).containsExactly(100L);
        assertThat(reads.scopeGrants(run, Set.of(10L), Map.of(1, Set.of(11L)))).extracting(GrantFact::permissionId).containsExactly(200L);
        reads.scopeGrants(run, Set.of(10L), Map.of(1, Set.of(11L)));
        verify(grants, times(1)).selectScopeAllPermsByOperationsBatch(eq(1L), eq(Set.of(10L)), anyList());
        assertThatThrownBy(() -> reads.scopeGrants(run, Set.of(10L), Map.of(1, Set.of(11L))).clear())
            .isInstanceOf(UnsupportedOperationException.class);
    }

    @Test
    void should_notMixTypeOperationPairs_whenBothTypesDefineBothCodes() {
        when(types.batchResolveTypeValues(1L, "resource_type", Set.of("REPORT", "USER")))
            .thenReturn(Map.of("REPORT", 1, "USER", 2));
        when(operations.selectCatalogsByResourceTypes(1L, Set.of(1, 2))).thenReturn(catalogs(
            operation(11, 1, "VIEW"), operation(12, 1, "UPDATE"),
            operation(21, 2, "VIEW"), operation(22, 2, "UPDATE")));
        TypeOperation reportView = new TypeOperation("REPORT", "VIEW");
        TypeOperation userUpdate = new TypeOperation("USER", "UPDATE");
        assertThat(reads.resolveOperations(run(ListGrantRead.DATABASE), Set.of(reportView, userUpdate)).values())
            .extracting(OperationDefinition::id).containsExactlyInAnyOrder(11L, 22L);
    }

    /** T-PERM-100 外评收口：引擎装载/匹配键归一——check/batch-check 的 ByCode 身份带空白入参命中库内归一行 */
    @Test
    void should_resolveWhitespaceCodeTypeByNormalizedIdentity() {
        when(types.batchResolveTypeValues(1L, "resource_type", Set.of("REPORT")))
            .thenReturn(Map.of("REPORT", 1));
        ResourceEntity row = new ResourceEntity();
        row.setId(100L); row.setResourceType(1); row.setCode("same"); row.setCodeType("BIZ");
        when(resources.selectByTypesAndCodesAndCodeTypes(1L, Set.of(1), Set.of("same"), Set.of("BIZ")))
            .thenReturn(List.of(row));
        ResourceResolveRequest key = new ResourceResolveRequest("REPORT", "same", " BIZ ", null);
        RunState run = run(ListGrantRead.DATABASE);
        reads.resolveTypes(run, Set.of("REPORT"));
        assertThat(reads.resolveResources(run, List.of(key))).containsEntry(key.toKey(), 100L);
    }

    @Test
    void should_reuseTypeResolutionAndRememberExactResourceMisses_whenResolvingBusinessKeys() {
        when(types.batchResolveTypeValues(1L, "resource_type", Set.of("REPORT", "USER")))
            .thenReturn(Map.of("REPORT", 1, "USER", 2));
        ResourceEntity report = new ResourceEntity();
        report.setId(100L); report.setResourceType(1); report.setCode("same"); report.setCodeType("default");
        ResourceEntity other = new ResourceEntity();
        other.setId(200L); other.setResourceType(2); other.setCode("same"); other.setCodeType("default");
        when(resources.selectByTypesAndCodesAndCodeTypes(1L, Set.of(1, 2), Set.of("same"), Set.of("default", "special")))
            .thenReturn(List.of(report, other));
        ResourceResolveRequest reportKey = new ResourceResolveRequest("REPORT", "same", null, null);
        ResourceResolveRequest userKey = new ResourceResolveRequest("USER", "same", "special", null);
        RunState run = run(ListGrantRead.DATABASE);
        reads.resolveTypes(run, Set.of("REPORT", "USER"));
        assertThat(reads.resolveResources(run, List.of(reportKey, userKey))).containsOnlyKeys(reportKey.toKey()).containsEntry(reportKey.toKey(), 100L);
        assertThat(reads.resolveResources(run, List.of(userKey))).isEmpty();
        verify(types, times(1)).batchResolveTypeValues(anyLong(), anyString(), anySet());
        verify(types, never()).batchResolveResourceIds(anyLong(), anyList());
        verify(resources, times(1)).selectByTypesAndCodesAndCodeTypes(anyLong(), anySet(), anySet(), anySet());
    }

    @Test
    void should_rememberMissingDescriptions_whenOutputIsRequestedAgain() {
        RunState run = run(ListGrantRead.DATABASE);
        assertThat(reads.resourceDescriptions(run, OutputSpec.full(), Set.of(100L))).isEmpty();
        assertThat(reads.roleDescriptions(run, OutputSpec.full(), Set.of(10L))).isEmpty();
        reads.resourceDescriptions(run, OutputSpec.full(), Set.of(100L));
        reads.roleDescriptions(run, OutputSpec.full(), Set.of(10L));
        verify(resources, times(1)).selectValidByIds(1L, Set.of(100L));
        verify(roles, times(1)).selectValidByIds(1L, Set.of(10L));
        verifyNoInteractions(types);
    }

    /** T-PERM-113 确定性闸门：首请求装载含覆盖边的目录后，写提交撤销蕴含边，再新建的请求按新目录装载；
     *  旧请求的记忆保留其装载时点值（不承诺在途请求与后续提交线性化），且全程无共享缓存可被迟到回填污染。 */
    @Test
    void should_loadNewDefinitionsInNewRun_whenWriteCommitsBetweenRuns() {
        Map<Integer, OperationCatalog> covering = CatalogFixture.ofDefinitions(CatalogFixture.definition(11, 1, "VIEW"),
            CatalogFixture.definition(12, 1, "UPDATE", 11L));
        Map<Integer, OperationCatalog> notCovering = CatalogFixture.ofDefinitions(CatalogFixture.definition(11, 1, "VIEW"),
            CatalogFixture.definition(12, 1, "UPDATE"));
        when(operations.selectCatalogsByResourceTypes(1L, Set.of(1))).thenReturn(covering, notCovering);
        RunState first = run(ListGrantRead.DATABASE);
        assertThat(reads.catalogs(first, Set.of(1)).get(1).covers(12L, 11L)).isTrue();
        // 此后管理员删除蕴含边 UPDATE→VIEW（UPDATE 不再覆盖 VIEW）
        RunState second = run(ListGrantRead.DATABASE);
        assertThat(reads.catalogs(second, Set.of(1)).get(1).covers(12L, 11L)).isFalse();
        assertThat(reads.catalogs(first, Set.of(1)).get(1).covers(12L, 11L)).isTrue();
        verify(operations, times(2)).selectCatalogsByResourceTypes(1L, Set.of(1));
        verifyNoInteractions(cache);
    }

    @Test
    void should_resolveDistinctIds_whenCodeAndCodeTypeContainColons() {
        when(types.batchResolveTypeValues(1L, "resource_type", Set.of("REPORT"))).thenReturn(Map.of("REPORT", 1));
        ResourceEntity first = new ResourceEntity();
        first.setId(100L); first.setResourceType(1); first.setCode("sys:user"); first.setCodeType("default");
        ResourceEntity second = new ResourceEntity();
        second.setId(200L); second.setResourceType(1); second.setCode("sys"); second.setCodeType("user:default");
        when(resources.selectByTypesAndCodesAndCodeTypes(1L, Set.of(1), Set.of("sys:user", "sys"), Set.of("default", "user:default")))
            .thenReturn(List.of(first, second));
        ResourceResolveRequest firstKey = new ResourceResolveRequest("REPORT", "sys:user", "default", null);
        ResourceResolveRequest secondKey = new ResourceResolveRequest("REPORT", "sys", "user:default", null);
        assertThat(reads.resolveResources(run(ListGrantRead.DATABASE), List.of(firstKey, secondKey)))
            .containsExactlyInAnyOrderEntriesOf(Map.of(firstKey.toKey(), 100L, secondKey.toKey(), 200L));
    }
}
