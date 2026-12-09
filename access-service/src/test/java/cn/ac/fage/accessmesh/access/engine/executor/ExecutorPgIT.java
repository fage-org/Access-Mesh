package cn.ac.fage.accessmesh.access.engine.executor;

import cn.ac.fage.accessmesh.access.characterization.R2BaselineFixture;
import cn.ac.fage.accessmesh.access.engine.kernel.ByCode;
import cn.ac.fage.accessmesh.access.engine.kernel.ByEntityId;
import cn.ac.fage.accessmesh.access.engine.kernel.CallerContext;
import cn.ac.fage.accessmesh.access.engine.kernel.CollectionStatus;
import cn.ac.fage.accessmesh.access.engine.kernel.DenyReason;
import cn.ac.fage.accessmesh.access.engine.kernel.GrantFact;
import cn.ac.fage.accessmesh.access.engine.kernel.GrantFact.AdmissionCandidateKind;
import cn.ac.fage.accessmesh.access.engine.kernel.ParentRequirement;
import cn.ac.fage.accessmesh.access.engine.kernel.PresentationEntry;
import cn.ac.fage.accessmesh.access.engine.kernel.PresentationExpansion;
import cn.ac.fage.accessmesh.access.engine.query.QueryGate;
import cn.ac.fage.accessmesh.access.engine.kernel.ReadMode;
import cn.ac.fage.accessmesh.access.engine.kernel.Roles;
import cn.ac.fage.accessmesh.access.engine.kernel.Stage;
import cn.ac.fage.accessmesh.access.engine.kernel.Subject;
import cn.ac.fage.accessmesh.access.engine.kernel.TargetClause;
import cn.ac.fage.accessmesh.access.engine.kernel.TypeOperation;
import cn.ac.fage.accessmesh.access.engine.kernel.User;
import cn.ac.fage.accessmesh.access.engine.executor.ScopeResult.ScopeStatus;
import cn.ac.fage.accessmesh.access.engine.vo.RolePermEntry;
import cn.ac.fage.accessmesh.access.grant.entity.RoleResourcePermission;
import cn.ac.fage.accessmesh.access.grant.mapper.RoleResourcePermissionMapper;
import cn.ac.fage.accessmesh.access.infrastructure.cache.AccessCacheCatalog;
import cn.ac.fage.accessmesh.access.it.SharedPgItBase;
import cn.ac.fage.accessmesh.access.resource.service.domain.ResourceEntityDomainService;
import cn.ac.fage.accessmesh.access.support.OperationFixtures;
import cn.ac.fage.accessmesh.access.support.SqlPrepareCounter;
import cn.ac.fage.accessmesh.common.cache.CacheService;
import cn.ac.fage.accessmesh.perm.common.enums.ScopeMode;
import org.apache.ibatis.session.SqlSessionFactory;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.stream.IntStream;

import static cn.ac.fage.accessmesh.access.characterization.R2BaselineFixture.*;
import static org.assertj.core.api.Assertions.assertThat;

/** 三个执行器的 PostgreSQL/Redis 验收（真实 Bean 装配）：独立类库与缓存，动态互斥规则逐例清理。 */
class ExecutorPgIT extends SharedPgItBase {
    private static final TypeOperation T1_VIEW = new TypeOperation(TYPE_T1_CODE, "VIEW");

    @Autowired private DecisionExecutor decisions;
    @Autowired private ScopeAndResourceExecutor scopes;
    @Autowired private AdmissionExecutor admissions;
    @Autowired private QueryGate gate;
    @Autowired private RoleResourcePermissionMapper grants;
    @Autowired private ResourceEntityDomainService resources;
    @Autowired private CacheService cache;
    @Autowired private JdbcTemplate jdbc;
    @Autowired private SqlSessionFactory sessions;
    private R2BaselineFixture fixture;
    private SqlPrepareCounter counter;
    private final List<Long> createdRuleIds = new ArrayList<>();

    @BeforeEach
    void prepare() {
        fixture = new R2BaselineFixture(jdbc);
        fixture.seedBaselineGraph();
        cache.evictAll(AccessCacheCatalog.CONDITION_RULES, TENANT);
        cache.evictAll(AccessCacheCatalog.EFFECTIVE_ROLES, TENANT);
        cache.evictAll(AccessCacheCatalog.ROLE_MUTEX_RULE, TENANT);
        cache.evictAll(AccessCacheCatalog.TYPE_VALUE, TENANT);
        counter = SqlPrepareCounter.install(sessions);
        counter.reset();
    }

