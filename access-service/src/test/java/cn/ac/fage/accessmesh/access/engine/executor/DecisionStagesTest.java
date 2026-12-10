package cn.ac.fage.accessmesh.access.engine.executor;

import cn.ac.fage.accessmesh.access.engine.kernel.ByCode;
import cn.ac.fage.accessmesh.access.engine.kernel.ByEntityId;
import cn.ac.fage.accessmesh.access.engine.kernel.CallerContext;
import cn.ac.fage.accessmesh.access.engine.kernel.DenyReason;
import cn.ac.fage.accessmesh.access.engine.kernel.EngineLimits;
import cn.ac.fage.accessmesh.access.engine.kernel.EngineTestHarness;
import cn.ac.fage.accessmesh.access.engine.kernel.ParentRequirement;
import cn.ac.fage.accessmesh.access.engine.kernel.QueryEngineMetrics;
import cn.ac.fage.accessmesh.access.engine.kernel.QueryExecutionException;
import cn.ac.fage.accessmesh.access.engine.kernel.Roles;
import cn.ac.fage.accessmesh.access.engine.kernel.RunContext.SubjectResolution;
import cn.ac.fage.accessmesh.access.engine.kernel.Stage;
import cn.ac.fage.accessmesh.access.engine.kernel.Subject;
import cn.ac.fage.accessmesh.access.engine.kernel.TargetClause;
import cn.ac.fage.accessmesh.access.engine.kernel.TypeOperation;
import cn.ac.fage.accessmesh.access.engine.kernel.User;
import cn.ac.fage.accessmesh.access.engine.util.PermResultUtils;
import cn.ac.fage.accessmesh.access.grant.entity.RoleResourcePermission;
import cn.ac.fage.accessmesh.access.infrastructure.cache.AccessCacheCatalog;
import cn.ac.fage.accessmesh.access.resource.mapper.ResourceEntityMapper;
import cn.ac.fage.accessmesh.common.cache.CacheProperties;
import cn.ac.fage.accessmesh.common.cache.CacheReadToken;
import cn.ac.fage.accessmesh.common.cache.DefaultCacheService;
import cn.ac.fage.accessmesh.common.cache.spi.DistributedCacheStore;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import tools.jackson.databind.JsonNode;

import java.time.Duration;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicLong;
import java.util.stream.LongStream;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

/** 判定执行器：真实共享内核与条件/互斥能力，只有存储边界被替换。 */
class DecisionStagesTest {
    private static final LocalDateTime FIXED_AT = LocalDateTime.of(2004, 1, 2, 2, 0);
    private static final TypeOperation REPORT_VIEW = new TypeOperation("REPORT", "VIEW");

    private EngineTestHarness harness = new EngineTestHarness();
    private DecisionExecutor engine = harness.decisions();

    @AfterEach
    void close() {
        harness.close();
    }

    private void setup(EngineLimits limits) {
        harness.close();
        harness = new EngineTestHarness(limits);
        engine = harness.decisions();
    }

    private static EngineLimits budgetLimits(long grants, long candidates, long output) {
        return new EngineLimits(0, grants, 0, candidates, output, 0, 0, 0, 0, 0, 0, Duration.ZERO);
    }

    static TargetClause clause(long id) {
        return new TargetClause(REPORT_VIEW, new ByEntityId(id));
    }

    /** 实例目标：不沿祖先链，不带主资源上下文。 */
    static DecisionTarget item(String key, TargetClause... clauses) {
        return new DecisionTarget(key, List.of(clauses), false, null, false);
    }

    /** 实例目标：沿同类型祖先链取授权。 */
    static DecisionTarget inherit(String key, TargetClause... clauses) {
        return new DecisionTarget(key, List.of(clauses), true, null, false);
    }

    /** 带诊断轨迹的目标。 */
    static DecisionTarget traced(DecisionTarget target) {
        return new DecisionTarget(target.key(), target.clauses(), target.inheritAncestors(), target.parentContext(), true);
    }

    static ParentRequirement reportParent() {
        return new ParentRequirement("REPORT", new ByEntityId(200), Set.of("VIEW"));
    }

    /** 子权限目标：REPORT:EXPORT @entity（操作 13，不被父操作的整类授权直接覆盖），主资源上下文=REPORT:VIEW @200。 */
    static DecisionTarget child(String key, long entity) {
        return new DecisionTarget(key, List.of(childClause(entity)), false, reportParent(), true);
    }

    static TargetClause childClause(long entity) {
        return new TargetClause(new TypeOperation("REPORT", "EXPORT"), new ByEntityId(entity));
    }

    /** 依赖父授权的子权限行：REPORT:EXPORT @entity，dependOn=parentId。 */
    private RoleResourcePermission dependent(long id, Long entity, long parentId) {
        RoleResourcePermission row = harness.grant(id, 1, entity, "EXPORT");
        row.setDependOn(parentId);
        return row;
    }

    DecisionBatchResult execute(Subject subject, DecisionTarget... targets) {
        return engine.check(new DecisionRequest(EngineTestHarness.TENANT, subject, CallerContext.of("127.0.0.1"), List.of(targets)));
    }

    DecisionBatchResult execute(DecisionTarget... targets) {
        return execute(new Roles(Set.of(EngineTestHarness.ROLE)), targets);
    }

    private static DecisionOutcome only(DecisionBatchResult result) {
        return result.outcomes().values().iterator().next();
    }

    // ===== 结构与空主体 =====

    @Test
    void should_returnEmptyResultWithServerClock_whenTargetsEmpty() {
        DecisionBatchResult result = execute(new Roles(Set.of()));

        assertThat(result.outcomes()).as("空请求零权限 I/O 返回空结果").isEmpty();
        assertThat(result.evaluatedAt()).isEqualTo(FIXED_AT);
        assertThat(result.executionId()).isNotBlank();
        verifyNoInteractions(harness.subjects, harness.grants, harness.types, harness.operations);
    }

    @Test
    void should_returnDecisionNoRole_whenRolesSubjectEmpty() {
        DecisionBatchResult result = execute(new Roles(Set.of()), traced(item("k1", clause(100))));

        DecisionOutcome decision = result.outcome("k1");
        assertThat(decision.allowed()).isFalse();
        assertThat(decision.reason()).isEqualTo(DenyReason.NO_ROLE);
        assertThat(decision.matchedRoleIds()).as("拒绝项公开命中集保持空").isEmpty();
        assertThat(decision.matchedPermissionIds()).isEmpty();
        assertThat(decision.conditionEvaluated()).isFalse();
        assertThat(decision.explain().subjectResolution()).isEqualTo(SubjectResolution.EXPLICIT_ROLES);
        assertThat(decision.explain().stages()).isEmpty();
        assertThat(decision.explain().parent()).as("无角色短路时主资源权限判定未触发").isNull();
        verifyNoInteractions(harness.grants, harness.types, harness.operations, harness.rules);
    }

    @Test
    void should_returnTwoResultsInInputOrder_whenTwoKeysShareSameTarget() {
        DecisionBatchResult result = execute(new Roles(Set.of()), item("key-a", clause(100)), item("key-b", clause(100)));

        assertThat(result.outcomes().keySet()).containsExactly("key-a", "key-b");
        assertThat(result.outcomes().values()).allSatisfy(outcome -> assertThat(outcome.reason()).isEqualTo(DenyReason.NO_ROLE));
    }

