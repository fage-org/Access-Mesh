package cn.ac.fage.accessmesh.access.engine.executor;

import cn.ac.fage.accessmesh.access.engine.executor.AdmissionCheckResult.Reason;
import cn.ac.fage.accessmesh.access.engine.kernel.AdmissionConfigurationException;
import cn.ac.fage.accessmesh.access.engine.kernel.CallerContext;
import cn.ac.fage.accessmesh.access.engine.kernel.EngineTestHarness;
import cn.ac.fage.accessmesh.access.engine.kernel.GrantFact;
import cn.ac.fage.accessmesh.access.engine.kernel.GrantFact.AdmissionCandidateKind;
import cn.ac.fage.accessmesh.access.engine.kernel.QueryEngineMetrics;
import cn.ac.fage.accessmesh.access.engine.kernel.QueryExecutionException;
import cn.ac.fage.accessmesh.access.engine.kernel.Roles;
import cn.ac.fage.accessmesh.access.engine.kernel.Stage;
import cn.ac.fage.accessmesh.access.engine.kernel.Subject;
import cn.ac.fage.accessmesh.access.engine.kernel.TypeOperation;
import cn.ac.fage.accessmesh.access.engine.kernel.User;
import cn.ac.fage.accessmesh.access.engine.kernel.QueryEngineMetrics.ExecutionOutcome;
import cn.ac.fage.accessmesh.access.engine.kernel.QueryEngineMetrics.SelectionKind;
import cn.ac.fage.accessmesh.access.engine.kernel.QueryEngineMetrics.StageOutcome;
import cn.ac.fage.accessmesh.access.grant.entity.RoleResourcePermission;
import cn.ac.fage.accessmesh.access.grant.mapper.RoleResourcePermissionMapper.OperationSetEntry;
import cn.ac.fage.accessmesh.access.rule.entity.PermissionConflictRule;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.util.LinkedHashSet;
import java.util.Map;
import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;
import java.util.stream.LongStream;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

/** 准入执行器：真实共享内核与条件/互斥能力；存储边界在单测中替换。 */
class AdmissionStagesTest {
    private static final TypeOperation VIEW = new TypeOperation("REPORT", "VIEW");
    private static final TypeOperation UPDATE = new TypeOperation("REPORT", "UPDATE");
    private static final Subject NO_ROLES = new Roles(Set.of());

    private EngineTestHarness harness = new EngineTestHarness();
    private AdmissionExecutor admissions = harness.admissions();

    @AfterEach
    void close() {
        harness.close();
    }

    private AdmissionCheckResult admission(Subject subject, TypeOperation requirement) {
        return admissions.checkAdmission(new AdmissionCheckRequest(EngineTestHarness.TENANT, subject,
            CallerContext.of("127.0.0.1"), requirement));
    }

    private AdmissionCheckResult admission(TypeOperation requirement) {
        return admission(new Roles(Set.of(EngineTestHarness.ROLE)), requirement);
    }

    /** 快照候选收集（不按当前环境评估）：按给出的要求顺序。 */
    private AdmissionCandidatesResult facts(Subject subject, TypeOperation... requirements) {
        return admissions.collectCandidates(new AdmissionCandidatesRequest(EngineTestHarness.TENANT, subject,
            new LinkedHashSet<>(List.of(requirements))));
    }

    private AdmissionCandidatesResult facts(TypeOperation... requirements) {
        return facts(new Roles(Set.of(EngineTestHarness.ROLE)), requirements);
    }

    private List<GrantFact> kept(TypeOperation requirement) {
        return facts(requirement).candidates().get(requirement);
    }

    /** 准入候选行夹具：角色 10，可转授、来源 MANUAL；entity 为空即整类授权。 */
    private static RoleResourcePermission row(long id, Long entity, long operationId) {
        return EngineTestHarness.admissionRow(id, entity, operationId);
    }

    private static PermissionConflictRule roleRule(long ruleId, long firstRole, long secondRole) {
        PermissionConflictRule rule = new PermissionConflictRule();
        rule.setId(ruleId); rule.setFirstAbstractRoleId(firstRole); rule.setSecondAbstractRoleId(secondRole);
        return rule;
    }

