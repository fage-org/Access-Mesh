package cn.ac.fage.accessmesh.access.engine.executor;

import cn.ac.fage.accessmesh.access.engine.kernel.ByCode;
import cn.ac.fage.accessmesh.access.engine.kernel.ByEntityId;
import cn.ac.fage.accessmesh.access.engine.kernel.CallerContext;
import cn.ac.fage.accessmesh.access.engine.kernel.EngineTestHarness;
import cn.ac.fage.accessmesh.access.engine.kernel.ParentRequirement;
import cn.ac.fage.accessmesh.access.engine.kernel.PresentationExpansion;
import cn.ac.fage.accessmesh.access.engine.kernel.QueryValidationException;
import cn.ac.fage.accessmesh.access.engine.kernel.ReadMode;
import cn.ac.fage.accessmesh.access.engine.kernel.Roles;
import cn.ac.fage.accessmesh.access.engine.kernel.Subject;
import cn.ac.fage.accessmesh.access.engine.kernel.TargetClause;
import cn.ac.fage.accessmesh.access.engine.kernel.TypeOnly;
import cn.ac.fage.accessmesh.access.engine.kernel.TypeOperation;
import cn.ac.fage.accessmesh.access.engine.kernel.User;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;

import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.function.Supplier;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.verifyNoInteractions;

/**
 * 执行器请求的结构校验契约（T-PERM-082 C02/C03/C05 的类型化形态）。
 * <p>
 * 清单、范围、准入、原始行各有独立请求类型，「用途 × 评估口径 × 输出」的合法组合由类型本身保证，
 * 不再需要运行时的组合矩阵校验；本类锁两类结构错误：请求构造时的形状错误，以及内核入口的
 * 租户/主体/上下文校验——两者都在任何权限读取之前拒绝。
 * </p>
 */
class ExecutorRequestValidationTest {

    private static final TypeOperation REPORT_VIEW = new TypeOperation("REPORT", "VIEW");
    private static final TypeOperation REPORT_UPDATE = new TypeOperation("REPORT", "UPDATE");
    private static final Subject NO_ROLES = new Roles(Set.of());

    private EngineTestHarness harness = new EngineTestHarness();

    @AfterEach
    void close() {
        harness.close();
    }

    /** 六个执行入口各发一次 tenantId=0 的请求。 */
    private List<Supplier<?>> entriesWithInvalidTenant() {
        DecisionExecutor decisions = harness.decisions();
        ScopeAndResourceExecutor scopes = harness.scopes();
        AdmissionExecutor admissions = harness.admissions();
        return List.<Supplier<?>>of(
            () -> decisions.check(new DecisionRequest(0L, NO_ROLES, CallerContext.of(null),
                List.of(DecisionTarget.typeLevel("k", List.of(REPORT_VIEW))))),
            () -> scopes.listAccessibleResources(new ResourceListRequest(0L, NO_ROLES, CallerContext.of(null), PresentationExpansion.NONE)),
            () -> scopes.listRawFacts(new RawFactsRequest(0L, NO_ROLES, ReadMode.FRESH_DB)),
            () -> scopes.queryScopes(new ScopeRequest(0L, NO_ROLES, CallerContext.of(null), reportParent(), List.of(REPORT_VIEW), ReadMode.FRESH_DB)),
            () -> admissions.checkAdmission(new AdmissionCheckRequest(0L, NO_ROLES, CallerContext.of(null), REPORT_VIEW)),
            () -> admissions.collectCandidates(new AdmissionCandidatesRequest(0L, NO_ROLES, Set.of(REPORT_VIEW))));
    }

    private static ParentRequirement reportParent() {
        return new ParentRequirement("REPORT", new ByEntityId(200L), Set.of("VIEW"));
    }

    @Nested
    class KernelEntry {

        @Test
        void should_rejectTenantBeforeAnyRead_onEveryExecutor() {
            entriesWithInvalidTenant().forEach(entry ->
                assertThatThrownBy(entry::get).isInstanceOf(QueryValidationException.class).hasMessageContaining("tenantId"));
            verifyNoInteractions(harness.grants, harness.cache, harness.types, harness.operations, harness.subjects, harness.rules);
        }

