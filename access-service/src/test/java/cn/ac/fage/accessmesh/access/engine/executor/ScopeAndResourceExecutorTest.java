package cn.ac.fage.accessmesh.access.engine.executor;

import cn.ac.fage.accessmesh.access.engine.executor.ScopeGroup.ScopeItem;
import cn.ac.fage.accessmesh.access.engine.executor.ScopeResult.ScopeStatus;
import cn.ac.fage.accessmesh.access.engine.kernel.ByEntityId;
import cn.ac.fage.accessmesh.access.engine.kernel.CallerContext;
import cn.ac.fage.accessmesh.access.engine.kernel.CollectionStatus;
import cn.ac.fage.accessmesh.access.engine.kernel.EffectiveOperationEntry;
import cn.ac.fage.accessmesh.access.engine.kernel.EngineTestHarness;
import cn.ac.fage.accessmesh.access.engine.kernel.GrantFact;
import cn.ac.fage.accessmesh.access.engine.kernel.ParentRequirement;
import cn.ac.fage.accessmesh.access.engine.kernel.PolicyEvaluator;
import cn.ac.fage.accessmesh.access.engine.kernel.PresentationEntry;
import cn.ac.fage.accessmesh.access.engine.kernel.PresentationEntry.Derivation;
import cn.ac.fage.accessmesh.access.engine.kernel.PresentationExpansion;
import cn.ac.fage.accessmesh.access.engine.kernel.QueryEngineMetrics;
import cn.ac.fage.accessmesh.access.engine.kernel.QueryExecutionException;
import cn.ac.fage.accessmesh.access.engine.kernel.ReadMode;
import cn.ac.fage.accessmesh.access.engine.kernel.Roles;
import cn.ac.fage.accessmesh.access.engine.kernel.Stage;
import cn.ac.fage.accessmesh.access.engine.kernel.Subject;
import cn.ac.fage.accessmesh.access.engine.kernel.TypeOperation;
import cn.ac.fage.accessmesh.access.engine.kernel.User;
import cn.ac.fage.accessmesh.access.engine.vo.RolePermEntry;
import cn.ac.fage.accessmesh.access.grant.entity.RoleResourcePermission;
import cn.ac.fage.accessmesh.access.infrastructure.cache.AccessCacheCatalog;
import cn.ac.fage.accessmesh.access.infrastructure.util.SqlBatches;
import cn.ac.fage.accessmesh.access.resource.entity.ResourceEntity;
import cn.ac.fage.accessmesh.access.resource.mapper.ResourceEntityMapper;
import cn.ac.fage.accessmesh.perm.common.enums.ScopeMode;
import cn.ac.fage.accessmesh.common.cache.CacheCatalogEntry;
import cn.ac.fage.accessmesh.common.cache.CacheProperties;
import cn.ac.fage.accessmesh.common.cache.CacheReadToken;
import cn.ac.fage.accessmesh.common.cache.DefaultCacheService;
import cn.ac.fage.accessmesh.common.cache.spi.DistributedCacheStore;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.ValueSource;
import cn.ac.fage.accessmesh.access.rule.service.domain.PermissionConditionDomainService.ConditionRule;

import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.stream.Collectors;
import java.util.stream.LongStream;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

/** 范围与资源执行器：真实共享内核与条件/互斥能力，只有存储边界被替换。 */
class ScopeAndResourceExecutorTest {
    private static final TypeOperation REPORT_VIEW = new TypeOperation("REPORT", "VIEW");

    private EngineTestHarness harness = new EngineTestHarness();
    private ScopeAndResourceExecutor scopes = harness.scopes();

    @AfterEach
    void close() {
        harness.close();
    }

    /** 依赖父授权的子权限行（dependOn=parentId），操作为 REPORT:EXPORT。 */
    private RoleResourcePermission dependent(long id, Long entity, long parentId) {
        RoleResourcePermission row = harness.grant(id, 1, entity, "EXPORT");
        row.setDependOn(parentId);
        return row;
    }

    private static ResourceEntity describedResource(long id, String code, String codeType) {
        ResourceEntity row = new ResourceEntity();
        row.setId(id); row.setResourceType(1); row.setCode(code); row.setCodeType(codeType);
        row.setName("report-" + id); row.setDeleteFlag(0L); row.setStatus(1);
        return row;
    }

    private ResourceListResult list(Subject subject, PresentationExpansion expansion) {
        return scopes.listAccessibleResources(new ResourceListRequest(EngineTestHarness.TENANT, subject,
            CallerContext.of("127.0.0.1"), expansion));
    }

    private ResourceListResult list(PresentationExpansion expansion) {
        return list(new Roles(Set.of(EngineTestHarness.ROLE)), expansion);
    }

    private RawFactsResult raw(Subject subject, ReadMode mode) {
        return scopes.listRawFacts(new RawFactsRequest(EngineTestHarness.TENANT, subject, mode));
    }

