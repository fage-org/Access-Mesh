package cn.ac.fage.accessmesh.access.engine.kernel;

import cn.ac.fage.accessmesh.access.engine.kernel.RunContext.SubjectResolution;
import cn.ac.fage.accessmesh.access.engine.util.RolePermEntryMapper;
import cn.ac.fage.accessmesh.access.engine.vo.RolePermEntry;
import cn.ac.fage.accessmesh.access.grant.entity.RoleResourcePermission;
import cn.ac.fage.accessmesh.access.grant.mapper.RoleResourcePermissionMapper;
import cn.ac.fage.accessmesh.access.infrastructure.cache.AccessCacheCatalog;
import cn.ac.fage.accessmesh.access.resource.dto.req.ResourceResolveRequest;
import cn.ac.fage.accessmesh.access.resource.entity.ResourceEntity;
import cn.ac.fage.accessmesh.access.type.entity.OperationPermission;
import cn.ac.fage.accessmesh.common.cache.CacheProperties;
import cn.ac.fage.accessmesh.common.cache.CacheReadToken;
import cn.ac.fage.accessmesh.common.cache.CacheService;
import cn.ac.fage.accessmesh.common.cache.DefaultCacheService;
import cn.ac.fage.accessmesh.common.cache.spi.DistributedCacheStore;
import org.junit.jupiter.api.AfterEach;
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
import java.util.stream.LongStream;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

/** {@link FactStore} 读取验收：请求内记忆、快照与直查两条读取来源、按操作 ID 精确下推；操作目录以操作 ID + 蕴含边闭包表达。 */
class FactStoreTest {
    private final EngineTestHarness harness = new EngineTestHarness();
    private final FactStore facts = harness.kernel().facts();

    @AfterEach
    void close() {
        harness.close();
    }

    /** 新运行态并解析主体角色（Roles 视角原样采用，保持给定顺序）。 */
    private static RunContext run(long... roleIds) {
        Set<Long> roles = java.util.Arrays.stream(roleIds).boxed().collect(Collectors.toCollection(java.util.LinkedHashSet::new));
        RunContext run = new RunContext(EngineTestHarness.TENANT, new Roles(roles), CallerContext.of(null),
            new ExecutionObserver(EngineTestHarness.FIXED_CLOCK, QueryEngineMetrics.noop(), new QueryAuditCollector()),
            EngineLimits.unlimited().openBudget(System::nanoTime));
        run.resolveSubject(roles, SubjectResolution.EXPLICIT_ROLES);
        return run;
    }

    private static OperationPermission operation(long id, int type, String code) {
        OperationPermission row = new OperationPermission();
        row.setId(id); row.setTenantId(EngineTestHarness.TENANT); row.setResourceType(type); row.setCode(code);
        row.setName(code);
        return row;
    }

    /** 由操作行与其直接覆盖的操作构造类型目录（模拟目录读取的返回值）。 */
    private static Map<Integer, OperationCatalog> catalogs(OperationPermission... rows) {
        return OperationCatalog.byType(java.util.Arrays.stream(rows)
            .map(row -> OperationDefinition.of(row, Set.of())).toList());
    }

    @Test
    void should_readTwentyTypesTogetherAndRememberEmptyBuckets_whenDefinitionsRequested() {
        Set<Integer> requested = IntStream.rangeClosed(1, 20).boxed().collect(Collectors.toSet());
        when(harness.operations.selectCatalogsByResourceTypes(1L, requested)).thenReturn(catalogs(operation(11, 1, "VIEW")));
        RunContext run = run(10L);
        assertThat(facts.definitions(run, requested)).hasSize(20).containsEntry(20, List.of());
        assertThat(facts.definitions(run, Set.of(1, 20)).get(1)).extracting(OperationDefinition::id).containsExactly(11L);
        verify(harness.operations, times(1)).selectCatalogsByResourceTypes(anyLong(), anySet());
    }

    /** 蕴含边闭包随目录装载：持有 UPDATE（经 VIEW 蕴含边）能命中 VIEW，反向命中集合含目标自身。 */
    @Test
    void should_exposeTransitiveCoverage_whenCatalogCarriesImplicationEdges() {
        when(harness.operations.selectCatalogsByResourceTypes(1L, Set.of(1))).thenReturn(CatalogFixture.ofDefinitions(
            CatalogFixture.definition(11, 1, "VIEW"), CatalogFixture.definition(12, 1, "UPDATE", 11L),
            CatalogFixture.definition(13, 1, "MANAGE", 12L)));
        RunContext run = run(10L);
        OperationCatalog catalog = facts.catalogs(run, Set.of(1)).get(1);
        assertThat(catalog.covering(11L)).containsExactlyInAnyOrder(11L, 12L, 13L);
        assertThat(catalog.covers(13L, 11L)).isTrue();
        assertThat(catalog.covers(11L, 13L)).isFalse();
        // 同请求同类型只读一次
        facts.catalogs(run, Set.of(1));
        verify(harness.operations, times(1)).selectCatalogsByResourceTypes(1L, Set.of(1));
    }

