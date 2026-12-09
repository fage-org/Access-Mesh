package cn.ac.fage.accessmesh.access.engine.kernel;

import cn.ac.fage.accessmesh.access.characterization.R2BaselineFixture;
import cn.ac.fage.accessmesh.access.engine.core.TypeResolutionService;
import cn.ac.fage.accessmesh.access.engine.util.RolePermEntryMapper;
import cn.ac.fage.accessmesh.access.engine.vo.RolePermEntry;
import cn.ac.fage.accessmesh.access.grant.mapper.RoleResourcePermissionMapper;
import cn.ac.fage.accessmesh.access.infrastructure.cache.AccessCacheCatalog;
import cn.ac.fage.accessmesh.access.it.SharedPgItBase;
import cn.ac.fage.accessmesh.access.resource.dto.req.ResourceResolveRequest;
import cn.ac.fage.accessmesh.access.resource.mapper.ResourceEntityMapper;
import cn.ac.fage.accessmesh.access.resource.service.domain.ResourceEntityDomainService;
import cn.ac.fage.accessmesh.access.role.mapper.AbstractRoleMapper;
import cn.ac.fage.accessmesh.access.support.OperationFixtures;
import cn.ac.fage.accessmesh.access.support.SqlPrepareCounter;
import cn.ac.fage.accessmesh.access.type.service.domain.OperationPermissionDomainService;
import cn.ac.fage.accessmesh.common.cache.CacheService;
import org.apache.ibatis.session.SqlSessionFactory;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;

import java.time.Clock;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.Collectors;
import java.util.stream.IntStream;

import static org.assertj.core.api.Assertions.assertThat;

/** 真 PG/Redis 验证共享内核读取部件的 SQL 合批、租户/角色/类型/目标实参与快照缓存载荷。 */
class FactStorePgIT extends SharedPgItBase {
    @Autowired private TypeResolutionService types;
    @Autowired private OperationPermissionDomainService operations;
    @Autowired private ResourceEntityDomainService resources;
    @Autowired private AbstractRoleMapper roles;
    @Autowired private RoleResourcePermissionMapper grants;
    @Autowired private ResourceEntityMapper resourceMapper;
    @Autowired private RolePermEntryMapper entries;
    @Autowired private CacheService cache;
    @Autowired private JdbcTemplate jdbc;
    @Autowired private SqlSessionFactory sessions;
    private FactStore reads;
    private SqlPrepareCounter counter;

    @BeforeEach
    void prepare() {
        new R2BaselineFixture(jdbc).seedBaselineGraph();
        counter = SqlPrepareCounter.install(sessions);
        counter.reset();
        reads = new FactStore(types, operations, resources, roles, grants, resourceMapper, cache, entries);
    }

    /** 每次调用都是一个全新的执行运行态（显式角色视角），读取记忆互不共享。 */
    private static RunContext run(long tenant, Long... roleIds) {
        RunContext run = new RunContext(tenant, new Roles(Set.of()), CallerContext.of(null),
            new ExecutionObserver(Clock.systemUTC(), QueryEngineMetrics.noop(), new QueryAuditCollector()),
            EngineLimits.unlimited().openBudget(System::nanoTime));
        run.resolveSubject(new LinkedHashSet<>(List.of(roleIds)), RunContext.SubjectResolution.EXPLICIT_ROLES);
        return run;
    }

    @Test
    void should_prepareOneSqlForTwentyTypesAndRememberEmpty_whenReadingFreshDefinitions() {
        Set<Integer> requested = IntStream.range(50000, 50019).boxed().collect(Collectors.toSet());
        requested.add(R2BaselineFixture.TYPE_T1);
        RunContext run = run(R2BaselineFixture.TENANT);
        Map<Integer, List<OperationDefinition>> result = reads.definitions(run, requested);
        assertThat(result).hasSize(20);
        assertThat(result.get(R2BaselineFixture.TYPE_T1)).extracting(OperationDefinition::code)
            .containsExactlyInAnyOrder("VIEW", "UPDATE", "CREATE", "DELETE");
        // 目录装载同时带入蕴含边：UPDATE 的出边为同类型 VIEW（基线种子口径）
        assertThat(result.get(R2BaselineFixture.TYPE_T1)).filteredOn(definition -> definition.code().equals("UPDATE"))
            .singleElement().extracting(OperationDefinition::impliedOperationIds)
            .isEqualTo(Set.of(R2BaselineFixture.OP_T1_VIEW));
        assertThat(result.get(50000)).isEmpty();
        reads.definitions(run, requested);
        assertThat(counter.operations.get()).as("实际 JDBC prepare 次数，非 DomainService 调用数").isEqualTo(1);
    }