    private RawFactsResult raw(ReadMode mode) {
        return raw(new Roles(Set.of(EngineTestHarness.ROLE)), mode);
    }

    private ScopeResult queryScopes(Subject subject, ParentRequirement parent, ReadMode mode, TypeOperation... requirements) {
        return scopes.queryScopes(new ScopeRequest(EngineTestHarness.TENANT, subject, CallerContext.of("127.0.0.1"),
            parent, List.of(requirements), mode));
    }

    private ScopeResult queryScopes(ParentRequirement parent, TypeOperation... requirements) {
        return queryScopes(new Roles(Set.of(EngineTestHarness.ROLE)), parent, ReadMode.CACHED_SNAPSHOT, requirements);
    }

    /** 主资源上下文=REPORT:VIEW @200。 */
    private static ParentRequirement reportParent() {
        return new ParentRequirement("REPORT", new ByEntityId(200), Set.of("VIEW"));
    }

    private static List<Long> ids(List<GrantFact> facts) {
        return facts.stream().map(GrantFact::permissionId).toList();
    }

    // ===== 无角色 =====

    @Test
    void should_skipEveryReadWithoutOpeningRuleEvaluators_whenSubjectHasNoRoles() {
        ResourceListResult list = list(new Roles(Set.of()), PresentationExpansion.BOTH);
        assertThat(list.status()).isEqualTo(CollectionStatus.NO_ROLE);
        assertThat(list.retained()).isEmpty();
        assertThat(list.presentation()).isEmpty();
        assertThat(list.effectiveOperations()).isEmpty();
        assertThat(list.descriptions().operations()).isEmpty();
        ScopeResult scope = queryScopes(new Roles(Set.of()), reportParent(), ReadMode.CACHED_SNAPSHOT, REPORT_VIEW);
        assertThat(scope.status()).isEqualTo(ScopeStatus.NO_ROLE);
        assertThat(scope.groups()).singleElement().satisfies(group -> {
            assertThat(group.requirement()).isEqualTo(REPORT_VIEW);
            assertThat(group.mode()).isEqualTo(ScopeMode.DENIED);
        });
        assertThat(raw(new Roles(Set.of()), ReadMode.FRESH_DB).status()).isEqualTo(CollectionStatus.NO_ROLE);
        verifyNoInteractions(harness.grants, harness.resources, harness.resourceMapper, harness.roleMapper,
            harness.operations, harness.types, harness.conditionMapper, harness.rules, harness.cache);
    }

    // ===== 可访问资源清单 =====

    /** 清单读取只补未命中的角色，回填的是未评估的原始行（含子行）；全部命中时不查库。 */
    @ParameterizedTest
    @ValueSource(ints = {0, 1, 2})
    void should_readOnlyMissingRolesAndCacheUnfilteredFacts_whenSnapshotHeatVaries(int hotRoles) {
        var first = harness.grant(101, 1, 100L, "VIEW");
        var second = harness.grant(102, 1, 300L, "VIEW");
        second.setAbstractRoleId(20L);
        second.setDependOn(999L);
        harness.listRows.addAll(List.of(first, second));
        Map<Long, List<RolePermEntry>> hot = new LinkedHashMap<>();
        if (hotRoles > 0) hot.put(10L, List.of(EngineTestHarness.entry(first)));
        if (hotRoles > 1) hot.put(20L, List.of(EngineTestHarness.entry(second)));
        when(harness.cache.getBatch(AccessCacheCatalog.ROLE_PERM_SNAPSHOT, 1L, Set.of(10L, 20L))).thenReturn(hot);
        var timed = new DefaultCacheService(mock(DistributedCacheStore.class), null, new CacheProperties());
        var token = timed.beginRead(AccessCacheCatalog.ROLE_PERM_SNAPSHOT);
        when(harness.cache.beginRead(AccessCacheCatalog.ROLE_PERM_SNAPSHOT)).thenReturn(token);
        ResourceListResult result = list(new Roles(Set.of(10L, 20L)), PresentationExpansion.NONE);
        assertThat(ids(result.retained())).containsExactlyInAnyOrder(101L, 102L);
        if (hotRoles == 2) {
            verifyNoInteractions(harness.grants);
            verify(harness.cache, never()).beginRead(AccessCacheCatalog.ROLE_PERM_SNAPSHOT);
        } else {
            Set<Long> misses = hotRoles == 0 ? Set.of(10L, 20L) : Set.of(20L);
            var order = inOrder(harness.cache, harness.grants);
            order.verify(harness.cache).beginRead(AccessCacheCatalog.ROLE_PERM_SNAPSHOT);
            order.verify(harness.grants).selectValidByRoleIds(1L, misses);
            order.verify(harness.cache).putBatch(eq(token), eq(1L), argThat(data ->
                data.keySet().equals(misses) && data.get(20L).getFirst().dependOn().equals(999L)));
        }
    }