    @AfterEach
    void cleanupRules() {
        createdRuleIds.forEach(id -> jdbc.update("DELETE FROM permission_conflict_rule WHERE id=? AND tenant_id=?", id, TENANT));
    }

    // ===== 调用与夹具 =====

    private DecisionBatchResult decide(Subject subject, DecisionTarget... targets) {
        return decisions.check(new DecisionRequest(TENANT, subject, CallerContext.of(null), List.of(targets)));
    }

    private ResourceListResult list(long role, PresentationExpansion expansion) {
        return scopes.listAccessibleResources(new ResourceListRequest(TENANT, new Roles(Set.of(role)), CallerContext.of(null), expansion));
    }

    private RawFactsResult rawFacts(long role, ReadMode mode) {
        return scopes.listRawFacts(new RawFactsRequest(TENANT, new Roles(Set.of(role)), mode));
    }

    private ScopeResult queryScopes(long role, ParentRequirement parent, ReadMode mode, TypeOperation... requirements) {
        return scopes.queryScopes(new ScopeRequest(TENANT, new Roles(Set.of(role)), CallerContext.of(null), parent,
            List.of(requirements), mode));
    }

    private AdmissionCheckResult admission(Subject subject, TypeOperation requirement) {
        return admissions.checkAdmission(new AdmissionCheckRequest(TENANT, subject, CallerContext.of(null), requirement));
    }

    private AdmissionCandidatesResult candidates(Subject subject, TypeOperation requirement) {
        return admissions.collectCandidates(new AdmissionCandidatesRequest(TENANT, subject, Set.of(requirement)));
    }

    private static TargetClause viewClause(String type, String code) {
        return new TargetClause(new TypeOperation(type, "VIEW"), new ByCode(code, null, null));
    }

    /** 实例目标：不沿祖先链，不带主资源上下文。 */
    private static DecisionTarget self(String key, TargetClause... clauses) {
        return new DecisionTarget(key, List.of(clauses), false, null, false);
    }

    /** 实例目标：沿同类型祖先链取授权。 */
    private static DecisionTarget inherit(String key, TargetClause... clauses) {
        return new DecisionTarget(key, List.of(clauses), true, null, false);
    }

    /** 带诊断轨迹的实例目标。 */
    private static DecisionTarget traced(String key, TargetClause... clauses) {
        return new DecisionTarget(key, List.of(clauses), false, null, true);
    }

    private static DecisionTarget withParent(String key, ParentRequirement parent, TargetClause... clauses) {
        return new DecisionTarget(key, List.of(clauses), false, parent, false);
    }

    // ===== 范围与资源 =====

    @Test
    void should_reportParentOperationSummary_whenScopeAdapterUsesNewResult() {
        var key = new TypeOperation(TYPE_T1_CODE, "VIEW");
        var parent = new ParentRequirement(TYPE_T1_CODE, new ByCode(CODE_R1, null, null), Set.of("VIEW"));
        ScopeResult fresh = scopes.queryScopes(new ScopeRequest(TENANT, new User(USER_INST), CallerContext.of(null),
            parent, List.of(key), ReadMode.CACHED_SNAPSHOT));
        assertThat(fresh.status()).isEqualTo(ScopeStatus.GRANTED);
        assertThat(fresh.matchedParentOperations()).containsExactly("VIEW");
        assertThat(fresh.groups().getFirst().mode()).isEqualTo(ScopeMode.INSTANCE);
    }