        @Test
        void should_rejectSubjectAndContextBeforeAnyRead() {
            DecisionTarget target = DecisionTarget.typeLevel("k", List.of(REPORT_VIEW));
            assertThatThrownBy(() -> harness.decisions().check(new DecisionRequest(1L, null, CallerContext.of(null), List.of(target))))
                .isInstanceOf(QueryValidationException.class).hasMessageContaining("subject");
            assertThatThrownBy(() -> harness.decisions().check(new DecisionRequest(1L, new User(0L), CallerContext.of(null), List.of(target))))
                .isInstanceOf(QueryValidationException.class).hasMessageContaining("userId");
            assertThatThrownBy(() -> harness.decisions().check(new DecisionRequest(1L, new Roles(Set.of(10L, 0L)), CallerContext.of(null), List.of(target))))
                .isInstanceOf(QueryValidationException.class).hasMessageContaining("roleIds");
            assertThatThrownBy(() -> harness.decisions().check(new DecisionRequest(1L, NO_ROLES, null, List.of(target))))
                .isInstanceOf(QueryValidationException.class).hasMessageContaining("context");
            // 空目标短路同样先完成请求头校验（零权限 I/O），不放行非法 tenantId/subject/context
            assertThatThrownBy(() -> harness.decisions().check(new DecisionRequest(0L, NO_ROLES, CallerContext.of(null), List.of())))
                .isInstanceOf(QueryValidationException.class).hasMessageContaining("tenantId");
            assertThatThrownBy(() -> harness.decisions().check(new DecisionRequest(1L, null, CallerContext.of(null), List.of())))
                .isInstanceOf(QueryValidationException.class).hasMessageContaining("subject");
            assertThatThrownBy(() -> harness.decisions().check(new DecisionRequest(1L, NO_ROLES, null, List.of())))
                .isInstanceOf(QueryValidationException.class).hasMessageContaining("context");
            verifyNoInteractions(harness.grants, harness.cache, harness.types, harness.operations, harness.subjects, harness.rules);
        }

        @Test
        void should_rejectNullRequestAsStructureError_notTechnicalFailure() {
            assertThatThrownBy(() -> harness.decisions().check(null))
                .isInstanceOf(QueryValidationException.class).hasMessageContaining("request");
            assertThatThrownBy(() -> harness.scopes().listAccessibleResources(null)).isInstanceOf(QueryValidationException.class);
            assertThatThrownBy(() -> harness.scopes().listRawFacts(null)).isInstanceOf(QueryValidationException.class);
            assertThatThrownBy(() -> harness.scopes().queryScopes(null)).isInstanceOf(QueryValidationException.class);
            assertThatThrownBy(() -> harness.admissions().checkAdmission(null)).isInstanceOf(QueryValidationException.class);
            assertThatThrownBy(() -> harness.admissions().collectCandidates(null)).isInstanceOf(QueryValidationException.class);
            verifyNoInteractions(harness.grants, harness.cache, harness.types, harness.operations, harness.subjects, harness.rules);
        }
    }

    @Nested
    class DecisionTargetShape {

        @Test
        void should_rejectKeyNullOrBlank() {
            assertThatThrownBy(() -> DecisionTarget.typeLevel(null, List.of(REPORT_VIEW)))
                .as("空 key 结构错误（C05）").isInstanceOf(QueryValidationException.class).hasMessageContaining("key");
            assertThatThrownBy(() -> DecisionTarget.typeLevel(" ", List.of(REPORT_VIEW)))
                .isInstanceOf(QueryValidationException.class).hasMessageContaining("key");
        }

        @Test
        void should_rejectTargetWithoutClause() {
            assertThatThrownBy(() -> new DecisionTarget("k", List.of(), false, null, false))
                .as("无子句（C05）").isInstanceOf(QueryValidationException.class).hasMessageContaining("clauses");
            assertThatThrownBy(() -> new DecisionTarget("k", null, false, null, false))
                .isInstanceOf(QueryValidationException.class).hasMessageContaining("clauses");
        }

        @Test
        void should_rejectClauseComponentsNull() {
            assertThatThrownBy(() -> new DecisionTarget("k", java.util.Arrays.asList((TargetClause) null), false, null, false))
                .isInstanceOf(QueryValidationException.class).hasMessageContaining("不能为空");
            assertThatThrownBy(() -> new DecisionTarget("k", List.of(new TargetClause(null, new ByEntityId(100L))), false, null, false))
                .isInstanceOf(QueryValidationException.class).hasMessageContaining("类型码与操作码");
            assertThatThrownBy(() -> new DecisionTarget("k", List.of(new TargetClause(REPORT_VIEW, null)), false, null, false))
                .isInstanceOf(QueryValidationException.class).hasMessageContaining("不能为空");
        }