    /** 角色集超过批上限时清单分多次查库，但整次执行只用一个读取起点回填。 */
    @ParameterizedTest
    @ValueSource(ints = {8, 11})
    void should_keepFirstSnapshotTokenAcrossSqlChunks_whenDatabaseReadConsumesBudget(int readSeconds) {
        AtomicLong nanos = new AtomicLong();
        DistributedCacheStore store = mock(DistributedCacheStore.class);
        var timed = new DefaultCacheService(store, null, new CacheProperties(), nanos::get);
        when(harness.cache.beginRead(AccessCacheCatalog.ROLE_PERM_SNAPSHOT))
            .thenAnswer(i -> timed.beginRead(AccessCacheCatalog.ROLE_PERM_SNAPSHOT));
        doAnswer(i -> {
            CacheReadToken<List<RolePermEntry>> token = i.getArgument(0);
            timed.putBatch(token, i.getArgument(1), i.getArgument(2));
            return null;
        }).when(harness.cache).putBatch(any(CacheReadToken.class), eq(1L), anyMap());
        int size = SqlBatches.BATCH_SIZE + 1;
        Set<Long> roles = LongStream.rangeClosed(1, size).boxed().collect(Collectors.toCollection(LinkedHashSet::new));
        var calls = new AtomicInteger();
        when(harness.grants.selectValidByRoleIds(eq(1L), anySet())).thenAnswer(i -> {
            nanos.set(Duration.ofSeconds(calls.incrementAndGet() == 1 ? 3 : readSeconds).toNanos());
            Set<Long> batch = i.getArgument(1);
            return batch.stream().map(role -> {
                var row = harness.grant(role + 10000, 1, 100L, "VIEW");
                row.setAbstractRoleId(role);
                return row;
            }).toList();
        });
        ResourceListResult result = list(new Roles(roles), PresentationExpansion.NONE);
        assertThat(ids(result.retained())).hasSize(size);
        assertThat(calls.get()).isEqualTo(2);
        var order = inOrder(harness.cache, harness.grants);
        order.verify(harness.cache).beginRead(AccessCacheCatalog.ROLE_PERM_SNAPSHOT);
        order.verify(harness.grants, times(2)).selectValidByRoleIds(eq(1L), anySet());
        verify(harness.cache, times(1)).beginRead(AccessCacheCatalog.ROLE_PERM_SNAPSHOT);
        if (readSeconds < 10) {
            verify(store).putBatch(eq(AccessCacheCatalog.ROLE_PERM_SNAPSHOT), anyMap(), eq(Duration.ofSeconds(2)));
        } else {
            verify(store, never()).putBatch(eq(AccessCacheCatalog.ROLE_PERM_SNAPSHOT), anyMap(), any(Duration.class));
        }
    }

    /** 清单互斥在整份清单上评估：子行同样参与，若提前隐藏它，主授权会错误复活。 */
    @Test
    void should_applyMutexToWholeList_beforeAnyConsumerFiltersOneResource() {
        harness.mutex();
        RoleResourcePermission other = harness.grant(102, 1, 300L, "UPDATE");
        other.setDependOn(999L);
        harness.listRows.addAll(List.of(harness.grant(101, 1, 100L, "VIEW"), other));
        ResourceListResult result = list(PresentationExpansion.NONE);
        assertThat(result.status()).isEqualTo(CollectionStatus.FILTERED_EMPTY);
        assertThat(result.retained()).isEmpty();
        assertThat(result.effectiveOperations()).isEmpty();
        assertThat(result.presentation()).isEmpty();
    }

    @Test
    void should_reportNoMatch_whenSubjectHasRolesButNoGrantRows() {
        assertThat(list(PresentationExpansion.NONE).status()).isEqualTo(CollectionStatus.NO_MATCH);
        assertThat(raw(ReadMode.FRESH_DB).status()).isEqualTo(CollectionStatus.NO_MATCH);
    }

    /** 同一批授权只装载一次条件规则；缓存里已有的规则不再回源。 */
    @Test
    void should_reuseHotConditionAcrossList_whenSameConditionAppearsOnSeveralRows() {
        ConditionRule rule = new ConditionRule(EngineTestHarness.PASSING_CONDITION, true);
        when(harness.cache.getBatch(AccessCacheCatalog.CONDITION_RULES, 1L, Set.of(501L))).thenReturn(Map.of(501L, rule));
        RoleResourcePermission scope = harness.grant(101, 1, null, "VIEW");
        scope.setConditionId(501L);
        RoleResourcePermission instance = harness.grant(102, 1, 100L, "VIEW");
        instance.setConditionId(501L);
        harness.listRows.addAll(List.of(scope, instance));
        ResourceListResult result = list(PresentationExpansion.NONE);
        assertThat(ids(result.retained())).containsExactly(101L, 102L);
        verify(harness.cache, times(1)).getBatch(AccessCacheCatalog.CONDITION_RULES, 1L, Set.of(501L));
        verify(harness.cache, never()).beginRead(AccessCacheCatalog.CONDITION_RULES);
        verifyNoInteractions(harness.conditionMapper);
    }