    @Test
    void should_denyNoCandidate_whenRoleHasNoCoveringGrant() {
        AdmissionCheckResult result = admission(VIEW);
        assertThat(result.mayEnter()).isFalse();
        assertThat(result.reason()).isEqualTo(Reason.NO_CANDIDATE);
        verifyNoInteractions(harness.resources, harness.conditionMapper, harness.rules);
    }

    @Test
    void should_allowInstanceCandidateWithoutGrantingTypeLevel_whenOnlyInstanceIsGranted() {
        harness.admissionCandidates.add(row(101, 100L, 11L));
        assertThat(admission(VIEW).mayEnter()).isTrue();
        // 准入只说明「能进入操作」：同一份授权在类型级判定下仍拒绝
        DecisionBatchResult decisions = harness.decisions().check(new DecisionRequest(EngineTestHarness.TENANT,
            new Roles(Set.of(EngineTestHarness.ROLE)), CallerContext.of("127.0.0.1"),
            List.of(DecisionTarget.typeLevel("type", List.of(VIEW)))));
        assertThat(decisions.outcome("type").allowed()).isFalse();
    }

    /** 准入不执行权限互斥：同实例或跨实例的冲突授权都保留为候选，也不产生冲突证据。 */
    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void should_deferPermissionMutex_whenConflictingGrantsAreOnSameOrDifferentInstances(boolean sameInstance) {
        harness.admissionCandidates.addAll(List.of(row(101, 100L, 11L), row(102, sameInstance ? 100L : 200L, 12L)));
        PermissionConflictRule rule = new PermissionConflictRule();
        rule.setId(90L); rule.setFirstOperationPermissionId(11L); rule.setSecondOperationPermissionId(12L);
        when(harness.rules.selectByConflictType(1L, "PERM_MUTEX")).thenReturn(List.of(rule));
        AdmissionCheckResult result = admission(VIEW);
        assertThat(result.mayEnter()).isTrue();
        assertThat(result.reason()).isNull();
        assertThat(kept(VIEW)).hasSize(2);
        verify(harness.rules, never()).selectByConflictType(anyLong(), eq("PERM_MUTEX"));
        assertThat(harness.evidenceLines()).isEmpty();
    }

    /** 依赖父权限的子授权在准入里按「上下文延后」保留：只核父行结构，不评估父行条件。 */
    @Test
    void should_retainContextDeferredWithoutEvaluatingParentCondition_whenChildHasValidParent() {
        RoleResourcePermission child = row(101, 100L, 11L);
        child.setDependOn(200L); child.setCanGrant(false);
        RoleResourcePermission parent = row(200, 300L, 12L);
        parent.setConditionId(900L);
        harness.admissionCandidates.add(child);
        harness.admissionParents.add(parent);
        AdmissionCheckResult result = admission(VIEW);
        assertThat(result.mayEnter()).isTrue();
        assertThat(kept(VIEW)).singleElement().satisfies(fact -> {
            assertThat(fact.admissionCandidateKind()).isEqualTo(AdmissionCandidateKind.CONTEXT_DEFERRED);
            assertThat(fact.dependOn()).isEqualTo(200L);
        });
        // 在线判定与候选收集两次执行各读一次父行；父行条件始终不评估
        verify(harness.grants, times(2)).selectAdmissionParentsByIds(1L, Set.of(200L));
        verifyNoInteractions(harness.conditionMapper, harness.resources);
    }