    @Test
    void should_rememberMissingTypeAndOperation_whenRepeatedInOneRun() {
        RunContext run = run(10L);
        verify(harness.types, never()).batchResolveTypeValues(anyLong(), any(), anySet());
        verify(harness.types, never()).batchResolveTypeCodes(anyLong(), any(), anySet());
        Set<TypeOperation> keys = Set.of(new TypeOperation("REPORT", "MISSING"), new TypeOperation("MISSING", "VIEW"));
        assertThat(facts.resolveOperations(run, keys)).isEmpty();
        assertThat(facts.resolveOperations(run, keys)).isEmpty();
        verify(harness.types, times(1)).batchResolveTypeValuesCached(anyLong(), any(), anySet());
        verify(harness.operations, times(1)).selectCatalogsByResourceTypes(1L, Set.of(1));
    }

    /** 类型解析只走查询侧缓存入口（单查与批量同一口径），不走直查库的批量方法。 */
    @Test
    void should_resolveTypesThroughCachedBatchEntries_onlyForMissingCodes() {
        RunContext run = run(10L);
        assertThat(facts.resolveTypes(run, Set.of("REPORT", "USER"))).containsExactlyInAnyOrderEntriesOf(Map.of("REPORT", 1, "USER", 2));
        facts.resolveTypes(run, Set.of("REPORT", "MISSING"));
        verify(harness.types).batchResolveTypeValuesCached(1L, "resource_type", Set.of("REPORT", "USER"));
        verify(harness.types).batchResolveTypeValuesCached(1L, "resource_type", Set.of("MISSING"));
        assertThat(facts.typeCodes(run, Set.of(1, 2))).containsExactlyInAnyOrderEntriesOf(Map.of(1, "REPORT", 2, "USER"));
        verify(harness.types).batchResolveTypeCodesCached(1L, "resource_type", Set.of(1, 2));
        verify(harness.types, never()).batchResolveTypeValues(anyLong(), any(), anySet());
        verify(harness.types, never()).batchResolveTypeCodes(anyLong(), any(), anySet());
    }

    /** 操作目录只走请求内新鲜装载——快照与源行隔离、新请求重新装载、对缓存零调用。 */
    @Test
    void should_snapshotDefinitionsPerRun_withoutCacheInteraction() {
        OperationPermission row = operation(11, 1, "VIEW");
        when(harness.operations.selectCatalogsByResourceTypes(1L, Set.of(1))).thenAnswer(invocation -> catalogs(row));
        RunContext run = run(10L);
        assertThat(facts.definitions(run, Set.of(1)).get(1).getFirst().name()).isEqualTo("VIEW");
        row.setName("renamed after load");
        // 请求内快照与源行隔离：装载后的行突变不污染本请求既有记忆
        assertThat(facts.definitions(run, Set.of(1)).get(1).getFirst().name()).isEqualTo("VIEW");
        // 新请求重新装载，按当前库值
        assertThat(facts.definitions(run(10L), Set.of(1)).get(1).getFirst().name()).isEqualTo("renamed after load");
        verify(harness.operations, times(2)).selectCatalogsByResourceTypes(1L, Set.of(1));
        verifyNoInteractions(harness.cache);
    }