    @Test
    @Transactional
    void should_projectRealTreeDirectionsWithoutMutatingGrants_whenParentAndChildPresentationRequested() {
        long role = fixture.insertRoleRow(TENANT, "projection-tree");
        long permission = fixture.insertPermRow(role, TYPE_T1, RES_R1, OP_T1_UPDATE, false, null);
        ResourceListResult children = list(role, PresentationExpansion.CHILDREN);
        assertThat(children.retained()).singleElement().satisfies(f -> {
            assertThat(f.permissionId()).isEqualTo(permission);
            assertThat(f.resourceEntityId()).isEqualTo(RES_R1);
        });
        assertThat(children.presentation()).extracting(PresentationEntry::displayedEntityId).contains(RES_R1, RES_R2, RES_R3);
        assertThat(children.descriptions().resources()).containsKeys(RES_R1, RES_R2, RES_R3);
        assertThat(children.effectiveOperations()).anySatisfy(e -> {
            assertThat(e.displayedEntityId()).isEqualTo(RES_R2);
            assertThat(e.operationCode()).isEqualTo("VIEW");
            assertThat(e.sourcePermissionId()).isEqualTo(permission);
        });
        var cached = cache.get(AccessCacheCatalog.ROLE_PERM_SNAPSHOT, TENANT, role);
        assertThat(cached).singleElement().satisfies(f -> {
            assertThat(f.resourceEntityId()).isEqualTo(RES_R1);
            assertThat(f.grantSource()).isNotEqualTo("INHERITED");
        });

        long childRole = fixture.insertRoleRow(TENANT, "projection-parent");
        long childPermission = fixture.insertPermRow(childRole, TYPE_T1, RES_R2, OP_T1_VIEW, false, null);
        ResourceListResult parents = list(childRole, PresentationExpansion.PARENTS);
        assertThat(parents.presentation()).contains(
            new PresentationEntry(childPermission, childRole, RES_R1, PresentationEntry.Derivation.PARENT));
        assertThat(parents.presentation()).extracting(PresentationEntry::displayedEntityId).doesNotContain(RES_R3);
    }

    /** 授权行仍在（快照/评估面），但范围投影的描述按当前库装载：资源删除后该实例从范围里消失。 */
    @Test
    @Transactional
    void should_returnEmptyForDeletedResourceDespiteWarmGrantSnapshot_whenScopeProjectionLoadsCurrentDescriptions() {
        long role = fixture.insertRoleRow(TENANT, "projection-deleted");
        long resource = fixture.insertResourceRow(TYPE_T1, "projection-deleted");
        fixture.insertPermRow(role, TYPE_T1, resource, OP_T1_VIEW, false, null);
        var parent = new ParentRequirement(TYPE_T1_CODE, new ByEntityId(resource), Set.of("VIEW"));
        ScopeResult first = queryScopes(role, parent, ReadMode.CACHED_SNAPSHOT, T1_VIEW);
        assertThat(first.status()).isEqualTo(ScopeStatus.GRANTED);
        assertThat(first.groups().getFirst().mode()).isEqualTo(ScopeMode.INSTANCE);
        // 走生产的 Mapper 写通道，使同事务 MyBatis 一级缓存与数据库同步失效。
        // JdbcTemplate 旁路写不会通知该缓存，不能用它模拟应用内的资源删除。
        assertThat(resources.softDeleteBatch(TENANT, List.of(resource), LocalDateTime.of(2026, 9, 26, 2, 0))).isEqualTo(1);
        ScopeResult second = queryScopes(role, parent, ReadMode.CACHED_SNAPSHOT, T1_VIEW);
        assertThat(second.status()).isEqualTo(ScopeStatus.GRANTED);
        assertThat(second.retained()).hasSize(1);
        assertThat(second.groups().getFirst().mode()).isEqualTo(ScopeMode.EMPTY);
        assertThat(second.descriptions().operations()).isNotEmpty();
    }