    /** 父行缺失、异角色、自身也是子行、子行可转授或子行挂条件（公共或内联）：子授权结构无效，只告警剔除。 */
    @ParameterizedTest
    @ValueSource(strings = {"missing", "otherRole", "nested", "childCanGrant", "childCondition", "childInlineCondition"})
    void should_excludeInvalidChild_whenParentStructureIsNotLegal(String invalid) {
        RoleResourcePermission child = row(101, 100L, 11L);
        child.setDependOn(200L); child.setCanGrant(false);
        RoleResourcePermission parent = row(200, 300L, 12L);
        if (invalid.equals("otherRole")) parent.setAbstractRoleId(99L);
        if (invalid.equals("nested")) parent.setDependOn(300L);
        if (invalid.equals("childCanGrant")) child.setCanGrant(true);
        if (invalid.equals("childCondition")) child.setConditionId(900L);
        if (invalid.equals("childInlineCondition")) child.setInlineCondition("true");
        harness.admissionCandidates.add(child);
        if (!invalid.equals("missing")) harness.admissionParents.add(parent);
        assertThat(admission(VIEW).reason()).isEqualTo(Reason.NO_CANDIDATE);
        assertThat(kept(VIEW)).isEmpty();
        verifyNoInteractions(harness.conditionMapper);
    }

    /** 候选与授权来源、转授特权无关：MANUAL / AUTO_DEP / AUTHORITY_ROOT 的覆盖行都计入。 */
    @Test
    void should_keepSourcesIndependentWithoutPrivileges_whenFactsContainManualAutoDepAndRoot() {
        RoleResourcePermission manual = row(101, 100L, 11L); manual.setGrantSource("MANUAL");
        RoleResourcePermission automatic = row(102, 100L, 12L); automatic.setGrantSource("AUTO_DEP");
        RoleResourcePermission root = row(103, null, 13L); root.setGrantSource("AUTHORITY_ROOT");
        harness.admissionCandidates.addAll(List.of(manual, automatic, root));
        assertThat(kept(VIEW)).extracting(GrantFact::permissionId).containsExactly(101L, 102L);
        harness.admissionCandidates.remove(manual);
        assertThat(admission(VIEW).mayEnter()).isTrue();
        harness.admissionCandidates.remove(automatic);
        assertThat(admission(VIEW).reason()).isEqualTo(Reason.NO_CANDIDATE);
        root.setOperationPermissionId(11L);
        assertThat(kept(VIEW)).singleElement().satisfies(fact -> {
            assertThat(fact.permissionId()).isEqualTo(103L);
            assertThat(fact.admissionCandidateKind()).isEqualTo(AdmissionCandidateKind.ALL);
        });
    }

    /** 快照候选收集完整保留条件分支：当前时刻不通过的带条件行与无条件行都留下，由网关按真实请求评估。 */
    @Test
    void should_preserveFailingAndUnconditionalBranchesInFacts_whenCurrentTimeRejectsOneBranch() {
        RoleResourcePermission conditional = row(101, 100L, 11L); conditional.setConditionId(900L);
        harness.admissionCandidates.addAll(List.of(conditional, row(102, 100L, 11L)));
        when(harness.conditionMapper.selectValidByIds(1L, Set.of(900L)))
            .thenReturn(List.of(EngineTestHarness.condition(900, true, EngineTestHarness.FAILING_CONDITION)));
        assertThat(kept(VIEW)).extracting(GrantFact::permissionId).containsExactly(101L, 102L);
        // 在线准入按当前环境评估（固定时钟 02:00，hour >= 9 不成立）：带条件行不通过，只剩无条件行
        assertThat(admission(VIEW).mayEnter()).isTrue();
        harness.admissionCandidates.removeLast();
        assertThat(admission(VIEW).reason()).isEqualTo(Reason.CONDITION_NOT_MET);
    }

    /** 父行挂内联条件：与公共条件同样不评估，子授权照常按上下文延后保留，全程不读条件表。 */
    @Test
    void should_retainContextDeferredWithoutEvaluatingParentInlineCondition() {
        RoleResourcePermission child = row(101, 100L, 11L);
        child.setDependOn(200L); child.setCanGrant(false);
        RoleResourcePermission parent = row(200, 300L, 12L);
        parent.setInlineCondition(EngineTestHarness.FAILING_CONDITION);
        harness.admissionCandidates.add(child);
        harness.admissionParents.add(parent);

        assertThat(admission(VIEW).mayEnter()).isTrue();
        assertThat(kept(VIEW)).singleElement()
            .extracting(GrantFact::admissionCandidateKind).isEqualTo(AdmissionCandidateKind.CONTEXT_DEFERRED);
        verifyNoInteractions(harness.conditionMapper, harness.resources);
    }