    @Test
    void should_useOneReadTokenBeforeDatabaseAndKeepCachePayload_whenSnapshotHasMixedMisses() {
        RunContext run = run(10L, 20L, 30L);
        RolePermEntry hot = EngineTestHarness.entry(EngineTestHarness.grant(100, 10));
        when(harness.cache.getBatch(AccessCacheCatalog.ROLE_PERM_SNAPSHOT, 1L, Set.of(10L, 20L, 30L)))
            .thenReturn(Map.of(10L, List.of(hot)));
        when(harness.grants.selectValidByRoleIds(1L, Set.of(20L, 30L))).thenReturn(List.of(EngineTestHarness.grant(200, 20)));
        @SuppressWarnings("unchecked") CacheReadToken<List<RolePermEntry>> token = mock(CacheReadToken.class);
        when(harness.cache.beginRead(AccessCacheCatalog.ROLE_PERM_SNAPSHOT)).thenReturn(token);
        assertThat(facts.listGrants(run, ReadMode.CACHED_SNAPSHOT)).extracting(GrantFact::permissionId)
            .containsExactlyInAnyOrder(100L, 200L);
        // 同一运行态再次读取命中请求内记忆：既不再读缓存，也不再查库
        facts.listGrants(run, ReadMode.CACHED_SNAPSHOT);
        var order = inOrder(harness.cache, harness.grants);
        order.verify(harness.cache).getBatch(AccessCacheCatalog.ROLE_PERM_SNAPSHOT, 1L, Set.of(10L, 20L, 30L));
        order.verify(harness.cache).beginRead(AccessCacheCatalog.ROLE_PERM_SNAPSHOT);
        order.verify(harness.grants).selectValidByRoleIds(1L, Set.of(20L, 30L));
        order.verify(harness.cache).putBatch(eq(token), eq(1L), argThat(data -> data.containsKey(30L) && data.get(30L).isEmpty()
            && data.get(20L).getFirst() instanceof RolePermEntry));
        verify(harness.cache, times(1)).beginRead(AccessCacheCatalog.ROLE_PERM_SNAPSHOT);
        verify(harness.cache, times(1)).putBatch(eq(token), eq(1L), anyMap());
        verify(harness.grants, times(1)).selectValidByRoleIds(anyLong(), anySet());
    }

    @Test
    void should_bypassSnapshotEntirelyAndMemoizeRawFacts_whenFreshDatabaseSelected() {
        when(harness.grants.selectValidByRoleIds(1L, Set.of(10L))).thenReturn(List.of(EngineTestHarness.grant(100, 10)));
        RunContext run = run(10L);
        assertThat(facts.listGrants(run, ReadMode.FRESH_DB)).extracting(GrantFact::permissionId).containsExactly(100L);
        facts.listGrants(run, ReadMode.FRESH_DB);
        verifyNoInteractions(harness.cache);
        verify(harness.grants, times(1)).selectValidByRoleIds(1L, Set.of(10L));
    }

    /** 同一运行态内两种读取来源各自记忆：快照读过之后，直查仍会落库，不串用另一来源的数据。 */
    @Test
    void shouldKeepReadModesApart_whenBothSourcesUsedInOneRun() {
        RunContext run = run(10L);
        when(harness.cache.getBatch(AccessCacheCatalog.ROLE_PERM_SNAPSHOT, 1L, Set.of(10L)))
            .thenReturn(Map.of(10L, List.of(EngineTestHarness.entry(EngineTestHarness.grant(100, 10)))));
        when(harness.grants.selectValidByRoleIds(1L, Set.of(10L))).thenReturn(List.of(EngineTestHarness.grant(200, 10)));
        assertThat(facts.listGrants(run, ReadMode.CACHED_SNAPSHOT)).extracting(GrantFact::permissionId).containsExactly(100L);
        assertThat(facts.listGrants(run, ReadMode.FRESH_DB)).extracting(GrantFact::permissionId).containsExactly(200L);
        assertThat(facts.listGrants(run, ReadMode.CACHED_SNAPSHOT)).extracting(GrantFact::permissionId).containsExactly(100L);
        verify(harness.grants, times(1)).selectValidByRoleIds(1L, Set.of(10L));
    }

    @Test
    void should_neverQueryUnboundedGrants_whenARoleIsMissing() {
        RunContext empty = new RunContext(EngineTestHarness.TENANT, new Roles(Set.of()), CallerContext.of(null),
            new ExecutionObserver(EngineTestHarness.FIXED_CLOCK, QueryEngineMetrics.noop(), new QueryAuditCollector()),
            EngineLimits.unlimited().openBudget(System::nanoTime));
        empty.resolveSubject(Set.of(), SubjectResolution.EXPLICIT_ROLES);
        assertThat(facts.scopeGrants(empty, Map.of(1, Set.of(2L)))).isEmpty();
        assertThat(facts.scopeGrants(run(10L), Map.of())).isEmpty();
        assertThat(facts.instanceGrants(run(10L), Set.of(), Map.of(1, Set.of(2L)))).isEmpty();
        assertThat(facts.instanceGrants(run(10L), Set.of(100L), Map.of(1, Set.of()))).isEmpty();
        assertThat(facts.admissionGrants(run(10L), Map.of())).isEmpty();
        assertThat(facts.listGrants(empty, ReadMode.FRESH_DB)).isEmpty();
        verifyNoInteractions(harness.grants, harness.cache);
    }