    /** 展示展开只派生展示行，不改变保留事实；类型码取引擎本次执行解析的映射。 */
    @ParameterizedTest
    @EnumSource(PresentationExpansion.class)
    void should_expandOnlyRequestedDirectionsWithoutChangingFacts_whenProjectionIsEnabled(PresentationExpansion direction) {
        var ancestor = new ResourceEntityMapper.AncestorClosureResult();
        ancestor.setTargetId(100L); ancestor.setClosureId(90L);
        var child = new ResourceEntityMapper.DescendantResult();
        child.setResourceId(100L); child.setDescendantId(110L);
        when(harness.resourceMapper.selectSelfAndAncestorClosureBatch(1L, Set.of(100L))).thenReturn(List.of(ancestor));
        when(harness.resourceMapper.selectDescendantIdsBatch(1L, Set.of(100L))).thenReturn(List.of(child));
        var one = harness.grant(101, 1, 100L, "UPDATE"); one.setGrantSource("MANUAL");
        var two = harness.grant(102, 1, 100L, "UPDATE"); two.setGrantSource("AUTO_DEP"); two.setDependOn(999L); two.setConditionId(500L);
        harness.listRows.addAll(List.of(one, two));
        when(harness.conditionMapper.selectValidByIds(1L, Set.of(500L)))
            .thenReturn(List.of(EngineTestHarness.condition(500, true, EngineTestHarness.PASSING_CONDITION)));
        ResourceListResult result = list(direction);
        assertThat(ids(result.retained())).containsExactly(101L, 102L);
        assertThat(result.retained()).extracting(GrantFact::grantSource).containsExactly("MANUAL", "AUTO_DEP");
        assertThat(result.effectiveOperations()).filteredOn(e -> e.displayedEntityId().equals(100L))
            // 每个授权行先列自身操作，再按目录顺序列它传递覆盖到的操作
            .extracting(EffectiveOperationEntry::operationCode).containsExactly("UPDATE", "VIEW", "UPDATE", "VIEW");
        var expectedOperations = new ArrayList<>(List.of(
            tuple(100L, Derivation.ORIGINAL, "UPDATE", "UPDATE"),
            tuple(100L, Derivation.OPERATION_COVERAGE, "UPDATE", "VIEW")));
        if (direction.parents()) {
            expectedOperations.add(tuple(90L, Derivation.PARENT, "UPDATE", "UPDATE"));
            expectedOperations.add(tuple(90L, Derivation.PARENT, "UPDATE", "VIEW"));
        }
        if (direction.children()) {
            expectedOperations.add(tuple(110L, Derivation.CHILD, "UPDATE", "UPDATE"));
            expectedOperations.add(tuple(110L, Derivation.CHILD, "UPDATE", "VIEW"));
        }
        for (long permissionId : List.of(101L, 102L)) {
            assertThat(result.effectiveOperations()).filteredOn(e -> e.sourcePermissionId().equals(permissionId))
                .extracting(EffectiveOperationEntry::displayedEntityId, EffectiveOperationEntry::derivation,
                    EffectiveOperationEntry::grantedOperationCode, EffectiveOperationEntry::operationCode)
                .containsExactlyInAnyOrderElementsOf(expectedOperations);
        }
        Set<Long> expected = new LinkedHashSet<>(Set.of(100L));
        if (direction.parents()) expected.add(90L);
        if (direction.children()) expected.add(110L);
        assertThat(result.presentation()).extracting(PresentationEntry::displayedEntityId).containsOnlyElementsOf(expected);
        // 展示投影恒有 ORIGINAL 行（保留事实自身），展开方向再各加一行
        assertThat(result.presentation()).hasSize(expected.size() * 2);
        assertThat(result.descriptions().operations()).containsKeys(11L, 12L);
        assertThat(result.resourceTypeCodes()).containsEntry(1, "REPORT");
        verify(harness.resourceMapper, times(direction.parents() ? 1 : 0)).selectSelfAndAncestorClosureBatch(anyLong(), anySet());
        verify(harness.resourceMapper, times(direction.children() ? 1 : 0)).selectDescendantIdsBatch(anyLong(), anySet());
        // 带条件的授权行先按自身资源取编码（条件绑定 resource.code，T-ACCESS-175），其余展示实体再装载描述；
        // 同一实体经请求内记忆只读一次
        verify(harness.resources).selectValidByIds(1L, Set.of(100L));
        Set<Long> remaining = new LinkedHashSet<>(expected);
        remaining.remove(100L);
        if (!remaining.isEmpty()) {
            verify(harness.resources).selectValidByIds(1L, remaining);
        }
    }