    /**
     * 读源一致性（T-ACCESS-173，2026-12-09 拍板「两步都读快照」）：主资源权限判定与范围授权读同一份快照——
     * 库里父授权已撤而快照尚未失效时，快照读取仍给出范围，直查数据库才整体拒绝；
     * 撤权靠提交后的失效广播生效，广播丢失时的窗口上限是快照 TTL。
     */
    @Test
    void should_readParentFromTheSameSnapshotAsScopeFacts_whenParentGrantIsRevokedInDatabase() {
        long role = fixture.insertRoleRow(TENANT, "list-parent");
        long parent = fixture.insertPermRow(role, TYPE_T2, null, OP_T2_VIEW, true, null);
        long child = fixture.insertPermRow(role, TYPE_T1, RES_R1, OP_T1_VIEW, false, null);
        jdbc.update("UPDATE role_resource_permission SET depend_on=? WHERE id=? AND tenant_id=?", parent, child, TENANT);
        var requirement = new ParentRequirement(TYPE_T2_CODE, new ByEntityId(RES_S1), Set.of("VIEW"));
        var key = new TypeOperation(TYPE_T1_CODE, "VIEW");
        ScopeResult first = queryScopes(role, requirement, ReadMode.CACHED_SNAPSHOT, key);
        assertThat(first.status()).isEqualTo(ScopeStatus.GRANTED);
        assertThat(first.matchedParentOperations()).containsExactly("VIEW");
        assertThat(first.retained()).extracting(GrantFact::permissionId).containsExactlyInAnyOrder(parent, child);
        assertThat(cache.get(AccessCacheCatalog.ROLE_PERM_SNAPSHOT, TENANT, role))
            .extracting(RolePermEntry::permissionId).containsExactlyInAnyOrder(parent, child);
        // 故意不发缓存失效：快照里父授权仍在，主资源权限判定与范围授权一起沿用这份数据
        jdbc.update("UPDATE role_resource_permission SET delete_flag=id WHERE id=? AND tenant_id=?", parent, TENANT);
        counter.reset();
        ScopeResult snapshot = queryScopes(role, requirement, ReadMode.CACHED_SNAPSHOT, key);
        assertThat(snapshot.status()).isEqualTo(ScopeStatus.GRANTED);
        assertThat(snapshot.retained()).extracting(GrantFact::permissionId).containsExactlyInAnyOrder(parent, child);
        assertThat(counter.grants.get()).as("热清单零授权读取").isZero();
        ScopeResult fresh = queryScopes(role, requirement, ReadMode.FRESH_DB, key);
        assertThat(fresh.status()).isEqualTo(ScopeStatus.NO_PERMISSION);
        assertThat(fresh.retained()).isEmpty();
        assertThat(counter.grants.get()).as("直查数据库只读一次整份清单").isEqualTo(1);
    }

    @Test
    void should_preserveRawSnapshotAndListMutexSemantics_whenDependentRowConflictsWithMainRow() {
        fixture.newType(957, "R2LIST");
        long view = fixture.insertOperation(957, "VIEW");
        long update = fixture.insertOperation(957, "UPDATE", "VIEW");
        long role = fixture.insertRoleRow(TENANT, "list-mutex");
        long x = fixture.insertResourceRow(957, "list-x");
        long y = fixture.insertResourceRow(957, "list-y");
        long main = fixture.insertPermRow(role, 957, x, view, false, null);
        long child = fixture.insertPermRow(role, 957, y, update, false, null);
        jdbc.update("UPDATE role_resource_permission SET depend_on=? WHERE id=? AND tenant_id=?", main, child, TENANT);
        createdRuleIds.add(fixture.insertPermMutexRule(view, update));
        ResourceListResult filtered = list(role, PresentationExpansion.NONE);
        assertThat(filtered.status()).isEqualTo(CollectionStatus.FILTERED_EMPTY);
        counter.reset();
        RawFactsResult raw = rawFacts(role, ReadMode.CACHED_SNAPSHOT);
        assertThat(raw.status()).isEqualTo(CollectionStatus.PRESENT);
        assertThat(raw.facts()).extracting(GrantFact::permissionId).containsExactlyInAnyOrder(main, child);
        assertThat(counter.grants.get()).as("第二次执行热缓存仍是原始事实，未缓存首次筛空结果").isZero();
    }

    @Test
    @Transactional
    void should_readOwnWriteWithoutChangingSnapshot_whenRawFactsReadDatabase() {
        long role = fixture.insertRoleRow(TENANT, "list-database");
        cache.put(AccessCacheCatalog.ROLE_PERM_SNAPSHOT, TENANT, role, List.of());
        long permission = fixture.insertPermRow(role, TYPE_T1, RES_R1, OP_T1_VIEW, false, null);
        assertThat(rawFacts(role, ReadMode.FRESH_DB).facts()).extracting(GrantFact::permissionId).containsExactly(permission);
        assertThat(cache.get(AccessCacheCatalog.ROLE_PERM_SNAPSHOT, TENANT, role)).isEmpty();
    }

    // ===== 操作准入 =====