    /** 覆盖操作 ID 集合按绑定参数预算分批：单条 SQL 的操作 ID 数不超过批上限，同一请求内同键装载只读一次。 */
    @Test
    void should_chunkCoveringOperationIdsPerSql_andMemoizeIdenticalLoad() {
        RunContext run = run(10L);
        int size = cn.ac.fage.accessmesh.access.infrastructure.util.SqlBatches.BATCH_SIZE;
        Set<Long> covering = LongStream.rangeClosed(1, size + 1).boxed().collect(Collectors.toCollection(HashSet::new));
        Map<Integer, Set<Long>> operationsByType = Map.of(1, covering);
        when(harness.grants.selectScopeAllPermsByOperationsBatch(eq(1L), eq(Set.of(10L)), anyList()))
            .thenReturn(List.of(EngineTestHarness.grant(100, 10)));
        assertThat(facts.scopeGrants(run, operationsByType)).extracting(GrantFact::permissionId).containsExactly(100L);
        facts.scopeGrants(run, operationsByType);
        @SuppressWarnings("rawtypes")
        var batches = org.mockito.ArgumentCaptor.forClass(List.class);
        verify(harness.grants, times(2)).selectScopeAllPermsByOperationsBatch(eq(1L), eq(Set.of(10L)), batches.capture());
        // 首次装载两条 SQL，各带一条条目（500 + 1 个操作 ID）；二次装载命中请求内记忆不再查库
        assertThat(batches.getAllValues()).hasSize(2);
        assertThat(batches.getAllValues().get(0)).containsExactly(
            new RoleResourcePermissionMapper.OperationSetEntry(1,
                LongStream.rangeClosed(1, size).boxed().collect(Collectors.toSet())));
        assertThat(batches.getAllValues().get(1)).containsExactly(
            new RoleResourcePermissionMapper.OperationSetEntry(1, Set.of((long) size + 1)));
    }

    @Test
    void should_refuseInvalidTenantAndReleasedRun_beforeReading() {
        assertThatThrownBy(() -> harness.kernel().execute(0L, new Roles(Set.of(10L)), CallerContext.of(null), run -> "x"))
            .isInstanceOf(QueryValidationException.class);
        verifyNoInteractions(harness.operations, harness.grants, harness.cache, harness.subjects, harness.types);
        RunContext[] held = new RunContext[1];
        harness.kernel().execute(1L, new Roles(Set.of(10L)), CallerContext.of(null), run -> {
            held[0] = run;
            return "x";
        });
        assertThatThrownBy(() -> facts.definitions(held[0], Set.of(1))).isInstanceOf(IllegalStateException.class);
        verifyNoInteractions(harness.operations);
    }

    @Test
    void should_filterNullTypesAndChunkLargeRead_whenInputExceedsSqlBatch() {
        Set<Integer> requested = IntStream.rangeClosed(1, 501).boxed().collect(Collectors.toCollection(HashSet::new));
        requested.add(null);
        assertThat(facts.definitions(run(10L), requested)).hasSize(501);
        verify(harness.operations, times(2)).selectCatalogsByResourceTypes(eq(1L), anySet());
    }

    @Test
    void should_retryAfterTechnicalFailureAndRereadInNewRun_whenReadDidNotSucceed() {
        when(harness.operations.selectCatalogsByResourceTypes(1L, Set.of(1)))
            .thenThrow(new IllegalStateException("DB unavailable")).thenReturn(catalogs(operation(11, 1, "VIEW")));
        RunContext run = run(10L);
        assertThatThrownBy(() -> facts.definitions(run, Set.of(1))).hasMessage("DB unavailable");
        // 读取失败不发布记忆：同一运行态重试可成功
        assertThat(facts.definitions(run, Set.of(1)).get(1)).hasSize(1);
        facts.definitions(run(10L), Set.of(1));
        verify(harness.operations, times(3)).selectCatalogsByResourceTypes(1L, Set.of(1));
    }