    @Test
    void should_createFreshRunStatePerExecute_whenEngineInvokedConsecutively() {
        DecisionBatchResult first = execute(item("x", clause(100)));
        DecisionBatchResult second = execute(item("x", clause(100)));

        assertThat(first.executionId()).isNotEqualTo(second.executionId());
        assertThat(second.evaluatedAt()).isEqualTo(FIXED_AT);
    }

    @Test
    void should_notChangeExecutionInput_whenSourceCollectionsMutatedAfterConstruction() {
        List<DecisionTarget> source = new ArrayList<>(List.of(item("k1", clause(100))));
        DecisionRequest request = new DecisionRequest(EngineTestHarness.TENANT, new Roles(Set.of()), CallerContext.of(null), source);

        source.clear();
        source.add(item("other", clause(100)));
        DecisionBatchResult after = engine.check(request);

        assertThat(after.outcomes().keySet()).containsExactly("k1");
    }

    /** Roles 视角原样采用：不解析用户、不读角色互斥规则（权限互斥规则照常参与判定）；角色顺序原样传给批量授权读取。 */
    @Test
    void should_resolveExplicitRolesVerbatim_whenRolesSubjectWithMutexPair() {
        harness.instanceRows.add(harness.grant(101, 1, 100L, "VIEW"));
        RoleResourcePermission other = harness.grant(102, 1, 100L, "VIEW");
        other.setAbstractRoleId(20L);
        harness.instanceRows.add(other);

        DecisionBatchResult result = execute(new Roles(new LinkedHashSet<>(List.of(20L, 10L))), item("roles", clause(100)));

        assertThat(result.outcome("roles").matchedRoleIds()).containsExactlyInAnyOrder(10L, 20L);
        verifyNoInteractions(harness.subjects);
        verify(harness.cache, never()).get(eq(AccessCacheCatalog.ROLE_MUTEX_RULE), anyLong(), any());
        verify(harness.rules, never()).selectByConflictType(anyLong(), eq("ROLE_MUTEX"));
        assertThat(harness.evidenceLines()).isEmpty();
    }

    // ===== 规模观测与故障边界 =====

    /** 候选配对跨观测线继续完整求值，逐目标结果完整返回。 */
    @Test
    void should_completeWholeBatchAcrossCandidateObservationLine_whenThresholdExceeded() {
        setup(budgetLimits(0, 1, 0));
        harness.instanceRows.add(harness.grant(101, 1, 1L, "VIEW"));
        harness.instanceRows.add(harness.grant(102, 1, 2L, "VIEW"));
        DecisionBatchResult result = execute(item("first", clause(1)), item("second", clause(2)));
        assertThat(result.outcome("first").matchedPermissionIds()).containsExactly(101L);
        assertThat(result.outcome("second").matchedPermissionIds()).containsExactly(102L);
    }

    /** 中途技术故障仍整批失败，且已确认阶段的证据照常提交。 */
    @Test
    void should_keepConfirmedAuditAndFailWholeExecution_whenLaterGrantLoadFails() {
        harness.scopeRows.add(harness.grant(101, 1, null, "VIEW"));
        harness.scopeRows.add(harness.grant(102, 1, null, "UPDATE"));
        harness.instanceRows.add(harness.grant(103, 1, 1L, "VIEW"));
        harness.mutex();
        when(harness.grants.selectInstancePermsByOperationsBatch(eq(1L), anySet(), anySet(), anyList()))
            .thenThrow(new IllegalStateException("grant db down"));

        assertThatThrownBy(() -> execute(item("x", clause(1), clause(2), clause(3))))
            .isInstanceOf(QueryExecutionException.class).hasRootCauseMessage("grant db down");
        assertThat(harness.evidenceLines()).singleElement().asString().contains("EXECUTION_ERROR_AFTER_CONFIRMED_STAGE");
    }

    /** 每次执行独立观测累计；判定不装载任何描述。 */
    @Test
    void should_startNewBudgetEachTimeAndAvoidDescriptionWork_forDecisions() {
        setup(budgetLimits(1, 1, 1));
        harness.instanceRows.add(harness.grant(101, 1, 100L, "VIEW"));
        assertThat(execute(item("first", clause(100))).outcome("first").allowed()).isTrue();
        assertThat(execute(item("second", clause(100))).outcome("second").allowed()).isTrue();
        verifyNoInteractions(harness.resources, harness.roleMapper);
    }

    @Test
    void should_discardPreviousReadMemory_whenNewExecuteFollowsWrite() {
        assertThat(only(execute(item("x", clause(100)))).allowed()).isFalse();
        harness.instanceRows.add(harness.grant(101, 1, 100L, "VIEW"));
        DecisionBatchResult first = execute(item("x", clause(100)));
        harness.instanceRows.clear();
        DecisionBatchResult second = execute(item("x", clause(100)));
        assertThat(first.outcome("x").allowed()).isTrue();
        assertThat(second.outcome("x").allowed()).isFalse();
        assertThat(first.executionId()).isNotEqualTo(second.executionId());
    }

    @Test
    void should_preserveTechnicalFailureAndReleaseMemory_whenLaterStageReadFails() {
        // 类型级候选条件不通过：不短路，继续实例阶段
        RoleResourcePermission failedScope = harness.grant(101, 1, null, "VIEW");
        failedScope.setConditionId(500L);
        harness.scopeRows.add(failedScope);
        var failure = new org.springframework.dao.DataAccessResourceFailureException("db unavailable");
        when(harness.grants.selectInstancePermsByOperationsBatch(eq(1L), anySet(), anySet(), anyList())).thenThrow(failure);
        assertThatThrownBy(() -> execute(item("x", clause(100)))).isInstanceOf(QueryExecutionException.class).hasCause(failure);
        when(harness.grants.selectInstancePermsByOperationsBatch(eq(1L), anySet(), anySet(), anyList()))
            .thenReturn(List.of(harness.grant(102, 1, 100L, "VIEW")));
        // 失败执行的运行态已释放：恢复后的新执行读到实例行
        assertThat(only(execute(item("x", clause(100)))).matchedPermissionIds()).containsExactly(102L);
        verify(harness.grants, times(2)).selectScopeAllPermsByOperationsBatch(eq(1L), anySet(), anyList());
    }

    // ===== 阶段：类型级与实例 =====

    /** 类型级授权足以判定时不再读实例行，也不解析实例编码。 */
    @Test
    void should_skipInstanceResolution_whenScopeAllSufficesForDecision() {
        harness.scopeRows.add(harness.grant(101, 1, null, "VIEW"));
        TargetClause unknown = new TargetClause(REPORT_VIEW, new ByCode("unknown", null, null));
        DecisionBatchResult result = execute(traced(item("scope", unknown)));
        assertThat(result.outcome("scope").allowed()).isTrue();
        assertThat(result.outcome("scope").explain().stages())
            .as("诊断轨迹只列实际执行阶段；类型级短路的实例阶段不出现")
            .extracting(DecisionExplain.StageTrace::stage).containsExactly(Stage.TYPE_GRANT);
        verifyNoInteractions(harness.resources, harness.resourceMapper, harness.roleMapper, harness.conditionMapper);
        verify(harness.grants, never()).selectInstancePermsByOperationsBatch(anyLong(), anySet(), anySet(), anyList());
    }