    /** 二十种资源类型的清单一次装载全部类型目录与类型码。 */
    @Test
    void should_batchTwentyOutputTypesOnce_whenListNeedsAncillaryDefinitions() {
        harness.resetCatalog();
        List<RoleResourcePermission> rows = new ArrayList<>();
        for (int type = 1; type <= 20; type++) {
            harness.op(type, type, "VIEW");
            rows.add(harness.grant(100 + type, type, null, "VIEW"));
        }
        harness.listRows.addAll(rows);
        ResourceListResult result = list(PresentationExpansion.NONE);
        assertThat(result.descriptions().operations()).hasSize(20);
        assertThat(result.effectiveOperations()).hasSize(20);
        assertThat(result.resourceTypeCodes()).hasSize(2);
        verify(harness.operations).selectCatalogsByResourceTypes(eq(1L), argThat(types -> types.size() == 20));
        verifyNoMoreInteractions(harness.operations);
        verify(harness.types).batchResolveTypeCodesCached(eq(1L), eq("resource_type"), argThat(values -> values.size() == 20));
        verifyNoInteractions(harness.conditionMapper, harness.resources, harness.resourceMapper);
    }

    @Test
    void should_wrapTechnicalFailureAsQueryExecutionException_whenDescriptionReadFails() {
        harness.listRows.add(harness.grant(101, 1, 100L, "VIEW"));
        when(harness.resources.selectValidByIds(1L, Set.of(100L))).thenThrow(new IllegalStateException("description database down"));
        assertThatThrownBy(() -> list(PresentationExpansion.NONE)).isInstanceOf(QueryExecutionException.class)
            .hasMessageContaining("技术故障").hasRootCauseMessage("description database down");
    }

    /** 条件引用不一致属存储损坏：原始行读取只诊断、原样返回不改写事实；评估面剔除这些行。 */
    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void should_diagnoseBrokenConditionWithoutNormalizingFacts_whenRowsAreReadAsRaw(boolean declaredConditional) {
        Long conditionId = declaredConditional ? null : 500L;
        var broken = new RolePermEntry(101L, 10L, 100L, null, 1, 11L, null, "MANUAL", true, conditionId, declaredConditional, null, false);
        when(harness.cache.getBatch(eq(AccessCacheCatalog.ROLE_PERM_SNAPSHOT), eq(1L), anySet()))
            .thenReturn(Map.of(10L, List.of(broken)));
        var logger = (org.apache.logging.log4j.core.Logger) org.apache.logging.log4j.LogManager.getLogger(PolicyEvaluator.class);
        List<String> diagnostics = new ArrayList<>();
        var appender = new org.apache.logging.log4j.core.appender.AbstractAppender("condition-reference-test", null,
            null, true, org.apache.logging.log4j.core.config.Property.EMPTY_ARRAY) {
            @Override public void append(org.apache.logging.log4j.core.LogEvent event) {
                diagnostics.add(event.getMessage().getFormattedMessage());
            }
        };
        appender.start();
        logger.addAppender(appender);
        try {
            RawFactsResult preserved = raw(ReadMode.CACHED_SNAPSHOT);
            assertThat(preserved.status()).isEqualTo(CollectionStatus.PRESENT);
            assertThat(preserved.facts()).singleElement().satisfies(f -> {
                assertThat(f.hasCondition()).isEqualTo(declaredConditional);
                assertThat(f.conditionId()).isEqualTo(conditionId);
            });
            assertThat(diagnostics).anyMatch(message -> message.contains("Inconsistent condition reference"));
            ResourceListResult evaluated = list(PresentationExpansion.NONE);
            assertThat(evaluated.status()).isEqualTo(CollectionStatus.FILTERED_EMPTY);
            assertThat(evaluated.retained()).isEmpty();
            assertThat(evaluated.effectiveOperations()).isEmpty();
            verifyNoInteractions(harness.conditionMapper, harness.rules);
        } finally {
            logger.removeAppender(appender);
            appender.stop();
        }
    }

    /** 评估面与原始行口径分离：评估面先摘掉条件不通过的行再判互斥；原始行读取保留存储形态。 */
    @Test
    void should_keepRawRowsAndEvaluatedRowsApart_whenConditionsAndDependentsAreInvolved() {
        harness.mutex();
        RoleResourcePermission failed = harness.grant(102, 1, 100L, "UPDATE");
        failed.setConditionId(500L);
        harness.listRows.addAll(List.of(harness.grant(101, 1, 100L, "VIEW"), failed, dependent(103, 100L, 999)));
        assertThat(ids(list(PresentationExpansion.NONE).retained())).containsExactly(101L, 103L);
        assertThat(ids(raw(ReadMode.FRESH_DB).facts())).containsExactly(101L, 102L, 103L);
        verify(harness.conditionMapper, times(1)).selectValidByIds(1L, Set.of(500L));
    }