    @Test
    void should_keepDatabaseTargetsIndependent_whenRoleSnapshotContainsDifferentFacts() {
        when(harness.cache.getBatch(AccessCacheCatalog.ROLE_PERM_SNAPSHOT, 1L, Set.of(10L)))
            .thenReturn(Map.of(10L, List.of(EngineTestHarness.entry(EngineTestHarness.grant(100, 10)))));
        when(harness.grants.selectScopeAllPermsByOperationsBatch(eq(1L), eq(Set.of(10L)), anyList()))
            .thenReturn(List.of(EngineTestHarness.grant(200, 10)));
        RunContext run = run(10L);
        assertThat(facts.listGrants(run, ReadMode.CACHED_SNAPSHOT)).extracting(GrantFact::permissionId).containsExactly(100L);
        assertThat(facts.scopeGrants(run, Map.of(1, Set.of(11L)))).extracting(GrantFact::permissionId).containsExactly(200L);
        facts.scopeGrants(run, Map.of(1, Set.of(11L)));
        verify(harness.grants, times(1)).selectScopeAllPermsByOperationsBatch(eq(1L), eq(Set.of(10L)), anyList());
        assertThatThrownBy(() -> facts.scopeGrants(run, Map.of(1, Set.of(11L))).clear())
            .isInstanceOf(UnsupportedOperationException.class);
    }

    @Test
    void should_notMixTypeOperationPairs_whenBothTypesDefineBothCodes() {
        when(harness.operations.selectCatalogsByResourceTypes(1L, Set.of(1, 2))).thenReturn(catalogs(
            operation(11, 1, "VIEW"), operation(12, 1, "UPDATE"),
            operation(21, 2, "VIEW"), operation(22, 2, "UPDATE")));
        TypeOperation reportView = new TypeOperation("REPORT", "VIEW");
        TypeOperation userUpdate = new TypeOperation("USER", "UPDATE");
        assertThat(facts.resolveOperations(run(10L), Set.of(reportView, userUpdate)).values())
            .extracting(OperationDefinition::id).containsExactlyInAnyOrder(11L, 22L);
    }

    /** 引擎装载/匹配键归一——check/batch-check 的 ByCode 身份带空白入参命中库内归一行。 */
    @Test
    void should_resolveWhitespaceCodeTypeByNormalizedIdentity() {
        ResourceEntity row = new ResourceEntity();
        row.setId(100L); row.setResourceType(1); row.setCode("same"); row.setCodeType("BIZ");
        when(harness.resources.selectByTypesAndCodesAndCodeTypes(1L, Set.of(1), Set.of("same"), Set.of("BIZ")))
            .thenReturn(List.of(row));
        ResourceResolveRequest key = new ResourceResolveRequest("REPORT", "same", " BIZ ", null);
        assertThat(facts.resolveResources(run(10L), List.of(key))).containsEntry(key.toKey(), 100L);
    }

    @Test
    void should_reuseTypeResolutionAndRememberExactResourceMisses_whenResolvingBusinessKeys() {
        ResourceEntity report = new ResourceEntity();
        report.setId(100L); report.setResourceType(1); report.setCode("same"); report.setCodeType("default");
        ResourceEntity other = new ResourceEntity();
        other.setId(200L); other.setResourceType(2); other.setCode("same"); other.setCodeType("default");
        when(harness.resources.selectByTypesAndCodesAndCodeTypes(1L, Set.of(1, 2), Set.of("same"), Set.of("default", "special")))
            .thenReturn(List.of(report, other));
        ResourceResolveRequest reportKey = new ResourceResolveRequest("REPORT", "same", null, null);
        ResourceResolveRequest userKey = new ResourceResolveRequest("USER", "same", "special", null);
        RunContext run = run(10L);
        assertThat(facts.resolveResources(run, List.of(reportKey, userKey))).containsOnlyKeys(reportKey.toKey())
            .containsEntry(reportKey.toKey(), 100L);
        assertThat(facts.resolveResources(run, List.of(userKey))).isEmpty();
        verify(harness.resources, times(1)).selectByTypesAndCodesAndCodeTypes(anyLong(), anySet(), anySet(), anySet());
        verify(harness.types, never()).batchResolveResourceIds(anyLong(), anyList());
    }

    @Test
    void should_rememberMissingDescriptions_whenRequestedAgain() {
        RunContext run = run(10L);
        assertThat(facts.resourceDescriptions(run, Set.of(100L))).isEmpty();
        assertThat(facts.roleDescriptions(run, Set.of(10L))).isEmpty();
        facts.resourceDescriptions(run, Set.of(100L));
        facts.roleDescriptions(run, Set.of(10L));
        verify(harness.resources, times(1)).selectValidByIds(1L, Set.of(100L));
        verify(harness.roleMapper, times(1)).selectValidByIds(1L, Set.of(10L));
        verifyNoInteractions(harness.types);
    }