    @Test
    void should_ignoreInstancesAndDependentScopeAll_whenCheckingTypeLevel() {
        harness.instanceRows.add(harness.grant(101, 1, 100L, "VIEW"));
        RoleResourcePermission child = harness.grant(102, 1, null, "VIEW");
        child.setDependOn(999L);
        harness.scopeRows.add(child);
        DecisionBatchResult result = execute(DecisionTarget.typeLevel("type", List.of(REPORT_VIEW)));
        assertThat(result.outcome("type").reason()).isEqualTo(DenyReason.NO_PERMISSION);
        verify(harness.grants, never()).selectInstancePermsByOperationsBatch(anyLong(), anySet(), anySet(), anyList());
    }

    @Test
    void should_distinguishTypeSelectionFromTargetParentExclusion_whenOnlyDependentScopeAllExists() {
        RoleResourcePermission child = harness.grant(102, 1, null, "VIEW");
        child.setDependOn(999L);
        harness.scopeRows.add(child);
        DecisionBatchResult result = execute(DecisionTarget.typeLevel("type", List.of(REPORT_VIEW)), item("target", clause(100)));
        assertThat(result.outcome("type").reason()).isEqualTo(DenyReason.NO_PERMISSION);
        assertThat(result.outcome("target").reason()).isEqualTo(DenyReason.DEPENDENT_NOT_IN_PARENT_CONTEXT);
    }

    /** 类型级阶段绑定具体实例的 resource.code：整类授权挂 resource.code 条件时，ByCode 与 ByEntityId 均正确求值，TypeOnly 保持 fail-closed。 */
    @Test
    void should_bindResourceCodeInTypeGrantStage_forByCodeAndByEntityId_whileKeepingTypeOnlyDenied() {
        RoleResourcePermission scope = harness.grant(101, 1, null, "VIEW");
        scope.setInlineCondition("resource.code.startsWith('HR-')");
        harness.scopeRows.add(scope);

        var entity = new cn.ac.fage.accessmesh.access.resource.entity.ResourceEntity();
        entity.setId(100L);
        entity.setResourceType(1);
        entity.setCode("HR-100");
        entity.setCodeType("default");
        entity.setName("HR 报表");
        when(harness.resources.selectValidByIds(1L, Set.of(100L))).thenReturn(List.of(entity));

        DecisionBatchResult result = execute(
            item("matchCode", new TargetClause(REPORT_VIEW, new ByCode("HR-001", null, null))),
            item("missCode", new TargetClause(REPORT_VIEW, new ByCode("FIN-001", null, null))),
            item("matchId", clause(100L)),
            DecisionTarget.typeLevel("typeOnly", List.of(REPORT_VIEW)));

        assertThat(result.outcome("matchCode").allowed()).isTrue();
        assertThat(result.outcome("missCode").reason()).isEqualTo(DenyReason.CONDITION_NOT_MET);
        assertThat(result.outcome("matchId").allowed()).isTrue();
        assertThat(result.outcome("typeOnly").reason()).isEqualTo(DenyReason.CONDITION_NOT_MET);
        // 仅 ByEntityId 目标在带条件时批量查一次资源描述；ByCode 直接用目标自带编码
        verify(harness.resources, times(1)).selectValidByIds(1L, Set.of(100L));
    }

    /** 类型级阶段的条件不通过时继续实例阶段；两个目标共用一次条件装载。 */
    @Test
    void should_continueInstanceAndPreserveFailurePriority_whenScopeConditionFails() {
        RoleResourcePermission scope = harness.grant(101, 1, null, "VIEW");
        scope.setConditionId(500L);
        harness.scopeRows.add(scope);
        harness.instanceRows.add(harness.grant(102, 1, 100L, "VIEW"));
        DecisionBatchResult result = execute(item("exists", clause(100)),
            item("unknown", new TargetClause(REPORT_VIEW, new ByCode("unknown", null, null))));
        assertThat(result.outcome("exists").allowed()).isTrue();
        assertThat(result.outcome("unknown").reason()).isEqualTo(DenyReason.CONDITION_NOT_MET);
        verify(harness.conditionMapper, times(1)).selectValidByIds(1L, Set.of(500L));
    }

    @Test
    void should_keepSelfSeparateFromOtherItemsClosure_whenMixedInheritanceRequested() {
        harness.mutex();
        harness.instanceRows.add(harness.grant(101, 1, 100L, "VIEW"));
        harness.instanceRows.add(harness.grant(102, 1, 200L, "UPDATE"));
        ResourceEntityMapper.AncestorClosureResult ancestor = new ResourceEntityMapper.AncestorClosureResult();
        ancestor.setTargetId(100L);
        ancestor.setClosureId(200L);
        when(harness.resourceMapper.selectSelfAndAncestorClosureBatch(1L, Set.of(100L))).thenReturn(List.of(ancestor));
        DecisionBatchResult result = execute(item("self", clause(100)), inherit("parents", clause(100)));
        assertThat(result.outcome("self").allowed()).isTrue();
        assertThat(result.outcome("parents").reason()).isEqualTo(DenyReason.PERMISSION_CONFLICT);
        verify(harness.resourceMapper, times(1)).selectSelfAndAncestorClosureBatch(anyLong(), anySet());
    }

    @Test
    void should_restoreClausePairs_whenSqlLoadsCrossTypeAndOperationSuperset() {
        // REPORT.UPDATE 不覆盖 USER.VIEW，USER.VIEW 也不满足该 clause 的 UPDATE（覆盖集合按类型隔离）。
        harness.instanceRows.add(harness.grant(101, 1, 100L, "UPDATE"));
        harness.instanceRows.add(harness.grant(102, 2, 200L, "VIEW"));
        DecisionBatchResult result = execute(item("pair",
                new TargetClause(REPORT_VIEW, new ByEntityId(300)),
                new TargetClause(new TypeOperation("USER", "UPDATE"), new ByEntityId(200))),
            item("load", clause(100)));
        assertThat(result.outcome("pair").reason()).isEqualTo(DenyReason.NO_PERMISSION);
        assertThat(result.outcome("load").allowed()).isTrue();
    }

    @Test
    void should_denyUnknownItemsWithoutFailingOthers_whenTypeOperationOrCodeMissing() {
        harness.instanceRows.add(harness.grant(101, 1, 100L, "VIEW"));
        DecisionBatchResult result = execute(item("good", clause(100)),
            item("type", new TargetClause(new TypeOperation("missing", "VIEW"), new ByEntityId(100))),
            item("op", new TargetClause(new TypeOperation("REPORT", "missing"), new ByEntityId(100))),
            item("code", new TargetClause(REPORT_VIEW, new ByCode("missing", null, null))));
        assertThat(result.outcome("good").allowed()).isTrue();
        assertThat(List.of("type", "op", "code"))
            .allSatisfy(key -> assertThat(result.outcome(key).reason()).isEqualTo(DenyReason.NO_PERMISSION));
    }