    @Test
    void should_pushDownTenantRolesTypesAndTargets_whenLoadingRawGrants() {
        assertThat(reads.scopeGrants(run(R2BaselineFixture.TENANT, R2BaselineFixture.ROLE_B),
            Map.of(R2BaselineFixture.TYPE_T2, Set.of(R2BaselineFixture.OP_T2_VIEW))))
            .extracting(GrantFact::permissionId).containsExactly(R2BaselineFixture.PERM_T2_SCOPE_ALL);
        RunContext roleA = run(R2BaselineFixture.TENANT, R2BaselineFixture.ROLE_A);
        assertThat(reads.instanceGrants(roleA, Set.of(R2BaselineFixture.RES_R2),
            Map.of(R2BaselineFixture.TYPE_T1, Set.of(R2BaselineFixture.OP_T1_VIEW))))
            .extracting(GrantFact::permissionId).containsExactly(R2BaselineFixture.PERM_R2_VIEW);
        assertThat(reads.instanceGrants(roleA, Set.of(R2BaselineFixture.RES_R2),
            Map.of(R2BaselineFixture.TYPE_T2, Set.of(R2BaselineFixture.OP_T2_VIEW)))).isEmpty();
        assertThat(reads.listGrants(run(R2BaselineFixture.TENANT + 1, R2BaselineFixture.ROLE_A), ReadMode.FRESH_DB))
            .isEmpty();
        int before = counter.grants.get();
        assertThat(reads.instanceGrants(roleA, Set.of(),
            Map.of(R2BaselineFixture.TYPE_T1, Set.of(R2BaselineFixture.OP_T1_VIEW)))).isEmpty();
        assertThat(reads.scopeGrants(roleA, Map.of())).isEmpty();
        assertThat(counter.grants.get()).isEqualTo(before);
    }

    @Test
    void should_roundTripExistingSnapshotPayloadAndServeHotReads_whenUsingRedis() {
        long tenant = R2BaselineFixture.TENANT;
        long role = R2BaselineFixture.ROLE_A;
        cache.evict(AccessCacheCatalog.ROLE_PERM_SNAPSHOT, tenant, role);
        List<GrantFact> cold = reads.listGrants(run(tenant, role), ReadMode.CACHED_SNAPSHOT);
        assertThat(cold).isNotEmpty();
        List<RolePermEntry> payload = cache.get(AccessCacheCatalog.ROLE_PERM_SNAPSHOT, tenant, role);
        assertThat(payload).isNotEmpty().allMatch(value -> value instanceof RolePermEntry);
        assertThat(payload.stream().map(GrantFact::from).toList()).isEqualTo(cold);
        int before = counter.grants.get();
        // 全新的运行态仍命中 Redis 快照：不回源
        assertThat(reads.listGrants(run(tenant, role), ReadMode.CACHED_SNAPSHOT)).isEqualTo(cold);
        assertThat(counter.grants.get()).isEqualTo(before);
        // 直查数据库不读快照，结果与快照载荷一致
        assertThat(reads.listGrants(run(tenant, role), ReadMode.FRESH_DB)).isEqualTo(cold);
        assertThat(counter.grants.get()).isEqualTo(before + 1);
    }