    /** 原始行读取不评估：不读条件规则、不读互斥规则、不读操作目录，也不碰快照；依赖父权限的子行原样保留。 */
    @Test
    void should_notLoadConditionRules_whenAllRowsAreReadAsRaw() {
        RoleResourcePermission conditional = harness.grant(101, 1, 100L, "VIEW");
        conditional.setConditionId(500L);
        harness.listRows.addAll(List.of(conditional, dependent(102, 300L, 999)));
        RawFactsResult result = raw(ReadMode.FRESH_DB);
        assertThat(result.status()).isEqualTo(CollectionStatus.PRESENT);
        assertThat(result.facts()).extracting(GrantFact::permissionId, GrantFact::dependOn, GrantFact::conditionId)
            .containsExactly(tuple(101L, null, 500L), tuple(102L, 999L, null));
        verify(harness.grants).selectValidByRoleIds(1L, Set.of(10L));
        verifyNoInteractions(harness.cache, harness.operations, harness.resources, harness.resourceMapper,
            harness.conditionMapper, harness.rules);
    }

    /** Roles 视角原样采用：不解析用户、不做角色互斥过滤。 */
    @Test
    void should_returnBothExplicitRolesFacts_withoutApplyingUserRoleMutex() {
        var a = harness.grant(101, 1, 100L, "VIEW");
        var b = harness.grant(102, 1, 300L, "VIEW");
        b.setAbstractRoleId(20L);
        harness.listRows.addAll(List.of(a, b));
        RawFactsResult result = raw(new Roles(Set.of(10L, 20L)), ReadMode.FRESH_DB);
        assertThat(result.facts()).extracting(GrantFact::roleId).containsExactlyInAnyOrder(10L, 20L);
        verify(harness.grants).selectValidByRoleIds(1L, Set.of(10L, 20L));
        verifyNoInteractions(harness.subjects, harness.rules);
        assertThat(harness.evidenceLines()).isEmpty();
    }

    // ===== 数据范围 =====

    /** 评估把覆盖范围操作的授权全部摘光时给出 EMPTY（有覆盖但无对象），不压成 DENIED。 */
    @Test
    void should_returnEmptyAndKeepRawDefinitions_whenConditionsRemoveEveryCoveringGrant() {
        var covering = harness.grant(101, 1, 100L, "UPDATE");
        covering.setConditionId(500L);
        harness.listRows.addAll(List.of(harness.grant(201, 1, 200L, "VIEW"), covering));
        ScopeResult result = queryScopes(reportParent(), REPORT_VIEW);
        assertThat(result.status()).isEqualTo(ScopeStatus.GRANTED);
        assertThat(result.groups()).singleElement().satisfies(group -> assertThat(group.mode()).isEqualTo(ScopeMode.EMPTY));
        assertThat(result.descriptions().operations()).containsKeys(11L, 12L);
        verify(harness.conditionMapper).selectValidByIds(1L, Set.of(500L));
        verify(harness.operations).selectCatalogsByResourceTypes(1L, Set.of(1));
        verifyNoInteractions(harness.roleMapper);
    }

    @Test
    void should_returnDenied_whenRawDoesNotCoverOrRequestedOperationIsUnknown() {
        var uncovered = new TypeOperation("REPORT", "EXPORT");
        var unknown = new TypeOperation("REPORT", "UNKNOWN");
        var missing = new TypeOperation("UNKNOWN", "VIEW");
        harness.listRows.addAll(List.of(harness.grant(201, 1, 200L, "VIEW"), harness.grant(101, 1, 100L, "VIEW")));
        ScopeResult result = queryScopes(reportParent(), uncovered, unknown, missing);
        assertThat(result.status()).isEqualTo(ScopeStatus.GRANTED);
        assertThat(result.groups()).extracting(ScopeGroup::mode).containsOnly(ScopeMode.DENIED);
        assertThat(result.groups()).extracting(ScopeGroup::requirement).containsExactly(uncovered, unknown, missing);
    }

    /** 保留的整类授权覆盖范围操作时直接给 ALL，不展开业务实例。 */
    @Test
    void should_preferAllWithoutExpandingBusinessInstances_whenRetainedScopeAllCovers() {
        harness.listRows.add(harness.grant(101, 1, null, "UPDATE"));
        ScopeResult result = queryScopes(reportParent(), REPORT_VIEW);
        ScopeGroup group = result.groups().getFirst();
        assertThat(group.mode()).isEqualTo(ScopeMode.ALL);
        assertThat(group.items()).isEmpty();
        assertThat(result.matchedParentOperations()).containsExactly("VIEW");
        verifyNoInteractions(harness.resources, harness.resourceMapper);
    }

    @Test
    void should_returnEmpty_whenRetainedInstancesNoLongerExist() {
        harness.listRows.addAll(List.of(harness.grant(201, 1, 200L, "VIEW"), harness.grant(101, 1, 100L, "VIEW")));
        ScopeResult result = queryScopes(reportParent(), REPORT_VIEW);
        assertThat(result.status()).isEqualTo(ScopeStatus.GRANTED);
        assertThat(result.groups().getFirst().mode()).isEqualTo(ScopeMode.EMPTY);
        verify(harness.resources).selectValidByIds(1L, Set.of(100L, 200L));
    }