    @Test
    void should_evaluateMutexOnlyAfterAllSqlChunks_whenOneItemSpansBatchBoundary() {
        harness.mutex();
        harness.instanceRows.add(harness.grant(101, 1, 1L, "VIEW"));
        harness.instanceRows.add(harness.grant(102, 1, 501L, "UPDATE"));
        TargetClause[] clauses = LongStream.rangeClosed(1, 501).mapToObj(DecisionStagesTest::clause).toArray(TargetClause[]::new);
        assertThat(only(execute(item("large", clauses))).reason()).isEqualTo(DenyReason.PERMISSION_CONFLICT);
        verify(harness.grants, times(2)).selectInstancePermsByOperationsBatch(eq(1L), anySet(), anySet(), anyList());
    }

    @Test
    void should_rememberUnknownOperationsAndResourcesAcrossItems_whenKeysRepeat() {
        TargetClause missing = new TargetClause(new TypeOperation("REPORT", "missing"), new ByCode("missing", null, null));
        TargetClause missingCode = new TargetClause(REPORT_VIEW, new ByCode("missing", null, null));
        execute(item("a", missing), item("b", missing), item("c", missingCode), item("d", missingCode));
        verify(harness.types, times(1)).batchResolveTypeValuesCached(1L, "resource_type", Set.of("REPORT"));
        verify(harness.resources, times(1)).selectByTypesAndCodesAndCodeTypes(1L, Set.of(1), Set.of("missing"), Set.of("default"));
        // 判定/互斥共用一次新鲜目录装载；重复项不增加第二次读取
        verify(harness.operations, times(1)).selectCatalogsByResourceTypes(1L, Set.of(1));
        verifyNoInteractions(harness.conditionMapper, harness.resourceMapper);
    }

    // ===== 条件与互斥 =====

    @Test
    void should_allowIndependentTargetsButDenyTheirUnion_whenMutuallyExclusiveGrantsCoverView() {
        harness.mutex();
        harness.instanceRows.add(harness.grant(101, 1, 100L, "VIEW"));
        harness.instanceRows.add(harness.grant(102, 1, 200L, "UPDATE"));
        DecisionBatchResult result = execute(item("x", clause(100)), item("y", clause(200)), item("both", clause(100), clause(200)));
        assertThat(result.outcomes().keySet()).containsExactly("x", "y", "both");
        assertThat(result.outcome("x").allowed()).isTrue();
        assertThat(result.outcome("y").allowed()).isTrue();
        assertThat(result.outcome("both").reason()).isEqualTo(DenyReason.PERMISSION_CONFLICT);
        assertThat(result.outcome("both").matchedPermissionIds()).isEmpty();
        assertThat(harness.evidenceLines()).hasSize(1);
    }

    @Test
    void should_denySameTargetWithBothEndpoints_whenFirstGrantAloneWouldAllow() {
        harness.mutex();
        harness.instanceRows.add(harness.grant(101, 1, 100L, "VIEW"));
        harness.instanceRows.add(harness.grant(102, 1, 100L, "UPDATE"));
        assertThat(only(execute(item("x", clause(100)))).reason()).isEqualTo(DenyReason.PERMISSION_CONFLICT);
    }

    @Test
    void should_removeFailedConditionBeforeMutex_whenOnlyOtherEndpointRemains() {
        harness.mutex();
        harness.instanceRows.add(harness.grant(101, 1, 100L, "VIEW"));
        RoleResourcePermission conditional = harness.grant(102, 1, 100L, "UPDATE");
        conditional.setConditionId(500L);
        harness.instanceRows.add(conditional);
        assertThat(only(execute(item("x", clause(100)))).matchedPermissionIds()).containsExactly(101L);
        verify(harness.conditionMapper).selectValidByIds(1L, Set.of(500L));
    }

    /** 互斥与判定覆盖集合共用同一份请求内新鲜目录（不存在两套来源可分歧）。 */
    @Test
    void should_useFreshDefinitionsForBothMutexAndCoverage_whenCoverageRelatesTwoOperations() {
        harness.mutex();
        harness.instanceRows.add(harness.grant(101, 1, 100L, "VIEW"));
        harness.instanceRows.add(harness.grant(102, 1, 100L, "UPDATE"));
        assertThat(only(execute(item("x", clause(100)))).reason()).isEqualTo(DenyReason.PERMISSION_CONFLICT);
        verify(harness.operations, times(1)).selectCatalogsByResourceTypes(1L, Set.of(1));
        verify(harness.grants, never()).selectValidByRoleIds(anyLong(), anySet());
        verify(harness.cache, never()).getBatch(eq(AccessCacheCatalog.ROLE_PERM_SNAPSHOT), anyLong(), anySet());
    }

    /** 普通判定的操作覆盖只按请求内新鲜目录（UPDATE 经蕴含边覆盖 VIEW）；全程对缓存零交互。 */
    @Test
    void should_honorFreshCoverageInheritanceInOrdinaryJudgement_withoutCacheInteraction() {
        harness.instanceRows.add(harness.grant(101, 1, 100L, "UPDATE"));
        assertThat(only(execute(item("x", clause(100)))).allowed()).isTrue();
        verifyNoInteractions(harness.cache);
    }

    /** 覆盖关系撤销后判定按当前库拒绝。 */
    @Test
    void should_useSharedFreshDefinitionsForJudgement_whenOperationCoverageChanged() {
        harness.removeOperation(12L);
        harness.op(12, 1, "UPDATE");
        harness.scopeRows.add(harness.grant(101, 1, null, "UPDATE"));
        DecisionBatchResult result = execute(item("a", clause(100)), item("b", clause(100)));
        assertThat(result.outcomes().values()).allSatisfy(outcome -> assertThat(outcome.reason()).isEqualTo(DenyReason.NO_PERMISSION));
        verify(harness.operations).selectCatalogsByResourceTypes(1L, Set.of(1));
        verifyNoMoreInteractions(harness.operations);
    }

    @Test
    void should_filterUserRolesOnceWithoutNotification_butKeepExplicitRoles() {
        when(harness.subjects.resolveEffectiveRoles(1L, 1000L)).thenReturn(Set.of(10L, 20L));
        when(harness.cache.get(AccessCacheCatalog.ROLE_MUTEX_RULE, 1L, "all")).thenReturn("[{\"first\":10,\"second\":20}]");
        harness.instanceRows.add(harness.grant(101, 1, 100L, "VIEW"));
        DecisionBatchResult user = execute(new User(1000L), item("a", clause(100)), item("b", clause(100)));
        assertThat(user.outcomes().values()).allSatisfy(outcome -> assertThat(outcome.reason()).isEqualTo(DenyReason.NO_ROLE));
        verify(harness.subjects, times(1)).resolveEffectiveRoles(1L, 1000L);
        assertThat(only(execute(item("explicit", clause(100)))).allowed()).isTrue();
        assertThat(harness.evidenceLines()).hasSize(1);
    }