        @Test
        void should_rejectBlankTypeOrOperationCode() {
            assertThatThrownBy(() -> DecisionTarget.typeLevel("k", List.of(new TypeOperation(" ", "VIEW"))))
                .as("空资源类型（C05）：空白码不是「未知操作」，不得落进权限读取")
                .isInstanceOf(QueryValidationException.class).hasMessageContaining("类型码与操作码");
            assertThatThrownBy(() -> DecisionTarget.typeLevel("k", List.of(new TypeOperation("REPORT", ""))))
                .as("空操作码（C05）").isInstanceOf(QueryValidationException.class).hasMessageContaining("类型码与操作码");
            assertThatThrownBy(() -> DecisionTarget.typeLevel("k", List.of(new TypeOperation("REPORT", null))))
                .isInstanceOf(QueryValidationException.class).hasMessageContaining("类型码与操作码");
        }

        @Test
        void should_rejectTypeLevelAndInstanceClausesMixed() {
            assertThatThrownBy(() -> new DecisionTarget("k", List.of(
                new TargetClause(REPORT_VIEW, TypeOnly.INSTANCE), new TargetClause(REPORT_UPDATE, new ByEntityId(100L))),
                false, null, false))
                .isInstanceOf(QueryValidationException.class).hasMessageContaining("不得混用");
        }

        @Test
        void should_rejectBlankBusinessCodeAndNonPositiveEntityId() {
            assertThatThrownBy(() -> DecisionTarget.target("k", REPORT_VIEW, new ByCode(" ", null, null), false))
                .isInstanceOf(QueryValidationException.class).hasMessageContaining("ByCode.code");
            assertThatThrownBy(() -> DecisionTarget.target("k", REPORT_VIEW, new ByEntityId(0L), false))
                .as("非法实体 ID（C05）").isInstanceOf(QueryValidationException.class).hasMessageContaining("entityId");
            assertThatThrownBy(() -> DecisionTarget.target("k", REPORT_VIEW, new ByEntityId(-1L), false))
                .isInstanceOf(QueryValidationException.class).hasMessageContaining("entityId");
        }

        @Test
        void should_rejectParentContextOnTypeLevelTarget() {
            assertThatThrownBy(() -> new DecisionTarget("k", List.of(new TargetClause(REPORT_VIEW, TypeOnly.INSTANCE)),
                false, reportParent(), false))
                .isInstanceOf(QueryValidationException.class).hasMessageContaining("类型级目标不支持主资源上下文");
        }

        @Test
        void should_rejectDuplicateOrNullTargetsInRequest() {
            assertThatThrownBy(() -> new DecisionRequest(1L, NO_ROLES, CallerContext.of(null),
                List.of(DecisionTarget.typeLevel("k1", List.of(REPORT_VIEW)), DecisionTarget.typeLevel("k1", List.of(REPORT_UPDATE)))))
                .as("重复 key 结构错误（C05）").isInstanceOf(QueryValidationException.class).hasMessageContaining("重复");
            assertThatThrownBy(() -> new DecisionRequest(1L, NO_ROLES, CallerContext.of(null),
                java.util.Arrays.asList(DecisionTarget.typeLevel("k1", List.of(REPORT_VIEW)), null)))
                .isInstanceOf(QueryValidationException.class).hasMessageContaining("null");
        }

        @Test
        void should_acceptMultipleDistinctParentContextsInOneRequest() {
            ParentRequirement anotherParent = new ParentRequirement("REPORT", new ByEntityId(300L), Set.of("VIEW"));
            assertThatCode(() -> new DecisionRequest(1L, NO_ROLES, CallerContext.of(null), List.of(
                new DecisionTarget("k1", List.of(new TargetClause(REPORT_VIEW, new ByEntityId(100L))), false, reportParent(), false),
                new DecisionTarget("k2", List.of(new TargetClause(REPORT_VIEW, new ByEntityId(101L))), false, anotherParent, false))))
                .as("不同主资源上下文的关联资源记忆按父要求隔离，允许同批传入")
                .doesNotThrowAnyException();
        }