    /** 同一资源的多条授权不合并；资源描述按（编码, 编码类型）去重且是装载时点的快照。 */
    @Test
    void should_deduplicateResourceTuplesWithoutMergingGrantFacts_whenSameResourceHasMultipleSources() {
        var first = describedResource(100, "sys:user", "default");
        var second = describedResource(200, "sys", "user:default");
        when(harness.resources.selectValidByIds(1L, Set.of(100L, 200L))).thenReturn(List.of(first, second));
        harness.listRows.addAll(List.of(harness.grant(101, 1, 100L, "VIEW"), harness.grant(102, 1, 100L, "UPDATE"),
            harness.grant(103, 1, 200L, "VIEW")));
        ScopeResult result = queryScopes(reportParent(), REPORT_VIEW);
        first.setName("changed after projection"); first.setCode("changed");
        ScopeGroup group = result.groups().getFirst();
        assertThat(group.mode()).isEqualTo(ScopeMode.INSTANCE);
        assertThat(group.items()).extracting(ScopeItem::code).containsExactly("sys:user", "sys");
        assertThat(group.items().getFirst().name()).isEqualTo("report-100");
        assertThat(group.items().getFirst().codeType()).isEqualTo("default");
        assertThat(ids(result.retained())).containsExactly(101L, 102L, 103L);
        assertThatThrownBy(() -> result.descriptions().resources().clear()).isInstanceOf(UnsupportedOperationException.class);
    }

    /** 主资源权限判定与范围授权同源：清单里的主授权行通过后，子授权行只在其父授权通过的范围内计入。 */
    @Test
    void should_bindDependentsToPassedParentGrants_whenScopesCollected() {
        harness.listRows.addAll(List.of(harness.grant(201, 1, null, "VIEW"), harness.grant(101, 1, 100L, "VIEW"),
            dependent(102, 300L, 201), dependent(103, 400L, 999)));
        ScopeResult result = queryScopes(reportParent(), new TypeOperation("REPORT", "EXPORT"));
        assertThat(result.status()).isEqualTo(ScopeStatus.GRANTED);
        assertThat(ids(result.raw())).containsExactly(201L, 101L, 102L);
        assertThat(ids(result.retained())).containsExactly(201L, 101L, 102L);
        assertThat(result.matchedParentOperations()).containsExactly("VIEW");
        // 只读这一份清单：主资源权限判定不再点查类型级/实例授权
        verify(harness.grants).selectValidByRoleIds(1L, Set.of(10L));
        verifyNoMoreInteractions(harness.grants);
    }

    @Test
    void should_stopWholeScopeAtParentGate_withoutReportingSuccessfulEmptyCollection() {
        // 主授权挂在别的主资源（@100）上，且条件不可用：对 @200 的父判定没有候选
        var main = harness.grant(101, 1, 100L, "VIEW");
        main.setConditionId(501L);
        harness.listRows.add(main);
        ScopeResult result = queryScopes(reportParent(), REPORT_VIEW);
        assertThat(result.status()).isEqualTo(ScopeStatus.NO_PERMISSION);
        assertThat(result.groups()).singleElement().satisfies(group -> assertThat(group.mode()).isEqualTo(ScopeMode.DENIED));
        assertThat(result.matchedParentOperations()).isEmpty();
        assertThat(result.raw()).isEmpty();
        assertThat(result.retained()).isEmpty();
        verifyNoInteractions(harness.conditionMapper, harness.resources);
    }

    /** 主资源权限判定照常执行条件与权限互斥：主授权互相冲突时不收集范围，并留下一条冲突证据。 */
    @Test
    void should_enforceParentMutex_whenScopesAreCollected() {
        harness.mutex();
        harness.listRows.addAll(List.of(harness.grant(201, 1, 200L, "VIEW"), harness.grant(202, 1, 200L, "UPDATE"),
            harness.grant(101, 1, 100L, "VIEW")));
        ScopeResult result = queryScopes(reportParent(), REPORT_VIEW);
        assertThat(result.status()).isEqualTo(ScopeStatus.NO_PERMISSION);
        verify(harness.rules, times(1)).selectByConflictType(1L, "PERM_MUTEX");
        assertThat(harness.evidenceLines()).singleElement().asString()
            .contains("item=parent#1").contains("affected=[scopes]");
    }

    /** 清单为空时主资源权限判定必不通过：整体拒绝，且不解析任何操作。 */
    @Test
    void should_denyWholeScopeWithoutResolvingOperations_whenListIsEmpty() {
        ScopeResult result = queryScopes(reportParent(), REPORT_VIEW);
        assertThat(result.status()).isEqualTo(ScopeStatus.NO_PERMISSION);
        assertThat(result.groups()).singleElement().satisfies(group -> assertThat(group.mode()).isEqualTo(ScopeMode.DENIED));
        verify(harness.grants).selectValidByRoleIds(1L, Set.of(10L));
        verifyNoMoreInteractions(harness.grants);
        verifyNoInteractions(harness.operations, harness.resources, harness.conditionMapper, harness.rules, harness.types);
    }