    @Test
    void should_preserveResolvedUserRoleOrder_whenPassingRolesToBatchedGrantReads() {
        when(harness.cache.get(AccessCacheCatalog.ROLE_MUTEX_RULE, 1L, "all")).thenReturn("[]");
        harness.instanceRows.add(harness.grant(101, 1, 100L, "VIEW"));
        // 两个相反输入序列避免依赖集合的 JVM 随机迭代起点
        for (List<Long> order : List.of(List.of(10L, 20L, 30L), List.of(30L, 20L, 10L))) {
            when(harness.subjects.resolveEffectiveRoles(1L, 1000L)).thenReturn(new LinkedHashSet<>(order));
            clearInvocations(harness.grants);
            DecisionBatchResult result = execute(new User(1000L), item("ordered", clause(100)));
            assertThat(result.outcome("ordered").allowed()).isTrue();
            @SuppressWarnings("unchecked") var captured = org.mockito.ArgumentCaptor.forClass(Set.class);
            verify(harness.grants).selectInstancePermsByOperationsBatch(eq(1L), captured.capture(), eq(Set.of(100L)), anyList());
            assertThat(captured.getValue()).containsExactlyElementsOf(order);
        }
    }

    /** 阶段分两次发现条件时共用同一读取起点（回填只写剩余 TTL）；评估时刻取运行态固定时钟。 */
    @ParameterizedTest
    @ValueSource(ints = {8, 11})
    void should_shareConditionReadTokenAndPinnedClock_whenStagesDiscoverDifferentConditions(int secondReadSeconds) throws Exception {
        AtomicLong nanos = new AtomicLong();
        DistributedCacheStore store = mock(DistributedCacheStore.class);
        var timed = new DefaultCacheService(store, null, new CacheProperties(), nanos::get);
        when(harness.cache.beginRead(AccessCacheCatalog.CONDITION_RULES)).thenAnswer(i -> timed.beginRead(AccessCacheCatalog.CONDITION_RULES));
        doAnswer(i -> {
            CacheReadToken<JsonNode> token = i.getArgument(0);
            timed.putBatch(token, i.getArgument(1), i.getArgument(2));
            return null;
        }).when(harness.cache).putBatch(any(CacheReadToken.class), eq(1L), anyMap());
        RoleResourcePermission scope = harness.grant(101, 1, null, "VIEW");
        scope.setConditionId(501L);
        harness.scopeRows.add(scope);
        RoleResourcePermission instance = harness.grant(102, 1, 100L, "VIEW");
        instance.setConditionId(502L);
        harness.instanceRows.add(instance);
        when(harness.conditionMapper.selectValidByIds(eq(1L), anySet())).thenAnswer(i -> {
            Set<Long> ids = i.getArgument(1);
            nanos.set(Duration.ofSeconds(ids.contains(501L) ? 3 : secondReadSeconds).toNanos());
            // 类型级阶段的条件不通过才会进入实例阶段：501 恒不通过，502 通过
            return ids.stream().map(id -> EngineTestHarness.condition(id, true, id == 501L
                ? EngineTestHarness.FAILING_CONDITION : EngineTestHarness.PASSING_CONDITION)).toList();
        });
        DecisionBatchResult result = execute(item("x", clause(100)));
        assertThat(result.outcome("x").matchedPermissionIds()).containsExactly(102L);
        assertThat(result.evaluatedAt()).isEqualTo(FIXED_AT);
        verify(harness.cache, times(1)).beginRead(AccessCacheCatalog.CONDITION_RULES);
        verify(store).putBatch(eq(AccessCacheCatalog.CONDITION_RULES), anyMap(), eq(Duration.ofSeconds(7)));
        if (secondReadSeconds < 10) {
            verify(store).putBatch(eq(AccessCacheCatalog.CONDITION_RULES), anyMap(), eq(Duration.ofSeconds(2)));
        }
        verify(store, times(secondReadSeconds < 10 ? 2 : 1))
            .putBatch(eq(AccessCacheCatalog.CONDITION_RULES), anyMap(), any(Duration.class));
    }

    // ===== 主资源上下文 =====

    @Test
    void should_projectOnlyMatchedParentOperationsFromRetainedFacts_withoutReevaluatingOrExposingIds() {
        harness.scopeRows.add(harness.grant(201, 1, null, "VIEW"));
        RoleResourcePermission conditional = harness.grant(202, 1, null, "UPDATE");
        conditional.setConditionId(500L);
        harness.scopeRows.add(conditional);
        harness.instanceRows.add(dependent(101, 100L, 201));
        harness.instanceRows.add(dependent(102, 110L, 201));
        ParentRequirement parent = new ParentRequirement("REPORT", new ByEntityId(200), Set.of("VIEW", "UPDATE"));
        DecisionBatchResult result = execute(
            new DecisionTarget("first", List.of(childClause(100)), false, parent, true),
            new DecisionTarget("second", List.of(childClause(110)), false, parent, true));
        for (DecisionOutcome outcome : result.outcomes().values()) {
            assertThat(outcome.allowed()).isTrue();
            assertThat(outcome.explain().parent().matchedOperationCodes()).containsExactly("VIEW");
            assertThat(outcome.explain().parent().passed()).isTrue();
            assertThat(outcome.explain().parent().matchedPermissionIds()).containsExactly(201L);
        }
        assertThatThrownBy(() -> result.outcome("first").explain().parent().matchedOperationCodes().clear())
            .isInstanceOf(UnsupportedOperationException.class);
        verify(harness.conditionMapper).selectValidByIds(1L, Set.of(500L));
        verify(harness.grants, atLeastOnce()).selectScopeAllPermsByOperationsBatch(eq(1L), anySet(), anyList());
        verify(harness.grants, times(1)).selectInstancePermsByOperationsBatch(eq(1L), anySet(), eq(Set.of(200L)), anyList());
        // 判定/覆盖闭包/父判定共用一次新鲜目录装载；父判定不增加第二次操作读取
        verify(harness.operations, times(1)).selectCatalogsByResourceTypes(1L, Set.of(1));
    }

    @Test
    void should_distinguishUntriggeredAndDeniedParent_whenParentDoesNotAllow() {
        harness.instanceRows.add(harness.grant(101, 1, 100L, "EXPORT"));
        DecisionOutcome untriggered = only(execute(child("main", 100)));
        assertThat(untriggered.explain().parent()).as("没有子权限候选时不触发主资源权限判定").isNull();
        assertThat(untriggered.matchedPermissionIds()).containsExactly(101L);
        harness.instanceRows.clear();
        harness.instanceRows.add(dependent(102, 100L, 999));
        DecisionOutcome denied = only(execute(child("child", 100)));
        assertThat(denied.explain().parent()).isNotNull();
        assertThat(denied.explain().parent().passed()).isFalse();
        assertThat(denied.explain().parent().matchedOperationCodes()).isEmpty();
        assertThat(denied.matchedPermissionIds()).isEmpty();
    }

    @Test
    void should_preserveMainGrant_whenParentFailsAndDependentGrantIsExcluded() {
        harness.instanceRows.add(harness.grant(101, 1, 100L, "EXPORT"));
        harness.instanceRows.add(dependent(102, 100L, 999));
        DecisionOutcome outcome = only(execute(child("child", 100)));
        assertThat(outcome.matchedPermissionIds()).containsExactly(101L);
        assertThat(outcome.explain().parent().passed()).isFalse();
    }