    @Test
    void should_readAdmissionAllAndInstanceWithStrictBoundaries_whenSqlInputsAreEmptyOrForeign() {
        long role = fixture.insertRoleRow(TENANT, "admission-sql");
        long entity = fixture.insertResourceRow(TYPE_T1, "admission-sql");
        long view = fixture.insertPermRow(role, TYPE_T1, entity, OP_T1_VIEW, false, null);
        long update = fixture.insertPermRow(role, TYPE_T1, entity, OP_T1_UPDATE, false, null);
        long scope = fixture.insertPermRow(role, TYPE_T2, null, OP_T2_VIEW, true, null);
        fixture.insertPermRow(role, TYPE_T1, entity, OP_T1_DELETE, false, null);
        long deleted = fixture.insertPermRow(role, TYPE_T1, null, OP_T1_VIEW, true, null);
        jdbc.update("UPDATE role_resource_permission SET delete_flag=id WHERE id=?", deleted);
        // 准入候选按「类型 → 能命中目标操作的操作 ID 集合」精确匹配授权行的 operation_permission_id：
        // T1 取 VIEW/UPDATE（DELETE 行不在集合内即不入候选），T2 取 VIEW
        var operations = List.of(new RoleResourcePermissionMapper.OperationSetEntry(TYPE_T1, Set.of(OP_T1_VIEW, OP_T1_UPDATE)),
            new RoleResourcePermissionMapper.OperationSetEntry(TYPE_T2, Set.of(OP_T2_VIEW)));
        assertThat(grants.selectAdmissionCandidatesByTypeOperations(TENANT, Set.of(role), operations))
            .extracting(RoleResourcePermission::getId).containsExactly(view, update, scope);
        assertThat(grants.selectAdmissionCandidatesByTypeOperations(TENANT, Set.of(), operations)).isEmpty();
        assertThat(grants.selectAdmissionCandidatesByTypeOperations(TENANT, Set.of(role), List.of())).isEmpty();
        assertThat(grants.selectAdmissionCandidatesByTypeOperations(TENANT + 1, Set.of(role), operations)).isEmpty();
        assertThat(grants.selectAdmissionParentsByIds(TENANT, Set.of())).isEmpty();
        assertThat(grants.selectAdmissionParentsByIds(TENANT + 1, Set.of(PERM_R1_VIEW))).isEmpty();
        assertThat(admission(new Roles(Set.of(ROLE_S)), T1_VIEW).reason()).isEqualTo(AdmissionCheckResult.Reason.NO_CANDIDATE);
    }

    @ParameterizedTest
    @ValueSource(strings = {"missing", "foreignTenant", "foreignRole", "nested", "deleted"})
    void should_rejectChildStructure_whenRealParentIsInvalid(String invalid) {
        long role = fixture.insertRoleRow(TENANT, "admission-child-" + invalid);
        long parent = fixture.insertPermRow(role, TYPE_T2, null, OP_T2_VIEW, true, null);
        long entity = fixture.insertResourceRow(TYPE_T1, "admission-child-" + invalid);
        long child = fixture.insertPermRow(role, TYPE_T1, entity, OP_T1_VIEW, false, null);
        jdbc.update("UPDATE role_resource_permission SET depend_on=? WHERE id=?", parent, child);
        switch (invalid) {
            case "missing" -> jdbc.update("UPDATE role_resource_permission SET depend_on=? WHERE id=?", Long.MAX_VALUE, child);
            case "foreignTenant" -> jdbc.update("UPDATE role_resource_permission SET tenant_id=? WHERE id=?", TENANT + 1, parent);
            case "foreignRole" -> jdbc.update("UPDATE role_resource_permission SET abstract_role_id=? WHERE id=?",
                fixture.insertRoleRow(TENANT, "foreign-parent"), parent);
            case "nested" -> jdbc.update("UPDATE role_resource_permission SET depend_on=? WHERE id=?", PERM_T2_SCOPE_ALL, parent);
            case "deleted" -> jdbc.update("UPDATE role_resource_permission SET delete_flag=id WHERE id=?", parent);
            default -> throw new AssertionError(invalid);
        }
        assertThat(admission(new Roles(Set.of(role)), T1_VIEW).reason()).isEqualTo(AdmissionCheckResult.Reason.NO_CANDIDATE);
    }