    /**
     * 内联条件随授权行参与准入（T-ACCESS-175）：快照候选收集保留行上的内联条件身份（conditionId 为空），
     * 在线准入按当前环境逐条评估；全程不读公共条件表。
     */
    @Test
    void should_keepInlineConditionIdentityOnFacts_andEvaluateItOnline() {
        RoleResourcePermission failing = row(101, 100L, 11L); failing.setInlineCondition(EngineTestHarness.FAILING_CONDITION);
        RoleResourcePermission passing = row(102, 100L, 11L); passing.setInlineCondition(EngineTestHarness.PASSING_CONDITION);
        harness.admissionCandidates.addAll(List.of(failing, passing));

        assertThat(kept(VIEW)).allSatisfy(fact -> {
            assertThat(fact.conditionId()).isNull();
            assertThat(fact.hasCondition()).isTrue();
        });
        assertThat(kept(VIEW)).extracting(GrantFact::inlineCondition)
            .containsExactly(EngineTestHarness.FAILING_CONDITION, EngineTestHarness.PASSING_CONDITION);
        verifyNoInteractions(harness.conditionMapper);

        // 在线准入（固定时钟 02:00）：不通过的行被摘掉，通过的行放行；只剩不通过的行则 CONDITION_NOT_MET
        assertThat(admission(VIEW).mayEnter()).isTrue();
        harness.admissionCandidates.removeLast();
        assertThat(admission(VIEW).reason()).isEqualTo(Reason.CONDITION_NOT_MET);
        verifyNoInteractions(harness.conditionMapper);
    }

    /** 条件缺失、禁用或存储的表达式编译失败时带条件行直接剔除，不降级成无条件分支。 */
    @ParameterizedTest
    @ValueSource(strings = {"missing", "disabled", "syntaxError", "notBool", "undeclared"})
    void should_excludeBadConditionWithoutTurningItUnconditional_whenConditionIsUnavailable(String invalid) {
        RoleResourcePermission conditional = row(101, 100L, 11L); conditional.setConditionId(900L);
        harness.admissionCandidates.add(conditional);
        if (!invalid.equals("missing")) {
            String expression = switch (invalid) {
                case "syntaxError" -> "request.hour ==";
                case "notBool" -> "request.hour";
                default -> "request.noSuchVariable == 1";
            };
            when(harness.conditionMapper.selectValidByIds(1L, Set.of(900L)))
                .thenReturn(List.of(EngineTestHarness.condition(900, !invalid.equals("disabled"), expression)));
        }
        assertThat(admission(VIEW).reason()).isEqualTo(Reason.CONDITION_NOT_MET);
        assertThat(kept(VIEW)).isEmpty();
    }

    /** 损坏的内联条件（语法错误/非 bool/未声明变量）在快照候选收集时同样被剔除，不进入网关快照。 */
    @ParameterizedTest
    @ValueSource(strings = {"syntaxError", "notBool", "undeclared"})
    void should_excludeCorruptedInlineCondition_inBothOnlineAndSnapshotFacts(String invalid) {
        RoleResourcePermission inline = row(101, 100L, 11L);
        String expression = switch (invalid) {
            case "syntaxError" -> "request.hour ==";
            case "notBool" -> "request.hour";
            default -> "request.noSuchVariable == 1";
        };
        inline.setInlineCondition(expression);
        harness.admissionCandidates.add(inline);

        assertThat(admission(VIEW).reason()).isEqualTo(Reason.CONDITION_NOT_MET);
        assertThat(kept(VIEW)).isEmpty();
        verifyNoInteractions(harness.conditionMapper);
    }