    @Test
    void should_bindDependentsOnBothParentSources_whenParentScopeAndInstanceGrantsPass() {
        harness.scopeRows.add(harness.grant(201, 1, null, "VIEW"));
        harness.instanceRows.add(harness.grant(202, 1, 200L, "VIEW"));
        harness.instanceRows.add(dependent(101, 100L, 201));
        harness.instanceRows.add(dependent(102, 100L, 202));
        DecisionOutcome outcome = only(execute(child("child", 100)));
        assertThat(outcome.allowed()).isTrue();
        assertThat(outcome.matchedPermissionIds()).containsExactly(101L, 102L);
        verify(harness.grants, times(1)).selectInstancePermsByOperationsBatch(eq(1L), anySet(), eq(Set.of(200L)), anyList());
    }

    @Test
    void should_computeSharedParentOnce_andMarkEveryDependentTarget() {
        harness.mutex();
        harness.instanceRows.add(harness.grant(201, 1, 200L, "VIEW"));
        harness.instanceRows.add(harness.grant(202, 1, 200L, "UPDATE"));
        harness.instanceRows.add(dependent(101, 100L, 201));
        harness.instanceRows.add(dependent(102, 300L, 201));
        DecisionBatchResult result = execute(child("first", 100), child("second", 300));
        assertThat(result.outcomes().values()).allSatisfy(outcome -> {
            assertThat(outcome.reason()).isEqualTo(DenyReason.DEPENDENT_NOT_IN_PARENT_CONTEXT);
            assertThat(outcome.explain().parent().passed()).isFalse();
        });
        assertThat(result.outcome("second").explain().parent().affectedRootKeys()).containsExactly("first", "second");
        verify(harness.grants, times(1)).selectInstancePermsByOperationsBatch(eq(1L), anySet(), eq(Set.of(200L)), anyList());
        assertThat(harness.evidenceLines()).singleElement().asString()
            .as("共享父一条证据关联全部受影响根项（不虚构多次父冲突）")
            .contains("item=parent#1").contains("affected=[first, second]");
    }

    @Test
    void should_keepParentAtSelfAndIgnoreDependentParentRows_whenOnlyAncestorOrNestedGrantExists() {
        harness.instanceRows.add(dependent(101, 100L, 201));
        harness.instanceRows.add(dependent(201, 200L, 999));
        harness.instanceRows.add(harness.grant(202, 1, 400L, "VIEW"));
        assertThat(only(execute(child("child", 100))).reason()).isEqualTo(DenyReason.DEPENDENT_NOT_IN_PARENT_CONTEXT);
        verifyNoInteractions(harness.resourceMapper);
    }

    /** 父判定与子判定共用同一份条件记忆与时钟：父授权回退到实例行通过后，同条件只装载一次。 */
    @Test
    void should_shareClockAndConditionMemory_whenParentFallsBackToInstanceAndChildAlsoEvaluates() {
        RoleResourcePermission failedScope = harness.grant(200, 1, null, "VIEW");
        failedScope.setConditionId(500L);
        harness.scopeRows.add(failedScope);
        RoleResourcePermission parent = harness.grant(201, 1, 200L, "VIEW");
        parent.setConditionId(501L);
        harness.instanceRows.add(parent);
        RoleResourcePermission child = dependent(101, 100L, 201);
        child.setConditionId(501L);
        harness.instanceRows.add(child);
        when(harness.conditionMapper.selectValidByIds(eq(1L), argThat((Set<Long> ids) -> ids.contains(501L))))
            .thenReturn(List.of(EngineTestHarness.condition(501, true, EngineTestHarness.PASSING_CONDITION)));
        DecisionOutcome outcome = only(execute(child("parent", 100)));
        assertThat(outcome.matchedPermissionIds()).containsExactly(101L);
        assertThat(outcome.explain().parent().passed()).isTrue();
        // 父判定一次装载 {500, 501}；子判定复用同一份条件记忆，501 不再第二次读取
        verify(harness.conditionMapper, times(1)).selectValidByIds(eq(1L), argThat((Set<Long> ids) -> ids.contains(501L)));
        verify(harness.grants).selectInstancePermsByOperationsBatch(eq(1L), anySet(), eq(Set.of(200L)), anyList());
        verifyNoInteractions(harness.resourceMapper);
        assertThat(harness.evidenceLines()).isEmpty();
    }

    // ===== 对外响应口径 =====

    @ParameterizedTest(name = "{0}")
    @CsvSource({
        "condition-only,true,false,CONDITION_NOT_MET",
        "mutex-only,false,true,PERMISSION_CONFLICT",
        "conditional-mutex,true,true,PERMISSION_CONFLICT"
    })
    void deniedCheckExplainsActualConditionAndMutex(String scenario, boolean conditional,
                                                    boolean conflicting, String expectedReason) {
        RoleResourcePermission first = harness.grant(101, 1, 100L, "VIEW");
        if (conditional) {
            first.setConditionId(500L);
            String start = conflicting ? "2000-01-01" : "2100-01-01";
            when(harness.conditionMapper.selectValidByIds(1L, Set.of(500L))).thenReturn(List.of(EngineTestHarness.condition(500, true,
                "request.date >= '" + start + "' && request.date <= '2101-01-01'")));
        }
        harness.instanceRows.add(first);
        if (conflicting) {
            harness.mutex();
            harness.instanceRows.add(harness.grant(102, 1, 100L, "UPDATE"));
        }
        var response = PermResultUtils.toAuthCheckResp(only(execute(item("check", clause(100)))));
        assertThat(response.allowed()).isFalse();
        assertThat(response.conditionEvaluated()).isEqualTo(conditional);
        assertThat(response.reason()).isEqualTo(expectedReason);
        assertThat(response.matchedPermissionIds()).isEmpty();
    }

    /** allow 的 conditionEvaluated 按绑定后原始候选基准：条件事实曾参与本次判定即 true，哪怕它已被条件阶段摘掉（retained 基准下必红）。 */
    @Test
    void mixedAllowReportsConditionEvaluatedFromRawCandidates() {
        RoleResourcePermission conditional = harness.grant(102, 1, 100L, "UPDATE");
        conditional.setConditionId(500L);
        harness.instanceRows.add(harness.grant(101, 1, 100L, "VIEW"));
        harness.instanceRows.add(conditional);
        DecisionOutcome outcome = only(execute(item("mixed", clause(100))));
        assertThat(outcome.allowed()).isTrue();
        assertThat(outcome.matchedPermissionIds()).containsExactly(101L);
        assertThat(outcome.conditionEvaluated()).isTrue();
    }

    // ===== 授权行内联条件（T-ACCESS-175）：与公共条件同一条件阶段，表达式取授权行、不读条件表 =====