        @Test
        void should_acceptTypeLevelAndInstanceTargetsInOneRequest() {
            assertThatCode(() -> new DecisionRequest(1L, NO_ROLES, CallerContext.of(null), List.of(
                DecisionTarget.typeLevel("k1", List.of(REPORT_VIEW)),
                DecisionTarget.target("k2", REPORT_VIEW, new ByCode("r1", null, null), true),
                new DecisionTarget("k3", List.of(new TargetClause(REPORT_VIEW, new ByEntityId(100L))), true, reportParent(), true))))
                .as("类型级与实例目标可同批；实例目标可带继承、主资源上下文与诊断轨迹")
                .doesNotThrowAnyException();
            assertThatCode(() -> new DecisionRequest(1L, NO_ROLES, CallerContext.of(null), List.of())).doesNotThrowAnyException();
        }
    }

    @Nested
    class ParentRequirementShape {

        @Test
        void should_rejectParentWithoutConcreteResourceOrOperations() {
            assertThatThrownBy(() -> new ParentRequirement(" ", new ByEntityId(200L), Set.of("VIEW")))
                .isInstanceOf(QueryValidationException.class).hasMessageContaining("主资源类型码");
            assertThatThrownBy(() -> new ParentRequirement("REPORT", TypeOnly.INSTANCE, Set.of("VIEW")))
                .isInstanceOf(QueryValidationException.class).hasMessageContaining("定位到具体主资源");
            assertThatThrownBy(() -> new ParentRequirement("REPORT", null, Set.of("VIEW")))
                .isInstanceOf(QueryValidationException.class).hasMessageContaining("定位到具体主资源");
            assertThatThrownBy(() -> new ParentRequirement("REPORT", new ByEntityId(200L), Set.of()))
                .as("空父操作集不代表不限操作").isInstanceOf(QueryValidationException.class).hasMessageContaining("父操作");
            assertThatThrownBy(() -> new ParentRequirement("REPORT", new ByEntityId(200L), null))
                .isInstanceOf(QueryValidationException.class).hasMessageContaining("父操作");
        }

        @Test
        void should_rejectBlankParentOperationCode() {
            assertThatThrownBy(() -> new ParentRequirement("REPORT", new ByEntityId(200L), Set.of(" ")))
                .isInstanceOf(QueryValidationException.class).hasMessageContaining("父操作码");
            assertThatThrownBy(() -> new ParentRequirement("REPORT", new ByEntityId(200L), java.util.Collections.<String>singleton(null)))
                .isInstanceOf(QueryValidationException.class).hasMessageContaining("父操作码");
        }

        @Test
        void should_rejectParentWithBlankBusinessCodeOrNonPositiveEntityId() {
            assertThatThrownBy(() -> new ParentRequirement("REPORT", new ByCode(" ", null, null), Set.of("VIEW")))
                    .isInstanceOf(QueryValidationException.class).hasMessageContaining("ByCode.code");
            assertThatThrownBy(() -> new ParentRequirement("REPORT", new ByCode(null, null, null), Set.of("VIEW")))
                    .isInstanceOf(QueryValidationException.class).hasMessageContaining("ByCode.code");
            assertThatThrownBy(() -> new ParentRequirement("REPORT", new ByEntityId(0L), Set.of("VIEW")))
                    .as("主资源实体 ID 非正数是结构错误，不是「父判定不通过」")
                    .isInstanceOf(QueryValidationException.class).hasMessageContaining("entityId");
        }

        @Test
        void should_copyOperationCodes_whenConstructed() {
            Set<String> source = new LinkedHashSet<>(Set.of("VIEW"));
            ParentRequirement parent = new ParentRequirement("REPORT", new ByEntityId(200L), source);
            source.add("UPDATE");
            assertThat(parent.operationCodes()).containsExactly("VIEW");
        }
    }

    @Nested
    class ListAndScopeReads {

        @Test
        void should_rejectMissingReadSourceOrExpansion() {
            assertThatThrownBy(() -> new ResourceListRequest(1L, NO_ROLES, CallerContext.of(null), null))
                .isInstanceOf(QueryValidationException.class).hasMessageContaining("expansion");
            assertThatThrownBy(() -> new RawFactsRequest(1L, NO_ROLES, null))
                .as("原始行读取来源必须显式给出").isInstanceOf(QueryValidationException.class).hasMessageContaining("readMode");
        }