    /** 准入把父权限绑定推迟到最终判定：准入可进入不代表父权限已通过，最终判定照常评估父条件。 */
    @Test
    void should_deferRealParentBindingUntilFinalCheck_whenOnlyContextChildCoversRequirement() {
        long role = fixture.insertRoleRow(TENANT, "admission-parent");
        long parentId = fixture.insertPermRow(role, TYPE_T2, RES_S1, OP_T2_VIEW, false, null);
        long childEntity = fixture.insertResourceRow(TYPE_T1, "admission-final-child");
        long childId = fixture.insertPermRow(role, TYPE_T1, childEntity, OP_T1_VIEW, false, null);
        jdbc.update("UPDATE role_resource_permission SET depend_on=? WHERE id=?", parentId, childId);
        var subject = new Roles(Set.of(role));
        assertThat(admission(subject, T1_VIEW).mayEnter()).isTrue();
        assertThat(candidates(subject, T1_VIEW).candidates().get(T1_VIEW)).singleElement()
            .extracting(GrantFact::admissionCandidateKind).isEqualTo(AdmissionCandidateKind.CONTEXT_DEFERRED);
        ParentRequirement parent = new ParentRequirement(TYPE_T2_CODE, new ByEntityId(RES_S1), Set.of("VIEW"));
        TargetClause childClause = new TargetClause(T1_VIEW, new ByEntityId(childEntity));
        assertThat(decide(subject, withParent("final", parent, childClause)).outcome("final").allowed()).isTrue();
        assertThat(decide(subject, self("no-parent", childClause)).outcome("no-parent").allowed()).isFalse();
        ParentRequirement wrongParent = new ParentRequirement(TYPE_T2_CODE, new ByEntityId(RES_R1), Set.of("VIEW"));
        assertThat(decide(subject, withParent("wrong", wrongParent, childClause)).outcome("wrong").allowed()).isFalse();
        jdbc.update("UPDATE role_resource_permission SET condition_id=? WHERE id=?", COND_UNSAT, parentId);
        assertThat(admission(subject, T1_VIEW).mayEnter()).as("准入不评估父条件").isTrue();
        assertThat(decide(subject, withParent("failed-parent", parent, childClause)).outcome("failed-parent").allowed()).isFalse();
    }

    /** T-PERM-113：操作定义不进缓存——覆盖关系变更（补登记 UPDATE → VIEW 蕴含边）后新建请求按当前库装载。 */
    @Test
    void should_recomputeAdmissionCoverageFromCurrentDatabase_inNewExecute() {
        long role = fixture.insertRoleRow(TENANT, "admission-fresh");
        fixture.newType(956, "ADMISSION_FRESH");
        fixture.insertOperation(956, "VIEW");
        long update = fixture.insertOperation(956, "UPDATE");
        fixture.insertPermRow(role, 956, null, update, true, null);
        var subject = new Roles(Set.of(role));
        var view = new TypeOperation("ADMISSION_FRESH", "VIEW");
        assertThat(admission(subject, view).reason()).isEqualTo(AdmissionCheckResult.Reason.NO_CANDIDATE);
        assertThat(candidates(subject, view).candidates().get(view)).isEmpty();
        OperationFixtures.imply(jdbc, TENANT, 956, "UPDATE", "VIEW");
        assertThat(admission(subject, view).mayEnter()).isTrue();
    }

    // ===== 判定 =====

    @Test
    void should_matchIndependentGetDeniedProjectionAndRejectUnion_whenRealSqlLoadsMutexEndpoints() {
        fixture.newType(951, "R2STAGE");
        long view = fixture.insertOperation(951, "VIEW");
        long update = fixture.insertOperation(951, "UPDATE", "VIEW");
        long role = fixture.insertRoleRow(TENANT, "stages");
        long user = fixture.insertUserWithRoles(TENANT, "stages", role);
        long x = fixture.insertResourceRow(951, "x");
        long y = fixture.insertResourceRow(951, "y");
        fixture.insertPermRow(role, 951, x, view, false, null);
        fixture.insertPermRow(role, 951, y, update, false, null);
        createdRuleIds.add(fixture.insertPermMutexRule(view, update));
        DecisionBatchResult results = decide(new User(user),
            self("x", viewClause("R2STAGE", "x")), self("y", viewClause("R2STAGE", "y")),
            self("union", viewClause("R2STAGE", "x"), viewClause("R2STAGE", "y")));
        assertThat(results.outcome("x").allowed()).isTrue();
        assertThat(results.outcome("y").allowed()).isTrue();
        assertThat(results.outcome("union").reason()).isEqualTo(DenyReason.PERMISSION_CONFLICT);
        // 判定面门面（getDenied* 薄门面，T-PERM-089）与引擎契约同语义：独立目标各自放行
        assertThat(gate.getDeniedEntityIds(TENANT, user, "R2STAGE", Set.of(x, y), "VIEW")).isEmpty();
        assertThat(gate.getDeniedResourceCodes(TENANT, user, "R2STAGE", Set.of("x", "y"), "VIEW")).isEmpty();
    }