    /** 内联条件不通过：条件阶段摘掉该行（fail-close），全程不读公共条件表。 */
    @Test
    void inlineConditionOnGrantRow_shouldFailCloseWithoutReadingPublicConditions() {
        RoleResourcePermission conditional = harness.grant(101, 1, 100L, "VIEW");
        conditional.setInlineCondition(EngineTestHarness.FAILING_CONDITION);
        conditional.setInlineGatewayEvaluable(true);
        harness.instanceRows.add(conditional);

        DecisionOutcome outcome = only(execute(item("x", clause(100))));

        assertThat(outcome.allowed()).isFalse();
        assertThat(outcome.reason()).isEqualTo(DenyReason.CONDITION_NOT_MET);
        assertThat(outcome.conditionEvaluated()).isTrue();
        assertThat(outcome.matchedPermissionIds()).isEmpty();
        verifyNoInteractions(harness.conditionMapper);
    }

    @Test
    void inlineConditionOnGrantRow_shouldAllowWhenExpressionPasses() {
        RoleResourcePermission conditional = harness.grant(101, 1, 100L, "VIEW");
        conditional.setInlineCondition(EngineTestHarness.PASSING_CONDITION);
        conditional.setInlineGatewayEvaluable(true);
        harness.instanceRows.add(conditional);

        DecisionOutcome outcome = only(execute(item("x", clause(100))));

        assertThat(outcome.allowed()).isTrue();
        assertThat(outcome.matchedPermissionIds()).containsExactly(101L);
        verifyNoInteractions(harness.conditionMapper);
    }

    /** 内联条件引用 request.ip：按调用方 IP 求值，不在白名单的地址不通过。 */
    @ParameterizedTest(name = "clientIp={0} allowed={1}")
    @CsvSource({"127.0.0.1,false", "10.1.2.3,true"})
    void inlineConditionOnGrantRow_shouldBindCallerIp(String clientIp, boolean allowed) {
        RoleResourcePermission conditional = harness.grant(101, 1, 100L, "VIEW");
        conditional.setInlineCondition("cidrMatch(request.ip, ['10.0.0.0/8'])");
        conditional.setInlineGatewayEvaluable(true);
        harness.instanceRows.add(conditional);

        DecisionOutcome outcome = only(engine.check(new DecisionRequest(EngineTestHarness.TENANT,
            new Roles(Set.of(EngineTestHarness.ROLE)), CallerContext.of(clientIp), List.of(item("x", clause(100))))));

        assertThat(outcome.allowed()).isEqualTo(allowed);
    }

    /** 内联条件失败的一端先被条件阶段摘掉，互斥不再成立（与公共条件同一阶段顺序）。 */
    @Test
    void failedInlineConditionShouldBeRemovedBeforeMutex_whenOnlyOtherEndpointRemains() {
        harness.mutex();
        harness.instanceRows.add(harness.grant(101, 1, 100L, "VIEW"));
        RoleResourcePermission conditional = harness.grant(102, 1, 100L, "UPDATE");
        conditional.setInlineCondition(EngineTestHarness.FAILING_CONDITION);
        harness.instanceRows.add(conditional);

        assertThat(only(execute(item("x", clause(100)))).matchedPermissionIds()).containsExactly(101L);
        verifyNoInteractions(harness.conditionMapper);
    }

    @Test
    void actualMutexTakesPriorityWhenScopeConditionAlsoFails() {
        RoleResourcePermission scope = harness.grant(100, 1, null, "VIEW");
        scope.setConditionId(500L);
        harness.scopeRows.add(scope);
        harness.mutex();
        harness.instanceRows.add(harness.grant(101, 1, 100L, "VIEW"));
        harness.instanceRows.add(harness.grant(102, 1, 100L, "UPDATE"));
        var response = PermResultUtils.toAuthCheckResp(only(execute(item("mixed", clause(100)))));
        assertThat(response.reason()).isEqualTo("PERMISSION_CONFLICT");
        assertThat(response.conditionEvaluated()).isTrue();
    }

    @Test
    void should_returnEvaluationAtOfKernelClock_whenServerClockDiffersFromWallClock() {
        DecisionBatchResult result = execute(new Roles(Set.of()));
        assertThat(result.evaluatedAt()).isEqualTo(FIXED_AT).isNotEqualTo(LocalDateTime.now(ZoneOffset.UTC));
        assertThat(result.executionId()).isNotBlank();
    }

    @Test
    void should_openNoRuleSession_whenNoRoleShortCircuits() {
        execute(new Roles(Set.of()), item("x", clause(100)));
        verifyNoInteractions(harness.rules, harness.conditionMapper, harness.cache);
    }

    @Test
    void should_keepInstanceStageAbsentFromTrace_whenScopeAllAllows() {
        harness.scopeRows.add(harness.grant(101, 1, null, "VIEW"));
        DecisionOutcome outcome = only(execute(traced(item("trace", clause(100)))));
        assertThat(outcome.allowed()).isTrue();
        assertThat(outcome.explain().resolvedRoleIds()).containsExactly(10L);
        assertThat(outcome.explain().stages()).extracting(DecisionExplain.StageTrace::stage).containsExactly(Stage.TYPE_GRANT);
        verify(harness.grants, never()).selectInstancePermsByOperationsBatch(anyLong(), anySet(), anySet(), anyList());
        verifyNoInteractions(harness.conditionMapper, harness.resourceMapper);
    }

    @Test
    void should_reportRoleMutexHitsInTrace_whenUserRolesAreRemoved() {
        when(harness.subjects.resolveEffectiveRoles(1L, 1000L)).thenReturn(new LinkedHashSet<>(List.of(10L, 20L)));
        when(harness.cache.get(AccessCacheCatalog.ROLE_MUTEX_RULE, 1L, "all")).thenReturn("[{\"first\":10,\"second\":20}]");
        DecisionOutcome outcome = execute(new User(1000L), traced(item("u", clause(100)))).outcome("u");
        assertThat(outcome.reason()).isEqualTo(DenyReason.NO_ROLE);
        assertThat(outcome.explain().roleMutexHits()).singleElement()
            .satisfies(pair -> {
                assertThat(pair.firstRoleId()).isEqualTo(10L);
                assertThat(pair.secondRoleId()).isEqualTo(20L);
            });
        assertThat(outcome.explain().resolvedRoleIds()).isEmpty();
    }

    @Test
    void should_keepNullExplain_whenNotRequested() {
        harness.instanceRows.add(harness.grant(101, 1, 100L, "VIEW"));
        assertThat(only(execute(item("x", clause(100)))).explain()).isNull();
    }

    @Test
    void should_countStageOutcomes_whenMetricsBound() {
        QueryEngineMetrics metrics = mock(QueryEngineMetrics.class);
        harness.close();
        harness = new EngineTestHarness(metrics);
        engine = harness.decisions();
        harness.scopeRows.add(harness.grant(101, 1, null, "VIEW"));
        execute(new Roles(Set.of()), item("no-role", clause(100)), DecisionTarget.typeLevel("type", List.of(REPORT_VIEW)));
        execute(item("scope", clause(100)));
        verify(metrics).itemStage(QueryEngineMetrics.SelectionKind.TARGET_SET, Stage.TYPE_GRANT, QueryEngineMetrics.StageOutcome.SKIPPED_NO_ROLE);
        verify(metrics).itemStage(QueryEngineMetrics.SelectionKind.TARGET_SET, Stage.INSTANCE, QueryEngineMetrics.StageOutcome.SKIPPED_NO_ROLE);
        verify(metrics).itemStage(QueryEngineMetrics.SelectionKind.TYPE_LEVEL, Stage.TYPE_GRANT, QueryEngineMetrics.StageOutcome.SKIPPED_NO_ROLE);
        verify(metrics).itemStage(QueryEngineMetrics.SelectionKind.TARGET_SET, Stage.TYPE_GRANT, QueryEngineMetrics.StageOutcome.COMPLETED);
        verify(metrics).itemStage(QueryEngineMetrics.SelectionKind.TARGET_SET, Stage.INSTANCE, QueryEngineMetrics.StageOutcome.SKIPPED_SUFFICIENT_DECISION);
        verify(metrics, times(2)).executionCompleted(eq(QueryEngineMetrics.ExecutionOutcome.SUCCESS), anyLong());
    }