    @Test
    void should_resolveExactResourceKeysAndDescriptions_whenReadingRealRows() {
        ResourceResolveRequest valid = new ResourceResolveRequest(R2BaselineFixture.TYPE_T1_CODE,
            R2BaselineFixture.CODE_R1, null, null);
        ResourceResolveRequest wrongType = new ResourceResolveRequest(R2BaselineFixture.TYPE_T2_CODE,
            R2BaselineFixture.CODE_R1, null, null);
        ResourceResolveRequest wrongCodeType = new ResourceResolveRequest(R2BaselineFixture.TYPE_T1_CODE,
            R2BaselineFixture.CODE_R1, "other", null);
        RunContext run = run(R2BaselineFixture.TENANT);
        assertThat(reads.resolveResources(run, List.of(valid, wrongType, wrongCodeType)))
            .containsOnlyKeys(valid.toKey()).containsEntry(valid.toKey(), R2BaselineFixture.RES_R1);
        assertThat(reads.resourceDescriptions(run, Set.of(R2BaselineFixture.RES_R1)))
            .containsKey(R2BaselineFixture.RES_R1);
        assertThat(reads.roleDescriptions(run, Set.of(R2BaselineFixture.ROLE_A)))
            .containsKey(R2BaselineFixture.ROLE_A);
    }

    @Test
    void should_keepColonContainingIdentitiesDistinct_whenSqlReturnsBothResources() {
        long tenant = R2BaselineFixture.TENANT;
        int type = R2BaselineFixture.TYPE_T1;
        Long first = jdbc.queryForObject("INSERT INTO resource_entity(tenant_id,resource_type,code,code_type,name) VALUES (?,?,?,?,?) RETURNING id",
            Long.class, tenant, type, "r2b:colon", "default", "colon first");
        Long second = jdbc.queryForObject("INSERT INTO resource_entity(tenant_id,resource_type,code,code_type,name) VALUES (?,?,?,?,?) RETURNING id",
            Long.class, tenant, type, "r2b", "colon:default", "colon second");
        ResourceResolveRequest firstKey = new ResourceResolveRequest(R2BaselineFixture.TYPE_T1_CODE, "r2b:colon", "default", null);
        ResourceResolveRequest secondKey = new ResourceResolveRequest(R2BaselineFixture.TYPE_T1_CODE, "r2b", "colon:default", null);
        assertThat(reads.resolveResources(run(tenant), List.of(firstKey, secondKey)))
            .containsExactlyInAnyOrderEntriesOf(Map.of(firstKey.toKey(), first, secondKey.toKey(), second));
    }

    /** T-PERM-113：操作定义不进共享缓存——写提交（撤销 UPDATE → VIEW 蕴含边）后新建的请求按当前库装载；
     *  在途请求记忆保留装载时点值（不与后续提交线性化）；冷/热形态不重复目录 SQL。 */
    @Test
    void should_loadCurrentDatabaseInNewRun_whenWriteCommitsBetweenRuns() {
        long tenant = R2BaselineFixture.TENANT;
        int type = R2BaselineFixture.TYPE_T1;
        long operationId = R2BaselineFixture.OP_T1_UPDATE;
        RunContext first = run(tenant);
        assertThat(reads.definitions(first, Set.of(type)).get(type))
            .filteredOn(definition -> definition.id() == operationId)
            .singleElement().extracting(OperationDefinition::impliedOperationIds)
            .isEqualTo(Set.of(R2BaselineFixture.OP_T1_VIEW));
        try {
            OperationFixtures.unimply(jdbc, tenant, type, "UPDATE", "VIEW");
            RunContext second = run(tenant);
            assertThat(reads.definitions(second, Set.of(type)).get(type))
                .filteredOn(definition -> definition.id() == operationId)
                // 旧实现（请求间共享首次装载的目录）下第二次装载仍带 VIEW 出边——本断言必红
                .singleElement().extracting(OperationDefinition::impliedOperationIds).isEqualTo(Set.of());
            assertThat(reads.definitions(first, Set.of(type)).get(type))
                .filteredOn(definition -> definition.id() == operationId)
                .singleElement().extracting(OperationDefinition::impliedOperationIds)
                .isEqualTo(Set.of(R2BaselineFixture.OP_T1_VIEW));
            int prepared = counter.operations.get();
            reads.definitions(second, Set.of(type));
            reads.definitions(first, Set.of(type));
            assertThat(counter.operations.get()).as("两请求热读均命中请求内记忆，不再 prepare 目录 SQL").isEqualTo(prepared);
        } finally {
            OperationFixtures.imply(jdbc, tenant, type, "UPDATE", "VIEW");
        }
    }
}