    @Test
    void should_failWholeExecution_whenConditionReadFails() {
        RoleResourcePermission conditional = row(101, 100L, 11L); conditional.setConditionId(900L);
        harness.admissionCandidates.add(conditional);
        RuntimeException failure = new IllegalStateException("database unavailable");
        when(harness.conditionMapper.selectValidByIds(1L, Set.of(900L))).thenThrow(failure);
        assertThatThrownBy(() -> facts(VIEW)).isInstanceOf(QueryExecutionException.class).hasCause(failure);
        assertThatThrownBy(() -> admission(VIEW)).isInstanceOf(QueryExecutionException.class).hasCause(failure);
    }

    /** 准入与普通判定同口径走请求内新鲜目录；重复/多键要求共享装载，候选按覆盖操作 ID 集合取行，顺序随请求。 */
    @Test
    void should_useFreshCoveringDefinitionAndShareLoads_whenRepeatedRequirementsHaveDistinctKeys() {
        harness.admissionCandidates.add(row(101, 100L, 12L));
        AdmissionCandidatesResult result = facts(VIEW, VIEW, UPDATE);
        assertThat(result.candidates().keySet()).containsExactly(VIEW, UPDATE);
        assertThat(result.candidates().values()).allSatisfy(candidates ->
            assertThat(candidates).extracting(GrantFact::permissionId).containsExactly(101L));
        // VIEW 与 UPDATE 两个要求的覆盖集合合并：VIEW←{VIEW, UPDATE}、UPDATE←{UPDATE}
        verify(harness.grants).selectAdmissionCandidatesByTypeOperations(eq(1L), eq(Set.of(10L)),
            eq(List.of(new OperationSetEntry(1, Set.of(11L, 12L)))));
        verify(harness.operations).selectCatalogsByResourceTypes(1L, Set.of(1));
        verify(harness.grants, never()).selectValidByRoleIds(anyLong(), anySet());
    }

    @Test
    void should_raiseConfigurationFault_whenRequestedOperationIsUnknown() {
        assertThatThrownBy(() -> admission(new TypeOperation("REPORT", "MISSING")))
            .isInstanceOf(AdmissionConfigurationException.class);
        // 目标操作已从目录撤销：已解析的要求同样按准入配置故障处理，不读授权行
        when(harness.operations.selectCatalogsByResourceTypes(eq(1L), anySet())).thenReturn(Map.of());
        assertThatThrownBy(() -> admission(VIEW)).isInstanceOf(AdmissionConfigurationException.class);
        assertThatThrownBy(() -> facts(VIEW)).isInstanceOf(AdmissionConfigurationException.class);
        verifyNoInteractions(harness.grants);
    }

    /** 蕴含边传递覆盖：MANAGE → UPDATE → VIEW，持有 MANAGE 即满足 VIEW 准入；候选按覆盖集合（含自身）精确取行。 */
    @Test
    void should_admitByTransitiveCoverage_whenGrantedOperationImpliesRequirementThroughChain() {
        harness.resetCatalog();
        harness.op(11, 1, "VIEW");
        harness.op(12, 1, "UPDATE", 11L);
        harness.op(13, 1, "MANAGE", 12L);
        harness.admissionCandidates.add(row(101, 100L, 13L));
        assertThat(admission(VIEW).mayEnter()).isTrue();
        verify(harness.grants).selectAdmissionCandidatesByTypeOperations(eq(1L), eq(Set.of(10L)),
            eq(List.of(new OperationSetEntry(1, Set.of(11L, 12L, 13L)))));
    }

    /** 角色互斥把用户角色删光时，证据标明操作准入阶段，且只有角色对证据（没有权限规则证据）。 */
    @Test
    void should_labelOnlyRealRoleConflictEvidence_whenAdmissionLosesAllRoles() {
        when(harness.subjects.resolveEffectiveRoles(1L, 100L)).thenReturn(Set.of(10L, 20L));
        when(harness.rules.selectByConflictType(1L, "ROLE_MUTEX")).thenReturn(List.of(roleRule(90, 10, 20)));
        AdmissionCheckResult result = admission(new User(100L), VIEW);
        assertThat(result.reason()).isEqualTo(Reason.NO_ROLE);
        assertThat(harness.evidenceLines()).singleElement().asString()
            .contains("authorizationStage=OPERATION_ADMISSION", "Role mutex evidence").doesNotContain("Perm conflict evidence");
        verify(harness.grants, never()).selectAdmissionCandidatesByTypeOperations(anyLong(), anySet(), anyList());
    }