    @Nested
    class SnapshotCacheNeverRead {

        @Test
        void decisionShouldNeverConsumeRoleSnapshot() {
            harness.scopeRows.add(harness.grant(101, 1, null, "VIEW"));
            assertThat(only(execute(item("x", clause(100)))).allowed()).isTrue();
            verify(harness.cache, never()).getBatch(eq(AccessCacheCatalog.ROLE_PERM_SNAPSHOT), anyLong(), anySet());
            verify(harness.cache, never()).get(eq(AccessCacheCatalog.ROLE_PERM_SNAPSHOT), anyLong(), any());
        }
    }

    @Nested
    class AssociationBatchingAndParentIsolation {

        private cn.ac.fage.accessmesh.access.resource.entity.ResourceEntity entity(long id, int type, String code) {
            var row = new cn.ac.fage.accessmesh.access.resource.entity.ResourceEntity();
            row.setId(id);
            row.setResourceType(type);
            row.setCode(code);
            row.setCodeType("default");
            return row;
        }

        /** 同主资源上下文的多个目标在关系核验与阶段过滤中各合批一次查库（消除逐目标循环 N+1）。 */
        @Test
        void should_batchAssociationLookupsAcrossTargetsSharingParentContext() {
            var rule = new cn.ac.fage.accessmesh.access.resource.service.domain.ResourceAssociationRuntime.TypeRule(
                10L, 1, "REPORT", cn.ac.fage.accessmesh.access.type.service.domain.ResourceAssociationDeclaration.Mode.EXCLUSIVE,
                Set.of("PROJECT"), true);
            var ctx = new cn.ac.fage.accessmesh.access.resource.service.domain.ResourceAssociationRuntime.Context(
                200L, Map.of(1, rule), Set.of(1));
            when(harness.associations.runtimeTypes(eq(1L), anySet())).thenReturn(Map.of(1, rule));
            when(harness.associations.runtimeContext(eq(1L), eq("PROJECT"), eq(200L), anyMap())).thenReturn(ctx);
            when(harness.resources.selectByTypesAndCodesAndCodeTypes(eq(1L), anySet(), anySet(), anySet()))
                .thenReturn(List.of(entity(101L, 1, "f1"), entity(102L, 1, "f2"), entity(103L, 1, "f3")));
            when(harness.associations.runtimeResources(eq(1L), eq(ctx), anySet())).thenReturn(Map.of(
                101L, entity(101L, 1, "f1"), 102L, entity(102L, 1, "f2"), 103L, entity(103L, 1, "f3")));
            harness.instanceRows.addAll(List.of(
                harness.grant(11, 1, 101L, "VIEW"),
                harness.grant(12, 1, 102L, "VIEW"),
                harness.grant(13, 1, 103L, "VIEW")));
            ParentRequirement parent = new ParentRequirement("PROJECT", new ByEntityId(200L), Set.of("VIEW"));

            DecisionBatchResult result = execute(
                new DecisionTarget("t1", List.of(new TargetClause(REPORT_VIEW, new ByCode("f1", null, null))), false, parent, false),
                new DecisionTarget("t2", List.of(new TargetClause(REPORT_VIEW, new ByCode("f2", null, null))), false, parent, false),
                new DecisionTarget("t3", List.of(new TargetClause(REPORT_VIEW, new ByCode("f3", null, null))), false, parent, false));

            assertThat(result.outcomes().values()).allMatch(DecisionOutcome::allowed);
            // 3 个目标共用一次资源编码批量解析 + 一次关联资源批量查询（旧实现逐目标循环各触发 3 次）
            verify(harness.resources, times(1)).selectByTypesAndCodesAndCodeTypes(eq(1L), anySet(), anySet(), anySet());
            verify(harness.associations, times(1)).runtimeResources(eq(1L), eq(ctx), anySet());
        }

        /** 同一次判定请求携带两个不同主资源上下文时，关联资源的请求内记忆按主资源隔离、互不串用。 */
        @Test
        void should_isolateAssociationResourceMemoryAcrossDistinctParentContexts() {
            var rule = new cn.ac.fage.accessmesh.access.resource.service.domain.ResourceAssociationRuntime.TypeRule(
                10L, 1, "REPORT", cn.ac.fage.accessmesh.access.type.service.domain.ResourceAssociationDeclaration.Mode.EXCLUSIVE,
                Set.of("PROJECT"), true);
            var ctxA = new cn.ac.fage.accessmesh.access.resource.service.domain.ResourceAssociationRuntime.Context(
                200L, Map.of(1, rule), Set.of(1));
            var ctxB = new cn.ac.fage.accessmesh.access.resource.service.domain.ResourceAssociationRuntime.Context(
                300L, Map.of(1, rule), Set.of(1));
            when(harness.associations.runtimeTypes(eq(1L), anySet())).thenReturn(Map.of(1, rule));
            when(harness.associations.runtimeContext(eq(1L), eq("PROJECT"), eq(200L), anyMap())).thenReturn(ctxA);
            when(harness.associations.runtimeContext(eq(1L), eq("PROJECT"), eq(300L), anyMap())).thenReturn(ctxB);
            // 实体 100 只归属主资源 200，不归属主资源 300
            when(harness.associations.runtimeResources(eq(1L), eq(ctxA), anySet())).thenReturn(Map.of(100L, entity(100L, 1, "f1")));
            when(harness.associations.runtimeResources(eq(1L), eq(ctxB), anySet())).thenReturn(Map.of());
            harness.scopeRows.add(harness.grant(11, 1, null, "VIEW"));

            ParentRequirement parentA = new ParentRequirement("PROJECT", new ByEntityId(200L), Set.of("VIEW"));
            ParentRequirement parentB = new ParentRequirement("PROJECT", new ByEntityId(300L), Set.of("VIEW"));
            DecisionBatchResult result = execute(
                new DecisionTarget("inA", List.of(new TargetClause(REPORT_VIEW, new ByEntityId(100L))), false, parentA, false),
                new DecisionTarget("inB", List.of(new TargetClause(REPORT_VIEW, new ByEntityId(100L))), false, parentB, false));

            assertThat(result.outcome("inA").allowed()).isTrue();
            assertThat(result.outcome("inB").allowed()).isFalse();
            assertThat(result.outcome("inB").reason()).isEqualTo(DenyReason.RESOURCE_NOT_IN_PARENT_CONTEXT);
        }
    }
}