    @Test
    void should_keepPerItemClosureAndSameTypeBoundary_whenTargetsMixInheritance() {
        assertThat(jdbc.queryForList("SELECT id FROM role_resource_permission WHERE tenant_id=? AND resource_entity_id=? AND delete_flag=0",
            Long.class, TENANT, RES_R3)).as("该基线目标没有自身授权").isEmpty();
        DecisionBatchResult results = decide(new Roles(Set.of(ROLE_A)),
            self("self", viewClause(TYPE_T1_CODE, CODE_R3)),
            inherit("ancestor", viewClause(TYPE_T1_CODE, CODE_R3)),
            inherit("wrong-type", new TargetClause(new TypeOperation(TYPE_T2_CODE, "VIEW"), new ByEntityId(RES_R3))));
        assertThat(results.outcome("self").reason()).as("SELF 结果: %s", results.outcome("self"))
            .isEqualTo(DenyReason.NO_PERMISSION);
        assertThat(results.outcome("ancestor").matchedPermissionIds()).containsExactlyInAnyOrder(PERM_R1_VIEW, PERM_R1_UPDATE);
        assertThat(results.outcome("wrong-type").reason()).isEqualTo(DenyReason.NO_PERMISSION);
    }

    @Test
    void should_filterScopeConditionThenAllowInstance_whenBothStagesAreEvaluated() {
        long entity = fixture.insertResourceRow(TYPE_T3, "condition-instance");
        long instance = fixture.insertPermRow(ROLE_C, TYPE_T3, entity, OP_T3_VIEW, false, null);
        DecisionOutcome outcome = decide(new Roles(Set.of(ROLE_C)),
            traced("facts", new TargetClause(new TypeOperation(TYPE_T3_CODE, "VIEW"), new ByEntityId(entity)))).outcome("facts");
        assertThat(outcome.explain().stages()).extracting(DecisionExplain.StageTrace::stage).containsExactly(Stage.TYPE_GRANT, Stage.INSTANCE);
        assertThat(outcome.explain().stages().getFirst().rawAfterContext()).extracting(GrantFact::permissionId)
            .containsExactly(PERM_T3_SCOPE_ALL_COND);
        assertThat(outcome.explain().stages().getFirst().retainedAfterEvaluation()).as("整类授权的条件不通过").isEmpty();
        assertThat(outcome.explain().stages().get(1).rawAfterContext()).extracting(GrantFact::permissionId).containsExactly(instance);
        assertThat(outcome.matchedPermissionIds()).containsExactly(instance);
    }

    @Test
    void should_preserveScopeFailureReason_whenInstanceCodeUnknown() {
        DecisionBatchResult results = decide(new User(USER_EMPTY), self("unknown", viewClause(TYPE_T3_CODE, "not-registered")));
        assertThat(results.outcome("unknown").reason()).isEqualTo(DenyReason.CONDITION_NOT_MET);
    }

    @Test
    void should_skipInstanceSqlAndIgnoreRoleSnapshot_whenScopeAllIsSufficient() {
        cache.put(AccessCacheCatalog.ROLE_PERM_SNAPSHOT, TENANT, ROLE_B, List.of());
        DecisionOutcome outcome = decide(new Roles(Set.of(ROLE_B)), traced("unknown", viewClause(TYPE_T2_CODE, "not-registered")))
            .outcome("unknown");
        assertThat(outcome.allowed()).isTrue();
        assertThat(counter.grants.get()).isEqualTo(1);
        assertThat(outcome.explain().stages()).extracting(DecisionExplain.StageTrace::stage).containsExactly(Stage.TYPE_GRANT);
    }

    @Test
    @Transactional
    void should_rereadOwnTransactionAfterWrite_whenExecuteInvokedAgain() {
        TargetClause clause = viewClause(TYPE_T1_CODE, CODE_R3);
        assertThat(decide(new Roles(Set.of(ROLE_A)), self("write", clause)).outcome("write").allowed()).isFalse();
        RoleResourcePermission row = new RoleResourcePermission();
        row.setTenantId(TENANT); row.setAbstractRoleId(ROLE_A); row.setResourceType(TYPE_T1);
        row.setResourceEntityId(RES_R3); row.setOperationPermissionId(OP_T1_VIEW); row.setScopeAll(false); row.setGrantSource("MANUAL");
        row.setCanGrant(false); row.setDeleteFlag(0L);
        row.setCreatedAt(LocalDateTime.of(2026, 9, 26, 2, 0)); row.setUpdatedAt(row.getCreatedAt());
        grants.insert(row);
        assertThat(decide(new Roles(Set.of(ROLE_A)), self("write", clause)).outcome("write").matchedPermissionIds())
            .containsExactly(row.getId());
    }