    /** 读源一致性（2026-12-09 拍板）：主资源权限判定与范围授权读同一份数据——快照里主授权仍在（库里已撤）时，
     *  快照读取仍给范围；直查数据库则整体拒绝。撤权靠提交后的失效广播生效。 */
    @Test
    void should_readParentAndScopeFromTheSameSource_whenSnapshotIsStale() {
        var warm = List.of(EngineTestHarness.entry(harness.grant(201, 1, 200L, "VIEW")),
            EngineTestHarness.entry(harness.grant(101, 1, 100L, "VIEW")));
        when(harness.cache.getBatch(AccessCacheCatalog.ROLE_PERM_SNAPSHOT, 1L, Set.of(10L))).thenReturn(Map.of(10L, warm));
        when(harness.resources.selectValidByIds(1L, Set.of(100L, 200L))).thenReturn(List.of(
            describedResource(100, "child", "default"), describedResource(200, "parent", "default")));
        // 数据库里主授权已撤销，快照尚未失效
        harness.listRows.add(harness.grant(101, 1, 100L, "VIEW"));
        ScopeResult snapshot = queryScopes(reportParent(), REPORT_VIEW);
        assertThat(snapshot.status()).isEqualTo(ScopeStatus.GRANTED);
        assertThat(snapshot.groups().getFirst().mode()).isEqualTo(ScopeMode.INSTANCE);
        assertThat(snapshot.groups().getFirst().items()).extracting(ScopeItem::code).containsExactly("parent", "child");
        ScopeResult fresh = queryScopes(new Roles(Set.of(EngineTestHarness.ROLE)), reportParent(), ReadMode.FRESH_DB, REPORT_VIEW);
        assertThat(fresh.status()).isEqualTo(ScopeStatus.NO_PERMISSION);
        verify(harness.grants).selectValidByRoleIds(1L, Set.of(10L));
        verify(harness.cache, times(1)).getBatch(eq(AccessCacheCatalog.ROLE_PERM_SNAPSHOT), eq(1L), anySet());
        // 两种读取都不点查类型级/实例授权，直查数据库也不碰快照
        verify(harness.grants, never()).selectScopeAllPermsByOperationsBatch(anyLong(), anySet(), anyList());
        verify(harness.grants, never()).selectInstancePermsByOperationsBatch(anyLong(), anySet(), anySet(), anyList());
        verify(harness.cache, never()).beginRead(any(CacheCatalogEntry.class));
    }

    // ===== 观测与主体 =====

    @Test
    void should_countStageOutcomes_whenMetricsBound() {
        QueryEngineMetrics metrics = mock(QueryEngineMetrics.class);
        harness.close();
        harness = new EngineTestHarness(metrics);
        scopes = harness.scopes();
        harness.listRows.add(harness.grant(101, 1, 100L, "VIEW"));
        list(new Roles(Set.of()), PresentationExpansion.NONE);
        list(PresentationExpansion.NONE);
        // 主授权挂在别的主资源上：主资源权限判定未通过
        scopes.queryScopes(new ScopeRequest(EngineTestHarness.TENANT, new Roles(Set.of(EngineTestHarness.ROLE)), CallerContext.of(null),
            reportParent(), List.of(REPORT_VIEW), ReadMode.CACHED_SNAPSHOT));
        verify(metrics).itemStage(QueryEngineMetrics.SelectionKind.GRANT_LIST, Stage.GRANT_LIST,
            QueryEngineMetrics.StageOutcome.SKIPPED_NO_ROLE);
        verify(metrics).itemStage(QueryEngineMetrics.SelectionKind.GRANT_LIST, Stage.GRANT_LIST,
            QueryEngineMetrics.StageOutcome.COMPLETED);
        verify(metrics).itemStage(QueryEngineMetrics.SelectionKind.GRANT_LIST, Stage.GRANT_LIST,
            QueryEngineMetrics.StageOutcome.SKIPPED_PARENT_DENIED);
        verify(metrics, times(3)).executionCompleted(eq(QueryEngineMetrics.ExecutionOutcome.SUCCESS), anyLong());
        verifyNoMoreInteractions(metrics);
    }

    /** 清单主体为 User 时有效角色只解析一次并叠加角色互斥过滤，命中只留证据不另发通知。 */
    @Test
    void should_resolveUserRolesOnceForTheWholeList() {
        when(harness.subjects.resolveEffectiveRoles(1L, 1000L)).thenReturn(Set.of(10L, 20L));
        when(harness.cache.get(AccessCacheCatalog.ROLE_MUTEX_RULE, 1L, "all")).thenReturn("[{\"first\":10,\"second\":20}]");
        harness.listRows.add(harness.grant(101, 1, 100L, "VIEW"));
        ResourceListResult result = list(new User(1000L), PresentationExpansion.NONE);
        assertThat(result.status()).isEqualTo(CollectionStatus.NO_ROLE);
        verify(harness.subjects, times(1)).resolveEffectiveRoles(1L, 1000L);
        assertThat(harness.evidenceLines()).hasSize(1);
        verifyNoInteractions(harness.grants);
    }
}