    /** 多条候选各自带条件：快照候选收集保留每一条条件身份，不合并、不按当前环境取舍。 */
    @Test
    void should_preserveBothConditionIdentities_whenBranchesUseDifferentConditions() {
        RoleResourcePermission first = row(101, 100L, 11L); first.setConditionId(900L);
        RoleResourcePermission second = row(102, 100L, 11L); second.setConditionId(901L);
        harness.admissionCandidates.addAll(List.of(first, second));
        when(harness.conditionMapper.selectValidByIds(1L, Set.of(900L, 901L))).thenReturn(List.of(
            EngineTestHarness.condition(900, true, "false"),
            EngineTestHarness.condition(901, true, "true")));
        assertThat(kept(VIEW)).extracting(GrantFact::conditionId).containsExactly(900L, 901L);
        // 在线准入逐条评估到第一条通过为止：恒假不通过、恒真通过
        assertThat(admission(VIEW).mayEnter()).isTrue();
    }

    /** 角色集超过批上限时候选分多次查库，全部装载后才按配对还原（每条候选只出现一次）。 */
    @Test
    void should_mergeAllSqlChunksBeforeFactsProjection_whenRoleSetExceedsBatchSize() {
        Set<Long> roles = LongStream.rangeClosed(1, 501).boxed().collect(Collectors.toCollection(LinkedHashSet::new));
        when(harness.grants.selectAdmissionCandidatesByTypeOperations(eq(1L), anySet(), anyList())).thenAnswer(i -> {
            Set<Long> batch = i.getArgument(1);
            return batch.stream().sorted().map(role -> {
                RoleResourcePermission grant = row(1000 + role, 100L, 11L);
                grant.setAbstractRoleId(role);
                return grant;
            }).toList();
        });
        AdmissionCandidatesResult result = facts(new Roles(roles), VIEW);
        assertThat(result.candidates().get(VIEW)).hasSize(501);
        verify(harness.grants, times(2)).selectAdmissionCandidatesByTypeOperations(eq(1L), anySet(), anyList());
    }

    /** 配置完整性校验先于「无角色」短路：主体没有角色时，未知要求仍按配置故障处理。 */
    @Test
    void should_validateConfigurationBeforeNoRole_whenSubjectHasNoRoles() {
        AdmissionCheckResult result = admission(NO_ROLES, VIEW);
        assertThat(result.mayEnter()).isFalse();
        assertThat(result.reason()).isEqualTo(Reason.NO_ROLE);
        assertThat(facts(NO_ROLES, VIEW).candidates()).isEmpty();
        assertThatThrownBy(() -> facts(NO_ROLES, new TypeOperation("REPORT", "MISSING")))
            .isInstanceOf(AdmissionConfigurationException.class);
        verifyNoInteractions(harness.grants, harness.conditionMapper, harness.resources);
    }

    @Test
    void should_reportAdmissionStageOutcomes_whenMetricsBound() {
        QueryEngineMetrics metrics = mock(QueryEngineMetrics.class);
        harness.close();
        harness = new EngineTestHarness(metrics);
        admissions = harness.admissions();
        harness.admissionCandidates.add(row(101, 100L, 11L));
        admissions.checkAdmission(new AdmissionCheckRequest(EngineTestHarness.TENANT, NO_ROLES, CallerContext.of(null), VIEW));
        admissions.collectCandidates(new AdmissionCandidatesRequest(EngineTestHarness.TENANT, NO_ROLES, Set.of(VIEW)));
        assertThat(admission(VIEW).mayEnter()).isTrue();
        assertThat(kept(VIEW)).hasSize(1);
        verify(metrics, times(2)).itemStage(SelectionKind.OPERATION_ADMISSION, Stage.ADMISSION_CANDIDATES, StageOutcome.SKIPPED_NO_ROLE);
        verify(metrics, times(2)).itemStage(SelectionKind.OPERATION_ADMISSION, Stage.ADMISSION_CANDIDATES, StageOutcome.COMPLETED);
        verify(metrics, times(4)).executionCompleted(eq(ExecutionOutcome.SUCCESS), anyLong());
        verifyNoMoreInteractions(metrics);
    }