    @Test
    void should_loadDefinitionsInBatchesAndReuseEmptyBuckets_whenManyUnknownOperationsShareTypes() {
        List<DecisionTarget> targets = IntStream.range(0, 20).mapToObj(i ->
            DecisionTarget.typeLevel("item-" + i, List.of(new TypeOperation(TYPE_T1_CODE, "UNKNOWN")))).toList();
        DecisionBatchResult results = decide(new Roles(Set.of(ROLE_A)), targets.toArray(DecisionTarget[]::new));
        assertThat(results.outcomes().values()).hasSize(20).allSatisfy(outcome ->
            assertThat(outcome.reason()).isEqualTo(DenyReason.NO_PERMISSION));
        assertThat(counter.operations.get()).isEqualTo(1);
        assertThat(counter.grants.get()).isZero();
    }

    @Test
    void should_keepTenantAndRoleFilters_whenCallerUsesForeignIds() {
        DecisionBatchResult foreignTenant = decisions.check(new DecisionRequest(TENANT + 1, new Roles(Set.of(ROLE_A)),
            CallerContext.of(null), List.of(self("other", viewClause(TYPE_T1_CODE, CODE_R2)))));
        assertThat(foreignTenant.outcome("other").reason()).isEqualTo(DenyReason.NO_PERMISSION);
        assertThat(decide(new Roles(Set.of(ROLE_B)), self("wrong-role", viewClause(TYPE_T1_CODE, CODE_R2)))
            .outcome("wrong-role").reason()).isEqualTo(DenyReason.NO_PERMISSION);
    }

    @Test
    void should_mergeActualSqlChunksBeforeMutex_whenTargetSetExceedsSqlBatch() {
        List<Long> ids = jdbc.queryForList("INSERT INTO resource_entity(tenant_id,resource_type,code,code_type,name) "
            + "SELECT ?, ?, 'stage-chunk-' || n, 'default', 'chunk' FROM generate_series(1,501) n RETURNING id",
            Long.class, TENANT, TYPE_T1);
        fixture.insertPermRow(ROLE_A, TYPE_T1, ids.getFirst(), OP_T1_VIEW, false, null);
        fixture.insertPermRow(ROLE_A, TYPE_T1, ids.getLast(), OP_T1_UPDATE, false, null);
        createdRuleIds.add(fixture.insertPermMutexRule(OP_T1_VIEW, OP_T1_UPDATE));
        TargetClause[] clauses = ids.stream().map(id -> new TargetClause(T1_VIEW, new ByEntityId(id))).toArray(TargetClause[]::new);
        DecisionOutcome outcome = decide(new Roles(Set.of(ROLE_A)), self("chunks", clauses)).outcome("chunks");
        assertThat(outcome.reason()).isEqualTo(DenyReason.PERMISSION_CONFLICT);
        assertThat(counter.grants.get()).as("实际授权 SQL prepare：类型级 1 条 + 实例按批分 2 条，全部装载后才判互斥").isEqualTo(3);
    }

    @Test
    void should_keepTypeLevelDependentExclusion_withoutTargetParentExclusion() {
        long role = fixture.insertRoleRow(TENANT, "type-dependent");
        long user = fixture.insertUserWithRoles(TENANT, "type-dependent", role);
        long parent = fixture.insertPermRow(role, TYPE_T2, null, OP_T2_VIEW, true, null);
        long child = fixture.insertPermRow(role, TYPE_T1, null, OP_T1_VIEW, true, null);
        jdbc.update("UPDATE role_resource_permission SET depend_on=? WHERE id=? AND tenant_id=?", parent, child, TENANT);
        DecisionBatchResult results = decide(new User(user),
            DecisionTarget.typeLevel("type", List.of(T1_VIEW)), self("target", viewClause(TYPE_T1_CODE, CODE_R3)));
        assertThat(results.outcome("type").reason()).isEqualTo(DenyReason.NO_PERMISSION);
        assertThat(results.outcome("target").reason()).isEqualTo(DenyReason.DEPENDENT_NOT_IN_PARENT_CONTEXT);
    }
}