        @Test
        void should_rejectScopeRequestWithoutParentReadSourceOrRequirements() {
            assertThatThrownBy(() -> new ScopeRequest(1L, NO_ROLES, CallerContext.of(null), null, List.of(REPORT_VIEW), ReadMode.FRESH_DB))
                .isInstanceOf(QueryValidationException.class).hasMessageContaining("parent");
            assertThatThrownBy(() -> new ScopeRequest(1L, NO_ROLES, CallerContext.of(null), reportParent(), List.of(REPORT_VIEW), null))
                .isInstanceOf(QueryValidationException.class).hasMessageContaining("readMode");
            assertThatThrownBy(() -> new ScopeRequest(1L, NO_ROLES, CallerContext.of(null), reportParent(), List.of(), ReadMode.FRESH_DB))
                .isInstanceOf(QueryValidationException.class).hasMessageContaining("范围要求不能为空");
            assertThatThrownBy(() -> new ScopeRequest(1L, NO_ROLES, CallerContext.of(null), reportParent(), null, ReadMode.FRESH_DB))
                .isInstanceOf(QueryValidationException.class).hasMessageContaining("范围要求不能为空");
        }

        @Test
        void should_rejectDuplicatedOrBlankScopeRequirements() {
            assertThatThrownBy(() -> new ScopeRequest(1L, NO_ROLES, CallerContext.of(null), reportParent(),
                List.of(REPORT_VIEW, REPORT_VIEW), ReadMode.FRESH_DB))
                .isInstanceOf(QueryValidationException.class).hasMessageContaining("重复");
            assertThatThrownBy(() -> new ScopeRequest(1L, NO_ROLES, CallerContext.of(null), reportParent(),
                List.of(REPORT_VIEW, new TypeOperation("REPORT", " ")), ReadMode.FRESH_DB))
                .isInstanceOf(QueryValidationException.class).hasMessageContaining("类型码与操作码");
            assertThatThrownBy(() -> new ScopeRequest(1L, NO_ROLES, CallerContext.of(null), reportParent(),
                java.util.Arrays.asList(REPORT_VIEW, null), ReadMode.FRESH_DB))
                .isInstanceOf(QueryValidationException.class).hasMessageContaining("类型码与操作码");
        }

        @Test
        void should_exposeDeduplicatedOperationsInRequestOrder() {
            ScopeRequest request = new ScopeRequest(1L, NO_ROLES, CallerContext.of(null), reportParent(),
                List.of(REPORT_VIEW, REPORT_UPDATE), ReadMode.FRESH_DB);
            assertThat(request.operations()).containsExactly(REPORT_VIEW, REPORT_UPDATE);
        }
    }

    @Nested
    class AdmissionReads {

        @Test
        void should_rejectAdmissionRequirementNullorBlank() {
            assertThatThrownBy(() -> new AdmissionCheckRequest(1L, NO_ROLES, CallerContext.of(null), null))
                .isInstanceOf(QueryValidationException.class).hasMessageContaining("类型码与操作码");
            assertThatThrownBy(() -> new AdmissionCheckRequest(1L, NO_ROLES, CallerContext.of(null), new TypeOperation(" ", "VIEW")))
                .isInstanceOf(QueryValidationException.class).hasMessageContaining("类型码与操作码");
            assertThatThrownBy(() -> new AdmissionCandidatesRequest(1L, NO_ROLES, null))
                .isInstanceOf(QueryValidationException.class).hasMessageContaining("准入要求不能为空");
            assertThatThrownBy(() -> new AdmissionCandidatesRequest(1L, NO_ROLES, Set.of()))
                .isInstanceOf(QueryValidationException.class).hasMessageContaining("准入要求不能为空");
            assertThatThrownBy(() -> new AdmissionCandidatesRequest(1L, NO_ROLES, java.util.Collections.<TypeOperation>singleton(null)))
                .isInstanceOf(QueryValidationException.class).hasMessageContaining("类型码与操作码");
        }

        @Test
        void should_deduplicateRequirementsAndKeepOccurrenceOrder() {
            AdmissionCandidatesRequest request = new AdmissionCandidatesRequest(1L, NO_ROLES,
                new LinkedHashSet<>(List.of(REPORT_UPDATE, REPORT_VIEW, REPORT_UPDATE)));
            assertThat(request.requirements()).containsExactly(REPORT_UPDATE, REPORT_VIEW);
            assertThatThrownBy(() -> request.requirements().add(REPORT_VIEW)).isInstanceOf(UnsupportedOperationException.class);
        }
    }
}