    /** 多个准入要求引用不同条件规则时，条件规则合并一次批量预载（消除逐要求循环 N+1 读缓存/查库）。 */
    @Test
    void should_preloadAllRequirementsConditionRulesInOneBatch_whenCollectingCandidates() {
        RoleResourcePermission r1 = row(101, 100L, 11L);
        r1.setConditionId(501L);
        RoleResourcePermission r2 = row(102, 101L, 12L);
        r2.setConditionId(502L);
        RoleResourcePermission r3 = row(103, 102L, 13L);
        r3.setConditionId(503L);
        harness.admissionCandidates.addAll(List.of(r1, r2, r3));
        when(harness.conditionMapper.selectValidByIds(eq(1L), anySet())).thenAnswer(inv -> {
            Set<Long> ids = inv.getArgument(1);
            return ids.stream().map(id -> EngineTestHarness.condition(id, true, EngineTestHarness.PASSING_CONDITION)).toList();
        });

        TypeOperation export = new TypeOperation("REPORT", "EXPORT");
        AdmissionCandidatesResult result = facts(VIEW, UPDATE, export);

        assertThat(result.candidates().get(VIEW)).extracting(GrantFact::permissionId).containsExactly(101L, 102L);
        assertThat(result.candidates().get(UPDATE)).extracting(GrantFact::permissionId).containsExactly(102L);
        assertThat(result.candidates().get(export)).extracting(GrantFact::permissionId).containsExactly(103L);
        verify(harness.conditionMapper, times(1)).selectValidByIds(1L, Set.of(501L, 502L, 503L));
    }

    /** 候选收集随候选给出各带条件行的生效条件编译结果（准入快照据此下发可本地求值的文本）；无条件行不在表中，不产生额外读取。 */
    @Test
    void should_exposeCompiledConditionOfEachConditionedCandidate_whenCollectingCandidates() {
        RoleResourcePermission unconditional = row(101, 100L, 11L);
        RoleResourcePermission managed = row(102, 101L, 11L);
        managed.setConditionId(501L);
        RoleResourcePermission pushableInline = row(103, 102L, 11L);
        pushableInline.setInlineCondition("request.hour >= 9");
        RoleResourcePermission subjectInline = row(104, 103L, 11L);
        subjectInline.setInlineCondition("subject.userId == 1");
        harness.admissionCandidates.addAll(List.of(unconditional, managed, pushableInline, subjectInline));
        when(harness.conditionMapper.selectValidByIds(eq(1L), anySet()))
            .thenReturn(List.of(EngineTestHarness.condition(501L, true, "cidrMatch(request.ip, ['10.0.0.0/8'])")));

        AdmissionCandidatesResult result = facts(VIEW);

        assertThat(result.candidates().get(VIEW)).extracting(GrantFact::permissionId)
            .containsExactly(101L, 102L, 103L, 104L);
        assertThat(result.conditions()).containsOnlyKeys(102L, 103L, 104L);
        assertThat(result.conditions().get(102L).normalizedExpression())
            .isEqualTo("cidrMatch(request.ip, [\"10.0.0.0/8\"])");
        assertThat(result.conditions().get(102L).gatewayEvaluable()).isTrue();
        assertThat(result.conditions().get(103L).gatewayEvaluable()).isTrue();
        assertThat(result.conditions().get(104L).gatewayEvaluable()).isFalse();
        assertThat(result.conditions().get(103L).hash())
            .isEqualTo("a07f701f02b3f9464bac527b64b4e793415d5af9fc05efd302fbf0d6fd167f4d");
        verify(harness.conditionMapper, times(1)).selectValidByIds(eq(1L), anySet());
    }
}