    /** 确定性闸门：首请求装载含覆盖边的目录后，写提交撤销蕴含边，再新建的请求按新目录装载；
     *  旧请求的记忆保留其装载时点值，且全程无共享缓存可被迟到回填污染。 */
    @Test
    void should_loadNewDefinitionsInNewRun_whenWriteCommitsBetweenRuns() {
        Map<Integer, OperationCatalog> covering = CatalogFixture.ofDefinitions(CatalogFixture.definition(11, 1, "VIEW"),
            CatalogFixture.definition(12, 1, "UPDATE", 11L));
        Map<Integer, OperationCatalog> notCovering = CatalogFixture.ofDefinitions(CatalogFixture.definition(11, 1, "VIEW"),
            CatalogFixture.definition(12, 1, "UPDATE"));
        when(harness.operations.selectCatalogsByResourceTypes(1L, Set.of(1))).thenReturn(covering, notCovering);
        RunContext first = run(10L);
        assertThat(facts.catalogs(first, Set.of(1)).get(1).covers(12L, 11L)).isTrue();
        // 此后管理员删除蕴含边 UPDATE→VIEW（UPDATE 不再覆盖 VIEW）
        RunContext second = run(10L);
        assertThat(facts.catalogs(second, Set.of(1)).get(1).covers(12L, 11L)).isFalse();
        assertThat(facts.catalogs(first, Set.of(1)).get(1).covers(12L, 11L)).isTrue();
        verify(harness.operations, times(2)).selectCatalogsByResourceTypes(1L, Set.of(1));
        verifyNoInteractions(harness.cache);
    }

    @Test
    void should_resolveDistinctIds_whenCodeAndCodeTypeContainColons() {
        ResourceEntity first = new ResourceEntity();
        first.setId(100L); first.setResourceType(1); first.setCode("sys:user"); first.setCodeType("default");
        ResourceEntity second = new ResourceEntity();
        second.setId(200L); second.setResourceType(1); second.setCode("sys"); second.setCodeType("user:default");
        when(harness.resources.selectByTypesAndCodesAndCodeTypes(1L, Set.of(1), Set.of("sys:user", "sys"), Set.of("default", "user:default")))
            .thenReturn(List.of(first, second));
        ResourceResolveRequest firstKey = new ResourceResolveRequest("REPORT", "sys:user", "default", null);
        ResourceResolveRequest secondKey = new ResourceResolveRequest("REPORT", "sys", "user:default", null);
        assertThat(facts.resolveResources(run(10L), List.of(firstKey, secondKey)))
            .containsExactlyInAnyOrderEntriesOf(Map.of(firstKey.toKey(), 100L, secondKey.toKey(), 200L));
    }

    /** 回填只写读取起点的剩余 TTL：查库耗时会从有效期里扣除；查库本身耗尽有效期则不回填。 */
    @Test
    void should_deductReadTimeFromRefillTtl_andSkipRefillWhenBudgetExpired() {
        AtomicLong clock = new AtomicLong();
        DistributedCacheStore store = mock(DistributedCacheStore.class);
        CacheService realCache = new DefaultCacheService(store, null, new CacheProperties(), clock::get);
        FactStore timed = new FactStore(harness.types, harness.operations, harness.resources, harness.roleMapper,
            harness.grants, harness.resourceMapper, realCache, new RolePermEntryMapper());
        when(harness.grants.selectValidByRoleIds(1L, Set.of(10L))).thenAnswer(invocation -> {
            clock.set(Duration.ofSeconds(3).toNanos());
            return List.of(EngineTestHarness.grant(100, 10));
        });
        when(harness.grants.selectValidByRoleIds(1L, Set.of(20L))).thenAnswer(invocation -> {
            clock.set(Duration.ofSeconds(20).toNanos());
            return List.of(EngineTestHarness.grant(200, 20));
        });
        assertThat(timed.listGrants(run(10L), ReadMode.CACHED_SNAPSHOT)).extracting(GrantFact::permissionId).containsExactly(100L);
        assertThat(timed.listGrants(run(20L), ReadMode.CACHED_SNAPSHOT)).extracting(GrantFact::permissionId).containsExactly(200L);
        verify(store).putBatch(eq(AccessCacheCatalog.ROLE_PERM_SNAPSHOT), anyMap(), eq(Duration.ofSeconds(7)));
        verify(store, times(1)).putBatch(eq(AccessCacheCatalog.ROLE_PERM_SNAPSHOT), anyMap(), any(Duration.class));
    }
}
